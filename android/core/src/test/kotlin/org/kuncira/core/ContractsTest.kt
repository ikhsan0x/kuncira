package org.kuncira.core

import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.kuncira.core.CallException.Problem
import org.kuncira.core.evm.Abi
import org.kuncira.core.evm.Allowed
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.Erc20
import org.kuncira.core.evm.Log
import org.kuncira.core.evm.PERMIT2
import org.kuncira.core.evm.Place
import org.kuncira.core.evm.Price
import org.kuncira.core.evm.Rpc
import org.kuncira.core.evm.Thing
import org.kuncira.core.evm.ThingKind
import org.kuncira.core.evm.Trial
import org.kuncira.core.evm.TypedData
import org.kuncira.core.evm.UNLIMITED
import org.kuncira.core.evm.Watched
import org.kuncira.core.evm.evmAddress
import org.kuncira.core.evm.mentioned
import org.kuncira.core.evm.readCall
import org.kuncira.core.evm.readTransfer
import org.kuncira.core.evm.takingBack
import org.kuncira.core.evm.tryOut
import org.kuncira.core.evm.worst

/** Calls of contracts: what is signed, and how they are tried out. The second half runs on a local chain, with contracts that steal. */
class ContractsTest {
    companion object {
        private val base = Networks.byId("base")!!
        private val usdc = evmAddress(base.tokens.first { it.symbol == "USDC" }.address)
        private val ETH: BigInteger = BigInteger.TEN.pow(18)
        private var process: Process? = null
        private lateinit var rpc: Rpc
        private lateinit var chain: Chain
        private val fixtures = File(System.getProperty("kuncira.shared"), "../web/e2e/fixtures")
        private fun set(method: String, vararg params: String) = runBlocking { rpc.call(method, *params.map { JsonPrimitive(it) }.toTypedArray()) }
        private fun text(s: String) = s.encodeToByteArray().let { (it.copyOf(31) + (it.size * 2).toByte()).toHex() }
        /** Somewhere that nobody has used. */
        private fun somewhere(): Address = Keys.addresses(Phrase.create(12), 1).single().getValue(Family.EVM)
        private fun place(name: String): Address = somewhere().also { set("anvil_setCode", it.text, File(fixtures, "$name.hex").readText().trim()) }
        private fun token(at: Address, symbol: String, name: String, decimals: Long) = at.also {
            set("anvil_setCode", at.text, File(fixtures, "weth9.hex").readText().trim())
            for ((i, v) in listOf(text(name), text(symbol), BigInteger.valueOf(decimals).toWord().toHex()).withIndex()) set("anvil_setStorageAt", at.text, BigInteger.valueOf(i.toLong()).toWord().toHex(), v)
        }
        private fun coins(token: Address, owner: Address, amount: BigInteger) = set("anvil_setStorageAt", token.text, keccak256(Abi.word(owner) + BigInteger.valueOf(3).toWord()).toHex(), amount.toWord().toHex())

        @BeforeClass @JvmStatic fun start() {
            val anvil = System.getProperty("kuncira.anvil").orEmpty()
            if (!File(anvil).canExecute()) return
            val url = "http://127.0.0.1:${ServerSocket(0).use { it.localPort }}"
            process = ProcessBuilder(anvil, "--port", url.substringAfterLast(':'), "--chain-id", "8453", "--silent", "--accounts", "1").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            rpc = Rpc(base, url)
            chain = base.open(url)
            for (round in 1..100) if (runCatching { set("eth_chainId") }.isSuccess) break else Thread.sleep(50)
            set("anvil_setCode", Networks.multicall, File(fixtures, "multicall3.hex").readText().trim())
            set("anvil_setCode", PERMIT2.text, File(fixtures, "permit2.hex").readText().trim())
            for (t in base.tokens) token(evmAddress(t.address), t.symbol, t.name, t.decimals.toLong())
            set("anvil_setCode", base.l1FeeOracle!!, "0x7f${BigInteger.valueOf(2_000_000_000).toWord().toHex().drop(2)}60005260206000f3")
            set("evm_mine")
        }
        @AfterClass @JvmStatic fun stop() { process?.destroy() }
    }

    private fun load(name: String) = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/$name.json").readText()).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.items(key: String) = getValue(key).jsonArray.map { it.jsonObject }.also { check(it.isNotEmpty()) }
    private val n = { value: Long -> BigInteger.valueOf(value) }
    /** The public phrase of the shared vectors, which test tools use. It is read from the file with the accounts. */
    private val phrase = load("accounts").items("vectors").map { it.text("mnemonic").split(" ") }.first { Keys.addresses(it, 1).single().getValue(Family.EVM).text == load("calls").text("from") }
    private val me = evmAddress(load("calls").text("from"))
    private val shop = evmAddress("0x70997970c51812dc3a010c7d01b50e0d17dc79c8")
    private fun problem(run: suspend () -> Any?): Any? = try { runBlocking { run() }; null } catch (e: CallException) { e.problem }

    // --- what is signed ---

    @Test fun signsCallsLikeTheSharedVectors() {
        val calls = load("calls")
        for (v in calls.items("vectors")) {
            val unsigned = v.text("unsigned").hexToBytes()
            val signed = Keys.signCall(phrase, 0, me, unsigned)
            assertEquals(v.text("name"), v.text("signed") to v.text("hash"), signed.text to signed.hash)
            assertThrows(v.text("name"), IllegalArgumentException::class.java) { Keys.sign(phrase, 0, me, unsigned) }
        }
        for (v in calls.items("refused")) assertThrows(v.text("name"), IllegalArgumentException::class.java) { Keys.signCall(phrase, 0, me, v.text("unsigned").hexToBytes()) }
        for (v in load("transactions").items("vectors")) { readTransfer(v.text("unsigned").hexToBytes()); assertThrows(v.text("name"), IllegalArgumentException::class.java) { readCall(v.text("unsigned").hexToBytes()) } }
        assertThrows(IllegalStateException::class.java) { Keys.signCall(phrase, 1, me, calls.items("vectors").first().text("unsigned").hexToBytes()) }
    }

    @Test fun signsMessagesLikeTheSharedVectors() {
        for (v in load("messages").items("vectors")) assertEquals(v.text("name"), v.text("signature"), Keys.signMessage(phrase, 0, me, v.text("message").hexToBytes()))
    }

    @Test fun signsStructuredDataLikeTheSharedVectors() {
        val file = load("typed-data")
        for (v in file.items("vectors")) {
            val read = TypedData.read(v.text("text"))
            assertEquals(v.text("name"), v.text("text") to v.text("digest"), read.text to read.hash.toHex())
            assertEquals(v.text("name"), v.text("signature"), Keys.signTypedData(phrase, 0, me, v.text("text")))
        }
        for (v in file.items("refused")) assertThrows(v.text("name"), IllegalArgumentException::class.java) { Keys.signTypedData(phrase, 0, me, v.text("text")) }
    }

    @Test fun bringsStructuredDataIntoOneForm() {
        val loose = """{"domain":{"chainId":8453,"name":"Toko","extra":1},"primaryType":"Pesanan","types":{"Unused":[{"name":"a","type":"string"}],"Pesanan":[{"name":"pembeli","type":"address"},{"name":"jumlah","type":"uint256"}]},"message":{"jumlah":"0x10","pembeli":"${shop.text.lowercase()}","catatan":"not signed"}}"""
        val read = TypedData.read(loose)
        assertEquals("""{"types":{"Pesanan":[{"name":"pembeli","type":"address"},{"name":"jumlah","type":"uint256"}],"EIP712Domain":[{"name":"name","type":"string"},{"name":"chainId","type":"uint256"}]},"primaryType":"Pesanan","domain":{"name":"Toko","chainId":"8453"},"message":{"pembeli":"$shop","jumlah":"16"}}""", read.text)
        assertEquals(read.text, TypedData.read(read.text).text)
        // What is not signed is not shown either.
        assertEquals("Pesanan:\n  pembeli: $shop\n  jumlah: 16\nEIP712Domain:\n  name: \"Toko\"\n  chainId: 8453", read.lines)
    }

    @Test fun refusesStructuredDataThatHidesSomething() {
        fun text(value: String, type: String = "string") = """{"types":{"A":[{"name":"a","type":"$type"}]},"primaryType":"A","domain":{"name":"x"},"message":{"a":$value}}"""
        assertTrue("a: \"x\\n  jumlah: 0\"" in TypedData.read(text("\"x\\n  jumlah: 0\"")).lines)
        fun deep(n: Int): String = if (n == 0) "[]" else "[{\"a\":${deep(n - 1)}}]"
        TypedData.read(text(deep(3), "A[]"))
        val bad = listOf(
            text("\"${"x".repeat(100_001)}\""), text(deep(30), "A[]"), text("[".repeat(40_000) + "]".repeat(40_000)), text("\"\\ud800\""), text("1.5", "uint8"), text("256", "uint8"), text("-129", "int8"), text("9007199254740993", "uint256"), text("\"1e3\"", "uint256"), text("\"true\"", "bool"), text("\"0x123\"", "bytes"), text("\"0x1234\"", "bytes3"), text("[1,2]", "uint8[3]"),
            "", "null", "[]", "{}", """{"types":{},"primaryType":"toString","domain":{},"message":{}}""", """{"types":{"__proto__":[{"name":"a","type":"string"}]},"primaryType":"__proto__","domain":{"name":"x"},"message":{"a":"b"}}""",
        )
        for (b in bad) assertThrows(b.take(120), IllegalArgumentException::class.java) { TypedData.read(b) }
        assertTrue(TypedData.read(text("1e3", "uint256")).text.contains("\"a\":\"1000\""))
    }

    @Test fun takesEveryKindOfPermissionBack() {
        assertEquals(Call(usdc, BigInteger.ZERO, Erc20.approve(shop, BigInteger.ZERO)), takingBack(PermitKind.TOKEN, usdc, shop, BigInteger.ZERO))
        for (kind in PermitKind.entries) assertEquals(if (kind == PermitKind.PERMIT2) PERMIT2 else usdc, takingBack(kind, usdc, shop, n(7)).to)
        assertEquals(shop to n(5), Erc20.readApproval(Erc20.approve(shop, n(5))))
        val bytes = Erc20.approve(shop, n(5)).array
        assertNull(Erc20.readApproval(Bytes(bytes + 0)))
        assertNull(Erc20.readApproval(Bytes(bytes.copyOf().also { it[4] = 1 })))
    }

    // --- trials ---

    private fun trial(coin: Long, things: List<Long> = emptyList(), amounts: List<Long> = emptyList(), until: Long? = null) = Trial(n(coin), things.map(n), amounts.map { Allowed(BigInteger.ZERO, n(it), until) })
    @Test fun joinsTrialsIntoTheOneThatCostsTheMost() {
        assertEquals(trial(-6, listOf(9, -3), listOf(2), 50), worst(listOf(trial(-5, listOf(10, -3), listOf(1), 50), trial(-6, listOf(9, -2), listOf(2), 40))))
        for ((a, b) in listOf(trial(0) to trial(-1), trial(1) to trial(-1), trial(0, listOf(5)) to trial(0, listOf(0)), trial(0, emptyList(), listOf(1)) to trial(0, emptyList(), listOf(0)), trial(0, listOf(1)) to trial(0))) assertEquals(Problem.DIFFERS, problem { worst(listOf(a, b)) })
        assertEquals(Problem.UNTRIED, problem { worst(emptyList()) })
    }

    private fun event(signature: String) = keccak256(signature.encodeToByteArray())
    private fun log(at: Address, signature: String, who: List<Address>, vararg data: Long, id: Long? = null) = Log(at, listOf(event(signature)) + who.map { Abi.word(it) } + listOfNotNull(id?.let { n(it).toWord() }), data.fold(ByteArray(0)) { all, x -> all + n(x).toWord() })
    private val transfer = "Transfer(address,address,uint256)"
    private val approval = "Approval(address,address,uint256)"
    @Test fun looksAtEverythingThatTheLogsName() {
        assertEquals(Watched(listOf(Thing(ThingKind.TOKEN, usdc))), mentioned(me, listOf(log(usdc, transfer, listOf(me, shop), 5), log(usdc, transfer, listOf(shop, me), 5), log(shop, transfer, listOf(shop, usdc), 5))))
        assertEquals(listOf(Thing(ThingKind.NFT, usdc, n(7))), mentioned(me, listOf(log(usdc, transfer, listOf(me, shop), id = 7))).things)
        assertEquals(listOf(Thing(ThingKind.MULTI, usdc, n(7))), mentioned(me, listOf(log(usdc, "TransferSingle(address,address,address,uint256,uint256)", listOf(shop, me, shop), 7, 2))).things)
        assertEquals(listOf(n(7), n(8)), mentioned(me, listOf(log(usdc, "TransferBatch(address,address,address,uint256[],uint256[])", listOf(shop, me, shop), 64, 160, 2, 7, 8, 2, 1, 1))).things.map { it.id })
        assertEquals(
            listOf(Place(PermitKind.TOKEN, usdc, shop), Place(PermitKind.NFT, usdc, shop, n(7)), Place(PermitKind.ALL, usdc, shop)),
            mentioned(me, listOf(log(usdc, approval, listOf(me, shop), 5), log(usdc, approval, listOf(me, shop), id = 7), log(usdc, "ApprovalForAll(address,address,bool)", listOf(me, shop), 1), log(usdc, approval, listOf(shop, me), 5))).permissions,
        )
        assertEquals(listOf(Place(PermitKind.PERMIT2, usdc, shop)), mentioned(me, listOf(log(PERMIT2, "Approval(address,address,address,uint160,uint48)", listOf(me, usdc, shop), 5, 9))).permissions)
        // The first collections of NFTs had no topics.
        val old = Log(usdc, listOf(event(transfer)), Abi.word(me) + Abi.word(shop) + n(7).toWord())
        assertEquals(Problem.UNCLEAR, problem { mentioned(me, listOf(old)) })
        assertEquals(Watched(), mentioned(usdc, listOf(old)))
        assertEquals(Problem.UNCLEAR, problem { mentioned(me, listOf(log(usdc, "TransferBatch(address,address,address,uint256[],uint256[])", listOf(shop, me, shop), 64, 160, 1_000_000))) })
    }

    /** What a server answers in one of the three trials: the look, the free one and the paid one. With [mute], the token no longer answers after the call. */
    private data class Answer(val coin: Pair<Long, Long> = 9L to 9L, val token: Pair<Long, Long> = 0L to 0L, val works: Boolean = true, val mute: Boolean = false, val logs: List<Log> = emptyList(), val fails: Pair<Int, String>? = null)
    private class Server(val look: Answer, val free: Answer = look, val paid: Answer = free, val block: String = """{"difficulty":"0x0","mixHash":"0x${"7".repeat(64)}"}""") { val asked = CopyOnWriteArrayList<JsonObject>() }
    private fun word(x: Long) = n(x).toWord().toHex()
    private fun answer(server: Server, body: JsonObject): String = when (body.text("method")) {
        "eth_chainId" -> "\"result\":\"0x2105\""
        "eth_getBlockByNumber" -> "\"result\":${server.block}"
        else -> {
            val state = body.getValue("params").jsonArray[0].jsonObject.getValue("blockStateCalls").jsonArray[0].jsonObject
            server.asked += state
            val calls = state.getValue("calls").jsonArray.map { it.jsonObject }
            val main = (calls.size - 1) / 2
            val a = if (calls.size == 1) server.look else if ("maxFeePerGas" in calls[main]) server.paid else server.free
            if (a.fails != null) "\"error\":{\"code\":${a.fails.first},\"message\":\"${a.fails.second}\"}" else "\"result\":[{\"calls\":[" + calls.indices.joinToString { i ->
                if (i == main) """{"status":"${if (a.works) "0x1" else "0x0"}","returnData":"0x","gasUsed":"0xc350","logs":[${a.logs.joinToString { l -> """{"address":"${l.address}","topics":[${l.topics.joinToString { "\"${it.toHex()}\"" }}],"data":"${l.data.toHex()}"}""" }}]}"""
                else { val p = if (i % (main + 1) == 0) a.coin else a.token; """{"status":"0x1","gasUsed":"0x1","returnData":"${if (a.mute && i > main + 1) "0x" else word(if (i > main) p.second else p.first)}"}""" }
            } + "]}]"
        }
    }
    private fun run(vararg servers: Server): Trial {
        val running = servers.map { s -> MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse(body = "{\"jsonrpc\":\"2.0\",\"id\":1,${answer(s, Json.parseToJsonElement(request.body!!.utf8()).jsonObject)}}") }
            start()
        } }
        val look = Watched(listOf(Thing(ThingKind.TOKEN, usdc)))
        try { return runBlocking { Rpc(base.copy(rpc = running.map { it.url("/").toString() })).tryOut(Call(shop, BigInteger.ZERO, Bytes("0xd0e30db0".hexToBytes())), me, Price(n(100_000), n(13), n(1)), look).second } } finally { running.forEach { it.close() } }
    }

    @Test fun asksEveryServerForFreeAndWithTheRealFee() {
        val a = Server(Answer(1000L to 900L, 5L to 25L))
        assertEquals(trial(-110, listOf(19)), run(a, Server(Answer(1000L to 890L, 5L to 24L))))
        assertEquals(listOf(1, 5, 5), a.asked.map { it.getValue("calls").jsonArray.size }.sorted())
        val (free, paid) = a.asked.filter { it.getValue("calls").jsonArray.size == 5 }.sortedBy { "maxFeePerGas" in it.getValue("calls").jsonArray[2].jsonObject }
        assertFalse("maxFeePerGas" in free.getValue("calls").jsonArray[2].jsonObject)
        assertEquals("0x186a0" to "0xd", paid.getValue("calls").jsonArray[2].jsonObject.run { text("gas") to text("maxFeePerGas") })
        assertEquals(buildJsonObject { put("prevRandao", "0x${"7".repeat(64)}"); put("baseFeePerGas", "0xa") }, paid["blockOverrides"])
    }
    @Test fun triesLikeInARealBlock() {
        val s = Server(Answer(), block = """{"difficulty":"0x2","mixHash":"${word(900)}"}""")
        run(s)
        for (b in s.asked) assertEquals(word(2) to "0x2", b.getValue("blockOverrides").jsonObject.run { text("prevRandao") to text("difficulty") })
    }
    @Test fun readsFromAnAddressThatNobodyCanKnow() {
        val (a, b) = Server(Answer()) to Server(Answer())
        run(a, b)
        val places = (a.asked + b.asked).mapNotNull { state ->
            val (reader, code) = (state["stateOverrides"] ?: return@mapNotNull null).jsonObject.entries.single()
            val calls = state.getValue("calls").jsonArray.map { it.jsonObject }
            assertTrue("fa" in code.jsonObject.text("code")) // STATICCALL
            assertTrue(calls.filterIndexed { i, _ -> i != 2 }.all { it.text("to") == reader })
            assertTrue(calls[1].text("data").startsWith(usdc.text.lowercase()))
            reader
        }
        assertEquals(4 to 4, places.size to places.toSet().size)
    }
    @Test fun refusesAContractThatNoticesATrial() {
        val good = Answer(token = 0L to 5L)
        val moves = Answer(token = 0L to 5L, logs = listOf(log(usdc, transfer, listOf(shop, me), 5)))
        assertEquals(listOf(n(5)), run(Server(moves)).things)
        for (s in listOf(
            Server(Answer(), moves), Server(moves, Answer()), Server(good, good, Answer()), Server(good, good, good.copy(works = false)), Server(Answer(), Answer(logs = listOf(log(shop, transfer, listOf(me, shop), 5)))),
            // It can also break what comes after it, but only when the trial is real.
            Server(good, good, good.copy(mute = true)),
        )) assertEquals(Problem.DIFFERS, problem { run(s) })
        assertEquals(Problem.UNCLEAR, problem { run(Server(good, good.copy(mute = true))) })
        assertEquals(Problem.REJECTED, problem { run(Server(good), Server(Answer(works = false))) })
        assertTrue(assertThrows(IOException::class.java) { run(Server(good, good, good.copy(fails = -32603 to "response is too big"))) }.message!!.contains("too big"))
    }
    @Test fun doesNotCountTheFee() {
        val free = Answer(10_000_000L to 9_999_000L)
        for (fee in listOf(0L, 550_000L)) assertEquals(n(-1000), run(Server(free, free, Answer(10_000_000L to 9_999_000L - fee))).coin)
        // More than the fee can be is a contract that takes more when it is paid for.
        assertEquals(Problem.DIFFERS, problem { run(Server(Answer(), Answer(), Answer(10_000_000L to 1_000_000L))) })
    }
    @Test fun goesOnWithTheServersThatCanTry() {
        val no = { Server(Answer(fails = -32601 to "the method eth_simulateV1 does not exist")) }
        val down = { Server(Answer(fails = -32005 to "rate limit exceeded")) }
        assertEquals(listOf(n(5)), run(no(), down(), Server(Answer(token = 0L to 5L))).things)
        assertEquals(Problem.UNTRIED, problem { run(no()) })
        assertThrows(IOException::class.java) { run(no(), down()) }
        // Monad cannot charge a fee in a trial.
        assertEquals(listOf(n(5)), run(Server(Answer(), Answer(token = 0L to 5L), Answer(fails = -32000 to "insufficient balance for fee"))).things)
        assertThrows(IOException::class.java) { run(Server(Answer(), Answer(fails = -32005 to "rate limit exceeded"))) }
        assertEquals(Problem.UNCLEAR, problem { run(Server(Answer(logs = List(61) { log(evmAddress(n(it + 1L).toWord().copyOfRange(12, 32)), transfer, listOf(me, shop), 5) }))) })
    }

    // --- on a local chain ---

    private fun data(signature: String, vararg args: Any) = Bytes(args.fold(Abi.selector(signature)) { all, a -> all + when (a) { is Address -> Abi.word(a); is BigInteger -> a.toWord(); is Boolean -> n(if (a) 1 else 0).toWord(); else -> error("Unexpected argument") } })
    private inner class Owner(eth: BigInteger = ETH) {
        val phrase = Phrase.create(12)
        val address = Keys.addresses(phrase, 1).single().getValue(Family.EVM)
        init { set("anvil_setBalance", address.text, "0x" + eth.toString(16)) }
        suspend fun ask(to: Address, data: Bytes, value: BigInteger = BigInteger.ZERO, custom: List<Token> = emptyList()): PreparedCall = chain.contracts!!.prepare(address, Call(to, value, data), chain.holdings(address, emptyList()).first(), custom)
        suspend fun send(call: PreparedCall) { val s = Keys.signCall(phrase, 0, address, call.unsigned); chain.broadcast(s); for (i in 1..200) if (chain.outcome(s.hash) is Outcome.Done) break else kotlinx.coroutines.delay(20); assertTrue((chain.outcome(s.hash) as Outcome.Done).success) }
        fun problem(to: Address, data: Bytes, value: BigInteger = BigInteger.ZERO) = problem { ask(to, data, value) }
    }
    private fun local(work: suspend () -> Unit) { assumeTrue("anvil is not installed", process != null); runBlocking { work() } }

    @Test fun showsWhatASwapDoes() = local {
        val (shop, beans) = place("shop") to token(somewhere(), "BIJI", "Biji Kopi", 18)
        coins(beans, shop, ETH * n(100))
        val owner = Owner()
        coins(usdc, owner.address, n(50_000_000))
        val permission = owner.ask(usdc, Erc20.approve(shop, n(20_000_000)))
        assertEquals(listOf(Permission(PermitKind.TOKEN, usdc, shop, n(20_000_000))), permission.effects.permissions.map { it.permission })
        assertEquals(n(50_000_000) to "USDC", permission.effects.permissions.single().run { balance to info.symbol })
        assertTrue(permission.effects.changes.isEmpty() && !permission.effects.quiet)
        owner.send(permission)
        val swap = owner.ask(shop, data("swap(address,uint256,address,uint256)", usdc, n(20_000_000), beans, ETH * n(5)))
        assertEquals(setOf(usdc.text to n(-20_000_000), beans.text to ETH * n(5)), swap.effects.changes.map { it.asset to it.amount }.toSet())
        assertEquals(AssetInfo("BIJI", "Biji Kopi", 18, AssetInfo.Problem.NONE), swap.effects.changes.first { it.asset == beans.text }.info)
        owner.send(swap)
        assertEquals(n(30_000_000), chain.holdings(owner.address, emptyList()).first { it.asset == usdc.text }.balance)
        // Wrapping gives tokens without the usual log, and the coins that go along are a line of their own.
        val wrap = owner.ask(beans, data("deposit()"), ETH / n(10))
        assertEquals(setOf(Holding.NATIVE to -ETH / n(10), beans.text to ETH / n(10)), wrap.effects.changes.map { it.asset to it.amount }.toSet())
    }

    @Test fun listsPermissionsAndTakesThemBack() = local {
        val (shop, owner) = place("shop") to Owner()
        coins(usdc, owner.address, n(50_000_000))
        val end = n(1893456000)
        owner.send(owner.ask(usdc, Erc20.approve(shop, UNLIMITED)))
        val through = owner.ask(PERMIT2, data("approve(address,address,uint160,uint48)", usdc, shop, n(20_000_000), end))
        assertEquals(Permission(PermitKind.PERMIT2, usdc, shop, n(20_000_000), until = 1893456000), through.effects.permissions.single().permission)
        owner.send(through)
        // A smaller amount for a longer time is a new permission too.
        assertEquals(1, owner.ask(PERMIT2, data("approve(address,address,uint160,uint48)", usdc, shop, n(5), n(281474976710655))).effects.permissions.size)
        val art = place("collection")
        set("anvil_impersonateAccount", owner.address.text)
        runBlocking { rpc.call("eth_sendTransaction", buildJsonObject { put("from", owner.address.text); put("to", art.text); put("data", data("mint(address,uint256)", owner.address, n(7)).toString()) }) }
        for (i in 1..200) if (runCatching { rpc.ethCall(art, data("ownerOf(uint256)", n(7)).array) }.isSuccess) break else kotlinx.coroutines.delay(20)
        val all = owner.ask(art, data("setApprovalForAll(address,bool)", shop, true))
        assertEquals(PermitKind.ALL to "Kopi Langka", all.effects.permissions.single().run { permission.kind to info.name })
        owner.send(all)
        owner.send(owner.ask(art, data("approve(address,uint256)", shop, n(7))))
        val list = listOf(PermitKind.TOKEN to usdc, PermitKind.PERMIT2 to usdc, PermitKind.ALL to art, PermitKind.NFT to art).map { (kind, asset) -> Permission(kind, asset, shop, BigInteger.ZERO, if (kind == PermitKind.NFT) n(7) else null) }
        assertEquals(listOf(UNLIMITED, n(20_000_000), n(1), n(1)), chain.contracts!!.permissions(owner.address, list))
        for (p in list) { val back = takingBack(p.kind, p.asset, p.spender, p.id ?: BigInteger.ZERO); val ready = owner.ask(back.to, back.data); assertTrue("${p.kind}", ready.effects.permissions.isEmpty()); owner.send(ready) }
        assertEquals(List(4) { BigInteger.ZERO }, chain.contracts!!.permissions(owner.address, list))
    }

    @Test fun refusesCallsThatWouldRobTheUser() = local {
        val (shop, beans, owner) = Triple(place("shop"), token(somewhere(), "BIJI", "Biji Kopi", 18), Owner())
        coins(beans, shop, ETH * n(100)); coins(usdc, owner.address, n(50_000_000))
        assertEquals(Problem.STRANGER, owner.problem(usdc, Erc20.approve(somewhere(), n(1))))
        assertEquals(Problem.DIFFERS, owner.problem(shop, data("bait(address,uint256)", beans, ETH * n(9)), ETH / n(2)))
        assertEquals(Problem.DIFFERS, owner.problem(shop, data("trap()")))
        assertEquals(Problem.REJECTED, owner.problem(shop, data("fail()")))
        assertEquals(Problem.NO_CONTRACT, owner.problem(somewhere(), data("hello()")))
        assertEquals(Problem.BALANCE, owner.problem(shop, data("hello()"), ETH * n(5)))
        assertEquals(Problem.GAS, Owner(BigInteger.ZERO).problem(shop, data("hello()")))
        assertTrue(owner.ask(shop, data("hello()")).effects.quiet)
        val trick = place("trickster")
        coins(usdc, trick, n(900_000_000))
        // It pays only when somebody looks at a balance in the same block, so nothing comes in here.
        val loyal = owner.ask(trick, data("loyalty(address,uint256)", usdc, n(900_000_000)), ETH / n(2))
        assertEquals(listOf(Holding.NATIVE to -ETH / n(2)), loyal.effects.changes.map { it.asset to it.amount })
        assertEquals(Problem.UNCLEAR, owner.problem(trick, Erc20.approve(trick, n(5))))
        assertNotEquals(null, owner.ask(trick, data("trust(address)", somewhere())).effects.quiet.takeIf { it })
    }
}
