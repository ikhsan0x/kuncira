package org.kuncira.wallet

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import java.math.BigInteger
import java.time.Duration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.Act
import org.kuncira.core.Address
import org.kuncira.core.Keys
import org.kuncira.core.Phrase
import org.kuncira.core.Status
import org.kuncira.core.checkContract
import org.kuncira.core.dapp.AppException
import org.kuncira.core.dapp.Dapps
import org.kuncira.core.evm.Erc20
import org.kuncira.core.evm.TypedData
import org.kuncira.core.evm.UNLIMITED
import org.kuncira.core.hexToBytes
import org.kuncira.core.keccak256
import org.kuncira.core.toHex
import org.kuncira.wallet.ui.LOGOS
import org.robolectric.annotation.Config

/** The browser for apps, with everything that a page can try. */
class BrowserTest : AppTest() {
    private val page get() = pages.page!!
    private val aave = "https://app.aave.com"
    private fun result(id: Long): JsonElement { until("an answer to $id") { id in page.answers }; assertNull(page.answers[id].toString(), page.code(id)); return page.answers.getValue(id).getValue("result") }
    private fun refusal(id: Long): Int { until("a refusal of $id") { id in page.answers }; return checkNotNull(page.code(id)) { page.answers[id].toString() } }
    private fun visit(url: String = "$aave/") { press(R.string.browser); compose.runOnUiThread { model.browser.go(url) }; until("the page") { pages.page != null && model.browser.url != null && model.browser.front } }
    private fun connect() { val id = page.ask("eth_requestAccounts"); approve(R.string.connect_go); result(id) }
    private fun use(network: String, chain: Long) { result(page.ask("wallet_switchEthereumChain", """[{"chainId":"0x${chain.toString(16)}"}]""")); until("the network") { model.browser.network?.id == network } }
    private fun transaction(to: Address, data: String = "0x", value: BigInteger = BigInteger.ZERO, from: Address = model.address) = page.ask("eth_sendTransaction", buildJsonArray { add(buildJsonObject { put("from", from.text); put("to", to.text); put("data", data); put("value", "0x" + value.toString(16)) }) }.toString())
    private fun call(signature: String, vararg words: ByteArray) = words.fold(keccak256(signature.encodeToByteArray()).copyOf(4)) { all, w -> all + w }.toHex()
    private fun word(address: Address) = ByteArray(12) + address.text.hexToBytes()
    private fun number(value: Long) = BigInteger.valueOf(value).toByteArray().let { ByteArray(32 - it.size) + it }

    @Test fun listsAppsAndOpensAddresses() {
        opened(::usual)
        press(R.string.browser)
        for (name in listOf("Uniswap", "Aave", "Lido", "OpenSea")) see(name)
        shot("Browser")
        // A name that fits no picture would quietly show a letter.
        assertEquals(LOGOS.keys, Dapps.all.mapNotNull { it.logo }.toSet())
        compose.onNodeWithText(say(R.string.browser_about, "date" to "26 Des 2026")).performScrollTo()
        shot("BrowserBawah")
        fun search(text: String) { compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(text); compose.waitForIdle() }
        search("aav")
        see("Aave")
        assertFalse(shown("Uniswap"))
        shot("BrowserCari")
        compose.onNode(hasSetTextAction()).performImeAction()
        until("the page") { pages.loaded == listOf("$aave/") }
        see("app.aave.com")
        see(R.string.browser_unconnected)
        shot("BrowserHalaman")
        back()
        see(R.string.browser_about, "date" to "26 Des 2026")
        assertTrue("a closed page is gone", page.gone)
        // Nothing that is typed goes anywhere, unless it is an address.
        for (wrong in listOf("koin gratis", "file:///sdcard", "app.aave.com@evil.example")) { search(wrong); see(R.string.browser_none); compose.onNode(hasSetTextAction()).performImeAction() }
        assertEquals(1, pages.loaded.size)
        search("http://toko.example/bayar")
        press(R.string.browser_open, "host" to "toko.example")
        until("the page") { pages.loaded.last() == "https://toko.example/bayar" }
        pressIcon(R.string.browser_close)
        see("Uniswap")
        back()
        see(R.string.total)
    }

    @Test fun connectsAPageAndSignsForIt() {
        val me = opened(::usual)
        visit()
        // Before it is connected, a page learns nothing.
        assertEquals(JsonArray(emptyList()), result(page.ask("eth_accounts")))
        assertEquals("0x1", result(page.ask("eth_chainId")).jsonPrimitive.content)
        for (method in listOf("personal_sign", "eth_sendTransaction", "eth_getBalance")) assertEquals(method, AppException.UNAUTHORIZED, refusal(page.ask(method, """["0x00","${me.text}"]""")))
        assertTrue(model.apps.waiting.isEmpty())

        val asked = page.ask("eth_requestAccounts")
        see(R.string.offer_title, "app" to "app.aave.com")
        see(R.string.visit_listed, "app" to "Aave")
        assertAddressIsWhole(me)
        assertFalse("the page is out of sight", page.shown)
        button(text(R.string.connect_go)).assertIsNotEnabled()
        pass(700)
        shot("SambungSitus")
        press(R.string.connect_go)
        assertEquals(JsonArray(listOf(JsonPrimitive(me.text))), result(asked))
        assertTrue(page.shown)
        assertEquals("connecting needs no fingerprint", 1, gates.asked.size)
        see(say(R.string.browser_connected, "account" to text(R.string.main_account)))

        use("base", 8453)
        assertEquals("chainChanged" to JsonPrimitive("0x2105"), page.events.last())
        assertEquals(AppException.UNKNOWN_NETWORK, refusal(page.ask("wallet_switchEthereumChain", """[{"chainId":"0x539"}]""")))
        assertEquals(AppException.UNSUPPORTED, refusal(page.ask("wallet_addEthereumChain", """[{"chainId":"0x539","rpcUrls":["https://evil.example"]}]""")))
        assertEquals("0x" + Chains.nativeBalance("base", me).toString(16), result(page.ask("eth_getBalance", """["${me.text}","latest"]""")).jsonPrimitive.content)
        assertEquals("a page can only read", AppException.UNSUPPORTED, refusal(page.ask("eth_sendRawTransaction", """["0x00"]""")))

        val hello = page.ask("personal_sign", """["0x48616c6f","${me.text}"]""")
        see(R.string.ask_message, "app" to "Aave")
        see(R.string.ask_browser, "host" to "app.aave.com")
        see("Halo")
        gates.answer = false
        approve(R.string.sign_now)
        assertFalse(hello in page.answers)
        gates.answer = true
        press(R.string.sign_now)
        assertEquals(Keys.signMessage(vault.phrase!!, 0, me, "Halo".encodeToByteArray()), result(hello).jsonPrimitive.content)
        assertEquals(say(R.string.prompt_sign, "app" to "Aave") to say(R.string.prompt_sign_sub, "account" to text(R.string.main_account)), gates.asked.last())
        see("app.aave.com") // whoever signed goes on with the page

        // The wallet, not the page, says what the settings know about it.
        pressIcon(R.string.browser_site)
        shot("Situs")
        press(R.string.disconnect_app, "app" to "Aave")
        until("the end") { page.events.last() == "accountsChanged" to JsonArray(emptyList()) }
        assertEquals(JsonArray(emptyList()), result(page.ask("eth_accounts")))
    }

    @Test fun showsWhatATransactionDoes() {
        val me = opened(::usual)
        val shop = Chains.placeContract("base", "shop")
        Chains.setToken("base", usdc.address, me, 842_500_000)
        visit("https://toko.example/")
        val asked = page.ask("eth_requestAccounts")
        see(R.string.visit_unlisted)
        approve(R.string.connect_go)
        result(asked)
        use("base", 8453)
        val token = base.tokens.first { it.symbol == "USDC" }
        val usdcAt = base.checkContract(token.address).orNull!!

        // The page asks for everything forever, and gets what the user has at most.
        val permission = transaction(usdcAt, Erc20.approve(shop, UNLIMITED).toString())
        see(R.string.ask_approve, "app" to "toko.example")
        see("842,5 USDC")
        see(R.string.limit_asked, "amount" to say(R.string.perm_unlimited, "symbol" to "USDC"))
        see(R.string.contract_new)
        pass(700)
        shot("IzinToken")
        press(R.string.limit_edit)
        type(R.string.limit_label, "30")
        shot("IzinBatas")
        press(R.string.limit_use)
        see("30 USDC")
        approve(R.string.approve_permit)
        result(permission)
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.firstOrNull()?.status == Status.SUCCESS }
        assertEquals(listOf(Act.APPROVE, shop.text, "30000000"), model.history.first().run { listOf(act, other, amount) })
        val allowance = call("allowance(address,address)", word(me), word(shop))
        assertEquals(BigInteger.valueOf(30_000_000), BigInteger(result(page.ask("eth_call", """[{"to":"$usdcAt","data":"$allowance"},"latest"]""")).jsonPrimitive.content.drop(2), 16))

        // A swap of 20 USDC for ether that is wrapped.
        val weth = Chains.placeContract("base", "weth9")
        Chains.placeToken("base", weth.text, "BIJI", "Biji Kopi", 18)
        Chains.ask("base", "anvil_setStorageAt", buildJsonArray { add(weth.text); add(keccak256(word(shop) + number(3)).toHex()); add(number(5_000_000_000_000_000_000).toHex()) })
        val swap = transaction(shop, call("swap(address,uint256,address,uint256)", word(usdcAt), number(20_000_000), word(weth), number(5_000_000_000_000_000_000)))
        see(R.string.ask_call, "app" to "toko.example")
        see("−20 USDC")
        see("+5 BIJI")
        see(R.string.contract_used)
        pass(700)
        shot("Transaksi")
        press(R.string.approve_call)
        result(swap)
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.firstOrNull()?.run { act == Act.CALL && status == Status.SUCCESS } == true }

        // Taking everything that somebody has allowed looks like what it is, and one that would fail is not sent.
        val fails = transaction(shop, call("fail()"))
        see(R.string.call_rejected)
        press(R.string.refuse)
        assertEquals(AppException.DECLINED, refusal(fails))
        val person = transaction(usdcAt, Erc20.approve(evmAddress(Phrase.create(12)), BigInteger.ONE).toString())
        see(R.string.call_stranger)
        press(R.string.refuse)
        assertEquals(AppException.DECLINED, refusal(person))
        // An action without any trace needs a second yes.
        val quiet = transaction(shop, call("hello()"))
        see(R.string.risk_nothing)
        pass(700)
        button(text(R.string.approve_call)).assertIsNotEnabled()
        compose.onAllNodes(isToggleable()).onFirst().performScrollTo().performClick()
        shot("TransaksiRisiko")
        press(R.string.approve_call)
        result(quiet)

        press(R.string.history)
        see(R.string.act_approve)
        until("the receipts") { wait(Duration.ofSeconds(4)); model.history.none { it.status == Status.PENDING } }
        see(R.string.act_call)
        shot("RiwayatDapp")
        press(R.string.act_approve)
        see(R.string.tx_approve, "symbol" to "USDC")
        shot("TransaksiIzin")
        press(R.string.to_wallet)

        // The permission can be taken back in the settings.
        press(R.string.settings)
        press(R.string.permissions)
        see("10 USDC")
        shot("IzinAktif")
        press(R.string.revoke_of, "symbol" to "USDC")
        see(R.string.ask_revoke)
        see(R.string.tx_spender)
        approve(R.string.ask_revoke)
        until("the receipt") { wait(Duration.ofSeconds(4)); model.history.firstOrNull()?.run { act == Act.REVOKE && status == Status.SUCCESS } == true }
        see(R.string.tx_revoke, "symbol" to "USDC")
        press(R.string.to_wallet)
        press(R.string.settings)
        press(R.string.permissions)
        see(R.string.permissions_none)
        back()
        press(R.string.apps)
        see(R.string.apps_browser, "host" to "toko.example")
        shot("AplikasiTerhubung")
    }

    @Test fun keepsImpostorsAndPesteringPagesOut() {
        val me = opened(::usual)
        visit("https://evil.example/")
        connect()
        // A login to another website is how accounts are stolen.
        val login = "app.aave.com wants you to sign in with your Ethereum account:\n${me.text}\n\nURI: https://app.aave.com\nVersion: 1\nChain ID: 1\nNonce: 12345678\nIssued At: 2026-12-26T00:00:00Z"
        val stolen = page.ask("personal_sign", buildJsonArray { add(login.encodeToByteArray().toHex()); add(me.text) }.toString())
        see(R.string.other_site, "host" to "evil.example", "login" to "app.aave.com")
        shot("MasukPalsu")
        assertFalse(shown(text(R.string.sign_now)))
        press(R.string.refuse)
        assertEquals(AppException.DECLINED, refusal(stolen))
        // One question at a time.
        val first = page.ask("personal_sign", """["Halo","${me.text}"]""")
        see("Halo")
        assertEquals(AppException.BUSY, refusal(page.ask("personal_sign", """["Halo lagi","${me.text}"]""")))
        press(R.string.refuse)
        refusal(first)
        val third = page.ask("personal_sign", """["Ayo","${me.text}"]""")
        see("Ayo")
        back() // is a no as well, and the page stays
        assertEquals(AppException.DECLINED, refusal(third))
        see("evil.example")
        // After three times no, nobody has to say it a fourth time.
        assertEquals(AppException.BUSY, refusal(page.ask("personal_sign", """["Ayolah","${me.text}"]""")))
        see(R.string.browser_muted)
        shot("BrowserDiabaikan")
        press(R.string.browser_reload)
        assertFalse(shown(text(R.string.browser_muted)))

        // Another website, or one that sits inside the page, is not heard in its name.
        val other = page.ask("eth_accounts", from = "https://app.aave.com")
        // What a page asked for ends with the page.
        val left = page.ask("personal_sign", """["Halo","${me.text}"]""")
        see("Halo")
        compose.runOnUiThread { page.arrive("https://evil.example/2") }
        assertEquals(AppException.DISCONNECTED, refusal(left))
        until("nothing on the screen") { model.apps.waiting.isEmpty() }
        assertFalse(other in page.answers)
        // A page that is not on the screen cannot ask.
        press(R.string.wallet)
        until("home") { !model.browser.front }
        assertEquals(AppException.BUSY, refusal(page.ask("personal_sign", """["Halo","${me.text}"]""")))
        assertTrue(model.apps.waiting.isEmpty())
        // A name that only ends like another has its own connection.
        press(R.string.browser)
        compose.runOnUiThread { page.arrive("https://sub.evil.example/") }
        assertEquals(JsonArray(emptyList()), result(page.ask("eth_accounts")))
        assertEquals("only what was signed on purpose opened the vault", 1, gates.asked.size)
    }

    @Test fun locksWithThePageAndComesBackToIt() {
        val me = opened(::usual)
        visit()
        connect()
        val open = page.ask("personal_sign", """["Halo","${me.text}"]""")
        see("Halo")
        gates.answer = false
        compose.runOnUiThread { model.lock() }
        assertEquals(AppException.DISCONNECTED, refusal(open))
        see(R.string.unlock_go)
        assertFalse(shown("Halo"))
        assertEquals("a locked wallet does not say that it forgot the page", AppException.DISCONNECTED, refusal(page.ask("eth_accounts")))
        val before = page
        gates.answer = true
        press(R.string.unlock_go)
        until("open again") { model.stage == Stage.OPEN && model.browser.front }
        see("app.aave.com")
        assertTrue("the page was only out of sight", before === page && !page.gone && page.shown)
        assertEquals(JsonArray(listOf(JsonPrimitive(me.text))), result(page.ask("eth_accounts")))
        // A connection ends after a week.
        late = 8 * 24 * 60 * 60_000L
        assertEquals(JsonArray(emptyList()), result(page.ask("eth_accounts")))
        late = 0

        press(R.string.settings)
        press(R.string.browsing)
        see(R.string.browsing_done)
        assertEquals(1, pages.cleared)
        until("no connection") { model.data.apps.isEmpty() }
        assertNull(model.browser.wanted)
        press(R.string.erase)
        eraseWallet()
        assertEquals(2, pages.cleared)
    }

    @Test fun saysWhenThePhoneIsTooOldOrThePageFails() {
        opened(::usual)
        visit()
        compose.runOnUiThread { model.browser.failed = true }
        see(R.string.browser_failed)
        press(R.string.retry)
        until("another try") { pages.loaded.size == 2 }
        compose.runOnUiThread { model.browser.blocked = true }
        see(R.string.browser_blocked)
        press(R.string.close)
        val old = page
        compose.runOnUiThread { model.browser.crashed() }
        see(R.string.browser_failed)
        assertEquals("nothing loads by itself", 2, pages.loaded.size)
        press(R.string.retry)
        until("a new page") { page !== old && pages.loaded.size == 3 }
        pages.able = false
        compose.runOnUiThread { model.browser.crashed() }
        see(R.string.browser_old)
    }

    @Test fun readsStructuredDataOfAPage() {
        val me = opened(::usual)
        val shop = Chains.placeContract("base", "shop")
        visit()
        connect()
        use("base", 8453)
        val permit = """{"types":{"EIP712Domain":[{"name":"name","type":"string"},{"name":"chainId","type":"uint256"},{"name":"verifyingContract","type":"address"}],"Permit":[{"name":"owner","type":"address"},{"name":"spender","type":"address"},{"name":"value","type":"uint256"},{"name":"nonce","type":"uint256"},{"name":"deadline","type":"uint256"}]},"primaryType":"Permit","domain":{"name":"USD Coin","chainId":8453,"verifyingContract":"${usdc.address}"},"message":{"owner":"${me.text}","spender":"${shop.text}","value":"5000000","nonce":"0","deadline":"4000000000"}}"""
        val asked = page.ask("eth_signTypedData_v4", buildJsonArray { add(me.text); add(permit) }.toString())
        see(R.string.ask_approve, "app" to "Aave")
        see("5 USDC")
        see(R.string.perm_free)
        pass(700)
        shot("IzinTandaTangan")
        press(R.string.approve_permit)
        assertEquals(Keys.signTypedData(vault.phrase!!, 0, me, TypedData.read(permit).text), result(asked).jsonPrimitive.content)
        assertEquals(shop.text, model.data.permissions.single().spender)
        assertEquals(JsonNull, result(page.ask("wallet_revokePermissions")))
    }
}

@Config(qualifiers = "en-w412dp-h892dp-night-xhdpi")
class BrowserNightTest : AppTest() {
    @Test fun looksRightInTheDark() {
        val me = opened(::usual)
        press(R.string.browser)
        shot("BrowserMalam")
        compose.onNodeWithText(say(R.string.browser_about, "date" to "26 Dec 2026")).performScrollTo()
        shot("BrowserBawahMalam")
        compose.runOnUiThread { model.browser.go("https://app.aave.com/") }
        until("the page") { model.browser.url != null && model.browser.front }
        shot("BrowserHalamanMalam")
        pages.page!!.ask("eth_requestAccounts")
        see(R.string.offer_title, "app" to "app.aave.com")
        pass(700)
        shot("SambungSitusMalam")
        press(R.string.connect_go)
        until("connected") { model.browser.site != null }
        pages.page!!.ask("personal_sign", """["Welcome to Aave","${me.text}"]""")
        see("Welcome to Aave")
        pass(700)
        shot("TandaTanganMalam")
    }
}
