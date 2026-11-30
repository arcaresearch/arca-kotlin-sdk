package network.arca.sdk

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import network.arca.sdk.internal.arcaJson
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * An ATLAS account updates through the unchanged `watchExchangeState`, from the
 * same `exchange.updated` push a Hyperliquid account gets: the whole state
 * inline, with `pendingIntents`, so no REST read follows. The same client code
 * runs on a Hyperliquid state and on the ATLAS fixture
 * (sdk/testdata/atlas-exchange-reads/state.json, written by the platform's
 * route code) and must give the same app-visible result.
 */
class AtlasLiveUpdateTest {
    private data class Seen(val positionSizes: List<String>, val orderCount: Int, val equity: String, val restReads: Int)

    private val hyperliquidState = """
        {"account":{"id":"0x00000000000000000000000000000000000000b1","realmId":"rlm_test","name":"main","createdAt":"2026-11-30T09:00:00Z","updatedAt":"2026-11-30T09:00:00Z"},
         "marginSummary":{"equity":"41.5","initialMarginUsed":"11.8","maintenanceMarginRequired":"5.9","availableToWithdraw":"30","totalNtlPos":"1180","totalUnrealizedPnl":"1.5","totalRawUsd":"40"},
         "positions":[{"id":"pos_1","market":"hl:0:BTC","side":"long","size":"0.02","entryPrice":"59000","leverage":10,"marginUsed":"11.8","marginMode":"cross","updatedAt":"2026-11-30T09:00:00Z"}],
         "openOrders":[
           {"id":"1","market":"hl:0:BTC","side":"buy","orderType":"LIMIT","price":"60000","size":"0.01","filledSize":"0","status":"OPEN","reduceOnly":false,"timeInForce":"GTC","leverage":10},
           {"id":"2","market":"hl:0:BTC","side":"sell","orderType":"LIMIT","price":"62000","size":"0.01","filledSize":"0","status":"OPEN","reduceOnly":false,"timeInForce":"ALO","leverage":10}],
         "pendingIntents":[],"observedAt":"2026-11-30T09:00:02Z"}
    """.trimIndent()

    private fun atlasState(): String {
        val file = File("../testdata/atlas-exchange-reads/state.json")
        assumeTrue(file.isFile, "fixtures not present at ${file.absolutePath}")
        return arcaJson.parseToJsonElement(file.readText()).jsonObject["data"].toString()
    }

    /** The push: the position grew and the second order is gone, read later. */
    private fun pushed(state: String, withIntents: Boolean = true): String {
        val o = arcaJson.parseToJsonElement(state).jsonObject.toMutableMap()
        val positions = o["positions"]!!.jsonArray.map { it.jsonObject }.toMutableList()
        positions[0] = JsonObject(positions[0].toMutableMap().apply { put("size", JsonPrimitive("0.03")) })
        o["positions"] = JsonArray(positions)
        o["openOrders"] = JsonArray(o["openOrders"]!!.jsonArray.take(1))
        o["observedAt"] = JsonPrimitive("2026-11-30T09:00:09Z")
        if (!withIntents) o.remove("pendingIntents")
        return JsonObject(o).toString()
    }

    private fun run(initial: String, withIntents: Boolean = true): Seen = runBlocking {
        val dispatcher = LiveDispatcher(initial)
        val server = MockWebServer().apply { this.dispatcher = dispatcher; start() }
        try {
            val arca = Arca(token = fakeJwt(), baseUrl = server.url("/").toString().trimEnd('/'))
            val stream = arca.watchExchangeState(objectId = "obj_1")
            val seen = async { withTimeoutOrNull(2_000) { stream.exchangeState.first { it?.positions?.firstOrNull()?.size == "0.03" } } }
            delay(150)
            arca.ws.injectMessage("""{"type":"exchange.updated","entityId":"obj_1","entityPath":"/exchanges/main","exchangeState":${pushed(initial, withIntents)}}""")
            val state = if (withIntents) {
                seen.await()
            } else {
                // Not taken as the whole state: the watcher reads REST again and shows that read.
                seen.cancel()
                withTimeout(2_000) { while (dispatcher.reads < 2) delay(20) }
                stream.exchangeState.value
            }
            assertNotNull(state, "the push was never applied")
            val out = Seen(state!!.positions.map { it.size }, state.openOrders.size, state.marginSummary.equity, dispatcher.reads)
            stream.stop()
            out
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun anAtlasAccountUpdatesFromThePushLikeAHyperliquidAccount() {
        val hyperliquid = run(hyperliquidState)
        val atlas = run(atlasState())
        assertEquals(Seen(listOf("0.03"), 1, "41.5", 1), hyperliquid)
        assertEquals(hyperliquid, atlas)
    }

    /** Without `pendingIntents` the SDK does not take the inline state as the whole state and reads REST again. */
    @Test
    fun aPushWithoutPendingIntentsCostsARestRead() {
        assertEquals(2, run(atlasState(), withIntents = false).restReads)
    }

    /** The estimate reaches the app through the unchanged watcher once the tiers load. */
    @Test
    fun theWatcherFillsTheLiquidationEstimateForAnAtlasAccount() = runBlocking {
        val file = File("../testdata/atlas-exchange-reads/state-with-figures.json")
        assumeTrue(file.isFile, "fixtures not present")
        val state = arcaJson.parseToJsonElement(file.readText()).jsonObject["data"].toString()
        val server = MockWebServer().apply { dispatcher = LiveDispatcher(state); start() }
        try {
            val arca = Arca(token = fakeJwt(), baseUrl = server.url("/").toString().trimEnd('/'))
            val stream = arca.watchExchangeState(objectId = "obj_1")
            val filled = withTimeoutOrNull(3_000) { stream.exchangeState.first { it?.positions?.firstOrNull()?.liquidationPrice != null } }
            assertNotNull(filled, "the estimate never reached the watcher")
            assertEquals(60000 - 45 / (0.02 * (1 - 0.0125)), filled!!.positions[0].liquidationPrice!!.toDouble(), 1e-6)
            stream.stop()
        } finally {
            server.shutdown()
        }
    }

    private fun fakeJwt(): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray()) + "." +
            enc.encodeToString("""{"realmId":"rlm_test","sub":"usr_test"}""".toByteArray()) + ".fakesig"
    }
}

private class LiveDispatcher(state: String) : Dispatcher() {
    private val count = AtomicInteger(0)
    private val stateBody = """{"success":true,"data":$state}"""
    val reads: Int get() = count.get()

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = (request.path ?: "").substringBefore("?")
        return when {
            path.endsWith("/exchange/state") -> { count.incrementAndGet(); json(stateBody) }
            path.endsWith("/exchange/market/meta") -> json(
                """{"success":true,"data":{"universe":[{"name":"gll:4294967297","symbol":"BTC","exchange":"gll","index":0,"szDecimals":5,"maxLeverage":40,"onlyIsolated":false,"takerFeeRate":"0.00045","marginTiers":[{"notionalCapUsd":5000000,"imrBps":250,"mmrBps":125},{"imrBps":500,"mmrBps":250}]}]}}""",
            )
            path.endsWith("/objects/obj_1") -> json(
                """{"success":true,"data":{"object":{"id":"obj_1","realmId":"rlm_test","path":"/exchanges/main","type":"exchange","denomination":"USD","status":"active","metadata":null,"deletedAt":null,"systemOwned":false,"createdAt":"2026-11-30T09:00:00Z","updatedAt":"2026-11-30T09:00:00Z"},"operations":[],"events":[],"deltas":[],"balances":[]}}""",
            )
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun json(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
}
