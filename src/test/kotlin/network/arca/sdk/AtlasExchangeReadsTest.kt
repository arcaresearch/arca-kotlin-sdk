package network.arca.sdk

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.jsonObject
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.ExchangeState
import network.arca.sdk.models.OrderListResponse
import network.arca.sdk.models.OrderSide
import network.arca.sdk.models.OrderStatus
import network.arca.sdk.models.OrderType
import network.arca.sdk.models.PositionListResponse
import network.arca.sdk.models.SimOrder
import network.arca.sdk.models.TimeInForce
import network.arca.sdk.models.revalued
import network.arca.sdk.models.withoutCrossOnlyMarginsForAtlas
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.math.BigDecimal

/**
 * An ATLAS trading account's three reads (`stateSource == "atlas_records"`),
 * written by the platform's own route code
 * (sdk/testdata/atlas-exchange-reads/regenerate.sh) and shared with the Go,
 * TypeScript and Swift SDKs. Arca leaves out every figure it has no record of;
 * before this, the decode of the state and positions failed.
 */
class AtlasExchangeReadsTest {
    private val fixturesDirectory = File("../testdata/atlas-exchange-reads")

    private fun <T> data(name: String, serializer: KSerializer<T>): T {
        val file = File(fixturesDirectory, "$name.json")
        assumeTrue(file.isFile, "fixtures not present at ${file.absolutePath}")
        val data = arcaJson.parseToJsonElement(file.readText()).jsonObject["data"]!!
        return arcaJson.decodeFromJsonElement(serializer, data)
    }

    @Test
    fun theStateDecodesWithTheFiguresArcaHasNoRecordOfLeftOut() {
        val state = data("state", ExchangeState.serializer())
        assertEquals("atlas_records", state.stateSource)
        assertEquals("", state.account.name)
        assertEquals("41.5", state.marginSummary.equity)
        assertEquals("30", state.marginSummary.availableToWithdraw)
        assertEquals("", state.marginSummary.initialMarginUsed)
        assertEquals("", state.marginSummary.totalUnrealizedPnl)
        assertEquals("gll:4294967297", state.positions[0].market)
        assertEquals("", state.positions[0].marginUsed)
        assertNull(state.positions[0].unrealizedPnl)
        assertNull(state.openOrders[0].createdAt)
        assertNull(state.openOrders[0].avgFillPrice)
    }

    @Test
    fun anAccountTheVenueHasNotConfirmedDecodes() {
        val state = data("state-awaiting-account", ExchangeState.serializer())
        assertEquals("", state.account.id.value)
        assertEquals("", state.marginSummary.equity)
        assertTrue(state.positions.isEmpty())
    }

    @Test
    fun ordersSayWhetherTheyWerePlacedOutsideArca() {
        val orders = data("orders", OrderListResponse.serializer()).orders
        assertEquals(listOf(false, true), orders.map { it.placedOutsideArca })
        assertEquals(listOf(OrderStatus.OPEN, OrderStatus.PENDING), orders.map { it.status })
        assertEquals(listOf(TimeInForce.GTC, TimeInForce.ALO), orders.map { it.timeInForce })
        assertEquals(listOf(OrderType.LIMIT, OrderType.LIMIT), orders.map { it.orderType })
        assertEquals(listOf(OrderSide.BUY, OrderSide.SELL), orders.map { it.side })
        assertEquals(listOf(null, "accepted"), orders.map { it.venueStatus })
        assertTrue(orders[1].venueTimeInForce != null)
        val state = data("state", ExchangeState.serializer())
        assertEquals(listOf(null, "accepted"), state.openOrders.map { it.venueStatus })
        val positions = data("positions", PositionListResponse.serializer()).positions
        assertEquals("59000", positions[0].entryPrice)
    }

    /** Re-marking keeps the served summary: recomputing would show all equity as withdrawable. */
    @Test
    fun revaluationRemarksTotalsAndKeepsTheVenueFigures() {
        val state = data("state-with-figures", ExchangeState.serializer())
        val got = state.revalued(mapOf("gll:4294967297" to "61000"))
        assertEquals(0, BigDecimal("40").compareTo(BigDecimal(got.positions[0].unrealizedPnl)))
        assertNull(got.positions[0].returnOnEquity)
        assertEquals(0, BigDecimal("40").compareTo(BigDecimal(got.marginSummary.totalUnrealizedPnl)))
        assertEquals(0, BigDecimal("80").compareTo(BigDecimal(got.marginSummary.equity)))
        assertEquals(0, BigDecimal("1220").compareTo(BigDecimal(got.marginSummary.totalNtlPos)))
        assertEquals(state.marginSummary.copy(totalUnrealizedPnl = "", totalNtlPos = "", equity = ""), got.marginSummary.copy(totalUnrealizedPnl = "", totalNtlPos = "", equity = ""))
        // The cross summary is the whole account (every position cross) and is re-marked the same way.
        assertEquals(0, BigDecimal("80").compareTo(BigDecimal(got.crossMarginSummary!!.equity)))
        assertEquals("30.54", got.crossMarginSummary!!.initialMarginUsed)
    }

    /** The cross summary is the cross book: an isolated position's P&L stays out of it. */
    @Test
    fun theCrossSummaryIsRemarkedFromTheCrossPositionsOnly() {
        val state = data("state-with-figures", ExchangeState.serializer())
        val isolated = state.positions[0].copy(id = SimPositionId("pos_2"), market = "gll:4294967298",
            marginMode = network.arca.sdk.models.MarginMode.ISOLATED, isolatedMargin = "50", unrealizedPnl = "7")
        val got = state.copy(positions = state.positions + isolated).revalued(mapOf("gll:4294967297" to "61000"))
        assertEquals(0, BigDecimal("80").compareTo(BigDecimal(got.crossMarginSummary!!.equity)))
        assertEquals(0, BigDecimal("40").compareTo(BigDecimal(got.crossMarginSummary!!.totalUnrealizedPnl)))
    }

    private val markets = arcaJson.decodeFromString(
        kotlinx.serialization.builtins.ListSerializer(network.arca.sdk.models.Market.serializer()),
        """[{"name":"gll:4294967297","symbol":"BTC","exchange":"gll","index":0,"szDecimals":5,"maxLeverage":40,"onlyIsolated":false,"takerFeeRate":"0.00045","marginTiers":[{"notionalCapUsd":5000000,"imrBps":250,"mmrBps":125},{"imrBps":500,"mmrBps":250}]}]""",
    ).associateBy { it.name }

    /**
     * Check 1: at the state's own mark the tiered maintenance reproduces the served
     * maintenanceMarginRequired and the buffer equals the ledger's (cross USDT + open
     * P&L - maintenance), one computation at the same marks; the venue's
     * maintenanceBuffer is not the reference. The estimate moves with the mark.
     */
    @Test
    fun theLiquidationEstimateEqualsTheLedgerBufferAndMovesWithTheMark() {
        val state = data("state-with-figures", ExchangeState.serializer())
        val p = state.positions[0]
        val mark = p.entryPrice.toDouble() + p.unrealizedPnl!!.toDouble() / p.size.toDouble()
        val mm = p.size.toDouble() * mark * 0.0125
        assertEquals(state.marginSummary.maintenanceMarginRequired.toDouble(), mm, 1e-9)
        val cash = state.marginSummary.crossUsdtQuantity!!.toDouble()
        val buffer = cash + p.size.toDouble() * (mark - p.entryPrice.toDouble()) - mm
        val ledger = cash + state.marginSummary.totalUnrealizedPnl.toDouble() - state.marginSummary.maintenanceMarginRequired.toDouble()
        assertEquals(ledger, buffer, 1e-9)
        val atReading = state.withLiquidationEstimates(markets)
        assertEquals(60000 - 45 / (0.02 * (1 - 0.0125)), atReading.positions[0].liquidationPrice!!.toDouble(), 1e-6)
        val mids = mapOf("gll:4294967297" to "61000")
        val moved = state.revalued(mids).withLiquidationEstimates(markets, mids)
        val b61 = 40 + 0.02 * 2000 - 0.02 * 61000 * 0.0125
        assertEquals(61000 - b61 / (0.02 * (1 - 0.0125)), moved.positions[0].liquidationPrice!!.toDouble(), 1e-6)
        assertNull(state.positions[0].liquidationPrice)
    }

    /**
     * Arca serves an ATLAS account's cross summary when every position is known to be
     * cross. With positions and none (an isolated position, or one whose mode no reading
     * has given) the margins become unknown; a state with the cross summary, one with no
     * positions, and a Hyperliquid state keep them.
     */
    @Test
    fun marginsAreUnknownOnAnAtlasStateWithPositionsAndNoCrossSummary() {
        val withCross = data("state-with-figures", ExchangeState.serializer())
        assertNotNull(withCross.crossMarginSummary)
        assertEquals("30.54", withCross.withoutCrossOnlyMarginsForAtlas().marginSummary.initialMarginUsed)
        val state = withCross.copy(crossMarginSummary = null)
        assertEquals("", state.withoutCrossOnlyMarginsForAtlas().marginSummary.initialMarginUsed)
        assertEquals("30.54", state.copy(positions = emptyList()).withoutCrossOnlyMarginsForAtlas().marginSummary.initialMarginUsed)
        val isolated = state.copy(positions = listOf(state.positions[0].copy(marginMode = network.arca.sdk.models.MarginMode.ISOLATED)))
        val got = isolated.withoutCrossOnlyMarginsForAtlas()
        assertEquals("", got.marginSummary.initialMarginUsed)
        assertEquals("", got.marginSummary.maintenanceMarginRequired)
        assertEquals("60", got.marginSummary.equity)
        assertEquals("45", got.marginSummary.maintenanceBuffer)
        assertEquals("30.54", isolated.copy(stateSource = null).withoutCrossOnlyMarginsForAtlas().marginSummary.initialMarginUsed)
    }

    @Test
    fun theEstimateIsAbsentWithoutItsInputs() {
        assertNull(data("state", ExchangeState.serializer()).withLiquidationEstimates(markets, mapOf("gll:4294967297" to "61000")).positions[0].liquidationPrice)
        assertNull(data("state-with-figures", ExchangeState.serializer()).withLiquidationEstimates(emptyMap()).positions[0].liquidationPrice)
    }

    @Test
    fun otherVenuesOrdersCarryNoPlacedOutsideArca() {
        val json = """{"id":"o","market":"hl:0:BTC","side":"buy","orderType":"LIMIT","size":"1","filledSize":"0","status":"OPEN","reduceOnly":false,"timeInForce":"GTC","leverage":1}"""
        assertNull(arcaJson.decodeFromString(SimOrder.serializer(), json).placedOutsideArca)
    }
}
