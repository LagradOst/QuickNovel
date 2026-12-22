package com.lagradost.quicknovel.network

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import okhttp3.Response

internal typealias CloudflareResolver = suspend (
    originalRequest: Request,
    originalResponse: Response?,
    settings: CloudflareSettings,
    execute: (Request) -> Response,
    fallback: suspend () -> Response,
) -> CloudflareBypassOutcome

/**
 * Runs the FlareSolverr attempt outside the WebView gate so different hosts can resolve
 * independently. Only the WebView fallback is serialized, because the app hosts a single
 * WebView instance.
 */
internal class CloudflareBypassCoordinator(
    private val settingsProvider: () -> CloudflareSettings,
    private val resolver: CloudflareResolver,
    private val webViewGate: Mutex = Mutex(),
    private val logger: ((String, Throwable?) -> Unit)? = null,
) {
    suspend fun resolve(
        request: Request,
        response: Response?,
        execute: (Request) -> Response,
        webViewFallback: suspend () -> Response,
        onBypassed: (Request) -> Unit = {},
    ): Response {
        val settings = settingsProvider()
        if (!settings.enabled) {
            logger?.invoke("FlareSolverr disabled in settings for ${request.url.host}; using WebView", null)
            return webViewGate.withLock { webViewFallback() }
        }
        return when (
            val outcome = resolver(
                request,
                response,
                settings,
                execute,
                { webViewGate.withLock { webViewFallback() } },
            )
        ) {
            is CloudflareBypassOutcome.Bypassed -> {
                onBypassed(request)
                outcome.response
            }
            is CloudflareBypassOutcome.Fallback -> {
                logger?.invoke("FlareSolverr did not resolve ${request.url.host}; using WebView", null)
                outcome.response
            }
        }
    }
}
