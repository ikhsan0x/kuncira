package org.kuncira.core.tron

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.kuncira.core.Address
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Servers
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.child
import org.kuncira.core.hexToBytes
import org.kuncira.core.text
import org.kuncira.core.whole

private val hash = Regex("[0-9a-f]{64}")
private fun fromHex(value: String?): Address? = runCatching { tronAddressFull(value!!.hexToBytes()) }.getOrNull()
private fun JsonObject.first(key: String): JsonObject? = (get(key) as? JsonArray)?.firstOrNull() as? JsonObject

/** Keeps only transfers of coins the wallet knows. Unknown tokens and tiny amounts are the usual vehicle for scams. */
internal fun readTronRows(network: Network, owner: Address, native: List<JsonObject>, transfers: List<JsonObject>, custom: List<Token>): HistoryPage {
    val tokens = (network.tokens + custom).associateBy { it.address }
    val items = mutableListOf<HistoryItem>()
    var hidden = 0
    fun add(id: String?, from: Address?, to: Address?, amount: BigInteger, time: BigInteger, asset: String, symbol: String, decimals: Int, status: Status, dust: BigInteger) {
        if (from == null || to == null || (from != owner && to != owner) || id == null || !hash.matches(id) || time.bitLength() > 62) return
        if (amount.signum() == 0 || (from != owner && amount < dust)) { hidden++; return }
        val direction = if (from == to) Direction.SELF else if (from == owner) Direction.OUT else Direction.IN
        items += HistoryItem(id, network.id, direction, (if (from == owner) to else from).text, asset, symbol, decimals, amount.toString(), time.toLong(), status)
    }
    for (row in native) try {
        val contract = row.child("raw_data").first("contract")
        if (contract?.text("type") != "TransferContract") continue // contract calls appear as token transfers
        val value = contract.child("parameter").child("value")
        val status = if (row.first("ret")?.text("contractRet") == "SUCCESS") Status.SUCCESS else Status.FAILED
        add(row.text("txID"), fromHex(value.text("owner_address")), fromHex(value.text("to_address")), value.whole("amount"), row.whole("block_timestamp"), Holding.NATIVE, network.native.symbol, network.native.decimals, status, BigInteger.valueOf(10_000))
    } catch (_: IOException) { /* a row that makes no sense is left out */ }
    for (row in transfers) try {
        if (row.text("type") != "Transfer") continue
        val token = tokens[row.child("token_info").text("address")]
        if (token == null) { hidden++; continue }
        val dust = if (token.custom) BigInteger.ONE else BigInteger.TEN.pow((token.decimals - 2).coerceAtLeast(0))
        add(row.text("transaction_id"), checkTron(row.text("from").orEmpty()).orNull, checkTron(row.text("to").orEmpty()).orNull, row.whole("value"), row.whole("block_timestamp"), token.address, token.symbol, token.decimals, Status.SUCCESS, dust)
    } catch (_: IOException) { /* a row that makes no sense is left out */ }
    return HistoryPage(items, hidden)
}

/** The list of transfers from TronGrid. Nodes themselves cannot list the transactions of an address. */
internal suspend fun readTronHistory(servers: Servers, network: Network, owner: Address, custom: List<Token>): HistoryPage {
    suspend fun get(path: String) = (servers.ask("/v1/accounts/${owner.text}/$path?limit=50")["data"] as? JsonArray ?: throw IOException("Expected a list")).filterIsInstance<JsonObject>()
    // Without an API key, the server pauses for five seconds after a few questions.
    suspend fun ask(path: String) = try { get(path) } catch (_: IOException) { delay(6000); get(path) }
    return try { readTronRows(network, owner, ask("transactions"), ask("transactions/trc20"), custom) } catch (_: IOException) { HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }
}
