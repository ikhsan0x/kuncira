package org.kuncira.core

import java.io.IOException
import java.net.URI
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The server answered for another network than the one it was chosen for. */
class WrongNetworkException(message: String) : IOException(message)

/** The server answered, but not with a result. [body] can say why. */
class HttpException(val code: Int, val body: String) : IOException("HTTP $code")

/** Accepts https, or plain http for a node on this device. */
fun checkRpcUrl(text: String): String? = runCatching {
    val url = URI(text.trim())
    val local = url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1")
    if (url.scheme == "https" || local) text.trim().toHttpUrl().toString() else null
}.getOrNull()

/** [gap] is the time in milliseconds between two questions to servers that allow only about one per second. */
class Http(private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(Duration.ofSeconds(15)).followRedirects(false).build(), internal val gap: Long = 1100) {
    /** With [strict], an answer with an error status is a failure. Otherwise its JSON is still read, because some servers explain an error there. */
    suspend fun post(url: String, body: String, strict: Boolean = false): String = run(strict, Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())))
    /** Sends text as it is. */
    suspend fun send(url: String, body: String): String = run(true, Request.Builder().url(url).post(body.toRequestBody("text/plain".toMediaType())))
    suspend fun get(url: String, query: Map<String, String>, strict: Boolean = false): String =
        run(strict, Request.Builder().url(url.toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()))

    private suspend fun run(strict: Boolean, request: Request.Builder): String = withContext(Dispatchers.IO) {
        client.newCall(request.header("User-Agent", "Kuncira").build()).execute().use { response ->
            val source = response.body.source()
            if (source.request(MAX_ANSWER + 1L)) throw IOException("The answer is too large")
            val text = source.readUtf8()
            if (!response.isSuccessful && (strict || !text.startsWith("{"))) throw HttpException(response.code, text.take(400))
            text
        }
    }
    private companion object { const val MAX_ANSWER = 4 * 1024 * 1024 }
}
