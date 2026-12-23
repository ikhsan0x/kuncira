package org.kuncira.core.ton

import java.util.Base64
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.AddressCheck.Problem
import org.kuncira.core.Family
import org.kuncira.core.hexToBytes

/**
 * One of TON's networks. Test addresses begin with other letters. [walletId] is a number inside every wallet and every transfer. It must
 * differ between the networks, or a transfer of test coins could be repeated with real ones.
 */
internal class TonNet(val family: Family, val label: String, val test: Boolean, val walletId: Long)
internal val MAINNET = TonNet(Family.TON, "TON", false, 698983191)
internal val TESTNET = TonNet(Family.TON_TESTNET, "TON Testnet", true, 698983188)

private fun crc16(data: ByteArray): ByteArray {
    var crc = 0
    for (b in data) { crc = crc xor ((b.toInt() and 255) shl 8); repeat(8) { crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xffff } }
    return byteArrayOf((crc shr 8).toByte(), crc.toByte())
}

/** TON writes one account in several ways. Inside, an account is always `workchain:hash`. People see 48 characters with a checksum. */
internal class ParsedAddress(val account: String)

/** Null when the checksum is wrong, or when the account is not on the chain where wallets are. */
internal fun parseTonAddress(text: String): ParsedAddress? {
    if (!Regex("[A-Za-z0-9_-]{48}").matches(text)) return null
    val bytes = Base64.getUrlDecoder().decode(text)
    val kind = bytes[0].toInt() and 0x7f
    if (!crc16(bytes.copyOf(34)).contentEquals(bytes.copyOfRange(34, 36)) || kind !in setOf(0x11, 0x51) || bytes[1].toInt() != 0) return null
    return ParsedAddress("0:${bytes.copyOfRange(2, 34).plainHex()}")
}
/** [bounce] asks the network to send coins back when no contract is there to take them. Addresses of wallets are shown without it. */
internal fun TonNet.format(account: String, bounce: Boolean = false): Address {
    val (chain, hash) = account.split(':')
    val body = byteArrayOf(((if (bounce) 0x11 else 0x51) or (if (test) 0x80 else 0)).toByte(), chain.toInt().toByte()) + hash.hexToBytes()
    return Address(family, Base64.getUrlEncoder().encodeToString(body + crc16(body)))
}
internal val Address.account: String get() = requireNotNull(parseTonAddress(text)) { "Not an address" }.account

internal fun TonNet.check(input: String): AddressCheck {
    // Two characters exist in two forms.
    val text = input.trim().replace('+', '-').replace('/', '_')
    // Test coins are often sent to addresses in the form of the main network. The other way round is a mistake.
    val starts = if (test) listOf("UQ", "EQ", "0Q", "kQ") else listOf("UQ", "EQ")
    return when {
        !Regex("[A-Za-z0-9_-]*").matches(text) -> AddressCheck.Invalid(Problem.CHARACTER)
        starts.none { text.startsWith(it) } -> AddressCheck.Invalid(Problem.PREFIX)
        text.length != 48 -> AddressCheck.Invalid(Problem.LENGTH)
        parseTonAddress(text) == null -> AddressCheck.Invalid(Problem.CHECKSUM)
        else -> AddressCheck.Valid(Address(family, text))
    }
}
