package org.kuncira.core.jabat

import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.kuncira.core.parseForeign

/** Something went wrong with a connection to an app. */
class JabatException(val problem: Problem, message: String) : IOException(message) {
    enum class Problem {
        /** The link makes no sense. */
        LINK,
        /** It is too old, was used, or the app gave up. */
        EXPIRED,
        /** The server between the app and the wallet does not answer. */
        RELAY,
        /** The connection is over. */
        CLOSED,
    }
}

/** One connection to a relay, the server that passes encrypted messages on. It is used from one thread. */
interface Relay {
    /** Returns after every message that was waiting has reached [onMessage]. A message that is not confirmed comes again with the next connection. */
    suspend fun subscribe(topic: String, onMessage: (payload: String, confirm: () -> Unit) -> Unit)
    /** Returns once the relay has the message, which it keeps for [ttl] seconds. */
    suspend fun publish(topic: String, payload: String, ttl: Long)
    /** Returns if the relay still answers. */
    suspend fun ping()
    /** Done when the connection is over. */
    val closed: Job
    fun close()
}

private const val PATIENCE = 10_000L
internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
internal fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
internal fun parseObject(text: String): JsonObject? = try { parseForeign(text) as? JsonObject } catch (_: IllegalArgumentException) { null }

/** Everything but the callbacks of the socket runs in [scope], which has one thread. */
class SocketRelay private constructor(private val scope: CoroutineScope, private val url: String) : Relay, WebSocketListener() {
    private val frames = Channel<String>(1000)
    private val opened = CompletableDeferred<Unit>()
    private var socket: WebSocket? = null
    private val waiting = mutableMapOf<Long, CompletableDeferred<Unit>>()
    private val handlers = mutableMapOf<String, (String, () -> Unit) -> Unit>()
    private var next = 0L
    private val over = CompletableDeferred<Unit>()
    override val closed: Job get() = over

    private suspend fun connect(client: OkHttpClient) {
        socket = client.newWebSocket(Request.Builder().url(url).build(), this)
        scope.launch { for (text in frames) receive(text); close() }
        try { withTimeout(PATIENCE) { opened.await() } } catch (e: TimeoutCancellationException) { close(); throw JabatException(JabatException.Problem.RELAY, "The relay does not answer").apply { initCause(e) } } catch (e: Exception) { close(); throw e }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
    // The relay is a stranger. One that sends more than can be read loses its connection.
    override fun onMessage(webSocket: WebSocket, text: String) { if (!frames.trySend(text).isSuccess) end() }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = end()
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end()
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end()
    private fun end() { opened.completeExceptionally(JabatException(JabatException.Problem.RELAY, "The relay cannot be reached")); frames.close() }

    private fun receive(text: String) {
        val frame = parseObject(text) ?: return
        val id = frame.long("id")
        when (frame.text("type")) {
            "ack" -> waiting.remove(id)?.complete(Unit)
            "error" -> waiting.remove(id)?.completeExceptionally(JabatException(JabatException.Problem.RELAY, "The relay refused: ${frame.text("code")}"))
            "message" -> {
                val (topic, number) = (frame.text("topic") ?: return) to (frame.long("message") ?: return)
                handlers[topic]?.invoke(frame.text("payload") ?: return) { send { put("type", "received"); put("topic", topic); put("message", number) } }
            }
        }
    }
    private fun send(fields: JsonObjectBuilder.() -> Unit): Boolean = !over.isCompleted && socket?.send(buildJsonObject(fields).toString()) == true

    /** Sends a frame that the relay answers. A connection can look open long after the network is gone, so silence ends it. */
    private suspend fun ask(fields: JsonObjectBuilder.() -> Unit) {
        val id = next++
        val answer = CompletableDeferred<Unit>()
        waiting[id] = answer
        try {
            if (!send { fields(); put("id", id) }) throw gone()
            withTimeout(PATIENCE) { answer.await() }
        } catch (e: TimeoutCancellationException) { close(); throw gone().apply { initCause(e) } } finally { waiting.remove(id) }
    }
    private fun gone() = JabatException(JabatException.Problem.CLOSED, "The connection to the relay is gone")

    override suspend fun subscribe(topic: String, onMessage: (String, () -> Unit) -> Unit) { handlers[topic] = onMessage; ask { put("type", "subscribe"); put("topic", topic) } }
    override suspend fun publish(topic: String, payload: String, ttl: Long) = ask { put("type", "publish"); put("topic", topic); put("payload", payload); put("ttl", ttl) }
    override suspend fun ping() = ask { put("type", "ping") }
    override fun close() {
        if (!over.complete(Unit)) return
        socket?.close(1000, null)
        end()
        for (answer in waiting.values.toList()) answer.completeExceptionally(gone())
        waiting.clear()
        handlers.clear()
    }

    companion object {
        private val client by lazy { OkHttpClient.Builder().connectTimeout(Duration.ofMillis(PATIENCE)).pingInterval(Duration.ofSeconds(25)).build() }
        suspend fun connect(scope: CoroutineScope, url: String): Relay = SocketRelay(scope, url).apply { connect(client) }
    }
}
