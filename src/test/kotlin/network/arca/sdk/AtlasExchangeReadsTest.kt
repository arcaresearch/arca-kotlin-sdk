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
import org.junit.jupiter.api.Assertions.assertEquals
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
    fun revaluationKeepsTheServedSummary() {
        val state = data("state", ExchangeState.serializer())
        val got = state.revalued(mapOf("gll:4294967297" to "61000"))
        assertEquals(state.marginSummary, got.marginSummary)
        assertEquals(0, BigDecimal("40").compareTo(BigDecimal(got.positions[0].unrealizedPnl)))
        assertNull(got.positions[0].returnOnEquity)
    }

    @Test
    fun otherVenuesOrdersCarryNoPlacedOutsideArca() {
        val json = """{"id":"o","market":"hl:0:BTC","side":"buy","orderType":"LIMIT","size":"1","filledSize":"0","status":"OPEN","reduceOnly":false,"timeInForce":"GTC","leverage":1}"""
        assertNull(arcaJson.decodeFromString(SimOrder.serializer(), json).placedOutsideArca)
    }
}
