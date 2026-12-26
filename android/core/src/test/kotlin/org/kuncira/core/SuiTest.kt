package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import org.kuncira.core.sui.Ref
import org.kuncira.core.sui.SUI
import org.kuncira.core.sui.SuiOrder

private val file = vectors("sui")
private const val COIN = 1_000_000_000L
private const val GONE = "gone"

/** The same cases as web/tests/sui.test.ts, with the same small network. */
class SuiTest {
    companion object {
        private var process: Process? = null
        private val nodePort: Int? by lazy {
            val web = File(System.getProperty("kuncira.shared"), "../web")
            if (!File(web, "node_modules/@mysten/sui").exists()) return@lazy null
            val started = ProcessBuilder("node", "e2e/sui-server.ts").directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().also { process = it }
            started.inputStream.bufferedReader().readLine()?.toInt()
        }
        @AfterClass @JvmStatic fun stop() { process?.run { outputStream.close(); waitFor() } }
    }
    private val network = Networks.byId("sui")!!
    private val chainId = network.genesis!!
    private val usdc = network.tokens[0]
    private fun orderOf(o: JsonObject): SuiOrder {
        fun refs(key: String) = o.getValue(key).jsonArray.map { it.jsonObject }.map { Ref(it.str("id"), it.str("version").toBigInteger(), it.str("digest")) }
        return SuiOrder(o.str("sender"), o.str("to"), o.str("coin"), o.str("amount").toBigInteger(), refs("coins"), o.str("held").toBigInteger(), refs("gas"), o.str("price").toBigInteger(), o.str("budget").toBigInteger(), o.num("first"), o.num("last"), o.num("nonce"))
    }

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val owners = Family.SUI.kind.addresses(MnemonicCode.toSeed(v.str("mnemonic"), ""), 10)
            for (a in v.list("accounts")) assertEquals(a.str("address"), owners[a.num("index").toInt()].text)
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("address"), network.check(" ${v.str("input")}\n").orNull?.text)
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (network.check(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        for (v in addresses.list("coins")) assertEquals(v.str("coin"), network.checkContract(v.str("input")).orNull?.text)
        for (v in addresses.getValue("noCoins").jsonArray) assertNull(v.toString(), network.checkContract(v.jsonPrimitive.content).orNull)
        val address = addresses.list("accept")[0].str("address")
        assertEquals(address, network.scan("sui:$address?amount=1").orNull?.text)
        assertEquals("Sui", Networks.byId("ethereum")!!.otherKind(address)?.label)
    }

    @Test fun transfers() {
        val phrase = file.str("wallet").split(" ")
        val (owner, second) = Keys.addresses(phrase, 2).map { it.getValue(Family.SUI) }
        for (v in file.list("transactions")) {
            val (order, unsigned) = orderOf(v.getValue("order").jsonObject) to Base64.getDecoder().decode(v.str("unsigned"))
            assertEquals(v.str("name"), v.str("unsigned"), Base64.getEncoder().encodeToString(order.encode(chainId)))
            assertEquals(v.str("name"), order, SuiOrder.decode(unsigned, chainId))
            val signed = Keys.sign(phrase, 0, owner, unsigned)
            assertEquals(v.str("name"), listOf("${v.str("unsigned")}.${v.str("signature")}", v.str("id")), listOf(signed.text, signed.hash))
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, owner, unsigned) }
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, second, unsigned) }
        }
        for (v in file.list("refused")) assertThrows(v.str("name"), IllegalArgumentException::class.java) { SuiOrder.decode(Base64.getDecoder().decode(v.str("unsigned")), chainId) }
    }

    @Test fun noticesEveryChangedByte() {
        for (v in file.list("transactions").take(8)) {
            val bytes = Base64.getDecoder().decode(v.str("unsigned"))
            val before = SuiOrder.decode(bytes, chainId)
            for (i in bytes.indices) {
                val changed = bytes.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
                // Every byte is either refused, or changes what the user is shown or what the network checks.
                try { assertFalse("${v.str("name")} byte $i", SuiOrder.decode(changed, chainId) == before) } catch (_: IllegalArgumentException) { }
            }
            for (cut in listOf(1, 10, 50)) assertThrows(IllegalArgumentException::class.java) { SuiOrder.decode(bytes.copyOf(bytes.size - cut), chainId) }
            assertThrows(IllegalArgumentException::class.java) { SuiOrder.decode(bytes + 0, chainId) }
        }
        // A transfer that the address pays by itself names its network, so it cannot be repeated on another one.
        assertThrows(IllegalArgumentException::class.java) { SuiOrder.decode(Base64.getDecoder().decode(file.list("transactions")[1].str("unsigned")), Networks.byId("sui-testnet")!!.genesis!!) }
    }

    // --- a network that carries every transfer out with the official library ---

    private fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$nodePort/test/$action?" + p.joinToString("&") { "${it.first}=${it.second}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    private val servers = mutableListOf<MockWebServer>()
    @After fun close() { servers.forEach { it.close() } }

    /** A new wallet, and two servers in front of one network. [change] can replace any answer. For transfers it is asked first, so that they never arrive. */
    private inner class World(var change: (server: Int, body: String, answer: String) -> String? = { _, _, _ -> null }) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        val chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", nodePort != null)
            test("reset")
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(Family.SUI) }
            mine = a; other = b
            val http = Http(gap = 0)
            chain = network.copy(rpc = List(2) { n -> MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val body = request.body!!.utf8()
                        val kept = if ("executeTransaction" in body) change(n, body, "") else null
                        val found = kept ?: runBlocking { http.post("http://127.0.0.1:$nodePort/", body) }.let { change(n, body, it) ?: it }
                        return if (found == GONE) MockResponse(code = 503) else MockResponse(body = found)
                    }
                }
                start()
                servers += this
            }.url("/").toString() }).open(http = http)
        }
        fun fund(amount: Long, coin: String = SUI, held: Boolean = false, to: Address = mine) = test("fund", "address" to to.text, "amount" to amount, "coin" to coin, "held" to held)
        fun has(address: Address, coin: String = SUI) = test("balance", "address" to address.text, "coin" to coin).toLong()
        suspend fun holdings() = chain.holdings(mine, emptyList())
        suspend fun prepare(amount: Long? = COIN, asset: String = Holding.NATIVE, to: Address = other, pending: List<String> = emptyList()): Prepared = holdings().let { all -> chain.prepare(mine, to, all.first { it.asset == asset }, all[0], amount?.let(::sat), SendOptions(pending = pending)) }
        suspend fun problem(amount: Long? = COIN, asset: String = Holding.NATIVE, to: Address = other, pending: List<String> = emptyList()) = try { prepare(amount, asset, to, pending).notes.joinToString().ifEmpty { "none" } } catch (e: TransferException) { e.problem.name }
        suspend fun send(prepared: Prepared): String = Keys.sign(phrase, 0, mine, prepared.unsigned).also { chain.broadcast(it) }.hash
        fun order(prepared: Prepared) = SuiOrder.decode(prepared.unsigned, chainId)
    }

    @Test fun sendsSuiFromEveryPlaceWhereItCanBe() = runBlocking {
        World().run {
            assertEquals(listOf(0L, 0L), holdings().map { it.balance.toLong() })
            // Three objects, and a part in the balance of the address itself.
            for (n in listOf(2, 1, 3)) fund(n * COIN)
            fund(4 * COIN, held = true)
            assertEquals(sat(10 * COIN), holdings()[0].balance)
            val first = prepare(4 * COIN)
            assertEquals(Transfer(other, Holding.NATIVE, sat(4 * COIN)) to listOf(Prepared.Note.UNUSED), first.transfer to first.notes)
            assertEquals("2 0 0 1350", order(first).run { "${gas.size} ${coins.size} $held $last" })
            val hash = send(first)
            val done = chain.outcome(hash, expires = first.expires) as Outcome.Done
            assertTrue(done.success && done.fee < first.maxFee)
            val details = chain.details(hash, 0, mine)!!
            assertTrue(details.recorded && details.final && details.time!! > 0)
            assertEquals(first.maxFee, details[Detail.Name.GAS_BUDGET])
            assertEquals(done.fee, (details[Detail.Name.COMPUTATION]!! + details[Detail.Name.STORAGE]!! - details[Detail.Name.REBATE]!!).max(BigInteger.ZERO))
            assertEquals(4 * COIN, has(other))
            // More than the objects hold, so the rest comes from the balance.
            val second = prepare(5 * COIN, pending = listOf(hash))
            assertEquals("0 2 true 1350", order(second).run { "${gas.size} ${coins.size} ${held.signum() > 0} ${this.first}" })
            send(second)
            val rest = has(mine)
            val all = prepare(null)
            assertEquals(sat(rest), all.transfer.amount + all.maxFee)
            send(all)
            assertEquals(9 * COIN + all.transfer.amount.toLong(), has(other))
            val page = chain.history(mine, emptyList())!!
            assertEquals(0, page.hidden)
            assertEquals(listOf("OUT ${all.transfer.amount} true", "OUT ${5 * COIN} true", "OUT ${4 * COIN} true", "IN ${4 * COIN} false", "IN ${3 * COIN} false", "IN $COIN false", "IN ${2 * COIN} false"), page.items.map { "${it.direction} ${it.amount} ${it.other == other.text}" })
        }
    }

    @Test fun sendsFromAnAddressThatHoldsEverythingByItself() = runBlocking {
        World().run {
            fund(3 * COIN, held = true); fund(9_000_000, "usdc", held = true)
            val p = prepare()
            assertEquals("0 0 $COIN", order(p).run { "${gas.size} ${coins.size} $held" })
            send(p)
            send(prepare(null, usdc.address))
            assertEquals(COIN to 9_000_000L, has(other) to has(other, "usdc"))
        }
    }

    @Test fun sendsUsdcFromManyObjects() = runBlocking {
        World().run {
            fund(COIN)
            for (i in 1..60) fund(i * 1_000_000L, "usdc")
            fund(9999, "usdc") // advertising
            fund(5_000_000, "usdc", held = true)
            assertEquals(sat(1_835_009_999), holdings()[1].balance)
            val some = prepare(100_000_000, usdc.address)
            assertEquals(Transfer(other, usdc.address, sat(100_000_000)) to 2, some.transfer to order(some).coins.size)
            send(some)
            send(prepare(null, usdc.address))
            assertEquals(1_835_009_999L to 0L, has(other, "usdc") to has(mine, "usdc"))
            val page = chain.history(mine, emptyList())!!
            assertEquals(1, page.hidden)
            assertEquals(listOf("OUT USDC 1735009999", "OUT USDC 100000000"), page.items.take(2).map { "${it.direction} ${it.symbol} ${it.amount}" })
        }
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        World().run {
            assertEquals("BALANCE", problem())
            fund(5_000_000, "usdc")
            assertEquals("GAS", problem(1_000_000, usdc.address))
            fund(2 * COIN)
            assertEquals(listOf("AMOUNT", "GAS", "UNUSED"), listOf(problem(0), problem(2 * COIN), problem(2 * COIN - 3_000_000)))
            assertEquals("CONTRACT", problem(to = Address(Family.SUI, "0x" + "2".padStart(64, '0'))))
            assertEquals("BUSY", problem(pending = listOf(chainId)))
            test("deny")
            assertEquals("FROZEN", problem(1_000_000, usdc.address))
            fund(1, to = other)
            assertEquals("none", problem())
        }
    }

    @Test fun neverLetsAnotherCoinLeaveTheWallet() = runBlocking {
        val expensive = "0x${"9".repeat(64)}::wbtc::WBTC"
        // The server gives an expensive coin in place of the one that the user wants to send.
        World { _, body, answer -> if ("Coin<${usdc.address}>" !in body) null else answer.replace(Regex("\"address\":\"0x[0-9a-f]+\",\"version\":\\d+,\"digest\":\"[^\"]+\""), test("object", "coin" to expensive)) }.run {
            fund(COIN); fund(5_000_000, "usdc"); fund(5_000_000, expensive)
            assertEquals("REJECTED", problem(1_000_000, usdc.address))
        }
    }

    @Test fun refusesWhatADishonestServerSays() = runBlocking {
        World().run {
            fund(2 * COIN)
            change = { _, _, a -> a.replace(Regex("\"computationCost\":\\d+"), "\"computationCost\":900000000") }
            assertEquals("REJECTED", problem())
            change = { _, _, a -> a.replace(Regex("\"totalBalance\":\"\\d+\""), "\"totalBalance\":null") }
            assertTrue("whole number" in runCatching { holdings() }.exceptionOrNull()!!.message.orEmpty())
            change = { _, _, _ -> """{"errors":[{"message":"busy","extensions":{"code":"INTERNAL_SERVER_ERROR"}}]}""" }
            assertTrue("busy" in runCatching { holdings() }.exceptionOrNull()!!.message.orEmpty())
        }
        assertTrue(World { _, _, a -> a.replace(chainId, Networks.byId("sui-testnet")!!.genesis!!) }.runCatching { holdings() }.exceptionOrNull() is WrongNetworkException)
    }

    @Test fun knowsARefusalFromALostConnection() = runBlocking {
        World().run {
            fund(3 * COIN)
            val prepared = prepare()
            val no = """{"data":null,"errors":[{"message":"Transaction Expired","extensions":{"code":"BAD_USER_INPUT"}}]}"""
            suspend fun attempt(first: String, second: String): String { change = { n, body, _ -> if ("executeTransaction" !in body) null else if (n == 0) first else second }; return try { send(prepared); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" } }
            assertEquals(listOf("refused", "unsure", "unsure"), listOf(attempt(no, no), attempt(no, GONE), attempt(no, no.replace("BAD_USER_INPUT", "INTERNAL_SERVER_ERROR"))))
            change = { _, _, _ -> null }
            assertEquals(send(prepared), send(prepared)) // sending the same transfer twice does no harm
            // It is not refused either when its coins look used, because it used them itself.
            assertEquals("sent", attempt(no, no))
            assertEquals(COIN, has(other))
        }
    }

    @Test fun givesUpOnlyAfterTheDaysThatCouldTakeIt() = runBlocking {
        World().run {
            fund(3 * COIN)
            val expires = prepare().expires!!
            suspend fun lost() = chain.outcome(chainId, expires = expires)
            assertEquals(Outcome.Pending, lost())
            test("epoch")
            change = { n, _, _ -> if (n == 1) GONE else null }
            assertEquals(Outcome.Pending, lost())
            change = { _, _, _ -> null }
            assertEquals(Outcome.Done(false, BigInteger.ZERO), lost())
            // Shortly before midnight, a transfer may also use the next day.
            test("late")
            assertEquals(1352L, prepare().expires)
        }
    }

    @Test fun readsTokensThatTheUserAdds() = runBlocking {
        World().run {
            suspend fun look(coin: String) = chain.lookup(network.checkContract(coin).orNull!!)
            val own = "0x${"7".repeat(64)}::mine::MINE"
            val fake = "0x${"8".repeat(64)}::usdc::USDC"
            test("token", "coin" to own, "name" to "My%E2%80%AE%20coin", "symbol" to "MINE")
            test("token", "coin" to fake, "name" to "USD", "symbol" to "USDC")
            assertEquals("My coin" to own, look(own)!!.token.let { it.name to it.address })
            assertEquals(listOf(FoundToken.Warning.IMPOSTOR, FoundToken.Warning.KNOWN, null), listOf(look(fake)?.warning, look(usdc.address)?.warning, look("0x6::none::NONE")?.warning))
        }
    }
}
