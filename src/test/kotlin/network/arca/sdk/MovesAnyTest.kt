package network.arca.sdk

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Moves contract revision 11, "Moves between any two ends". Fixtures shared with the other SDKs (sdk/testdata/moves-any). */
class MovesAnyTest {
    private fun raw(name: String) = File("../testdata/moves-any/$name").readText()
    private inline fun <reified T> fixture(name: String): T = arcaJson.decodeFromString(raw(name))
    private val hl = FundingV9MoveEnd.trading("hyperliquid", "obj_hl")
    private val atlas = FundingV9MoveEnd.trading("gll", "obj_at")
    private fun quote() = fixture<FundingV9AnyMoveQuote>("quote.json")
    private fun FundingV9AnyMoveQuote.leg(i: Int, change: (FundingV9MoveQuoteLeg) -> FundingV9MoveQuoteLeg) =
        copy(legs = legs.mapIndexed { j, l -> if (j == i) change(l) else l })
    private fun FundingV9MoveQuoteLeg.expect(change: (FundingV9MoveLegExpect) -> FundingV9MoveLegExpect) = copy(expect = change(expect!!))

    @Test fun theQuoteReadsTheContractExample() {
        val q = quote()
        assertEquals("1000000", q.fee.oneTimeSetupRaw)
        assertEquals(listOf(3L, 30L, 1800L), listOf(q.signatures.toLong(), q.typicalSeconds, q.maxSeconds))
        val r = q.request("req-1", hl, atlas)
        assertEquals("1030000", r.feeRaw); assertEquals(1796001660L, r.quoteExpiresAt); assertNull(r.backOf)
    }

    @Test fun theQuoteSaysWhyItsMaximumIsLessWhenPartOfCashCannotGo() {
        val short = fixture<FundingV9AnyMoveQuote>("quote-cash-above-atlas-cash.json")
        assertEquals("10000000", short.maxDebitRaw); assertEquals(FundingV9AnyMoveQuote.CASH_PART_UNREACHABLE, short.maxReason)
        assertEquals("", quote().maxReason)
    }

    @Test fun anOlderServerQuoteDecodesAndIsNotActedOn() {
        val q = fixture<FundingV9AnyMoveQuote>("quote-older-server.json")
        assertEquals("", q.fee.amountRaw); assertEquals(0, q.signatures); assertTrue(q.legs.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { q.request("req", FundingV9MoveEnd.CASH, atlas) }
    }

    @Test fun theRequestRefusesInconsistentTermsAndEnds() {
        val q = quote()
        for ((name, bad) in mapOf(
            "debit" to q.copy(debitRaw = "10000000"),
            "setup above fee" to q.copy(fee = FundingV9MoveFee("1030000", "2000000")),
            "above max" to q.copy(maxRaw = "9000000"),
            "no expiry" to q.copy(expiresAt = 0),
            "no legs" to q.copy(legs = emptyList()),
        )) assertThrows(IllegalArgumentException::class.java, { bad.request("req", hl, atlas) }, name)
        for ((from, to) in listOf(FundingV9MoveEnd.CASH to FundingV9MoveEnd.CASH, atlas to atlas,
            FundingV9MoveEnd.CASH to FundingV9MoveEnd.trading("hyperevm", "obj_x"), FundingV9MoveEnd.CASH to FundingV9MoveEnd.trading("hyperliquid", ""),
            FundingV9MoveEnd("cash", venue = "gll") to atlas)) {
            assertThrows(IllegalArgumentException::class.java) { q.request("req", from, to) }
        }
    }

    @Test fun theSolverLegIsBackstopped() {
        val q = quote()
        q.check(hl)
        val cases = mapOf(
            "another solver" to q.leg(1) { it.expect { e -> e.copy(destination = "0x3333333333333333333333333333333333333333") } },
            "pin in mixed case" to q.leg(1) { it.expect { e -> e.copy(destination = "0xB070aee25ce435e3c6cbfd2376639f7e23358ecf") } },
            "less than the amount" to q.leg(1) { it.copy(sendRaw = "9999999").expect { e -> e.copy(amountRaw = "9999999") } },
            "setup spent" to q.leg(1) { it.copy(sendRaw = "10030001").expect { e -> e.copy(amountRaw = "10030001") } },
            "SendAsset amount" to q.leg(1) { it.expect { e -> e.copy(amountRaw = "10000000") } },
            "no expect" to q.leg(2) { it.copy(expect = null) },
            "unknown kind" to q.leg(0) { it.expect { e -> e.copy(kind = "permit") } },
            "signature count" to q.copy(signatures = 2),
            "out of order" to q.leg(0) { it.copy(index = 1) },
            "unknown signer" to q.leg(0) { it.copy(signer = "arca") },
            "above the debit" to q.leg(0) { it.copy(sendRaw = "11030001") },
            "V9 Move from another account" to q.leg(0) { it.expect { e -> e.copy(from = e.from.copy(arcaId = "obj_other")) } },
            "V9 Move with no local id" to q.leg(0) { it.expect { e -> e.copy(from = e.from.copy(localId = "")) } },
        )
        for ((name, bad) in cases) {
            assertThrows(IllegalArgumentException::class.java, { bad.check(hl) }, name)
            assertThrows(IllegalArgumentException::class.java, { bad.request("req", hl, atlas) }, name)
        }
    }

    @Test fun theAdmissionReadsLegsOwnerActionAndStop() {
        val waiting = fixture<FundingV9MoveAdmission>("admission-waiting.json")
        assertEquals(FundingV9MoveStages.WAITING_FOR_SIGNATURE, waiting.operation.stage)
        val move = waiting.operation.move!!
        assertEquals("", move.route); assertEquals(hl, move.fromEnd); assertEquals(atlas, move.toEnd)
        assertEquals(listOf("you", "you", "your ATLAS wallet"), move.legs!!.map { it.signer })
        val action = waiting.ownerAction!!
        assertEquals(0, action.legIndex); assertTrue(action.request.isEmpty())
        quote().checkOwnerAction(action, hl)
        assertThrows(IllegalArgumentException::class.java) { quote().checkOwnerAction(action.copy(legIndex = 1), hl) }
        assertThrows(IllegalArgumentException::class.java) { quote().checkOwnerAction(action.copy(expect = action.expect!!.copy(amountRaw = "11030001")), hl) }
        assertThrows(IllegalArgumentException::class.java) { quote().checkOwnerAction(action.copy(legIndex = null), hl) }
        assertThrows(IllegalArgumentException::class.java) {
            quote().checkOwnerAction(action.copy(expect = action.expect!!.copy(from = action.expect!!.from.copy(localId = "0x08"))), hl)
        }
        assertThrows(IllegalArgumentException::class.java) { quote().checkOwnerAction(action, FundingV9MoveEnd.trading("hyperliquid", "obj_other")) }
        assertEquals("obj_hl", action.expect!!.from.arcaId)

        val stopped = fixture<FundingV9MoveAdmission>("admission-stopped.json")
        assertEquals("stopped", stopped.operation.status)
        assertEquals("your_wallet", stopped.operation.move!!.restsIn!!.place)
        assertNull(stopped.ownerAction)

        val row = fixture<WalletFundingOperation>("wallet-operation.json")
        assertEquals(3, row.move!!.legs!!.size); assertEquals("11030000", row.move!!.restsIn!!.amountRaw)
    }

    @Test fun aWaitingRowReadsWhole() {
        val row = fixture<WalletFundingOperation>("wallet-operation-waiting.json")
        assertEquals("10030000", row.move!!.legs!![1].sendRaw)
        assertEquals(FundingV9AnyMoveQuote.SOLVER_ADDRESS, row.move!!.legs!![1].expect!!.destination)
        assertEquals(0, row.ownerAction!!.legIndex)
        quote().checkOwnerAction(row.ownerAction!!, hl)
        val bare = fixture<WalletFundingOperation>("wallet-operation.json")
        assertNull(bare.ownerAction); assertNull(bare.move!!.legs!![0].expect)
    }

    @Test fun expectedAmountEnableTradingAndServiceTransfers() {
        val q = quote()
        assertEquals("10000000", q.expectedRaw)
        assertThrows(IllegalArgumentException::class.java) { q.copy(expectedRaw = "9999999").check(hl) }
        val fresh3 = q.leg(1) { it.copy(enableTradingFirst = true) }
        assertThrows(IllegalArgumentException::class.java) { fresh3.check(hl) }
        val fresh = fresh3.copy(signatures = 4)
        fresh.check(hl)
        val enable = arcaJson.decodeFromString<FundingV9AtlasOwnerAction>(
            """{"legIndex":1,"document":"atlas_enable_trading","request":{"action":"enableTrading"},"typedData":{"primaryType":"X"},"expiresAt":1796001750}""")
        assertEquals(1796001750L, enable.expiresAt)
        fresh.checkOwnerAction(enable, hl)
        assertThrows(IllegalArgumentException::class.java) { q.checkOwnerAction(enable, hl) }
        assertThrows(IllegalArgumentException::class.java) { fresh.checkOwnerAction(enable.copy(request = JsonObject(emptyMap())), hl) }

        val waiting = fixture<FundingV9MoveAdmission>("admission-waiting.json").ownerAction!!
        assertEquals("v9_move", waiting.document)
        assertThrows(IllegalArgumentException::class.java) { q.checkOwnerAction(waiting.copy(document = "atlas_transfer"), hl) }

        val typed = arcaJson.parseToJsonElement("""{"primaryType":"AtlasTransaction"}""").jsonObject
        val relayed = FundingV9AtlasOwnerAction(typedData = typed, legIndex = 2, document = "atlas_transfer", expect = q.legs[2].expect)
        assertThrows(IllegalArgumentException::class.java) { q.checkOwnerAction(relayed, hl) }
        q.checkOwnerAction(relayed.copy(request = arcaJson.parseToJsonElement("""{"action":"transfer"}""").jsonObject), hl)
        val service = q.leg(2) { it.expect { e -> e.copy(destination = FundingV9AnyMoveQuote.ATLAS_SERVICE_ACCOUNT) } }
        service.checkOwnerAction(relayed.copy(expect = service.legs[2].expect), hl)
    }

    @Test fun aStoppedMoveSaysWhatItOffers() {
        assertEquals(listOf("finish"), fixture<FundingV9MoveAdmission>("admission-stopped.json").operation.move!!.offers)
        assertNull(fixture<FundingV9MoveAdmission>("admission-waiting.json").operation.move!!.offers)
        assertEquals(listOf("finish"), fixture<WalletFundingOperation>("wallet-operation.json").move!!.offers)
        assertEquals(listOf("finish", "move_back", "split"), arcaJson.decodeFromString<FundingV9MoveState>("""{"offers":["finish","move_back","split"]}""").offers)
    }

    @Test fun everySolverLegIsBounded() {
        val q = quote()
        assertEquals("10000000", q.legs[1].deliverRaw)
        fun solver(send: String, deliver: String?) = q.leg(1) { it.copy(sendRaw = send, deliverRaw = deliver).expect { e -> e.copy(amountRaw = send) } }
        fun out(send: String, deliver: String?) = q.leg(2) {
            it.copy(sendRaw = send, deliverRaw = deliver).expect { e -> e.copy(destination = FundingV9AnyMoveQuote.ATLAS_SERVICE_ACCOUNT, amountRaw = send) }
        }
        solver("4000000", "4000000").check(hl)
        out("10030000", "10000000").check(hl)
        for ((name, bad) in mapOf(
            "deliver above amount" to solver("10030000", "10000001"), "send below deliver" to solver("3999999", "4000000"),
            "short send, no deliver" to solver("4000000", null), "deliver not raw" to solver("10030000", "1.5"),
            "ATLAS-out above the debit less setup" to out("10030001", "10000000"), "ATLAS-out short, no deliver" to out("9999999", null),
        )) assertThrows(IllegalArgumentException::class.java, { bad.check(hl) }, name)
    }

    @Test fun aShortCreditDeliveredAndALowerExpect() {
        assertEquals("9950000", fixture<FundingV9MoveAdmission>("admission-completed.json").operation.move!!.deliveredRaw)
        assertNull(fixture<FundingV9MoveAdmission>("admission-waiting.json").operation.move!!.deliveredRaw)
        val action = fixture<FundingV9MoveAdmission>("admission-waiting.json").ownerAction!!
        fun withAmount(amount: String) = action.copy(expect = action.expect!!.copy(amountRaw = amount))
        quote().checkOwnerAction(withAmount("9980000"), hl)
        for (amount in listOf("10030001", "0", "", "9.5")) {
            assertThrows(IllegalArgumentException::class.java, { quote().checkOwnerAction(withAmount(amount), hl) }, amount)
        }
        val elsewhere = withAmount("9980000").let { it.copy(expect = it.expect!!.copy(destination = "0x3333333333333333333333333333333333333333")) }
        assertThrows(IllegalArgumentException::class.java) { quote().checkOwnerAction(elsewhere, hl) }
    }

    @Test fun aRevision10OwnerActionStillDecodes() {
        val action = arcaJson.decodeFromString<FundingV9AtlasOwnerAction>("""{"request":{"txId":"0x01"},"typedData":{},"notice":"n"}""")
        assertNull(action.legIndex); assertFalse(action.request.isEmpty())
    }

    private fun response(data: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
        .setBody("""{"success":true,"data":$data}""")
    private fun body(server: MockWebServer): Pair<String, JsonObject> = server.takeRequest(2, TimeUnit.SECONDS)!!.let {
        it.requestUrl!!.encodedPath to arcaJson.parseToJsonElement(it.body.readUtf8()).jsonObject
    }
    private fun JsonElement?.string() = (this as? JsonPrimitive)?.content

    @Test fun theRoutesSendTheContractBodies(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sdk = Arca(token = "test", realmId = "rlm_test", baseUrl = server.url("/").toString())
            try {
                val base = "/api/v1/custody/v9/funding/moves"
                val id = "opr_01jfmoveany0000000000000"
                server.enqueue(response(raw("quote.json")))
                val q = sdk.quoteFundingV9AnyMove(FundingV9AnyMoveQuoteRequest(hl, atlas, "10000000"))
                val (quotePath, quoteBody) = body(server)
                assertEquals("$base/quote", quotePath); assertEquals("any", quoteBody["ends"].string()); assertEquals("rlm_test", quoteBody["realmId"].string())
                assertEquals("hyperliquid", quoteBody["from"]!!.jsonObject["venue"].string())
                assertNull(quoteBody["debitRaw"]); assertEquals("251030000", q.maxDebitRaw)

                // What leaves the source, fees included, in place of what arrives.
                server.enqueue(response(raw("quote.json")))
                sdk.quoteFundingV9AnyMove(FundingV9AnyMoveQuoteRequest(hl, atlas, debitRaw = "11030000"))
                val debitBody = body(server).second
                assertEquals("11030000", debitBody["debitRaw"].string()); assertNull(debitBody["amountRaw"])
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { sdk.quoteFundingV9AnyMove(FundingV9AnyMoveQuoteRequest(hl, atlas, "10000000", "11030000")) }
                }

                val request = q.request("req-1", hl, atlas)
                server.enqueue(response(raw("admission-waiting.json")))
                assertEquals(0, sdk.createFundingV9AnyMove(request).ownerAction!!.legIndex)
                val (createPath, create) = body(server)
                assertEquals(base, createPath); assertEquals("1030000", create["feeRaw"].string()); assertEquals("any", create["ends"].string())
                assertEquals("1000000", create["oneTimeSetupRaw"].string())
                assertNull(create["backOf"]); assertNull(create["fromArcaId"])

                server.enqueue(response(raw("admission-waiting.json")))
                sdk.submitFundingV9MoveLegSignature(id, 0, "0xsig")
                val (signPath, sign) = body(server)
                assertEquals("$base/$id/signature", signPath); assertEquals(0, sign["legIndex"]!!.jsonPrimitive.int); assertNull(sign["txId"])

                server.enqueue(response(raw("admission-stopped.json")))
                sdk.finishFundingV9Move(id)
                val (finishPath, finish) = body(server)
                assertEquals("$base/$id/finish", finishPath); assertEquals(setOf("realmId"), finish.keys)

                server.enqueue(response(raw("admission-stopped.json")))
                sdk.createFundingV9AnyMove(q.request("req-back", hl, FundingV9MoveEnd.trading("hyperliquid", "obj_hl2"), backOf = id))
                assertEquals(id, body(server).second["backOf"].string())

                server.enqueue(response("""{"status":"retired","requestId":"req-1","operationId":"$id"}"""))
                assertEquals("retired", sdk.retireFundingV9AnyMove(request).status)
                assertEquals("any", body(server).second["ends"].string())

                server.enqueue(response(raw("admission-stopped.json")))
                assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.finishFundingV9Move("opr_other") } }
                assertThrows(IllegalArgumentException::class.java) { runBlocking { sdk.submitFundingV9MoveLegSignature(id, -1, "0xsig") } }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { sdk.quoteFundingV9AnyMove(FundingV9AnyMoveQuoteRequest(FundingV9MoveEnd.CASH, FundingV9MoveEnd.CASH)) }
                }
                assertEquals("""{"kind":"cash"}""", arcaJson.encodeToString(FundingV9MoveEnd.serializer(), FundingV9MoveEnd.CASH))
            } finally { sdk.close() }
        }
    }
}
