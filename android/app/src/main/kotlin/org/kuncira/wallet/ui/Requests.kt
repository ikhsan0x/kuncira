package org.kuncira.wallet.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kuncira.core.Act
import org.kuncira.core.Address
import org.kuncira.core.Amount
import org.kuncira.core.AssetInfo
import org.kuncira.core.Call
import org.kuncira.core.CallException
import org.kuncira.core.Change
import org.kuncira.core.FoundToken
import org.kuncira.core.Given
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.PermitKind
import org.kuncira.core.Permission
import org.kuncira.core.Prepared
import org.kuncira.core.PreparedCall
import org.kuncira.core.Separators
import org.kuncira.core.TransferException
import org.kuncira.core.checkContract
import org.kuncira.core.dapp.Ask
import org.kuncira.core.dapp.Dapps
import org.kuncira.core.dapp.Risk
import org.kuncira.core.dapp.isUnlimited
import org.kuncira.core.dapp.risksOf
import org.kuncira.core.dapp.showHidden
import org.kuncira.core.evm.Erc20
import org.kuncira.core.shortAddress
import org.kuncira.wallet.Apps
import org.kuncira.wallet.Gates
import org.kuncira.wallet.R
import org.kuncira.wallet.Request
import org.kuncira.wallet.SavedPermission
import org.kuncira.wallet.Story
import org.kuncira.wallet.Visit
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.activity
import org.kuncira.wallet.vault.KeyDestroyedException

/** What a connected app or a page asks for. It covers whatever the user was doing, a page of the browser included. */
@Composable
fun Requests(model: WalletModel, gates: Gates, go: (Screen) -> Unit) {
    val visit = model.browser.visit
    val request = model.apps.waiting.firstOrNull()
    if (request != null) key(request) { Asked(model, gates, request, go) } else if (visit != null) key(visit) { Visiting(model, visit) }
}
val WalletModel.covered: Boolean get() = browser.visit != null || apps.waiting.isNotEmpty()

/** A page over everything else. Its buttons work only a moment later, because it can appear under a finger that was about to press something else. */
@Composable
private fun Cover(title: String, from: String?, busy: Boolean, onRefuse: () -> Unit, bottom: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val window = LocalContext.current.activity().window
    val dark = colors === LightPalette
    DisposableEffect(dark) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val before = bars.isAppearanceLightStatusBars
        bars.isAppearanceLightStatusBars = dark
        onDispose { bars.isAppearanceLightStatusBars = before }
    }
    val (focus, keyboard) = LocalFocusManager.current to LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.clearFocus(true); keyboard?.hide() }
    BackHandler { if (!busy) onRefuse() }
    // Takes every touch, so that nothing below can be pressed through it.
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).pointerInput(Unit) { }.statusBarsPadding().navigationBarsPadding().imePadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().heightIn(min = maxHeight).padding(20.dp, 24.dp, 20.dp, 16.dp), Arrangement.SpaceBetween) {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Say(title, Modifier.semantics { heading() }, Type.title.copy(fontSize = Type.title.fontSize * .86f, lineHeight = Type.title.lineHeight * .9f))
                    if (from != null) Say(from, style = Type.small, color = colors.textMuted)
                }
                content()
            }
            Column(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(10.dp), content = bottom)
        }
    }
}
@Composable
private fun rememberReady(shown: Boolean): Boolean {
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(shown) { ready = false; if (shown) { delay(600); ready = true } }
    return ready
}

// --- a website that wants to connect ---

@Composable
private fun Visiting(model: WalletModel, visit: Visit) {
    val scope = rememberCoroutineScope()
    val ready = rememberReady(true)
    var busy by remember { mutableStateOf(false) }
    val listed = Dapps.at(visit.host)
    fun refuse() = model.browser.refuse(visit)
    Cover(say(R.string.offer_title, "app" to visit.host), null, busy, ::refuse, {
        if (!model.apps.full) Action(say(R.string.connect_go), { if (ready && !busy) { busy = true; scope.launch { model.browser.allow(visit) } } }, Modifier.fillMaxWidth(), icon = Icon.LINK, enabled = ready && !busy)
        Action(say(R.string.refuse), ::refuse, Modifier.fillMaxWidth(), Look.LINE)
    }) {
        if (listed != null) Note(say(R.string.visit_listed, "app" to listed.name), icon = Icon.CHECK) else Note(say(R.string.visit_unlisted), bad = true)
        if (model.apps.full) Note(say(R.string.connect_many, "n" to Apps.MOST_APPS), bad = true)
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) { Say(model.accountName, Modifier.weight(1f), Type.strong); KeyMark(model.address, 66.dp) }
            FullAddress(model.address)
        }
        Say(say(R.string.offer_sees), style = Type.small, color = colors.textMuted)
        Say(say(R.string.visit_text), style = Type.small, color = colors.textMuted)
        Fact(say(R.string.network), visit.network.name, last = true)
    }
}

// --- a request ---

private class Checked(val prepared: Prepared, val holding: Holding, val native: Holding)
private class Trial(val prepared: PreparedCall, val holdings: List<Holding>, val native: Holding)

/** Reads what a request is about, and lets the servers try it out. */
private class Study(private val model: WalletModel, private val context: Context, private val s: Separators, private val ask: Ask) {
    var error by mutableStateOf<String?>(null)
    var warning by mutableStateOf<Int?>(null)
    var transfer by mutableStateOf<Checked?>(null)
    var trial by mutableStateOf<Trial?>(null)
    var permits by mutableStateOf<List<Given>?>(null)
    /** For a permission: the token, how much of it the app may take, and the field to change that. */
    var token by mutableStateOf<Holding?>(null)
    var limit by mutableStateOf<BigInteger?>(null)
    var typed by mutableStateOf<String?>(null)
    val done: Boolean get() = transfer != null || trial != null || permits != null

    fun clear() { transfer = null; trial = null; permits = null }
    suspend fun run() {
        error = null
        clear()
        try { when (ask) {
            is Ask.Transfer -> check(ask)
            is Ask.Data -> readTokens(ask)
            is Ask.Approve, is Ask.Contract -> tryOut()
            is Ask.Message, is Ask.Unsupported -> { }
        } } catch (e: CancellationException) { throw e } catch (e: CallException) { error = problemOf(e, checkNotNull(ask.on)) } catch (_: Exception) { error = context.say(R.string.prepare_failed, "network" to ask.on?.name.orEmpty()) }
    }
    private fun problemOf(e: CallException, network: Network) = context.say(when (e.problem) {
        CallException.Problem.REJECTED -> R.string.call_rejected
        CallException.Problem.UNTRIED -> R.string.call_untried
        CallException.Problem.DIFFERS -> R.string.call_differs
        CallException.Problem.NO_CONTRACT -> R.string.call_no_contract
        CallException.Problem.STRANGER -> R.string.call_stranger
        CallException.Problem.UNCLEAR -> R.string.call_unclear
        CallException.Problem.BALANCE -> R.string.call_over
        CallException.Problem.GAS -> R.string.gas_none
        CallException.Problem.EXPIRED -> R.string.expired
    }, "network" to network.name, "symbol" to network.native.symbol)

    private fun known(network: Network, asset: String) = (network.tokens + model.customTokens(network)).any { it.address == asset }
    /** Works out the fee, and reads the token from its contract if Kuncira does not know it. */
    private suspend fun check(ask: Ask.Transfer) {
        val found = if (ask.asset == Holding.NATIVE || known(ask.network, ask.asset)) null else ask.network.checkContract(ask.asset).orNull?.let { model.find(ask.network, it) } ?: run { error = context.say(R.string.ask_no_token); return }
        when (found?.warning) {
            null, FoundToken.Warning.KNOWN -> { }
            FoundToken.Warning.IMPOSTOR -> { error = context.say(R.string.ask_impostor); return }
            FoundToken.Warning.UNSUPPORTED -> warning = R.string.token_unsupported
            FoundToken.Warning.NONE -> warning = R.string.ask_unknown
        }
        val all = model.balances(ask.network, found?.token)
        val (holding, native) = all.first { it.asset == ask.asset } to all.first { it.asset == Holding.NATIVE }
        try { transfer = Checked(model.prepare(holding, ask.to, ask.amount, native = native), holding, native) } catch (e: TransferException) { error = context.problemOf(e, holding, s).second }
    }
    /** The token of a permission, and what is wrong with it. Null for a collection of NFTs, where the amount is the number of one of them. */
    private suspend fun tokenOf(network: Network, asset: Address): Pair<Holding, AssetInfo.Problem>? {
        val found = if (known(network, asset.text)) null else model.find(network, asset) ?: return null
        val holding = model.balances(network, found?.token).find { it.asset == asset.text } ?: return null
        return holding to if (network.tokens.any { it.address == asset.text }) AssetInfo.Problem.KNOWN else if (found?.warning == FoundToken.Warning.IMPOSTOR) AssetInfo.Problem.IMPOSTOR else AssetInfo.Problem.NONE
    }
    /** Lets the servers try the call. A permission is first cut down to what the user has. */
    private suspend fun tryOut() {
        val network = checkNotNull(ask.on)
        val call = when (ask) {
            is Ask.Contract -> ask.call
            is Ask.Approve -> {
                if (token == null) token = tokenOf(network, ask.token)?.first
                token?.let { t ->
                    if (limit == null) limit = ask.amount.min(t.balance)
                    if (limit?.signum() == 0 && ask.amount.signum() > 0) { typed = ""; return }
                }
                Call(ask.token, BigInteger.ZERO, Erc20.approve(ask.spender, limit ?: ask.amount))
            }
            else -> return
        }
        val holdings = model.balances(network)
        val native = holdings.first { it.asset == Holding.NATIVE }
        trial = Trial(model.prepareCall(network, call, native), holdings, native)
    }
    /** Reads what the tokens are that a signature gives away. */
    private suspend fun readTokens(ask: Ask.Data) {
        val read = coroutineScope { ask.permits.map { p -> async {
            val token = tokenOf(ask.network, p.token)
            if (p.amount.signum() > 0 && !model.isContract(ask.network, p.spender)) throw CallException(CallException.Problem.STRANGER)
            val info = AssetInfo(token?.first?.symbol.orEmpty(), token?.first?.name.orEmpty(), token?.first?.decimals, token?.second ?: AssetInfo.Problem.NAMELESS)
            Given(Permission(p.kind, p.token, p.spender, p.amount, null, p.until), info, token?.first?.balance ?: BigInteger.ZERO, p.usable)
        } }.awaitAll() }
        permits = read
    }
}

@StringRes
private fun wordsOf(risk: Risk): Int = when (risk) { Risk.ALL -> R.string.risk_all; Risk.UNLIMITED -> R.string.risk_unlimited; Risk.OVER -> R.string.risk_over; Risk.FAKE -> R.string.risk_fake; Risk.NOTHING -> R.string.risk_nothing }

@Composable
private fun Asked(model: WalletModel, gates: Gates, request: Request, go: (Screen) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = separators
    val (from, ask, account) = Triple(request.from, request.ask, request.account)
    val host = from?.host
    val name = from?.name ?: "Kuncira"
    val owner = model.data.accounts.getOrNull(account).orEmpty()
    val network = ask.on
    // A login to another website than the one that asks is how accounts are stolen.
    val foreign = ask is Ask.Message && ask.login != null && ask.login != host
    /** Texts can be signed for any account. The rest needs balances, and those are read for the open one. */
    val switched = network == null || model.data.current == account
    val study = remember { Study(model, context, s, ask) }
    var round by remember { mutableIntStateOf(0) }
    /** The second yes, where one is needed. */
    var sure by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val busy = request.deciding
    LaunchedEffect(round, switched) { sure = false; if (network != null && switched) study.run() }
    val ready = rememberReady(network == null || study.done)
    val (trial, transfer, permits) = Triple(study.trial, study.transfer, study.permits)
    val effects = trial?.prepared?.effects
    val risks = when {
        // Bytes without a meaning can be a yes to anything, for example to a transfer from an account that several people share.
        ask is Ask.Message -> if (ask.text != null || foreign) emptyList() else listOf(R.string.message_bytes)
        effects != null -> risksOf(effects.permissions, effects.changes, effects.quiet && from != null).map(::wordsOf)
        permits != null -> risksOf(permits).map(::wordsOf) + listOfNotNull(R.string.risk_data.takeIf { ask is Ask.Data && ask.more })
        else -> emptyList()
    }
    /** False when a permission is taken back. */
    val gives = ask !is Ask.Approve || (effects?.permissions?.isNotEmpty() ?: (ask.amount.signum() > 0))
    val typed = study.typed
    val limit = study.token?.let { t -> typed?.let { Amount.parse(it.replace(s.decimal, '.'), t.decimals) } }

    fun refuse() { if (!busy) request.refuse() }
    fun remembered(list: List<Given>) = list.filter { it.permission.kind != PermitKind.ONCE && it.permission.amount.signum() > 0 }.map { g ->
        SavedPermission(network!!.id, model.address.text, g.permission.kind, g.permission.asset.text, g.permission.spender.text, g.permission.id?.toString(), g.info.symbol.ifEmpty { g.permission.asset.short }, g.info.decimals, name, model.now(), g.usable)
    }
    /** How the history tells what was approved. */
    fun story(call: Call): Story {
        val token = study.token
        val native = network!!.native
        return if (ask is Ask.Approve && token != null) Story(if (study.limit!!.signum() > 0) Act.APPROVE else Act.REVOKE, ask.spender.text, token.asset, token.symbol, token.decimals, study.limit!!)
        else Story(Act.CALL, call.to.text, Holding.NATIVE, native.symbol, native.decimals, call.value)
    }
    fun sent(hash: String) {
        request.answer(hash)
        // Whoever approved something for a page in the browser wants to go on there.
        if (from?.inBrowser != true) model.history.find { it.hash == hash && it.networkId == network?.id }?.let { go(Screen.Transaction(it.key)) }
    }
    suspend fun carryOut() {
        val sign = gates.make(context, context.say(R.string.prompt_sign, "app" to name), context.say(R.string.prompt_sign_sub, "account" to owner))
        when (ask) {
            is Ask.Message -> model.signMessage(account, ask.message, if (ask.login == null) sign else gates.make(context, context.say(R.string.prompt_login, "host" to ask.login!!), context.say(R.string.prompt_sign_sub, "account" to owner)))?.let(request::answer)
            is Ask.Data -> model.signTypedData(account, ask.data, remembered(permits ?: return), sign)?.let(request::answer)
            is Ask.Transfer -> transfer?.let { t ->
                val x = t.prepared.transfer
                val gate = gates.make(context, context.say(R.string.prompt_send, "amount" to Amount.exact(x.amount, t.holding.decimals, s), "symbol" to t.holding.symbol), context.say(R.string.prompt_send_sub, "address" to x.to.short, "network" to t.holding.network.name))
                model.send(t.holding, t.prepared, gate)?.let(::sent)
            }
            is Ask.Approve, is Ask.Contract -> trial?.let { t ->
                // What was true a minute ago may not be true any more, so the user sees a new trial instead.
                if (model.now() > t.prepared.stale) { study.warning = R.string.ask_refreshed; round++; return }
                val gate = gates.make(context, context.say(R.string.prompt_call, "app" to name), context.say(R.string.prompt_call_sub, "network" to network!!.name, "account" to owner))
                model.sendCall(network, t.prepared, story(t.prepared.call), remembered(t.prepared.effects.permissions), gate)?.let(::sent)
            }
            is Ask.Unsupported -> { }
        }
    }
    fun approve() {
        if (busy || !ready || foreign || !switched || (risks.isNotEmpty() && !sure)) return
        request.deciding = true
        failure = null
        scope.launch {
            try { carryOut() } catch (e: CancellationException) { throw e } catch (_: KeyDestroyedException) { /* another screen explains it */ } catch (e: Exception) {
                failure = if (e is TransferException) context.say(R.string.expired) else context.say(if (ask is Ask.Message || ask is Ask.Data) R.string.sign_failed else R.string.send_failed, "reason" to e.message.orEmpty())
                study.clear()
            } finally { request.deciding = false }
        }
    }

    val title = when (ask) {
        is Ask.Transfer -> say(R.string.ask_send, "app" to name)
        is Ask.Approve -> if (from != null && gives) say(R.string.ask_approve, "app" to name) else say(R.string.ask_revoke)
        is Ask.Contract -> if (from != null) say(R.string.ask_call, "app" to name) else say(R.string.ask_revoke)
        is Ask.Data -> say(if (ask.permits.isNotEmpty()) R.string.ask_approve else R.string.ask_data, "app" to name)
        is Ask.Message -> if (ask.login != null && !foreign) say(R.string.ask_login, "app" to name, "host" to ask.login!!) else say(R.string.ask_message, "app" to name)
        is Ask.Unsupported -> say(R.string.ask_other)
    }
    val said = if (from == null) null else if (from.inBrowser) say(R.string.ask_browser, "host" to host.orEmpty()) else host?.let { say(R.string.ask_from, "host" to it) } ?: say(R.string.offer_no_site)
    val problem = failure ?: study.error
    Cover(title, said, busy, ::refuse, {
        val sealed = risks.isNotEmpty() && !sure
        when {
            !switched -> Action(say(R.string.ask_switch_go, "account" to owner), { model.use(account) }, Modifier.fillMaxWidth())
            transfer != null -> {
                Say(say(R.string.irreversible), Modifier.fillMaxWidth(), Type.small, colors.textMuted, TextAlign.Center)
                Action(if (busy) say(R.string.sending) else say(R.string.send_now, "amount" to Amount.exact(transfer.prepared.transfer.amount, transfer.holding.decimals, s), "symbol" to transfer.holding.symbol), ::approve, Modifier.fillMaxWidth(), icon = Icon.FINGER, enabled = ready && !busy && model.online)
            }
            ask is Ask.Message -> if (!foreign) Action(say(if (busy) R.string.signing else R.string.sign_now), ::approve, Modifier.fillMaxWidth(), icon = Icon.FINGER, enabled = ready && !busy && !sealed)
            typed != null -> Action(say(R.string.limit_use), { study.limit = limit; study.typed = null; round++ }, Modifier.fillMaxWidth(), enabled = (limit?.signum() ?: 0) > 0)
            trial != null -> {
                Say(say(R.string.irreversible), Modifier.fillMaxWidth(), Type.small, colors.textMuted, TextAlign.Center)
                Action(say(if (busy) R.string.sending else if (from == null || !gives) R.string.ask_revoke else if (ask is Ask.Approve) R.string.approve_permit else R.string.approve_call), ::approve, Modifier.fillMaxWidth(), icon = Icon.FINGER, enabled = ready && !busy && model.online && !sealed)
            }
            permits != null -> Action(say(if (busy) R.string.signing else if (permits.isNotEmpty()) R.string.approve_permit else R.string.sign_now), ::approve, Modifier.fillMaxWidth(), icon = Icon.FINGER, enabled = ready && !busy && !sealed)
            network != null && problem != null -> Action(say(R.string.retry), { failure = null; round++ }, Modifier.fillMaxWidth(), Look.LINE)
        }
        Action(say(if (ask is Ask.Unsupported || from == null) R.string.close else R.string.refuse), ::refuse, Modifier.fillMaxWidth(), Look.LINE, enabled = !busy)
        if (model.apps.waiting.size > 1) Say(say(R.string.ask_more, "n" to model.apps.waiting.size - 1), Modifier.fillMaxWidth(), Type.small, colors.textMuted, TextAlign.Center)
        if (from != null) Action(say(R.string.disconnect_app, "app" to name), { model.apps.disconnect(from.id) }, Modifier.fillMaxWidth(), Look.PLAIN, enabled = !busy)
    }) {
        val refreshed = study.warning
        when {
            ask is Ask.Message -> {
                if (foreign) Note(say(R.string.other_site, "host" to (host ?: name), "login" to ask.login.orEmpty()), bad = true)
                Text(say(R.string.message_label), ask.text?.let(::showHidden) ?: ask.message.toString(), code = ask.text == null)
                if (!foreign && ask.text != null) Note(say(R.string.message_text))
                Fact(say(R.string.from), owner, last = true)
            }
            ask is Ask.Unsupported -> Note(say(R.string.ask_other_text, "app" to name), icon = Icon.X)
            !switched -> Note(say(R.string.ask_switch, "account" to owner), icon = Icon.USERS)
            transfer != null -> { if (refreshed != null) Note(say(refreshed), bad = true); TransferFacts(model, transfer.holding, transfer.native, transfer.prepared) }
            typed != null && study.token != null -> {
                val symbol = study.token!!.symbol
                if (study.token!!.balance.signum() == 0) Note(say(R.string.limit_none, "symbol" to symbol))
                Field(typed, { study.typed = it.filterNot(Char::isWhitespace).take(40) }, say(R.string.limit_label), bad = typed.isNotEmpty() && limit == null, keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal)) { Say(symbol, Modifier.padding(end = 14.dp), Type.strong, colors.textMuted) }
            }
            trial != null && effects != null -> {
                if (refreshed != null) Note(say(refreshed), bad = true)
                if (ask is Ask.Contract || effects.changes.isNotEmpty()) Result(effects.changes, trial.holdings)
                for (p in effects.permissions) PermissionFacts(p)
                val token = study.token
                if (ask is Ask.Approve && token != null && ask.amount.signum() > 0) {
                    val most = study.limit
                    if (most != null && ask.amount > most) Say(say(R.string.limit_asked, "amount" to if (isUnlimited(ask.amount)) say(R.string.perm_unlimited, "symbol" to token.symbol) else "${Amount.exact(ask.amount, token.decimals, s)} ${token.symbol}"), style = Type.small, color = colors.textMuted)
                    TextAction(say(R.string.limit_edit), { if (!busy) study.typed = Amount.plain(most ?: BigInteger.ZERO, token.decimals).replace('.', s.decimal) })
                }
                val used = model.hasUsed(checkNotNull(network), if (ask is Ask.Approve) ask.spender else trial.prepared.call.to)
                if (ask is Ask.Approve && effects.permissions.isEmpty()) Card(gap = 10.dp) { Say(say(R.string.tx_spender), style = Type.label, color = colors.textMuted); FullAddress(ask.spender) }
                if (ask is Ask.Contract) Card(gap = 10.dp) { Say(say(R.string.call_contract), style = Type.label, color = colors.textMuted); FullAddress(trial.prepared.call.to) }
                if (from != null && (ask is Ask.Contract || effects.permissions.isNotEmpty())) Note(say(if (used) R.string.contract_used else R.string.contract_new), icon = if (used) Icon.CHECK else Icon.ALERT)
                if (network.testnet) Note(say(R.string.test_coins))
                val most = trial.prepared.maxFee
                val cents = trial.native.cents(most)
                if (most * BigInteger.TEN >= trial.native.balance) Note(say(R.string.high_fee), bad = true)
                Column {
                    Fact(say(R.string.from), owner)
                    Fact(say(R.string.network), network.name)
                    Fact(say(R.string.max_fee), "${Amount.exact(most, trial.native.decimals, s)} ${trial.native.symbol}" + if (cents != null && cents.signum() > 0) ", " + dollars(cents).replace(' ', '\u00A0') else "", last = true)
                }
                Folded(say(R.string.call_data)) { Text(null, trial.prepared.call.data.toString(), code = true) }
            }
            permits != null && ask is Ask.Data -> {
                for (p in permits) PermissionFacts(p)
                if (permits.isNotEmpty()) {
                    val used = permits.all { model.hasUsed(ask.network, it.permission.spender) }
                    Note(say(if (used) R.string.contract_used else R.string.contract_new), icon = if (used) Icon.CHECK else Icon.ALERT)
                    Note(say(R.string.perm_free))
                }
                if (ask.more) Text(say(R.string.data_full), showHidden(ask.data.lines), code = true) else Folded(say(R.string.data_full)) { Text(null, showHidden(ask.data.lines), code = true) }
                Column { Fact(say(R.string.from), owner, last = ask.data.chainId == null); if (ask.data.chainId != null) Fact(say(R.string.network), ask.network.name, last = true) }
            }
            problem == null -> Say(say(if (ask is Ask.Approve || ask is Ask.Contract) R.string.trying else R.string.preparing), color = colors.textMuted)
        }
        if (risks.isNotEmpty() && switched && typed == null) {
            for (risk in risks) Note(say(risk), bad = true)
            Row(Modifier.fillMaxWidth().toggleable(sure, enabled = !busy, role = Role.Checkbox) { sure = it }.heightIn(min = TouchTarget), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Checkbox(sure, null, colors = CheckboxDefaults.colors(checkedColor = colors.button, checkmarkColor = colors.onButton, uncheckedColor = colors.fieldBorder))
                Say(say(R.string.risk_sure), Modifier.weight(1f), Type.label)
            }
        }
        if (problem != null) Note(problem, bad = true)
    }
}

// --- the parts of a request ---

/** The whole text that will be signed. Bytes that are no text are shown in hex. */
@Composable
internal fun Text(title: String?, text: String, code: Boolean = false) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (title != null) Say(title, Modifier.semantics { heading() }, Type.label, colors.textMuted)
    Column(Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(Radius.card)).heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(18.dp).semantics { testTag = "message" }) { Say(text, style = if (code) Type.address else Type.body.copy(fontSize = Type.label.fontSize)) }
}
@Composable
private fun Folded(title: String, content: @Composable () -> Unit) = Column {
    var open by remember { mutableStateOf(false) }
    TextAction(title, { open = !open }, if (open) Icon.X else Icon.DOWN)
    if (open) content()
}

/** What leaves and what comes in, as the trial measured it. [holdings] have the prices. */
@Composable
private fun Result(changes: List<Change>, holdings: List<Holding>) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Say(say(R.string.result_title), Modifier.semantics { heading() }, Type.label, colors.textMuted)
    val rows = changes.sortedBy { it.amount.signum() }
    Card(Modifier.semantics { testTag = "result" }, gap = 12.dp) {
        if (rows.isEmpty()) Say(say(R.string.result_none))
        for (c in rows) {
            val out = c.amount.signum() < 0
            val size = c.amount.abs()
            val value = holdings.find { it.asset == c.asset }?.let { worth(it, size) }
            val label = c.info.symbol.ifEmpty { shortAddress(c.asset) }
            val text = c.id?.let { id -> (if (size > BigInteger.ONE) "$size × " else "") + say(R.string.nft_of, "name" to c.info.name.ifEmpty { label }, "id" to id) } ?: "${Amount.exact(size, c.info.decimals ?: 0, separators)} $label"
            Column(Modifier.semantics(mergeDescendants = true) { }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Glyph(if (out) Icon.SEND else Icon.RECV, if (out) colors.danger else colors.link, 22.dp, 2f)
                    Say(say(if (out) R.string.result_out else R.string.result_in), style = Type.strong)
                    Say((if (out) "−" else "+") + text, Modifier.weight(1f), Type.strong, align = TextAlign.End)
                }
                if (c.info.problem != AssetInfo.Problem.KNOWN) Say(say(R.string.token_stranger, "address" to shortAddress(c.asset)), Modifier.padding(start = 34.dp), Type.small, colors.textMuted)
                if (value != null) Say(say(R.string.about, "value" to value), Modifier.fillMaxWidth(), Type.small, colors.textMuted, TextAlign.End)
            }
        }
    }
    if (rows.isNotEmpty() && rows.all { it.amount.signum() < 0 }) Note(say(R.string.result_only_out))
    Say(say(R.string.result_note), style = Type.small, color = colors.textMuted)
}

/** Dates that nobody will live to see count as never. */
private const val CENTURY = 4_102_444_800L
@Composable
fun whatOf(kind: PermitKind, amount: BigInteger, id: BigInteger?, info: AssetInfo, asset: String): String {
    val label = info.symbol.ifEmpty { shortAddress(asset) }
    return when {
        kind == PermitKind.ALL -> say(R.string.perm_all, "name" to info.name.ifEmpty { label })
        kind == PermitKind.NFT -> say(R.string.nft_of, "name" to info.name.ifEmpty { label }, "id" to (id ?: BigInteger.ZERO))
        isUnlimited(amount) -> say(R.string.perm_unlimited, "symbol" to label)
        else -> "${Amount.exact(amount, info.decimals ?: 0, separators)} $label"
    }
}
@Composable
private fun howLongOf(p: Permission): String {
    val until = p.until
    return if (p.kind == PermitKind.ONCE) say(R.string.perm_once) else if (until != null && until < CENTURY) say(R.string.perm_until, "date" to showMoment(until * 1000)) else say(if (p.kind == PermitKind.ALL || isUnlimited(p.amount)) R.string.perm_stay else R.string.perm_open)
}
/** Who may take what, for how long. */
@Composable
private fun PermissionFacts(given: Given) = Card(Modifier.semantics { testTag = "permission" }, gap = 10.dp) {
    val p = given.permission
    Say(say(R.string.perm_title), Modifier.semantics { heading() }, Type.label, colors.textMuted)
    Say(whatOf(p.kind, p.amount, p.id, given.info, p.asset.text), style = Type.bar)
    if (given.info.problem != AssetInfo.Problem.KNOWN) Say(say(R.string.token_stranger, "address" to p.asset.short), style = Type.small, color = colors.textMuted)
    Say(say(R.string.perm_by), Modifier.semantics { heading() }, Type.label, colors.textMuted)
    FullAddress(p.spender)
    val usable = given.usable?.let { if (it < CENTURY) say(R.string.perm_usable, "date" to showMoment(it * 1000)) else say(R.string.perm_usable_open) }
    Say(listOfNotNull(howLongOf(p), usable).joinToString(" "), style = Type.small, color = colors.textMuted)
}
