package org.kuncira.wallet.ui

import android.app.KeyguardManager
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import org.kuncira.core.EntropyException
import org.kuncira.core.Phrase
import org.kuncira.core.Family
import org.kuncira.core.kind
import org.kuncira.wallet.BuildConfig
import org.kuncira.wallet.Gates
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.activity

/** Blocks screenshots, screen recording and the preview in the app switcher while a phrase may be visible. */
@Composable
fun SecretScreen() {
    val window = LocalContext.current.activity().window
    DisposableEffect(Unit) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private enum class Step { START, SEED, VERIFY, IMPORT, PROTECT }

@Composable
fun Onboarding(model: WalletModel, gates: Gates) {
    var step by remember { mutableStateOf(Step.START) }
    var words by remember { mutableStateOf(emptyList<String>()) }
    var importing by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    fun back() { step = when (step) { Step.PROTECT -> if (importing) Step.IMPORT else Step.VERIFY; Step.VERIFY -> Step.SEED; else -> Step.START }; if (step == Step.START) { words = emptyList(); typed = "" } }
    BackHandler(step != Step.START) { back() }
    when (step) {
        Step.START -> Start({ importing = false; step = Step.SEED }, { importing = true; step = Step.IMPORT })
        Step.SEED -> WriteDown(words, { words = it }, ::back) { step = Step.VERIFY }
        Step.VERIFY -> Verify(words, ::back) { step = Step.PROTECT }
        Step.IMPORT -> Import(typed, { typed = it }, ::back) { words = it; step = Step.PROTECT }
        Step.PROTECT -> Protect(model, gates, words, importing, ::back)
    }
}

@Composable
private fun Start(onNew: () -> Unit, onImport: () -> Unit) = Column(Modifier.fillMaxSize().background(colors.band).statusBarsPadding().navigationBarsPadding()) {
    StatusBar(onBand = true)
    Logo(132.dp, Modifier.padding(24.dp, 20.dp))
    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), Alignment.CenterStart) { KeyMark(remember { Family.EVM.kind.check("0x303B1604E4Adbf19440609112C0A3E877C619806").orNull }, 520.dp, Modifier.requiredWidth(520.dp).offset(x = 82.dp)) }
    Column(Modifier.padding(24.dp, 0.dp, 24.dp, 24.dp), Arrangement.spacedBy(14.dp)) {
        Say(say(R.string.start_title1) + "\n" + say(R.string.start_title2), Modifier.semantics { heading() }, Type.hero, colors.onBand)
        Say(say(R.string.start_text), color = colors.onBandMuted)
        Action(say(R.string.start_new), onNew, Modifier.fillMaxWidth(), Look.BAND)
        Action(say(R.string.start_import), onImport, Modifier.fillMaxWidth(), Look.BAND_LINE)
        Say(say(R.string.beta) + "\n" + say(R.string.start_foot, "version" to BuildConfig.VERSION_NAME), Modifier.fillMaxWidth(), Type.small, colors.onBandMuted, TextAlign.Center)
    }
}

@Composable
private fun StepName(n: Int) = Say(say(R.string.step, "n" to n), style = Type.group, color = colors.textMuted)

@Composable
fun SeedGrid(words: List<String>) = Row(Modifier.fillMaxWidth().background(colors.backupTint, RoundedCornerShape(Radius.card)).padding(18.dp, 10.dp), Arrangement.spacedBy(28.dp)) {
    val half = words.size / 2
    for (column in 0..1) Column(Modifier.weight(1f)) {
        for (row in 0 until half) {
            val i = column * half + row
            Row(Modifier.fillMaxWidth().heightIn(min = if (words.size > 12) 34.dp else 42.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Say("${i + 1}", Modifier.width(22.dp), Type.small, colors.backupText, TextAlign.End)
                Say(words[i], style = Type.strong)
            }
            HorizontalDivider(color = colors.key.copy(alpha = .35f))
        }
    }
}

@Composable
fun <T> Choice(options: List<T>, chosen: T, name: @Composable (T) -> String, onChoose: (T) -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Row(Modifier.fillMaxWidth().clip(shape).border(1.5.dp, colors.fieldBorder, shape)) {
        for (o in options) Row(
            Modifier.weight(1f).heightIn(min = TouchTarget).background(if (o == chosen) colors.accentTint else colors.background).clickable(role = Role.RadioButton) { onChoose(o) },
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) { if (o == chosen) Glyph(Icon.CHECK, colors.link, 18.dp, 2.4f); Say(name(o), style = Type.label, color = if (o == chosen) colors.link else colors.text) }
    }
}

@Composable
private fun WriteDown(words: List<String>, onWords: (List<String>) -> Unit, onBack: () -> Unit, onDone: () -> Unit) {
    SecretScreen()
    var broken by remember { mutableStateOf(false) }
    fun make(n: Int) = try { onWords(Phrase.create(n)) } catch (_: EntropyException) { onWords(emptyList()); broken = true }
    if (words.isEmpty() && !broken) make(12)
    Page(say(R.string.new_wallet), onBack, { Action(say(R.string.seed_done), onDone, Modifier.fillMaxWidth(), enabled = words.isNotEmpty()) }, 18.dp) {
        StepName(1)
        Heading(say(R.string.seed_title, "n" to words.size), say(R.string.seed_text))
        if (broken) Note(say(R.string.random_failed), bad = true) else {
            Choice(listOf(12, 24), words.size, { say(R.string.words, "n" to it) }, ::make)
            SeedGrid(words)
            Note(say(R.string.seed_warn_android), bad = true)
        }
    }
}

@Composable
private fun Verify(words: List<String>, onBack: () -> Unit, onDone: () -> Unit) {
    SecretScreen()
    var quiz by remember { mutableStateOf(Phrase.quiz(words)) }
    var at by remember { mutableIntStateOf(0) }
    var wrong by remember { mutableStateOf(false) }
    Page(say(R.string.new_wallet), onBack, {
        Action(say(R.string.next), onDone, Modifier.fillMaxWidth(), enabled = at == quiz.size)
        Action(say(R.string.verify_back), onBack, Modifier.fillMaxWidth(), Look.PLAIN)
    }) {
        StepName(2)
        Heading(say(R.string.verify_title), say(R.string.verify_text))
        if (wrong) Note(say(R.string.verify_wrong), bad = true)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            quiz.forEachIndexed { i, q ->
                val shape = RoundedCornerShape(16.dp)
                if (i < at) Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(colors.accentTint, shape).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Say(say(R.string.verify_word, "n" to q.position), Modifier.weight(1f)); Say(q.word, style = Type.strong); Glyph(Icon.CHECK, colors.link, 20.dp, 2.2f)
                } else if (i == at) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Say(say(R.string.verify_ask, "n" to q.position), Modifier.padding(vertical = 4.dp), Type.section)
                    for (pair in q.options.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (word in pair) Box(Modifier.weight(1f).heightIn(min = 52.dp).clip(shape).background(colors.surface).border(1.5.dp, colors.fieldBorder, shape).clickable(role = Role.Button) {
                            if (word == q.word) { wrong = false; at++ } else { quiz = Phrase.quiz(words); at = 0; wrong = true }
                        }, Alignment.Center) { Say(word, style = Type.label.copy(fontSize = Type.body.fontSize)) }
                    }
                } else Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).border(1.5.dp, colors.divider, shape).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Say(say(R.string.verify_word, "n" to q.position), color = colors.textMuted) }
            }
        }
    }
}

@Composable
private fun Import(text: String, onText: (String) -> Unit, onBack: () -> Unit, onDone: (List<String>) -> Unit) {
    SecretScreen()
    var tried by remember { mutableStateOf(false) }
    val check = remember(text) { Phrase.check(text) }
    // Typing is not an error yet: the last word may be unfinished.
    val problem = check.problem.takeIf { it != Phrase.Problem.EMPTY && (tried || it == Phrase.Problem.PUBLIC || check.words.size >= 12) }
    Page(say(R.string.import_bar), onBack, {
        Action(say(R.string.next), { tried = true; if (check.problem == null) onDone(check.words) }, Modifier.fillMaxWidth(), enabled = check.words.isNotEmpty() && check.problem != Phrase.Problem.PUBLIC)
    }) {
        Heading(say(R.string.import_title), say(R.string.import_text))
        Column {
            Field(text, onText, say(R.string.seed_phrase), bad = problem != null, lines = 4, keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password))
            when (problem) {
                null -> if (check.problem == null) Hint(say(R.string.import_ok, "n" to check.words.size), good = true)
                Phrase.Problem.WORD -> Hint(say(R.string.import_word, "word" to check.unknown.orEmpty()), bad = true)
                Phrase.Problem.LENGTH -> Hint(say(R.string.import_length, "n" to check.words.size), bad = true)
                Phrase.Problem.TON -> Hint(say(R.string.import_ton), bad = true)
                Phrase.Problem.PUBLIC -> Hint(say(R.string.import_public), bad = true)
                else -> Hint(say(R.string.import_checksum), bad = true)
            }
        }
        Note(say(R.string.import_warn_android), bad = true)
    }
}

@Composable
private fun Protect(model: WalletModel, gates: Gates, words: List<String>, importing: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var secure by remember { mutableStateOf(gates.deviceIsSecure(context)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { secure = gates.deviceIsSecure(context) }
    val title = say(if (importing) R.string.import_bar else R.string.new_wallet)
    if (!secure) return Page(title, onBack, {
        Action(say(R.string.no_lock_go), { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }, Modifier.fillMaxWidth())
        Action(say(R.string.back), onBack, Modifier.fillMaxWidth(), Look.PLAIN)
    }) {
        Box(Modifier.size(84.dp).background(colors.dangerTint, RoundedCornerShape(28.dp)), Alignment.Center) { Glyph(Icon.LOCK, colors.danger, 42.dp) }
        Heading(say(R.string.no_lock_title), say(R.string.no_lock_text))
    }
    Page(title, onBack, {
        Action(say(if (busy) R.string.working else R.string.protect_go), {
            busy = true
            error = null
            scope.launch {
                try { model.create(words, gates.make(context, context.say(R.string.prompt_create), context.say(R.string.prompt_create_sub))) } catch (e: Exception) { error = context.say(R.string.create_failed, "reason" to e.message.orEmpty()) }
                busy = false
            }
        }, Modifier.fillMaxWidth(), icon = Icon.FINGER, enabled = !busy)
    }) {
        if (!importing) StepName(3)
        Heading(say(R.string.protect_title), say(R.string.protect_text))
        error?.let { Note(it, bad = true) }
        Column { Promise(Icon.FINGER, R.string.protect_each_title, R.string.protect_each_text); Promise(Icon.LOCK, R.string.protect_keystore_title, R.string.protect_keystore_text); Promise(Icon.ALERT, R.string.protect_removed_title, R.string.protect_removed_text) }
    }
}

@Composable
private fun ColumnScope.Promise(icon: Icon, title: Int, text: Int) {
    Row(Modifier.padding(vertical = 14.dp), Arrangement.spacedBy(16.dp)) {
        Glyph(icon, colors.link, 26.dp)
        Column { Say(say(title), style = Type.strong); Say(say(text), style = Type.small, color = colors.textMuted) }
    }
    Divider()
}

fun deviceIsSecure(context: android.content.Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure
