package org.kuncira.wallet

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Status
import org.kuncira.core.check

class XrpTest : AppTest() {
    private val xrp = Networks.byId("xrp")!!

    @Test fun opensAnAccountAndSendsToAnExchange() {
        vault.phrase = org.kuncira.core.Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val mine = model.addressOn(xrp)
        assertTrue(mine.text.startsWith("r"))
        press(R.string.receive)
        press("XRP Ledger")
        see(R.string.first_deposit, "network" to "XRP Ledger", "amount" to "1", "symbol" to "XRP")
        shot("XrpTerima")
        back(); back()
        traffic.xrp.test("fund", "address" to mine.text, "amount" to 100_000_000)
        model.refresh()
        until("the balance") { !model.loading && model.holding("xrp/native")?.balance == BigInteger.valueOf(100_000_000) }
        see("US$ 200,00")
        press("XRP")
        see(R.string.locked, "network" to "XRP Ledger", "amount" to "1", "symbol" to "XRP")
        shot("XrpKoin")
        press(R.string.send)
        val exchange = xrp.check(traffic.xrp.test("exchange")).orNull!!
        type(R.string.recipient, exchange.text)
        typeAmount("99,5")
        press(R.string.next)
        see(R.string.reserve, "network" to "XRP Ledger", "amount" to "1", "symbol" to "XRP")
        typeAmount("20,5")
        press(R.string.next)
        see(R.string.tag_needed)
        type(R.string.tag, "4294967296")
        see(R.string.tag_wrong)
        type(R.string.tag, "109722468")
        shot("XrpKirim")
        press(R.string.next)
        see("109722468")
        assertAddressIsWhole(exchange)
        shot("XrpPeriksa")
        press(R.string.review_go)
        see(R.string.tx_pending, "amount" to "20,5", "symbol" to "XRP")
        traffic.xrp.test("close")
        until("the receipt") { wait(java.time.Duration.ofSeconds(4)); model.history.any { it.status == Status.SUCCESS && it.other == exchange.text } }
        see(R.string.tx_sent, "amount" to "20,5", "symbol" to "XRP")
        shot("XrpStatus")
        assertEquals("70500000", traffic.xrp.test("balance", "address" to exchange.text))
    }
}
