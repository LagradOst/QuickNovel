package com.lagradost.quicknovel.network

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.util.Coroutines.main
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.net.URI
import kotlin.time.Duration.Companion.seconds

/**
 * Opens a visible WebView dialog on the current foreground Activity so the user
 * can solve interactive captchas or custom anti-bot challenges (such as Ranobes's
 * security check or interactive Cloudflare Turnstile).
 */
object CaptchaWebViewDialog {
    @Volatile
    var lastUserAgent: String? = null

    private val blockedTrackerHosts = setOf(
        "google-analytics.com",
        "googletagmanager.com",
        "googlesyndication.com",
        "doubleclick.net",
        "adtrafficquality.google",
        "sharethis.com",
        "count-server.sharethis.com",
        "fundingchoicesmessages.google.com"
    )

    private fun isBlockedTrackerUrl(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return blockedTrackerHosts.any { blocked ->
            host == blocked || host.endsWith(".$blocked")
        }
    }

    /**
     * Shows an interactive WebView dialog for [url] and suspends until [isChallengeResolved]
     * returns true for a loaded page, the user taps Done/Cancel, or [timeoutSeconds] elapses.
     *
     * Returns true if the challenge was solved (or user tapped Done), false otherwise.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolve(
        url: String,
        referer: String? = null,
        headers: Map<String, String> = emptyMap(),
        userAgent: String? = null,
        timeoutSeconds: Long = 120L,
        isChallengeResolved: (html: String, currentUrl: String) -> Boolean,
    ): Boolean {
        val activity = CommonActivity.activity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return false
        }

        val deferredResult = CompletableDeferred<Boolean>()
        var dialog: Dialog? = null
        var webView: WebView? = null

        fun cleanup() {
            main {
                runCatching { CookieManager.getInstance().flush() }
                runCatching { dialog?.dismiss() }
                dialog = null
                runCatching {
                    webView?.stopLoading()
                    webView?.destroy()
                }
                webView = null
            }
        }

        main {
            try {
                if (activity.isFinishing || activity.isDestroyed) {
                    deferredResult.complete(false)
                    return@main
                }

                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }

                val topBar = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(24, 16, 16, 16)
                    setBackgroundColor(Color.parseColor("#1E1E1E"))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val titleView = TextView(activity).apply {
                    text = "Verification Required"
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }

                val doneButton = Button(activity).apply {
                    text = "Done"
                    setOnClickListener {
                        runCatching { CookieManager.getInstance().flush() }
                        deferredResult.complete(true)
                    }
                }

                val cancelButton = Button(activity).apply {
                    text = "Cancel"
                    setOnClickListener {
                        deferredResult.complete(false)
                    }
                }

                topBar.addView(titleView)
                topBar.addView(doneButton)
                topBar.addView(cancelButton)

                val wv = WebView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        0,
                        1f
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true

                    lastUserAgent = settings.userAgentString
                    if (userAgent != null) {
                        settings.userAgentString = userAgent
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                }
                webView = wv

                class CaptchaBridge {
                    @JavascriptInterface
                    fun onPageLoaded(html: String, pageUrl: String) {
                        if (runCatching { isChallengeResolved(html, pageUrl) }.getOrDefault(false)) {
                            runCatching { CookieManager.getInstance().flush() }
                            deferredResult.complete(true)
                        }
                    }
                }
                wv.addJavascriptInterface(CaptchaBridge(), "NativeCaptcha")

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse? {
                        val webViewUrl = request.url.toString()
                        if (isBlockedTrackerUrl(webViewUrl)) {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                        if (!webViewUrl.contains("/cdn-cgi/") && !webViewUrl.contains("cloudflare")) {
                            val host = runCatching { URI(webViewUrl).host }.getOrNull()
                            if (!host.isNullOrBlank()) {
                                WebViewResolver.capturedHeaders[host] = request.requestHeaders
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, finishUrl: String?) {
                        super.onPageFinished(view, finishUrl)
                        if (finishUrl.isNullOrBlank() || finishUrl == "about:blank") return
                        view?.evaluateJavascript(
                            "(function(){try{NativeCaptcha.onPageLoaded(document.documentElement.outerHTML,window.location.href);}catch(e){}})();",
                            null
                        )
                    }
                }

                root.addView(topBar)
                root.addView(wv)

                val d = Dialog(activity, R.style.AlertDialogCustom).apply {
                    requestWindowFeature(Window.FEATURE_NO_TITLE)
                    setContentView(root)
                    setCancelable(true)
                    setOnCancelListener { deferredResult.complete(false) }
                    setOnDismissListener { deferredResult.complete(false) }
                }
                dialog = d
                d.show()
                d.window?.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )

                val requestHeaders = buildMap {
                    putAll(headers)
                    if (!referer.isNullOrBlank() && !containsKey("Referer")) {
                        put("Referer", referer)
                    }
                }
                wv.loadUrl(url, requestHeaders)
            } catch (e: Exception) {
                logError(e)
                deferredResult.complete(false)
            }
        }

        val solved = withTimeoutOrNull(timeoutSeconds.seconds) {
            deferredResult.await()
        } ?: false

        cleanup()
        return solved
    }
}
