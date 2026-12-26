package org.kuncira.wallet.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.kuncira.core.Amount
import org.kuncira.core.Holding
import org.kuncira.core.Separators
import org.kuncira.wallet.R
import org.kuncira.wallet.activity

private val LocalPalette = staticCompositionLocalOf { LightPalette }
val colors: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

private fun family(resource: Int) = FontFamily(listOf(400, 500, 600, 700, 800).map { Font(resource, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })
private val sans = family(R.font.plus_jakarta_sans)
private val mono = family(R.font.jetbrains_mono)

object Type {
    // Joined letters such as fl would make addresses hard to compare.
    private val base = TextStyle(fontFamily = sans, fontSize = 16.sp, lineHeight = 24.sp, fontFeatureSettings = "'tnum' 1, 'liga' 0")
    val body = base
    val strong = base.copy(fontWeight = FontWeight.Bold)
    val label = base.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp)
    val small = base.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val group = base.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 20.sp)
    val bar = base.copy(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 28.sp)
    val section = base.copy(fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 26.sp)
    val title = base.copy(fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.02).em, lineBreak = LineBreak.Heading)
    val hero = base.copy(fontWeight = FontWeight.Bold, fontSize = 38.sp, lineHeight = 42.sp, letterSpacing = (-0.03).em)
    val money = base.copy(fontWeight = FontWeight.Bold, fontSize = 44.sp, lineHeight = 50.sp, letterSpacing = (-0.03).em)
    val address = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
fun KunciraTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) DarkPalette else LightPalette
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.button, onPrimary = p.onButton, primaryContainer = p.accentTint, onPrimaryContainer = p.text, secondaryContainer = p.accentTint, onSecondaryContainer = p.text,
        background = p.background, onBackground = p.text, surface = p.background, onSurface = p.text, surfaceVariant = p.surface, onSurfaceVariant = p.textMuted,
        surfaceContainer = p.surface, surfaceContainerLow = p.surface, surfaceContainerHigh = p.surface, surfaceContainerHighest = p.divider,
        outline = p.fieldBorder, outlineVariant = p.divider, error = p.danger, errorContainer = p.dangerTint, onErrorContainer = p.danger,
    )
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(colorScheme = scheme, content = content) }
}

/** Makes the clock and icons of the status bar readable on the green band, or on the background. It waits until the screen is the one in front, because a swipe back prepares the screen below too, and can still be called off. */
@Composable
fun StatusBar(onBand: Boolean) {
    val window = LocalContext.current.activity().window
    val dark = !onBand && colors === LightPalette
    LifecycleResumeEffect(dark) {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = dark
        onPauseOrDispose { }
    }
}

// --- sentences and numbers ---

private fun fill(text: String, values: Array<out Pair<String, Any>>) = values.fold(text) { all, (name, value) -> all.replace("{$name}", value.toString()) }
/** The shared sentences name their gaps, such as {amount}. */
@Composable fun say(@StringRes id: Int, vararg values: Pair<String, Any>): String = fill(stringResource(id), values)
fun Context.say(@StringRes id: Int, vararg values: Pair<String, Any>): String = fill(getString(id), values)

val language: Locale @Composable @ReadOnlyComposable get() = LocalConfiguration.current.locales[0]
val separators: Separators @Composable @ReadOnlyComposable get() = if (language.language in setOf("in", "id")) Separators('.', ',') else Separators(',', '.')

@Composable fun dollars(cents: BigInteger): String = Amount.cents(cents, separators).let { if (separators.decimal == ',') "US$ $it" else "$$it" }
@Composable fun worth(holding: Holding, amount: BigInteger = holding.balance): String? = holding.cents(amount)?.let { dollars(it) }
@Composable fun amountOf(holding: Holding): String = Amount.show(holding.balance, holding.decimals, separators)
@Composable private fun time(at: Long, pattern: String): String = DateTimeFormatter.ofPattern(pattern, language).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
@Composable fun showDay(at: Long) = time(at, "d MMM")
@Composable fun showTime(at: Long) = time(at, if (separators.decimal == ',') "HH.mm" else "HH:mm")
/** With seconds, for something that happens now. */
@Composable fun showClock(at: Long) = time(at, if (separators.decimal == ',') "HH.mm.ss" else "HH:mm:ss")
@Composable fun showExact(at: Long) = time(at, if (separators.decimal == ',') "d MMM yyyy, HH.mm.ss" else "d MMM yyyy, HH:mm:ss")
@Composable fun showMoment(at: Long) = time(at, if (separators.decimal == ',') "d MMM yyyy, HH.mm" else "d MMM yyyy, HH:mm")

@Composable
fun listOfNames(names: List<String>): String = android.icu.text.ListFormatter.getInstance(language).format(names)
