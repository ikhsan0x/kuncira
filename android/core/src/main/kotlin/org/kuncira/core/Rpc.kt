package org.kuncira.core

import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The network answered, and refuses the transaction or call itself. */
class RpcException(val code: Int, message: String) : Exception(message)
class WrongChainException(expected: Long, actual: Long) : IOException("Expected chain $expected, got $actual")

/** Accepts https, or plain http for a node on this device. */
fun checkRpcUrl(text: String): String? = runCatching {
    val url = URI(text.trim())
    val local = url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1")
    if (url.scheme == "https" || local) text.trim().toHttpUrl().toString() else null
}.getOrNull()

class Http(private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(Duration.ofSeconds(15)).followRedirects(false).build()) {
    suspend fun post(url: String, body: String): String = run(Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())))
    suspend fun get(url: String, query: Map<String, String>): String =
        run(Request.Builder().url(url.toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()))

    private suspend fun run(request: Request.Builder): String = withContext(Dispatchers.IO) {
        client.newCall(request.header("User-Agent", "Kuncira").build()).execute().use { response ->
            val source = response.body.source()
            if (source.request(MAX_ANSWER + 1L)) throw IOException("The answer is too large")
            val text = source.readUtf8()
            if (!response.isSuccessful && !text.startsWith("{")) throw IOException("HTTP ${response.code}")
            text
        }
    }
    private companion object { const val MAX_ANSWER = 4 * 1024 * 1024 }
}

/** Talks to one network. A custom server is used alone, for privacy. Otherwise the next server is tried when one does not answer. */
class Rpc(val network: Network, custom: String? = null, private val http: Http = Http()) {
    private val urls = if (custom != null) listOf(custom) else network.rpc
    @Volatile private var checked = emptySet<String>()

    suspend fun call(method: String, vararg params: JsonElement): JsonElement {
        var last: IOException? = null
        for (url in urls) try {
            if (url !in checked) {
                val chain = quantity(send(url, "eth_chainId", emptyList())).longValueExact()
                if (chain != network.chainId) throw WrongChainException(network.chainId, chain)
                checked = checked + url
            }
            return send(url, method, params.toList())
        } catch (e: IOException) { last = e } catch (e: IllegalArgumentException) { last = IOException("The answer makes no sense", e) } catch (e: ArithmeticException) { last = IOException("The answer makes no sense", e) }
        throw last ?: IOException("No server")
    }

    private suspend fun send(url: String, method: String, params: List<JsonElement>): JsonElement {
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("id", 1); put("method", method); put("params", JsonArray(params)) }
        val answer = json.parseToJsonElement(http.post(url, body.toString())).jsonObject
        (answer["error"] as? JsonObject)?.let { error ->
            val text = error["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown error"
            val code = error["code"]?.jsonPrimitive?.intOrNull ?: 0
            if (code == 3 || ABOUT_THE_TRANSACTION.containsMatchIn(text)) throw RpcException(code, text)
            throw IOException(text) // limits, plans and missing data are problems of this server, so another one may still answer
        }
        return answer["result"] ?: throw IOException("The answer is empty")
    }

    suspend fun quantity(method: String, vararg params: JsonElement): BigInteger = quantity(call(method, *params))
    suspend fun ethCall(to: Address, data: ByteArray): ByteArray =
        call("eth_call", buildJsonObject { put("to", to.text); put("data", data.toHex()) }, JsonPrimitive("latest")).jsonPrimitive.content.hexToBytes()

    /** Many reads in one request. A call that fails gives null. */
    suspend fun read(calls: List<Pair<Address, ByteArray>>): List<ByteArray?> = try {
        Abi.readAggregate(ethCall(Networks.multicall, Abi.aggregate(calls)), calls.size)
    } catch (e: IllegalArgumentException) { throw IOException("The answer makes no sense", e) } catch (e: ArithmeticException) { throw IOException("The answer makes no sense", e) }

    companion object {
        private val ABOUT_THE_TRANSACTION = Regex("revert|insufficient|nonce|underpriced|already known|known transaction|intrinsic|exceeds|fee cap|invalid sender|opcode|out of gas|gas required", RegexOption.IGNORE_CASE)
        internal fun quantity(value: JsonElement): BigInteger {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IOException("Expected a number")
            require(text.startsWith("0x") && text.length in 3..66) { "Expected a number" }
            return BigInteger(text.drop(2), 16)
        }
        internal fun hex(n: BigInteger) = JsonPrimitive("0x" + n.toString(16))
        internal val JsonElement.orNull: JsonElement? get() = takeUnless { it is JsonNull }
    }
}
