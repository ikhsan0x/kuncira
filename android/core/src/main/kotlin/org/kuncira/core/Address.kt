package org.kuncira.core

/** An account or contract address in its checksummed form (EIP-55). It can only be made from valid input. */
@JvmInline
value class Address private constructor(val text: String) {
    val bytes: ByteArray get() = text.hexToBytes()
    val short: String get() = text.take(6) + "…" + text.takeLast(4)

    /** Groups of four characters, for comparing an address by eye. */
    val groups: List<String> get() = listOf(text.take(6)) + text.drop(6).chunked(4)

    /** Tooth depths of the account key, see docs/account-key.md. */
    fun depths(count: Int = 7): List<Int> = text.drop(2).take(count).map { Character.digit(it, 16) % 5 }

    override fun toString(): String = text

    companion object {
        fun of(bytes: ByteArray): Address {
            require(bytes.size == 20) { "An address has 20 bytes" }
            val lower = bytes.toHex().drop(2)
            val hash = keccak256(lower.encodeToByteArray()).toHex().drop(2)
            return Address("0x" + String(CharArray(40) { if (Character.digit(hash[it], 16) >= 8) lower[it].uppercaseChar() else lower[it] }))
        }
    }
}

sealed interface AddressCheck {
    data class Valid(val address: Address) : AddressCheck
    data class Invalid(val problem: Problem, val count: Int = 0) : AddressCheck
    enum class Problem { PREFIX, SHORT, LONG, CHARACTER, CHECKSUM, ZERO }
}

fun checkAddress(input: String): AddressCheck {
    val text = input.trim()
    if (!text.startsWith("0x")) return AddressCheck.Invalid(AddressCheck.Problem.PREFIX)
    val body = text.drop(2)
    if (!body.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return AddressCheck.Invalid(AddressCheck.Problem.CHARACTER)
    if (body.length < 40) return AddressCheck.Invalid(AddressCheck.Problem.SHORT, 40 - body.length)
    if (body.length > 40) return AddressCheck.Invalid(AddressCheck.Problem.LONG, body.length - 40)
    if (body.all { it == '0' }) return AddressCheck.Invalid(AddressCheck.Problem.ZERO)
    val address = Address.of(body.hexToBytes())
    val plain = body.none { it in 'A'..'F' }
    return if (plain || address.text == text) AddressCheck.Valid(address) else AddressCheck.Invalid(AddressCheck.Problem.CHECKSUM)
}

/** A QR code can hold a bare address or an EIP-681 link. Anything beyond the address is ignored. */
fun addressFromScan(text: String): AddressCheck =
    checkAddress(text.trim().replace(Regex("^ethereum:(pay-)?", RegexOption.IGNORE_CASE), "").split('@', '/', '?').first())

fun addressOrNull(text: String): Address? = (checkAddress(text) as? AddressCheck.Valid)?.address
