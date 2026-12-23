package org.kuncira.core.solana

import java.io.IOException
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.kuncira.core.Address
import org.kuncira.core.Direction
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.RefusedException
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.child
import org.kuncira.core.text
import org.kuncira.core.whole

private const val PER_ADDRESS = 15
private const val MOST = 25
private fun JsonElement?.objects(): List<JsonObject> = (this as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

/** Finds the plain transfers in one transaction. Amounts of the same coin in the same direction are added up. */
internal fun readSolanaTransaction(network: Network, owner: Address, hash: String, transaction: JsonObject, tokens: Collection<Token>): HistoryPage {
    class Box(val mint: String, val owner: String)
    class Sum(val item: HistoryItem, val dust: BigInteger, var amount: BigInteger = BigInteger.ZERO)
    val meta = transaction.child("meta")
    val message = transaction.child("transaction").child("message")
    val keys = message["accountKeys"].objects().map { it.text("pubkey").orEmpty() }
    val boxes = (meta["preTokenBalances"].objects() + meta["postTokenBalances"].objects()).associate { keys.getOrNull(it.whole("accountIndex").toInt()).orEmpty() to Box(it.text("mint").orEmpty(), it.text("owner").orEmpty()) }
    val known = tokens.associateBy { it.address }
    val failed = meta["err"].let { it != null && it !is JsonNull }
    val sums = linkedMapOf<String, Sum>()
    var hidden = 0
    for (step in message["instructions"].objects() + meta["innerInstructions"].objects().flatMap { it["instructions"].objects() }) {
        val parsed = step["parsed"] as? JsonObject ?: continue
        val (type, info) = parsed.text("type") to parsed.child("info")
        val (source, target) = info.text("source").orEmpty() to info.text("destination").orEmpty()
        val (from, to) = if (step.text("program") == "system" && type == "transfer" && target !in boxes) source to target else {
            if (step.text("program") !in setOf("spl-token", "spl-token-2022") || type !in setOf("transfer", "transferChecked")) continue // also skips the deposit of a token account
            (boxes[source]?.owner ?: continue) to (boxes[target]?.owner ?: continue)
        }
        if ((from != owner.text && to != owner.text) || (failed && from != owner.text)) continue
        val native = step.text("program") == "system"
        val token = if (native) null else known[boxes.getValue(target).mint] ?: run { hidden++; null } ?: continue
        val amount = if (native) info.whole("lamports") else if (type == "transfer") info.whole("amount") else info.child("tokenAmount").whole("amount")
        val direction = if (from == to) Direction.SELF else if (from == owner.text) Direction.OUT else Direction.IN
        val asset = token?.address ?: Holding.NATIVE
        sums.getOrPut("$asset $direction") {
            val dust = if (token == null) BigInteger.valueOf(100_000) else if (token.custom) BigInteger.ONE else BigInteger.TEN.pow((token.decimals - 2).coerceAtLeast(0))
            Sum(HistoryItem(hash, network.id, direction, if (from == owner.text) to else from, asset, token?.symbol ?: network.native.symbol, token?.decimals ?: network.native.decimals, "", transaction.whole("blockTime").toLong() * 1000, if (failed) Status.FAILED else Status.SUCCESS), dust)
        }.amount += amount
    }
    val (good, small) = sums.values.partition { it.amount.signum() > 0 && (it.item.direction != Direction.IN || it.amount >= it.dust) }
    return HistoryPage(good.map { it.item.copy(amount = it.amount.toString()) }, hidden + small.size)
}

/** Transfers read from the transactions themselves. [boxes] are the owner's token accounts. Free servers keep only the last days, so the app remembers what it has seen. */
internal suspend fun readSolanaHistory(servers: List<SolanaRpc>, network: Network, owner: Address, boxes: Map<String, Token>): HistoryPage = coroutineScope {
    suspend fun <T> quiet(work: suspend () -> T): T? = try { work() } catch (_: IOException) { null } catch (_: RefusedException) { null } catch (_: IllegalArgumentException) { null }
    val found = ConcurrentHashMap<String, Long>()
    val answered = servers.flatMap { rpc -> (listOf(owner.text) + boxes.keys).map { address -> async {
        quiet { for (row in rpc.call("getSignaturesForAddress", JsonPrimitive(address), SolanaRpc.options("limit" to JsonPrimitive(PER_ADDRESS))).objects()) found[row.text("signature").orEmpty()] = row.whole("slot").toLong(); true } ?: false
    } } }.awaitAll().any { it }
    if (!answered) return@coroutineScope HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE)
    val few = Semaphore(4)
    val pages = found.entries.sortedByDescending { it.value }.take(MOST).map { (hash, _) -> async { few.withPermit {
        for (rpc in servers) {
            val transaction = quiet { rpc.call("getTransaction", JsonPrimitive(hash), SolanaRpc.options("encoding" to JsonPrimitive("jsonParsed"), "maxSupportedTransactionVersion" to JsonPrimitive(1))) } as? JsonObject ?: continue
            return@withPermit quiet { readSolanaTransaction(network, owner, hash, transaction, boxes.values) }
        }
        null
    } } }.awaitAll().filterNotNull()
    HistoryPage(pages.flatMap { it.items }, pages.sumOf { it.hidden })
}
