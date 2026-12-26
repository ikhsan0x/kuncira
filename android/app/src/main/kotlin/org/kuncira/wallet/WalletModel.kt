package org.kuncira.wallet

import android.os.SystemClock
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.kuncira.core.AccountAddresses
import org.kuncira.core.Act
import org.kuncira.core.Address
import org.kuncira.core.Backup
import org.kuncira.core.Call
import org.kuncira.core.CallException
import org.kuncira.core.Chain
import org.kuncira.core.ContractChain
import org.kuncira.core.Details
import org.kuncira.core.Direction
import org.kuncira.core.Family
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Keys
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.Outcome
import org.kuncira.core.Owner
import org.kuncira.core.Passkey
import org.kuncira.core.PasskeyException
import org.kuncira.core.Permission
import org.kuncira.core.Phrase
import org.kuncira.core.Prepared
import org.kuncira.core.PreparedCall
import org.kuncira.core.RefusedException
import org.kuncira.core.SendOptions
import org.kuncira.core.Signed
import org.kuncira.core.Speed
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.TransferException
import org.kuncira.core.balances
import org.kuncira.core.check
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.Etherscan
import org.kuncira.core.evm.TypedData
import org.kuncira.core.forgetAccounts
import org.kuncira.core.jabat.ConnectRelay
import org.kuncira.core.jabat.SocketRelay
import org.kuncira.core.kind
import org.kuncira.core.mergeHistory
import org.kuncira.core.open
import org.kuncira.wallet.vault.Gate
import org.kuncira.wallet.vault.KeyDestroyedException
import org.kuncira.wallet.vault.SeedVault
import org.kuncira.wallet.vault.StateStore

enum class Stage { STARTING, EMPTY, LOCKED, BROKEN, OPEN }

@Serializable
data class CustomToken(val networkId: String, val token: Token)

@Serializable
data class WalletData(
    val accounts: List<String>, val current: Int = 0, val tokens: List<CustomToken> = emptyList(), val sent: Map<String, List<HistoryItem>> = emptyMap(),
    val rpc: Map<String, String> = emptyMap(), val etherscanKey: String = "", val testnets: Boolean = false, val hidden: Set<String> = emptySet(),
    /** Transfers seen on networks whose servers forget them, by address. */
    val seen: Map<String, List<HistoryItem>> = emptyMap(),
    /** The number of the first unused address, for accounts whose address changes. */
    val next: Map<String, Int> = emptyMap(),
    /** False until the user has shown that the 12 words are on paper. Only a wallet from a passkey can exist without that. */
    val paper: Boolean = true,
    /** Where the passkey was the last time that it was read. Null for a wallet that was not made from one. */
    val cloud: Backup? = null,
    val apps: List<SavedApp> = emptyList(),
    val permissions: List<SavedPermission> = emptyList(),
)

data class Reading(val items: List<Holding>, val time: Long, val failed: Boolean)
data class Fetched(val items: List<HistoryItem> = emptyList(), val hidden: Int = 0, val problems: Map<HistoryProblem, List<String>> = emptyMap())

/** What the history says about a call that the user approved. */
class Story(val act: Act, val other: String, val asset: String, val symbol: String, val decimals: Int, val amount: BigInteger)

/** The state of the wallet. The seed phrase never stays here: every use opens the vault again. */
class WalletModel(
    private val vault: SeedVault, private val store: StateStore, private val names: (Int) -> String,
    private val connect: (Network, String?) -> Chain = { network, url -> network.open(url) }, private val etherscan: Etherscan = Etherscan(),
    private val clock: () -> Long = SystemClock::elapsedRealtime, private val time: () -> Long = System::currentTimeMillis, opening: Boolean = false,
    relay: ConnectRelay = SocketRelay::connect,
    /** Clears what websites have stored on this phone. */
    private val forgetWebsites: () -> Unit = {},
) : ViewModel() {
    /** The opening animation plays when the app starts, not when somebody comes back to it. */
    var opening by mutableStateOf(opening); private set
    var stage by mutableStateOf(Stage.STARTING); private set
    var data by mutableStateOf(fresh()); private set
    /** What every account the wallet can have is on each family of networks, also of those not added yet. Transfers are kept under these. */
    private var known by mutableStateOf(emptyList<AccountAddresses>())
    var readings by mutableStateOf(emptyMap<String, Reading>()); private set
    /** What each network last said about its history. A slow one must not hold up the others. */
    private var pages by mutableStateOf(emptyMap<String, HistoryPage>())
    var loading by mutableStateOf(false); private set
    var loadingHistory by mutableStateOf(false); private set
    var online by mutableStateOf(true); private set

    val addresses: List<Address> get() = known.take(data.accounts.size).map { it.getValue(Family.EVM) }
    /** The EVM address stands for the whole account: its drawing comes from it. For receiving use [addressOn]. */
    val address: Address get() = addresses[data.current]
    /** What the open account is on this network, for reading and sending. */
    private fun ownerOn(network: Network): Owner = known[data.current].getValue(network.family)
    /** The address to receive on. */
    fun addressOn(network: Network): Address = ownerOn(network).let { network.family.kind.receive(it, data.next[it.text] ?: 0) }
    /** Whether an account has this address. Where addresses change, it looks a little further than the last used one. */
    private fun Owner.has(address: Address) = family.kind.owns(this, address, (data.next[text] ?: 0) + 20)
    private val sent: List<HistoryItem> get() = known.getOrNull(data.current)?.values.orEmpty().flatMap { data.sent[it.text].orEmpty() }
    val accountName: String get() = data.accounts[data.current]
    val available: List<Network> by derivedStateOf { Networks.all.filter { !it.testnet || data.testnets } }
    val networks: List<Network> by derivedStateOf { available.filter { it.id !in data.hidden } }
    /** Networks where a token can be added. */
    val tokenNetworks: List<Network> by derivedStateOf { networks.filter { it.tokens.isNotEmpty() } }
    val holdings: List<Holding> by derivedStateOf { networks.flatMap { readings[it.id]?.items.orEmpty() } }
    val visible: List<Holding> by derivedStateOf { holdings.filter { it.balance.signum() > 0 || it.token?.custom == true }.sortedByDescending { it.cents() ?: BigInteger.valueOf(-1) } }
    val totalCents: BigInteger by derivedStateOf { holdings.fold(BigInteger.ZERO) { sum, h -> sum + (h.cents() ?: BigInteger.ZERO) } }
    /** Coins that the total leaves out because no price is known. */
    val unpriced: Boolean by derivedStateOf { holdings.any { it.balance.signum() > 0 && it.price == null && !it.network.testnet } }
    val failing: List<Network> by derivedStateOf { networks.filter { readings[it.id]?.failed == true } }
    /** True only when every network answered, so an empty wallet is never shown by mistake. */
    val complete: Boolean by derivedStateOf { networks.all { readings[it.id]?.failed == false } }
    val oldest: Long? by derivedStateOf { readings.values.minOfOrNull { it.time } }
    /** The addresses people can send to, each with the networks it serves. */
    val receivers: Map<Address, List<Network>> get() = networks.groupBy(::addressOn)
    val fetched: Fetched by derivedStateOf {
        val all = networks.mapNotNull { n -> pages[n.id]?.let { n.name to it } }
        Fetched(all.flatMap { it.second.items }, all.sumOf { it.second.hidden }, all.filter { it.second.problem != null }.groupBy({ it.second.problem!! }, { it.first }))
    }
    val history: List<HistoryItem> by derivedStateOf {
        mergeHistory(sent, mergeHistory(fetched.items, known.getOrNull(data.current)?.values.orEmpty().flatMap { data.seen[it.text].orEmpty() })).filter { i -> networks.any { it.id == i.networkId } }
    }

    private val chains = mutableMapOf<String, Chain>()
    private val saving = Mutex()
    private var reading: Job? = null
    private var polling: Job? = null
    private var asking: Job? = null
    private var lastActive = clock()
    private var sending = false

    val apps = Apps(this, viewModelScope, relay)
    val browser = Browser(this, viewModelScope)

    private fun fresh() = WalletData(listOf(names(0)))

    fun opened() { opening = false }
    fun now(): Long = time()
    fun start() { if (stage == Stage.STARTING) stage = if (vault.exists()) Stage.LOCKED else Stage.EMPTY }

    // --- opening and closing ---

    /** [cloud] says where the passkey is that the phrase comes from, if it comes from one. */
    suspend fun create(phrase: List<String>, gate: Gate, cloud: Backup? = null): Boolean {
        check(Phrase.check(phrase.joinToString(" ")).problem == null) { "Invalid phrase" }
        if (!vault.save(phrase, gate)) return false
        saving.withLock { store.erase() }
        opened(withContext(Dispatchers.Default) { Keys.addresses(phrase) }, fresh().copy(paper = cloud == null, cloud = cloud))
        save(data)
        return true
    }

    /** Opening also proves that the seed phrase is still readable, not only that somebody touched the sensor. */
    suspend fun unlock(gate: Gate): Boolean = guarded {
        val accounts = vault.open(gate) { Keys.addresses(it) } ?: return@guarded false
        opened(accounts, stored() ?: fresh())
        true
    }

    /** Damaged settings must not lock anybody out. The coins depend only on the seed phrase. */
    private suspend fun stored(): WalletData? = try {
        store.read()?.let { JSON.decodeFromString<WalletData>(it.decodeToString()) }?.takeIf { it.current in it.accounts.indices }
    } catch (_: GeneralSecurityException) { null } catch (_: IllegalArgumentException) { null }

    suspend fun reveal(gate: Gate): List<String>? = guarded { vault.open(gate) { it } }?.also { touch() }

    private suspend fun <T> guarded(work: suspend () -> T): T = try { work() } catch (e: KeyDestroyedException) {
        // Which backup can help now. Only this much is known without the phrase.
        val cloud = try { stored()?.cloud } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        lock()
        data = data.copy(cloud = cloud)
        stage = Stage.BROKEN
        throw e
    }

    fun wroteDown() = change { it.copy(paper = true) }

    /** Remembers where the passkey is now. It must be the one of this wallet. */
    suspend fun checked(passkey: Passkey) {
        val phrase = passkey.phrase()
        passkey.erase()
        val account = withContext(Dispatchers.Default) { Keys.addresses(phrase, 1) }.single()
        if (stage != Stage.OPEN) return
        if (account != known.first()) throw PasskeyException(PasskeyException.Problem.CHANGED)
        change { it.copy(cloud = passkey.backup) }
    }

    private fun opened(accounts: List<AccountAddresses>, state: WalletData) {
        known = accounts
        data = state
        lastActive = clock()
        stage = Stage.OPEN
        refresh()
        refreshHistory()
        poll()
        apps.opened()
    }

    /** True after the user locked the wallet, so that the app does not ask to open it again at once. */
    var lockedByHand = false; private set

    fun lock(byHand: Boolean = false) {
        lockedByHand = byHand
        browser.locked()
        apps.closed()
        listOf(reading, polling, asking).forEach { it?.cancel() }
        chains.clear()
        forgetAccounts()
        known = emptyList()
        data = fresh()
        readings = emptyMap()
        pages = emptyMap()
        loading = false
        loadingHistory = false
        if (stage == Stage.OPEN) stage = Stage.LOCKED
    }

    fun erase() {
        apps.erased()
        lock()
        browser.close()
        forgetWebsites()
        viewModelScope.launch {
            saving.withLock { withContext(NonCancellable) { vault.erase(); store.erase() } }
            stage = Stage.EMPTY
        }
    }
    /** Websites forget the user, and lose sight of the account. */
    fun clearBrowsing() {
        for (app in data.apps) if (app.inBrowser) apps.disconnect(app.id)
        browser.close()
        forgetWebsites()
    }
    fun touch() { lastActive = clock() }
    fun lockIfIdle() { if (stage == Stage.OPEN && !sending && clock() - lastActive >= IDLE) lock() }
    fun connectionChanged(value: Boolean) { val back = value && !online; online = value; if (back) { refresh(); apps.wake() } }

    /** Takes the data as an argument: locking empties [data], and a late save must never write that. */
    private suspend fun save(state: WalletData) = withContext(NonCancellable) { saving.withLock { store.write(JSON.encodeToString(state).encodeToByteArray()) } }
    private fun change(edit: (WalletData) -> WalletData) { if (stage != Stage.OPEN) return; val next = edit(data); data = next; viewModelScope.launch { save(next) } }

    /** Returns once it is stored. */
    internal suspend fun update(edit: (WalletData) -> WalletData) { if (stage != Stage.OPEN) return; val next = edit(data); data = next; save(next) }

    // --- reading ---

    private fun chain(network: Network): Chain = data.rpc[network.id].let { url -> chains.getOrPut("${network.id} $url") { connect(network, url) } }
    fun customTokens(network: Network) = data.tokens.filter { it.networkId == network.id }.map { it.token }

    fun refresh() {
        if (stage != Stage.OPEN) return
        reading?.cancel()
        reading = viewModelScope.launch {
            loading = true
            coroutineScope { networks.map { async { read(it) } }.awaitAll() }
            loading = false
        }
    }
    private suspend fun read(network: Network) {
        val owner = ownerOn(network)
        val chain = chain(network)
        val next = try { Reading(chain.balances(network, owner, customTokens(network), ::chain), System.currentTimeMillis(), false) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            readings[network.id].let { Reading(it?.items.orEmpty(), it?.time ?: System.currentTimeMillis(), true) }
        }
        if (stage != Stage.OPEN || owner != ownerOn(network)) return
        readings = readings + (network.id to next)
        // Remembered, so that a used address is not shown again, also without a connection.
        chain.next(owner)?.let { n -> if (n > (data.next[owner.text] ?: 0)) change { it.copy(next = it.next + (owner.text to n)) } }
    }

    fun refreshHistory() {
        asking?.cancel()
        if (stage != Stage.OPEN) { pages = emptyMap(); loadingHistory = false; return }
        val key = data.etherscanKey
        if (key.isEmpty()) pages = pages.filterKeys { Networks.byId(it)?.family != Family.EVM }
        asking = viewModelScope.launch {
            loadingHistory = true
            fun add(network: Network, page: HistoryPage) { pages = pages + (network.id to page) }
            val (evm, others) = networks.partition { it.family == Family.EVM }
            coroutineScope {
                for (network in others) launch {
                    val owner = ownerOn(network)
                    val stored = data.seen[owner.text].orEmpty().map { it.hash }.toSet()
                    val page = try { chain(network).history(owner, customTokens(network)) { it in stored } } catch (e: CancellationException) { throw e } catch (_: Exception) { HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }
                    if (page != null) add(network, page)
                    // Only what is final, because the rest can still change or disappear.
                    if (network.shortHistory || network.keepsHistory) remember(owner.text, page?.items.orEmpty().filter { it.status != Status.PENDING })
                }
                // One network after another: the free plan allows only a few calls per second.
                if (key.isNotEmpty()) for (network in evm) {
                    val page = etherscan.page(network, address, key, customTokens(network))
                    add(network, page)
                    if (page.problem == HistoryProblem.KEY || page.problem == HistoryProblem.LIMIT) break
                    delay(400)
                }
            }
            loadingHistory = false
        }
    }

    private fun remember(address: String, items: List<HistoryItem>) {
        val old = data.seen[address].orEmpty()
        val all = mergeHistory(items, old).take(500)
        if (all != old) change { it.copy(seen = it.seen + (address to all)) }
    }

    // --- accounts, tokens and settings ---

    fun use(index: Int) {
        if (index == data.current || index !in addresses.indices) return
        change { it.copy(current = index) }
        readings = emptyMap()
        pages = emptyMap()
        refresh()
        refreshHistory()
        poll()
    }
    fun addAccount() {
        val index = data.accounts.size
        if (index >= known.size) return
        change { it.copy(accounts = it.accounts + names(index)) }
        use(index)
    }
    fun rename(index: Int, name: String) = name.trim().take(30).let { text -> if (text.isNotEmpty()) change { it.copy(accounts = it.accounts.toMutableList().apply { set(index, text) }) } }
    fun addToken(network: Network, token: Token) { change { it.copy(tokens = it.tokens + CustomToken(network.id, token)) }; refresh() }
    fun removeToken(network: Network, token: Token) { change { d -> d.copy(tokens = d.tokens.filterNot { it.networkId == network.id && it.token.address == token.address }) }; refresh() }
    suspend fun find(network: Network, contract: Address): FoundToken? = chain(network).lookup(contract)
    /** Fails unless the server answers for the right network. */
    suspend fun setRpc(network: Network, url: String?) {
        if (url != null) connect(network, url).check()
        change { it.copy(rpc = if (url == null) it.rpc - network.id else it.rpc + (network.id to url)) }
        refresh()
    }
    fun setEtherscanKey(key: String) { change { it.copy(etherscanKey = key.trim()) }; refreshHistory() }
    fun setTestnets(on: Boolean) { change { it.copy(testnets = on) }; refresh(); refreshHistory() }
    /** A hidden network is not shown, and its servers are not asked. */
    fun showNetwork(network: Network, on: Boolean) { change { it.copy(hidden = if (on) it.hidden - network.id else it.hidden + network.id) }; if (on) { refresh(); refreshHistory() } }

    fun holding(id: String): Holding? = holdings.find { it.id == id }
    fun nameOf(address: Address): String? = data.accounts.filterIndexed { i, _ -> known.getOrNull(i)?.get(address.family)?.has(address) == true }.firstOrNull()
    fun hasSentTo(address: Address) = history.any { i -> i.direction == Direction.OUT && i.act == null && i.status != Status.FAILED && (i.other == address.text || Networks.byId(i.networkId)?.takeIf { it.family == address.family }?.check(i.other)?.orNull?.let { address.family.kind.same(it, address) } == true) }

    // --- what apps need ---

    /** True when this account has used the contract, or given it permission, before. */
    fun hasUsed(network: Network, address: Address) = sent.any { it.act != null && it.networkId == network.id && it.status == Status.SUCCESS && it.other == address.text }
    /** Reads the balances of the open account on one network now, also of a token that is not in the wallet. */
    suspend fun balances(network: Network, extra: Token? = null): List<Holding> = chain(network).balances(network, ownerOn(network), customTokens(network) + listOfNotNull(extra), ::chain)
    private fun contracts(network: Network): ContractChain = checkNotNull(chain(network).contracts)
    /** Tries a call out, without sending it. */
    suspend fun prepareCall(network: Network, call: Call, native: Holding): PreparedCall = contracts(network).prepare(ownerOn(network), call, native, customTokens(network))
    suspend fun isContract(network: Network, address: Address): Boolean = contracts(network).isContract(address)
    /** What permissions of the open account allow now. */
    suspend fun allowed(network: Network, list: List<Permission>): List<BigInteger> = contracts(network).permissions(ownerOn(network), list)
    suspend fun ask(network: Network, method: String, params: JsonArray): JsonElement = contracts(network).ask(method, params)

    /** Signs a text for an app. Null means the user said no. */
    suspend fun signMessage(account: Int, message: Bytes, gate: Gate): String? = sign(account, gate) { phrase, from -> Keys.signMessage(phrase, account, from, message.array) }
    /** Signs structured data for an app. The [permissions] that it gives are remembered. */
    suspend fun signTypedData(account: Int, data: TypedData, permissions: List<SavedPermission>, gate: Gate): String? {
        val signature = sign(account, gate) { phrase, from -> Keys.signTypedData(phrase, account, from, data.text) } ?: return null
        withContext(NonCancellable) { update { it.copy(permissions = join(it.permissions, permissions)) } }
        return signature
    }
    private suspend fun sign(account: Int, gate: Gate, work: (List<String>, Address) -> String): String? = guarded {
        val from = addresses[account]
        vault.open(gate) { work(it, from) }?.takeIf { stage == Stage.OPEN && addresses.getOrNull(account) == from }?.also { touch() }
    }

    /** Sends a call that the user has checked. */
    suspend fun sendCall(network: Network, prepared: PreparedCall, story: Story, permissions: List<SavedPermission>, gate: Gate): String? = guarded {
        val (from, index) = ownerOn(network) to data.current
        if (time() > prepared.stale) throw CallException(CallException.Problem.EXPIRED)
        val signed = vault.open(gate) { Keys.signCall(it, index, from, prepared.unsigned) } ?: return@guarded null
        if (stage != Stage.OPEN || data.current != index) return@guarded null
        val now = System.currentTimeMillis()
        val item = HistoryItem(signed.hash, network.id, Direction.OUT, story.other, story.asset, story.symbol, story.decimals, story.amount.toString(), now, Status.PENDING, accepted = false, expected = network.usual?.let { now + it * 1000 }, act = story.act)
        data = data.copy(permissions = join(data.permissions, permissions))
        sending = true
        try { withContext(NonCancellable) { broadcast(network, from, signed, item) } } finally { sending = false; touch() }
    }
    private fun join(old: List<SavedPermission>, new: List<SavedPermission>): List<SavedPermission> {
        val all = old.associateByTo(linkedMapOf()) { it.key }
        // An older signature may stay valid for longer than the new permission.
        for (p in new) { val before = all.remove(p.key); all[p.key] = p.copy(usable = listOfNotNull(before?.usable, p.usable).maxOrNull()) }
        return all.values.toList().takeLast(300)
    }
    suspend fun forgetPermissions(list: List<SavedPermission>) { if (list.isNotEmpty()) update { d -> d.copy(permissions = d.permissions - list.toSet()) } }

    // --- sending ---

    suspend fun prepare(holding: Holding, to: Address, amount: BigInteger?, speed: Speed = Speed.NORMAL, memo: String = "", native: Holding = checkNotNull(holding("${holding.network.id}/${Holding.NATIVE}"))): Prepared {
        val waiting = sent.filter { it.networkId == holding.network.id && it.status == Status.PENDING }.map { it.hash }
        return chain(holding.network).prepare(ownerOn(holding.network), to, holding, native, amount, SendOptions(speed, waiting, memo))
    }

    /** What the network says about a transfer now, or null when none of its servers knows it. */
    suspend fun details(item: HistoryItem): Details? {
        val network = Networks.byId(item.networkId) ?: return null
        val owner = ownerOn(network)
        return chain(network).details(item.hash, item.time, owner)?.also { if (!item.accepted) correct(owner, item) { it.copy(accepted = true) } }
    }
    /** Changes the record of a transfer that this device sent. */
    private fun correct(owner: Owner, item: HistoryItem, edit: (HistoryItem) -> HistoryItem) =
        change { d -> d.copy(sent = d.sent + (owner.text to d.sent[owner.text].orEmpty().map { if (it.hash == item.hash && it.networkId == item.networkId) edit(it) else it })) }

    /** Signs, records and broadcasts. The record is saved first, so a lost connection never hides a transfer. Null means the user said no. */
    suspend fun send(holding: Holding, prepared: Prepared, gate: Gate, speed: Speed = Speed.NORMAL): String? = guarded {
        val (from, index) = ownerOn(holding.network) to data.current
        if (prepared.stale?.let { time() > it - 30_000 } == true) throw TransferException(TransferException.Problem.EXPIRED)
        val chain = chain(holding.network)
        // On some networks a transaction is valid for less than a minute, and Android's prompt can take longer. So it always refers to a recent block.
        val latest = AtomicReference(if (chain.renews) chain.renew(prepared) else prepared)
        val renewing = if (!chain.renews) null else viewModelScope.launch {
            while (true) { delay(8_000); try { latest.set(chain.renew(prepared)) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* the last one is used */ } }
        }
        val (signed, ready) = try { vault.open(gate) { phrase -> latest.get().let { Keys.sign(phrase, index, from, it.unsigned) to it } } } finally { renewing?.cancel() } ?: return@guarded null
        if (stage != Stage.OPEN || data.current != index) return@guarded null
        // From here on nothing may stop halfway, such as leaving the screen or the automatic lock.
        sending = true
        try { withContext(NonCancellable) { broadcast(holding.network, from, signed, recordOf(holding, ready, from, signed, speed)) } } finally { sending = false; touch() /* leaves a minute to read the result */ }
    }

    private fun recordOf(holding: Holding, prepared: Prepared, from: Owner, signed: Signed, speed: Speed): HistoryItem {
        val transfer = prepared.transfer
        val now = System.currentTimeMillis()
        val usual = holding.network.run { family.kind.speeds[speed]?.times(60L) ?: usual }
        return HistoryItem(signed.hash, holding.network.id, if (from.has(transfer.to)) Direction.SELF else Direction.OUT, transfer.to.text, holding.asset, holding.symbol, holding.decimals, transfer.amount.toString(), now, Status.PENDING, expires = prepared.expires, memo = transfer.memo, accepted = false, expected = usual?.let { now + it * 1000 })
    }
    private suspend fun broadcast(network: Network, from: Owner, signed: Signed, item: HistoryItem): String {
        data = data.copy(sent = data.sent + (from.text to (listOf(item) + data.sent[from.text].orEmpty()).take(500)))
        save(data)
        try { chain(network).broadcast(signed); correct(from, item) { it.copy(accepted = true) } } catch (e: RefusedException) {
            change { it.copy(sent = it.sent + (from.text to it.sent[from.text].orEmpty().filter { i -> i.hash != item.hash })) }
            throw e
        } catch (_: IOException) { /* it may have arrived, so keep watching */ }
        poll()
        return item.hash
    }

    private fun poll() {
        polling?.cancel()
        if (stage != Stage.OPEN) return
        polling = viewModelScope.launch {
            val asked = mutableMapOf<String, Long>()
            while (true) {
                val pending = sent.filter { it.status == Status.PENDING }
                if (pending.isEmpty()) break
                // Most transfers settle within seconds. Ask less often about one that is stuck.
                delay(if (pending.any { System.currentTimeMillis() - it.time < 120_000 }) 3_000 else 30_000)
                for (item in pending) try {
                    val network = Networks.byId(item.networkId) ?: continue
                    // Where blocks take minutes, asking every few seconds only wears out free servers.
                    if (clock() - (asked[item.hash] ?: (Long.MIN_VALUE / 2)) < network.pace * 1000) continue
                    asked[item.hash] = clock()
                    val outcome = chain(network).outcome(item.hash, item.time, item.expires, ownerOn(network)) as? Outcome.Done ?: continue
                    correct(ownerOn(network), item) { it.copy(status = if (outcome.success) Status.SUCCESS else Status.FAILED, fee = outcome.fee.toString()) }
                    read(network)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* try again on the next round */ }
            }
        }
    }

    companion object {
        const val IDLE = 60_000L
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
