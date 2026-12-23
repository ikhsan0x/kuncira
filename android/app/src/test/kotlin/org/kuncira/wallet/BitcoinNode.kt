package org.kuncira.wallet

import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/** The Bitcoin, Litecoin, Dogecoin, XRP Ledger or Sui test node of the web app, which checks every transaction itself. Every wallet of a test starts with an empty one. */
class BitcoinNode(private val id: String) {
    private var fresh = true
    private fun open(path: String) = URI("http://127.0.0.1:${portOf(id)}$path").toURL().openConnection() as HttpURLConnection
    private fun start() { if (fresh) { fresh = false; open("/test/reset").inputStream.close() } }

    /** The status and the text of an answer. A null [body] asks with GET. */
    fun answer(path: String, body: String?): Pair<Int, String> {
        start()
        return open(path).run {
            if (body != null) { requestMethod = "POST"; doOutput = true; outputStream.use { it.write(body.encodeToByteArray()) } }
            responseCode to (if (responseCode < 400) inputStream else errorStream).use { it.readBytes().decodeToString() }
        }
    }
    fun test(action: String, vararg values: Pair<String, Any>): String {
        start()
        return open("/test/$action?" + values.joinToString("&") { "${it.first}=${it.second}" }).inputStream.use { it.readBytes().decodeToString() }
    }

    private companion object {
        private val ports = java.util.concurrent.ConcurrentHashMap<String, Int>()
        fun portOf(id: String): Int = ports.getOrPut(id) {
            val process = ProcessBuilder("node", if (id in setOf("xrp", "sui")) "e2e/$id-server.ts" else "e2e/bitcoin-server.ts", id).directory(File(System.getProperty("kuncira.shared"), "../web")).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
            Runtime.getRuntime().addShutdownHook(Thread { process.destroy() })
            process.inputStream.bufferedReader().readLine().toInt()
        }
    }
}
