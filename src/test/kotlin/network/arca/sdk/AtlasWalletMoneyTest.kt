package network.arca.sdk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.MoneyChange
import network.arca.sdk.models.MoneyCounterparty
import network.arca.sdk.models.MoneyFigure
import network.arca.sdk.models.MoneyLegStage
import network.arca.sdk.models.MoneyPrediction
import network.arca.sdk.models.WalletEndpoint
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

    /**
     * Review finding 5 (2026-11-30): combined Cash took its figure from `usdTotals` but its
     * freshness and time from the HyperEVM Cash alone, so a stale ATLAS part showed as
     * current. Combined Cash is current only while every part is, and as of its oldest part.
     */
    @Test
    fun combinedCashIsNotCurrentWhenTheAtlasPartIsStale() {
        val stale = WalletMoney.compose(fixture("02-atlas-stale"))
        assertFalse(stale.cash.current)
        assertEquals("2026-11-29T20:15:03.123000Z", stale.cash.asOf)
        val current = WalletMoney.compose(fixture("01-atlas-current"))
        assertTrue(current.cash.current)
        assertEquals("2026-11-29T20:15:03.123000Z", current.cash.asOf)
        assertEquals("2026-11-29T20:15:04.000000Z", WalletMoney.compose(fixture("00-without-atlas")).cash.asOf)
    }

    @Test
    fun aStaleReadingMakesTheFrameNotCurrent() {
        val money = WalletMoney.compose(fixture("02-atlas-stale"))
        assertEquals("169130000", money.total.settledMicro)
        assertFalse(money.total.current)
        assertFalse(money.current)
    }

    /** A total the SDK cannot vouch for at all (components served empty) is unknown, never the USDC side alone. */
    @Test
    fun anUnprovenTotalIsUnknown() {
        val usd = arcaJson.parseToJsonElement("""{"currency":"USD","cashMicro":"","movingMicro":"","tradingMicro":"","totalMicro":"","complete":false,"current":false,"staleAt":"2026-11-29T20:16:03.123000Z"}""")
        val wire = JsonObject(arcaJson.parseToJsonElement(raw("01-atlas-current")).jsonObject + ("usdTotals" to usd))
        val money = WalletMoney.compose(arcaJson.decodeFromString(WalletSnapshot.serializer(), wire.toString()))
        assertNull(money.total.settledMicro)
        assertNull(money.cash.settledMicro)
        assertFalse(money.complete)
    }

    /**
     * 2026-11-30, Gobi Live: an unfunded ATLAS wallet made `usdTotals` appear, the server
     * could not prove the source wallet's part and served the total empty, and the owner's
     * known Cash and total showed as unavailable. From that server's frame (two Hyperliquid
     * accounts, an unproven source) the total is the custody total, not current; from a
     * server with the fix it is served.
     */
    @Test
    fun anUnprovenSourceDoesNotBlankTheTotal() {
        val before = WalletMoney.compose(fixture("06-atlas-unproven-source-before-fix"))
        assertEquals("400240000", before.total.settledMicro)
        assertFalse(before.total.current)
        assertEquals("usd_custody", before.total.source)
        assertEquals("2630000", before.cash.settledMicro)
        assertEquals(listOf("trading", "trading2"), before.accountOrder)
        val fixed = WalletMoney.compose(fixture("05-atlas-unproven-source"))
        assertEquals("400240000", fixed.total.settledMicro)
        assertEquals("usd_totals", fixed.total.source)
        // A source balance that is known but could not be placed (a deposit in flight) keeps the total unknown.
        val gap = WalletMoney.compose(before.snapshot.copy(accounting = before.snapshot.accounting!!.copy(sourceMicro = "1000000000")))
        assertNull(gap.total.settledMicro)
        assertEquals("2630000", gap.cash.settledMicro)
    }

    // Review finding, 2026-11-30: the money frame read in-flight legs only from moving and
    // operations, never from atlasOperations, so an ATLAS move showed nothing arriving or
    // departing; predictions could not name an ATLAS end and were never retired by the
    // frame; change was never set on an ATLAS account.
    @Test
    fun anAtlasMoveShowsInFlightOnItsTwoEnds() {
        val reserved = WalletMoney.compose(fixture("08-atlas-move-reserved"))
        assertEquals(1, reserved.cash.departing.size)
        val departing = reserved.cash.departing[0]
        assertEquals("opr_atlas_move", departing.operationId)
        assertEquals(MoneyLegStage.RESERVED, departing.stage)
        assertEquals("10000000", departing.amountMicro)
        assertEquals("obj_open", (departing.counterparty as MoneyCounterparty.Account).arcaId)
        val arriving = reserved.account("obj_open")!!.arriving.single()
        assertEquals(MoneyLegStage.RESERVED, arriving.stage)
        assertEquals(MoneyCounterparty.Cash, arriving.counterparty)
        assertTrue(reserved.total.arriving.isEmpty())
        assertTrue(reserved.total.departing.isEmpty())

        val booked = WalletMoney.compose(fixture("09-atlas-move-booked"))
        assertTrue(booked.cash.departing.isEmpty())
        assertEquals(listOf(MoneyLegStage.IN_TRANSIT), booked.account("obj_open")!!.arriving.map { it.stage })

        val done = WalletMoney.compose(fixture("10-atlas-move-completed"), previous = booked)
        assertTrue(done.account("obj_open")!!.arriving.isEmpty())
        val change = done.account("obj_open")!!.change!!
        assertEquals(MoneyChange.Cause.Operation("opr_atlas_move", "cash_to_trading"), change.cause)
        assertEquals("succeeded", change.operationStatus)
    }

    // 2026-12-01, the owner's first deposit to a Polygon deposit address: nothing showed for
    // the two minutes it took to reach ATLAS. The deposit is a stored operation from the
    // moment it is at the deposit address, listed in moving and counted in the wallet's total
    // from then on. It is one arriving leg, in transit, on Cash and on the total through every
    // stage; Cash does not hold it until ATLAS credits it. The frame whose Cash includes it
    // retires the leg and names Cash's rise as that deposit's, and the total is what it was.
    @Test
    fun aDepositOnItsWayToAtlasCashIsArrivingUntilTheCashShowsIt() {
        var previous: WalletMoney? = null
        var id: String? = null
        for (name in listOf("11-atlas-deposit-received", "12-atlas-deposit-in-transit", "13-atlas-deposit-delivered")) {
            val money = WalletMoney.compose(fixture(name), previous = previous)
            assertEquals("127630000", money.cash.settledMicro, name)
            assertEquals("194130000", money.total.settledMicro, name)
            assertTrue(money.cash.current, name)
            assertTrue(money.total.current, name)
            val leg = money.cash.arriving.single()
            assertEquals("25000000", leg.amountMicro, name)
            assertEquals("external_to_cash", leg.kind, name)
            assertEquals(MoneyLegStage.IN_TRANSIT, leg.stage, name)
            assertTrue(leg.counterparty is MoneyCounterparty.External, name)
            assertEquals(id ?: leg.operationId, leg.operationId, "one deposit, one id through every stage")
            id = leg.operationId
            assertTrue(money.cash.inMotion, name)
            assertEquals("25000000", money.cash.arrivingMicro, name)
            assertEquals(listOf(leg.operationId), money.total.arriving.map { it.operationId }, name)
            assertTrue(money.cash.departing.isEmpty() && money.total.departing.isEmpty(), name)
            assertTrue(money.account("obj_open")!!.arriving.isEmpty(), name)
            previous = money
        }
        val landed = WalletMoney.compose(fixture("14-atlas-deposit-landed"), previous = previous)
        assertEquals("152630000", landed.cash.settledMicro)
        assertEquals("194130000", landed.total.settledMicro)
        assertTrue(landed.cash.current)
        assertTrue(landed.cash.arriving.isEmpty() && landed.total.arriving.isEmpty())
        assertFalse(landed.cash.inMotion)
        // Cash rose by the deposit; the total already counted it.
        for ((figure, delta) in listOf(landed.cash to "25000000", landed.total to "0")) {
            val change = figure.change!!
            assertEquals(MoneyChange.Cause.Operation(id!!, "external_to_cash"), change.cause)
            assertEquals(delta, change.deltaMicro)
            assertEquals("25000000", change.retired?.amountMicro)
            assertTrue(change.operationStatus != "failed")
        }
    }

    @Test
    fun aPredictionNamesAtlasEndsAndTheFrameRetiresIt() {
        val prediction = MoneyPrediction("req-1", "opr_atlas_move", "cash_to_trading", "10000000",
            from = WalletEndpoint(kind = "cash", address = "0xaa"), to = WalletEndpoint(kind = "trading", arcaId = "obj_open"))
        val before = WalletMoney.compose(fixture("01-atlas-current"), predictions = listOf(prediction))
        val departing = before.cash.departing.single()
        assertTrue(departing.predicted)
        assertEquals("obj_open", (departing.counterparty as MoneyCounterparty.Account).arcaId)
        val arriving = before.account("obj_open")!!.arriving.single()
        assertTrue(arriving.predicted)
        assertEquals(MoneyCounterparty.Cash, arriving.counterparty)

        val framed = WalletMoney.compose(fixture("08-atlas-move-reserved"), predictions = listOf(prediction))
        assertEquals(1, framed.cash.departing.size)
        assertFalse(framed.cash.departing[0].predicted)
    }

    @Test
    fun aChangeInAnAtlasReadingIsTheVenues() {
        val before = fixture("01-atlas-current")
        val atlas = before.atlas!!
        val moved = atlas.accounts[0].copy(balances = atlas.accounts[0].balances!!.copy(equityMicro = "42000000"))
        val after = before.copy(
            watermark = before.watermark.copy(sequence = before.watermark.sequence + 1),
            atlas = atlas.copy(accounts = listOf(moved) + atlas.accounts.drop(1)),
        )
        val money = WalletMoney.compose(after, previous = WalletMoney.compose(before))
        val change = money.account("obj_open")!!.change!!
        assertEquals(MoneyChange.Cause.Venue, change.cause)
        assertEquals("500000", change.deltaMicro)
    }

    // Moves contract revision 10: a crossing carried in chunks has one moving row per chunk,
    // all under the crossing's id. At one end they are one leg, of their summed amount, at the
    // least advanced chunk's stage.
    @Test
    fun aChunkedCrossingIsOneLegPerEnd() {
        val s = fixture("01-atlas-current")
        val hyperevm = WalletEndpoint(kind = "cash", arcaId = s.cashTarget.arcaIdOrNull, arcaPath = s.cashTarget.arcaPath, boundaryId = s.boundaryId)
        val atlas = WalletEndpoint(kind = "cash", address = s.atlas!!.wallet.address)
        val chunked = s.copy(moving = s.moving + listOf(
            network.arca.sdk.models.WalletMoving("opr_crossing", "cash_to_cash", "in_transit", "25000000000", hyperevm, atlas, "USDC"),
            network.arca.sdk.models.WalletMoving("opr_crossing", "cash_to_cash", "reserved", "15000000000", hyperevm, atlas, "USDC"),
        ))
        val money = WalletMoney.compose(chunked)
        val arriving = money.cash.arriving.filter { it.operationId == "opr_crossing" }
        val departing = money.cash.departing.filter { it.operationId == "opr_crossing" }
        assertEquals(listOf("40000000000"), arriving.map { it.amountMicro }); assertEquals(listOf(MoneyLegStage.RESERVED), arriving.map { it.stage })
        assertEquals(listOf("15000000000"), departing.map { it.amountMicro }); assertEquals(listOf(MoneyLegStage.RESERVED), departing.map { it.stage })
        assertTrue((money.total.arriving + money.total.departing).none { it.operationId == "opr_crossing" })
    }

    // Production, 2026-12-04: a move from a Hyperliquid account into an ATLAS account had
    // $2.00 in the owner's own HyperCore address, on its way to ATLAS Cash. Its row named that
    // address external and its `to` ATLAS Cash, and the money frame drew "+$2.00 arriving" on
    // Cash and on the total. The row now names the owner's address `your_wallet` and carries
    // the move's `destination`: the arrival is drawn there alone, never on the total.
    @Test
    fun aMoveBetweenAnyTwoEndsArrivesAtItsDestinationAlone() {
        for (name in listOf("15-any-move-leaving-trading", "16-any-move-in-your-wallet")) {
            val s = fixture(name)
            val money = WalletMoney.compose(s)
            assertEquals("174130000", money.total.settledMicro, name)
            val arriving = money.account("obj_open")!!.arriving.single()
            assertEquals(s.moving[0].operationId, arriving.operationId, name)
            assertEquals("move", arriving.kind, name)
            assertEquals(MoneyLegStage.IN_TRANSIT, arriving.stage, name)
            assertEquals("2000000", arriving.amountMicro, name)
            assertFalse(arriving.counterparty.crossesWallet, name)
            assertTrue((money.total.arriving + money.total.departing + money.cash.arriving + money.cash.departing).isEmpty(), name)
            assertTrue(money.account("trading")!!.departing.isEmpty(), name)
        }
        assertEquals(MoneyCounterparty.Unknown(null), WalletMoney.compose(fixture("16-any-move-in-your-wallet")).account("obj_open")!!.arriving.single().counterparty)
        // Stopped in the owner's own address: counted in the total, drawn nowhere.
        val stopped = WalletMoney.compose(fixture("17-any-move-stopped-in-your-wallet"))
        assertEquals("174130000", stopped.total.settledMicro)
        for (f in listOf(stopped.total, stopped.cash, stopped.account("obj_open")!!, stopped.account("trading")!!)) {
            assertTrue((f.arriving + f.departing).isEmpty())
        }
    }
}
