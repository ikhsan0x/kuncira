package org.kuncira.core.evm

import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.Signature
import org.kuncira.core.hexToBytes
import org.kuncira.core.toHex
import org.kuncira.core.toMinimalBytes
import org.kuncira.core.toUnsigned
import org.kuncira.core.toWord

/** Recursive Length Prefix, the encoding of Ethereum transactions. */
internal object Rlp {
    fun bytes(value: ByteArray): ByteArray = if (value.size == 1 && value[0] in 0..127) value else prefix(0x80, value.size) + value
    fun number(value: BigInteger): ByteArray = bytes(value.toMinimalBytes())
    fun list(vararg items: ByteArray): ByteArray = items.fold(ByteArray(0)) { all, item -> all + item }.let { prefix(0xc0, it.size) + it }

    private fun prefix(base: Int, size: Int): ByteArray {
        if (size < 56) return byteArrayOf((base + size).toByte())
        val length = size.toBigInteger().toMinimalBytes()
        return byteArrayOf((base + 55 + length.size).toByte()) + length
    }

    /** Reads one list of byte strings, and accepts only the single canonical encoding. */
    fun readFlatList(data: ByteArray): List<ByteArray?> {
        val (start, end, isList) = header(data, 0)
        require(isList && end == data.size) { "Not a single list" }
        val items = mutableListOf<ByteArray?>()
        var at = start
        while (at < end) {
            val (from, to, nested) = header(data, at)
            require(to <= end) { "Truncated" }
            if (nested) { require(from == to) { "Nested list with content" }; items += null } else items += data.copyOfRange(from, to)
            at = to
        }
        return items
    }

    private fun header(data: ByteArray, at: Int): Triple<Int, Int, Boolean> {
        require(at < data.size) { "Truncated" }
        val first = data[at].toInt() and 255
        if (first < 0x80) return Triple(at, at + 1, false)
        val isList = first >= 0xc0
        val short = first - if (isList) 0xc0 else 0x80
        if (short < 56) return Triple(at + 1, at + 1 + short, isList).also { require(it.second <= data.size) { "Truncated" } }
        val size = short - 55
        require(size <= 4 && at + 1 + size <= data.size) { "Truncated" }
        val length = data.copyOfRange(at + 1, at + 1 + size).toUnsigned().intValueExact()
        return Triple(at + 1 + size, at + 1 + size + length, isList).also { require(it.second <= data.size) { "Truncated" } }
    }
}

/** An EIP-1559 transaction without an access list, which is all this wallet ever signs. */
data class Transaction(
    val chainId: Long, val nonce: Long, val maxPriorityFeePerGas: BigInteger, val maxFeePerGas: BigInteger, val gas: BigInteger,
    val to: Address, val value: BigInteger, val data: Bytes = Bytes.EMPTY,
) {
    private fun fields() = arrayOf(
        Rlp.number(chainId.toBigInteger()), Rlp.number(nonce.toBigInteger()), Rlp.number(maxPriorityFeePerGas), Rlp.number(maxFeePerGas),
        Rlp.number(gas), Rlp.bytes(to.bytes), Rlp.number(value), Rlp.bytes(data.array), Rlp.list(),
    )
    fun unsigned(): ByteArray = byteArrayOf(2) + Rlp.list(*fields())
    fun signed(signature: Signature): ByteArray = byteArrayOf(2) + Rlp.list(
        *fields(), Rlp.number(signature.yParity.toBigInteger()), Rlp.number(signature.r.toUnsigned()), Rlp.number(signature.s.toUnsigned()),
    )

    companion object {
        /** Reads unsigned bytes back. It fails unless encoding the result gives the same bytes again. */
        fun parse(unsigned: ByteArray): Transaction {
            require(unsigned.isNotEmpty() && unsigned[0] == 2.toByte()) { "Unsupported transaction" }
            val items = Rlp.readFlatList(unsigned.copyOfRange(1, unsigned.size))
            require(items.size == 9 && items[8] == null && items.take(8).all { it != null }) { "Unsupported transaction" }
            val field = items.take(8).map { it!! }
            return Transaction(
                field[0].toUnsigned().longValueExact(), field[1].toUnsigned().longValueExact(), field[2].toUnsigned(), field[3].toUnsigned(),
                field[4].toUnsigned(), evmAddress(field[5]), field[6].toUnsigned(), Bytes(field[7]),
            ).also { require(it.unsigned().contentEquals(unsigned)) { "The transaction changed while decoding" } }
        }
    }
}

/** Bytes that compare by content. */
class Bytes(val array: ByteArray) {
    override fun equals(other: Any?) = other is Bytes && array.contentEquals(other.array)
    override fun hashCode() = array.contentHashCode()
    override fun toString() = array.toHex()
    companion object { val EMPTY = Bytes(ByteArray(0)) }
}

object Erc20 {
    private val TRANSFER = "a9059cbb".hexToBytes()
    private val APPROVE = "095ea7b3".hexToBytes()

    fun transfer(to: Address, amount: BigInteger): Bytes = Bytes(TRANSFER + ByteArray(12) + to.bytes + amount.toWord())

    /** Accepts exactly the bytes that [transfer] makes. */
    fun readTransfer(data: Bytes): Pair<Address, BigInteger>? {
        if (data.array.size != 68) return null
        val to = evmAddress(data.array.copyOfRange(16, 36))
        val amount = data.array.copyOfRange(36, 68).toUnsigned()
        return if (transfer(to, amount) == data) to to amount else null
    }

    fun approve(spender: Address, amount: BigInteger): Bytes = Bytes(APPROVE + ByteArray(12) + spender.bytes + amount.toWord())

    /** The permission to take a token, if the data is exactly that. NFTs use the same function, with a number instead of an amount. */
    fun readApproval(data: Bytes): Pair<Address, BigInteger>? {
        if (data.array.size != 68) return null
        val spender = evmAddress(data.array.copyOfRange(16, 36))
        val amount = data.array.copyOfRange(36, 68).toUnsigned()
        return if (approve(spender, amount) == data) spender to amount else null
    }

    internal fun isTransfer(data: Bytes) = data.array.startsWith(TRANSFER)
    internal fun isApproval(data: Bytes) = data.array.startsWith(APPROVE)
    private fun ByteArray.startsWith(start: ByteArray) = size >= 4 && copyOf(4).contentEquals(start)
}
