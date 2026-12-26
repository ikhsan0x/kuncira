package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.ton.MAINNET
import org.kuncira.core.ton.Order
import org.kuncira.core.ton.Program
import org.kuncira.core.ton.account
import org.kuncira.core.ton.cell
import org.kuncira.core.ton.format
import org.kuncira.core.ton.readBag
import org.kuncira.core.ton.toBag

private val file = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/ton.json").readText()).jsonObject
private fun JsonObject.maybe(key: String) = getValue(key).jsonPrimitive.contentOrNull
private val ONE: BigInteger = BigInteger.TEN.pow(9)
private fun units(n: Long): BigInteger = BigInteger.valueOf(n)

/** The same cases as web/tests/ton.test.ts. Transfers run with the real contracts, in the test node of the web app. */
class TonTest {
    companion object {
        private var process: Process? = null
        private val port: Int? by lazy {
            val web = File(System.getProperty("kuncira.shared"), "../web")
            if (!File(web, "node_modules/@ton/sandbox").exists()) return@lazy null
            val started = ProcessBuilder("node", "e2e/ton-server.ts").directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().also { process = it }
            started.inputStream.bufferedReader().readLine()?.toInt()
        }
        @AfterClass @JvmStatic fun stop() { process?.destroy() }
    }

    private val network = Networks.byId("ton")!!
    private val usdt = network.tokens.first()
    private val kind = Family.TON.kind
    private val phrase = file.str("wallet").split(" ")
    private val me = Keys.addresses(phrase, 1).single().getValue(Family.TON)
    private fun ton(text: String) = network.check(text).orNull!!

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val family = if (v.str("family") == "ton") Family.TON else Family.TON_TESTNET
            val all = family.kind.addresses(MnemonicCode.toSeed(v.str("mnemonic"), ""), 10)
            for (a in v.list("accounts")) all[a.getValue("index").jsonPrimitive.int].let { assertEquals(a.str("address"), it.text); assertEquals(a.str("account"), it.account) }
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("address"), network.check(" ${v.str("input")}\n").orNull?.text)
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (network.check(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        val (uq, eq) = addresses.list("accept").map { ton(it.str("address")) }
        assertTrue(kind.same(uq, eq))
        assertFalse(kind.same(uq, me))
        assertEquals(AddressCheck.Valid(uq, "user 77"), network.scan("ton://transfer/${uq.text}?amount=1&text=user%2077"))
        assertEquals(AddressCheck.Valid(uq), network.scan(uq.text))
        assertEquals("TON Testnet", network.otherKind(Keys.addresses(phrase, 1).single().getValue(Family.TON_TESTNET).text)?.label)
        for (v in file.list("tokenAccounts")) assertEquals(v.str("account"), Program(v.str("program")).account(v.str("owner"), v.str("master")))
    }

    @Test fun transfers() {
        for (v in file.list("orders")) {
            val o = v.getValue("order").jsonObject
            val order = Order(Transfer(ton(o.str("to")), o.str("asset"), BigInteger(o.str("amount")), o.maybe("memo")), o.getValue("bounce").jsonPrimitive.boolean, o.getValue("seqno").jsonPrimitive.long, o.getValue("until").jsonPrimitive.long, o.maybe("program"))
            val unsigned = order.unsigned(MAINNET, me.account)
            assertEquals(v.str("name"), v.str("unsigned"), unsigned.decodeToString())
            assertEquals(v.str("name"), order, Order.parse(MAINNET, me.account, unsigned))
            val signed = Keys.sign(phrase, 0, me, unsigned)
            assertEquals(v.str("name"), v.str("signed"), signed.text)
            assertEquals(v.str("name"), v.str("hash"), signed.hash)
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, me, unsigned) }
            // The same order for the other network would be another message, so a transfer of test coins can never be repeated with real ones.
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 0, Keys.addresses(phrase, 1).single().getValue(Family.TON_TESTNET), unsigned) }
        }
    }

    @Test fun refusesAPlanThatHidesSomething() {
        fun plan(name: String) = file.list("orders").first { it.str("name") == name }.str("unsigned").let { Json.parseToJsonElement(it).jsonObject }
        fun read(plan: Map<String, kotlinx.serialization.json.JsonElement>) = runCatching { Order.parse(MAINNET, me.account, Json.encodeToString(JsonObject(plan)).encodeToByteArray()) }.exceptionOrNull()?.message
        val plain = plan("TON with a memo")
        val token = plan("USDT")
        val other = file.getValue("addresses").jsonObject.list("accept")[1].str("address")
        assertEquals(null, read(plain))
        assertEquals("Unsupported transaction", read(plain + ("to" to JsonPrimitive(me.text))))
        assertEquals("Unsupported transaction", read(plain + ("extra" to JsonPrimitive(1))))
        assertTrue(read(plain + ("token" to token.getValue("token"))) != null)
        // Another token than the one whose account gets the order. This is how a dishonest server could try to move USDT.
        assertEquals("Unsupported transaction", read(token + ("token" to JsonObject(token.getValue("token").jsonObject + ("address" to JsonPrimitive(other))))))
        assertTrue(read(token + ("token" to kotlinx.serialization.json.JsonNull)) != null)
        assertEquals("Another account", read(token + ("from" to JsonPrimitive(ton(other).account))))
    }

    @Test fun noticesEveryChangedBit() {
        val bag = Json.parseToJsonElement(file.list("orders").first { it.str("name") == "USDT with a memo" }.str("unsigned")).jsonObject.str("message").hexToBytes()
        assertArrayEquals(bag, readBag(bag).toBag())
        for (i in 0 until bag.size - 4) assertTrue("byte $i", runCatching { readBag(bag.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }) }.exceptionOrNull() is IllegalArgumentException)
        assertThrows(IllegalArgumentException::class.java) { readBag(bag.copyOf(bag.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) { readBag("b5ee9c72".hexToBytes()) }
    }

    @Test fun explainsThePhrasesOfOtherTonWallets() {
        for (p in file.getValue("foreign").jsonObject.getValue("accept").jsonArray) assertEquals(Phrase.Problem.TON, Phrase.check(p.jsonPrimitive.content).problem)
        for (p in file.getValue("foreign").jsonObject.getValue("reject").jsonArray) assertEquals(Phrase.Problem.PUBLIC, Phrase.check(p.jsonPrimitive.content).problem)
        assertEquals(Phrase.Problem.CHECKSUM, Phrase.check("zoo ".repeat(24)).problem)
    }

    // --- the real contracts, in TON's sandbox ---

    private fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$port/test/$action?" + p.joinToString("&") { "${it.first}=${java.net.URLEncoder.encode("${it.second}", "UTF-8")}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    /** A new wallet and both kinds of servers. [change] can replace any answer, to play a dishonest or broken server. */
    private inner class World(urls: List<String> = network.rpc, var change: (host: String, path: String, answer: String) -> Pair<Int, String>? = { _, _, _ -> null }) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        val asked = CopyOnWriteArrayList<String>()
        private val http = Http(OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val path = url.encodedPath.removePrefix("/api/v2")
            asked += url.host + path
            val answer = chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:$port/ton/${url.host}$path${url.encodedQuery?.let { "?$it" }.orEmpty()}").build())
            val text = answer.body.string()
            val (code, shown) = change(url.host, path, text) ?: (answer.code to text)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-").body(shown.toResponseBody()).build()
        }.build(), gap = 0)
        val chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", port != null)
            test("reset")
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(Family.TON) }
            mine = a; other = b
            chain = network.copy(rpc = urls).open(http = http)
        }
        fun fund(amount: BigInteger, memo: String = "") = test("fund", *listOfNotNull("owner" to mine.text, "amount" to amount, ("memo" to memo).takeIf { memo.isNotEmpty() }).toTypedArray())
        fun give(amount: Long, to: Address = mine) = test("tokens", "owner" to to.text, "amount" to amount)
        fun tokens(owner: Address) = test("tokens", "owner" to owner.text).toLong()
        fun balance(owner: Address) = BigInteger(test("balance", "owner" to owner.text))
        suspend fun prepare(amount: BigInteger? = ONE / BigInteger.TWO, to: Address = other, token: Boolean = false, options: SendOptions = SendOptions()): Prepared {
            val (native, coin) = chain.holdings(mine, emptyList())
            return chain.prepare(mine, to, if (token) coin else native, native, amount, options)
        }
        suspend fun send(prepared: Prepared): Pair<String, Outcome> = Keys.sign(phrase, 0, mine, prepared.unsigned).let { chain.broadcast(it); it.hash to chain.outcome(it.hash, expires = prepared.expires, owner = mine) }
        suspend fun rows(owner: Address = mine) = chain.history(owner, emptyList())!!.items
    }
    private val Outcome.fee get() = (this as Outcome.Done).fee

    @Test fun opensTheWalletWithItsFirstTransferAndThenSendsEverything() = runBlocking {
        World().run {
            assertEquals(listOf(BigInteger.ZERO, BigInteger.ZERO), chain.holdings(mine, emptyList()).map { it.balance })
            fund(ONE * BigInteger.TWO)
            val first = prepare(options = SendOptions(memo = "user-77"))
            assertEquals(Transfer(other, Holding.NATIVE, ONE / BigInteger.TWO, "user-77"), first.transfer)
            assertEquals(ONE / units(100), first.maxFee)
            val (hash, outcome) = send(first)
            assertTrue((outcome as Outcome.Done).success)
            assertEquals(ONE * BigInteger.TWO - ONE / BigInteger.TWO - outcome.fee, balance(mine))
            assertTrue(outcome.fee < ONE / units(100))
            val all = prepare(null)
            assertTrue((send(all).second as Outcome.Done).success)
            assertTrue(balance(mine) < ONE / units(100))
            val items = rows()
            assertEquals(listOf("OUT ${all.transfer.amount} SUCCESS", "OUT 500000000 SUCCESS", "IN 2000000000 SUCCESS"), items.map { "${it.direction} ${it.amount} ${it.status}" })
            assertEquals(listOf(hash, "${outcome.fee}", other.text), items[1].run { listOf(this.hash, fee, this.other) })
            assertEquals(listOf("IN ${all.transfer.amount} ${mine.text}", "IN 500000000 ${mine.text}"), rows(other).map { "${it.direction} ${it.amount} ${it.other}" })
        }
    }

    @Test fun sendsUsdtAndGetsTheRestOfTheTonBack() = runBlocking {
        World().run {
            fund(ONE); give(250_000_000)
            val first = prepare(units(100_000_000), token = true, options = SendOptions(memo = "user-77"))
            assertEquals(units(60_000_000) to listOf(Prepared.Note.REFUND), first.maxFee to first.notes)
            val (hash, outcome) = send(first)
            assertTrue((outcome as Outcome.Done).success)
            assertEquals(ONE - outcome.fee, balance(mine))
            assertTrue(outcome.fee < ONE / units(20))
            assertEquals(150_000_000L to 100_000_000L, tokens(mine) to tokens(other))
            assertTrue((send(prepare(null, token = true)).second as Outcome.Done).success)
            assertEquals(250_000_000L, tokens(other))
            val sent = rows()
            assertEquals(listOf("OUT USDT 150000000 SUCCESS", "OUT USDT 100000000 SUCCESS", "IN TON 1000000000 SUCCESS"), sent.map { "${it.direction} ${it.symbol} ${it.amount} ${it.status}" })
            assertEquals(hash, sent[1].hash)
            assertEquals(listOf("IN USDT 150000000 ${mine.text}", "IN USDT 100000000 ${mine.text}"), rows(other).map { "${it.direction} ${it.symbol} ${it.amount} ${it.other}" })
        }
    }

    @Test fun countsATokenTransferThatFailedOnTheWay() = runBlocking {
        World().run {
            fund(ONE); give(100)
            val prepared = prepare(units(100), token = true)
            give(99)
            val outcome = send(prepared).second as Outcome.Done
            assertFalse(outcome.success)
            assertEquals(ONE - outcome.fee, balance(mine))
            assertEquals("OUT 100 FAILED", rows().first().run { "$direction $amount $status" })
        }
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        World().run {
            suspend fun problem(block: suspend () -> Prepared) = try { block().notes.joinToString().ifEmpty { "none" } } catch (e: TransferException) { e.problem.name }
            val box = MAINNET.format(Program(usdt.program!!).account(mine.account, ton(usdt.address).account))
            give(5_000_000)
            assertEquals("GAS", problem { prepare(units(1), token = true) }) // no TON at all
            fund(ONE)
            assertEquals("GAS", problem { prepare(ONE) })
            assertEquals("BALANCE", problem { prepare(ONE + BigInteger.ONE) })
            assertEquals("AMOUNT", problem { prepare(BigInteger.ZERO) })
            assertEquals("BUSY", problem { prepare(options = SendOptions(pending = listOf("ab"))) })
            assertEquals("TOKEN_CONTRACT", problem { prepare(units(1), ton(usdt.address), true) })
            assertEquals("CONTRACT", problem { prepare(to = box) })
            assertEquals("CONTRACT", problem { prepare(units(1), box, true) })
            test("exchange", "account" to other.account)
            assertEquals("MEMO", problem { prepare() })
            assertEquals("none", problem { prepare(options = SendOptions(memo = "77")) })
            // Coins are asked back only from addresses that have a contract.
            val bouncing = ton(file.getValue("addresses").jsonObject.list("accept")[1].str("address"))
            assertFalse(Order.parse(MAINNET, mine.account, prepare(to = bouncing).unsigned).bounce)
            val back = prepare(to = ton(usdt.address))
            assertTrue(Order.parse(MAINNET, mine.account, back.unsigned).bounce)
            send(back) // Tether's contract does not take TON, so it comes back
            assertTrue(balance(mine) > ONE - ONE / units(100))
        }
    }

    @Test fun takesTheLowestNumberThatAnyServerNames() = runBlocking {
        World().run {
            fund(ONE)
            send(prepare(units(1)))
            // One server claims that nine more orders came before this one.
            change = { host, path, answer ->
                val data = Regex("\"data\":\"([^\"]+)\"").find(answer)?.groupValues?.get(1)
                if (host != "toncenter.com" || path != "/getAddressInformation" || data == null) null else {
                    val old = readBag(java.util.Base64.getDecoder().decode(data))
                    200 to answer.replace(data, java.util.Base64.getEncoder().encodeToString(cell { uint(10, 32).bits(old.bits.drop(32)) }.toBag()))
                }
            }
            assertEquals(1L, Order.parse(MAINNET, mine.account, prepare(units(2)).unsigned).seqno)
        }
    }

    @Test fun knowsARefusalFromALostConnection() = runBlocking {
        World().run {
            fund(ONE * BigInteger.TWO)
            val prepared = prepare()
            suspend fun send(rule: (String, String, String) -> Pair<Int, String>?) = try { change = rule; send(prepared); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" }
            val sending = { path: String -> path == "/sendBoc" || path == "/v2/blockchain/message" }
            test("loses", "on" to true)
            assertEquals("unsure", send { _, path, _ -> if (sending(path)) 503 to "" else null })
            test("loses", "on" to false)
            change = { _, _, _ -> null }
            val (hash, outcome) = send(prepare()) // the same number, so only one of the two can ever be carried out
            assertTrue((outcome as Outcome.Done).success)
            assertEquals("refused", send { _, _, _ -> null })
            assertEquals("unsure", send { host, path, _ -> if (host == "tonapi.io" && sending(path)) 503 to "" else null })
            change = { _, _, _ -> null }
            assertTrue((chain.outcome(hash, owner = mine) as Outcome.Done).success)
            val details = chain.details(hash, System.currentTimeMillis(), mine)!!
            assertEquals(listOf(true, 0L), listOf(details.final, details[Detail.Name.SEQUENCE]!!.toLong()))
            assertNull(chain.details("ab".repeat(32), System.currentTimeMillis(), mine))
        }
    }

    @Test fun givesUpOnALostTransferOnlyWhenTheNetworkWouldRefuseIt() = runBlocking {
        World().run {
            fund(ONE)
            test("loses", "on" to true)
            val prepared = prepare()
            val (hash, outcome) = send(prepared)
            assertEquals(Outcome.Pending, outcome)
            // As if this device looked again long after the end that is written in the transfer.
            val ended = System.currentTimeMillis() - 5 * 60_000
            test("ahead", "seconds" to -600)
            assertEquals(Outcome.Pending, chain.outcome(hash, ended, ended, mine)) // the network's clock is not there yet
            test("ahead", "seconds" to 0)
            assertEquals(Outcome.Done(false, BigInteger.ZERO), chain.outcome(hash, ended, ended, mine))
        }
    }

    @Test fun hidesAdvertisingThatComesWithTinyAmounts() = runBlocking {
        World().run {
            fund(units(10_000), "Win a prize at example.org")
            fund(ONE)
            val page = chain.history(mine, emptyList())!!
            assertEquals(1 to 1, page.items.size to page.hidden)
            assertFalse("prize" in page.toString())
        }
    }

    @Test fun sharesTheWorkAndDoesNotTrustServers() = runBlocking {
        World().run {
            fund(ONE)
            suspend fun balance() = chain.holdings(mine, emptyList()).first().balance
            change = { host, _, _ -> if (host == "toncenter.com") 429 to """{"ok":false}""" else null }
            assertEquals(ONE, balance())
            change = { host, _, _ -> if (host == "tonapi.io") 503 to "" else null }
            assertEquals(ONE, balance())
            change = { _, _, _ -> 429 to "{}" }
            assertEquals("HTTP 429", runCatching { balance() }.exceptionOrNull()?.message)
            // The data of somebody else's token account is no balance.
            give(77, other)
            val theirs = Program(usdt.program!!).account(other.account, ton(usdt.address).account)
            val stolen = URI("http://127.0.0.1:$port/ton/toncenter.com/getAddressInformation?address=$theirs").toURL().readText()
            change = { host, path, _ -> if (host == "tonapi.io") 503 to "" else if (path == "/getAddressInformation") 200 to stolen else null }
            assertEquals("USDT could not be read", runCatching { balance() }.exceptionOrNull()?.message)
            change = { _, _, answer -> 200 to answer.replace(Regex("\"(sync_utime|gen_utime)\":\\d+"), "\"$1\":9999999999") }
            assertEquals("The time makes no sense", runCatching { prepare() }.exceptionOrNull()?.message)
        }
        World(network.rpc.take(1)) { _, path, _ -> if (path == "/getMasterchainInfo") 200 to """{"ok":true,"result":{"init":{"root_hash":"x"}}}""" else null }.run { assertTrue(runCatching { chain.check() }.exceptionOrNull() is WrongNetworkException) }
    }
}
