package org.kuncira.wallet.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import kotlinx.serialization.Serializable
import org.kuncira.core.AddressCheck
import org.kuncira.core.Network
import org.kuncira.core.Networks
import org.kuncira.wallet.Gates
import org.kuncira.wallet.PageHolder
import org.kuncira.wallet.Pages
import org.kuncira.wallet.PasswordManager
import org.kuncira.wallet.R
import org.kuncira.wallet.Stage
import org.kuncira.wallet.WalletModel
import org.kuncira.wallet.WebPages

@Serializable
sealed interface Screen : NavKey {
    @Serializable data object Home : Screen
    @Serializable data object Browser : Screen
    @Serializable data object History : Screen
    @Serializable data object Settings : Screen
    @Serializable data class Coin(val id: String) : Screen
    @Serializable data class Receive(val network: String? = null) : Screen
    @Serializable data class Send(val id: String? = null) : Screen
    @Serializable data class Scan(val network: String) : Screen
    @Serializable data class Transaction(val key: String) : Screen
    @Serializable data object AddToken : Screen
    @Serializable data object Seed : Screen
    @Serializable data object Servers : Screen
    @Serializable data object Shown : Screen
    @Serializable data object FullHistory : Screen
    @Serializable data object Licenses : Screen
    @Serializable data object Notices : Screen
    @Serializable data object ScanApp : Screen
    @Serializable data object Connect : Screen
    @Serializable data object Apps : Screen
    @Serializable data object Permissions : Screen
}

@Composable
fun App(model: WalletModel, gates: Gates, passwords: PasswordManager, pages: Pages = WebPages) = KunciraTheme {
    val context = LocalContext.current
    val holder = remember(model) { PageHolder(context, pages, model.browser) }
    DisposableEffect(holder) { onDispose(holder::drop) }
    LaunchedEffect(model.browser.wanted == null) { if (model.browser.wanted == null) holder.drop() }
    // The opening stays below until the next screen has covered it, so the logo does not flicker.
    AnimatedContent(model.opening, transitionSpec = { fadeIn(tween(220)) togetherWith ExitTransition.KeepUntilTransitionsFinished }) { opening ->
        if (opening) Opening(model::opened) else when (model.stage) {
            Stage.STARTING -> Box(Modifier.fillMaxSize().background(colors.band))
            Stage.EMPTY -> Onboarding(model, gates, passwords)
            Stage.LOCKED -> Locked(model, gates)
            Stage.BROKEN -> Broken(model)
            Stage.OPEN -> key(model.addresses.isEmpty()) { if (model.addresses.isNotEmpty()) Open(model, gates, passwords, pages, holder) }
        }
    }
}

/** One screen takes the place of another at once. */
private val still = ContentTransform(EnterTransition.None, ExitTransition.None)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Open(model: WalletModel, gates: Gates, passwords: PasswordManager, pages: Pages, holder: PageHolder) = Box {
    val stack = rememberNavBackStack(*if (model.browser.reopen) arrayOf(Screen.Home, Screen.Browser) else arrayOf(Screen.Home))
    var scanned by remember { mutableStateOf<AddressCheck.Valid?>(null) }
    fun back() { if (stack.size > 1) stack.removeLastOrNull() }
    fun go(screen: Screen) { if (stack.lastOrNull() != screen) stack.add(screen) }
    fun tab(screen: Screen) { stack.clear(); stack.add(Screen.Home); if (screen != Screen.Home) stack.add(screen) }
    fun scan(network: Network) { scanned = null; go(Screen.Scan(network.id)) }
    /** The camera can read a code again before its screen is gone. Only the first answer closes it. A second one would close the screen below as well. */
    fun found(on: Screen.Scan, address: AddressCheck.Valid) { if (stack.lastOrNull() == on) { scanned = address; back() } }
    fun linked(on: Screen, link: String) { if (stack.lastOrNull() == on) { if (on == Screen.ScanApp) back(); model.apps.open(link); go(Screen.Connect) } }
    LaunchedEffect(model.browser.link) { model.browser.link?.let { model.browser.link = null; linked(Screen.Browser, it) } }
    val current = stack.lastOrNull()
    // What a request covers must not be there for a screen reader either.
    Column(Modifier.fillMaxSize().background(colors.background).then(if (model.covered) Modifier.clearAndSetSemantics { } else Modifier)) {
        Box(Modifier.weight(1f)) {
            // Without these, a screen fades for most of a second when it closes, and shrinks to a small picture of itself under the finger that swipes back.
            NavDisplay(stack, onBack = ::back, popTransitionSpec = { still }, predictivePopTransitionSpec = { still }, entryProvider = entryProvider {
                entry<Screen.Home> { Home(model, ::go) }
                entry<Screen.Browser>(metadata = NavDisplay.transitionSpec { still }) { Browse(model, pages, holder) }
                entry<Screen.History>(metadata = NavDisplay.transitionSpec { still }) { History(model, ::go) }
                entry<Screen.Settings>(metadata = NavDisplay.transitionSpec { still }) { SettingsPage(model, passwords, ::go) }
                entry<Screen.Coin> { Coin(model, it.id, ::go, ::back) }
                entry<Screen.Receive> { entry -> Receive(model, entry.network, ::go, ::back) }
                entry<Screen.Send> { entry -> Send(model, gates, entry.id, scanned, ::scan, ::back, { holding, hash -> tab(Screen.Home); model.history.find { it.hash == hash && it.networkId == holding.network.id }?.let { go(Screen.Transaction(it.key)) } }, { go(Screen.Receive(it)) }) }
                entry<Screen.Scan> { entry -> Scan(checkNotNull(Networks.byId(entry.network)), ::back) { found(entry, it) } }
                entry<Screen.Transaction> { TransactionPage(model, it.key) { tab(Screen.Home) } }
                entry<Screen.AddToken> { AddToken(model, scanned?.address, ::scan, { scanned = null; back() }) }
                entry<Screen.Seed> { SeedPage(model, gates, ::back) }
                entry<Screen.Shown> { Shown(model, ::back) }
                entry<Screen.Servers> { Servers(model, ::back) }
                entry<Screen.FullHistory> { FullHistory(model, ::back) { tab(Screen.History) } }
                entry<Screen.Licenses> { Licenses(::back) }
                entry<Screen.Notices> { Notices(model, ::go, ::back) }
                entry<Screen.ScanApp> { ScanApp(::back) { linked(Screen.ScanApp, it) } }
                entry<Screen.Connect> { Connect(model, gates, { go(Screen.ScanApp) }, ::back) { back(); go(Screen.Apps) } }
                entry<Screen.Apps> { ConnectedApps(model, ::go, ::back) }
                entry<Screen.Permissions> { Permissions(model, ::back) }
            })
        }
        // Forms take the whole screen, as in the design.
        val typing = current is Screen.Browser && WindowInsets.isImeVisible
        if (current is Screen.Home || (current is Screen.Browser && !typing) || current is Screen.History || current is Screen.Settings) NavigationBar(containerColor = colors.surface) {
            for ((screen, icon, name) in listOf(Triple(Screen.Home, Icon.WALLET, R.string.wallet), Triple(Screen.Browser, Icon.GLOBE, R.string.browser), Triple(Screen.History, Icon.CLOCK, R.string.history), Triple(Screen.Settings, Icon.GEAR, R.string.settings))) {
                val chosen = current == screen
                NavigationBarItem(chosen, { tab(screen) }, { Glyph(icon, if (chosen) colors.link else colors.textMuted, 24.dp) }, label = {
                    // Four names have to fit next to each other, so these stop growing before the rest of the text does.
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.1f))) { Say(say(name), lines = 1, style = if (chosen) Type.group else Type.small, color = if (chosen) colors.text else colors.textMuted) }
                }, colors = NavigationBarItemDefaults.colors(indicatorColor = colors.accentTint))
            }
        }
    }
    Requests(model, gates, ::go)
}
