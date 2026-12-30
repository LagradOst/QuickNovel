package com.lagradost.quicknovel.network

import android.annotation.SuppressLint
import android.webkit.*
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.util.Coroutines.main
import com.lagradost.nicehttp.requestCreator
import com.lagradost.quicknovel.BaseApplication.Companion.context
import com.lagradost.quicknovel.MainActivity.Companion.app
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.network.utils.CookiesUtils.saveHeadersForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.getHeadersForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.getAllCookiesForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.toCookieString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * An OkHttp interceptor that uses a shared hidden WebView to solve Cloudflare challenges
 * and extract dynamic content with lazy initialization, sequential mutex execution, and idle auto-destruction.
 * */
class WebViewResolver(
    val interceptUrl: Regex? = null,
    val additionalUrls: List<Regex> = emptyList(),
    val userAgent: String? = null,
    val useOkhttp: Boolean = false,
    val selectorToFinish: String? = null,
    val scriptToFinish: String? = null,
){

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

    /** Common binary/asset extensions to block in the WebView to save bandwidth and speed up bypass. */
    private val blacklistedExtensions = setOf(
        "jpg", "png", "webp", "mpg", "mpeg", "jpeg", "webm",
        "mp4", "mp3", "gifv", "flv", "asf", "mov", "mng",
        "mkv", "ogg", "avi", "wav", "woff2", "woff", "ttf",
        "vtt", "srt", "ts", "gif"
    )

    /** Utility to check if a URL belongs to a blocked tracker host. */
    private fun isBlockedTrackerUrl(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return blockedTrackerHosts.any { blocked ->
            host == blocked || host.endsWith(".$blocked")
        }
    }

    companion object {
        val capturedHeaders = ConcurrentHashMap<String, Map<String, String>>()

        /** Regex to parse Content-Type and Charset from HTTP headers. */
        val CONTENT_TYPE_REGEX = Regex("""(.*);(?:.*charset=(.*)(?:|;)|)""")

        // Shared WebView Singleton State
        private val mutex = Mutex()
        //This is only created when needed and is automatically destroyed after 3 minutes
        @SuppressLint("StaticFieldLeak")
        private var sharedWebView: WebView? = null
        private var idleDestructionJob: Job? = null
        private val scope = CoroutineScope(Dispatchers.Main + Job())
        @SuppressLint("SetJavaScriptEnabled")
        private fun getOrCreateWebView(ctx: android.content.Context): WebView {
            idleDestructionJob?.cancel()
            idleDestructionJob = null

            return sharedWebView ?: run {
                println("Initializing shared background WebView")
                WebView.setWebContentsDebuggingEnabled(true)
                WebView(ctx.applicationContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    layoutParams = android.view.ViewGroup.LayoutParams(1080, 1920)
                    measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY)
                    )
                    layout(0, 0, 1080, 1920)

                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    sharedWebView = this
                }
            }
        }

        private fun scheduleIdleDestruction() {
            idleDestructionJob?.cancel()
            idleDestructionJob = scope.launch {
                delay(3.minutes)
                mutex.withLock {
                    sharedWebView?.let { wv ->
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.destroy()
                        println("Destroyed shared WebView due to inactivity timeout")
                    }
                    sharedWebView = null
                }
            }
        }
    }

    suspend fun getWellFormedRequest(
        request: Request,
        requestCallBack: (Request) -> Boolean = { false }
    ): Request {
        resolveUsingWebView(request, requestCallBack)

        val cookies = getAllCookiesForUrl(request.url)
        val headerMap = (capturedHeaders[request.url.host] ?: getHeadersForUrl(request.url)).toMutableMap()

        request.headers.forEach { (k, v) ->
            if(!v.contains(USER_AGENT, true))
                headerMap[k] = v
        }

        return request.newBuilder()
            .headers(okhttp3.Headers.Builder().apply {
                headerMap.forEach { (k, v) ->
                    if (!k.equals("Cookie", ignoreCase = true)) {
                        add(k, v)
                    }
                }
                if (cookies.isNotEmpty()) {
                    add("Cookie", cookies.toCookieString())
                }
            }.build())
            .build()
    }

    suspend fun getHtml(
        url: String,
        referer: String? = null,
        method: String = "GET",
        requestCallBack: (Request) -> Boolean = { false },
    ) = resolveUsingWebView(requestCreator(method, url, referer = referer),requestCallBack).first as? String

    /**
     * Resolves the Cloudflare challenge and optionally extracts content.
     * @param requestCallBack asynchronously return matched requests by either interceptUrl or additionalUrls. If true, destroy WebView.
     * @return the final request (by interceptUrl) and all the collected urls (by additionalUrls), or the extracted script String.
     * */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolveUsingWebView(
        request: Request,
        requestCallBack: (Request) -> Boolean = { false }
    ): Pair<Any?, List<Request>> {
        return mutex.withLock {
            val url = request.url.toString()
            val ctx = context ?: throw RuntimeException("No base context in WebViewResolver")
            var fixedRequest: Request? = request
            val deferredResponse = CompletableDeferred<Pair<Any?, List<Request>>>()
            val extraRequestList = mutableListOf<Request>()

            println("Initial web-view request: $url")

            main {
                try {
                    val webView = getOrCreateWebView(ctx)
                    (webView.parent as? android.view.ViewGroup)?.removeView(webView)

                    val alertDialog = androidx.appcompat.app.AlertDialog.Builder(ctx)
                        .setTitle("WebView Resolver")
                        .setView(webView)
                        .setCancelable(true)
                        .setOnCancelListener {
                            if (deferredResponse.isActive) {
                                deferredResponse.complete(fixedRequest to extraRequestList)
                            }
                        }
                        .create()

                    try {
                        alertDialog.show()
                    } catch (e: Exception) {
                        logError(e)
                    }

                    deferredResponse.invokeOnCompletion {
                        main {
                            try {
                                alertDialog.dismiss()
                            } catch (e: Exception) {
                                logError(e)
                            }
                        }
                    }

                    if (userAgent != null) {
                        webView.settings.userAgentString = userAgent
                    }

                    class MyJavaScriptInterface {
                        @JavascriptInterface
                        fun onElementFound(html: String) {
                            saveHeadersForUrl(request.url, capturedHeaders[request.url.host])
                            if (deferredResponse.isActive) {
                                deferredResponse.complete(html to extraRequestList)
                            }
                        }
                    }
                    webView.addJavascriptInterface(MyJavaScriptInterface(), "NativeAndroid")

                    webView.webViewClient = object : WebViewClient() {
                        /**
                         * Called for every sub-resource request (scripts, images, AJAX).
                         * We use this to block garbage, capture headers, and share the OkHttp state.
                         */
                        override fun shouldInterceptRequest(
                            view: WebView,
                            rq: WebResourceRequest
                        ): WebResourceResponse? = runBlocking {
                            val webViewUrl = rq.url.toString()
                            if (isBlockedTrackerUrl(webViewUrl)) {
                                return@runBlocking WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    ByteArrayInputStream(ByteArray(0))
                                )
                            }

                            println("Loading WebView URL: $webViewUrl")
                            val req = rq.toRequest()

                            if (webViewUrl.trimEnd('/').equals(url.trimEnd('/'), true)) {
                                capturedHeaders[webViewUrl.toHttpUrl().host] = rq.requestHeaders
                                fixedRequest = req
                            }

                            // Check if this request matches our target URL
                            if (interceptUrl?.containsMatchIn(webViewUrl) == true) {
                                fixedRequest = req
                                if (deferredResponse.isActive) {
                                    deferredResponse.complete(req to extraRequestList)
                                }
                                return@runBlocking null
                            }

                            // Track additional interesting URLs
                            if (additionalUrls.any { it.containsMatchIn(webViewUrl) }) {
                                extraRequestList.add(req)

                                // If callback returns true (e.g., "I found what I wanted"), signal completion
                                if (requestCallBack(req)) {
                                    if (deferredResponse.isActive) {
                                        deferredResponse.complete(fixedRequest to extraRequestList)
                                    }
                                }
                            }

                            val extension = (rq.url.path ?: "").substringAfterLast('.', "").lowercase()

                            // Optionally route WebView requests through OkHttp to sync cookies/state
                            return@runBlocking try {
                                when {
                                    blacklistedExtensions.contains(extension) || webViewUrl.endsWith("/favicon.ico") || webViewUrl.startsWith("wss://") ->
                                        WebResourceResponse("image/png", null, null)
                                    webViewUrl.contains("recaptcha") || webViewUrl.contains("/cdn-cgi/") -> super.shouldInterceptRequest(view, rq)
                                    useOkhttp && rq.method == "GET" -> app.get(webViewUrl, headers = rq.requestHeaders).okhttpResponse.toWebResourceResponse()
                                    useOkhttp && rq.method == "POST" -> app.post(webViewUrl, headers = rq.requestHeaders).okhttpResponse.toWebResourceResponse()
                                    else -> super.shouldInterceptRequest(view, rq)
                                }
                            } catch (e: Exception) {
                                null
                            }
                        }

                        /**
                         * Triggered when a page or frame finishes loading.
                         * We use this to detect bypass success and run auto-click automation scripts.
                         */
                        override fun onPageFinished(view: WebView?, finishUrl: String?) {
                            super.onPageFinished(view, finishUrl)
                            if (finishUrl.isNullOrBlank() || (!finishUrl.startsWith("http://") && !finishUrl.startsWith("https://"))) return

                            if (scriptToFinish == null && selectorToFinish == null) {
                                if (requestCallBack(requestCreator("GET", finishUrl))) {
                                    if (deferredResponse.isActive) {
                                        saveHeadersForUrl(request.url, capturedHeaders[request.url.host])
                                        deferredResponse.complete(fixedRequest to extraRequestList)
                                    }
                                }
                            }

                            selectorToFinish?.let { sel ->
                                val escaped = sel.replace("\\", "\\\\").replace("'", "\\'")
                                view?.evaluateJavascript("""
                                    (function() {
                                     clearInterval(window.checkClassInterval);
                                     window.checkClassInterval = setInterval(function() {
                                            var el = document.querySelector('$escaped');
                                            if (el) {
                                                clearInterval(window.checkClassInterval);
                                                NativeAndroid.onElementFound(document.body.outerHTML);
                                            }
                                     }, 1000);
                                     setTimeout(function() { clearInterval(window.checkClassInterval); }, 59000);
                                 })();
                            """.trimIndent(), null)
                            }
                            scriptToFinish?.let{
                                view?.evaluateJavascript(scriptToFinish, null)
                            }
                        }
                    }
                    webView.loadUrl(url, request.headers.toMap())
                } catch (e: Exception) {
                    logError(e)
                    if (deferredResponse.isActive) {
                        deferredResponse.complete(null to emptyList())
                    }
                }
            }

            // Wait for the WebView to finish (max 60 seconds)
            val result = withTimeoutOrNull(60.seconds) {
                deferredResponse.await()
            }

            scheduleIdleDestruction()
            result ?: (fixedRequest to extraRequestList)
        }
    }
}

/** Extension to convert a WebView request into an OkHttp Request. */
fun WebResourceRequest.toRequest(): Request {
    return requestCreator(
        this.method,
        this.url.toString(),
        this.requestHeaders,
        this.url.toString()
    )
}

/** Extension to convert an OkHttp Response into a WebView-compatible WebResourceResponse. */
fun Response.toWebResourceResponse(): WebResourceResponse {
    val contentTypeValue = this.header("Content-Type")
    return if (contentTypeValue != null) {
        val found = WebViewResolver.CONTENT_TYPE_REGEX.find(contentTypeValue)
        val contentType = found?.groupValues?.getOrNull(1)?.ifBlank { null } ?: contentTypeValue
        val charset = found?.groupValues?.getOrNull(2)?.ifBlank { null }
        WebResourceResponse(contentType, charset, this.body.byteStream())
    } else {
        WebResourceResponse("application/octet-stream", null, this.body.byteStream())
    }
}