package org.kuncira.core.jabat

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.kuncira.core.dapp.AppException
import org.kuncira.core.hexToBytes

/** What it takes to pick a connection up again. The [secret] opens its messages, so this is stored where the wallet keeps its other data. */
@Serializable
data class SavedSession(
    val relayUrl: String, val secret: String, val accounts: List<String>, val expires: Long,
    /** When to give up on an app that never got the approval. Null once it has. */
    val confirmBy: Long? = null,
    /** The requests that the user has seen, so that neither the relay nor a retry can show one twice. */
    val seen: List<String> = emptyList(),
) {
    internal companion object {
        /** Seven days, the longest that the protocol allows. */
        const val LIFETIME = 7 * 24 * 60 * 60L
        /** How long an app has to pick up an approval, in milliseconds. */
        const val CONFIRM = 24 * 60 * 60_000L
        /** How long the relay keeps an answer. */
        const val ANSWER = 5 * 60L
        const val GOODBYE = 24 * 60 * 60L
        const val MOST_SEEN = 1000
    }
}
/** [chainId] is the CAIP-2 name of a network that the user has shared. */
class AppRequest(val chainId: String, val method: String, val params: JsonElement?)

/** An approved connection to an app. */
class WalletSession(private val scope: CoroutineScope, connect: ConnectRelay = SocketRelay::connect, saved: SavedSession, private val save: suspend (SavedSession) -> Unit, private val onRequest: suspend (AppRequest) -> String) {
    private var state = saved
    private val chains = saved.accounts.map { it.substringBeforeLast(':') }.toSet()
    private val working = mutableSetOf<Job>()
    private var expiry: Job? = null
    private var over = false
    /** Called once, when the connection is over for good. */
    var onEnd: () -> Unit = {}
        set(value) { field = value; if (over) value() }
    val expires: Long get() = state.expires
    private val link = Link(scope, saved.relayUrl, LinkKeys.session(saved.secret.hexToBytes()), connect, ::receive)

    init {
        until(minOf(saved.expires, saved.confirmBy ?: saved.expires))
        link.start()
    }
    private fun until(time: Long) { expiry?.cancel(); expiry = scope.launch { delay(time - System.currentTimeMillis()); finish() } }
    private fun finish() { if (over) return; over = true; expiry?.cancel(); link.close(); onEnd() }
    /** What could not be stored, because the wallet locked meanwhile, is not confirmed either. So the relay brings it again. */
    private fun run(work: suspend () -> Unit) { val job = scope.launch(start = CoroutineStart.LAZY) { try { work() } catch (_: IOException) { } }; working += job; job.invokeOnCompletion { working -= job }; job.start() }

    private fun receive(message: JsonObject, confirm: () -> Unit) {
        val type = message.text("type")
        if (type != "ready" && type != "request" && type != "disconnect") return
        val fresh = state.confirmBy != null
        if (fresh) { state = state.copy(confirmBy = null); until(state.expires) }
        when (type) {
            "disconnect" -> { confirm(); finish() }
            "ready" -> run { if (fresh) save(state); confirm() }
            else -> {
                val (id, chainId, method) = listOf("id", "chainId", "method").map { message.text(it) ?: return }
                if (!ID.matches(id)) return
                if (id in state.seen) { confirm(); return }
                state = state.copy(seen = (state.seen + id).takeLast(SavedSession.MOST_SEEN))
                run {
                    // Remembered before the relay forgets it, and before the user can act on it.
                    save(state)
                    confirm()
                    val answer = answer(id, AppRequest(chainId, method, message["params"]))
                    // Fails only if the connection ended in the meantime, or the relay was away for too long.
                    try { link.send(answer, SavedSession.ANSWER) } catch (_: IOException) { }
                }
            }
        }
    }
    private suspend fun answer(id: String, request: AppRequest): JsonObject {
        fun message(type: String, fields: JsonObjectBuilder.() -> Unit) = buildJsonObject { put("type", type); put("id", id); fields() }
        fun error(code: Int, text: String) = message("error") { put("code", code); put("message", text) }
        return try {
            if (request.chainId !in chains) throw AppException(AppException.UNAUTHORIZED, "This network was not shared")
            val result = onRequest(request)
            message("result") { put("result", result) }
        } catch (e: AppException) { error(e.code, e.message.orEmpty()) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            // What went wrong inside the wallet is not for the app.
            error(AppException.INTERNAL, "Internal wallet error")
        }
    }

    /** Returns once every request has its answer. */
    suspend fun idle() { while (working.isNotEmpty()) working.toList().joinAll() }
    fun wake() = link.wake()
    /** Ends the connection for both sides. */
    suspend fun disconnect() {
        if (over) return
        over = true
        expiry?.cancel()
        withTimeoutOrNull(3_000) { try { link.send(buildJsonObject { put("type", "disconnect") }, SavedSession.GOODBYE) } catch (_: IOException) { } }
        link.close()
        onEnd()
    }
    /** Lets go of the connection without ending it. */
    fun close() { if (over) return; over = true; onEnd = {}; expiry?.cancel(); link.close() }

    private companion object { val ID = Regex("[0-9a-f]{32}") }
}
