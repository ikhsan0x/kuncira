package org.kuncira.core.sui

import org.bouncycastle.crypto.digests.Blake2bDigest
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.AddressCheck.Problem
import org.kuncira.core.Family
import org.kuncira.core.hexToBytes
import org.kuncira.core.toHex

internal fun blake2b(vararg parts: ByteArray): ByteArray = Blake2bDigest(256).run { for (p in parts) update(p, 0, p.size); ByteArray(32).also { val _ = doFinal(it, 0) } }
internal fun suiBytes(address: String): ByteArray { require(Regex("0x[0-9a-f]{64}").matches(address)) { "Not a Sui address" }; return address.hexToBytes() }
/** The byte 0 stands for Ed25519, the kind of key that this wallet uses. */
internal fun suiAddressOfKey(publicKey: ByteArray): String = blake2b(byteArrayOf(0), publicKey).toHex()

/** Sui addresses have no checksum, so a wrong letter can only be noticed when the length changes. */
internal fun checkSui(family: Family, input: String): AddressCheck {
    val text = input.trim()
    return when {
        !text.startsWith("0x", ignoreCase = true) -> AddressCheck.Invalid(Problem.PREFIX)
        !Regex("0x[0-9a-f]*", RegexOption.IGNORE_CASE).matches(text) -> AddressCheck.Invalid(Problem.CHARACTER)
        text.length < 66 -> AddressCheck.Invalid(Problem.SHORT, 66 - text.length)
        text.length > 66 -> AddressCheck.Invalid(Problem.LONG, text.length - 66)
        // Short numbers belong to the system. Nobody has a key for them.
        text.drop(2).startsWith("0".repeat(48)) -> AddressCheck.Invalid(Problem.ZERO)
        else -> AddressCheck.Valid(Address(family, text.lowercase()))
    }
}

internal val SUI = "0x${"2".padStart(64, '0')}::sui::SUI"
/** The name of a coin in full. Coins with parameters, such as shares of a pool, are not supported. */
internal fun coinType(input: String): String? = Regex("0x([0-9a-fA-F]{1,64})::([A-Za-z]\\w{0,60})::([A-Za-z]\\w{0,60})").matchEntire(input.trim())?.destructured?.let { (id, module, name) -> "0x${id.lowercase().padStart(64, '0')}::$module::$name" }
