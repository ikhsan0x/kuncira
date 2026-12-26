package org.kuncira.wallet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import org.kuncira.core.Address
import org.kuncira.wallet.R

@Composable
fun Say(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, color: Color = colors.text, align: TextAlign? = null, lines: Int = Int.MAX_VALUE) =
    Text(text, modifier, color, style = style, textAlign = align, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Glyph(icon: Icon, color: Color = colors.text, size: Dp = 22.dp, weight: Float = 1.8f) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(Modifier.size(size)) { scale(this.size.width / 24f, Offset.Zero) { drawPath(path, color, style = Stroke(weight, cap = StrokeCap.Round, join = StrokeJoin.Round)) } }
}

/** The key drawing described in docs/account-key.md. Without an address the key is blank. */
@Composable
fun KeyMark(address: Address?, width: Dp, modifier: Modifier = Modifier, label: String? = null) {
    val path = remember(address) { keyPath(address?.depths() ?: List(7) { 0 }) }
    val color = colors.key
    Canvas(modifier.width(width).height(width * 37 / 119).then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })) {
        scale(size.width / 119f, Offset.Zero) { drawPath(path.first, color); drawPath(path.second, color) }
    }
}
private fun keyPath(depths: List<Int>): Pair<Path, Path> {
    val head = PathParser().parsePathString("M18.5 0.5a18 18 0 1 0 0 36a18 18 0 0 0 0 -36zM11.5 13.5a5 5 0 1 1 0 10a5 5 0 0 1 0 -10z").toPath().apply { fillType = PathFillType.EvenOdd }
    val blade = Path().apply {
        moveTo(30f, 10f); lineTo(109f, 10f); lineTo(117f, 17.5f); lineTo(112f, 27f)
        for (i in depths.indices.reversed()) { val x = 45f + i * 10; val y = 27f - depths[i] * 2.7f; lineTo(x + 4.4f, 27f); lineTo(x + 2.4f, y); lineTo(x - 2.4f, y); lineTo(x - 4.4f, 27f) }
        lineTo(36f, 27f); lineTo(36f, 31f); lineTo(30f, 31f); close()
    }
    return head to blade
}

/** The lower edge of the green band, cut like the account's key. */
@Composable
fun BandEdge(address: Address) {
    val band = colors.band
    Canvas(Modifier.fillMaxWidth().height(18.dp)) {
        val s = density
        val path = Path().apply {
            moveTo(0f, -1f); lineTo(0f, 18 * s)
            for (i in 0 until ceil(size.width / (56 * s)).toInt()) {
                val cut = address.depths(40)[i % 40] * 3.5f
                val x = i * 56 + 56 * .16f
                val w = 56 * .68f
                lineTo(x * s, 18 * s); lineTo((x + cut) * s, (18 - cut) * s); lineTo((x + w - cut) * s, (18 - cut) * s); lineTo((x + w) * s, 18 * s)
            }
            lineTo(size.width, 18 * s); lineTo(size.width, -1f); close()
        }
        drawPath(path, band)
    }
}

/** The whole address in groups of four, for comparing by eye. It is never cut: large text gets more rows. Screen readers hear it in one piece. */
@Composable
fun FullAddress(address: Address, modifier: Modifier = Modifier, size: Int = 16, color: Color = colors.text) {
    val style = Type.address.copy(fontSize = size.sp, lineHeight = (size * 1.35).sp)
    val strong = style.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.semantics(mergeDescendants = true) { contentDescription = address.text; testTag = "address" }) {
        val gap = 11.dp
        val groups = address.groups
        val columns = with(LocalDensity.current) {
            val first = measurer.measure(groups[0], strong).size.width
            val other = measurer.measure("0000", strong).size.width
            (5 downTo 1).first { n -> n == 1 || first + (n - 1) * (other + gap.roundToPx()) <= constraints.maxWidth }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (column in 0 until columns) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in column until groups.size step columns) Text(groups[i], color = color, style = if (i == 0 || i == groups.lastIndex) strong else style, softWrap = false)
            }
        }
    }
}

/** Shows what is chosen, and opens the list to choose from. */
@Composable
fun Select(label: String, badge: String, name: String, text: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.card)).background(colors.surface).clickable(role = Role.DropdownList, onClick = onClick).heightIn(min = 72.dp).padding(18.dp, 10.dp).semantics(mergeDescendants = true) { contentDescription = label }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        CoinBadge(badge, 42.dp)
        Column(Modifier.weight(1f)) { Say(name, style = Type.strong); Say(text, style = Type.small, color = colors.textMuted) }
        Glyph(Icon.DOWN, colors.textMuted)
    }

/** Two buttons next to each other, or below each other when the text is large. */
@Composable
fun Pair(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    if (maxWidth / LocalDensity.current.fontScale < 260.dp) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { first(Modifier.fillMaxWidth()); second(Modifier.fillMaxWidth()) }
    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { first(Modifier.weight(1f)); second(Modifier.weight(1f)) }
}

@Composable
fun CoinBadge(symbol: String, size: Dp = 40.dp) = Box(Modifier.size(size).background(colors.accentTint, CircleShape), Alignment.Center) { Say(symbol.take(1), style = Type.group.copy(fontWeight = FontWeight.ExtraBold), color = colors.link) }

enum class Look { MAIN, LINE, PLAIN, DANGER, BAND, BAND_LINE }

@Composable
fun Action(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, look: Look = Look.MAIN, icon: Icon? = null, enabled: Boolean = true) {
    val c = colors
    val (back, front) = when (look) {
        Look.MAIN -> c.button to c.onButton
        Look.LINE, Look.PLAIN -> Color.Transparent to c.link
        Look.DANGER -> Color.Transparent to c.danger
        Look.BAND -> c.onBand to c.band
        Look.BAND_LINE -> Color.Transparent to c.onBand
    }
    val shown = if (enabled) back else if (look == Look.BAND) c.onBandMuted else c.divider
    val ink = if (enabled) front else if (look == Look.BAND) c.band else c.textMuted
    val line = when (look) { Look.LINE -> c.fieldBorder; Look.DANGER -> c.danger; Look.BAND_LINE -> c.onBandMuted; else -> null }
    val shape = RoundedCornerShape(Radius.control)
    Row(
        modifier.defaultMinSize(minHeight = 56.dp).clip(shape).background(shown).then(if (line != null && enabled) Modifier.border(1.5.dp, line, shape) else Modifier)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (icon != null) Glyph(icon, ink, 22.dp, if (icon == Icon.FINGER) 1.5f else 2f)
        Say(text, style = Type.strong, color = ink, align = TextAlign.Center)
    }
}

@Composable
fun TextAction(text: String, onClick: () -> Unit, icon: Icon? = null, color: Color = colors.link) =
    Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = TouchTarget).padding(horizontal = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        if (icon != null) Glyph(icon, color, 18.dp, 2f)
        Say(text, style = Type.label, color = color)
    }

@Composable
fun RoundAction(icon: Icon, label: String, onClick: () -> Unit, color: Color = colors.text) =
    IconButton(onClick, Modifier.size(TouchTarget).semantics { contentDescription = label }) { Glyph(icon, color) }

@Composable
fun Note(text: String, bad: Boolean = false, icon: Icon = Icon.ALERT, actions: (@Composable RowScope.() -> Unit)? = null) {
    val ink = if (bad) colors.danger else colors.text
    Row(Modifier.fillMaxWidth().background(if (bad) colors.dangerTint else colors.accentTint, RoundedCornerShape(16.dp)).padding(16.dp, 14.dp).semantics { if (bad) liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp)) {
        Glyph(icon, ink, 20.dp)
        Column(Modifier.weight(1f)) { Say(text, style = Type.small, color = ink); if (actions != null) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), content = actions) }
    }
}

@Composable
fun Hint(text: String, bad: Boolean = false, good: Boolean = false) =
    Row(Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(8.dp)) {
        val ink = if (bad) colors.danger else if (good) colors.link else colors.textMuted
        if (bad || good) Glyph(if (bad) Icon.ALERT else Icon.CHECK, ink, 18.dp, 2.2f)
        Say(text, style = if (bad || good) Type.group.copy(fontWeight = FontWeight.SemiBold) else Type.small, color = ink)
    }

@Composable
fun Card(modifier: Modifier = Modifier, gap: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(Radius.card)).padding(18.dp), Arrangement.spacedBy(gap), content = content)

@Composable
fun Fact(name: String, value: String, last: Boolean = false) = Column {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(16.dp)) {
        Say(name, Modifier.weight(1f), Type.body.copy(fontSize = 15.sp), colors.textMuted)
        Say(value, Modifier.weight(1.3f), Type.label, align = TextAlign.End)
    }
    if (!last) HorizontalDivider(color = colors.divider)
}

@Composable
fun Heading(title: String, text: String? = null) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Say(title, Modifier.semantics { heading() }, Type.title)
    if (text != null) Say(text, color = colors.textMuted)
}

/** A screen with a back arrow. The content scrolls, and [bottom] stays at the end, below everything or at the edge of the screen. */
@Composable
fun Page(title: String, onBack: (() -> Unit)?, bottom: (@Composable ColumnScope.() -> Unit)? = null, gap: Dp = 20.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().navigationBarsPadding().imePadding()) {
        StatusBar(onBand = false)
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) RoundAction(Icon.BACK, say(R.string.back), onBack) else Spacer(Modifier.width(16.dp))
            Say(title, Modifier.padding(start = 4.dp).semantics { heading() }, Type.bar, lines = 1)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // At least as tall as the screen, so that the buttons sit at the bottom until the content needs the room.
            Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().heightIn(min = maxHeight).padding(20.dp, 8.dp, 20.dp, 20.dp), Arrangement.SpaceBetween) {
                Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), content = content)
                if (bottom != null) Column(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(10.dp), content = bottom)
            }
        }
    }

/** A Material 3 field with its label on the border. With [wrap] a long address stays visible as a whole. */
@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, bad: Boolean = false, mono: Boolean = false, wrap: Boolean = false, lines: Int = 1, keyboard: KeyboardOptions = KeyboardOptions.Default, leading: (@Composable () -> Unit)? = null, onDone: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) =
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), label = { Say(label, style = Type.small, color = if (bad) colors.danger else colors.textMuted) }, isError = bad, singleLine = lines == 1 && !wrap, minLines = lines,
        textStyle = (if (mono) Type.address.copy(fontSize = 14.sp) else Type.body).copy(color = colors.text), keyboardOptions = keyboard, keyboardActions = if (onDone == null) KeyboardActions.Default else KeyboardActions { onDone() }, leadingIcon = leading, trailingIcon = trailing, shape = RoundedCornerShape(Radius.field),
    )

@Composable
fun Divider() = HorizontalDivider(color = colors.divider)
