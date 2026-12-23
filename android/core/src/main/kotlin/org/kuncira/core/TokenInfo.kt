package org.kuncira.core

import java.text.Normalizer

private fun clean(text: String, max: Int) = Normalizer.normalize(text, Normalizer.Form.NFKC).replace(Regex("[\\p{C}\\p{Zl}\\p{Zp}]"), "").trim().take(max)
private fun plain(text: String) = text.uppercase().replace('₮', 'T').replace(Regex("[^A-Z0-9]"), "")

/** What a pasted token contract says about itself. Names are untrusted text. */
internal fun describeToken(network: Network, address: Address, symbol: String, name: String, decimals: Int, program: String? = null): FoundToken? {
    val short = clean(symbol, 12)
    if (short.isEmpty() || decimals !in 0..36) return null
    val token = Token(short, clean(name, 40).ifEmpty { short }, decimals, address.text, null, custom = true, program = program)
    val taken = (network.tokens.map { it.symbol } + network.native.symbol + listOf("USDC", "USDT", "ETH")).map(::plain)
    return FoundToken(token, when {
        network.tokens.any { it.address == address.text } -> FoundToken.Warning.KNOWN
        plain(short) in taken -> FoundToken.Warning.IMPOSTOR
        else -> FoundToken.Warning.NONE
    })
}
