package network.arca.sdk

import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.ExchangeState
import network.arca.sdk.models.withoutCrossOnlyMarginsForAtlas
import network.arca.sdk.models.withoutNonPositiveLiquidationPrice
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The paper run's check 2: the venue reported a liquidation price of -231883.27 for a
 * cross position next to an open isolated one, and the state carried it. A zero or
 * negative liquidation price is no price: getExchangeState, the watch and
 * listPositions return it as null, on any venue; a positive one is kept.
 */
class LiquidationPriceNonPositiveTest {
    private fun state(): ExchangeState {
        val file = File("../testdata/atlas-exchange-reads/state-with-figures.json")
        assumeTrue(file.isFile, "fixtures not present at ${file.absolutePath}")
        val data = arcaJson.parseToJsonElement(file.readText()).jsonObject["data"]!!
        return arcaJson.decodeFromJsonElement(ExchangeState.serializer(), data)
    }

    @Test
    fun aNonPositiveLiquidationPriceIsAbsent() {
        val base = state()
        for (raw in listOf("-231883.27", "0", "not a price")) {
            val s = base.copy(positions = listOf(base.positions[0].copy(liquidationPrice = raw)))
            assertNull(s.withoutCrossOnlyMarginsForAtlas().positions[0].liquidationPrice, raw)
            assertNull(s.copy(stateSource = null).withoutCrossOnlyMarginsForAtlas().positions[0].liquidationPrice, raw)
            assertNull(s.positions[0].withoutNonPositiveLiquidationPrice().liquidationPrice, raw)
            assertEquals(raw, s.positions[0].liquidationPrice)
        }
        val kept = base.copy(positions = listOf(base.positions[0].copy(liquidationPrice = "21214.3169637942")))
        assertEquals("21214.3169637942", kept.withoutCrossOnlyMarginsForAtlas().positions[0].liquidationPrice)
    }
}
