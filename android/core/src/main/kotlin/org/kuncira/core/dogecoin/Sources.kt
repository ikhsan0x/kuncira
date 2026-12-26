package org.kuncira.core.dogecoin

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import kotlin.math.round
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.kuncira.core.HttpException
import org.kuncira.core.Server
import org.kuncira.core.bitcoin.Explorer
import org.kuncira.core.bitcoin.Tx
import org.kuncira.core.child
import org.kuncira.core.json
import org.kuncira.core.text
import org.kuncira.core.whole

/** A coin that nothing has spent. Without a [height], it waits for a block. */
internal class Unspent(val txid: String, val vout: Int, val value: Long, val height: Long?)

/** Dogecoin's free servers do not do everything alone. Readers show what an address has. */
internal interface Reader {
    /** What an address holds, with everything that waits for a block. */
    suspend fun balance(address: String): Long
    suspend fun coins(address: String): List<Unspent>
    /** One transaction, or null when the server does not know it. */
    suspend fun one(id: String): Tx?
    /** The newest transactions, without those that are [stored]. */
    suspend fun recent(address: String, stored: (String) -> Boolean): List<Tx>
}
/** Nodes know every transaction, and pass new ones on. */
internal interface Node {
    suspend fun genesis(): String
    suspend fun height(): Long
    /** The bytes of a transaction in hexadecimal digits, or null when the server does not know it. */
    suspend fun raw(id: String): String?
    /** In thousandths of the smallest unit for each byte. */
    suspend fun rate(blocks: Int): Double
    suspend fun send(signed: String)
}

internal object Sources {
    /** [code] is what SoChain calls the network. */
    fun reader(server: Server, code: String): Reader = both(server) ?: SoChain(server, code)
    fun node(server: Server): Node = both(server) ?: Core(server)
    private fun both(server: Server): Everything? = if ("//api.blockcypher.com/" in server.url) BlockCypher(server) else if (Regex("/v2/*$").containsMatchIn(server.url)) OwnServer(server) else null
}

/** Both kinds in one, for `both` above. */
private interface Everything : Reader, Node

private fun hash(text: String?): String = text?.takeIf { Regex("[0-9a-f]{64}").matches(it) } ?: throw IOException("The transaction makes no sense")
private fun JsonObject.items(key: String): List<JsonObject> = (get(key) as? JsonArray ?: throw IOException("Expected a list")).map { it.jsonObject }
/** An amount that must be there, because an empty answer would look like an empty account. */
private fun JsonObject.amount(key: String): Long = with(Explorer) { if (text(key) == null) throw IOException("Expected an amount") else amount(key) }
/** An amount in whole coins, such as "-12.50000000". */
private fun JsonObject.coins(key: String): Long {
    val text = text(key).orEmpty()
    if (!Regex("-?\\d{1,12}\\.\\d{8}").matches(text)) throw IOException("Expected an amount")
    return BigDecimal(text).movePointRight(8).longValueExact()
}
private suspend fun <T> orNull(vararg codes: Int, ask: suspend () -> T): T? = try { ask() } catch (e: HttpException) { if (e.code in codes) null else throw e }

/** SoChain takes 2,500 questions a day, and gives lists in pages of ten. */
private class SoChain(private val server: Server, private val code: String) : Reader {
    private suspend fun ask(what: String, rest: String) = json.parseToJsonElement(server.text("/$what/$code/$rest")).jsonObject.child("data")
    private fun read(t: JsonObject): Tx {
        val outputs = t.items("outputs").mapIndexed { i, o -> if (o.whole("index").toInt() != i) throw IOException("The transaction makes no sense"); Tx.Party(o.text("address").orEmpty(), o.coins("value")) }
        val confirmed = t.amount("confirmations") > 0
        val inputs = t.items("inputs").map { i -> i.child("previous_output").let { Tx.Input(it.text("hash").orEmpty(), it.whole("index").toLong(), i.text("address").orEmpty()) } }
        return Tx(hash(t.text("hash")), inputs, outputs, t.coins("fee"), confirmed, if (confirmed) t.amount("block_height") else 0, if (confirmed) t.amount("time") * 1000 else 0, 1)
    }

    override suspend fun one(id: String): Tx? = orNull(404) { read(ask("transaction", id)).also { if (it.id != id) throw IOException("The server shows another transaction") } }
    override suspend fun balance(address: String): Long = ask("balance", address).let { it.coins("confirmed") + it.coins("unconfirmed") }
    override suspend fun coins(address: String): List<Unspent> {
        val found = LinkedHashMap<String, Unspent>()
        for (page in 1..MOST_COINS) {
            val list = ask("unspent_outputs", "$address/$page").items("outputs")
            for (o in list) found["${o.text("hash")}:${o.text("index")}"] = Unspent(hash(o.text("hash")), o.amount("index").toInt(), o.coins("value"), if (o["block"] is JsonNull) null else o.amount("block"))
            if (list.size < PAGE) break
        }
        return found.values.toList()
    }
    override suspend fun recent(address: String, stored: (String) -> Boolean): List<Tx> {
        val fresh = LinkedHashSet<String>()
        for (page in 1..MOST_NEW) {
            val list = ask("transactions", "$address/$page").items("transactions").map { hash(it.text("hash")) }
            fresh += list.filterNot(stored)
            if (list.size < PAGE || list.any(stored)) break
        }
        val lanes = Semaphore(4)
        return coroutineScope { fresh.map { id -> async { lanes.withPermit { one(id) } } }.awaitAll() }.filterNotNull()
    }
    private companion object { const val PAGE = 10; const val MOST_COINS = 20; const val MOST_NEW = 5 }
}

/** BlockCypher does everything, but only for a hundred questions an hour. That is why it comes last. */
private class BlockCypher(private val server: Server) : Everything {
    private suspend fun ask(path: String) = json.parseToJsonElement(server.text(path)).jsonObject
    private fun address(o: JsonObject) = ((o["addresses"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content.orEmpty()
    private fun read(t: JsonObject): Tx {
        val confirmed = t.whole("confirmations").signum() > 0
        val inputs = t.items("inputs").map { Tx.Input(it.text("prev_hash").orEmpty(), it.text("output_index")?.toLong() ?: 0, address(it)) }
        val time = if (confirmed) Instant.parse(t.text("confirmed").orEmpty()).toEpochMilli() else 0
        return Tx(hash(t.text("hash")), inputs, t.items("outputs").map { Tx.Party(address(it), it.amount("value")) }, t.amount("fees"), confirmed, if (confirmed) t.amount("block_height") else 0, time, 1, (if ("vsize" in t) t.whole("vsize") else t.whole("size")).toLong().takeIf { it > 0 })
    }

    override suspend fun genesis() = ask("/blocks/0?limit=1").text("hash").orEmpty()
    override suspend fun height() = ask("").amount("height")
    override suspend fun balance(address: String) = ask("/addrs/$address/balance").amount("final_balance")
    override suspend fun coins(address: String): List<Unspent> {
        val answer = ask("/addrs/$address?unspentOnly=true&limit=2000")
        val known = listOf("txrefs", "unconfirmed_txrefs").flatMap { if (it in answer) answer.items(it) else emptyList() }
        return known.map { Unspent(hash(it.text("tx_hash")), it.amount("tx_output_n").toInt(), it.amount("value"), if (it.whole("confirmations").signum() > 0) it.amount("block_height") else null) }
    }
    override suspend fun one(id: String): Tx? = orNull(404) { read(ask("/txs/$id?limit=1000")) }
    override suspend fun recent(address: String, stored: (String) -> Boolean): List<Tx> = ask("/addrs/$address/full?limit=25&txlimit=1000").let { if ("txs" in it) it.items("txs") else emptyList() }.map(::read).filterNot { stored(it.id) }
    override suspend fun raw(id: String): String? = orNull(404) { ask("/txs/$id?limit=1&includeHex=true").text("hex").orEmpty() }
    override suspend fun rate(blocks: Int): Double = ask("").amount(if (blocks <= 2) "high_fee_per_kb" else if (blocks <= 5) "medium_fee_per_kb" else "low_fee_per_kb").toDouble()
    override suspend fun send(signed: String) {
        try { val _ = server.text("/txs/push", buildJsonObject { put("tx", signed) }.toString()) } catch (e: HttpException) {
            // It explains refusals in its own words.
            if (e.code != 400 && e.code != 409) throw e
            if ("already exists" in e.body) return
            throw if (Regex("validating|orphan|missing|double|spent", RegexOption.IGNORE_CASE).containsMatchIn(e.body)) HttpException(400, "-26: ${e.body}") else e
        }
    }
}

/** Dogecoin Core itself, which knows no addresses. */
private class Core(private val server: Server) : Node {
    private suspend fun call(method: String, vararg params: Any): JsonElement {
        val answer = json.parseToJsonElement(server.text("", buildJsonObject {
            put("jsonrpc", "1.0"); put("id", 1); put("method", method)
            put("params", buildJsonArray { for (p in params) add(if (p is Int) JsonPrimitive(p) else JsonPrimitive(p.toString())) })
        }.toString())).jsonObject
        (answer["error"] as? JsonObject)?.let { throw HttpException(400, "${it.text("code")}: ${it.text("message")}") }
        return answer["result"] ?: throw IOException("The answer makes no sense")
    }
    private suspend fun value(method: String, vararg params: Any) = (call(method, *params) as? JsonPrimitive)?.content ?: throw IOException("The answer makes no sense")

    override suspend fun genesis() = value("getblockhash", 0)
    override suspend fun height() = value("getblockcount").toLong()
    override suspend fun raw(id: String): String? = try { value("getrawtransaction", id) } catch (e: HttpException) { if (e.body.startsWith("-5:")) null else throw e }
    /** In whole coins for a thousand bytes, and below zero when it cannot tell yet. */
    override suspend fun rate(blocks: Int): Double = call("estimatesmartfee", blocks).jsonObject.text("feerate").orEmpty().toDouble().times(1e8).let(::round)
    override suspend fun send(signed: String) { val _ = call("sendrawtransaction", signed) }
}

/** A Blockbook server of the user's own, which has to do everything alone. */
private class OwnServer(private val server: Server) : Everything {
    private val explorer = Explorer.of(server)
    override suspend fun genesis() = explorer.genesis()
    override suspend fun height() = explorer.height()
    override suspend fun one(id: String) = explorer.one(id)
    override suspend fun raw(id: String) = explorer.one(id)?.let { explorer.raw(id) }
    override suspend fun rate(blocks: Int) = round(explorer.rate(blocks) * 1000)
    override suspend fun send(signed: String) = explorer.send(signed)
    override suspend fun balance(address: String) = json.parseToJsonElement(server.text("/address/$address?details=basic")).jsonObject.let { it.amount("balance") + (it.text("unconfirmedBalance") ?: "0").toLong() }
    override suspend fun coins(address: String) = json.parseToJsonElement(server.text("/utxo/$address")).jsonArray.map { it.jsonObject }.map { Unspent(hash(it.text("txid")), it.whole("vout").toInt(), it.amount("value"), if (it.whole("confirmations").signum() > 0) it.amount("height") else null) }
    override suspend fun recent(address: String, stored: (String) -> Boolean) = explorer.collect(listOf(address)) { stored(it.id) }.filterNot { stored(it.id) }
}
