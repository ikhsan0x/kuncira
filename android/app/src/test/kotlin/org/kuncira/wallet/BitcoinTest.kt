package org.kuncira.wallet

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Status
import org.kuncira.core.check

class BitcoinTest : AppTest() {
    private val bitcoin = Networks.byId("bitcoin")!!
    private val friend = "bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr"
    private fun fund(address: String, amount: Long, confirmed: Boolean = true) = traffic.bitcoin.test("fund", "address" to address, "amount" to amount, "confirmed" to confirmed)
    private fun balance() = model.holding("bitcoin/native")?.balance
    /** Reads the account again. What was read less than a second ago is not asked again, so this waits. */
    private fun reread(expected: Long) { Thread.sleep(1100); model.refresh(); until("$expected satoshi") { !model.loading && balance() == BigInteger.valueOf(expected) } }

    @Test fun receivesOnNewAddressesAndSends() {
        vault.phrase = org.kuncira.core.Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val first = model.addressOn(bitcoin)
        assertTrue(first.text.startsWith("bc1q"))
        fund(first.text, 300_000)
        reread(300_000)
        see("US$ 300,00")
        val second = model.addressOn(bitcoin)
        assertNotEquals(first, second)
        assertEquals(model.accountName, model.nameOf(first))
        press(R.string.receive)
        press("Bitcoin")
        see(R.string.new_address)
        assertAddressIsWhole(second)
        shot("BitcoinTerima")
        back(); back()
        fund(second.text, 200_000, confirmed = false)
        reread(500_000)

        press("Bitcoin")
        assertFalse(shown(text(R.string.open_explorer))) // one address would not show the whole account
        press(R.string.send)
        type(R.string.recipient, model.address.text)
        see("yang diawali bc1, 1, atau 3")
        type(R.string.recipient, friend)
        // The second payment has not been recorded yet, so it cannot be spent.
        typeAmount("0,004")
        press(R.string.next)
        see(R.string.waiting_coins, "network" to "Bitcoin", "n" to 60)
        typeAmount("0,0025")
        press(R.string.speed_fast)
        press(R.string.next)
        see("0,00001556 BTC") // a weight of 610, at 10.2 satoshi for four units
        back()
        press(R.string.speed_normal)
        shot("BitcoinKirim")
        press(R.string.next)
        see("0,00000613 BTC")
        assertAddressIsWhole(bitcoin.check(friend).orNull!!)
        shot("BitcoinPeriksa")
        press(R.string.review_go)
        until("the transfer") { traffic.bitcoin.test("balance", "address" to friend) == "250000" }
        see(R.string.tx_pending, "amount" to "0,0025", "symbol" to "BTC")
        val asked = { traffic.asked.count { it.first == "bitcoin" && it.second.startsWith("/tx/") } }
        wait(java.time.Duration.ofSeconds(4))
        val before = asked()
        for (n in 1..4) wait(java.time.Duration.ofSeconds(4))
        assertTrue("asked ${asked() - before} times in 16 seconds", asked() - before <= 2) // blocks take minutes
        traffic.bitcoin.test("mine")
        until("the receipt") { wait(java.time.Duration.ofSeconds(10)); model.history.any { it.status == Status.SUCCESS && it.other == friend } }
        see(R.string.tx_sent, "amount" to "0,0025", "symbol" to "BTC")
    }

    @Test fun remembersTheNextAddressWithoutAConnection() {
        vault.phrase = org.kuncira.core.Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val first = model.addressOn(bitcoin)
        fund(first.text, 50_000)
        reread(50_000)
        val next = model.addressOn(bitcoin)
        assertNotEquals(first, next)
        traffic.down += Networks.all.map { it.id }
        model.lock()
        until("open again") { model.stage == Stage.OPEN && !model.loading }
        assertEquals(next, model.addressOn(bitcoin))
    }
}
