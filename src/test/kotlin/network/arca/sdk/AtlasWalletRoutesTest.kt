package network.arca.sdk

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import network.arca.sdk.internal.arcaJson
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * Review finding 5, 2026-11-30: apps and backends reached the mainnet ATLAS wallet, its
 * movements and the deposit route over raw HTTP; the SDK had no methods for them.
 */
class AtlasWalletRoutesTest {
    private val wallet = "0x6076AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA425B"
    private val base = "/api/v1/atlas/wallets/" + wallet.lowercase()

    private fun response(data: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
        .setBody(if (status < 400) """{"success":true,"data":$data}""" else """{"success":false,"error":{"code":"UNAVAILABLE","message":"x"}}""")

    private fun body(raw: String): JsonObject = arcaJson.parseToJsonElement(raw).jsonObject

    @Test fun theWalletRoutesReachTheServedPaths(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sdk = Arca(token = "test", realmId = "rlm_test", baseUrl = server.url("/").toString())
            try {
                server.enqueue(response("""{"address":"${wallet.lowercase()}","state":"not_funded","terms":{"accepted":null,"inForce":null,"current":false},"accounts":[{"accountAddress":"0xb1"}],"blockedBy":[{"reason":"negative_account","objectId":"obj_1"}]}"""))
                val got = sdk.getAtlasWallet(wallet)
                assertEquals("not_funded", got.state); assertEquals("obj_1", got.blockedBy.single().objectId); assertEquals(1, got.accounts.size)
                assertEquals("$base?realmId=rlm_test", server.takeRequest(2, TimeUnit.SECONDS)!!.path)

                server.enqueue(response("""{"request":{"action":"enableTrading"},"typedData":{"primaryType":"X"},"notice":"n"}"""))
                val prepared = sdk.prepareAtlasWalletAction(wallet)
                val prepare = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("$base/prepare?realmId=rlm_test", prepare.path)
                assertEquals(JsonPrimitive("enableTrading"), body(prepare.body.readUtf8())["action"])

                server.enqueue(response("""{"wallet":{"state":"active"}}"""))
                assertEquals("active", sdk.submitAtlasWalletAction(wallet, prepared.request, "0xsig").wallet.state)
                val submit = body(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
                assertEquals(prepared.request, submit["request"]); assertEquals("0xsig", submit["signature"]!!.jsonPrimitive.content)

                server.enqueue(response("""{"transferId":"0xabc","status":"complete"}"""))
                assertEquals("complete", sdk.getAtlasTransfer(wallet, "0xabc").status)
                assertEquals("$base/transfers/0xabc?realmId=rlm_test", server.takeRequest(2, TimeUnit.SECONDS)!!.path)

                server.enqueue(response("""{"walletAddress":"w","movements":[{"transferId":"a","origin":"relayed"}],"current":true,"nextCursor":"c1","complete":false}"""))
                server.enqueue(response("""{"walletAddress":"w","movements":[{"transferId":"b","origin":"observed"}],"current":true,"complete":true}"""))
                val all = sdk.readAllAtlasMovements(wallet, AtlasMovementQuery(account = "cash", limit = 2, fromMs = 1, toMs = 2))
                assertEquals(listOf("a", "b"), all.movements.map { it.transferId }); assertTrue(all.complete)
                val first = server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!
                assertEquals("cash", first.queryParameter("account")); assertEquals("2", first.queryParameter("limit"))
                assertEquals("1", first.queryParameter("from")); assertEquals("2", first.queryParameter("to"))
                assertEquals("c1", server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("cursor"))

                server.enqueue(response("""{"quoteId":"q1","wallet":"w"}"""))
                assertEquals("q1", sdk.prepareAtlasDepositRoute(wallet, AtlasDepositRouteRequest("polygon", "0xsrc", "25")).quoteId)
                assertEquals("polygon", body(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())["sourceChain"]!!.jsonPrimitive.content)

                server.enqueue(response("""{"quoteId":"q1","chainId":"137","transactions":[{"kind":"send","chainId":"137"}]}"""))
                assertEquals(1, sdk.submitAtlasDepositRoute(wallet, "q1").transactions.size)
                val steps = body(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
                assertEquals("q1", steps["quoteId"]!!.jsonPrimitive.content); assertNull(steps["signature"])

                // A gateway failure on a submit is not resent.
                server.enqueue(response("{}", status = 503))
                server.enqueue(response("""{"quoteId":"q1","chainId":"137","transactions":[]}"""))
                assertThrows(Exception::class.java) { runBlocking { sdk.submitAtlasDepositRoute(wallet, "q1") } }
                server.takeRequest(2, TimeUnit.SECONDS)
                assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS), "the submit was sent again")
            } finally { sdk.close() }
        }
    }

    @Test fun theWalletRoutesRefuseBadInput(): Unit = runBlocking {
        val sdk = Arca(token = "test", realmId = "rlm_test", baseUrl = "http://127.0.0.1:9/")
        try {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.getAtlasWallet("0x123") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.prepareAtlasWalletAction(wallet, "transfer") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.listAtlasMovements(wallet, AtlasMovementQuery(limit = 501)) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.listAtlasMovements(wallet, AtlasMovementQuery(fromMs = 5, toMs = 4)) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.getAtlasTransfer(wallet, "a/b") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.submitAtlasDepositRoute(wallet, "q", signature = "0xs") } }
        } finally { sdk.close() }
    }
}
