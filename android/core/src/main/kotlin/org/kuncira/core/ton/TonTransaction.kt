package org.kuncira.core.ton

import java.math.BigInteger

/** [from] is null for a message from outside, such as an order of the owner. */
internal class Message(val hash: String, val from: String?, val to: String?, val external: Boolean, val value: BigInteger, val bounced: Boolean, val body: Cell, val fee: BigInteger) {
    /** The number that says what a message is for. Zero is plain text, and null means that there is nothing in it. */
    val op: Long? get() = if (body.exotic || body.bits.length < 32) null else CellReader(body).num(32)
    /** The number that ties the messages of one token transfer together. */
    val query: BigInteger get() = CellReader(body).run { bits(32); uint(64) }
    /** An amount of tokens, and whose account it goes to or comes from. */
    fun tokens(): Pair<BigInteger, String?> = CellReader(body).run { bits(96); coins() to address() }

    companion object {
        fun read(c: Cell): Message = CellReader(c).run {
            val outside = flag()
            var from: String? = null
            var value = BigInteger.ZERO
            var bounced = false
            var fee = BigInteger.ZERO
            val to: String?
            if (!outside) {
                bits(2)
                bounced = flag()
                from = address()
                to = address()
                value = coins()
                maybe()
                fee = coins() + coins()
                bits(64 + 32)
            } else {
                require(!flag()) { "Unsupported message" } // events that contracts write down for the outside
                address()
                to = address()
                coins()
            }
            if (flag()) {
                if (flag()) ref() else { if (flag()) bits(5); if (flag()) bits(2); repeat(3) { maybe() } }
            }
            Message(c.name, from, to, outside, value, bounced, if (flag()) ref() else rest(), fee)
        }
    }
}

/** A transaction, read from the original bytes, whose hash is its ID. [time] is in milliseconds. */
internal class TonTx(val hash: String, val lt: BigInteger, val time: Long, val fee: BigInteger, val into: Message?, val out: List<Message>) {
    /** The ID that the wallet gave to an order, or null when the transaction was not started by the owner. */
    val order: String? get() = into?.takeIf { it.external }?.to?.let { Order.id(it, into.body) }

    /** The number that the wallet gave to an order. It follows the signature, the number of the wallet and the end of the order. */
    val seqno: Long? get() = into?.takeIf { it.external }?.let { runCatching { CellReader(it.body).run { bits(512 + 32 + 32); num(32) } }.getOrNull() }

    companion object {
        fun read(c: Cell): TonTx = CellReader(c).run {
            require(bits(4) == "0111") { "Not a transaction" }
            bits(256)
            val lt = uint(64)
            bits(256 + 64)
            val time = num(32) * 1000
            bits(15 + 2 + 2)
            val messages = CellReader(ref())
            val first = messages.maybe()
            val others = messages.maybe()
            val out = others?.let { values(it, 15) }.orEmpty().map { it.ref() }.filterNot { it.bits.startsWith("11") }
            TonTx(c.name, lt, time, coins(), first?.let(Message::read), out.map(Message::read))
        }

        /** The values of a dictionary, in the order of its keys. */
        private fun values(c: Cell, size: Int): List<CellReader> {
            val r = CellReader(c)
            var length = 0
            if (!r.flag()) { while (r.flag()) length++; r.bits(length) } else {
                val same = r.flag()
                if (same) r.bits(1)
                length = r.num(32 - size.countLeadingZeroBits()).toInt()
                if (!same) r.bits(length)
            }
            require(length <= size) { "The dictionary makes no sense" }
            return if (length == size) listOf(r) else values(r.ref(), size - length - 1) + values(r.ref(), size - length - 1)
        }
    }
}
