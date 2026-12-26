package org.kuncira.core.evm

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.kuncira.core.Address
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.hexToBytes
import org.kuncira.core.json
import org.kuncira.core.toHex

/** The network answered, and refuses the transaction or call itself. [data] is what a contract said about it, in hex. */
class RpcException(val code: Int, message: String, val data: String? = null) : Exception(message)
/** The server answered with an error of its own. */
class ServerException(val code: Int, message: String) : IOException(message)

/** Talks to one EVM network. A custom server is used alone, for privacy. Otherwise the next server is tried when one does not answer. */
class Rpc(val network: Network, custom: String? = null, private val http: Http = Http()) {
    private val urls = if (custom != null) listOf(custom) else network.rpc
    @Volatile private var checked = emptySet<String>()
    /** The same network through one server at a time, for questions that all of them have to answer. */
    val each: List<Rpc> by lazy { urls.map { Rpc(network, it, http) } }

    suspend fun call(method: String, vararg params: JsonElement): JsonElement {
        var last: IOException? = null
        for (url in urls) try { return ask(url, method, params.toList()) } catch (e: IOException) { last = e }
        throw last ?: IOException("No server")
    }
    /** Asks every server, and gives what each one said. */
    suspend fun every(method: String, vararg params: JsonElement): List<Result<JsonElement>> = coroutineScope {
        urls.map { async { try { Result.success(ask(it, method, params.toList())) } catch (e: IOException) { Result.failure(e) } catch (e: RpcException) { Result.failure(e) } } }.awaitAll()
    }
    private suspend fun ask(url: String, method: String, params: List<JsonElement>): JsonElement = try {
        if (url !in checked) {
            val chain = quantity(send(url, "eth_chainId", emptyList())).longValueExact()
            if (chain != network.chainId) throw WrongNetworkException("Expected chain ${network.chainId}, got $chain")
            checked = checked + url
        }
        send(url, method, params)
    } catch (e: IllegalArgumentException) { throw IOException("The answer makes no sense", e) } catch (e: ArithmeticException) { throw IOException("The answer makes no sense", e) }

    private suspend fun send(url: String, method: String, params: List<JsonElement>): JsonElement {
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("id", 1); put("method", method); put("params", JsonArray(params)) }
        val answer = json.parseToJsonElement(http.post(url, body.toString())).jsonObject
        (answer["error"] as? JsonObject)?.let { error ->
            val text = error["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown error"
            val code = error["code"]?.jsonPrimitive?.intOrNull ?: 0
            if (code == 3 || (ABOUT_THE_TRANSACTION.containsMatchIn(text) && !BUSY.containsMatchIn(text))) throw RpcException(code, text, (error["data"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
            throw ServerException(code, text) // limits, plans and missing data are problems of this server, so another one may still answer
        }
        return answer["result"] ?: throw IOException("The answer is empty")
    }

    suspend fun quantity(method: String, vararg params: JsonElement): BigInteger = quantity(call(method, *params))
    suspend fun ethCall(to: Address, data: ByteArray): ByteArray =
        call("eth_call", buildJsonObject { put("to", to.text); put("data", data.toHex()) }, JsonPrimitive("latest")).jsonPrimitive.content.hexToBytes()

    /** Many reads in one request. A call that fails gives null. */
    suspend fun read(calls: List<Pair<Address, ByteArray>>): List<ByteArray?> = try {
        Abi.readAggregate(ethCall(evmAddress(Networks.multicall), Abi.aggregate(calls)), calls.size)
    } catch (e: IllegalArgumentException) { throw IOException("The answer makes no sense", e) } catch (e: ArithmeticException) { throw IOException("The answer makes no sense", e) }

    companion object {
        private val ABOUT_THE_TRANSACTION = Regex("revert|insufficient|nonce|underpriced|already known|known transaction|intrinsic|exceeds|fee cap|fee too low|max ?fee|invalid sender|chain ?id|signature|decod|rlp|opcode|out of gas|gas (limit|required)", RegexOption.IGNORE_CASE)
        private val BUSY = Regex("rate.?limit|too many|limit exceeded|exceeds defined limit|quota|unavailable|timed? ?out", RegexOption.IGNORE_CASE)
        internal fun quantity(value: JsonElement): BigInteger {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IOException("Expected a number")
            require(text.startsWith("0x") && text.length in 3..66) { "Expected a number" }
            return BigInteger(text.drop(2), 16)
        }
        internal fun hex(n: BigInteger) = JsonPrimitive("0x" + n.toString(16))
        internal val JsonElement.orNull: JsonElement? get() = takeUnless { it is JsonNull }
    }
}
