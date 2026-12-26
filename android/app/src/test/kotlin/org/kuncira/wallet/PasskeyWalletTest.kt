package org.kuncira.wallet

import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.lifecycle.Lifecycle
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Phrase
import org.robolectric.annotation.Config

/** Wallets that are made from a passkey. */
class PasskeyWalletTest : AppTest() {
    private fun start() { passwords.available = true; launch(); see(R.string.pk_start) }
    private fun create() {
        press(R.string.pk_start)
        press(R.string.pk_save)
        press(R.string.pk_test)
        press(R.string.protect_go)
        until("open") { model.stage == Stage.OPEN && !model.loading }
    }
    private fun settings() { press(R.string.settings); see(R.string.cloud_backup) }

    @Test fun createsAWalletAndBringsItBackOnAnotherPhone() {
        start()
        shot("PasskeyMulai")
        press(R.string.pk_start)
        see(R.string.step, "n" to 1)
        shot("PasskeySimpan")
        passwords.answer = false
        press(R.string.pk_save)
        assertTrue(shown(text(R.string.pk_save)))
        passwords.answer = true
        press(R.string.pk_save)
        see(R.string.step, "n" to 2)
        shot("PasskeyUji")
        assertNull("no wallet before the restore was tested", vault.phrase)
        passwords.answer = false
        press(R.string.pk_test)
        see(R.string.pk_test_title)
        passwords.answer = true
        press(R.string.pk_test)
        see(R.string.step, "n" to 3)
        see(R.string.protect_removed_passkey)
        shot("PasskeyKunci")
        assertTrue("there is no address yet", gates.asked.isEmpty())
        press(R.string.protect_go)
        until("open") { model.stage == Stage.OPEN && !model.loading }

        val phrase = vault.phrase!!
        assertEquals(12, phrase.size)
        assertNull(Phrase.check(phrase.joinToString(" ")).problem)
        assertEquals(evmAddress(phrase), model.address)
        assertEquals(listOf("create", "create", "get", "get"), passwords.asked)
        shot("PasskeyBeranda")
        assertFalse(shown(text(R.string.paper_line)))
        bell(1)
        see(R.string.paper_missing)
        shot("PasskeyNotifikasi")
        back()
        val address = model.address
        val saved = store.saved!!.decodeToString().replace(Regex("\"\\w+\":"), "")
        for (word in phrase.filter { it.length > 5 }) assertFalse(word, saved.contains(word))
        for (secret in passwords.entries.single().run { listOf(id, handle) }) assertFalse(saved.contains(secret))

        press(R.string.settings)
        press(R.string.erase)
        see(R.string.pk_erase_text)
        shot("PasskeyHapus")
        eraseWallet()
        press(R.string.pk_restore)
        shot("PasskeyPulihkan")
        press(R.string.pk_choose)
        see(R.string.protect_title)
        press(R.string.protect_go)
        until("open") { model.stage == Stage.OPEN }
        assertEquals(address, model.address)
        assertEquals(phrase, vault.phrase)
        bell(1)
        see(R.string.paper_missing)
        assertEquals("restoring makes no passkey", 1, passwords.entries.size)
    }

    @Test fun makesAnotherWalletFromEveryPasskey() {
        start()
        create()
        val first = vault.phrase
        press(R.string.settings)
        press(R.string.erase)
        eraseWallet()
        create()
        assertNotEquals(first, vault.phrase)
        assertEquals(2, passwords.entries.map { it.name to it.handle }.toSet().size)
    }

    @Test fun refusesPasskeysThatAreNoBackup() {
        start()
        press(R.string.pk_start)
        fun refused(reason: Int, change: () -> Unit) {
            press(R.string.pk_save)
            see(R.string.pk_test_title)
            change()
            press(R.string.pk_test)
            see(reason)
            see(R.string.pk_leftover)
            see(R.string.step, "n" to 1)
            passwords.flags = TestPasswords.SAVED
            passwords.givesSecrets = true
            passwords.givesSecretsAtOnce = false
        }
        refused(R.string.pk_device_only) { passwords.flags = TestPasswords.ONLY_HERE }
        shot("PasskeyDitolak")
        refused(R.string.pk_no_secret) { passwords.givesSecrets = false }
        refused(R.string.pk_broken) { passwords.flags = 0x19 } // nobody checked the user
        passwords.givesSecretsAtOnce = true
        refused(R.string.pk_changed) { passwords.entries.last().key.fill(7) }
        assertNull(vault.phrase)
        assertTrue(gates.asked.isEmpty())
    }

    @Test fun explainsWhatWentWrongAndKeepsTheNewPasskeyWhenItCanPass() {
        start()
        press(R.string.pk_start)
        passwords.trouble = NoPasskey()
        press(R.string.pk_save)
        see(R.string.pk_no_secret)
        passwords.trouble = PasskeyFailed("TYPE_UNKNOWN: busy")
        press(R.string.pk_save)
        see(R.string.pk_failed, "reason" to "TYPE_UNKNOWN: busy")
        assertFalse("nothing was saved", shown(text(R.string.pk_leftover)))
        press(R.string.pk_save)
        passwords.trouble = PasskeyFailed("TYPE_INTERRUPTED")
        press(R.string.pk_test)
        see(R.string.pk_failed, "reason" to "TYPE_INTERRUPTED")
        press(R.string.pk_test)
        see(R.string.protect_title)

        // Going back never leaves a passkey behind without a word.
        back()
        see(R.string.pk_test_title)
        back()
        see(R.string.pk_leftover)
        see(R.string.pk_title)
        back()
        press(R.string.pk_restore)
        passwords.entries.clear()
        press(R.string.pk_choose)
        see(R.string.pk_none)
        assertNull(vault.phrase)
    }

    @Test fun saysWhenThePasskeyIsNotInTheCloudYet() {
        passwords.flags = TestPasswords.WAITING
        start()
        create()
        // Losing the phone now would lose the wallet, so this is on the first screen too.
        see(R.string.paper_line)
        shot("PasskeyBelumCloud")
        bell(1)
        see(R.string.paper_waiting)
        shot("PasskeyBelumCloudNotifikasi")
        back()
        settings()
        shot("PasskeyBelumCloudPengaturan")
        press(R.string.cloud_wait_android)
        see(R.string.cloud_wait_android)
        // The passkey of another wallet says nothing about this one.
        val own = passwords.entries.single()
        passwords.flags = TestPasswords.SAVED
        passwords.entries += TestPasswords.Entry("b3RoZXI", "other", own.handle)
        press(R.string.cloud_wait_android)
        see(R.string.pk_changed)
        passwords.entries.removeLast()
        press(R.string.cloud_wait_android)
        see(R.string.cloud_yes)
        assertFalse(shown(text(R.string.cloud_wait_android)))
        compose.runOnUiThread { model.lock() }
        until("open again") { model.stage == Stage.OPEN }
        assertFalse(shown(text(R.string.paper_line)))
        bell(1)
        see(R.string.paper_missing)
        assertEquals("unlocking does not need the passkey", 3 + 2, passwords.asked.size)
    }

    @Test fun remindsUntilTheWordsAreOnPaper() {
        start()
        create()
        bell(1)
        press(R.string.paper_go)
        press(R.string.show_seed)
        see(R.string.seed_title, "n" to 12)
        shot("PasskeyCatat")
        // Writing takes minutes without a touch, so the wallet stays open for it.
        repeat(8) { compose.mainClock.advanceTimeBy(30_000); wait(Duration.ofSeconds(30)); compose.runOnUiThread { model.lockIfIdle() } }
        assertEquals(Stage.OPEN, model.stage)
        val phrase = vault.phrase!!
        see(phrase.first())
        press(R.string.seed_done)
        see(R.string.verify_title)
        assertTrue(secret())
        press(R.string.verify_back)
        see(phrase.last())
        assertTrue("the words are visible again", secret())
        press(R.string.seed_done)
        shot("PasskeyUjiKata")
        repeat(3) { press(phrase[(1..12).first { shown(say(R.string.verify_ask, "n" to it)) } - 1]) }
        press(R.string.next)
        see(R.string.paper_done)
        assertFalse(shown(text(R.string.seed_done)))
        back()
        see(R.string.notices_none)
        assertFalse(shown(text(R.string.paper_missing)))
        back()
        see(R.string.total)
        settings()
        see(R.string.paper_yes)
        shot("PasskeyPengaturan")
        compose.runOnUiThread { model.lock() }
        until("open again") { model.stage == Stage.OPEN }
        see(R.string.total)
        pressIcon(R.string.notices)
        see(R.string.notices_none)
    }

    @Test fun hidesTheWordsWhenTheAppIsLeft() {
        start()
        create()
        bell(1)
        press(R.string.paper_go)
        press(R.string.show_seed)
        val word = vault.phrase!!.first()
        see(word)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        until("hidden words") { compose.onAllNodes(hasText(word)).fetchSemanticsNodes().isEmpty() }
        assertTrue(shown(text(R.string.show_seed)))
    }

    @Test fun namesTheRightBackupWhenAndroidDestroysTheKey() {
        start()
        create()
        compose.runOnUiThread { model.lock(byHand = true) }
        vault.destroyed = true
        press(R.string.unlock_go)
        see(R.string.broken_key_passkey_text)
        see(R.string.pk_erase_text)
        shot("PasskeyRusak")
        eraseWallet()
    }

    @Test fun needsAScreenLockBeforeAPasskeyIsMade() {
        gates.secure = false
        start()
        press(R.string.pk_start)
        see(R.string.no_lock_title)
        assertTrue(passwords.asked.isEmpty())
        back()
        press(R.string.pk_restore)
        see(R.string.no_lock_title)
    }

    @Test fun keepsTheOldWayWhereThereAreNoPasskeys() {
        launch()
        see(R.string.start_new)
        assertFalse(shown(text(R.string.pk_start)))
        assertFalse(shown(text(R.string.pk_restore)))
    }

    @Test fun treatsOlderWalletsAsWrittenDown() {
        store.saved = """{"accounts":["Utama"],"current":0}""".encodeToByteArray()
        opened()
        assertTrue(model.data.paper)
        assertNull(model.data.cloud)
        assertFalse(shown(text(R.string.paper_line)))
        pressIcon(R.string.notices)
        see(R.string.notices_none)
        back()
        press(R.string.settings)
        see(R.string.seed_sub)
        assertFalse(shown(text(R.string.cloud_backup)))
    }

    @Test @Config(qualifiers = "in-w320dp-h533dp-xhdpi") fun fitsOnASmallScreen() {
        start()
        shot("PasskeyMulaiKecil")
        val texts = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { n -> n.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } }
        for (id in listOf(R.string.pk_start, R.string.start_new_words, R.string.pk_restore, R.string.start_import)) assertTrue(text(id), text(id) in texts)
        press(R.string.start_import)
        see(R.string.import_title)
    }

    @Test @Config(sdk = [Build.VERSION_CODES.TIRAMISU]) fun findsNoPasskeysBeforeAndroid14() {
        assertFalse(SystemPasswordManager.available(compose.activity))
    }
}
