package network.arca.sdk

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.ExchangeState
import network.arca.sdk.models.Market
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The pre-trade estimate for an ATLAS ticket: the account projected after the drafted
 * order, then ATLAS's rule, on the route code's fixture, against the shared vectors
 * (sdk/testdata/liquidation-after-order/vectors.json).
 */
class LiquidationAfterOrderTest {
    @Test
    fun estimateLiquidationPriceAfterOrderMatchesTheVectors() {
        val vectorsFile = File("../testdata/liquidation-after-order/vectors.json")
        val stateFile = File("../testdata/atlas-exchange-reads/state-with-figures.json")
        assumeTrue(vectorsFile.isFile && stateFile.isFile, "fixtures not present")
        val state = arcaJson.decodeFromJsonElement(ExchangeState.serializer(), arcaJson.parseToJsonElement(stateFile.readText()).jsonObject["data"]!!)
        val root = arcaJson.parseToJsonElement(vectorsFile.readText()).jsonObject
        val markets = arcaJson.decodeFromJsonElement(MapSerializer(String.serializer(), Market.serializer()), root["markets"]!!)
        for (c in root["cases"]!!.jsonArray) {
            val o = c.jsonObject
            val name = o["name"]!!.jsonPrimitive.content
            val order = arcaJson.decodeFromJsonElement(LiquidationOrderDraft.serializer(), o["order"]!!)
            var input = state
            if (o["withoutCrossUsdt"]?.jsonPrimitive?.booleanOrNull == true) input = input.copy(marginSummary = input.marginSummary.copy(crossUsdtQuantity = null))
            if (o["hyperliquid"]?.jsonPrimitive?.booleanOrNull == true) input = input.copy(stateSource = null)
            val got = input.estimateLiquidationPriceAfterOrder(markets, order)
            val expected = o["expected"]?.jsonPrimitive?.doubleOrNull
            if (expected == null) assertNull(got, name) else assertEquals(expected, got!!.toDouble(), 1e-6, name)
        }
        assertEquals("0.02", state.positions[0].size)
    }
}
