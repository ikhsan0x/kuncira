package org.kuncira.wallet.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.Amount
import org.kuncira.core.Direction
import org.kuncira.core.Family
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.Status
import org.kuncira.core.check
import org.kuncira.core.checkContract
import org.kuncira.core.kind
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel

/** Does nothing on a phone without an app for it. */
fun open(context: Context, intent: Intent) { try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { } }
fun openLink(context: Context, url: String) = open(context, Intent(Intent.ACTION_VIEW, url.toUri()))

/** The dark squares of a QR code, without its margin. */
fun qrRows(text: String): List<BooleanArray> = Encoder.encode(text, ErrorCorrectionLevel.M).matrix.let { m -> List(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y) == 1.toByte() } } }

/** Asks for the network first when the account has more than one address. */
@Composable
fun Receive(model: WalletModel, network: String?, go: (Screen) -> Unit, onBack: () -> Unit) {
    val receivers = model.receivers.toList()
    val at = receivers.singleOrNull() ?: receivers.find { (_, all) -> all.any { it.id == network } }
    if (at != null) return ReceiveAt(model, at.first, at.second, receivers.size > 1, onBack)
    Page(say(R.string.receive), onBack) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Say(say(R.string.choose_network), Modifier.semantics { heading() }, Type.title); Say(say(R.string.choose_network_text), color = colors.textMuted) }
        Column {
            for ((_, all) in receivers) {
                val first = all.first()
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { go(Screen.Receive(first.id)) }.heightIn(min = 76.dp).padding(vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    CoinBadge(first.name, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Say(if (all.size > 1) say(R.string.and_more, "network" to first.name, "n" to all.size - 1) else first.name, style = Type.strong)
                        Say(listOfNames(if (all.size > 1) all.map { it.name } else listOf(first.native.symbol) + first.tokens.map { it.symbol }), style = Type.small, color = colors.textMuted)
                    }
                    Glyph(Icon.NEXT, colors.textMuted, 20.dp)
                }
                Divider()
            }
        }
    }
}

@Composable
private fun ReceiveAt(model: WalletModel, address: Address, networks: List<Network>, several: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val names = listOfNames(networks.map { it.name })
    val one = networks.size == 1
    val shareTitle = say(R.string.share_address)
    var copied by remember { mutableStateOf(false) }
    Page(if (one && several) say(R.string.receive_on, "network" to names) else say(R.string.receive), onBack) {
        // Always dark on white, because many cameras cannot read the reverse.
        Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(28.dp)).padding(12.dp, 26.dp), Arrangement.spacedBy(22.dp), Alignment.CenterHorizontally) {
            val rows = remember(address) { qrRows(address.text) }
            val label = say(R.string.qr_label, "address" to address.short)
            Canvas(Modifier.size(232.dp).semantics { contentDescription = label }) {
                val cell = size.width / rows.size
                rows.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on) drawRect(Color(0xFF0A3A2D), Offset(x * cell, y * cell), Size(cell + .5f, cell + .5f)) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { KeyMark(model.address, 52.dp); Say(model.accountName, style = Type.strong, color = LightPalette.text) }
            FullAddress(address, color = LightPalette.text)
        }
        Pair(
            { Action(say(if (copied) R.string.copied else R.string.copy), { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("address", address.text)); copied = true }, it, icon = if (copied) Icon.CHECK else Icon.COPY) },
            { Action(say(R.string.share), { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address.text), shareTitle)) }, it, Look.LINE, Icon.SHARE) },
        )
        if (networks.first().family.kind.changes) Note(say(R.string.new_address), icon = Icon.CHECK)
        // A new account that the network keeps a part of.
        networks.firstNotNullOfOrNull { n -> model.holding("${n.id}/${Holding.NATIVE}")?.takeIf { it.locked != null && it.balance.signum() == 0 } }?.let {
            Note(say(R.string.first_deposit, "network" to it.network.name, "amount" to Amount.exact(it.locked!!, it.decimals, separators), "symbol" to it.symbol))
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Say(say(if (one) R.string.only_network else R.string.one_address, "networks" to names), Modifier.semantics { heading() }, Type.strong)
            Say(say(if (one) R.string.only_network_text else R.string.one_address_text), style = Type.small, color = colors.textMuted)
        }
    }
}

@Composable
fun Coin(model: WalletModel, id: String, go: (Screen) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val h = model.holding(id) ?: return Page(say(R.string.not_found), onBack) { }
    val items = model.history.filter { it.networkId == h.network.id && it.asset.equals(h.asset, ignoreCase = true) }
    Page(say(R.string.on_network, "asset" to h.name, "network" to h.network.name), onBack, {
        // One of many addresses would only show a part of the account.
        if (!h.network.family.kind.changes) Action(say(R.string.open_explorer), { openLink(context, h.network.addressUrl(model.addressOn(h.network))) }, Modifier.fillMaxWidth(), Look.PLAIN, Icon.EXT)
        h.token?.takeIf { it.custom }?.let { token -> Action(say(R.string.remove_token), { onBack(); model.removeToken(h.network, token) }, Modifier.fillMaxWidth(), Look.PLAIN) }
    }) {
        Column {
            Say("${Amount.exact(h.balance, h.decimals, separators)} ${h.symbol}", style = Type.hero.copy(fontSize = Type.title.fontSize * 1.2f))
            val price = h.price
            Say(worth(h)?.let { say(R.string.about, "value" to it) + if (price != null) ", " + say(R.string.per_unit, "price" to dollars(price / BigInteger.valueOf(1_000_000)), "symbol" to h.symbol) else "" } ?: say(R.string.no_price), color = colors.textMuted)
            h.locked?.takeIf { h.balance.signum() > 0 }?.let { Say(say(R.string.locked, "network" to h.network.name, "amount" to Amount.exact(it, h.decimals, separators), "symbol" to h.symbol), style = Type.small, color = colors.textMuted) }
        }
        Pair(
            { Action(say(R.string.send), { go(Screen.Send(h.id)) }, it, icon = Icon.SEND, enabled = h.balance.signum() > 0 && model.online) },
            { Action(say(R.string.receive), { go(Screen.Receive(h.network.id)) }, it, Look.LINE, Icon.RECV) },
        )
        h.token?.let { Card(gap = 10.dp) { Say(say(R.string.contract), style = Type.label, color = colors.textMuted); h.network.checkContract(it.address).orNull?.let { a -> FullAddress(a) } } }
        Column {
            Say(say(R.string.history), Modifier.semantics { heading() }, Type.section)
            if (items.isEmpty()) Say(say(R.string.no_history), Modifier.padding(vertical = 14.dp), color = colors.textMuted)
            for (i in items) HistoryRow(i) { go(Screen.Transaction(i.key)) }
            if (h.network.family == Family.EVM && model.data.etherscanKey.isEmpty()) TextAction(say(R.string.history_on), { go(Screen.FullHistory) })
        }
    }
}

@Composable
fun History(model: WalletModel, go: (Screen) -> Unit) = Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp, 24.dp), Arrangement.spacedBy(18.dp)) {
    StatusBar(onBand = false)
    val problems = model.fetched.problems
    val asking = model.data.etherscanKey.isNotEmpty()
    val (evm, others) = model.networks.partition { it.family == Family.EVM }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Say(say(R.string.history), Modifier.weight(1f).semantics { heading() }, Type.title)
        if (asking || others.isNotEmpty()) TextAction(say(if (model.loadingHistory) R.string.working else R.string.refresh), { model.refreshHistory() })
    }
    if (HistoryProblem.KEY in problems) Note(say(R.string.history_key), bad = true) { TextAction(say(R.string.full_history), { go(Screen.FullHistory) }, color = colors.danger) }
    if (HistoryProblem.LIMIT in problems) Note(say(R.string.history_limit), bad = true)
    problems[HistoryProblem.OFFLINE]?.let { Note(say(R.string.history_offline, "networks" to listOfNames(it)), bad = true) }
    Column {
        if (model.history.isEmpty()) Say(say(R.string.no_history), Modifier.padding(vertical = 14.dp), color = colors.textMuted)
        for (i in model.history) HistoryRow(i) { go(Screen.Transaction(i.key)) }
    }
    problems[HistoryProblem.PLAN]?.let { Say(say(R.string.history_missing, "networks" to listOfNames(it)), style = Type.small, color = colors.textMuted) }
    others.filter { it.shortHistory }.let { if (it.isNotEmpty()) Say(say(R.string.history_recent, "networks" to listOfNames(it.map { n -> n.name })), style = Type.small, color = colors.textMuted) }
    if (model.fetched.hidden > 0) Say(say(R.string.history_hidden, "n" to model.fetched.hidden), style = Type.small, color = colors.textMuted)
    if (!asking && evm.isNotEmpty()) Column(Modifier.fillMaxWidth().background(colors.accentTint, RoundedCornerShape(Radius.card)).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        Say(say(R.string.history_local), Modifier.semantics { heading() }, Type.strong)
        Say(say(R.string.history_local_text, "networks" to listOfNames(evm.map { it.name })), style = Type.small)
        Action(say(R.string.history_on), { go(Screen.FullHistory) }, Modifier.fillMaxWidth(), Look.LINE)
    }
}

@Composable
fun TransactionPage(model: WalletModel, key: String, onHome: () -> Unit) {
    val context = LocalContext.current
    val item = model.history.find { it.key == key } ?: return Page(say(R.string.not_found), onHome) { }
    val network = Networks.byId(item.networkId) ?: return
    val other: Address = network.check(item.other).orNull ?: return
    val bad = item.status == Status.FAILED
    val pending = item.status == Status.PENDING
    StatusBar(onBand = !bad)
    val values = arrayOf<Pair<String, Any>>("amount" to Amount.exact(BigInteger(item.amount), item.decimals, separators), "symbol" to item.symbol, "network" to network.name)
    Column(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().background(if (bad) colors.background else colors.band).statusBarsPadding().padding(24.dp, 44.dp, 24.dp, 26.dp), Arrangement.spacedBy(10.dp)) {
                Glyph(if (bad) Icon.X else if (pending) Icon.CLOCK else Icon.CHECK, if (bad) colors.danger else colors.key, 60.dp, 2.4f)
                Say(say(if (bad) R.string.tx_failed else if (pending) R.string.tx_pending else if (item.direction == Direction.IN) R.string.tx_received else R.string.tx_sent, *values), Modifier.semantics { heading() }, Type.title, if (bad) colors.text else colors.onBand)
                Say(say(if (bad) (if (item.fee == "0") R.string.tx_failed_free else R.string.tx_failed_text) else if (pending) R.string.tx_pending_text else R.string.tx_sent_text, *values), color = if (bad) colors.textMuted else colors.onBandMuted)
            }
            if (!bad) BandEdge(other)
            Column(Modifier.padding(20.dp, 10.dp), Arrangement.spacedBy(16.dp)) {
                Column {
                    Fact(say(if (item.direction == Direction.IN) R.string.from else R.string.to), model.nameOf(other) ?: other.short)
                    Fact(say(R.string.network), network.name)
                    item.memo?.let { Fact(say(if (network.family.kind.tag) R.string.tag else R.string.memo), it) }
                    Fact(say(R.string.time), showMoment(item.time))
                    item.fee?.let { Fact(say(R.string.fee), "${Amount.exact(BigInteger(it), network.native.decimals, separators)} ${network.native.symbol}") }
                    Fact(say(R.string.tx_hash), item.hash.take(6) + "…" + item.hash.takeLast(4), last = true)
                }
                Card { FullAddress(other) }
            }
        }
        Column(Modifier.navigationBarsPadding().padding(20.dp, 8.dp, 20.dp, 16.dp), Arrangement.spacedBy(8.dp)) {
            Action(say(R.string.to_wallet), onHome, Modifier.fillMaxWidth())
            Action(say(R.string.see_explorer), { openLink(context, network.transactionUrl(item.hash)) }, Modifier.fillMaxWidth(), Look.PLAIN, Icon.EXT)
        }
    }
}

val supportsAppLanguage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
