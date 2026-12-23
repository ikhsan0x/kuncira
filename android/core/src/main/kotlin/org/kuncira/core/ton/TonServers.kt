package org.kuncira.core.ton

import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.kuncira.core.Http
import org.kuncira.core.HttpException
import org.kuncira.core.Network
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.child
import org.kuncira.core.hexToBytes
import org.kuncira.core.json
import org.kuncira.core.text
import org.kuncira.core.whole

/** [time] is the time of the newest block in seconds, if the server sends it along. */
internal class State(val active: Boolean, val balance: BigInteger, val code: Cell?, val data: Cell?, val time: Long? = null) {
    /** For the account of a wallet: the number of its next order. */
    val seqno: Long get() = data?.let { CellReader(it).num(32) } ?: 0
}
internal class Jetton(val name: String, val symbol: String, val decimals: Int, val code: Cell, val account: String?)

internal interface TonServer {
    suspend fun check(network: Network)
    suspend fun state(account: String): State
    suspend fun transactions(account: String, limit: Int, before: TonTx? = null): List<TonTx>
    /** Seconds since 1970, from the newest block. */
    suspend fun time(): Long
    suspend fun send(bag: String)
    /** What a token says about itself, and which account it gives to [owner]. Null when it is not a token. */
    suspend fun jetton(master: String, owner: String): Jetton?
    /** Whether the owner of an account asks for a memo, as exchanges do. Null when this server does not know. */
    suspend fun wantsMemo(account: String): Boolean? = null
}
private typealias Line = suspend (path: String, body: JsonObject?) -> JsonObject

private fun base(text: String) = readBag(Base64.getDecoder().decode(text))
private fun hex(text: String) = readBag(text.hexToBytes())
private fun JsonObject.cell(key: String, read: (String) -> Cell): Cell? = text(key)?.takeIf { it.isNotEmpty() }?.let(read)
private fun JsonElement?.list(): List<JsonElement> = this as? JsonArray ?: throw IOException("Expected a list")
private fun account(c: Cell?): String? = c?.let { runCatching { CellReader(it).address() }.getOrNull() }
private fun objectOf(vararg fields: Pair<String, JsonElement>) = JsonObject(mapOf(*fields))
private fun text(value: String) = JsonPrimitive(value)

/** The interface of toncenter.com, which many nodes offer. */
private class Toncenter(private val ask: Line) : TonServer {
    private suspend fun result(path: String, body: JsonObject? = null): JsonElement? {
        val answer = ask(path, body)
        if ((answer["ok"] as? JsonPrimitive)?.booleanOrNull != true) throw IOException(answer.text("error").orEmpty().take(160))
        return answer["result"]
    }
    private suspend fun fields(path: String, body: JsonObject? = null) = result(path, body) as? JsonObject ?: throw IOException("Expected fields")
    private suspend fun get(account: String) = fields("/getAddressInformation?address=$account")

    override suspend fun check(network: Network) { if (fields("/getMasterchainInfo").child("init").text("root_hash") != network.genesis) throw WrongNetworkException("Not ${network.name}") }
    override suspend fun state(account: String): State = get(account).run {
        val state = text("state")
        if (state != "active" && state != "uninitialized") throw IOException("The account is $state")
        State(state == "active", whole("balance"), cell("code", ::base), cell("data", ::base), whole("sync_utime").toLong())
    }
    override suspend fun transactions(account: String, limit: Int, before: TonTx?): List<TonTx> {
        val from = before?.let { "&lt=${it.lt}&hash=${it.hash}" }.orEmpty()
        return result("/getTransactions?address=$account&limit=${limit + if (before == null) 0 else 1}&archival=true$from").list().map { TonTx.read(base(it.jsonObject.text("data").orEmpty())) }.filter { it.hash != before?.hash }
    }
    override suspend fun time(): Long = get("0:" + "0".repeat(64)).whole("sync_utime").toLong()
    override suspend fun send(bag: String) { result("/sendBoc", objectOf("boc" to text(bag))) }
    override suspend fun jetton(master: String, owner: String): Jetton? {
        val data = try { fields("/getTokenData?address=$master") } catch (e: HttpException) { if (e.code in setOf(404, 409, 500, 503)) return null else throw e }
        if (data.text("contract_type") != "jetton_master") return null
        val about = data.child("jetton_content")
        val content = about.child("data")
        val symbol = content.text("symbol").orEmpty()
        if (about.text("type") != "onchain" || symbol.isEmpty()) throw IOException("This server does not know the name of the token")
        val slice = Base64.getEncoder().encodeToString(cell { address(owner) }.toBag())
        val run = fields("/runGetMethod", objectOf("address" to text(master), "method" to text("get_wallet_address"), "stack" to JsonArray(listOf(JsonArray(listOf(text("tvm.Slice"), text(slice)))))))
        val found = if (run.whole("exit_code").signum() != 0) null else ((run["stack"].list().firstOrNull() as? JsonArray)?.getOrNull(1) as? JsonObject)?.cell("bytes", ::base)
        return Jetton(content.text("name").orEmpty(), symbol, content.text("decimals")?.toIntOrNull() ?: 9, base(data.text("jetton_wallet_code").orEmpty()), account(found))
    }
}

/** The interface of tonapi.io. */
private class Tonapi(private val ask: Line) : TonServer {
    private suspend fun known(path: String): JsonObject? = try { ask(path, null) } catch (e: HttpException) { if (e.code == 404) null else throw e }
    private suspend fun head() = ask("/v2/blockchain/masterchain-head", null)
    private suspend fun call(account: String, method: String, args: String = "", place: Int = 0): Cell? {
        val r = ask("/v2/blockchain/accounts/$account/methods/$method$args", null)
        return if ((r["success"] as? JsonPrimitive)?.booleanOrNull != true || r.whole("exit_code").signum() != 0) null else (r["stack"].list().getOrNull(place) as? JsonObject)?.cell("cell", ::hex)
    }
    /** A whole number that can be negative. */
    private fun JsonObject.signed(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    override suspend fun check(network: Network) { if (head().signed("global_id")?.and(0xffffffffL) != network.chainId) throw WrongNetworkException("Not ${network.name}") }
    override suspend fun state(account: String): State = known("/v2/blockchain/accounts/$account")?.run {
        val state = text("status")
        if (state !in setOf("active", "uninit", "nonexist")) throw IOException("The account is $state")
        State(state == "active", whole("balance"), cell("code", ::hex), cell("data", ::hex))
    } ?: State(false, BigInteger.ZERO, null, null)
    override suspend fun transactions(account: String, limit: Int, before: TonTx?): List<TonTx> =
        ask("/v2/blockchain/accounts/$account/transactions?limit=$limit" + before?.let { "&before_lt=${it.lt}" }.orEmpty(), null)["transactions"].list().map { TonTx.read(hex(it.jsonObject.text("raw").orEmpty())) }
    override suspend fun time(): Long = head().whole("gen_utime").toLong()
    override suspend fun send(bag: String) { val _ = ask("/v2/blockchain/message", objectOf("boc" to text(bag))) }
    override suspend fun jetton(master: String, owner: String): Jetton? {
        val about = known("/v2/jettons/$master")?.child("metadata") ?: return null
        val code = call(master, "get_jetton_data", place = 4) ?: return null
        return Jetton(about.text("name").orEmpty(), about.text("symbol").orEmpty(), about.text("decimals")?.toIntOrNull() ?: 9, code, account(call(master, "get_wallet_address", "?args=$owner")))
    }
    override suspend fun wantsMemo(account: String): Boolean = (ask("/v2/accounts/$account", null)["memo_required"] as? JsonPrimitive)?.booleanOrNull == true
}

/**
 * The free servers of TON. They speak two languages, and each allows only about one question per second, so the questions wait in line.
 * The server that is free first gets the next one, and when it fails, another server does.
 */
internal class TonServers(private val network: Network, urls: List<String>, private val http: Http) {
    private inner class Connection(given: String) {
        private val url = given.trimEnd('/').removeSuffix("/jsonRPC")
        /** The moment when the next question may be asked. */
        @Volatile var free = 0L; private set
        private val line = Mutex()
        private val checking = Mutex()
        private var checked = false
        private val server: TonServer = URI(url).host.orEmpty().let { if (it == "tonapi.io" || it.endsWith(".tonapi.io")) Tonapi(::ask) else Toncenter(::ask) }

        private suspend fun ask(path: String, body: JsonObject?): JsonObject {
            val wait = line.withLock { val now = System.currentTimeMillis(); (free - now).also { free = maxOf(now, free) + http.gap } }
            if (wait > 0) delay(wait)
            // An answer with an error status is never read, because a limit can look like an empty account.
            val text = try { if (body == null) http.get(url + path, emptyMap(), strict = true) else http.post(url + path, body.toString(), strict = true) } catch (e: HttpException) {
                if (e.code == 429) free = maxOf(free, System.currentTimeMillis() + 3 * http.gap)
                throw e
            }
            // An empty answer to a message means that it was accepted.
            return json.parseToJsonElement(text.ifEmpty { "{}" }).jsonObject
        }
        suspend fun <T> use(work: suspend (TonServer) -> T): T = try {
            checking.withLock { if (!checked) { server.check(network); checked = true } }
            work(server)
        } catch (e: IllegalArgumentException) { throw IOException("The answer makes no sense", e) }
    }
    private val connections = urls.map(::Connection)

    suspend fun <T> ask(work: suspend (TonServer) -> T): T {
        var last: IOException? = null
        // A limit passes soon, so every server gets a second chance.
        repeat(2) {
            val now = System.currentTimeMillis()
            for (c in connections.sortedBy { maxOf(it.free, now) }) try { return c.use(work) } catch (e: IOException) { last = e }
            if ((last as? HttpException)?.code != 429) throw last ?: IOException("No server")
        }
        throw last ?: IOException("No server")
    }
    /** Does the same with every server, and gives what each one said. */
    suspend fun <T> every(work: suspend (TonServer) -> T): List<Result<T>> = coroutineScope { connections.map { async { try { Result.success(it.use(work)) } catch (e: IOException) { Result.failure(e) } } }.awaitAll() }
    /** Whether this account needs a memo. Only some servers know, so no answer means nothing. */
    suspend fun wantsMemo(account: String): Boolean {
        for (c in connections) try { return c.use { it.wantsMemo(account) } ?: continue } catch (_: IOException) { /* asks the next one */ }
        return false
    }
}
