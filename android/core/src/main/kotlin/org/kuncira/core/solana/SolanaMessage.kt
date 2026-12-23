package org.kuncira.core.solana

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.Holding
import org.kuncira.core.Transfer
import org.kuncira.core.toUnsigned

private class Account(val address: String, val signer: Boolean, val writable: Boolean)
private class Instruction(val program: String, val accounts: List<Account>, val data: ByteArray)

internal fun littleEndian(value: BigInteger, size: Int): ByteArray {
    require(value.signum() >= 0 && value.bitLength() <= size * 8) { "Number out of range" }
    return ByteArray(size) { value.shiftRight(it * 8).toByte() }
}
internal fun ByteArray.fromLittleEndian(): BigInteger = reversedArray().toUnsigned()

/** The two kinds of Solana message this wallet makes: a transfer of SOL, and a transfer of a token. */
internal data class SolanaMessage(
    val owner: Address, val transfer: Transfer,
    /** The most work the transaction may cause, and the extra price for each unit of it in millionths of a lamport. */
    val units: Long, val unitPrice: BigInteger,
    /** A recent block. The network accepts the transaction only for a short time after it. */
    val blockhash: String,
    /** Only for tokens. */
    val decimals: Int? = null, val program: String? = null,
) {
    private fun instructions(): List<Instruction> {
        val (me, to) = owner.text to transfer.to.text
        val budget = listOf(
            Instruction(Programs.COMPUTE, emptyList(), byteArrayOf(2) + littleEndian(BigInteger.valueOf(units), 4)),
            Instruction(Programs.COMPUTE, emptyList(), byteArrayOf(3) + littleEndian(unitPrice, 8)),
        )
        val payer = Account(me, true, true)
        if (transfer.asset == Holding.NATIVE) return budget + Instruction(Programs.SYSTEM, listOf(payer, Account(to, false, true)), littleEndian(BigInteger.TWO, 4) + littleEndian(transfer.amount, 8))
        require(decimals != null && (program == Programs.TOKEN || program == Programs.TOKEN_2022)) { "Unsupported token" }
        val (from, into) = tokenAccount(me, transfer.asset, program) to tokenAccount(to, transfer.asset, program)
        fun read(address: String) = Account(address, false, false)
        return budget + listOf(
            // Opens the recipient's token account if there is none. It also names the recipient, and the network then checks that the account is theirs.
            Instruction(Programs.ASSOCIATED, listOf(payer, Account(into, false, true), read(to), read(transfer.asset), read(Programs.SYSTEM), read(program)), byteArrayOf(1)),
            Instruction(program, listOf(Account(from, false, true), read(transfer.asset), Account(into, false, true), Account(me, true, false)), byteArrayOf(12) + littleEndian(transfer.amount, 8) + decimals.toByte()),
        )
    }

    fun unsigned(): ByteArray {
        val steps = instructions()
        val roles = linkedMapOf(owner.text to Account(owner.text, true, true))
        for (a in steps.flatMap { listOf(Account(it.program, false, false)) + it.accounts }) roles[a.address] = Account(a.address, a.signer || roles[a.address]?.signer == true, a.writable || roles[a.address]?.writable == true)
        // The order that Solana's own library uses: letters without regard to case first, then small before capital.
        val accounts = roles.values.sortedWith(
            compareBy<Account> { if (it.address == owner.text) 0 else (if (it.signer) 1 else 3) + if (it.writable) 0 else 1 }.thenBy { it.address.lowercase() }.thenByDescending { it.address },
        )
        fun index(address: String) = accounts.indexOfFirst { it.address == address }
        return ByteArrayOutputStream().apply {
            write(accounts.count { it.signer }); write(accounts.count { it.signer && !it.writable }); write(accounts.count { !it.signer && !it.writable })
            write(size(accounts.size)); for (a in accounts) write(solanaBytes(a.address))
            write(solanaBytes(blockhash))
            write(size(steps.size))
            for (s in steps) { write(index(s.program)); write(size(s.accounts.size)); for (a in s.accounts) write(index(a.address)); write(size(s.data.size)); write(s.data) }
        }.toByteArray()
    }

    companion object {
        /** Every list in our own messages is shorter than 128, so its size is one byte. */
        private fun size(n: Int): Int { require(n < 128) { "Too long" }; return n }

        /** Reads the bytes back. It fails unless writing the result gives the same bytes again. */
        fun parse(unsigned: ByteArray): SolanaMessage {
            var at = 3 // the counts of the header follow from the rest
            fun take(size: Int): ByteArray { require(at + size <= unsigned.size) { "Truncated" }; return unsigned.copyOfRange(at, at + size).also { at += size } }
            fun count(): Int = take(1)[0].toInt().also { require(it >= 0) { "Unsupported transaction" } }
            val accounts = List(count()) { solanaText(take(32)) }
            val blockhash = solanaText(take(32))
            fun account(index: Byte): String = requireNotNull(accounts.getOrNull(index.toInt())) { "Unsupported transaction" }
            val steps = List(count()) { Triple(account(take(1)[0]), take(count()).map(::account), take(count())) }
            require(steps.size >= 3 && steps[0].third.size == 5 && steps[1].third.size == 9 && accounts.isNotEmpty()) { "Unsupported transaction" }
            val (program, parties, data) = steps.last()
            val (transfer, decimals) = if (program == Programs.SYSTEM) {
                require(data.size == 12 && parties.size == 2) { "Unsupported transaction" }
                Transfer(solanaAddress(parties[1]), Holding.NATIVE, data.copyOfRange(4, 12).fromLittleEndian()) to null
            } else {
                val named = steps[2].second
                require(data.size == 10 && named.size == 6) { "Unsupported transaction" }
                Transfer(solanaAddress(named[2]), named[3], data.copyOfRange(1, 9).fromLittleEndian()) to data[9].toInt()
            }
            val message = SolanaMessage(solanaAddress(accounts[0]), transfer, steps[0].third.copyOfRange(1, 5).fromLittleEndian().toLong(), steps[1].third.copyOfRange(1, 9).fromLittleEndian(), blockhash, decimals, program.takeIf { decimals != null })
            require(message.unsigned().contentEquals(unsigned)) { "Unsupported transaction" }
            return message
        }

        /** One signature and the message, as servers accept them. */
        fun signed(unsigned: ByteArray, signature: ByteArray): String { require(signature.size == 64); return base64(byteArrayOf(1) + signature + unsigned) }
    }
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
internal fun base64(data: ByteArray): String = kotlin.io.encoding.Base64.encode(data)
@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
internal fun fromBase64(text: String): ByteArray = kotlin.io.encoding.Base64.decode(text)
