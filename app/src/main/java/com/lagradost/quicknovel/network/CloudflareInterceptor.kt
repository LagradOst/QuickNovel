// Derived from Suwayomi-Server (MPL-2.0) and vvanglro/cf-clearance (Apache-2.0).
package com.lagradost.quicknovel.network

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.seconds

class CloudflareBypassException(
    message: String = "Cloudflare challenge failed to resolve",
    cause: Throwable? = null,
) : IOException(message, cause)

sealed class CloudflareBypassOutcome {
    data class Bypassed(val response: Response) : CloudflareBypassOutcome()
    data class Fallback(val response: Response) : CloudflareBypassOutcome()
}

class CloudflareInterceptor(
    private val settingsProvider: () -> CloudflareSettings = { CloudflareSettings() },
    private val cookieStore: CloudflareCookieStore = MemoryCloudflareCookieStore(),
    private val baseClient: OkHttpClient = OkHttpClient(),
    private val setUserAgent: (String) -> Unit = {},
    private val logger: ((String, Throwable?) -> Unit)? = null,
) : Interceptor {
    private val activeUserAgents = ConcurrentHashMap<String, String>()

    fun userAgentFor(host: String): String? = activeUserAgents[host]

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val originalResponse = chain.proceed(originalRequest)
        if (!isCloudflareChallenge(originalResponse)) return originalResponse

        val settings = settingsProvider()
        if (!settings.enabled) return originalResponse

        originalResponse.close()
        return try {
            bypass(originalRequest, originalResponse, settings) { request -> chain.proceed(request) }
        } catch (e: CloudflareBypassException) {
            throw e
        } catch (e: Exception) {
            throw CloudflareBypassException("Cloudflare bypass failed", e)
        }
    }

    suspend fun resolveWithFallback(
        originalRequest: Request,
        originalResponse: Response?,
        settings: CloudflareSettings = settingsProvider(),
        execute: (Request) -> Response = defaultExecute(),
        fallback: suspend () -> Response,
    ): CloudflareBypassOutcome {
        if (!settings.enabled) return CloudflareBypassOutcome.Fallback(fallback())
        return try {
            CloudflareBypassOutcome.Bypassed(bypass(originalRequest, originalResponse, settings, execute))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.invoke("FlareSolverr attempt failed for ${originalRequest.url.host}", e)
            CloudflareBypassOutcome.Fallback(fallback())
        }
    }

    fun bypass(
        originalRequest: Request,
        originalResponse: Response?,
        settings: CloudflareSettings = settingsProvider(),
        execute: (Request) -> Response = defaultExecute(),
    ): Response {
        if (!settings.enabled) throw CloudflareBypassException("Cloudflare bypass disabled")
        originalResponse?.close()
        return try {
            resolveCloudflare(originalRequest, originalResponse, settings, execute)
        } catch (e: CloudflareBypassException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw CloudflareBypassException("Cloudflare bypass failed", e)
        }
    }

    private fun defaultExecute(): (Request) -> Response =
        { request -> baseClient.newCall(request).execute() }

    private fun resolveCloudflare(
        originalRequest: Request,
        originalResponse: Response?,
        settings: CloudflareSettings,
        execute: (Request) -> Response,
    ): Response {
        val host = originalRequest.url.host
        var lastFailure: Throwable? = null
        logger?.invoke("Attempting FlareSolverr for $host", null)
        repeat(MAX_RESOLVE_PASSES) {
            val bypassRequest = CompletableFuture<CFClearance.Result>()
            val inflightRequest = CFClearance.inflightCalls.putIfAbsent(host, bypassRequest)
            if (inflightRequest != null) {
                when (val result = awaitInflightResult(inflightRequest, settings)) {
                    is CFClearance.Result.CloudflareBypassed -> {
                        activeUserAgents[host] = result.userAgent
                        val request = CFClearance.buildRequestWithStoredCookies(
                            originalRequest,
                            result.userAgent,
                            cookieStore,
                        )
                        val retryResponse = execute(request)
                        if (!isCloudflareChallenge(retryResponse)) return retryResponse
                        retryResponse.close()
                        lastFailure = CloudflareBypassException(
                            "Cloudflare challenge persisted after inflight retry"
                        )
                    }
                    CFClearance.Result.CloudflareNotDetected -> {
                        lastFailure = CloudflareBypassException("Cloudflare challenge not detected by inflight resolution")
                    }
                }
            } else {
                try {
                    val flareResponse = CFClearance.resolveWithFlareSolver(
                        originalRequest = originalRequest,
                        onlyCookies = !settings.responseFallback,
                        settings = settings,
                        cookieStore = cookieStore,
                        baseClient = baseClient,
                    )
                    val cloudflareDetected = !flareResponse.message.contains(NOT_DETECTED_MARKER, ignoreCase = true)
                    if (cloudflareDetected) {
                        val retryRequest = CFClearance.requestWithFlareSolverr(
                            flareSolverResponse = flareResponse,
                            setUserAgent = setUserAgent,
                            originalRequest = originalRequest,
                            cookieStore = cookieStore,
                        )
                        val retryResponse = execute(retryRequest)
                        if (isCloudflareChallenge(retryResponse)) {
                            retryResponse.close()
                            throw CloudflareBypassException(
                                "Cloudflare challenge persisted after FlareSolverr retry"
                            )
                        }
                        activeUserAgents[host] = flareResponse.solution.userAgent
                        bypassRequest.complete(CFClearance.Result.CloudflareBypassed(flareResponse.solution.userAgent))
                        return retryResponse
                    }
                    bypassRequest.complete(CFClearance.Result.CloudflareNotDetected)
                    CFClearance.inflightCalls.remove(host, bypassRequest)
                    return maybeFallbackToFlareSolverResponse(
                        flareResponse = flareResponse,
                        originalRequest = originalRequest,
                        originalResponse = originalResponse,
                        settings = settings,
                        execute = execute,
                    )
                } catch (e: Exception) {
                    if (!bypassRequest.isDone) bypassRequest.completeExceptionally(e)
                    lastFailure = e
                    throw e
                } finally {
                    if (!bypassRequest.isDone) {
                        bypassRequest.completeExceptionally(
                            CloudflareBypassException("Cloudflare bypass ended without a result")
                        )
                    }
                    CFClearance.inflightCalls.remove(host, bypassRequest)
                }
            }
        }
        throw CloudflareBypassException(
            "Cloudflare bypass did not resolve after $MAX_RESOLVE_PASSES attempts",
            lastFailure,
        )
    }

    private fun maybeFallbackToFlareSolverResponse(
        flareResponse: CFClearance.FlareSolverResponse,
        originalRequest: Request,
        originalResponse: Response?,
        settings: CloudflareSettings,
        execute: (Request) -> Response,
    ): Response {
        val solution = flareResponse.solution
        val solutionResponse = solution.response
        if (settings.responseFallback &&
            solution.status in 200..299 &&
            solutionResponse != null &&
            !CHROME_IMAGE_TEMPLATE_REGEX.containsMatchIn(solutionResponse)
        ) {
            setUserAgent(solution.userAgent)
            activeUserAgents[originalRequest.url.host] = solution.userAgent
            val builder = originalResponse?.newBuilder()
                ?: Response.Builder()
                    .request(originalRequest)
                    .protocol(Protocol.HTTP_1_1)
                    .message("OK")
            return builder
                .code(solution.status)
                .body(solutionResponse.toResponseBody(null))
                .build()
        }
        val retryRequest = CFClearance.requestWithFlareSolverr(
            flareSolverResponse = flareResponse,
            setUserAgent = setUserAgent,
            originalRequest = originalRequest,
            cookieStore = cookieStore,
        )
        activeUserAgents[originalRequest.url.host] = solution.userAgent
        val retryResponse = execute(retryRequest)
        if (isCloudflareChallenge(retryResponse)) {
            retryResponse.close()
            throw CloudflareBypassException("Cloudflare challenge persisted after response fallback retry")
        }
        return retryResponse
    }

    private fun awaitInflightResult(
        future: CompletableFuture<CFClearance.Result>,
        settings: CloudflareSettings,
    ): CFClearance.Result {
        val waitSeconds = settings.timeoutSeconds.coerceAtLeast(0).toLong() + INFLIGHT_WAIT_MARGIN_SECONDS
        return try {
            future.get(waitSeconds, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: TimeoutException) {
            throw CloudflareBypassException(
                "Timed out waiting for inflight Cloudflare bypass after $waitSeconds seconds",
                e,
            )
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CloudflareBypassException("Interrupted while waiting for Cloudflare bypass", e)
        }
    }

    companion object {
        const val MAX_RESOLVE_PASSES = 2
        const val INFLIGHT_WAIT_MARGIN_SECONDS = 15L
        const val NOT_DETECTED_MARKER = "not detected"
        val CLOUDFLARE_ERROR_CODES = listOf(403, 503)
        val CLOUDFLARE_SERVER_NAMES = listOf("cloudflare-nginx", "cloudflare")
        val COOKIE_NAMES = listOf("cf_clearance")
        val CHROME_IMAGE_TEMPLATE_REGEX = Regex("""<title>(.*?) \(\d+×\d+\)</title>""")

        fun isCloudflareChallenge(response: Response): Boolean {
            val server = response.header("Server")
            return response.code in CLOUDFLARE_ERROR_CODES &&
                server != null &&
                CLOUDFLARE_SERVER_NAMES.contains(server)
        }
    }
}

object CFClearance {
    private const val MAX_TIMEOUT_SECONDS = 2_000_000L
    private const val MAX_TIMEOUT_MILLIS = Int.MAX_VALUE.toLong()
    private const val ERROR_STATUS = "error"

    private val mutex = Mutex()
    private val mapper = jacksonObjectMapper().configure(
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
        false,
    )
    private val jsonMediaType = "application/json".toMediaType()

    sealed class Result {
        data class CloudflareBypassed(val userAgent: String) : Result()
        data object CloudflareNotDetected : Result()
    }

    val inflightCalls = ConcurrentHashMap<String, CompletableFuture<Result>>()

    data class FlareSolverCookie(
        val name: String,
        val value: String,
    )

    data class FlareSolverRequest(
        val cmd: String,
        val url: String,
        val maxTimeout: Int? = null,
        val session: String? = null,
        @JsonProperty("session_ttl_minutes")
        val sessionTtlMinutes: Int? = null,
        val cookies: List<FlareSolverCookie>? = null,
        val returnOnlyCookies: Boolean? = null,
        val postData: String? = null,
    )

    data class FlareSolverrSessionCommand(
        val cmd: String,
        val session: String,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FlareSolverSolutionCookie(
        val name: String = "",
        val value: String = "",
        val domain: String = "",
        val path: String? = null,
        val expires: Double? = null,
        val size: Int? = null,
        val httpOnly: Boolean? = null,
        val secure: Boolean? = null,
        val session: Boolean? = null,
        val sameSite: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FlareSolverSolution(
        val url: String = "",
        val status: Int = 0,
        val headers: Map<String, Any?>? = null,
        val response: String? = null,
        val cookies: List<FlareSolverSolutionCookie> = emptyList(),
        val userAgent: String = "",
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FlareSolverResponse(
        val solution: FlareSolverSolution = FlareSolverSolution(),
        val status: String = "",
        val message: String = "",
        val startTimestamp: Long = 0,
        val endTimestamp: Long = 0,
        val version: String = "",
    )

    fun buildClient(baseClient: OkHttpClient, timeoutSeconds: Int): OkHttpClient {
        val timeout = clampedTimeoutSeconds(timeoutSeconds)
        return baseClient.newBuilder()
            .callTimeout((timeout + 10L).seconds)
            .readTimeout((timeout + 5L).seconds)
            .build()
    }

    fun resolveWithFlareSolver(
        originalRequest: Request,
        onlyCookies: Boolean,
        settings: CloudflareSettings,
        cookieStore: CloudflareCookieStore,
        baseClient: OkHttpClient,
    ): FlareSolverResponse {
        val timeout = clampedTimeoutSeconds(settings.timeoutSeconds)
        val maxTimeoutMillis = (timeout * 1000L).coerceAtMost(MAX_TIMEOUT_MILLIS).toInt()
        val payload = FlareSolverRequest(
            cmd = "request.${originalRequest.method.lowercase(Locale.ROOT)}",
            url = originalRequest.url.toString(),
            maxTimeout = maxTimeoutMillis,
            session = settings.sessionName,
            sessionTtlMinutes = settings.sessionTtlMinutes.coerceAtLeast(0),
            cookies = cookieStore.getCookies(originalRequest.url)
                .filterKeys { it !in CloudflareInterceptor.COOKIE_NAMES }
                .map { (name, value) -> FlareSolverCookie(name, value) },
            returnOnlyCookies = onlyCookies,
            postData = if (originalRequest.method == "POST") {
                originalRequest.body?.let { body ->
                    Buffer().also { body.writeTo(it) }.readUtf8()
                }.orEmpty()
            } else {
                null
            },
        )
        val endpoint = settings.url.trim().removeSuffix("/") + "/v1"
        val httpRequest = Request.Builder()
            .url(endpoint)
            .post(mapper.writeValueAsString(payload).toRequestBody(jsonMediaType))
            .build()
        val client = buildClient(baseClient, settings.timeoutSeconds)
        val sessionName = settings.sessionName.trim()
        return runBlocking {
            mutex.withLock {
                val first = submit(client, httpRequest)
                first.response?.let { return@withLock it }
                // A session left idle can end up rejected by Cloudflare, and every later request
                // reuses it. Dropping it lets FlareSolverr create a fresh one on the next call.
                if (sessionName.isNotBlank()) {
                    destroySession(client, endpoint, sessionName)
                    if (originalRequest.method != "POST") {
                        val retried = submit(client, httpRequest)
                        retried.response?.let { return@withLock it }
                        throw IOException("FlareSolverr request failed: ${retried.failure}")
                    }
                }
                throw IOException("FlareSolverr request failed: ${first.failure}")
            }
        }
    }

    private data class Submission(
        val response: FlareSolverResponse? = null,
        val failure: String = "",
    )

    private fun submit(client: OkHttpClient, request: Request): Submission {
        return client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            val parsed = runCatching {
                mapper.readValue(body, FlareSolverResponse::class.java)
            }.getOrNull()
            if (response.isSuccessful && parsed != null && parsed.status != ERROR_STATUS) {
                Submission(response = parsed)
            } else {
                val reason = parsed?.message?.takeIf { it.isNotBlank() }
                Submission(
                    failure = if (reason == null) {
                        "HTTP ${response.code}"
                    } else {
                        "HTTP ${response.code}: $reason"
                    }
                )
            }
        }
    }

    private fun destroySession(client: OkHttpClient, endpoint: String, sessionName: String) {
        runCatching {
            val payload = mapper.writeValueAsString(
                FlareSolverrSessionCommand(cmd = "sessions.destroy", session = sessionName)
            )
            val request = Request.Builder()
                .url(endpoint)
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(request).execute().close()
        }
    }

    fun requestWithFlareSolverr(
        flareSolverResponse: FlareSolverResponse,
        setUserAgent: (String) -> Unit,
        originalRequest: Request,
        cookieStore: CloudflareCookieStore,
    ): Request {
        val solution = flareSolverResponse.solution
        val clearance = solution.cookies.firstOrNull { cookie ->
            cookie.name in CloudflareInterceptor.COOKIE_NAMES &&
                cookie.value.isNotBlank() &&
                cookieDomainMatches(cookie.domain, originalRequest.url.host)
        }
        if (clearance == null) {
            throw CloudflareBypassException()
        }
        setUserAgent(solution.userAgent)
        cookieStore.saveCookies(
            solution.cookies.map { cookie ->
                CloudflareCookie(
                    name = cookie.name,
                    value = cookie.value,
                    domain = cookie.domain,
                    path = cookie.path,
                    expires = cookie.expires,
                    secure = cookie.secure,
                    httpOnly = cookie.httpOnly,
                )
            },
        )
        return buildRequestWithStoredCookies(originalRequest, solution.userAgent, cookieStore)
    }

    fun buildRequestWithStoredCookies(
        request: Request,
        userAgent: String,
        cookieStore: CloudflareCookieStore,
    ): Request {
        val cookies = cookieStore.getCookies(request.url)
            .entries
            .joinToString("; ") { "${it.key}=${it.value}" }
        val builder = request.newBuilder().header("User-Agent", userAgent)
        if (cookies.isNotEmpty()) {
            builder.header("Cookie", cookies)
        }
        return builder.build()
    }

    private fun cookieDomainMatches(domain: String, host: String): Boolean {
        val normalizedDomain = domain.trim().removePrefix(".").lowercase(Locale.ROOT)
        if (normalizedDomain.isEmpty()) return true
        val normalizedHost = host.lowercase(Locale.ROOT)
        return normalizedHost == normalizedDomain || normalizedHost.endsWith(".$normalizedDomain")
    }

    private fun clampedTimeoutSeconds(timeoutSeconds: Int): Long =
        timeoutSeconds.coerceAtLeast(0).toLong().coerceAtMost(MAX_TIMEOUT_SECONDS)
}
