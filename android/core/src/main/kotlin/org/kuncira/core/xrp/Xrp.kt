package org.kuncira.core.xrp

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.Direction
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryItem
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.SendOptions
import org.kuncira.core.Server
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.Status
import org.kuncira.core.Token
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.child
import org.kuncira.core.hdNode
import org.kuncira.core.hexToBytes
import org.kuncira.core.json
import org.kuncira.core.key
import org.kuncira.core.text
import org.kuncira.core.whole

/** The XRP Ledger. One address for each account, on the path that Ledger devices use, and Trust Wallet for the first one. */
internal class XrpKind(private val net: XrpNet) : ChainKind {
    override val label = net.label
    override val start = "r, ${net.letter}"
    override val memoBytes get() = 10
    override val tag get() = true
    override fun check(text: String): AddressCheck = net.check(text)
    override fun scan(text: String): AddressCheck {
        val parts = text.trim().replace(Regex("^(xrpl|ripple|xrp):(//)?", RegexOption.IGNORE_CASE), "").split('?', limit = 2)
        val tag = parts.getOrNull(1)?.split('&')?.firstNotNullOfOrNull { Regex("(?:dt|tag)=(\\d{1,10})").matchEntire(it)?.groupValues?.get(1) }
        return check(parts[0]).let { if (it is AddressCheck.Valid && it.memo == null && tag != null) it.copy(memo = tag) else it }
    }

    private fun node(seed: ByteArray, account: Int) = hdNode(seed, "m/44'/${net.type}'/$account'/0")
    override fun addresses(seed: ByteArray, count: Int): List<Address> = List(count) { i -> node(seed, i).key(0).use { Address(net.family, accountOfKey(fr.acinq.secp256k1.Secp256k1.pubKeyCompress(it.publicKey))) } }
    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        val payment = XrpPayment.decode(unsigned)
        check(payment.account == from.text) { "Another account" }
        return node(seed, account).key(0).use(payment::sign)
    }
    override fun open(network: Network, url: String?, http: Http): Chain = XrpChain(net, network, Servers(http, url?.let(::listOf) ?: network.rpc) { _, server ->
        val state = ask(server, "server_state").child("state")
        // The main network has the number 0, and the test network 1. Some servers leave out the first one, but only the main network has so many ledgers.
        val id = state.text("network_id") ?: "0".takeIf { state.child("validated_ledger").whole("seq") > BigInteger.valueOf(100_000_000) }
        if (id != if (net.testnet) "1" else "0") throw WrongNetworkException("Not ${network.name}")
    })
}
internal val Xrp = XrpKind(MAINNET)
internal val XrpTestnet = XrpKind(TESTNET)

/** An error that a server names itself. */
private class Failure(val name: String) : IOException(name)
/** The answer to one question. */
private suspend fun ask(server: Server, method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
    val result = json.parseToJsonElement(server.text("", buildJsonObject { put("method", method); put("params", buildJsonArray { add(params) }) }.toString())).jsonObject.child("result")
    if ("error" in result || result.text("status") != "success") throw Failure(result.text("error") ?: "The answer makes no sense")
    return result
}
private suspend fun orNull(name: String, ask: suspend () -> JsonObject): JsonObject? = try { ask() } catch (e: Failure) { if (e.name == name) null else throw e }
private fun JsonObject.drops(key: String): Long = whole(key).also { if (text(key) == null || it.bitLength() > 62) throw IOException("Expected an amount") }.toLong()

/** Whether a server has all of these ledgers. It names what it has like this: "32570-5000,5002-109181819". */
internal fun covers(text: String, first: Long, last: Long): Boolean = text.split(',').any { part -> part.split('-').mapNotNull { it.toLongOrNull() }.let { it.isNotEmpty() && it.first() <= first && it.last() >= last } }

private class XrpChain(private val net: XrpNet, private val network: Network, private val servers: Servers) : Chain {
    private class Account(val balance: Long, val sequence: Long, val owned: Long, val flags: Long, val pool: Boolean)
    /** The ledger keeps an amount in every account, and more for everything that the account owns there. */
    private class Rules(val index: Long, val base: Long, val more: Long) { fun locked(account: Account?) = base + (account?.owned ?: 0) * more }
    private class State(val mine: Account?, val target: Account?, val rules: Rules, val price: Long)

    private suspend fun account(server: Server, address: String, ledger: String): Account? {
        val a = orNull("actNotFound") { ask(server, "account_info", buildJsonObject { put("account", address); put("ledger_index", ledger) }) }?.child("account_data") ?: return null
        if (a.text("Account") != address) throw IOException("The server shows another account")
        return Account(a.drops("Balance"), a.drops("Sequence"), a.drops("OwnerCount"), a.drops("Flags"), "AMMID" in a)
    }
    private suspend fun rules(server: Server): Rules = ask(server, "server_state").child("state").child("validated_ledger").let { Rules(it.drops("seq"), it.drops("reserve_base"), it.drops("reserve_inc")) }
    private fun hash(hash: String) = buildJsonObject { put("transaction", hash) }

    override suspend fun check() = servers.ready()
    override suspend fun lookup(contract: Address): FoundToken? = null
    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> = servers.talk { server ->
        val (mine, rules) = coroutineScope { val limits = async { rules(server) }; account(server, owner.text, "validated") to limits.await() }
        listOf(Holding(network, null, BigInteger.valueOf(mine?.balance ?: 0), null, BigInteger.valueOf(rules.locked(mine))))
    }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared {
        fun fail(problem: Problem, least: Long? = null): Nothing = throw TransferException(problem, least?.let(BigInteger::valueOf))
        val tag = parseTag(options.memo)
        if (amount != null && amount.signum() <= 0) fail(Problem.AMOUNT)
        if (amount != null && amount > holding.balance) fail(Problem.BALANCE)
        if (from == to) fail(Problem.SELF)
        // The next payment needs the next number, which is certain only after the last one is recorded.
        for (id in options.pending) if (servers.every { ask(it, "tx", hash(id)) }.none { it.getOrNull()?.text("validated") == "true" }) fail(Problem.BUSY)

        val answers = servers.every { server -> coroutineScope {
            val mine = async { account(server, from.text, "current") }
            val target = async { account(server, to.text, "validated") }
            val rules = async { rules(server) }
            val price = ask(server, "fee").child("drops").let { maxOf(it.drops("open_ledger_fee"), it.drops("minimum_fee"), 10) }
            State(mine.await(), target.await(), rules.await(), price)
        } }
        val states = answers.mapNotNull { it.getOrNull() }
        val first = states.firstOrNull() ?: throw answers.first().exceptionOrNull()!!
        val mine = first.mine ?: fail(Problem.BALANCE)
        val fee = first.price + first.price / 2
        if (fee > MOST_FEE) fail(Problem.BUSY)
        val locked = first.rules.locked(mine)
        val free = mine.balance - locked - fee
        val value = amount?.toLong() ?: free
        if (value !in 1..free) fail(Problem.RESERVE, locked)

        val target = first.target
        if (target == null && value < first.rules.base) fail(Problem.MIN_NEW, first.rules.base)
        if (target != null && target.flags and NEEDS_TAG != 0L && tag == null) fail(Problem.TAG)
        if (target != null && (target.pool || target.flags and NO_XRP != 0L)) fail(Problem.REFUSAL)
        // The lowest numbers that any server names. With higher ones, a dishonest server could keep this payment and pass it on after the user has sent it again.
        val payment = XrpPayment(from.text, to.text, value, fee, states.mapNotNull { it.mine?.sequence }.min(), states.minOf { it.rules.index } + VALID, tag)
        val unsigned = payment.encode()
        check(XrpPayment.decode(unsigned) == payment) { "The transaction does not match the request" }

        // The network tries the payment without carrying it out. Servers that cannot do that are skipped.
        val code = try { servers.talk { ask(it, "simulate", buildJsonObject { put("tx_json", payment.asJson()) }) }.text("engine_result").orEmpty() } catch (_: IOException) { "tesSUCCESS" }
        when {
            code.startsWith("tecNO_DST") -> fail(Problem.MIN_NEW, first.rules.base)
            code == "tecDST_TAG_NEEDED" -> fail(Problem.TAG)
            code.startsWith("tecUNFUNDED") || code.startsWith("tecINSUF") -> fail(Problem.RESERVE, locked)
            Regex("te[flr].*").matches(code) -> fail(Problem.BUSY)
            code != "tesSUCCESS" -> fail(Problem.REFUSAL)
        }
        return Prepared(
            unsigned, Transfer(to, Holding.NATIVE, BigInteger.valueOf(value), tag?.toString()), BigInteger.valueOf(fee), expires = payment.last, stale = System.currentTimeMillis() + LIFETIME,
            notes = if (target == null) listOf(Prepared.Note.NEW_ACCOUNT) else emptyList(),
        )
    }
    private fun XrpPayment.asJson() = buildJsonObject {
        put("TransactionType", "Payment"); put("Flags", 0x8000_0000L); put("Account", account); put("Destination", to); put("Amount", "$amount"); put("Fee", "$fee"); put("Sequence", sequence); put("LastLedgerSequence", last)
        if (tag != null) put("DestinationTag", tag)
    }

    override suspend fun broadcast(signed: Signed) {
        val verdicts = servers.every { ask(it, "submit", buildJsonObject { put("tx_blob", signed.text); put("fail_hard", true) }) }.map { answer ->
            val code = answer.getOrElse { return@map if (it is Failure && it.name == "invalidTransaction") RefusedException(it.name) else it }.text("engine_result").orEmpty()
            when {
                code in setOf("tesSUCCESS", "terQUEUED", "tefALREADY") -> null
                // With "fail_hard", a server keeps and passes on nothing that it refuses. Other codes mean that it may try again later.
                Regex("(tem|tef|tec|tel).*").matches(code) -> RefusedException("$code: ${answer.getOrThrow().text("engine_result_message")}".take(160))
                else -> IOException(code)
            }
        }
        if (null in verdicts) return
        // A used number can also mean that this very payment is already recorded.
        if (verdicts.any { it?.message.orEmpty().startsWith("tefPAST_SEQ") } && servers.every { ask(it, "tx", hash(XrpPayment.hashOf(signed.text.hexToBytes()))) }.any { it.isSuccess }) return
        throw verdicts.find { it !is RefusedException } ?: verdicts.first()!!
    }

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        val answers = servers.every { server ->
            // Ask what the server has first. All of that must then be part of the second answer.
            val complete = expires?.let { ask(server, "server_state").child("state").text("complete_ledgers") }
            orNull("txnNotFound") { ask(server, "tx", hash(hash)) } to (complete != null && covers(complete, expires - VALID, expires))
        }
        answers.firstNotNullOfOrNull { a -> a.getOrNull()?.first?.takeIf { it.text("validated") == "true" } }?.let { return Outcome.Done(it.child("meta").text("TransactionResult") == "tesSUCCESS", it.whole("Fee")) }
        return if (answers.all { a -> a.getOrNull()?.let { (found, complete) -> found == null && complete } == true }) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? {
        val answers = servers.every { server -> orNull("txnNotFound") { ask(server, "tx", hash(hash)) } }
        if (answers.none { it.isSuccess }) throw answers.first().exceptionOrNull()!!
        val found = answers.mapNotNull { it.getOrNull() }
        val recorded = found.find { it.text("validated") == "true" }
        val t = recorded ?: found.firstOrNull() ?: return null
        fun some(o: JsonObject, key: String) = if (key in o) o.whole(key) else null
        val list = DetailList()
        if (recorded != null) list.add(Detail.Name.LEDGER, some(t, "ledger_index"))
        if (recorded != null) list.add(Detail.Name.POSITION, some(t.child("meta"), "TransactionIndex"))
        list.add(Detail.Name.SEQUENCE, some(t, "Sequence"))
        list.add(Detail.Name.LAST_LEDGER, some(t, "LastLedgerSequence"))
        return Details(recorded != null, if (recorded != null) some(t, "date")?.let { (it.toLong() + EPOCH) * 1000 } else null, list.all, final = recorded != null)
    }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage {
        val page = try { servers.talk { ask(it, "account_tx", buildJsonObject { put("account", owner.text); put("limit", 50) }) } } catch (_: IOException) { return HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }
        var hidden = 0
        val items = (page["transactions"] as? JsonArray).orEmpty().map { it.jsonObject }.mapNotNull { entry ->
            val (t, meta) = entry.child("tx") to entry.child("meta")
            if (t.text("TransactionType") != "Payment" || entry.text("validated") != "true") return@mapNotNull null
            val (from, to) = t.text("Account").orEmpty() to t.text("Destination").orEmpty()
            val (paid, good) = (from == owner.text) to (meta.text("TransactionResult") == "tesSUCCESS")
            // What arrived can be much less than what the payment names. Amounts of tokens are objects.
            val amount = ((if (good) meta["delivered_amount"] else t["Amount"]) as? JsonPrimitive)?.content?.takeIf { Regex("\\d{1,18}").matches(it) }
            if (amount == null || (!paid && to != owner.text)) return@mapNotNull null
            if (!paid && amount.toLong() < SMALLEST) { hidden++; return@mapNotNull null }
            val direction = if (!paid) Direction.IN else if (to == from) Direction.SELF else Direction.OUT
            HistoryItem(
                t.text("hash").orEmpty(), network.id, direction, if (paid) to else from, Holding.NATIVE, network.native.symbol, network.native.decimals, amount, (t.drops("date") + EPOCH) * 1000,
                if (good) Status.SUCCESS else Status.FAILED, if (paid) t.whole("Fee").toString() else null, memo = if (paid) t.text("DestinationTag") else null,
            )
        }
        return HistoryPage(items, hidden)
    }

    private companion object {
        /** A payment can be carried out within this many ledgers, which take about ten minutes. */
        const val VALID = 150L
        const val LIFETIME = 3 * 60_000L
        /** A higher fee means that the network is overloaded, or that the server is dishonest. */
        const val MOST_FEE = 1_000_000L
        /** Smaller payments from others are advertising. */
        const val SMALLEST = 10_000L
        /** The ledger counts its seconds from the year 2000. */
        const val EPOCH = 946_684_800L
        const val NEEDS_TAG = 0x0002_0000L
        const val NO_XRP = 0x0008_0000L
    }
}
