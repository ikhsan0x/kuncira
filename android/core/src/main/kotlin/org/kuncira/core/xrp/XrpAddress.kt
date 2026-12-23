package org.kuncira.core.xrp

import fr.acinq.bitcoin.Base58
import fr.acinq.bitcoin.Crypto
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.AddressCheck.Problem
import org.kuncira.core.Family

/** [long] is how an address with a destination tag begins, and [letter] the same as text. */
internal class XrpNet(val family: Family, val label: String, val testnet: Boolean, val type: Int, val letter: Char, val long: List<Int>)
internal val MAINNET = XrpNet(Family.XRP, "XRP Ledger", false, 144, 'X', listOf(0x05, 0x44))
/** Payments do not name their network. With keys of another path, one of test coins can never be repeated with real ones. */
internal val TESTNET = XrpNet(Family.XRP_TESTNET, "XRP Ledger Testnet", true, 1, 'T', listOf(0x04, 0x93))

/** The same digits as Bitcoin's, in another order. */
private const val OURS = "rpshnaf39wBUDNEGHJKLM4PQRST7VWXYZ2bcdeCg65jkm8oFqi1tuvAxyz"
private const val THEIRS = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
private fun checksum(bytes: ByteArray) = Crypto.sha256(Crypto.sha256(bytes)).copyOf(4)
/** Bytes whose last four prove the others, or null. */
private fun open(text: String, size: Int): ByteArray? {
    if (!text.all { it in OURS }) return null
    val bytes = Base58.decode(text.map { THEIRS[OURS.indexOf(it)] }.joinToString(""))
    return bytes.takeIf { it.size == size + 4 }?.copyOf(size)?.takeIf { bytes.copyOfRange(size, size + 4).contentEquals(checksum(it)) }
}

internal fun formatAccount(id: ByteArray): String {
    require(id.size == 20) { "Not an account" }
    val body = byteArrayOf(0) + id
    return Base58.encode(body + checksum(body)).map { OURS[THEIRS.indexOf(it)] }.joinToString("")
}
internal fun parseAccount(text: String): ByteArray = requireNotNull(open(text, 21)?.takeIf { it[0].toInt() == 0 }) { "Not an address" }.copyOfRange(1, 21)
/** The account that belongs to a compressed public key. */
internal fun accountOfKey(publicKey: ByteArray): String = formatAccount(Crypto.hash160(publicKey))

internal fun XrpNet.check(input: String): AddressCheck {
    val text = input.trim()
    val long = text.startsWith(letter)
    fun no(problem: Problem) = AddressCheck.Invalid(problem)
    if (!long && !text.startsWith('r')) return no(Problem.PREFIX)
    if (!text.all { it in OURS }) return no(Problem.CHARACTER)
    if (if (long) text.length != 47 else text.length !in 25..35) return no(Problem.LENGTH)
    if (!long) {
        val id = open(text, 21)?.takeIf { it[0].toInt() == 0 } ?: return no(Problem.CHECKSUM)
        // Nobody has the keys of the accounts zero and one.
        return if (id.dropLast(1).all { it.toInt() == 0 } && id.last() in 0..1) no(Problem.ZERO) else AddressCheck.Valid(Address(family, text))
    }
    // Two bytes for the network, the account, one byte that says whether there is a tag, and the tag in eight bytes.
    val b = open(text, 31)?.map { it.toInt() and 255 } ?: return no(Problem.CHECKSUM)
    if (b.take(2) != this.long || b[22] !in 0..1 || b.drop(27).any { it != 0 } || (b[22] == 0 && b.drop(23).any { it != 0 })) return no(Problem.CHECKSUM)
    val bytes = ByteArray(31) { b[it].toByte() }
    val tag = if (b[22] == 1) ByteBuffer.wrap(bytes, 23, 4).order(ByteOrder.LITTLE_ENDIAN).getInt().toUInt().toString() else null
    return check(formatAccount(bytes.copyOfRange(2, 22))).let { if (it is AddressCheck.Valid) it.copy(memo = tag) else it }
}

/** Null when there is none. */
internal fun parseTag(text: String): Long? {
    if (text.isEmpty()) return null
    require(Regex("0|[1-9]\\d{0,9}").matches(text) && text.toLong() <= 0xffff_ffffL) { "Not a destination tag" }
    return text.toLong()
}
