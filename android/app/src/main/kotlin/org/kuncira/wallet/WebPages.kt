package org.kuncira.wallet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewMediaIntegrityApiStatusConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import org.kuncira.core.dapp.Dapps
import org.kuncira.core.dapp.originOf

/** The part of the browser that draws a page. Tests replace it, because they have no WebView. */
interface Page {
    val view: View
    fun load(url: String)
    fun reload()
    /** False when there is no earlier page. */
    fun back(): Boolean
    /** A page that nobody sees gets no time, and cannot take the keyboard. */
    fun show(on: Boolean)
    fun destroy()
}
interface Pages {
    /** Null when the phone's WebView is too old to keep a page apart from the wallet. */
    fun make(context: Context, browser: Browser): Page?
    /** Forgets everything that websites have stored. */
    fun clear(context: Context)
    /** The icon that the website of a listed app has given to the browser, if somebody has opened it before. */
    fun icon(context: Context, host: String): File?
}

/** Keeps the page while another screen is in front, and while the wallet is locked. */
class PageHolder(private val context: Context, private val pages: Pages, private val browser: Browser) {
    private var page: Page? = null
    private var loaded = 0
    private var lost = 0
    /** Null when this phone cannot show one. */
    fun page(): Page? {
        // One that crashed may do so again, so it waits until somebody asks for it.
        if (lost != browser.lost) { drop(); lost = browser.lost; loaded = browser.round }
        return page ?: pages.make(context, browser)?.also { page = it }
    }
    /** Loads what was asked for, once. */
    fun load() { if (loaded != browser.round) browser.wanted?.let { loaded = browser.round; page()?.load(it) } }
    fun drop() { page?.destroy(); page = null; loaded = 0 }
}

object WebPages : Pages {
    override fun make(context: Context, browser: Browser): Page? {
        val able = try { listOf(WebViewFeature.WEB_MESSAGE_LISTENER, WebViewFeature.DOCUMENT_START_SCRIPT).all(WebViewFeature::isFeatureSupported) && WebViewCompat.getCurrentWebViewPackage(context) != null } catch (_: RuntimeException) { false }
        return if (able) WebPage(context, browser) else null
    }
    override fun clear(context: Context) {
        folder(context).deleteRecursively()
        try {
            CookieManager.getInstance().run { removeAllCookies(null); flush() }
            WebStorage.getInstance().deleteAllData()
            WebView(context).run { clearCache(true); clearFormData(); destroy() }
        } catch (_: RuntimeException) { /* a phone without a WebView has nothing to clear */ }
    }
    override fun icon(context: Context, host: String): File? = File(folder(context), host).takeIf { it.exists() }
    private fun folder(context: Context) = File(context.noBackupFilesDir, "icons")
    internal fun keep(context: Context, host: String, icon: Bitmap) {
        if (Dapps.at(host) == null || icon.width < 32 || icon.width != icon.height || icon(context, host) != null) return
        try { folder(context).mkdirs(); File(folder(context), host).outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: IOException) { /* the letter stays */ }
    }
}

/** Android's own WebView, shut in as far as it goes. docs/threat-model.md says why. */
@SuppressLint("SetJavaScriptEnabled", "RequiresFeature") // apps are JavaScript, and WebPages checks the features
private class WebPage(private val context: Context, private val browser: Browser) : Page {
    override val view = WebView(context)
    private var gone = false

    init {
        view.settings.run {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            // Nothing on this phone is for a page to read.
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // A second window could cover the first, or hide whose page it is.
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            safeBrowsingEnabled = true
            mediaPlaybackRequiresUserGesture = true
        }
        // What newer versions have besides: no proof of the phone for websites, and no reports about advertisements.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEBVIEW_MEDIA_INTEGRITY_API_STATUS)) WebSettingsCompat.setWebViewMediaIntegrityApiStatus(view.settings, WebViewMediaIntegrityApiStatusConfig.Builder(WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_DISABLED).build())
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ATTRIBUTION_REGISTRATION_BEHAVIOR)) WebSettingsCompat.setAttributionRegistrationBehavior(view.settings, WebSettingsCompat.ATTRIBUTION_BEHAVIOR_DISABLED)
        // Only the icons of listed apps are kept.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOWNLOAD_FAVICONS_ENABLED)) WebSettingsCompat.setDownloadFaviconsEnabled(view.settings, true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        // Requests of a service worker do not pass through the page that started it.
        ServiceWorkerController.getInstance().run {
            serviceWorkerWebSettings.run { allowFileAccess = false; allowContentAccess = false }
            setServiceWorkerClient(object : ServiceWorkerClient() { override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? = refused(request) })
        }
        view.webViewClient = Client()
        view.webChromeClient = Chrome()
        // Without this, a WebView passes a download on to nobody. Said here on purpose, so that nobody adds it.
        view.setDownloadListener { _, _, _, _, _ -> browser.blocked = true }
        WebViewCompat.addWebMessageListener(view, "kunciraBridge", setOf("*")) { web, message, from, main, reply ->
            // The browser itself says who is talking. What sits inside a page is not the page, and counts for nothing.
            val origin = originOf(from.toString())
            if (main && origin != null) {
                web.url?.let(browser::arrived)
                message.data?.let { text -> browser.receive(origin, text) { answer -> if (!gone) reply.postMessage(answer) } }
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, context.assets.open("provider.js").bufferedReader().use { it.readText() }, setOf("*"))
    }

    override fun load(url: String) = view.loadUrl(url)
    override fun reload() { browser.failed = false; view.reload() }
    override fun back(): Boolean = (!gone && view.canGoBack()).also { if (it) view.goBack() }
    override fun show(on: Boolean) { if (gone) return; view.visibility = if (on) View.VISIBLE else View.INVISIBLE; if (on) view.onResume() else view.onPause() }
    override fun destroy() { if (gone) return; gone = true; view.stopLoading(); view.destroy() }

    /** Nothing leaves without encryption, also not to a server on this phone. */
    private fun refused(request: WebResourceRequest): WebResourceResponse? = if (request.url.scheme != "http") null else WebResourceResponse("text/plain", "utf-8", 403, "Not encrypted", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (url.scheme == "https") return false
            when {
                !request.isForMainFrame -> { }
                url.scheme == "http" -> view.loadUrl(url.buildUpon().scheme("https").build().toString())
                // The way in for apps that speak to Kuncira through a link instead of a code. A page cannot follow it by itself.
                url.scheme == "jabat" && request.hasGesture() -> browser.link = url.toString()
                // Every other link would leave for another app, and could name one that looks like this wallet.
                else -> browser.blocked = true
            }
            return true
        }
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = refused(request)
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { browser.started() }
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) { browser.arrived(url) }
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) { if (request.isForMainFrame) browser.failed = true }
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) { handler.cancel(); if (error.url == view.url || view.url == null) browser.failed = true }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { destroy(); browser.crashed(); return true }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) { browser.progress = newProgress }
        override fun onReceivedIcon(view: WebView, icon: Bitmap) { browser.host?.let { WebPages.keep(context, it, icon) } }
        // A window of the page would look like one of the wallet.
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = true.also { result.cancel() }
        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = true.also { result.cancel() }
        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult) = true.also { result.cancel() }
        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult) = true.also { result.confirm() }
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = false
        // The wallet has the camera for codes. A page never gets it, nor a file or a place.
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
        override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams) = true.also { filePathCallback.onReceiveValue(null) }
    }
}
