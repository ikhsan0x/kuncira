package org.kuncira.core.jabat

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

typealias ConnectRelay = suspend (CoroutineScope, String) -> Relay

/**
 * An encrypted link to an app that survives lost connections. It connects again for as long as it is open, and sends whatever the relay
 * does not have yet. [onMessage] can get a message more than once. Everything runs in [scope], which has one thread.
 */
internal class Link(private val scope: CoroutineScope, private val relayUrl: String, private val keys: LinkKeys, private val connect: ConnectRelay, private val onMessage: (JsonObject, confirm: () -> Unit) -> Unit) {
    private class Outgoing(val payload: String, val until: Long) { val done = CompletableDeferred<Unit>() }
    private val outgoing = mutableListOf<Outgoing>()
    private var relay: Relay? = null
    private var pause = CompletableDeferred<Unit>()
    var closed = false; private set

    /** Connects, and fails if that does not work. Afterwards every message that was waiting has arrived. */
    suspend fun open() { try { join() } catch (e: Exception) { close(); throw e }; stay() }
    /** Connects in the background, and keeps trying. */
    fun start() = stay()

    private suspend fun join() {
        val next = connect(scope, relayUrl)
        try {
            next.subscribe(keys.inbox) { payload, confirm ->
                // What cannot be read was sent by the relay, or by somebody who knows the topic.
                if (!closed) open(keys.receive, payload, keys.inbox)?.let(::parseObject)?.let { onMessage(it, confirm) }
            }
            if (closed) throw gone()
        } catch (e: Exception) { next.close(); throw e }
        relay = next
        for (message in outgoing.toList()) scope.launch { publish(next, message) }
    }
    private fun gone() = JabatException(JabatException.Problem.CLOSED, "The connection is closed")

    private fun stay() { scope.launch {
        var failures = 0
        while (!closed) {
            if (relay == null) try { join() } catch (_: IOException) { rest(failures++); continue }
            val since = System.nanoTime()
            relay?.closed?.join()
            relay = null
            // A connection that ends soon counts as a failure, or a busy relay would be hit without pause.
            if (System.nanoTime() - since >= STABLE) failures = 0 else rest(failures++)
        }
    } }
    /** Waits longer after every failure, and never quite as long as others do. */
    private suspend fun rest(failures: Int) {
        if (closed) return
        val longest = minOf(LONGEST, FIRST shl failures.coerceAtMost(10))
        pause = CompletableDeferred()
        withTimeoutOrNull(longest / 2 + random.nextInt((longest / 2).toInt())) { pause.await() }
    }

    private suspend fun publish(relay: Relay, message: Outgoing) {
        try {
            relay.publish(keys.outbox, message.payload, ((message.until - System.currentTimeMillis()) / 1000).coerceAtLeast(1))
            message.done.complete(Unit)
        } catch (e: JabatException) {
            // If only the connection broke, the next one sends the message again.
            if (e.problem != JabatException.Problem.CLOSED) message.done.completeExceptionally(e)
        }
    }

    /** Returns once the relay has the message, however many connections that takes. The relay keeps it for [ttl] seconds. */
    suspend fun send(text: JsonObject, ttl: Long) {
        if (closed) throw gone()
        val message = Outgoing(seal(keys.send, text.toString(), keys.outbox), System.currentTimeMillis() + ttl * 1000)
        outgoing += message
        relay?.let { scope.launch { publish(it, message) } }
        try { withTimeout(ttl * 1000) { message.done.await() } } catch (e: TimeoutCancellationException) { throw JabatException(JabatException.Problem.RELAY, "The relay could not be reached in time").apply { initCause(e) } } finally { outgoing -= message }
    }

    /** Checks the connection, or connects now instead of waiting for the next attempt. */
    fun wake() { val now = relay; if (now != null) scope.launch { try { now.ping() } catch (_: IOException) { /* it is replaced */ } } else pause.complete(Unit) }

    fun close() {
        if (closed) return
        closed = true
        for (message in outgoing.toList()) message.done.completeExceptionally(gone())
        relay?.close()
        pause.complete(Unit)
    }

    private companion object {
        const val FIRST = 500L
        const val LONGEST = 30_000L
        const val STABLE = 10_000_000_000L
    }
}
