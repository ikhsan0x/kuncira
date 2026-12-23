package org.kuncira.core.bitcoin

import java.io.IOException
import org.kuncira.core.Address
import org.kuncira.core.Server

/** A coin that can be spent. Coins from others are settled once they are in a block, or in enough of them. */
internal class Coins(val txid: String, val vout: Int, val value: Long, val spot: Spot, val settled: Boolean)

/** Everything known about one account, collected from the transactions of its addresses. It never changes: [update] makes a new one. */
internal class Ledger private constructor(
    val spots: Map<String, Spot>, val txs: Map<String, Tx>,
    /** How many addresses of each branch were asked about so far. */
    private val asked: List<Int>,
    /** The first address of each branch that was never used. */
    val next: List<Int>, val time: Long,
    /** The newest block, as far as it had to be asked for. */
    private val height: Long,
) {
    constructor() : this(emptyMap(), emptyMap(), listOf(0, 0), listOf(0, 0), Long.MIN_VALUE / 2, 0)

    /** Coins that no known transaction has spent. */
    fun coins(): List<Coins> {
        val spent = txs.values.flatMap { t -> t.inputs.map { it.txid to it.vout } }.toSet()
        return txs.values.flatMap { t -> t.outputs.mapIndexedNotNull { vout, o ->
            spots[o.address]?.takeIf { (t.id to vout.toLong()) !in spent }?.let { Coins(t.id, vout, o.value, it, if (t.confirmed) t.delay == 1 || height - t.height + 1 >= t.delay else t.inputs.all { i -> i.address in spots }) }
        } }
    }

    /** Newest first. In one block, a transaction that spends another one comes after it. */
    fun newest(): List<Tx> {
        val steps = mutableMapOf<String, Int>()
        fun step(t: Tx): Int = steps[t.id] ?: run {
            steps[t.id] = 0
            (t.inputs.mapNotNull { txs[it.txid] }.filter { it.height == t.height }.maxOfOrNull { step(it) + 1 } ?: 0).also { steps[t.id] = it }
        }
        return txs.values.sortedWith(compareByDescending<Tx> { if (it.confirmed) it.height else Long.MAX_VALUE }.thenByDescending(::step))
    }

    fun with(more: List<Tx>): Ledger = Ledger(spots, txs + more.associateBy { it.id }, asked, next, time, height)

    /** Brings the account up to date with one server. */
    suspend fun update(server: Server, coin: Coin, owner: Address): Ledger {
        val account = Account.of(coin, owner)
        val explorer = Explorer.of(server)
        val spots = spots.toMutableMap()
        val txs = LinkedHashMap(txs)
        val asked = asked.toIntArray()
        val next = next.toIntArray()
        fun list(to: List<Int>) = (0..1).flatMap { branch -> (asked[branch] until to[branch]).map { index -> account.address(Spot(branch, index)).also { spots[it] = Spot(branch, index) } } }
        fun keep(found: List<Tx>) {
            for (t in found) {
                txs[t.id] = t
                for (address in t.outputs.map { it.address } + t.inputs.map { it.address }) spots[address]?.let { if (it.index >= next[it.branch]) next[it.branch] = it.index + 1 }
            }
        }
        if (spots.isNotEmpty()) {
            val busy = if (explorer.single) likely() else null
            val found = explorer.collect(spots.keys.filter { busy == null || it in busy }) { this.txs[it.id]?.confirmed == true }
            keep(found)
            // One that waited for a block and is not in the list any more was replaced, or it is on a later page.
            val seen = found.map { it.id }.toSet()
            for (t in this.txs.values) if (!t.confirmed && t.id !in seen) { val now = explorer.one(t.id); if (now != null) txs[t.id] = now else txs.remove(t.id) }
        }
        while (true) {
            if (next.max() > MOST_ADDRESSES) throw IOException("This account has too many addresses for a free server")
            val goal = next.map { it + GAP }
            val fresh = list(goal)
            if (fresh.isEmpty()) break
            keep(explorer.collect(fresh) { false })
            for (branch in 0..1) asked[branch] = maxOf(asked[branch], goal[branch])
        }
        val made = Ledger(spots, txs, asked.toList(), next.toList(), System.currentTimeMillis(), height)
        return if (made.coins().any { !it.settled && txs.getValue(it.txid).confirmed }) Ledger(spots, txs, made.asked, made.next, made.time, explorer.height()) else made
    }

    /** With one question for each address, only those that are likely to change are asked about again. */
    private fun likely(): Set<String> {
        val full = coins().map { it.spot }.toSet()
        val moving = txs.values.filter { !it.confirmed }.flatMap { t -> t.inputs.map { it.address } + t.outputs.map { it.address } }.toSet()
        return spots.filter { (address, spot) -> spot.index in next[spot.branch] - 2..next[spot.branch] + 2 || spot in full || address in moving }.keys
    }

    companion object {
        /** Wallets look at this many unused addresses after the last used one, so that others find the same coins. */
        const val GAP = 20
        /** A server that claims every address was used would otherwise keep the wallet busy forever. */
        private const val MOST_ADDRESSES = 1000
    }
}
