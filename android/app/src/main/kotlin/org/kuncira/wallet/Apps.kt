package org.kuncira.wallet

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.math.BigInteger
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.kuncira.core.Address
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.PermitKind
import org.kuncira.core.checkContract
import org.kuncira.core.dapp.AppException
import org.kuncira.core.dapp.Ask
import org.kuncira.core.dapp.hostOf
import org.kuncira.core.dapp.nameOf
import org.kuncira.core.dapp.networkOf
import org.kuncira.core.dapp.readRequest
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.takingBack
import org.kuncira.core.jabat.AppRequest
import org.kuncira.core.jabat.ConnectRelay
import org.kuncira.core.jabat.JabatException
import org.kuncira.core.jabat.Proposal
import org.kuncira.core.jabat.SavedSession
import org.kuncira.core.jabat.WalletSession
import org.kuncira.wallet.vault.Gate

/** An app that the user has connected. [account] is the number of the account that it sees, and [expires] is in milliseconds. */
@Serializable
data class SavedApp(
    val id: String, val name: String,
    /** For a page in the browser, its origin as the browser saw it. Any other app only says that this is its website. */
    val url: String, val account: Int, val expires: Long,
    /** The connection to an app outside the browser. */
    val link: SavedSession? = null,
    /** The network that a page in the browser uses now. */
    val network: String? = null,
) {
    val inBrowser: Boolean get() = link == null
    val host: String? get() = hostOf(url)
}

/** A permission that was given through Kuncira, kept to find it again and take it back. What it allows now is read from the network. */
@Serializable
data class SavedPermission(
    val networkId: String, val owner: String, val kind: PermitKind, val asset: String, val spender: String, val id: String? = null, val symbol: String, val decimals: Int?, val app: String, val time: Long,
    /** For one that was only signed: until when somebody can still hand it in, in seconds. */
    val usable: Long? = null,
) {
    internal val key get() = listOf(networkId, owner, kind, asset, spender, id)
}

/** Something an app wants, until the user has decided. */
class Request(
    /** Null for what the user started in Kuncira. */
    val from: SavedApp?,
    /** The number of the account that it is for. */
    val account: Int, val ask: Ask,
) {
    internal val result = CompletableDeferred<String>()
    /** True while the approved request is carried out. */
    var deciding by mutableStateOf(false)
    fun answer(value: String) { result.complete(value) }
    fun refuse() { result.completeExceptionally(if (ask is Ask.Unsupported) AppException(AppException.UNSUPPORTED, "Kuncira cannot show what this request does, so it does not support it") else AppException.declined()) }
}

/** An app outside the browser that wants to connect. */
class Offer(
    val name: String, val url: String, val networks: List<Network>,
    /** How many of its networks Kuncira does not have, or has switched off. */
    val missing: Int,
    /** The website that it wants the user to log in to along the way, and the whole text that this signs. */
    val login: String?, val message: String?,
) {
    val host: String? get() = hostOf(url)
    /** False when it wants a login to another website, which only a dishonest app does. */
    val honest: Boolean get() = login == null || login == host
}
enum class ConnectProblem { LINK, EXPIRED, RELAY }

/** The connections to apps. They are open only while the wallet is: a locked one forgets their keys, and requests wait at the relay. */
class Apps internal constructor(private val model: WalletModel, private val scope: CoroutineScope, private val connect: ConnectRelay) {
    var offer by mutableStateOf<Offer?>(null); private set
    /** True while the relay is asked what an app wants. */
    var opening by mutableStateOf(false); private set
    var problem by mutableStateOf<ConnectProblem?>(null); private set
    var waiting by mutableStateOf(emptyList<Request>()); private set
    val full: Boolean get() = model.data.apps.size >= MOST_APPS
    private var proposal: Proposal? = null
    private var asking: Job? = null
    private val sessions = mutableMapOf<String, WalletSession>()

    // --- connecting ---

    /** Reads a link or code of an app, and asks the relay what the app wants. */
    fun open(link: String) {
        decline()
        if (!link.trim().startsWith("jabat:")) { problem = ConnectProblem.LINK; return }
        opening = true
        asking = scope.launch {
            try {
                val found = Proposal.open(scope, link, connect)
                proposal = found
                found.onWithdrawn = { if (proposal === found) { forget(); problem = ConnectProblem.EXPIRED } }
                offer = describe(found)
            } catch (e: JabatException) {
                problem = when (e.problem) { JabatException.Problem.LINK -> ConnectProblem.LINK; JabatException.Problem.EXPIRED -> ConnectProblem.EXPIRED; else -> ConnectProblem.RELAY }
            } catch (_: IOException) { problem = ConnectProblem.RELAY } finally { opening = false }
        }
    }
    private fun describe(p: Proposal): Offer {
        val networks = p.chains.mapNotNull(::networkOf).filter { it in model.networks }
        val login = p.signIn?.takeIf { networks.isNotEmpty() }
        return Offer(nameOf(p.name), p.url, networks, p.chains.size - networks.size, login?.domain, login?.message(networks.first().chainId, model.address.text))
    }
    private fun forget() { proposal = null; offer = null }

    /** Whoever leaves the page of an app does not want it. */
    fun decline() {
        val old = proposal
        asking?.cancel()
        opening = false
        problem = null
        forget()
        if (old != null) scope.launch { try { old.reject() } catch (_: IOException) { /* the link runs out by itself */ } }
    }

    /** Shares the open account, and logs in along the way if the app asked for it. False means the user said no to the fingerprint. */
    suspend fun connect(gate: () -> Gate): Boolean {
        val (current, wanted) = (proposal ?: return false) to (offer ?: return false)
        if (!wanted.honest || wanted.networks.isEmpty() || full) return false
        val account = model.data.current
        val owner = model.address.text
        // Exactly the text that was on the screen.
        val signed = wanted.message?.let { it to (model.signMessage(account, Bytes(it.encodeToByteArray()), gate()) ?: return false) }
        val id = UUID.randomUUID().toString()
        val entry = SavedApp(id, wanted.name, wanted.url, account, 0)
        // Whoever leaves the screen now must not end up with a connection that only the app knows about.
        return withContext(NonCancellable) {
            try {
                // The connection is stored as soon as it exists, and that is before this is done.
                follow(id, current.approve(wanted.networks.map { "eip155:${it.chainId}:$owner" }, signed, { keep(id, it, entry) }) { ask(id, it) })
                forget()
                true
            } catch (_: IOException) {
                model.update { d -> d.copy(apps = d.apps.filter { it.id != id }) }
                decline()
                problem = ConnectProblem.RELAY
                false
            }
        }
    }
    /** An app's request is shown only after this, so that one that was answered never comes back. */
    private suspend fun keep(id: String, session: SavedSession, fresh: SavedApp? = null) {
        if (model.stage != Stage.OPEN) throw IOException("The wallet is locked")
        model.update { d ->
            if (d.apps.any { it.id == id }) d.copy(apps = d.apps.map { if (it.id == id) it.copy(link = session, expires = session.expires) else it })
            else if (fresh != null) d.copy(apps = d.apps + fresh.copy(link = session, expires = session.expires)) else d
        }
    }
    private fun follow(id: String, session: WalletSession) { sessions[id] = session; session.onEnd = { scope.launch { remove(id) } } }

    private fun find(id: String): SavedApp? = model.data.apps.find { it.id == id }
    private suspend fun remove(id: String) {
        sessions.remove(id)
        for (r in waiting) if (r.from?.id == id) r.refuse()
        val app = find(id) ?: return
        model.update { d -> d.copy(apps = d.apps.filter { it.id != id }) }
        model.browser.left(app)
    }
    fun disconnect(id: String) { val session = sessions[id]; scope.launch { remove(id); session?.disconnect() } }

    /** Remembers that a page of the browser may see an account. An older connection of the same website ends. */
    internal suspend fun add(origin: String, name: String, network: Network): SavedApp {
        if (full && model.data.apps.none { it.inBrowser && it.url == origin }) throw AppException(AppException.BUSY, "Too many websites are connected")
        val app = SavedApp(UUID.randomUUID().toString(), name, origin, model.data.current, model.now() + LIFETIME, network = network.id)
        model.update { d -> d.copy(apps = d.apps.filterNot { it.inBrowser && it.url == origin } + app) }
        return app
    }
    fun site(origin: String?): SavedApp? = model.data.apps.find { it.inBrowser && it.url == origin && it.expires > model.now() }
    fun ownerOf(app: SavedApp): Address? = model.addresses.getOrNull(app.account)

    // --- requests ---

    private suspend fun ask(id: String, request: AppRequest): String {
        val from = find(id)
        val owner = from?.let(::ownerOf) ?: throw AppException(AppException.UNAUTHORIZED, "This account was not shared")
        val network = networkOf(request.chainId) ?: throw AppException(AppException.UNAUTHORIZED, "This network was not shared")
        return ask(from, network, readRequest(network, request.method, request.params, owner))
    }
    /** Shows a request, and waits for the user. An app can wait for one answer at a time, and all together for a few, so that none can flood the user. */
    internal suspend fun ask(from: SavedApp, network: Network, ask: Ask): String {
        if (network !in model.networks) throw AppException(AppException.UNAUTHORIZED, "The user switched this network off")
        if (waiting.size >= MOST_WAITING || waiting.any { it.from?.id == from.id }) throw AppException(AppException.BUSY, "Kuncira is still waiting for the user")
        return show(Request(from, from.account, ask))
    }
    private suspend fun show(request: Request): String {
        waiting = waiting + request
        try { return request.result.await() } finally { waiting = waiting - request }
    }
    /** Takes a permission back. The user checks it like anything that an app asks for. */
    fun takeBack(p: SavedPermission) {
        val network = Networks.byId(p.networkId) ?: return
        val (asset, spender) = (network.checkContract(p.asset).orNull ?: return) to (network.checkContract(p.spender).orNull ?: return)
        if (waiting.any { it.from == null }) return
        val ask = if (p.kind == PermitKind.TOKEN) Ask.Approve(network, asset, spender, BigInteger.ZERO) else Ask.Contract(network, takingBack(p.kind, asset, spender, BigInteger(p.id ?: "0")))
        scope.launch { try { show(Request(null, model.data.current, ask)) } catch (_: AppException) { /* the user changed their mind */ } }
    }

    // --- with the wallet ---

    internal fun opened() {
        val now = model.now()
        if (model.data.apps.any { it.expires <= now }) scope.launch { model.update { d -> d.copy(apps = d.apps.filter { it.expires > now }) } }
        for (app in model.data.apps) if (app.expires > now) app.link?.let { saved -> follow(app.id, WalletSession(scope, connect, saved, { keep(app.id, it) }) { ask(app.id, it) }) }
    }
    /** Lets go of every connection without ending it. What is on the screen counts as declined, so that the app does not wait in vain. */
    internal fun closed() {
        val open = sessions.values.toList()
        sessions.clear()
        for (r in waiting) if (!r.deciding) r.refuse()
        decline()
        for (session in open) scope.launch { withTimeoutOrNull(3_000) { session.idle() }; session.close() }
    }
    /** Tells every app that the wallet is gone. */
    internal fun erased() {
        val open = sessions.values.toList()
        sessions.clear()
        scope.launch { withTimeoutOrNull(3_000) { open.map { async { it.disconnect() } }.awaitAll() }; open.forEach { it.close() } }
    }
    /** Android can cut connections while the app is not on the screen. */
    fun wake() { for (session in sessions.values) session.wake() }

    companion object {
        const val MOST_WAITING = 5
        const val MOST_APPS = 20
        /** Seven days, as long as a connection of Jabat. */
        const val LIFETIME = 7 * 24 * 60 * 60_000L
    }
}
