package org.kuncira.core

import java.text.Normalizer

internal fun clean(text: String, max: Int) = Normalizer.normalize(text, Normalizer.Form.NFKC).replace(Regex("[\\p{C}\\p{Zl}\\p{Zp}]"), "").trim().take(max)

/** Letters of other alphabets that look like Latin ones. */
private val twins = "АВСЕНІЈКМОРЅТУХՍΑΒΕΖΗΙΚΜΝΟΡΤΥΧϹ₮".zip("ABCEHIJKMOPSTYXUABEZHIKMNOPTYXCT").toMap()
/** What a name looks like at a glance. Letters that are not known here become a question mark. */
private fun look(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).uppercase().replace(Regex("\\p{M}"), "")
    .map { twins[it] ?: it }.joinToString("").replace(Regex("[^\\p{L}\\p{N}]"), "").replace(Regex("[^A-Z0-9]"), "?")

/** Whether a name could pass for an official coin. After an amount, "000 USDC" would read like a thousand times as much. */
internal fun imitates(network: Network, name: String): Boolean {
    val text = look(name).replace(Regex("^[\\d?]+(?=[A-Z])")) { it.value.filterNot(Char::isDigit) }
    val official = (network.tokens.map { it.symbol } + network.native.symbol + listOf("USDC", "USDT", "ETH")).map(::look)
    return official.any { o -> o.length == text.length && text.indices.all { text[it] == o[it] || text[it] == '?' } && text.count { it != '?' } * 2 >= o.length }
}

/** What a pasted token contract says about itself. Names are untrusted text. */
internal fun describeToken(network: Network, address: Address, symbol: String, name: String, decimals: Int, program: String? = null): FoundToken? {
    val short = clean(symbol, 12)
    if (short.isEmpty() || decimals !in 0..36) return null
    val token = Token(short, clean(name, 40).ifEmpty { short }, decimals, address.text, null, custom = true, program = program)
    return FoundToken(token, when {
        network.tokens.any { it.address == address.text } -> FoundToken.Warning.KNOWN
        imitates(network, short) -> FoundToken.Warning.IMPOSTOR
        else -> FoundToken.Warning.NONE
    })
}
