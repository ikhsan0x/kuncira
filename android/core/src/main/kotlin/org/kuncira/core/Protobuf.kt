package org.kuncira.core

import java.io.ByteArrayOutputStream

/** The part of Protocol Buffers that TRON transactions use: whole numbers and byte strings, in the order of their field numbers. */
internal object Protobuf {
    /** Zeros and empty byte strings are left out, as the standard asks. */
    fun write(vararg fields: Pair<Int, Any>): ByteArray = ByteArrayOutputStream().apply {
        for ((number, value) in fields) when (value) {
            is Long -> if (value != 0L) { write(varint(number.toLong() shl 3)); write(varint(value)) }
            is ByteArray -> if (value.isNotEmpty()) { write(varint((number.toLong() shl 3) or 2)); write(varint(value.size.toLong())); write(value) }
            else -> error("Unsupported field")
        }
    }.toByteArray()

    private fun varint(value: Long): ByteArray {
        require(value >= 0) { "Number out of range" }
        val out = ByteArrayOutputStream()
        var rest = value
        do { out.write((rest and 127).toInt() or if (rest > 127) 128 else 0); rest = rest shr 7 } while (rest != 0L)
        return out.toByteArray()
    }

    class Message(private val data: ByteArray) {
        private val fields = mutableMapOf<Int, Any>()
        private var at = 0

        init {
            while (at < data.size) {
                val tag = number().let { require(it <= Int.MAX_VALUE) { "Unsupported field" }; it.toInt() }
                require(tag shr 3 !in fields) { "Repeated field" }
                fields[tag shr 3] = when (tag and 7) {
                    0 -> number()
                    2 -> { val size = number(); require(size <= data.size - at) { "Truncated" }; data.copyOfRange(at, at + size.toInt()).also { at += it.size } }
                    else -> throw IllegalArgumentException("Unsupported field")
                }
            }
        }
        private fun number(): Long {
            var value = 0L
            for (shift in 0..56 step 7) {
                require(at < data.size) { "Truncated" }
                val byte = data[at++].toInt()
                value = value or ((byte and 127).toLong() shl shift)
                if (byte >= 0) return value
            }
            throw IllegalArgumentException("Number out of range")
        }
        fun bytes(number: Int): ByteArray = requireNotNull(fields[number] as? ByteArray) { "Missing field" }
        fun long(number: Int): Long = (fields[number] ?: 0L).let { requireNotNull(it as? Long) { "Unexpected field" } }
    }
}
