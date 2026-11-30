package network.arca.sdk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.WalletAtlasBlock

/**
 * A user's ATLAS wallet on GLL mainnet, as `GET /atlas/wallets/{address}` answers it
 * (accounts contract, "AtlasWallet"). Reading it makes Arca read the venue; the wallet
 * snapshot serves what that read stored. [state] is `not_funded`, `funded_not_opened`,
 * `pending`, `active`, `exit_only` or `unavailable` (never a statement that the wallet is
 * absent). [accounts] holds one `AtlasAccountAccess` per trading account, set-aside ones
 * included, as served. [blockedBy] lists what stops money leaving the wallet; ignore a
 * reason you do not know. [builderStamp] is `owed`, `stamped` or `other_builder`.
 */
@Serializable
public data class AtlasWallet(
    val realmId: String = "",
    val address: String = "",
    val providerObjectId: String = "",
    val venue: String = "",
    val venueOrigin: String = "",
    val network: String = "",
    val chainId: String = "",
    val state: String = "",
    val terms: AtlasWalletTerms = AtlasWalletTerms(),
    val keyTerms: AtlasKeyTerms = AtlasKeyTerms(),
    val cash: AtlasWalletCash = AtlasWalletCash(),
    val cashKeys: String = "",
    val accounts: List<JsonObject> = emptyList(),
    val slots: AtlasWalletSlots = AtlasWalletSlots(),
    val blockedBy: List<WalletAtlasBlock> = emptyList(),
    val builderStamp: String? = null,
    val readAt: String = "",
    val staleAt: String = "",
)

@Serializable
public data class AtlasWalletTerms(val accepted: AtlasTerms? = null, val inForce: AtlasTerms? = null, val current: Boolean = false)

@Serializable
public data class AtlasTerms(val id: String = "", val version: String = "", val contentHash: String = "", val documentUrl: String? = null)

@Serializable
public data class AtlasKeyTerms(
    val builderId: String = "",
    val tradingKeyScope: String = "",
    val tradingKeyFeeCap: AtlasFeeCap = AtlasFeeCap(),
)

@Serializable
public data class AtlasFeeCap(val perpBps: String = "", val spotBps: String = "")

/** The Zero-side Cash (the wallet's Main account), micro-USDT. [objectId] is null until the Cash object exists. */
@Serializable
public data class AtlasWalletCash(
    val objectId: String? = null,
    val path: String? = null,
    val address: String = "",
    val currency: String = "",
    val totalMicro: String = "",
    val availableMicro: String = "",
    val asOf: String = "",
    val current: Boolean = false,
)

@Serializable
public data class AtlasWalletSlots(val limit: Int = 0, val inUse: Int = 0, val setAside: Int = 0, val usedAtVenue: Int = 0)

/**
 * An owner action Arca prepared for the wallet's own signature. [request] echoes every
 * signed field and [typedData] is the EIP-712 document to sign, both as served: show the
 * request's statements, check them, and only then have the owner's wallet sign
 * [typedData]. The SDK never signs.
 */
@Serializable
public data class PreparedAtlasWalletAction(val request: JsonObject, val typedData: JsonObject, val notice: String = "")

/**
 * One transfer between two accounts of a wallet. [from] and [to] are `cash`, a trading
 * account's object id, or `outside`. [status] is `submitted`, `complete`, `refused` or
 * `unknown`; only the venue's history makes it `complete`.
 */
@Serializable
public data class AtlasTransfer(
    val transferId: String = "",
    val from: String = "",
    val fromAddress: String = "",
    val to: String = "",
    val toAddress: String = "",
    val currency: String = "",
    val amount: String = "",
    val status: String = "",
    val submittedAt: String = "",
    val completedAt: String? = null,
    val venueCode: Int? = null,
    val operationId: String? = null,
)

@Serializable
public data class AtlasWalletResult(val wallet: AtlasWallet, val transfer: AtlasTransfer? = null)

/** One movement of the wallet: a transfer, with how Arca learned of it ([origin] `relayed` or `observed`). */
@Serializable
public data class AtlasMovement(
    val transferId: String = "",
    val from: String = "",
    val fromAddress: String = "",
    val to: String = "",
    val toAddress: String = "",
    val currency: String = "",
    val amount: String = "",
    val status: String = "",
    val submittedAt: String = "",
    val completedAt: String? = null,
    val operationId: String? = null,
    val kind: String = "",
    val origin: String = "",
    val observedAt: String? = null,
)

/**
 * Which page of the wallet's movements to read. [account] is `cash` or a trading account's
 * object id (null for the whole wallet); [cursor] the previous page's `nextCursor`, valid only
 * with the same account, from and to; [limit] 1 to 500; [fromMs] and [toMs] Unix
 * milliseconds, inclusive.
 */
public data class AtlasMovementQuery(
    val account: String? = null,
    val cursor: String? = null,
    val limit: Int? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
) {
    internal fun query(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        account?.takeIf { it.isNotEmpty() }?.let { out["account"] = it }
        cursor?.takeIf { it.isNotEmpty() }?.let { out["cursor"] = it }
        limit?.let { require(it in 1..500) { "limit must be a whole number from 1 to 500" }; out["limit"] = it.toString() }
        fromMs?.let { require(it >= 0) { "from must be Unix milliseconds" }; out["from"] = it.toString() }
        toMs?.let { require(it >= 0) { "to must be Unix milliseconds" }; out["to"] = it.toString() }
        if (fromMs != null && toMs != null && toMs != 0L) require(fromMs <= toMs) { "from is after to" }
        return out
    }
}

/**
 * One page of the wallet's movements, newest first. A reader that needs every movement of
 * a period reads pages until [complete], and treats any other answer as partial
 * ([readAllAtlasMovements] does this).
 */
@Serializable
public data class AtlasMovements(
    val walletAddress: String = "",
    val movements: List<AtlasMovement> = emptyList(),
    val historyReadAt: String? = null,
    val current: Boolean = false,
    val more: Boolean = false,
    val account: String? = null,
    val nextCursor: String? = null,
    val complete: Boolean = false,
)

/** A first deposit from another chain: [amount] is USDT in the source chain's precision. */
@Serializable
public data class AtlasDepositRouteRequest(val sourceChain: String, val sourceWallet: String, val amount: String)

@Serializable
public data class AtlasDepositNetworkFee(val amount: String = "", val currency: String = "")

/**
 * A prepared first deposit. [enableTrading] is present when this deposit opens the wallet:
 * the owner checks and signs it, and submit takes the signature.
 */
@Serializable
public data class AtlasDepositRoute(
    val quoteId: String = "",
    val route: String = "",
    val sourceChain: String = "",
    val chainId: String = "",
    val sourceToken: String = "",
    val sourceWallet: String = "",
    val wallet: String = "",
    val amount: String = "",
    val receiveAmount: String = "",
    val receiveMinimum: String = "",
    val feeUsd: String = "",
    val networkFee: AtlasDepositNetworkFee? = null,
    val enableTrading: PreparedAtlasWalletAction? = null,
)

/** One transaction the outside wallet sends, in order. [value] is in the chain's smallest native unit. */
@Serializable
public data class AtlasDepositTransaction(
    val kind: String = "",
    val chainId: String = "",
    val from: String = "",
    val to: String = "",
    val value: String = "",
    val data: String = "",
    val spender: String? = null,
    val allowance: String? = null,
)

@Serializable
public data class AtlasDepositSteps(
    val quoteId: String = "",
    val chainId: String = "",
    val sourceWallet: String = "",
    val transactions: List<AtlasDepositTransaction> = emptyList(),
)

private val atlasWalletAddressPattern = Regex("0x[0-9a-fA-F]{40}")

internal fun atlasWalletRoute(address: String, suffix: String = ""): String {
    require(atlasWalletAddressPattern.matches(address)) { "An ATLAS wallet address is a 0x-prefixed 20-byte hex address" }
    return "/atlas/wallets/" + address.lowercase() + suffix
}

/**
 * The user's ATLAS wallet on GLL mainnet: its state, terms, Cash and trading accounts.
 * `state == "unavailable"` means the venue did not answer, never that the wallet is absent.
 */
public suspend fun Arca.getAtlasWallet(address: String): AtlasWallet =
    client.get(atlasWalletRoute(address), mapOf("realmId" to realmId))

/**
 * Prepare the wallet-scope owner action (`enableTrading`). Show the request's statements and
 * notice, then have the owner's ATLAS wallet sign `typedData` and relay it with
 * [submitAtlasWalletAction]. A transfer between the wallet's accounts is a move
 * ([quoteFundingV9Move]).
 */
public suspend fun Arca.prepareAtlasWalletAction(address: String, action: String = "enableTrading"): PreparedAtlasWalletAction {
    require(action == "enableTrading") { "The wallet-scope action is enableTrading" }
    val path = atlasWalletRoute(address, "/prepare")
    val out: PreparedAtlasWalletAction = client.postOnce(path, mapOf("realmId" to realmId), buildJsonObject { put("action", action) })
    check(out.request["action"] == JsonPrimitive(action)) { "The prepared ATLAS action differs from the one requested" }
    return out
}

/**
 * Relay the owner's signature of a prepared wallet action, once. Recover an unknown answer
 * by reading the wallet, never by preparing again automatically.
 */
public suspend fun Arca.submitAtlasWalletAction(address: String, request: JsonObject, signature: String): AtlasWalletResult {
    require(signature.isNotEmpty()) { "The owner signature is required" }
    val path = atlasWalletRoute(address, "/submit")
    return client.postOnce(path, mapOf("realmId" to realmId), buildJsonObject {
        put("request", request)
        put("signature", signature)
    })
}

/** One transfer of the wallet, read from the venue again. */
public suspend fun Arca.getAtlasTransfer(address: String, transferId: String): AtlasTransfer {
    require(transferId.isNotEmpty() && transferId != "." && transferId != ".." && transferId.none { it in "/\\?#%" || it.isWhitespace() }) {
        "A transfer ID is required, without path characters"
    }
    return client.get(atlasWalletRoute(address, "/transfers/$transferId"), mapOf("realmId" to realmId))
}

/**
 * One page of the wallet's movements, newest first, after Arca reads the venue's transfer
 * history. An answer that is not `complete` is partial: pass its `nextCursor` for the next
 * page, or use [readAllAtlasMovements].
 */
public suspend fun Arca.listAtlasMovements(address: String, query: AtlasMovementQuery = AtlasMovementQuery()): AtlasMovements {
    val params = query.query() + ("realmId" to realmId)
    return client.get(atlasWalletRoute(address, "/movements"), params)
}

/** Every movement in a window and whether the listing was complete. */
public data class AtlasMovementListing(val movements: List<AtlasMovement>, val complete: Boolean)

/**
 * Every movement in the query's window, page by page. [AtlasMovementListing.complete] is
 * true only when the last page was; a period's statement treats false as partial. Stops
 * after [maxPages].
 */
public suspend fun Arca.readAllAtlasMovements(address: String, query: AtlasMovementQuery = AtlasMovementQuery(), maxPages: Int = 100): AtlasMovementListing {
    var q = query.copy(cursor = null)
    val all = mutableListOf<AtlasMovement>()
    repeat(maxOf(maxPages, 1)) {
        val page = listAtlasMovements(address, q)
        all += page.movements
        val next = page.nextCursor
        if (next.isNullOrEmpty()) return AtlasMovementListing(all, page.complete)
        q = q.copy(cursor = next)
    }
    return AtlasMovementListing(all, false)
}

/**
 * Quote a first deposit from another chain through LayerZero's transfer service. When the
 * deposit opens the wallet the route carries `enableTrading`, which the owner checks and
 * signs. Arca signs and sends nothing.
 */
public suspend fun Arca.prepareAtlasDepositRoute(address: String, request: AtlasDepositRouteRequest): AtlasDepositRoute {
    require(request.sourceChain.isNotEmpty() && request.sourceWallet.isNotEmpty() && request.amount.isNotEmpty()) {
        "sourceChain, sourceWallet and amount are required"
    }
    val path = atlasWalletRoute(address, "/deposit-route/prepare")
    return client.postOnce(path, mapOf("realmId" to realmId), arcaJson.encodeToJsonElement(AtlasDepositRouteRequest.serializer(), request))
}

/**
 * The transactions the outside wallet sends, in order, all on `chainId`. Submitting the same
 * body again answers the same transactions. Never send them a second time because the money
 * has not shown yet. [request] and [signature] go together, exactly when the route carried
 * `enableTrading`.
 */
public suspend fun Arca.submitAtlasDepositRoute(address: String, quoteId: String, request: JsonObject? = null, signature: String? = null): AtlasDepositSteps {
    require(quoteId.isNotEmpty()) { "quoteId is required" }
    require((request == null) == signature.isNullOrEmpty()) { "request and signature go together" }
    val path = atlasWalletRoute(address, "/deposit-route/submit")
    val out: AtlasDepositSteps = client.postOnce(path, mapOf("realmId" to realmId), buildJsonObject {
        put("quoteId", quoteId)
        if (request != null) put("request", request)
        if (!signature.isNullOrEmpty()) put("signature", signature)
    })
    check(out.quoteId == quoteId) { "The deposit steps answer another quote" }
    return out
}
