package org.kuncira.core.solana

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.kuncira.core.RefusedException
import org.kuncira.core.Servers
import org.kuncira.core.child
import org.kuncira.core.text

/** The JSON-RPC interface of Solana's nodes. */
internal class SolanaRpc(private val servers: Servers) {
    suspend fun ready() = servers.ready()

    /** Throws [RefusedException] when the network itself will not carry out the transaction. */
    suspend fun call(method: String, vararg params: JsonElement): JsonElement {
        val answer = servers.ask("", request(method, *params))
        (answer["error"] as? JsonObject)?.let { throw RefusedException(reason(it)) }
        return answer["result"] ?: throw IOException("The answer is empty")
    }
    /** The part of an answer that depends on the newest block. */
    suspend fun value(method: String, vararg params: JsonElement): JsonElement = (call(method, *params) as? JsonObject)?.get("value") ?: throw IOException("The answer is empty")

    companion object {
        val CONFIRMED = options()
        fun options(vararg more: Pair<String, JsonElement>) = JsonObject(mapOf("commitment" to JsonPrimitive("confirmed")) + more)
        fun request(method: String, vararg params: JsonElement) = buildJsonObject { put("jsonrpc", "2.0"); put("id", 1); put("method", method); put("params", JsonArray(params.toList())) }

        /** An answer about the transaction itself. Any other error is a problem of the server, so another one may still answer. */
        fun isVerdict(error: JsonObject): Boolean = error.text("code") in setOf("-32002", "-32003") && error.child("data").text("err") != "BlockhashNotFound"
        /** Names the cause of a refusal, for example "InsufficientFundsForFee". */
        private fun reason(error: JsonObject): String = (error.child("data")["err"].let { if (it is JsonPrimitive && it !is JsonNull) it.content else it?.toString() } ?: error.text("message").orEmpty()).take(160)
    }
}
