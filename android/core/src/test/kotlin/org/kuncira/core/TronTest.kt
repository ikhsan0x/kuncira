package org.kuncira.core

import java.io.File
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.tron.TronTransaction
import org.kuncira.core.tron.checkTron
import org.kuncira.core.tron.core
import org.kuncira.core.tron.readTronRows
import org.kuncira.core.tron.tronAddress
import org.kuncira.core.tron.tronAddressOf

private val file = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/tron.json").readText()).jsonObject
private fun tron(text: String) = checkTron(text).orNull!!

/** The same cases as web/tests/tron.test.ts, on the same shared vectors. */
class TronTest {
    private val network = Networks.byId("tron")!!
    private val usdt = network.tokens.first()
    private val me = tron(file.list("accounts")[0].list("accounts")[0].str("address"))
    private val friend = tron(file.list("accounts")[1].list("accounts")[0].str("address"))
    private val block = file.getValue("block").jsonObject
    private val trx = BigInteger.valueOf(1_000_000)
    private fun trx(n: Long) = trx * BigInteger.valueOf(n)

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val phrase = v.str("mnemonic").split(" ")
            val all = Keys.addresses(phrase, 10)
            for (a in v.list("accounts")) {
                assertEquals(a.str("address"), all[a.getValue("index").jsonPrimitive.int].getValue(Family.TRON).text)
                assertEquals(a.str("address"), Secp256k1Key(a.str("privateKey").hexToBytes()).use { tronAddressOf(it.publicKey).text })
            }
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) {
            assertEquals(v.str("address"), checkTron(" ${v.str("input")}\n").orNull?.text)
            assertEquals(v.str("evm"), tron(v.str("address")).core.toHex())
            assertEquals(v.str("address"), tronAddress(v.str("evm").hexToBytes()).text)
        }
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (checkTron(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        assertEquals(me, network.scan("tron:${me.text}?amount=5").orNull)
        assertEquals("EVM", network.otherKind("0x70997970C51812dc3A010C7d01b50e0d17dc79C8")?.label)
        assertEquals("TRON", Networks.byId("base")!!.otherKind(me.text)?.label)
        assertNull(network.otherKind(me.text))
    }

    @Test fun transactions() {
        val phrase = file.list("accounts")[0].str("mnemonic").split(" ")
        val hash = block.str("hash").hexToBytes()
        for (v in file.list("vectors")) {
            val t = v.getValue("transaction").jsonObject
            val transfer = Transfer(tron(t.str("to")), t.str("asset"), BigInteger(t.str("amount")))
            val tx = TronTransaction(hash.copyOfRange(6, 8), hash.copyOfRange(8, 16), t.str("expiration").toLong(), t.str("timestamp").toLong(), t.str("feeLimit").toLong(), tron(t.str("owner")), transfer)
            assertEquals(v.str("name"), v.str("unsigned"), tx.unsigned().toHex())
            assertEquals(v.str("name"), transfer, TronTransaction.parse(tx.unsigned()).transfer)
            val signed = Keys.sign(phrase, 0, me, tx.unsigned())
            assertEquals(v.str("name"), v.str("hash"), signed.hash)
            assertEquals(v.str("name"), Protobuf.write(1 to tx.unsigned(), 2 to v.str("signature").hexToBytes()).toHex().drop(2), signed.text)
        }
        assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, me, file.list("vectors")[0].str("unsigned").hexToBytes()) }
        assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 0, friend, file.list("vectors")[0].str("unsigned").hexToBytes()) }
    }

    @Test fun refusesAnythingButAPlainTransfer() {
        val plain = file.list("vectors")[0].str("unsigned")
        val token = file.list("vectors").first { it.str("name") == "USDT transfer" }.str("unsigned")
        assertArrayEquals(plain.hexToBytes(), TronTransaction.parse(plain.hexToBytes()).unsigned())
        val raw = Protobuf.Message(plain.hexToBytes())
        val noted = Protobuf.write(1 to raw.bytes(1), 4 to raw.bytes(4), 8 to raw.long(8), 10 to byteArrayOf(1), 11 to raw.bytes(11), 14 to raw.long(14)).toHex()
        for (bad in listOf(noted, plain + "00", plain.dropLast(2), plain + plain.drop(2), plain.replace("5472616e73666572", "5472616e73666573"), token.replace("a9059cbb", "095ea7b3"), "0x"))
            assertThrows(bad, IllegalArgumentException::class.java) { TronTransaction.parse(bad.hexToBytes()) }
    }

    // --- a node that answers from a table, where every answer can be changed to play a dishonest server ---

    private val servers = mutableListOf<MockWebServer>()
    @After fun stop() = servers.forEach { it.close() }
    private fun word(n: Long) = n.toString(16).padStart(64, '0')
    private fun node(vararg change: Pair<String, String>): Chain {
        val answers = mapOf(
            "/wallet/getblockbynum" to """{"blockID":"00000000000000001ebf88508a03865c71d452e25f4d51194196a1d22b6653dc"}""",
            "/wallet/getblock" to head(block.str("number").toLong(), 1797988212000),
            "/wallet/getaccountresource" to """{"freeNetLimit":600}""",
            "/wallet/getchainparameters" to """{"chainParameter":[{"key":"getEnergyFee","value":100},{"key":"getTransactionFee","value":1000},{"key":"getCreateAccountFee","value":100000},{"key":"getCreateNewAccountFeeInSystemContract","value":1000000}]}""",
            "/wallet/getaccount ${me.text}" to """{"address":"${me.text}","balance":100000000}""",
            "balanceOf(address)" to """{"result":{"result":true},"constant_result":["${word(250_000_000)}"],"energy_used":4000}""",
            "transfer(address,uint256)" to """{"result":{"result":true},"constant_result":["${word(0)}"],"energy_used":64285}""",
        ) + change
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = Json.parseToJsonElement(request.body?.utf8().orEmpty().ifEmpty { "{}" }).jsonObject
                    val path = request.url.encodedPath
                    val answer = answers[body["function_selector"]?.jsonPrimitive?.content.orEmpty()] ?: answers["$path ${body["address"]?.jsonPrimitive?.content}"] ?: answers[path] ?: "{}"
                    return if (answer.startsWith("429")) MockResponse(code = 429, body = answer.drop(3)) else MockResponse(body = answer)
                }
            }
            start()
        }
        servers += server
        return network.open(server.url("/").toString())
    }
    private fun head(number: Long, time: Long) = """{"blockID":"${block.str("hash")}","block_header":{"raw_data":{"number":$number,"timestamp":$time}}}"""
    private fun coin(balance: BigInteger, token: Token? = null) = Holding(network, token, balance, null)
    private suspend fun Chain.prepare(amount: BigInteger? = trx(5), to: Address = friend, holding: Holding = coin(trx(100)), native: Holding = coin(trx(100))) = prepare(me, to, holding, native, amount)
    private suspend fun problem(block: suspend () -> Any): String = try { "none: ${block()}" } catch (e: TransferException) { e.problem.name } catch (e: IOException) { e.message.orEmpty() }

    @Test fun readsBalancesAndNeverTakesALimitForAnEmptyAccount() = runBlocking {
        assertEquals(listOf(trx(100), trx(250)), node().holdings(me, emptyList()).map { it.balance })
        assertEquals(listOf(BigInteger.ZERO, trx(250)), node().holdings(friend, emptyList()).map { it.balance })
        suspend fun read(vararg change: Pair<String, String>) = problem { node(*change).holdings(me, emptyList()) }
        assertEquals("HTTP 429", read("/wallet/getaccount ${me.text}" to "429{}"))
        assertTrue("another account" in read("/wallet/getaccount ${me.text}" to """{"address":"${friend.text}","balance":7}"""))
        assertTrue("whole number" in read("/wallet/getaccount ${me.text}" to """{"address":"${me.text}","balance":1.5}"""))
        assertTrue("USDT could not" in read("balanceOf(address)" to """{"result":{"code":"SERVER_BUSY"}}"""))
        assertTrue("Not TRON" in read("/wallet/getblockbynum" to """{"blockID":"0000000000000000d698d4192c56cb6be724a558448e2684802de4d6cd8690dc"}"""))
    }

    @Test fun countsWhatATransferCosts() = runBlocking {
        val active = "/wallet/getaccount ${friend.text}" to """{"address":"${friend.text}"}"""
        suspend fun fee(vararg change: Pair<String, String>, token: Boolean = false) = node(*change).prepare(holding = if (token) coin(trx(250), usdt) else coin(trx(100))).let { it.maxFee.toLong() to it.notes.firstOrNull() }
        assertEquals(1_100_000L to Prepared.Note.ACTIVATION, fee())
        assertEquals(0L to null, fee(active))
        assertTrue(fee(active, "/wallet/getaccountresource" to """{"freeNetLimit":600,"freeNetUsed":500}""").first > 260_000)
        assertEquals(64_285L * 11 / 10 * 100 to null, fee(token = true))
        assertEquals(0L, fee("/wallet/getaccountresource" to """{"freeNetLimit":600,"EnergyLimit":90000}""", token = true).first)
        assertEquals(Prepared.Note.FIRST_TOKEN, fee("balanceOf(address)" to """{"result":{"result":true},"constant_result":["${word(0)}"],"energy_used":4000}""", token = true).second)
        val everything = node().prepare(amount = null)
        assertEquals(trx(100), everything.transfer.amount + everything.maxFee)
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        val token = coin(trx(250), usdt)
        assertEquals("SELF", problem { node().prepare(to = me) })
        assertEquals("TOKEN_CONTRACT", problem { node().prepare(to = tron(usdt.address), holding = token) })
        assertEquals("CONTRACT", problem { node("/wallet/getaccount ${friend.text}" to """{"address":"${friend.text}","type":"Contract"}""").prepare() })
        assertEquals("BALANCE", problem { node().prepare(trx(101)) })
        assertEquals("GAS", problem { node().prepare(trx(99)) }) // activating the address costs more than what is left
        assertEquals("GAS", problem { node().prepare(holding = token, native = coin(trx)) })
        assertEquals("REJECTED", problem { node("transfer(address,uint256)" to """{"result":{"result":true,"message":"REVERT opcode executed"},"constant_result":[""],"energy_used":5}""").prepare(holding = token) })
        assertEquals("REJECTED", problem { node("transfer(address,uint256)" to """{"result":{"result":true},"constant_result":["00"],"energy_used":90000000}""").prepare(holding = token) })
        assertTrue("makes no sense" in problem { node("/wallet/getblock" to head(5, 1)).prepare() })
    }

    @Test fun takesTheEndOfATransactionFromItsBytes() = runBlocking {
        val ahead = System.currentTimeMillis() + 5 * 3_600_000
        val prepared = node("/wallet/getblock" to head(block.str("number").toLong(), ahead)).prepare()
        assertEquals(ahead + 600_000, prepared.expires)
        assertTrue(prepared.stale!! <= System.currentTimeMillis() + 600_000)
        assertEquals(Outcome.Pending, node("/wallet/getblock" to head(1, ahead * 2)).outcome(file.list("vectors")[0].str("hash"), expires = prepared.expires))
    }

    @Test fun knowsARefusalAndFollowsATransaction() = runBlocking {
        suspend fun send(answer: String) = try { node("/wallet/broadcasthex" to answer).broadcast(Signed("00", "")); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" }
        assertEquals("sent", send("""{"result":true,"code":"SUCCESS"}"""))
        assertEquals("sent", send("""{"code":"DUP_TRANSACTION_ERROR"}"""))
        assertEquals("refused", send("""{"code":"CONTRACT_VALIDATE_ERROR","message":"6e6f"}"""))
        assertEquals("unsure", send("""{"code":"SERVER_BUSY"}"""))
        assertEquals("unsure", send("""{"Error":"limit"}"""))
        val hash = file.list("vectors")[0].str("hash")
        val now = System.currentTimeMillis()
        suspend fun look(answer: String, expires: Long? = null, time: Long = now) = node("/wallet/gettransactioninfobyid" to answer, "/wallet/getblock" to head(1, time)).outcome(hash, expires = expires)
        assertEquals(Outcome.Done(true, BigInteger.valueOf(345_000)), look("""{"id":"$hash","fee":345000,"receipt":{"result":"SUCCESS"}}"""))
        assertEquals(Outcome.Done(true, BigInteger.ZERO), look("""{"id":"$hash","receipt":{"net_usage":265}}"""))
        assertEquals(Outcome.Done(false, BigInteger.valueOf(9)), look("""{"id":"$hash","fee":9,"result":"FAILED","receipt":{"result":"OUT_OF_ENERGY"}}"""))
        assertEquals(Outcome.Pending, look("{}"))
        assertEquals(Outcome.Done(false, BigInteger.ZERO), look("{}", now - 3_600_000))
        assertEquals(Outcome.Pending, look("{}", now - 3_600_000, now - 3_600_000)) // this node is far behind
        assertEquals(Outcome.Pending, look("{}", now - 60_000))
    }

    @Test fun readsTheDetailsOfATransfer() = runBlocking {
        val hash = file.list("vectors")[0].str("hash")
        suspend fun look(vararg change: Pair<String, String>) = node(*change).details(hash, 0, me)
        val known = "/wallet/gettransactionbyid" to """{"txID":"$hash","raw_data":{"fee_limit":14331700}}"""
        assertNull(look())
        assertEquals(listOf(Detail(Detail.Name.FEE_LIMIT, BigInteger.valueOf(14_331_700))), look(known)!!.also { assertFalse(it.recorded) }.list)
        val details = look(known, "/wallet/getblock" to head(110, 1797988212000), "/wallet/gettransactioninfobyid" to """{"id":"$hash","blockNumber":100,"blockTimeStamp":1797988200000,"receipt":{"energy_usage_total":64285,"energy_fee":6428500,"net_usage":345}}""")!!
        assertEquals(true to 1797988200000, details.recorded to details.time)
        assertEquals(listOf(100L, 11L, 64_285L, 6_428_500L, 345L, 14_331_700L), details.list.map { it.value.toLong() })
    }

    @Test fun keepsKnownCoinsAndHidesFakesAndTinyAmounts() {
        fun row(amount: Long, from: Address = friend, to: Address = me, ret: String = "SUCCESS", type: String = "TransferContract") = Json.parseToJsonElement("""{"txID":"${"ab".repeat(32)}","block_timestamp":1797716265000,"ret":[{"contractRet":"$ret"}],
            "raw_data":{"contract":[{"type":"$type","parameter":{"value":{"amount":$amount,"owner_address":"41${from.core.toHex().drop(2)}","to_address":"41${to.core.toHex().drop(2)}"}}}]}}""").jsonObject
        fun token(value: String, address: String = usdt.address, type: String = "Transfer") = buildJsonObject {
            put("transaction_id", "cd".repeat(32)); put("block_timestamp", 1797938844000); put("from", friend.text); put("to", me.text); put("type", type); put("value", value)
            put("token_info", JsonObject(mapOf("address" to JsonPrimitive(address), "symbol" to JsonPrimitive("USDT"), "decimals" to JsonPrimitive(2))))
        }
        val page = readTronRows(network, me, listOf(row(5_000_000), row(5), row(1_000_000, me, friend, "OUT_OF_ENERGY"), JsonObject(emptyMap()), row(1, type = "TriggerSmartContract")), listOf(token("480000"), token("1"), token("900000", friend.text), token("5", type = "Approval"), token("-5")), emptyList())
        assertEquals(listOf("IN TRX 6 5000000 SUCCESS", "OUT TRX 6 1000000 FAILED", "IN USDT 6 480000 SUCCESS"), page.items.map { "${it.direction} ${it.symbol} ${it.decimals} ${it.amount} ${it.status}" })
        assertEquals(3, page.hidden)
    }

    /** Real transfers on a private TRON network. Runs only with KUNCIRA_TRON_NODE, see docs/tron-node.md. */
    @Test fun privateNetwork() = runBlocking {
        val url = System.getProperty("kuncira.tron.node").orEmpty()
        assumeTrue("no private TRON network", url.isNotEmpty())
        val secret = System.getProperty("kuncira.tron.key").hexToBytes()
        val genesis = Json.parseToJsonElement(Http().post("$url/wallet/getblockbynum", """{"num":0}""")).jsonObject.str("blockID")
        val network = network.copy(id = "private", chainId = genesis.takeLast(8).toLong(16), rpc = listOf(url), history = emptyList(), tokens = listOf(usdt.copy(address = System.getProperty("kuncira.tron.token"))))
        val chain = network.open()
        val phrase = Phrase.create(12)
        val (mine, other, third) = Keys.addresses(phrase, 3).map { it.getValue(Family.TRON) }
        val bank = Secp256k1Key(secret.copyOf()).use { tronAddressOf(it.publicKey) }
        suspend fun send(from: Address, to: Address, token: Boolean, amount: BigInteger?): Triple<Outcome.Done, BigInteger, Prepared.Note?> {
            val (native, coins) = chain.holdings(from, emptyList())
            val prepared = chain.prepare(from, to, if (token) coins else native, native, amount)
            val signed = if (from == mine) Keys.sign(phrase, 0, mine, prepared.unsigned) else {
                val id = TronTransaction.id(prepared.unsigned)
                Signed(Secp256k1Key(secret.copyOf()).use { TronTransaction.signed(prepared.unsigned, it.sign(id)) }.toHex().drop(2), id.toHex().drop(2))
            }
            repeat(2) { chain.broadcast(signed) } // sending the same transaction twice does no harm
            var outcome = chain.outcome(signed.hash)
            while (outcome == Outcome.Pending) { delay(700); outcome = chain.outcome(signed.hash) }
            val done = outcome as Outcome.Done
            assertEquals("the network took exactly what it reports", native.balance - done.fee - if (token) BigInteger.ZERO else prepared.transfer.amount, chain.holdings(from, emptyList())[0].balance)
            assertTrue(done.success); assertTrue(done.fee <= prepared.maxFee)
            return Triple(done, prepared.maxFee, prepared.notes.firstOrNull())
        }
        val activation = Triple(Outcome.Done(true, BigInteger.valueOf(1_100_000)), BigInteger.valueOf(1_100_000), Prepared.Note.ACTIVATION)
        assertEquals(activation, send(bank, mine, false, trx(100)))
        send(bank, mine, true, trx(250))
        assertEquals(listOf(trx(100), trx(250)), chain.holdings(mine, emptyList()).map { it.balance })
        assertEquals(FoundToken.Warning.KNOWN, chain.lookup(tron(network.tokens[0].address))!!.warning)
        assertNull(chain.lookup(mine))
        assertEquals(activation, send(mine, other, false, trx(5)))
        assertEquals(Prepared.Note.FIRST_TOKEN, send(mine, other, true, trx(100)).third)
        send(mine, third, true, null)
        send(mine, other, false, null)
        assertEquals(listOf(BigInteger.ZERO, BigInteger.ZERO), chain.holdings(mine, emptyList()).map { it.balance })
        assertEquals(listOf(BigInteger.ZERO, trx(150)), chain.holdings(third, emptyList()).map { it.balance })
    }
}
