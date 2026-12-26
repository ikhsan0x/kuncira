package org.kuncira.core

import java.io.File
import java.math.BigInteger
import java.net.ServerSocket
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.kuncira.core.evm.Abi
import org.kuncira.core.evm.Balances
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.Erc20
import org.kuncira.core.evm.Rpc
import org.kuncira.core.evm.Transaction
import org.kuncira.core.evm.Transfers
import org.kuncira.core.evm.evmAddress

/** Real transfers on a local chain. Skipped when the anvil program from the web app's packages is not installed. */
class ChainTest {
    companion object {
        private val base = Networks.byId("base")!!
        private val usdc = base.tokens.first()
        private val contract = evmAddress(usdc.address)
        private val ETH: BigInteger = BigInteger.TEN.pow(18)
        private var process: Process? = null
        private lateinit var url: String
        private lateinit var rpc: Rpc

        private fun set(method: String, vararg params: String) = runBlocking { rpc.call(method, *params.map { JsonPrimitive(it) }.toTypedArray()) }
        private fun word(n: BigInteger) = n.toWord().toHex()
        private fun text(s: String) = s.encodeToByteArray().let { (it.copyOf(31) + (it.size * 2).toByte()).toHex() }
        private fun slot(owner: Address) = keccak256(Abi.word(owner) + BigInteger.valueOf(3).toWord()).toHex()
        private fun fund(owner: Address, eth: BigInteger = BigInteger.ZERO, coins: Long = 0) {
            set("anvil_setBalance", owner.text, "0x" + eth.toString(16))
            set("anvil_setStorageAt", usdc.address, slot(owner), word(BigInteger.valueOf(coins)))
        }

        @BeforeClass @JvmStatic fun start() {
            val anvil = System.getProperty("kuncira.anvil").orEmpty()
            assumeTrue("anvil is not installed", File(anvil).canExecute())
            val port = ServerSocket(0).use { it.localPort }
            url = "http://127.0.0.1:$port"
            process = ProcessBuilder(anvil, "--port", "$port", "--chain-id", "8453", "--silent", "--accounts", "1").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            rpc = Rpc(base, url)
            repeat(100) { if (runCatching { set("eth_chainId") }.isSuccess) return@repeat else Thread.sleep(50) }
            val fixtures = File(System.getProperty("kuncira.shared"), "../web/e2e/fixtures")
            set("anvil_setCode", Networks.multicall, File(fixtures, "multicall3.hex").readText().trim())
            set("anvil_setCode", usdc.address, File(fixtures, "weth9.hex").readText().trim())
            for ((i, v) in listOf(text("USD Coin"), text("USDC"), word(BigInteger.valueOf(6))).withIndex()) set("anvil_setStorageAt", usdc.address, word(BigInteger.valueOf(i.toLong())), v)
            set("anvil_setCode", base.l1FeeOracle!!, "0x7f${word(BigInteger.valueOf(2_000_000_000)).drop(2)}60005260206000f3")
            set("anvil_setCode", base.native.usdFeed!!.address, "0x7f${word(BigInteger.valueOf(315_000_000_000)).drop(2)}60205242606052600160005260016080526" + "0a06000f3")
            set("evm_mine")
        }
        @AfterClass @JvmStatic fun stop() { process?.destroy() }
    }

    private fun wallet() = Phrase.create(12)
    private fun evm(phrase: List<String>) = Keys.addresses(phrase, 1).single().getValue(Family.EVM)
    private fun <T> chain(block: suspend () -> T): T = runBlocking { block() }

    @Test fun readsBalancesAndPrices() = chain {
        val owner = evm(wallet())
        fund(owner, ETH, 412_500_000)
        val (eth, coins) = Balances(rpc).read(owner, emptyList())
        assertEquals(ETH, eth.balance)
        assertEquals("3.150,00", Amount.cents(eth.cents()!!, Separators('.', ',')))
        assertEquals(BigInteger.valueOf(412_500_000), coins.balance)
        assertNull(coins.price) // this feed does not exist on the local chain
        assertNull(Balances(rpc).read(owner, emptyList(), now = System.currentTimeMillis() + 3 * 3600_000).first().price) // too old
    }

    @Test fun sendsCoinsTokensAndEverything() = chain {
        val phrase = wallet()
        val me = evm(phrase)
        val friend = evm(wallet())
        fund(me, ETH, 25_000_000)
        val transfers = Transfers(rpc)
        suspend fun send(token: Boolean, amount: BigInteger?): Pair<Transfer, Outcome.Done> {
            val all = Balances(rpc).read(me, emptyList())
            val prepared = transfers.prepare(me, friend, all[if (token) 1 else 0], all[0], amount)
            val signed = Keys.sign(phrase, 0, me, prepared.unsigned)
            assertEquals(Outcome.Pending, transfers.outcome(signed.hash))
            transfers.broadcast(signed.text)
            // The chain makes the block a moment after it accepted the transaction.
            val done = withTimeout(10_000) { while (transfers.outcome(signed.hash) == Outcome.Pending) delay(20); transfers.outcome(signed.hash) as Outcome.Done }
            assertTrue(done.success); assertTrue(done.fee <= prepared.maxFee)
            // Everything on the detail page adds up to the fee that was paid.
            val plan = Transaction.parse(prepared.unsigned)
            val details = transfers.details(signed.hash)!!
            assertEquals(BigInteger.valueOf(plan.nonce) to plan.maxFeePerGas, details[Detail.Name.NONCE] to details[Detail.Name.MAX_GAS_PRICE])
            assertEquals(done.fee, details[Detail.Name.GAS_USED]!! * details[Detail.Name.GAS_PRICE]!!)
            assertEquals(details[Detail.Name.GAS_PRICE], details[Detail.Name.BASE_FEE]!! + details[Detail.Name.TIP]!!)
            assertEquals(plan.gas, details.list.single { it.name == Detail.Name.GAS_USED }.of)
            assertEquals(rpc.quantity("eth_blockNumber"), details[Detail.Name.BLOCK]!! + details[Detail.Name.CONFIRMATIONS]!! - BigInteger.ONE)
            assertTrue(details.recorded && System.currentTimeMillis() - details.time!! in -5_000..60_000)
            return prepared.transfer to done
        }
        assertEquals(ETH / BigInteger.valueOf(20), send(false, ETH / BigInteger.valueOf(20)).first.amount)
        assertEquals(usdc.address, send(true, null).first.asset)
        send(false, null)
        val (eth, coins) = Balances(rpc).read(friend, emptyList())
        assertEquals(BigInteger.valueOf(25_000_000), coins.balance)
        assertTrue(eth.balance > ETH * BigInteger.valueOf(99) / BigInteger.valueOf(100))
        assertTrue(Balances(rpc).read(me, emptyList()).first().balance < ETH / BigInteger.valueOf(10_000))
    }

    /** A server can know a transaction that waits, and another one can be behind. */
    @Test fun readsTheDetailsOfATransferThatWaits() {
        val waiting = """{"hash":"0x12","nonce":"0x7","gas":"0x5208","type":"0x2","maxFeePerGas":"0x3b9aca00","maxPriorityFeePerGas":"0x5f5e100","gasPrice":"0x3b9aca00","blockNumber":null}"""
        val unknown = { _: String -> nothing }
        val details = servers(unknown, { if (it == "eth_getTransactionByHash") "\"result\":$waiting" else nothing }) { it.details("0x12") }!!
        assertEquals(false to null, details.recorded to details.time)
        assertEquals(listOf(Detail.Name.NONCE to 7L, Detail.Name.TYPE to 2L, Detail.Name.GAS_LIMIT to 21_000L, Detail.Name.MAX_GAS_PRICE to 1_000_000_000L, Detail.Name.MAX_TIP to 100_000_000L), details.list.map { it.name to it.value.toLong() })
        assertNull(servers(unknown, unknown) { it.details("0x12") })
        // A server that fails is no proof that the transaction does not exist.
        assertThrows(java.io.IOException::class.java) { servers({ error("limit exceeded") }) { it.details("0x12") } }
    }

    @Test fun explainsWhyATransferCannotWork() = chain {
        val me = evm(wallet())
        val friend = evm(wallet())
        suspend fun problem(token: Boolean, amount: BigInteger?, to: Address = friend): TransferException.Problem {
            val all = Balances(rpc).read(me, emptyList())
            return runCatching { Transfers(rpc).prepare(me, to, all[if (token) 1 else 0], all[0], amount) }.exceptionOrNull().let { (it as TransferException).problem }
        }
        fund(me, BigInteger.ZERO, 5_000_000)
        assertEquals(TransferException.Problem.GAS, problem(true, null))
        assertEquals(TransferException.Problem.TOKEN_CONTRACT, problem(true, null, contract))
        assertEquals(TransferException.Problem.BALANCE, problem(true, BigInteger.valueOf(5_000_001)))
        assertEquals(TransferException.Problem.AMOUNT, problem(true, BigInteger.ZERO))
        fund(me, ETH, 5_000_000)
        assertEquals(TransferException.Problem.GAS, problem(false, ETH))
        // The balance disappears between reading and estimating.
        val all = Balances(rpc).read(me, emptyList())
        fund(me, ETH, 0)
        assertEquals(TransferException.Problem.REJECTED, runCatching { Transfers(rpc).prepare(me, friend, all[1], all[0], null) }.exceptionOrNull().let { (it as TransferException).problem })
    }

    @Test fun comparesNamesOfTokensByHowTheyLook() {
        val file = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/look-alikes.json").readText()).jsonObject
        val network = Networks.byId(file.getValue("network").jsonPrimitive.content)!!
        fun names(key: String) = file.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(emptyList<String>(), names("imitations").filterNot { imitates(network, it) })
        assertEquals(emptyList<String>(), names("others").filter { imitates(network, it) })
    }

    @Test fun looksUpTokens() = chain {
        assertEquals(FoundToken.Warning.KNOWN, Balances(rpc).lookup(contract)!!.warning)
        assertNull(Balances(rpc).lookup(evm(wallet())))
        val fake = evmAddress("0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed")
        set("anvil_setCode", fake.text, File(System.getProperty("kuncira.shared"), "../web/e2e/fixtures/weth9.hex").readText().trim())
        for ((i, v) in listOf(text("Free\u202EMoney"), text("USD₮"), word(BigInteger.valueOf(6))).withIndex()) set("anvil_setStorageAt", fake.text, word(BigInteger.valueOf(i.toLong())), v)
        val found = Balances(rpc).lookup(fake)!!
        assertEquals(FoundToken.Warning.IMPOSTOR, found.warning)
        assertEquals("FreeMoney", found.token.name)
    }

    @Test fun doesNotTrustServers() = chain {
        val phrase = wallet()
        val me = evm(phrase)
        var answer: (String) -> String? = { null }
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body!!.utf8()
                    return MockResponse(body = answer(body) ?: runBlocking { Http().post(url, body) })
                }
            }
            start()
        }
        val bad = Rpc(base, server.url("/").toString())
        fun result(value: String) = """{"jsonrpc":"2.0","id":1,"result":$value}"""
        answer = { if ("eth_chainId" in it) result("\"0x1\"") else null }
        assertTrue(runCatching { Balances(bad).read(me, emptyList()) }.exceptionOrNull() is WrongNetworkException)
        for (nonsense in listOf("\"0x\"", "\"0x20\"", "null", "7", "\"0x${"ff".repeat(200)}\"")) {
            answer = { if ("eth_call" in it) result(nonsense) else null }
            assertTrue(nonsense, runCatching { Balances(bad).read(me, emptyList()) }.exceptionOrNull() is java.io.IOException)
        }
        fund(me, ETH)
        answer = { if ("eth_estimateGas" in it) result("\"0x895440\"") else null }
        val all = Balances(bad).read(me, emptyList())
        assertEquals(TransferException.Problem.REJECTED, runCatching { Transfers(bad).prepare(me, contract, all[0], all[0], BigInteger.ONE) }.exceptionOrNull().let { (it as TransferException).problem })
        // A server that refuses for its own reasons is skipped.
        answer = { if ("eth_chainId" in it) null else """{"jsonrpc":"2.0","id":1,"error":{"code":-32000,"message":"Archive requests require a personal token"}}""" }
        val both = Rpc(base.copy(rpc = listOf(server.url("/").toString(), url)))
        assertEquals(ETH, Balances(both).read(me, emptyList()).first().balance)
        val poor = wallet()
        val spent = evm(poor).let { Keys.sign(poor, 0, it, Transaction(8453, 0, BigInteger.ONE, ETH, BigInteger.valueOf(21_000), me, BigInteger.ONE).unsigned()) }
        assertTrue(runCatching { Transfers(rpc).broadcast(spent.text) }.exceptionOrNull() is RefusedException)
        assertTrue(runCatching { Transfers(both).broadcast(spent.text) }.exceptionOrNull() is java.io.IOException) // only one of the two looked at it
        server.close()
    }

    /** Two servers. A rule gives the answer to a method as JSON, or null when the server does not answer. */
    private fun <T> servers(vararg rules: (String) -> String?, use: suspend (Transfers) -> T): T {
        val running = rules.map { rule -> MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val method = Regex("\"method\":\"(\\w+)\"").find(request.body!!.utf8())!!.groupValues[1]
                    val answer = if (method == "eth_chainId") "\"result\":\"0x2105\"" else rule(method)
                    return if (answer == null) MockResponse(code = 503) else MockResponse(body = "{\"jsonrpc\":\"2.0\",\"id\":1,$answer}")
                }
            }
            start()
        } }
        try { return runBlocking { use(Transfers(Rpc(base.copy(rpc = running.map { it.url("/").toString() })))) } } finally { running.forEach { it.close() } }
    }
    private val nothing = "\"result\":null"
    private fun error(text: String) = "\"error\":{\"code\":-32000,\"message\":\"$text\"}"
    private fun sends(answer: String?, known: String? = nothing): (String) -> String? = { when (it) { "eth_sendRawTransaction" -> answer; "eth_getTransactionByHash" -> known; else -> nothing } }

    @Test fun callsATransferRefusedOnlyWhenEveryServerRefusesIt() {
        val (yes, poor, used) = listOf("\"result\":\"0x1\"", error("insufficient funds for gas * price + value"), error("nonce too low"))
        fun send(vararg rules: (String) -> String?) = servers(*rules) { try { it.broadcast("0x1234"); "sent" } catch (_: RefusedException) { "refused" } catch (_: java.io.IOException) { "unsure" } }
        assertEquals("sent", send(sends(yes), sends(poor)))
        assertEquals("sent", send(sends(poor), sends(error("already known"))))
        assertEquals("refused", send(sends(poor), sends(poor)))
        assertEquals("unsure", send(sends(null), sends(poor))) // it may have arrived
        assertEquals("unsure", send(sends(null), sends(error("Request exceeds defined limit."))))
        assertEquals("unsure", send(sends(error("screening unavailable")), sends(poor)))
        assertEquals("refused", send(sends(used), sends(used)))
        assertEquals("sent", send(sends(used), sends(used, yes))) // it was faster than the answer
    }

    @Test fun givesUpOnATransferThatNoServerKnows() {
        fun after(minutes: Int, vararg rules: (String) -> String?) = servers(*rules) { it.outcome("0x12", System.currentTimeMillis() - minutes * 60_000L) }
        val lost = Outcome.Done(false, BigInteger.ZERO)
        assertEquals(Outcome.Pending, after(59, sends(null), sends(null)))
        assertEquals(lost, after(61, sends(null), sends(null)))
        assertEquals(Outcome.Pending, after(61, sends(null), sends(null, "\"result\":{}")))
        assertEquals(Outcome.Pending, after(61, sends(null), sends(null, null)))
    }

    @Test fun acceptsOnlySafeServerAddresses() {
        assertEquals("https://rpc.example.org/key", checkRpcUrl(" https://rpc.example.org/key "))
        assertEquals("http://localhost:8545/", checkRpcUrl("http://localhost:8545"))
        for (bad in listOf("http://rpc.example.org", "ws://localhost:1", "javascript:alert(1)", "rpc.example.org", "")) assertNull(bad, checkRpcUrl(bad))
    }

    @Test fun refusesToSignAnythingButATransfer() {
        val approve = "0x095ea7b3".hexToBytes() + Abi.word(contract) + BigInteger.TEN.toWord()
        val tx = Transaction(8453, 0, BigInteger.ONE, BigInteger.ONE, BigInteger.valueOf(60_000), contract, BigInteger.ZERO, Bytes(approve))
        val phrase = wallet()
        assertThrows(IllegalArgumentException::class.java) { Keys.sign(phrase, 0, evm(phrase), tx.unsigned()) }
        assertThrows(IllegalArgumentException::class.java) { Keys.sign(phrase, 0, evm(phrase), tx.copy(data = Erc20.transfer(contract, BigInteger.ONE), value = BigInteger.ONE).unsigned()) }
        // The address on the screen must be the one that signs.
        assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, evm(phrase), tx.copy(data = Bytes.EMPTY).unsigned()) }
        assertFalse(Transaction.parse(tx.unsigned()).data == Bytes.EMPTY)
    }
}
