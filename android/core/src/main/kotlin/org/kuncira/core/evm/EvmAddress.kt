package org.kuncira.core.evm

import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Family
import org.kuncira.core.hexToBytes
import org.kuncira.core.keccak256
import org.kuncira.core.toHex

/** The checksummed form of an address (EIP-55). */
fun evmAddress(bytes: ByteArray): Address {
    require(bytes.size == 20) { "An address has 20 bytes" }
    val lower = bytes.toHex().drop(2)
    val hash = keccak256(lower.encodeToByteArray()).toHex().drop(2)
    return Address(Family.EVM, "0x" + String(CharArray(40) { if (Character.digit(hash[it], 16) >= 8) lower[it].uppercaseChar() else lower[it] }))
}
internal fun evmAddress(hex: String): Address = evmAddress(hex.hexToBytes())
/** The address of an uncompressed public key. */
internal fun evmAddressOf(publicKey: ByteArray): Address = evmAddress(keccak256(publicKey.copyOfRange(1, 65)).copyOfRange(12, 32))
internal val Address.bytes: ByteArray get() { check(family == Family.EVM); return text.hexToBytes() }

internal fun checkEvm(input: String): AddressCheck {
    val text = input.trim()
    if (!text.startsWith("0x")) return AddressCheck.Invalid(AddressCheck.Problem.PREFIX)
    val body = text.drop(2)
    if (!body.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return AddressCheck.Invalid(AddressCheck.Problem.CHARACTER)
    if (body.length < 40) return AddressCheck.Invalid(AddressCheck.Problem.SHORT, 40 - body.length)
    if (body.length > 40) return AddressCheck.Invalid(AddressCheck.Problem.LONG, body.length - 40)
    if (body.all { it == '0' }) return AddressCheck.Invalid(AddressCheck.Problem.ZERO)
    val address = evmAddress(body.hexToBytes())
    val plain = body.none { it in 'A'..'F' }
    return if (plain || address.text == text) AddressCheck.Valid(address) else AddressCheck.Invalid(AddressCheck.Problem.CHECKSUM)
}
