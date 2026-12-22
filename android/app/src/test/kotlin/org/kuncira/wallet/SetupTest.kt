package org.kuncira.wallet

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsProperties
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Keys
import org.kuncira.core.Phrase
import org.kuncira.wallet.ui.say

class SetupTest : AppTest() {
    @Test fun createsAWalletOnlyAfterThePhraseWasChecked() {
        launch()
        shot("AndMulai")
        assertFalse(secret())
        press(R.string.start_new)
        see(R.string.seed_title, "n" to 12)
        assertTrue(secret())
        shot("AndSeed")
        press(R.string.words, "n" to 24)
        see(R.string.seed_title, "n" to 24)
        shot("AndSeed24")
        press(R.string.words, "n" to 12)
        see(R.string.seed_title, "n" to 12)
        // The words are only on the screen, so read them there.
        val shownTexts = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().map { n -> n.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } }.filter { it.size == 2 && it[0].toIntOrNull() != null }
        val phrase = shownTexts.sortedBy { it[0].toInt() }.map { it[1] }
        assertEquals(12, phrase.size)
        assertNull(Phrase.check(phrase.joinToString(" ")).problem)
        press(R.string.seed_done)

        fun position() = (1..12).first { shown(say(R.string.verify_ask, "n" to it)) }
        val options = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().mapNotNull { it.config.getOrElse(SemanticsProperties.Text) { emptyList() }.singleOrNull()?.text }
        press(options.first { it != phrase[position() - 1] && Regex("[a-z]+").matches(it) })
        see(R.string.verify_wrong)
        button(text(R.string.next)).assertIsNotEnabled()
        press(phrase[position() - 1])
        shot("AndVerifikasi")
        repeat(2) { press(phrase[position() - 1]) }
        press(R.string.next)
        see(R.string.protect_title)
        assertFalse(secret())
        shot("AndPengaman")

        gates.answer = false
        press(R.string.protect_go)
        assertNull(vault.phrase)
        gates.answer = true
        press(R.string.protect_go)
        see(R.string.empty_title)
        shot("AndKosong")
        assertEquals(phrase, vault.phrase)
        assertEquals(Keys.addresses(phrase, 1).single(), model.address)
        assertFalse(secret())
        // The record of accounts and history holds no word of the phrase.
        // Field names do not count: "account" and "current" are also words that a phrase can have.
        val saved = store.saved!!.decodeToString().replace(Regex("\"\\w+\":"), "")
        for (word in phrase.filter { it.length > 5 }) assertFalse(word, saved.contains(word))
    }

    @Test fun refusesAPhoneWithoutAScreenLock() {
        gates.secure = false
        launch()
        press(R.string.start_import)
        type(R.string.seed_phrase, Phrase.create(12).joinToString(" "))
        press(R.string.next)
        see(R.string.no_lock_title)
        shot("AndTanpaKunci")
        assertFalse(shown(text(R.string.protect_go)))
    }

    @Test fun importsAPhraseAndExplainsMistakes() {
        val phrase = Phrase.create(12)
        launch()
        press(R.string.start_import)
        assertTrue(secret())
        type(R.string.seed_phrase, phrase.drop(1).joinToString(" ") + " kopi")
        see(R.string.import_word, "word" to "kopi")
        type(R.string.seed_phrase, List(12) { "abandon" }.dropLast(1).joinToString(" ") + " about")
        see(R.string.import_public)
        button(text(R.string.next)).assertIsNotEnabled()
        type(R.string.seed_phrase, " " + phrase.joinToString("\n ").uppercase() + " ")
        see(R.string.import_ok, "n" to 12)
        shot("AndImpor")
        press(R.string.next)
        press(R.string.protect_go)
        until("open") { model.stage == Stage.OPEN }
        assertEquals(phrase, vault.phrase)
        assertEquals(1, gates.asked.size)
    }

    @Test fun locksAfterAMinuteAndSurvivesADestroyedKey() {
        opened(::usual)
        compose.runOnUiThread { model.lockIfIdle() }
        assertEquals(Stage.OPEN, model.stage)
        wait(Duration.ofSeconds(61))
        gates.answer = false
        compose.runOnUiThread { model.lockIfIdle() }
        see(R.string.locked_title)
        assertTrue(model.holdings.isEmpty())
        press(R.string.unlock_go)
        assertEquals(Stage.LOCKED, model.stage)
        gates.answer = true
        vault.destroyed = true
        press(R.string.unlock_go)
        see(R.string.broken_key_text)
        shot("Rusak")
        eraseWallet()
    }

    @Test fun showsTheSeedPhraseForAMinuteOnly() {
        opened()
        press(R.string.settings)
        shot("AndPengaturan")
        assertFalse(secret())
        press(R.string.seed_phrase)
        assertTrue(secret())
        val word = vault.phrase!!.first()
        gates.answer = false
        press(R.string.show_seed)
        assertFalse(shown(word))
        gates.answer = true
        press(R.string.show_seed)
        see(word)
        assertEquals(text(R.string.prompt_seed), gates.asked.last().first)
        shot("LihatSeed")
        compose.mainClock.advanceTimeBy(61_000)
        until("hidden words") { compose.onAllNodes(hasText(word)).fetchSemanticsNodes().isEmpty() }
        back()
        assertFalse(secret())
    }
}
