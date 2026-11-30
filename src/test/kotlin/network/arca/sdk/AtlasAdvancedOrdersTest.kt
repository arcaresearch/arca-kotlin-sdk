package network.arca.sdk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import network.arca.sdk.internal.arcaJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The two take-profit/stop-loss owner prompts, built by the venue client's own transaction builder
 * (sdk/testdata/atlas-advanced-orders, shared with Go, TypeScript and Swift): accepted as built,
 * refused when changed.
 */
class AtlasAdvancedOrdersTest {
    private fun vectors(): List<JsonObject> {
        val file = File("../testdata/atlas-advanced-orders/vectors.json")
        assumeTrue(file.isFile, "vectors not present")
        return arcaJson.parseToJsonElement(file.readText()).jsonObject["vectors"]!!.jsonArray.map { it.jsonObject }
    }

    private fun expectation(v: JsonObject): AtlasAdvancedOrderExpectation {
        val e = v["expected"]!!.jsonObject
        val cap = e["builderFeeCap"]!!.jsonObject
        return AtlasAdvancedOrderExpectation(e["wallet"]!!.jsonPrimitive.content, e["account"]!!.jsonPrimitive.content,
            e["agentAddress"]!!.jsonPrimitive.content, e["orderServiceAddress"]!!.jsonPrimitive.content,
            cap["perpBps"]!!.jsonPrimitive.content, cap["spotBps"]!!.jsonPrimitive.content)
    }

    private fun prepared(v: JsonObject, typedData: JsonObject = v["typedData"]!!.jsonObject) =
        JsonObject(mapOf("request" to v["request"]!!, "typedData" to typedData))

    private fun JsonObject.with(key: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(this + (key to value))

    @Test
    fun theVenuesOwnPromptsHashToTheirTxIdAndPass() {
        for (v in vectors()) {
            val name = v["name"]!!.jsonPrimitive.content
            assertEquals(v["request"]!!.jsonObject["txId"]!!.jsonPrimitive.content, TypedData.hash(v["typedData"]!!.jsonObject), name)
            assertEquals(emptyList<String>(), verifyAtlasAdvancedOrderAction(prepared(v), expectation(v)), name)
        }
    }

    @Test
    fun anotherWalletAccountKeyOrChangedTypedDataIsRefused() {
        val nines = "0x" + "9".repeat(40)
        for (v in vectors()) {
            val name = v["name"]!!.jsonPrimitive.content
            val e = expectation(v)
            assertTrue(verifyAtlasAdvancedOrderAction(prepared(v), e.copy(wallet = nines)).isNotEmpty(), name)
            assertTrue(verifyAtlasAdvancedOrderAction(prepared(v), e.copy(account = nines)).isNotEmpty(), name)
            assertTrue(verifyAtlasAdvancedOrderAction(prepared(v), e.copy(orderServiceAddress = nines)).isNotEmpty(), name)
            val typed = v["typedData"]!!.jsonObject
            val message = typed["message"]!!.jsonObject
            val changed = if (name == "bindOrderService") {
                val tx = message["transaction"]!!.jsonObject
                message.with("transaction", tx.with("command", tx["command"]!!.jsonObject.with("instructionKey", JsonPrimitive(nines))))
            } else {
                message.with("action", message["action"]!!.jsonObject.with("instructionKey", JsonPrimitive(nines)))
            }
            assertTrue(verifyAtlasAdvancedOrderAction(prepared(v, typed.with("message", changed)), e).joinToString(" ").contains("txId"), name)
        }
    }

    @Test
    fun aWiderFeeCapOrAnotherTradingKeyIsRefused() {
        val all = vectors()
        val bind = all.first { it["name"]!!.jsonPrimitive.content == "bindOrderService" }
        assertTrue(verifyAtlasAdvancedOrderAction(prepared(bind), expectation(bind).copy(builderFeeCapPerpBps = "1")).isNotEmpty())
        val allow = all.first { it["name"]!!.jsonPrimitive.content == "allowAdvancedOrders" }
        assertTrue(verifyAtlasAdvancedOrderAction(prepared(allow), expectation(allow).copy(agentAddress = "0x" + "9".repeat(40))).isNotEmpty())
    }

    @Test
    fun decimalBasisPointsScaleAsTheVenueSignsThem() {
        assertEquals("250000000", atlasScaledBps("2.5").toString())
        assertEquals("200000000", atlasScaledBps("2").toString())
        assertEquals(null, atlasScaledBps("2.123456789"))
    }
}
