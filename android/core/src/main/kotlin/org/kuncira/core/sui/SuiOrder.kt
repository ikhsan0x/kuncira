package org.kuncira.core.sui

import fr.acinq.bitcoin.Base58
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.util.Base64
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.kuncira.core.Signed
import org.kuncira.core.ed25519Public
import org.kuncira.core.toHex

/** One version of a coin object. */
internal data class Ref(val id: String, val version: BigInteger, val digest: String)

/**
 * A transfer on Sui, in its own format (BCS). Only three small programs are ever written, and every other one is refused.
 * [coins] are the coin objects to take the [amount] of [coin] from, and [held] is how much comes from the balance that the address itself
 * holds. [gas] are the SUI objects that pay the fee. When there are none, the balance of the address pays it. The transfer works from the
 * [first] to the [last] of these epochs, which take a day each. [nonce] makes two equal transfers different, and is only used without [gas].
 */
internal data class SuiOrder(
    val sender: String, val to: String, val coin: String, val amount: BigInteger, val coins: List<Ref>, val held: BigInteger, val gas: List<Ref>, val price: BigInteger, val budget: BigInteger, val first: Long, val last: Long, val nonce: Long,
) {
    /** [chain] is the first block of the network. */
    fun encode(chain: String): ByteArray {
        val takes = held.signum() > 0
        // SUI is cut from the coins that pay the fee anyway.
        val simple = coin == SUI && coins.isEmpty() && !takes && gas.isNotEmpty()
        val whole = !simple && coins.isEmpty()
        require(amount.signum() > 0 && held <= amount && (!whole || held == amount)) { "Unsupported transaction" }
        val w = Writer().raw(0, 0)
        w.count(coins.size + (if (takes) 1 else 0) + (if (whole) 0 else 1) + 1)
        for (c in coins) w.raw(1, 0).ref(c)
        if (takes) w.raw(2, 0).int(held, 8).raw(0).type(coin).raw(0)
        if (!whole) w.raw(0).count(8).int(amount, 8)
        w.raw(0).count(32).raw(suiBytes(to))
        val atAmount = coins.size + if (takes) 1 else 0
        val atTo = atAmount + if (whole) 0 else 1

        val commands = mutableListOf<() -> Unit>()
        if (takes) commands += { w.call("redeem_funds", coin, listOf(input(coins.size))) }
        if (coins.isNotEmpty()) {
            val parts = (1 until coins.size).map(::input) + if (takes) listOf(result(0)) else emptyList()
            if (parts.isNotEmpty()) commands += { w.raw(3).raw(input(0)).list(parts) { w.raw(it) } }
            // This call names the coin. If a server gave another kind of coin, the network refuses the whole transfer.
            commands += { w.call("split", coin, listOf(input(0), input(atAmount))) }
        }
        if (simple) commands += { w.raw(2).raw(GAS).list(listOf(input(atAmount))) { w.raw(it) } }
        val made = commands.size - 1
        commands += { val _ = w.raw(1).list(listOf(result(made))) { w.raw(it) }.raw(input(atTo)) }
        w.list(commands) { it() }

        w.raw(suiBytes(sender)).list(gas) { w.ref(it) }.raw(suiBytes(sender)).int(price, 8).int(budget, 8)
        if (gas.isNotEmpty()) w.raw(1).int(last, 8)
        else w.raw(2, 1).int(first, 8).raw(1).int(last, 8).raw(0, 0).count(32).raw(digest(chain)).int(nonce, 4)
        return w.bytes()
    }

    companion object {
        private val FRAMEWORK = suiBytes("0x" + "2".padStart(64, '0'))
        /** What a command works with: the coin that pays the fee, an input, or the result of an earlier command. */
        private val GAS = byteArrayOf(0)
        private fun input(n: Int) = byteArrayOf(1, n.toByte(), (n shr 8).toByte())
        private fun result(n: Int) = byteArrayOf(3, n.toByte(), (n shr 8).toByte(), 0, 0)
        private fun digest(text: String) = Base58.decode(text).also { require(it.size == 32) { "Not a digest" } }
        private fun no(): Nothing = throw IllegalArgumentException("Unsupported transaction")

        private class Writer {
            private val out = ByteArrayOutputStream()
            fun bytes(): ByteArray = out.toByteArray()
            fun raw(vararg b: Int) = apply { b.forEach(out::write) }
            fun raw(b: ByteArray) = apply { out.writeBytes(b) }
            fun int(n: BigInteger, size: Int) = apply { require(n.signum() >= 0 && n.bitLength() <= size * 8) { "Out of range" }; for (i in 0 until size) out.write(n.shiftRight(8 * i).toInt() and 255) }
            fun int(n: Long, size: Int) = int(BigInteger.valueOf(n), size)
            /** A length, seven bits at a time. */
            fun count(n: Int) = apply { var v = n; while (v > 127) { out.write(v and 127 or 128); v = v shr 7 }; out.write(v) }
            fun text(s: String) = s.encodeToByteArray().let { count(it.size).raw(it) }
            fun <T> list(items: List<T>, write: (T) -> Unit) = apply { val _ = count(items.size); items.forEach(write) }
            fun ref(r: Ref) { val _ = raw(suiBytes(r.id)).int(r.version, 8).count(32).raw(digest(r.digest)) }
            /** The type of a coin: a structure without parameters. */
            fun type(coin: String) = coin.split("::").let { (id, module, name) -> raw(7).raw(suiBytes(id)).text(module).text(name).count(0) }
            fun call(name: String, coin: String, args: List<ByteArray>) { val _ = raw(0).raw(FRAMEWORK).text("coin").text(name).count(1).type(coin).list(args) { val _ = raw(it) } }
        }

        private class Reader(private val bytes: ByteArray) {
            private var at = 0
            val done get() = at == bytes.size
            fun take(n: Int): ByteArray { if (n < 0 || n > bytes.size - at) no(); return bytes.copyOfRange(at, at + n).also { at += n } }
            fun byte() = take(1)[0].toInt() and 255
            fun int(size: Int) = BigInteger(1, take(size).reversedArray())
            fun count(): Int { var n = 0; for (shift in 0..14 step 7) { val b = byte(); n = n or ((b and 127) shl shift); if (b < 128) return n }; no() }
            fun text() = take(count()).decodeToString()
            fun <T> list(read: () -> T): List<T> = List(count().also { if (it > bytes.size) no() }) { read() }
            fun expect(vararg b: Int) { for (x in b) if (byte() != x) no() }
            fun ref(): Ref { val (id, version) = take(32).toHex() to int(8); expect(32); return Ref(id, version, Base58.encode(take(32))) }
            fun type(): String { expect(7); val coin = coinType("${take(32).toHex()}::${text()}::${text()}"); expect(0); return coin ?: no() }
            fun argument() { val kind = byte(); val _ = take(when (kind) { 0 -> 0; 3 -> 4; else -> 2 }) }
        }

        /** Reads a transfer back, and refuses everything that this wallet would not write itself. */
        fun decode(bytes: ByteArray, chain: String): SuiOrder {
            val r = Reader(bytes)
            r.expect(0, 0)
            val coins = mutableListOf<Ref>()
            val pure = mutableListOf<ByteArray>()
            var held = BigInteger.ZERO
            var coin = SUI
            val _ = r.list { when (r.byte()) {
                0 -> pure += r.take(r.count())
                1 -> { r.expect(0); coins += r.ref() }
                2 -> { r.expect(0); held = r.int(8); r.expect(0); coin = r.type(); r.expect(0) }
                else -> no()
            } }
            // Only the coin is taken from the commands. All of them are compared at the end.
            val _ = r.list { when (r.byte()) {
                0 -> { val _ = r.take(32); val _ = r.text(); val _ = r.text(); r.expect(1); coin = r.type(); val _ = r.list { r.argument() } }
                1 -> { val _ = r.list { r.argument() }; r.argument() }
                2, 3 -> { r.argument(); val _ = r.list { r.argument() } }
                else -> no()
            } }
            val sender = r.take(32).toHex()
            val gas = r.list { r.ref() }
            val _ = r.take(32)
            val (price, budget) = r.int(8) to r.int(8)
            fun day() = r.int(8).also { if (it.bitLength() > 62) no() }.toLong()
            var (first, last, nonce) = Triple(0L, 0L, 0L)
            if (r.byte() == 1) last = day()
            else { r.expect(1); first = day(); r.expect(1); last = day(); r.expect(0, 0); val _ = r.take(33); nonce = r.int(4).toLong() }
            val to = pure.lastOrNull()
            if (!r.done || to?.size != 32 || pure.size > 2) no()
            val order = SuiOrder(sender, to.toHex(), coin, if (pure.size == 2) Reader(pure[0]).int(8) else held, coins, held, gas, price, budget, first, last, nonce)
            if (!order.encode(chain).contentEquals(bytes)) no()
            return order
        }

        /** The ID of a transaction, which does not depend on its signature. */
        fun idOf(bytes: ByteArray): String = Base58.encode(blake2b("TransactionData::".encodeToByteArray(), bytes))

        /** Gives the transaction and its signature, as the servers want both, with a dot between them. */
        fun sign(unsigned: ByteArray, chain: String, secret: ByteArray): Signed {
            val publicKey = ed25519Public(secret)
            check(decode(unsigned, chain).sender == suiAddressOfKey(publicKey)) { "Another account" }
            // Three bytes name the purpose of a signature.
            val message = blake2b(byteArrayOf(0, 0, 0), unsigned)
            val signature = ByteArray(64).also { Ed25519.sign(secret, 0, message, 0, message.size, it, 0) }
            val text = Base64.getEncoder()
            return Signed("${text.encodeToString(unsigned)}.${text.encodeToString(byteArrayOf(0) + signature + publicKey)}", idOf(unsigned))
        }
    }
}
