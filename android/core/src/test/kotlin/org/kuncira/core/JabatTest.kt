package org.kuncira.core

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.dapp.AppException
import org.kuncira.core.jabat.JabatException
import org.kuncira.core.jabat.KeyPair
import org.kuncira.core.jabat.LinkKeys
import org.kuncira.core.jabat.Proposal
import org.kuncira.core.jabat.Relay
import org.kuncira.core.jabat.SavedSession
import org.kuncira.core.jabat.SignIn
import org.kuncira.core.jabat.WalletSession
import org.kuncira.core.jabat.hex
import org.kuncira.core.jabat.open
import org.kuncira.core.jabat.randomBytes
import org.kuncira.core.jabat.seal

/** A relay in memory that records everything, and can be as hostile as a real one. */
private class MemoryRelay {
    class Message(val topic: String, val payload: String, val ttl: Long)
    val published = mutableListOf<Message>()
    val mailbox = mutableListOf<Message>()
    private val open = mutableListOf<Connection>()
    var down = false
    val connections get() = open.size

    inner class Connection : Relay {
        val handlers = mutableMapOf<String, (String, () -> Unit) -> Unit>()
        private val over = CompletableDeferred<Unit>()
        override val closed: Job get() = over
        private fun alive() { if (this !in open) throw JabatException(JabatException.Problem.CLOSED, "Gone") }
        fun deliver(m: Message) { handlers[m.topic]?.invoke(m.payload) { mailbox -= m } }
        override suspend fun subscribe(topic: String, onMessage: (String, () -> Unit) -> Unit) { alive(); handlers[topic] = onMessage; mailbox.filter { it.topic == topic }.forEach(::deliver) }
        override suspend fun publish(topic: String, payload: String, ttl: Long) { alive(); val m = Message(topic, payload, ttl); published += m; mailbox += m; open.toList().forEach { it.deliver(m) } }
        override suspend fun ping() = alive()
        override fun close() { if (open.remove(this)) over.complete(Unit) }
    }
    fun connect(): Relay { if (down) throw JabatException(JabatException.Problem.RELAY, "Down"); return Connection().also { open += it } }
    fun drop() = open.toList().forEach { it.close() }
    /** Sends a payload to whoever listens, without storing it. */
    fun inject(topic: String, payload: String) = open.toList().forEach { it.deliver(Message(topic, payload, 1)) }
}

/** The app's side, written only for these tests from docs/PROTOCOL.md of Jabat. */
private class TestApp(private val relay: MemoryRelay, private val signIn: JsonObject? = null, private val chains: List<String> = listOf("eip155:8453")) {
    private val secret = randomBytes(32)
    private val own = KeyPair()
    private val pairing = LinkKeys.pairing(secret).other
    val uri = "jabat:${secret.hex()}@1?relay=wss%3A%2F%2Frelay.example%2Fv1"
    val heard = mutableListOf<JsonObject>()
    private lateinit var line: Relay
    lateinit var keys: LinkKeys
    suspend fun offer(): TestApp {
        line = relay.connect()
        say(pairing, buildJsonObject {
            put("type", "proposal"); put("publicKey", own.publicKey.hex()); put("metadata", buildJsonObject { put("name", "Toko Kopi"); put("url", "https://toko.example/bayar") })
            put("chains", JsonArray(chains.map(::JsonPrimitive))); signIn?.let { put("signIn", it) }
        })
        line.subscribe(pairing.inbox) { payload, confirm -> confirm(); heard += read(pairing, payload) }
        return this
    }
    private fun read(keys: LinkKeys, payload: String) = parseForeign(open(keys.receive, payload, keys.inbox)!!).jsonObject
    suspend fun say(keys: LinkKeys, message: JsonObject) = line.publish(keys.outbox, seal(keys.send, message.toString(), keys.outbox), 300)
    suspend fun cancel() = say(pairing, buildJsonObject { put("type", "cancel") })
    /** Picks up the approval, like the app does it. */
    suspend fun join(): JsonObject {
        val approval = heard.single { it["type"] == JsonPrimitive("approve") }
        val wallet = approval.getValue("publicKey").jsonPrimitive.content.hexToBytes()
        // Only the wallet's side is in the app, so the order of the keys is written out here.
        keys = LinkKeys.session(sessionSecret(wallet)).other
        line.subscribe(keys.inbox) { payload, confirm -> confirm(); heard += read(keys, payload) }
        say(keys, buildJsonObject { put("type", "ready") })
        return approval
    }
    private fun sessionSecret(wallet: ByteArray): ByteArray = org.bouncycastle.crypto.generators.HKDFBytesGenerator(org.bouncycastle.crypto.digests.SHA256Digest()).run {
        init(org.bouncycastle.crypto.params.HKDFParameters(own.shared(wallet), secret, "jabat/1 session".encodeToByteArray() + own.publicKey + wallet)); ByteArray(32).also { generateBytes(it, 0, 32) }
    }
    var id = randomBytes(16).hex()
    suspend fun request(method: String, chain: String = chains[0], with: String = randomBytes(16).hex()): String { id = with; say(keys, buildJsonObject { put("type", "request"); put("id", with); put("chainId", chain); put("method", method); put("params", buildJsonArray { add(JsonPrimitive("0x00")) }) }); return with }
    suspend fun answer(id: String): JsonObject = withTimeout(5_000) { while (true) { heard.find { it["id"] == JsonPrimitive(id) }?.let { return@withTimeout it }; delay(5) }; error("Never") }
}

class JabatTest {
    private val vectors = parseForeign(File(System.getProperty("kuncira.shared"), "test-vectors/jabat.json").readText()).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private val account = "eip155:8453:0x1111111111111111111111111111111111111111"

    @Test fun worksOutTheKeysLikeTheVectorsOfJabat() {
        val (app, wallet) = vectors.getValue("app").jsonObject to KeyPair(vectors.getValue("wallet").jsonObject.text("secretKey").hexToBytes())
        assertEquals(vectors.getValue("wallet").jsonObject.text("publicKey"), wallet.publicKey.hex())
        val pairing = vectors.getValue("pairing").jsonObject
        val (relay, secret) = Proposal.read(pairing.text("uri"))
        assertEquals(pairing.text("relayUrl") to pairing.text("secret"), relay to secret.hex())
        val session = vectors.getValue("session").jsonObject
        assertEquals(session.text("sharedSecret"), wallet.shared(app.text("publicKey").hexToBytes()).hex())
        assertEquals(session.text("secret"), wallet.session(app.text("publicKey").hexToBytes(), secret).hex())
        for ((file, keys) in listOf(pairing to LinkKeys.pairing(secret), session to LinkKeys.session(session.text("secret").hexToBytes()))) {
            assertEquals(listOf("walletInbox", "appInbox", "appToWalletKey", "walletToAppKey").map { file.text(it) }, listOf(keys.inbox, keys.outbox, keys.receive.hex(), keys.send.hex()))
            for (m in file.getValue("messages").jsonArray.map { it.jsonObject }) {
                val (key, topic) = if (m.text("from") == "app") keys.receive to keys.inbox else keys.send to keys.outbox
                assertEquals(m["message"], parseForeign(open(key, m.text("box"), topic)!!))
                assertNull(open(key, m.text("box"), keys.outbox.takeIf { it != topic } ?: keys.inbox)) // meant for the other side
                val nonce = m.text("box").take(48).hexToBytes()
                assertEquals(m.text("box"), seal(key, open(key, m.text("box"), topic)!!, topic, nonce))
            }
        }
        // A key of zeros gives everybody the same secret.
        assertThrows(IllegalArgumentException::class.java) { wallet.session(ByteArray(32), secret) }
        for (bad in listOf("", "00", "zz".repeat(60), "00".repeat(24), "00".repeat(60))) assertNull(open(ByteArray(32), bad, "ab"))
    }

    @Test fun refusesLinksThatMakeNoSense() {
        val key = "ab".repeat(32)
        for (good in listOf("jabat:$key@1?relay=wss%3A%2F%2Frelay.example", " jabat:$key@1?x=1&relay=ws%3A%2F%2Flocalhost%3A8080 ", "jabat:$key@1?relay=ws%3A%2F%2F%5B%3A%3A1%5D%3A80")) assertNotNull(Proposal.read(good))
        for (bad in listOf("", "https://toko.example", "jabat:", "jabat:$key@2?relay=wss%3A%2F%2Frelay.example", "jabat:abc@1?relay=wss%3A%2F%2Frelay.example", "jabat:$key@1?relay=ws%3A%2F%2Frelay.example", "jabat:$key@1?relay=https%3A%2F%2Frelay.example", "jabat:$key@1", "jabat:$key@1?relay=ws%3A%2F%2Flocalhost.evil.example", "jabat:$key@1?relay=%zz", "jabat:${key.uppercase()}@1?relay=wss%3A%2F%2Frelay.example"))
            assertEquals(bad, JabatException.Problem.LINK, assertThrows(bad, JabatException::class.java) { Proposal.read(bad) }.problem)
    }

    private fun together(work: suspend CoroutineScope.(MemoryRelay) -> Unit) = runBlocking { withTimeout(20_000) { work(MemoryRelay()) }; coroutineContext.cancelChildren() }
    private suspend fun CoroutineScope.connect(relay: MemoryRelay, app: TestApp, saved: MutableList<SavedSession>, onRequest: suspend (String) -> String = { it }): WalletSession {
        val session = Proposal.open(this, app.uri) { _, _ -> relay.connect() }.approve(listOf(account), null, { saved += it }) { onRequest(it.method) }
        app.join()
        return session
    }

    @Test fun connectsAndAnswers() = together { relay ->
        val app = TestApp(relay).offer()
        val proposal = Proposal.open(this, app.uri) { _, _ -> relay.connect() }
        assertEquals(listOf("Toko Kopi", "https://toko.example/bayar", listOf("eip155:8453"), null), listOf(proposal.name, proposal.url, proposal.chains, proposal.signIn))
        val saved = mutableListOf<SavedSession>()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { proposal.approve(listOf(account.replace("8453", "1")), null, { }) { "" } } }
        val session = proposal.approve(listOf(account), null, { saved += it }) { r -> when (r.method) { "personal_sign" -> "0x${r.params!!.jsonArray.size}"; "no" -> throw AppException.declined(); else -> error("secret of the wallet") } }
        val approval = app.join()
        assertEquals(604_800, approval.getValue("lifetime").jsonPrimitive.int)
        assertEquals(JsonPrimitive("0x1"), app.answer(app.request("personal_sign"))["result"])
        assertEquals(4001, app.answer(app.request("no")).getValue("code").jsonPrimitive.int)
        assertEquals("Internal wallet error", app.answer(app.request("boom")).text("message"))
        assertEquals(4100, app.answer(app.request("personal_sign", "eip155:1")).getValue("code").jsonPrimitive.int)
        assertEquals(4, saved.last().seen.size)
        assertNull(saved.last().confirmBy)
        // The relay sees only what it cannot read.
        assertTrue(relay.published.none { "personal_sign" in it.payload || "toko" in it.payload })
        session.disconnect()
        assertEquals("disconnect", app.heard.last().text("type"))
        assertEquals(JabatException.Problem.EXPIRED, assertThrows(JabatException::class.java) { runBlocking { Proposal.open(this, app.uri) { _, _ -> relay.connect() } } }.problem)
    }

    @Test fun showsEveryRequestOnce() = together { relay ->
        val app = TestApp(relay).offer()
        val saved = mutableListOf<SavedSession>()
        val asked = mutableListOf<String>()
        val session = connect(relay, app, saved) { asked += it; "0x" }
        val id = app.request("eth_a")
        app.answer(id)
        val payload = relay.published.last { it.topic == app.keys.outbox }.payload
        relay.inject(app.keys.outbox, payload)
        app.request("eth_a", with = id)
        relay.inject(app.keys.outbox, "nonsense")
        // A message of the wallet cannot be sent back to it as one of the app.
        relay.inject(app.keys.outbox, relay.published.last { it.topic == app.keys.inbox }.payload)
        app.answer(app.request("eth_b"))
        assertEquals(listOf("eth_a", "eth_b"), asked)
        // The same after the wallet was closed and opened again.
        session.close()
        val again = WalletSession(this, { _, _ -> relay.connect() }, saved.last(), { saved += it }) { asked += it.method; "0x" }
        relay.inject(app.keys.outbox, payload)
        app.answer(app.request("eth_c"))
        assertEquals(listOf("eth_a", "eth_b", "eth_c"), asked)
        again.close()
    }

    @Test fun survivesALostConnection() = together { relay ->
        val app = TestApp(relay).offer()
        val slow = CompletableDeferred<String>()
        val session = Proposal.open(this, app.uri) { _, _ -> relay.connect() }.approve(listOf(account), null, { }) { slow.await() }
        app.join()
        val id = app.request("personal_sign")
        delay(20)
        assertEquals(2, relay.connections)
        relay.drop(); relay.down = true
        slow.complete("0xab")
        delay(700)
        relay.down = false
        session.wake()
        session.idle()
        // The answer waits at the relay, although the app is away.
        assertTrue(relay.mailbox.any { open(app.keys.receive, it.payload, app.keys.inbox)?.let { t -> "0xab" in t && id in t } == true })
        session.close()
    }

    @Test fun endsWithTheAppOrInTime() = together { relay ->
        val app = TestApp(relay).offer()
        val saved = mutableListOf<SavedSession>()
        var ended = 0
        connect(relay, app, saved).onEnd = { ended++ }
        app.say(app.keys, buildJsonObject { put("type", "disconnect") })
        delay(20)
        assertEquals(1, ended)
        // An app that never picked its approval up is forgotten after a day.
        WalletSession(this, { _, _ -> relay.connect() }, saved.first().copy(confirmBy = System.currentTimeMillis() + 50), { }) { "" }.onEnd = { ended++ }
        WalletSession(this, { _, _ -> relay.connect() }, saved.last().copy(expires = System.currentTimeMillis() - 1), { }) { "" }.onEnd = { ended++ }
        delay(200)
        assertEquals(3, ended)
    }

    @Test fun forgetsALinkThatTheAppTakesBack() = together { relay ->
        val app = TestApp(relay).offer()
        val proposal = Proposal.open(this, app.uri) { _, _ -> relay.connect() }
        var gone = false
        proposal.onWithdrawn = { gone = true }
        app.cancel()
        assertTrue(gone)
        assertThrows(JabatException::class.java) { runBlocking { proposal.approve(listOf(account), null, { }) { "" } } }
        proposal.reject()
        assertFalse(app.heard.any { it.text("type") == "reject" })
        val other = TestApp(relay).offer()
        Proposal.open(this, other.uri) { _, _ -> relay.connect() }.reject()
        assertEquals("reject", other.heard.last().text("type"))
        relay.down = true
        assertEquals(JabatException.Problem.RELAY, assertThrows(JabatException::class.java) { runBlocking { Proposal.open(this, other.uri) { _, _ -> relay.connect() } } }.problem)
    }

    private fun login(vararg changes: Pair<String, String>) = JsonObject((mapOf("domain" to "toko.example", "uri" to "https://toko.example/masuk", "nonce" to "4f1c2b7a9d3e5f60", "issuedAt" to "2026-12-26T00:00:00.000Z") + changes).mapValues { JsonPrimitive(it.value) })
    @Test fun writesTheTextOfALoginItself() {
        val address = "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266"
        assertEquals("toko.example wants you to sign in with your Ethereum account:\n$address\n\n\nURI: https://toko.example/masuk\nVersion: 1\nChain ID: 8453\nNonce: 4f1c2b7a9d3e5f60\nIssued At: 2026-12-26T00:00:00.000Z", SignIn.read(login())!!.message(8453, address))
        val long = SignIn.read(login("statement" to "Masuk ke Toko Kopi.", "expirationTime" to "2026-12-27T00:00:00Z"))!!.message(1, address)
        assertTrue(long, "account:\n$address\n\nMasuk ke Toko Kopi.\n\nURI:" in long && long.endsWith("\nExpiration Time: 2026-12-27T00:00:00Z"))
        for (bad in listOf("domain" to "bank.example", "domain" to "a@toko.example", "uri" to "https://bank.example", "nonce" to "short", "nonce" to "with space1", "issuedAt" to "today", "statement" to "a\nChain ID: 1", "expirationTime" to "never")) assertNull("$bad", SignIn.read(login(bad)))
        assertNull(SignIn.read(null))
    }

    /** The real app library and the real relay of Jabat, in Node. Skipped where the packages of the web app are not installed. */
    @Test fun talksToTheRealLibrary() {
        val web = File(System.getProperty("kuncira.shared"), "../web")
        assumeTrue("Node.js or the packages are not installed", File(web, "node_modules/@jabat/relay").exists() && runCatching { ProcessBuilder("node", "--version").start().waitFor() }.getOrNull() == 0)
        val node = ProcessBuilder("node", File(web, "tests/jabat-app.mjs").path).directory(web).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val lines = node.inputStream.bufferedReader()
            val uri = lines.readLine()
            runBlocking { withTimeout(30_000) {
                val proposal = Proposal.open(this, uri)
                assertEquals("Toko Kopi" to listOf("eip155:8453", "eip155:1"), proposal.name to proposal.chains)
                val phrase = Phrase.create(12)
                val me = Keys.addresses(phrase, 1).single().getValue(Family.EVM)
                val message = proposal.signIn!!.message(8453, me.text)
                val session = proposal.approve(listOf("eip155:8453:$me"), message to Keys.signMessage(phrase, 0, me, message.encodeToByteArray()), { }) { r -> if (r.method == "personal_sign") Keys.signMessage(phrase, 0, me, r.params!!.jsonArray[0].jsonPrimitive.content.hexToBytes()) else throw AppException.declined() }
                val ended = CompletableDeferred<Unit>()
                session.onEnd = { ended.complete(Unit) }
                ended.await()
            } }
            // The app has checked the login and the signature itself.
            assertEquals("signed in, signed, declined 4001", lines.readLine())
        } finally { node.destroy() }
    }
}
