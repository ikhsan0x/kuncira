package org.kuncira.core

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** One server, for conversations that must not jump between servers. */
internal class Server(val url: String, private val http: Http) {
    suspend fun text(path: String, body: String? = null): String = url.trimEnd('/').plus(path).let { if (body == null) http.get(it, emptyMap(), strict = true) else http.send(it, body) }
}
internal typealias Ask = suspend (path: String, body: JsonObject?) -> JsonObject

/** Asks a network's servers over plain HTTP. When one does not answer, the next one is asked. [check] fails unless the server is on the right network. */
internal class Servers(
    private val http: Http, private val urls: List<String>,
    /** Finds an error that a server put into a normal answer. */
    private val fault: (JsonObject) -> String? = { null }, private val check: suspend (Ask, Server) -> Unit,
) {
    @Volatile private var checked = emptySet<String>()

    suspend fun ask(path: String, body: JsonObject? = null): JsonObject = any { url -> one(url, path, body) }
    /** Succeeds when at least one server is on the right network. */
    suspend fun ready() = any { }
    /** Holds a whole conversation with one server, and starts again with the next one when it fails. */
    suspend fun <T> talk(use: suspend (Server) -> T): T = any { use(Server(it, http)) }
    /** Asks every server the same, and gives what each one said. */
    suspend fun askEach(path: String, body: JsonObject? = null): List<Result<JsonObject>> = coroutineScope { urls.map { async { try { Result.success(on(it) { url -> one(url, path, body) }) } catch (e: IOException) { Result.failure(e) } } }.awaitAll() }
    /** Does the same with every server, and gives what each one said. */
    suspend fun <T> every(use: suspend (Server) -> T): List<Result<T>> = coroutineScope { urls.map { async { try { Result.success(on(it) { url -> use(Server(url, http)) }) } catch (e: IOException) { Result.failure(e) } } }.awaitAll() }

    private suspend fun <T> any(use: suspend (String) -> T): T {
        var last: IOException? = null
        for (url in urls) try { return on(url, use) } catch (e: IOException) { last = e }
        throw last ?: IOException("No server")
    }
    private suspend fun <T> on(url: String, use: suspend (String) -> T): T = try {
        if (url !in checked) { check({ path, body -> one(url, path, body) }, Server(url, http)); checked = checked + url }
        use(url)
    } catch (e: IllegalArgumentException) { throw IOException("The answer makes no sense", e) }

    private suspend fun one(url: String, path: String, body: JsonObject?): JsonObject {
        // A limit can look like an empty account, so an answer with an error status is never read.
        val text = url.trimEnd('/').plus(path).let { if (body == null) http.get(it, emptyMap(), strict = true) else http.post(it, body.toString(), strict = true) }
        val answer = json.parseToJsonElement(text).jsonObject
        fault(answer)?.let { throw IOException(it.take(160)) }
        return answer
    }
}

internal fun JsonObject.child(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
/** A whole number from an answer. Missing means zero, because servers leave zeros out. */
internal fun JsonObject.whole(key: String): BigInteger {
    val value = get(key) ?: return BigInteger.ZERO
    if (value is JsonNull) return BigInteger.ZERO
    val text = (value as? JsonPrimitive)?.content.orEmpty()
    if (!Regex("[0-9]{1,78}").matches(text)) throw IOException("Expected a whole number")
    return BigInteger(text)
}
