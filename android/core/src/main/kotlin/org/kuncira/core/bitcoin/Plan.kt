package org.kuncira.core.bitcoin

import fr.acinq.bitcoin.ByteVector
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.Satoshi
import fr.acinq.bitcoin.ScriptWitness
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.SigVersion
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxId
import fr.acinq.bitcoin.TxIn
import fr.acinq.bitcoin.TxOut
import fr.acinq.secp256k1.Secp256k1
import kotlinx.serialization.Serializable
import org.kuncira.core.Address
import org.kuncira.core.Secp256k1Key
import org.kuncira.core.Signed
import org.kuncira.core.hexToBytes
import org.kuncira.core.json
import org.kuncira.core.toHex

private const val SEQUENCE = 0xffff_fffdL
private fun ByteArray.plainHex() = toHex().drop(2)
/** Fails when anything is left over, so that one text always means one transaction. */
internal fun parseTransaction(hex: String): Transaction = Transaction.read(hex).also { require(Transaction.write(it).plainHex() == hex) { "Not a transaction" } }

/**
 * Payments out of Litecoin's private side (MWEB) are marked in a way that libraries do not know: a bit beside the one for signatures, and
 * more data before the lock time. The ID does not cover either of them, so both can be left out.
 */
internal fun withoutMweb(hex: String): String {
    val b = hex.hexToBytes()
    require(b.size > 10) { "Not a transaction" }
    if (b[4].toInt() != 0 || b[5].toInt() and 8 == 0) return hex
    val data = java.nio.ByteBuffer.wrap(b, 6, b.size - 10).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    fun skip(n: Int) { require(n in 0..data.remaining()) { "Not a transaction" }; data.position(data.position() + n) }
    fun count(): Int { require(data.hasRemaining()) { "Not a transaction" }; return when (val n = data.get().toInt() and 255) { 253 -> { require(data.remaining() > 1) { "Not a transaction" }; data.getShort().toInt() and 65535 }; 254, 255 -> throw IllegalArgumentException("Not a transaction"); else -> n } }
    repeat(count()) { skip(36); skip(count()); skip(4) }
    repeat(count()) { skip(8); skip(count()) }
    return (b.copyOf(4) + b.copyOfRange(6, data.position()) + b.copyOfRange(b.size - 4, b.size)).plainHex()
}

/** A transaction together with everything that proves what it does. The wallet signs a plan only after it has read it back. */
@Serializable
internal class Plan(
    /** The transaction without signatures. */
    val tx: String,
    /** For every input, the key that owns it, and the whole transaction it comes from. */
    val inputs: List<Source>,
    /** The output that comes back to this account, and the number of its key. */
    val change: List<Int>?,
) {
    @Serializable
    class Source(val path: List<Int>, val from: String)
    class Input(val spot: Spot, val script: ByteArray, val value: Long)
    class Output(val script: ByteArray, val value: Long)
    class Coin(val txid: String, val vout: Int, val spot: Spot, val from: String)
    class Reading(val transaction: Transaction, val inputs: List<Input>, val to: Address, val amount: Long, val fee: Long)

    companion object {
        fun write(coins: List<Coin>, outputs: List<Output>, change: List<Int>?): ByteArray {
            // The sequence number allows a replacement with a higher fee. The lock time is zero, so that the transaction is valid at once.
            // A height from a server would let that server hold it back until later.
            val transaction = Transaction(2, coins.map { TxIn(OutPoint(TxId(it.txid), it.vout.toLong()), ByteArray(0), SEQUENCE) }, outputs.map { TxOut(Satoshi(it.value), it.script) }, 0)
            return json.encodeToString(Plan(Transaction.write(transaction).plainHex(), coins.map { Source(listOf(it.spot.branch, it.spot.index), it.from) }, change)).encodeToByteArray()
        }

        /**
         * Finds out what a plan does, trusting nothing in it. Amounts come from the earlier transactions, whose hashes are part of the
         * transaction itself, so a server cannot hide a high fee. Change must go to a key of the same account.
         */
        fun read(coin: org.kuncira.core.bitcoin.Coin, owner: Address, unsigned: ByteArray): Reading {
            val text = unsigned.decodeToString()
            val plan = json.decodeFromString<Plan>(text)
            require(json.encodeToString(plan) == text) { "Unsupported transaction" }
            val transaction = parseTransaction(plan.tx)
            require(transaction.version == 2L && transaction.lockTime == 0L && !transaction.hasWitness && transaction.txIn.isNotEmpty() && transaction.txIn.size == plan.inputs.size) { "Unsupported transaction" }
            require(transaction.txIn.map { it.outPoint }.toSet().size == plan.inputs.size && transaction.txIn.all { it.signatureScript.isEmpty() && it.sequence == SEQUENCE }) { "Unsupported transaction" }
            val inputs = transaction.txIn.zip(plan.inputs) { input, source ->
                val earlier = parseTransaction(source.from)
                val spent = earlier.txOut.getOrNull(input.outPoint.index.toInt())
                require(earlier.txid == input.outPoint.txid && spent != null) { "An input does not match its transaction" }
                require(source.path.size == 2 && source.path[0] in 0..1 && source.path[1] >= 0) { "Unsupported transaction" }
                val spot = Spot(source.path[0], source.path[1])
                val script = spent.publicKeyScript.toByteArray()
                check(script.contentEquals(coin.script(owner, spot))) { "Another account" }
                Input(spot, script, spent.amount.sat)
            }
            val outputs = transaction.txOut
            require(outputs.size == if (plan.change == null) 1 else 2) { "Unsupported transaction" }
            val back = plan.change?.let { (at, index) ->
                check(outputs.getOrNull(at)?.publicKeyScript?.toByteArray().contentEquals(coin.script(owner, Spot(if (coin.legacy) 0 else 1, index)))) { "The change goes to another account" }
                at
            }
            val target = outputs.withIndex().first { it.index != back }.value
            val fee = inputs.sumOf { it.value } - outputs.sumOf { it.amount.sat }
            val to = requireNotNull(coin.addressOf(target.publicKeyScript.toByteArray())) { "Unsupported transaction" }
            require(fee > 0 && target.amount.sat > 0 && outputs.all { it.amount.sat >= 0 }) { "Unsupported transaction" }
            return Reading(transaction, inputs, Address(coin.family, to), target.amount.sat, fee)
        }

        /** [key] gives the private key of a path. It is wiped after its signature. */
        fun sign(coin: org.kuncira.core.bitcoin.Coin, reading: Reading, key: (Spot) -> Secp256k1Key): Signed {
            if (coin.legacy) return signLegacy(reading, key)
            val witnesses = reading.inputs.mapIndexed { i, input ->
                // The script that belongs to a key hash: OP_DUP OP_HASH160 <20 bytes> OP_EQUALVERIFY OP_CHECKSIG.
                val code = byteArrayOf(0x76, 0xa9.toByte(), 20) + input.script.copyOfRange(2, 22) + byteArrayOf(0x88.toByte(), 0xac.toByte())
                val hash = reading.transaction.hashForSigning(i, code, SigHash.SIGHASH_ALL, Satoshi(input.value), SigVersion.SIGVERSION_WITNESS_V0)
                key(input.spot).use {
                    val signature = it.sign(hash)
                    ScriptWitness(listOf(ByteVector(Secp256k1.compact2der(signature.r + signature.s) + SigHash.SIGHASH_ALL.toByte()), ByteVector(Secp256k1.pubKeyCompress(it.publicKey))))
                }
            }
            val signed = reading.transaction.updateWitnesses(witnesses)
            check(signed.txid == reading.transaction.txid) { "The signed transaction differs" }
            return Signed(Transaction.write(signed).plainHex(), signed.txid.toString())
        }

        /** In the oldest form, a signature covers the transaction with the script of the coin in its place, and the ID covers the signatures. */
        private fun signLegacy(reading: Reading, key: (Spot) -> Secp256k1Key): Signed {
            val proofs = reading.inputs.mapIndexed { i, input ->
                val hash = reading.transaction.hashForSigning(i, input.script, SigHash.SIGHASH_ALL)
                key(input.spot).use {
                    val signature = it.sign(hash)
                    val parts = listOf(Secp256k1.compact2der(signature.r + signature.s) + SigHash.SIGHASH_ALL.toByte(), Secp256k1.pubKeyCompress(it.publicKey))
                    parts.fold(ByteArray(0)) { all, part -> all + part.size.toByte() + part }
                }
            }
            val signed = proofs.foldIndexed(reading.transaction) { i, made, proof -> made.updateSigScript(i, proof) }
            return Signed(Transaction.write(signed).plainHex(), signed.txid.toString())
        }
    }
}
