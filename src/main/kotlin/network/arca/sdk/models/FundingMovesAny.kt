package network.arca.sdk.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

// Moves between any two ends (moves contract revision 11). The user moves money from
// anywhere to anywhere: Cash, any Hyperliquid account, any ATLAS account. Each is one move,
// with one receipt, one fee and one time; Arca plans the legs, and the app never sees a
// crossing or a route between the two Cash sides. Behind a realm flag that starts off.

/**
 * One end of a move between any two ends. Cash names nothing: it is the user's one Cash,
 * wherever Arca holds it. A trading end names its venue (`hyperliquid` or `gll`, ATLAS) and
 * the account's object id.
 */
@Serializable
public data class FundingV9MoveEnd(
    val kind: String,
    val venue: String? = null,
    val arcaId: String? = null,
) {
    public companion object {
        /** The user's one Cash. */
        public val CASH: FundingV9MoveEnd = FundingV9MoveEnd("cash")
        public const val VENUE_HYPERLIQUID: String = "hyperliquid"
        public const val VENUE_ATLAS: String = "gll"

        /** A trading account: venue `hyperliquid` or `gll`. */
        public fun trading(venue: String, arcaId: String): FundingV9MoveEnd = FundingV9MoveEnd("trading", venue, arcaId)

        internal fun fromJson(value: JsonObject?): FundingV9MoveEnd? {
            fun string(key: String) = (value?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
            val kind = string("kind") ?: return null
            return FundingV9MoveEnd(kind, string("venue"), string("arcaId")).takeIf { it.isValid }
        }

        /** Throws unless the two ends are a valid, different pair, and not Cash to Cash. */
        public fun validate(from: FundingV9MoveEnd, to: FundingV9MoveEnd) {
            require(from.isValid && to.isValid) { "A move end is cash (naming nothing) or trading (venue hyperliquid or gll, and an arcaId)" }
            require(from != to) { "A move's two ends differ, and Cash to Cash is not a move" }
        }
    }

    internal val isValid: Boolean get() = when (kind) {
        "cash" -> venue == null && arcaId == null
        "trading" -> (venue == VENUE_HYPERLIQUID || venue == VENUE_ATLAS) && !arcaId.isNullOrEmpty() && arcaId == arcaId.trim()
        else -> false
    }
}

/**
 * The one fee, in micro-USD: every cost the user pays, summed. Never negative.
 * [oneTimeSetupRaw] is the part that is a one-time setup (HyperCore's 1 USDC account
 * activation on an address's first send), shown on its own line; `"0"` when none.
 * [allowanceRaw], on a quote that pays the transfer service's solver, is the part that is not
 * a cost: what the solver is sent above the price read for the quote. The solver delivers for
 * it, and what arrives above the amount stays with the user at the destination. Null when the
 * move pays no solver.
 */
@Serializable
public data class FundingV9MoveFee(val amountRaw: String = "", val oneTimeSetupRaw: String = "", val allowanceRaw: String? = null)

/**
 * [amountRaw] is micro-USD, what the destination receives. [debitRaw], in its place, is what
 * leaves the source with the fees: the quote then answers the `amountRaw` that arrives for it,
 * and its `debitRaw` is the one asked (a few units under when a solver's price cannot meet it
 * exactly, never over). Give one of the two.
 */
public data class FundingV9AnyMoveQuoteRequest(
    val from: FundingV9MoveEnd,
    val to: FundingV9MoveEnd,
    val amountRaw: String? = null,
    val debitRaw: String? = null,
)

/**
 * One leg of a quoted move. [sendRaw] is exactly what it moves out of its source, micro-USD;
 * for the leg that pays the transfer service's solver it is exactly the SendAsset amount.
 * [expect] is present on a leg someone signs.
 */
@Serializable
public data class FundingV9MoveQuoteLeg(
    val index: Int = -1,
    val signer: String = "",
    val sendRaw: String = "",
    val expect: FundingV9MoveLegExpect? = null,
    /**
     * Present on a leg that pays the transfer service's solver (the SendAsset, and the ATLAS
     * transfer to the service's account): what it must deliver, micro-USD. The whole
     * `amountRaw`, or on Cash to a Hyperliquid account only the shortfall drawn from ATLAS.
     */
    val deliverRaw: String? = null,
    /**
     * A new ATLAS wallet signs the transfer service's Enable Trading on this leg before its
     * SendAsset: two owner actions in turn on the same leg index, both counted in `signatures`.
     */
    val enableTradingFirst: Boolean = false,
)

/**
 * What a signed leg's document must say. [kind] is `v9_move`, `hypercore_send_asset` or
 * `atlas_transfer`; [destination] is the address it pays (lowercase); [amountRaw] is
 * micro-USD (for the SendAsset, convert it to the document's decimal amount before comparing).
 */
@Serializable
public data class FundingV9MoveLegExpect(
    val kind: String = "",
    val destination: String = "",
    val token: String = "",
    val amountRaw: String = "",
    /** The source the user reviewed (all fields `""` when the server sends none). */
    val from: FundingV9MoveLegFrom = FundingV9MoveLegFrom(),
)

/**
 * A signed leg's source. On a `v9_move`, [arcaId] and [localId]: check the document's
 * `from.localId` against the local id of the account the app showed by that [arcaId]. On an
 * `atlas_transfer`, [address], the paying account: check it against the prepared request's
 * source. Empty on the SendAsset, whose source is the signer's own address.
 */
@Serializable
public data class FundingV9MoveLegFrom(val arcaId: String = "", val localId: String = "", val address: String = "")

/**
 * The price of a move between any two ends. Before the user confirms, show the amount, the
 * fee (with [FundingV9MoveFee.oneTimeSetupRaw] on its own line when it is not `"0"`), the
 * time, and [signatures], how many signatures the user gives over the whole move. [debitRaw]
 * is what leaves the source: `amountRaw + fee.amountRaw`. A field an older server omits reads
 * as `""` or 0.
 */
@Serializable
public data class FundingV9AnyMoveQuote(
    /**
     * Exactly what the destination receives when Arca's own transfer ends the move; at least
     * this when a solver's delivery ends it (ATLAS to a Hyperliquid account), which then
     * delivers up to [expectedRaw].
     */
    val amountRaw: String = "",
    /** What the destination is expected to receive; equals [amountRaw] when Arca's own transfer ends the move. `""` from an older server. */
    val expectedRaw: String = "",
    val currency: String = "",
    val fee: FundingV9MoveFee = FundingV9MoveFee(),
    val debitRaw: String = "",
    val typicalSeconds: Long = 0,
    val maxSeconds: Long = 0,
    val signatures: Int = 0,
    val minimumRaw: String = "",
    val maxRaw: String = "",
    /**
     * The most that can leave the source now, fees included: the upper bound of a request's
     * `debitRaw`, and a Max that takes the fees from what is sent. `""` from an older server.
     */
    val maxDebitRaw: String = "",
    val expiresAt: Long = 0,
    /** The move's steps in order; [check] checks them. */
    val legs: List<FundingV9MoveQuoteLeg> = emptyList(),
    /**
     * Why [maxDebitRaw] is less than the source holds, beyond the move's own costs:
     * [CASH_PART_UNREACHABLE] when a part of Cash cannot reach this destination yet (the HyperEVM
     * part into an ATLAS account until the transit route serves the wallet, or on a route that
     * crosses, the other part while it holds less than 1 USDT). `""` when all of it can go. An
     * app says so beside its Max.
     */
    val maxReason: String = "",
) {
    public companion object {
        public const val CASH_PART_UNREACHABLE: String = "cash_part_unreachable"
        /**
         * The transfer service's HyperCore solver, the only destination a
         * `hypercore_send_asset` leg may pay (moves contract revision 11, read 2026-11-30).
         * Arca pins it too; if it changes, both sides fail closed until a pin update ships.
         */
        public const val SOLVER_ADDRESS: String = "0xb070aee25ce435e3c6cbfd2376639f7e23358ecf"
        /**
         * The transfer service's ATLAS account, the only recipient of an ATLAS transfer out of
         * Main that the service submits itself (whose owner action has no request). Signing
         * registry revision 7, `atlasServiceTransfers[].toAccounts`. Equal to the solver today
         * but a separate pin, so the two can diverge.
         */
        public const val ATLAS_SERVICE_ACCOUNT: String = "0xb070aee25ce435e3c6cbfd2376639f7e23358ecf"
        private val address = Regex("0x[0-9a-f]{40}")
    }

    /**
     * Throws for a quote for a move from [from] that a signing app must not act on: no legs,
     * legs out of order, an unknown signer, a signed leg with no `expect` or of an unknown kind,
     * a `v9_move` leg whose `expect.from` is not the move's source (`arcaId` other than
     * [from]'s, or no `localId`), an [expectedRaw] below [amountRaw], a signature count (an
     * `enableTradingFirst` leg counting twice)
     * that is not the signed legs', a leg sending more than [debitRaw], a SendAsset paying
     * anyone but [SOLVER_ADDRESS] or with an `expect.amountRaw` other than `sendRaw`, and, on
     * every leg that pays the solver (the SendAsset, and an `atlas_transfer` to
     * [ATLAS_SERVICE_ACCOUNT]), a `deliverRaw` above [amountRaw] or `sendRaw` outside
     * `deliverRaw ≤ sendRaw ≤ debitRaw − fee.oneTimeSetupRaw`. With no `deliverRaw` the leg
     * must deliver [amountRaw] (a better price stays in Cash).
     */
    public fun check(from: FundingV9MoveEnd) {
        val amount = moveRaw(amountRaw)
        val debit = moveRaw(debitRaw)
        val setup = moveRaw(fee.oneTimeSetupRaw)
        require(setup <= debit) { "Refused move quote: amounts" }
        require(legs.isNotEmpty()) { "Refused move quote: no legs" }
        if (expectedRaw.isNotEmpty()) require(runCatching { moveRaw(expectedRaw) >= amount }.getOrDefault(false)) { "Refused move quote: expected amount" }
        var signed = 0
        legs.forEachIndexed { i, leg ->
            val send = moveRaw(leg.sendRaw)
            require(leg.index == i && send <= debit) { "Refused move quote: leg $i" }
            if (leg.signer == "none") return@forEachIndexed
            require(leg.signer == "you" || leg.signer == "your ATLAS wallet") { "Refused move quote: leg $i signer" }
            signed += if (leg.enableTradingFirst) 2 else 1
            val e = leg.expect
            require(e != null && e.kind in listOf("v9_move", "hypercore_send_asset", "atlas_transfer") && e.token.isNotEmpty() &&
                address.matches(e.destination) && e.destination.drop(2).any { it != '0' } && runCatching { moveRaw(e.amountRaw) }.isSuccess) {
                "Refused move quote: leg $i expected document"
            }
            if (e.kind == "v9_move") {
                require(from.kind == "trading" && !from.arcaId.isNullOrEmpty() && e.from.arcaId == from.arcaId && e.from.localId.isNotEmpty()) {
                    "Refused move quote: leg $i is not from the move's source"
                }
            }
            if (e.kind == "hypercore_send_asset") {
                require(e.destination == SOLVER_ADDRESS && e.amountRaw == leg.sendRaw) { "Refused move quote: leg $i pays another solver" }
            }
            if (e.kind == "hypercore_send_asset" || (e.kind == "atlas_transfer" && e.destination == ATLAS_SERVICE_ACCOUNT)) {
                val deliver = leg.deliverRaw?.takeIf { it.isNotEmpty() }?.let { d ->
                    runCatching { moveRaw(d) }.getOrNull()?.takeIf { it <= amount } ?: throw IllegalArgumentException("Refused move quote: leg $i delivers more than the amount")
                } ?: amount
                require(send >= deliver && send <= debit - setup) { "Refused move quote: leg $i pays the solver outside its bounds" }
            }
        }
        require(signed == signatures) { "Refused move quote: signature count" }
    }

    /**
     * Throws for an owner action that is not this reviewed quote's, for a move from [from]: no
     * `legIndex`, a leg the quote does not sign, an `expect` (its `from` included) that differs
     * from that leg's other than by a lower `amountRaw` (after a short credit later legs move
     * only what arrived, never more), a `document` other than that `expect`'s kind, or an `atlas_transfer` with
     * no request (the transfer service submits it) paying anyone but [ATLAS_SERVICE_ACCOUNT]. An
     * `atlas_enable_trading` action is accepted only on a leg marked `enableTradingFirst`, with
     * a request and typed data; check it with your existing Enable Trading check. Run it, then
     * check `typedData` against `expect` (and an `atlas_transfer`'s `request` against
     * `expect.from.address`) and your own pins, before asking the user to sign.
     */
    public fun checkOwnerAction(action: FundingV9AtlasOwnerAction, from: FundingV9MoveEnd) {
        check(from)
        val i = action.legIndex
        require(i != null && i in legs.indices) { "Refused owner action: no such leg" }
        if (action.document == "atlas_enable_trading") {
            require(legs[i].enableTradingFirst && action.request.isNotEmpty() && action.typedData.isNotEmpty()) { "Refused owner action: no Enable Trading on leg $i" }
            return
        }
        val want = legs[i].expect
        val got = action.expect
        val atMost = want != null && got != null && got.copy(amountRaw = want.amountRaw) == want &&
            runCatching { moveRaw(got.amountRaw).let { it.signum() > 0 && it <= moveRaw(want.amountRaw) } }.getOrDefault(false)
        require(want != null && atMost && action.typedData.isNotEmpty() &&
            (action.document == null || action.document == want.kind)) { "Refused owner action: not the reviewed leg $i" }
        require(want.kind != "atlas_transfer" || action.request.isNotEmpty() || want.destination == ATLAS_SERVICE_ACCOUNT) {
            "Refused owner action: a service-submitted ATLAS transfer to ${want.destination}"
        }
    }

    /**
     * Copies the reviewed terms into a request between the same two ends. Throws for a quote
     * with no amount or fee, an amount outside its bounds, a debit that is not the amount plus
     * the fee, a one-time setup larger than the fee, no expiry, or legs [check] refuses. For a
     * Move back, pass [backOf], the stopped move's id.
     */
    public fun request(requestId: String, from: FundingV9MoveEnd, to: FundingV9MoveEnd, backOf: String? = null): FundingV9AnyMoveRequest {
        require(requestId.isNotBlank() && requestId.length <= 100) { "A move request ID is required (at most 100 characters)" }
        FundingV9MoveEnd.validate(from, to)
        val amount = moveRaw(amountRaw)
        val fee = moveRaw(this.fee.amountRaw)
        require(expiresAt > 0 && amount.signum() > 0 && amount >= moveRaw(minimumRaw) && amount <= moveRaw(maxRaw) &&
            moveRaw(this.fee.oneTimeSetupRaw) <= fee && amount + fee == moveRaw(debitRaw)) { "Invalid move quote" }
        check(from)
        return FundingV9AnyMoveRequest(requestId, from, to, amountRaw, this.fee.amountRaw, expiresAt, backOf, this.fee.oneTimeSetupRaw)
    }
}

/**
 * Admits a reviewed quote: [feeRaw] and [quoteExpiresAt] echo its `fee.amountRaw` and
 * `expiresAt`. Keep [requestId] across a lost reply. [backOf] makes it the Move back of a
 * stopped move: [from] is where that move's money rests and [to] its source; a move is moved
 * back once. [oneTimeSetupRaw] echoes the quote's `fee.oneTimeSetupRaw`: with it, a one-time
 * setup paid since the review answers `V9_MOVE_QUOTE_CHANGED` instead of a move whose legs are
 * not the reviewed ones.
 */
public data class FundingV9AnyMoveRequest(
    val requestId: String,
    val from: FundingV9MoveEnd,
    val to: FundingV9MoveEnd,
    val amountRaw: String,
    val feeRaw: String,
    val quoteExpiresAt: Long,
    val backOf: String? = null,
    val oneTimeSetupRaw: String? = null,
)

/**
 * One step of a move between any two ends, in order. A leg names no venue or route. [state]
 * is `pending` (not reached yet), `waiting_for_signature` (only the current leg, at most one
 * at a time), `in_progress`, `done` or `stopped` (it moved nothing: on the first leg the move
 * is `failed`, later it is `stopped`); [signer] is `none`, `you` or `your ATLAS wallet`.
 */
@Serializable
public data class FundingV9MoveLeg(
    val index: Int = 0,
    val state: String = "",
    val signer: String = "",
    /** The quote's `sendRaw` and `expect` for this leg, when the server repeats them. */
    val sendRaw: String? = null,
    val expect: FundingV9MoveLegExpect? = null,
)

/**
 * Where a stopped move's money is, always somewhere the user owns: [place] `cash`, `account`
 * ([arcaId] names it) or `your_wallet`. The app offers Finish, which continues the same move,
 * and Move back, a new move.
 */
@Serializable
public data class FundingV9MoveRestsIn(val place: String = "", val arcaId: String? = null, val amountRaw: String = "")

/**
 * Stages of a move between any two ends (`operation.stage`). [WAITING_FOR_SIGNATURE],
 * [IN_PROGRESS] and [NEEDS_ATTENTION] are status `pending`; [COMPLETED] is `succeeded`;
 * [STOPPED] is `stopped`; [FAILED] is `failed`.
 */
public object FundingV9MoveStages {
    /** A leg waits for the user's signature (`ownerAction` names it). */
    public const val WAITING_FOR_SIGNATURE: String = "waiting_for_signature"
    /** Legs are running; the money is in transit. */
    public const val IN_PROGRESS: String = "in_progress"
    /** The destination received `amountRaw`. */
    public const val COMPLETED: String = "completed"
    /** A middle leg could not run; `move.restsIn` says where the money is. Nothing is lost. */
    public const val STOPPED: String = "stopped"
    /** The first leg did not run. Nothing moved. */
    public const val FAILED: String = "failed"
    /** A leg is late past its bound: in transit, never failed or returned. */
    public const val NEEDS_ATTENTION: String = "needs_attention"
}

internal fun moveRaw(value: String): BigInteger {
    require(value.length in 1..77 && value.all { it in '0'..'9' } && (value.length == 1 || value.first() != '0')) {
        "Amounts must be canonical nonnegative raw-unit integer strings"
    }
    return value.toBigInteger().also { require(it.bitLength() <= 255) { "Raw amount exceeds the supported integer range" } }
}
