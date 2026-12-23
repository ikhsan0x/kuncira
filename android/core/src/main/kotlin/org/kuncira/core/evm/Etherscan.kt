package org.kuncira.core.evm

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.kuncira.core.Address
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.json

/** Full history from Etherscan, with the user's own API key. Off by default, because Etherscan then sees the address. */
class Etherscan(private val http: Http = Http(), private val url: String = "https://api.etherscan.io/v2/api") {
    private class Refused(val problem: HistoryProblem) : Exception()

    suspend fun page(network: Network, owner: Address, apiKey: String, custom: List<Token>): HistoryPage {
        val native = try { ask(network, "txlist", owner, apiKey) } catch (e: Refused) { return HistoryPage(emptyList(), 0, e.problem) }
        return try { read(network, owner, native, ask(network, "tokentx", owner, apiKey), custom) } catch (e: Refused) { read(network, owner, native, emptyList(), custom).copy(problem = e.problem) }
    }

    private suspend fun ask(network: Network, action: String, owner: Address, apiKey: String): List<JsonObject> {
        val body = try {
            json.parseToJsonElement(http.get(url, mapOf("chainid" to "${network.chainId}", "module" to "account", "action" to action, "address" to owner.text, "page" to "1", "offset" to "50", "sort" to "desc", "apikey" to apiKey))).jsonObject
        } catch (_: IOException) { throw Refused(HistoryProblem.OFFLINE) } catch (_: IllegalArgumentException) { throw Refused(HistoryProblem.OFFLINE) }
        (body["result"] as? JsonArray)?.let { return it.filterIsInstance<JsonObject>() }
        val reason = "${body["message"]} ${body["result"]}".lowercase()
        throw Refused(when {
            "not supported for this chain" in reason || "upgrade your api plan" in reason -> HistoryProblem.PLAN
            "invalid api key" in reason || "missing" in reason -> HistoryProblem.KEY
            "rate limit" in reason || "max calls" in reason -> HistoryProblem.LIMIT
            else -> HistoryProblem.OFFLINE
        })
    }

    companion object {
        private val number = Regex("[0-9]{1,78}")
        private val hash = Regex("0x[0-9a-fA-F]{64}")
        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

        /** Keeps only transfers of coins the wallet knows. Unknown tokens and empty transfers are the usual vehicle for scams. */
        fun read(network: Network, owner: Address, native: List<JsonObject>, transfers: List<JsonObject>, custom: List<Token>): HistoryPage {
            val known = (network.tokens + custom).associateBy { it.address.lowercase() }
            val items = mutableListOf<HistoryItem>()
            var hidden = 0
            fun add(row: JsonObject, asset: String, symbol: String, decimals: Int, status: Status) {
                val from = checkEvm(row.text("from").lowercase()).orNull ?: return
                val to = checkEvm(row.text("to").lowercase()).orNull ?: return
                val (id, amount, time) = listOf(row.text("hash"), row.text("value"), row.text("timeStamp"))
                if (!hash.matches(id) || !number.matches(amount) || time.toLongOrNull() == null || (from != owner && to != owner)) return
                if (amount.all { it == '0' } && status == Status.SUCCESS) { hidden++; return }
                val direction = if (from == to) Direction.SELF else if (from == owner) Direction.OUT else Direction.IN
                items += HistoryItem(id, network.id, direction, (if (from == owner) to else from).text, asset, symbol, decimals, amount, time.toLong() * 1000, status)
            }
            for (row in native) {
                if (row.text("input").ifEmpty { "0x" } != "0x" && row.text("value") == "0") continue // contract calls appear as token transfers
                add(row, Holding.NATIVE, network.native.symbol, network.native.decimals, if (row.text("isError") == "1") Status.FAILED else Status.SUCCESS)
            }
            for (row in transfers) known[row.text("contractAddress").lowercase()].let { if (it == null) hidden++ else add(row, it.address, it.symbol, it.decimals, Status.SUCCESS) }
            return HistoryPage(items, hidden)
        }
    }
}
