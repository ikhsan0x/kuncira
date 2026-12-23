package org.kuncira.wallet

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Status
import org.kuncira.core.check

class DogecoinTest : AppTest() {
    private val dogecoin = Networks.byId("dogecoin")!!
    private val friend = "DH5yaieqoZN36fDVciNyRueRGvGLR3mr7L"

    @Test fun receivesAndSendsOnOneAddress() {
        vault.phrase = org.kuncira.core.Phrase.create(12)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        val mine = model.addressOn(dogecoin)
        assertTrue(mine.text.startsWith("D"))
        traffic.dogecoin.test("fund", "address" to mine.text, "amount" to 100_000_000_000L)
        model.refresh()
        until("the balance") { !model.loading && model.holding("dogecoin/native")?.balance == BigInteger.valueOf(100_000_000_000) }
        see("US$ 50,00")
        press("Dogecoin")
        press(R.string.send)
        type(R.string.recipient, "LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1")
        see("yang diawali D, A, atau 9")
        type(R.string.recipient, friend)
        typeAmount("250")
        shot("DogecoinKirim")
        press(R.string.next)
        see("0,03164 DOGE") // 226 bytes at 14,000 koinu
        assertAddressIsWhole(dogecoin.check(friend).orNull!!)
        shot("DogecoinPeriksa")
        press(R.string.review_go)
        until("the transfer") { traffic.dogecoin.test("balance", "address" to friend) == "25000000000" }
        see(R.string.tx_pending, "amount" to "250", "symbol" to "DOGE")
        traffic.dogecoin.test("mine")
        until("the receipt") { wait(java.time.Duration.ofSeconds(10)); model.history.any { it.status == Status.SUCCESS && it.other == friend } }
        assertEquals(mine, model.addressOn(dogecoin)) // the address stays the same, unlike on Bitcoin
        // What was seen once stays, and is not asked for again.
        model.refreshHistory()
        until("the history") { !model.loadingHistory && model.history.count { it.networkId == "dogecoin" } == 2 }
        val before = traffic.asked.size
        model.refreshHistory()
        until("the history again") { !model.loadingHistory }
        assertEquals(2, model.history.count { it.networkId == "dogecoin" })
        assertFalse(traffic.asked.drop(before).any { it.first == "dogecoin" && "/transaction/" in it.second })
    }
}
