package network.arca.sdk

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.math.BigInteger
import java.util.concurrent.TimeUnit

class FundingMovesTest {
    private val wallet = "0x" + "11".repeat(20)
    private val first = "0x" + "22".repeat(20)
    private val second = "0x" + "33".repeat(20)
    private val cash = FundingV9MoveSide("cash", "obj_cash", "/users/one/cash", accountAddress = wallet, venue = "gll")
    private val trading = FundingV9MoveSide("trading", "obj_a", "/users/one/atlas/a", accountAddress = first, venue = "gll")
    private fun quote(from: FundingV9MoveSide = cash, to: FundingV9MoveSide = trading, route: String = "cash_to_trading") =
        FundingV9MoveQuote(route, from, to, "25500000", "0", "0", "25500000", "25500000", "1", "100000000",
            "", "", "", "", false, 1_795_993_941, currency = "USDT")
    private fun create(quote: FundingV9MoveQuote = quote()) = fundingV9AtlasMoveRequestFromQuote("review-1", wallet, quote)
    private val ownerAction = """{"request":{"action":"transfer","chainId":"33003","amount":"25.50000000","nonce":"18446744073709551615","txId":"0xABCD"},"typedData":{"types":{"AtlasTransaction":[{"name":"txType","type":"uint8"}]},"primaryType":"AtlasTransaction","domain":{"chainId":33003},"message":{"txType":1,"amount":"25500000000000","nonce":18446744073709551615}},"notice":"Review the transfer"}"""
    private fun admission(stage: String = "awaiting_consent", status: String = "pending") = """{
      "operation":{"operationId":"opr_move","kind":"cash_to_trading","stage":"$stage","status":"$status","amount":"25.500000",
        "requirements":[],"safeToReviewAgain":false,"target":{"venue":"gll","accountAddress":"$first"},
        "move":{"route":"cash_to_trading","amountRaw":"25500000","debitRaw":"25500000","debitBooked":false,"creditBooked":false,
          "atlas":{"venue":"gll","wallet":"$wallet","currency":"USDT","kind":"transfer","origin":"relayed",
            "from":{"kind":"cash","arcaId":"obj_cash","arcaPath":"/users/one/cash","address":"$wallet"},
            "to":{"kind":"trading","arcaId":"obj_a","arcaPath":"/users/one/atlas/a","address":"$first"},
            "amount":"25.50000000","movementId":"0xABCD","expiresAt":1795994481,"signed":false,"boundaryId":"bnd_cash"}}},
      "ownerAction":$ownerAction} """.trim()
    private fun response(data: String) = MockResponse().setHeader("Content-Type", "application/json")
        .setBody("""{"success":true,"data":$data}""")

    @Test fun atlasQuoteConversionUsesExplicitWalletForCashAndTradingRoutes() {
        val incoming = create()
        assertEquals(FundingV9MoveEndRef("gll", "cash", wallet), incoming.from)
        assertEquals(FundingV9MoveEndRef("gll", "trading", wallet, "obj_a"), incoming.to)
        assertNull(incoming.fromArcaId)
        assertNull(incoming.toArcaId)
        assertNull(incoming.setup)
        assertNull(incoming.recipient)
        assertEquals("25500000", incoming.amountRaw)
        assertEquals("0", incoming.networkFeeRaw)
        assertEquals(quote().expiresAt, incoming.quoteExpiresAt)
        assertNull(create(quote(cash.copy(arcaId = ""))).from?.arcaId)

        val outgoing = create(quote(trading, cash, "trading_to_cash"))
        assertEquals("obj_a", outgoing.from?.arcaId)
        assertNull(outgoing.to?.arcaId)
        assertEquals(wallet, outgoing.to?.walletAddress)

        val between = create(quote(trading, trading.copy(arcaId = "obj_b", arcaPath = "/users/one/atlas/b", accountAddress = second), "trading_to_trading"))
        assertEquals(wallet, between.from?.walletAddress)
        assertEquals(wallet, between.to?.walletAddress)
        assertNotEquals(first, between.from?.walletAddress)
        assertNotEquals(second, between.to?.walletAddress)
    }

    @Test fun conversionRejectsMixedVenuesWrongWalletAndInconsistentQuotes() {
        val base = quote()
        val refused = listOf(base.copy(currency = "USDC"), base.copy(requiresSetup = true),
            base.copy(route = "trading_to_cash"), base.copy(activationFeeRaw = "1"), base.copy(networkFeeRaw = "1"),
            base.copy(amountRaw = "25.5"), base.copy(amountRaw = "-1"), base.copy(debitRaw = "25500001"),
            base.copy(arrivesRaw = "25500001"), base.copy(maxRaw = "1"), base.copy(minimumRaw = "30000000"),
            base.copy(fromActivation = "paid"), base.copy(expiresAt = 0), base.copy(refusal = FundingV9MoveRefusal("ABOVE_MAX")),
            base.copy(from = cash.copy(accountAddress = second)), base.copy(from = cash.copy(venue = "hl")),
            base.copy(to = trading.copy(arcaPath = "/users/../another")), base.copy(to = trading.copy(arcaId = "")),
            base.copy(to = trading.copy(accountAddress = wallet)), base.copy(to = trading.copy(boundaryId = "hl-boundary")),
            base.copy(to = trading.copy(kind = "external")))
        refused.forEach { q -> assertThrows(IllegalArgumentException::class.java) { create(q) } }
        assertThrows(IllegalArgumentException::class.java) { fundingV9AtlasMoveRequestFromQuote("request", "", base) }
        assertThrows(IllegalArgumentException::class.java) { fundingV9AtlasMoveRequestFromQuote("", wallet, base) }
        assertThrows(IllegalArgumentException::class.java) { fundingV9MoveRequestFromQuote("request", base) }
    }

    @Test fun typedOwnerActionAndAllAtlasReceiptFieldsRoundTripWithoutChangingSignedValues() {
        val decoded = arcaJson.decodeFromString<FundingV9MoveAdmission>(admission())
        val action = decoded.ownerAction!!
        assertEquals(arcaJson.parseToJsonElement(ownerAction), arcaJson.encodeToJsonElement(action))
        assertEquals("18446744073709551615", action.typedData["message"]!!.jsonObject["nonce"]!!.jsonPrimitive.content)
        assertEquals("25.50000000", action.request["amount"]!!.jsonPrimitive.content)
        assertEquals("bnd_cash", decoded.operation.move?.atlas?.boundaryId)
        val state = decoded.operation.move!!.atlas!!.copy(signed = true, submittedAt = "submitted", bookedAt = "booked",
            venueCode = 42, zone = 4_294_967_295L, receiver = "receiver")
        assertEquals(state, arcaJson.decodeFromString<FundingV9AtlasMoveState>(arcaJson.encodeToString(state)))
        val venuePending = arcaJson.decodeFromString<FundingV9MoveAdmission>(admission("venue_pending"))
        assertEquals("pending", venuePending.operation.status)
        assertFalse(venuePending.operation.move!!.creditBooked)
        assertFalse(venuePending.operation.safeToReviewAgain)
    }

    @Test fun atlasQuoteAmountsRejectNoncanonicalAndOutOfRangeRawStrings() {
        val base = quote()
        for (changed in listOf(base.copy(amountRaw = "025500000", debitRaw = "025500000", arrivesRaw = "025500000"),
            base.copy(debitRaw = "025500000"), base.copy(arrivesRaw = "025500000"), base.copy(minimumRaw = "01"),
            base.copy(maxRaw = "0100000000"), base.copy(activationFeeRaw = "00"), base.copy(networkFeeRaw = "00"),
            base.copy(maxRaw = BigInteger.ONE.shiftLeft(255).toString()))) {
            assertThrows(IllegalArgumentException::class.java) { create(changed) }
        }
        val largest = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.ONE).toString()
        val exact = create(base.copy(amountRaw = largest, debitRaw = largest, arrivesRaw = largest, maxRaw = largest))
        assertEquals(largest, exact.amountRaw)
        for (deferred in listOf(null, "", "0")) assertEquals(create(base), create(base.copy(deferredActivationFeeRaw = deferred)))
        assertThrows(IllegalArgumentException::class.java) { create(base.copy(deferredActivationFeeRaw = "1")) }
        assertThrows(IllegalArgumentException::class.java) { create(base.copy(deferredActivationFeeState = "owed")) }
    }

    @Test fun publicMoveMethodsKeepExactWireAndRecoverByRequestId() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sdk = Arca(token = "test", realmId = "rlm_test", baseUrl = server.url("/").toString())
            try {
                server.enqueue(response(arcaJson.encodeToString(quote())))
                val request = FundingV9MoveQuoteRequest(from = FundingV9MoveEndRef("gll", "cash", wallet),
                    to = FundingV9MoveEndRef("gll", "trading", wallet, "obj_a"), amountRaw = "25500000")
                assertEquals(quote(), sdk.quoteFundingV9Move(request))
                val quoted = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("/api/v1/custody/v9/funding/moves/quote", quoted.path)
                val quoteBody = arcaJson.parseToJsonElement(quoted.body.readUtf8()).jsonObject
                assertEquals("rlm_test", quoteBody["realmId"]!!.jsonPrimitive.content)
                assertFalse("fromArcaId" in quoteBody)
                assertFalse("arcaId" in quoteBody["from"]!!.jsonObject)
                assertEquals("obj_a", quoteBody["to"]!!.jsonObject["arcaId"]!!.jsonPrimitive.content)

                server.enqueue(response(admission()))
                val admitted = sdk.createFundingV9Move(create())
                assertNotNull(admitted.ownerAction)
                val created = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("/api/v1/custody/v9/funding/moves", created.path)
                val createBody = arcaJson.parseToJsonElement(created.body.readUtf8()).jsonObject
                assertEquals(arcaJson.encodeToJsonElement(create().copy(realmId = "rlm_test")), createBody)

                server.enqueue(response(admission("submitting")))
                val signature = "0x" + "Ab".repeat(65)
                sdk.submitFundingV9MoveSignature("opr_move", FundingV9MoveSignatureRequest("0xABCD", signature))
                val signed = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("/api/v1/custody/v9/funding/moves/opr_move/signature", signed.path)
                assertEquals("""{"txId":"0xABCD","signature":"$signature","realmId":"rlm_test"}""", signed.body.readUtf8())

                server.enqueue(response(admission("venue_pending")))
                assertEquals("venue_pending", sdk.getFundingV9Move("opr_move").operation.stage)
                assertEquals("/api/v1/custody/v9/funding/moves/opr_move?realmId=rlm_test", server.takeRequest().path)
                server.enqueue(response("""{"status":"accepted","requestId":"review-1","operationId":"opr_move","admission":${admission()}}"""))
                assertNotNull(sdk.resolveFundingV9Move("review-1").admission)
                assertEquals("/api/v1/custody/v9/funding/moves?realmId=rlm_test&requestId=review-1", server.takeRequest().path)
                server.enqueue(response("""{"status":"retired","requestId":"review-1","operationId":"opr_move"}"""))
                assertEquals("retired", sdk.retireFundingV9Move(create()).status)
                val retired = server.takeRequest()
                assertEquals("/api/v1/custody/v9/funding/moves/retire", retired.path)
                assertEquals(createBody, arcaJson.parseToJsonElement(retired.body.readUtf8()))
            } finally { sdk.close() }
        }
    }

    @Test fun malformedOrMixedVenueReferencesAreRefusedBeforeHttp() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sdk = Arca(token = "test", realmId = "rlm_test", baseUrl = server.url("/").toString())
            val from = FundingV9MoveEndRef("gll", "cash", wallet)
            val to = FundingV9MoveEndRef("gll", "trading", wallet, "obj_a")
            val base = FundingV9MoveQuoteRequest(from = from, to = to)
            val invalid = listOf(base.copy(to = null), base.copy(fromArcaId = "legacy"), base.copy(toArcaId = "legacy"),
                base.copy(recipient = first), base.copy(setup = FundingV9MoveSetup("/new", wallet)),
                base.copy(to = to.copy(venue = "hl")), base.copy(to = to.copy(walletAddress = second)),
                base.copy(to = to.copy(kind = "external")), base.copy(to = to.copy(arcaId = "")),
                base.copy(from = from.copy(walletAddress = "0x" + "00".repeat(20))), base.copy(to = from),
                base.copy(realmId = "another-realm"))
            try {
                invalid.forEach { request -> assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.quoteFundingV9Move(request) } } }
                assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.createFundingV9Move(create().copy(toArcaId = "legacy")) } }
                assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.getFundingV9Move("../other") } }
                assertEquals(0, server.requestCount)
            } finally { sdk.close() }
        }
    }

    @Test fun hyperliquidRequestWireStaysSeparateFromAtlasFields() {
        val legacy = quote().copy(from = cash.copy(venue = null), to = trading.copy(venue = null), currency = null,
            fromActivation = "paid", toActivation = "paid", activationFeeRaw = "0", networkFeeRaw = "100000", debitRaw = "25600000")
        val request = fundingV9MoveRequestFromQuote("legacy-request", legacy)
        assertEquals("obj_cash", request.fromArcaId)
        assertEquals("obj_a", request.toArcaId)
        assertNull(request.from)
        assertNull(request.to)
        val wire = arcaJson.encodeToJsonElement(request).jsonObject
        assertFalse("from" in wire)
        assertFalse("to" in wire)
        assertFalse("currency" in wire)
        assertEquals("100000", wire["networkFeeRaw"]!!.jsonPrimitive.content)
        assertNull(arcaJson.decodeFromString<FundingV9MoveQuote>(arcaJson.encodeToString(legacy)).currency)
        val explicit = legacy.copy(from = legacy.from.copy(venue = "hl"), to = legacy.to.copy(venue = "hl"), currency = "USDC")
        assertEquals(request, fundingV9MoveRequestFromQuote("legacy-request", explicit))
        assertEquals(request, fundingV9MoveRequestFromQuote("legacy-request", explicit.copy(from = explicit.from.copy(venue = null))))
        assertThrows(IllegalArgumentException::class.java) {
            fundingV9MoveRequestFromQuote("legacy-request", explicit.copy(to = explicit.to.copy(venue = "gll")))
        }
    }

    @Test fun atlasReceiptSnapshotFieldsDoNotChangeLegacyOperationsOrMoney() {
        val fixture = File("../testdata/wallet-atlas/00-without-atlas.json")
        assumeTrue(fixture.isFile, "Shared snapshot fixtures are absent in the standalone SDK mirror")
        val original = fixture.readText()
        val baseline = arcaJson.decodeFromString<WalletSnapshot>(original)
        assertNull(baseline.atlasOperations)
        assertFalse(baseline.atlasOperationsTruncated)
        val operation = arcaJson.parseToJsonElement(admission()).jsonObject.getValue("operation")
        val wire = JsonObject(arcaJson.parseToJsonElement(original).jsonObject + mapOf(
            "atlasOperations" to JsonArray(listOf(operation)), "atlasOperationsTruncated" to JsonPrimitive(true)))
        val value = arcaJson.decodeFromString<WalletSnapshot>(wire.toString())
        assertEquals("opr_move", value.atlasOperations!!.single().operationId)
        assertTrue(value.atlasOperationsTruncated)
        assertEquals(baseline, value.copy(atlasOperations = null, atlasOperationsTruncated = false))
        val roundTrip = arcaJson.decodeFromString<WalletSnapshot>(arcaJson.encodeToString(value))
        assertEquals(value, roundTrip)
    }
}
