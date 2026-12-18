package com.lagradost.quicknovel.network

import android.util.Log
import androidx.annotation.AnyThread
import com.lagradost.nicehttp.Requests.Companion.await
import com.lagradost.quicknovel.MainActivity.Companion.app
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.network.utils.CookiesUtils.clearCookiesForHost
import com.lagradost.quicknovel.network.utils.CookiesUtils.getAllCookiesForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.toCookieString
import com.lagradost.quicknovel.network.utils.HostSession
import com.lagradost.quicknovel.util.CommonHeaders
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

/**
 * Interceptor designed to bypass Cloudflare, Turnstile, and custom anti-bot/captcha protections.
 * It detects challenges and uses a hidden WebView to solve Cloudflare challenges and capture the
 * resulting session (cookies + headers), falling back to an interactive WebView dialog for custom captchas.
 */
@AnyThread
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        private val mutex = Mutex() // Ensures only one bypass runs at a time
    }

    /** In-memory cache for cookies and headers associated with each host*/
    val savedSessions = ConcurrentHashMap<String, HostSession>()

    private fun getSession(host: String, url: String): HostSession {
        return savedSessions[host] ?: HostSession(
            getAllCookiesForUrl(url),
            WebViewResolver.capturedHeaders[host] ?: emptyMap()
        )
    }

    override fun intercept(chain: Interceptor.Chain): Response = runBlocking {
        val request = chain.request()
        val url = request.url.toString()
        val host = request.url.host

        val selectorToWait = request.header(CommonHeaders.cloudflareKillerWaitSelectorHeader)
        val scriptToWait = request.header(CommonHeaders.cloudflareKillerWaitScriptHeader)

        val session = getSession(host, url)
        var initialCookies = session.cookies
        var initialHeaders = session.headers

        val cleanRequest = request.newBuilder()
            .removeHeader(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            .removeHeader(CommonHeaders.cloudflareKillerWaitScriptHeader)
            .build()

        var isCustomCaptcha = false
        runCatching {
            val response = proceed(cleanRequest, initialCookies, initialHeaders)
            isCustomCaptcha = looksLikeCustomCaptcha(response)
            if (!isCustomCaptcha && !looksLikeCloudflareChallenge(response, selectorToWait)) {
                return@runBlocking response
            }
            response.close()
        }

        clearCookiesForHost(request.url)
        savedSessions.remove(host)

        // Bypass needed. Locked section to prevent multiple WebViews from opening
        mutex.withLock {
            val lockedSession = getSession(host, url)
            initialCookies = lockedSession.cookies
            initialHeaders = lockedSession.headers

            if (!initialCookies.isEmpty()) {
                runCatching {
                    val response = proceed(cleanRequest, initialCookies, initialHeaders)
                    isCustomCaptcha = looksLikeCustomCaptcha(response)
                    if (!isCustomCaptcha && !looksLikeCloudflareChallenge(response, selectorToWait)) {
                        return@runBlocking response
                    }
                    response.close()
                }
                clearCookiesForHost(request.url)
                savedSessions.remove(host)
            }

            if (isCustomCaptcha) {
                Log.d(TAG, "Resolving custom captcha interactively for $host...")
                return@runBlocking bypassInteractively(cleanRequest)
            }

            Log.d(TAG, "Resolving Cloudflare for $host...")
            val cfResponse = bypassCloudflare(cleanRequest, selectorToWait, scriptToWait)
            if (looksLikeCustomCaptcha(cfResponse)) {
                cfResponse.close()
                Log.d(TAG, "Cloudflare cleared, resolving follow-up custom captcha for $host...")
                return@runBlocking bypassInteractively(cleanRequest)
            }
            return@runBlocking cfResponse
        }
    }

    private fun looksLikeCustomCaptcha(response: Response): Boolean {
        val bodySample = runCatching {
            response.peekBody(1024 * 16).string().lowercase()
        }.getOrDefault("")
        return containsCustomCaptchaMarker(bodySample)
    }

    private fun containsCustomCaptchaMarker(lowerHtml: String): Boolean {
        return lowerHtml.contains("id=\"vb-challenge-form\"") ||
                lowerHtml.contains("id='vb-challenge-form'") ||
                lowerHtml.contains("name=\"vb_challenge\"") ||
                lowerHtml.contains("name='vb_challenge'") ||
                // visible text of the image captcha, in case the form markup changes
                lowerHtml.contains("click on the similar image")
    }

    private fun isChallengeHtml(html: String): Boolean {
        val lower = html.lowercase()
        return containsCustomCaptchaMarker(lower) ||
                lower.contains("cf-browser-verification") ||
                lower.contains("checking your browser") ||
                lower.contains("just a moment") ||
                lower.contains("cf-challenge-running") ||
                lower.contains("id=\"challenge-form\"") ||
                lower.contains("id='challenge-form'") ||
                lower.contains("one moment...")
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
        } else {
            builder.add("User-Agent", USER_AGENT)
            builder.add("Origin", "${request.url.scheme}://${request.url.host}")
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
        val url = request.url.toString()
        val host = request.url.host

        Log.d(TAG, "Loading webview to solve cloudflare for ${request.url}")
        val resolvedRequest = WebViewResolver(
            selectorToFinish = selectorToFinish,
            scriptToFinish = scriptToFinish
        ).getWellFormedRequest(
            request
        ) {
            /**
             * Returns true if the cf cookies were successfully fetched from the CookieManager
             * */
            getAllCookiesForUrl(request.url.toString()).containsKey("cf_clearance")
        }

        val cookies = getAllCookiesForUrl(url)
        val headers = WebViewResolver.capturedHeaders[host] ?: emptyMap()
        savedSessions[host] = HostSession(cookies, headers)

        return app.baseClient.newCall(resolvedRequest).await()
    }

    /** Opens an interactive WebView dialog for custom captchas and caches the resulting HostSession */
    private suspend fun bypassInteractively(request: Request): Response {
        val url = request.url.toString()
        val host = request.url.host

        Log.d(TAG, "Opening interactive webview for ${request.url}")
        CaptchaWebViewDialog.resolve(
            url = url,
            referer = request.header("Referer"),
        ) { html, pageUrl ->
            pageUrl.startsWith("http") && html.length > 500 && !isChallengeHtml(html)
        }

        val cookies = getAllCookiesForUrl(url)
        val headers = WebViewResolver.capturedHeaders[host] ?: emptyMap()
        if (cookies.isNotEmpty() || headers.isNotEmpty()) {
            savedSessions[host] = HostSession(cookies, headers)
        }

        return proceed(request, cookies, headers)
    }
}
