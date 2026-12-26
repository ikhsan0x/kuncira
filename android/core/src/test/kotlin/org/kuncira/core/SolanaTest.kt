package org.kuncira.core

import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.solana.Programs
import org.kuncira.core.solana.SolanaMessage
import org.kuncira.core.solana.checkSolana
import org.kuncira.core.solana.metadataAccount
import org.kuncira.core.solana.onCurve
import org.kuncira.core.solana.solanaAddress
import org.kuncira.core.solana.tokenAccount

private val file = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/solana.json").readText()).jsonObject
private val SOL: BigInteger = BigInteger.TEN.pow(9)
private fun units(n: Long): BigInteger = BigInteger.valueOf(n)

/** The same cases as web/tests/solana.test.ts. Transfers run in the real programs, in the test node of the web app. */
class SolanaTest {
    companion object {
        private var process: Process? = null
        private val port: Int? by lazy {
            val web = File(System.getProperty("kuncira.shared"), "../web")
            if (!File(web, "node_modules/litesvm").exists()) return@lazy null
            val started = ProcessBuilder("node", "e2e/solana-server.ts").directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().also { process = it }
            started.inputStream.bufferedReader().readLine()?.toInt()
        }
        @AfterClass @JvmStatic fun stop() { process?.destroy() }
    }

    private val network = Networks.byId("solana")!!
    private val usdc = network.tokens.first()
    private val me = solanaAddress(file.list("accounts")[0].list("accounts")[0].str("address"))
    private val friend = solanaAddress(file.list("accounts")[1].list("accounts")[0].str("address"))

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val all = Keys.addresses(v.str("mnemonic").split(" "), 10)
            for (a in v.list("accounts")) assertEquals(a.str("address"), all[a.getValue("index").jsonPrimitive.int].getValue(Family.SOLANA).text)
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("address"), checkSolana(" ${v.str("input")}\n").orNull?.text)
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (checkSolana(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        for (a in addresses.getValue("onCurve").jsonArray) assertTrue(onCurve(a.jsonPrimitive.content))
        for (a in addresses.getValue("offCurve").jsonArray) assertFalse(onCurve(a.jsonPrimitive.content))
        for (v in file.list("tokenAccounts")) assertEquals(v.str("account"), tokenAccount(v.str("owner"), v.str("mint"), v.str("program")))
        file.getValue("metadata").jsonObject.let { assertEquals(it.str("account"), metadataAccount(it.str("mint"))) }
        assertEquals(me, network.scan("solana:${me.text}?amount=1").orNull)
        assertEquals("TRON", network.otherKind("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t")?.label)
        assertEquals("Solana", Networks.byId("tron")!!.otherKind(me.text)?.label)
    }

    @Test fun transactions() {
        val phrase = file.list("accounts")[0].str("mnemonic").split(" ")
        for (v in file.list("vectors")) {
            val t = v.getValue("transaction").jsonObject
            val native = t.str("asset") == Holding.NATIVE
            val transfer = Transfer(solanaAddress(t.str("to")), t.str("asset"), BigInteger(t.str("amount")))
            val message = SolanaMessage(me, transfer, t.str("units").toLong(), BigInteger(t.str("unitPrice")), t.str("blockhash"), if (native) null else t.str("decimals").toInt(), if (native) null else t["program"]?.jsonPrimitive?.content ?: Programs.TOKEN)
            assertEquals(v.str("name"), v.str("unsigned"), message.unsigned().toHex())
            assertEquals(v.str("name"), message, SolanaMessage.parse(message.unsigned()))
            val signed = Keys.sign(phrase, 0, me, message.unsigned())
            assertEquals(v.str("name"), v.str("signed"), signed.text)
            assertEquals(v.str("name"), v.str("hash"), signed.hash)
        }
        val plain = file.list("vectors")[0].str("unsigned").hexToBytes()
        assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, me, plain) }
        assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 0, friend, plain) }
    }

    @Test fun noticesEveryChangedByte() {
        for (v in file.list("vectors").filter { it.str("name") in setOf("SOL transfer", "USDC transfer") }) {
            val good = v.str("unsigned").hexToBytes()
            val before = SolanaMessage.parse(good)
            assertArrayEquals(good, before.unsigned())
            for (i in good.indices) {
                val changed = good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
                assertNotEquals("byte $i of ${v.str("name")}", before, try { SolanaMessage.parse(changed) } catch (_: IllegalArgumentException) { null })
            }
            assertThrows(IllegalArgumentException::class.java) { SolanaMessage.parse(good + 0) }
            assertThrows(IllegalArgumentException::class.java) { SolanaMessage.parse(good.copyOf(good.size - 1)) }
        }
    }

    // --- real programs, in LiteSVM ---

    private fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$port/test/$action?" + p.joinToString("&") { "${it.first}=${it.second}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    private val servers = mutableListOf<MockWebServer>()
    @After fun close() = servers.forEach { it.close() }

    /** A new wallet and an empty node. [change] can replace any answer, to play a dishonest server. */
    private inner class World(change: ((String) -> String?)? = null) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        val chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", port != null)
            test("reset")
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(Family.SOLANA) }
            mine = a; other = b
            val url = "http://127.0.0.1:$port/solana"
            chain = network.open(if (change == null) url else MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val body = request.body!!.utf8()
                        val method = Json.parseToJsonElement(body).jsonObject.str("method")
                        val answer = change(method) ?: runBlocking { Http().post(url, body) }
                        return if (answer == "429") MockResponse(code = 429, body = "{}") else MockResponse(body = answer)
                    }
                }
                start()
                servers += this
            }.url("/").toString())
        }
        fun box(owner: Address) = tokenAccount(owner.text, usdc.address, Programs.TOKEN)
        fun fund(amount: BigInteger) = test("fund", "owner" to mine.text, "amount" to amount)
        fun coins(amount: Long) = test("token", "at" to box(mine), "mint" to usdc.address, "owner" to mine.text, "amount" to amount)
        fun balance(owner: Address) = BigInteger(test("balance", "owner" to owner.text))
        suspend fun prepare(amount: BigInteger? = SOL / BigInteger.TEN, to: Address = other, token: Boolean = false): Prepared {
            val (native, coin) = chain.holdings(mine, emptyList())
            return chain.prepare(mine, to, if (token) coin else native, native, amount)
        }
        suspend fun send(prepared: Prepared): Pair<Signed, Outcome> {
            val signed = Keys.sign(phrase, 0, mine, prepared.unsigned)
            chain.broadcast(signed)
            return signed to chain.outcome(signed.hash, expires = prepared.expires)
        }
    }

    @Test fun sendsSolAndThenEverything() = runBlocking {
        World().run {
            fund(SOL)
            val before = balance(mine)
            val first = prepare()
            assertEquals(listOf(Prepared.Note.UNUSED), first.notes)
            assertEquals(units(5050), first.maxFee)
            val (signed, outcome) = send(first)
            assertEquals(Outcome.Done(true, first.maxFee), outcome)
            val details = chain.details(signed.hash, 0, mine)!!
            assertTrue(details.recorded && details[Detail.Name.SLOT]!!.signum() > 0 && details[Detail.Name.COMPUTE_UNITS]!!.signum() > 0)
            assertNull(chain.details("1".repeat(64), 0, mine))
            chain.broadcast(signed) // sending the same transaction twice does no harm
            assertEquals(SOL / BigInteger.TEN, balance(other))
            assertEquals(before - SOL / BigInteger.TEN - first.maxFee, balance(mine))
            assertTrue((send(prepare(null)).second as Outcome.Done).success)
            assertEquals(BigInteger.ZERO, balance(mine))
            val page = chain.history(mine, emptyList())!!
            assertEquals(listOf("OUT SOL SUCCESS", "OUT SOL SUCCESS"), page.items.map { "${it.direction} ${it.symbol} ${it.status}" })
        }
    }

    @Test fun opensATokenAccountAndSaysWhatItCosts() = runBlocking {
        World().run {
            fund(SOL); coins(250_000_000)
            val first = prepare(units(100_000_000), token = true)
            assertEquals(listOf(Prepared.Note.UNUSED, Prepared.Note.TOKEN_ACCOUNT), first.notes)
            assertTrue(first.maxFee > units(754_475) && first.maxFee < units(766_475))
            assertEquals(Outcome.Done(true, first.maxFee), send(first).second)
            assertEquals("100000000", test("tokens", "at" to box(other)))
            val second = prepare(null, token = true)
            assertTrue(second.maxFee < units(12_000))
            assertEquals(Outcome.Done(true, second.maxFee), send(second).second)
            assertEquals(listOf(BigInteger.ZERO, units(250_000_000), BigInteger.ZERO), chain.holdings(other, emptyList()).map { it.balance })
            assertEquals(listOf("IN USDC 100000000", "IN USDC 150000000"), chain.history(other, emptyList())!!.items.map { "${it.direction} ${it.symbol} ${it.amount}" }.sorted())
        }
    }

    @Test fun refersToANewerBlockWithoutChangingAnythingElse() = runBlocking {
        World().run {
            fund(SOL)
            val old = prepare()
            test("forget")
            assertTrue(runCatching { send(old) }.exceptionOrNull() is IOException) // too old, and never passed on
            val fresh = chain.renew(old)
            assertEquals(old.transfer to old.maxFee, SolanaMessage.parse(fresh.unsigned).transfer to fresh.maxFee)
            assertTrue((send(fresh).second as Outcome.Done).success)
        }
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        World().run {
            suspend fun problem(block: suspend () -> Any) = try { "none: ${block()}".take(4) } catch (e: TransferException) { e.problem.name + (e.least?.let { " $it" } ?: "") }
            coins(250_000_000)
            assertEquals("GAS", problem { prepare(units(1), token = true) }) // no SOL at all
            fund(SOL)
            val balance = balance(mine)
            assertEquals("MIN_NEW 329600", problem { prepare(units(329_599)) })
            assertEquals("none", problem { prepare(units(329_600)) })
            assertEquals("MIN_LEFT 329600", problem { prepare(balance - units(6000)) })
            assertEquals("GAS", problem { prepare(balance - units(100)) })
            assertEquals("BALANCE", problem { prepare(balance + BigInteger.ONE) })
            assertEquals("CONTRACT", problem { prepare(to = solanaAddress(usdc.address)) })
            assertEquals("CONTRACT", problem { prepare(to = solanaAddress(box(mine))) }) // a token account, copied by mistake
            assertEquals("INVALID", problem { prepare(to = solanaAddress(box(other))) }) // no wallet can have this address
            assertEquals("TOKEN_CONTRACT", problem { prepare(units(1), solanaAddress(usdc.address), true) })
            test("freeze", "at" to box(mine))
            assertEquals("FROZEN", problem { prepare(units(1), token = true) })
        }
    }

    @Test fun givesUpOnALostTransactionOnlyLongAfterItsBlock() = runBlocking {
        World().run {
            fund(SOL)
            test("loses", "on" to true)
            val prepared = prepare()
            val hash = send(prepared).first.hash
            val now = System.currentTimeMillis()
            suspend fun after(minutes: Int) = chain.outcome(hash, now - minutes * 60_000, prepared.expires)
            assertEquals(Outcome.Pending, after(5)) // the network has not moved on
            test("forget")
            assertEquals(Outcome.Pending, after(1))
            assertEquals(Outcome.Done(false, BigInteger.ZERO), after(5))
        }
    }

    @Test fun callsATransferRefusedOnlyWhenEveryServerRefusesIt() = runBlocking {
        fun server(answer: String) = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = if ("getGenesisHash" in request.body!!.utf8()) MockResponse(body = "{\"result\":\"${network.genesis}\"}") else if (answer == "503") MockResponse(code = 503) else MockResponse(body = answer)
            }
            start()
            servers += this
        }.url("/").toString()
        val (yes, no) = "{\"result\":\"ok\"}" to """{"error":{"code":-32002,"message":"x","data":{"err":"InsufficientFundsForFee"}}}"""
        suspend fun send(vararg answers: String) = try { network.copy(rpc = answers.map(::server)).open().broadcast(Signed("", "")); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" }
        assertEquals("sent", send(yes, no))
        assertEquals("refused", send(no, no))
        assertEquals("unsure", send(no, "503")) // it may have arrived
    }

    @Test fun doesNotTrustServers() = runBlocking {
        suspend fun failure(method: String, answer: String) = World { if (it == method) answer else null }.run { fund(SOL); runCatching { prepare() }.exceptionOrNull()!!.message.orEmpty() }
        fun result(json: String) = """{"jsonrpc":"2.0","id":1,"result":$json}"""
        assertEquals("HTTP 429", failure("getMultipleAccounts", "429"))
        assertTrue("makes no sense" in failure("getMultipleAccounts", result("""{"value":[]}""")))
        assertTrue("fee" in failure("getFeeForMessage", result("""{"value":null}""")))
        assertNotEquals("", failure("getLatestBlockhash", result("""{"value":{"blockhash":"abc","lastValidBlockHeight":1}}""")))
        assertTrue("Not Solana" in failure("getGenesisHash", result("\"EtWTRABZaYq6iMfeYKouRu166VU2xqa1wcaWoxPkrZBG\"")))
        // Other people's high prices are followed only up to a limit, and coins of another owner are not shown.
        World { if (it == "getRecentPrioritizationFees") result("""[{"slot":1,"prioritizationFee":900000000}]""") else null }.run {
            fund(SOL)
            assertEquals(units(6000), prepare().maxFee)
            test("token", "at" to box(mine), "mint" to usdc.address, "owner" to other.text, "amount" to 9)
            assertEquals(BigInteger.ZERO, chain.holdings(mine, emptyList())[1].balance)
        }
    }

    @Test fun refusesTokensThatLimitTransfers() = runBlocking {
        val mint = Keys.addresses(Phrase.create(12), 1).single().getValue(Family.SOLANA)
        suspend fun look(program: String, extensions: String) = World {
            if (it == "getMultipleAccounts") """{"jsonrpc":"2.0","id":1,"result":{"value":[{"owner":"$program","data":{"parsed":{"type":"mint","info":{"decimals":9,"extensions":[{"extension":"tokenMetadata","state":{"name":"Free","symbol":"USDC"}}$extensions]}}}},null]}}""" else null
        }.chain.lookup(mint)
        assertEquals(FoundToken.Warning.IMPOSTOR, look(Programs.TOKEN_2022, "")!!.also { assertEquals(Programs.TOKEN_2022, it.token.program) }.warning)
        assertEquals(FoundToken.Warning.UNSUPPORTED, look(Programs.TOKEN_2022, """,{"extension":"transferFeeConfig","state":{"newerTransferFee":{"transferFeeBasisPoints":100},"olderTransferFee":{"transferFeeBasisPoints":0}}}""")!!.warning)
        assertEquals(FoundToken.Warning.UNSUPPORTED, look(Programs.TOKEN_2022, """,{"extension":"nonTransferable"}""")!!.warning)
        assertEquals(FoundToken.Warning.IMPOSTOR, look(Programs.TOKEN_2022, """,{"extension":"transferHook","state":{"programId":null}}""")!!.warning)
        assertNull(look(Programs.SYSTEM, ""))
        assertEquals(FoundToken.Warning.KNOWN, World().chain.lookup(solanaAddress(usdc.address))!!.warning)
    }
}
