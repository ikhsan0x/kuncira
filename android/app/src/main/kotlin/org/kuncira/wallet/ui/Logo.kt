package org.kuncira.wallet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import org.kuncira.wallet.R

/** How long the opening animation takes, in milliseconds. */
const val OPENING = 3000f

private fun parse(path: String): Path = PathParser().parsePathString(path).toPath()

private class LogoPaths {
    val symbol = parse(LogoShape.SYMBOL)
    val stem = parse(LogoShape.STEM)
    val shaft = parse(LogoShape.SHAFT)
    val leg = parse(LogoShape.LEG)
    val letters = LogoShape.LETTERS.map(::parse)
    val moving = Path()
}

private const val WIDTH = LogoShape.RIGHT - LogoShape.LEFT

/** The name with its symbol. Colors are for the green band. */
@Composable
fun Logo(width: Dp, modifier: Modifier = Modifier) {
    val paths = remember { LogoPaths() }
    val (brass, white) = colors.key to colors.onBand
    Canvas(modifier.width(width).height(width * LogoShape.SIZE / WIDTH).semantics { contentDescription = "Kuncira" }) {
        withTransform({ scale(size.width / WIDTH, size.width / WIDTH, Offset.Zero); translate(-LogoShape.LEFT, -LogoShape.TOP) }) {
            drawPath(paths.symbol, brass)
            paths.letters.forEach { drawPath(it, white) }
        }
    }
}

/** A green screen with the logo always in the same place, so that the lock screen continues where the opening ends. */
@Composable
fun LogoStage(logo: @Composable () -> Unit, modifier: Modifier = Modifier, below: @Composable BoxScope.() -> Unit) = Column(modifier.fillMaxSize().background(colors.band).statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
    Box(Modifier.weight(.42f).fillMaxWidth(), Alignment.BottomCenter) { logo() }
    Box(Modifier.weight(.58f).fillMaxWidth().padding(top = 34.dp), Alignment.TopCenter, content = below)
}

val LogoWidth = 236.dp

// --- the opening ---

private fun part(time: Float, from: Int, to: Int) = ((time - from) / (to - from)).coerceIn(0f, 1f)
private fun slowing(p: Float) = 1 - (1 - p).pow(3)
private fun smooth(p: Float) = if (p < .5f) 4 * p * p * p else 1 - (-2 * p + 2).pow(3) / 2
/** Goes a little too far and settles, like a lock that clicks. */
private fun click(p: Float) = 1 + 2.4f * (p - 1).pow(3) + 1.4f * (p - 1).pow(2)
private fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p

/**
 * The key slides into the stem and turns by 45 degrees. Its bit grows into the leg, and that makes the letter K.
 * Then the rest of the name follows. Taking [time] in milliseconds and nothing else, a frame always looks the same.
 */
private fun DrawScope.opening(time: Float, paths: LogoPaths, brass: Color, white: Color) {
    val unit = size.width / WIDTH
    val turn = click(part(time, 1330, 1800))
    val away = smooth(part(time, 1900, 2380))
    // The camera looks at the symbol first and at the whole name in the end.
    val focus = mix(mix(40f, 32f, smooth(part(time, 1330, 1800))), LogoShape.LEFT + WIDTH / 2, away)
    val zoom = unit * mix(2.3f, 1f, away)
    withTransform({ translate(size.width / 2, LogoShape.SIZE / 2 * unit); scale(zoom, zoom, Offset.Zero); translate(-focus, -(LogoShape.TOP + LogoShape.SIZE / 2)) }) {
        if (time >= 2000) { // from here on the symbol stands still
            drawPath(paths.symbol, brass)
            paths.letters.forEachIndexed { i, letter ->
                val rise = slowing(part(time, 2060 + 70 * i, 2400 + 70 * i))
                if (rise > 0) clipRect(0f, 0f, LogoShape.RIGHT + 8, 62f) { translate(top = 62 * (1 - rise)) { drawPath(letter, white) } }
            }
            return@withTransform
        }
        val stem = slowing(part(time, 0, 420))
        clipRect(0f, 60 - 56 * stem, 64f, 60f) { drawPath(paths.stem, brass) }
        val pivot = Offset(16f, 48f)
        rotate(45 * (1 - turn), pivot) {
            val out = mix(10f, 0f, smooth(part(time, 1060, 1290)))
            translate(out, -out) {
                val ring = smooth(part(time, 220, 720))
                val middle = (LogoShape.RING_OUTER + LogoShape.RING_INNER) / 2
                if (ring > 0) drawArc(brass, 135f, 360 * ring, false, Offset(LogoShape.RING_X - middle, LogoShape.RING_Y - middle), Size(2 * middle, 2 * middle), style = Stroke(LogoShape.RING_OUTER - LogoShape.RING_INNER))
                val shaft = slowing(part(time, 690, 980))
                if (shaft > 0) paths.moving.shape(brass, this, 40f to 16f, 48f to 24f, mix(48f, 16f, shaft) to mix(24f, 56f, shaft), mix(40f, 8f, shaft) to mix(16f, 48f, shaft))
                // It starts a little inside the shaft, so that no line shows between them.
                val bit = click(part(time, 890, 1090)) * 6
                val leg = smooth(part(time, 1640, 1980))
                val (short, long) = mix(bit, 16f, leg) to mix(bit, 24f, leg)
                if (bit > 0) paths.moving.shape(brass, this, 26f to 42f, 34f to 34f, 36 + long to 36 + long, 28 + short to 44 + short)
            }
        }
    }
}
private fun Path.shape(color: Color, scope: DrawScope, vararg points: Pair<Float, Float>) {
    rewind()
    points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }
    close()
    scope.drawPath(this, color)
}

/** Plays once when the app starts. A tap skips it. */
@Composable
fun Opening(onDone: () -> Unit) {
    val time = remember { mutableFloatStateOf(0f) }
    val paths = remember { LogoPaths() }
    val done by rememberUpdatedState(onDone)
    StatusBar(onBand = true)
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (time.floatValue < OPENING) time.floatValue = withFrameNanos { (it - start) / 1e6f }
        done()
    }
    val (brass, white) = colors.key to colors.onBand
    val skip = say(R.string.skip)
    LogoStage(
        { Canvas(Modifier.width(LogoWidth).height(LogoWidth * LogoShape.SIZE / WIDTH).semantics { contentDescription = "Kuncira" }) { opening(time.floatValue, paths, brass, white) } },
        Modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = skip) { done() },
    ) {
        Say(say(R.string.start_title1) + " " + say(R.string.start_title2), Modifier.graphicsLayer { alpha = smooth(part(time.floatValue, 2560, 2860)) }, Type.body.copy(fontSize = Type.section.fontSize), colors.onBandMuted)
    }
}
