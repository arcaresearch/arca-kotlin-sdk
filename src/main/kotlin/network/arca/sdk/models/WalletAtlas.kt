package network.arca.sdk.models

import kotlinx.serialization.Serializable

// The wallet snapshot's Zero side (documents/contracts/atlas-user-owned-accounts.md,
// "The wallet snapshot" and "Times and staleness"): the owner's ATLAS wallet,
// whose Main account is a second Cash in USDT, and its ATLAS trading accounts.
// ATLAS is not available yet. [WalletSnapshot.cashBalances] and
// [WalletSnapshot.atlas] are present only for an owner with an ATLAS wallet;
// a snapshot without them decodes exactly as before, and every field below
// has a default.
//
// Cash balances retain their currencies. Use the optional server-composed
// usdTotals for a combined USD display; available money remains per side.
//
// Staleness: a Zero-side figure is only as fresh as Arca's last read of the
// venue, and no new snapshot is pushed when a reading only ages. A figure is
// current only while `current` is true and the device's clock is before
// `staleAt` (`Instant.now() < Instant.parse(staleAt)`). Past it, keep showing
// the amount, marked as of `asOf`: an old balance, never zero and never hidden.

/** Which Cash a [WalletCashBalance] is. */
public enum class WalletCashSide(public val wire: String) {
    /** The HyperEVM Cash, in USDC. */
    HYPEREVM("hyperevm"),

    /** The Zero-side Cash: the ATLAS wallet's Main account, in USDT. */
    ZERO("zero");

    public companion object {
        public fun fromWire(value: String): WalletCashSide? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * One of the owner's Cash balances with its currency; amounts are micro-units
 * of [currency]. The `hyperevm` entry repeats `cash.balances` and carries no
 * times: its freshness is the `cash` block's. On the `zero` entry, [asOf] is
 * the venue's time for the figure (null when it gave none), [readAt] when
 * Arca read the venue and [staleAt] the instant after which the figure must
 * not be shown as current. [current] is whether it was current when the
 * snapshot was composed.
 */
@Serializable
public data class WalletCashBalance(
    val side: String = "",
    val currency: String = "",
    val venue: String? = null,
    val address: String? = null,
    val arcaId: String? = null,
    val arcaPath: String? = null,
    /** The ATLAS wallet's state, on the zero side only. */
    val state: String? = null,
    val amountMicro: String = "0",
    val availableMicro: String = "0",
    val asOf: String? = null,
    val readAt: String? = null,
    val staleAt: String? = null,
    val current: Boolean = false,
) {
    /** Null for a side this SDK predates. */
    val typedSide: WalletCashSide? get() = WalletCashSide.fromWire(side)
}

/**
 * The snapshot's Zero side. [readAt] is when Arca read the venue for the
 * whole block; [staleAt] is when its first figure stops being current.
 * Figures are micro-USDT and never part of the snapshot's USDC `totals` or
 * `accounting`.
 */
@Serializable
public data class WalletAtlas(
    val venue: String = "",
    val currency: String = "",
    val wallet: WalletAtlasWallet = WalletAtlasWallet(),
    val accounts: List<WalletAtlasAccount> = emptyList(),
    val slots: WalletAtlasSlots = WalletAtlasSlots(),
    val totals: WalletAtlasTotals = WalletAtlasTotals(),
    val readAt: String = "",
    val staleAt: String = "",
) {
    /** The account with this `arcaId`, if the block lists it. */
    public fun account(arcaId: String): WalletAtlasAccount? = accounts.firstOrNull { it.arcaId == arcaId }
}

/** The owner's ATLAS wallet. [blockedBy] names what stops money leaving it. */
@Serializable
public data class WalletAtlasWallet(
    val address: String = "",
    val state: String = "",
    val termsCurrent: Boolean = false,
    val cashKeys: String = "",
    val blockedBy: List<WalletAtlasBlock> = emptyList(),
)

/** Something that stops money leaving the ATLAS wallet. */
@Serializable
public data class WalletAtlasBlock(
    val reason: String = "",
    val objectId: String? = null,
)

/**
 * One ATLAS trading account, set-aside ones included (`state == "set_aside"`).
 * [accountAddress] is empty until the venue has the account; [agentAddress]
 * is Arca's trading key for it, empty until one has been issued. [balances]
 * is null when the account has no figure. Its `equityMicro` is Arca's ledger
 * figure: `totalMicro` plus the open profit and loss of the account's
 * positions at the marks Arca has stored, and `totalMicro` itself with no
 * position open. [asOf] is the time of the oldest mark that equity used, or,
 * with no position valued, the venue's time for its reading. [current] is
 * false when a position could not be valued.
 */
@Serializable
public data class WalletAtlasAccount(
    val arcaId: String = "",
    val arcaPath: String = "",
    val labels: Map<String, String>? = null,
    val accountAddress: String = "",
    val agentAddress: String = "",
    val state: String = "",
    val trading: String = "",
    val delegation: String = "",
    val balances: WalletAtlasBalances? = null,
    val asOf: String? = null,
    val current: Boolean = false,
    val setAsideAt: String = "",
    val reusedAt: String = "",
)

/** An ATLAS account's balances, micro-USDT integer strings. */
@Serializable
public data class WalletAtlasBalances(
    val totalMicro: String = "0",
    val availableMicro: String = "0",
    val equityMicro: String = "0",
)

/** The wallet's trading accounts against the venue's allowance of sub-accounts. */
@Serializable
public data class WalletAtlasSlots(
    val limit: Int = 0,
    val inUse: Int = 0,
    val setAside: Int = 0,
)

/** `totalMicro = cashMicro + tradingMicro` in micro-USDT; set-aside accounts are not counted. */
@Serializable
public data class WalletAtlasTotals(
    val cashMicro: String = "0",
    val tradingMicro: String = "0",
    val totalMicro: String = "0",
    val complete: Boolean = false,
    val current: Boolean = false,
)

/** The server-composed wallet total in micro-USD, counting USDC and USDT at par. Availability remains per side; respect complete, current and staleAt. */
@Serializable
public data class WalletUSDTotals(
    val currency: String = "USD",
    val cashMicro: String = "0",
    val movingMicro: String = "0",
    val tradingMicro: String = "0",
    val totalMicro: String = "0",
    val complete: Boolean = false,
    val current: Boolean = false,
    val staleAt: String = "",
    /** Coherent source-wallet contribution. When present, totalMicro includes source + cash + moving + trading without changing Cash or availability. Null on older custody-scope totals. */
    val sourceMicro: String? = null,
)
