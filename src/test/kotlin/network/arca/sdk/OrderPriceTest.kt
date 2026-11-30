package network.arca.sdk

import kotlinx.serialization.Serializable
import network.arca.sdk.internal.arcaJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** One call rounds an order's price for both venues. Shared vectors (sdk/testdata/order-price/reference.py). */
class OrderPriceTest {
    @Serializable private data class M(val szDecimals: Int, val tickSize: String? = null)
    @Serializable private data class Case(val name: String, val market: M, val price: String, val expected: String? = null)
    @Serializable private data class Vectors(val cases: List<Case>)

    @Test
    fun matchesTheSharedVectors() {
        val file = File("../testdata/order-price/vectors.json")
        assumeTrue(file.isFile, "vectors not present")
        for (c in arcaJson.decodeFromString(Vectors.serializer(), file.readText()).cases) {
            assertEquals(c.expected, normalizedOrderPrice(c.market.szDecimals, c.market.tickSize, c.price), c.name)
        }
        val atlas = arcaJson.decodeFromString(network.arca.sdk.models.Market.serializer(), """{"name":"gll:1","symbol":"BTC","exchange":"gll","index":0,"szDecimals":5,"maxLeverage":40,"onlyIsolated":false,"tickSize":"1"}""")
        assertEquals("60001", normalizedOrderPrice(atlas, "60000.6"))
    }
}
