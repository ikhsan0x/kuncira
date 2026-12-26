package org.kuncira.core.jabat

import java.net.URLDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.kuncira.core.dapp.hostOf
import org.kuncira.core.hexToBytes

/** What an app wants to be signed along with connecting (ERC-4361). */
class SignIn internal constructor(val domain: String, private val uri: String, private val nonce: String, private val issuedAt: String, private val expires: String?, private val statement: String?) {
    /** The text to sign for an account with this EVM [address] on the network [chainId]. */
    fun message(chainId: Long, address: String): String = listOfNotNull(
        "$domain wants you to sign in with your Ethereum account:", address, "", statement, "",
        "URI: $uri", "Version: 1", "Chain ID: $chainId", "Nonce: $nonce", "Issued At: $issuedAt", expires?.let { "Expiration Time: $it" },
    ).joinToString("\n")

    internal companion object {
        private val DOMAIN = Regex("[^\\s/?#@\\\\]{1,255}")
        private val NONCE = Regex("[a-zA-Z0-9]{8,128}")
        private val TIME = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?Z")
        /** A line break could smuggle in another field. */
        private val STATEMENT = Regex("[\\x20-\\x7e]{1,500}")

        /** Null when a field is not as it should be. A wallet can always connect without it. */
        fun read(given: JsonObject?): SignIn? {
            val (domain, uri, nonce, issuedAt) = listOf("domain", "uri", "nonce", "issuedAt").map { given?.text(it) ?: return null }
            val (expires, statement) = given?.text("expirationTime") to given?.text("statement")
            if ((given?.get("expirationTime") != null && expires == null) || (given?.get("statement") != null && statement == null)) return null
            val good = DOMAIN.matches(domain) && uri.none { it.isWhitespace() } && hostOf(uri) == domain && NONCE.matches(nonce) && TIME.matches(issuedAt) && (expires == null || TIME.matches(expires)) && (statement == null || STATEMENT.matches(statement))
            return if (good) SignIn(domain, uri, nonce, issuedAt, expires, statement) else null
        }
    }
}

/** What an app sent, and is waiting for the user to decide. Its name and website are what it says itself. */
class Proposal internal constructor(
    private val scope: CoroutineScope, private val connect: ConnectRelay, private val link: Link, private val relayUrl: String, private val secret: ByteArray, private val publicKey: ByteArray,
    val name: String, val url: String,
    /** The networks that it asks for, as CAIP-2 names. */
    val chains: List<String>,
    val signIn: SignIn?, internal var confirm: () -> Unit,
) {
    private var decided = false
    /** Called when the app gives up, or takes the answer of another wallet. */
    var onWithdrawn: () -> Unit = {}
    internal fun withdraw() { if (decided) return; decided = true; link.close(); onWithdrawn() }
    private fun decide() { if (decided) throw JabatException(JabatException.Problem.EXPIRED, "The app gave up"); decided = true }

    /** Shares [accounts], which are CAIP-10 names. [save] stores the session. It is called before this returns, and whenever something changes. */
    suspend fun approve(accounts: List<String>, signed: kotlin.Pair<String, String>?, save: suspend (SavedSession) -> Unit, onRequest: suspend (AppRequest) -> String): WalletSession {
        require(accounts.isNotEmpty() && accounts.all { it.substringBeforeLast(':') in chains }) { "Only networks that the app asked for" }
        decide()
        try {
            val own = KeyPair()
            val now = System.currentTimeMillis()
            val session = SavedSession(relayUrl, own.session(publicKey, secret).hex(), accounts, now + SavedSession.LIFETIME * 1000, now + SavedSession.CONFIRM)
            link.send(buildJsonObject {
                put("type", "approve"); put("publicKey", own.publicKey.hex()); putJsonArray("accounts") { accounts.forEach { add(it) } }; put("lifetime", SavedSession.LIFETIME)
                if (signed != null) putJsonObject("signIn") { put("message", signed.first); put("signature", signed.second) }
            }, SavedSession.ANSWER)
            confirm()
            save(session)
            return WalletSession(scope, connect, session, save, onRequest)
        } finally { link.close() }
    }

    suspend fun reject() {
        if (decided) return
        decide()
        try { link.send(buildJsonObject { put("type", "reject") }, SavedSession.ANSWER); confirm() } finally { link.close() }
    }

    companion object {
        private val LINK = Regex("jabat:([^@?]*)@([0-9]{1,9})\\?(.*)")
        private val KEY = Regex("[0-9a-f]{64}")
        private val CHAIN = Regex("[-a-z0-9]{3,8}:[-_a-zA-Z0-9]{1,32}")

        /** The relay and the secret in a link. The relay must be encrypted, unless it runs on this device. */
        internal fun read(text: String): kotlin.Pair<String, ByteArray> {
            fun bad(): Nothing = throw JabatException(JabatException.Problem.LINK, "Not a Jabat link")
            val (secret, version, query) = LINK.matchEntire(text.trim())?.destructured ?: bad()
            val relay = query.split('&').firstOrNull { it.startsWith("relay=") }?.let { try { URLDecoder.decode(it.drop(6), "UTF-8") } catch (_: IllegalArgumentException) { null } } ?: bad()
            if (version.toInt() != 1 || !KEY.matches(secret)) bad()
            checkRelay(relay)
            return relay to secret.hexToBytes()
        }
        internal fun checkRelay(url: String) {
            val local = url.startsWith("ws://") && url.replaceFirst("ws", "http").toHttpUrlOrNull()?.host in setOf("localhost", "127.0.0.1", "::1")
            if (!local && !(url.startsWith("wss://") && url.replaceFirst("wss", "https").toHttpUrlOrNull() != null)) throw JabatException(JabatException.Problem.LINK, "The relay is not encrypted")
        }

        /** Opens a link that was scanned or tapped, and asks the relay what the app wants. */
        suspend fun open(scope: CoroutineScope, text: String, connect: ConnectRelay = SocketRelay::connect): Proposal {
            val (relayUrl, secret) = read(text)
            var proposal: Proposal? = null
            var cancelled = false
            lateinit var link: Link
            link = Link(scope, relayUrl, LinkKeys.pairing(secret), connect) { message, confirm ->
                when (message.text("type")) {
                    "cancel" -> { cancelled = true; proposal?.withdraw() }
                    // Not confirmed until the user decides, so that the same link can be opened again.
                    "proposal" -> proposal?.let { it.confirm = confirm } ?: run { proposal = propose(scope, connect, link, relayUrl, secret, message, confirm) }
                }
            }
            link.open()
            return proposal?.takeUnless { cancelled } ?: run { link.close(); throw JabatException(JabatException.Problem.EXPIRED, "The link has expired or was used") }
        }

        private fun propose(scope: CoroutineScope, connect: ConnectRelay, link: Link, relayUrl: String, secret: ByteArray, message: JsonObject, confirm: () -> Unit): Proposal? {
            val key = message.text("publicKey")?.takeIf(KEY::matches) ?: return null
            val metadata = message["metadata"] as? JsonObject ?: return null
            val chains = (message["chains"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { c -> c.isString }?.content?.takeIf(CHAIN::matches) ?: return null }?.takeIf { it.isNotEmpty() } ?: return null
            return Proposal(scope, connect, link, relayUrl, secret, key.hexToBytes(), metadata.text("name") ?: return null, metadata.text("url") ?: return null, chains.distinct(), SignIn.read(message["signIn"] as? JsonObject), confirm)
        }
    }
}
