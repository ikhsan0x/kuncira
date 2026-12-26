package org.kuncira.core.dapp

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.kuncira.core.json

// The websites that the browser opens, and what their pages may read through the wallet.

/** An app on the start page. [logo] names a picture, where its owner allows one. */
@Serializable
data class Dapp(val name: String, val url: String, val logo: String? = null) {
    val host: String get() = checkNotNull(hostOf(url))
}
@Serializable
data class DappGroup(val id: String, val apps: List<Dapp>)
@Serializable
private data class DappFile(val checked: String, val groups: List<DappGroup>)

/** The list from shared/dapps.json. docs/dapps.md says how an app gets there. */
object Dapps {
    private val file: DappFile = json.decodeFromString(checkNotNull(Dapps::class.java.getResource("/dapps.json")).readText())
    val groups: List<DappGroup> get() = file.groups
    val all: List<Dapp> = file.groups.flatMap { it.apps }
    /** The day on which every address was looked up, as year-month-day. */
    val checked: String get() = file.checked
    /** Only the very same host counts. A name in front of it can belong to somebody else. */
    fun at(host: String?): Dapp? = all.find { it.host == host }
}

/** What the browser calls the website of a page, or null for anything but an encrypted one. */
fun originOf(url: String): String? = url.toHttpUrlOrNull()?.takeIf { it.isHttps }?.let { "https://${hostOf(url)}" }

private val NAME = Regex("([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+(xn--[a-z0-9-]+|[a-z]{2,63})")
/** The address that somebody typed, always encrypted, or null when it is none. There is no search engine that could learn what was meant. */
fun readAddress(text: String): String? {
    val typed = text.trim()
    if (typed.isEmpty() || typed.length > 2000 || typed.any { it.isWhitespace() }) return null
    val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://").find(typed)?.groupValues?.get(1)?.lowercase()
    if (scheme != null && scheme != "https" && scheme != "http") return null
    val url: HttpUrl = "https://${if (scheme == null) typed else typed.substringAfter("://")}".toHttpUrlOrNull() ?: return null
    // With a name in front of an @, an address can look like that of another site.
    return url.takeIf { it.username.isEmpty() && it.password.isEmpty() && NAME.matches(it.host) }?.toString()
}

/** What a connected page can ask the servers of a network. Nothing here changes anything. */
val READS = setOf(
    "eth_blockNumber", "eth_call", "eth_estimateGas", "eth_feeHistory", "eth_gasPrice", "eth_getBalance", "eth_getBlockByHash", "eth_getBlockByNumber", "eth_getCode",
    "eth_getLogs", "eth_getStorageAt", "eth_getTransactionByHash", "eth_getTransactionCount", "eth_getTransactionReceipt", "eth_maxPriorityFeePerGas",
)
/** What needs the user's yes, and is read by [readRequest]. */
val SIGNS = setOf("personal_sign", "eth_sendTransaction", "eth_signTypedData_v4", "wallet_sendCalls")
