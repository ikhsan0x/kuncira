package org.kuncira.core.evm

import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.kuncira.core.Address
import org.kuncira.core.Call
import org.kuncira.core.CallException
import org.kuncira.core.HttpException
import org.kuncira.core.Networks
import org.kuncira.core.Permission
import org.kuncira.core.PermitKind
import org.kuncira.core.hexToBytes
import org.kuncira.core.keccak256
import org.kuncira.core.toHex
import org.kuncira.core.toUnsigned
import org.kuncira.core.toWord

// Tries a call of a contract out on the servers, before anybody signs it. What comes out is measured: the balances and permissions
// are read before and after the call, in the same trial. Nothing that the app or the contract says about itself is used.

/** The same contract on every network. An app that has permission from it can take tokens, as if the token had given it. */
val PERMIT2: Address = evmAddress("0x000000000022d473030f116ddee9f6b43ac78ba3")
val UNLIMITED: BigInteger = BigInteger.TWO.pow(256) - BigInteger.ONE
private const val MOST_WATCHED = 60
/** Reading needs a sender, but it does not matter who. */
private const val NOBODY = "0x0000000000000000000000000000000000000001"
/** Fixed, so that a call which burns gas can never starve what is read after it. */
private val READ_GAS = BigInteger.valueOf(1_000_000)
/**
 * Code that passes a question on to the address in its first 20 bytes, with STATICCALL, so that the answer can leave no trace.
 * Otherwise a contract could take a note when somebody looks at a balance before the call, and pay only then.
 */
private const val READER = "0x601436038060146000376000600082600060003560601c5afa3d600060003e6026573d6000fd5b3d6000f3"

internal enum class ThingKind { TOKEN, NFT, MULTI }
/** A token, one NFT, or one of the things that a contract keeps by number. */
internal data class Thing(val kind: ThingKind, val asset: Address, val id: BigInteger? = null)
/** Where a permission can be read. */
internal data class Place(val kind: PermitKind, val asset: Address, val spender: Address, val id: BigInteger? = null)
internal data class Watched(val things: List<Thing> = emptyList(), val permissions: List<Place> = emptyList()) {
    operator fun plus(other: Watched) = Watched((things + other.things).distinct(), (permissions + other.permissions).distinct())
    val names: Set<Any> get() = things.toSet<Any>() + permissions
}
/** What a permission allows [before] and after the call. */
internal data class Allowed(val before: BigInteger, val amount: BigInteger, val until: Long? = null)
/** What one trial measured. A thing of zero did not change. */
internal data class Trial(val coin: BigInteger, val things: List<BigInteger>, val permissions: List<Allowed>)

private fun fail(problem: CallException.Problem): Nothing = throw CallException(problem)

// --- logs ---

internal class Log(val address: Address, val topics: List<ByteArray>, val data: ByteArray)
private fun topic(signature: String) = keccak256(signature.encodeToByteArray()).toHex()
private val TRANSFER = topic("Transfer(address,address,uint256)")
private val APPROVAL = topic("Approval(address,address,uint256)")
private val APPROVAL_FOR_ALL = topic("ApprovalForAll(address,address,bool)")
private val TRANSFER_SINGLE = topic("TransferSingle(address,address,address,uint256,uint256)")
private val TRANSFER_BATCH = topic("TransferBatch(address,address,address,uint256[],uint256[])")
private val PERMIT2_APPROVAL = topic("Approval(address,address,address,uint160,uint48)")
private val PERMIT2_PERMIT = topic("Permit(address,address,address,uint160,uint48,uint48)")
/** The names that a log of a transfer or permission can have. */
private val STANDARD = setOf(TRANSFER, APPROVAL, APPROVAL_FOR_ALL, TRANSFER_SINGLE, TRANSFER_BATCH, PERMIT2_APPROVAL, PERMIT2_PERMIT)

/** Everything of the owner that these logs mention. They only say where to look, not what happened. */
internal fun mentioned(owner: Address, logs: List<Log>): Watched {
    val things = mutableListOf<Thing>()
    val permissions = mutableListOf<Place>()
    for (log in logs) if (!read(owner, log, things, permissions)) {
        // Some old collections write their own form of these. What cannot be read is not shown, so it is not signed either.
        val all = (log.topics + log.data).joinToString("") { it.toHex().drop(2) }
        if (log.topics.firstOrNull()?.toHex() in STANDARD && owner.text.drop(2).lowercase() in all) fail(CallException.Problem.UNCLEAR)
    }
    return Watched(things.distinct(), permissions.distinct())
}

/** False when the log is something else, or in a form that is not known. */
private fun read(owner: Address, log: Log, things: MutableList<Thing>, permissions: MutableList<Place>): Boolean {
    val (asset, topics, data) = Triple(log.address, log.topics, log.data)
    fun who(i: Int): Address? = topics[i].takeIf { it.size == 32 && it.take(12).all { b -> b == 0.toByte() } }?.let { evmAddress(it.copyOfRange(12, 32)) }
    fun number(i: Int) = Abi.number(data, i)
    val name = topics.firstOrNull()?.toHex() ?: return false
    if (asset == PERMIT2 && (name == PERMIT2_APPROVAL || name == PERMIT2_PERMIT)) {
        if (topics.size != 4 || data.size != if (name == PERMIT2_PERMIT) 96 else 64) return false
        val (from, token, spender) = listOf(who(1) ?: return false, who(2) ?: return false, who(3) ?: return false)
        if (from == owner) permissions += Place(PermitKind.PERMIT2, token, spender)
        return true
    }
    when (name) {
        TRANSFER, APPROVAL -> {
            // NFTs use the same names, but the number of the NFT is a topic.
            val nft = topics.size == 4 && data.isEmpty()
            if (!nft && (topics.size != 3 || data.size != 32)) return false
            val (from, to) = (who(1) ?: return false) to (who(2) ?: return false)
            val id = if (nft) topics[3].toUnsigned() else null
            if (name == TRANSFER) { if (from == owner || to == owner) things += Thing(if (nft) ThingKind.NFT else ThingKind.TOKEN, asset, id) }
            else if (from == owner) permissions += Place(if (nft) PermitKind.NFT else PermitKind.TOKEN, asset, to, id)
        }
        APPROVAL_FOR_ALL -> {
            if (topics.size != 3 || data.size != 32) return false
            val (from, to) = (who(1) ?: return false) to (who(2) ?: return false)
            if (from == owner) permissions += Place(PermitKind.ALL, asset, to)
        }
        TRANSFER_SINGLE, TRANSFER_BATCH -> {
            if (topics.size != 4) return false
            val (from, to) = (who(2) ?: return false) to (who(3) ?: return false)
            val ids = try { if (name == TRANSFER_BATCH) Abi.numbers(data, 0).also { Abi.numbers(data, 1) } else if (data.size == 64) listOf(number(0)) else return false } catch (_: IllegalArgumentException) { return false } catch (_: ArithmeticException) { return false }
            if (from == owner || to == owner) things += ids.map { Thing(ThingKind.MULTI, asset, it) }
        }
        else -> return false
    }
    return true
}

// --- reading balances and permissions ---

private fun Place.question(owner: Address): Pair<Address, ByteArray> = when (kind) {
    PermitKind.PERMIT2 -> PERMIT2 to Abi.selector("allowance(address,address,address)") + Abi.word(owner) + Abi.word(asset) + Abi.word(spender)
    PermitKind.NFT -> asset to Abi.selector("getApproved(uint256)") + (id ?: BigInteger.ZERO).toWord()
    PermitKind.ALL -> asset to Abi.selector("isApprovedForAll(address,address)") + Abi.word(owner) + Abi.word(spender)
    PermitKind.TOKEN, PermitKind.ONCE -> asset to Abi.selector("allowance(address,address)") + Abi.word(owner) + Abi.word(spender)
}
private fun Thing.question(owner: Address): Pair<Address, ByteArray> = asset to when (kind) {
    ThingKind.NFT -> Abi.selector("ownerOf(uint256)") + (id ?: BigInteger.ZERO).toWord()
    ThingKind.MULTI -> Abi.selector("balanceOf(address,uint256)") + Abi.word(owner) + (id ?: BigInteger.ZERO).toWord()
    ThingKind.TOKEN -> Abi.selector("balanceOf(address)") + Abi.word(owner)
}
/** What the first words of the answer to a question about a permission allow now, and until when. */
private fun Place.allows(words: List<BigInteger>, now: Long = System.currentTimeMillis()): Pair<BigInteger, Long?> {
    val word = words.getOrNull(0) ?: BigInteger.ZERO
    return when (kind) {
        PermitKind.PERMIT2 -> (words.getOrNull(1) ?: BigInteger.ZERO).let { until -> if (until * BigInteger.valueOf(1000) > BigInteger.valueOf(now)) word to until.min(BigInteger.valueOf(Long.MAX_VALUE)).toLong() else BigInteger.ZERO to null }
        PermitKind.NFT -> (if (word.signum() != 0 && word == spender.bytes.toUnsigned()) BigInteger.ONE else BigInteger.ZERO) to null
        else -> word to null
    }
}
private fun words(data: ByteArray): List<BigInteger> = List(data.size / 32) { Abi.number(data, it) }

/** What each permission allows now, for the list of them. One that its contract no longer knows allows nothing. */
internal suspend fun Rpc.permissions(owner: Address, list: List<Permission>): List<BigInteger> {
    if (list.isEmpty()) return emptyList()
    val places = list.map { Place(it.kind, it.asset, it.spender, it.id) }
    return read(places.map { it.question(owner) }).mapIndexed { i, answer -> answer?.let { places[i].allows(words(it)).first } ?: BigInteger.ZERO }
}

// --- trials ---

/** What a contract sees as the random number of a block. Trials would say zero, and a contract could tell them from the real thing by that. */
private suspend fun Rpc.chance(): Map<String, String> {
    val block = call("eth_getBlockByNumber", JsonPrimitive("latest"), JsonPrimitive(false)) as? JsonObject ?: return emptyMap()
    fun field(name: String) = (block[name] as? JsonPrimitive)?.takeIf { it.isString }
    // Networks without proof of stake show the difficulty in its place. Servers do not agree on which of the two a trial takes it from.
    val difficulty = field("difficulty")?.let(Rpc::quantity)?.takeIf { it.signum() > 0 }
    if (difficulty != null) return mapOf("prevRandao" to difficulty.toWord().toHex(), "difficulty" to Rpc.hex(difficulty).content)
    return field("mixHash")?.let { mapOf("prevRandao" to it.content) }.orEmpty()
}

private class Result(val worked: Boolean, val answer: ByteArray, val gasUsed: BigInteger, val logs: List<Log>) {
    /** The numbers in the answer of a read. Null when the contract has none, like for an NFT that does not exist. */
    val words: List<BigInteger>? get() = if (worked && answer.size >= 32) words(answer) else null
}

/** [reader] is where the code for reading stands during this trial, and only then. */
private suspend fun Rpc.simulate(calls: List<JsonObject>, chance: Map<String, String>, baseFee: BigInteger = BigInteger.ZERO, reader: String? = null): List<Result> {
    val state = buildJsonObject {
        putJsonArray("blockStateCalls") { add(buildJsonObject {
            putJsonObject("blockOverrides") { chance.forEach { (k, v) -> put(k, v) }; if (baseFee.signum() > 0) put("baseFeePerGas", Rpc.hex(baseFee)) }
            if (reader != null) putJsonObject("stateOverrides") { putJsonObject(reader) { put("code", READER) } }
            put("calls", JsonArray(calls))
        }) }
    }
    val blocks = call("eth_simulateV1", state, JsonPrimitive("latest"))
    val results = try {
        ((blocks as? JsonArray)?.firstOrNull() as? JsonObject)?.get("calls")?.jsonArray?.map { it.jsonObject.let { r ->
            Result(r["status"]?.jsonPrimitive?.contentOrNull == "0x1", r.hex("returnData"), Rpc.quantity(r.getValue("gasUsed")), (r["logs"] as? JsonArray).orEmpty().map { l -> l.jsonObject.let { log -> Log(evmAddress(log.hex("address")), log.getValue("topics").jsonArray.map { it.jsonPrimitive.content.hexToBytes() }, log.hex("data")) } })
        } }
    } catch (e: IllegalArgumentException) { throw IOException("The answer makes no sense", e) } catch (e: NoSuchElementException) { throw IOException("The answer makes no sense", e) }
    if (results?.size != calls.size) throw IOException("The server did not try everything")
    return results
}
private fun JsonObject.hex(name: String): ByteArray = getValue(name).jsonPrimitive.content.hexToBytes()

internal class Price(val gas: BigInteger, val maxFeePerGas: BigInteger, val tip: BigInteger)
private fun Call.sent(from: Address, gas: BigInteger, price: Price? = null) = buildJsonObject {
    put("from", from.text); put("to", to.text); put("value", Rpc.hex(value)); put("data", data.toString()); put("gas", Rpc.hex(gas))
    if (price != null) { put("maxFeePerGas", Rpc.hex(price.maxFeePerGas)); put("maxPriorityFeePerGas", Rpc.hex(price.tip)) }
}

/** [least] and [most] are what the call itself can have moved, because servers do not agree on whether a trial pays the fee. */
private class Measured(val trial: Trial, val least: BigInteger, val most: BigInteger, val seen: Watched)
private val random = SecureRandom()

/** One trial with everything measured. It pays the fee unless it is [free]. A contract could notice a free trial, and behave only there. */
private suspend fun Rpc.measure(call: Call, from: Address, watched: Watched, price: Price, chance: Map<String, String>, free: Boolean): Measured {
    // Nobody can know this address beforehand, or a contract could look whether there is something.
    val reader = ByteArray(20).also(random::nextBytes).toHex()
    fun read(question: Pair<Address, ByteArray>) = buildJsonObject { put("from", NOBODY); put("to", reader); put("data", question.first.text.lowercase() + question.second.toHex().drop(2)); put("gas", Rpc.hex(READ_GAS)) }
    val reads = listOf(read(evmAddress(Networks.multicall) to Abi.selector("getEthBalance(address)") + Abi.word(from))) + watched.things.map { read(it.question(from)) } + watched.permissions.map { read(it.question(from)) }
    val base = if (free) BigInteger.ZERO else (price.maxFeePerGas - price.tip) * BigInteger.TEN / BigInteger.valueOf(12)
    val all = simulate(reads + call.sent(from, price.gas, price.takeUnless { free }) + reads, chance, base, reader)
    val middle = all[reads.size]
    if (!middle.worked) fail(CallException.Problem.REJECTED)
    val before = all.take(reads.size).map { it.words }
    val after = all.drop(reads.size + 1).map { it.words }
    // A contract could break its answers only when a trial is real, so this must never pass as a problem of the server.
    fun both(a: List<BigInteger>?, b: List<BigInteger>?): BigInteger { if ((a == null) != (b == null)) fail(CallException.Problem.UNCLEAR); return (b?.first() ?: BigInteger.ZERO) - (a?.first() ?: BigInteger.ZERO) }
    if (before[0] == null || after[0] == null) throw IOException("The balance could not be read")
    val coin = both(before[0], after[0])
    val me = from.bytes.toUnsigned()
    val trial = Trial(
        coin + if (free) BigInteger.ZERO else middle.gasUsed * (base + price.tip),
        watched.things.mapIndexed { i, t ->
            val (a, b) = before[1 + i] to after[1 + i]
            fun has(words: List<BigInteger>?) = if (words?.first() == me) BigInteger.ONE else BigInteger.ZERO
            if (t.kind == ThingKind.NFT) has(b) - has(a) else both(a, b)
        },
        watched.permissions.mapIndexed { i, p ->
            val (a, b) = before[1 + watched.things.size + i] to after[1 + watched.things.size + i]
            if (p.kind != PermitKind.NFT) both(a, b)
            p.allows(b.orEmpty()).let { (amount, until) -> Allowed(p.allows(a.orEmpty()).first, amount, until) }
        },
    )
    return Measured(trial, coin, coin + if (free) BigInteger.ZERO else price.gas * price.maxFeePerGas, mentioned(from, middle.logs))
}

/**
 * Joins trials into the one that costs the user the most. All of them have to agree on what comes, what goes and who gets
 * permission. If they do not, then a server is dishonest, or the contract behaves differently when it is watched.
 */
internal fun worst(trials: List<Trial>): Trial {
    val first = trials.firstOrNull() ?: fail(CallException.Problem.UNTRIED)
    fun differs(): Nothing = fail(CallException.Problem.DIFFERS)
    fun least(values: List<BigInteger>): BigInteger { if (values.map { it.signum() }.distinct().size > 1) differs(); return values.min() }
    if (trials.any { it.things.size != first.things.size || it.permissions.size != first.permissions.size }) differs()
    return Trial(
        least(trials.map { it.coin }), first.things.indices.map { i -> least(trials.map { it.things[i] }) },
        first.permissions.indices.map { i ->
            val all = trials.map { it.permissions[i] }
            if (all.map { it.amount.signum() > 0 }.distinct().size > 1) differs()
            Allowed(all.minOf { it.before }, all.maxOf { it.amount }, all.mapNotNull { it.until }.maxOrNull())
        },
    )
}

private suspend fun <T> attempt(work: suspend () -> T): kotlin.Result<T> = try { kotlin.Result.success(work()) } catch (e: CancellationException) { throw e } catch (e: Exception) { kotlin.Result.failure(e) }
private fun Throwable.reason() = if (this is HttpException) body else message.orEmpty()
private fun Throwable.cannot() = (this is ServerException && code == -32601) || Regex("does not exist|not (available|found|supported)|unsupported", RegexOption.IGNORE_CASE).containsMatchIn(reason())
/**
 * Monad cannot charge a fee in a trial, and says so before the contract runs. Every other failure counts, because a contract
 * could cause it on purpose, for example with an answer that is too long for the server.
 */
private fun Throwable.noFee() = Regex("insufficient (balance|funds)", RegexOption.IGNORE_CASE).containsMatchIn(reason())

/** Tries the call on every server, twice on each: once for free, and once with the real fee. What is in [look] is measured in any case. */
internal suspend fun Rpc.tryOut(call: Call, from: Address, price: Price, look: Watched): Pair<Watched, Trial> = coroutineScope {
    class Look(val server: Rpc, val chance: Map<String, String>, val result: Result, val seen: Watched)
    val looks = each.map { server -> async { attempt { server.chance().let { chance -> Triple(server, chance, server.simulate(listOf(call.sent(from, price.gas)), chance).first()) } } } }.awaitAll()
    val answers = looks.mapNotNull { it.getOrNull() }
    if (answers.isEmpty()) throw looks.firstNotNullOfOrNull { l -> l.exceptionOrNull()?.takeUnless { it.cannot() } } ?: CallException(CallException.Problem.UNTRIED)
    if (answers.any { !it.third.worked }) fail(CallException.Problem.REJECTED)
    val able = answers.map { (server, chance, result) -> Look(server, chance, result, mentioned(from, result.logs)) }
    val watched = able.fold(look) { all, l -> all + l.seen }
    if (watched.things.size + watched.permissions.size > MOST_WATCHED + look.things.size) fail(CallException.Problem.UNCLEAR)
    val trials = able.map { l -> async {
        val (free, paid) = listOf(true, false).map { free -> async { attempt { l.server.measure(call, from, watched, price, l.chance, free) } } }.awaitAll()
        val a = free.getOrThrow()
        val b = paid.getOrElse { e -> if (e.noFee()) null else throw if (e is CallException) CallException(CallException.Problem.DIFFERS, e) else e }
        // The look had nothing before it. Where the logs name something else than there, the contract has noticed the reads or the fee.
        if (listOfNotNull(a, b).any { it.seen.names != l.seen.names }) fail(CallException.Problem.DIFFERS)
        listOfNotNull(a.trial, b?.trial?.let { if (a.trial.coin in b.least..b.most) it.copy(coin = a.trial.coin) else it })
    } }.awaitAll().flatten()
    watched to worst(trials)
}
