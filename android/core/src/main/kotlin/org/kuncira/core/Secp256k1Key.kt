package org.kuncira.core

import fr.acinq.bitcoin.DeterministicWallet
import fr.acinq.bitcoin.KeyPath
import fr.acinq.secp256k1.Secp256k1

class Signature(val r: ByteArray, val s: ByteArray, val yParity: Int)

/** A private key in memory. Call [close] as soon as it has done its work. */
internal class Secp256k1Key(private val secret: ByteArray) : AutoCloseable {
    /** Uncompressed: the byte 4, then both coordinates. */
    val publicKey: ByteArray = Secp256k1.pubkeyCreate(secret)

    /** Deterministic (RFC 6979), with a low s. The library is libsecp256k1, the one Bitcoin and Ethereum nodes use. */
    fun sign(hash: ByteArray): Signature {
        require(hash.size == 32)
        val signature = Secp256k1.sign(hash, secret)
        val parity = (0..1).first { Secp256k1.ecdsaRecover(signature, hash, it).contentEquals(publicKey) }
        return Signature(signature.copyOfRange(0, 32), signature.copyOfRange(32, 64), parity)
    }

    override fun close() = secret.fill(0)
}

/** The node of a BIP-32 path, whose children are the accounts. */
internal fun hdNode(seed: ByteArray, path: String): DeterministicWallet.ExtendedPrivateKey = DeterministicWallet.generate(seed).derivePrivateKey(KeyPath(path))
internal fun DeterministicWallet.ExtendedPrivateKey.key(account: Int) = Secp256k1Key(derivePrivateKey(account.toLong()).privateKey.value.toByteArray())
internal fun DeterministicWallet.ExtendedPublicKey.child(account: Int): ByteArray = derivePublicKey(account.toLong()).publicKey.toUncompressedBin()
