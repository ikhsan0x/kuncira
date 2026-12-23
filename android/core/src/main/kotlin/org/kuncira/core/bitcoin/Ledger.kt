package org.kuncira.core.bitcoin

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.kuncira.core.Address
import org.kuncira.core.HttpException
import org.kuncira.core.Server
import org.kuncira.core.json

/** The parts of a transaction that the wallet uses, as block explorers write them. */
@Serializable
internal data class Tx(@SerialName("txid") val id: String, val vin: List<Input>, val vout: List<Party>, val fee: Long, val status: Status) {
    @Serializable
    data class Party(@SerialName("scriptpubkey_address") val address: String = "", val value: Long)
    @Serializable
    data class Input(val txid: String, val vout: Int, val prevout: Party? = null) { val address: String get() = prevout?.address.orEmpty() }
    @Serializable
    data class Status(val confirmed: Boolean, @SerialName("block_height") val height: Long = 0, @SerialName("block_time") val time: Long = 0)

    val confirmed: Boolean get() = status.confirmed
    fun checked(): Tx = also { if (!Regex("[0-9a-f]{64}").matches(id) || fee < 0 || vout.any { it.value < 0 }) throw IOException("The transaction makes no sense") }
}

/** A coin that can be spent. Coins from others are settled once they are in a block. */
internal class Coins(val txid: String, val vout: Int, val value: Long, val spot: Spot, val settled: Boolean)

/** Everything known about one account, collected from the transactions of its addresses. It never changes: [update] makes a new one. */
internal class Ledger private constructor(
    val spots: Map<String, Spot>, val txs: Map<String, Tx>,
    /** How many addresses of each branch were asked about so far. */
    private val asked: List<Int>,
    /** The first address of each branch that was never used. */
    val next: List<Int>, val time: Long,
) {
    constructor() : this(emptyMap(), emptyMap(), listOf(0, 0), listOf(0, 0), Long.MIN_VALUE / 2)

    /** Coins that no known transaction has spent. */
    fun coins(): List<Coins> {
        val spent = txs.values.flatMap { t -> t.vin.map { it.txid to it.vout } }.toSet()
        return txs.values.flatMap { t -> t.vout.mapIndexedNotNull { vout, o ->
            spots[o.address]?.takeIf { (t.id to vout) !in spent }?.let { Coins(t.id, vout, o.value, it, t.confirmed || t.vin.all { i -> i.address in spots }) }
        } }
    }

    /** Newest first. In one block, a transaction that spends another one comes after it. */
    fun newest(): List<Tx> {
        val steps = mutableMapOf<String, Int>()
        fun step(t: Tx): Int = steps[t.id] ?: run {
            steps[t.id] = 0
            (t.vin.mapNotNull { txs[it.txid] }.filter { it.status.height == t.status.height }.maxOfOrNull { step(it) + 1 } ?: 0).also { steps[t.id] = it }
        }
        return txs.values.sortedWith(compareByDescending<Tx> { if (it.confirmed) it.status.height else Long.MAX_VALUE }.thenByDescending(::step))
    }

    fun with(more: List<Tx>): Ledger = Ledger(spots, txs + more.associateBy { it.id }, asked, next, time)

    /** Brings the account up to date with one server. */
    suspend fun update(server: Server, coin: Coin, owner: Address): Ledger {
        val account = Account.of(coin, owner)
        val spots = spots.toMutableMap()
        val txs = LinkedHashMap(txs)
        val asked = asked.toIntArray()
        val next = next.toIntArray()
        fun list(to: List<Int>) = (0..1).flatMap { branch -> (asked[branch] until to[branch]).map { index -> account.address(Spot(branch, index)).also { spots[it] = Spot(branch, index) } } }
        fun keep(found: List<Tx>) {
            for (t in found) {
                txs[t.id] = t
                for (address in t.vout.map { it.address } + t.vin.map { it.address }) spots[address]?.let { if (it.index >= next[it.branch]) next[it.branch] = it.index + 1 }
            }
        }
        if (spots.isNotEmpty()) {
            val busy = if (server.url in single) likely() else null
            val found = collect(server, spots.keys.filter { busy == null || it in busy }) { this.txs[it.id]?.confirmed == true }
            keep(found)
            // One that waited for a block and is not in the list any more was replaced, or it is on a later page.
            val seen = found.map { it.id }.toSet()
            for (t in this.txs.values) if (!t.confirmed && t.id !in seen) { val now = one(server, t.id); if (now != null) txs[t.id] = now else txs.remove(t.id) }
        }
        while (true) {
            if (next.max() > MOST_ADDRESSES) throw IOException("This account has too many addresses for a free server")
            val goal = next.map { it + GAP }
            val fresh = list(goal)
            if (fresh.isEmpty()) break
            keep(collect(server, fresh) { false })
            for (branch in 0..1) asked[branch] = maxOf(asked[branch], goal[branch])
        }
        return Ledger(spots, txs, asked.toList(), next.toList(), System.currentTimeMillis())
    }

    /** With one question for each address, only those that are likely to change are asked about again. */
    private fun likely(): Set<String> {
        val full = coins().map { it.spot }.toSet()
        val moving = txs.values.filter { !it.confirmed }.flatMap { t -> t.vin.map { it.address } + t.vout.map { it.address } }.toSet()
        return spots.filter { (address, spot) -> spot.index in next[spot.branch] - 2..next[spot.branch] + 2 || spot in full || address in moving }.keys
    }

    companion object {
        /** Wallets look at this many unused addresses after the last used one, so that others find the same coins. */
        const val GAP = 20
        /** Servers give transactions in pages. An account beyond this is too large for free servers. */
        private const val MOST_PAGES = 40
        /** A server that claims every address was used would otherwise keep the wallet busy forever. */
        private const val MOST_ADDRESSES = 1000
        /** Servers that cannot answer for many addresses at once. */
        private val single: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private suspend fun page(server: Server, path: String, body: String? = null): List<Tx> = json.decodeFromString<List<Tx>>(server.text(path, body)).onEach { it.checked() }

        /** One transaction, or null when the server does not know it. */
        suspend fun one(server: Server, id: String): Tx? = try { json.decodeFromString<Tx>(server.text("/tx/$id")).checked().takeIf { it.id == id } } catch (e: HttpException) { if (e.code == 404) null else throw e }

        private fun tooMany(): Nothing = throw IOException("This account has too many transactions for a free server")

        /** The transactions of these addresses, newest first. It stops at the first page that ends with something already [known]. */
        private suspend fun collect(server: Server, addresses: List<String>, known: (Tx) -> Boolean): List<Tx> {
            if (addresses.isEmpty()) return emptyList()
            if (server.url !in single) try {
                val found = LinkedHashMap<String, Tx>()
                repeat(MOST_PAGES) {
                    val last = found.keys.lastOrNull()
                    val more = page(server, "/addresses/txs" + if (last == null) "" else "?after_txid=$last", json.encodeToString(addresses))
                    if (more.any { it.id in found }) throw IOException("The server repeats a page")
                    more.associateByTo(found) { it.id }
                    if (more.isEmpty() || more.any(known)) return found.values.toList()
                }
                tooMany()
            } catch (e: HttpException) { if (e.code != 404 && e.code != 405) throw e; single += server.url }

            val found = ConcurrentHashMap<String, Tx>()
            val waiting = ConcurrentLinkedQueue(addresses)
            coroutineScope { repeat(4) { launch {
                while (true) {
                    val address = waiting.poll() ?: break
                    var list = page(server, "/address/$address/txs")
                    var pages = 0
                    while (true) {
                        for (t in list) found[t.id] = t
                        val settled = list.filter { it.confirmed }
                        if (settled.size < 25 || list.any(known)) break
                        if (++pages > MOST_PAGES) tooMany()
                        list = page(server, "/address/$address/txs/chain/${settled.last().id}")
                    }
                }
            } } }
            return found.values.toList()
        }
    }
}
