package org.kuncira.core.solana

import fr.acinq.bitcoin.Base58
import kotlinx.serialization.json.JsonObject
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Family
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Servers
import org.kuncira.core.Signed
import org.kuncira.core.WrongNetworkException
import org.kuncira.core.ed25519Public
import org.kuncira.core.ed25519Secret
import org.kuncira.core.text

internal object Solana : ChainKind {
    override val label = "Solana"
    /** Solana addresses can begin with any letter. */
    override val start = ""
    override fun check(text: String): AddressCheck = checkSolana(text)
    override fun scan(text: String): AddressCheck = checkSolana(text.trim().replace(Regex("^solana:", RegexOption.IGNORE_CASE), "").split('?', '&').first())

    private fun <T> key(seed: ByteArray, account: Int, use: (ByteArray) -> T): T {
        val secret = ed25519Secret(seed, 44, 501, account, 0)
        try { return use(secret) } finally { secret.fill(0) }
    }
    override fun addresses(seed: ByteArray, count: Int): List<Address> = List(count) { i -> key(seed, i) { Address(Family.SOLANA, solanaText(ed25519Public(it))) } }

    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        val message = SolanaMessage.parse(unsigned)
        return key(seed, account) { secret ->
            val public = ed25519Public(secret)
            check(message.owner == from && solanaText(public) == from.text) { "Another account" }
            val signature = ByteArray(64).also { Ed25519.sign(secret, 0, unsigned, 0, unsigned.size, it, 0) }
            check(Ed25519.verify(signature, 0, public, 0, unsigned, 0, unsigned.size)) { "The signature is wrong" }
            Signed(SolanaMessage.signed(unsigned, signature), Base58.encode(signature))
        }
    }

    override fun open(network: Network, url: String?, http: Http): Chain {
        fun servers(urls: List<String>) = Servers(http, urls, { answer -> (answer["error"] as? JsonObject)?.takeUnless(SolanaRpc::isVerdict)?.let { it.text("message") ?: "Unknown error" } }) { ask, _ ->
            if (ask("", SolanaRpc.request("getGenesisHash")).text("result") != network.genesis) throw WrongNetworkException("Not ${network.name}")
        }
        val main = SolanaRpc(servers(url?.let(::listOf) ?: network.rpc))
        // Each server keeps different parts of the history, so all of them are asked. A custom server is used alone, for privacy.
        return SolanaChain(network, main, if (url != null) listOf(main) else network.history.ifEmpty { network.rpc }.map { SolanaRpc(servers(listOf(it))) })
    }
}
