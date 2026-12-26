package org.kuncira.wallet

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsNotEnabled
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kuncira.wallet.ui.say

/** Apps that connect with a code, through the real Jabat library and relay in Node.js. */
class AppsTest : AppTest() {
    private fun paste(text: String) = compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))
    private val web = File(System.getProperty("kuncira.shared"), "../web")

    @Test fun connectsWithACodeAndAnswersTheApp() {
        assumeTrue("Node.js or the packages are not installed", File(web, "node_modules/@jabat/relay").exists() && runCatching { ProcessBuilder("node", "--version").start().waitFor() }.getOrNull() == 0)
        val node = ProcessBuilder("node", File(web, "tests/jabat-app.mjs").path).directory(web).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val lines = node.inputStream.bufferedReader()
            val link = lines.readLine()
            val me = opened(::usual)
            shot("AndBeranda")
            pressIcon(R.string.scan_app)
            see(R.string.scan_app_android)
            shot("ScanJabat")
            paste("https://toko.example")
            press(R.string.scan_app_paste)
            see(R.string.scan_app_other)
            paste(link)
            press(R.string.scan_app_paste)
            see(R.string.offer_title, "app" to "Toko Kopi")
            see(R.string.offer_site, "host" to "toko.example")
            see(R.string.offer_login, "host" to "toko.example")
            see(me.text) // inside the text that is signed
            shot("SambungJabat")
            press(R.string.connect_go)
            until("the connection") { model.data.apps.size == 1 }
            assertEquals(say(R.string.prompt_login, "host" to "toko.example"), gates.asked.last().first)
            assertEquals(listOf(1L, 8453L).map { "eip155:$it:${me.text}" }.toSet(), model.data.apps.single().link!!.accounts.toSet())

            see(R.string.ask_message, "app" to "Toko Kopi")
            see(R.string.ask_from, "host" to "toko.example")
            see("Halo")
            pass(700)
            shot("TandaTanganJabat")
            press(R.string.sign_now)
            // A payment to the own account cannot be sent, and saying no is always possible.
            see(R.string.ask_send, "app" to "Toko Kopi")
            press(R.string.refuse)
            see(R.string.apps_none) // the app has said goodbye
            // It has checked the login and the signature itself.
            assertEquals("signed in, signed, declined 4001", lines.readLine())
            assertTrue(model.data.apps.isEmpty())
        } finally { node.destroy() }
    }

    @Test fun saysWhatIsWrongWithALink() {
        opened(::usual)
        pressIcon(R.string.scan_app)
        paste("jabat:abc")
        press(R.string.scan_app_paste)
        see(R.string.connect_bad)
        // Nobody listens at this relay.
        type(R.string.connect_link, "jabat:${"ab".repeat(32)}@1?relay=ws%3A%2F%2F127.0.0.1%3A9")
        press(R.string.next)
        see(R.string.connect_down)
        button(text(R.string.next)).assertIsNotEnabled()
        back()
        see(R.string.total)
        assertFalse(model.apps.opening)
        press(R.string.settings)
        press(R.string.apps)
        see(R.string.apps_none)
        shot("AplikasiKosong")
    }
}
