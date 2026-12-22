package org.kuncira.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
data class Feed(val address: String, val description: String, val maxAgeSeconds: Long)

@Serializable
data class Token(val symbol: String, val name: String, val decimals: Int, val address: String, val usdFeed: Feed? = null, val custom: Boolean = false) {
    val contract: Address get() = Address.of(address.hexToBytes())
}

@Serializable
data class NativeCoin(val name: String, val symbol: String, val decimals: Int, val usdFeed: Feed? = null)

@Serializable
data class Explorer(val name: String, val address: String, val transaction: String)

@Serializable
data class Network(
    val id: String, val chainId: Long, val name: String, val testnet: Boolean, val native: NativeCoin, val rpc: List<String>, val explorer: Explorer,
    val l1FeeOracle: String? = null, val etherscanFree: Boolean = false, val tokens: List<Token>,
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
    val multicall: Address = Address.of(file.multicall3.hexToBytes())
    fun byId(id: String): Network? = all.find { it.id == id }
}
