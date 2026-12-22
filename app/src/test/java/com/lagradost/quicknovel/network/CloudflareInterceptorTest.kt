package com.lagradost.quicknovel.network

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CloudflareInterceptorTest {
    @Before
    fun clearInflightBeforeTest() {
        CFClearance.inflightCalls.clear()
    }

    @After
    fun clearInflightAfterTest() {
        CFClearance.inflightCalls.clear()
    }

    @Test
    fun isCloudflareChallengeMatchesProtectedCodesAndServerNames() {
        val request = requestFor()

        assertTrue(
            CloudflareInterceptor.isCloudflareChallenge(
                responseFor(request, 403, serverHeader = "cloudflare-nginx"),
            ),
        )
        assertTrue(
            CloudflareInterceptor.isCloudflareChallenge(
                responseFor(request, 503, serverHeader = "cloudflare"),
            ),
        )
        assertEquals(2, CloudflareInterceptor.MAX_RESOLVE_PASSES)
        assertEquals(15L, CloudflareInterceptor.INFLIGHT_WAIT_MARGIN_SECONDS)
        assertEquals("not detected", CloudflareInterceptor.NOT_DETECTED_MARKER)
        assertEquals(listOf(403, 503), CloudflareInterceptor.CLOUDFLARE_ERROR_CODES)
        assertEquals(
            listOf("cloudflare-nginx", "cloudflare"),
            CloudflareInterceptor.CLOUDFLARE_SERVER_NAMES,
        )
        assertEquals(listOf("cf_clearance"), CloudflareInterceptor.COOKIE_NAMES)
        assertTrue(
            CloudflareInterceptor.CHROME_IMAGE_TEMPLATE_REGEX.containsMatchIn(
                "<html><title>Cover (800×600)</title></html>",
            ),
        )
        assertFalse(
            CloudflareInterceptor.CHROME_IMAGE_TEMPLATE_REGEX.containsMatchIn(
                "<html><title>Cover</title></html>",
            ),
        )
        assertFalse(
            CloudflareInterceptor.CHROME_IMAGE_TEMPLATE_REGEX.containsMatchIn(
                "<html><title>Cover (800x600)</title></html>",
            ),
        )
    }

    @Test
    fun isCloudflareChallengeRejectsOtherStatusesHeadersAndCasing() {
        val request = requestFor()

        assertFalse(CloudflareInterceptor.isCloudflareChallenge(responseFor(request, 200, serverHeader = "cloudflare")))
        assertFalse(CloudflareInterceptor.isCloudflareChallenge(responseFor(request, 429, serverHeader = "cloudflare-nginx")))
        assertFalse(CloudflareInterceptor.isCloudflareChallenge(responseFor(request, 403)))
        assertFalse(CloudflareInterceptor.isCloudflareChallenge(responseFor(request, 403, serverHeader = "nginx")))
        assertFalse(CloudflareInterceptor.isCloudflareChallenge(responseFor(request, 403, serverHeader = "Cloudflare")))
        assertFalse(CloudflareInterceptor.isCloudflareChallenge(responseFor(request, 503, serverHeader = "cloudflare-nginx2")))
    }

    @Test
    fun bypassDetectsChallengeResolvesAndRetriesTargetWithCookieAndUserAgent() {
        val targetHits = CopyOnWriteArrayList<Pair<String?, String?>>()
        val flareBodies = CopyOnWriteArrayList<String>()

        LocalHttpServer { exchange ->
            exchange.readBodyText()
            val cookie = exchange.requestHeaders.getFirst("Cookie")
            val userAgent = exchange.requestHeaders.getFirst("User-Agent")
            targetHits.add(cookie to userAgent)
            if (cookie != null && cookie.contains("cf_clearance=target-token")) {
                exchange.respond(200, "target-ok")
            } else {
                exchange.responseHeaders.set("Server", "cloudflare-nginx")
                exchange.respond(403, "blocked")
            }
        }.use { target ->
            LocalHttpServer { exchange ->
                flareBodies.add(exchange.readBodyText())
                exchange.respondJson(
                    200,
                    flareResponseJson(
                        message = "Challenge solved!",
                        userAgent = "FlareUA/full",
                        cookies = listOf(solutionCookie("cf_clearance", "target-token", "127.0.0.1")),
                        status = 200,
                        responseBody = "flare-body",
                        url = target.url("/target").toString(),
                    ),
                )
            }.use { flare ->
                val settings = CloudflareSettings(
                    enabled = true,
                    url = flare.baseUrl,
                    timeoutSeconds = 5,
                    sessionName = "full-session",
                    sessionTtlMinutes = 9,
                )
                val store = MemoryCloudflareCookieStore()
                val appliedUserAgent = AtomicReference<String?>()
                val interceptor = CloudflareInterceptor(
                    settingsProvider = { settings },
                    cookieStore = store,
                    baseClient = OkHttpClient(),
                    setUserAgent = { appliedUserAgent.set(it) },
                )
                val original = Request.Builder().url(target.url("/target")).build()
                val client = OkHttpClient()
                val initial = client.newCall(original).execute()
                assertEquals(403, initial.code)
                assertTrue(CloudflareInterceptor.isCloudflareChallenge(initial))

                val executeCount = AtomicInteger(0)
                val result = interceptor.bypass(
                    originalRequest = original,
                    originalResponse = initial,
                    settings = settings,
                    execute = { request ->
                        executeCount.incrementAndGet()
                        client.newCall(request).execute()
                    },
                )

                result.use { response ->
                    assertEquals(200, response.code)
                    assertEquals("target-ok", response.body?.string())
                }
                assertEquals(1, executeCount.get())
                assertEquals(1, flareBodies.size)
                val payload = parseJson(flareBodies.single())
                assertEquals("request.get", payload["cmd"].asText())
                assertEquals(original.url.toString(), payload["url"].asText())
                assertEquals(5_000, payload["maxTimeout"].asInt())
                assertEquals("full-session", payload["session"].asText())
                assertEquals(9, payload["session_ttl_minutes"].asInt())
                assertTrue(payload["returnOnlyCookies"].asBoolean())

                assertEquals(2, targetHits.size)
                val firstHit = targetHits[0]
                assertTrue(firstHit.first == null || !firstHit.first!!.contains("cf_clearance"))
                val retryHit = targetHits[1]
                assertEquals("cf_clearance=target-token", retryHit.first)
                assertEquals("FlareUA/full", retryHit.second)
                assertEquals("FlareUA/full", appliedUserAgent.get())
                assertEquals("FlareUA/full", interceptor.userAgentFor("127.0.0.1"))
                assertEquals(
                    mapOf("cf_clearance" to "target-token"),
                    store.getCookies(original.url),
                )
                assertTrue(CFClearance.inflightCalls.isEmpty())
            }
        }
    }

    @Test
    fun disabledSettingsThrowOnBypassAndUseFallbackWithoutFlareSolverr() {
        val flareRequests = AtomicInteger(0)
        LocalHttpServer { exchange ->
            flareRequests.incrementAndGet()
            exchange.readBodyText()
            exchange.respondJson(200, flareResponseJson("Challenge solved!"))
        }.use { flare ->
            val settings = CloudflareSettings(enabled = false, url = flare.baseUrl, timeoutSeconds = 5)
            val store = MemoryCloudflareCookieStore()
            val interceptor = CloudflareInterceptor(
                settingsProvider = { settings },
                cookieStore = store,
                baseClient = OkHttpClient(),
            )
            val request = requestFor()
            val executeCount = AtomicInteger(0)

            assertThrows(CloudflareBypassException::class.java) {
                interceptor.bypass(request, null, settings) { req ->
                    executeCount.incrementAndGet()
                    responseFor(req, 200)
                }
            }

            val fallbackCount = AtomicInteger(0)
            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }
            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(0, executeCount.get())
            assertEquals(0, flareRequests.get())
        }
    }

    @Test
    fun resolveWithFallbackFallsBackOnFlareSolverrHttpError() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respond(500, "flare failure")
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executeCount = AtomicInteger(0)
            val fallbackCount = AtomicInteger(0)

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }

            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(0, executeCount.get())
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun resolveWithFallbackFallsBackOnUnreachableFlareSolverr() {
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val settings = CloudflareSettings(
            enabled = true,
            url = localUrl(closedPort).toString(),
            timeoutSeconds = 2,
        )
        val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
        val request = requestFor()
        val executeCount = AtomicInteger(0)
        val fallbackCount = AtomicInteger(0)

        val outcome = runBlocking {
            interceptor.resolveWithFallback(
                originalRequest = request,
                originalResponse = null,
                settings = settings,
                execute = { req ->
                    executeCount.incrementAndGet()
                    responseFor(req, 200)
                },
            ) {
                fallbackCount.incrementAndGet()
                responseFor(request, 200, "fallback-body")
            }
        }

        val fallback = outcome as CloudflareBypassOutcome.Fallback
        fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
        assertEquals(1, fallbackCount.get())
        assertEquals(0, executeCount.get())
        assertTrue(CFClearance.inflightCalls.isEmpty())
    }

    @Test
    fun resolveWithFallbackFallsBackOnMalformedFlareSolverrJson() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondJson(200, "{broken")
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executeCount = AtomicInteger(0)
            val fallbackCount = AtomicInteger(0)

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }

            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(0, executeCount.get())
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun solverErrorDiscardsSessionAndRetriesOnce() {
        val commands = CopyOnWriteArrayList<String>()
        val destroyedSessions = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            val body = exchange.readBodyText()
            val command = parseJson(body)["cmd"].asText()
            commands.add(command)
            if (command == "sessions.destroy") {
                destroyedSessions.add(parseJson(body)["session"].asText())
                exchange.respondJson(200, """{"status":"ok","message":"The session has been removed."}""")
            } else if (commands.count { it == command } == 1) {
                exchange.respondJson(
                    500,
                    """{"status":"error","message":"Error: Error solving the challenge."}""",
                )
            } else {
                exchange.respondJson(
                    200,
                    flareResponseJson(
                        message = "Challenge solved!",
                        userAgent = "FlareUA/retried",
                        cookies = listOf(solutionCookie("cf_clearance", "fresh-token", "localhost")),
                    ),
                )
            }
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                sessionName = "stale-session",
            )
            val store = MemoryCloudflareCookieStore()
            val request = requestFor()

            val result = CFClearance.resolveWithFlareSolver(
                originalRequest = request,
                onlyCookies = true,
                settings = settings,
                cookieStore = store,
                baseClient = OkHttpClient(),
            )

            assertEquals("FlareUA/retried", result.solution.userAgent)
            assertEquals(
                listOf("request.get", "sessions.destroy", "request.get"),
                commands,
            )
            assertEquals(listOf("stale-session"), destroyedSessions)
        }
    }

    @Test
    fun solverErrorDoesNotReplayPostButStillDiscardsSession() {
        val commands = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            val body = exchange.readBodyText()
            commands.add(parseJson(body)["cmd"].asText())
            exchange.respondJson(
                500,
                """{"status":"error","message":"Error: Error solving the challenge."}""",
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                sessionName = "stale-session",
            )
            val store = MemoryCloudflareCookieStore()
            val request = Request.Builder()
                .url(testUrl("localhost", "/target"))
                .post("field=value".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()

            val failure = assertThrows(IOException::class.java) {
                CFClearance.resolveWithFlareSolver(
                    originalRequest = request,
                    onlyCookies = false,
                    settings = settings,
                    cookieStore = store,
                    baseClient = OkHttpClient(),
                )
            }

            assertTrue(failure.message.orEmpty().contains("Error solving the challenge"))
            assertEquals(listOf("request.post", "sessions.destroy"), commands)
        }
    }

    @Test
    fun resolveWithFallbackFallsBackWhenSolverReplyLacksCfClearance() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge solved!",
                    userAgent = "NoCookieUA/1.0",
                    cookies = listOf(solutionCookie("other_cookie", "value", "localhost")),
                    status = 200,
                    responseBody = "flare-body",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                responseFallback = true,
            )
            val store = RecordingCookieStore()
            val appliedUserAgent = AtomicReference<String?>()
            val interceptor = CloudflareInterceptor(
                settingsProvider = { settings },
                cookieStore = store,
                baseClient = OkHttpClient(),
                setUserAgent = { appliedUserAgent.set(it) },
            )
            val request = requestFor()
            val executeCount = AtomicInteger(0)
            val fallbackCount = AtomicInteger(0)

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }

            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(0, executeCount.get())
            assertNull(appliedUserAgent.get())
            assertTrue(store.saved.isEmpty())
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun notDetectedWithResponseFallbackReturnsFlareSolverrResponseAndPreservesHeaders() {
        val flareBodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            flareBodies.add(exchange.readBodyText())
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge NOT DETECTED!",
                    userAgent = "FlareUA/2.0",
                    cookies = emptyList(),
                    status = 200,
                    responseBody = "<html>solved</html>",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                responseFallback = true,
            )
            val appliedUserAgent = AtomicReference<String?>()
            val interceptor = CloudflareInterceptor(
                settingsProvider = { settings },
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = OkHttpClient(),
                setUserAgent = { appliedUserAgent.set(it) },
            )
            val request = requestFor()
            val originalResponse = responseFor(request, 503, "blocked", "cloudflare-nginx")
                .newBuilder()
                .header("X-Original", "kept")
                .build()
            val executeCount = AtomicInteger(0)

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = originalResponse,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    responseFor(request, 200, "fallback-body")
                }
            }

            val bypassed = outcome as CloudflareBypassOutcome.Bypassed
            bypassed.response.use { response ->
                assertEquals(200, response.code)
                assertEquals("<html>solved</html>", response.body?.string())
                assertEquals("kept", response.header("X-Original"))
                assertEquals("cloudflare-nginx", response.header("Server"))
            }
            assertEquals(0, executeCount.get())
            assertEquals("FlareUA/2.0", appliedUserAgent.get())
            assertEquals("FlareUA/2.0", interceptor.userAgentFor("localhost"))
            assertFalse(parseJson(flareBodies.single())["returnOnlyCookies"].asBoolean())
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun notDetectedNonSuccessStatusWithResponseFallbackRetriesWithCookies() {
        val flareBodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            flareBodies.add(exchange.readBodyText())
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge not detected!",
                    userAgent = "FlareUA/status",
                    cookies = listOf(solutionCookie("cf_clearance", "status-token", "localhost")),
                    status = 500,
                    responseBody = "error-page",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                responseFallback = true,
            )
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executed = CopyOnWriteArrayList<Request>()

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executed.add(req)
                        responseFor(req, 200, "retried-status-ok")
                    },
                ) {
                    responseFor(request, 200, "fallback-body")
                }
            }

            val bypassed = outcome as CloudflareBypassOutcome.Bypassed
            bypassed.response.use { assertEquals("retried-status-ok", it.body?.string()) }
            assertEquals(1, executed.size)
            assertEquals("cf_clearance=status-token", executed.single().header("Cookie"))
            assertEquals("FlareUA/status", executed.single().header("User-Agent"))
            assertFalse(parseJson(flareBodies.single())["returnOnlyCookies"].asBoolean())
        }
    }

    @Test
    fun notDetectedWithoutResponseFallbackRetriesWithStoredCookies() {
        val flareBodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            flareBodies.add(exchange.readBodyText())
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "challenge NOT DETECTED!",
                    userAgent = "FlareUA/notdet",
                    cookies = listOf(solutionCookie("cf_clearance", "notdet-token", "localhost")),
                    status = 200,
                    responseBody = "flare-body",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val store = MemoryCloudflareCookieStore()
            val interceptor = CloudflareInterceptor({ settings }, store, OkHttpClient())
            val request = requestFor()
            val executed = CopyOnWriteArrayList<Request>()

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executed.add(req)
                        responseFor(req, 200, "retried-ok")
                    },
                ) {
                    responseFor(request, 200, "fallback-body")
                }
            }

            val bypassed = outcome as CloudflareBypassOutcome.Bypassed
            bypassed.response.use { assertEquals("retried-ok", it.body?.string()) }
            assertEquals(1, executed.size)
            assertEquals("cf_clearance=notdet-token", executed.single().header("Cookie"))
            assertEquals("FlareUA/notdet", executed.single().header("User-Agent"))
            assertTrue(parseJson(flareBodies.single())["returnOnlyCookies"].asBoolean())
            assertEquals("FlareUA/notdet", interceptor.userAgentFor("localhost"))
            assertEquals(mapOf("cf_clearance" to "notdet-token"), store.getCookies(request.url))
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun notDetectedImageTemplateStillRetriesWhenResponseFallbackEnabled() {
        val flareBodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            flareBodies.add(exchange.readBodyText())
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge not detected!",
                    userAgent = "FlareUA/image",
                    cookies = listOf(solutionCookie("cf_clearance", "image-token", "localhost")),
                    status = 200,
                    responseBody = "<html><title>Cover (800×600)</title></html>",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                responseFallback = true,
            )
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executed = CopyOnWriteArrayList<Request>()

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executed.add(req)
                        responseFor(req, 200, "retried-image-ok")
                    },
                ) {
                    responseFor(request, 200, "fallback-body")
                }
            }

            val bypassed = outcome as CloudflareBypassOutcome.Bypassed
            bypassed.response.use { assertEquals("retried-image-ok", it.body?.string()) }
            assertEquals(1, executed.size)
            assertEquals("cf_clearance=image-token", executed.single().header("Cookie"))
            assertEquals("FlareUA/image", executed.single().header("User-Agent"))
            assertFalse(parseJson(flareBodies.single())["returnOnlyCookies"].asBoolean())
        }
    }

    @Test
    fun notDetectedImageTemplateWithoutCfClearanceFallsBack() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge not detected!",
                    userAgent = "FlareUA/image",
                    cookies = emptyList(),
                    status = 200,
                    responseBody = "<html><title>Cover (800×600)</title></html>",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                responseFallback = true,
            )
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executeCount = AtomicInteger(0)
            val fallbackCount = AtomicInteger(0)

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }

            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(0, executeCount.get())
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun detectedBranchRetriesWithCookiesEvenWhenResponseFallbackEnabled() {
        val flareBodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            flareBodies.add(exchange.readBodyText())
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge solved!",
                    userAgent = "FlareUA/detected",
                    cookies = listOf(solutionCookie("cf_clearance", "det-token", "localhost")),
                    status = 200,
                    responseBody = "flare-body",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(
                enabled = true,
                url = flare.baseUrl,
                timeoutSeconds = 5,
                responseFallback = true,
            )
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executed = CopyOnWriteArrayList<Request>()

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executed.add(req)
                        responseFor(req, 200, "target-response")
                    },
                ) {
                    responseFor(request, 200, "fallback-body")
                }
            }

            val bypassed = outcome as CloudflareBypassOutcome.Bypassed
            bypassed.response.use { assertEquals("target-response", it.body?.string()) }
            assertEquals(1, executed.size)
            assertEquals("cf_clearance=det-token", executed.single().header("Cookie"))
            assertEquals("FlareUA/detected", executed.single().header("User-Agent"))
            assertFalse(parseJson(flareBodies.single())["returnOnlyCookies"].asBoolean())
        }
    }

    @Test
    fun concurrentBypassCallsForSameHostReuseSingleFlareSolverrResolution() {
        val flareRequests = AtomicInteger(0)
        val flareEntered = CountDownLatch(1)
        val releaseFlare = CountDownLatch(1)
        LocalHttpServer { exchange ->
            flareRequests.incrementAndGet()
            exchange.readBodyText()
            flareEntered.countDown()
            releaseFlare.await(5, TimeUnit.SECONDS)
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge solved!",
                    userAgent = "SharedUA/1.0",
                    cookies = listOf(solutionCookie("cf_clearance", "shared-token", "localhost")),
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val interceptor = CloudflareInterceptor(
                settingsProvider = { settings },
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = OkHttpClient(),
            )
            val request = requestFor()
            val executed = CopyOnWriteArrayList<Request>()
            val execute: (Request) -> Response = { req ->
                executed.add(req)
                responseFor(req, 200, "ok")
            }
            val outcomeA = AtomicReference<CloudflareBypassOutcome?>()
            val outcomeB = AtomicReference<CloudflareBypassOutcome?>()
            val errorA = AtomicReference<Throwable?>()
            val errorB = AtomicReference<Throwable?>()

            fun runBypass(
                outcome: AtomicReference<CloudflareBypassOutcome?>,
                error: AtomicReference<Throwable?>,
            ) {
                try {
                    outcome.set(
                        runBlocking {
                            interceptor.resolveWithFallback(
                                originalRequest = request,
                                originalResponse = null,
                                settings = settings,
                                execute = execute,
                            ) {
                                responseFor(request, 500, "fallback")
                            }
                        },
                    )
                } catch (t: Throwable) {
                    error.set(t)
                }
            }

            val threadA = Thread { runBypass(outcomeA, errorA) }
            val threadB = Thread { runBypass(outcomeB, errorB) }
            try {
                threadA.start()
                assertTrue(flareEntered.await(5, TimeUnit.SECONDS))
                assertTrue(CFClearance.inflightCalls.containsKey("localhost"))
                threadB.start()
                awaitThreadBlocked(threadB)
                assertTrue(
                    threadB.state == Thread.State.WAITING || threadB.state == Thread.State.TIMED_WAITING,
                )
                assertEquals(1, flareRequests.get())
            } finally {
                releaseFlare.countDown()
                threadA.join(5000)
                threadB.join(5000)
            }

            assertFalse(threadA.isAlive)
            assertFalse(threadB.isAlive)
            assertNull(errorA.get())
            assertNull(errorB.get())
            val bypassedA = outcomeA.get() as CloudflareBypassOutcome.Bypassed
            val bypassedB = outcomeB.get() as CloudflareBypassOutcome.Bypassed
            bypassedA.response.use { assertEquals(200, it.code) }
            bypassedB.response.use { assertEquals(200, it.code) }
            assertEquals(1, flareRequests.get())
            assertEquals(2, executed.size)
            executed.forEach { executedRequest ->
                assertEquals("cf_clearance=shared-token", executedRequest.header("Cookie"))
                assertEquals("SharedUA/1.0", executedRequest.header("User-Agent"))
            }
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun waiterExhaustsBoundedPassesWhenInflightOnlyReportsNotDetected() {
        val flareRequests = AtomicInteger(0)
        LocalHttpServer { exchange ->
            flareRequests.incrementAndGet()
            exchange.readBodyText()
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge solved!",
                    cookies = listOf(solutionCookie("cf_clearance", "token", "localhost")),
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val seeded = CompletableFuture<CFClearance.Result>().apply {
                complete(CFClearance.Result.CloudflareNotDetected)
            }
            CFClearance.inflightCalls["localhost"] = seeded
            val executeCount = AtomicInteger(0)

            assertThrows(CloudflareBypassException::class.java) {
                interceptor.bypass(request, null, settings) { req ->
                    executeCount.incrementAndGet()
                    responseFor(req, 200)
                }
            }
            assertSame(seeded, CFClearance.inflightCalls["localhost"])
            assertEquals(0, flareRequests.get())
            assertEquals(0, executeCount.get())

            val fallbackCount = AtomicInteger(0)
            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }
            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(0, executeCount.get())
            assertEquals(0, flareRequests.get())
        }
    }

    @Test
    fun notDetectedWithoutCfClearanceFailsWithinBoundedAttemptsAndFallsBack() {
        val flareRequests = AtomicInteger(0)
        LocalHttpServer { exchange ->
            flareRequests.incrementAndGet()
            exchange.readBodyText()
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge not detected!",
                    userAgent = "FlareUA/no-cookie",
                    cookies = listOf(solutionCookie("other_cookie", "value", "localhost")),
                    status = 200,
                    responseBody = "flare-body",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val interceptor = CloudflareInterceptor({ settings }, MemoryCloudflareCookieStore(), OkHttpClient())
            val request = requestFor()
            val executeCount = AtomicInteger(0)

            assertThrows(CloudflareBypassException::class.java) {
                interceptor.bypass(request, null, settings) { req ->
                    executeCount.incrementAndGet()
                    responseFor(req, 200)
                }
            }
            assertEquals(1, flareRequests.get())
            assertTrue(flareRequests.get() <= CloudflareInterceptor.MAX_RESOLVE_PASSES)
            assertEquals(0, executeCount.get())
            assertTrue(CFClearance.inflightCalls.isEmpty())

            val fallbackCount = AtomicInteger(0)
            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 200)
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }
            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(2, flareRequests.get())
            assertEquals(0, executeCount.get())
        }
    }

    @Test
    fun retryStillChallengedFallsBackInsteadOfReturningChallengeAsBypassed() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondJson(
                200,
                flareResponseJson(
                    message = "Challenge solved!",
                    userAgent = "FlareUA/retry",
                    cookies = listOf(solutionCookie("cf_clearance", "token", "localhost")),
                    status = 200,
                    responseBody = "flare-body",
                ),
            )
        }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val interceptor = CloudflareInterceptor(
                settingsProvider = { settings },
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = OkHttpClient(),
            )
            val request = requestFor()
            val executeCount = AtomicInteger(0)
            val fallbackCount = AtomicInteger(0)

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req ->
                        executeCount.incrementAndGet()
                        responseFor(req, 403, "still blocked", serverHeader = "cloudflare")
                    },
                ) {
                    fallbackCount.incrementAndGet()
                    responseFor(request, 200, "fallback-body")
                }
            }

            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals(1, fallbackCount.get())
            assertEquals(1, executeCount.get())
            assertTrue(CFClearance.inflightCalls.isEmpty())
        }
    }

    @Test
    fun inflightWaiterFallsBackWhenItsRetryIsStillChallenged() {
        val completed = CompletableFuture<CFClearance.Result>()
        completed.complete(CFClearance.Result.CloudflareBypassed("WaiterUA/1.0"))
        CFClearance.inflightCalls["localhost"] = completed
        val settings = CloudflareSettings(enabled = true, url = "http://localhost:1", timeoutSeconds = 1)
        val interceptor = CloudflareInterceptor(
            settingsProvider = { settings },
            cookieStore = MemoryCloudflareCookieStore(),
            baseClient = OkHttpClient(),
        )
        val request = requestFor()
        val executeCount = AtomicInteger(0)
        val fallbackCount = AtomicInteger(0)

        val outcome = runBlocking {
            interceptor.resolveWithFallback(
                originalRequest = request,
                originalResponse = null,
                settings = settings,
                execute = { req ->
                    executeCount.incrementAndGet()
                    responseFor(req, 403, "still blocked", serverHeader = "cloudflare-nginx")
                },
            ) {
                fallbackCount.incrementAndGet()
                responseFor(request, 200, "fallback-body")
            }
        }

        val fallback = outcome as CloudflareBypassOutcome.Fallback
        fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
        assertEquals(1, fallbackCount.get())
        assertEquals(CloudflareInterceptor.MAX_RESOLVE_PASSES, executeCount.get())
        CFClearance.inflightCalls.remove("localhost")
    }

    @Test
    fun resolveWithFallbackLogsFailureAndUsesWebViewFallback() {
        LocalHttpServer { exchange -> exchange.respond(500, "solver-error") }.use { flare ->
            val settings = CloudflareSettings(enabled = true, url = flare.baseUrl, timeoutSeconds = 5)
            val messages = CopyOnWriteArrayList<String>()
            val errors = CopyOnWriteArrayList<Throwable?>()
            val interceptor = CloudflareInterceptor(
                settingsProvider = { settings },
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = OkHttpClient(),
                logger = { message, error ->
                    messages.add(message)
                    errors.add(error)
                },
            )
            val request = requestFor()

            val outcome = runBlocking {
                interceptor.resolveWithFallback(
                    originalRequest = request,
                    originalResponse = null,
                    settings = settings,
                    execute = { req -> responseFor(req, 200, "retried-body") },
                ) {
                    responseFor(request, 200, "fallback-body")
                }
            }

            val fallback = outcome as CloudflareBypassOutcome.Fallback
            fallback.response.use { assertEquals("fallback-body", it.body?.string()) }
            assertEquals("Attempting FlareSolverr for localhost", messages.first())
            assertEquals("FlareSolverr attempt failed for localhost", messages.last())
            assertEquals(2, messages.size)
            assertNull(errors.first())
            assertTrue(errors.last() is IOException)
        }
    }
}
