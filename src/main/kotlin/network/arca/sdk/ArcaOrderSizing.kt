package network.arca.sdk

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Freeze a reduction using canonical market metadata, never inferred venue precision.
 *
 * A partial reduction (`fraction` below 1) is rounded down to the market's lot. A full
 * reduction (`fraction` of 1) returns `size` itself, unrounded: a position can hold a part
 * finer than the lot (a paper-venue liquidation remnant), and a close rounded down would
 * leave that part open with no order able to remove it. Submit a full reduction as a
 * reduce-only order.
 */
public suspend fun Arca.normalizedReductionSize(market: String, size: String, fraction: String): String {
    val metadata = market(market) ?: throw IllegalArgumentException("Market metadata unavailable")
    require(metadata.name == market) { "Market identity mismatch" }
    return normalizedReductionSize(size, fraction, metadata.szDecimals)
}

internal fun normalizedReductionSize(size: String, fraction: String, decimals: Int): String {
    val decimal = Regex("^[0-9]+(?:\\.[0-9]+)?$")
    require(decimal.matches(size) && decimal.matches(fraction) && decimals in 0..18) { "Invalid reduction quantity" }
    val quantity = BigDecimal(size)
    val part = BigDecimal(fraction)
    require(quantity.signum() > 0 && part.signum() > 0 && part <= BigDecimal.ONE) { "Invalid reduction quantity" }
    if (part.compareTo(BigDecimal.ONE) == 0) return quantity.stripTrailingZeros().toPlainString()
    val rounded = quantity.multiply(part).setScale(decimals, RoundingMode.DOWN)
    require(rounded.signum() > 0) { "Reduction below market lot" }
    return rounded.stripTrailingZeros().toPlainString()
}
