package network.arca.sdk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.MoneyFigure
import network.arca.sdk.models.WalletMoney
import network.arca.sdk.models.WalletSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The money frame of a wallet with ATLAS accounts. The same `compose` runs on
 * the wallet without ATLAS and with it (sdk/testdata/wallet-atlas, written by
 * the server's snapshot code): with `usdTotals` served, every ATLAS account
 * the total counts is a row by its arcaId, and Cash and the rows add up to
 * the total.
 */
class AtlasWalletMoneyTest {
    private fun raw(name: String): String {
        val file = File("../testdata/wallet-atlas/$name.json")
        assumeTrue(file.isFile, "fixtures not present at ${file.absolutePath}")
        return file.readText()
    }

    private fun fixture(name: String): WalletSnapshot = arcaJson.decodeFromString(WalletSnapshot.serializer(), raw(name))

    private fun sum(figures: List<MoneyFigure>): Long = figures.sumOf { it.settledMicro?.toLongOrNull() ?: 0L }

    @Test
    fun aWalletWithoutAtlasComposesAsBefore() {
        val money = WalletMoney.compose(fixture("00-without-atlas"))
        assertEquals(listOf("trading"), money.accountOrder)
        assertEquals("2630000", money.total.settledMicro)
        assertEquals("totals", money.total.source)
        assertEquals("2630000", money.cash.settledMicro)
    }

    @Test
    fun atlasAccountsAreRowsAndAddUpToTheTotal() {
        val money = WalletMoney.compose(fixture("01-atlas-current"))
        assertEquals(listOf("trading", "obj_open"), money.accountOrder)
        val open = money.account("obj_open")!!
        assertEquals("41500000", open.settledMicro)
        assertEquals("30000000", open.availableMicro)
        assertEquals("2026-11-29T20:15:03.123000Z", open.asOf)
        assertTrue(open.current)
        assertEquals("atlas_reading", open.source)
        assertNull(money.account("obj_new"), "not open at the venue: not counted in usdTotals")
        assertNull(money.account("obj_aside"), "set aside: not counted in usdTotals")

        assertEquals("169130000", money.total.settledMicro)
        assertEquals("usd_totals", money.total.source)
        assertEquals("127630000", money.cash.settledMicro)
        assertEquals("2630000", money.cash.availableMicro, "what can be paid out stays the HyperEVM side's")
        assertEquals(169_130_000L, sum(listOf(money.cash) + money.accountOrder.mapNotNull { money.account(it) }))
        assertTrue(money.complete)
        assertTrue(money.current)
    }

    /** A verified ATLAS wallet the venue has not funded (2026-11-30): it decodes, its Cash is 0, Cash and the total stay known. */
    @Test
    fun aNotFundedAtlasWalletKeepsCashAndTheTotalKnown() {
        val money = WalletMoney.compose(fixture("04-atlas-not-funded"))
        assertEquals("2630000", money.cash.settledMicro)
        assertEquals("2630000", money.total.settledMicro)
        assertEquals(listOf("trading"), money.accountOrder)
        assertTrue(money.complete)
    }

    @Test
    fun aStaleReadingMakesTheFrameNotCurrent() {
        val money = WalletMoney.compose(fixture("02-atlas-stale"))
        assertEquals("169130000", money.total.settledMicro)
        assertFalse(money.total.current)
        assertFalse(money.current)
    }

    /** A total the server could not prove is served empty: unknown, never the USDC side alone. */
    @Test
    fun anUnprovenTotalIsUnknown() {
        val usd = arcaJson.parseToJsonElement("""{"currency":"USD","cashMicro":"127630000","movingMicro":"0","tradingMicro":"41500000","totalMicro":"","complete":false,"current":false,"staleAt":"2026-11-29T20:16:03.123000Z"}""")
        val wire = JsonObject(arcaJson.parseToJsonElement(raw("01-atlas-current")).jsonObject + ("usdTotals" to usd))
        val money = WalletMoney.compose(arcaJson.decodeFromString(WalletSnapshot.serializer(), wire.toString()))
        assertNull(money.total.settledMicro)
        assertFalse(money.complete)
    }
}
