package org.kuncira.wallet

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.kuncira.core.Passkey
import org.kuncira.core.PasskeyException

/** Proves on a real phone that passkeys give the same secret every time. No wallet is made here. */
class PasskeyCheck : ComponentActivity() {
    private val lines = mutableStateListOf<String>()
    private var busy by mutableStateOf(false)
    private var made: NewPasskey? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        lines += "Kuncira ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT.take(7)})"
        lines += "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
        lines += "Alamat passkey: ${BuildConfig.PASSKEY_SITE}"
        lines += "Passkey didukung: ${yes(SystemPasskeys.available(this))}"
        setContent {
            Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                BasicText("Tes passkey", style = TextStyle(Color.Black, 28.sp))
                BasicText("Tidak membuat wallet. Tekan tombol 1, lalu tombol 2. Kirim gambar layar ini setelah selesai.", style = TextStyle(Color.DarkGray, 16.sp))
                Button({ run("BUAT") { create() } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("1. Buat passkey") }
                Button({ run("BACA") { read() } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("2. Baca passkey") }
                SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { for (line in lines) BasicText(line, style = TextStyle(Color.Black, 16.sp)) } }
            }
        }
    }

    private fun yes(value: Boolean) = if (value) "YA" else "TIDAK"

    /** Both sides show this code. It is made in one direction only, so it gives nothing away. */
    private fun code(passkey: Passkey) = passkey.derive("kuncira/1/code", 4).joinToString("") { "%02x".format(it) }.uppercase().chunked(4).joinToString("-")

    private fun run(name: String, work: suspend () -> String) {
        busy = true
        lifecycleScope.launch {
            lines += "— $name —"
            lines += try { work() } catch (e: PasskeyException) { "GAGAL: ${e.problem}" } catch (e: NoPasskey) { "GAGAL: tidak ada passkey" } catch (e: PasskeyFailed) { "GAGAL: ${e.message}" } catch (e: CancellationException) { throw e } catch (e: Exception) { "GAGAL: $e" }
            busy = false
        }
    }

    private suspend fun create(): String {
        val new = SystemPasskeys.create(this, "Kuncira (tes)") ?: return "Dibatalkan"
        made = new
        return "Tersimpan. Rahasia langsung diberikan: ${yes(new.secret != null)}" + (new.secret?.let { "\nKode: ${code(Passkey.of(it, new.handle))}" } ?: "")
    }

    private suspend fun read(): String {
        val passkey = SystemPasskeys.read(this) ?: return "Dibatalkan"
        val same = made?.takeIf { it.handle.contentEquals(passkey.handle) }?.secret?.let { "\nSama dengan saat dibuat: ${yes(code(Passkey.of(it, passkey.handle)) == code(passkey))}" }.orEmpty()
        return "Kode: ${code(passkey)}\nTempat simpan: ${passkey.backup}$same"
    }
}
