package com.lagradost.quicknovel.network

import android.util.Log
import androidx.annotation.AnyThread
import androidx.preference.PreferenceManager
import com.lagradost.nicehttp.Requests.Companion.await
import com.lagradost.quicknovel.BaseApplication
import com.lagradost.quicknovel.MainActivity.Companion.app
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.network.utils.CookiesUtils.toCookieString
import com.lagradost.quicknovel.network.utils.HostSession
import com.lagradost.quicknovel.util.CommonHeaders
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

private fun defaultCloudflareSettings(): CloudflareSettings {
    val context = BaseApplication.context ?: return CloudflareSettings()
    return CloudflareSettings.from(PreferenceManager.getDefaultSharedPreferences(context))
}

@AnyThread
class CloudflareKiller(
    private val settingsProvider: () -> CloudflareSettings,
    private val cookieStore: CloudflareCookieStore,
) : Interceptor {
    constructor() : this(
        settingsProvider = ::defaultCloudflareSettings,
        cookieStore = AndroidCloudflareCookieStore,
    )

    companion object {
        const val TAG = "CloudflareKiller"
        private val mutex = Mutex()
    }

    private val flareSolverr by lazy {
        CloudflareInterceptor(
            settingsProvider = settingsProvider,
            cookieStore = cookieStore,
            baseClient = app.baseClient,
            logger = ::logFlareSolverr,
        )
    }

    private fun logFlareSolverr(message: String, error: Throwable?) {
        if (error == null) Log.d(TAG, message) else Log.w(TAG, message, error)
    }

    /** In-memory cache for cookies and headers associated with each host*/
    val savedSessions = ConcurrentHashMap<String, HostSession>()

    private fun getSession(host: String, url: String): HostSession {
        val cookies = url.toHttpUrlOrNull()?.let { cookieStore.getCookies(it) } ?: emptyMap()
        return savedSessions[host] ?: HostSession(
            cookies,
            WebViewResolver.capturedHeaders[host] ?: emptyMap()
        )
    }

    private val coordinator by lazy {
        CloudflareBypassCoordinator(
            settingsProvider = settingsProvider,
            resolver = { request, response, settings, execute, fallback ->
                flareSolverr.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = response,
                    settings = settings,
                    execute = execute,
                    fallback = fallback,
                )
            },
            webViewGate = mutex,
            logger = ::logFlareSolverr,
        )
    }

    override fun intercept(chain: Interceptor.Chain): Response = runBlocking {
        val request = chain.request()
        val url = request.url.toString()
        val host = request.url.host

        val selectorToWait = request.header(CommonHeaders.cloudflareKillerWaitSelectorHeader)
        val scriptToWait = request.header(CommonHeaders.cloudflareKillerWaitScriptHeader)

        val session = getSession(host, url)
        var challengeResponse: Response? = null

        val cleanRequest = request.newBuilder()
            .removeHeader(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            .removeHeader(CommonHeaders.cloudflareKillerWaitScriptHeader)
            .build()

        runCatching {
            val response = proceed(cleanRequest, session.cookies, session.headers)
            if (!looksLikeCloudflareChallenge(response, selectorToWait)) return@runBlocking response
            challengeResponse = response
            response.close()
        }

        Log.d(TAG, "Cloudflare challenge detected for $host")
        cookieStore.clearCookiesForHost(request.url)
        savedSessions.remove(host)

        coordinator.resolve(
            request = cleanRequest,
            response = challengeResponse,
            execute = { retryRequest -> app.baseClient.newCall(retryRequest).execute() },
            webViewFallback = { resolveWithWebView(cleanRequest, selectorToWait, scriptToWait) },
            onBypassed = { cacheFlareSession(host, cleanRequest) },
        )
    }

    private suspend fun resolveWithWebView(
        request: Request,
        selectorToWait: String?,
        scriptToWait: String?,
    ): Response {
        val host = request.url.host
        val session = getSession(host, request.url.toString())

        if (session.cookies.isNotEmpty()) {
            runCatching {
                val response = proceed(request, session.cookies, session.headers)
                if (!looksLikeCloudflareChallenge(response, selectorToWait)) return response
                response.close()
            }
            cookieStore.clearCookiesForHost(request.url)
            savedSessions.remove(host)
        }

        Log.d(TAG, "Resolving Cloudflare for $host...")
        return bypassCloudflare(request, selectorToWait, scriptToWait)
    }

    private fun cacheFlareSession(host: String, request: Request) {
        val cookies = cookieStore.getCookies(request.url)
        val userAgent = flareSolverr.userAgentFor(host)
        val headers = (WebViewResolver.capturedHeaders[host] ?: emptyMap())
            .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
            .toMutableMap()
        if (userAgent != null) {
            headers["User-Agent"] = userAgent
        }
        savedSessions[host] = HostSession(cookies, headers)
    }

    private fun looksLikeCloudflareChallenge(response: Response, selectorToWait: String? = null): Boolean {
        val hasCloudflareHeaders =
            response.header("cf-ray") != null ||
                    response.header("server")?.contains("cloudflare", ignoreCase = true) == true

        var bodySample = runCatching {
            response.peekBody(1024 * 10).string()
        }.getOrDefault("").lowercase()

        val isChallengeBody = bodySample.contains("cf-browser-verification") ||
                bodySample.contains("checking your browser") ||
                bodySample.contains("just a moment") ||
                bodySample.contains("/cdn-cgi/") ||
                bodySample.contains("loading...") ||
                bodySample.contains("one moment...")

        if (!selectorToWait.isNullOrBlank()) {
            bodySample = runCatching {
                response.peekBody(1024 * 500).string()
            }.getOrDefault("")

            val isFound = runCatching {
                val doc = Jsoup.parse(bodySample)
                doc.selectFirst(selectorToWait) != null
            }.getOrDefault(false)
            return !isFound
        }

        if (response.code in listOf(403, 429, 503)) {
            if (hasCloudflareHeaders || isChallengeBody) return true
        }

        return response.header("location")
            .orEmpty()
            .lowercase()
            .contains("/cdn-cgi/") || isChallengeBody
    }

    /**
     * Reconstructs the request to mirror a real browser's identity using cached or captured headers
     */
    private suspend fun proceed(
        request: Request,
        cookiesMap: Map<String, String>,
        headersMap: Map<String, String> = emptyMap()
    ): Response {
        val host = request.url.host

        val builder = Headers.Builder()

        builder.add("Host", host)

        //Add each header
        if (headersMap.isNotEmpty()) {
            headersMap.forEach { (k, v) ->
                if (!k.equals("Host", ignoreCase = true) && !k.equals("Cookie", ignoreCase = true)) {
                    builder.add(k, v)
                }
            }
        }
        val providedHeaders = headersMap.keys.map { it.lowercase() }.toSet()
        if ("user-agent" !in providedHeaders) {
            builder.add("User-Agent", USER_AGENT)
        }
        if ("origin" !in providedHeaders) {
            builder.add("Origin", "${request.url.scheme}://${request.url.host}")
        }
        if ("referer" !in providedHeaders) {
            builder.add("Referer", "${request.url.scheme}://${request.url.host}/")
        }

        if (cookiesMap.isNotEmpty()) {
            builder.add("Cookie", cookiesMap.toCookieString())
        }

        val usedKeys = builder.build().names()
        request.headers.forEach { (k, v) ->
            if (!usedKeys.contains(k) && !k.equals("Cookie", ignoreCase = true)) {
                builder.add(k, v)
            }
        }

        return app.baseClient.newCall(
            request.newBuilder()
                .headers(builder.build())
                .build()
        ).await()
    }

    /** Invokes the WebView to solve the challenge and caches both cookies and headers in HostSession*/
    private suspend fun bypassCloudflare(
        request: Request,
        selectorToFinish: String? = null,
        scriptToFinish: String? = null
    ): Response {
        val host = request.url.host

        Log.d(TAG, "Loading webview to solve cloudflare for ${request.url}")
        val resolvedRequest = WebViewResolver(
            selectorToFinish = selectorToFinish,
            scriptToFinish = scriptToFinish
        ).getWellFormedRequest(
            request
        ) {
            cookieStore.getCookies(request.url).containsKey("cf_clearance")
        }

        val cookies = cookieStore.getCookies(request.url)
        val headers = WebViewResolver.capturedHeaders[host] ?: emptyMap()
        savedSessions[host] = HostSession(cookies, headers)

        return app.baseClient.newCall(resolvedRequest).await()
    }
}
