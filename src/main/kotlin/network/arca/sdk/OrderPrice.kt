package network.arca.sdk

import network.arca.sdk.models.Market
import java.math.BigDecimal
import java.math.RoundingMode

// The order price a market's venue accepts, one call for every venue. Mirrors the
// Go, TypeScript and Swift SDKs; shared vectors in
// sdk/testdata/order-price/vectors.json.

private val ORDER_PRICE_FORMAT = Regex("^[0-9]+(\\.[0-9]+)?$")

/**
 * [price] as the market's venue accepts it, the same call for every venue, so a
 * ticket rounds an order's price once:
 *
 * - A market with `tickSize` (ATLAS): the nearest multiple of the tick, half up,
 *   written with the tick's decimal places.
 * - Otherwise (Hyperliquid perpetuals): at most five significant figures, never
 *   rounding the integer part, then at most `6 - szDecimals` decimal places,
 *   half up.
 *
 * Null for a price that is not a plain positive decimal or that rounds to zero.
 */
public fun normalizedOrderPrice(market: Market, price: String): String? =
    normalizedOrderPrice(market.szDecimals, market.tickSize, price)

internal fun normalizedOrderPrice(szDecimals: Int, tickSize: String?, price: String): String? {
    val value = price.trim()
    if (!ORDER_PRICE_FORMAT.matches(value)) return null
    val p = BigDecimal(value)
    if (p.signum() <= 0) return null
    fun text(d: BigDecimal) = d.stripTrailingZeros().toPlainString()
    if (!tickSize.isNullOrEmpty()) {
        if (!ORDER_PRICE_FORMAT.matches(tickSize.trim())) return null
        val tick = BigDecimal(tickSize.trim())
        if (tick.signum() <= 0) return null
        val out = p.divide(tick, 0, RoundingMode.HALF_UP).multiply(tick)
        return if (out.signum() > 0) text(out) else null
    }
    val integer = value.substringBefore('.').trimStart('0')
    val fraction = value.substringAfter('.', "")
    var decimals = if (integer.isEmpty()) fraction.takeWhile { it == '0' }.length + 5 else maxOf(0, 5 - integer.length)
    decimals = maxOf(0, minOf(decimals, 6 - szDecimals))
    val out = p.setScale(decimals, RoundingMode.HALF_UP)
    return if (out.signum() > 0) text(out) else null
}
