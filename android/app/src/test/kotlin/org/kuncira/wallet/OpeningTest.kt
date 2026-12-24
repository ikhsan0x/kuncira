package org.kuncira.wallet

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kuncira.core.Phrase
import org.kuncira.wallet.ui.App
import org.kuncira.wallet.vault.Gate
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "in-w412dp-h892dp-xhdpi", application = android.app.Application::class)
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
class OpeningTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val asked = mutableListOf<String>()
    private lateinit var model: WalletModel

    private fun launch(opening: Boolean = true) {
        val vault = object : AppTest.MemoryVault() { init { phrase = Phrase.create(12) } }
        val gates = object : Gates {
            override fun deviceIsSecure(context: android.content.Context) = true
            override fun make(context: android.content.Context, title: String, subtitle: String) = Gate { asked += title; false }
        }
        model = WalletModel(vault, AppTest.MemoryStore(), { "Utama" }, opening = opening)
        model.start()
        compose.mainClock.autoAdvance = false
        compose.setContent { App(model, gates, TestPasswords()) }
        compose.mainClock.advanceTimeByFrame()
    }
    private fun picture(name: String): Bitmap { captureScreenRoboImage("build/shots/$name.png"); return BitmapFactory.decodeFile("build/shots/$name.png") }

    @Test fun takesThreeSecondsAndThenAsksForTheFingerprint() {
        launch()
        val start = compose.mainClock.currentTime
        val film = System.getProperty("kuncira.film") == "true"
        val pictures = mutableMapOf<Long, Bitmap>()
        while (model.opening) {
            val now = compose.mainClock.currentTime - start
            if (film) captureScreenRoboImage("build/film/%04d.png".format(now / 16))
            else if (now % 496 < 16) pictures[now] = picture("Pembuka-%04d".format(now))
            assertTrue("no question while it plays", asked.isEmpty())
            assertTrue("still playing after $now ms", now < 3100)
            compose.mainClock.advanceTimeByFrame()
        }
        val length = compose.mainClock.currentTime - start
        assertTrue("$length ms", length in 2980..3040)
        // Something moves in every half second, and the first frame is as plain as the window before it.
        if (!film) for ((a, b) in pictures.values.zipWithNext()) assertFalse(a.sameAs(b))
        compose.mainClock.advanceTimeBy(400)
        assertEquals(listOf(compose.activity.getString(R.string.prompt_open)), asked)
    }

    @Test fun endsWhereTheLockScreenBegins() {
        launch()
        compose.mainClock.advanceTimeBy(2950)
        assertTrue(model.opening)
        val last = picture("Pembuka-akhir")
        compose.mainClock.advanceTimeBy(600)
        assertFalse(model.opening)
        val locked = picture("Pembuka-terkunci")
        val logo = compose.onNodeWithContentDescription("Kuncira").fetchSemanticsNode().boundsInRoot
        var different = 0
        for (y in logo.top.toInt()..logo.bottom.toInt()) for (x in logo.left.toInt()..logo.right.toInt()) {
            val (a, b) = last.getPixel(x, y) to locked.getPixel(x, y)
            if ((0..2).any { abs((a shr it * 8 and 255) - (b shr it * 8 and 255)) > 8 }) different++
        }
        assertEquals("pixels that jump", 0, different)
    }

    @Test fun aTapSkipsIt() {
        launch()
        compose.mainClock.advanceTimeBy(500)
        assertTrue(model.opening)
        compose.onNodeWithContentDescription("Kuncira").performTouchInput { down(center); up() }
        compose.mainClock.advanceTimeBy(300)
        assertFalse(model.opening)
        assertEquals(1, asked.size)
    }

    @Test fun staysAwayWhenThePhoneShowsNoAnimations() {
        launch(opening = false)
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, asked.size)
    }
}
