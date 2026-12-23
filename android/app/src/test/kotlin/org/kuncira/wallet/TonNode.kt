package org.kuncira.wallet

import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/** The TON test node of the web app, which runs the real contracts in TON's sandbox. Every wallet of a test starts with an empty one. */
class TonNode {
    private var fresh = true
    private fun open(path: String) = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
    private fun start() { if (fresh) { fresh = false; open("/test/reset").inputStream.close() } }

    /** The status and the text of an answer. [server] names the network and the server that is played. A null [body] asks with GET. */
    fun answer(server: String, path: String, body: String?): Pair<Int, String> {
        start()
        return open("/$server$path").run {
            if (body != null) { requestMethod = "POST"; doOutput = true; outputStream.use { it.write(body.encodeToByteArray()) } }
            responseCode to (if (responseCode < 400) inputStream else errorStream).use { it.readBytes().decodeToString() }
        }
    }
    fun test(action: String, vararg values: Pair<String, Any>): String {
        start()
        return open("/test/$action?" + values.joinToString("&") { "${it.first}=${it.second}" }).inputStream.use { it.readBytes().decodeToString() }
    }

    private companion object {
        val port: Int by lazy {
            val process = ProcessBuilder("node", "e2e/ton-server.ts").directory(File(System.getProperty("kuncira.shared"), "../web")).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
            Runtime.getRuntime().addShutdownHook(Thread { process.destroy() })
            process.inputStream.bufferedReader().readLine().toInt()
        }
    }
}
