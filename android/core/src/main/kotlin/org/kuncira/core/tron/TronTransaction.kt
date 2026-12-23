package org.kuncira.core.tron

import fr.acinq.bitcoin.Crypto
import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.Holding
import org.kuncira.core.Protobuf
import org.kuncira.core.Signature
import org.kuncira.core.Transfer
import org.kuncira.core.hexToBytes
import org.kuncira.core.toUnsigned
import org.kuncira.core.toWord

private const val TRANSFER = 1L
private const val TRIGGER = 31L
private const val URL = "type.googleapis.com/protocol."
private val CALL = "a9059cbb".hexToBytes()

internal fun transferArguments(to: Address, amount: BigInteger): ByteArray = ByteArray(12) + to.core + amount.toWord()

/** The two kinds of TRON transaction this wallet makes: a transfer of TRX, and a transfer of a TRC-20 token. */
internal class TronTransaction(
    /** Bytes 6 and 7 of a recent block's number, and bytes 8 to 15 of its ID. They tie the transaction to one network. */
    val blockNumber: ByteArray, val blockHash: ByteArray,
    /** Milliseconds. After [expiration] the network no longer accepts the transaction. */
    val expiration: Long, val timestamp: Long,
    /** The most TRX, in sun, that a contract call can burn for energy. */
    val feeLimit: Long,
    val owner: Address, val transfer: Transfer,
) {
    fun unsigned(): ByteArray {
        val native = transfer.asset == Holding.NATIVE
        val value = if (native) Protobuf.write(1 to owner.full, 2 to transfer.to.full, 3 to transfer.amount.longValueExact())
        else Protobuf.write(1 to owner.full, 2 to checkNotNull(checkTron(transfer.asset).orNull).full, 4 to CALL + transferArguments(transfer.to, transfer.amount))
        val url = (URL + if (native) "TransferContract" else "TriggerSmartContract").encodeToByteArray()
        val contract = Protobuf.write(1 to if (native) TRANSFER else TRIGGER, 2 to Protobuf.write(1 to url, 2 to value))
        return Protobuf.write(1 to blockNumber, 4 to blockHash, 8 to expiration, 11 to contract, 14 to timestamp, 18 to feeLimit)
    }

    companion object {
        /** Reads the bytes back. It fails unless writing the result gives the same bytes again. */
        fun parse(unsigned: ByteArray): TronTransaction {
            val raw = Protobuf.Message(unsigned)
            val contract = Protobuf.Message(raw.bytes(11))
            val value = Protobuf.Message(Protobuf.Message(contract.bytes(2)).bytes(2))
            val transfer = if (contract.long(1) == TRANSFER) Transfer(tronAddressFull(value.bytes(2)), Holding.NATIVE, BigInteger.valueOf(value.long(3))) else {
                val data = value.bytes(4)
                require(data.size == 68) { "Unsupported transaction" }
                Transfer(tronAddress(data.copyOfRange(16, 36)), tronAddressFull(value.bytes(2)).text, data.copyOfRange(36, 68).toUnsigned())
            }
            val tx = TronTransaction(raw.bytes(1), raw.bytes(4), raw.long(8), raw.long(14), raw.long(18), tronAddressFull(value.bytes(1)), transfer)
            require(tx.blockNumber.size == 2 && tx.blockHash.size == 8 && tx.unsigned().contentEquals(unsigned)) { "Unsupported transaction" }
            return tx
        }

        fun id(unsigned: ByteArray): ByteArray = Crypto.sha256(unsigned)
        fun signed(unsigned: ByteArray, signature: Signature): ByteArray = Protobuf.write(1 to unsigned, 2 to signature.r + signature.s + (27 + signature.yParity).toByte())
    }
}
