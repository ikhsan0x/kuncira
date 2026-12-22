package org.kuncira.wallet

import android.content.ClipboardManager
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import java.math.BigInteger
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Keys
import org.kuncira.core.Phrase
import org.kuncira.core.Status
import org.kuncira.wallet.ui.say
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class SendTest : AppTest() {
    @Test fun sendsEtherAndShowsTheResult() {
        val me = opened(::usual)
        val friend = Keys.addresses(Phrase.create(12), 1).single()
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
        val friend = Keys.addresses(Phrase.create(12), 1).single()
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
        see(R.string.rpc_failed, "networks" to "BNB Chain")
        see("US$ 2.333,57")
        shot("AndRpc")
        traffic.down.clear()
        compose.runOnUiThread { model.connectionChanged(false) }
        see(R.string.offline)
        compose.onAllNodes(hasText(text(R.string.send)) and hasClickAction()).onFirst().assertIsNotEnabled()
        shot("AndOffline")
        compose.runOnUiThread { model.connectionChanged(true) }
        until("recovery") { model.complete && !model.loading }
        assertFalse(shown(text(R.string.offline)))
    }

    @Test fun pastesAScannedAddressWithoutACamera() {
        opened(::usual)
        val friend = Keys.addresses(Phrase.create(12), 1).single()
        press(R.string.send)
        pressIcon(R.string.scan)
        see(R.string.scan_text)
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", "halo"))
        press(R.string.scan_paste)
        see(R.string.scan_other)
        shot("AndPindai")
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", "ethereum:${friend.text}@8453"))
        press(R.string.scan_paste)
        see(friend.text)
    }

    @Test @Config(qualifiers = "en-w320dp-h568dp-xhdpi", fontScale = 1.5f) fun smallPhoneWithLargeTextInEnglish() {
        opened(::usual)
        see("$2,333.57")
        shot("KecilBeranda")
        press(R.string.send)
        type(R.string.recipient, Keys.addresses(Phrase.create(12), 1).single().text)
        typeAmount("0.05")
        shot("KecilKirim")
        press(R.string.next)
        see(R.string.review)
        shot("KecilKonfirmasi")
        assertAddressIsWhole()
        button(text(R.string.review_go)).performScrollTo().assertIsDisplayed()
    }
}
