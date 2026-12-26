package org.kuncira.core.jabat

import java.security.SecureRandom
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.XChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import org.kuncira.core.hexToBytes
import org.kuncira.core.toHex

// The keys of the Jabat protocol, version 1. See docs/PROTOCOL.md in https://github.com/ikhsan0x/jabat

internal val random = SecureRandom()
internal fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
internal fun ByteArray.hex() = toHex().drop(2)

/** Where one side reads and writes, and with which keys. Each direction has its own topic and key, so a message can never be reflected to its sender. */
internal class LinkKeys(val inbox: String, val outbox: String, val receive: ByteArray, val send: ByteArray) {
    /** The same connection from the other side. */
    val other: LinkKeys get() = LinkKeys(outbox, inbox, send, receive)

    companion object {
        /** The side of the wallet. */
        fun pairing(secret: ByteArray) = derive(secret, "jabat/1 pairing")
        fun session(secret: ByteArray) = derive(secret, "jabat/1 link")
        private fun derive(secret: ByteArray, info: String): LinkKeys {
            val all = hkdf(secret, null, info.encodeToByteArray(), 128)
            return LinkKeys(all.copyOfRange(32, 64).hex(), all.copyOfRange(0, 32).hex(), all.copyOfRange(64, 96), all.copyOfRange(96, 128))
        }
    }
}

private fun hkdf(secret: ByteArray, salt: ByteArray?, info: ByteArray, size: Int): ByteArray =
    HKDFBytesGenerator(SHA256Digest()).run { init(HKDFParameters(secret, salt, info)); ByteArray(size).also { generateBytes(it, 0, size) } }

internal class KeyPair(private val secret: ByteArray = randomBytes(32)) {
    val publicKey: ByteArray = ByteArray(32).also { X25519.scalarMultBase(secret, 0, it, 0) }

    /**
     * The secret of a session with [app]. The secret of the pairing and both public keys are bound into it, so knowing the pairing
     * link is not enough to work it out. Fails for a key with which everybody would get the same.
     */
    fun session(app: ByteArray, pairing: ByteArray): ByteArray {
        val shared = ByteArray(32)
        require(app.size == 32 && X25519.calculateAgreement(secret, 0, app, 0, shared, 0)) { "Not a usable key" }
        return hkdf(shared, pairing, "jabat/1 session".encodeToByteArray() + app + publicKey, 32)
    }
    internal fun shared(other: ByteArray) = ByteArray(32).also { X25519.calculateAgreement(secret, 0, other, 0, it, 0) }
}

private const val NONCE = 24
private fun cipher(encrypt: Boolean, key: ByteArray, nonce: ByteArray, topic: String) = XChaCha20Poly1305().apply { init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, "jabat/1|$topic".encodeToByteArray())) }

/** Encrypts with XChaCha20-Poly1305. The result is the nonce and the ciphertext in hex. */
internal fun seal(key: ByteArray, text: String, topic: String, nonce: ByteArray = randomBytes(NONCE)): String {
    val data = text.encodeToByteArray()
    val cipher = cipher(true, key, nonce, topic)
    val out = ByteArray(cipher.getOutputSize(data.size))
    cipher.doFinal(out, cipher.processBytes(data, 0, data.size, out, 0))
    return (nonce + out).hex()
}

/** Null when somebody else wrote or changed the box. */
internal fun open(key: ByteArray, box: String, topic: String): String? = try {
    val data = box.hexToBytes()
    val cipher = cipher(false, key, data.copyOf(NONCE), topic)
    val out = ByteArray(cipher.getOutputSize(data.size - NONCE))
    cipher.doFinal(out, cipher.processBytes(data, NONCE, data.size - NONCE, out, 0))
    out.decodeToString()
} catch (_: InvalidCipherTextException) { null } catch (_: IllegalArgumentException) { null } catch (_: IndexOutOfBoundsException) { null } catch (_: NegativeArraySizeException) { null }
