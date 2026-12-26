package org.kuncira.wallet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.math.BigInteger
import java.time.Duration
import javax.crypto.Cipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.kuncira.core.Address
import org.kuncira.core.evm.Etherscan
import org.kuncira.core.Networks
import org.kuncira.core.Phrase
import org.kuncira.wallet.ui.App
import org.kuncira.wallet.ui.say
import org.kuncira.wallet.vault.Gate
import org.kuncira.wallet.vault.KeyDestroyedException
import org.kuncira.wallet.vault.SeedVault
import org.kuncira.wallet.vault.StateStore
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Uses the whole app like a person does. Only the phone's keystore and its fingerprint prompt are replaced. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "in-w412dp-h892dp-xhdpi", application = android.app.Application::class)
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
abstract class AppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    open class MemoryVault : SeedVault {
        var phrase: List<String>? = null
        var destroyed = false
        override fun exists() = phrase != null
        override suspend fun save(phrase: List<String>, gate: Gate): Boolean = gate.pass(Cipher.getInstance("AES/GCM/NoPadding")).also { if (it) this.phrase = phrase }
        override suspend fun <T : Any> open(gate: Gate, use: (List<String>) -> T): T? = if (destroyed) throw KeyDestroyedException(null) else if (gate.pass(Cipher.getInstance("AES/GCM/NoPadding"))) use(phrase!!) else null
        override fun erase() { phrase = null; destroyed = false }
    }
    class MemoryStore : StateStore {
        var saved: ByteArray? = null
        override suspend fun read() = saved
        override suspend fun write(plain: ByteArray) { saved = plain }
        override fun erase() { saved = null }
    }
    protected class TestGates : Gates {
        var secure = true
        var answer = true
        var before: () -> Unit = {}
        val asked = mutableListOf<Pair<String, String>>()
        override fun deviceIsSecure(context: Context) = secure
        override fun make(context: Context, title: String, subtitle: String) = Gate { asked += title to subtitle; before(); answer }
    }

    protected val vault = MemoryVault()
    protected val store = MemoryStore()
    protected val gates = TestGates()
    protected val passwords = TestPasswords()
    protected val traffic = Chains.Traffic()
    protected lateinit var model: WalletModel
    protected val base = Networks.byId("base")!!
    protected val usdc = base.tokens.first { it.symbol == "USDC" }

    @Before fun chains() { Chains.ready }

    /** How much time passed since the last answer, in milliseconds. */
    protected var late = 0L
    protected val pages = TestPages()
    protected fun launch() {
        model = WalletModel(vault, store, { if (it == 0) text(R.string.main_account) else say(R.string.account_n, "n" to it + 1) }, traffic::connect, Etherscan(traffic.http), time = { System.currentTimeMillis() + late }, forgetWebsites = { pages.cleared++ })
        model.start()
        compose.setContent { App(model, gates, passwords, pages) }
        compose.waitForIdle()
    }
    protected fun text(id: Int) = compose.activity.getString(id)
    protected fun say(id: Int, vararg values: Pair<String, Any>) = compose.activity.say(id, *values)

    // --- helpers that read and touch the screen ---

    protected fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (condition()) return
            if (System.nanoTime() > end) throw AssertionError("Still waiting for: $what\n" + texts())
            Thread.sleep(10)
        }
    }
    protected fun wait(time: Duration) { compose.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(time); compose.waitForIdle() }
    protected fun texts() = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes(atLeastOneRootRequired = false).flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList<AnnotatedString>() } }.joinToString(" | ")
    protected fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    protected fun see(text: String) = until(text) { shown(text) }
    protected fun see(id: Int, vararg values: Pair<String, Any>) = see(say(id, *values))
    protected fun button(text: String): SemanticsNodeInteraction { see(text); return compose.onAllNodes(hasText(text) and hasClickAction()).onFirst() }
    protected fun press(text: String) { val b = button(text); try { b.performScrollTo() } catch (_: AssertionError) { } // some buttons are outside any scrolling part
        b.assertIsEnabled().performClick(); compose.waitForIdle() }
    protected fun press(id: Int, vararg values: Pair<String, Any>) = press(say(id, *values))
    protected fun pressIcon(id: Int) { compose.onAllNodes(hasContentDescription(text(id)) and hasClickAction()).onFirst().performClick(); compose.waitForIdle() }
    protected fun type(label: Int, value: String, vararg values: Pair<String, Any>) { val field = compose.onNode(hasText(say(label, *values)) and hasSetTextAction()); try { field.performScrollTo() } catch (_: AssertionError) { } // some fields are outside any scrolling part
        field.performTextReplacement(value); compose.waitForIdle() }
    protected fun typeAmount(value: String) { compose.onNode(hasTestTag("amount")).performTextReplacement(value); compose.waitForIdle() }
    /** Buttons of a request work only a moment after it appears. */
    protected fun approve(id: Int, vararg values: Pair<String, Any>) { see(id, *values); pass(700); press(id, *values) }
    protected fun bell(waiting: Int) { until("the bell") { compose.onAllNodes(hasContentDescription(say(R.string.notices_waiting, "n" to waiting)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }; compose.onAllNodes(hasContentDescription(say(R.string.notices_waiting, "n" to waiting)) and hasClickAction()).onFirst().performClick(); compose.waitForIdle() }
    protected fun shot(name: String) { compose.waitForIdle(); captureScreenRoboImage("build/shots/$name.png") }
    /** What the screen shows right now, in the middle of a movement too. */
    protected fun picture(name: String): Bitmap { captureScreenRoboImage("build/shots/$name.png"); return BitmapFactory.decodeFile("build/shots/$name.png")!! }
    /** Effects of a page count the time of the test, not the one of the phone. */
    protected fun pass(milliseconds: Long) { compose.mainClock.advanceTimeBy(milliseconds); compose.waitForIdle() }
    protected fun secret() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    protected fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

    protected fun opened(fund: (Address) -> Unit = {}): Address {
        vault.phrase = Phrase.create(12)
        val address = evmAddress(vault.phrase!!)
        fund(address)
        launch()
        until("open") { model.stage == Stage.OPEN && !model.loading }
        return address
    }
    protected fun usual(me: Address) {
        Chains.setNative("base", me, BigInteger("412400000000000000"))
        Chains.setToken("base", usdc.address, me, 842_500_000)
        Chains.setNative("ethereum", me, BigInteger("38100000000000000"))
        Chains.setNative("bnb", me, BigInteger("120000000000000000"))
    }


    /** Every group of the address must be readable, on any phone. */
    protected fun assertAddressIsWhole(address: Address = model.address) {
        until("the address") { compose.onAllNodes(hasTestTag("address"), useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        val groups = compose.onNodeWithTag("address", useUnmergedTree = true).onChildren().fetchSemanticsNodes()
        assertEquals(address.groups.size, groups.size)
        for (group in groups) {
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(group.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
            assertTrue(layouts.single().getLineRight(0) <= layouts.single().size.width + 1)
            assertFalse(layouts.single().isLineEllipsized(0))
            assertTrue(group.boundsInRoot.right <= compose.activity.resources.displayMetrics.widthPixels)
        }
    }
    protected fun eraseWallet() {
        val word = text(R.string.erase_word)
        button(text(R.string.erase_go)).assertIsNotEnabled()
        type(R.string.erase_ask, word.lowercase(), "word" to word)
        press(R.string.erase_go)
        see(if (passwords.available) R.string.pk_start else R.string.start_new)
        assertNull(vault.phrase)
        assertNull(store.saved)
    }
}
