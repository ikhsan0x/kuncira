package org.kuncira.wallet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import java.io.File
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.kuncira.core.dapp.originOf
import org.kuncira.core.parseForeign

/** Stands in for the WebView, which does not run in these tests. A page here is only what it asks for. */
class TestPages : Pages {
    var able = true
    var cleared = 0
    val loaded = mutableListOf<String>()
    var page: TestPage? = null
    override fun make(context: Context, browser: Browser): Page? = if (able) TestPage(context, browser).also { page = it } else null
    override fun clear(context: Context) { cleared++ }
    override fun icon(context: Context, host: String): File? = null

    inner class TestPage(context: Context, private val browser: Browser) : Page {
        var shown = false
        var gone = false
        private var last = 0L
        val answers = mutableMapOf<Long, JsonObject>()
        val events = mutableListOf<Pair<String, JsonElement>>()
        override val view = object : View(context) {
            private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
            /** A picture of some page, so that the frame around it can be judged. */
            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.WHITE)
                val u = resources.displayMetrics.density
                fun block(x: Float, y: Float, w: Float, h: Float, color: Int) { ink.color = color; canvas.drawRoundRect(x * u, y * u, (x + w) * u, (y + h) * u, 12 * u, 12 * u, ink) }
                ink.color = Color.rgb(40, 40, 48); ink.textSize = 22 * u; canvas.drawText("Halaman contoh", 24 * u, 60 * u, ink)
                for (i in 0..2) block(24f, 90f + i * 92, width / u - 48, 76f, Color.rgb(238, 239, 244))
                block(24f, 380f, width / u - 48, 52f, Color.rgb(90, 100, 230))
            }
        }
        override fun load(url: String) { loaded += url; arrive(url) }
        fun arrive(url: String) { browser.started(); browser.arrived(url) }
        override fun reload() { browser.started() }
        override fun back() = false
        override fun show(on: Boolean) { shown = on }
        override fun destroy() { gone = true }

        /** Sends a request like assets/provider.js does. */
        fun ask(method: String, params: String? = null, from: String = originOf(browser.url!!)!!): Long {
            val id = ++last
            browser.receive(from, buildJsonObject { put("id", id); put("method", method); params?.let { put("params", parseForeign(it)) } }.toString()) { hear(it) }
            return id
        }
        private fun hear(text: String) {
            val said = parseForeign(text).jsonObject
            if ("event" in said) events += said.getValue("event").jsonPrimitive.content to said.getValue("data") else answers[said.getValue("id").jsonPrimitive.long] = said
        }
        fun code(id: Long): Int? = (answers[id]?.get("error") as? JsonObject)?.get("code")?.let { it as JsonPrimitive }?.content?.toInt()
    }
}
