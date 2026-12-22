package org.kuncira.core

import java.io.IOException
import java.math.BigInteger
import java.text.Normalizer

/** A coin on a network, with what the user has of it. A null [token] means the network's own coin. */
data class Holding(val network: Network, val token: Token?, val balance: BigInteger, val price: BigInteger?) {
    val symbol: String get() = token?.symbol ?: network.native.symbol
    val name: String get() = token?.name ?: network.native.name
    val decimals: Int get() = token?.decimals ?: 18
    val asset: String get() = token?.address ?: NATIVE
    val id: String get() = "${network.id}/$asset"
    /** Test coins have no value, whatever a price feed says. */
    fun cents(amount: BigInteger = balance): BigInteger? = if (price == null || network.testnet) null else Amount.toCents(amount, decimals, price)
    companion object { const val NATIVE = "native" }
}

class Balances(private val rpc: Rpc) {
    private val network get() = rpc.network

    suspend fun read(owner: Address, custom: List<Token>, now: Long = System.currentTimeMillis()): List<Holding> {
        val tokens = network.tokens + custom
        val feeds = (listOf(network.native.usdFeed) + tokens.map { it.usdFeed }).filterNotNull().distinctBy { it.address }
        val calls = buildList {
            add(Networks.multicall to Abi.selector("getEthBalance(address)") + Abi.word(owner))
            for (t in tokens) add(t.contract to Abi.selector("balanceOf(address)") + Abi.word(owner))
            for (f in feeds) add(Address.of(f.address.hexToBytes()) to Abi.selector("latestRoundData()"))
        }
        val answers = rpc.read(calls)
        val prices = feeds.indices.associate { i -> feeds[i].address to answers[1 + tokens.size + i]?.let { price(it, feeds[i], now) } }
        val native = answers[0]?.takeIf { it.size == 32 } ?: throw IOException("The balance could not be read")
        return listOf(Holding(network, null, Abi.number(native), network.native.usdFeed?.let { prices[it.address] })) + tokens.mapIndexed { i, token ->
            val answer = answers[1 + i]?.takeIf { it.size >= 32 }
            if (answer == null && !token.custom) throw IOException("${token.symbol} could not be read")
            Holding(network, token, answer?.let { Abi.number(it) } ?: BigInteger.ZERO, token.usdFeed?.let { prices[it.address] })
        }
    }

    private fun price(answer: ByteArray, feed: Feed, now: Long): BigInteger? {
        if (answer.size < 160) return null
        val value = Abi.signed(answer, 1)
        val age = now / 1000 - Abi.number(answer, 3).min(BigInteger.valueOf(Long.MAX_VALUE)).toLong()
        return value.takeIf { it.signum() > 0 && age < feed.maxAgeSeconds }
    }

    enum class Warning { NONE, KNOWN, IMPOSTOR }
    data class Found(val token: Token, val warning: Warning)

    /** Reads a token contract the user pasted. Names are untrusted text. */
    suspend fun lookup(address: Address): Found? {
        val answers = rpc.read(listOf("symbol()", "name()", "decimals()", "totalSupply()").map { address to Abi.selector(it) })
        val (symbol, name, decimals, supply) = answers
        if (symbol == null || symbol.isEmpty() || decimals?.size != 32 || supply?.size != 32) return null
        val places = Abi.number(decimals).takeIf { it <= BigInteger.valueOf(36) }?.toInt() ?: return null
        val short = runCatching { clean(Abi.text(symbol), 12) }.getOrDefault("").ifEmpty { return null }
        val long = runCatching { clean(Abi.text(name!!), 40) }.getOrDefault("").ifEmpty { short }
        val token = Token(short, long, places, address.text, null, custom = true)
        val taken = (network.tokens.map { it.symbol } + network.native.symbol + listOf("USDC", "USDT", "ETH")).map(::plain)
        return Found(token, when {
            network.tokens.any { it.address == address.text } -> Warning.KNOWN
            plain(short) in taken -> Warning.IMPOSTOR
            else -> Warning.NONE
        })
    }

    private fun clean(text: String, max: Int) = Normalizer.normalize(text, Normalizer.Form.NFKC).replace(Regex("[\\p{C}\\p{Zl}\\p{Zp}]"), "").trim().take(max)
    private fun plain(text: String) = text.uppercase().replace('₮', 'T').replace(Regex("[^A-Z0-9]"), "")
}
