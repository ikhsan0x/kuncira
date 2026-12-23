package org.kuncira.wallet

import androidx.compose.ui.test.assertIsNotEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Family
import org.kuncira.core.Keys
import org.kuncira.core.Networks
import org.kuncira.core.Phrase
import org.kuncira.core.Status

class TronTest : AppTest() {
    private val tron = Networks.byId("tron")!!
    private val usdt = tron.tokens.first().address
    private fun friend() = Keys.addresses(Phrase.create(12), 1).single().getValue(Family.TRON)

    @Test fun receivesAfterChoosingTheNetwork() {
        opened()
        press(R.string.receive)
        see(R.string.choose_network)
        shot("TronPilih")
        press("TRON")
        see(R.string.receive_on, "network" to "TRON")
        see(R.string.only_network, "networks" to "TRON")
        assertAddressIsWhole(model.addressOn(tron))
        shot("TronTerima")
    }

    @Test fun sendsUsdtAndThenAllTrx() {
        val evm = opened()
        val me = model.addressOn(tron)
        val friend = friend()
        traffic.tron.coins[me.text] = 100_000_000
        traffic.tron.tokens[me.text] = 250_000_000
        traffic.tron.rows += TronNode.Row("ab".repeat(32), friend.text, me.text, usdt, 250_000_000)
        traffic.tron.rows += TronNode.Row("cd".repeat(32), friend.text, me.text, usdt, 1)
        model.refresh(); model.refreshHistory()
        see("US$ 278,00")
        until("the history") { model.history.size == 1 && model.fetched.hidden == 1 }

        press("Tether USD")
        press(R.string.send)
        type(R.string.recipient, evm.text)
        see(R.string.addr_other, "kind" to "EVM", "network" to "TRON", "start" to "T")
        shot("TronAlamatSalah")
        button(text(R.string.next)).assertIsNotEnabled()
        type(R.string.recipient, friend.text)
        typeAmount("100")
        press(R.string.next)
        see(R.string.note_first_token, "symbol" to "USDT")
        see("14,3313 TRX, US$ 4,01")
        assertAddressIsWhole(friend)
        shot("TronPeriksa")
        press(R.string.review_go)
        until("the receipt") { wait(java.time.Duration.ofSeconds(4)); model.history.any { it.status == Status.SUCCESS && it.fee == "13028500" } }
        see(R.string.tx_sent, "amount" to "100", "symbol" to "USDT")
        see("13,0285 TRX")
        shot("TronStatus")
        assertEquals(100_000_000L, traffic.tron.tokens[friend.text])

        press(R.string.to_wallet)
        until("the new balance") { model.holding("tron/native")?.balance?.toLong() == 86_971_500L }
        press("86,9715 TRX")
        press(R.string.send)
        type(R.string.recipient, me.text)
        typeAmount("1")
        press(R.string.next)
        see(R.string.self_transfer, "network" to "TRON", "symbol" to "TRX")
        type(R.string.recipient, friend.text)
        press(R.string.send_all)
        press(R.string.next)
        see(R.string.note_activation, "network" to "TRON")
        press(R.string.review_go)
        until("the transfer") { traffic.tron.coins[me.text] == 0L }
        assertTrue(traffic.tron.coins.getValue(friend.text) == 85_871_500L)
    }

    @Test fun neverSendsAnExpiredTransaction() {
        opened()
        val me = model.addressOn(tron)
        traffic.tron.coins[me.text] = 50_000_000
        val friend = friend().also { traffic.tron.coins[it.text] = 1 }
        model.refresh()
        until("the balance") { model.holding("tron/native")?.balance?.toLong() == 50_000_000L }
        press("TRON")
        press(R.string.send)
        type(R.string.recipient, friend.text)
        typeAmount("5")
        press(R.string.next)
        see("0 TRX")
        late = 11 * 60_000
        press(R.string.review_go)
        see(R.string.expired)
        assertTrue(traffic.tron.known.isEmpty())
    }
}
