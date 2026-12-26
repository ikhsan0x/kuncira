package org.kuncira.wallet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.kuncira.core.AssetInfo
import org.kuncira.core.Network
import org.kuncira.core.Permission
import org.kuncira.core.PermitKind
import org.kuncira.core.Status
import org.kuncira.core.checkContract
import org.kuncira.core.shortAddress
import org.kuncira.wallet.Apps
import org.kuncira.wallet.ConnectProblem
import org.kuncira.wallet.Gates
import org.kuncira.wallet.R
import org.kuncira.wallet.SavedPermission
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.vault.KeyDestroyedException

/** An app that speaks Jabat: first its link, then what it says about itself. [onBack] is for whoever does not want it, and [onDone] is once it is connected. */
@Composable
fun Connect(model: WalletModel, gates: Gates, onScan: () -> Unit, onBack: () -> Unit, onDone: () -> Unit) {
    val apps = model.apps
    val offer = apps.offer
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    // Whoever leaves this page does not want the app.
    DisposableEffect(Unit) { onDispose { apps.decline() } }
    if (offer == null) {
        val problem = apps.problem?.let { say(when (it) { ConnectProblem.LINK -> R.string.connect_bad; ConnectProblem.EXPIRED -> R.string.connect_expired; ConnectProblem.RELAY -> R.string.connect_down }) }
        return Page(say(R.string.connect_app), onBack, {
            if (apps.full) return@Page
            Action(say(if (apps.opening) R.string.connecting else R.string.next), { apps.open(link); link = "" }, Modifier.fillMaxWidth(), enabled = !apps.opening && link.isNotBlank() && model.online)
            Action(say(if (problem == null) R.string.scan_app else R.string.connect_again), onScan, Modifier.fillMaxWidth(), Look.LINE, Icon.SCAN, enabled = !apps.opening)
        }) {
            if (apps.full) Note(say(R.string.connect_many, "n" to Apps.MOST_APPS), bad = true) else {
                Say(say(if (apps.opening) R.string.connecting else R.string.connect_text), color = colors.textMuted)
                Column { Field(link, { link = it.trim() }, say(R.string.connect_link), bad = problem != null && link.isEmpty(), mono = true, wrap = true, keyboard = AddressKeyboard); if (problem != null && link.isEmpty()) Hint(problem, bad = true) }
            }
        }
    }
    val allowed = offer.honest && offer.networks.isNotEmpty()
    fun connect() {
        busy = true
        failure = null
        scope.launch {
            try {
                if (apps.connect { gates.make(context, context.say(R.string.prompt_login, "host" to offer.login.orEmpty()), context.say(R.string.prompt_sign_sub, "account" to model.accountName)) }) onDone()
            } catch (e: CancellationException) { throw e } catch (_: KeyDestroyedException) { /* another screen explains it */ } catch (e: Exception) { failure = context.say(R.string.sign_failed, "reason" to e.message.orEmpty()) }
            busy = false
        }
    }
    Page(say(R.string.connect_app), { if (!busy) onBack() }, {
        if (allowed) Action(say(if (busy) R.string.connecting else R.string.connect_go), ::connect, Modifier.fillMaxWidth(), icon = if (offer.message == null) Icon.LINK else Icon.FINGER, enabled = !busy && model.online)
        Action(say(R.string.refuse), onBack, Modifier.fillMaxWidth(), Look.LINE, enabled = !busy)
    }) {
        val host = offer.host
        Say(say(R.string.offer_title, "app" to offer.name), Modifier.semantics { heading() }, Type.title.copy(fontSize = Type.title.fontSize * .86f, lineHeight = Type.title.lineHeight * .9f))
        if (!offer.honest) return@Page Note(say(R.string.other_site, "host" to (host ?: offer.name), "login" to offer.login.orEmpty()), bad = true)
        Note(if (host != null) say(R.string.offer_site, "host" to host) else say(R.string.offer_no_site))
        if (!allowed) return@Page Note(say(R.string.offer_none), bad = true)
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) { Say(model.accountName, Modifier.weight(1f), Type.strong); KeyMark(model.address, 66.dp) }
            FullAddress(model.address)
        }
        Say(say(R.string.offer_sees), style = Type.small, color = colors.textMuted)
        Fact(say(R.string.networks), listOfNames(offer.networks.map { it.name }), last = true)
        offer.message?.let { Text(say(R.string.offer_login, "host" to offer.login.orEmpty()), it) }
        if (offer.missing > 0) Say(say(R.string.offer_missing, "n" to offer.missing), style = Type.small, color = colors.textMuted)
        failure?.let { Note(it, bad = true) }
    }
}

@Composable
fun ConnectedApps(model: WalletModel, go: (Screen) -> Unit, onBack: () -> Unit) = Page(say(R.string.apps), onBack, {
    Action(say(R.string.connect_app), { go(Screen.ScanApp) }, Modifier.fillMaxWidth(), icon = Icon.SCAN)
    Action(say(R.string.permissions), { go(Screen.Permissions) }, Modifier.fillMaxWidth(), Look.PLAIN)
}) {
    val all = model.data.apps
    if (all.isEmpty()) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Say(say(R.string.apps_none), Modifier.semantics { heading() }, Type.section); Say(say(R.string.apps_none_android), color = colors.textMuted) }
    else Say(say(R.string.apps_text), color = colors.textMuted)
    for (app in all) Card(gap = 6.dp) {
        val host = app.host
        Say(app.name, Modifier.semantics { heading() }, Type.strong)
        Say(if (host == null) say(R.string.offer_no_site) else if (app.inBrowser) say(R.string.apps_browser, "host" to host) else host, style = Type.small, color = colors.textMuted)
        Say(say(R.string.app_until, "account" to model.data.accounts.getOrNull(app.account).orEmpty(), "date" to showDay(app.expires)), style = Type.small)
        TextAction(say(R.string.disconnect_app, "app" to app.name), { model.apps.disconnect(app.id) }, color = colors.danger)
    }
}

private const val DAY = 24 * 60 * 60_000L
private class Active(val saved: SavedPermission, val amount: BigInteger, val network: Network)

/** The network knows what each permission allows now. The stored list only says where to look. */
@Composable
fun Permissions(model: WalletModel, onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<Active>?>(null) }
    var failed by remember { mutableStateOf(emptyList<String>()) }
    fun usable(p: SavedPermission) = (p.usable ?: 0) * 1000 > model.now()
    val mine = model.data.permissions.filter { it.owner == model.address.text }
    // Read again after something was sent or settled, because that can be a permission that was taken back.
    val settled = model.history.count { it.act != null && it.status != Status.PENDING }
    LaunchedEffect(mine, settled) {
        val problems = mutableListOf<String>()
        val over = mutableListOf<SavedPermission>()
        val found = coroutineScope { model.networks.map { network -> async {
            val here = mine.filter { it.networkId == network.id }
            if (here.isEmpty()) return@async emptyList()
            try {
                val amounts = model.allowed(network, here.map { Permission(it.kind, checkNotNull(network.checkContract(it.asset).orNull), checkNotNull(network.checkContract(it.spender).orNull), BigInteger.ZERO, it.id?.let(::BigInteger)) })
                here.zip(amounts).mapNotNull { (p, amount) ->
                    if (amount.signum() > 0 || usable(p)) Active(p, amount, network)
                    // One that was given just now may not be in a block yet.
                    else null.also { if (model.now() - p.time > DAY) over += p }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { problems += network.name; emptyList() }
        } }.awaitAll().flatten() }
        rows = found
        failed = problems
        model.forgetPermissions(over)
    }
    Page(say(R.string.permissions), onBack) {
        val all = rows
        if (failed.isNotEmpty()) Note(say(R.string.permissions_fail, "networks" to listOfNames(failed)), bad = true)
        if (all == null) Say(say(R.string.permissions_loading), color = colors.textMuted)
        else if (all.isEmpty()) { if (failed.isEmpty()) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Say(say(R.string.permissions_none), Modifier.semantics { heading() }, Type.section); Say(say(R.string.permissions_none_text), color = colors.textMuted) } }
        else Say(say(R.string.permissions_text), color = colors.textMuted)
        for (r in all.orEmpty()) Card(gap = 10.dp) {
            val p = r.saved
            Say(if (r.amount.signum() > 0) whatOf(p.kind, r.amount, p.id?.let(::BigInteger), AssetInfo(p.symbol, "", p.decimals, AssetInfo.Problem.NONE), p.asset) else p.symbol, Modifier.semantics { heading() }, Type.section)
            Say("${r.network.name}. " + say(R.string.permission_by, "app" to p.app, "date" to showDay(p.time)), style = Type.small, color = colors.textMuted)
            Say(say(R.string.perm_by), style = Type.label, color = colors.textMuted)
            r.network.checkContract(p.spender).orNull?.let { FullAddress(it) }
            if (usable(p)) Note(say(if (r.amount.signum() > 0) R.string.signed_away else R.string.permission_unused))
            if (r.amount.signum() > 0) Action(say(R.string.revoke_of, "symbol" to p.symbol.ifEmpty { shortAddress(p.asset) }), { model.apps.takeBack(p) }, Modifier.fillMaxWidth(), Look.LINE, enabled = model.online)
        }
    }
}
