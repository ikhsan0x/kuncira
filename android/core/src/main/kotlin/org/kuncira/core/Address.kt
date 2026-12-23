package org.kuncira.core

/** An address that [ChainKind.check] accepted, in the one form the app shows. */
@ConsistentCopyVisibility
data class Address internal constructor(val family: Family, val text: String) {
    val short: String get() = shortAddress(text)

    /** Groups of four characters, for comparing an address by eye. The "0x" of an EVM address stays with its first group. */
    val groups: List<String> get() = if (text.startsWith("0x")) listOf(text.take(6)) + text.drop(6).chunked(4) else text.chunked(4)

    /** The digits of an EVM address, or of the hash of any other address. */
    private val digits: String get() = if (text.startsWith("0x")) text.drop(2) else keccak256(text.encodeToByteArray()).toHex().drop(2)

    /** Tooth depths of the account key, see docs/account-key.md. */
    fun depths(count: Int = 7): List<Int> = digits.take(count).map { Character.digit(it, 16) % 5 }

    override fun toString(): String = text
}

fun shortAddress(text: String): String = text.take(6) + "…" + text.takeLast(4)

sealed interface AddressCheck {
    /** A payment link can hold a memo too. */
    data class Valid(val address: Address, val memo: String? = null) : AddressCheck
    data class Invalid(val problem: Problem, val count: Int = 0) : AddressCheck
    enum class Problem { PREFIX, SHORT, LONG, CHARACTER, CHECKSUM, ZERO, LENGTH }
    val orNull: Address? get() = (this as? Valid)?.address
}
