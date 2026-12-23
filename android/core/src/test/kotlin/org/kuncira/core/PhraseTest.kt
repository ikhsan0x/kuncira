package org.kuncira.core

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.evm.evmAddress

class PhraseTest {
    @Test fun makesValidDifferentPhrases() {
        val seen = mutableSetOf<List<String>>()
        repeat(200) { for (n in listOf(12, 24)) { val words = Phrase.create(n); assertEquals(Phrase.Check(words), Phrase.check(words.joinToString(" "))); assertEquals(n, words.size); seen += words } }
        assertEquals(400, seen.size)
    }

    @Test fun usesEveryBitOfTheGenerator() {
        val seen = ByteArray(32)
        repeat(64) { Entropy.bytes(32).forEachIndexed { i, b -> seen[i] = (seen[i].toInt() or b.toInt()).toByte() } }
        assertTrue(seen.all { it == (-1).toByte() })
    }

    @Test fun stopsWhenTheGeneratorIsBroken() {
        assertThrows(EntropyException::class.java) { Entropy.read(16) { } }
        assertThrows(EntropyException::class.java) { Entropy.read(16) { it.fill(7) } }
        assertThrows(IllegalStateException::class.java) { Entropy.read(16) { error("no entropy") } }
        assertThrows(EntropyException::class.java) { Phrase.create(9) }
    }

    @Test fun quizAsksForThreeDifferentWords() = repeat(50) {
        val words = Phrase.create(12)
        val quiz = Phrase.quiz(words)
        assertEquals(3, quiz.map { it.position }.toSet().size)
        for (q in quiz) { assertEquals(words[q.position - 1], q.word); assertTrue(q.word in q.options); assertEquals(q.options.size, q.options.toSet().size) }
    }

    @Test fun formatsLikeTheWebApp() {
        val id = Separators('.', ',')
        assertEquals("0,642", Amount.show(BigInteger("642000000000000000"), 18, id))
        assertEquals("1,999999", Amount.show(BigInteger("1999999999999999999"), 18, id))
        assertEquals("<0,000001", Amount.show(BigInteger.ONE, 18, id))
        assertEquals("1.234.567", Amount.show(BigInteger("1234567000000"), 6, id))
        assertEquals("0,050000000000000001", Amount.exact(BigInteger("50000000000000001"), 18, id))
        assertEquals("7", Amount.exact(BigInteger("7"), 0, id))
        assertEquals("2.022,30", Amount.cents(Amount.toCents(BigInteger("642000000000000000"), 18, BigInteger("315000000000")), id))
    }

    @Test fun readsAddressesFromQrCodes() {
        val eth = Networks.byId("ethereum")!!
        val a = "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed"
        for (text in listOf(a, " $a\n", "ethereum:$a", "ethereum:$a@8453?value=1e18", "ethereum:pay-$a/transfer")) assertEquals(AddressCheck.Valid(evmAddress(a)), eth.scan(text))
        assertEquals(AddressCheck.Invalid(AddressCheck.Problem.PREFIX), eth.scan("bitcoin:bc1qxyz"))
        assertEquals(a, evmAddress(a).groups.joinToString(""))
    }
}
