package org.kuncira.core.evm

import java.io.IOException
import java.math.BigInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.kuncira.core.Address
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.evm.Rpc.Companion.orNull
import org.kuncira.core.hexToBytes
import org.kuncira.core.keccak256
import org.kuncira.core.toHex

/** What [unsigned] does. It fails for anything but a plain transfer of a coin or a token. */
internal fun readTransfer(unsigned: ByteArray): Transfer {
    val tx = Transaction.parse(unsigned)
    if (tx.data == Bytes.EMPTY) return Transfer(tx.to, Holding.NATIVE, tx.value)
    require(tx.value.signum() == 0) { "Unsupported transaction" }
    val (to, amount) = requireNotNull(Erc20.readTransfer(tx.data)) { "Unsupported transaction" }
    return Transfer(to, tx.to.text, amount)
}

/** The next number of the account, and what the network asks for a transaction. */
internal class Quote(val nonce: Long, val tip: BigInteger, val maxFeePerGas: BigInteger, val gas: BigInteger) {
    fun transaction(network: Network, to: Address, value: BigInteger, data: Bytes) = Transaction(network.chainId, nonce, tip, maxFeePerGas, gas, to, value, data)
}
private val SIMPLE: BigInteger = BigInteger.valueOf(21_000)
private fun BigInteger.andAFifth() = this * BigInteger.valueOf(12) / BigInteger.TEN

/** Throws [RpcException] when the transaction would fail. */
internal suspend fun Rpc.quote(from: Address, to: Address, value: BigInteger, data: Bytes): Quote {
    val nonce = quantity("eth_getTransactionCount", JsonPrimitive(from.text), JsonPrimitive("pending")).longValueExact()
    val base = Rpc.quantity(call("eth_getBlockByNumber", JsonPrimitive("latest"), JsonPrimitive(false)).jsonObject.getValue("baseFeePerGas"))
    val tip = try { quantity("eth_maxPriorityFeePerGas") } catch (_: IOException) { (quantity("eth_gasPrice") - base).max(BigInteger.ZERO) }
    val estimate = quantity("eth_estimateGas", buildJsonObject { put("from", from.text); put("to", to.text); put("data", data.toString()); put("value", Rpc.hex(value)) })
    return Quote(nonce, tip, base.andAFifth() + tip, if (estimate > SIMPLE) estimate.andAFifth() else estimate)
}
/** Rollups also charge for publishing the data to Ethereum. That part can rise before the block, so this has a margin. */
internal suspend fun Rpc.l1Fee(unsigned: ByteArray): BigInteger = network.l1FeeOracle?.let { oracle ->
    Abi.number(ethCall(evmAddress(oracle), Abi.withBytes("getL1Fee(bytes)", unsigned))) * BigInteger.valueOf(13) / BigInteger.TEN
} ?: BigInteger.ZERO

internal class Transfers(private val rpc: Rpc) {
    private val network get() = rpc.network

    /** A null [amount] sends everything. */
    suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?): Prepared {
        val token = holding.token
        val contract = token?.let { evmAddress(it.address) }
        if (to == contract) throw TransferException(TransferException.Problem.TOKEN_CONTRACT)
        val value = amount ?: holding.balance
        if (value.signum() <= 0) throw TransferException(TransferException.Problem.AMOUNT)
        if (value > holding.balance) throw TransferException(TransferException.Problem.BALANCE)
        if (native.balance.signum() == 0) throw TransferException(TransferException.Problem.GAS)

        val target = contract ?: to
        val data = token?.let { Erc20.transfer(to, value) } ?: Bytes.EMPTY
        val quote = try { rpc.quote(from, target, if (token == null) BigInteger.ONE else BigInteger.ZERO, data) } catch (e: RpcException) {
            throw TransferException(if (e.message.orEmpty().contains("insufficient", true) && token == null) TransferException.Problem.GAS else TransferException.Problem.REJECTED)
        }
        if (quote.gas > MAX_GAS) throw TransferException(TransferException.Problem.REJECTED)
        fun build(amount: BigInteger) = quote.transaction(network, target, if (token == null) amount else BigInteger.ZERO, data)

        val maxFee = quote.gas * quote.maxFeePerGas + rpc.l1Fee(build(value).unsigned())
        val sent = if (token == null && amount == null) holding.balance - maxFee else value
        if (sent.signum() <= 0 || (if (token == null) sent + maxFee else maxFee) > native.balance) throw TransferException(TransferException.Problem.GAS)

        val unsigned = build(sent).unsigned()
        val transfer = readTransfer(unsigned)
        check(transfer.to == to && transfer.amount == sent && transfer.asset == holding.asset && Transaction.parse(unsigned).chainId == network.chainId) { "The transaction does not match the request" }
        return Prepared(unsigned, transfer, maxFee)
    }

    /** Hands the transaction to every server. It is refused only when all of them refuse, because one that failed may still have passed it on. */
    suspend fun broadcast(signed: String) {
        val verdicts = rpc.every("eth_sendRawTransaction", JsonPrimitive(signed)).map { it.exceptionOrNull() }
        if (verdicts.any { it == null || Regex("already known|already imported|known transaction", RegexOption.IGNORE_CASE).containsMatchIn(it.message.orEmpty()) }) return
        // A used number can also mean that this very transaction is already in a block.
        if (verdicts.any { "nonce" in it?.message.orEmpty().lowercase() } && known(keccak256(signed.hexToBytes()).toHex()).any { it.getOrDefault(false) }) return
        throw verdicts.firstOrNull { it is IOException } ?: RefusedException(verdicts.first()!!.message.orEmpty().take(160))
    }
    /** Which servers know a transaction. */
    private suspend fun known(hash: String): List<Result<Boolean>> = rpc.every("eth_getTransactionByHash", JsonPrimitive(hash)).map { answer -> answer.map { it.orNull != null } }

    suspend fun outcome(hash: String, time: Long = System.currentTimeMillis()): Outcome {
        val receipt = rpc.call("eth_getTransactionReceipt", JsonPrimitive(hash)).orNull as? JsonObject ?: run {
            val lost = System.currentTimeMillis() > time + PATIENCE && known(hash).all { it.isSuccess && it.getOrNull() == false }
            return if (lost) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
        }
        fun field(name: String) = receipt[name]?.orNull?.let(Rpc::quantity)
        val fee = (field("gasUsed") ?: BigInteger.ZERO) * (field("effectiveGasPrice") ?: BigInteger.ZERO) + (field("l1Fee") ?: BigInteger.ZERO)
        return Outcome.Done(receipt["status"]?.jsonPrimitive?.content == "0x1", fee)
    }

    /** The first answer that is not empty, because one server can know a transaction before another one does. */
    private suspend fun find(method: String, hash: String): JsonObject? {
        val answers = rpc.every(method, JsonPrimitive(hash))
        return answers.firstNotNullOfOrNull { it.getOrNull() as? JsonObject } ?: if (answers.any { it.isSuccess }) null else throw IOException("No server answered", answers.first().exceptionOrNull())
    }

    suspend fun details(hash: String): Details? {
        // A field that makes no sense is left out. Nothing here is signed or paid.
        fun JsonObject.number(key: String) = runCatching { Rpc.quantity(getValue(key)) }.getOrNull()
        val tx = find("eth_getTransactionByHash", hash) ?: return null
        val receipt = find("eth_getTransactionReceipt", hash)
        val at = receipt?.number("blockNumber")
        val block = at?.let { rpc.call("eth_getBlockByNumber", Rpc.hex(it), JsonPrimitive(false)) as? JsonObject }
        val base = block?.number("baseFeePerGas")
        val price = receipt?.number("effectiveGasPrice")
        val list = DetailList().apply {
            add(Detail.Name.BLOCK, at)
            if (at != null) confirmations(rpc.quantity("eth_blockNumber"), at)
            add(Detail.Name.POSITION, receipt?.number("transactionIndex"))
            add(Detail.Name.NONCE, tx.number("nonce"))
            add(Detail.Name.TYPE, tx.number("type"))
            if (receipt == null) add(Detail.Name.GAS_LIMIT, tx.number("gas")) else add(Detail.Name.GAS_USED, receipt.number("gasUsed"), tx.number("gas"))
            add(Detail.Name.GAS_PRICE, price ?: tx.number("gasPrice")?.takeIf { "maxFeePerGas" !in tx })
            add(Detail.Name.BASE_FEE, base)
            if (price != null && base != null && price >= base) add(Detail.Name.TIP, price - base)
            add(Detail.Name.MAX_GAS_PRICE, tx.number("maxFeePerGas"))
            add(Detail.Name.MAX_TIP, tx.number("maxPriorityFeePerGas"))
            add(Detail.Name.L1_FEE, receipt?.number("l1Fee"))
        }
        return Details(at != null, block?.number("timestamp")?.toLong()?.times(1000), list.all)
    }

    private companion object {
        /** After this time, a transfer that no server knows is given up. Sending it again uses the same number, so only one of the two can ever be carried out. */
        const val PATIENCE = 60 * 60_000L
        /** Far above any plain transfer, also on rollups. A server that asks for more is broken or dishonest. */
        val MAX_GAS: BigInteger = BigInteger.valueOf(5_000_000)
    }
}
