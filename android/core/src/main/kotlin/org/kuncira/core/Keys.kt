package org.kuncira.core

import fr.acinq.bitcoin.DeterministicWallet
import fr.acinq.bitcoin.KeyPath
import fr.acinq.bitcoin.MnemonicCode
import fr.acinq.secp256k1.Secp256k1

class Signature(val r: ByteArray, val s: ByteArray, val yParity: Int)

/** A private key in memory. Call [close] as soon as it has done its work. */
class AccountKey internal constructor(private val secret: ByteArray) : AutoCloseable {
    val address: Address = Address.of(keccak256(Secp256k1.pubkeyCreate(secret).copyOfRange(1, 65)).copyOfRange(12, 32))

    /** Deterministic (RFC 6979), with a low s. The library is libsecp256k1, the one Bitcoin and Ethereum nodes use. */
    fun sign(hash: ByteArray): Signature {
        require(hash.size == 32)
        val signature = Secp256k1.sign(hash, secret)
        val expected = Secp256k1.pubkeyCreate(secret)
        val parity = (0..1).first { Secp256k1.ecdsaRecover(signature, hash, it).contentEquals(expected) }
        return Signature(signature.copyOfRange(0, 32), signature.copyOfRange(32, 64), parity)
    }

    internal fun export(): ByteArray = secret.copyOf()
    override fun close() = secret.fill(0)
}

/** Finds the addresses of all accounts, and can do nothing else. It holds no private key. */
class AccountWatch internal constructor(private val parent: DeterministicWallet.ExtendedPublicKey) {
    fun address(index: Int): Address = Address.of(keccak256(parent.derivePublicKey(index.toLong()).publicKey.toUncompressedBin().copyOfRange(1, 65)).copyOfRange(12, 32))
}

object Keys {
    private val accounts = KeyPath("m/44'/60'/0'/0")

    fun <T> use(phrase: List<String>, index: Int, block: (AccountKey) -> T): T = root(phrase).let { node ->
        AccountKey(node.derivePrivateKey(index.toLong()).privateKey.value.toByteArray()).use(block)
    }

    fun addresses(phrase: List<String>, count: Int): List<Address> = root(phrase).let { node ->
        List(count) { i -> AccountKey(node.derivePrivateKey(i.toLong()).privateKey.value.toByteArray()).use { it.address } }
    }

    fun watch(phrase: List<String>): AccountWatch = AccountWatch(root(phrase).extendedPublicKey)

    private fun root(phrase: List<String>): DeterministicWallet.ExtendedPrivateKey {
        val seed = MnemonicCode.toSeed(phrase, "")
        try { return DeterministicWallet.generate(seed).derivePrivateKey(accounts) } finally { seed.fill(0) }
    }
}
