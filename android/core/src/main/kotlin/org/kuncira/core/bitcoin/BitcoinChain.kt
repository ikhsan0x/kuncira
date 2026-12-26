package org.kuncira.core.bitcoin

import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.kuncira.core.Address
import org.kuncira.core.Chain
import org.kuncira.core.Details
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.SendOptions
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.Speed
import org.kuncira.core.Token

/** One network of Bitcoin's kind, through the interface of block explorers. */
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
        withoutMweb(Explorer.of(server).raw(txid)).also { if (parseTransaction(it).txid.toString() != txid) throw IOException("The server changed a transaction") }
    }.also { raws[txid] = it }

    private suspend fun rate(speed: Speed): Long = servers.talk { server ->
        val (blocks, floor) = coin.speeds.getValue(speed)
        val rate = Explorer.of(server).rate(blocks).takeIf { it > 0 && it * 1000 <= coin.most } ?: throw IOException("The fee could not be read")
        maxOf(ceil(rate * 1000).toLong(), floor)
    }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = coroutineScope {
        Compose.checkAmount(amount, holding.balance)
        val account = async { ledger(from, 5000) }
        val rate = async { rate(options.speed) }
        // A server may not know yet what this wallet sent a moment ago, and then its coins would look free.
        val ledger = account.await().let { known -> known.with(options.pending.filter { it !in known.txs }.map { id -> async { servers.every { Explorer.of(it).one(id) }.mapNotNull { it.getOrNull() } } }.awaitAll().flatten()) }
        Compose.transfer(coin, from, to, amount, rate.await(), ledger.coins(), ledger.next[1], ::earlier, flip)
    }

    override suspend fun broadcast(signed: Signed) = Compose.settle(servers.every { Explorer.of(it).send(signed.text) })

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        val answers = servers.every { Explorer.of(it).one(hash) }
        answers.firstNotNullOfOrNull { a -> a.getOrNull()?.takeIf { it.confirmed } }?.let { return Outcome.Done(true, BigInteger.valueOf(it.fee)) }
        val unknown = answers.all { it.isSuccess && it.getOrNull() == null }
        return if (unknown && System.currentTimeMillis() > time + Compose.PATIENCE) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? {
        val answers = servers.every { Explorer.of(it).one(hash) }
        val found = answers.mapNotNull { it.getOrNull() }
        if (answers.none { it.isSuccess }) throw answers.first().exceptionOrNull()!!
        return (found.find { it.confirmed } ?: found.firstOrNull())?.let { tx -> Compose.details(tx) { servers.talk { Explorer.of(it).height() } } }
    }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage {
        val ledger = try { ledger(owner, 30_000) } catch (_: IOException) { return HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }
        return Compose.history(coin, network, ledger.newest()) { it in ledger.spots }
    }
}
