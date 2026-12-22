package org.kuncira.core

import java.io.IOException
import java.math.BigInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.kuncira.core.Rpc.Companion.orNull

class TransferException(val problem: Problem) : Exception(problem.name) {
    enum class Problem { TOKEN_CONTRACT, AMOUNT, BALANCE, GAS, REJECTED }
}

/** What a transaction does, read from its bytes. The confirmation screen shows only this. */
data class Transfer(val chainId: Long, val nonce: Long, val to: Address, val asset: String, val amount: BigInteger, val maxGasCost: BigInteger) {
    companion object {
        fun read(unsigned: ByteArray): Transfer {
            val tx = Transaction.parse(unsigned)
            val cost = tx.gas * tx.maxFeePerGas
            if (tx.data == Bytes.EMPTY) return Transfer(tx.chainId, tx.nonce, tx.to, Holding.NATIVE, tx.value, cost)
            require(tx.value.signum() == 0) { "Unsupported transaction" }
            val (to, amount) = requireNotNull(Erc20.readTransfer(tx.data)) { "Unsupported transaction" }
            return Transfer(tx.chainId, tx.nonce, to, tx.to.text, amount, cost)
        }
    }
}

class Prepared(val unsigned: ByteArray, val transfer: Transfer, val maxFee: BigInteger)

sealed interface Outcome {
    data object Pending : Outcome
    data class Done(val success: Boolean, val fee: BigInteger) : Outcome
}

class Transfers(private val rpc: Rpc) {
    private val network get() = rpc.network

    /** A null [amount] sends everything. */
    suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?): Prepared {
        val token = holding.token
        if (token != null && to == token.contract) throw TransferException(TransferException.Problem.TOKEN_CONTRACT)
        val value = amount ?: holding.balance
        if (value.signum() <= 0) throw TransferException(TransferException.Problem.AMOUNT)
        if (value > holding.balance) throw TransferException(TransferException.Problem.BALANCE)
        if (native.balance.signum() == 0) throw TransferException(TransferException.Problem.GAS)

        val target = token?.contract ?: to
        val data = token?.let { Erc20.transfer(to, value) } ?: Bytes.EMPTY
        val nonce = rpc.quantity("eth_getTransactionCount", JsonPrimitive(from.text), JsonPrimitive("pending")).longValueExact()
        val base = Rpc.quantity(rpc.call("eth_getBlockByNumber", JsonPrimitive("latest"), JsonPrimitive(false)).jsonObject.getValue("baseFeePerGas"))
        val tip = try { rpc.quantity("eth_maxPriorityFeePerGas") } catch (_: IOException) { (rpc.quantity("eth_gasPrice") - base).max(BigInteger.ZERO) }
        val maxFeePerGas = base * BigInteger.valueOf(12) / BigInteger.TEN + tip
        val estimate = try {
            rpc.quantity("eth_estimateGas", buildJsonObject {
                put("from", from.text); put("to", target.text); put("data", data.toString()); put("value", if (token == null) "0x1" else "0x0")
            })
        } catch (e: RpcException) {
            throw TransferException(if (e.message.orEmpty().contains("insufficient", true) && token == null) TransferException.Problem.GAS else TransferException.Problem.REJECTED)
        }
        val gas = if (estimate > SIMPLE) estimate * BigInteger.valueOf(12) / BigInteger.TEN else estimate
        if (gas > MAX_GAS) throw TransferException(TransferException.Problem.REJECTED)
        fun build(amount: BigInteger) = Transaction(network.chainId, nonce, tip, maxFeePerGas, gas, target, if (token == null) amount else BigInteger.ZERO, data)

        // Rollups also charge for publishing the data to Ethereum. That part can rise before the block, so keep a margin.
        val l1 = network.l1FeeOracle?.let { oracle ->
            Abi.number(rpc.ethCall(Address.of(oracle.hexToBytes()), Abi.withBytes("getL1Fee(bytes)", build(value).unsigned()))) * BigInteger.valueOf(13) / BigInteger.TEN
        } ?: BigInteger.ZERO
        val maxFee = gas * maxFeePerGas + l1
        val sent = if (token == null && amount == null) holding.balance - maxFee else value
        if (sent.signum() <= 0 || (if (token == null) sent + maxFee else maxFee) > native.balance) throw TransferException(TransferException.Problem.GAS)

        val unsigned = build(sent).unsigned()
        val transfer = Transfer.read(unsigned)
        check(transfer.to == to && transfer.amount == sent && transfer.asset == holding.asset && transfer.chainId == network.chainId) { "The transaction does not match the request" }
        return Prepared(unsigned, transfer, maxFee)
    }

    suspend fun broadcast(signed: ByteArray) { rpc.call("eth_sendRawTransaction", JsonPrimitive(signed.toHex())) }

    suspend fun outcome(hash: String): Outcome {
        val receipt = rpc.call("eth_getTransactionReceipt", JsonPrimitive(hash)).orNull as? JsonObject ?: return Outcome.Pending
        fun field(name: String) = receipt[name]?.orNull?.let(Rpc::quantity)
        val fee = (field("gasUsed") ?: BigInteger.ZERO) * (field("effectiveGasPrice") ?: BigInteger.ZERO) + (field("l1Fee") ?: BigInteger.ZERO)
        return Outcome.Done(receipt["status"]?.jsonPrimitive?.content == "0x1", fee)
    }

    private companion object {
        val SIMPLE: BigInteger = BigInteger.valueOf(21_000)
        /** Far above any plain transfer, also on rollups. A server that asks for more is broken or dishonest. */
        val MAX_GAS: BigInteger = BigInteger.valueOf(5_000_000)
    }
}

/** Signs exactly [unsigned], and checks the result before anyone else sees it. */
fun AccountKey.signTransaction(unsigned: ByteArray): ByteArray {
    Transfer.read(unsigned)
    return Transaction.parse(unsigned).signed(sign(keccak256(unsigned)))
}
fun transactionHash(signed: ByteArray): String = keccak256(signed).toHex()
