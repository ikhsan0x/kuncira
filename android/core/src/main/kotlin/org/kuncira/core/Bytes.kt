package org.kuncira.core

import java.math.BigInteger
import org.bouncycastle.crypto.digests.KeccakDigest

private const val HEX = "0123456789abcdef"

fun ByteArray.toHex(): String = buildString(size * 2 + 2) {
    append("0x")
    for (b in this@toHex) append(HEX[b.toInt() shr 4 and 15]).append(HEX[b.toInt() and 15])
}

fun String.hexToBytes(): ByteArray {
    val text = removePrefix("0x")
    require(text.length % 2 == 0) { "Odd number of hex digits" }
    return ByteArray(text.length / 2) { i ->
        val high = Character.digit(text[i * 2], 16)
        val low = Character.digit(text[i * 2 + 1], 16)
        require(high >= 0 && low >= 0) { "Not a hex digit" }
        (high shl 4 or low).toByte()
    }
}

/** Whether a text is bytes in hex, with "0x" in front. */
fun isHex(text: String): Boolean = text.startsWith("0x") && text.length % 2 == 0 && (2 until text.length).all { Character.digit(text[it], 16) >= 0 && text[it].code < 128 }

fun keccak256(data: ByteArray): ByteArray = KeccakDigest(256).run {
    update(data, 0, data.size)
    ByteArray(32).also { doFinal(it, 0) }
}

/** The number without a sign byte or leading zeros. Zero is empty, as RLP requires. */
fun BigInteger.toMinimalBytes(): ByteArray {
    require(signum() >= 0) { "Negative number" }
    if (signum() == 0) return ByteArray(0)
    return toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
}

fun BigInteger.toWord(): ByteArray = toMinimalBytes().let {
    require(it.size <= 32) { "Number too large" }
    ByteArray(32 - it.size) + it
}

fun ByteArray.toUnsigned(): BigInteger = BigInteger(1, this)
