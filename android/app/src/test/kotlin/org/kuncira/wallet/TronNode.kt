package org.kuncira.wallet

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.core.check
import org.kuncira.core.hexToBytes
import org.kuncira.core.toHex

/** A stand-in for TRON nodes, as in web/e2e/tron.ts. Signatures are checked by the core's own tests on a real node. */
class TronNode {
    class Row(val hash: String, val from: String, val to: String, val asset: String, val amount: Long)

    val coins = ConcurrentHashMap<String, Long>()
    val tokens = ConcurrentHashMap<String, Long>()
    val rows = CopyOnWriteArrayList<Row>()
    val known = ConcurrentHashMap<String, Long>()
    private val usdt = Networks.byId("tron")!!.tokens.first().address
    private var block = 89_000_000L

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
    private fun word(n: Long) = n.toString(16).padStart(64, '0')
    /** Base58Check, written here so that this node does not depend on the code it tests. */
    private fun address(hex: String): String {
        val data = "41$hex".hexToBytes()
        var number = java.math.BigInteger(1, data + sha256(sha256(data)).copyOf(4))
        val letters = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        val text = StringBuilder()
        while (number.signum() > 0) { val (rest, digit) = number.divideAndRemainder(java.math.BigInteger.valueOf(58)); text.append(letters[digit.toInt()]); number = rest }
        return text.reverse().toString()
    }

    @Synchronized fun answer(network: Network, path: String, text: String): String {
        val body = Json.parseToJsonElement(text.ifEmpty { "{}" }).jsonObject
        fun field(name: String) = body[name]?.jsonPrimitive?.content.orEmpty()
        if (path.startsWith("/v1/")) {
            val (owner, tokensOnly) = path.split('/')[3] to path.endsWith("trc20")
            return rows.filter { (it.asset != "native") == tokensOnly && owner in listOf(it.from, it.to) }.joinToString(",", """{"data":[""", "]}") {
                """{"transaction_id":"${it.hash}","block_timestamp":${System.currentTimeMillis()},"from":"${it.from}","to":"${it.to}","type":"Transfer","value":"${it.amount}","token_info":{"address":"${it.asset}"}}"""
            }
        }
        val address = field("address")
        return when (path) {
            "/wallet/getblockbynum" -> """{"blockID":"${"0".repeat(56)}${network.chainId.toString(16)}"}"""
            "/wallet/getblock" -> { block++; """{"blockID":"${word(block).takeLast(16)}${"ab".repeat(24)}","block_header":{"raw_data":{"number":$block,"timestamp":${System.currentTimeMillis()}}}}""" }
            "/wallet/getaccount" -> coins[address]?.let { """{"address":"$address","balance":$it}""" } ?: "{}"
            "/wallet/getaccountresource" -> if (coins.containsKey(address)) """{"freeNetLimit":600}""" else "{}"
            "/wallet/getchainparameters" -> """{"chainParameter":[{"key":"getEnergyFee","value":100},{"key":"getTransactionFee","value":1000},{"key":"getCreateAccountFee","value":100000},{"key":"getCreateNewAccountFeeInSystemContract","value":1000000}]}"""
            "/wallet/gettransactionbyid" -> if (known.containsKey(field("value"))) """{"txID":"${field("value")}","raw_data":{"fee_limit":14331700}}""" else "{}"
            "/wallet/gettransactioninfobyid" -> known[field("value")]?.let { """{"id":"${field("value")}","fee":$it,"blockNumber":89000001,"blockTimeStamp":${System.currentTimeMillis()},"receipt":{"result":"SUCCESS","energy_usage_total":64285,"energy_fee":$it,"net_usage":345}}""" } ?: "{}"
            "/wallet/triggerconstantcontract" -> {
                val holder = field("parameter").takeIf { it.length >= 64 }?.let { address(it.substring(24, 64)) }
                val result = when (field("function_selector")) { "balanceOf(address)" -> word(tokens[holder] ?: 0); "transfer(address,uint256)" -> word(0); else -> "" }
                """{"result":{"result":true},"constant_result":["$result"],"energy_used":${energy(holder)}}"""
            }
            "/wallet/broadcasthex" -> take(field("transaction"))
            else -> """{"Error":"unknown $path"}"""
        }
    }
    private fun energy(holder: String?) = if ((tokens[holder] ?: 0) > 0) 64_285L else 130_285L

    /** The app hands a transaction to every server, and real nodes notice the second time. */
    private val taken = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** Finds the parties in the bytes, moves the coins, and keeps the fee. */
    @Synchronized private fun take(signed: String): String {
        val data = signed.hexToBytes()
        check(data[0] == 10.toByte()) { "raw_data comes first" }
        val (size, start) = if (data[1] >= 0) data[1].toInt() to 2 else (data[1].toInt() and 127 or (data[2].toInt() shl 7)) to 3
        val raw = data.copyOfRange(start, start + size)
        val hash = sha256(raw).toHex().drop(2)
        if (!taken.add(hash)) return """{"code":"DUP_TRANSACTION_ERROR"}"""
        val hex = raw.toHex().drop(2)
        val parties = Regex("1541([0-9a-f]{40})").findAll(hex).map { address(it.groupValues[1]) }.toList()
        val (from, second) = parties
        val call = Regex("a9059cbb0{24}([0-9a-f]{40})([0-9a-f]{64})").find(hex)
        if (call != null) {
            check(second == usdt)
            val (to, amount) = address(call.groupValues[1]) to call.groupValues[2].toLong(16)
            val fee = energy(to) * 100
            tokens[from] = tokens.getValue(from) - amount
            tokens[to] = (tokens[to] ?: 0) + amount
            coins[from] = coins.getValue(from) - fee
            known[hash] = fee
        } else {
            val amount = hex.substringAfterLast("1541").drop(40).removePrefix("18").hexToBytesUntilEnd()
            val fee = if (coins.containsKey(second)) 0L else 1_100_000L
            coins[from] = coins.getValue(from) - amount - fee
            coins[second] = (coins[second] ?: 0) + amount
            known[hash] = fee
        }
        return """{"result":true,"code":"SUCCESS","txid":"$hash"}"""
    }
    private fun String.hexToBytesUntilEnd(): Long {
        var (value, shift) = 0L to 0
        for (pair in chunked(2)) { val b = pair.toInt(16); value = value or ((b and 127).toLong() shl shift); shift += 7; if (b < 128) break }
        return value
    }
}
