package org.kuncira.core.ton

import java.io.IOException
import java.math.BigInteger
import kotlin.math.abs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.kuncira.core.Address
import org.kuncira.core.Chain
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryPage
import org.kuncira.core.HistoryProblem
import org.kuncira.core.Holding
import org.kuncira.core.HttpException
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.SendOptions
import org.kuncira.core.Signed
import org.kuncira.core.Token
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem
import org.kuncira.core.describeToken

/** One TON network. */
internal class TonChain(private val net: TonNet, private val network: Network, private val servers: TonServers) : Chain {
    private fun boxOf(owner: String, token: Token) = Program(token.program.orEmpty()).account(owner, master(token.address))
    private fun master(address: String) = Address(net.family, address).account
    override suspend fun check() { servers.ask { } }

    /** The newest transactions, back to the moment [since]. */
    private suspend fun transactions(account: String, limit: Int, since: Long = Long.MAX_VALUE): List<TonTx> {
        val all = servers.ask { it.transactions(account, limit) }.toMutableList()
        var more = all.size
        var pages = 0
        while (more >= limit && all.last().time > since) {
            if (++pages > 20) throw IOException("This account has too many transactions for a free server")
            more = servers.ask { it.transactions(account, limit, all.last()) }.also { all += it }.size
        }
        return all
    }

    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> = coroutineScope {
        val me = owner.account
        val tokens = network.tokens + custom
        val states = (listOf(me) + tokens.map { boxOf(me, it) }).map { async { servers.ask { s -> s.state(it) } } }.awaitAll()
        listOf(Holding(network, null, states[0].balance, null)) + tokens.mapIndexed { i, t ->
            val data = states[i + 1].data
            val balance = if (data == null) BigInteger.ZERO else try { Program(t.program.orEmpty()).balance(data, me, master(t.address)) } catch (_: IllegalArgumentException) { null }
            Holding(network, t, balance ?: throw IOException("${t.symbol} could not be read"), null)
        }
    }

    override suspend fun lookup(contract: Address): FoundToken? {
        val master = contract.account
        network.tokens.find { master(it.address) == master }?.let { return FoundToken(it, FoundToken.Warning.KNOWN) }
        val found = servers.ask { it.jetton(master, SOMEBODY) } ?: return null
        val program = found.account?.let { Program.find(master, found.code, SOMEBODY, it) }
        val token = describeToken(network, net.format(master, true), found.symbol, found.name, found.decimals, program?.toString()) ?: return null
        return if (program == null) token.copy(warning = FoundToken.Warning.UNSUPPORTED) else token
    }

    /**
     * The state of the sender, from the server that names the lowest number for the next order. With a number that is too high, a
     * dishonest server could keep a transfer that seems refused, and pass it on after the user has sent it again.
     */
    private suspend fun sender(owner: String): State = servers.every { it.state(owner) }.mapNotNull { it.getOrNull() }.minByOrNull { it.seqno } ?: servers.ask { it.state(owner) }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = coroutineScope {
        fun fail(problem: Problem): Nothing = throw TransferException(problem)
        val owner = from.account
        val target = to.account
        val token = holding.token
        val memo = options.memo.ifEmpty { null }
        if (token != null && target == master(token.address)) fail(Problem.TOKEN_CONTRACT)
        if (amount != null && amount.signum() <= 0) fail(Problem.AMOUNT)
        if (holding.balance.signum() <= 0) fail(if (token == null) Problem.GAS else Problem.AMOUNT)
        if (amount != null && amount > holding.balance) fail(Problem.BALANCE)
        if (options.pending.isNotEmpty()) fail(Problem.BUSY)

        val asking = async { memo == null && servers.wantsMemo(target) }
        val sender = async { sender(owner) }
        val there = servers.ask { it.state(target) }
        val mine = sender.await()
        val needsMemo = asking.await()
        val time = mine.time ?: there.time ?: servers.ask { it.time() }
        if (abs(time - System.currentTimeMillis() / 1000) > HOUR) throw IOException("The time makes no sense")
        // The account of a token is no wallet. Coins sent there are lost.
        if (there.code != null && (network.tokens + listOfNotNull(token)).any { it.program != null && Program(it.program).code == there.code.name }) fail(Problem.CONTRACT)
        val cost = OWN_FEE + if (token == null) BigInteger.ZERO else ATTACHED
        val value = amount ?: if (token == null) mine.balance - cost else holding.balance
        if (value.signum() <= 0 || mine.balance < cost + (if (token == null) value else BigInteger.ZERO)) fail(Problem.GAS)

        val transfer = Transfer(to, holding.asset, value, memo)
        // Coins for an address without a contract must stay there, or a new wallet could never receive any.
        val bounce = token != null || (there.active && net.format(target, true) == to)
        val order = Order(transfer, bounce, mine.seqno, time + LIFETIME, token?.program)
        val unsigned = order.unsigned(net, owner)
        val read = Order.parse(net, owner, unsigned)
        check(read == order) { "The transaction does not match the request" }
        Prepared(unsigned, read.transfer, cost, order.until * 1000, System.currentTimeMillis() + LIFETIME / 2 * 1000, listOfNotNull(Prepared.Note.MEMO.takeIf { needsMemo }, Prepared.Note.REFUND.takeIf { token != null }))
    }

    override suspend fun broadcast(signed: Signed) {
        val verdicts = servers.every { it.send(signed.text) }.map { answer ->
            val error = answer.exceptionOrNull()
            val body = (error as? HttpException)?.takeIf { it.code == 406 || it.code == 500 }?.body.orEmpty()
            val reason = REFUSAL.find(body)?.value
            if (Regex("duplicate message", RegexOption.IGNORE_CASE).containsMatchIn(body)) null else if (reason == null) error else RefusedException(reason.take(160))
        }
        // Every server tries the message on its own copy of the network, and some copies fall behind. So one that took it settles the matter.
        if (null !in verdicts) throw verdicts.find { it !is RefusedException } ?: verdicts.first()!!
    }

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        val me = requireNotNull(owner) { "Whose transfer?" }.account
        // Ask for the time first: whatever happened until then must be part of the second answer.
        val late = expires != null && System.currentTimeMillis() > expires + SOON && servers.ask { it.time() } * 1000 > expires + SOON
        val own = transactions(me, 20, time - LIFETIME * 1000)
        val t = own.find { it.order == hash } ?: return if (late) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
        // The order was accepted, but the wallet could not pay for it.
        val sent = t.out.firstOrNull()
        val box = sent?.to ?: return Outcome.Done(false, t.fee)
        val cost = t.fee + sent.fee
        if (sent.op != Op.TRANSFER) return Outcome.Done(true, cost)

        val passed = transactions(box, 20, time - LIFETIME * 1000).passedOn(sent) ?: return Outcome.Pending
        // The rest of the attached TON comes back a moment later.
        val back = own.find { o -> o.lt > t.lt && o.into?.let { if (passed) it.op == Op.REST && it.query == sent.query else it.bounced && it.from == box } == true }
        if (back == null && System.currentTimeMillis() < t.time + SOON) return Outcome.Pending
        return Outcome.Done(passed, cost + sent.value + (back?.fee ?: BigInteger.ZERO) - (back?.into?.value ?: BigInteger.ZERO))
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? {
        val t = transactions(owner.account, 20, time - LIFETIME * 1000).find { it.order == hash || it.hash == hash } ?: return null
        val list = DetailList()
        list.add(Detail.Name.LOGICAL_TIME, t.lt)
        list.add(Detail.Name.SEQUENCE, t.seqno)
        return Details(true, t.time, list.all, final = true)
    }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage = try {
        coroutineScope {
            val me = owner.account
            val tokens = network.tokens + custom
            val accounts = tokens.map { boxOf(me, it) }
            val lists = (listOf(me) + accounts).map { async { transactions(it, 50) } }.awaitAll()
            readTonRows(net, network, lists[0], tokens.indices.associate { accounts[it] to Box(tokens[it], lists[it + 1]) })
        }
    } catch (_: IOException) { HistoryPage(emptyList(), 0, HistoryProblem.OFFLINE) }

    private companion object {
        /** Far more than the wallet's own part of any transfer costs. */
        val OWN_FEE: BigInteger = BigInteger.valueOf(10_000_000)
        /** How long the network accepts a transfer, in seconds. The review is too old after half of that. */
        const val LIFETIME = 10 * 60L
        const val SOON = 60_000L
        /** The clocks of this device and of the network may differ this much, in seconds. */
        const val HOUR = 3600L
        /** Stands for any owner, to learn how a token makes its accounts without telling the server whose they are. */
        val SOMEBODY = "0:" + "34".repeat(32)
        val REFUSAL = Regex("cannot apply external message[^\"}]*", RegexOption.IGNORE_CASE)
    }
}
