package org.kuncira.wallet

import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.ServerSocket
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.kuncira.core.Address
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.Phrase
import org.kuncira.core.evm.Rpc
import org.kuncira.core.open
import org.kuncira.core.Chain
import org.kuncira.core.Family
import org.kuncira.core.Keys
import org.kuncira.core.hexToBytes
import org.kuncira.core.keccak256
import org.kuncira.core.toHex

fun evmAddress(phrase: List<String>, account: Int = 0): Address = Keys.addresses(phrase, account + 1)[account].getValue(Family.EVM)

/** One local chain per network, with stand-ins for the contracts the wallet reads, as in web/e2e/chains.ts. */
object Chains {
    val ETH: BigInteger = BigInteger.TEN.pow(18)
    private val prices = mapOf("ETH / USD" to "3150", "USDC / USD" to "1", "USDT / USD" to "1", "BNB / USD" to "600", "MATIC / USD" to "0.5", "TRX / USD" to "0.28", "SOL / USD" to "200", "BTC / USD" to "100000", "LTC / USD" to "80", "DOGE / USD" to "0.05", "XRP / USD" to "2", "SUI / USD" to "3", "TON / USD" to "2", "AVAX / USD" to "6", "HYPE / USD" to "60", "XPL / USD" to "0.02", "MON / USD" to "0.02")
    private val evm = Networks.all.filter { it.family == Family.EVM }
    private val fixtures = File(System.getProperty("kuncira.shared"), "../web/e2e/fixtures")
    private fun code(name: String) = File(fixtures, "$name.hex").readText().trim()

    private val ports: Map<String, Int> by lazy {
        val anvil = System.getProperty("kuncira.anvil").orEmpty()
        assumeTrue("anvil is not installed", File(anvil).canExecute())
        val free = List(evm.size) { ServerSocket(0) }.also { all -> all.forEach { it.close() } }.map { it.localPort }
        val running = evm.mapIndexed { i, n -> ProcessBuilder(anvil, "--port", "${free[i]}", "--chain-id", "${n.chainId}", "--silent", "--accounts", "1").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null"))).start() }
        Runtime.getRuntime().addShutdownHook(Thread { running.forEach { it.destroy() } })
        evm.mapIndexed { i, n -> n.id to free[i] }.toMap()
    }
    private val direct by lazy { evm.associate { it.id to Rpc(it, "http://127.0.0.1:${ports[it.id]}") } }
    private fun set(id: String, method: String, vararg params: String) = runBlocking { direct.getValue(id).call(method, *params.map(::JsonPrimitive).toTypedArray()) }
    private fun word(n: BigInteger) = "0x" + n.toString(16).padStart(64, '0')
    private fun word(n: Long) = word(BigInteger.valueOf(n))
    private fun text(s: String) = s.encodeToByteArray().let { (it.copyOf(31) + (it.size * 2).toByte()).toHex() }
    private fun slot(owner: Address) = keccak256((owner.text.drop(2).padStart(64, '0') + word(3).drop(2)).hexToBytes()).toHex()

    fun placeToken(id: String, address: String, symbol: String, name: String, decimals: Int) {
        set(id, "anvil_setCode", address, code("weth9"))
        for ((i, v) in listOf(text(name), text(symbol), word(decimals.toLong())).withIndex()) set(id, "anvil_setStorageAt", address, word(i.toLong()), v)
    }
    /** Puts one of the contracts from web/e2e/fixtures somewhere that nobody has used. */
    fun placeContract(id: String, name: String): Address = evmAddress(Phrase.create(12)).also { set(id, "anvil_setCode", it.text, code(name)) }
    fun ask(id: String, method: String, params: JsonArray) = runBlocking { direct.getValue(id).call(method, *params.toTypedArray()) }
    fun setNative(id: String, owner: Address, amount: BigInteger) = set(id, "anvil_setBalance", owner.text, "0x" + amount.toString(16))
    fun setToken(id: String, token: String, owner: Address, amount: Long) = set(id, "anvil_setStorageAt", token, slot(owner), word(amount))
    fun nativeBalance(id: String, owner: Address): BigInteger = runBlocking { direct.getValue(id).quantity("eth_getBalance", JsonPrimitive(owner.text), JsonPrimitive("latest")) }

    val ready: Unit by lazy {
        val feeds = Networks.all.flatMap { n -> (listOf(n.native.usdFeed) + n.tokens.map { it.usdFeed }).filterNotNull().map { (it.network ?: n.id) to it } }
        for (n in evm) {
            for (i in 0..100) try { set(n.id, "eth_chainId"); break } catch (e: IOException) { if (i == 100) throw e; Thread.sleep(50) }
            set(n.id, "anvil_setCode", Networks.multicall, code("multicall3"))
            set(n.id, "evm_mine")
            n.l1FeeOracle?.let { set(n.id, "anvil_setCode", it, "0x7f${word(2_000_000_000).drop(2)}60005260206000f3") }
            for (t in n.tokens) placeToken(n.id, t.address, t.symbol, t.name, t.decimals)
            for ((home, f) in feeds) if (home == n.id) {
                val price = word(prices.getValue(f.description).toBigDecimal().movePointRight(8).toBigIntegerExact())
                set(n.id, "anvil_setCode", f.address, "0x7f${price.drop(2)}602052426060526001600052600160805260a06000f3")
            }
        }
    }

    /** Sends the app's requests to the local chains, and fails like a real server when told to. */
    class Traffic {
        val down = mutableSetOf<String>()
        val hosts = mutableSetOf<String>()
        var hideReceipts = false
        /** Networks that carry out a transfer and never say so. */
        val silent = mutableSetOf<String>()
        var etherscan: ((Map<String, String>) -> String)? = null
        val tron = TronNode()
        val solana = SolanaNode()
        val bitcoin = BitcoinNode("bitcoin")
        val litecoin = BitcoinNode("litecoin")
        val dogecoin = BitcoinNode("dogecoin")
        val xrp = BitcoinNode("xrp")
        val sui = BitcoinNode("sui")
        val ton = TonNode()
        /** What was asked, by network, to see who learns the address. */
        val asked = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        /** One host can serve a network and its test network, so the longest address counts. */
        private val byAddress = Networks.all.flatMap { n -> (n.rpc + n.history).map { URI(it).run { host + path.trimEnd('/') } to n } }.sortedByDescending { it.first.length }

        private fun Interceptor.Chain.answer(text: String, code: Int = 200) = Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(code).message("OK").body(text.toResponseBody("application/json".toMediaType())).build()
        val http = Http(OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            synchronized(hosts) { hosts += url.host }
            etherscan?.takeIf { url.host == "api.etherscan.io" }?.let { return@addInterceptor chain.answer(it(url.queryParameterNames.associateWith { name -> url.queryParameter(name).orEmpty() })) }
            val (base, network) = byAddress.find { (url.host + url.encodedPath).startsWith(it.first) } ?: ("" to null)
            val id = network?.id
            if (network == null || id in down) throw IOException("${url.host} is not reachable")
            val body = okio.Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
            val path = (url.host + url.encodedPath).removePrefix(base) + url.encodedQuery?.let { "?$it" }.orEmpty()
            asked += network.id to if (network.native.symbol in setOf("BTC", "LTC") || network.native.symbol == "DOGE") path else body
            if (network.native.symbol == "SUI") return@addInterceptor chain.answer(sui.answer(if (network.testnet) "/testnet" else "/", body).second)
            if (network.native.symbol == "XRP") return@addInterceptor chain.answer(xrp.answer(if (network.testnet) "/testnet" else "/", body).second)
            if (network.native.symbol == "DOGE") return@addInterceptor dogecoin.answer("/host/${url.host}${url.encodedPath}" + url.encodedQuery?.let { "?$it" }.orEmpty(), body.takeIf { chain.request().method == "POST" }).let { (code, text) -> chain.answer(text, code) }
            if (network.native.symbol == "LTC") return@addInterceptor litecoin.answer((if (base.endsWith("/v2")) "/api/v2" else "") + path, body.takeIf { chain.request().method == "POST" }).let { (code, text) -> chain.answer(text, code) }
            if (network.native.symbol == "BTC") return@addInterceptor bitcoin.answer((if (network.testnet) "/testnet4" else "") + path, body.takeIf { chain.request().method == "POST" }).let { (code, text) -> chain.answer(text, code) }
            if (network.native.symbol == "TON") return@addInterceptor ton.answer("${network.id}/${url.host}", path, body.takeIf { it.isNotEmpty() }).let { (code, text) -> chain.answer(text, code) }
            if (network.family == Family.SOLANA) return@addInterceptor chain.answer(solana.answer(network, body))
            if (network.family == Family.TRON) return@addInterceptor chain.answer(tron.answer(network, url.encodedPath, body))
            if (hideReceipts && "eth_getTransactionReceipt" in body) return@addInterceptor chain.answer("""{"jsonrpc":"2.0","id":1,"result":null}""")
            if (id in silent && Regex("eth_getTransaction(ByHash|Receipt)") in body) throw IOException("${url.host} is not reachable")
            val answer = chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${ports[id]}".toHttpUrl()).build())
            if (id in silent && "eth_sendRawTransaction" in body) { answer.close(); throw IOException("the answer of ${url.host} got lost") }
            answer
        }.build(), gap = 0)
        fun connect(network: Network, custom: String?): Chain = network.open(custom, http)
    }
}
