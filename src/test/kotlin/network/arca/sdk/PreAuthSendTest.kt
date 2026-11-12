package network.arca.sdk

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.ConnectionStatus
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.util.Collections

/**
 * Regression for Gobi Android's home equity chart timing out (2026-11-12).
 *
 * `watchPnlChart` calls `watchPath` first. On a socket that was still
 * connecting, the `watch` frame went out at once, while the `auth` frame
 * waits for a token fetch, so the server could read `watch` first. It answers
 * a pre-auth `watch` with "not authenticated" and no requestId, which the SDK
 * reads as a dead connection: it cancelled the socket and backed off before
 * reconnecting, and the chart's aggregation watch ran out its budget waiting.
 * Production saw ~860 such Android connections a day, most dead within 2 s.
 * `watch_chart_history` and `subscribe_events` had the same shape. Each is
 * replayed after auth, so it must wait for auth instead.
 */
class PreAuthSendTest {

    private val managers = Collections.synchronizedList(mutableListOf<WebSocketManager>())

    @AfterEach
    fun tearDown() {
        synchronized(managers) { managers.toList() }.forEach { runCatching { it.shutdown() } }
    }

    @Test
    fun watchPathOnAConnectingSocketWaitsForAuth() = runBlocking {
        val (ws, factory) = manager()

        // No socket yet: watchPath opens one, as watchPnlChart's first call does.
        ws.watchPath(PATH)
        assertEquals(listOf("auth"), factory[0].actions(), "a path watch must not reach the server before auth")

        factory[0].deliver(AUTHENTICATED)
        assertEquals(listOf("auth", "watch"), factory[0].actions())
        assertEquals(PATH, factory[0].lastFrame("watch").string("path"))
        delay(50)
        assertFalse(factory[0].canceled)
        assertEquals(ConnectionStatus.CONNECTED, ws.status)
    }

    @Test
    fun watchPathOnAnAuthenticatedSocketSendsAtOnce() = runBlocking {
        val (ws, factory) = manager()
        ws.connect()
        factory[0].deliver(AUTHENTICATED)

        ws.watchPath(PATH)
        assertEquals(PATH, factory[0].lastFrame("watch").string("path"))
    }

    @Test
    fun watchChartHistoryOnAConnectingSocketWaitsForAuth() = runBlocking {
        val (ws, factory) = manager()

        val watchId = ws.watchChartHistory(PATH)
        assertEquals(listOf("auth"), factory[0].actions(), "a chart history watch must not reach the server before auth")

        factory[0].deliver(AUTHENTICATED)
        val frame = factory[0].lastFrame("watch_chart_history")
        assertEquals(watchId, frame.string("watchId"))
        assertEquals(1, factory[0].actions().count { it == "watch_chart_history" })
    }

    @Test
    fun eventTypesOnAConnectingSocketWaitForAuth() = runBlocking {
        val (ws, factory) = manager()

        ws.acquireEventTypes(listOf("fill.recorded"))
        assertEquals(listOf("auth"), factory[0].actions())

        factory[0].deliver(AUTHENTICATED)
        assertEquals(1, factory[0].actions().count { it == "subscribe_events" })
    }

    // MARK: - Harness

    private fun manager(): Pair<WebSocketManager, FakeSocketFactory> {
        val factory = FakeSocketFactory()
        val ws = WebSocketManager(
            baseUrl = "http://localhost:3052",
            token = "test",
            realmId = "rlm_test",
            httpClient = OkHttpClient(),
            log = ArcaLogger.disabled,
            connectionLifetimeMs = 0,
            socketFactory = factory,
        )
        managers.add(ws)
        return ws to factory
    }

    private fun FakeWebSocket.lastFrame(action: String): JsonObject =
        sent.map { arcaJson.parseToJsonElement(it).jsonObject }
            .last { it["action"]?.jsonPrimitive?.content == action }

    private fun JsonObject.string(key: String): String = this[key]?.jsonPrimitive?.content ?: ""

    private companion object {
        const val AUTHENTICATED = """{"type":"authenticated"}"""
        const val PATH = "/users/u1/exchange"
    }
}
