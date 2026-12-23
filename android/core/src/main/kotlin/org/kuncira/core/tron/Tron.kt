package org.kuncira.core.tron

import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.child
import org.kuncira.core.hdNode
import org.kuncira.core.key
import org.kuncira.core.text
import org.kuncira.core.toHex
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object Tron : ChainKind {
    private const val PATH = "m/44'/195'/0'/0"

    override val label = "TRON"
    override val start = "T"
    override fun check(text: String): AddressCheck = checkTron(text)
    override fun scan(text: String): AddressCheck = checkTron(text.trim().replace(Regex("^tron:", RegexOption.IGNORE_CASE), "").split('?', '&').first())

    override fun addresses(seed: ByteArray, count: Int): List<Address> {
        val parent = hdNode(seed, PATH).extendedPublicKey
        return List(count) { tronAddressOf(parent.child(it)) }
    }

    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        val tx = TronTransaction.parse(unsigned)
        val id = TronTransaction.id(unsigned)
        return hdNode(seed, PATH).key(account).use { key ->
            check(tx.owner == from && tronAddressOf(key.publicKey) == from) { "Another account" }
            Signed(TronTransaction.signed(unsigned, key.sign(id)).toHex().drop(2), id.toHex().drop(2))
        }
    }

    override fun open(network: Network, url: String?, http: Http): Chain {
        /** The last four bytes of the first block's ID are the chain ID, so that block proves which network this is. */
        fun servers(urls: List<String>) = Servers(http, urls, { it["Error"]?.toString() }) { ask, _ ->
            val first = ask("/wallet/getblockbynum", buildJsonObject { put("num", 0) }).text("blockID").orEmpty()
            if (!first.endsWith(network.chainId.toString(16).padStart(8, '0'))) throw WrongNetworkException("Not ${network.name}")
        }
        val main = servers(url?.let(::listOf) ?: network.rpc)
        // A custom server is used alone, for privacy.
        return TronChain(network, main, if (url != null) main else network.history.takeIf { it.isNotEmpty() }?.let(::servers))
    }
}
