package network.arca.sdk

import kotlinx.coroutines.runBlocking
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.WalletCashRoutePreview
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/** Moves contract revision 10: every route-list field is on every row, and a direction that is not live answers 403 V9_MOVE_ROUTE_DISABLED. */
class CrossingRouteListTest {
    @Test fun aRouteRowFromAnOlderServerReadsEveryStringAsEmpty() {
        val old = arcaJson.decodeFromString(WalletCashRoutePreview.serializer(),
            """{"route":"cash_to_cash","direction":"out_of_atlas","from":"zero","to":"hyperevm","allowed":false,"requiresSetup":false,"typicalSeconds":90}""")
        assertEquals(listOf("", "", "", "", "", ""), listOf(old.reason, old.minimumRaw, old.maxRaw, old.limitedBy, old.currencyIn, old.routeMaxRaw))
        val nulls = arcaJson.decodeFromString(WalletCashRoutePreview.serializer(),
            """{"route":"cash_to_cash","direction":"into_atlas","allowed":false,"reason":"route_disabled","minimumRaw":null,"limitedBy":null,"typicalSeconds":120}""")
        assertEquals("route_disabled", nulls.reason); assertEquals("", nulls.minimumRaw); assertEquals("", nulls.limitedBy)
        assertEquals(0L, old.maxSeconds)
        assertEquals(2400L, arcaJson.decodeFromString(WalletCashRoutePreview.serializer(), """{"typicalSeconds":150,"maxSeconds":2400}""").maxSeconds)
    }

    @Test fun aRouteThatIsNotLiveSurfacesItsCodeOnce(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sdk = Arca(token = "test", realmId = "rlm_test", baseUrl = server.url("/").toString())
            try {
                server.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                    .setBody("""{"success":false,"error":{"code":"V9_MOVE_ROUTE_DISABLED","message":"The crossing out of ATLAS is not live for this realm"}}"""))
                val error = runCatching { sdk.getFundingV9Move("opr_crossing") }.exceptionOrNull()
                assertTrue(error is ArcaException.Unknown, "got $error")
                assertEquals("V9_MOVE_ROUTE_DISABLED", (error as ArcaException.Unknown).code)
                server.takeRequest(2, TimeUnit.SECONDS)
                assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS), "the request was sent again")
            } finally { sdk.close() }
        }
    }
}
