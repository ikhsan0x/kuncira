package org.kuncira.core.bitcoin

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.roundToLong
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.kuncira.core.HttpException
import org.kuncira.core.Server
import org.kuncira.core.child
import org.kuncira.core.json
import org.kuncira.core.text
import org.kuncira.core.whole

/** The parts of a transaction that the wallet uses. Its coins can be spent after [delay] blocks have recorded it. [size] is in virtual bytes, if the server says it. */
internal class Tx(val id: String, val inputs: List<Input>, val outputs: List<Party>, val fee: Long, val confirmed: Boolean, val height: Long, val time: Long, val delay: Int, val size: Long? = null) {
    class Party(val address: String, val value: Long)
    class Input(val txid: String, val vout: Long, val address: String)
}

/** What the wallet asks a block explorer. Servers speak one of two languages: Esplora, like mempool.space, or Blockbook. */
internal interface Explorer {
    /** The hash of the first block, which proves the network. */
    suspend fun genesis(): String
    /** The number of the newest block. */
    suspend fun height(): Long
    /** One transaction, or null when the server does not know it. */
    suspend fun one(id: String): Tx?
    /** The bytes of a transaction, in hexadecimal digits. */
    suspend fun raw(id: String): String
    /** Whether every address costs a question of its own. */
    val single: Boolean
    /** The transactions of these addresses. It can stop at a page with something already [known], because newer ones come first. */
    suspend fun collect(addresses: List<String>, known: (Tx) -> Boolean): List<Tx>
    /** The fee that gets a transaction into one of the next blocks, in the smallest unit for each virtual byte. */
    suspend fun rate(blocks: Int): Double
    suspend fun send(signed: String)

    companion object {
        /** The address of every Blockbook server ends with the version of its interface. */
        fun of(server: Server): Explorer = if (Regex("/v2/*$").containsMatchIn(server.url)) Blockbook(server) else Esplora(server)

        /** Servers give transactions in pages. An account beyond this is too large for free servers. */
        const val MOST_PAGES = 40
        const val PAGE = 25
        fun tooMany(): Nothing = throw IOException("This account has too many transactions for a free server")

        /** New coins rest for 100 blocks. Payments out of Litecoin's private side rest for 6, and are made beside its own output, whose address begins with ltc1g. */
        fun make(id: String?, inputs: List<Tx.Input>, outputs: List<Tx.Party>, fee: Long, confirmed: Boolean, height: Long, time: Long, new: Boolean, size: Long?): Tx {
            if (id == null || !Regex("[0-9a-f]{64}").matches(id)) throw IOException("The transaction makes no sense")
            return Tx(id, inputs, outputs, fee, confirmed, if (confirmed) height else 0, if (confirmed) time * 1000 else 0, if (new) 100 else if (outputs.firstOrNull()?.address.orEmpty().startsWith("ltc1g")) 6 else 1, size?.takeIf { it > 0 })
        }
        fun Tx.checked(id: String): Tx = also { if (it.id != id) throw IOException("The server shows another transaction") }
        /** Reads several addresses at a time, but not all at once, because free servers limit that. */
        suspend fun inTurn(addresses: List<String>, lanes: Int, read: suspend (String) -> Unit) {
            val waiting = ConcurrentLinkedQueue(addresses)
            coroutineScope { repeat(lanes) { launch { while (true) read(waiting.poll() ?: break) } } }
        }
        fun JsonObject.amount(key: String): Long = whole(key).let { if (it.bitLength() > 62) throw IOException("The transaction makes no sense") else it.toLong() }
        fun JsonObject.list(key: String): List<JsonObject> = (get(key) as? JsonArray ?: throw IOException("Expected a list")).map { it.jsonObject }
    }
}

private class Esplora(private val server: Server) : Explorer {
    private fun read(value: JsonElement): Tx {
        val t = value.jsonObject
        val status = t.child("status")
        fun party(o: JsonObject) = Tx.Party(o.text("scriptpubkey_address").orEmpty(), with(Explorer) { o.amount("value") })
        val (inputs, outputs) = with(Explorer) { t.list("vin") to t.list("vout").map(::party) }
        val confirmed = when (status.text("confirmed")) { "true" -> true; "false" -> false; else -> throw IOException("The transaction makes no sense") }
        return Explorer.make(
            t.text("txid"), inputs.map { Tx.Input(it.text("txid").orEmpty(), it.whole("vout").toLong(), party(it.child("prevout")).address) }, outputs, with(Explorer) { t.amount("fee") }, confirmed,
            status.whole("block_height").toLong(), status.whole("block_time").toLong(), inputs.any { it.text("is_coinbase") == "true" }, (t.whole("weight").toLong() + 3) / 4,
        )
    }
    private suspend fun page(path: String, body: String? = null): List<Tx> = json.parseToJsonElement(server.text(path, body)).jsonArray.map(::read)

    override suspend fun genesis() = server.text("/block-height/0").trim()
    override suspend fun height() = server.text("/blocks/tip/height").trim().toLong()
    override suspend fun one(id: String): Tx? = with(Explorer) { try { read(json.parseToJsonElement(server.text("/tx/$id"))).checked(id) } catch (e: HttpException) { if (e.code == 404) null else throw e } }
    override suspend fun raw(id: String) = server.text("/tx/$id/hex").trim()
    override val single get() = server.url in without

    override suspend fun collect(addresses: List<String>, known: (Tx) -> Boolean): List<Tx> {
        if (addresses.isEmpty()) return emptyList()
        if (server.url !in without) try {
            val found = LinkedHashMap<String, Tx>()
            repeat(Explorer.MOST_PAGES) {
                val last = found.keys.lastOrNull()
                val more = page("/addresses/txs" + if (last == null) "" else "?after_txid=$last", json.encodeToString(addresses))
                if (more.any { it.id in found }) throw IOException("The server repeats a page")
                more.associateByTo(found) { it.id }
                if (more.isEmpty() || more.any(known)) return found.values.toList()
            }
            Explorer.tooMany()
        } catch (e: HttpException) { if (e.code != 404 && e.code != 405) throw e; without += server.url }

        val found = ConcurrentHashMap<String, Tx>()
        Explorer.inTurn(addresses, 4) { address ->
            var list = page("/address/$address/txs")
            var pages = 0
            while (true) {
                for (t in list) found[t.id] = t
                val settled = list.filter { it.confirmed }
                if (settled.size < Explorer.PAGE || list.any(known)) break
                if (++pages > Explorer.MOST_PAGES) Explorer.tooMany()
                list = page("/address/$address/txs/chain/${settled.last().id}")
            }
        }
        return found.values.toList()
    }

    override suspend fun rate(blocks: Int): Double {
        fun JsonElement?.number() = (this as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: throw IOException("The fee could not be read")
        if (server.url !in simple) try {
            val estimates = json.parseToJsonElement(server.text("/fee-estimates")).jsonObject.mapKeys { it.key.toInt() }
            // The estimate for the nearest number of blocks that is not larger.
            return estimates[estimates.keys.filter { it <= blocks }.maxOrNull() ?: estimates.keys.minOrNull()].number()
        } catch (e: HttpException) { if (e.code != 404) throw e; simple += server.url }
        return json.parseToJsonElement(server.text("/v1/fees/recommended")).jsonObject[if (blocks <= 2) "fastestFee" else if (blocks <= 6) "hourFee" else "economyFee"].number()
    }
    override suspend fun send(signed: String) { val _ = server.text("/tx", signed) }

    private companion object {
        /** Servers that cannot answer for many addresses at once, and those that give their fees in another way. */
        val without: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val simple: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}

private class Blockbook(private val server: Server) : Explorer {
    /** These servers often allow only a few questions per second. They say so, and then the wallet waits. */
    private suspend fun ask(path: String, body: String? = null): JsonObject {
        repeat(20) { try { return json.parseToJsonElement(server.text(path, body)).jsonObject } catch (e: HttpException) { if (e.code != 429) throw e; delay(1100) } }
        throw IOException("The server is busy")
    }
    private fun read(t: JsonObject): Tx {
        // Outputs without an address have a description in its place.
        fun address(o: JsonObject) = ((o["addresses"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { Regex("[0-9A-Za-z]+").matches(it) }.orEmpty()
        val (inputs, outputs) = with(Explorer) { t.list("vin") to t.list("vout").mapIndexed { i, o -> if (o.whole("n").toLong() != i.toLong()) throw IOException("The transaction makes no sense"); Tx.Party(address(o), o.amount("value")) } }
        val confirmed = t.whole("confirmations").signum() > 0
        // Zeros are left out.
        return Explorer.make(
            t.text("txid"), inputs.map { Tx.Input(it.text("txid").orEmpty(), it.whole("vout").toLong(), address(it)) }, outputs, with(Explorer) { t.amount("fees") }, confirmed,
            if (confirmed) t.whole("blockHeight").toLong() else 0, if (confirmed) t.whole("blockTime").toLong() else 0, inputs.any { "coinbase" in it }, (if ("vsize" in t) t.whole("vsize") else t.whole("size")).toLong(),
        )
    }

    override suspend fun genesis() = ask("/block-index/0").text("blockHash").orEmpty()
    override suspend fun height() = ask("").child("blockbook").whole("bestHeight").toLong()
    override suspend fun one(id: String): Tx? = with(Explorer) { try { read(ask("/tx/$id")).checked(id) } catch (e: HttpException) { if (e.code in setOf(400, 404) && "not found" in e.body.lowercase()) null else throw e } }
    override suspend fun raw(id: String) = ask("/tx/$id").text("hex").orEmpty()
    override val single = true

    override suspend fun collect(addresses: List<String>, known: (Tx) -> Boolean): List<Tx> {
        val found = ConcurrentHashMap<String, Tx>()
        Explorer.inTurn(addresses, 3) { address ->
            val own = mutableSetOf<String>()
            var at = 1
            while (true) {
                val answer = ask("/address/$address?details=txs&pageSize=${Explorer.PAGE}&page=$at")
                val list = if ("transactions" in answer) with(Explorer) { answer.list("transactions") }.map(::read) else emptyList()
                for (t in list) { found[t.id] = t; own += t.id }
                if (list.any(known)) break
                if (at >= (answer.text("totalPages")?.toInt() ?: 1)) {
                    // Pages move when something new arrives while they are read.
                    if (own.size < answer.whole("txs").toInt()) throw IOException("The server left something out")
                    break
                }
                if (++at > Explorer.MOST_PAGES) Explorer.tooMany()
            }
        }
        return found.values.toList()
    }

    /** They answer in whole coins for a thousand bytes. */
    override suspend fun rate(blocks: Int): Double = (ask("/estimatefee/$blocks").text("result")?.toDoubleOrNull() ?: throw IOException("The fee could not be read")).times(1e8).roundToLong() / 1000.0
    override suspend fun send(signed: String) { val _ = ask("/sendtx/", signed) }
}
