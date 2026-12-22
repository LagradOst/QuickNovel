package com.lagradost.quicknovel.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class CloudflareBypassCoordinatorTest {
    @Test
    fun disabledUsesWebViewFallbackWithoutCallingResolver() = runBlocking {
        val resolverCalls = AtomicInteger(0)
        val webViewCalls = AtomicInteger(0)
        val settings = CloudflareSettings(enabled = false)
        val coordinator = CloudflareBypassCoordinator(
            settingsProvider = { settings },
            resolver = { _, _, _, _, _ ->
                resolverCalls.incrementAndGet()
                error("resolver must not run when disabled")
            },
        )
        val request = requestFor(testUrl("host-a", "/path"))

        val response = coordinator.resolve(
            request = request,
            response = null,
            execute = { responseFor(it, 200) },
            webViewFallback = {
                webViewCalls.incrementAndGet()
                responseFor(request, 200, "webview-body")
            },
        )

        response.use { assertEquals("webview-body", it.body?.string()) }
        assertEquals(1, webViewCalls.get())
        assertEquals(0, resolverCalls.get())
    }

    @Test
    fun bypassedOutcomeCachesSessionAndSkipsWebView() = runBlocking {
        val cached = AtomicInteger(0)
        val webViewCalls = AtomicInteger(0)
        val settings = CloudflareSettings(enabled = true)
        val coordinator = CloudflareBypassCoordinator(
            settingsProvider = { settings },
            resolver = { request, _, _, _, _ ->
                CloudflareBypassOutcome.Bypassed(responseFor(request, 200, "flare-body"))
            },
        )
        val request = requestFor(testUrl("host-a", "/path"))

        val response = coordinator.resolve(
            request = request,
            response = null,
            execute = { responseFor(it, 200) },
            webViewFallback = {
                webViewCalls.incrementAndGet()
                responseFor(request, 200, "webview-body")
            },
            onBypassed = { cached.incrementAndGet() },
        )

        response.use { assertEquals("flare-body", it.body?.string()) }
        assertEquals(1, cached.get())
        assertEquals(0, webViewCalls.get())
    }

    @Test
    fun fallbackOutcomeReturnsWebViewResponseWithoutCaching() = runBlocking {
        val cached = AtomicInteger(0)
        val webViewCalls = AtomicInteger(0)
        val settings = CloudflareSettings(enabled = true)
        val coordinator = CloudflareBypassCoordinator(
            settingsProvider = { settings },
            resolver = { _, _, _, _, fallback ->
                CloudflareBypassOutcome.Fallback(fallback())
            },
        )
        val request = requestFor(testUrl("host-a", "/path"))

        val response = coordinator.resolve(
            request = request,
            response = null,
            execute = { responseFor(it, 200) },
            webViewFallback = {
                webViewCalls.incrementAndGet()
                responseFor(request, 200, "webview-body")
            },
            onBypassed = { cached.incrementAndGet() },
        )

        response.use { assertEquals("webview-body", it.body?.string()) }
        assertEquals(1, webViewCalls.get())
        assertEquals(0, cached.get())
    }

    @Test
    fun resolverIsNotSerializedAcrossHosts() = runBlocking {
        val startedA = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val settings = CloudflareSettings(enabled = true)
        val coordinator = CloudflareBypassCoordinator(
            settingsProvider = { settings },
            resolver = { request, _, _, _, _ ->
                if (request.url.host == "host-a") {
                    startedA.complete(Unit)
                    releaseA.await()
                }
                CloudflareBypassOutcome.Bypassed(
                    responseFor(request, 200, "ok-${request.url.host}")
                )
            },
        )
        val requestA = requestFor(testUrl("host-a", "/a"))
        val requestB = requestFor(testUrl("host-b", "/b"))

        val deferredA = async {
            coordinator.resolve(
                request = requestA,
                response = null,
                execute = { responseFor(it, 200) },
                webViewFallback = { responseFor(requestA, 200, "webview") },
            )
        }
        startedA.await()

        val deferredB = async {
            coordinator.resolve(
                request = requestB,
                response = null,
                execute = { responseFor(it, 200) },
                webViewFallback = { responseFor(requestB, 200, "webview") },
            )
        }
        val responseB = withTimeout(2_000) { deferredB.await() }
        responseB.use { assertEquals("ok-host-b", it.body?.string()) }

        releaseA.complete(Unit)
        val responseA = withTimeout(2_000) { deferredA.await() }
        responseA.use { assertEquals("ok-host-a", it.body?.string()) }
    }

    @Test
    fun webViewFallbackIsSerializedAcrossConcurrentHosts() = runBlocking {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val calls = AtomicInteger(0)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val coordinator = CloudflareBypassCoordinator(
            settingsProvider = { CloudflareSettings(enabled = false) },
            resolver = { _, _, _, _, _ -> error("resolver must not run when disabled") },
        )
        val requestA = requestFor(testUrl("host-a", "/a"))
        val requestB = requestFor(testUrl("host-b", "/b"))

        suspend fun fallback(request: Request): Response {
            val call = calls.incrementAndGet()
            val now = active.incrementAndGet()
            maxActive.updateAndGet { previous -> maxOf(previous, now) }
            if (call == 1) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
            active.decrementAndGet()
            return responseFor(request, 200, "webview-$call")
        }

        val first = async {
            coordinator.resolve(
                request = requestA,
                response = null,
                execute = { responseFor(it, 200) },
                webViewFallback = { fallback(requestA) },
            )
        }
        firstStarted.await()

        val second = async {
            coordinator.resolve(
                request = requestB,
                response = null,
                execute = { responseFor(it, 200) },
                webViewFallback = { fallback(requestB) },
            )
        }
        yield()
        yield()
        assertEquals(1, active.get())

        releaseFirst.complete(Unit)
        val responseA = withTimeout(2_000) { first.await() }
        val responseB = withTimeout(2_000) { second.await() }
        responseA.close()
        responseB.close()
        assertEquals(1, maxActive.get())
        assertEquals(2, calls.get())
    }

    @Test
    fun disabledLogsReasonAndUsesWebViewFallback() = runBlocking {
        val messages = CopyOnWriteArrayList<String>()
        val resolverCalls = AtomicInteger(0)
        val coordinator = CloudflareBypassCoordinator(
            settingsProvider = { CloudflareSettings(enabled = false) },
            resolver = { _, _, _, _, _ ->
                resolverCalls.incrementAndGet()
                error("resolver must not run when disabled")
            },
            logger = { message, error ->
                assertEquals(null, error)
                messages.add(message)
            },
        )
        val request = requestFor(testUrl("host-a", "/path"))

        val response = coordinator.resolve(
            request = request,
            response = null,
            execute = { responseFor(it, 200) },
            webViewFallback = { responseFor(request, 200, "webview-body") },
        )

        response.use { assertEquals("webview-body", it.body?.string()) }
        assertEquals(0, resolverCalls.get())
        assertEquals(
            listOf("FlareSolverr disabled in settings for host-a; using WebView"),
            messages.toList(),
        )
    }
}
