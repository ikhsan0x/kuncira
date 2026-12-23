package org.kuncira.wallet

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import org.kuncira.core.Network

/** The Solana test node of the web app, which runs the real programs in LiteSVM. Every wallet of a test starts with an empty one. */
class SolanaNode {
    private var fresh = true
    private fun open(path: String) = URI("http://127.0.0.1:$port/$path").toURL().openConnection() as HttpURLConnection
    private fun start() { if (fresh) { fresh = false; open("test/reset").inputStream.close() } }

    fun answer(network: Network, body: String): String {
        start()
        return open(network.id).run { requestMethod = "POST"; doOutput = true; outputStream.use { it.write(body.encodeToByteArray()) }; inputStream.use { it.readBytes().decodeToString() } }
    }
    fun test(action: String, vararg values: Pair<String, Any>): String {
        start()
        return open("test/$action?" + values.joinToString("&") { "${it.first}=${it.second}" }).inputStream.use { it.readBytes().decodeToString() }
    }

    private companion object {
        val port: Int by lazy {
            val process = ProcessBuilder("node", "e2e/solana-server.ts").directory(File(System.getProperty("kuncira.shared"), "../web")).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
            Runtime.getRuntime().addShutdownHook(Thread { process.destroy() })
            process.inputStream.bufferedReader().readLine().toInt()
        }
    }
}
