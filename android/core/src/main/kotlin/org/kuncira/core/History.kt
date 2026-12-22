package org.kuncira.core

import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

@Serializable
enum class Status { PENDING, SUCCESS, FAILED }

@Serializable
enum class Direction { IN, OUT, SELF }

@Serializable
data class HistoryItem(
    val hash: String, val networkId: String, val direction: Direction, val other: String, val asset: String, val symbol: String, val decimals: Int,
    val amount: String, val time: Long, val status: Status, val fee: String? = null,
) {
    val key: String get() = "$networkId $hash ${asset.lowercase()} $direction"
}

enum class HistoryProblem { KEY, PLAN, LIMIT, OFFLINE }
data class HistoryPage(val items: List<HistoryItem>, val hidden: Int = 0, val problem: HistoryProblem? = null)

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
                val from = addressOrNull(row.text("from").lowercase()) ?: return
                val to = addressOrNull(row.text("to").lowercase()) ?: return
                val (id, amount, time) = listOf(row.text("hash"), row.text("value"), row.text("timeStamp"))
                if (!hash.matches(id) || !number.matches(amount) || time.toLongOrNull() == null || (from != owner && to != owner)) return
                if (amount.all { it == '0' } && status == Status.SUCCESS) { hidden++; return }
                val direction = if (from == to) Direction.SELF else if (from == owner) Direction.OUT else Direction.IN
                items += HistoryItem(id, network.id, direction, (if (from == owner) to else from).text, asset, symbol, decimals, amount, time.toLong() * 1000, status)
            }
            for (row in native) {
                if (row.text("input").ifEmpty { "0x" } != "0x" && row.text("value") == "0") continue // contract calls appear as token transfers
                add(row, Holding.NATIVE, network.native.symbol, 18, if (row.text("isError") == "1") Status.FAILED else Status.SUCCESS)
            }
            for (row in transfers) known[row.text("contractAddress").lowercase()].let { if (it == null) hidden++ else add(row, it.address, it.symbol, it.decimals, Status.SUCCESS) }
            return HistoryPage(items, hidden)
        }

        /** Joins what this device sent with what Etherscan knows, newest first. */
        fun merge(sent: List<HistoryItem>, fetched: List<HistoryItem>): List<HistoryItem> {
            val all = fetched.associateBy { it.key }.toMutableMap()
            for (i in sent) if (i.status != Status.PENDING || i.key !in all) all[i.key] = i
            return all.values.sortedByDescending { it.time }
        }
    }
}
