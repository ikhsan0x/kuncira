package org.kuncira.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/**
 * Reads JSON that a website or an app wrote. It throws [IllegalArgumentException] when that is no JSON. The parser goes deeper into
 * itself with every bracket, so a text of nothing else could end this app.
 */
fun parseForeign(text: String): JsonElement {
    var (depth, quoted, escaped) = Triple(0, false, false)
    for (c in text) when {
        escaped -> escaped = false
        quoted -> if (c == '\\') escaped = true else if (c == '"') quoted = false
        c == '"' -> quoted = true
        c == '{' || c == '[' -> require(++depth <= 100) { "The data has too many parts" }
        c == '}' || c == ']' -> depth--
    }
    return json.parseToJsonElement(text)
}

/** Networks of one family share addresses, transactions and code. */
@Serializable
enum class Family {
    @SerialName("evm") EVM,
    @SerialName("tron") TRON,
    @SerialName("solana") SOLANA,
    @SerialName("bitcoin") BITCOIN,
    @SerialName("bitcoin-testnet") BITCOIN_TESTNET,
    @SerialName("litecoin") LITECOIN,
    @SerialName("dogecoin") DOGECOIN,
    @SerialName("dogecoin-testnet") DOGECOIN_TESTNET,
    @SerialName("xrp") XRP,
    @SerialName("xrp-testnet") XRP_TESTNET,
    @SerialName("sui") SUI,
    @SerialName("sui-testnet") SUI_TESTNET,
    @SerialName("ton") TON,
    @SerialName("ton-testnet") TON_TESTNET,
}

/** [network] names the EVM network on which the price feed of a coin from another family lives. */
@Serializable
data class Feed(val address: String, val description: String, val maxAgeSeconds: Long, val network: String? = null)

/** [program] is the Solana program that runs the token, when it is not the usual one. On TON, how the accounts of the token are made. */
@Serializable
data class Token(val symbol: String, val name: String, val decimals: Int, val address: String, val usdFeed: Feed? = null, val custom: Boolean = false, val program: String? = null)

@Serializable
data class NativeCoin(val name: String, val symbol: String, val decimals: Int, val usdFeed: Feed? = null)

@Serializable
data class Explorer(val name: String, val address: String, val transaction: String)

@Serializable
data class Network(
    val id: String, val family: Family, val chainId: Long, val name: String, val testnet: Boolean, val native: NativeCoin, val rpc: List<String>, val explorer: Explorer,
    val l1FeeOracle: String? = null, val etherscanFree: Boolean = false, val tokens: List<Token>,
    /** Lists the transfers of an address, for networks whose own servers cannot. */
    val history: List<String> = emptyList(),
    /** True when those servers keep only the last days. */
    val shortHistory: Boolean = false,
    /** True when the app stores what it has seen, so that every transaction is asked for only once. */
    val keepsHistory: Boolean = false,
    /** Seconds between two questions about a transaction that waits, when blocks are slow. */
    val pace: Long = 0,
    /** Seconds until a transfer is usually recorded, on networks without a choice of speeds. The app counts them down, and never relies on them. */
    val usual: Long? = null,
    /** The first block, which proves which network of Solana, Bitcoin, Litecoin, Dogecoin, Sui or TON a server is on. */
    val genesis: String? = null,
) {
    fun transactionUrl(hash: String) = explorer.transaction.replace("{hash}", hash)
    fun addressUrl(address: Address) = explorer.address.replace("{address}", address.text)
}

@Serializable
private data class NetworkFile(val multicall3: String, val networks: List<Network>)

/** The list shared with the web app, from shared/networks.json. */
object Networks {
    private val file: NetworkFile = json.decodeFromString(checkNotNull(Networks::class.java.getResource("/networks.json")).readText())
    val all: List<Network> get() = file.networks
    val multicall: String = file.multicall3
    fun byId(id: String): Network? = all.find { it.id == id }
}
