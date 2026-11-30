package network.arca.sdk

import kotlinx.serialization.json.jsonObject
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.ExchangeState
import network.arca.sdk.models.OrderBreakdownAccountContext
import network.arca.sdk.models.OrderBreakdownAmountType
import network.arca.sdk.models.OrderBreakdownOptions
import network.arca.sdk.models.OrderSide
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The ticket's liquidation estimate for a drafted order. The same client code
 * (the max-size derivation, then `orderBreakdown` with its maintenance rate)
 * runs on a Hyperliquid state and on the ATLAS fixture: a Hyperliquid account
 * keeps its estimate; an ATLAS account, whose venue rate Arca does not serve
 * yet, gets none rather than one from an invented 3% rate.
 */
class AtlasTicketLiquidationTest {
    private val hyperliquid = arcaJson.decodeFromString(
        ExchangeState.serializer(),
        """
        {"account":{"id":"0xb1","realmId":"rlm_test","name":"main","createdAt":"","updatedAt":""},
         "marginSummary":{"equity":"41.5","initialMarginUsed":"11.8","maintenanceMarginRequired":"5.9","availableToWithdraw":"30","totalNtlPos":"1180","totalUnrealizedPnl":"1.5","totalRawUsd":"40"},
         "positions":[{"id":"pos_1","market":"hl:0:BTC","side":"long","size":"0.02","entryPrice":"59000","leverage":10,"marginUsed":"11.8","marginMode":"cross"}],
         "openOrders":[],"pendingIntents":[]}
        """.trimIndent(),
    )

    private fun atlas(): ExchangeState {
        val file = File("../testdata/atlas-exchange-reads/state.json")
        assumeTrue(file.isFile, "fixtures not present at ${file.absolutePath}")
        return arcaJson.decodeFromJsonElement(ExchangeState.serializer(), arcaJson.parseToJsonElement(file.readText()).jsonObject["data"]!!)
    }

    private fun ticketLiquidation(state: ExchangeState): String? {
        val data = deriveActiveAssetData(state, state.positions[0].market, 61000.0, 10, OrderSide.BUY) ?: return "no data"
        return Arca.orderBreakdown(
            OrderBreakdownOptions(
                amount = "0.001", amountType = OrderBreakdownAmountType.TOKENS, leverage = 10, feeRate = "0.00045", price = "61000",
                side = OrderSide.BUY, maintenanceMarginRate = data.maintenanceMarginRate,
                accountContext = OrderBreakdownAccountContext(equity = state.marginSummary.equity, otherMaintenanceMargin = "0"),
            ),
        ).estimatedLiquidationPrice
    }

    @Test
    fun aHyperliquidTicketKeepsItsEstimateAndAnAtlasTicketShowsNone() {
        assertNotNull(ticketLiquidation(hyperliquid))
        assertNull(ticketLiquidation(atlas()))
    }

    /** An unreadable maintenance rate with no tier table is an unknown rule: no estimate, where there used to be one from zero. */
    @Test
    fun anUnreadableMaintenanceRateGivesNoEstimate() {
        val breakdown = Arca.orderBreakdown(
            OrderBreakdownOptions(
                amount = "0.001", amountType = OrderBreakdownAmountType.TOKENS, leverage = 10, feeRate = "0.00045", price = "61000",
                side = OrderSide.BUY, maintenanceMarginRate = "",
                accountContext = OrderBreakdownAccountContext(equity = "41.5", otherMaintenanceMargin = "0"),
            ),
        )
        assertNull(breakdown.estimatedLiquidationPrice)
    }
}
