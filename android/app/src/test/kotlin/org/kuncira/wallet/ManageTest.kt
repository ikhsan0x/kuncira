package org.kuncira.wallet

import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Networks
import org.kuncira.core.Phrase
import org.kuncira.wallet.ui.say
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class ManageTest : AppTest() {
    @Test fun managesAccountsTokensAndServers() {
        val phrase: List<String>
        opened(::usual).also { phrase = vault.phrase!! }
        val switch = say(R.string.switch_account, "name" to text(R.string.main_account))
        compose.onNode(hasContentDescription(switch)).performClick()
        press(R.string.add_account)
        until("the second account") { model.data.current == 1 && !model.loading }
        assertEquals(evmAddress(phrase, 1), model.address)
        compose.onNode(hasContentDescription(say(R.string.switch_account, "name" to say(R.string.account_n, "n" to 2)))).performClick()
        press(R.string.rename, "name" to say(R.string.account_n, "n" to 2))
        type(R.string.account_name, "Tabungan")
        press(R.string.save)
        see("Tabungan")
        shot("AndAkun")
        press(text(R.string.main_account))
        until("the first account") { model.data.current == 0 && !model.loading }

        val fake = evmAddress(Phrase.create(12))
        Chains.placeToken("arbitrum", fake.text, "USDC", "USD Coin", 6)
        press(R.string.add_token)
        press("Arbitrum")
        type(R.string.contract, fake.text)
        press(R.string.token_find)
        see(R.string.token_impostor)
        shot("AndTambahToken")
        press(R.string.token_add, "symbol" to "USDC")
        until("the token") { model.holding("arbitrum/${fake.text}") != null }

        press(R.string.settings)
        press(R.string.rpc)
        shot("AndServer")
        pressIcon(R.string.choose_rpc_network)
        see(R.string.search_network)
        shot("AndServerPilih")
        type(R.string.search_network, "zzz")
        see(R.string.search_none, "text" to "zzz")
        type(R.string.search_network, "bas")
        assertFalse(shown("Arbitrum"))
        shot("AndServerCari")
        press("Base")
        assertFalse(shown(text(R.string.search_network)))
        press(R.string.rpc_own)
        type(R.string.rpc_url, "http://example.com", "network" to "Base")
        press(R.string.save)
        see(R.string.rpc_bad_android)
        type(R.string.rpc_url, Networks.byId("polygon")!!.rpc.first(), "network" to "Base")
        press(R.string.save)
        see(R.string.rpc_wrong, "network" to "Base")
        assertTrue(model.data.rpc.isEmpty())
        type(R.string.rpc_url, base.rpc.last(), "network" to "Base")
        press(R.string.save)
        see(R.string.rpc_saved, "network" to "Base")
        assertEquals(setOf("base"), model.data.rpc.keys)
        button(text(R.string.save)).assertIsNotEnabled()
        shot("AndServerSendiri")
        press(R.string.rpc_default)
        see(R.string.rpc_back, "network" to "Base")
        assertTrue(model.data.rpc.isEmpty())
        back()
        assertFalse(model.networks.any { it.testnet })
        press(R.string.testnets)
        until("Sepolia") { model.networks.any { it.testnet } }
    }

    @Test fun opensTheTermsAndThePrivacyPolicyInTheUsersLanguage() {
        opened()
        press(R.string.settings)
        val next = { shadowOf(compose.activity).nextStartedActivity?.dataString }
        while (next() != null) { /* nothing from before */ }
        press(R.string.terms)
        assertEquals("https://kuncira.kevincode.space/id/terms", next())
        press(R.string.privacy)
        assertEquals("https://kuncira.kevincode.space/id/privacy", next())
        shot("AndPengaturanBawah")
    }

    @Test fun hidesANetworkAndLeavesItsServersAlone() {
        opened { Chains.setNative("base", it, Chains.ETH); Chains.setNative("bnb", it, Chains.ETH) }
        see("BNB Chain")
        press(R.string.settings)
        press(R.string.networks)
        shot("AndJaringan")
        press("BNB Chain")
        traffic.asked.clear()
        model.lock()
        until("open again") { model.stage == Stage.OPEN && !model.loading && model.readings.isNotEmpty() }
        assertTrue(model.holdings.none { it.network.id == "bnb" })
        // Prices of TRON's coins still come from there, but it never sees the address.
        val asked = { id: String -> traffic.asked.any { (network, body) -> network == id && model.address.text.drop(2).lowercase() in body.lowercase() } }
        assertTrue(asked("base"))
        assertFalse(asked("bnb"))
        model.showNetwork(Networks.byId("bnb")!!, true)
        until("BNB again") { model.holding("bnb/native")?.balance == Chains.ETH }
    }

    @Test fun asksEtherscanOnlyWithTheUsersOwnKey() {
        val me = opened(::usual)
        val key = "K".repeat(34)
        assertFalse("api.etherscan.io" in traffic.hosts)
        val now = System.currentTimeMillis() / 1000
        traffic.etherscan = { q ->
            assertEquals(key, q["apikey"])
            if (q["chainid"] == "8453") """{"status":"0","message":"NOTOK","result":"Free API access is not supported for this chain. Please upgrade your api plan"}"""
            else if (q["action"] == "txlist" && q["chainid"] == "1") """{"status":"1","message":"OK","result":[{"hash":"0x${"ab".repeat(32)}","from":"${usdc.address}","to":"${me.text}","value":"38100000000000000","timeStamp":"$now","isError":"0","txreceipt_status":"1","gasUsed":"21000","gasPrice":"1000000000","contractAddress":"","input":"0x"}]}"""
            else """{"status":"0","message":"No transactions found","result":[]}"""
        }
        press(R.string.history)
        press(R.string.history_on)
        type(R.string.key_label, key)
        shot("RiwayatLengkap")
        press(R.string.key_on)
        until("the history") { wait(Duration.ofMillis(500)); model.history.size == 1 && !model.loadingHistory }
        see("+0,0381 ETH")
        see(R.string.history_missing, "networks" to "Base")
        shot("RiwayatEtherscan")
        assertTrue("api.etherscan.io" in traffic.hosts)
    }

    @Test fun receivesWithAnAddressThatCanBeCopied() {
        val me = opened()
        press(R.string.receive)
        press(R.string.and_more, "network" to "Ethereum", "n" to 9)
        see(say(R.string.one_address, "networks" to "Ethereum, Base, Arbitrum"))
        shot("AndTerima")
        press(R.string.copy)
        see(R.string.copied)
        assertEquals(me.text, compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        back()
        assertNotEquals("", model.accountName)
    }

    @Test @Config(qualifiers = "in-w412dp-h892dp-night-xhdpi") fun darkScreens() {
        val friend = evmAddress(Phrase.create(12))
        opened(::usual)
        shot("AndBerandaGelap")
        press(R.string.settings)
        shot("AndPengaturanGelap")
        press(R.string.wallet)
        press(R.string.receive)
        shot("AndTerimaGelap")
        back()
        press(R.string.send)
        type(R.string.recipient, friend.text)
        typeAmount("0,05")
        press(R.string.next)
        see(R.string.review)
        shot("AndKonfirmasiGelap")
    }
}
