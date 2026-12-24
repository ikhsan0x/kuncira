package org.kuncira.wallet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.Amount
import org.kuncira.core.Backup
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.Holding
import org.kuncira.core.Networks
import org.kuncira.core.Status
import org.kuncira.core.shortAddress
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home(model: WalletModel, go: (Screen) -> Unit) {
    StatusBar(onBand = true)
    var choosing by remember { mutableStateOf(false) }
    val known = model.oldest != null
    val stale = known && (!model.online || model.failing.isNotEmpty())
    val empty = model.complete && model.visible.isEmpty() && model.online
    PullToRefreshBox(model.loading && known, { model.refresh(); model.refreshHistory() }, Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().background(colors.band).statusBarsPadding().padding(20.dp, 10.dp, 20.dp, 22.dp), Arrangement.spacedBy(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val name = say(R.string.switch_account, "name" to model.accountName)
                    Row(Modifier.weight(1f).heightIn(min = TouchTarget).clickable { choosing = true }.semantics(mergeDescendants = true) { contentDescription = name }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        KeyMark(model.address, 52.dp)
                        Column { Say(model.accountName, style = Type.strong.copy(lineHeight = 20.sp), color = colors.onBand, lines = 1); Say(model.address.short, style = Type.address, color = colors.onBandMuted) }
                        Glyph(Icon.DOWN, colors.onBandMuted, 18.dp, 2f)
                    }
                    RoundAction(Icon.LOCK, say(R.string.lock_now), { model.lock(byHand = true) }, colors.onBand)
                }
                Column {
                    Say(say(R.string.total), Modifier.semantics { heading() }, Type.body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), colors.onBandMuted)
                    if (known) {
                        val text = dollars(model.totalCents)
                        val sign = text.takeWhile { !it.isDigit() }
                        Say(text = buildAnnotatedString { withStyle(SpanStyle(colors.onBandMuted, 22.sp, FontWeight.SemiBold)) { append(sign) }; append(text.drop(sign.length)) }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite; testTag = "total" }, style = Type.money, color = colors.onBand)
                    } else Say(say(if (model.online) R.string.loading else R.string.offline_empty), Modifier.heightIn(min = 50.dp), color = colors.onBand)
                    if (stale) Say(say(R.string.as_of, "time" to showTime(model.oldest!!)), style = Type.small, color = colors.onBandMuted) else if (known && model.unpriced) Say(say(R.string.unpriced), style = Type.small, color = colors.onBandMuted)
                }
                Pair(
                    { Action(say(R.string.send), { go(Screen.Send()) }, it, Look.BAND, Icon.SEND, model.online && model.holdings.any { h -> h.balance.signum() > 0 }) },
                    { Action(say(R.string.receive), { go(Screen.Receive()) }, it, Look.BAND_LINE, Icon.RECV) },
                )
            }
            BandEdge(model.address)
            Column(Modifier.padding(20.dp, 10.dp, 20.dp, 24.dp), Arrangement.spacedBy(6.dp)) {
                if (!model.online) Note(say(if (known) R.string.offline else R.string.offline_empty), icon = Icon.OFF)
                else if (model.failing.isNotEmpty()) Note(say(R.string.rpc_failed, "networks" to listOfNames(model.failing.map { it.name })), bad = true) {
                    TextAction(say(R.string.retry), { model.refresh() }, color = colors.danger); TextAction(say(R.string.change_server), { go(Screen.Servers) }, color = colors.danger)
                }
                if (!model.data.paper) (model.data.cloud == Backup.CLOUD).let { saved ->
                    Note(say(if (saved) R.string.paper_missing else R.string.paper_waiting), bad = !saved, icon = Icon.LOCK) { TextAction(say(R.string.paper_go), { go(Screen.Seed) }, color = if (saved) colors.link else colors.danger) }
                }
                if (empty) Column(Modifier.padding(4.dp, 48.dp, 4.dp, 0.dp), Arrangement.spacedBy(12.dp)) {
                    Say(say(R.string.empty_title), Modifier.semantics { heading() }, Type.title.copy(fontSize = 24.sp, lineHeight = 30.sp))
                    Say(say(R.string.empty_text), color = colors.textMuted)
                    Action(say(R.string.empty_go), { go(Screen.Receive()) }, Modifier.fillMaxWidth(), icon = Icon.RECV)
                    if (model.tokenNetworks.isNotEmpty()) Action(say(R.string.add_token), { go(Screen.AddToken) }, Modifier.fillMaxWidth(), Look.LINE, Icon.PLUS)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) { Say(say(R.string.assets), Modifier.weight(1f).semantics { heading() }, Type.section); if (model.tokenNetworks.isNotEmpty()) TextAction(say(R.string.add_token), { go(Screen.AddToken) }, Icon.PLUS) }
                    for (h in model.visible) CoinRow(h) { go(Screen.Coin(h.id)) }
                }
            }
        }
    }
    if (choosing) Accounts(model) { choosing = false }
}

@Composable
private fun Say(text: androidx.compose.ui.text.AnnotatedString, modifier: Modifier, style: androidx.compose.ui.text.TextStyle, color: androidx.compose.ui.graphics.Color) = androidx.compose.material3.Text(text, modifier, color, style = style)

@Composable
fun CoinRow(holding: Holding, onClick: () -> Unit) = Column {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 68.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        CoinBadge(holding.symbol)
        Column(Modifier.weight(1f)) { Say(holding.name, style = Type.strong, lines = 1); Say(holding.network.name, style = Type.small, color = colors.textMuted) }
        Column(horizontalAlignment = Alignment.End) { Say("${amountOf(holding)} ${holding.symbol}", style = Type.strong, lines = 1); Say(worth(holding) ?: say(R.string.no_price), style = Type.small, color = colors.textMuted) }
    }
    Divider()
}

@Composable
fun HistoryRow(item: HistoryItem, onClick: () -> Unit) = Column {
    val failed = item.status == Status.FAILED
    val ink = if (failed) colors.danger else colors.text
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 68.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Glyph(if (failed) Icon.X else if (item.status == Status.PENDING) Icon.CLOCK else if (item.direction == Direction.IN) Icon.RECV else Icon.SEND, if (failed) colors.danger else colors.link, 22.dp, 2f)
        Column(Modifier.weight(1f)) {
            Say(say(if (failed) R.string.failed else if (item.status == Status.PENDING) R.string.pending else when (item.direction) { Direction.IN -> R.string.received; Direction.OUT -> R.string.sent; Direction.SELF -> R.string.self_sent }), style = Type.strong, color = ink)
            Say(say(if (item.direction == Direction.IN) R.string.from_address else R.string.to_address, "address" to shortAddress(item.other)) + ", " + Networks.byId(item.networkId)?.name, style = Type.small, color = colors.textMuted, lines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            Say((if (item.direction == Direction.IN) "+" else "−") + Amount.show(BigInteger(item.amount), item.decimals, separators, 4) + " " + item.symbol, style = Type.strong, lines = 1)
            Say(showDay(item.time), style = Type.small, color = colors.textMuted)
        }
    }
    Divider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) = ModalBottomSheet(onClose, containerColor = colors.surface) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 24.dp), Arrangement.spacedBy(8.dp)) { Say(title, Modifier.padding(bottom = 6.dp).semantics { heading() }, Type.bar.copy(fontWeight = FontWeight.Bold)); content() }
}

@Composable
private fun Accounts(model: WalletModel, onClose: () -> Unit) {
    var renaming by remember { mutableStateOf<Int?>(null) }
    var name by remember { mutableStateOf("") }
    Sheet(onClose, say(R.string.choose_account)) {
        model.data.accounts.forEachIndexed { i, label ->
            val chosen = i == model.data.current
            val address: Address = model.addresses[i]
            Column(Modifier.fillMaxWidth().background(if (chosen) colors.accentTint else colors.surface, androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).padding(horizontal = 14.dp)) {
                Row(Modifier.fillMaxWidth().clickable { model.use(i); onClose() }.heightIn(min = 72.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    KeyMark(address, 84.dp)
                    Column(Modifier.weight(1f)) { Say(label, style = Type.strong, lines = 1); Say(address.short, style = Type.address, color = colors.textMuted) }
                    if (chosen) Glyph(Icon.CHECK, colors.link, 22.dp, 2.4f)
                }
                if (renaming == i) Row(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Field(name, { name = it.take(30) }, say(R.string.account_name), Modifier.weight(1f)); TextAction(say(R.string.save), { model.rename(i, name); renaming = null }) }
                else if (chosen) TextAction(say(R.string.rename, "name" to label), { name = label; renaming = i })
            }
        }
        Say(say(R.string.accounts_text), Modifier.padding(vertical = 8.dp), Type.small, colors.textMuted, TextAlign.Start)
        Action(say(R.string.add_account), { model.addAccount(); onClose() }, Modifier.fillMaxWidth(), Look.LINE, Icon.PLUS, model.data.accounts.size < 50)
    }
}
