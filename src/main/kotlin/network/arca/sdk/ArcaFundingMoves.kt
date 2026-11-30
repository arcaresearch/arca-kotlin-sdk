package network.arca.sdk

import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.*
import java.math.BigInteger

private const val FUNDING_MOVES_PATH = "/custody/v9/funding/moves"
private val atlasWalletAddress = Regex("0x[0-9a-fA-F]{40}")

/** Quotes bounds or an amount. No admission, signing, background execution or polling. */
public suspend fun Arca.quoteFundingV9Move(request: FundingV9MoveQuoteRequest): FundingV9MoveQuote {
    requireFundingRealm(request.realmId)
    validateMoveEnds(request.from, request.to, request.fromArcaId, request.toArcaId, request.setup, request.recipient)
    return client.post(FUNDING_MOVES_PATH + "/quote", body = arcaJson.encodeToJsonElement(
        FundingV9MoveQuoteRequest.serializer(), request.copy(realmId = realmId)))
}

/** Admit the reviewed terms. Retain the same request ID and body after a lost answer. */
public suspend fun Arca.createFundingV9Move(request: FundingV9MoveRequest): FundingV9MoveAdmission {
    validateFundingMoveRequest(request)
    return client.post(FUNDING_MOVES_PATH, body = arcaJson.encodeToJsonElement(
        FundingV9MoveRequest.serializer(), request.copy(realmId = realmId)))
}

/** Read authoritative progress; `venue_pending` is not ledger completion. */
public suspend fun Arca.getFundingV9Move(moveId: String): FundingV9MoveAdmission =
    client.get(FUNDING_MOVES_PATH + "/" + fundingMovePathId(moveId), mapOf("realmId" to realmId))

/** Resolve a lost create without admitting it again. `absent` is not a retirement fence. */
public suspend fun Arca.resolveFundingV9Move(requestId: String): FundingV9MoveResolution {
    require(requestId.isNotBlank() && requestId.length <= 100) { "A move request ID is required (at most 100 characters)" }
    return client.get(FUNDING_MOVES_PATH, mapOf("realmId" to realmId, "requestId" to requestId))
}

/** Fence an expired, unadmitted request. This never cancels admitted work. */
public suspend fun Arca.retireFundingV9Move(request: FundingV9MoveRequest): FundingV9MoveRetirement {
    validateFundingMoveRequest(request)
    return client.post(FUNDING_MOVES_PATH + "/retire", body = arcaJson.encodeToJsonElement(
        FundingV9MoveRequest.serializer(), request.copy(realmId = realmId)))
}

/**
 * Send only the caller-approved signature and its exact txId. The SDK never signs or
 * rewrites ownerAction. Verify the full request and typed data against the reviewed
 * owner, network, account ends and amount before obtaining a wallet signature.
 */
public suspend fun Arca.submitFundingV9MoveSignature(moveId: String, request: FundingV9MoveSignatureRequest): FundingV9MoveAdmission {
    requireFundingRealm(request.realmId)
    return client.post(FUNDING_MOVES_PATH + "/" + fundingMovePathId(moveId) + "/signature",
        body = arcaJson.encodeToJsonElement(FundingV9MoveSignatureRequest.serializer(), request.copy(realmId = realmId)))
}

/** Copies legacy Hyperliquid quote terms; ATLAS requires [fundingV9AtlasMoveRequestFromQuote]. */
public fun fundingV9MoveRequestFromQuote(requestId: String, quote: FundingV9MoveQuote): FundingV9MoveRequest {
    require(requestId.isNotBlank() && requestId.length <= 100) { "A move request ID is required (at most 100 characters)" }
    require(quote.from.venue in listOf(null, "", "hl") && quote.to.venue in listOf(null, "", "hl") && quote.currency in listOf(null, "", "USDC")) {
        "A venue-scoped quote requires an explicit recorded wallet"
    }
    return FundingV9MoveRequest(requestId, quote.amountRaw, quote.activationFeeRaw, quote.networkFeeRaw,
        quote.fromActivation, quote.toActivation, quote.expiresAt, fromArcaId = quote.from.arcaId,
        toArcaId = quote.to.arcaId.takeUnless { quote.requiresSetup || quote.route == "trading_to_external" },
        recipient = quote.to.accountAddress.takeIf { quote.route == "trading_to_external" })
}

/**
 * Convert an ATLAS quote using the wallet from the owner's recorded account state.
 * A trading account address is never its wallet address. This validates the quote's
 * structural consistency, not ownership or a signature; callers retain their full
 * owner/object/path scope and independently verify ownerAction before signing.
 */
public fun fundingV9AtlasMoveRequestFromQuote(requestId: String, recordedWalletAddress: String,
    quote: FundingV9MoveQuote): FundingV9MoveRequest {
    require(requestId.isNotBlank() && requestId.length <= 100) { "A move request ID is required (at most 100 characters)" }
    require(validAtlasWallet(recordedWalletAddress)) { "The recorded ATLAS wallet is required" }
    require(quote.currency == "USDT" && quote.refusal == null && !quote.requiresSetup && quote.expiresAt > 0) { "Not an approvable ATLAS quote" }
    require(listOf(quote.fromActivation, quote.toActivation, quote.fromActivationAfter, quote.toActivationAfter).all { it.isEmpty() } &&
        quote.deferredActivationFeeState.isNullOrEmpty() && quote.deferredActivationFeeTrigger.isNullOrEmpty()) { "ATLAS has no Hyperliquid setup or activation" }
    require(rawAmount(quote.activationFeeRaw) == BigInteger.ZERO && rawAmount(quote.networkFeeRaw) == BigInteger.ZERO &&
        (quote.deferredActivationFeeRaw.isNullOrEmpty() || rawAmount(quote.deferredActivationFeeRaw) == BigInteger.ZERO)) { "ATLAS transfer fees must be zero" }
    val amount = rawAmount(quote.amountRaw)
    require(amount.signum() > 0 && quote.amountRaw == quote.arrivesRaw && quote.amountRaw == quote.debitRaw &&
        amount >= rawAmount(quote.minimumRaw) && amount <= rawAmount(quote.maxRaw)) { "ATLAS quote amounts do not agree" }
    fun end(side: FundingV9MoveSide): FundingV9MoveEndRef {
        require(side.venue == "gll" && side.boundaryId.isEmpty() && validAtlasWallet(side.accountAddress)) { "Invalid ATLAS quote end" }
        require(validFundingPath(side.arcaPath)) { "An ATLAS quote end must carry its recorded path" }
        when (side.kind) {
            "cash" -> require(side.accountAddress.equals(recordedWalletAddress, true)) { "Cash does not belong to the recorded wallet" }
            "trading" -> require(side.arcaId.isNotBlank() && side.arcaId == side.arcaId.trim() &&
                !side.accountAddress.equals(recordedWalletAddress, true)) { "Invalid ATLAS trading account" }
            else -> throw IllegalArgumentException("Unsupported ATLAS end kind")
        }
        return FundingV9MoveEndRef("gll", side.kind, recordedWalletAddress, side.arcaId.takeIf { side.kind == "trading" })
    }
    val from = end(quote.from)
    val to = end(quote.to)
    validateMoveEnds(from, to, null, null, null, null)
    require(!quote.from.accountAddress.equals(quote.to.accountAddress, true)) { "A move requires distinct accounts" }
    val route = when (from.kind to to.kind) {
        "cash" to "trading" -> "cash_to_trading"
        "trading" to "cash" -> "trading_to_cash"
        "trading" to "trading" -> "trading_to_trading"
        else -> throw IllegalArgumentException("Unsupported ATLAS move route")
    }
    require(quote.route == route) { "ATLAS route does not match its ends" }
    return FundingV9MoveRequest(requestId, quote.amountRaw, quote.activationFeeRaw, quote.networkFeeRaw,
        quote.fromActivation, quote.toActivation, quote.expiresAt, from = from, to = to)
}

private fun Arca.requireFundingRealm(requestRealm: String) {
    require(requestRealm.isEmpty() || requestRealm == realmId) { "Move belongs to another realm" }
}

private fun Arca.validateFundingMoveRequest(request: FundingV9MoveRequest) {
    requireFundingRealm(request.realmId)
    require(request.requestId.isNotBlank() && request.requestId.length <= 100) { "A move request ID is required (at most 100 characters)" }
    validateMoveEnds(request.from, request.to, request.fromArcaId, request.toArcaId, request.setup, request.recipient)
    require(request.from == null || request.setupDeadline == null) { "ATLAS does not use Hyperliquid setup" }
}

private fun validateMoveEnds(from: FundingV9MoveEndRef?, to: FundingV9MoveEndRef?, fromArcaId: String?, toArcaId: String?,
    setup: FundingV9MoveSetup?, recipient: String?) {
    if (from == null && to == null) return
    require(from != null && to != null && fromArcaId == null && toArcaId == null && setup == null && recipient == null) { "Venue-scoped and legacy move ends cannot be mixed" }
    for (end in listOf(from, to)) {
        require(end.venue == "gll" && validAtlasWallet(end.walletAddress)) { "Only ATLAS wallet ends are supported" }
        require(when (end.kind) {
            "cash" -> end.arcaId.isNullOrEmpty()
            "trading" -> !end.arcaId.isNullOrBlank() && end.arcaId == end.arcaId.trim()
            else -> false
        }) { "Invalid ATLAS end kind or account ID" }
    }
    require(from.walletAddress.equals(to.walletAddress, true)) { "ATLAS moves stay inside one wallet" }
    require(from.kind != to.kind || from.arcaId != to.arcaId) { "A move requires distinct ends" }
}

private fun validAtlasWallet(address: String): Boolean = atlasWalletAddress.matches(address) && address.drop(2).any { it != '0' }
private fun rawAmount(value: String): BigInteger {
    require(value.length in 1..77 && value.all { it in '0'..'9' } && (value.length == 1 || value.first() != '0')) {
        "Amounts must be canonical nonnegative raw-unit integer strings"
    }
    return value.toBigInteger().also { require(it.bitLength() <= 255) { "Raw amount exceeds the supported integer range" } }
}
private fun validFundingPath(path: String): Boolean = path.startsWith('/') && path.length > 1 &&
    path.split('/').drop(1).all { it.isNotEmpty() && it != "." && it != ".." && it.none { c -> c.isWhitespace() || c in "*?#\\" } }
private fun fundingMovePathId(id: String): String {
    require(id.isNotBlank() && id != "." && id != ".." && id.none { it.isWhitespace() || it in "/\\?#%" }) { "Invalid move ID" }
    return id
}
