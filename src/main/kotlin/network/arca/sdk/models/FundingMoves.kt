package network.arca.sdk.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** A venue-scoped end. ATLAS moves require two ends of the same recorded wallet. */
@Serializable
public data class FundingV9MoveEndRef(
    val venue: String,
    val kind: String,
    val walletAddress: String,
    val arcaId: String? = null,
)

@Serializable
public data class FundingV9MoveSetup(val arcaPath: String, val ownerAddress: String)

/** Omit [amountRaw] for bounds. Raw units are micro-USDC, or micro-USDT for ATLAS. */
@Serializable
public data class FundingV9MoveQuoteRequest(
    val realmId: String = "",
    val fromArcaId: String? = null,
    val toArcaId: String? = null,
    val setup: FundingV9MoveSetup? = null,
    val recipient: String? = null,
    val amountRaw: String? = null,
    val from: FundingV9MoveEndRef? = null,
    val to: FundingV9MoveEndRef? = null,
)

@Serializable
public data class FundingV9MoveSide(
    val kind: String,
    val arcaId: String = "",
    val arcaPath: String = "",
    val boundaryId: String = "",
    val accountAddress: String = "",
    val venue: String? = null,
)

@Serializable
public data class FundingV9MoveRefusal(val code: String, val message: String = "")

/** Exact reviewed amounts; a quote never signs, admits or moves money. */
@Serializable
public data class FundingV9MoveQuote(
    val route: String,
    val from: FundingV9MoveSide,
    val to: FundingV9MoveSide,
    val amountRaw: String,
    val activationFeeRaw: String,
    val networkFeeRaw: String,
    val arrivesRaw: String,
    val debitRaw: String,
    val minimumRaw: String,
    val maxRaw: String,
    val fromActivation: String,
    val toActivation: String,
    val fromActivationAfter: String,
    val toActivationAfter: String,
    val requiresSetup: Boolean,
    val expiresAt: Long,
    val refusal: FundingV9MoveRefusal? = null,
    val currency: String? = null,
    val deferredActivationFeeRaw: String? = null,
    val deferredActivationFeeState: String? = null,
    val deferredActivationFeeTrigger: String? = null,
)

/** Repeat reviewed terms unchanged. Keep [requestId] across a lost reply. */
@Serializable
public data class FundingV9MoveRequest(
    val requestId: String,
    val amountRaw: String,
    val activationFeeRaw: String,
    val networkFeeRaw: String,
    val fromActivation: String,
    val toActivation: String,
    val quoteExpiresAt: Long,
    val realmId: String = "",
    val fromArcaId: String? = null,
    val toArcaId: String? = null,
    val setup: FundingV9MoveSetup? = null,
    val recipient: String? = null,
    val setupDeadline: Long? = null,
    val from: FundingV9MoveEndRef? = null,
    val to: FundingV9MoveEndRef? = null,
)

/** Preserve every signed field as structured JSON; this model does not authorize signing. */
@Serializable
public data class FundingV9AtlasOwnerAction(
    /** On a leg of a move between any two ends: present on an `atlas_transfer` Arca relays (verify the pair as for any ATLAS move) and on Enable Trading, empty otherwise. */
    val request: JsonObject = JsonObject(emptyMap()),
    val typedData: JsonObject = JsonObject(emptyMap()),
    val notice: String = "",
    /**
     * The leg of a move between any two ends (moves contract revision 11) this signature
     * answers; null on the other moves. [typedData] is what that leg's signer signs: a V9
     * Move, the transfer service's SendAsset, or an ATLAS transfer.
     */
    val legIndex: Int? = null,
    /** That leg's expected document from the quote (check with [FundingV9AnyMoveQuote.checkOwnerAction]). */
    val expect: FundingV9MoveLegExpect? = null,
    /**
     * On a leg's owner action: what is signed (`v9_move`, `hypercore_send_asset`,
     * `atlas_transfer`, or `atlas_enable_trading`, a new ATLAS wallet's Enable Trading on the
     * same leg, with [request] and no [expect]).
     */
    val document: String? = null,
    /** On a leg's owner action: the Unix second after which Arca no longer accepts the signature (409 `ATLAS_REQUEST_STALE`; read the move again). */
    val expiresAt: Long? = null,
)

@Serializable
public data class FundingV9AtlasMoveEnd(
    val kind: String,
    val arcaId: String? = null,
    val arcaPath: String? = null,
    val address: String? = null,
)

/** Venue progress; [bookedAt] alone does not prove both ledger entries are booked. */
@Serializable
public data class FundingV9AtlasMoveState(
    val venue: String,
    val wallet: String,
    val currency: String,
    val kind: String,
    val origin: String,
    val from: FundingV9AtlasMoveEnd,
    val to: FundingV9AtlasMoveEnd,
    val amount: String,
    val signed: Boolean,
    val movementId: String? = null,
    val expiresAt: Long? = null,
    val submittedAt: String? = null,
    val bookedAt: String? = null,
    val venueCode: Int? = null,
    val zone: Long? = null,
    val receiver: String? = null,
    val boundaryId: String? = null,
)

@Serializable
public data class FundingV9MoveStep(
    val name: String,
    val state: String,
    val txHash: String? = null,
    val blockNumber: ULong? = null,
    val blockHash: String? = null,
)

@Serializable
public data class FundingV9MoveConsent(val proposalId: String, val attempt: Int, val expiresAt: Long, val signed: Boolean)

/** Account records stay structured and lossless; [atlas] carries ATLAS end identity. */
@Serializable
public data class FundingV9MoveState(
    /** `""` on a move between any two ends, which has no route. */
    val route: String = "",
    val from: JsonObject? = null,
    val to: JsonObject? = null,
    val amountRaw: String = "",
    val activationFeeRaw: String = "",
    val networkFeeRaw: String = "",
    val debitRaw: String = "",
    val fromActivation: String = "",
    val toActivation: String = "",
    val fromActivationAfter: String = "",
    val toActivationAfter: String = "",
    val ref: String = "",
    val steps: List<FundingV9MoveStep>? = null,
    val debitBooked: Boolean = false,
    val creditBooked: Boolean = false,
    val actualDebitRaw: String? = null,
    val actualNetworkFeeRaw: String? = null,
    val deferredActivationFeeRaw: String? = null,
    val deferredActivationFeeState: String? = null,
    val deferredActivationFeeTrigger: String? = null,
    val setupOperationId: String? = null,
    val setupDeadline: Long? = null,
    val consent: FundingV9MoveConsent? = null,
    val atlas: FundingV9AtlasMoveState? = null,
    /**
     * A move between any two ends (moves contract revision 11) carries these instead of
     * [route], the activation fields and [steps]. Its [from] and [to] are end objects; read
     * them with [fromEnd] and [toEnd]. [legs] lists its steps in order; [restsIn] is set once
     * it is stopped. [backOf] is set on a Move back, [movedBackBy] on a move moved back.
     */
    val fee: FundingV9MoveFee? = null,
    val typicalSeconds: Long? = null,
    val maxSeconds: Long? = null,
    val legs: List<FundingV9MoveLeg>? = null,
    val restsIn: FundingV9MoveRestsIn? = null,
    val backOf: String? = null,
    val movedBackBy: String? = null,
    /**
     * What a stopped move that has not been moved back offers: `finish` (`finishFundingV9Move`)
     * and `move_back` (a new move with `backOf`). `["finish"]` alone while the money rests in the
     * owner's own HyperCore address. Null when absent: the move offers nothing, never both.
     * Empty when it ended in Cash ([ending]). Treat a value you do not know as not offered.
     */
    val offers: List<String>? = null,
    /** On a stopped move that is over: it failed, with what it did not deliver in the Cash it started from. */
    val ending: FundingV9MoveEnding? = null,
    /** On a completed move: what the destination received, `amountRaw` or up to 1% less when the transfer service delivered short. Show it. */
    val deliveredRaw: String? = null,
) {
    /** A move between any two ends' source, null on the other moves. */
    val fromEnd: FundingV9MoveEnd? get() = FundingV9MoveEnd.fromJson(from)
    /** A move between any two ends' destination, null on the other moves. */
    val toEnd: FundingV9MoveEnd? get() = FundingV9MoveEnd.fromJson(to)
}

/**
 * How a stopped move failed: `failed` when nothing was delivered, `failed_partial` when part was
 * and stays. It did not arrive, so never show it as done. [remainderRaw] is what did not arrive;
 * [retry] says it is enough for a new move of that amount, with a fresh quote.
 */
@Serializable
public data class FundingV9MoveEnding(
    val kind: String,
    val deliveredRaw: String,
    val remainderRaw: String,
    val retry: Boolean,
)

/**
 * The full funding operation envelope, separate from compact legacy wallet operations.
 * Nested non-move contracts remain structured JSON, including any signing proposals.
 * `venue_pending` remains pending; completed requires both ledger ends booked.
 */
@Serializable
public data class FundingMoveOperation(
    val operationId: String,
    val kind: String,
    val stage: String,
    val status: String,
    val requirements: List<JsonObject>? = null,
    val setupState: String = "",
    val feePayments: List<JsonObject>? = null,
    val safeToReviewAgain: Boolean = false,
    val proposalId: String = "",
    val arcaId: String = "",
    val boundaryId: String = "",
    val amount: String = "",
    val activationFee: String = "",
    val expectedCredit: String = "",
    val sourceAddress: String = "",
    val target: JsonObject? = null,
    val allConsentsAccepted: Boolean = false,
    val sourceDebitEvidence: JsonObject? = null,
    val settlement: JsonObject? = null,
    val txHash: String? = null,
    val error: String? = null,
    val attention: String? = null,
    val createdAt: String = "",
    val move: FundingV9MoveState? = null,
    val origin: String? = null,
    val covers: List<String>? = null,
    val sweepOperationId: String? = null,
    val source: JsonObject? = null,
    val arrival: JsonObject? = null,
    val expiresAt: Long? = null,
    val intentId: String? = null,
    val assurance: String? = null,
    val references: List<JsonObject>? = null,
    val expects: List<String>? = null,
    val mergedInto: String? = null,
    val revivedBy: String? = null,
    val depositAddressId: String? = null,
    val finishedAt: String? = null,
)

/** [ownerAction] is present only while an ATLAS move awaits its owner's signature. */
@Serializable
public data class FundingV9MoveAdmission(
    val operation: FundingMoveOperation,
    val setup: JsonObject? = null,
    val consent: JsonObject? = null,
    val ownerAction: FundingV9AtlasOwnerAction? = null,
)

/** `absent` is not a cancellation fence. Only `retired` proves no later admission. */
@Serializable
public data class FundingV9MoveResolution(
    val status: String,
    val requestId: String,
    val operationId: String,
    val admission: FundingV9MoveAdmission? = null,
)

public typealias FundingV9MoveRetirement = FundingV9MoveResolution

@Serializable
public data class FundingV9MoveSignatureRequest(val txId: String, val signature: String, val realmId: String = "")
