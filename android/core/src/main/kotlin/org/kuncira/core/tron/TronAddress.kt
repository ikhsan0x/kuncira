package org.kuncira.core.tron

import fr.acinq.bitcoin.Base58Check
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Family
import org.kuncira.core.keccak256

private const val PREFIX: Byte = 0x41

/** The address of the 20 bytes that TRON shares with Ethereum. */
internal fun tronAddress(core: ByteArray): Address {
    require(core.size == 20) { "An address has 20 bytes" }
    return Address(Family.TRON, Base58Check.encode(PREFIX, core))
}
/** From the 21 bytes used in transactions. */
internal fun tronAddressFull(bytes: ByteArray): Address {
    require(bytes.size == 21 && bytes[0] == PREFIX) { "Not a TRON address" }
    return tronAddress(bytes.copyOfRange(1, 21))
}
internal fun tronAddressOf(publicKey: ByteArray): Address = tronAddress(keccak256(publicKey.copyOfRange(1, 65)).copyOfRange(12, 32))

/** The 20 bytes that contracts use. */
internal val Address.core: ByteArray get() { check(family == Family.TRON); return Base58Check.decode(text).second }
internal val Address.full: ByteArray get() = byteArrayOf(PREFIX) + core

internal fun checkTron(input: String): AddressCheck {
    val text = input.trim()
    if (!text.startsWith("T")) return AddressCheck.Invalid(AddressCheck.Problem.PREFIX)
    if (!text.all { it in "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz" }) return AddressCheck.Invalid(AddressCheck.Problem.CHARACTER)
    if (text.length < 34) return AddressCheck.Invalid(AddressCheck.Problem.SHORT, 34 - text.length)
    if (text.length > 34) return AddressCheck.Invalid(AddressCheck.Problem.LONG, text.length - 34)
    val (prefix, core) = runCatching { Base58Check.decode(text) }.getOrNull() ?: return AddressCheck.Invalid(AddressCheck.Problem.CHECKSUM)
    if (prefix != PREFIX || core.size != 20) return AddressCheck.Invalid(AddressCheck.Problem.CHECKSUM)
    if (core.all { it == 0.toByte() }) return AddressCheck.Invalid(AddressCheck.Problem.ZERO)
    return AddressCheck.Valid(tronAddress(core))
}
