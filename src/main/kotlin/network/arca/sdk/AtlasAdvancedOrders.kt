package network.arca.sdk

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import network.arca.sdk.internal.Keccak
import java.math.BigInteger

/**
 * What the owner was shown for a trading account's take-profit and stop-loss setup (accounts
 * contract revision 8): their ATLAS wallet, the trading account, Arca's trading key for it
 * (`AtlasAccountAccess.agentAddress`), the venue's order-service key (`orderServiceKey`) and the
 * realm's builder-fee cap in basis points.
 */
public data class AtlasAdvancedOrderExpectation(
    val wallet: String,
    val account: String,
    val agentAddress: String,
    val orderServiceAddress: String,
    val builderFeeCapPerpBps: String,
    val builderFeeCapSpotBps: String,
)

private val atlasTransactionSalt = "0x" + TypedData.hex(Keccak.digest("atlas".toByteArray()))
private val atlasAdvancedOrderSalt = "0x" + TypedData.hex(Keccak.digest("atlas/oms".toByteArray()))

/** Basis points as the venue signs them: the decimal times 10^8; null unless a non-negative decimal with at most 8 places. */
internal fun atlasScaledBps(bps: String): BigInteger? {
    val m = Regex("^([0-9]+)(?:\\.([0-9]{1,8}))?$").matchEntire(bps) ?: return null
    return (m.groupValues[1] + (m.groupValues[2].padEnd(8, '0'))).toBigInteger()
}

/**
 * Checks a prepared `bindOrderService` or `allowAdvancedOrders` prompt (`POST
 * /objects/{id}/atlas-access/prepare`, an object with `request` and `typedData`) before the owner
 * signs it, and returns what is wrong: empty means it is exactly what the owner was shown. It
 * checks the request against [expected], the typed data's domain and fields against the request,
 * and that the typed data's EIP-712 hash is the request's `txId`. It signs nothing.
 *
 * - `bindOrderService` binds the venue's order-service key to the trading account
 *   (`setInstructionKey`, Full scope, the realm's builder-fee cap, increasing nonce), signed by
 *   the owner under the wallet's authority in the venue's transaction domain (salt
 *   keccak256("atlas")).
 * - `allowAdvancedOrders` lets Arca's trading key manage the account's take-profit and stop-loss
 *   (`setAdvanceInstructionKey` naming the service key), signed by the owner under the account's
 *   authority in the venue's advanced-order domain (salt keccak256("atlas/oms")).
 */
public fun verifyAtlasAdvancedOrderAction(prepared: JsonObject, expected: AtlasAdvancedOrderExpectation): List<String> {
    val r = prepared["request"] as? JsonObject ?: return listOf("the prepared action has no request")
    val t = prepared["typedData"] as? JsonObject ?: return listOf("typedData is missing")
    val problems = mutableListOf<String>()
    fun check(ok: Boolean, problem: String) { if (!ok) problems += problem }
    fun str(o: JsonObject?, k: String): String = ((o?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").lowercase()
    fun obj(o: JsonObject?, k: String): JsonObject? = o?.get(k) as? JsonObject
    fun same(a: JsonElement?, b: JsonElement?): Boolean {
        val x = TypedData.integer(a) ?: return false
        val y = TypedData.integer(b) ?: return false
        return x == y
    }
    fun same(a: JsonElement?, b: String): Boolean = same(a, JsonPrimitive(b))
    val wallet = expected.wallet.lowercase()
    val account = expected.account.lowercase()
    val service = expected.orderServiceAddress.lowercase()
    val agent = expected.agentAddress.lowercase()
    check(str(r, "signer") == wallet, "signer is not the owner's ATLAS wallet")
    check(str(r, "accountAddress") == account, "accountAddress is not this trading account")
    check(str(r, "chainId") == "33003", "chainId is not 33003")
    check(str(r, "network") == "mainnet", "network is not mainnet")
    val domain = obj(t, "domain")
    val message = obj(t, "message")
    check(str(domain, "name") == "atlas" && str(domain, "version") == "1", "the domain is not the venue's")
    check(same(domain?.get("chainId"), r["domainChainId"] ?: JsonPrimitive("33003")), "the domain chainId is not the request's")
    try {
        check(TypedData.hash(t) == str(r, "txId"), "the typed data does not hash to txId")
    } catch (e: TypedDataException) {
        problems += "the typed data cannot be hashed: ${e.message}"
    }
    when (str(r, "action")) {
        "bindorderservice" -> {
            val cap = obj(r, "builderFeeCap")
            check(str(r, "instructionKey") == service, "instructionKey is not the venue's order-service key")
            check(str(r, "scope") == "full", "scope is not full")
            check(str(r, "nonceMode") == "increasing", "nonceMode is not increasing")
            check(str(cap, "perpBps") == expected.builderFeeCapPerpBps && str(cap, "spotBps") == expected.builderFeeCapSpotBps, "builderFeeCap is not the one shown")
            check((t["primaryType"] as? JsonPrimitive)?.content == "AtlasTransaction" && str(domain, "salt") == atlasTransactionSalt, "not the venue's transaction domain")
            val tx = obj(message, "transaction")
            val cmd = obj(tx, "command")
            val change = obj(cmd, "change")
            val nonce = obj(tx, "nonce")
            check(same(tx?.get("chainId"), "33003"), "the transaction names another Atlas chain")
            check(str(tx, "authority") == wallet && str(tx, "signer") == wallet, "the transaction is not the owner's on the wallet")
            check(same(nonce?.get("gapless_nonce"), r["nonce"]) && same(nonce?.get("expires_at"), r["expiresAt"]), "the nonce or expiry differs from the request")
            check(str(tx, "selector") == "0xef2b", "the command is not setInstructionKey")
            check(str(cmd, "account") == account && str(cmd, "instructionKey") == service, "the command names another account or key")
            check((change?.get("Bind") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true && same(change?.get("scope"), "3") && same(change?.get("nonceMode"), "1"),
                "the binding is not Full scope with an increasing nonce")
            val fee = obj(change, "builderFeeCap")
            val perp = atlasScaledBps(expected.builderFeeCapPerpBps)
            val spot = atlasScaledBps(expected.builderFeeCapSpotBps)
            check(perp != null && spot != null && TypedData.integer(fee?.get("perpBps")) == perp && TypedData.integer(fee?.get("spotBps")) == spot,
                "the signed builder-fee cap is not the one shown")
        }
        "allowadvancedorders" -> {
            val key = str(r, "omsDelegateKey")
            val keyAddress = if (key.startsWith("0x04") && key.length == 132) {
                TypedData.bytes(key.substring(4))?.takeIf { it.size == 64 }?.let { "0x" + TypedData.hex(Keccak.digest(it).copyOfRange(12, 32)) }
            } else null
            check(str(r, "instructionKey") == agent, "instructionKey is not Arca's trading key for this account")
            check(keyAddress != null && keyAddress == service, "omsDelegateKey is not the venue's order-service key")
            check((t["primaryType"] as? JsonPrimitive)?.content == "Transaction" && str(domain, "salt") == atlasAdvancedOrderSalt, "not the venue's advanced-order domain")
            val action = obj(message, "action")
            val change = obj(action, "change")
            val nonce = obj(message, "nonce")
            check(same(message?.get("chainId"), "33003"), "the transaction names another Atlas chain")
            check(str(message, "authority") == account && str(message, "signer") == wallet, "the transaction is not the owner's on this trading account")
            check(same(nonce?.get("gapless_nonce"), r["nonce"]) && same(nonce?.get("expires_at"), r["expiresAt"]), "the nonce or expiry differs from the request")
            check(str(action, "accountAddress") == account && str(action, "instructionKey") == agent, "the command names another account or key")
            check((change?.get("Bind") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true && key.length == 132 &&
                str(change, "omsDelegateKeyX") == "0x" + key.substring(4, 68) && str(change, "omsDelegateKeyY") == "0x" + key.substring(68),
                "the signed service key is not the request's")
        }
        else -> problems += "action ${(r["action"] as? JsonPrimitive)?.content} is not bindOrderService or allowAdvancedOrders"
    }
    return problems
}
