package org.kuncira.wallet

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Status
import org.kuncira.core.check

class SuiTest : AppTest() {
    private val sui = Networks.byId("sui")!!
    private val friend = "0xf32c03001ec2709b246833b4aa8a94ee293b6220c39190cdb01e3bf9e4dffaa4"

    @Test fun sendsUsdcAndPaysTheFeeFromTheAddressItself() {
        vault.phrase = org.kuncira.core.Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val mine = model.addressOn(sui)
        assertTrue(mine.text.startsWith("0x") && mine.text.length == 66)
        // The SUI is not kept in an object, but by the address itself.
        traffic.sui.test("fund", "address" to mine.text, "amount" to 2_000_000_000, "held" to true)
        traffic.sui.test("fund", "address" to mine.text, "amount" to 25_000_000, "coin" to "usdc")
        model.refresh()
        until("the balance") { !model.loading && model.holding("sui/native")?.balance == BigInteger.valueOf(2_000_000_000) }
        see("US$ 31,00")
        press("25 USDC")
        shot("SuiKoin")
        press(R.string.send)
        type(R.string.recipient, friend)
        typeAmount("10")
        press(R.string.next)
        see(R.string.note_unused, "network" to "Sui")
        assertAddressIsWhole(sui.check(friend).orNull!!)
        shot("SuiPeriksa")
        press(R.string.review_go)
        until("the receipt") { wait(java.time.Duration.ofSeconds(4)); model.history.any { it.status == Status.SUCCESS && it.other == friend } }
        see(R.string.tx_sent, "amount" to "10", "symbol" to "USDC")
        shot("SuiStatus")
        assertEquals("10000000", traffic.sui.test("balance", "address" to friend, "coin" to "usdc"))
    }
}
