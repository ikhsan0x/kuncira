package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.bitcoin.Account
import org.kuncira.core.bitcoin.LITECOIN
import org.kuncira.core.bitcoin.Plan
import org.kuncira.core.bitcoin.Selection
import org.kuncira.core.bitcoin.Spot
import org.kuncira.core.bitcoin.parseTransaction
import org.kuncira.core.bitcoin.withoutMweb

private val file = vectors("litecoin")

/** The same cases as web/tests/litecoin.test.ts. Set KUNCIRA_LITECOIN_CORE to let Litecoin Core check every transfer too. */
class LitecoinTest : BitcoinWorlds("litecoin") {
    @Test fun accountsAndAddresses() {
        for (v in file.list("accounts")) {
            val owners = kind.addresses(MnemonicCode.toSeed(v.str("mnemonic"), ""), 10)
            for (a in v.list("accounts")) {
                val account = owners[a.num("index").toInt()]
                assertEquals(a.str("publicKey"), account.text)
                for (r in a.list("receive")) assertEquals(r.str("address"), kind.receive(account, r.num("index").toInt()).text)
                for (c in a.list("change")) assertEquals(c.str("address"), Account.of(LITECOIN, account).address(Spot(1, c.num("index").toInt())))
            }
        }
        val addresses = file.getValue("addresses").jsonObject
        for (v in addresses.list("accept")) assertEquals(v.str("address"), network.check(" ${v.str("input")}\n").orNull?.text)
        for (v in addresses.list("reject")) assertEquals(v.str("input"), v.str("reason"), (network.check(v.str("input")) as AddressCheck.Invalid).problem.name.lowercase())
        assertNotNull(network.scan("litecoin:${addresses.list("accept")[0].str("address")}?amount=0.1").orNull)
        // An address that begins with 3 could be meant for Bitcoin, and the app says so.
        assertEquals("Bitcoin", network.otherKind("3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy")?.label)
        assertEquals("Litecoin", Networks.byId("bitcoin")!!.otherKind("LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1")?.label)
    }

    @Test fun coinSelectionAndTransactions() {
        for (v in file.list("selections")) {
            val made = Selection.choose(LITECOIN, v.getValue("values").jsonArray.map { it.jsonPrimitive.long }, { it }, v.str("target").toLongOrNull(), v.num("script").toInt(), v.num("rate"))
            val want = v.getValue("result").let { if (it is JsonNull) null else it.jsonObject }
            assertEquals(v.str("name"), want?.let { w -> listOf(w.getValue("inputs").jsonArray.map { it.jsonPrimitive.long }, w.num("amount"), w.num("fee"), w.num("change")) }, made?.let { listOf(it.inputs, it.amount, it.fee, it.change) })
        }
        val phrase = file.str("wallet").split(" ")
        val owner = Keys.addresses(phrase, 1).single().getValue(Family.LITECOIN)
        for (v in file.list("plans")) {
            val unsigned = v.str("unsigned").encodeToByteArray()
            val read = Plan.read(LITECOIN, owner, unsigned)
            assertEquals(listOf(v.str("to"), v.str("amount"), v.str("fee")), listOf(read.to.text, "${read.amount}", "${read.fee}"))
            val signed = Keys.sign(phrase, 0, owner, unsigned)
            assertEquals(v.str("name"), listOf(v.str("signed"), v.str("hash")), listOf(signed.text, signed.hash))
            // The same phrase has other keys on Bitcoin.
            assertThrows(IllegalStateException::class.java) { Keys.sign(phrase, 0, Keys.addresses(phrase, 1).single().getValue(Family.BITCOIN), unsigned) }
        }
    }

    @Test fun readsPaymentsOutOfThePrivateSide() {
        for (v in file.list("mweb")) {
            assertTrue(runCatching { parseTransaction(v.str("raw")) }.isFailure)
            assertEquals(v.str("name"), v.str("id"), parseTransaction(withoutMweb(v.str("raw"))).txid.toString())
            for (n in listOf(14, 20, 60)) assertThrows(IllegalArgumentException::class.java) { withoutMweb(v.str("raw").take(n)) }
        }
        for (v in file.list("plans")) assertEquals(v.str("signed"), withoutMweb(v.str("signed")))
    }

    // --- a node that checks every transaction ---

    @Test fun readsTheSameInBothLanguages() = runBlocking {
        World().run {
            repeat(60) { fund(if (it < 55) 0 else it - 54, 10_000L + it) }
            fund(2, 7000, confirmed = false)
            fund(3, 2999)
            val sum = (0 until 60).sumOf { 10_000L + it } + 9999
            assertEquals(sum, balance())
            val seen = chain.history(mine, emptyList())!!
            assertEquals(listOf(61, 1, 6), listOf(seen.items.size, seen.hidden, chain.next(mine)))
            // The same node, seen through servers of the other kind, which are busy now and then.
            var asked = 0
            change = { _, _, _ -> if (synchronized(http) { asked++ } % 9 == 8) 429 to "" else null }
            val other = through(setOf(0, 1))
            assertEquals(sum, other.holdings(mine, emptyList()).single().balance.toLong())
            assertEquals(6, other.next(mine))
            fun order(list: List<HistoryItem>) = list.map { "${it.hash} ${it.amount} ${it.direction} ${it.status} ${it.other}" }.sorted()
            assertEquals(order(seen.items), order(other.history(mine, emptyList())!!.items))
        }
    }

    @Test fun neverShowsABalanceThatWasNotRead() = runBlocking {
        val books = setOf(0, 1)
        assertTrue(World(books) { _, _, _ -> 503 to "" }.runCatching { balance() }.exceptionOrNull() is IOException)
        assertTrue(World(books) { _, path, _ -> if (path == "/block-index/0") 200 to """{"blockHash":"00"}""" else null }.runCatching { balance() }.exceptionOrNull() is WrongNetworkException)
        World(books) { _, path, text -> if (path.startsWith("/address/")) 200 to text.replace(Regex("\"txs\":\\d+"), "\"txs\":4") else null }.run {
            fund(0, 50_000)
            assertTrue("left something out" in runCatching { balance() }.exceptionOrNull()!!.message.orEmpty())
        }
    }

    @Test fun sendsThroughBothKindsOfServers() = runBlocking {
        for (books in listOf(setOf(1), setOf(0))) World(books).run {
            fund(0, 300_000); fund(1, 400_000)
            val first = prepare(600_000)
            // A weight of 834, at 4.018 litoshi for four units.
            assertEquals(listOf(sat(600_000), sat(838)), listOf(first.transfer.amount, first.maxFee))
            val hash = send(first)
            assertEquals(Outcome.Pending, chain.outcome(hash))
            again()
            val second = prepare(null, options = SendOptions(Speed.SLOW))
            assertEquals(sat(99_162), second.transfer.amount + second.maxFee)
            send(second)
            test("mine")
            assertEquals(Outcome.Done(true, sat(838)), chain.outcome(hash))
            again()
            assertEquals(0L, balance())
            assertEquals(listOf("OUT ${second.transfer.amount}", "OUT 600000", "IN 400000", "IN 300000"), chain.history(mine, emptyList())!!.items.map { "${it.direction} ${it.amount}" })
        }
    }

    @Test fun paysEveryKindOfAddressTheLeastThatNodesAccept() = runBlocking {
        World().run {
            file.getValue("addresses").jsonObject.list("accept").take(5).zip(listOf(2940L, 5460, 5400, 3300, 3300)).forEachIndexed { i, (v, least) ->
                fund(i, 100_000)
                again()
                val to = network.check(v.str("address")).orNull!!
                val problem = runCatching { prepare(least - 1, to) }.exceptionOrNull() as TransferException
                assertEquals(TransferException.Problem.MIN_SEND to sat(least), problem.problem to problem.least)
                send(prepare(least, to))
                assertEquals(least, held(to))
            }
        }
    }

    @Test fun letsCoinsFromThePrivateSideRestBeforeItSpendsThem() = runBlocking {
        World(setOf(1)).run {
            fund(0, 500_000, payer = "private")
            suspend fun problem(amount: Long? = 50_000) = try { prepare(amount); "none" } catch (e: TransferException) { e.problem.name }
            assertEquals(500_000L, balance())
            assertEquals(listOf("IN 500000"), chain.history(mine, emptyList())!!.items.map { "${it.direction} ${it.amount}" })
            repeat(5) { again(); assertEquals("${it + 1} blocks", "WAITING", problem()); test("mine") }
            again()
            assertEquals("none", problem(null))
            val hash = send(prepare())
            test("mine")
            assertTrue((chain.outcome(hash) as Outcome.Done).success)
            assertEquals(50_000L, held(at(0, other)))
        }
    }

    @Test fun knowsARefusalFromALostConnection() = runBlocking {
        World(setOf(1)).run {
            fund(0, 100_000)
            val prepared = prepare()
            suspend fun send(rule: (Int, String, String) -> Pair<Int, String>?) = try { change = rule; send(prepared); "sent" } catch (_: RefusedException) { "refused" } catch (_: IOException) { "unsure" }
            val dust = listOf(400 to """sendrawtransaction RPC error: {"code":-26,"message":"dust"}""", 400 to """{"error":"-26: dust"}""")
            assertEquals("refused", send { n, path, _ -> if (path == "/tx" || path == "/sendtx/") dust[n] else null })
            assertEquals("unsure", send { n, path, _ -> if (path == "/tx") dust[n] else if (path == "/sendtx/") 503 to "" else null })
            assertEquals("sent", send { _, _, _ -> null })
            val hash = Keys.sign(phrase, 0, mine, prepared.unsigned).hash
            test("forget", "id" to hash)
            suspend fun after(days: Int) = chain.outcome(hash, System.currentTimeMillis() - days * 86_400_000L)
            assertEquals(Outcome.Pending, after(13))
            assertEquals(Outcome.Done(false, BigInteger.ZERO), after(15))
        }
    }
}
