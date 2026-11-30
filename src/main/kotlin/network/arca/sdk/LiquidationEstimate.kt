package network.arca.sdk

import kotlinx.serialization.Serializable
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
