package org.kuncira.wallet

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import org.kuncira.core.Network
import org.kuncira.core.dapp.AppException
import org.kuncira.core.dapp.Dapps
import org.kuncira.core.dapp.READS
import org.kuncira.core.dapp.SIGNS
import org.kuncira.core.dapp.hostOf
import org.kuncira.core.dapp.networkOf
import org.kuncira.core.dapp.originOf
import org.kuncira.core.dapp.readNumber
import org.kuncira.core.dapp.readRequest
import org.kuncira.core.evm.RpcException
import org.kuncira.core.hasApps
import org.kuncira.core.parseForeign

/** A page that wants to see an account. [origin] comes from the browser, never from the page. */
class Visit(val origin: String, val network: Network) {
    val host: String get() = checkNotNull(hostOf(origin))
    internal val result = CompletableDeferred<SavedApp>()
}

/**
 * The open page, and everything it can ask of the wallet. The WebView reports here what it does, see [WebPages].
 * A page is untrusted: it can only send messages, and each comes with the origin that the browser knows, not the one that the page says.
 */
class Browser internal constructor(private val model: WalletModel, scope: CoroutineScope) {
    /** The address that was asked for. Null shows the start page. */
    var wanted by mutableStateOf<String?>(null); private set
    /** Counts the times that somebody asked for an address, so that the same one can be asked for twice. */
    var round by mutableIntStateOf(0); private set
    /** The address of the page on the screen, once the browser has it. */
    var url by mutableStateOf<String?>(null); private set
    /** In hundredths, while it loads. */
    var progress by mutableIntStateOf(100)
    /** The page did not load. */
    var failed by mutableStateOf(false)
    /** The page wanted to open another app, or something that is not encrypted. */
    var blocked by mutableStateOf(false)
    /** Too many refusals in a row, so the page is not heard until it loads again. */
    var muted by mutableStateOf(false); private set
    var visit by mutableStateOf<Visit?>(null); private set
    /** True while the page is on the screen. Others cannot ask for anything. */
    var front = false
    /** The page was on the screen when the wallet locked, so it comes back when it opens. */
    var reopen = false; private set
    /** A link for connecting an app, which somebody pressed on the page. */
    var link by mutableStateOf<String?>(null)
    private var refusals = 0
    private var running = 0
    /** The network of a page that is not connected. */
    private var chosen by mutableStateOf<Network?>(null)
    /** Requests end with the page that made them. */
    private val page = scope + SupervisorJob(scope.coroutineContext.job)
    private var reply: ((String) -> Unit)? = null

    val origin: String? get() = url?.let(::originOf)
    val host: String? get() = origin?.let(::hostOf)
    /** The connection of the open page. */
    val site: SavedApp? get() = model.apps.site(origin)
    val networks: List<Network> get() = model.networks.filter { it.hasApps }
    /** The network that the page uses. */
    val network: Network? get() = networks.let { all -> all.find { it.id == site?.network } ?: chosen?.takeIf { it in all } ?: all.firstOrNull() }

    fun go(address: String) { if (originOf(wanted.orEmpty()) != originOf(address)) url = null; wanted = address; failed = false; blocked = false; round++ }
    fun close() { stop(); reopen = false; wanted = null; url = null; chosen = null; progress = 100; failed = false; blocked = false; muted = false }
    /** Drops every open request. */
    fun stop() { page.coroutineContext.job.cancelChildren(); visit = null; reply = null; front = false }

    internal fun locked() { reopen = front && wanted != null; stop() }

    // --- what the WebView reports ---

    /** Another page begins. */
    fun started() { renew(); failed = false; blocked = false }
    private fun renew() { val seen = front; stop(); front = seen; muted = false; refusals = 0 }
    /** The browser has replaced the page, or the page has changed its own address. */
    fun arrived(address: String) {
        if (address == url) return
        if (originOf(address) != origin) { if (url != null) renew(); chosen = null }
        url = address
        if (originOf(address) != null) wanted = address
    }

    /** The process that drew the page is gone, for example because the phone needed its memory. */
    fun crashed() { stop(); url = null; failed = true; lost++ }
    /** Counts the pages that were lost, so that the next one gets a new WebView. */
    var lost by mutableIntStateOf(0); private set

    /** A message from the page. [origin] is what the browser says about the sender. */
    fun receive(origin: String, text: String, answer: (String) -> Unit) {
        // Only the page on the screen counts. What sits inside it, or came before it, does not.
        if (origin != this.origin || text.length > MOST_TEXT) return
        val message = try { parseForeign(text) as? JsonObject } catch (_: IllegalArgumentException) { null } ?: return
        val id = (message["id"] as? JsonPrimitive)?.takeIf { !it.isString } ?: return
        reply = answer
        page.launch {
            val said = try {
                val method = (message["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw AppException(AppException.INVALID, "The method is missing")
                if (running >= MOST_RUNNING) throw AppException(AppException.BUSY, "Too many requests at once")
                running++
                val result = try { handle(origin, method, message["params"]) } finally { running-- }
                buildJsonObject { put("id", id); put("result", result) }
            } catch (e: AppException) { error(id, e.code, e.message.orEmpty(), e.data?.let { JsonPrimitive(it) }) } catch (e: RpcException) { error(id, e.code, e.message.orEmpty(), e.data?.let { JsonPrimitive(it) }) } catch (e: CancellationException) {
                answer(error(id, AppException.DISCONNECTED, "The wallet was closed, or the page has changed").toString())
                throw e
            } catch (_: IOException) { error(id, AppException.INTERNAL, "The servers of the network cannot be reached") } catch (_: Exception) {
                // What went wrong inside the wallet is not for the page.
                error(id, AppException.INTERNAL, "Internal wallet error")
            }
            answer(said.toString())
        }
    }
    private fun error(id: JsonPrimitive, code: Int, text: String, data: JsonElement? = null) = buildJsonObject { put("id", id); putJsonObject("error") { put("code", code); put("message", text.take(500)); data?.let { put("data", it) } } }
    private fun tell(event: String, data: JsonElement) { reply?.invoke(buildJsonObject { put("event", event); put("data", data) }.toString()) }

    // --- what a page can ask ---

    private suspend fun handle(origin: String, method: String, params: JsonElement?): JsonElement {
        if (model.stage != Stage.OPEN) throw AppException(AppException.DISCONNECTED, "The wallet is locked")
        val site = model.apps.site(origin)
        val network = network ?: throw AppException(AppException.UNSUPPORTED, "No network for apps is switched on")
        return when (method) {
            // Before it is connected, a page does not even learn that there is an account.
            "eth_accounts" -> accountsOf(site)
            "eth_coinbase" -> (accountsOf(site) as JsonArray).firstOrNull() ?: JsonNull
            "eth_requestAccounts" -> accountsOf(site ?: connect(origin, network))
            "wallet_requestPermissions" -> permissionsOf(connect(origin, network))
            "wallet_getPermissions" -> permissionsOf(site)
            "wallet_revokePermissions" -> { site?.let { model.apps.disconnect(it.id) }; JsonNull }
            "eth_chainId" -> JsonPrimitive(hexOf(network))
            "net_version" -> JsonPrimitive("${network.chainId}")
            "web3_clientVersion" -> JsonPrimitive("Kuncira")
            "wallet_getCapabilities" -> JsonObject(emptyMap())
            "wallet_switchEthereumChain", "wallet_addEthereumChain" -> { switch(site, params, method); JsonNull }
            in READS -> { if (site == null) notConnected(); model.ask(network, method, params as? JsonArray ?: JsonArray(emptyList())) }
            in SIGNS -> {
                val owner = site?.let(model.apps::ownerOf) ?: notConnected()
                val ask = readRequest(network, method, params, owner)
                JsonPrimitive(heard { model.apps.ask(site, network, ask) })
            }
            else -> throw AppException(AppException.UNSUPPORTED, "Kuncira does not support ${method.take(60)}")
        }
    }
    private fun notConnected(): Nothing = throw AppException(AppException.UNAUTHORIZED, "Connect the wallet first")
    private fun accountsOf(site: SavedApp?): JsonElement = buildJsonArray { site?.let(model.apps::ownerOf)?.let { add(it.text) } }
    /** The form of EIP-2255. */
    private fun permissionsOf(site: SavedApp?): JsonElement = buildJsonArray {
        val owner = site?.let(model.apps::ownerOf) ?: return@buildJsonArray
        addJsonObject { put("invoker", site.url); put("parentCapability", "eth_accounts"); putJsonArray("caveats") { addJsonObject { put("type", "restrictReturnedAccounts"); putJsonArray("value") { add(owner.text) } } } }
    }
    private fun hexOf(network: Network) = "0x" + network.chainId.toString(16)

    /** Shows the page's wish to the user, unless it is one that does not take no for an answer. */
    private suspend fun <T> heard(ask: suspend () -> T): T {
        if (!front) throw AppException(AppException.BUSY, "The page is not on the screen")
        if (muted) throw AppException(AppException.BUSY, "The user declined several times. Load the page again.")
        return try { ask().also { refusals = 0 } } catch (e: AppException) { if (e.code == AppException.DECLINED && ++refusals >= MOST_REFUSALS) muted = true; throw e }
    }
    private suspend fun connect(origin: String, network: Network): SavedApp = heard {
        if (visit != null) throw AppException(AppException.BUSY, "Kuncira is still waiting for the user")
        val asked = Visit(origin, network)
        visit = asked
        try { asked.result.await() } finally { if (visit === asked) visit = null }
    }
    suspend fun allow(asked: Visit) {
        try {
            val app = model.apps.add(asked.origin, Dapps.at(asked.host)?.name ?: asked.host, asked.network)
            tell("accountsChanged", accountsOf(app))
            asked.result.complete(app)
        } catch (e: AppException) { asked.result.completeExceptionally(e) }
    }
    fun refuse(asked: Visit) { asked.result.completeExceptionally(AppException.declined()) }

    /** Which network a page uses says nothing about the wallet and moves nothing, and every request names it. So this needs no yes. */
    private suspend fun switch(site: SavedApp?, params: JsonElement?, method: String) {
        val id = ((params as? JsonArray)?.firstOrNull() as? JsonObject)?.get("chainId").let { it as? JsonPrimitive }?.content?.let(::readNumber) ?: throw AppException(AppException.INVALID, "The network is missing")
        val next = id.takeIf { it < BigInteger.valueOf(Long.MAX_VALUE) }?.let { networkOf(it.toLong()) }?.takeIf { it in networks }
            ?: throw if (method == "wallet_addEthereumChain") AppException(AppException.UNSUPPORTED, "Kuncira only uses networks that it knows") else AppException(AppException.UNKNOWN_NETWORK, "Kuncira does not have this network, or it is switched off")
        use(next, site)
    }
    suspend fun use(next: Network, site: SavedApp? = this.site) {
        if (next == network) return
        if (site == null) chosen = next else model.update { d -> d.copy(apps = d.apps.map { if (it.id == site.id) it.copy(network = next.id) else it }) }
        tell("chainChanged", JsonPrimitive(hexOf(next)))
    }
    /** The connection of a page can end in the settings too. */
    internal fun left(app: SavedApp) { if (app.inBrowser && app.url == origin) tell("accountsChanged", JsonArray(emptyList())) }

    private companion object {
        /** The screen has to show whatever is signed. */
        const val MOST_TEXT = 300_000
        const val MOST_RUNNING = 40
        const val MOST_REFUSALS = 3
    }
}
