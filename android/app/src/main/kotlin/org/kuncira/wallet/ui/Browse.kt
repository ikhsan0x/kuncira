package org.kuncira.wallet.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kuncira.core.dapp.Dapp
import org.kuncira.core.dapp.Dapps
import org.kuncira.core.dapp.hostOf
import org.kuncira.core.dapp.readAddress
import org.kuncira.wallet.Browser
import org.kuncira.wallet.PageHolder
import org.kuncira.wallet.Pages
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel

@Composable
fun Browse(model: WalletModel, pages: Pages, holder: PageHolder) = if (model.browser.wanted == null) StartPage(model.browser, pages) else OpenPage(model, holder)

// --- the start page ---

private val GROUPS = mapOf("swap" to R.string.dapps_swap, "lend" to R.string.dapps_lend, "earn" to R.string.dapps_earn, "bridge" to R.string.dapps_bridge, "more" to R.string.dapps_more)
/** A logo, with the [room] around one that has no background of its own. The [tile] is white like most of their sites, unless the logo comes with another color. */
internal class Mark(val picture: Int, val room: Int = 0, val tile: Color = Color.White)
/** Where each is from, and who allows it, is in docs/dapps.md. */
internal val LOGOS = mapOf(
    "aave" to Mark(R.drawable.dapp_aave), "aero" to Mark(R.drawable.dapp_aero, 0, Color(0xFFF1F1F1)), "across" to Mark(R.drawable.dapp_across, 8), "compound" to Mark(R.drawable.dapp_compound), "cow" to Mark(R.drawable.dapp_cow), "curve" to Mark(R.drawable.dapp_curve, 8),
    "ens" to Mark(R.drawable.dapp_ens), "ethena" to Mark(R.drawable.dapp_ethena, 8), "etherfi" to Mark(R.drawable.dapp_etherfi, 6), "gmx" to Mark(R.drawable.dapp_gmx, 2), "jumper" to Mark(R.drawable.dapp_jumper),
    "kyberswap" to Mark(R.drawable.dapp_kyberswap), "lido" to Mark(R.drawable.dapp_lido), "morpho" to Mark(R.drawable.dapp_morpho), "oneinch" to Mark(R.drawable.dapp_oneinch), "opensea" to Mark(R.drawable.dapp_opensea, 6), "pancake" to Mark(R.drawable.dapp_pancake),
    "pendle" to Mark(R.drawable.dapp_pendle, 6), "relay" to Mark(R.drawable.dapp_relay, 10), "revoke" to Mark(R.drawable.dapp_revoke), "sky" to Mark(R.drawable.dapp_sky, 7), "spark" to Mark(R.drawable.dapp_spark, 5),
    "stargate" to Mark(R.drawable.dapp_stargate, 0, Color(0xFF111111)), "uniswap" to Mark(R.drawable.dapp_uniswap), "venus" to Mark(R.drawable.dapp_venus, 11),
)

@Composable
private fun StartPage(browser: Browser, pages: Pages) {
    StatusBar(onBand = false)
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    val words = text.trim()
    val address = readAddress(words)
    val groups = Dapps.groups.map { g -> g to g.apps.filter { words.isEmpty() || it.name.contains(words, ignoreCase = true) || it.host.contains(words, ignoreCase = true) } }.filter { it.second.isNotEmpty() }
    fun open(url: String) { focus.clearFocus(); browser.go(url) }
    Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp, 24.dp), Arrangement.spacedBy(16.dp)) {
        Say(say(R.string.browser), Modifier.semantics { heading() }, Type.title)
        Field(text, { text = it }, say(R.string.browser_field), keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), leading = { Glyph(Icon.SEARCH, colors.textMuted) },
            onDone = { (address ?: groups.flatMap { it.second }.singleOrNull()?.url)?.let(::open) }, trailing = if (text.isEmpty()) null else ({ RoundAction(Icon.X, say(R.string.search_clear), { text = "" }, colors.textMuted) }))
        if (address != null) Action(say(R.string.browser_open, "host" to hostOf(address).orEmpty()), { open(address) }, Modifier.fillMaxWidth(), Look.LINE, Icon.GLOBE)
        else if (groups.isEmpty()) Say(say(R.string.browser_none), color = colors.textMuted)
        for ((group, apps) in groups) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Say(say(GROUPS.getValue(group.id)), Modifier.semantics { heading() }, Type.group, colors.link)
            Tiles(apps, pages) { open(it.url) }
        }
        val day = LocalDate.parse(Dapps.checked).format(DateTimeFormatter.ofPattern("d MMM yyyy", language))
        Say(say(R.string.browser_about, "date" to day), style = Type.small, color = colors.textMuted)
    }
}

/** As many next to each other as there is room for, and fewer when the text is large. */
@Composable
private fun Tiles(apps: List<Dapp>, pages: Pages, onOpen: (Dapp) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = (maxWidth / (84.dp * LocalDensity.current.fontScale)).toInt().coerceIn(2, 8)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (row in apps.chunked(columns)) Row {
            for (app in row) Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { onOpen(app) }.padding(vertical = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                Logo(app, pages)
                Say(app.name, Modifier.fillMaxWidth(), Type.small.copy(fontSize = 13.sp), align = TextAlign.Center, lines = 1)
            }
            repeat(columns - row.size) { Box(Modifier.weight(1f)) }
        }
    }
}

/** The name is written below, so the picture says nothing to a screen reader. */
@Composable
private fun Logo(app: Dapp, pages: Pages) {
    val shape = RoundedCornerShape(16.dp)
    val logo = LOGOS[app.logo]
    val context = LocalContext.current
    val icon by produceState<Bitmap?>(null, app.host) { if (logo == null) value = withContext(Dispatchers.IO) { pages.icon(context, app.host)?.let { BitmapFactory.decodeFile(it.path) } } }
    val kept = icon
    Box(Modifier.size(58.dp).clip(shape).background(logo?.tile ?: if (kept == null) colors.accentTint else Color.White).border(1.dp, colors.divider, shape), Alignment.Center) {
        if (logo != null) Image(painterResource(logo.picture), null, Modifier.fillMaxSize().padding(logo.room.dp), contentScale = ContentScale.Fit)
        else if (kept != null) Image(kept.asImageBitmap(), null, Modifier.fillMaxSize().padding(10.dp), contentScale = ContentScale.Fit)
        else Say(app.name.take(1).uppercase(), style = Type.bar.copy(fontSize = 24.sp, fontWeight = FontWeight.ExtraBold), color = colors.link)
    }
}

// --- a page ---

@Composable
private fun OpenPage(model: WalletModel, holder: PageHolder) {
    val browser = model.browser
    StatusBar(onBand = false)
    val page = remember(browser.lost) { holder.page() }
    var asking by remember { mutableStateOf(false) }
    val covered = model.covered
    BackHandler { if (page?.back() != true) browser.close() }
    LaunchedEffect(page, browser.round) { holder.load() }
    LifecycleResumeEffect(page, covered) {
        browser.front = true
        page?.show(!covered)
        onPauseOrDispose { browser.front = false; page?.show(false) }
    }
    Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().imePadding()) {
        val host = browser.host
        val site = browser.site
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundAction(Icon.X, say(R.string.browser_close), browser::close)
            // The browser itself says whose page this is. A long name keeps its end, because the end says who owns it.
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { asking = true }.padding(8.dp, 4.dp).semantics(mergeDescendants = true) { }) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (host != null) Glyph(Icon.LOCK, colors.textMuted, 15.dp, 2f)
                    androidx.compose.material3.Text(host ?: hostOf(browser.wanted.orEmpty()).orEmpty(), Modifier.semantics { testTag = "host" }, if (host == null) colors.textMuted else colors.text, style = Type.strong, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                }
                Say(if (site == null) say(R.string.browser_unconnected) else say(R.string.browser_connected, "account" to model.data.accounts.getOrNull(site.account).orEmpty()) + browser.network?.let { ", ${it.name}" }.orEmpty(), style = Type.small, color = if (site == null) colors.textMuted else colors.link, lines = 1)
            }
            RoundAction(Icon.REFRESH, say(R.string.browser_reload), { page?.reload() })
            RoundAction(Icon.MORE, say(R.string.browser_site), { asking = true })
        }
        Box(Modifier.fillMaxWidth().height(2.dp).background(colors.divider)) { if (browser.progress < 100) Box(Modifier.fillMaxWidth(browser.progress / 100f).height(2.dp).background(colors.link)) }
        if (browser.blocked || browser.muted) Box(Modifier.padding(12.dp, 10.dp)) {
            Note(say(if (browser.muted) R.string.browser_muted else R.string.browser_blocked)) { TextAction(say(if (browser.muted) R.string.browser_reload else R.string.close), { if (browser.muted) page?.reload() else browser.blocked = false }) }
        }
        if (page == null) Note(say(R.string.browser_old), bad = true)
        else Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) { // a page never paints over the bar that says whose it is
            // The same view comes back after another screen was in front, with the page as it was.
            key(page) { AndroidView({ (page.view.parent as? ViewGroup)?.removeView(page.view); page.view }, Modifier.fillMaxSize()) }
            if (browser.failed) Column(Modifier.fillMaxSize().background(colors.background).padding(20.dp, 40.dp), Arrangement.spacedBy(16.dp)) {
                Say(say(R.string.browser_failed))
                Action(say(R.string.retry), { browser.wanted?.let(browser::go) }, Modifier.fillMaxWidth(), Look.LINE, Icon.REFRESH)
            }
        }
    }
    if (asking) Site(model, { asking = false })
}

/** What the user can see and change about the open page. */
@Composable
private fun Site(model: WalletModel, onClose: () -> Unit) {
    val browser = model.browser
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val site = browser.site
    val host = browser.host.orEmpty()
    Sheet(onClose, host) {
        val listed = Dapps.at(host)
        if (listed != null) Note(say(R.string.visit_listed, "app" to listed.name), icon = Icon.CHECK) else Note(say(R.string.visit_unlisted))
        if (site == null) Say(say(R.string.browser_unconnected_text), color = colors.textMuted) else {
            Say(say(R.string.app_until, "account" to model.data.accounts.getOrNull(site.account).orEmpty(), "date" to showDay(site.expires)))
            Action(say(R.string.disconnect_app, "app" to site.name), { model.apps.disconnect(site.id) }, Modifier.fillMaxWidth(), Look.DANGER)
        }
        browser.url?.let { url -> TextAction(say(R.string.browser_outside), { onClose(); openLink(context, url) }, Icon.EXT) }
        Say(say(R.string.network), Modifier.semantics { heading() }, Type.group, colors.link)
        for (n in browser.networks) Row(Modifier.fillMaxWidth().selectable(n == browser.network, role = Role.RadioButton) { scope.launch { browser.use(n) } }.heightIn(min = 52.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            CoinBadge(n.name, 32.dp)
            Say(n.name, Modifier.weight(1f), Type.strong)
            if (n == browser.network) Glyph(Icon.CHECK, colors.link, 22.dp, 2.4f)
        }
    }
}
