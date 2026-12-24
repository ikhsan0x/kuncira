package org.kuncira.core

import fr.acinq.bitcoin.Crypto
import fr.acinq.bitcoin.MnemonicCode
import java.security.SecureRandom
import java.text.Normalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter

class EntropyException(message: String) : Exception(message)

/** Reads the system's cryptographic generator, and refuses to continue if it is stuck. There is no fallback. */
object Entropy {
    fun bytes(length: Int): ByteArray = read(length) { SecureRandom().nextBytes(it) }

    internal fun read(length: Int, fill: (ByteArray) -> Unit): ByteArray {
        val first = ByteArray(length).also(fill)
        val second = ByteArray(length).also(fill)
        val stuck = first.contentEquals(second)
        second.fill(0)
        if (first.all { it == 0.toByte() }) throw EntropyException("The secure random generator returned zeros")
        if (stuck) throw EntropyException("The secure random generator repeated itself")
        return first
    }

    /** A fair pick below [limit]. */
    fun pick(limit: Int): Int {
        require(limit in 1..256)
        while (true) {
            val byte = bytes(16)[0].toInt() and 255
            if (byte < 256 - 256 % limit) return byte % limit
        }
    }

    fun <T> shuffle(items: List<T>): List<T> = items.toMutableList().apply {
        for (i in lastIndex downTo 1) { val j = pick(i + 1); this[i] = this[j].also { this[j] = this[i] } }
    }
}

object Phrase {
    /** TON is a phrase of wallets such as Tonkeeper, which use the same words in another way. */
    enum class Problem { EMPTY, WORD, LENGTH, CHECKSUM, TON, PUBLIC }
    data class Check(val words: List<String>, val problem: Problem? = null, val unknown: String? = null)

    private val sizes = mapOf(12 to 16, 24 to 32)
    private val list by lazy { MnemonicCode.englishWordlist.toSet() }

    /** Phrases printed in documentation. Bots watch their addresses and empty them within seconds. */
    private val published by lazy {
        listOf("accounts", "bip39", "passkey").flatMap { name ->
            val text = checkNotNull(Phrase::class.java.getResource("/test-vectors/$name.json")).readText()
            Json.parseToJsonElement(text).jsonObject.getValue("vectors").jsonArray.map { it.jsonObject.getValue("mnemonic").jsonPrimitive.content }
        }.toSet()
    }

    /** The only place in the app that creates a new secret. See docs/threat-model.md, "Creating a wallet". */
    fun create(words: Int): List<String> {
        val length = sizes[words] ?: throw EntropyException("Unsupported phrase length")
        val entropy = Entropy.bytes(length)
        try { return MnemonicCode.toMnemonics(entropy) } finally { entropy.fill(0) }
    }

    /** TON wallets check their phrases in another way. Such a phrase would open another, empty wallet here. */
    private fun isTon(words: List<String>): Boolean {
        val entropy = Crypto.hmac512(words.joinToString(" ").encodeToByteArray(), ByteArray(0))
        val generator = PKCS5S2ParametersGenerator(SHA512Digest()).apply { init(entropy, "TON seed version".encodeToByteArray(), 390) }
        return (generator.generateDerivedMacParameters(512) as KeyParameter).key[0] == 0.toByte()
    }

    fun check(text: String): Check {
        val words = Normalizer.normalize(text, Normalizer.Form.NFKD).trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return Check(words, Problem.EMPTY)
        words.firstOrNull { it !in list }?.let { return Check(words, Problem.WORD, it) }
        if (words.size !in setOf(12, 15, 18, 21, 24)) return Check(words, Problem.LENGTH)
        if (runCatching { MnemonicCode.validate(words) }.isFailure) return Check(words, if (words.size == 24 && isTon(words)) Problem.TON else Problem.CHECKSUM)
        if (words.joinToString(" ") in published || words.dropLast(1).toSet().size == 1) return Check(words, Problem.PUBLIC)
        return Check(words)
    }

    data class Question(val position: Int, val word: String, val options: List<String>)

    /** Asks for three words, in order, with wrong options taken from the same phrase. */
    fun quiz(words: List<String>): List<Question> = Entropy.shuffle(words.indices.toList()).take(3).sorted().map { i ->
        val others = Entropy.shuffle(words.toSet().minus(words[i]).toList()).take(3)
        Question(i + 1, words[i], Entropy.shuffle(others + words[i]))
    }
}
