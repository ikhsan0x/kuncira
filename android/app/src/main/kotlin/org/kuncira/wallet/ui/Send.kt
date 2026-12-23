package org.kuncira.wallet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Amount
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Prepared
import org.kuncira.core.Speed
import org.kuncira.core.TransferException
import org.kuncira.core.check
import org.kuncira.core.kind
import org.kuncira.core.otherKind
import org.kuncira.wallet.Gates
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.vault.KeyDestroyedException

/** How the addresses of a network begin, in words when there are several ways. */
@Composable
private fun startsOf(network: Network): String = network.family.kind.start.split(", ").let { if (it.size == 1) it[0] else say(if (it.size == 2) R.string.one_of_two else R.string.one_of, "list" to it.dropLast(1).joinToString(", "), "last" to it.last()) }

/** Says what is wrong with an address, and names the other network when it belongs to one. */
@Composable
fun problemText(check: AddressCheck.Invalid, network: Network, text: String): String = network.otherKind(text)?.let { say(if (network.family.kind.start.isEmpty()) R.string.addr_other_any else R.string.addr_other, "kind" to it.label, "network" to network.name, "start" to startsOf(network)) } ?: when (check.problem) {
    AddressCheck.Problem.PREFIX -> say(R.string.addr_prefix, "network" to network.name, "start" to startsOf(network))
    AddressCheck.Problem.SHORT -> say(R.string.addr_short, "n" to check.count)
    AddressCheck.Problem.LONG -> say(R.string.addr_long, "n" to check.count)
    AddressCheck.Problem.CHARACTER -> say(R.string.addr_character)
    AddressCheck.Problem.CHECKSUM -> say(R.string.addr_checksum)
    AddressCheck.Problem.ZERO -> say(R.string.addr_zero)
    AddressCheck.Problem.LENGTH -> say(R.string.addr_length)
}

val AddressKeyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii)

private enum class Where { RECIPIENT, AMOUNT, GAS, ALL }

@Composable
fun Send(model: WalletModel, gates: Gates, start: String?, scanned: AddressCheck.Valid?, onScan: (Network) -> Unit, onBack: () -> Unit, onSent: (Holding, String) -> Unit, onReceive: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = separators
    val choices = model.visible.filter { it.balance.signum() > 0 }
    // Chosen once. The list is sorted by value, and a new price must never swap the coin under the form.
    var picked by rememberSaveable { mutableStateOf(start) }
    if (picked == null) picked = choices.firstOrNull()?.id
    val holding = picked?.let(model::holding)
    var recipient by rememberSaveable { mutableStateOf("") }
    var used by rememberSaveable { mutableStateOf<String?>(null) }
    var memo by rememberSaveable { mutableStateOf("") }
    if (scanned != null && used != scanned.address.text) { used = scanned.address.text; recipient = scanned.address.text; scanned.memo?.let { memo = it } }
    val field = rememberTextFieldState()
    val text = field.text.toString()
    // The text that "send all" wrote. Any edit turns it back into an ordinary amount.
    var allText by rememberSaveable { mutableStateOf<String?>(null) }
    val all = text.isNotEmpty() && allText == text
    var tried by remember { mutableStateOf(false) }
    var speed by rememberSaveable { mutableStateOf(Speed.NORMAL) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Pair<Where, String>?>(null) }
    var prepared by remember { mutableStateOf<Prepared?>(null) }
    fun changed() { prepared = null; error = null }
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.drop(1).collect { changed() } }

    val native = holding?.let { model.holding("${it.network.id}/${Holding.NATIVE}") }
    if (holding == null || native == null) return Page(say(R.string.send), onBack, { Action(say(R.string.receive), { onReceive(null) }, Modifier.fillMaxWidth()) }) { Say(say(R.string.nothing_to_send), color = colors.textMuted) }

    prepared?.let { ready ->
        BackHandler { if (!busy) prepared = null }
        return Review(model, holding, native, ready, busy, error?.second, { if (!busy) prepared = null }) {
            busy = true
            error = null
            scope.launch {
                try {
                    val gate = gates.make(context, context.say(R.string.prompt_send, "amount" to Amount.exact(ready.transfer.amount, holding.decimals, s), "symbol" to holding.symbol), context.say(R.string.prompt_send_sub, "address" to ready.transfer.to.short, "network" to holding.network.name))
                    model.send(holding, ready, gate)?.let { onSent(holding, it) }
                } catch (e: CancellationException) { throw e } catch (_: KeyDestroyedException) { /* another screen explains it */ } catch (_: TransferException) { prepared = null; error = Where.ALL to context.say(R.string.expired) } catch (e: Exception) { error = Where.ALL to context.say(R.string.send_failed, "reason" to e.message.orEmpty()) }
                busy = false
            }
        }
    }

    val check = holding.network.check(recipient)
    val to = check.orNull
    val badTo = (check as? AddressCheck.Invalid)?.takeIf { recipient.isNotBlank() && (tried || recipient.length > 20 || it.problem !in setOf(AddressCheck.Problem.SHORT, AddressCheck.Problem.LENGTH)) }?.let { problemText(it, holding.network, recipient) } ?: error?.takeIf { it.first == Where.RECIPIENT }?.second
    val amount = Amount.parse(text.replace(s.decimal, '.'), holding.decimals)
    val badAmount = when {
        text.isEmpty() || all -> null
        amount == null -> if (text.substringAfter(s.decimal, "").length > holding.decimals) say(R.string.amount_precise, "symbol" to holding.symbol, "n" to holding.decimals) else say(R.string.amount_bad, "example" to "0${s.decimal}05")
        amount.signum() == 0 -> if (tried) say(R.string.amount_zero) else null
        amount > holding.balance -> say(R.string.amount_over, "amount" to amountOf(holding), "symbol" to holding.symbol)
        else -> null
    } ?: error?.takeIf { it.first == Where.AMOUNT }?.second
    val memoLimit = holding.network.family.kind.memoBytes
    // Some networks take a number instead of a text, which has a name of its own.
    val tag = holding.network.family.kind.tag
    val memoLong = memoLimit != null && memo.trim().let { if (tag) it.isNotEmpty() && (!it.all { c -> c in '0'..'9' } || it.length > memoLimit || it.toLong() > 0xffff_ffffL) else it.encodeToByteArray().size > memoLimit }
    val gas = error?.takeIf { it.first == Where.GAS }?.second

    fun review() {
        tried = true
        val target = to ?: return
        if (busy || memoLong || badAmount != null || (!all && (amount == null || amount.signum() == 0))) return
        busy = true
        changed()
        scope.launch {
            val values = arrayOf<Pair<String, Any>>("network" to holding.network.name, "symbol" to holding.network.native.symbol)
            try { prepared = model.prepare(holding, target, if (all) null else amount, speed, if (memoLimit == null) "" else memo.trim()) } catch (e: CancellationException) { throw e } catch (e: TransferException) {
                error = when (e.problem) {
                    TransferException.Problem.GAS -> Where.GAS to context.say(R.string.gas_none, *values)
                    TransferException.Problem.SELF -> Where.RECIPIENT to context.say(R.string.self_transfer, "network" to holding.network.name, "symbol" to holding.symbol)
                    TransferException.Problem.CONTRACT -> Where.RECIPIENT to context.say(R.string.contract_recipient, "symbol" to holding.symbol)
                    TransferException.Problem.INVALID -> Where.RECIPIENT to context.say(R.string.invalid_recipient, *values)
                    TransferException.Problem.BUSY -> Where.ALL to context.say(R.string.send_busy)
                    TransferException.Problem.WAITING -> Where.AMOUNT to context.say(R.string.waiting_coins, *values, "n" to holding.network.family.kind.speeds.getValue(Speed.NORMAL))
                    TransferException.Problem.MIN_NEW, TransferException.Problem.MIN_LEFT, TransferException.Problem.MIN_SEND ->
                        Where.AMOUNT to context.say(when (e.problem) { TransferException.Problem.MIN_NEW -> R.string.min_new; TransferException.Problem.MIN_LEFT -> R.string.min_left; else -> R.string.min_send }, *values, "amount" to Amount.exact(e.least!!, holding.network.native.decimals, s))
                    TransferException.Problem.RESERVE -> Where.AMOUNT to context.say(R.string.reserve, *values, "amount" to Amount.exact(e.least!!, holding.network.native.decimals, s))
                    TransferException.Problem.TAG -> Where.ALL to context.say(R.string.tag_needed)
                    TransferException.Problem.REFUSAL -> Where.RECIPIENT to context.say(R.string.refusal, "symbol" to holding.symbol)
                    TransferException.Problem.TOKEN_CONTRACT -> Where.RECIPIENT to context.say(R.string.token_contract)
                    TransferException.Problem.BALANCE -> Where.AMOUNT to context.say(R.string.amount_over, "amount" to Amount.show(holding.balance, holding.decimals, s), "symbol" to holding.symbol)
                    TransferException.Problem.AMOUNT -> Where.AMOUNT to context.say(R.string.amount_zero)
                    TransferException.Problem.FROZEN -> Where.ALL to context.say(R.string.frozen, "symbol" to holding.symbol)
                    TransferException.Problem.REJECTED -> Where.ALL to context.say(R.string.rejected)
                    TransferException.Problem.EXPIRED -> Where.ALL to context.say(R.string.expired)
                }
            } catch (_: Exception) { error = Where.ALL to context.say(R.string.prepare_failed, *values) }
            busy = false
        }
    }

    Page(say(R.string.send), onBack, {
        Action(say(if (busy) R.string.preparing else R.string.next), ::review, Modifier.fillMaxWidth(), enabled = !busy && recipient.isNotBlank() && text.isNotEmpty() && badTo == null && badAmount == null && !memoLong && model.online)
        if (gas != null) Action(say(R.string.gas_receive, "symbol" to native.symbol), { onReceive(holding.network.id) }, Modifier.fillMaxWidth(), Look.LINE, Icon.RECV)
    }) {
        val label = say(R.string.choose_coin)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.card)).background(colors.surface).clickable { choosing = true }.heightIn(min = 72.dp).padding(18.dp, 10.dp).semantics(mergeDescendants = true) { contentDescription = label }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            CoinBadge(holding.symbol, 42.dp)
            Column(Modifier.weight(1f)) { Say(holding.name, style = Type.strong); Say(say(R.string.have, "network" to holding.network.name, "amount" to amountOf(holding), "symbol" to holding.symbol), style = Type.small, color = colors.textMuted) }
            Glyph(Icon.DOWN, colors.textMuted)
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val amountLabel = say(R.string.amount)
            Say(amountLabel, style = Type.label, color = colors.textMuted)
            Row(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                BasicTextField(
                    field, Modifier.width(IntrinsicSize.Min).widthIn(min = 40.dp).weight(1f, fill = false).semantics { contentDescription = amountLabel; testTag = "amount" },
                    // Keyboards offer a dot or a comma. Show the one this language uses, so the number is never ambiguous.
                    inputTransformation = InputTransformation {
                        val clean = asCharSequence().toString().replace('.', s.decimal).replace(',', s.decimal).filter { !it.isWhitespace() }.take(40)
                        if (clean != asCharSequence().toString()) replace(0, length, clean)
                    },
                    textStyle = Type.money.copy(color = if (badAmount != null || gas != null) colors.danger else colors.text, textAlign = TextAlign.End), cursorBrush = SolidColor(colors.link),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), lineLimits = TextFieldLineLimits.SingleLine,
                    decorator = { inner -> Box { if (text.isEmpty()) Say("0", style = Type.money, color = colors.textMuted); inner() } },
                )
                Say(holding.symbol, style = Type.bar, color = colors.textMuted)
            }
            if (badAmount != null) Hint(badAmount, bad = true) else (if (amount != null && amount.signum() > 0) worth(holding, amount) else null)?.let { Say(say(R.string.about, "value" to it), color = colors.textMuted) }
            TextAction(say(R.string.send_all), { allText = Amount.plain(holding.balance, holding.decimals).replace('.', s.decimal).also(field::setTextAndPlaceCursorAtEnd); changed() })
        }
        Column {
            // Some addresses hold the memo as well.
            Field(recipient, { recipient = it.filterNot(Char::isWhitespace); (holding.network.check(recipient) as? AddressCheck.Valid)?.memo?.let { found -> memo = found }; changed() }, say(R.string.recipient), bad = badTo != null, mono = true, wrap = true, keyboard = AddressKeyboard) { RoundAction(Icon.SCAN, say(R.string.scan), { onScan(holding.network) }, colors.link) }
            if (badTo != null) Hint(badTo, bad = true)
        }
        if (memoLimit != null) Column {
            Field(memo, { memo = it; changed() }, say(if (tag) R.string.tag else R.string.memo), bad = memoLong, mono = true, keyboard = if (tag) KeyboardOptions(keyboardType = KeyboardType.Number) else AddressKeyboard)
            Hint(say(if (tag) { if (memoLong) R.string.tag_wrong else R.string.tag_text } else if (memoLong) R.string.memo_long else R.string.memo_text), bad = memoLong)
        }
        if (holding.network.family.kind.speeds.isNotEmpty()) Speeds(holding.network.family.kind.speeds, speed) { speed = it; changed() }
        if (gas != null) Note(gas, bad = true)
        error?.takeIf { it.first == Where.ALL }?.let { Note(it.second, bad = true) }
    }
    if (choosing) Sheet({ choosing = false }, say(R.string.choose_coin)) { for (h in choices) CoinRow(h) { picked = h.id; memo = ""; field.clearText(); changed(); choosing = false } }
}

/** Notes that do not explain the fee. */
private val QUIET = setOf(Prepared.Note.UNUSED, Prepared.Note.WAITING, Prepared.Note.MEMO, Prepared.Note.NEW_ACCOUNT)

@Composable
private fun Speeds(speeds: Map<Speed, Int>, chosen: Speed, onChoose: (Speed) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Say(say(R.string.speed), style = Type.label, color = colors.textMuted)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for ((speed, minutes) in speeds) {
            val on = speed == chosen
            val shape = RoundedCornerShape(16.dp)
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(shape).background(if (on) colors.accentTint else colors.background).border(2.dp, if (on) colors.link else colors.fieldBorder, shape).selectable(on, role = Role.RadioButton) { onChoose(speed) }.heightIn(min = 62.dp).padding(6.dp, 8.dp),
                Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Say(say(when (speed) { Speed.SLOW -> R.string.speed_slow; Speed.NORMAL -> R.string.speed_normal; Speed.FAST -> R.string.speed_fast }), style = Type.strong, color = if (on) colors.link else colors.text, align = TextAlign.Center)
                Say(if (minutes >= 1440) say(R.string.one_day) else if (minutes == 60) say(R.string.one_hour) else say(R.string.minutes, "n" to minutes), style = Type.small, color = colors.textMuted, align = TextAlign.Center)
            }
        }
    }
    Say(say(R.string.speed_text), style = Type.small, color = colors.textMuted)
}

/** Everything here comes from the bytes that will be signed, not from the form. */
@Composable
private fun Review(model: WalletModel, holding: Holding, native: Holding, ready: Prepared, busy: Boolean, error: String?, onEdit: () -> Unit, onSend: () -> Unit) {
    val s = separators
    val transfer = ready.transfer
    val amount = Amount.exact(transfer.amount, holding.decimals, s)
    val total = if (transfer.asset == Holding.NATIVE) "${Amount.exact(transfer.amount + ready.maxFee, native.decimals, s)} ${native.symbol}" else "$amount ${holding.symbol}"
    val cents = holding.cents(transfer.amount)
    val feeCents = native.cents(ready.maxFee)
    val fee = "${Amount.exact(ready.maxFee, native.decimals, s)} ${native.symbol}" + if (feeCents != null && feeCents.signum() > 0) ", " + dollars(feeCents) else ""
    val ten = BigInteger.TEN
    // The second test needs no price, because a dishonest server could hide it.
    val high = (cents != null && feeCents != null && feeCents > ten.pow(2) && feeCents * ten > cents) || ready.maxFee * ten >= native.balance
    val own = model.nameOf(transfer.to)
    Page(say(R.string.review), onEdit, {
        Say(say(R.string.irreversible), Modifier.fillMaxWidth(), Type.small, colors.textMuted, TextAlign.Center)
        Action(say(if (busy) R.string.sending else R.string.review_go), onSend, Modifier.fillMaxWidth(), icon = Icon.FINGER, enabled = !busy && model.online)
    }, 18.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Say("$amount ${holding.symbol}", Modifier.semantics { testTag = "review-amount" }, Type.hero, align = TextAlign.Center)
            if (cents != null) Say(say(R.string.about, "value" to dollars(cents)), color = colors.textMuted)
        }
        if (error != null) Note(error, bad = true)
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) { Say(say(R.string.to_label), Modifier.weight(1f), Type.label, colors.textMuted); KeyMark(transfer.to, 66.dp) }
            FullAddress(transfer.to, size = 17)
        }
        if (own != null) Note(say(R.string.own_recipient, "name" to own), icon = Icon.CHECK) else if (model.hasSentTo(transfer.to)) Note(say(R.string.known_recipient), icon = Icon.CHECK) else if (Prepared.Note.UNUSED !in ready.notes) Note(say(R.string.new_recipient))
        if (holding.network.testnet) Note(say(R.string.test_coins))
        for (note in ready.notes) Note(say(when (note) {
            Prepared.Note.ACTIVATION -> R.string.note_activation
            Prepared.Note.FIRST_TOKEN -> R.string.note_first_token
            Prepared.Note.TOKEN_ACCOUNT -> R.string.note_token_account
            Prepared.Note.UNUSED -> R.string.note_unused
            Prepared.Note.WAITING -> R.string.note_waiting
            Prepared.Note.REFUND -> R.string.note_refund
            Prepared.Note.MEMO -> R.string.note_memo
            Prepared.Note.NEW_ACCOUNT -> R.string.note_new_account
        }, "network" to holding.network.name, "symbol" to holding.symbol, "coin" to native.symbol), bad = note == Prepared.Note.MEMO || (high && note !in QUIET && note != Prepared.Note.REFUND), icon = if (note == Prepared.Note.REFUND) Icon.CHECK else Icon.ALERT)
        if (high && ready.notes.all { it in QUIET }) Note(say(R.string.high_fee), bad = true)
        Column {
            transfer.memo?.let { Fact(say(if (holding.network.family.kind.tag) R.string.tag else R.string.memo), it) }
            Fact(say(R.string.from), if (holding.network.family.kind.changes) model.accountName else "${model.accountName}, ${model.addressOn(holding.network).short}")
            Fact(say(R.string.network), holding.network.name)
            Fact(say(R.string.max_fee), fee)
            Fact(say(R.string.total_out), total, last = true)
        }
    }
}
