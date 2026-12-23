package org.kuncira.core.solana

import fr.acinq.bitcoin.Base58
import fr.acinq.bitcoin.Crypto
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Family

internal object Programs {
    const val SYSTEM = "11111111111111111111111111111111"
    const val COMPUTE = "ComputeBudget111111111111111111111111111111"
    const val TOKEN = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
    const val TOKEN_2022 = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"
    const val ASSOCIATED = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL"
    const val METADATA = "metaqbxxUerdq28cj1RbAWkYQm3ybzjb6a8bt518x1s"
}

/** The 32 bytes of an address, of a block, or of a program. */
internal fun solanaBytes(text: String): ByteArray = Base58.decode(text).also { require(it.size == 32) { "Not a Solana address" } }
internal fun solanaText(bytes: ByteArray): String { require(bytes.size == 32) { "Not a Solana address" }; return Base58.encode(bytes) }
internal fun solanaAddress(text: String): Address { solanaBytes(text); return Address(Family.SOLANA, text) }

/** True for the address of a key pair. Programs own the addresses that are not on the curve. */
internal fun onCurve(address: String): Boolean = Ed25519.validatePublicKeyPartial(solanaBytes(address), 0)

/** Solana addresses have no checksum, so a wrong letter can only be noticed when the length changes. */
internal fun checkSolana(input: String): AddressCheck {
    val text = input.trim()
    if (!text.all { it in "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz" }) return AddressCheck.Invalid(AddressCheck.Problem.CHARACTER)
    if (text.length !in 32..44 || Base58.decode(text).size != 32) return AddressCheck.Invalid(AddressCheck.Problem.LENGTH)
    return if (text == Programs.SYSTEM) AddressCheck.Invalid(AddressCheck.Problem.ZERO) else AddressCheck.Valid(Address(Family.SOLANA, text))
}

/** An address that belongs to a program, computed from its seeds. */
internal fun programAddress(seeds: List<ByteArray>, program: String): String {
    val start = seeds.fold(ByteArray(0), ByteArray::plus)
    val end = solanaBytes(program) + "ProgramDerivedAddress".encodeToByteArray()
    for (bump in 255 downTo 0) { val address = solanaText(Crypto.sha256(start + bump.toByte() + end)); if (!onCurve(address)) return address }
    error("No program address")
}
/** The account that holds one kind of token for one owner. */
internal fun tokenAccount(owner: String, mint: String, program: String): String = programAddress(listOf(solanaBytes(owner), solanaBytes(program), solanaBytes(mint)), Programs.ASSOCIATED)
internal fun metadataAccount(mint: String): String = programAddress(listOf("metadata".encodeToByteArray(), solanaBytes(Programs.METADATA), solanaBytes(mint)), Programs.METADATA)
