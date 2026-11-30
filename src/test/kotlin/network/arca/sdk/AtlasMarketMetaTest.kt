package network.arca.sdk

import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.PositionSide
import network.arca.sdk.models.SimMetaResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * An ATLAS market's metadata carries the venue's own order and margin rules
 * (platform-go's TestEnrichMetaWithDisplayInfo_KeepsAVenuesOwnMinimumNotional is
 * the source of this document); a Hyperliquid market carries none. The decoded
 * tiers feed the estimate as they are.
 */
class AtlasMarketMetaTest {
    @Test
    fun theAtlasMarketCarriesTheVenuesRulesAndTheTiersFeedTheEstimate() {
        val meta = arcaJson.decodeFromString(SimMetaResponse.serializer(), """{"universe":[{"name":"hl:0:BTC","symbol":"BTC","exchange":"hl","index":0,"szDecimals":5,"maxLeverage":40,"onlyIsolated":false,"minOrderNotionalUsd":10},{"name":"gll:4294967297","symbol":"BTC","exchange":"gll","index":0,"szDecimals":5,"maxLeverage":40,"onlyIsolated":false,"minOrderNotionalUsd":25,"tickSize":"1","minOrderSize":"0.00001","takerFeeRate":"0.00045","marginTiers":[{"notionalCapUsd":5000000,"imrBps":250,"mmrBps":125}]}]}""")
        val hl = meta.universe[0]
        val atlas = meta.universe[1]
        assertNull(hl.tickSize); assertNull(hl.minOrderSize); assertNull(hl.marginTiers); assertNull(hl.takerFeeRate)
        assertEquals("1", atlas.tickSize)
        assertEquals("0.00001", atlas.minOrderSize)
        assertEquals("0.00045", atlas.takerFeeRate)
        assertEquals(25.0, atlas.minOrderNotionalUsd)
        assertEquals(listOf(MaintenanceMarginTier(5_000_000, 250, 125)), atlas.marginTiers)
        val price = estimateLiquidationPrice(LiquidationEstimateInput(PositionSide.LONG, "cross", "0.02", "60000", atlas.marginTiers!!, crossBuffer = "300"))!!
        assertEquals(44810.1266, price, 0.001)
    }
}
