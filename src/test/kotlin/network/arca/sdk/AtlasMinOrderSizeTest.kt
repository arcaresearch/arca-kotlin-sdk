package network.arca.sdk

import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.Market
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The minimum order size respects a market's own minimum quantity (an ATLAS
 * market's `minOrderSize`, one lot), for every order; a market without one
 * (Hyperliquid) is unchanged.
 */
class AtlasMinOrderSizeTest {
    private fun market(json: String) = arcaJson.decodeFromString(Market.serializer(), json)

    @Test
    fun theVenuesMinimumQuantityIsTheFloor() {
        val arca = Arca(token = "e30.eyJyZWFsbUlkIjoicmxtX3Rlc3QifQ.sig", baseUrl = "http://localhost:1")
        val atlas = market("""{"name":"gll:4294967297","symbol":"BTC","exchange":"gll","index":0,"szDecimals":4,"maxLeverage":40,"onlyIsolated":false,"minOrderNotionalUsd":10,"minOrderSize":"0.0005"}""")
        val hl = market("""{"name":"hl:0:BTC","symbol":"BTC","exchange":"hl","index":0,"szDecimals":4,"maxLeverage":40,"onlyIsolated":false,"minOrderNotionalUsd":10}""")
        assertEquals("0.0005", arca.getMinOrderSize(atlas, 60000.0).minSize)
        assertEquals("0.0005", arca.getMinOrderSize(atlas, 60000.0, reduceOnly = true).minSize)
        assertEquals("0.0002", arca.getMinOrderSize(hl, 60000.0).minSize)
        assertEquals("0.0001", arca.getMinOrderSize(hl, 60000.0, reduceOnly = true).minSize)
    }
}
