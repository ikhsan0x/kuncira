package org.kuncira.wallet

import java.math.BigInteger
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.check

class LitecoinTest : AppTest() {
    private val litecoin = Networks.byId("litecoin")!!
    private val friend = "LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1"

    @Test fun sendsCoinsThatCameFromThePrivateSide() {
        vault.phrase = org.kuncira.core.Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val mine = model.addressOn(litecoin)
        assertTrue(mine.text.startsWith("ltc1q"))
        traffic.litecoin.test("fund", "address" to mine.text, "amount" to 50_000_000, "payer" to "private")
        Thread.sleep(1100)
        model.refresh()
        until("the balance") { !model.loading && model.holding("litecoin/native")?.balance == BigInteger.valueOf(50_000_000) }
        see("US$ 40,00")
        press("Litecoin")
        press(R.string.send)
        type(R.string.recipient, "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy")
        see("yang diawali ltc1, L, atau M")
        type(R.string.recipient, friend)
        typeAmount("0,2")
        press(R.string.next)
        // Six blocks have to follow a payment from the private side.
        see(R.string.waiting_coins, "network" to "Litecoin", "n" to 15)
        shot("LitecoinKirim")
        traffic.litecoin.test("mine", "blocks" to 5)
        Thread.sleep(5100) // the account is read again
        typeAmount("0,20")
        press(R.string.next)
        assertAddressIsWhole(litecoin.check(friend).orNull!!)
        shot("LitecoinPeriksa")
        press(R.string.review_go)
        until("the transfer") { traffic.litecoin.test("balance", "address" to friend) == "20000000" }
        see(R.string.tx_pending, "amount" to "0,2", "symbol" to "LTC")
    }
}
