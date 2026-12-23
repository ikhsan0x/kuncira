package org.kuncira.core.bitcoin

import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.ceil
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.kuncira.core.Address
import org.kuncira.core.Chain
import org.kuncira.core.Direction
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.HttpException
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.SendOptions
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.Speed
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem
import org.kuncira.core.json

/** One network of Bitcoin's kind, through the interface of block explorers like mempool.space (Esplora). */
internal class BitcoinChain(private val coin: Coin, private val network: Network, private val servers: Servers, private val flip: () -> Boolean = SecureRandom()::nextBoolean) : Chain {
    private class Slot { val busy = Mutex(); @Volatile var ledger = Ledger() }
    private val slots = ConcurrentHashMap<Address, Slot>()
    private val raws = ConcurrentHashMap<String, String>()

    override suspend fun check() = servers.ready()

    /** The account as it was at most [maxAge] ago. Questions that come at the same time share one answer. */
    private suspend fun ledger(owner: Address, maxAge: Long): Ledger {
        val asked = System.currentTimeMillis()
        val slot = slots.getOrPut(owner) { Slot() }
        return slot.busy.withLock {
            if (asked - slot.ledger.time >= maxAge) slot.ledger = servers.talk { slot.ledger.update(it, coin, owner) }
            slot.ledger
        }
    }
    override fun next(owner: Address): Int? = slots[owner]?.ledger?.takeIf { it.time > 0 }?.next?.first()

    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> =
        listOf(Holding(network, null, BigInteger.valueOf(ledger(owner, 1000).coins().sumOf { it.value }), null))

    override suspend fun lookup(contract: Address): FoundToken? = null

    /** A whole earlier transaction. Its hash proves that the server did not change it. */
    private suspend fun earlier(txid: String): String = raws[txid] ?: servers.talk { server ->
        server.text("/tx/$txid/hex").trim().also { if (parseTransaction(it).txid.toString() != txid) throw IOException("The server changed a transaction") }
    }.also { raws[txid] = it }

    private suspend fun rate(speed: Speed): Long = servers.talk { server ->
        val (blocks, floor) = SPEEDS.getValue(speed)
        val estimates = json.decodeFromString<Map<String, JsonPrimitive>>(server.text("/fee-estimates")).mapKeys { it.key.toInt() }
        // The estimate for the nearest number of blocks that is not larger.
        val key = estimates.keys.filter { it <= blocks }.maxOrNull() ?: estimates.keys.minOrNull()
        val rate = estimates[key]?.doubleOrNull?.takeIf { it > 0 && it * 1000 <= MAX_RATE } ?: throw IOException("The fee could not be read")
        maxOf(ceil(rate * 1000).toLong(), floor)
    }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = coroutineScope {
        fun fail(problem: Problem, least: Long? = null): Nothing = throw TransferException(problem, least?.let(BigInteger::valueOf))
        if (amount != null && amount.signum() <= 0) fail(Problem.AMOUNT)
        if (amount != null && amount > holding.balance) fail(Problem.BALANCE)
        val account = async { ledger(from, 5000) }
        val price = async { rate(options.speed) }
        val tip = async { servers.talk { it.text("/blocks/tip/height").trim().toLong().also { height -> if (height !in 0 until 500_000_000) throw IOException("The height makes no sense") } } }
        val rate = price.await()
        // A server may not know yet what this wallet sent a moment ago, and then its coins would look free.
        val ledger = account.await().let { known -> known.with(options.pending.filter { it !in known.txs }.map { id -> async { servers.every { Ledger.one(it, id) }.mapNotNull { it.getOrNull() } } }.awaitAll().flatten()) }
        val script = checkNotNull(coin.scriptOf(to.text))
        val least = Selection.dust(script)
        if (amount != null && amount < BigInteger.valueOf(least)) fail(Problem.MIN_SEND, least)

        val (settled, waiting) = ledger.coins().partition { it.settled }
        val choice = Selection.choose(settled, { it.value }, amount?.toLong(), script.size, rate) ?: fail(if (waiting.isNotEmpty()) Problem.WAITING else Problem.GAS)
        if (choice.amount < least) fail(Problem.MIN_SEND, least)

        val chosen = choice.inputs.sortedWith(compareBy({ it.txid }, { it.vout }))
        val ids = ConcurrentLinkedQueue(chosen.map { it.txid }.distinct())
        // Free servers limit how much can be asked at once.
        coroutineScope { repeat(4) { launch { while (true) earlier(ids.poll() ?: break) } } }
        val inputs = chosen.map { Plan.Coin(it.txid, it.vout, it.spot, earlier(it.txid)) }
        val index = ledger.next[1]
        val pay = Plan.Output(script, choice.amount)
        val back = if (choice.change > 0) Plan.Output(Account.of(coin, from).script(Spot(1, index)), choice.change) else null
        // The order of the outputs must not tell which one is the change.
        val swap = back != null && flip()
        val unsigned = Plan.write(inputs, if (swap) listOf(back, pay) else listOfNotNull(pay, back), back?.let { listOf(if (swap) 0 else 1, index) }, tip.await())
        val read = Plan.read(coin, from, unsigned)
        check(read.to == to && read.amount == choice.amount && read.fee == choice.fee && (amount == null || read.amount == amount.toLong())) { "The transaction does not match the request" }
        Prepared(
            unsigned, Transfer(to, Holding.NATIVE, BigInteger.valueOf(read.amount)), BigInteger.valueOf(read.fee), stale = System.currentTimeMillis() + LIFETIME,
            notes = if (amount == null && waiting.isNotEmpty()) listOf(Prepared.Note.WAITING) else emptyList(),
        )
    }

    override suspend fun broadcast(signed: Signed) {
        val verdicts = servers.every { it.text("/tx", signed.text) }.map { answer ->
            val error = answer.exceptionOrNull()
            val reason = (error as? HttpException)?.takeIf { it.code == 400 }?.let { REFUSAL.find(it.body)?.value }
            if (reason == null) error else if (Regex("already|known", RegexOption.IGNORE_CASE).containsMatchIn(reason)) null else RefusedException(reason.take(160))
        }
        // Servers can fall behind, so one that took it settles the matter.
        if (null !in verdicts) throw verdicts.find { it !is RefusedException } ?: verdicts.first()!!
    }

    override suspend fun outcome(hash: String, time: Long, expires: Long?): Outcome {
        val answers = servers.every { Ledger.one(it, hash) }
        answers.firstNotNullOfOrNull { a -> a.getOrNull()?.takeIf { it.confirmed } }?.let { return Outcome.Done(true, BigInteger.valueOf(it.fee)) }
        val unknown = answers.all { it.isSuccess && it.getOrNull() == null }
        return if (unknown && System.currentTimeMillis() > time + PATIENCE) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun history(owner: Address, custom: List<Token>): HistoryPage {
        val ledger = try { ledger(owner, 30_000) } catch (_: IOException) { return HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }
        var hidden = 0
        val items = ledger.newest().mapNotNull { t ->
            val mine = t.vout.filter { it.address in ledger.spots }
            val others = t.vout.filter { it.address.isNotEmpty() && it.address !in ledger.spots }
            val paid = t.vin.any { it.address in ledger.spots }
            val got = mine.sumOf { it.value }
            if (!paid && got < Selection.SMALLEST) { hidden++; return@mapNotNull null }
            val direction = if (!paid) Direction.IN else if (others.isNotEmpty()) Direction.OUT else Direction.SELF
            val other = when (direction) { Direction.OUT -> others.first().address; Direction.IN -> t.vin.find { it.address.isNotEmpty() }?.address; Direction.SELF -> null }
            HistoryItem(
                t.id, network.id, direction, other ?: mine.firstOrNull()?.address.orEmpty(), Holding.NATIVE, network.native.symbol, network.native.decimals, (if (direction == Direction.OUT) others.sumOf { it.value } else got).toString(),
                if (t.confirmed) t.status.time * 1000 else System.currentTimeMillis(), if (t.confirmed) Status.SUCCESS else Status.PENDING, if (paid) t.fee.toString() else null,
            )
        }
        return HistoryPage(items.take(200), hidden)
    }

    private companion object {
        /** The review is prepared again after this time, because fees move. */
        const val LIFETIME = 10 * 60_000L
        /** Nodes forget a transaction that waits this long. Before that, one that no server knows may still arrive. */
        const val PATIENCE = 14 * 24 * 3_600_000L
        /** For each speed: the number of blocks to aim for, and a floor in thousandths of a satoshi for each virtual byte. */
        val SPEEDS = mapOf(Speed.SLOW to (144 to 200L), Speed.NORMAL to (6 to 500L), Speed.FAST to (2 to 1000L))
        /** Above any fee that was ever needed. A server that asks for more is broken or dishonest. */
        const val MAX_RATE = 3_000_000
        /** What Bitcoin Core answers when it will not take a transaction. */
        val REFUSAL = Regex("-2[2567]\\b.*")
    }
}
