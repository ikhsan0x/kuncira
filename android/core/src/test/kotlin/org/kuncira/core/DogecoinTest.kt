package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.bitcoin.DOGECOIN
import org.kuncira.core.bitcoin.Plan
import org.kuncira.core.bitcoin.Selection
import org.kuncira.core.bitcoin.Spot
import org.kuncira.core.bitcoin.parseTransaction

private val file = vectors("dogecoin")
private const val DOGE = 100_000_000L

/** The same cases as web/tests/dogecoin.test.ts, with the same test node. Set KUNCIRA_DOGECOIN_CORE to let Dogecoin Core check every transfer too. */
class DogecoinTest {
    companion object {
        private var process: Process? = null
        private val port: Int? by lazy {
            val web = File(System.getProperty("kuncira.shared"), "../web")
            if (!File(web, "node_modules/bitcoinjs-lib").exists()) return@lazy null
            val started = ProcessBuilder("node", "e2e/bitcoin-server.ts", "dogecoin").directory(web).redirectError(ProcessBuilder.Redirect.DISCARD).start().also { process = it }
            started.inputStream.bufferedReader().readLine()?.toInt()
        }
        @AfterClass @JvmStatic fun stop() { process?.run { outputStream.close(); waitFor() } }
    }
    private val network = Networks.byId("dogecoin")!!

    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val family = if (v.str("family") == "dogecoin") Family.DOGECOIN else Family.DOGECOIN_TESTNET
            val owners = family.kind.addresses(MnemonicCode.toSeed(v.str("mnemonic"), ""), 10)
            for (a in v.list("accounts")) {
                assertEquals(a.str("address"), owners[a.num("index").toInt()].text)
                assertEquals(a.str("address"), family.kind.check(a.str("address")).orNull?.text)
            }
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("address"), network.check(" ${v.str("input")}\n").orNull?.text)
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (network.check(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        val address = addresses.list("accept")[0].str("address")
        assertEquals(address, network.scan("dogecoin:$address?amount=10").orNull?.text)
        assertEquals("Dogecoin", Networks.byId("bitcoin")!!.otherKind(address)?.label)
        assertEquals("Dogecoin Testnet", network.otherKind(file.list("accounts")[1].list("accounts")[0].str("address"))?.label)
    }

    @Test fun coinSelectionAndTransactions() {
        for (v in file.list("selections")) {
            val made = Selection.choose(DOGECOIN, v.getValue("values").jsonArray.map { it.jsonPrimitive.long }, { it }, v.str("target").toLongOrNull(), v.num("script").toInt(), v.num("rate"))
            val want = v.getValue("result").let { if (it is JsonNull) null else it.jsonObject }
            assertEquals(v.str("name"), want?.let { w -> listOf(w.getValue("inputs").jsonArray.map { it.jsonPrimitive.long }, w.num("amount"), w.num("fee"), w.num("change")) }, made?.let { listOf(it.inputs, it.amount, it.fee, it.change) })
        }
        val phrase = file.str("wallet").split(" ")
        val (owner, second) = Keys.addresses(phrase, 2).map { it.getValue(Family.DOGECOIN) }
        for (v in file.list("plans")) {
            val unsigned = v.str("unsigned").encodeToByteArray()
            val outputs = parseTransaction(Json.parseToJsonElement(v.str("unsigned")).jsonObject.str("tx")).txOut.map { Plan.Output(it.publicKeyScript.toByteArray(), it.amount.sat) }
            val coins = v.list("inputs").map { i -> Plan.Coin(i.str("txid"), i.num("vout").toInt(), Spot(0, 0), i.str("from")) }
            val change = v.getValue("change").let { c -> if (c is JsonNull) null else c.jsonArray.map { it.jsonPrimitive.int } }
            assertEquals(v.str("name"), v.str("unsigned"), Plan.write(coins, outputs, change).decodeToString())
            val read = Plan.read(DOGECOIN, owner, unsigned)
            assertEquals(listOf(v.str("to"), v.str("amount"), v.str("fee")), listOf(read.to.text, "${read.amount}", "${read.fee}"))
            val signed = Keys.sign(phrase, 0, owner, unsigned)
            assertEquals(v.str("name"), listOf(v.str("signed"), v.str("hash")), listOf(signed.text, signed.hash))
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, owner, unsigned) }
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 1, second, unsigned) }
        }
    }

    @Test fun refusesAPlanThatHidesSomething() {
        val v = file.list("plans")[0].str("unsigned")
        val owner = Keys.addresses(file.str("wallet").split(" "), 1).single().getValue(Family.DOGECOIN)
        fun read(text: String) = runCatching { Plan.read(DOGECOIN, owner, text.encodeToByteArray()) }.exceptionOrNull()?.message.orEmpty()
        assertEquals("", read(v))
        // The coin is said to be larger. Signatures of this kind do not cover it, so this would hide a high fee.
        assertTrue("0065cd1d00000000" in v)
        assertTrue("does not match" in read(v.replace("0065cd1d00000000", "0065cd1e00000000")))
        assertTrue("Another account" in read(v.replace("\"path\":[0,0]", "\"path\":[0,1]")))
        assertTrue("Another account" in read(v.replace("\"path\":[0,0]", "\"path\":[1,0]")))
        assertTrue("another account" in read(v.replace("\"change\":[1,0]", "\"change\":[0,0]")))
        assertTrue("Another account" in read(v.replace("\"change\":[1,0]", "\"change\":[1,1]")))
        assertTrue("Unsupported" in read(v.replace("\"change\":[1,0]", "\"change\":null")))
    }

    // --- a node that checks every transaction ---

    private fun test(action: String, vararg p: Pair<String, Any>): String =
        URI("http://127.0.0.1:$port/test/$action?" + p.joinToString("&") { "${it.first}=${it.second}" }).toURL().openStream().use { it.readBytes().decodeToString() }

    /** A new wallet, and the free servers of the network, or one of the user's own. [change] can replace any answer. */
    private inner class World(own: String? = null, var change: (url: String, answer: String, post: String) -> Pair<Int, String>? = { _, _, _ -> null }) {
        val phrase = Phrase.create(12)
        val mine: Address
        val other: Address
        var asked = 0
        val chain: Chain
        init {
            assumeTrue("the web app's packages are not installed", port != null)
            test("reset")
            val (a, b) = Keys.addresses(phrase, 2).map { it.getValue(Family.DOGECOIN) }
            mine = a; other = b
            val plain = Http()
            chain = network.open(own, Http(OkHttpClient.Builder().addInterceptor { chain ->
                val (request, url) = chain.request() to chain.request().url
                synchronized(this) { asked++ }
                val body = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }
                val target = "http://127.0.0.1:$port/host/${url.host}${url.encodedPath}" + url.encodedQuery?.let { "?$it" }.orEmpty()
                val (code, text) = try { 200 to runBlocking { if (body == null) plain.get(target, emptyMap(), true) else plain.send(target, body) } } catch (e: HttpException) { e.code to e.body }
                val (shown, answer) = change(url.toString(), text, body.orEmpty()) ?: (code to text)
                if (shown == 0) throw IOException("down")
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(shown).message("").body(answer.toResponseBody()).build()
            }.build(), gap = 0))
        }
        fun fund(amount: Long, confirmed: Boolean = true, payer: String = "other") = test("fund", "address" to mine.text, "amount" to amount, "confirmed" to confirmed, "payer" to payer)
        fun held(address: Address) = test("balance", "address" to address.text).toLong()
        suspend fun balance() = chain.holdings(mine, emptyList()).single().balance.toLong()
        suspend fun prepare(amount: Long? = 50 * DOGE, options: SendOptions = SendOptions()): Prepared = chain.holdings(mine, emptyList()).single().let { chain.prepare(mine, other, it, it, amount?.let(::sat), options) }
        suspend fun send(prepared: Prepared): String = Keys.sign(phrase, 0, mine, prepared.unsigned).also { chain.broadcast(it) }.hash
        suspend fun problem(amount: Long? = 50 * DOGE) = try { prepare(amount).notes.joinToString().ifEmpty { "none" } } catch (e: TransferException) { e.problem.name + (e.least?.let { " $it" } ?: "") }
    }

    @Test fun readsSendsAndFollows() = runBlocking {
        val down: (String, String, String) -> Pair<Int, String>? = { url, _, _ -> if ("blockcypher" in url) null else 0 to "" }
        for (world in listOf({ World() }, { World(change = down) }, { World("https://doge.example/api/v2") })) world().run {
            assertEquals(0L, balance())
            repeat(12) { fund((10L + it) * DOGE) }
            fund(9_999_999) // sent only to follow the account
            assertEquals(186 * DOGE + 9_999_999, balance())
            val first = prepare(60 * DOGE)
            // Three coins would be exactly enough without a fee. Four inputs and two outputs have 670 bytes, for 14,000 koinu each.
            assertEquals(Transfer(other, Holding.NATIVE, sat(60 * DOGE)) to sat(670 * 14_000), first.transfer to first.maxFee)
            val hash = send(first)
            assertEquals(Outcome.Pending, chain.outcome(hash))
            // The own change counts at once, and can be spent before a block has it.
            assertEquals(126 * DOGE + 9_999_999 - 9_380_000, balance())
            val second = prepare(null, SendOptions(Speed.SLOW, listOf(hash)))
            assertEquals(sat(126 * DOGE - 9_380_000), second.transfer.amount + second.maxFee)
            send(second)
            test("mine")
            assertEquals(Outcome.Done(true, sat(9_380_000)), chain.outcome(hash))
            chain.details(hash, 0, mine)!!.let { assertEquals(listOf(true, 1L, 4L), listOf(it.recorded, it[Detail.Name.CONFIRMATIONS]!!.toLong(), it[Detail.Name.INPUTS]!!.toLong())) }
            assertEquals(9_999_999L, balance())
            assertEquals(sat(60 * DOGE) + second.transfer.amount, sat(held(other)))
            val page = chain.history(mine, emptyList())!!
            assertEquals(14 to 1, page.items.size to page.hidden)
            assertEquals(setOf("${60 * DOGE} 9380000 SUCCESS ${other.text}", "${second.transfer.amount} ${second.maxFee} SUCCESS ${other.text}"), page.items.filter { it.direction == Direction.OUT }.map { "${it.amount} ${it.fee} ${it.status} ${it.other}" }.toSet())
            // What is stored already is not asked for again.
            val known = page.items.map { it.hash }.toSet()
            val before = asked
            assertEquals(emptyList<HistoryItem>(), chain.history(mine, emptyList()) { it in known }!!.items)
            assertTrue(asked - before <= 3)
        }
    }

    @Test fun explainsWhyATransferCannotWork() = runBlocking {
        World().run {
            assertEquals("BALANCE", problem())
            fund(60 * DOGE, confirmed = false)
            assertEquals("WAITING", problem()) // from someone who could still take it back
            test("mine")
            assertEquals(listOf("none", "AMOUNT", "GAS", "MIN_SEND 1000000"), listOf(problem(), problem(0), problem(60 * DOGE), problem(999_999)))
            send(prepare(1_000_000))
            test("mine")
            fund(5 * DOGE, confirmed = false)
            assertEquals("WAITING", problem(null))
        }
    }

    @Test fun letsNewCoinsOfAMinerRest() = runBlocking {
        World().run {
            fund(10_000 * DOGE, payer = "miner"); fund(70 * DOGE)
            test("mine", "blocks" to 100)
            // Only the other coin can be spent.
            assertEquals(sat(60 * DOGE), prepare(60 * DOGE).transfer.amount)
            assertEquals("WAITING", problem(100 * DOGE))
            assertTrue(prepare(null).transfer.amount < sat(70 * DOGE))
            test("mine", "blocks" to 138)
            assertEquals(sat(100 * DOGE), prepare(100 * DOGE).transfer.amount)
        }
    }

    @Test fun doesNotSpendTheSameCoinTwiceWhenAServerFallsBehind() = runBlocking {
        World().run {
            fund(100 * DOGE); fund(90 * DOGE)
            var old: String? = null
            change = { url, answer, _ -> if ("unspent_outputs" in url) { if (old == null) old = answer; 200 to old } else null }
            val hash = send(prepare(80 * DOGE))
            send(prepare(80 * DOGE, SendOptions(pending = listOf(hash))))
            assertEquals(160 * DOGE, held(other))
        }
    }

    @Test fun refusesWhatADishonestServerSays() = runBlocking {
        fun String.larger() = replace("00e40b5402000000", "00e40b5403000000")
        World { _, answer, post -> if ("getrawtransaction" in post) 200 to answer.larger() else null }.run {
            fund(100 * DOGE)
            // BlockCypher tells the truth, so the transfer is still possible.
            assertEquals(sat(50 * DOGE), prepare().transfer.amount)
        }
        World { _, answer, _ -> 200 to answer.larger() }.run {
            fund(100 * DOGE)
            assertTrue("changed a transaction" in runCatching { prepare() }.exceptionOrNull()!!.message.orEmpty())
            // The coin is said to be smaller than it is, so that the rest would go to the miners.
            change = { url, answer, _ -> if ("unspent_outputs" in url) 200 to answer.replace("\"100.00000000\"", "\"60.00000000\"") else null }
            assertTrue("does not match the request" in runCatching { prepare() }.exceptionOrNull()!!.message.orEmpty())
            // An absurd fee is not believed, and the least fee counts.
            change = { _, answer, post -> if ("estimatesmartfee" in post) 200 to """{"result":{"feerate":900}}""" else if ("medium_fee_per_kb" in answer) 429 to "" else null }
            assertEquals(sat(226 * 2000), prepare().maxFee)
        }
    }

    @Test fun neverShowsABalanceThatWasNotRead() = runBlocking {
        assertTrue(World { _, _, _ -> 429 to "" }.runCatching { balance() }.exceptionOrNull() is IOException)
        assertTrue(World { _, _, _ -> 200 to """{"status":"success","data":{}}""" }.runCatching { balance() }.exceptionOrNull() is IOException)
        assertTrue(World("https://doge.example/api/v2") { url, _, _ -> if (url.endsWith("/block-index/0")) 200 to """{"blockHash":"00"}""" else null }.runCatching { balance() }.exceptionOrNull() is WrongNetworkException)
    }

    @Test fun knowsARefusalFromALostConnection() = runBlocking {
        World().run {
            fund(100 * DOGE)
            val prepared = prepare()
            val cypher = 400 to """{"error":"Error validating transaction: insufficient priority."}"""
            fun core(code: Int) = 200 to """{"error":{"code":$code,"message":"insufficient fee"}}"""
            suspend fun send(byCore: Pair<Int, String>?, byCypher: Pair<Int, String>?) = try {
                change = { url, _, post -> if (url.endsWith("/txs/push")) byCypher else if ("sendrawtransaction" in post) byCore else null }
                send(prepared); "sent"
            } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" }
            assertEquals("refused", send(core(-26), cypher))
            assertEquals("unsure", send(core(-26), 503 to ""))
            assertEquals("unsure", send(core(15), cypher))
            assertEquals("sent", send(null, null))
            assertEquals("sent", send(null, null)) // sending the same transaction twice does no harm
            val hash = Keys.sign(phrase, 0, mine, prepared.unsigned).hash
            test("forget", "id" to hash)
            suspend fun after(days: Int) = chain.outcome(hash, System.currentTimeMillis() - days * 86_400_000L)
            assertEquals(Outcome.Pending, after(13))
            assertEquals(Outcome.Done(false, BigInteger.ZERO), after(15))
            change = { _, _, post -> if ("getrawtransaction" in post) 429 to "" else null }
            assertEquals(Outcome.Pending, after(15))
        }
    }
}
