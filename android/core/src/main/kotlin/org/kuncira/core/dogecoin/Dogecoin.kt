package org.kuncira.core.dogecoin

import fr.acinq.bitcoin.DeterministicWallet
import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Details
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.SendOptions
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.Speed
import org.kuncira.core.Token
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.bitcoin.Coin
import org.kuncira.core.bitcoin.Coins
import org.kuncira.core.bitcoin.Compose
import org.kuncira.core.bitcoin.DOGECOIN
import org.kuncira.core.bitcoin.DOGECOIN_TESTNET
import org.kuncira.core.bitcoin.Plan
import org.kuncira.core.bitcoin.Spot
import org.kuncira.core.bitcoin.addressOf
import org.kuncira.core.bitcoin.check
import org.kuncira.core.bitcoin.parseTransaction
import org.kuncira.core.hdNode
import org.kuncira.core.json
import org.kuncira.core.key
import org.kuncira.core.text

/** Dogecoin. Every account is one address, as in most wallets for this coin, because its free servers allow too few questions for more. */
internal class DogecoinKind(private val coin: Coin) : ChainKind {
    override val label = coin.label
    override val start = coin.start
    override val speeds = coin.speeds.mapValues { (it.value.first * coin.minutes).toInt() }

    override fun check(text: String): AddressCheck = coin.check(text)
    override fun scan(text: String): AddressCheck = coin.check(text.trim().replace(Regex("^(dogecoin|doge):", RegexOption.IGNORE_CASE), "").split('?', '&').first())

    /** The chain above the address, m/44'/type'/account'/0, which gives the key of an account as its number 0. */
    private fun node(seed: ByteArray, account: Int) = hdNode(seed, "m/44'/${coin.type}'/$account'/0")
    private fun DeterministicWallet.ExtendedPrivateKey.address(): Address {
        val hash = extendedPublicKey.derivePublicKey(0L).publicKey.hash160()
        return Address(coin.family, checkNotNull(coin.addressOf(byteArrayOf(0x76, 0xa9.toByte(), 20) + hash + byteArrayOf(0x88.toByte(), 0xac.toByte()))))
    }
    override fun addresses(seed: ByteArray, count: Int): List<Address> {
        val root = hdNode(seed, "m/44'/${coin.type}'")
        return List(count) { root.derivePrivateKey(DeterministicWallet.hardened(it.toLong())).derivePrivateKey(0L).address() }
    }
    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        val node = node(seed, account)
        check(node.address() == from) { "Another account" }
        return Plan.sign(coin, Plan.read(coin, from, unsigned)) { node.key(0) }
    }

    override fun open(network: Network, url: String?, http: Http): Chain = DogecoinChain(
        coin, network,
        // Their addresses name the network, or belong to a node that was checked.
        readers = Servers(http, url?.let(::listOf) ?: network.history) { _, _ -> },
        nodes = Servers(http, url?.let(::listOf) ?: network.rpc) { _, server -> if (Sources.node(server).genesis() != network.genesis) throw WrongNetworkException("Not ${network.name}") },
        own = url != null,
    )
}
internal val Dogecoin = DogecoinKind(DOGECOIN)
internal val DogecoinTestnet = DogecoinKind(DOGECOIN_TESTNET)

private class DogecoinChain(private val coin: Coin, private val network: Network, private val readers: Servers, private val nodes: Servers, private val own: Boolean, private val flip: () -> Boolean = SecureRandom()::nextBoolean) : Chain {
    private val code = if (network.testnet) "DOGETEST" else "DOGE"
    private val raws = ConcurrentHashMap<String, String>()

    override suspend fun check() = nodes.ready()
    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> {
        // Without a node, the balance can still be shown. A server of the user's own must be the right one.
        if (own) nodes.ready()
        return listOf(Holding(network, null, BigInteger.valueOf(readers.talk { Sources.reader(it, code).balance(owner.text) }), null))
    }
    override suspend fun lookup(contract: Address): FoundToken? = null

    /** A whole earlier transaction. Its hash proves that the server did not change it. */
    private suspend fun earlier(txid: String): String = raws[txid] ?: nodes.talk { server ->
        val raw = Sources.node(server).raw(txid) ?: throw IOException("The server does not know a transaction")
        raw.also { if (parseTransaction(it).txid.toString() != txid) throw IOException("The server changed a transaction") }
    }.also { raws[txid] = it }

    /** Without an answer, the least fee counts, which Dogecoin Core recommends anyway. */
    private suspend fun rate(speed: Speed): Long {
        val (blocks, floor) = coin.speeds.getValue(speed)
        val rate = try { nodes.talk { server -> Sources.node(server).rate(blocks).also { if (!it.isFinite() || it > coin.most) throw IOException("The fee could not be read") } } } catch (_: IOException) { 0.0 }
        return maxOf(ceil(rate).toLong(), floor)
    }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = coroutineScope {
        Compose.checkAmount(amount, holding.balance)
        val price = async { rate(options.speed) }
        val mine = readers.talk { Sources.reader(it, code).coins(from.text) }.associateBy { it.txid to it.vout }.toMutableMap()
        // A reader may not know yet what this wallet sent a moment ago, and then its coins would look free.
        val sent = options.pending.map { id -> async { readers.every { Sources.reader(it, code).one(id) }.firstNotNullOfOrNull { it.getOrNull() } } }.awaitAll().filterNotNull().associateBy { it.id }
        for (t in sent.values) t.outputs.forEachIndexed { vout, o -> if (o.address == from.text) mine.putIfAbsent(t.id to vout, Unspent(t.id, vout, o.value, if (t.confirmed) t.height else null)) }
        for (t in sent.values) for (i in t.inputs) mine.remove(i.txid to i.vout.toInt())
        // Coins from others are settled once they are in a block.
        suspend fun own(id: String) = (sent[id] ?: readers.talk { Sources.reader(it, code).one(id) })?.inputs?.all { it.address == from.text } ?: false
        val coins = mine.values.map { c -> async { c.height to Coins(c.txid, c.vout, c.value, Spot(0, 0), c.height != null || own(c.txid)) } }.awaitAll().toMutableList()
        val rate = price.await()
        while (true) {
            val prepared = Compose.transfer(coin, from, to, amount, rate, coins.map { it.second }, 0, ::earlier, flip)
            // New coins of a miner look like all others, until the transaction that made them is here.
            val made = json.parseToJsonElement(prepared.unsigned.decodeToString()).jsonObject.getValue("inputs").jsonArray.map { parseTransaction(it.jsonObject.text("from")!!) }.filter { it.txIn[0].outPoint.index == 0xffff_ffffL }.map { it.txid.toString() }
            val young = coins.filter { (_, c) -> c.settled && c.txid in made }
            if (young.isEmpty()) return@coroutineScope prepared
            val height = nodes.talk { Sources.node(it).height() }
            val resting = young.filter { (at, _) -> height - at!! + 1 < NEW }
            if (resting.isEmpty()) return@coroutineScope prepared
            for ((at, c) in resting) coins[coins.indexOfFirst { it.second === c }] = at to Coins(c.txid, c.vout, c.value, c.spot, false)
        }
        @Suppress("UNREACHABLE_CODE") error("Never")
    }

    override suspend fun broadcast(signed: Signed) = Compose.settle(nodes.every { Sources.node(it).send(signed.text) })

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        val found = readers.talk { Sources.reader(it, code).one(hash) }
        if (found != null && found.confirmed) return Outcome.Done(true, BigInteger.valueOf(found.fee))
        if (found != null || System.currentTimeMillis() < time + Compose.PATIENCE) return Outcome.Pending
        val answers = readers.every { Sources.reader(it, code).one(hash) } + nodes.every { Sources.node(it).raw(hash) }
        return if (answers.all { it.isSuccess && it.getOrNull() == null }) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? =
        readers.talk { Sources.reader(it, code).one(hash) }?.let { tx -> Compose.details(tx) { nodes.talk { Sources.node(it).height() } } }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage =
        try { Compose.history(coin, network, readers.talk { Sources.reader(it, code).recent(owner.text, stored) }) { it == owner.text } } catch (_: IOException) { HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }

    /** New coins rest for this many blocks. */
    private companion object { const val NEW = 240L }
}
