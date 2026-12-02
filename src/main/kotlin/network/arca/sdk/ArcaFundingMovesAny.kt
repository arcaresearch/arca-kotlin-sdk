package network.arca.sdk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.*

private const val MOVES_PATH = "/custody/v9/funding/moves"

private fun endJson(end: FundingV9MoveEnd): JsonObject = arcaJson.encodeToJsonElement(FundingV9MoveEnd.serializer(), end) as JsonObject

private fun Arca.anyMoveBody(r: FundingV9AnyMoveRequest) = buildJsonObject {
    put("realmId", realmId); put("requestId", r.requestId); put("ends", "any")
    put("from", endJson(r.from)); put("to", endJson(r.to))
    put("amountRaw", r.amountRaw); put("feeRaw", r.feeRaw); put("quoteExpiresAt", r.quoteExpiresAt)
    r.backOf?.let { put("backOf", it) }
    r.oneTimeSetupRaw?.takeIf { it.isNotEmpty() }?.let { put("oneTimeSetupRaw", it) }
}

private fun validateAnyMoveRequest(r: FundingV9AnyMoveRequest) {
    require(r.requestId.isNotBlank() && r.requestId.length <= 100) { "A move request ID is required (at most 100 characters)" }
    FundingV9MoveEnd.validate(r.from, r.to)
}

private fun anyMovePathId(id: String): String {
    require(id.isNotBlank() && id != "." && id != ".." && id.none { it.isWhitespace() || it in "/\\?#%" }) { "Invalid move ID" }
    return id
}

/**
 * Prices a move between any two ends (moves contract revision 11). It refuses as moves do
 * (`V9_MOVE_ABOVE_MAX`, `V9_MOVE_BELOW_MINIMUM`, `V9_MOVE_ROUTE_DISABLED`) and a pair the
 * realm's phase does not serve with `V9_MOVE_ROUTE_UNSUPPORTED`.
 */
public suspend fun Arca.quoteFundingV9AnyMove(request: FundingV9AnyMoveQuoteRequest): FundingV9AnyMoveQuote {
    FundingV9MoveEnd.validate(request.from, request.to)
    require(request.amountRaw.isNullOrEmpty() != request.debitRaw.isNullOrEmpty()) { "A move quote takes amountRaw or debitRaw, one of the two" }
    return client.postOnce("$MOVES_PATH/quote", body = buildJsonObject {
        put("realmId", realmId); put("ends", "any"); put("from", endJson(request.from)); put("to", endJson(request.to))
        request.amountRaw?.takeIf { it.isNotEmpty() }?.let { put("amountRaw", it) }
        request.debitRaw?.takeIf { it.isNotEmpty() }?.let { put("debitRaw", it) }
    })
}

/**
 * Admits a move between any two ends, sent once. The operation is the whole move, and its id
 * the move's only id. While a leg waits for a signature, `ownerAction` names it (`legIndex`);
 * answer with [submitFundingV9MoveLegSignature]. This SDK never signs. After a lost reply,
 * resolve the request id ([resolveFundingV9Move]) or send the identical request again.
 */
public suspend fun Arca.createFundingV9AnyMove(request: FundingV9AnyMoveRequest): FundingV9MoveAdmission {
    validateAnyMoveRequest(request)
    return client.postOnce(MOVES_PATH, body = anyMoveBody(request))
}

/** Fences an expired, never-admitted move between any two ends, or returns its admission if admission won. */
public suspend fun Arca.retireFundingV9AnyMove(request: FundingV9AnyMoveRequest): FundingV9MoveRetirement {
    validateAnyMoveRequest(request)
    val out: FundingV9MoveRetirement = client.postOnce("$MOVES_PATH/retire", body = anyMoveBody(request))
    require(out.requestId == request.requestId && out.operationId.isNotEmpty() &&
        if (out.status == "accepted") out.admission?.operation?.operationId == out.operationId
        else out.status == "retired" && out.admission == null) { "Incomplete move retirement evidence" }
    return out
}

/**
 * Relays the user's signature of the leg `ownerAction` names, over its `typedData` (check it
 * first with [FundingV9AnyMoveQuote.checkOwnerAction]). [legIndex] must be the leg waiting now;
 * any other is `409 ATLAS_REQUEST_STALE`. Arca runs the leg and answers with the move as it
 * stands; the next leg that needs a signature shows as the new `ownerAction`. Sent once: after
 * a timeout, read the move.
 */
public suspend fun Arca.submitFundingV9MoveLegSignature(moveId: String, legIndex: Int, signature: String): FundingV9MoveAdmission {
    require(legIndex >= 0 && signature.isNotEmpty()) { "A leg index and signature are required" }
    val out: FundingV9MoveAdmission = client.postOnce("$MOVES_PATH/${anyMovePathId(moveId)}/signature", body = buildJsonObject {
        put("realmId", realmId); put("legIndex", legIndex); put("signature", signature)
    })
    require(out.operation.operationId == moveId) { "Move signature operation identity mismatch" }
    return out
}

/**
 * Runs a stopped move's stopped leg again; the move keeps its id. A move that is not stopped
 * is `409 V9_MOVE_REQUEST_CONFLICT`. Move back is a new move: [createFundingV9AnyMove] with
 * `backOf`.
 */
public suspend fun Arca.finishFundingV9Move(moveId: String): FundingV9MoveAdmission {
    val out: FundingV9MoveAdmission = client.postOnce("$MOVES_PATH/${anyMovePathId(moveId)}/finish", body = buildJsonObject { put("realmId", realmId) })
    require(out.operation.operationId == moveId) { "Move finish operation identity mismatch" }
    return out
}
