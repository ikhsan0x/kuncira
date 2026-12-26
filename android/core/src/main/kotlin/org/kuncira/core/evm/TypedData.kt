package org.kuncira.core.evm

import java.math.BigInteger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.kuncira.core.Address
import org.kuncira.core.hexToBytes
import org.kuncira.core.isHex
import org.kuncira.core.keccak256
import org.kuncira.core.parseForeign
import org.kuncira.core.toWord

// Structured data that an app asks to sign (EIP-712, "eth_signTypedData_v4"). It is read strictly and written again with only the
// parts that count for the signature. The screen shows that, and nothing is signed that would read differently.

/** A part of structured data, in the form that its type asks for. */
sealed interface Value {
    data class Text(val text: String) : Value
    data class Flag(val on: Boolean) : Value
    data class Number(val number: BigInteger) : Value
    data class Account(val address: Address) : Value
    data class Data(val bytes: Bytes) : Value
    data class Many(val items: List<Value>) : Value
    data class Struct(val fields: Map<String, Value>) : Value
}
data class Field(val name: String, val type: String)

class TypedData private constructor(private val types: Map<String, List<Field>>, val primaryType: String, private val domain: Value.Struct, val message: Value.Struct) {
    /** The network and the contract that the signature is for, where the data names them. */
    val chainId: BigInteger? = (domain.fields["chainId"] as? Value.Number)?.number
    val contract: Address? = (domain.fields["verifyingContract"] as? Value.Account)?.address

    /** The same in one fixed form, with every number as a text. */
    val text: String = buildJsonObject {
        put("types", JsonObject(types.mapValues { (_, fields) -> JsonArray(fields.map { buildJsonObject { put("name", it.name); put("type", it.type) } }) }))
        put("primaryType", primaryType)
        put("domain", write(domain))
        put("message", write(message))
    }.toString()
    private fun write(v: Value): JsonElement = when (v) {
        is Value.Text -> JsonPrimitive(v.text)
        is Value.Flag -> JsonPrimitive(v.on)
        is Value.Number -> JsonPrimitive(v.number.toString())
        is Value.Account -> JsonPrimitive(v.address.text)
        is Value.Data -> JsonPrimitive(v.bytes.toString())
        is Value.Many -> JsonArray(v.items.map(::write))
        is Value.Struct -> JsonObject(v.fields.mapValues { write(it.value) })
    }

    /** The definition of a type as contracts write it, with the types it uses. Two that are equal here mean the same to a contract. */
    fun definition(name: String = primaryType): String {
        val used = mutableSetOf<String>()
        fun add(n: String) { if (used.add(n)) for (f in types.getValue(n)) if (base(f.type) in types) add(base(f.type)) }
        add(name)
        return (listOf(name) + (used - name).sorted()).joinToString("") { n -> n + types.getValue(n).joinToString(",", "(", ")") { "${it.type} ${it.name}" } }
    }

    /** What is signed. Its first two bytes keep it apart from transactions and texts. */
    internal val hash: ByteArray get() = keccak256(byteArrayOf(0x19, 0x01) + hash(DOMAIN_TYPE, domain) + hash(primaryType, message))
    private fun hash(type: String, struct: Value.Struct): ByteArray =
        keccak256(types.getValue(type).fold(keccak256(definition(type).encodeToByteArray())) { all, f -> all + word(f.type, struct.fields.getValue(f.name)) })
    private fun word(type: String, v: Value): ByteArray = when (v) {
        is Value.Text -> keccak256(v.text.encodeToByteArray())
        is Value.Flag -> (if (v.on) BigInteger.ONE else BigInteger.ZERO).toWord()
        is Value.Number -> (if (v.number.signum() < 0) v.number + BigInteger.TWO.pow(256) else v.number).toWord()
        is Value.Account -> Abi.word(v.address)
        is Value.Data -> if (type == "bytes") keccak256(v.bytes.array) else v.bytes.array.copyOf(32)
        is Value.Many -> keccak256(v.items.fold(ByteArray(0)) { all, item -> all + word(type.substringBeforeLast('['), item) })
        is Value.Struct -> hash(type, v)
    }

    /** Everything that is signed, one value on each line. Texts are in quotes, so that none can look like another line. */
    val lines: String get() = buildList {
        fun add(label: String, type: String, v: Value, depth: Int) {
            val start = "  ".repeat(depth) + label + ":"
            when (v) {
                is Value.Many -> { add(if (v.items.isEmpty()) "$start []" else start); v.items.forEachIndexed { i, item -> add("${i + 1}", type.substringBeforeLast('['), item, depth + 1) } }
                is Value.Struct -> { add(start); for (f in types.getValue(type)) add(f.name, f.type, v.fields.getValue(f.name), depth + 1) }
                is Value.Text -> add("$start ${JsonPrimitive(v.text)}")
                is Value.Flag -> add("$start ${v.on}")
                is Value.Number -> add("$start ${v.number}")
                is Value.Account -> add("$start ${v.address}")
                is Value.Data -> add("$start ${v.bytes}")
            }
        }
        add(primaryType, primaryType, message, 0)
        add(DOMAIN_TYPE, DOMAIN_TYPE, domain, 0)
    }.joinToString("\n")

    companion object {
        private const val DOMAIN_TYPE = "EIP712Domain"
        private val DOMAIN = mapOf("name" to "string", "version" to "string", "chainId" to "uint256", "verifyingContract" to "address", "salt" to "bytes32")
        private val NAME = Regex("(?!__proto__$)[A-Za-z_$][A-Za-z0-9_$]*")
        private val WHOLE = Regex("(u?int)(8|16|24|32|40|48|56|64|72|80|88|96|104|112|120|128|136|144|152|160|168|176|184|192|200|208|216|224|232|240|248|256)")
        private val BYTES = Regex("bytes([1-9]|[12][0-9]|3[0-2])?")
        private val LIST = Regex("(.*)\\[([0-9]*)\\]")
        private const val MOST_TEXT = 100_000
        private const val MOST_PARTS = 2000
        private const val MOST_DEPTH = 12
        private val SAFE = BigInteger.TWO.pow(53)

        private fun plain(type: String) = type == "string" || type == "bool" || type == "address" || WHOLE.matches(type) || BYTES.matches(type)
        private fun base(type: String) = type.replace(Regex("(\\[[0-9]*\\])*$"), "")

        /** Throws [IllegalArgumentException] on everything that wallets and contracts could understand in different ways. */
        fun read(given: String): TypedData {
            require(given.length <= MOST_TEXT) { "The data is too long" }
            val raw = parseForeign(given) as? JsonObject
            val (all, domain, message) = listOf("types", "domain", "message").map { requireNotNull(raw?.get(it) as? JsonObject) { "A part of the data is missing" } }
            val primaryType = requireNotNull((raw?.get("primaryType") as? JsonPrimitive)?.takeIf { it.isString }?.content) { "A part of the data is missing" }
            require(primaryType != DOMAIN_TYPE) { "The data has no message" }

            val types = linkedMapOf<String, List<Field>>()
            fun fields(name: String): List<Field> {
                val list = all[name] as? JsonArray
                require(NAME.matches(name) && !plain(name) && !list.isNullOrEmpty()) { "The type $name is missing" }
                val fields = list.map { f ->
                    fun part(key: String) = ((f as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val (label, type) = part("name") to part("type")
                    require(label != null && type != null && NAME.matches(label)) { "A field of $name is broken" }
                    Field(label, type)
                }
                require(fields.distinctBy { it.name }.size == fields.size) { "Two fields of $name have one name" }
                return fields
            }
            /** Only the types that the message uses. */
            fun collect(name: String) {
                if (name in types) return
                types[name] = fields(name)
                for (f in types.getValue(name)) if (!plain(base(f.type))) collect(base(f.type))
            }
            collect(primaryType)
            require(DOMAIN_TYPE !in types) { "The domain is no part of a message" }
            types[DOMAIN_TYPE] = if (DOMAIN_TYPE in all) fields(DOMAIN_TYPE) else DOMAIN.filterKeys { it in domain }.map { (name, type) -> Field(name, type) }
            require(types.getValue(DOMAIN_TYPE).let { list -> list.isNotEmpty() && list.all { DOMAIN[it.name] == it.type } }) { "The domain is not like others" }

            var parts = 0
            fun struct(name: String, v: JsonElement, depth: Int, value: (String, JsonElement, Int) -> Value): Value.Struct {
                require(v is JsonObject) { "Expected $name" }
                return Value.Struct(types.getValue(name).associate { f -> f.name to value(f.type, requireNotNull(v[f.name]) { "$name has no ${f.name}" }, depth) })
            }
            fun value(type: String, v: JsonElement, depth: Int): Value {
                require(++parts <= MOST_PARTS && depth <= MOST_DEPTH) { "The data has too many parts" }
                LIST.matchEntire(type)?.let { list ->
                    val (item, count) = list.destructured
                    require(v is JsonArray && (count.isEmpty() || count == "${v.size}")) { "Expected $type" }
                    return Value.Many(v.map { value(item, it, depth + 1) })
                }
                if (type in types) return struct(type, v, depth + 1, ::value)
                val text = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                WHOLE.matchEntire(type)?.let { whole ->
                    val (sign, bits) = whole.destructured
                    val n = requireNotNull(if (text != null) number(text) else safe(v)) { "Expected a whole number" }
                    val half = BigInteger.TWO.pow(bits.toInt() - 1)
                    require(if (sign == "uint") n.signum() >= 0 && n < half + half else n >= -half && n < half) { "The number does not fit into $type" }
                    return Value.Number(n)
                }
                return when (type) {
                    // Half a character would be signed as another one than the screen shows.
                    "string" -> { require(text != null && whole(text)) { "Expected a text" }; Value.Text(text) }
                    "bool" -> { require(v == JsonPrimitive(true) || v == JsonPrimitive(false)) { "Expected true or false" }; Value.Flag(v == JsonPrimitive(true)) }
                    "address" -> { require(text != null && text.length == 42 && isHex(text)) { "Expected an address" }; Value.Account(evmAddress(text)) }
                    else -> {
                        val length = BYTES.matchEntire(type)?.groupValues?.get(1)
                        require(length != null && text != null && isHex(text) && (length.isEmpty() || text.length == 2 + 2 * length.toInt())) { "Expected $type" }
                        Value.Data(Bytes(text.hexToBytes()))
                    }
                }
            }
            return TypedData(types, primaryType, struct(DOMAIN_TYPE, domain, 0, ::value), struct(primaryType, message, 0, ::value))
        }

        private fun number(text: String): BigInteger? = if (Regex("-?[0-9]{1,78}").matches(text)) BigInteger(text) else if (Regex("0[xX][0-9a-fA-F]{1,64}").matches(text)) BigInteger(text.drop(2), 16) else null
        /** A number without quotes counts only where every program reads it in the same way. */
        private fun safe(v: JsonElement): BigInteger? = (v as? JsonPrimitive)?.takeIf { !it.isString && Regex("-?[0-9]{1,16}(\\.[0-9]{1,16})?([eE][+-]?[0-9]{1,2})?").matches(it.content) }
            ?.let { runCatching { it.content.toBigDecimal().toBigIntegerExact() }.getOrNull() }?.takeIf { it.abs() < SAFE }
        private fun whole(text: String): Boolean { var i = 0; while (i < text.length) { val c = text[i]; if (Character.isLowSurrogate(c)) return false; if (Character.isHighSurrogate(c)) { if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return false; i++ }; i++ }; return true }
    }
}
