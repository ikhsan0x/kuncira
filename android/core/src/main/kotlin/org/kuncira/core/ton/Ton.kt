package org.kuncira.core.ton

import java.net.URLDecoder
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Signed
import org.kuncira.core.ed25519Public
import org.kuncira.core.ed25519Secret

/** The path and the contract that Trust Wallet uses. */
internal class TonKind(private val net: TonNet) : ChainKind {
    override val label = net.label
    override val start = if (net.test) "0Q, kQ, UQ, EQ" else "UQ, EQ"
    override val memoBytes get() = MEMO_BYTES
    override fun check(text: String): AddressCheck = net.check(text)
    /** A payment link can hold a memo. Losing it could mean losing the coins, so it is kept. */
    override fun scan(text: String): AddressCheck {
        val parts = text.trim().replace(Regex("^ton://transfer/", RegexOption.IGNORE_CASE), "").split('?', limit = 2)
        val memo = parts.getOrNull(1)?.split('&')?.find { it.startsWith("text=") }?.let { runCatching { URLDecoder.decode(it.drop(5), "UTF-8").trim() }.getOrNull() }
        return check(parts[0]).let { if (it is AddressCheck.Valid && !memo.isNullOrEmpty()) it.copy(memo = memo) else it }
    }
    override fun same(a: Address, b: Address): Boolean = a.family == b.family && a.account == b.account
    override fun owns(owner: Address, address: Address, count: Int): Boolean = same(owner, address)

    private fun <T> key(seed: ByteArray, account: Int, use: (ByteArray) -> T): T {
        val secret = ed25519Secret(seed, 44, 607, account)
        try { return use(secret) } finally { secret.fill(0) }
    }
    override fun addresses(seed: ByteArray, count: Int): List<Address> = List(count) { i -> key(seed, i) { net.format(net.accountOfKey(ed25519Public(it))) } }
    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed = key(seed, account) { Order.sign(net, from.account, unsigned, it) }

    override fun open(network: Network, url: String?, http: Http): Chain = TonChain(net, network, TonServers(network, url?.let(::listOf) ?: network.rpc, http))
}
internal val Ton = TonKind(MAINNET)
internal val TonTestnet = TonKind(TESTNET)
