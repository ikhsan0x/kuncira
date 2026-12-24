package org.kuncira.wallet.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Backup
import org.kuncira.core.Family
import org.kuncira.core.FoundToken
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.check
import org.kuncira.core.checkContract
import org.kuncira.core.checkRpcUrl
import org.kuncira.wallet.BuildConfig
import org.kuncira.wallet.Gates
import org.kuncira.wallet.PasswordManager
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.readPasskey
import org.kuncira.wallet.vault.KeyDestroyedException

@Composable
private fun Option(icon: Icon, title: String, text: String, onClick: (() -> Unit)?, backup: Boolean = false, checked: Boolean? = null, onCheck: (Boolean) -> Unit = {}) = Row(
    Modifier.fillMaxWidth().then(if (checked != null) Modifier.toggleable(checked, role = Role.Switch, onValueChange = onCheck) else if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).heightIn(min = 68.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) {},
    Arrangement.spacedBy(18.dp), Alignment.CenterVertically,
) {
    Box(Modifier.width(28.dp), Alignment.Center) { if (backup) KeyMark(null, 28.dp) else Glyph(icon, colors.textMuted, 24.dp) }
    Column(Modifier.weight(1f)) { Say(title, style = Type.label.copy(fontSize = Type.body.fontSize)); Say(text, style = Type.small, color = if (backup) colors.backupText else colors.textMuted) }
    if (checked != null) Switch(checked, null)
}

@Composable
fun SettingsPage(model: WalletModel, passwords: PasswordManager, go: (Screen) -> Unit) {
    StatusBar(onBand = false)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    /** Unlocking does not need the passkey, so only this shows whether it has reached the cloud. */
    fun check() {
        problem = null
        scope.launch { try { passwords.readPasskey(context)?.let { model.checked(it) } } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = context.passkeyProblem(e) } }
    }
    var erasing by remember { mutableStateOf(false) }
    val changed = model.data.rpc.size
    Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp, 24.dp), Arrangement.spacedBy(14.dp)) {
        Say(say(R.string.settings), Modifier.semantics { heading() }, Type.title)
        Column {
            Say(say(R.string.security), Modifier.semantics { heading() }, Type.group, colors.link)
            model.data.cloud?.let { cloud ->
                if (cloud == Backup.CLOUD) Option(Icon.CHECK, say(R.string.cloud_backup), say(R.string.cloud_yes), null) else Option(Icon.ALERT, say(R.string.cloud_backup), say(R.string.cloud_wait_android), ::check)
                problem?.let { Hint(it, bad = true) }
            }
            Option(Icon.LOCK, say(R.string.seed_phrase), say(if (model.data.cloud == null) R.string.seed_sub else if (model.data.paper) R.string.paper_yes else R.string.paper_no), { go(Screen.Seed) }, backup = true)
            Option(Icon.FINGER, say(R.string.screen_lock), say(R.string.screen_lock_sub), null)
            Option(Icon.CLOCK, say(R.string.auto_lock), say(R.string.auto_lock_sub), null)
        }
        Column {
            Say(say(R.string.data), Modifier.semantics { heading() }, Type.group, colors.link)
            Option(Icon.WALLET, say(R.string.networks), say(R.string.networks_on, "n" to model.networks.size, "total" to model.available.size), { go(Screen.Shown) })
            Option(Icon.LINK, say(R.string.rpc), if (changed > 0) say(R.string.rpc_custom, "n" to changed) else say(R.string.rpc_sub), { go(Screen.Servers) })
            Option(Icon.REFRESH, say(R.string.full_history), if (model.data.etherscanKey.isEmpty()) say(R.string.off) else "Etherscan", { go(Screen.FullHistory) })
            Option(Icon.ALERT, say(R.string.testnets), say(R.string.testnets_sub), null, checked = model.data.testnets, onCheck = model::setTestnets)
        }
        Column {
            Say(say(R.string.app), Modifier.semantics { heading() }, Type.group, colors.link)
            Option(Icon.EYE, say(R.string.language_and_look), say(R.string.language_system), {
                val intent = if (supportsAppLanguage) Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)) else Intent(Settings.ACTION_LOCALE_SETTINGS)
                open(context, intent)
            })
            Option(Icon.EXT, say(R.string.source), "github.com/ikhsan0x/kuncira", { openLink(context, "https://github.com/ikhsan0x/kuncira") })
            val site = say(R.string.site_url)
            Option(Icon.EXT, say(R.string.terms), site.substringAfter("//").substringBefore('/'), { openLink(context, "$site/terms") })
            Option(Icon.EXT, say(R.string.privacy), site.substringAfter("//").substringBefore('/'), { openLink(context, "$site/privacy") })
            Option(Icon.COPY, say(R.string.licenses), say(R.string.licenses_sub), { go(Screen.Licenses) })
            Option(Icon.GEAR, say(R.string.version), "${BuildConfig.VERSION_NAME}, ${BuildConfig.COMMIT}", null)
        }
        if (erasing) EraseForm(model) else Action(say(R.string.erase), { erasing = true }, Modifier.fillMaxWidth(), Look.DANGER)
    }
}

@Composable
fun SeedPage(model: WalletModel, gates: Gates, onBack: () -> Unit) {
    SecretScreen()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var words by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var written by remember { mutableStateOf(false) }
    val writing = !model.data.paper
    // Writing twelve words down takes longer than looking at them, and nobody touches the screen meanwhile.
    val minutes = if (writing) 5 else 1
    fun hide() { words = null; testing = false }
    LaunchedEffect(words) { if (words != null) { repeat(minutes * 2) { if (writing) model.touch(); delay(30_000) }; hide() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { hide() }
    BackHandler(testing) { testing = false }
    fun show() {
        error = null
        scope.launch {
            try { words = model.reveal(gates.make(context, context.say(R.string.prompt_seed), context.say(R.string.prompt_seed_sub))) } catch (e: CancellationException) { throw e } catch (_: KeyDestroyedException) { /* another screen explains it */ } catch (e: Exception) { error = context.say(R.string.unlock_failed, "reason" to e.message.orEmpty()) }
        }
    }
    val shown = words
    if (shown != null && testing) return Verify(shown, say(R.string.seed_phrase), { testing = false }) { model.wroteDown(); hide(); written = true }
    Page(say(R.string.seed_phrase), onBack, {
        if (shown == null) Action(say(R.string.show_seed), ::show, Modifier.fillMaxWidth(), icon = Icon.FINGER)
        else {
            if (writing) Action(say(R.string.seed_done), { testing = true }, Modifier.fillMaxWidth())
            Action(say(R.string.reveal_hide), ::hide, Modifier.fillMaxWidth(), if (writing) Look.PLAIN else Look.MAIN)
        }
    }) {
        if (written) Note(say(R.string.paper_done), icon = Icon.CHECK)
        if (shown != null) {
            if (writing) Heading(say(R.string.seed_title, "n" to shown.size))
            SeedGrid(shown)
            Say(say(R.string.reveal_timer, "n" to minutes), style = Type.small, color = colors.textMuted)
        }
        Note(say(R.string.seed_warn_android), bad = true)
        error?.let { Note(it, bad = true) }
    }
}

/** Which networks the wallet shows. */
@Composable
fun Shown(model: WalletModel, onBack: () -> Unit) = Page(say(R.string.networks), onBack) {
    Say(say(R.string.networks_text), color = colors.textMuted)
    Column {
        for (n in model.available) {
            val on = n in model.networks
            Row(
                Modifier.fillMaxWidth().toggleable(on, enabled = !on || model.networks.size > 1, role = Role.Switch) { model.showNetwork(n, it) }.heightIn(min = 64.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) { CoinBadge(n.name, 36.dp); Say(n.name, Modifier.weight(1f), Type.strong); Switch(on, null, enabled = !on || model.networks.size > 1) }
        }
    }
}

@Composable
fun Servers(model: WalletModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val texts = remember { mutableStateMapOf<String, String>().apply { putAll(model.data.rpc) } }
    val notes = remember { mutableStateMapOf<String, Pair<Boolean, String>>() }
    var busy by remember { mutableStateOf<String?>(null) }
    fun save(network: Network) {
        val url = checkRpcUrl(texts[network.id].orEmpty())
        if (url == null) { notes[network.id] = false to context.say(R.string.rpc_bad_android); return }
        busy = network.id
        scope.launch {
            notes[network.id] = try { model.setRpc(network, url); true to context.say(R.string.rpc_saved, "network" to network.name) } catch (e: CancellationException) { throw e } catch (_: WrongNetworkException) { false to context.say(R.string.rpc_wrong, "network" to network.name) } catch (_: Exception) { false to context.say(R.string.rpc_down_android) }
            busy = null
        }
    }
    Page(say(R.string.rpc), onBack) {
        Say(say(R.string.rpc_text), color = colors.textMuted)
        for (n in model.networks) Column {
            Field(texts[n.id].orEmpty(), { texts[n.id] = it.trim() }, say(R.string.rpc_url, "network" to n.name), mono = true, keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
            notes[n.id]?.let { (good, text) -> Hint(text, bad = !good, good = good) }
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                if (!texts[n.id].isNullOrEmpty()) TextAction(say(if (busy == n.id) R.string.working else R.string.save), { save(n) })
                if (n.id in model.data.rpc) TextAction(say(R.string.rpc_reset), { scope.launch { model.setRpc(n, null) }; texts.remove(n.id); notes.remove(n.id) })
            }
        }
    }
}

@Composable
fun FullHistory(model: WalletModel, onBack: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(model.data.etherscanKey) }
    @Composable fun names(free: Boolean) = listOfNames(Networks.all.filter { it.family == Family.EVM && !it.testnet && it.etherscanFree == free }.map { it.name })
    Page(say(R.string.full_history), onBack, {
        Action(say(R.string.key_on), { model.setEtherscanKey(key); onSaved() }, Modifier.fillMaxWidth(), enabled = Regex("\\w{20,64}").matches(key.trim()))
        if (model.data.etherscanKey.isNotEmpty()) Action(say(R.string.key_off), { model.setEtherscanKey(""); key = "" }, Modifier.fillMaxWidth(), Look.PLAIN)
    }) {
        Say(say(R.string.key_text))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Glyph(Icon.CHECK, colors.link, 20.dp, 2.2f); Say(say(R.string.key_free, "networks" to names(true))) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Glyph(Icon.X, colors.textMuted, 20.dp, 2.2f); Say(say(R.string.key_paid, "networks" to names(false)), color = colors.textMuted) }
        }
        TextAction(say(R.string.key_get), { openLink(context, "https://etherscan.io/apidashboard") }, Icon.EXT)
        Field(key, { key = it.trim() }, say(R.string.key_label), mono = true, keyboard = AddressKeyboard)
    }
}

@Composable
fun AddToken(model: WalletModel, scanned: Address?, onScan: (Network) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var network by remember { mutableStateOf(model.tokenNetworks.first()) }
    var text by remember { mutableStateOf(scanned?.text.orEmpty()) }
    var found by remember { mutableStateOf<FoundToken?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val check = network.checkContract(text)
    val problem = (check as? AddressCheck.Invalid)?.takeIf { text.length > 20 }?.let { problemText(it, network, text) } ?: error
    fun reset() { found = null; error = null }
    fun find() {
        val address = check.orNull ?: return
        busy = true
        reset()
        scope.launch {
            try { found = model.find(network, address); if (found == null) error = context.say(R.string.token_none, "network" to network.name) } catch (_: IOException) { error = context.say(R.string.prepare_failed, "network" to network.name) }
            busy = false
        }
    }
    val token = found?.token
    val known = token != null && (found?.warning == FoundToken.Warning.KNOWN || model.customTokens(network).any { it.address == token.address })
    Page(say(R.string.add_token), onBack, {
        if (token == null) Action(say(if (busy) R.string.working else R.string.token_find), ::find, Modifier.fillMaxWidth(), enabled = !busy && check is AddressCheck.Valid)
        else if (!known && found?.warning != FoundToken.Warning.UNSUPPORTED) Action(say(R.string.token_add, "symbol" to token.symbol), { model.addToken(network, token); onBack() }, Modifier.fillMaxWidth())
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Say(say(R.string.network), style = Type.label)
            for (pair in model.tokenNetworks.chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (n in pair) Chip(n.name, n == network, Modifier.weight(1f)) { network = n; reset() }; repeat(3 - pair.size) { Box(Modifier.weight(1f)) } }
        }
        Column { Field(text, { text = it.filterNot(Char::isWhitespace); reset() }, say(R.string.contract), bad = problem != null, mono = true, wrap = true, keyboard = AddressKeyboard) { RoundAction(Icon.SCAN, say(R.string.scan), { onScan(network) }, colors.link) }; problem?.let { Hint(it, bad = true) } }
        if (token != null) {
            Card {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) { CoinBadge(token.symbol, 44.dp); Column { Say(token.name, Modifier.semantics { heading() }, Type.strong); Say(say(R.string.token_decimals, "symbol" to token.symbol, "n" to token.decimals), style = Type.small, color = colors.textMuted) } }
                network.checkContract(token.address).orNull?.let { FullAddress(it) }
            }
            if (known) Note(say(R.string.token_known), icon = Icon.CHECK) else Note(say(when (found?.warning) { FoundToken.Warning.UNSUPPORTED -> R.string.token_unsupported; FoundToken.Warning.IMPOSTOR -> R.string.token_impostor; else -> R.string.token_warn }), bad = true)
        }
    }
}

@Composable
private fun Chip(text: String, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        modifier.heightIn(min = TouchTarget).clip(shape).background(if (chosen) colors.accentTint else colors.background).then(if (chosen) Modifier else Modifier.border(1.5.dp, colors.fieldBorder, shape))
            .clickable(role = Role.RadioButton, onClick = onClick).padding(8.dp), Alignment.Center,
    ) { Say(text, style = Type.label, color = if (chosen) colors.link else colors.text, lines = 1) }
}

@Composable
fun Licenses(onBack: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { text = withContext(Dispatchers.IO) { context.assets.open("licenses.txt").bufferedReader().readText() } }
    Page(say(R.string.licenses), onBack) { for (part in text.split("\n\n")) Say(part, style = Type.small) }
}
