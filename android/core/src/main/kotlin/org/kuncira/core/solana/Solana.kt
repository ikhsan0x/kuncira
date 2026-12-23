package org.kuncira.core.solana

import fr.acinq.bitcoin.Base58
import fr.acinq.bitcoin.Crypto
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
import org.kuncira.core.text

/** A private key of the kind that Solana uses, derived from the wallet's seed (SLIP-0010). Every step of the path is hardened. */
internal fun ed25519Secret(seed: ByteArray, vararg path: Int): ByteArray {
    var node = Crypto.hmac512("ed25519 seed".encodeToByteArray(), seed)
    for (index in path) {
        val number = ByteArray(4) { ((index or (1 shl 31)) ushr (24 - it * 8)).toByte() }
        val data = byteArrayOf(0) + node.copyOfRange(0, 32) + number
        val next = Crypto.hmac512(node.copyOfRange(32, 64), data)
        node.fill(0); data.fill(0)
        node = next
    }
    return node.copyOfRange(0, 32).also { node.fill(0) }
}
internal fun ed25519Public(secret: ByteArray): ByteArray = ByteArray(32).also { Ed25519.generatePublicKey(secret, 0, it, 0) }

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
