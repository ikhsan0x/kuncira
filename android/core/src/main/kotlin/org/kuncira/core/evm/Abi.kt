package org.kuncira.core.evm

import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.keccak256
import org.kuncira.core.toUnsigned
import org.kuncira.core.toWord

/** The small part of the contract ABI this wallet needs. Every read is bounds-checked, because servers are not trusted. */
internal object Abi {
    fun selector(signature: String): ByteArray = keccak256(signature.encodeToByteArray()).copyOf(4)
    fun word(address: Address): ByteArray = ByteArray(12) + address.bytes
    private fun word(n: Int) = BigInteger.valueOf(n.toLong()).toWord()

    /** One argument of type bytes. */
    fun withBytes(signature: String, data: ByteArray): ByteArray = selector(signature) + word(32) + word(data.size) + padded(data)

    /** Multicall3.aggregate3, where every call may fail on its own. */
    fun aggregate(calls: List<Pair<Address, ByteArray>>): ByteArray {
        val items = calls.map { (to, data) -> word(to) + word(1) + word(96) + word(data.size) + padded(data) }
        var offset = calls.size * 32
        val offsets = items.map { item -> word(offset).also { offset += item.size } }
        return (listOf(selector("aggregate3((address,bool,bytes)[])"), word(32), word(calls.size)) + offsets + items).reduce(ByteArray::plus)
    }

    fun readAggregate(data: ByteArray, count: Int): List<ByteArray?> {
        val list = int(data, 0)
        require(int(data, list) == count) { "Unexpected number of results" }
        val start = list + 32
        return List(count) { i ->
            val item = start + int(data, start + i * 32)
            val success = int(data, item) == 1
            val bytes = item + int(data, item + 32)
            slice(data, bytes + 32, int(data, bytes)).takeIf { success }
        }
    }

    fun number(data: ByteArray, index: Int = 0): BigInteger = slice(data, index * 32, 32).toUnsigned()
    /** A list of numbers, whose place is in the word at [index]. */
    fun numbers(data: ByteArray, index: Int): List<BigInteger> {
        val at = int(data, index * 32)
        val count = int(data, at)
        require(count <= data.size / 32) { "Truncated answer" }
        return List(count) { i -> slice(data, at + 32 + i * 32, 32).toUnsigned() }
    }
    fun signed(data: ByteArray, index: Int): BigInteger = BigInteger(slice(data, index * 32, 32))
    fun text(data: ByteArray): String {
        if (data.size == 32) return data.takeWhile { it != 0.toByte() }.toByteArray().decodeToString() // early tokens use bytes32
        val at = int(data, 0)
        return slice(data, at + 32, int(data, at)).decodeToString()
    }

    private fun int(data: ByteArray, at: Int): Int = slice(data, at, 32).toUnsigned().intValueExact()
    private fun slice(data: ByteArray, at: Int, size: Int): ByteArray {
        require(at >= 0 && size >= 0 && at.toLong() + size <= data.size) { "Truncated answer" }
        return data.copyOfRange(at, at + size)
    }
    private fun padded(data: ByteArray) = data.copyOf((data.size + 31) / 32 * 32)
}
