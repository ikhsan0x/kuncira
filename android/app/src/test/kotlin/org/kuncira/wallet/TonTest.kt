package org.kuncira.wallet

import androidx.compose.ui.test.assertIsNotEnabled
import java.io.File
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Phrase
import org.kuncira.core.Status
import org.kuncira.core.check

class TonTest : AppTest() {
    private val vectors = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/ton.json").readText()).jsonObject
    private val ton = Networks.byId("ton")!!
    private val usdt = ton.tokens.first()
    private val friend = vectors.getValue("addresses").jsonObject.getValue("accept").jsonArray[0].jsonObject.getValue("address").jsonPrimitive.content

    @Test fun sendsUsdtAndTonWithAMemo() {
        vault.phrase = Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val me = model.addressOn(ton).text
        assertTrue(me.startsWith("UQ"))
        traffic.ton.test("fund", "owner" to me, "amount" to 5_000_000_000)
        traffic.ton.test("tokens", "owner" to me, "amount" to 250_000_000)
        traffic.ton.test("exchange", "account" to friend)
        model.refresh()
        until("the coins") { !model.loading && model.holding("ton/${usdt.address}")?.balance?.toLong() == 250_000_000L }
        see("US$ 260,00")
        press("Tether USD")
        press(R.string.send)
        type(R.string.recipient, model.address.text)
        see("yang diawali UQ atau EQ")
        type(R.string.recipient, friend)
        typeAmount("100")
        see(R.string.memo_text)
        press(R.string.next)
        see(R.string.note_memo) // this address belongs to an exchange
        back()
        type(R.string.memo, "7".repeat(121))
        see(R.string.memo_long)
        button(text(R.string.next)).assertIsNotEnabled()
        type(R.string.memo, "104882137")
        shot("TonKirim")
        press(R.string.next)
        see("104882137")
        see(R.string.note_refund, "coin" to "TON")
        see("0,06 TON, US$ 0,12")
        assertAddressIsWhole(ton.check(friend).orNull!!)
        shot("TonPeriksa")
        press(R.string.review_go)
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.any { it.status == Status.SUCCESS && it.asset == usdt.address } }
        see(R.string.tx_sent, "amount" to "100", "symbol" to "USDT")
        see("104882137")
        shot("TonStatus")
        assertEquals("100000000", traffic.ton.test("tokens", "owner" to friend))
        model.refreshHistory()
        until("the history") { !model.loadingHistory && model.fetched.items.any { it.asset == usdt.address } }
        assertEquals(1, model.history.count { it.asset == usdt.address }) // the same transfer, not a second one
    }
}
