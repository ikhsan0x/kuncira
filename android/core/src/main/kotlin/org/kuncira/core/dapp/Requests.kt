package org.kuncira.core.dapp

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.kuncira.core.Address
import org.kuncira.core.Call
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.Erc20
import org.kuncira.core.evm.Transaction
import org.kuncira.core.evm.TypedData
import org.kuncira.core.evm.checkEvm
import org.kuncira.core.evm.isCall
import org.kuncira.core.evm.readTransfer
import org.kuncira.core.hasApps
import org.kuncira.core.hexToBytes
import org.kuncira.core.isHex

// What a connected app asks for, read from its request. Only what is understood here can be approved. What an app says about fees,
// counters or gas is left out on purpose, because the wallet works that out itself.

/** An answer to an app that is not a result, with a code of EIP-1193 or JSON-RPC. */
class AppException(val code: Int, message: String, val data: String? = null) : Exception(message) {
    companion object {
        const val DECLINED = 4001
        const val UNAUTHORIZED = 4100
        const val UNSUPPORTED = 4200
        const val DISCONNECTED = 4900
        const val UNKNOWN_NETWORK = 4902
        const val BUSY = -32005
        const val INVALID = -32602
        const val INTERNAL = -32603
        fun declined() = AppException(DECLINED, "The user declined")
    }
}
private fun invalid(why: String): Nothing = throw AppException(AppException.INVALID, why)
private fun otherAccount(): Nothing = throw AppException(AppException.UNAUTHORIZED, "This account was not shared")

sealed interface Ask {
    /** [text] is null when the bytes are no text. [login] is the website that the message logs in to. */
    data class Message(val message: Bytes, val text: String?, val login: String?) : Ask
    data class Transfer(val network: Network, val to: Address, val asset: String, val amount: BigInteger) : Ask
    /** Permission to take an amount of a token. If the contract is a collection of NFTs, [amount] is the number of one of them. */
    data class Approve(val network: Network, val token: Address, val spender: Address, val amount: BigInteger) : Ask
    data class Contract(val network: Network, val call: Call) : Ask
    /** Structured data. [permits] are the permissions that it gives, and [more] is true when it says something besides them. */
    data class Data(val network: Network, val data: TypedData, val permits: List<Permit>, val more: Boolean) : Ask
    /** Wallets can do this, but Kuncira does not. Somebody pressed a button for it, so they are told why nothing happens. */
    data class Unsupported(val method: String) : Ask

    /** Every request but a text belongs to a network. */
    val on: Network? get() = when (this) { is Transfer -> network; is Approve -> network; is Contract -> network; is Data -> network; is Message, is Unsupported -> null }
}

/** The network with this CAIP-2 name, if Kuncira has it. */
fun networkOf(chainId: String): Network? = Regex("eip155:([1-9][0-9]{0,17})").matchEntire(chainId)?.let { networkOf(it.groupValues[1].toLong()) }
fun networkOf(chainId: Long): Network? = Networks.all.find { it.hasApps && it.chainId == chainId }

/** Reads a request to [owner], or throws the answer that the app gets. */
fun readRequest(network: Network, method: String, params: JsonElement?, owner: Address): Ask {
    val list = (params as? JsonArray).orEmpty()
    return when (method) {
        "personal_sign" -> readMessage(list, owner)
        "eth_sendTransaction" -> readTransaction(list.getOrNull(0), owner, network)
        "eth_signTypedData_v4" -> readData(list, owner, network)
        "wallet_sendCalls" -> Ask.Unsupported(method)
        else -> throw AppException(AppException.UNSUPPORTED, "Kuncira does not support ${method.take(60)}")
    }
}

private val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun same(a: JsonElement?, b: Address) = a.text.equals(b.text, ignoreCase = true)

private fun readMessage(list: List<JsonElement>, owner: Address): Ask {
    val (first, second) = list.getOrNull(0) to list.getOrNull(1)
    // Some apps give the two in the other order.
    val (given, address) = if (same(first, owner) && !same(second, owner)) second to first else first to second
    val text = given.text ?: invalid("The message is missing")
    if (!same(address, owner)) otherAccount()
    val message = if (isHex(text)) text.hexToBytes() else text.encodeToByteArray()
    val read = decode(message)
    return Ask.Message(Bytes(message), read, read?.let(::loginOf))
}
private fun decode(message: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(message)).toString()
} catch (_: CharacterCodingException) { null }

/** The website in a login message (ERC-4361), also when the rest of the message is not as it should be. */
fun loginOf(text: String): String? =
    Regex("(?:[a-z][a-z0-9+.-]*://)?(\\S+) wants you to sign in with your Ethereum account:.*", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(text)?.groupValues?.get(1)?.substringAfterLast('@')?.lowercase()

/** The website of an app, as it says itself, in the form that a browser shows. */
fun hostOf(url: String): String? = url.toHttpUrlOrNull()?.run { if (port == okhttp3.HttpUrl.defaultPort(scheme)) host else "$host:$port" }

private fun readTransaction(given: JsonElement?, owner: Address, network: Network): Ask {
    val tx = given as? JsonObject ?: invalid("The transaction is missing")
    fun field(name: String) = tx[name].takeUnless { it is JsonNull }
    if (!same(field("from"), owner)) otherAccount()
    field("chainId")?.let { id -> if ((id as? JsonPrimitive)?.content?.let(::readNumber) != BigInteger.valueOf(network.chainId)) invalid("The transaction is for another network") }
    val value = field("value")?.let { v -> v.text?.takeIf { it.startsWith("0x") }?.let(::readNumber) ?: invalid("The value is not a number") } ?: BigInteger.ZERO
    val (data, input) = field("data") to field("input")
    if (data != null && input != null && !data.text.equals(input.text, ignoreCase = true)) invalid("The transaction has two kinds of data")
    val call = (data ?: input)?.let { it.text?.takeIf(::isHex) ?: invalid("The data is not in hex") }?.let { Bytes(it.hexToBytes()) } ?: Bytes.EMPTY
    val unsupported = Ask.Unsupported("eth_sendTransaction")
    // Without a recipient it makes a contract, and with authorizations it hands over the account.
    val to = field("to") ?: return unsupported
    if ("authorizationList" in tx) return unsupported
    val target = to.text?.let { checkEvm(it).orNull } ?: invalid("The recipient is not an address")
    if (!isCall(call)) return try {
        // Read by the same code that reads what is signed. The rest is only there to make it complete.
        val transfer = readTransfer(Transaction(network.chainId, 0, BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, target, value, call).unsigned())
        if (checkEvm(transfer.to.text).orNull == null) unsupported else Ask.Transfer(network, transfer.to, transfer.asset, transfer.amount)
    } catch (_: IllegalArgumentException) { unsupported }
    // Other wallets can turn an account into a contract. Calling it would do anything in the owner's name.
    if (target == owner) return unsupported
    if (Erc20.isApproval(call)) return Erc20.readApproval(call)?.takeIf { value.signum() == 0 }?.let { (spender, amount) -> Ask.Approve(network, target, spender, amount) } ?: unsupported
    return Ask.Contract(network, Call(target, value, call))
}
/** A number in hex or with decimal digits. */
fun readNumber(text: String): BigInteger? = if (Regex("0x[0-9a-fA-F]{1,64}").matches(text)) BigInteger(text.drop(2), 16) else if (Regex("[0-9]{1,78}").matches(text)) BigInteger(text) else null

private fun readData(list: List<JsonElement>, owner: Address, network: Network): Ask {
    if (!same(list.getOrNull(0), owner)) otherAccount()
    val given = list.getOrNull(1)
    val data = try { TypedData.read(given.text ?: given.toString()) } catch (e: IllegalArgumentException) { invalid(e.message.orEmpty().take(200)) }
    // A signature for another network would work there, while the user thinks of this one.
    if (data.chainId != null && data.chainId != BigInteger.valueOf(network.chainId)) invalid("The data is for another network")
    val found = readPermits(data)
    if (found != null && found.owner != null && found.owner != owner) otherAccount()
    return Ask.Data(network, data, found?.permits.orEmpty(), found?.more ?: true)
}

/** Characters that take no room or turn the text around them, so that it could say something else than it seems to. Those that join emoji are fine. */
private fun hidden(text: String, at: Int, c: Int): Boolean = when (c) {
    '\n'.code, '\t'.code -> false
    0x200D -> { var i = at; if (i > 0 && text[i - 1] == '\uFE0F') i--; i == 0 || Character.getType(text.codePointBefore(i)) != Character.OTHER_SYMBOL.toInt() }
    else -> Character.getType(c).toByte() in setOf(Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.PRIVATE_USE, Character.UNASSIGNED, Character.SURROGATE)
}
/** Shows hidden characters by their number. */
fun showHidden(text: String): String = buildString {
    var i = 0
    while (i < text.length) {
        val c = text.codePointAt(i)
        if (hidden(text, i, c)) append("⟨U+").append(c.toString(16).uppercase().padStart(4, '0')).append('⟩') else appendCodePoint(c)
        i += Character.charCount(c)
    }
}
/** What an app calls itself, on one line. */
fun nameOf(name: String): String = showHidden(name.replace(Regex("\\s+"), " ").trim()).take(60)

/** What needs a second yes, because it is how most wallets are emptied. A request can still be approved, but not by habit. */
enum class Risk { ALL, UNLIMITED, OVER, FAKE, NOTHING }
/** Some tokens keep the amount in fewer bits, so the largest number is not always the same. */
fun isUnlimited(amount: BigInteger): Boolean = amount == BigInteger.TWO.pow(96) - BigInteger.ONE || amount >= BigInteger.TWO.pow(128)
