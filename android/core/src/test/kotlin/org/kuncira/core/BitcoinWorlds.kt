package org.kuncira.core

import java.io.File
import java.math.BigInteger
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assume.assumeTrue

internal fun vectors(name: String): JsonObject = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/$name.json").readText()).jsonObject
internal fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
internal fun JsonObject.num(key: String) = getValue(key).jsonPrimitive.long
internal fun JsonObject.list(key: String) = getValue(key).jsonArray.map { it.jsonObject }.also { check(it.isNotEmpty()) }
internal fun sat(n: Long): BigInteger = BigInteger.valueOf(n)

/** A wallet, a node and two servers for the tests of Bitcoin and of the networks that work like it. The node is web/e2e/bitcoin.ts. */
abstract class BitcoinWorlds(private val id: String) {
    companion object {
        private val processes = ConcurrentHashMap<String, Pair<Process, Int>>()
        @AfterClass @JvmStatic fun stop() { for ((process) in processes.values) { process.outputStream.close(); process.waitFor() }; processes.clear() }
    }
    private val nodePort: Int? by lazy {
        val web = File(System.getProperty("kuncira.shared"), "../web")
        if (!File(web, "node_modules/bitcoinjs-lib").exists()) null
        else processes.getOrPut(id) { ProcessBuilder("node", "e2e/bitcoin-server.ts", id).directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().let { it to it.inputStream.bufferedReader().readLine().toInt() } }.second
    }
    internal val network = Networks.byId(id)!!
    internal val kind = network.family.kind

    protected fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$nodePort/test/$action?" + p.joinToString("&") { "${it.first}=${it.second}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    private val servers = mutableListOf<MockWebServer>()
    @After fun close() { servers.forEach { it.close() }; forgetAccounts() }

    /**
     * A new wallet, an empty node and two servers in front of it. [change] can replace any answer of the server with that number, to play a
     * dishonest or broken one. The servers named in [books] speak like Blockbook.
     */
    internal inner class World(books: Set<Int> = emptySet(), var change: (Int, String, String) -> Pair<Int, String>? = { _, _, _ -> null }) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        val http = Http()
        private val hosts: List<String>
        private val urls: List<String>
        var chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", nodePort != null)
            test("reset")
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(network.family) }
            mine = a; other = b
            hosts = List(2) { n -> MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val (target, body) = request.target to request.body?.utf8()?.takeIf { request.method == "POST" }
                        val (code, text) = try { 200 to runBlocking { http.run { if (body == null) get("http://127.0.0.1:$nodePort$target", emptyMap(), true) else send("http://127.0.0.1:$nodePort$target", body) } } } catch (e: HttpException) { e.code to e.body }
                        val (shown, answer) = change(n, target.substringBefore('?').removePrefix("/api/v2"), text) ?: (code to text)
                        return MockResponse(code = shown, body = answer)
                    }
                }
                start()
                servers += this
            }.url("/").toString() }
            urls = hosts.mapIndexed { n, host -> if (n in books) "${host}api/v2" else host }
            chain = network.copy(rpc = urls).open()
        }
        /** The same node, where other servers speak like Blockbook. */
        fun through(books: Set<Int>): Chain = network.copy(rpc = hosts.mapIndexed { n, host -> if (n in books) "${host}api/v2" else host }).open()
        /** Forgets what was read, as after opening the wallet again. */
        fun again() { chain = network.copy(rpc = urls).open() }
        fun at(index: Int, who: Address = mine) = kind.receive(who, index)
        fun fund(index: Int, amount: Long, confirmed: Boolean = true, payer: String = "other") = test("fund", "address" to at(index).text, "amount" to amount, "confirmed" to confirmed, "payer" to payer)
        fun held(address: Address) = test("balance", "address" to address.text).toLong()
        suspend fun balance() = chain.holdings(mine, emptyList()).single().balance.toLong()
        suspend fun prepare(amount: Long? = 50_000, to: Address = at(0, other), options: SendOptions = SendOptions()): Prepared = chain.holdings(mine, emptyList()).single().let { chain.prepare(mine, to, it, it, amount?.let(::sat), options) }
        suspend fun send(prepared: Prepared): String = Keys.sign(phrase, 0, mine, prepared.unsigned).also { chain.broadcast(it) }.hash
    }
}
