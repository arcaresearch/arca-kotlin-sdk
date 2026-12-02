package network.arca.sdk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.WalletAtlasSlots
import network.arca.sdk.models.WalletAtlasTotals
import network.arca.sdk.models.WalletCashSide
import network.arca.sdk.models.WalletMoney
import network.arca.sdk.models.WalletSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant

/**
 * The wallet snapshot's Zero side (documents/contracts/atlas-user-owned-accounts.md).
 * The fixtures are composed by the server's own WalletSnapshot
 * (sdk/testdata/wallet-atlas/regenerate.sh) and shared with the Go,
 * TypeScript and Swift SDKs.
 */
class WalletAtlasTest {
    /** Reached from the Gradle project directory inside the monorepo; skipped standalone. */
    private val fixturesDirectory = File("../testdata/wallet-atlas")

    private fun raw(name: String): String {
        val file = File(fixturesDirectory, "$name.json")
        assumeTrue(file.isFile, "fixtures not present at ${file.absolutePath}")
        return file.readText()
    }

    private fun fixture(name: String): WalletSnapshot = arcaJson.decodeFromString(WalletSnapshot.serializer(), raw(name))

    private fun encoded(snapshot: WalletSnapshot): JsonObject =
        arcaJson.parseToJsonElement(arcaJson.encodeToString(WalletSnapshot.serializer(), snapshot)).jsonObject

    @Test
    fun snapshotRetainsCombinedUSDTotals() {
        val base = fixture("00-without-atlas")
        val total = arcaJson.parseToJsonElement("""{"currency":"USD","cashMicro":"225000000","movingMicro":"5000000","tradingMicro":"41500000","totalMicro":"271500000","complete":true,"current":false,"staleAt":"2026-11-29T20:16:03.123000Z"}""")
        val cash = arcaJson.parseToJsonElement("""[{"side":"zero","arcaId":"obj_cash","arcaPath":"/cash"}]""")
        val wire = JsonObject(arcaJson.parseToJsonElement(raw("00-without-atlas")).jsonObject + ("usdTotals" to total) + ("cashBalances" to cash))
        val got = arcaJson.decodeFromString(WalletSnapshot.serializer(), wire.toString())
        assertEquals("obj_cash", got.cashBalances?.first()?.arcaId)
        assertEquals("/cash", got.cashBalances?.first()?.arcaPath)
        assertEquals("271500000", got.usdTotals?.totalMicro)
        assertEquals(false, got.usdTotals?.current)
        assertNull(got.usdTotals?.sourceMicro)
        assertEquals(base.totals, got.totals)
        assertNull(base.usdTotals)

        val wholeTotal = arcaJson.parseToJsonElement("""{"currency":"USD","sourceMicro":"7000000","cashMicro":"225000000","movingMicro":"5000000","tradingMicro":"41500000","totalMicro":"278500000","complete":true,"current":false,"staleAt":"2026-11-29T20:16:03.123000Z"}""")
        val wholeWire = JsonObject(wire + ("usdTotals" to wholeTotal))
        val whole = arcaJson.decodeFromString(WalletSnapshot.serializer(), wholeWire.toString())
        assertEquals("7000000", whole.usdTotals?.sourceMicro)
        assertEquals("278500000", whole.usdTotals?.totalMicro)
        assertEquals(got.usdTotals?.cashMicro, whole.usdTotals?.cashMicro)
        assertEquals(got.cash, whole.cash)
        assertEquals(got.totals, whole.totals)
        val roundTrip = arcaJson.decodeFromString(WalletSnapshot.serializer(), encoded(whole).toString())
        assertEquals("7000000", roundTrip.usdTotals?.sourceMicro)
    }

    @Test
    fun aSnapshotWithoutTheZeroSideDecodesAsBefore() {
        val without = fixture("00-without-atlas")
        assertNull(without.cashBalances)
        assertNull(without.atlas)
        val json = encoded(without)
        assertFalse("cashBalances" in json)
        assertFalse("atlas" in json)
    }

    @Test
    fun theZeroSideLeavesTheRestOfTheSnapshotUnchanged() {
        val with = fixture("01-atlas-current")
        assertNotNull(with.cashBalances)
        assertNotNull(with.atlas)
        assertNotNull(with.usdTotals)
        // The routes between the two Cash accounts come with the Zero side.
        assertEquals(2, with.cashRoutes?.size)
        assertEquals(fixture("00-without-atlas"), with.copy(cashBalances = null, atlas = null, usdTotals = null, cashRoutes = null))
    }

    @Test
    fun bothCashBalancesWithTheirCurrenciesNeverAdded() {
        val snapshot = fixture("01-atlas-current")
        val balances = snapshot.cashBalances!!
        assertEquals(2, balances.size)
        val (usdc, usdt) = balances
        assertEquals(WalletCashSide.HYPEREVM, usdc.typedSide)
        assertEquals("USDC", usdc.currency)
        assertEquals(snapshot.cash.balances.confirmedMicro, usdc.amountMicro)
        assertNull(usdc.asOf)
        assertNull(usdc.staleAt)
        assertEquals(WalletCashSide.ZERO, usdt.typedSide)
        assertEquals("USDT", usdt.currency)
        assertEquals("gll", usdt.venue)
        assertEquals("0xaa", usdt.address)
        assertEquals("active", usdt.state)
        assertEquals("125000000", usdt.amountMicro)
        assertEquals("125000000", usdt.availableMicro)
        assertEquals("2026-11-29T20:15:03.123000Z", usdt.asOf)
        assertEquals("2026-11-29T20:15:04.123000Z", usdt.readAt)
        // The amount is the ledger's balance of the Cash object. It does not
        // age: staleAt is one fixed instant far ahead, on every figure.
        assertEquals("obj_atlas_cash", usdt.arcaId)
        assertEquals("2099-12-31T23:59:59.999999Z", usdt.staleAt)
        assertEquals(usdt.staleAt, snapshot.usdTotals?.staleAt)
        assertTrue(usdt.current)
        // `totals` stays the USDC side alone; the money frame shows Cash as
        // one, both balances at par, from `usdTotals`.
        assertEquals(usdc.amountMicro, snapshot.totals.cashMicro)
        assertEquals("127630000", snapshot.usdTotals?.cashMicro)
        val with = WalletMoney.compose(snapshot)
        val without = WalletMoney.compose(fixture("00-without-atlas"))
        assertEquals("127630000", with.cash.settledMicro)
        assertEquals(without.cash.availableMicro, with.cash.availableMicro)
    }

    @Test
    fun theAtlasBlockWithItsTimesAndAccounts() {
        val atlas = fixture("01-atlas-current").atlas!!
        assertEquals("gll", atlas.venue)
        assertEquals("USDT", atlas.currency)
        assertEquals("2026-11-29T20:15:04.123000Z", atlas.readAt)
        assertEquals("2099-12-31T23:59:59.999999Z", atlas.staleAt)
        assertEquals("0xaa", atlas.wallet.address)
        assertEquals("active", atlas.wallet.state)
        assertTrue(atlas.wallet.termsCurrent)
        assertEquals("owner_only", atlas.wallet.cashKeys)
        assertTrue(atlas.wallet.blockedBy.isEmpty())
        assertEquals(listOf("obj_open", "obj_new", "obj_aside"), atlas.accounts.map { it.arcaId })
        assertEquals(listOf("open", "awaiting_account", "set_aside"), atlas.accounts.map { it.state })
        assertEquals(listOf("0xb1", "", "0xb3"), atlas.accounts.map { it.accountAddress })
        assertEquals(listOf("0xc1", "", ""), atlas.accounts.map { it.agentAddress })
        val open = atlas.account("obj_open")!!
        assertEquals(mapOf("name" to "ATLAS 1"), open.labels)
        assertEquals("41500000", open.balances?.equityMicro)
        assertEquals("2026-11-29T20:15:03.123000Z", open.asOf)
        assertNull(atlas.accounts[1].balances)
        assertNull(atlas.accounts[1].labels)
        assertEquals(WalletAtlasSlots(limit = 10, inUse = 2, setAside = 1), atlas.slots)
        assertEquals(WalletAtlasTotals("125000000", "41500000", "166500000", complete = true, current = true), atlas.totals)
    }

    /**
     * The client compares its clock with staleAt. A served balance is the ledger's and does not
     * age, so staleAt is one fixed instant far ahead: three days after the venue last answered
     * the figure is still current.
     */
    @Test
    fun aClientTellsStalenessFromStaleAt() {
        val snapshot = fixture("01-atlas-current")
        val usdt = snapshot.cashBalances!![1]
        val staleAt = Instant.parse(usdt.staleAt)
        fun currentAt(now: Instant) = usdt.current && now.isBefore(staleAt)
        assertTrue(currentAt(Instant.parse(snapshot.atlas!!.readAt).plusSeconds(3 * 86_400)))
        assertTrue(currentAt(staleAt.minusSeconds(1)))
        assertFalse(currentAt(staleAt))
    }

    /**
     * 02: the Cash and the open account each hold a balance the USD amount leaves out, so the
     * ledger could not give either whole. The figures are served, not current, and the totals
     * they are part of are not complete. Nothing else makes a served balance not current.
     */
    @Test
    fun aBalanceTheLedgerCouldNotGiveWholeIsServedAndNotCurrent() {
        val snapshot = fixture("02-atlas-stale")
        val usdt = snapshot.cashBalances!![1]
        assertFalse(usdt.current)
        assertEquals("125000000", usdt.amountMicro)
        assertEquals("2099-12-31T23:59:59.999999Z", usdt.staleAt)
        assertFalse(snapshot.atlas!!.totals.current)
        assertFalse(snapshot.atlas!!.totals.complete)
        assertFalse(snapshot.atlas!!.accounts[0].current)
    }

    @Test
    fun aPreCashWalletCarriesTheZeroSide() {
        val snapshot = fixture("03-pre-cash-atlas")
        assertEquals("", snapshot.boundaryId)
        assertEquals(listOf("USDC" to "0", "USDT" to "125000000"), snapshot.cashBalances!!.map { it.currency to it.amountMicro })
        assertNotNull(snapshot.atlas)
    }

    @Test
    fun aSparseZeroSideStillDecodes() {
        val base = raw("00-without-atlas").trim().removeSuffix("}")
        val snapshot = arcaJson.decodeFromString(WalletSnapshot.serializer(), "$base,\"cashBalances\":[{\"side\":\"zero\",\"future\":1}],\"atlas\":{\"wallet\":{}}}")
        assertEquals("0", snapshot.cashBalances!![0].amountMicro)
        assertFalse(snapshot.cashBalances!![0].current)
        assertTrue(snapshot.atlas!!.accounts.isEmpty())
    }

    /** The Cash allocation record with every member, written by the server's own types. */
    @Test
    fun theCashAccountDecodesEveryMember() {
        val a = arcaJson.decodeFromString(network.arca.sdk.models.WalletCashAccount.serializer(), raw("07-cash-account"))
        assertEquals(3L, a.permissionVersion)
        assertEquals(1796001900L, a.recoveryReadyAt)
        assertTrue(a.recoveryCommitted)
        assertEquals("2600000", a.defaultAvailableMicro)
        assertEquals("0x000000000000000000000000000000000000000d", a.depositAddresses.first().address)
        assertEquals("30000", a.depositAddresses.first().pendingBalance)
        assertTrue(a.depositAddresses.first().preferred)
        assertEquals(listOf("opr_1", "opr_2"), a.activity.map { it.operationId })
        assertEquals("auto_deposit", a.activity[0].attribution)
        assertEquals("consent_expired", a.activity[1].reason)
        assertNull(a.activity[1].amount)
        val old = arcaJson.decodeFromString(network.arca.sdk.models.WalletCashAccount.serializer(), """{"arcaPath":"/u/cash","accountStatus":"active"}""")
        assertTrue(old.depositAddresses.isEmpty())
    }
}
