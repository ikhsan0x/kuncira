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
import org.kuncira.core.check

class SolanaTest : AppTest() {
    private val solana = Networks.byId("solana")!!
    private val coin = solana.tokens.first()
    private val friend = "oeYf6KAJkLYhBuR8CiGc6L4D4Xtfepr85fuDgA9kq96"
    private val phrase = "legal winner thank year wave sausage worth useful legal winner thank yellow".split(" ")
    private val me = Keys.addresses(phrase, 1).single().getValue(Family.SOLANA)
    /** The token account of that address, from the shared vectors. */
    private val box = "HpjzXPf8y9CNLxRPZDKFXH7kvKtkfX4BKpxnmsG23vuE"

    private fun openedWithCoins() {
        vault.phrase = phrase
        traffic.solana.test("fund", "owner" to me.text, "amount" to 1_000_000_000)
        traffic.solana.test("token", "at" to box, "mint" to coin.address, "owner" to me.text, "amount" to 250_000_000)
        launch()
        until("the coins") { model.stage == Stage.OPEN && !model.loading && model.holding("solana/${coin.address}")?.balance?.toLong() == 250_000_000L }
    }

    @Test fun sendsUsdcAlsoAfterALongPrompt() {
        openedWithCoins()
        see("US$ 450,00")
        press("USD Coin")
        press(R.string.send)
        type(R.string.recipient, model.address.text)
        see(R.string.addr_other_any, "kind" to "EVM", "network" to "Solana")
        button(text(R.string.next)).assertIsNotEnabled()
        type(R.string.recipient, friend)
        typeAmount("100")
        press(R.string.next)
        see(R.string.note_unused, "network" to "Solana")
        see(R.string.note_token_account, "symbol" to "USDC", "network" to "Solana")
        assertAddressIsWhole(solana.check(friend).orNull!!)
        shot("SolanaPeriksa")
        // The first block is forgotten while Android's prompt is open. The app has taken a newer one by then.
        // One question follows only after the answer to the last one was used, so the second shows that the first is in place.
        gates.before = {
            traffic.solana.test("forget")
            val asked = traffic.asked.count { "getLatestBlockhash" in it.second }
            for (n in 1..2) { wait(java.time.Duration.ofSeconds(9)); until("newer block $n") { traffic.asked.count { "getLatestBlockhash" in it.second } >= asked + n } }
        }
        press(R.string.review_go)
        gates.before = {}
        until("the receipt") { wait(java.time.Duration.ofSeconds(4)); model.history.any { it.status == Status.SUCCESS } }
        see(R.string.tx_sent, "amount" to "100", "symbol" to "USDC")
        shot("SolanaStatus")
    }

    @Test fun remembersTheHistoryThatServersForget() {
        openedWithCoins()
        press("1 SOL")
        press(R.string.send)
        type(R.string.recipient, friend)
        typeAmount("0,0001")
        press(R.string.next)
        see(R.string.min_new, "network" to "Solana", "amount" to "0,0003296", "symbol" to "SOL")
        typeAmount("0,25")
        press(R.string.next)
        press(R.string.review_go)
        until("the transfer") { traffic.solana.test("balance", "owner" to friend) == "250000000" }
        model.refreshHistory()
        until("the history") { model.fetched.items.size == 1 && model.data.seen[me.text]?.size == 1 }
        traffic.solana.test("reset")
        model.lock()
        until("open again") { model.stage == Stage.OPEN && !model.loadingHistory && model.fetched.items.isEmpty() }
        assertEquals(1, model.history.size)
        press(R.string.history)
        see(R.string.history_recent, "networks" to "Solana")
        assertTrue(shown("−0,25 SOL"))
    }
}
