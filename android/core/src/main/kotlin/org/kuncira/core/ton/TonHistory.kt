package org.kuncira.core.ton

import java.math.BigInteger
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Status
import org.kuncira.core.Token

/** Advertising often comes with a tiny amount. Its text is never shown, and neither is the text of any other incoming transfer. */
private val DUST: BigInteger = BigInteger.valueOf(10_000_000)

/** Whether a token account passed an order on. Null when it did not see it yet. */
internal fun List<TonTx>.passedOn(order: Message): Boolean? = find { it.into?.hash == order.hash }?.run { out.any { it.op == Op.ARRIVE } }

internal class Box(val token: Token, val txs: List<TonTx>)

/** Finds plain transfers in the transactions of a wallet and of its token accounts, which are the keys of [boxes]. */
internal fun readTonRows(net: TonNet, network: Network, own: List<TonTx>, boxes: Map<String, Box>): HistoryPage {
    val items = mutableListOf<HistoryItem>()
    var hidden = 0
    fun add(t: TonTx, hash: String, direction: Direction, other: String, amount: BigInteger, token: Token?, status: Status = Status.SUCCESS, fee: BigInteger? = null) {
        items += HistoryItem(hash, network.id, direction, net.format(other).text, token?.address ?: Holding.NATIVE, token?.symbol ?: network.native.symbol, token?.decimals ?: network.native.decimals, amount.toString(), t.time, status, fee?.toString())
    }
    /** Skips a message in a form that no wallet uses. */
    fun quiet(work: () -> Unit) = try { work() } catch (_: IllegalArgumentException) { }
    for (t in own) quiet {
        val into = t.into ?: return@quiet
        val order = t.order
        if (order != null) for (m in t.out) quiet {
            val to = m.to ?: return@quiet
            fun direction(to: String) = if (to == into.to) Direction.SELF else Direction.OUT
            val box = boxes[to]
            if (box != null && m.op == Op.TRANSFER) {
                val (amount, target) = m.tokens()
                if (target != null) add(t, order, direction(target), target, amount, box.token, if (box.txs.passedOn(m) == false) Status.FAILED else Status.SUCCESS)
            } else add(t, order, direction(to), to, m.value, null, fee = t.fee + m.fee)
        } else {
            val from = into.from
            // What is left of the TON that went along with a token, and the notice that a token arrived.
            if (from == null || into.value.signum() == 0 || into.op == Op.REST || into.op == Op.NOTICE || from in boxes || from == into.to) return@quiet
            if (into.value >= DUST) add(t, t.hash, Direction.IN, from, into.value, null) else hidden++
        }
    }
    for (box in boxes.values) for (t in box.txs) quiet {
        val into = t.into?.takeIf { !it.bounced && it.op == Op.ARRIVE } ?: return@quiet
        val (amount, from) = into.tokens()
        if (from == null || amount.signum() == 0) return@quiet
        val least = if (box.token.custom) BigInteger.ONE else BigInteger.TEN.pow((box.token.decimals - 2).coerceAtLeast(0))
        if (amount >= least) add(t, t.hash, Direction.IN, from, amount, box.token) else hidden++
    }
    return HistoryPage(items.sortedByDescending { it.time }, hidden)
}
