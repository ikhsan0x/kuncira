package org.kuncira.core.bitcoin

import fr.acinq.bitcoin.DeterministicWallet
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.hdNode
import org.kuncira.core.key

/** Bitcoin, and networks that work like it. An account is given as its extended public key (BIP-84), because its addresses change. */
internal class BitcoinKind(private val coin: Coin) : ChainKind {
    override val label = coin.label
    override val start = coin.start
    override val speeds = coin.speeds.mapValues { (it.value.first * coin.minutes).toInt() }
    override val changes get() = true

    override fun check(text: String): AddressCheck = coin.check(text)
    override fun scan(text: String): AddressCheck = coin.check(text.trim().replace(Regex("^${coin.scheme}:", RegexOption.IGNORE_CASE), "").split('?', '&').first())
    override fun receive(owner: Address, index: Int): Address = Address(coin.family, Account.of(coin, owner).address(Spot(0, index)))
    override fun owns(owner: Address, address: Address, count: Int): Boolean = address.family == coin.family && Account.of(coin, owner).owns(address.text, count)

    private fun node(seed: ByteArray, account: Int) = hdNode(seed, "m/84'/${coin.type}'/$account'")
    private fun DeterministicWallet.ExtendedPrivateKey.owner() = Address(coin.family, extendedPublicKey.encode(DeterministicWallet.xpub))
    override fun addresses(seed: ByteArray, count: Int): List<Address> {
        val root = hdNode(seed, "m/84'/${coin.type}'")
        return List(count) { root.derivePrivateKey(DeterministicWallet.hardened(it.toLong())).owner() }
    }

    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        val node = node(seed, account)
        check(node.owner() == from) { "Another account" }
        return Plan.sign(coin, Plan.read(coin, from, unsigned)) { node.derivePrivateKey(it.branch.toLong()).key(it.index) }
    }

    override fun open(network: Network, url: String?, http: Http): Chain = BitcoinChain(coin, network, Servers(http, url?.let(::listOf) ?: network.rpc) { _, server ->
        if (Explorer.of(server).genesis() != network.genesis) throw WrongNetworkException("Not ${network.name}")
    })
}
internal val Bitcoin = BitcoinKind(BITCOIN)
internal val BitcoinTestnet = BitcoinKind(TESTNET)
internal val Litecoin = BitcoinKind(LITECOIN)
