package org.kuncira.wallet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.kuncira.core.Act
import org.kuncira.core.Address
import org.kuncira.core.Amount
import org.kuncira.core.Detail
import org.kuncira.core.Details
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.Separators
import org.kuncira.core.Status
import org.kuncira.core.check
import org.kuncira.core.dapp.isUnlimited
import org.kuncira.core.kind
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel

@Composable
fun TransactionPage(model: WalletModel, key: String, onHome: () -> Unit) {
    val context = LocalContext.current
    val item = model.history.find { it.key == key } ?: return Page(say(R.string.not_found), onHome) { }
    val network = Networks.byId(item.networkId) ?: return
    val other: Address = network.check(item.other).orNull ?: return
    val act = item.act
    val bad = item.status == Status.FAILED
    val pending = item.status == Status.PENDING
    // The steps stay after the last one, so that people see how it ended. An old transfer opens without them.
    var watched by rememberSaveable { mutableStateOf(pending) }
    if (pending) watched = true
    val now = clock(model, pending)
    var again by remember { mutableIntStateOf(0) }
    val (details, asking) = rememberDetails(model, item, network, again)
    StatusBar(onBand = !bad)
    val values = arrayOf<Pair<String, Any>>("amount" to Amount.exact(BigInteger(item.amount), item.decimals, separators), "symbol" to item.symbol, "network" to network.name)
    Column(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().background(if (bad) colors.background else colors.band).statusBarsPadding().padding(24.dp, 44.dp, 24.dp, 26.dp), Arrangement.spacedBy(10.dp)) {
                if (bad) Glyph(Icon.X, colors.danger, 64.dp, 2.4f) else Mark(item, now)
                Say(say(if (bad) R.string.tx_failed else if (act != null) titleOf(act, pending) else if (pending) R.string.tx_pending else if (item.direction == Direction.IN) R.string.tx_received else R.string.tx_sent, *values), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, Type.title, if (bad) colors.text else colors.onBand)
                Say(say(if (bad) (if (item.fee == "0") R.string.tx_failed_free else if (act != null) R.string.tx_act_failed else R.string.tx_failed_text) else if (pending) R.string.tx_pending_text else R.string.tx_sent_text, *values), color = if (bad) colors.textMuted else colors.onBandMuted)
            }
            if (!bad) BandEdge(other)
            Column(Modifier.padding(20.dp, 14.dp), Arrangement.spacedBy(20.dp)) {
                if (watched) Steps(steps(item, network, details, now))
                Facts(model, item, network, other, details)
                if (details == null && !pending) {
                    if (asking) Say(say(R.string.details_loading, *values), color = colors.textMuted) else Note(say(R.string.details_none, *values)) { TextAction(say(R.string.retry), { again++ }) }
                }
                Hash(item.hash)
                Card { FullAddress(other) }
            }
        }
        Column(Modifier.navigationBarsPadding().padding(20.dp, 8.dp, 20.dp, 16.dp), Arrangement.spacedBy(8.dp)) {
            Action(say(R.string.to_wallet), onHome, Modifier.fillMaxWidth())
            Action(say(R.string.see_explorer), { openLink(context, network.transactionUrl(item.hash)) }, Modifier.fillMaxWidth(), Look.PLAIN, Icon.EXT)
        }
    }
}

@StringRes
private fun titleOf(act: Act, pending: Boolean): Int = when (act) {
    Act.CALL -> if (pending) R.string.tx_calling else R.string.tx_call
    Act.APPROVE -> if (pending) R.string.tx_approving else R.string.tx_approve
    Act.REVOKE -> if (pending) R.string.tx_revoking else R.string.tx_revoke
}

// --- what is happening now ---

/** The time of this device, once a second while something waits. */
@Composable
private fun clock(model: WalletModel, running: Boolean): Long {
    var now by remember { mutableLongStateOf(model.now()) }
    LaunchedEffect(running) { while (running) { now = model.now(); delay(1000 - now % 1000) } }
    return now
}

/** Asks until the answer fits what the wallet knows already, because another server can be a little behind. The second value is true while it asks. */
@Composable
private fun rememberDetails(model: WalletModel, item: HistoryItem, network: Network, again: Int): Pair<Details?, Boolean> {
    var found by remember(item.key) { mutableStateOf<Details?>(null) }
    var asking by remember(item.key) { mutableStateOf(true) }
    LaunchedEffect(item.key, item.status, again) {
        asking = true
        var pause = maxOf(2L, network.pace)
        for (round in 1..Int.MAX_VALUE) {
            val answer = try { model.details(item) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (answer != null) found = answer
            // One that waits can appear at any time. One that is settled is either there by now, or its servers have forgotten it.
            if (if (item.status == Status.PENDING) answer != null else answer?.recorded == true || round == 4) break
            delay(pause * 1000)
            pause = minOf(pause * 2, 60)
        }
        asking = false
    }
    return found to asking
}

/** The part of the usual time that is left, or null when it takes longer, nobody knows, or no server has the transfer yet. */
private fun left(item: HistoryItem, now: Long): Float? = item.expected?.takeIf { item.accepted && it > now && it > item.time }?.let { (it - now).toFloat() / (it - item.time) }

/** A ring that runs out while a transfer waits, and turns when that takes longer than usual. At the end, a tick takes its place. */
@Composable
private fun Mark(item: HistoryItem, now: Long) {
    val pending = item.status == Status.PENDING
    val part = left(item, now)
    val ring by animateFloatAsState(if (pending) 1f else 0f, tween(300), label = "ring")
    val tick by animateFloatAsState(if (pending) 0f else 1f, tween(500, 150), label = "tick")
    val rest by animateFloatAsState(part ?: .25f, tween(1000, easing = LinearEasing), label = "rest")
    val turn = if (pending && part == null) rememberInfiniteTransition("turn").animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), "turn").value else 0f
    val path = remember { PathParser().parsePathString(Icon.CHECK.path).toPath() }
    val measure = remember(path) { PathMeasure().apply { setPath(path, false) } }
    val drawn = remember { Path() }
    val (ink, track) = colors.key to colors.onBandMuted.copy(alpha = .25f)
    // The steps below say the same in words.
    Box(Modifier.size(64.dp).clearAndSetSemantics { }, Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            if (ring > 0f) {
                val line = 5.dp.toPx()
                val (from, size) = Offset(line / 2, line / 2) to Size(size.width - line, size.height - line)
                drawArc(track, 0f, 360f, false, from, size, ring, Stroke(line))
                drawArc(ink, turn - 90, 360 * rest, false, from, size, ring, Stroke(line, cap = StrokeCap.Round))
            }
            if (tick > 0f) scale(size.width / 24f, Offset.Zero) {
                drawn.reset()
                measure.getSegment(0f, measure.length * tick, drawn, true)
                drawPath(drawn, ink, style = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        if (pending && part != null) Say(short(item.expected!! - now), style = Type.strong, color = colors.onBand)
    }
}

private enum class Mood { DONE, NOW, NEXT, BAD }
private class Point(val mood: Mood, val title: String, val text: String? = null)

/** Sent, waiting, confirmed. Every step says only what a server has answered. */
@Composable
private fun steps(item: HistoryItem, network: Network, details: Details?, now: Long): List<Point> {
    val pending = item.status == Status.PENDING
    // Without a fee, the network never carried it out.
    val lost = item.status == Status.FAILED && item.fee == "0"
    val taken = item.accepted || !(pending || lost)
    val first = if (taken) Point(Mood.DONE, say(R.string.step_sent), showClock(item.time)) else Point(if (lost) Mood.BAD else Mood.NOW, say(R.string.step_sending), if (lost) null else say(R.string.step_sending_text))
    val at = details?.takeIf { it.recorded }?.list?.find { it.name in PLACES }
    val second = when {
        lost -> Point(if (taken) Mood.BAD else Mood.NEXT, say(R.string.step_lost, "network" to network.name))
        !pending -> Point(Mood.DONE, say(R.string.step_recorded, "network" to network.name), at?.let { "${say(nameOf(it.name))} ${number(it.value)}" })
        !taken -> Point(Mood.NEXT, say(R.string.step_waiting))
        else -> Point(Mood.NOW, say(R.string.step_waiting), waiting(item, now))
    }
    val third = when {
        pending || lost -> Point(Mood.NEXT, say(R.string.step_confirmed))
        item.status == Status.FAILED -> Point(Mood.BAD, say(R.string.step_failed))
        else -> Point(Mood.DONE, say(R.string.step_confirmed), if (details?.final == true) say(R.string.step_final) else details?.get(Detail.Name.CONFIRMATIONS)?.let { say(R.string.step_confirmations, "n" to number(it)) })
    }
    return listOf(first, second, third)
}
private val PLACES = setOf(Detail.Name.BLOCK, Detail.Name.SLOT, Detail.Name.LEDGER, Detail.Name.CHECKPOINT)

/** Counts down to the usual time, and then says how long it has been. */
@Composable
private fun waiting(item: HistoryItem, now: Long): String {
    val expected = item.expected
    val gone = span((now - item.time).coerceAtLeast(0))
    // Half as long again is nothing to worry about.
    return if (expected == null) say(R.string.step_since, "time" to gone) else if (expected > now) say(R.string.step_left, "time" to span(expected - now)) else if (now - expected < maxOf(5_000, (expected - item.time) / 2)) say(R.string.step_soon) else say(R.string.step_late, "time" to gone)
}
/** A length of time in words. Seconds count only during the first ten minutes. */
@Composable
private fun span(time: Long): String {
    val seconds = (time + 999) / 1000
    val minutes = (seconds + 59) / 60
    return when {
        seconds < 60 -> say(R.string.span_seconds, "s" to seconds)
        seconds < 600 -> say(R.string.span_minutes_seconds, "m" to seconds / 60, "s" to seconds % 60)
        minutes < 60 -> say(R.string.span_minutes, "m" to minutes)
        else -> say(R.string.span_hours, "h" to minutes / 60, "m" to minutes % 60)
    }
}
/** The same for the small room inside the ring. */
@Composable
private fun short(time: Long): String {
    val seconds = (time + 999) / 1000
    return if (seconds < 100) "$seconds" else if (seconds < 100 * 60) say(R.string.short_minutes, "m" to (seconds + 59) / 60) else say(R.string.short_hours, "h" to (seconds + 3599) / 3600)
}

@Composable
private fun Steps(steps: List<Point>) = Card(Modifier.semantics { testTag = "steps" }, gap = 0.dp) {
    for ((i, step) in steps.withIndex()) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(14.dp)) {
        Column(Modifier.width(26.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Dot(step.mood)
            if (i < steps.lastIndex) Line(step.mood == Mood.DONE, Modifier.weight(1f))
        }
        Column(Modifier.weight(1f).padding(top = 1.dp, bottom = if (i < steps.lastIndex) 18.dp else 0.dp)) {
            Say(step.title, style = if (step.mood == Mood.NEXT) Type.body else Type.strong, color = when (step.mood) { Mood.NEXT -> colors.textMuted; Mood.BAD -> colors.danger; else -> colors.text })
            step.text?.let { Say(it, style = Type.small, color = colors.textMuted) }
        }
    }
}

@Composable
private fun Dot(mood: Mood) {
    val full by animateFloatAsState(if (mood == Mood.DONE || mood == Mood.BAD) 1f else 0f, tween(350), label = "dot")
    val beat = if (mood == Mood.NOW) rememberInfiniteTransition("beat").animateFloat(.55f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), "beat").value else 0f
    val ink = if (mood == Mood.BAD) colors.danger else colors.link
    val rim = if (mood == Mood.NEXT) colors.fieldBorder else ink
    val back = colors.surface
    Box(Modifier.size(26.dp), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            drawCircle(rim, r - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
            if (beat > 0f) drawCircle(ink, r * .45f * beat)
            if (full > 0f) drawCircle(ink, r * full)
        }
        if (full > .6f) Glyph(if (mood == Mood.BAD) Icon.X else Icon.CHECK, back, 16.dp, 3f)
    }
}

/** Fills from the top when the step above it is done. */
@Composable
private fun Line(done: Boolean, modifier: Modifier) {
    val full by animateFloatAsState(if (done) 1f else 0f, tween(450), label = "line")
    val (base, ink) = colors.divider to colors.link
    Canvas(modifier.width(2.dp)) { drawRect(base); drawRect(ink, size = Size(size.width, size.height * full)) }
}

// --- everything the network says ---

@Composable
private fun Facts(model: WalletModel, item: HistoryItem, network: Network, other: Address, details: Details?) = Column {
    val coin = { value: BigInteger, s: Separators -> "${Amount.exact(value, network.native.decimals, s)} ${network.native.symbol}" }
    val s = separators
    val mine = if (network.family.kind.changes) model.accountName else "${model.accountName}, ${model.addressOn(network).short}"
    val theirs = model.nameOf(other) ?: other.short
    val facts = buildList {
        add(say(R.string.from) to if (item.direction == Direction.IN) theirs else mine)
        add(say(when (item.act) { Act.CALL -> R.string.call_contract; Act.APPROVE, Act.REVOKE -> R.string.tx_spender; null -> R.string.to }) to if (item.direction == Direction.IN) mine else theirs)
        val moved = BigInteger(item.amount)
        if (item.act != null && moved.signum() > 0) add(say(if (item.act == Act.APPROVE) R.string.perm_title else R.string.result_out) to if (isUnlimited(moved)) say(R.string.perm_unlimited, "symbol" to item.symbol) else "${Amount.exact(moved, item.decimals, s)} ${item.symbol}")
        add(say(R.string.network) to network.name)
        item.memo?.let { add(say(if (network.family.kind.tag) R.string.tag else R.string.memo) to it) }
        add(say(R.string.time) to showExact(item.time))
        details?.time?.let { add(say(R.string.detail_block_time) to showExact(it)) }
        item.fee?.let { add(say(R.string.fee) to coin(BigInteger(it), s)) }
        if (details?.final == true) add(say(R.string.detail_confirmations) to say(R.string.detail_final))
        for (d in details?.list.orEmpty()) if (details?.final != true || d.name != Detail.Name.CONFIRMATIONS) add(say(nameOf(d.name)) to when (d.name.form) {
            Detail.Form.NUMBER -> amount(d)
            Detail.Form.COIN -> coin(d.value, s)
            Detail.Form.GWEI -> "${Amount.exact(d.value, 9, s)} Gwei"
            Detail.Form.RATE -> rate(d.value, network)
        })
    }
    Say(say(R.string.details), Modifier.semantics { heading() }, Type.section)
    for ((i, fact) in facts.withIndex()) Fact(fact.first, fact.second, last = i == facts.lastIndex)
}

@Composable private fun number(value: BigInteger): String = Amount.exact(value, 0, separators)
@Composable
private fun amount(d: Detail): String {
    val of = d.of
    return when {
        of != null && of.signum() > 0 -> say(R.string.detail_of, "used" to number(d.value), "limit" to number(of), "percent" to (d.value * BigInteger.valueOf(100) / of))
        d.name == Detail.Name.TYPE -> TYPES[d.value.toInt()]?.let { "${d.value} ($it)" } ?: "${d.value}"
        d.name == Detail.Name.SIZE -> "${number(d.value)} vB"
        else -> number(d.value)
    }
}
/** What Ethereum calls the kinds of transactions. */
private val TYPES = mapOf(0 to "Legacy", 1 to "EIP-2930", 2 to "EIP-1559", 3 to "EIP-4844", 4 to "EIP-7702")
/** Fees of Bitcoin are named in satoshi for each virtual byte, and those of Dogecoin in whole coins for a thousand of them. */
@Composable
private fun rate(value: BigInteger, network: Network): String = when (network.native.symbol) {
    "BTC" -> "${Amount.exact(value, 3, separators)} sat/vB"
    "LTC" -> "${Amount.exact(value, 3, separators)} litoshi/vB"
    else -> "${Amount.exact(value, network.native.decimals, separators)} ${network.native.symbol}/kvB"
}

@StringRes
private fun nameOf(name: Detail.Name): Int = when (name) {
    Detail.Name.BLOCK -> R.string.detail_block
    Detail.Name.SLOT -> R.string.detail_slot
    Detail.Name.LEDGER -> R.string.detail_ledger
    Detail.Name.CHECKPOINT -> R.string.detail_checkpoint
    Detail.Name.LOGICAL_TIME -> R.string.detail_logical_time
    Detail.Name.CONFIRMATIONS -> R.string.detail_confirmations
    Detail.Name.POSITION -> R.string.detail_position
    Detail.Name.NONCE -> R.string.detail_nonce
    Detail.Name.SEQUENCE -> R.string.detail_sequence
    Detail.Name.TYPE -> R.string.detail_type
    Detail.Name.GAS_USED -> R.string.detail_gas_used
    Detail.Name.GAS_LIMIT -> R.string.detail_gas_limit
    Detail.Name.GAS_PRICE -> R.string.detail_gas_price
    Detail.Name.BASE_FEE -> R.string.detail_base_fee
    Detail.Name.TIP -> R.string.detail_tip
    Detail.Name.MAX_GAS_PRICE -> R.string.detail_max_gas_price
    Detail.Name.MAX_TIP -> R.string.detail_max_tip
    Detail.Name.L1_FEE -> R.string.detail_l1_fee
    Detail.Name.ENERGY -> R.string.detail_energy
    Detail.Name.BANDWIDTH -> R.string.detail_bandwidth
    Detail.Name.ENERGY_FEE -> R.string.detail_energy_fee
    Detail.Name.BANDWIDTH_FEE -> R.string.detail_bandwidth_fee
    Detail.Name.FEE_LIMIT -> R.string.detail_fee_limit
    Detail.Name.COMPUTE_UNITS -> R.string.detail_compute_units
    Detail.Name.FEE_RATE -> R.string.detail_fee_rate
    Detail.Name.SIZE -> R.string.detail_size
    Detail.Name.INPUTS -> R.string.detail_inputs
    Detail.Name.OUTPUTS -> R.string.detail_outputs
    Detail.Name.LAST_LEDGER -> R.string.detail_last_ledger
    Detail.Name.GAS_BUDGET -> R.string.detail_gas_budget
    Detail.Name.COMPUTATION -> R.string.detail_computation
    Detail.Name.STORAGE -> R.string.detail_storage
    Detail.Name.REBATE -> R.string.detail_rebate
}

/** The whole number of the transaction, for looking it up elsewhere. */
@Composable
private fun Hash(hash: String) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    Card(gap = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Say(say(R.string.tx_hash), Modifier.weight(1f), Type.label, colors.textMuted)
            TextAction(say(if (copied) R.string.copied else R.string.copy), { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("transaction", hash)); copied = true }, if (copied) Icon.CHECK else Icon.COPY)
        }
        Say(hash, Modifier.fillMaxWidth().semantics { testTag = "hash" }, Type.address.copy(fontSize = Type.small.fontSize, lineHeight = Type.small.lineHeight), align = TextAlign.Start)
    }
}
