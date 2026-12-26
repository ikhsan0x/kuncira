package org.kuncira.wallet

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.WindowCompat
import java.math.BigInteger
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Phrase
import org.kuncira.core.Status
import org.kuncira.core.check
import org.kuncira.wallet.ui.say
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class SendTest : AppTest() {
    @Test fun sendsEtherAndShowsTheResult() {
        val me = opened(::usual)
        val friend = evmAddress(Phrase.create(12))
        see("US$ 2.333,57")
        shot("AndBeranda")
        press("USD Coin")
        shot("AndToken")
        back()

        press(R.string.send)
        type(R.string.recipient, friend.text.dropLast(1) + if (friend.text.last() == '1') "2" else "1")
        shot("AndAlamatSalah")
        button(text(R.string.next)).assertIsNotEnabled()
        type(R.string.recipient, friend.text)
        typeAmount("0.05") // typed with a dot, shown with the comma of this language
        see(R.string.about, "value" to "US$ 157,50")
        compose.onNode(hasTestTag("amount") and hasText("0,05")).assertIsDisplayed()
        typeAmount("5")
        see(R.string.amount_over, "amount" to "0,4124", "symbol" to "ETH")
        typeAmount("0,05")
        shot("AndKirim")
        press(R.string.next)
        see(R.string.review)
        see("0,05 ETH")
        see(R.string.new_recipient)
        shot("AndKonfirmasi")

        gates.answer = false
        press(R.string.review_go)
        assertEquals(BigInteger.ZERO, Chains.nativeBalance("base", friend))
        assertTrue(model.history.isEmpty())
        gates.answer = true
        gates.before = { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(70)) }
        press(R.string.review_go)
        gates.before = {}
        assertEquals(say(R.string.prompt_send, "amount" to "0,05", "symbol" to "ETH") to say(R.string.prompt_send_sub, "address" to friend.short, "network" to "Base"), gates.asked.last())
        until("the transfer screen") { shown(say(R.string.tx_pending, "amount" to "0,05", "symbol" to "ETH")) || shown(say(R.string.tx_sent, "amount" to "0,05", "symbol" to "ETH")) }
        // Android's prompt can take a while. The result must stay visible after it.
        compose.runOnUiThread { model.lockIfIdle() }
        assertEquals(Stage.OPEN, model.stage)
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.single().status == Status.SUCCESS }
        see(R.string.tx_sent, "amount" to "0,05", "symbol" to "ETH")
        shot("AndStatus")
        assertEquals(Chains.ETH / BigInteger.valueOf(20), Chains.nativeBalance("base", friend))
        press(R.string.to_wallet)
        press(R.string.history)
        see(R.string.history_local)
        shot("AndRiwayat")

        // The record survives a restart, and the friend is known now.
        press(R.string.wallet)
        pressIcon(R.string.lock_now)
        see(R.string.locked_title)
        assertTrue(model.addresses.isEmpty())
        shot("AndTerkunci")
        press(R.string.unlock_go)
        until("open") { model.stage == Stage.OPEN && !model.loading }
        assertEquals(me, model.address)
        assertTrue(model.hasSentTo(friend))
    }

    @Test fun sendsAllOfATokenAndNeedsGas() {
        val friend = evmAddress(Phrase.create(12))
        val me = opened { Chains.setToken("base", usdc.address, it, 25_000_000) }
        press(R.string.send)
        type(R.string.recipient, friend.text)
        press(R.string.send_all)
        compose.onNode(hasTestTag("amount") and hasText("25")).assertIsDisplayed()
        press(R.string.next)
        see(R.string.gas_none, "network" to "Base", "symbol" to "ETH")
        shot("AndGasKurang")
        type(R.string.recipient, usdc.address)
        press(R.string.next)
        see(R.string.token_contract)
        Chains.setNative("base", me, Chains.ETH / BigInteger.valueOf(100))
        compose.runOnUiThread { model.refresh() }
        until("ether") { model.holding("base/native")?.balance?.signum() == 1 }
        type(R.string.recipient, friend.text)
        press(R.string.next)
        see(R.string.review)
        press(R.string.review_go)
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.singleOrNull()?.status == Status.SUCCESS }
        assertEquals("25000000", model.history.single().amount)
        until("the balance") { model.holding("base/${usdc.address}")?.balance?.signum() == 0 }
    }

    @Test fun keepsBalancesWhenServersOrTheConnectionFail() {
        opened(::usual)
        see("US$ 2.333,57")
        traffic.down += "bnb"
        compose.runOnUiThread { model.refresh() }
        until("the failure") { model.failing.isNotEmpty() }
        // The balance says how old it is. What is wrong is behind the bell, with what can be done about it.
        see("US$ 2.333,57")
        see(say(R.string.as_of, "time" to "").trim())
        shot("AndRpc")
        bell(1)
        see(R.string.rpc_failed, "networks" to "BNB Chain")
        shot("AndNotifikasi")
        press(R.string.change_server)
        see(R.string.rpc_text)
        back()
        traffic.down.clear()
        press(R.string.retry)
        see(R.string.notices_none)
        compose.runOnUiThread { model.connectionChanged(false) }
        see(R.string.offline)
        back()
        compose.onAllNodes(hasText(text(R.string.send)) and hasClickAction()).onFirst().assertIsNotEnabled()
        shot("AndOffline")
        compose.runOnUiThread { model.connectionChanged(true) }
        until("recovery") { model.complete && !model.loading }
        pressIcon(R.string.notices)
        see(R.string.notices_none)
        shot("AndNotifikasiKosong")
        assertFalse(shown(text(R.string.offline)))
    }

    @Test fun pastesAScannedAddressWithoutACamera() {
        opened(::usual)
        val friend = evmAddress(Phrase.create(12))
        press(R.string.send)
        pressIcon(R.string.scan)
        see(R.string.scan_text)
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", "halo"))
        press(R.string.scan_paste)
        see(R.string.scan_other, "network" to "Base")
        shot("AndPindai")
        clipboard.setPrimaryClip(ClipData.newPlainText("", "ethereum:${friend.text}@8453"))
        press(R.string.scan_paste)
        see(friend.text)
    }

    /** The camera answers for every picture it takes, and more than one answer can wait before its screen is gone. */
    @Test fun aCodeThatIsReadMoreThanOnceStaysOnTheTransfer() {
        opened(::usual)
        val friend = evmAddress(Phrase.create(12))
        press(R.string.send)
        pressIcon(R.string.scan)
        see(R.string.scan_text)
        compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "ethereum:${friend.text}@8453"))
        val read = button(text(R.string.scan_paste)).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { repeat(3) { assertTrue(read()) } }
        see(friend.text)
        compose.onNode(hasTestTag("amount")).assertIsDisplayed()
        // The way back is still whole.
        back()
        see(R.string.total)
        assertFalse(shown(friend.text))
    }

    @Test fun goesBackAtOnceAndWithoutAnyEffect() {
        opened(::usual)
        val light = { WindowCompat.getInsetsController(compose.activity.window, compose.activity.window.decorView).isAppearanceLightStatusBars }
        fun swipe(step: (OnBackPressedDispatcher) -> Unit) { compose.runOnUiThread { step(compose.activity.onBackPressedDispatcher) }; compose.waitForIdle() }
        press(R.string.send)
        see(R.string.recipient)
        pass(2_000)
        assertTrue(light())

        // A finger that swipes back changes nothing until it lets go.
        val before = picture("AndKembaliSebelum")
        swipe { it.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT)) }
        for (progress in listOf(.2f, .6f, 1f)) {
            swipe { it.dispatchOnBackProgressed(BackEventCompat(progress * 600, 900f, progress, BackEventCompat.EDGE_LEFT)) }
            assertTrue("the screen moved at $progress", before.sameAs(picture("AndKembaliGeser")))
        }
        swipe { it.dispatchOnBackCancelled() }
        assertTrue(before.sameAs(picture("AndKembaliBatal")))
        assertTrue(light())

        // Letting go shows the other screen in the next frames, and so does the arrow.
        compose.mainClock.autoAdvance = false
        for (way in listOf<() -> Unit>({ compose.activity.onBackPressedDispatcher.onBackPressed() }, {
            compose.activity.onBackPressedDispatcher.run { dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT)); dispatchOnBackProgressed(BackEventCompat(500f, 900f, .8f, BackEventCompat.EDGE_LEFT)); onBackPressed() }
        })) {
            compose.runOnUiThread { way() }
            var frames = 0
            while (shown(text(R.string.recipient))) { assertTrue("still there after $frames frames", frames < 10); frames++; compose.mainClock.advanceTimeByFrame() }
            assertTrue(shown(text(R.string.total)))
            assertFalse(light())
            compose.mainClock.autoAdvance = true
            press(R.string.send)
            pass(2_000)
            compose.mainClock.autoAdvance = false
        }
    }

    /** Sends ether on Ethereum and stops on the page of the transfer. */
    private fun transfer(amount: String) {
        press("Ethereum")
        press(R.string.send)
        type(R.string.recipient, evmAddress(Phrase.create(12)).text)
        typeAmount(amount)
        press(R.string.next)
        see(R.string.review)
        press(R.string.review_go)
        until("the transfer screen") { compose.onAllNodes(hasTestTag("steps")).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    }
    private fun down() { compose.onNode(hasTestTag("hash")).performScrollTo(); compose.waitForIdle() }
    private fun up() { compose.onNode(hasTestTag("steps")).performScrollTo(); compose.waitForIdle() }

    @Test fun countsDownUntilTheTransferIsConfirmed() {
        opened(::usual)
        traffic.hideReceipts = true
        transfer("0,01")
        see(R.string.step_sent)
        see(R.string.step_waiting)
        until("the first details") { shown(text(R.string.detail_nonce)) }
        val sent = model.history.single()
        assertEquals(Status.PENDING to true, sent.status to sent.accepted)
        assertEquals(24_000L, sent.expected!! - sent.time)
        val left = { Regex("Kira-kira (\\d+) detik lagi").find(texts())!!.groupValues[1].toInt() }
        val first = left()
        assertTrue("$first seconds", first in 15..24)
        late = 8_000
        pass(1_100)
        assertTrue("${left()} seconds after $first", left() in first - 12..first - 8)
        shot("AndKirimTunggu")
        down()
        shot("AndKirimTungguDetail")
        up()
        assertFalse(shown(text(R.string.detail_block)))

        // Later than usual, it says so instead of counting below zero.
        late = 26_000
        pass(1_100)
        see(R.string.step_soon)
        late = 200_000
        pass(1_100)
        assertTrue(Regex("Lebih lama dari biasanya. Sudah 3 menit \\d+ detik.").containsMatchIn(texts()))
        shot("AndKirimLama")

        // Leaving and coming back finds the same count.
        press(R.string.to_wallet)
        press(R.string.history)
        press(text(R.string.pending))
        see(R.string.step_waiting)
        assertTrue("Sudah 3 menit" in texts())

        traffic.hideReceipts = false
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.single().status == Status.SUCCESS }
        see(R.string.step_confirmed)
        until("all details") { pass(1_000); shown(text(R.string.detail_gas_used)) }
        see(say(R.string.step_recorded, "network" to "Ethereum"))
        shot("AndKirimSelesai")
        down()
        for (id in listOf(R.string.detail_block, R.string.detail_nonce, R.string.detail_gas_price, R.string.detail_base_fee, R.string.detail_tip, R.string.detail_block_time)) assertTrue(text(id), shown(text(id)))
        assertTrue("21.000 dari 21.000 (100%)" in texts() || Regex("21\\.000 dari [\\d.]+ \\(\\d+%\\)").containsMatchIn(texts()))
        assertTrue(Regex("[\\d,.]+ Gwei").containsMatchIn(texts()))
        shot("AndKirimSelesaiDetail")
        press(R.string.copy)
        assertEquals(model.history.single().hash, compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
    }

    /** A record is there before any server has seen the transfer, and the page says exactly that. */
    @Test fun saysWhenNoServerHasAnsweredYet() {
        opened(::usual)
        traffic.silent += "ethereum"
        transfer("0,01")
        see(R.string.step_sending)
        see(R.string.step_sending_text)
        assertFalse(model.history.single().accepted)
        assertFalse(shown("Kira-kira"))
        shot("AndKirimBelumDijawab")
        traffic.silent.clear()
        // The network has it after all, and the page notices without any help.
        until("an answer") { pass(5_000); shown(text(R.string.step_sent)) }
        assertTrue(model.history.single().accepted)
    }

    @Test @Config(qualifiers = "in-w412dp-h892dp-night-xhdpi") fun transferInTheDark() {
        opened(::usual)
        traffic.hideReceipts = true
        transfer("0,01")
        until("the first details") { shown(text(R.string.detail_nonce)) }
        shot("AndKirimTungguGelap")
        traffic.hideReceipts = false
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.single().status == Status.SUCCESS }
        until("all details") { pass(1_000); shown(text(R.string.detail_gas_used)) }
        shot("AndKirimSelesaiGelap")
    }

    @Test @Config(qualifiers = "en-w320dp-h568dp-xhdpi", fontScale = 1.5f) fun transferOnASmallPhoneInEnglish() {
        opened(::usual)
        traffic.hideReceipts = true
        transfer("0.01")
        until("the first details") { shown(text(R.string.detail_nonce)) }
        up()
        shot("KecilKirimTunggu")
        down()
        shot("KecilKirimDetail")
        assertAddressIsWhole(Networks.byId("ethereum")!!.check(model.history.single().other).orNull!!)
    }

    @Test @Config(qualifiers = "en-w320dp-h568dp-xhdpi", fontScale = 1.5f) fun smallPhoneWithLargeTextInEnglish() {
        opened(::usual)
        see("$2,333.57")
        shot("KecilBeranda")
        press(R.string.send)
        type(R.string.recipient, evmAddress(Phrase.create(12)).text)
        typeAmount("0.05")
        shot("KecilKirim")
        press(R.string.next)
        see(R.string.review)
        shot("KecilKonfirmasi")
        assertAddressIsWhole()
        button(text(R.string.review_go)).performScrollTo().assertIsDisplayed()
    }
}
