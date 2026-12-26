package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.xrp.XrpPayment
import org.kuncira.core.xrp.covers

private val file = vectors("xrp")
private const val COIN = 1_000_000L

/** The same cases as web/tests/xrp.test.ts, with the same test server. Set KUNCIRA_XRPLD to let the official program check every payment too. */
class XrpTest {
    companion object {
        private var process: Process? = null
        private val ledgerPort: Int? by lazy {
            val web = File(System.getProperty("kuncira.shared"), "../web")
            if (!File(web, "node_modules/xrpl").exists()) return@lazy null
            val started = ProcessBuilder("node", "e2e/xrp-server.ts").directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().also { process = it }
            started.inputStream.bufferedReader().readLine()?.toInt()
        }
        @AfterClass @JvmStatic fun stop() { process?.run { outputStream.close(); waitFor() } }
    }
    private val network = Networks.byId("xrp")!!

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val family = if (v.str("family") == "xrp") Family.XRP else Family.XRP_TESTNET
            val owners = family.kind.addresses(MnemonicCode.toSeed(v.str("mnemonic"), ""), 10)
            for (a in v.list("accounts")) assertEquals(a.str("address"), owners[a.num("index").toInt()].text)
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("input"), v.str("address") to v["tag"]?.let { v.str("tag") }, (network.check(" ${v.str("input")}\n") as AddressCheck.Valid).let { it.address.text to it.memo })
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (network.check(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        val address = addresses.list("accept")[0].str("address")
        fun scan(text: String) = (network.scan(text) as AddressCheck.Valid).let { it.address.text to it.memo }
        assertEquals(address to "77", scan("ripple:$address?dt=77&amount=5"))
        assertEquals(address to null, scan(address))
        assertEquals(address to "4294967295", scan(addresses.list("accept")[4].str("input")))
        assertEquals("XRP Ledger", Networks.byId("bitcoin")!!.otherKind(address)?.label)
    }

    @Test fun payments() {
        val phrase = file.str("wallet").split(" ")
        val (owner, second) = Keys.addresses(phrase, 2).map { it.getValue(Family.XRP) }
        for (v in file.list("transactions")) {
            val payment = XrpPayment(owner.text, v.str("to"), v.str("amount").toLong(), v.str("fee").toLong(), v.num("sequence"), v.num("last"), if (v["tag"] is JsonNull) null else v.num("tag"))
            assertEquals(v.str("name"), v.str("unsigned"), payment.encode().toHex().drop(2))
            val unsigned = v.str("unsigned").hexToBytes()
            assertEquals(payment, XrpPayment.decode(unsigned))
            val signed = Keys.sign(phrase, 0, owner, unsigned)
            assertEquals(v.str("name"), listOf(v.str("signed"), v.str("hash")), listOf(signed.text, signed.hash))
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, owner, unsigned) }
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, second, unsigned) }
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 0, Keys.addresses(phrase, 1).single().getValue(Family.XRP_TESTNET), unsigned) }
        }
        for (v in file.list("refused")) assertThrows(v.str("name"), IllegalArgumentException::class.java) { XrpPayment.decode(v.str("unsigned").hexToBytes()) }
        val bytes = file.list("transactions")[1].str("unsigned").hexToBytes()
        for (i in 1 until bytes.size) assertThrows(IllegalArgumentException::class.java) { XrpPayment.decode(bytes.copyOf(i)) }
    }

    // --- a ledger that checks every payment ---

    private fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$ledgerPort/test/$action?" + p.joinToString("&") { "${it.first}=${it.second}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    private val servers = mutableListOf<MockWebServer>()
    @After fun close() { servers.forEach { it.close() } }

    /** A new wallet, and two servers in front of one ledger. [change] can replace any answer. For "submit" it is asked first, so that the payment never arrives. */
    private inner class World(var change: (server: Int, method: String, answer: String) -> String? = { _, _, _ -> null }) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        val base: Long
        val chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", ledgerPort != null)
            test("reset")
            base = test("base").toLong()
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(Family.XRP) }
            mine = a; other = b
            val http = Http(gap = 0)
            chain = network.copy(rpc = List(2) { n -> MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val body = request.body!!.utf8()
                        val method = Regex("\"method\":\"(\\w+)\"").find(body)!!.groupValues[1]
                        val kept = if (method == "submit") change(n, method, "") else null
                        val found = kept ?: runBlocking { http.send("http://127.0.0.1:$ledgerPort/", body) }.let { change(n, method, it) ?: it }
                        return if (found == GONE) MockResponse(code = 503) else MockResponse(body = found)
                    }
                }
                start()
                servers += this
            }.url("/").toString() }).open(http = Http(gap = 0))
        }
        fun fund(amount: Long) = test("fund", "address" to mine.text, "amount" to amount)
        fun held(address: Address) = test("balance", "address" to address.text).toLong()
        suspend fun native() = chain.holdings(mine, emptyList()).single()
        suspend fun prepare(amount: Long? = 20 * COIN, to: Address = other, options: SendOptions = SendOptions()): Prepared = native().let { chain.prepare(mine, to, it, it, amount?.let(::sat), options) }
        suspend fun problem(amount: Long? = 20 * COIN, to: Address = other, options: SendOptions = SendOptions()) = try { prepare(amount, to, options).notes.joinToString().ifEmpty { "none" } } catch (e: TransferException) { e.problem.name + (e.least?.let { " $it" } ?: "") }
        suspend fun send(prepared: Prepared): String = Keys.sign(phrase, 0, mine, prepared.unsigned).also { chain.broadcast(it) }.hash
    }
    private val GONE = "gone"

    @Test fun opensAnAccountFollowsPaymentsAndKeepsWhatTheNetworkKeeps() = runBlocking {
        World().run {
            assertEquals(BigInteger.ZERO to sat(base), native().let { it.balance to it.locked })
            assertEquals(emptyList<HistoryItem>(), chain.history(mine, emptyList())!!.items)
            fund(100 * COIN); fund(9999) // the second one is advertising
            val first = prepare(options = SendOptions(memo = "4294967295"))
            assertEquals(Transfer(other, Holding.NATIVE, sat(20 * COIN), "4294967295") to sat(15), first.transfer to first.maxFee)
            assertEquals(listOf(Prepared.Note.NEW_ACCOUNT), first.notes)
            val hash = send(first)
            assertEquals(Outcome.Pending, chain.outcome(hash, expires = first.expires))
            assertEquals(false to false, chain.details(hash, 0, mine)!!.let { it.recorded to it.final })
            assertNull(chain.details("AB".repeat(32), 0, mine))
            // The next payment needs the next number, which is certain only after this one is recorded.
            assertEquals("BUSY", problem(options = SendOptions(pending = listOf(hash))))
            test("close")
            assertEquals(Outcome.Done(true, sat(15)), chain.outcome(hash, expires = first.expires))
            chain.details(hash, 0, mine)!!.let { assertEquals(listOf(true, true, first.expires), listOf(it.recorded, it.final, it[Detail.Name.LAST_LEDGER]!!.toLong())) }
            assertEquals(20 * COIN, held(other))
            val all = prepare(null, options = SendOptions(pending = listOf(hash)))
            assertEquals(sat(80 * COIN + 9999 - 30 - base), all.transfer.amount)
            send(all)
            test("close")
            assertEquals(sat(base), native().balance)
            val page = chain.history(mine, emptyList())!!
            assertEquals(1, page.hidden)
            assertEquals(listOf("OUT ${all.transfer.amount} 15 null SUCCESS", "OUT 20000000 15 4294967295 SUCCESS", "IN 100000000 null null SUCCESS"), page.items.map { "${it.direction} ${it.amount} ${it.fee} ${it.memo} ${it.status}" })
            assertTrue(kotlin.math.abs(page.items[0].time - System.currentTimeMillis()) < 3_600_000) // a private ledger runs ahead of the clock
        }
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        World().run {
            assertEquals("BALANCE", problem())
            fund(60 * COIN)
            assertEquals(listOf("AMOUNT", "BALANCE", "SELF"), listOf(problem(0), problem(61 * COIN), problem(to = mine)))
            assertEquals("RESERVE $base", problem(60 * COIN - base))
            assertEquals("NEW_ACCOUNT", problem(60 * COIN - base - 15))
            assertEquals("MIN_NEW $base", problem(base - 1))
            val exchange = network.check(test("exchange")).orNull!!
            assertEquals("TAG", problem(to = exchange))
            assertEquals("none", problem(to = exchange, options = SendOptions(memo = "0")))
            for (memo in listOf("4294967296", "x")) assertTrue(runCatching { prepare(options = SendOptions(memo = memo)) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun believesTheLowestNumbersSoThatAPaymentWorksOnlyOnce() = runBlocking {
        World().run {
            fund(60 * COIN)
            val honest = XrpPayment.decode(prepare().unsigned)
            fun String.more(key: String, n: Long) = replace(Regex("\"$key\":(\\d+)")) { "\"$key\":${it.groupValues[1].toLong() + n}" }
            change = { n, method, answer -> if (n > 0) null else if (method == "account_info") answer.more("Sequence", 1) else if (method == "server_state") answer.more("seq", 1_000_000) else null }
            assertEquals(honest, XrpPayment.decode(prepare().unsigned))
        }
    }

    @Test fun refusesWhatADishonestServerSays() = runBlocking {
        World().run {
            fund(60 * COIN)
            change = { _, method, answer -> if (method == "fee") answer.replace(Regex("\"open_ledger_fee\":\"\\d+\""), "\"open_ledger_fee\":\"900000\"") else null }
            assertEquals("BUSY", problem())
            change = { _, method, answer -> if (method == "account_info") answer.replace(mine.text, other.text) else null }
            assertTrue("another account" in runCatching { native() }.exceptionOrNull()!!.message.orEmpty())
            for (text in listOf("""{"result":{"status":"error","error":"slowDown"}}""", """{"result":{"status":"success","account_data":{"Account":"${mine.text}"}}}""")) {
                change = { _, method, _ -> if (method == "account_info") text else null }
                assertTrue(runCatching { native() }.exceptionOrNull() is IOException)
            }
            // Servers that cannot try a payment are skipped.
            change = { _, method, _ -> if (method == "simulate") """{"result":{"status":"error","error":"unknownCmd"}}""" else null }
            assertEquals("NEW_ACCOUNT", problem())
            change = { _, method, _ -> if (method == "simulate") """{"result":{"status":"success","engine_result":"tecNO_PERMISSION"}}""" else null }
            assertEquals("REFUSAL", problem())
        }
        assertTrue(World { _, method, _ -> if (method == "server_state") """{"result":{"status":"success","state":{"network_id":1}}}""" else null }.runCatching { native() }.exceptionOrNull() is WrongNetworkException)
    }

    @Test fun knowsTheMainNetworkAlsoWhenAServerDoesNotNameIt() = runBlocking {
        suspend fun opens(seq: Long, id: String = "") = World { _, method, _ -> if (method == "server_state") "{\"result\":{\"status\":\"success\",\"state\":{$id\"validated_ledger\":{\"seq\":$seq,\"reserve_base\":1000000,\"reserve_inc\":200000}}}}" else null }.runCatching { chain.check() }.isSuccess
        assertEquals(listOf(true, false, false), listOf(opens(109_000_000), opens(725_000), opens(109_000_000, "\"network_id\":1,")))
    }

    @Test fun knowsARefusalFromALostConnection() = runBlocking {
        World().run {
            fund(60 * COIN)
            val prepared = prepare()
            fun code(name: String) = """{"result":{"status":"success","engine_result":"$name"}}"""
            suspend fun attempt(first: String, second: String): String { change = { n, method, _ -> if (method != "submit") null else if (n == 0) first else second }; return try { send(prepared); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" } }
            assertEquals("refused", attempt(code("temBAD_FEE"), code("telINSUF_FEE_P")))
            assertEquals("unsure", attempt(code("tecUNFUNDED_PAYMENT"), GONE))
            assertEquals("unsure", attempt(code("terPRE_SEQ"), code("tefPAST_SEQ")))
            assertEquals("sent", attempt(GONE, code("terQUEUED")))
            assertEquals("refused", attempt(code("tefPAST_SEQ"), code("tefPAST_SEQ")))
            change = { _, _, _ -> null }
            val hash = send(prepared)
            assertEquals(hash, send(prepared)) // sending the same payment twice does no harm
            test("close")
            assertTrue((chain.outcome(hash, expires = prepared.expires) as Outcome.Done).success)
            assertEquals(20 * COIN, held(other))
        }
    }

    @Test fun givesUpOnlyAfterEveryLedgerThatCouldTakeIt() = runBlocking {
        World().run {
            fund(60 * COIN)
            val prepared = prepare()
            val expires = prepared.expires!!
            suspend fun lost() = chain.outcome("AB".repeat(32), expires = expires)
            test("close", "count" to 149)
            assertEquals(Outcome.Pending, lost())
            test("close", "count" to 2)
            change = { n, method, _ -> if (method == "tx" && n == 1) GONE else null }
            assertEquals(Outcome.Pending, lost())
            // A server that misses some of these ledgers cannot know.
            change = { _, method, answer -> if (method == "server_state") answer.replace(Regex("\"complete_ledgers\":\"[^\"]*\""), "\"complete_ledgers\":\"1-${expires - 80},${expires - 78}-999999\"") else null }
            assertEquals(Outcome.Pending, lost())
            assertEquals(listOf(true, true, false, false), listOf(covers("5", 5, 5), covers("1-4,6-9", 6, 9), covers("empty", 1, 2), covers("1-4,6-9", 4, 6)))
            change = { _, _, _ -> null }
            assertEquals(Outcome.Done(false, BigInteger.ZERO), lost())
            assertTrue(runCatching { send(prepared) }.exceptionOrNull() is RefusedException)
        }
    }
}
