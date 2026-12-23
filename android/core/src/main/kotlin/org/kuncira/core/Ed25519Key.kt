package org.kuncira.core

import fr.acinq.bitcoin.Crypto
import org.bouncycastle.math.ec.rfc8032.Ed25519

/** A private key of the kind that Solana and TON use, derived from the wallet's seed (SLIP-0010). Every step of the path is hardened. */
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
