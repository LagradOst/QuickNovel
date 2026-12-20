package com.lagradost.quicknovel.network

import android.util.Log
import androidx.annotation.AnyThread
import com.lagradost.nicehttp.Requests.Companion.await
import com.lagradost.quicknovel.MainActivity.Companion.app
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.network.utils.CookiesUtils.clearCookiesForHost
import com.lagradost.quicknovel.network.utils.CookiesUtils.getAllCookiesForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.getHeadersForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.toCookieString
import com.lagradost.quicknovel.network.utils.HostSession
import com.lagradost.quicknovel.util.CommonHeaders
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.set

/**
 * Interceptor designed to bypass Cloudflare and Turnstile protections.
 * It detects challenges and uses a hidden WebView to solve them and capture the resulting session (cookies + headers).
 */
@AnyThread
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        private val hostMutexes = ConcurrentHashMap<String, Mutex>()
        private fun getMutex(host: String): Mutex {
            return hostMutexes.getOrPut(host) { Mutex() }
        }
        /** In-memory cache for cookies and headers associated with each host*/
        val savedSessions = ConcurrentHashMap<String, HostSession>()
    }


    private fun getSession(url: HttpUrl): HostSession {
        val host = url.host
        val memSession = savedSessions[host]
        if (memSession != null) return memSession

        val headers = WebViewResolver.capturedHeaders[host] ?: getHeadersForUrl(url)
        val session = HostSession(getAllCookiesForUrl(url), headers)
        savedSessions[host] = session
        return session
    }

    override fun intercept(chain: Interceptor.Chain): Response = runBlocking {
        val request = chain.request()
        val host = request.url.host

        val selectorToWait = request.header(CommonHeaders.cloudflareKillerWaitSelectorHeader)
        val scriptToWait = request.header(CommonHeaders.cloudflareKillerWaitScriptHeader)
        
        val session = getSession(request.url)
        var initialCookies = session.cookies
        var initialHeaders = session.headers

        // Extract body bytes once so it can be replayed
        val bodyBytes = if (!request.method.equals("GET", true)) {
            request.body?.let { body ->
                val buffer = okio.Buffer()
                body.writeTo(buffer)
                buffer.readByteArray()
            }
        } else null
        val mediaType = request.body?.contentType()

        val cleanRequest = request.newBuilder()
            .removeHeader(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            .removeHeader(CommonHeaders.cloudflareKillerWaitScriptHeader)
            .removeHeader(CommonHeaders.useCloudflareKillerHeader)
            .build()

        runCatching {
            val response = app.baseClient.newCall(
                rebuildRequest(
                    cleanRequest,
                    initialCookies,
                    initialHeaders,
                    bodyBytes,
                    mediaType
                )
            ).await()
            if (!looksLikeCloudflareChallenge(response, selectorToWait)) return@runBlocking response
            response.close()
        }
        savedSessions.remove(host)

        // Bypass needed. Locked section per-host to prevent multiple WebViews from opening
        getMutex(host).withLock {
            val lockedSession = savedSessions[host]
            initialCookies = lockedSession?.cookies ?: emptyMap()
            initialHeaders = lockedSession?.headers ?: emptyMap()

            if (!initialCookies.isEmpty()) {
                runCatching {
                    val response = app.baseClient.newCall(
                        rebuildRequest(cleanRequest, initialCookies, initialHeaders, bodyBytes, mediaType)
                    ).await()
                    if (!looksLikeCloudflareChallenge(response, selectorToWait)) return@runBlocking response
                    response.close()
                }
                savedSessions.remove(host)
            }
            clearCookiesForHost(request.url)

            Log.d(TAG, "$host Need bypass Cloudflare...")
            return@runBlocking bypassCloudflare(cleanRequest, selectorToWait, scriptToWait, bodyBytes, mediaType)
        }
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

    private fun rebuildRequest( request: Request,
                                cookiesMap: Map<String, String>,
                                headersMap: Map<String, String> = emptyMap(),
                                bodyBytes: ByteArray? = null,
                                mediaType: MediaType? = null
    ): Request {
        val combinedHeaderMap = headersMap.toMutableMap()

        request.headers.forEach { (k, v) ->
            if(!v.contains(USER_AGENT, true))
                combinedHeaderMap[k] = v
        }

        return request.newBuilder()
            .method(request.method, bodyBytes?.let { bytes ->
                bytes.toRequestBody(mediaType, 0, bytes.size)
            })
            .headers(Headers.Builder().apply {
                combinedHeaderMap.forEach { (k, v) ->
                    if (!k.equals("Cookie", ignoreCase = true)) {
                        add(k, v)
                    }
                }
                if (cookiesMap.isNotEmpty()) {
                    add("Cookie", cookiesMap.toCookieString())
                }
            }.build())
            .build()
    }
    /** Invokes the WebView to solve the challenge and caches both cookies and headers in HostSession*/
    private suspend fun bypassCloudflare(
        request: Request,
        selectorToFinish: String? = null,
        scriptToFinish: String? = null,
        bodyBytes: ByteArray?,
        mediaType: MediaType?
    ): Response {
        val oldCfClearance = getAllCookiesForUrl(request.url)["cf_clearance"]
        val resolvedRequest = WebViewResolver(
            selectorToFinish = selectorToFinish,
            scriptToFinish = scriptToFinish
        ).getWellFormedRequest(
            rebuildRequest(request, emptyMap(), emptyMap(), bodyBytes, mediaType)
        ) {
            val currentCf = getAllCookiesForUrl(request.url)["cf_clearance"]
            if (oldCfClearance.isNullOrBlank()) {
                !currentCf.isNullOrBlank()
            } else {
                !currentCf.isNullOrBlank() && currentCf != oldCfClearance
            }
        }

        val host = request.url.host
        savedSessions[host] = HostSession(getAllCookiesForUrl(request.url), WebViewResolver.capturedHeaders[host] ?: emptyMap())
        return app.baseClient.newCall(resolvedRequest).await()
    }
}