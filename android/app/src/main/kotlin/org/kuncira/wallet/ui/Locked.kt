package org.kuncira.wallet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.kuncira.wallet.Gates
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.vault.KeyDestroyedException

@Composable
fun Locked(model: WalletModel, gates: Gates) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun open() {
        if (busy) return
        busy = true
        error = null
        try { model.unlock(gates.make(context, context.say(R.string.prompt_open), context.say(R.string.prompt_open_sub))) } catch (e: CancellationException) { throw e } catch (_: KeyDestroyedException) { /* another screen explains it */ } catch (e: Exception) { error = context.say(R.string.unlock_failed, "reason" to e.message.orEmpty()) }
        busy = false
    }
    StatusBar(onBand = true)
    LaunchedEffect(Unit) { if (!model.lockedByHand) open() }
    Column(Modifier.fillMaxSize().background(colors.band).statusBarsPadding().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(26.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            KeyMark(null, 236.dp) // the real account key stays hidden until the wallet is open
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Say(say(R.string.locked_title), Modifier.semantics { heading() }, Type.title, colors.onBand)
                Say(error ?: say(R.string.locked_idle), color = colors.onBandMuted, align = TextAlign.Center)
            }
        }
        Action(say(R.string.unlock_go), { scope.launch { open() } }, Modifier.fillMaxWidth(), Look.BAND, Icon.FINGER, !busy)
    }
}

@Composable
fun Broken(model: WalletModel) = Page("Kuncira", null) {
    Heading(say(R.string.broken_key_title))
    Note(say(R.string.broken_key_text), bad = true)
    EraseForm(model)
}

@Composable
fun EraseForm(model: WalletModel) {
    var typed by remember { mutableStateOf("") }
    val word = say(R.string.erase_word)
    Heading(say(R.string.erase_title), say(R.string.erase_text))
    Field(typed, { typed = it }, say(R.string.erase_ask, "word" to word))
    Action(say(R.string.erase_go), { model.erase() }, Modifier.fillMaxWidth(), Look.DANGER, enabled = typed.trim().equals(word, ignoreCase = true))
}
