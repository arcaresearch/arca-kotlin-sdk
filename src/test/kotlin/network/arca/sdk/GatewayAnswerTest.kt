package network.arca.sdk

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.Operation
import network.arca.sdk.models.PaymentLinkType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the client does with an answer of 502, 503 or 504. A read is asked
 * again. A mutation may have been carried out although its answer was lost, so
 * it is sent again only with an operation path, and never after an answer that
 * carries an error code.
 */
class GatewayAnswerTest {

    @Serializable
    data class Probe(val ok: Boolean)

    private val page = "<html>Bad gateway</html>"
    private val coded =
        """{"success":false,"error":{"code":"SERVICE_UNAVAILABLE","message":"try later","errorId":"err_1"}}"""

    private lateinit var server: MockWebServer
    private lateinit var arca: Arca
    private val sent = CopyOnWriteArrayList<Pair<String, String>>()

    @Volatile
    private var answer = MockResponse()

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                sent += (request.method ?: "") to request.body.readUtf8()
                return answer
            }
        }
        server.start()
        arca = Arca(token = "test", realmId = "rlm_test", baseUrl = server.url("/").toString())
    }

    @AfterEach
    fun tearDown() {
        arca.close()
        server.shutdown()
    }

    private fun failureOf(status: Int, body: String, call: suspend () -> Any): Throwable? {
        sent.clear()
        answer = MockResponse().setResponseCode(status).setBody(body)
        return runCatching { runBlocking { call() } }.exceptionOrNull()
    }

    private fun assertCode(error: Throwable?, what: String) {
        val unknown = error as? ArcaException.Unknown
        assertTrue(unknown != null, "$what: the error lost its code: $error")
        assertEquals("SERVICE_UNAVAILABLE", unknown!!.code, what)
        assertEquals("err_1", unknown.errorId, what)
        assertTrue(unknown.message!!.contains("try later"), what)
    }

    @Test
    fun aReadIsAskedAgainAndKeepsItsCode() {
        val error = failureOf(503, coded) { arca.client.get<Probe>("/probe") }
        assertEquals(listOf("GET", "GET", "GET"), sent.map { it.first })
        assertCode(error, "read")
    }

    @Test
    fun aMutationWithoutAnOperationPathIsSentOnce() {
        val calls: Map<String, suspend () -> Any> = mapOf(
            "isolated margin" to { arca.updateIsolatedMargin("obj_1", "hl:0:BTC", "10") },
            "payment link" to { arca.createPaymentLink(PaymentLinkType.DEPOSIT, "/a", "10").submitted() },
            "fund" to { arca.fundAccount("/a", "10").submitted() },
            "defund" to { arca.defundAccount("/a", "10").submitted() },
            "empty path" to { arca.transfer(path = "", from = "/a", to = "/b", amount = "10").submitted() },
            "delete object" to { arca.ensureDeleted("/a", sweepTo = "/b").submitted() },
            "post" to { arca.client.post<Probe>("/probe", body = JsonObject(emptyMap())) },
            "patch" to { arca.client.patch<Probe>("/probe", body = JsonObject(emptyMap())) },
            "put" to { arca.client.put<Probe>("/probe", body = JsonObject(emptyMap())) },
            "delete" to { arca.client.delete<Probe>("/probe") },
        )
        for ((name, call) in calls) {
            for (status in listOf(502, 503, 504)) {
                val error = failureOf(status, page, call)
                assertEquals(1, sent.size, "$name was sent again after $status")
                assertEquals(status, (error as? ArcaException.NonJsonResponse)?.statusCode, "$name: $error")
            }
            val error = failureOf(503, coded, call)
            assertEquals(1, sent.size, "$name was sent again")
            assertCode(error, name)
        }
    }

    @Test
    fun anOperationPathAllowsASecondRequestOnlyWithoutAnErrorCode() {
        val calls: Map<String, suspend () -> Any> = mapOf(
            "transfer" to { arca.transfer(path = "/op/1", from = "/a", to = "/b", amount = "10").submitted() },
            "fund" to { arca.fundAccount("/a", "10", path = "/op/2").submitted() },
            "cancel" to { arca.cancelOrder(path = "/op/3", objectId = "obj_1", orderId = "1").submitted() },
            "resize" to { arca.modifyOrder(path = "/op/4", objectId = "obj_1", orderId = "1", newSize = "2").submitted() },
        )
        for ((name, call) in calls) {
            failureOf(502, page, call)
            assertEquals(3, sent.size, "$name: the server recognises the path")
            assertEquals(1, sent.toSet().size, "$name: a repeated request is the same request")

            val error = failureOf(503, coded, call)
            assertEquals(1, sent.size, "$name: an answer with a code stands")
            assertCode(error, name)
        }
    }

    /** JSON that is not Arca's error form, as something in front of Arca may send. */
    @Test
    fun anAnswerInJsonThatIsNotArcasHasNoErrorCode() {
        val foreign = listOf("""{"message":"upstream error"}""", """{"error":"upstream error"}""", "[]")
        for (body in foreign) {
            val once = failureOf(503, body) { arca.updateIsolatedMargin("obj_1", "hl:0:BTC", "10") }
            assertEquals(1, sent.size, "$body: a mutation without a path was sent again")
            assertEquals("HTTP_503", (once as? ArcaException.Unknown)?.code, "$body: $once")

            val repeated = failureOf(503, body) {
                arca.transfer(path = "/op/1", from = "/a", to = "/b", amount = "10").submitted()
            }
            assertEquals(3, sent.size, "$body: the server recognises the path")
            assertEquals("HTTP_503", (repeated as? ArcaException.Unknown)?.code, "$body: $repeated")
        }
    }

    /** OkHttp resends by itself when a connection kept from an earlier request ends under the next one. */
    @Test
    fun aMutationWithoutAnOperationPathIsSentOnceWhenAKeptConnectionEnds() {
        val calls: Map<String, suspend () -> Any> = mapOf(
            "isolated margin" to { arca.updateIsolatedMargin("obj_1", "hl:0:BTC", "10") },
            "fund" to { arca.fundAccount("/a", "10").submitted() },
            "delete" to { arca.client.delete<Probe>("/probe") },
        )
        for ((name, call) in calls) {
            answer = MockResponse().setBody("""{"success":true,"data":{"ok":true}}""")
            runBlocking { arca.client.get<Probe>("/probe") }
            sent.clear()
            answer = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            val error = runCatching { runBlocking { call() } }.exceptionOrNull()
            assertTrue(error is ArcaException.Network, "$name: $error")
            assertEquals(1, sent.size, "$name was sent again")
        }
    }

    @Test
    fun aFailedOperationIsDescribedByItsFailureMessage() {
        fun described(failureMessage: String): String? = ArcaException.OperationFailed(
            arcaJson.decodeFromString(
                Operation.serializer(),
                """{"id":"opr_1","realmId":"rlm_1","path":"/op/1","type":"transfer","state":"failed",
                "outcome":"{\"error\":\"internal words\"}","failureMessage":$failureMessage,
                "createdAt":"2027-01-01T00:00:00.000000Z","updatedAt":"2027-01-01T00:00:00.000000Z"}""",
            ),
        ).message
        assertEquals("There is not enough money in this account.", described("\"There is not enough money in this account.\""))
        assertEquals("This operation could not be completed.", described("null"))
        assertEquals("This operation could not be completed.", described("\"\""))
    }
}
