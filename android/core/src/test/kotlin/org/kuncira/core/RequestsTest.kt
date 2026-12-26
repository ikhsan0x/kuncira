package org.kuncira.core

import java.io.File
import java.math.BigInteger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.dapp.AppException
import org.kuncira.core.dapp.Ask
import org.kuncira.core.dapp.Dapps
import org.kuncira.core.dapp.Permit
import org.kuncira.core.dapp.Risk
import org.kuncira.core.dapp.hostOf
import org.kuncira.core.dapp.isUnlimited
import org.kuncira.core.dapp.loginOf
import org.kuncira.core.dapp.nameOf
import org.kuncira.core.dapp.networkOf
import org.kuncira.core.dapp.originOf
import org.kuncira.core.dapp.readAddress
import org.kuncira.core.dapp.readPermits
import org.kuncira.core.dapp.readRequest
import org.kuncira.core.dapp.risksOf
import org.kuncira.core.dapp.showHidden
import org.kuncira.core.evm.Abi
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.Erc20
import org.kuncira.core.evm.PERMIT2
import org.kuncira.core.evm.TypedData
import org.kuncira.core.evm.UNLIMITED
import org.kuncira.core.evm.evmAddress

/** What apps ask for, and what of it is refused. The web app has the same tests. */
class RequestsTest {
    private val base = Networks.byId("base")!!
    private val me = evmAddress("0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266")
    private val other = evmAddress("0x70997970c51812dc3a010c7d01b50e0d17dc79c8")
    private val usdc = evmAddress(base.tokens.first { it.symbol == "USDC" }.address)
    private val n = { value: Long -> BigInteger.valueOf(value) }
    private fun load(name: String) = parseForeign(File(System.getProperty("kuncira.shared"), "test-vectors/$name.json").readText()).jsonObject.getValue("vectors").jsonArray.map { it.jsonObject }
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private val typed = load("typed-data").map { it.text("text") }

    private fun ask(method: String, vararg params: JsonElement) = readRequest(base, method, JsonArray(params.toList()), me)
    private fun sign(vararg params: String) = ask("personal_sign", *params.map(::JsonPrimitive).toTypedArray())
    private fun send(from: Address = me, fields: JsonObjectBuilder.() -> Unit) = ask("eth_sendTransaction", buildJsonObject { put("from", from.text); fields() })
    private fun code(run: () -> Any?): Int? = try { val given = run(); if (given is Int) given else null } catch (e: AppException) { e.code }

    @Test fun readsMessages() {
        val halo = Ask.Message(Bytes("Halo".encodeToByteArray()), "Halo", null)
        for (params in listOf(listOf("0x48616c6f", me.text), listOf("0x48616C6F", me.text.lowercase()), listOf("Halo", me.text), listOf(me.text, "0x48616c6f"))) assertEquals(halo, sign(*params.toTypedArray()))
        // An address is a text as well.
        assertNull((sign(me.text, me.text) as Ask.Message).text)
        for (v in load("messages")) assertEquals(v.text("name"), v.text("message"), (sign(v.text("message"), me.text) as Ask.Message).message.toString())
        assertNull((sign("0x00ff80fe", me.text) as Ask.Message).text)
        assertEquals(AppException.UNAUTHORIZED, code { sign("Halo", other.text) })
        assertEquals(AppException.INVALID, code { ask("personal_sign") })
    }
    @Test fun noticesWhichWebsiteAMessageLogsInTo() {
        assertEquals("app.example.com", (sign(load("messages").first { it.text("name") == "a login" }.text("message"), me.text) as Ask.Message).login)
        assertEquals("bank.example", loginOf("https://Bank.example wants you to sign in with your Ethereum account:\nnonsense"))
        assertEquals("bank.example", loginOf("good.example@bank.example wants you to sign in with your Ethereum account:"))
        assertNull(loginOf("Halo"))
        assertEquals(listOf("app.example.com", "a.example:8443", "xn--bcher-kva.example", null, null), listOf("https://app.example.com/a?b", "https://A.example:8443", "https://bücher.example", "nonsense", "javascript:alert(1)").map(::hostOf))
    }
    @Test fun readsPlainTransfers() {
        assertEquals(Ask.Transfer(base, other, Holding.NATIVE, BigInteger.TEN.pow(16)), send { put("to", other.text); put("value", "0x2386f26fc10000") })
        // What an app says about fees and counters is left out.
        assertEquals(Ask.Transfer(base, other, Holding.NATIVE, n(1)), send { put("to", other.text.lowercase()); put("value", "0x1"); put("data", "0x"); put("gas", "0xffffff"); put("nonce", "0x9"); put("maxFeePerGas", "0xffffffffff"); put("chainId", "0x2105") })
        for (field in listOf("data", "input")) assertEquals(Ask.Transfer(base, other, usdc.text, n(5_000_000)), send { put("to", usdc.text); put(field, Erc20.transfer(other, n(5_000_000)).toString()) })
    }
    @Test fun readsPermissionsAndOtherCalls() {
        assertEquals(Ask.Approve(base, usdc, other, n(5)), send { put("to", usdc.text); put("data", Erc20.approve(other, n(5)).toString()) })
        assertEquals(Ask.Contract(base, Call(usdc, n(5), Bytes("deadbeef".hexToBytes()))), send { put("to", usdc.text.lowercase()); put("value", "0x5"); put("input", "0xDEADBEEF") })
    }
    @Test fun readsStructuredData() {
        fun data(given: JsonElement, account: Address = me) = ask("eth_signTypedData_v4", JsonPrimitive(account.text), given)
        val permit = data(JsonPrimitive(typed[1])) as Ask.Data
        assertEquals(listOf(Permit(PermitKind.TOKEN, usdc, other, n(50_000_000), null, 1893456000)) to false, permit.permits to permit.more)
        // Some apps give an object instead of a text.
        assertEquals(typed[1], (data(parseForeign(typed[1])) as Ask.Data).data.text)
        assertEquals(emptyList<Permit>() to true, (data(JsonPrimitive(typed[3])) as Ask.Data).run { permits to more })
        assertEquals(AppException.INVALID, code { data(JsonPrimitive(typed[0])) }) // for another network
        assertEquals(AppException.UNAUTHORIZED, code { data(JsonPrimitive(typed[1].replace("\"owner\":\"$me\"", "\"owner\":\"$other\""))) })
        assertEquals(AppException.UNAUTHORIZED, code { data(JsonPrimitive(typed[1]), other) })
        for (bad in listOf(JsonPrimitive(5), JsonPrimitive(""), JsonPrimitive("{}"), JsonPrimitive("text"))) assertEquals(AppException.INVALID, code { data(bad) })
    }
    @Test fun doesNotApproveAnythingElse() {
        val plain = Erc20.transfer(other, n(1))
        val refused = mapOf<String, JsonObjectBuilder.() -> Unit>(
            "a permission with more behind it" to { put("to", usdc.text); put("data", "${Erc20.approve(other, n(1))}00") },
            "a permission that pays" to { put("to", usdc.text); put("data", Erc20.approve(other, n(1)).toString()); put("value", "0x1") },
            "too little data" to { put("to", usdc.text); put("data", "0xdead") },
            "the own account" to { put("to", me.text); put("data", "0xdeadbeef") },
            "more behind it" to { put("to", usdc.text); put("data", "${plain}00") },
            "a token and ether" to { put("to", usdc.text); put("data", plain.toString()); put("value", "0x1") },
            "a new contract" to { put("data", "0x6000") },
            "the whole account" to { put("to", me.text); put("value", "0x1"); put("authorizationList", buildJsonArray { add(buildJsonObject { }) }) },
            "nobody gets it" to { put("to", usdc.text); put("data", Bytes(plain.array.copyOf(4) + ByteArray(32) + Abi.word(other)).toString()) },
        )
        for ((name, fields) in refused) assertEquals(name, Ask.Unsupported("eth_sendTransaction"), send(fields = fields))
        assertEquals(Ask.Unsupported("wallet_sendCalls"), ask("wallet_sendCalls", buildJsonObject { }))
        for (method in listOf("eth_sign", "eth_signTransaction", "eth_signTypedData", "wallet_addEthereumChain", "toString", "")) assertEquals(method, AppException.UNSUPPORTED, code { ask(method, JsonPrimitive(me.text), JsonPrimitive("0x00")) })
    }
    @Test fun refusesOtherAccountsNetworksAndBrokenRequests() {
        assertEquals(AppException.UNAUTHORIZED, code { send(from = other) { put("to", other.text) } })
        val broken = listOf<JsonObjectBuilder.() -> Unit>(
            { put("to", "0x12") }, { put("to", other.text); put("value", "5") }, { put("to", other.text); put("value", "0xzz") }, { put("to", other.text); put("data", "0x1") }, { put("to", other.text); put("data", "0x12345678"); put("input", "0x87654321") }, { put("to", other.text); put("chainId", "0x1") },
        )
        for ((i, fields) in broken.withIndex()) assertEquals("$i", AppException.INVALID, code { send(fields = fields) })
        assertEquals(AppException.INVALID, code { ask("eth_sendTransaction") })
        assertEquals(listOf("base", null, null, null, null), listOf("eip155:8453", "eip155:1234567", "eip155:01", "solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp", "eip155:99999999999999999999").map { networkOf(it)?.id })
    }
    @Test fun showsCharactersThatHide() {
        assertEquals("a⟨U+202E⟩b⟨U+200B⟩⟨U+0000⟩", showHidden("a\u202Eb\u200B\u0000"))
        val family = "\uD83D\uDC69\u200D\uD83D\uDC69\u200D\u2764\uFE0F\u200D\uD83D\uDD25"
        assertEquals("$family\n\tok", showHidden("$family\n\tok"))
        assertEquals("a⟨U+200D⟩b", showHidden("a\u200Db"))
        assertEquals("Toko Kopi", nameOf("  Toko\n Kopi "))
        assertEquals(60, nameOf("x".repeat(500)).length)
    }

    // --- permissions in structured data ---

    private fun fields(text: String) = "[" + text.split(", ").joinToString(",") { f -> f.split(" ").let { (type, name) -> """{"name":"$name","type":"$type"}""" } } + "]"
    private fun permits(types: Map<String, String>, type: String, message: String, contract: Address = PERMIT2, chain: String = "\"chainId\":\"1\",") =
        readPermits(TypedData.read("""{"types":{${types.entries.joinToString(",") { (k, v) -> "\"$k\":${fields(v)}" }}},"primaryType":"$type","domain":{"name":"x",$chain"verifyingContract":"$contract"},"message":$message}"""))
    @Test fun recognisesPermissionsByTheirExactDefinition() {
        val single = TypedData.read(typed[2])
        assertEquals(Permit(PermitKind.PERMIT2, usdc, other, BigInteger.TWO.pow(160) - BigInteger.ONE, 1893456000, 1893456000), readPermits(single)!!.permits.single())
        // Another contract may use the same words for something else.
        assertNull(readPermits(TypedData.read(typed[2].replace(PERMIT2.text, other.text))))
        val erc = "address owner, address spender, uint256 value, uint256 nonce, uint256 deadline"
        val body = """"owner":"$me","spender":"$other","value":"5","nonce":"0","deadline":"99""""
        assertEquals(99L to me, permits(mapOf("Permit" to erc), "Permit", "{$body}", usdc)!!.run { this.permits.single().usable to owner })
        assertNull(permits(mapOf("Permit" to "$erc, bool more"), "Permit", "{$body,\"more\":true}", usdc))
        assertNull(permits(mapOf("Permit" to erc), "Permit", "{$body}", usdc, chain = ""))
        val dai = "address holder, address spender, uint256 nonce, uint256 expiry, bool allowed"
        fun dai(allowed: Boolean, expiry: Int) = permits(mapOf("Permit" to dai), "Permit", """{"holder":"$me","spender":"$other","nonce":"0","expiry":"$expiry","allowed":$allowed}""", usdc)!!.permits.single()
        assertEquals(UNLIMITED to 8_640_000_000_000, dai(true, 0).run { amount to usable })
        assertEquals(BigInteger.ZERO to 99L, dai(false, 99).run { amount to usable })
    }
    @Test fun knowsTheFormsThatAreUsedOnce() {
        val token = "TokenPermissions" to "address token, uint256 amount"
        val (one, rest) = """{"token":"$usdc","amount":"5"}""" to """"spender":"$other","nonce":"0","deadline":"99""""
        val tail = "address spender, uint256 nonce, uint256 deadline"
        val permit = Permit(PermitKind.ONCE, usdc, other, n(5), null, 99)
        assertEquals(listOf(permit) to false, permits(mapOf("PermitTransferFrom" to "TokenPermissions permitted, $tail", token), "PermitTransferFrom", "{\"permitted\":$one,$rest}")!!.run { permits to more })
        assertEquals(listOf(permit, permit) to false, permits(mapOf("PermitBatchTransferFrom" to "TokenPermissions[] permitted, $tail", token), "PermitBatchTransferFrom", "{\"permitted\":[$one,$one],$rest}")!!.run { permits to more })
        assertEquals(listOf(permit) to true, permits(mapOf("PermitWitnessTransferFrom" to "TokenPermissions permitted, $tail, Order witness", token, "Order" to "uint256 back"), "PermitWitnessTransferFrom", "{\"permitted\":$one,$rest,\"witness\":{\"back\":\"0\"}}")!!.run { permits to more })
    }
    @Test fun asksForASecondYesWherePermissionsCostMoreThanTheySeem() {
        fun given(kind: PermitKind, amount: BigInteger, balance: Long = 5) = Given(Permission(kind, usdc, other, amount), AssetInfo("USDC", "USD Coin", 6, AssetInfo.Problem.KNOWN), n(balance))
        assertEquals(emptyList<Risk>(), risksOf(listOf(given(PermitKind.TOKEN, n(5)), given(PermitKind.NFT, n(1), 0))))
        assertEquals(listOf(Risk.OVER), risksOf(listOf(given(PermitKind.TOKEN, n(6)))))
        for (amount in listOf(UNLIMITED, BigInteger.TWO.pow(160) - BigInteger.ONE, BigInteger.TWO.pow(96) - BigInteger.ONE)) { assertTrue(isUnlimited(amount)); assertEquals(listOf(Risk.UNLIMITED), risksOf(listOf(given(PermitKind.PERMIT2, amount)))) }
        assertEquals(listOf(Risk.ALL), risksOf(listOf(given(PermitKind.ALL, n(1), 0))))
        val fake = AssetInfo("USDC", "USD Coin", 6, AssetInfo.Problem.IMPOSTOR)
        assertEquals(listOf(Risk.FAKE), risksOf(emptyList(), listOf(Change(usdc.text, n(1), fake))))
        assertEquals(listOf(Risk.NOTHING), risksOf(emptyList(), listOf(Change(usdc.text, n(-1), fake)), quiet = true))
    }
    @Test fun readsAddressesOfWebsites() {
        for ((text, url) in mapOf("aave.com" to "https://aave.com/", " https://App.Aave.com/markets?x=1#y " to "https://app.aave.com/markets?x=1#y", "http://curve.finance" to "https://curve.finance/", "bücher.example" to "https://xn--bcher-kva.example/", "a.example:8443/b" to "https://a.example:8443/b")) assertEquals(url, readAddress(text))
        for (text in listOf("", "uniswap", "two words.com", "file:///etc/hosts", "javascript:alert(1)", "javascript://a.example/%0aalert(1)", "content://a.b/c", "https://app.uniswap.org@evil.example", "app.uniswap.org:pass@evil.example", "localhost", "127.0.0.1:8545", "[::1]", "192.168.1.1", "a..b", "intent://a.example#Intent;end")) assertNull(text, readAddress(text))
        assertEquals(listOf("https://a.example", "https://a.example:8443", null, null, null), listOf("https://A.example/b", "https://a.example:8443/", "http://a.example", "about:blank", "data:text/html,a").map(::originOf))
    }
    @Test fun listsAppsWithoutMistakes() {
        assertTrue(Dapps.all.size > 20)
        assertEquals(Dapps.all.size, Dapps.all.map { it.host }.toSet().size)
        for (app in Dapps.all) { assertEquals(app.url, readAddress(app.url)); assertEquals(app, Dapps.at(app.host)); assertNull(Dapps.at("x.${app.host}")) }
        assertNull(Dapps.at(null))
    }
    @Test fun survivesJsonThatOnlyWantsToBreakIt() {
        for (bad in listOf("[".repeat(100_000), "{\"a\":".repeat(5_000), "[\"]\",".repeat(5_000), "")) assertThrows(IllegalArgumentException::class.java) { parseForeign(bad) }
        assertEquals("]]]", parseForeign("[\"]]]\"]").jsonArray.single().jsonPrimitive.content)
    }
}
