package org.kuncira.core.sui

import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.Direction
import org.kuncira.core.Family
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.SendOptions
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.child
import org.kuncira.core.describeToken
import org.kuncira.core.ed25519Public
import org.kuncira.core.ed25519Secret
import org.kuncira.core.text

/** Sui. The path is the one of its own wallet, and Trust Wallet uses it for the first account. */
internal class SuiKind(private val family: Family, override val label: String) : ChainKind {
    override val start = "0x"
    override fun check(text: String): AddressCheck = checkSui(family, text)
    override fun contract(text: String): AddressCheck = coinType(text)?.let { AddressCheck.Valid(Address(family, it)) } ?: AddressCheck.Invalid(if ("::" in text || !text.trim().startsWith("0x")) AddressCheck.Problem.CHARACTER else AddressCheck.Problem.LENGTH)
    override fun scan(text: String): AddressCheck = check(text.trim().replace(Regex("^sui:", RegexOption.IGNORE_CASE), "").split('?', '&').first())

    /** Transfers that are paid from the balance of an address name the network by its first block. */
    private val chain by lazy { Networks.all.first { it.family == family }.genesis!! }
    private fun <T> key(seed: ByteArray, account: Int, use: (ByteArray) -> T): T {
        val secret = ed25519Secret(seed, 44, 784, account, 0, 0)
        try { return use(secret) } finally { secret.fill(0) }
    }
    override fun addresses(seed: ByteArray, count: Int): List<Address> = List(count) { i -> key(seed, i) { Address(family, suiAddressOfKey(ed25519Public(it))) } }
    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        check(SuiOrder.decode(unsigned, chain).sender == from.text) { "Another account" }
        return key(seed, account) { SuiOrder.sign(unsigned, chain, it) }
    }

    override fun open(network: Network, url: String?, http: Http): Chain = SuiChain(network, Servers(http, url?.let(::listOf) ?: network.rpc, { answer ->
        ((answer["errors"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { "${it.child("extensions").text("code")}: ${it.text("message")}" }
    }) { ask, _ -> if (ask("", buildJsonObject { put("query", "{ chainIdentifier }") }).child("data").text("chainIdentifier") != network.genesis) throw WrongNetworkException("Not ${network.name}") })
}
internal val Sui = SuiKind(Family.SUI, "Sui")
internal val SuiTestnet = SuiKind(Family.SUI_TESTNET, "Sui Testnet")

/** An amount that must be there, because an empty answer would look like an empty account. */
private fun JsonObject.units(key: String): BigInteger = text(key)?.takeIf { Regex("-?\\d{1,20}").matches(it) }?.toBigInteger() ?: throw IOException("Expected a whole number")
private fun JsonObject.nodes(key: String): List<JsonObject> = (child(key)["nodes"] as? JsonArray ?: throw IOException("Expected a list")).map { it.jsonObject }
private fun JsonObject.thing(key: String): JsonObject? = get(key) as? JsonObject
/** The network returns what was once paid for storage. After joining many coins, that is more than the fee, and this is below zero. */
private fun netOf(effects: JsonObject) = effects.child("gasEffects").child("gasSummary").let { it.units("computationCost") + it.units("storageCost") - it.units("storageRebate") }

/** Sui, through the GraphQL interface that replaced the older one in 2026. */
private class SuiChain(private val network: Network, private val servers: Servers, private val random: () -> Long = { SecureRandom().nextInt().toLong() and 0xffff_ffffL }) : Chain {
    private class Coin(val ref: Ref, val balance: BigInteger)
    private class Balance(val coins: BigInteger, val held: BigInteger)
    private val chain = network.genesis!!

    private fun question(query: String, vararg values: Pair<String, String?>) = buildJsonObject { put("query", query); putJsonObject("variables") { for ((k, v) in values) put(k, if (v == null) JsonNull else JsonPrimitive(v)) } }
    private suspend fun ask(query: String, vararg values: Pair<String, String?>): JsonObject = servers.ask("", question(query, *values)).child("data")

    override suspend fun check() = servers.ready()
    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> {
        val coins = listOf<Token?>(null) + network.tokens + custom
        // Questions have a limit of five thousand letters.
        return coins.chunked(25).flatMap { part ->
            val types = part.mapIndexed { i, t -> "c$i" to (t?.address ?: SUI) }
            val answer = ask("query(\$a: SuiAddress!${types.joinToString("") { ", \$${it.first}: String!" }}) { address(address: \$a) { ${part.indices.joinToString(" ") { "b$it: balance(coinType: \$c$it) { totalBalance }" }} } }", "a" to owner.text, *types.toTypedArray()).child("address")
            part.mapIndexed { i, t -> Holding(network, t, answer.child("b$i").units("totalBalance"), null) }
        }
    }
    override suspend fun lookup(contract: Address): FoundToken? {
        val found = ask("query(\$c: String!) { coinMetadata(coinType: \$c) { name symbol decimals } }", "c" to contract.text).thing("coinMetadata") ?: return null
        return describeToken(network, contract, found.text("symbol").orEmpty(), found.text("name").orEmpty(), found.units("decimals").toInt())
    }

    /** The coin objects of one kind, the largest first. */
    private suspend fun coinsOf(owner: Address, coin: String): List<Coin> {
        val found = mutableListOf<Coin>()
        var after: String? = null
        for (pages in 1..MOST / PAGE) {
            val page = ask("query(\$a: SuiAddress!, \$t: String!, \$p: String) { address(address: \$a) { objects(first: $PAGE, after: \$p, filter: { type: \$t }) { pageInfo { hasNextPage endCursor } nodes { address version digest contents { json } } } } }", "a" to owner.text, "t" to "0x2::coin::Coin<$coin>", "p" to after).child("address")
            for (n in page.nodes("objects")) found += Coin(Ref(n.text("address").orEmpty(), n.units("version"), n.text("digest").orEmpty()), n.child("contents").child("json").units("balance"))
            val info = page.child("objects").child("pageInfo")
            if (info.text("hasNextPage") != "true") break
            after = info.text("endCursor")
        }
        return found.filter { it.balance.signum() > 0 }.sortedByDescending { it.balance }
    }
    /** Lets the network try a transfer without carrying it out, and says what it takes at most. */
    private suspend fun attempt(order: SuiOrder): BigInteger {
        val body = buildJsonObject {
            put("query", "query(\$t: JSON!) { simulateTransaction(transaction: \$t, checksEnabled: true, doGasSelection: false) { effects { status executionError { message } $GAS } } }")
            putJsonObject("variables") { putJsonObject("t") { putJsonObject("bcs") { put("value", Base64.getEncoder().encodeToString(order.encode(chain))) } } }
        }
        val effects = servers.ask("", body).child("data").child("simulateTransaction").child("effects")
        if (effects.text("status") != "SUCCESS") {
            val reason = effects.child("executionError").text("message").orEmpty()
            fail(if (Regex("insufficient gas", RegexOption.IGNORE_CASE).containsMatchIn(reason)) Problem.GAS else if (Regex("den(y|ied)|paus|frozen", RegexOption.IGNORE_CASE).containsMatchIn(reason)) Problem.FROZEN else Problem.REJECTED)
        }
        return effects.child("gasEffects").child("gasSummary").let { it.units("computationCost") + it.units("storageCost") }
    }
    private fun fail(problem: Problem): Nothing = throw TransferException(problem)

    /** Takes the largest coins first, until they are enough. */
    private fun pick(coins: List<Coin>, goal: BigInteger): List<Ref>? {
        var sum = BigInteger.ZERO
        val at = coins.take(MOST).indexOfFirst { sum += it.balance; sum >= goal }
        return if (at < 0) null else coins.take(at + 1).map { it.ref }
    }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared {
        if (amount != null && amount.signum() <= 0) fail(Problem.AMOUNT)
        if (amount != null && amount > holding.balance) fail(Problem.BALANCE)
        // The last transfer may still use the same coins. Until it is known, a second one could pay twice.
        for (id in options.pending) if (ask("query(\$d: String!) { transaction(digest: \$d) { digest } }", "d" to id).thing("transaction") == null) fail(Problem.BUSY)

        val coin = holding.token?.address ?: SUI
        val token = coin != SUI
        val state = ask(
            "query(\$a: SuiAddress!, \$b: SuiAddress!, \$s: String!, \$c: String!) { epoch { epochId startTimestamp referenceGasPrice } from: address(address: \$a) { sui: balance(coinType: \$s) { coinBalance addressBalance } coin: balance(coinType: \$c) { coinBalance addressBalance } } to: address(address: \$b) { transactions(last: 1) { nodes { digest } } balance(coinType: \$s) { totalBalance } } thing: object(address: \$b) { address } }",
            "a" to from.text, "b" to to.text, "s" to SUI, "c" to coin,
        )
        if (state.thing("thing") != null) fail(Problem.CONTRACT)
        fun balance(key: String) = state.child("from").child(key).let { Balance(it.units("coinBalance"), it.units("addressBalance")) }
        val (sui, what) = balance("sui") to balance("coin")
        val epoch = state.child("epoch")
        val (suiCoins, tokenCoins) = coroutineScope {
            val one = async { if (sui.coins.signum() > 0) coinsOf(from, SUI) else emptyList() }
            val two = async { if (token && what.coins.signum() > 0) coinsOf(from, coin) else emptyList() }
            one.await() to two.await()
        }
        val price = epoch.units("referenceGasPrice")
        val now = epoch.units("epochId").toLong()
        // A transfer works until the end of the day, or of the next one when this one is almost over.
        val started = runCatching { Instant.parse(epoch.text("startTimestamp").orEmpty()).toEpochMilli() }.getOrElse { throw IOException("The answer makes no sense") }
        val last = if (System.currentTimeMillis() - started < DAY - 3_600_000) now else now + 1
        val nonce = random()

        /** Everything about a transfer except the exact fee. Null when the coins do not cover it. */
        fun compose(value: BigInteger, budget: BigInteger): SuiOrder? {
            val order = SuiOrder(from.text, to.text, coin, value, emptyList(), BigInteger.ZERO, emptyList(), price, budget, now, last, nonce)
            if (!token) pick(suiCoins, value + budget)?.let { return order.copy(gas = it, nonce = 0, first = 0) }
            val gas = if (token) pick(suiCoins, budget) else null
            // Without enough coins for the fee, the balance that the address itself holds pays it.
            if (gas == null && sui.held < budget) return null
            val (objects, held) = if (token) tokenCoins to what.held else suiCoins to sui.held - budget
            val paid = if (gas != null) order.copy(gas = gas, nonce = 0, first = 0) else order
            if (held >= value) return paid.copy(held = value)
            pick(objects, value)?.let { return paid.copy(coins = it) }
            val every = objects.take(MOST)
            val rest = value - every.sumOf { it.balance }
            return if (every.isNotEmpty() && rest <= held) paid.copy(coins = every.map { it.ref }, held = rest) else null
        }
        val all = sui.coins + sui.held
        val total = if (token) holding.balance else all
        val first = if (TRY < all) TRY else all / BigInteger.TWO
        val wanted = amount ?: total
        val trial = (if (first.signum() > 0) compose(if (token || wanted + first <= total) wanted else total - first, first) else null) ?: fail(Problem.GAS)
        // A fifth more than now, because the price can change a little.
        val budget = attempt(trial) * BigInteger.valueOf(12) / BigInteger.TEN + BigInteger.valueOf(1000) * price
        if (budget > MOST_FEE) fail(Problem.REJECTED)
        val value = if (amount == null && !token) total - budget else wanted
        val order = (if (value.signum() > 0) compose(value, budget) else null) ?: fail(Problem.GAS)
        val _ = attempt(order)

        val unsigned = order.encode(chain)
        check(SuiOrder.decode(unsigned, chain) == order && order.amount == value && order.to == to.text) { "The transaction does not match the request" }
        val target = state.child("to")
        val unused = target.nodes("transactions").isEmpty() && target.child("balance").units("totalBalance").signum() == 0
        return Prepared(unsigned, Transfer(to, holding.asset, value), budget, expires = last, stale = System.currentTimeMillis() + LIFETIME, notes = if (unused) listOf(Prepared.Note.UNUSED) else emptyList())
    }

    override suspend fun broadcast(signed: Signed) {
        val (bytes, signature) = signed.text.split('.')
        val body = buildJsonObject {
            put("query", "mutation(\$t: Base64!, \$s: [Base64!]!) { executeTransaction(transactionDataBcs: \$t, signatures: \$s) { effects { status } } }")
            putJsonObject("variables") { put("t", bytes); put("s", buildJsonArray { add(JsonPrimitive(signature)) }) }
        }
        val verdicts = servers.askEach("", body).map { answer ->
            val error = answer.exceptionOrNull()
            if (error != null) { if (error.message.orEmpty().startsWith("BAD_USER_INPUT")) RefusedException(error.message.orEmpty().drop(16)) else error }
            else if (answer.getOrThrow().child("data").child("executeTransaction").child("effects").text("status") != null) null else IOException("The answer makes no sense")
        }
        if (null in verdicts) return
        // Its coins look used when this very transfer has already used them.
        if (servers.askEach("", question("query(\$d: String!) { transaction(digest: \$d) { digest } }", "d" to signed.hash)).any { it.getOrNull()?.child("data")?.thing("transaction") != null }) return
        throw verdicts.find { it !is RefusedException } ?: verdicts.first()!!
    }

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        val answers = servers.askEach("", question("query(\$d: String!) { epoch { epochId } transaction(digest: \$d) { effects { status $GAS } } }", "d" to hash)).map { it.getOrNull()?.child("data") }
        answers.firstNotNullOfOrNull { it?.thing("transaction") }?.child("effects")?.let { return Outcome.Done(it.text("status") == "SUCCESS", netOf(it).max(BigInteger.ZERO)) }
        // Both parts of an answer belong to the same moment, so the days that could have taken it are complete.
        val gone = expires != null && answers.all { it != null && it["transaction"] is JsonNull && it.child("epoch").units("epochId").toLong() > expires }
        return if (gone) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? {
        val t = ask("query(\$d: String!) { transaction(digest: \$d) { gasInput { gasPrice gasBudget } effects { timestamp checkpoint { sequenceNumber } $GAS } } }", "d" to hash).thing("transaction") ?: return null
        val effects = t.child("effects")
        val spent = effects.child("gasEffects").child("gasSummary")
        fun some(o: JsonObject, key: String) = if (o.text(key) == null) null else o.units(key)
        val at = some(effects.child("checkpoint"), "sequenceNumber")
        val list = DetailList()
        list.add(Detail.Name.CHECKPOINT, at)
        list.add(Detail.Name.GAS_BUDGET, some(t.child("gasInput"), "gasBudget"))
        list.add(Detail.Name.COMPUTATION, some(spent, "computationCost"))
        list.add(Detail.Name.STORAGE, some(spent, "storageCost"))
        list.add(Detail.Name.REBATE, some(spent, "storageRebate"))
        return Details(at != null, runCatching { Instant.parse(effects.text("timestamp").orEmpty()).toEpochMilli() }.getOrNull(), list.all, final = at != null)
    }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage {
        val found = try {
            ask("query(\$a: SuiAddress!) { transactions(last: 50, filter: { affectedAddress: \$a }) { nodes { digest sender { address } effects { status timestamp $GAS balanceChanges(first: 50) { nodes { owner { address } amount coinType { repr } } } } } } }", "a" to owner.text).nodes("transactions")
        } catch (_: IOException) { return HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }
        val known = (network.tokens + custom).associateBy { it.address }
        var hidden = 0
        val items = found.asReversed().flatMap { t ->
            val effects = t.child("effects")
            val sender = t.child("sender").text("address")
            val sent = sender == owner.text
            if (effects.text("status") != "SUCCESS") return@flatMap emptyList()
            val fee = if (sent) netOf(effects) else BigInteger.ZERO
            effects.nodes("balanceChanges").groupBy { it.child("coinType").text("repr").orEmpty() }.mapNotNull { (coin, changes) ->
                fun JsonObject.who() = child("owner").text("address").orEmpty()
                // The fee is a part of what left the account.
                val change = changes.filter { it.who() == owner.text }.sumOf { it.units("amount") } + if (coin == SUI) fee else BigInteger.ZERO
                val token = known[coin]
                if (change.signum() == 0) return@mapNotNull null
                val least = if (coin == SUI) SMALLEST else BigInteger.TEN.pow(maxOf(0, (token?.decimals ?: 0) - 2))
                if ((coin != SUI && token == null) || (change.signum() > 0 && !sent && change < least)) { if (change.signum() > 0 && !sent) hidden++; return@mapNotNull null }
                val other = changes.filter { it.who() != owner.text && it.units("amount").signum() == -change.signum() }.maxByOrNull { it.units("amount").abs() }?.who()
                HistoryItem(
                    t.text("digest").orEmpty(), network.id, if (change.signum() > 0) Direction.IN else Direction.OUT, other ?: sender ?: owner.text, token?.address ?: Holding.NATIVE, token?.symbol ?: network.native.symbol, token?.decimals ?: network.native.decimals, change.abs().toString(),
                    runCatching { Instant.parse(effects.text("timestamp").orEmpty()).toEpochMilli() }.getOrDefault(0), Status.SUCCESS, if (sent) fee.max(BigInteger.ZERO).toString() else null,
                )
            }
        }
        return HistoryPage(items, hidden)
    }

    private companion object {
        const val LIFETIME = 10 * 60_000L
        const val DAY = 86_400_000L
        /** Servers give coin objects in pages of fifty. A transfer never uses more objects than this. */
        const val PAGE = 50
        const val MOST = 200
        const val GAS = "gasEffects { gasSummary { computationCost storageCost storageRebate } }"
        /** Enough for any transfer while its fee is still unknown, and the most that a fee may be. */
        val TRY: BigInteger = BigInteger.valueOf(50_000_000)
        val MOST_FEE: BigInteger = BigInteger.valueOf(500_000_000)
        /** Smaller payments from others are advertising. */
        val SMALLEST: BigInteger = BigInteger.valueOf(10_000_000)
    }
}
