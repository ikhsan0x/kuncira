package org.kuncira.core.xrp

import fr.acinq.secp256k1.Secp256k1
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.kuncira.core.Secp256k1Key
import org.kuncira.core.Signed
import org.kuncira.core.toHex

/**
 * A payment in XRP. Amounts are in drops, a millionth of an XRP. Every [sequence] works only once, and [last] is the last ledger that can
 * take the payment. Every field of the bytes begins with its number, and the fields always have the same order.
 */
internal data class XrpPayment(val account: String, val to: String, val amount: Long, val fee: Long, val sequence: Long, val last: Long, val tag: Long? = null) {
    /** [proof] puts the public key and the signature into their place, before the accounts. */
    private fun write(proof: ByteArray = ByteArray(0)): ByteArray {
        require(listOf(sequence, last, tag ?: 0).all { it in 0..0xffff_ffffL } && listOf(amount, fee).all { it in 1..100_000_000_000_000_000 }) { "Out of range" }
        return ByteBuffer.allocate(81 + (if (tag == null) 0 else 5) + proof.size).apply {
            put(0x12).putShort(0) // a payment
            put(0x22).putInt(0x8000_0000.toInt()) // only the one signature that has the smaller value is valid
            put(0x24).putInt(sequence.toInt())
            if (tag != null) put(0x2e).putInt(tag.toInt())
            put(0x20).put(0x1b).putInt(last.toInt())
            // XRP itself has the highest bit unset, and the next one says that it is not negative.
            put(0x61).putLong(amount or POSITIVE).put(0x68).putLong(fee or POSITIVE)
            put(proof)
            put(0x81.toByte()).put(20).put(parseAccount(account)).put(0x83.toByte()).put(20).put(parseAccount(to))
        }.array()
    }
    fun encode(): ByteArray = write()

    /** Signs with the key of the account. Its public key becomes a part of the transaction. */
    fun sign(key: Secp256k1Key): Signed {
        val publicKey = Secp256k1.pubKeyCompress(key.publicKey)
        check(accountOfKey(publicKey) == account) { "Another account" }
        val field = byteArrayOf(0x73, 33) + publicKey
        val signature = key.sign(half("STX", write(field))).let { Secp256k1.compact2der(it.r + it.s) }
        val signed = write(field + byteArrayOf(0x74, signature.size.toByte()) + signature)
        return Signed(signed.toHex().drop(2).uppercase(), hashOf(signed))
    }

    companion object {
        private const val POSITIVE = 0x4000_0000_0000_0000L
        private fun half(prefix: String, bytes: ByteArray) = MessageDigest.getInstance("SHA-512").digest(prefix.encodeToByteArray() + 0 + bytes).copyOf(32)
        fun hashOf(signed: ByteArray): String = half("TXN", signed).toHex().drop(2).uppercase()

        /** Reads a payment back, and refuses everything that this wallet would not write itself. */
        fun decode(unsigned: ByteArray): XrpPayment {
            val at = if (unsigned.getOrNull(13)?.toInt() == 0x2e) 5 else 0
            require(unsigned.size == 81 + at) { "Unsupported transaction" }
            val b = ByteBuffer.wrap(unsigned)
            fun number(from: Int) = b.getInt(from).toLong() and 0xffff_ffffL
            fun amount(from: Int) = b.getLong(from) and POSITIVE - 1
            val payment = XrpPayment(
                formatAccount(unsigned.copyOfRange(39 + at, 59 + at)), formatAccount(unsigned.copyOfRange(61 + at, 81 + at)), amount(20 + at), amount(29 + at), number(9), number(15 + at), if (at > 0) number(14) else null,
            )
            require(payment.encode().contentEquals(unsigned)) { "Unsupported transaction" }
            return payment
        }
    }
}
