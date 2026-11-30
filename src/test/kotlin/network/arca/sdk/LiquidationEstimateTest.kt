package network.arca.sdk

import kotlinx.serialization.Serializable
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.PositionSide
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Shared with the Go, TypeScript and Swift SDKs; expected values from an
 * independent reference (sdk/testdata/liquidation-estimate/reference.py).
 */
class LiquidationEstimateTest {
    @Serializable
    private data class Case(
        val name: String,
        val side: PositionSide,
        val marginMode: String,
        val size: String,
        val mark: String,
        val marginTiers: List<MaintenanceMarginTier>,
        val crossBuffer: String? = null,
        val entryPrice: String? = null,
        val isolatedMargin: String? = null,
        val feeReserveRate: String? = null,
        val expected: String? = null,
    )

    @Serializable
    private data class Vectors(val tolerance: Double, val cases: List<Case>)

    @Test
    fun matchesTheSharedVectors() {
        val file = File("../testdata/liquidation-estimate/vectors.json")
        assumeTrue(file.isFile, "vectors not present at ${file.absolutePath}")
        val vectors = arcaJson.decodeFromString(Vectors.serializer(), file.readText())
        assertTrue(vectors.cases.size >= 10)
        for (c in vectors.cases) {
            val got = estimateLiquidationPrice(
                LiquidationEstimateInput(c.side, c.marginMode, c.size, c.mark, c.marginTiers, c.crossBuffer, c.entryPrice, c.isolatedMargin, c.feeReserveRate),
            )
            val expected = c.expected?.toDouble()
            if (expected == null) {
                assertNull(got, c.name)
                continue
            }
            assertNotNull(got, c.name)
            assertTrue(abs(got!! - expected) <= vectors.tolerance * max(1.0, abs(expected)), "${c.name}: $got vs $expected")
        }
    }
}
