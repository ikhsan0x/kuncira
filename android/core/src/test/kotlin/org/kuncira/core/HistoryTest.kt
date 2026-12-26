package org.kuncira.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.core.evm.Etherscan
import org.kuncira.core.evm.evmAddress

class HistoryTest {
    private val eth = Networks.byId("ethereum")!!
    private val me = evmAddress("0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266")
    private val other = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8"
    private fun hash(n: Int) = "0x" + n.toString(16).padStart(64, '0')
    private fun row(vararg change: Pair<String, String>) = JsonObject((mapOf("hash" to hash(1), "from" to other, "to" to me.text.lowercase(), "value" to "200000000000000000", "timeStamp" to "1766000000", "isError" to "0", "input" to "0x") + change).mapValues { JsonPrimitive(it.value) })

    @Test fun keepsKnownCoinsAndHidesScams() {
        val usdc = eth.tokens.first()
        val page = Etherscan.read(eth, me,
            listOf(row(), row("hash" to hash(2), "from" to me.text, "to" to other, "isError" to "1"), row("hash" to hash(3), "value" to "0", "input" to "0xa9059cbb"), row("hash" to "nonsense"), row("value" to "-5")),
            listOf(row("hash" to hash(4), "contractAddress" to usdc.address.lowercase(), "value" to "412500000", "tokenDecimal" to "2"), row("contractAddress" to other), row("hash" to hash(6), "contractAddress" to usdc.address, "value" to "0")), emptyList())
        assertEquals(listOf("IN ETH 18 SUCCESS", "OUT ETH 18 FAILED", "IN USDC 6 SUCCESS"), page.items.map { "${it.direction} ${it.symbol} ${it.decimals} ${it.status}" })
        assertEquals(2, page.hidden)
    }

    @Test fun explainsWhyNothingCameBack() = runBlocking {
        val server = MockWebServer().apply { start() }
        val etherscan = Etherscan(url = server.url("/v2/api").toString())
        for ((reason, problem) in listOf("Free API access is not supported for this chain." to HistoryProblem.PLAN, "Invalid API Key (#err2)" to HistoryProblem.KEY, "Max calls per sec rate limit reached (3/sec)" to HistoryProblem.LIMIT, "?" to HistoryProblem.OFFLINE)) {
            server.enqueue(MockResponse(body = """{"status":"0","message":"NOTOK","result":"$reason"}"""))
            assertEquals(problem, etherscan.page(eth, me, "K", emptyList()).problem)
        }
        repeat(2) { server.enqueue(MockResponse(body = """{"status":"0","message":"No transactions found","result":[]}""")) }
        assertNull(etherscan.page(eth, me, "K", emptyList()).problem)
        server.enqueue(MockResponse(code = 502, body = "bad gateway"))
        assertEquals(HistoryProblem.OFFLINE, etherscan.page(eth, me, "K", emptyList()).problem)
        server.close()
    }

    @Test fun mergesLocalAndFetchedOnce() {
        val local = HistoryItem(hash(9), "ethereum", Direction.OUT, other, Holding.NATIVE, "ETH", 18, "1", 5, Status.PENDING)
        assertEquals(listOf(hash(8) to Status.PENDING, hash(9) to Status.SUCCESS), mergeHistory(listOf(local), listOf(local.copy(status = Status.SUCCESS, time = 6), local.copy(hash = hash(8), time = 9))).map { it.hash to it.status })
    }

    /** A server names no time for a transfer that waits, so the countdown needs the one of this device. */
    @Test fun keepsTheMomentOfSendingWhileATransferWaits() {
        val local = HistoryItem(hash(9), "bitcoin", Direction.OUT, other, Holding.NATIVE, "BTC", 8, "1", 5, Status.PENDING, accepted = false, expected = 99)
        val fetched = local.copy(time = 70, fee = "3", accepted = true, expected = null)
        assertEquals(fetched.copy(time = 5, expected = 99), mergeHistory(listOf(local), listOf(fetched)).single())
        assertEquals(fetched.copy(status = Status.SUCCESS), mergeHistory(listOf(local), listOf(fetched.copy(status = Status.SUCCESS))).single())
    }

    @Test fun knowsHowLongATransferTakesOnEveryNetwork() {
        for (n in Networks.all) assertEquals(n.name, true, (n.usual ?: 0) > 0 || n.family.kind.speeds.isNotEmpty())
    }

    /** Reads the real networks. Runs only with KUNCIRA_LIVE=1, as in scripts/check.sh --online. */
    @Test fun liveNetworks() = runBlocking {
        assumeTrue(System.getProperty("kuncira.live") == "1")
        val owner = evmAddress("0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045")
        for (network in Networks.all) {
            val chain = network.open()
            val owner = when {
                network.family == Family.EVM -> owner
                network.family.kind.changes -> Address(network.family, "xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V") // the example of BIP-84
                network.family in setOf(Family.SUI, Family.SUI_TESTNET) -> network.check("0x9679ea39e5d8689b02630e7a763860aca8c7fcf02eee68da3b09614136249b4d").orNull!!
                network.family.kind.tag -> network.check("rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh").orNull!!
                network.family.kind.memoBytes != null -> network.check("UQAzWZa6nM5mJev91wGc7VCSfBoIsYRqKJpV78N8Add9-RKY").orNull!!
                network.family == Family.DOGECOIN -> network.check("DH5yaieqoZN36fDVciNyRueRGvGLR3mr7L").orNull!!
                network.family == Family.DOGECOIN_TESTNET -> network.check("nZVmfmUtKPmskB9Ds4P9GUJy9eYFqPKHqH").orNull!!
                else -> network.check(network.tokens.first().address).orNull!!
            }
            val holdings = chain.balances(network, owner, emptyList()) { it.open() }
            assertEquals(network.name, network.tokens.size + 1, holdings.size)
            if (!network.testnet) for (h in holdings) assertEquals("${network.name} ${h.symbol} has a price", true, h.price != null)
            assertEquals(Outcome.Pending, chain.outcome(if (network.family == Family.SOLANA) "1".repeat(64) else if (network.family in setOf(Family.SUI, Family.SUI_TESTNET)) network.genesis!! else (if (network.family == Family.EVM) "0x" else "") + "12".repeat(32), owner = owner))
            if (network.tokens.isNotEmpty()) assertEquals(FoundToken.Warning.KNOWN, chain.lookup(network.checkContract(network.tokens.first().address).orNull!!)!!.warning)
        }
    }
}
