package network.arca.sdk

import kotlinx.serialization.Serializable
import network.arca.sdk.models.ExchangeState
import network.arca.sdk.models.MarginMode
import network.arca.sdk.models.Market
import network.arca.sdk.models.PositionSide

// Liquidation estimate (documents/plans/atlas-mainnet/streams/sdk.md, "C.
// Liquidation price"). Mirrors the Go, TypeScript and Swift SDKs; the shared
// vectors are sdk/testdata/liquidation-estimate/vectors.json.

/**
 * One slice of a market's progressive margin, as `Market.marginTiers` carries
 * it for an ATLAS market: notional up to [notionalCapUsd] whole USD (null on the
 * last, unbounded tier) is charged [mmrBps] basis points of maintenance margin
 * and [imrBps] of initial margin. A position whose notional crosses a cap pays
 * each slice at its own rate.
 */
@Serializable
public data class MaintenanceMarginTier(
    val notionalCapUsd: Long? = null,
    val imrBps: Int? = null,
    val mmrBps: Int = 0,
)

/**
 * What [estimateLiquidationPrice] needs for one position. For `"cross"`,
 * [crossBuffer] is the cross book's distance to liquidation at current marks
 * (cross margin balance less cross maintenance margin). For `"isolated"`,
 * [isolatedMargin] is the pool's quantity, [entryPrice] the position's entry
 * and [feeReserveRate] the worst taker fee rate as a fraction (0.00045 for
 * 4.5 bps), which the pool's maintenance line carries.
 */
public data class LiquidationEstimateInput(
    val side: PositionSide,
    val marginMode: String,
    val size: String,
    val mark: String,
    val marginTiers: List<MaintenanceMarginTier>,
    val crossBuffer: String? = null,
    val entryPrice: String? = null,
    val isolatedMargin: String? = null,
    val feeReserveRate: String? = null,
)

/**
 * The mark at which a position is liquidated, with every other position held
 * at its current mark, by the venue rule: the cross book is liquidated when its
 * margin balance falls to its maintenance margin, an isolated pool when its
 * margin balance falls to its maintenance margin plus the fee reserve;
 * maintenance margin is progressive over the market's tiers. With one tier this
 * is Hyperliquid's own formula.
 *
 * An estimate from the inputs as given. Null when an input is missing or
 * unreadable, or when no mark liquidates the position: the field is then
 * absent, never a guess. A position already past its line returns the current
 * mark.
 */
public fun estimateLiquidationPrice(input: LiquidationEstimateInput): Double? {
    fun num(s: String?): Double? = s?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    val size = num(input.size) ?: return null
    val mark = num(input.mark) ?: return null
    if (size <= 0 || mark <= 0 || input.marginTiers.isEmpty()) return null
    data class Tier(val cap: Double?, val rate: Double)
    val tiers = mutableListOf<Tier>()
    for (t in input.marginTiers) {
        if (t.mmrBps < 0) return null
        val cap = t.notionalCapUsd?.let { if (it > 0) it.toDouble() else return null }
        tiers += Tier(cap, t.mmrBps / 10000.0)
    }
    tiers.sortWith(compareBy<Tier> { it.cap == null }.thenBy { it.cap ?: 0.0 })
    fun maintenance(notional: Double): Double {
        var total = 0.0
        var lower = 0.0
        for (t in tiers) {
            val hi = t.cap?.let { minOf(notional, it) } ?: notional
            if (hi > lower) total += (hi - lower) * t.rate
            val cap = t.cap ?: break
            if (notional <= cap) break
            lower = cap
        }
        return total
    }
    val signed = if (input.side == PositionSide.LONG) size else -size
    var fee = 0.0
    val b0: Double = when (input.marginMode) {
        "cross" -> num(input.crossBuffer) ?: return null
        "isolated" -> {
            val pool = num(input.isolatedMargin) ?: return null
            val entry = num(input.entryPrice) ?: return null
            fee = num(input.feeReserveRate)?.takeIf { it >= 0 } ?: return null
            pool + signed * (mark - entry) - maintenance(size * mark) - fee * size * mark
        }
        else -> return null
    }
    fun buffer(m: Double): Double =
        b0 + signed * (m - mark) - (maintenance(size * m) - maintenance(size * mark)) - fee * size * (m - mark)
    if (b0 <= 0) return mark
    // Linear in the mark between tier boundaries: walk them away from the
    // current mark and solve inside the segment where the buffer reaches zero.
    val caps = tiers.mapNotNull { t -> t.cap?.let { it / size } }
    val points = mutableListOf(mark)
    if (input.side == PositionSide.LONG) {
        points += caps.reversed().filter { it < mark }
        points += 0.0
    } else {
        points += caps.filter { it > mark }
    }
    for (i in 0 until points.size - 1) {
        val a = points[i]
        val b = points[i + 1]
        if (buffer(b) <= 0) return a + (b - a) * buffer(a) / (buffer(a) - buffer(b))
    }
    if (input.side == PositionSide.LONG) return null
    val a = points.last()
    val slope = buffer(a + 1) - buffer(a)
    return if (slope < 0) a - buffer(a) / slope else null
}

/** The maintenance margin of a notional over the tiers, each slice at its own rate; null for unusable tiers. */
internal fun progressiveMaintenance(tiers: List<MaintenanceMarginTier>?, notional: Double): Double? {
    if (tiers.isNullOrEmpty()) return null
    val sorted = tiers.sortedWith(compareBy<MaintenanceMarginTier> { it.notionalCapUsd == null }.thenBy { it.notionalCapUsd ?: 0L })
    var total = 0.0
    var lower = 0.0
    for (t in sorted) {
        if (t.mmrBps < 0) return null
        val cap = t.notionalCapUsd?.let { if (it > 0) it.toDouble() else return null }
        val hi = cap?.let { minOf(notional, it) } ?: notional
        if (hi > lower) total += (hi - lower) * t.mmrBps / 10000.0
        if (cap == null || notional <= cap) break
        lower = cap
    }
    return total
}

/**
 * Each position's `liquidationPrice` on an ATLAS account (`stateSource ==
 * "atlas_records"`), estimated with [estimateLiquidationPrice] at the current
 * marks so it moves with the price: [mids], else the reading's own mark (entry
 * plus open P&L over size). [markets] is market metadata by canonical id
 * (`marginTiers`, `takerFeeRate`).
 *
 * A cross position needs `marginSummary.crossUsdtQuantity` (served only when the
 * venue's own figures confirm the arithmetic) and the mark, entry, size and tiers
 * of every cross position, since the buffer is the whole cross book's. An
 * isolated position needs its `isolatedMargin`, entry, tiers and the market's
 * `takerFeeRate`. Where an input is missing the position keeps what Arca served;
 * where the inputs are complete and no mark liquidates it, the field is
 * cleared. Any other account is returned unchanged. [watchExchangeState] applies
 * it for you.
 */
public fun ExchangeState.withLiquidationEstimates(markets: Map<String, Market>, mids: Map<String, String> = emptyMap()): ExchangeState {
    if (stateSource != "atlas_records" || positions.isEmpty()) return this
    data class Leg(val size: Double, val entry: Double, val mark: Double, val signed: Double, val tiers: List<MaintenanceMarginTier>?, val ok: Boolean)
    val legs = positions.map { p ->
        val size = p.size.toDoubleOrNull()
        val entry = p.entryPrice.toDoubleOrNull()
        var mark = mids[p.market]?.toDoubleOrNull()?.takeIf { it > 0 }
        if (mark == null) {
            val pnl = p.unrealizedPnl?.toDoubleOrNull()
            if (pnl != null && size != null && entry != null && size > 0) mark = entry + pnl / (if (p.side == PositionSide.SHORT) -size else size)
        }
        val tiers = markets[p.market]?.marginTiers
        val ok = size != null && entry != null && mark != null && size > 0 && mark > 0 && !tiers.isNullOrEmpty()
        Leg(size ?: 0.0, entry ?: 0.0, mark ?: 0.0, if (p.side == PositionSide.SHORT) -(size ?: 0.0) else (size ?: 0.0), tiers, ok)
    }
    var crossBuffer: Double? = marginSummary.crossUsdtQuantity?.toDoubleOrNull()
    if (crossBuffer != null) {
        for ((i, p) in positions.withIndex()) {
            if (p.marginMode == MarginMode.ISOLATED) continue
            val mm = progressiveMaintenance(legs[i].tiers, legs[i].size * legs[i].mark)
            if (!legs[i].ok || mm == null) { crossBuffer = null; break }
            crossBuffer = crossBuffer!! + legs[i].signed * (legs[i].mark - legs[i].entry) - mm
        }
    }
    val next = positions.mapIndexed { i, p ->
        val l = legs[i]
        val tiers = l.tiers
        if (!l.ok || tiers == null) return@mapIndexed p
        val input = if (p.marginMode == MarginMode.ISOLATED) {
            val pool = p.isolatedMargin ?: return@mapIndexed p
            val rate = markets[p.market]?.takerFeeRate ?: return@mapIndexed p
            LiquidationEstimateInput(p.side, "isolated", p.size, l.mark.toString(), tiers, entryPrice = p.entryPrice, isolatedMargin = pool, feeReserveRate = rate)
        } else {
            val buffer = crossBuffer ?: return@mapIndexed p
            LiquidationEstimateInput(p.side, "cross", p.size, l.mark.toString(), tiers, crossBuffer = buffer.toString())
        }
        val price = estimateLiquidationPrice(input)
        p.copy(liquidationPrice = price?.let { java.math.BigDecimal(it).setScale(8, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() })
    }
    return copy(positions = next)
}
