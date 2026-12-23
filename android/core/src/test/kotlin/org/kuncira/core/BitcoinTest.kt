package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.bitcoin.Account
import org.kuncira.core.bitcoin.BITCOIN
import org.kuncira.core.bitcoin.Plan
import org.kuncira.core.bitcoin.Selection
import org.kuncira.core.bitcoin.Spot
import org.kuncira.core.bitcoin.TESTNET
import org.kuncira.core.bitcoin.parseTransaction

private val file = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/bitcoin.json").readText()).jsonObject
private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.num(key: String) = getValue(key).jsonPrimitive.long
private fun JsonObject.list(key: String) = getValue(key).jsonArray.map { it.jsonObject }.also { check(it.isNotEmpty()) }
private fun sat(n: Long): BigInteger = BigInteger.valueOf(n)

/** The same cases as web/tests/bitcoin.test.ts, with the same test node. Set KUNCIRA_BITCOIN_CORE to let Bitcoin Core check every transfer too. */
class BitcoinTest {
    companion object {
        private var process: Process? = null
        private val nodePort: Int? by lazy {
            val web = File(System.getProperty("kuncira.shared"), "../web")
            if (!File(web, "node_modules/bitcoinjs-lib").exists()) return@lazy null
            val started = ProcessBuilder("node", "e2e/bitcoin-server.ts").directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().also { process = it }
            started.inputStream.bufferedReader().readLine()?.toInt()
        }
        @AfterClass @JvmStatic fun stop() { process?.run { outputStream.close(); waitFor() } }
    }

    private val network = Networks.byId("bitcoin")!!
    private val kind = Family.BITCOIN.kind
    private val phrase = file.str("wallet").split(" ")
    private val owner = Keys.addresses(phrase, 1).single().getValue(Family.BITCOIN)

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val (family, coin) = if (v.str("family") == "bitcoin") Family.BITCOIN to BITCOIN else Family.BITCOIN_TESTNET to TESTNET
            // The examples of BIP-84 use a phrase that the wallet itself refuses, so this goes around the check.
            val owners = family.kind.addresses(MnemonicCode.toSeed(v.str("mnemonic"), ""), 10)
            for (a in v.list("accounts")) {
                val account = owners[a.getValue("index").jsonPrimitive.int]
                assertEquals(a.str("publicKey"), account.text)
                for (r in a.list("receive")) {
                    assertEquals(r.str("address"), family.kind.receive(account, r.num("index").toInt()).text)
                    assertEquals(r.str("address"), family.kind.check(r.str("address")).orNull?.text)
                }
                for (c in a.list("change")) assertEquals(c.str("address"), Account.of(coin, account).address(Spot(1, c.num("index").toInt())))
                assertTrue(family.kind.owns(account, Address(family, a.list("change")[1].str("address")), 2))
                val far = Address(family, a.list("receive")[3].str("address"))
                assertFalse(family.kind.owns(account, far, 25))
                assertTrue(family.kind.owns(account, far, 26))
                assertFalse(family.kind.owns(account, far, 25))
            }
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("address"), network.check(" ${v.str("input")}\n").orNull?.text)
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (network.check(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        val address = addresses.list("accept")[0].str("address")
        assertEquals(address, network.scan("bitcoin:$address?amount=0.1&label=x").orNull?.text)
        assertEquals(address, network.scan("BITCOIN:${address.uppercase()}?AMOUNT=0.1").orNull?.text)
        assertEquals("Bitcoin Testnet", network.otherKind("mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn")?.label)
        assertEquals("TRON", network.otherKind("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t")?.label)
        assertEquals("Bitcoin", Networks.byId("tron")!!.otherKind("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2")?.label)
    }

    @Test fun coinSelection() {
        for (v in file.list("selections")) {
            val made = Selection.choose(v.getValue("values").jsonArray.map { it.jsonPrimitive.long }, { it }, v.str("target").toLongOrNull(), v.num("script").toInt(), v.num("rate"))
            val want = v.getValue("result").let { if (it is JsonNull) null else it.jsonObject }
            assertEquals(v.str("name"), want?.let { w -> listOf(w.getValue("inputs").jsonArray.map { it.jsonPrimitive.long }, w.num("amount"), w.num("fee"), w.num("change")) }, made?.let { listOf(it.inputs, it.amount, it.fee, it.change) })
        }
    }

    @Test fun transactions() {
        for (v in file.list("plans")) {
            val unsigned = v.str("unsigned").encodeToByteArray()
            val outputs = parseTransaction(Json.parseToJsonElement(v.str("unsigned")).jsonObject.str("tx")).txOut.map { Plan.Output(it.publicKeyScript.toByteArray(), it.amount.sat) }
            val coins = v.list("inputs").map { i -> Plan.Coin(i.str("txid"), i.num("vout").toInt(), i.getValue("path").jsonArray.map { it.jsonPrimitive.int }.let { (a, b) -> Spot(a, b) }, i.str("from")) }
            val change = v.getValue("change").let { c -> if (c is JsonNull) null else c.jsonArray.map { it.jsonPrimitive.int } }
            assertEquals(v.str("name"), v.str("unsigned"), Plan.write(coins, outputs, change).decodeToString())
            val read = Plan.read(BITCOIN, owner, unsigned)
            assertEquals(listOf(v.str("to"), v.str("amount"), v.str("fee")), listOf(read.to.text, "${read.amount}", "${read.fee}"))
            val signed = Keys.sign(phrase, 0, owner, unsigned)
            assertEquals(v.str("name"), v.str("signed"), signed.text)
            assertEquals(v.str("name"), v.str("hash"), signed.hash)
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, owner, unsigned) }
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, Keys.addresses(phrase, 2)[1].getValue(Family.BITCOIN), unsigned) }
        }
    }

    @Test fun refusesAPlanThatHidesSomething() {
        val (v, first) = file.list("plans").map { it.str("unsigned") }
        val from = Json.parseToJsonElement(v).jsonObject.list("inputs")[0].str("from")
        fun read(text: String) = runCatching { Plan.read(BITCOIN, owner, text.encodeToByteArray()) }.exceptionOrNull()?.message.orEmpty()
        assertEquals("", read(v))
        // The amount of the coin is raised, which would hide a high fee.
        assertTrue("a086010000000000" in from)
        assertTrue("does not match" in read(v.replace(from, from.replace("a086010000000000", "b086010000000000"))))
        assertTrue("does not match" in read(v.replace(from, Json.parseToJsonElement(first).jsonObject.list("inputs")[0].str("from"))))
        assertTrue("Another account" in read(v.replace("\"path\":[0,0]", "\"path\":[0,1]")))
        assertTrue("another account" in read(v.replace("\"change\":[1,0]", "\"change\":[0,0]")))
        assertTrue("another account" in read(v.replace("\"change\":[1,0]", "\"change\":[1,1]")))
        assertTrue("Unsupported" in read(v.replace("\"change\":[1,0]", "\"change\":null")))
        assertTrue("Unsupported" in read(v.replace(Regex("\"inputs\":\\[.*],\"change"), "\"inputs\":[],\"change")))
        // A lock time would let a server keep the transaction and pass it on much later.
        assertTrue("Unsupported" in read(v.replace("00000000\",\"inputs\"", "40420f00\",\"inputs\"")))
        assertTrue("Unsupported" in read(v.replace("\"change\"", "\"extra\":1,\"change\"")))
        assertTrue("Unsupported" in read(" $v"))
        assertTrue("Not a transaction" in read(v.replace("\",\"inputs\"", "00\",\"inputs\"")))
    }

    // --- a node that checks every transaction ---

    private fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$nodePort/test/$action?" + p.joinToString("&") { "${it.first}=${it.second}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    private val servers = mutableListOf<MockWebServer>()
    @After fun close() { servers.forEach { it.close() }; forgetAccounts() }

    /** A new wallet, an empty node and two servers in front of it. [change] can replace any answer of the server with that number, to play a dishonest or broken one. */
    private inner class World(var change: (Int, String, String) -> Pair<Int, String>? = { _, _, _ -> null }) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        private val http = Http()
        private val urls: List<String>
        var chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", nodePort != null)
            test("reset")
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(Family.BITCOIN) }
            mine = a; other = b
            urls = List(2) { n -> MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val (target, body) = request.target to request.body?.utf8()?.takeIf { request.method == "POST" }
                        val (code, text) = try { 200 to runBlocking { http.run { if (body == null) get("http://127.0.0.1:$nodePort$target", emptyMap(), true) else send("http://127.0.0.1:$nodePort$target", body) } } } catch (e: HttpException) { e.code to e.body }
                        val (shown, answer) = change(n, target.substringBefore('?'), text) ?: (code to text)
                        return MockResponse(code = shown, body = answer)
                    }
                }
                start()
                servers += this
            }.url("/").toString() }
            chain = network.copy(rpc = urls).open()
        }
        /** Forgets what was read, as after opening the wallet again. */
        fun again() { chain = network.copy(rpc = urls).open() }
        fun at(index: Int, who: Address = mine) = kind.receive(who, index)
        fun fund(index: Int, amount: Long, confirmed: Boolean = true) = test("fund", "address" to at(index).text, "amount" to amount, "confirmed" to confirmed)
        fun held(address: Address) = test("balance", "address" to address.text).toLong()
        suspend fun balance() = chain.holdings(mine, emptyList()).single().balance.toLong()
        suspend fun prepare(amount: Long? = 50_000, to: Address = at(0, other), options: SendOptions = SendOptions()): Prepared = chain.holdings(mine, emptyList()).single().let { chain.prepare(mine, to, it, it, amount?.let(::sat), options) }
        suspend fun send(prepared: Prepared): String = Keys.sign(phrase, 0, mine, prepared.unsigned).also { chain.broadcast(it) }.hash
    }

    @Test fun collectsCoinsFromManyAddresses() = runBlocking {
        World().run {
            assertNull(chain.next(mine))
            assertEquals(0L to 0, balance() to chain.next(mine))
            fund(0, 100_000)
            fund(19, 20_000) // the last one that a new wallet looks at
            fund(39, 3000) // found only because address 19 was used
            fund(60, 1_000_000) // too far away
            again()
            assertEquals(123_000L to 40, balance() to chain.next(mine))
            fund(59, 7000)
            kotlinx.coroutines.delay(1100) // the account is read again
            assertEquals(1_130_000L to 61, balance() to chain.next(mine))
        }
    }

    @Test fun readsTheSameOneAddressAtATimeAndPageByPage() = runBlocking {
        World().run {
            test("page", "size" to 3)
            repeat(32) { fund(if (it < 28) 0 else it - 27, 1000L + it) }
            val sum = (0 until 32).sumOf { 1000L + it }
            assertEquals(sum, balance())
            again()
            // The first server knows no lists, and then breaks. The second knows no lists either.
            change = { n, path, _ -> if (path == "/addresses/txs") 404 to "" else if (n == 0 && path.startsWith("/address/")) 503 to "" else null }
            assertEquals(sum, balance())
            fund(1, 5000)
            kotlinx.coroutines.delay(1100)
            assertEquals(sum + 5000, balance())
        }
    }

    @Test fun neverShowsABalanceThatWasNotRead() = runBlocking {
        for (part in listOf("/addresses/txs", "/block-height/0")) assertTrue(World { _, path, _ -> if (path == part) 429 to "[]" else null }.runCatching { balance() }.exceptionOrNull() is IOException)
        assertTrue(World { _, path, _ -> if (path == "/block-height/0") 200 to "f".repeat(64) else null }.runCatching { balance() }.exceptionOrNull() is WrongNetworkException)
        val endless = """[{"txid":"${"ab".repeat(32)}","vin":[],"vout":[],"fee":0,"status":{"confirmed":true}}]"""
        assertTrue("repeats" in World { _, path, _ -> if (path == "/addresses/txs") 200 to endless else null }.runCatching { balance() }.exceptionOrNull()!!.message.orEmpty())
    }

    @Test fun spendsCoinsOfSeveralAddressesAndKeepsTheChange() = runBlocking {
        World().run {
            fund(0, 30_000); fund(1, 40_000)
            val first = prepare(60_000)
            assertEquals(Transfer(at(0, other), Holding.NATIVE, sat(60_000)), first.transfer)
            // Two inputs and two outputs have a weight of 834, and four units cost 4.018 satoshi for the next six blocks.
            assertEquals(sat(838), first.maxFee)
            val hash = send(first)
            assertEquals(Outcome.Pending, chain.outcome(hash))
            again()
            // The own change counts at once, and can be spent before a block has it.
            assertEquals(70_000L - 60_000 - 838, balance())
            val second = prepare(null, options = SendOptions(Speed.SLOW))
            assertEquals(sat(9162), second.transfer.amount + second.maxFee)
            send(second)
            test("mine")
            assertEquals(Outcome.Done(true, sat(838)), chain.outcome(hash))
            again()
            assertEquals(0L, balance())
            assertEquals(
                listOf("OUT ${second.transfer.amount} SUCCESS ${second.maxFee}", "OUT 60000 SUCCESS 838", "IN 40000 SUCCESS null", "IN 30000 SUCCESS null"),
                chain.history(mine, emptyList())!!.items.map { "${it.direction} ${it.amount} ${it.status} ${it.fee}" },
            )
        }
    }

    @Test fun paysEveryKindOfAddress() = runBlocking {
        World().run {
            file.getValue("addresses").jsonObject.list("accept").take(5).forEachIndexed { i, v ->
                fund(i, 100_000)
                again()
                val to = network.check(v.str("address")).orNull!!
                send(prepare(20_000, to, SendOptions(Speed.FAST)))
                assertEquals(20_000L, held(to))
            }
        }
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        World().run {
            suspend fun problem(amount: Long? = 50_000) = try { prepare(amount); "none" } catch (e: TransferException) { e.problem.name + (e.least?.let { " $it" } ?: "") }
            assertEquals("BALANCE", problem())
            fund(0, 60_000, confirmed = false)
            again()
            assertEquals("WAITING", problem()) // from someone who could still take it back
            test("mine")
            again()
            assertEquals("none", problem())
            assertEquals("AMOUNT", problem(0))
            assertEquals("BALANCE", problem(60_001))
            assertEquals("GAS", problem(60_000))
            assertEquals("MIN_SEND 294", problem(293))
            fund(1, 5000, confirmed = false)
            again()
            assertEquals(listOf(Prepared.Note.WAITING), prepare(null).notes)
        }
    }

    @Test fun doesNotSpendTheSameCoinTwiceWhenAServerFallsBehind() = runBlocking {
        World().run {
            fund(0, 100_000); fund(1, 90_000)
            val hash = send(prepare(80_000))
            change = { n, path, text -> if (n == 0 && path == "/addresses/txs") 200 to Json.encodeToString(Json.parseToJsonElement(text).jsonArray.filter { it.jsonObject.getValue("status").jsonObject.str("confirmed") == "true" }) else null }
            again()
            send(prepare(80_000, options = SendOptions(pending = listOf(hash)))) // a real node would refuse it, or replace the first payment
            assertEquals(160_000L, held(at(0, other)))
        }
    }

    @Test fun refusesWhatADishonestServerSays() = runBlocking {
        World().run {
            val id = fund(0, 100_000)
            suspend fun failure(rule: (Int, String, String) -> Pair<Int, String>?): String { change = rule; again(); return runCatching { prepare() }.exceptionOrNull()?.message.orEmpty() }
            assertTrue("changed a transaction" in failure { _, path, text -> if (path == "/tx/$id/hex") 200 to text.replace("a086010000000000", "b086010000000000") else null })
            // The coin is said to be smaller than it is, so that the rest would go to the miners.
            assertTrue("does not match the request" in failure { _, path, text -> if (path == "/addresses/txs") 200 to text.replace("\"value\":100000", "\"value\":60000") else null })
            assertTrue("fee could not be read" in failure { _, path, _ -> if (path == "/fee-estimates") 200 to """{"6":90000}""" else null })
            assertEquals("", failure { _, _, _ -> null })
        }
    }

    @Test fun knowsARefusalFromALostConnection() = runBlocking {
        World().run {
            fund(0, 100_000)
            val prepared = prepare()
            suspend fun send(rule: (Int, String, String) -> Pair<Int, String>?) = try { change = rule; send(prepared); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" }
            val dust = 400 to "sendrawtransaction RPC error -26: dust"
            assertEquals("refused", send { _, path, _ -> if (path == "/tx") dust else null })
            assertEquals("unsure", send { n, path, _ -> if (path != "/tx") null else if (n == 0) dust else 503 to "" })
            assertEquals("sent", send { _, _, _ -> null })
            assertEquals("sent", send { _, _, _ -> null }) // sending the same transaction twice does no harm
            // A transaction that every server forgot counts as failed only when no node would still pass it on.
            val hash = Keys.sign(phrase, 0, mine, prepared.unsigned).hash
            test("forget", "id" to hash)
            suspend fun after(days: Int) = chain.outcome(hash, System.currentTimeMillis() - days * 86_400_000L)
            assertEquals(Outcome.Pending, after(13))
            assertEquals(Outcome.Done(false, BigInteger.ZERO), after(15))
            change = { n, path, _ -> if (n == 1 && path == "/tx/$hash") 429 to "" else null }
            assertEquals(Outcome.Pending, after(15))
        }
    }

    @Test fun hidesCoinsThatAreOnlySentToFollowAnAccount() = runBlocking {
        World().run {
            fund(0, 546); fund(0, 30_000)
            assertEquals(1 to 1, chain.history(mine, emptyList())!!.let { it.items.size to it.hidden })
            assertEquals(sat(30_000), prepare(null).let { it.transfer.amount + it.maxFee })
        }
    }
}
