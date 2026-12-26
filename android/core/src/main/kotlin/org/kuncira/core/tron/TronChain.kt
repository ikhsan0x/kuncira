package org.kuncira.core.tron

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.kuncira.core.Address
import org.kuncira.core.Chain
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryPage
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.Servers
import org.kuncira.core.Signature
import org.kuncira.core.SendOptions
import org.kuncira.core.Signed
import org.kuncira.core.Token
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem
import org.kuncira.core.child
import org.kuncira.core.describeToken
import org.kuncira.core.evm.Abi
import org.kuncira.core.hexToBytes
import org.kuncira.core.text
import org.kuncira.core.toHex
import org.kuncira.core.toUnsigned
import org.kuncira.core.whole

/** One TRON network through the HTTP interface of its nodes. */
internal class TronChain(private val network: Network, private val servers: Servers, private val history: Servers?) : Chain {
    private class Call(val data: ByteArray, val energy: BigInteger)
    private fun contract(token: Token) = checkNotNull(checkTron(token.address).orNull)

    override suspend fun check() = servers.ready()

    /** Runs a call without sending it. Null when the contract refuses, or when there is no contract. */
    private suspend fun call(owner: Address, contract: Address, signature: String, parameter: ByteArray = ByteArray(0)): Call? {
        val answer = servers.ask("/wallet/triggerconstantcontract", buildJsonObject {
            put("owner_address", owner.text); put("contract_address", contract.text); put("function_selector", signature); put("parameter", parameter.toHex().drop(2)); put("visible", true)
        })
        val result = answer.child("result")
        val data = ((answer["constant_result"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull
        if (result.text("result") != "true" || !result.text("message").isNullOrEmpty() || data == null) return null
        return Call(data.hexToBytes(), answer.whole("energy_used"))
    }

    /** An address that never received TRX has no account yet, and the answer is empty. */
    private suspend fun account(address: Address): JsonObject = servers.ask("/wallet/getaccount", visible(address)).also {
        if (it["address"] != null && it.text("address") != address.text) throw IOException("The server answered for another account")
    }
    private fun visible(address: Address) = buildJsonObject { put("address", address.text); put("visible", true) }
    private suspend fun balance(owner: Address, token: Address): BigInteger? = call(owner, token, "balanceOf(address)", ByteArray(12) + owner.core)?.data?.takeIf { it.size == 32 }?.toUnsigned()

    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> = coroutineScope {
        val mine = async { account(owner).whole("balance") }
        val tokens = (network.tokens + custom).map { token -> async {
            val balance = balance(owner, contract(token))
            if (balance == null && !token.custom) throw IOException("${token.symbol} could not be read")
            Holding(network, token, balance ?: BigInteger.ZERO, null)
        } }
        listOf(Holding(network, null, mine.await(), null)) + tokens.awaitAll()
    }

    override suspend fun lookup(contract: Address): FoundToken? = coroutineScope {
        val (symbol, name, decimals, supply) = listOf("symbol()", "name()", "decimals()", "totalSupply()").map { async { call(contract, contract, it)?.data } }.awaitAll()
        if (symbol == null || decimals?.size != 32 || supply?.size != 32) return@coroutineScope null
        val places = decimals.toUnsigned().takeIf { it.bitLength() < 8 }?.toInt() ?: return@coroutineScope null
        fun text(data: ByteArray?) = runCatching { Abi.text(data!!) }.getOrDefault("")
        describeToken(network, contract, text(symbol), text(name), places)
    }

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = coroutineScope {
        fun fail(problem: Problem): Nothing = throw TransferException(problem)
        val token = holding.token?.let(::contract)
        if (to == token) fail(Problem.TOKEN_CONTRACT)
        if (token == null && to == from) fail(Problem.SELF) // the network refuses it
        val value = amount ?: holding.balance
        if (value.signum() <= 0) fail(Problem.AMOUNT)
        if (value > holding.balance) fail(Problem.BALANCE)
        if (native.balance.signum() == 0) fail(Problem.GAS)

        val head = async { servers.ask("/wallet/getblock", buildJsonObject { put("detail", false) }) }
        val resources = async { servers.ask("/wallet/getaccountresource", visible(from)) }
        val parameters = async { servers.ask("/wallet/getchainparameters", JsonObject(emptyMap())) }
        val target = async { if (token == null) account(to) else null }
        val run = async { token?.let { call(from, it, "transfer(address,uint256)", transferArguments(to, value)) } }
        val had = async { token?.let { balance(to, it) } }
        if (target.await()?.text("type") == "Contract") fail(Problem.CONTRACT)
        if (token != null && run.await() == null) fail(Problem.REJECTED)

        val prices = (parameters.await()["chainParameter"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().associateBy { it.text("key") }
        fun price(key: String) = (prices[key] ?: throw IOException("$key is missing")).whole("value")
        val id = head.await().text("blockID").orEmpty().also { if (!Regex("[0-9a-f]{64}").matches(it)) throw IOException("The block makes no sense") }.hexToBytes()
        val block = head.await().child("block_header").child("raw_data")
        if (id.copyOfRange(0, 8).toUnsigned() != block.whole("number")) throw IOException("The block makes no sense")

        // The most that energy can cost, also when a contract got a little more expensive since the last block.
        val energy = (run.await()?.energy ?: BigInteger.ZERO) * BigInteger.valueOf(11) / BigInteger.TEN
        val feeLimit = energy * price("getEnergyFee")
        if (feeLimit > MAX_FEE_LIMIT) fail(Problem.REJECTED)
        val now = System.currentTimeMillis()
        fun build(amount: BigInteger) = TronTransaction(id.copyOfRange(6, 8), id.copyOfRange(8, 16), block.whole("timestamp").longValueExact() + LIFETIME, now, feeLimit.longValueExact(), from, Transfer(to, holding.asset, amount)).unsigned()

        val mine = resources.await()
        fun left(limit: String, used: String) = (mine.whole(limit) - mine.whole(used)).max(BigInteger.ZERO)
        val size = BigInteger.valueOf(TronTransaction.signed(build(value), Signature(ByteArray(32), ByteArray(32), 0)).size + RESULT_SIZE)
        // Bandwidth is free up to a daily limit, but never for the transfer that activates an address.
        val activation = target.await()?.let { it["address"] == null } ?: false
        val bandwidth = when {
            left("NetLimit", "NetUsed") >= size -> BigInteger.ZERO
            activation -> price("getCreateAccountFee")
            left("freeNetLimit", "freeNetUsed") >= size -> BigInteger.ZERO
            else -> size * price("getTransactionFee")
        }
        val missing = (energy - left("EnergyLimit", "EnergyUsed")).max(BigInteger.ZERO)
        val maxFee = bandwidth + missing * price("getEnergyFee") + if (activation) price("getCreateNewAccountFeeInSystemContract") else BigInteger.ZERO
        val sent = if (token == null && amount == null) holding.balance - maxFee else value
        if (sent.signum() <= 0 || (if (token == null) sent + maxFee else maxFee) > native.balance) fail(Problem.GAS)

        val unsigned = build(sent)
        val tx = TronTransaction.parse(unsigned)
        check(tx.owner == from && tx.transfer == Transfer(to, holding.asset, sent)) { "The transaction does not match the request" }
        Prepared(unsigned, tx.transfer, maxFee, tx.expiration, now + LIFETIME, listOfNotNull(if (activation) Prepared.Note.ACTIVATION else if (had.await()?.signum() == 0) Prepared.Note.FIRST_TOKEN else null))
    }

    override suspend fun broadcast(signed: Signed) {
        val verdicts = servers.askEach("/wallet/broadcasthex", buildJsonObject { put("transaction", signed.text) }).map { result ->
            val answer = result.getOrElse { return@map it }
            val code = answer.text("code").orEmpty()
            if (answer.text("result") == "true" || code == "SUCCESS" || code == "DUP_TRANSACTION_ERROR") return
            val message = answer.text("message").orEmpty().let { runCatching { it.hexToBytes().decodeToString() }.getOrDefault(it) }
            val text = "$code $message".trim().take(160)
            // These mean that the node checked the transaction. Anything else is a problem of the node.
            if (code in REFUSALS) RefusedException(text) else IOException(text)
        }
        // It is refused only when every server refuses, because one that failed may still have passed it on.
        throw verdicts.firstOrNull { it !is RefusedException } ?: verdicts.first()
    }

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        // Both clocks must have passed the end that is written in the transaction, because a server could hold it back and lie about the time.
        // Ask for the block first: whatever it holds must then be part of the second answer.
        val end = expires?.plus(LIFETIME)?.takeIf { System.currentTimeMillis() > it }
        val head = end?.let { servers.ask("/wallet/getblock", buildJsonObject { put("detail", false) }).child("block_header").child("raw_data").whole("timestamp") }
        val info = servers.ask("/wallet/gettransactioninfobyid", buildJsonObject { put("value", hash) })
        if (info.text("id") == hash) return Outcome.Done(info.text("result") != "FAILED" && (info.child("receipt").text("result") ?: "SUCCESS") == "SUCCESS", info.whole("fee"))
        return if (head != null && head > BigInteger.valueOf(end)) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? {
        val question = buildJsonObject { put("value", hash) }
        val tx = servers.ask("/wallet/gettransactionbyid", question).takeIf { it.text("txID") == hash } ?: return null
        val info = servers.ask("/wallet/gettransactioninfobyid", question).takeIf { it.text("id") == hash }
        val list = DetailList()
        if (info != null) {
            val spent = info.child("receipt")
            fun some(key: String) = spent.whole(key).takeIf { it.signum() > 0 }
            list.add(Detail.Name.BLOCK, info.whole("blockNumber"))
            list.confirmations(servers.ask("/wallet/getblock", buildJsonObject { put("detail", false) }).child("block_header").child("raw_data").whole("number"), info.whole("blockNumber"))
            list.add(Detail.Name.ENERGY, some("energy_usage_total"))
            list.add(Detail.Name.ENERGY_FEE, some("energy_fee"))
            // It counts either what was free or staked, or the TRX that paid for it.
            list.add(Detail.Name.BANDWIDTH, some("net_usage"))
            list.add(Detail.Name.BANDWIDTH_FEE, some("net_fee"))
        }
        list.add(Detail.Name.FEE_LIMIT, tx.child("raw_data").whole("fee_limit").takeIf { it.signum() > 0 })
        return Details(info != null, info?.whole("blockTimeStamp")?.toLong(), list.all)
    }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage? = history?.let { readTronHistory(it, network, owner, custom) }

    private companion object {
        /** Long enough to check an address with care. A transaction that never arrived is given up some time after that. */
        const val LIFETIME = 10 * 60_000L
        /** What a node adds to the size of a transaction for its result. */
        const val RESULT_SIZE = 64L
        /** Far above any token transfer. A server that asks for more is broken or dishonest. */
        val MAX_FEE_LIMIT: BigInteger = BigInteger.valueOf(500_000_000)
        val REFUSALS = setOf("SIGERROR", "CONTRACT_VALIDATE_ERROR", "CONTRACT_EXE_ERROR", "BANDWITH_ERROR", "TAPOS_ERROR", "TOO_BIG_TRANSACTION_ERROR", "TRANSACTION_EXPIRATION_ERROR")
    }
}
