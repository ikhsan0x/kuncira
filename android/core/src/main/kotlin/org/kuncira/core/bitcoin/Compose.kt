package org.kuncira.core.bitcoin

import java.math.BigInteger
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.kuncira.core.Address
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.Holding
import org.kuncira.core.HttpException
import org.kuncira.core.Network
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.Status
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem

/** The steps of a transfer that are the same on every network of Bitcoin's kind, wherever its data comes from. */
internal object Compose {
    /** The review is prepared again after this time, because fees move. */
    private const val LIFETIME = 10 * 60_000L
    /** Nodes forget a transaction that waits this long. Before that, one that no server knows may still arrive. */
    const val PATIENCE = 14 * 24 * 3_600_000L
    /** What Bitcoin Core answers when it will not take a transaction. */
    private val REFUSAL = Regex("-2[2567]\\b.*")

    fun fail(problem: Problem, least: Long? = null): Nothing = throw TransferException(problem, least?.let(BigInteger::valueOf))
    fun checkAmount(amount: BigInteger?, balance: BigInteger) {
        if (amount != null && amount.signum() <= 0) fail(Problem.AMOUNT)
        if (amount != null && amount > balance) fail(Problem.BALANCE)
    }

    /** [back] is the number of the key that the change goes to. [earlier] gives a whole earlier transaction, whose hash was checked. */
    suspend fun transfer(coin: Coin, from: Address, to: Address, amount: BigInteger?, rate: Long, coins: List<Coins>, back: Int, earlier: suspend (String) -> String, flip: () -> Boolean): Prepared {
        val script = checkNotNull(coin.scriptOf(to.text))
        val least = Selection.dust(coin, script)
        if (amount != null && amount < BigInteger.valueOf(least)) fail(Problem.MIN_SEND, least)
        val (settled, waiting) = coins.partition { it.settled }
        val choice = Selection.choose(coin, settled, { it.value }, amount?.toLong(), script.size, rate) ?: fail(if (waiting.isNotEmpty()) Problem.WAITING else Problem.GAS)
        if (choice.amount < least) fail(Problem.MIN_SEND, least)

        val chosen = choice.inputs.sortedWith(compareBy({ it.txid }, { it.vout }))
        val ids = ConcurrentLinkedQueue(chosen.map { it.txid }.distinct())
        // Free servers limit how much can be asked at once.
        coroutineScope { repeat(4) { launch { while (true) { val _ = earlier(ids.poll() ?: break) } } } }
        val inputs = chosen.map { Plan.Coin(it.txid, it.vout, it.spot, earlier(it.txid)) }
        val pay = Plan.Output(script, choice.amount)
        val change = if (choice.change > 0) Plan.Output(coin.script(from, Spot(if (coin.legacy) 0 else 1, back)), choice.change) else null
        // The order of the outputs must not tell which one is the change.
        val swap = change != null && flip()
        val unsigned = Plan.write(inputs, if (swap) listOf(change, pay) else listOfNotNull(pay, change), change?.let { listOf(if (swap) 0 else 1, back) })
        val read = Plan.read(coin, from, unsigned)
        check(read.to == to && read.amount == choice.amount && read.fee == choice.fee && (amount == null || read.amount == amount.toLong())) { "The transaction does not match the request" }
        return Prepared(
            unsigned, Transfer(to, Holding.NATIVE, BigInteger.valueOf(read.amount)), BigInteger.valueOf(read.fee), stale = System.currentTimeMillis() + LIFETIME,
            notes = if (amount == null && waiting.isNotEmpty()) listOf(Prepared.Note.WAITING) else emptyList(),
        )
    }

    /** Decides from what every server said about a sent transaction. Servers can fall behind, so one that took it settles the matter. */
    fun settle(answers: List<Result<Unit>>) {
        val verdicts = answers.map { answer ->
            val error = answer.exceptionOrNull()
            val reason = (error as? HttpException)?.takeIf { it.code == 400 }?.let { REFUSAL.find(it.body)?.value }
            if (reason == null) error else if (Regex("already|known", RegexOption.IGNORE_CASE).containsMatchIn(reason)) null else RefusedException(reason.take(160))
        }
        if (null !in verdicts) throw verdicts.find { it !is RefusedException } ?: verdicts.first()!!
    }

    /** [height] asks for the newest block, and only when it is needed. */
    suspend fun details(tx: Tx, height: suspend () -> Long): Details {
        val list = DetailList()
        if (tx.confirmed) {
            list.add(Detail.Name.BLOCK, tx.height)
            list.confirmations(BigInteger.valueOf(height()), BigInteger.valueOf(tx.height))
        }
        if (tx.size != null) list.add(Detail.Name.FEE_RATE, tx.fee * 1000 / tx.size)
        list.add(Detail.Name.SIZE, tx.size)
        list.add(Detail.Name.INPUTS, tx.inputs.size.toLong())
        list.add(Detail.Name.OUTPUTS, tx.outputs.size.toLong())
        return Details(tx.confirmed, tx.time.takeIf { it > 0 }, list.all)
    }

    fun history(coin: Coin, network: Network, txs: List<Tx>, owns: (String) -> Boolean): HistoryPage {
        var hidden = 0
        val items = txs.mapNotNull { t ->
            val back = t.outputs.filter { owns(it.address) }
            val others = t.outputs.filter { it.address.isNotEmpty() && !owns(it.address) }
            val paid = t.inputs.any { owns(it.address) }
            val got = back.sumOf { it.value }
            if (!paid && got < coin.smallest) { hidden++; return@mapNotNull null }
            val direction = if (!paid) Direction.IN else if (others.isNotEmpty()) Direction.OUT else Direction.SELF
            val other = when (direction) { Direction.OUT -> others.first().address; Direction.IN -> t.inputs.find { it.address.isNotEmpty() }?.address; Direction.SELF -> null }
            HistoryItem(
                t.id, network.id, direction, other ?: back.firstOrNull()?.address.orEmpty(), Holding.NATIVE, network.native.symbol, network.native.decimals, (if (direction == Direction.OUT) others.sumOf { it.value } else got).toString(),
                if (t.confirmed) t.time else System.currentTimeMillis(), if (t.confirmed) Status.SUCCESS else Status.PENDING, if (paid) t.fee.toString() else null,
            )
        }
        return HistoryPage(items.take(200), hidden)
    }
}
