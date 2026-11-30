package network.arca.sdk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import network.arca.sdk.internal.Keccak
import java.math.BigInteger

/** A typed-data value that does not fit its EIP-712 type. */
public class TypedDataException(message: String) : IllegalArgumentException(message)

/** EIP-712 hashing of any typed-data document, as `eth_signTypedData_v4` computes it. */
public object TypedData {
    /**
     * The signing hash, keccak256(0x1901 ‖ domainSeparator ‖ hashStruct(primaryType, message)),
     * as 0x-prefixed hex. The domain is hashed with the fields `types.EIP712Domain` lists, so a
     * `salt` domain is supported. Throws [TypedDataException] on a value that does not fit its type.
     */
    public fun hash(document: JsonObject): String {
        val types = document["types"]?.jsonObject?.mapValues { (name, fields) ->
            (fields as? JsonArray ?: throw TypedDataException("eip712: $name is not a field list")).map {
                val o = it.jsonObject
                (o["name"]?.jsonPrimitive?.content ?: throw TypedDataException("eip712: $name has a bad field")) to
                    (o["type"]?.jsonPrimitive?.content ?: throw TypedDataException("eip712: $name has a bad field"))
            }
        } ?: throw TypedDataException("eip712: no types")
        val primary = document["primaryType"]?.jsonPrimitive?.content ?: throw TypedDataException("eip712: no primaryType")
        if (types["EIP712Domain"] == null || types[primary] == null) throw TypedDataException("eip712: the document names no EIP712Domain or primary type")
        val domain = hashStruct(types, "EIP712Domain", document["domain"] ?: JsonNull)
        val message = hashStruct(types, primary, document["message"] ?: JsonNull)
        return "0x" + hex(Keccak.digest(byteArrayOf(0x19, 0x01) + domain + message))
    }

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    internal fun bytes(hex: String): ByteArray? {
        var h = if (hex.startsWith("0x") || hex.startsWith("0X")) hex.substring(2) else hex
        if (h.length % 2 == 1) h = "0$h"
        if (!h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun baseType(t: String): String {
        var s = t
        while (s.endsWith("]") && s.contains('[')) s = s.substring(0, s.lastIndexOf('['))
        return s
    }

    private fun dependencies(types: Map<String, List<Pair<String, String>>>, t: String, found: MutableSet<String>) {
        val base = baseType(t)
        val fields = types[base] ?: return
        if (!found.add(base)) return
        fields.forEach { dependencies(types, it.second, found) }
    }

    private fun encodeType(types: Map<String, List<Pair<String, String>>>, primary: String): String {
        val found = mutableSetOf<String>()
        dependencies(types, primary, found)
        found.remove(primary)
        return (listOf(primary) + found.sorted()).joinToString("") { t ->
            "$t(" + types.getValue(t).joinToString(",") { "${it.second} ${it.first}" } + ")"
        }
    }

    private fun hashStruct(types: Map<String, List<Pair<String, String>>>, t: String, value: JsonElement): ByteArray {
        val obj = value as? JsonObject ?: throw TypedDataException("eip712: $t needs an object")
        var enc = Keccak.digest(encodeType(types, t).toByteArray())
        for ((name, type) in types.getValue(t)) {
            val v = obj[name] ?: throw TypedDataException("eip712: $t.$name is missing")
            enc += encodeValue(types, type, v)
        }
        return Keccak.digest(enc)
    }

    /** An integer from a decimal or 0x string or a JSON number; null when it is none. */
    internal fun integer(value: JsonElement?): BigInteger? {
        val p = value as? JsonPrimitive ?: return null
        if (p.booleanOrNull != null && !p.isString) return null
        val s = p.content
        val negative = s.startsWith("-")
        val digits = if (negative) s.substring(1) else s
        val n = when {
            digits.startsWith("0x") && digits.length > 2 -> digits.substring(2).toBigIntegerOrNull(16)
            digits.isNotEmpty() && digits.all { it in '0'..'9' } -> digits.toBigInteger()
            else -> null
        } ?: return null
        return if (negative) n.negate() else n
    }

    private fun word(n: BigInteger): ByteArray {
        val v = if (n.signum() < 0) n.add(BigInteger.ONE.shiftLeft(256)) else n
        val raw = v.toByteArray()
        val trimmed = if (raw.size > 32) raw.copyOfRange(raw.size - 32, raw.size) else raw
        return ByteArray(32 - trimmed.size) + trimmed
    }

    private fun encodeValue(types: Map<String, List<Pair<String, String>>>, t: String, value: JsonElement): ByteArray {
        if (t.endsWith("]") && t.contains('[')) {
            val inner = t.substring(0, t.lastIndexOf('['))
            val count = t.substring(t.lastIndexOf('[') + 1, t.length - 1)
            val items = value as? JsonArray ?: throw TypedDataException("eip712: $t needs an array")
            if (count.isNotEmpty() && count.toIntOrNull() != items.size) throw TypedDataException("eip712: $t needs $count items")
            return Keccak.digest(items.fold(ByteArray(0)) { acc, item -> acc + encodeValue(types, inner, item) })
        }
        if (types[t] != null) return hashStruct(types, t, value)
        val p = value as? JsonPrimitive
        when (t) {
            "string" -> return Keccak.digest((p?.takeIf { it.isString } ?: throw TypedDataException("eip712: string needs a string")).content.toByteArray())
            "bytes" -> return Keccak.digest(p?.content?.let(::bytes) ?: throw TypedDataException("eip712: bytes needs hex"))
            "bool" -> {
                val b = p?.takeIf { !it.isString }?.booleanOrNull ?: throw TypedDataException("eip712: bool needs true or false")
                return ByteArray(31) + byteArrayOf(if (b) 1 else 0)
            }
            "address" -> {
                val s = p?.takeIf { it.isString }?.content
                val b = s?.takeIf { it.length == 42 && it.startsWith("0x") }?.let(::bytes) ?: throw TypedDataException("eip712: $value is not an address")
                return ByteArray(12) + b
            }
        }
        if (t.startsWith("uint") || t.startsWith("int")) {
            val signed = t.startsWith("int")
            val digits = t.removePrefix(if (signed) "int" else "uint")
            val bits = if (digits.isEmpty()) 256 else digits.toIntOrNull() ?: throw TypedDataException("eip712: unknown type $t")
            val n = integer(value) ?: throw TypedDataException("eip712: $value is not an integer")
            val min = if (signed) BigInteger.ONE.shiftLeft(bits - 1).negate() else BigInteger.ZERO
            val max = if (signed) BigInteger.ONE.shiftLeft(bits - 1) else BigInteger.ONE.shiftLeft(bits)
            if (n < min || n >= max) throw TypedDataException("eip712: $n is out of range for $t")
            return word(n)
        }
        if (t.startsWith("bytes")) {
            val n = t.removePrefix("bytes").toIntOrNull()
            if (n != null && n in 1..32) {
                val b = p?.content?.takeIf { it.startsWith("0x") }?.let(::bytes)?.takeIf { it.size == n } ?: throw TypedDataException("eip712: $value is not $t")
                return b + ByteArray(32 - n)
            }
        }
        throw TypedDataException("eip712: unknown type $t")
    }
}
