package org.kuncira.core

import java.math.BigInteger

data class Separators(val group: Char, val decimal: Char)

/** Amounts are integers in base units. Text is parsed strictly and never rounded. */
object Amount {
    private val pattern = Regex("([0-9]+\\.?[0-9]*|\\.[0-9]+)")

    fun parse(text: String, decimals: Int): BigInteger? {
        if (!pattern.matches(text)) return null
        val whole = text.substringBefore('.')
        val part = text.substringAfter('.', "")
        if (part.length > decimals) return null
        return BigInteger(whole.ifEmpty { "0" } + part.padEnd(decimals, '0'))
    }

    fun plain(value: BigInteger, decimals: Int): String {
        val digits = value.toString().padStart(decimals + 1, '0')
        val part = digits.takeLast(decimals).trimEnd('0')
        return digits.dropLast(decimals) + if (part.isEmpty()) "" else ".$part"
    }

    /** For lists. Extra digits are cut, not rounded up, so a balance never looks larger than it is. */
    fun show(value: BigInteger, decimals: Int, s: Separators, maxDigits: Int = 6): String {
        val text = plain(value, decimals)
        val whole = text.substringBefore('.')
        val part = text.substringAfter('.', "").take(maxDigits).trimEnd('0')
        if (value.signum() > 0 && whole == "0" && part.isEmpty()) return "<0${s.decimal}${"0".repeat(maxDigits - 1)}1"
        return group(whole, s) + if (part.isEmpty()) "" else s.decimal + part
    }

    /** Every digit, for the confirmation screen. */
    fun exact(value: BigInteger, decimals: Int, s: Separators): String = show(value, decimals, s, maxOf(decimals, 1))

    fun cents(cents: BigInteger, s: Separators): String {
        val (whole, part) = cents.divideAndRemainder(BigInteger.valueOf(100))
        return group(whole.toString(), s) + s.decimal + part.toString().padStart(2, '0')
    }

    /** Value in US cents, from a Chainlink price with 8 decimals. */
    fun toCents(value: BigInteger, decimals: Int, price: BigInteger): BigInteger = value * price / BigInteger.TEN.pow(decimals + 6)

    private fun group(whole: String, s: Separators) = whole.reversed().chunked(3).joinToString(s.group.toString()).reversed()
}
