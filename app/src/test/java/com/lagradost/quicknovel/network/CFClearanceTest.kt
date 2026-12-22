package com.lagradost.quicknovel.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CFClearanceTest {
    @Test
    fun resolveWithFlareSolverBuildsGetPayloadAndParsesResponse() {
        val methods = CopyOnWriteArrayList<String>()
        val paths = CopyOnWriteArrayList<String>()
        val contentTypes = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<String>()
        val responseJson = """
            {
              "solution": {
                "url": "http://localhost/target",
                "status": 200,
                "headers": {"Server": "cloudflare"},
                "response": "<html>ok</html>",
                "cookies": [
                  {
                    "name": "cf_clearance",
                    "value": "token",
                    "domain": "localhost",
                    "path": "/",
                    "expires": 1700000000.5,
                    "size": 10,
                    "httpOnly": true,
                    "secure": true,
                    "session": false,
                    "sameSite": "None"
                  }
                ],
                "userAgent": "FlareAgent/1.0"
              },
              "status": "ok",
              "message": "Challenge solved!",
              "startTimestamp": 1,
              "endTimestamp": 2,
              "version": "3.0.0",
              "unexpectedField": "ignored"
            }
        """.trimIndent()

        LocalHttpServer { exchange ->
            methods.add(exchange.requestMethod)
            paths.add(exchange.requestURI.path)
            contentTypes.add(exchange.requestHeaders.getFirst("Content-Type"))
            bodies.add(exchange.readBodyText())
            exchange.respondJson(200, responseJson)
        }.use { server ->
            val store = MemoryCloudflareCookieStore()
            store.saveCookies(
                listOf(
                    CloudflareCookie("cf_clearance", "stale", "localhost"),
                    CloudflareCookie("sessionid", "sess-1", "localhost"),
                    CloudflareCookie("unrelated", "nope", "other.example"),
                ),
            )
            val request = Request.Builder()
                .url(testUrl("localhost", "/target").newBuilder().addQueryParameter("id", "7").build())
                .build()
            val settings = CloudflareSettings(
                enabled = true,
                url = "  ${server.baseUrl}  ",
                timeoutSeconds = 30,
                sessionName = "qsession",
                sessionTtlMinutes = 20,
            )

            val result = CFClearance.resolveWithFlareSolver(
                originalRequest = request,
                onlyCookies = true,
                settings = settings,
                cookieStore = store,
                baseClient = OkHttpClient(),
            )

            assertEquals(listOf("POST"), methods)
            assertEquals(listOf("/v1"), paths)
            assertTrue(contentTypes.single().startsWith("application/json"))
            val payload = parseJson(bodies.single())
            assertEquals("request.get", payload["cmd"].asText())
            assertEquals(request.url.toString(), payload["url"].asText())
            assertEquals(30_000, payload["maxTimeout"].asInt())
            assertEquals("qsession", payload["session"].asText())
            assertEquals(20, payload["session_ttl_minutes"].asInt())
            assertTrue(payload["returnOnlyCookies"].asBoolean())
            assertTrue(payload.has("postData"))
            assertTrue(payload["postData"].isNull)
            assertFalse(payload.has("proxy"))
            val sentCookies = payload["cookies"]
            assertEquals(1, sentCookies.size())
            assertEquals("sessionid", sentCookies[0]["name"].asText())
            assertEquals("sess-1", sentCookies[0]["value"].asText())

            assertEquals("Challenge solved!", result.message)
            assertEquals(200, result.solution.status)
            assertEquals("<html>ok</html>", result.solution.response)
            assertEquals("FlareAgent/1.0", result.solution.userAgent)
            assertEquals("cloudflare", result.solution.headers?.get("Server"))
            val cookie = result.solution.cookies.single()
            assertEquals("cf_clearance", cookie.name)
            assertEquals("token", cookie.value)
            assertEquals("localhost", cookie.domain)
            assertEquals("/", cookie.path)
            assertEquals(1700000000.5, cookie.expires!!, 0.0001)
            assertEquals(10, cookie.size)
            assertTrue(cookie.httpOnly == true)
            assertTrue(cookie.secure == true)
            assertEquals("None", cookie.sameSite)
        }
    }

    @Test
    fun resolveWithFlareSolverBuildsPostPayloadWithBodyAndFallbackFlag() {
        val bodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            bodies.add(exchange.readBodyText())
            exchange.respondJson(200, flareResponseJson("Challenge solved!"))
        }.use { server ->
            val request = Request.Builder()
                .url(testUrl("localhost", "/target"))
                .post("a=1&b=2".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()
            val settings = CloudflareSettings(
                enabled = true,
                url = server.baseUrl,
                timeoutSeconds = 12,
                sessionName = "post-session",
                sessionTtlMinutes = 7,
                responseFallback = true,
            )

            CFClearance.resolveWithFlareSolver(
                originalRequest = request,
                onlyCookies = false,
                settings = settings,
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = OkHttpClient(),
            )

            val payload = parseJson(bodies.single())
            assertEquals("request.post", payload["cmd"].asText())
            assertEquals(request.url.toString(), payload["url"].asText())
            assertEquals("a=1&b=2", payload["postData"].asText())
            assertFalse(payload["returnOnlyCookies"].asBoolean())
            assertEquals(12_000, payload["maxTimeout"].asInt())
            assertEquals("post-session", payload["session"].asText())
            assertEquals(7, payload["session_ttl_minutes"].asInt())
            assertEquals(0, payload["cookies"].size())
        }
    }

    @Test
    fun resolveWithFlareSolverHandlesEmptyPostBodyAndTimeoutClamps() {
        val bodies = CopyOnWriteArrayList<String>()
        LocalHttpServer { exchange ->
            bodies.add(exchange.readBodyText())
            exchange.respondJson(200, flareResponseJson("Challenge solved!"))
        }.use { server ->
            val request = Request.Builder()
                .url(testUrl("localhost", "/target"))
                .post("".toRequestBody(null))
                .build()
            val clampedLow = CloudflareSettings(
                enabled = true,
                url = server.baseUrl,
                timeoutSeconds = -10,
                sessionTtlMinutes = -3,
            )
            val clampedHigh = CloudflareSettings(
                enabled = true,
                url = server.baseUrl,
                timeoutSeconds = Int.MAX_VALUE,
            )
            val client = OkHttpClient()

            CFClearance.resolveWithFlareSolver(
                originalRequest = request,
                onlyCookies = true,
                settings = clampedLow,
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = client,
            )
            CFClearance.resolveWithFlareSolver(
                originalRequest = request,
                onlyCookies = true,
                settings = clampedHigh,
                cookieStore = MemoryCloudflareCookieStore(),
                baseClient = client,
            )

            assertEquals(2, bodies.size)
            val lowPayload = parseJson(bodies[0])
            assertEquals("request.post", lowPayload["cmd"].asText())
            assertEquals("", lowPayload["postData"].asText())
            assertEquals(0, lowPayload["maxTimeout"].asInt())
            assertEquals(0, lowPayload["session_ttl_minutes"].asInt())
            val highPayload = parseJson(bodies[1])
            assertEquals(2_000_000_000, highPayload["maxTimeout"].asInt())
        }
    }

    @Test
    fun resolveWithFlareSolverThrowsOnHttpError() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondJson(500, flareResponseJson("Challenge solved!"))
        }.use { server ->
            val settings = CloudflareSettings(enabled = true, url = server.baseUrl, timeoutSeconds = 5)
            val error = assertThrows(IOException::class.java) {
                CFClearance.resolveWithFlareSolver(
                    originalRequest = requestFor(),
                    onlyCookies = true,
                    settings = settings,
                    cookieStore = MemoryCloudflareCookieStore(),
                    baseClient = OkHttpClient(),
                )
            }
            assertTrue(error.message!!.contains("500"))
        }
    }

    @Test
    fun resolveWithFlareSolverThrowsOnEmptyBody() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondWithoutBody(200)
        }.use { server ->
            val settings = CloudflareSettings(enabled = true, url = server.baseUrl, timeoutSeconds = 5)
            assertThrows(IOException::class.java) {
                CFClearance.resolveWithFlareSolver(
                    originalRequest = requestFor(),
                    onlyCookies = true,
                    settings = settings,
                    cookieStore = MemoryCloudflareCookieStore(),
                    baseClient = OkHttpClient(),
                )
            }
        }
    }

    @Test
    fun resolveWithFlareSolverThrowsOnMalformedJson() {
        LocalHttpServer { exchange ->
            exchange.readBodyText()
            exchange.respondJson(200, "{not-json")
        }.use { server ->
            val settings = CloudflareSettings(enabled = true, url = server.baseUrl, timeoutSeconds = 5)
            assertThrows(IOException::class.java) {
                CFClearance.resolveWithFlareSolver(
                    originalRequest = requestFor(),
                    onlyCookies = true,
                    settings = settings,
                    cookieStore = MemoryCloudflareCookieStore(),
                    baseClient = OkHttpClient(),
                )
            }
        }
    }

    @Test
    fun requestWithFlareSolverrThrowsWhenCfClearanceMissing() {
        val response = CFClearance.FlareSolverResponse(
            solution = CFClearance.FlareSolverSolution(
                url = "http://localhost/target",
                status = 200,
                cookies = listOf(
                    CFClearance.FlareSolverSolutionCookie(
                        name = "other_cookie",
                        value = "value",
                        domain = "localhost",
                    ),
                ),
                userAgent = "FlareAgent/1.0",
            ),
            message = "Challenge solved!",
        )
        val store = RecordingCookieStore()
        val setUserAgent = AtomicReference<String?>()

        assertThrows(CloudflareBypassException::class.java) {
            CFClearance.requestWithFlareSolverr(
                flareSolverResponse = response,
                setUserAgent = { setUserAgent.set(it) },
                originalRequest = requestFor(),
                cookieStore = store,
            )
        }

        assertNull(setUserAgent.get())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun requestWithFlareSolverrRejectsBlankCfClearanceValue() {
        val response = CFClearance.FlareSolverResponse(
            solution = CFClearance.FlareSolverSolution(
                url = "http://localhost/target",
                status = 200,
                cookies = listOf(
                    CFClearance.FlareSolverSolutionCookie(
                        name = "cf_clearance",
                        value = "   ",
                        domain = "localhost",
                    ),
                ),
                userAgent = "FlareAgent/1.0",
            ),
            message = "Challenge solved!",
        )
        val store = RecordingCookieStore()
        val setUserAgent = AtomicReference<String?>()

        assertThrows(CloudflareBypassException::class.java) {
            CFClearance.requestWithFlareSolverr(
                flareSolverResponse = response,
                setUserAgent = { setUserAgent.set(it) },
                originalRequest = requestFor(),
                cookieStore = store,
            )
        }

        assertNull(setUserAgent.get())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun requestWithFlareSolverrRejectsCfClearanceForOtherDomain() {
        val response = CFClearance.FlareSolverResponse(
            solution = CFClearance.FlareSolverSolution(
                url = "http://localhost/target",
                status = 200,
                cookies = listOf(
                    CFClearance.FlareSolverSolutionCookie(
                        name = "cf_clearance",
                        value = "token",
                        domain = "other.example",
                    ),
                ),
                userAgent = "FlareAgent/1.0",
            ),
            message = "Challenge solved!",
        )
        val store = RecordingCookieStore()

        assertThrows(CloudflareBypassException::class.java) {
            CFClearance.requestWithFlareSolverr(
                flareSolverResponse = response,
                setUserAgent = {},
                originalRequest = requestFor(),
                cookieStore = store,
            )
        }

        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun requestWithFlareSolverrPersistsCookiesAndBuildsRequestHeaders() {
        val response = CFClearance.FlareSolverResponse(
            solution = CFClearance.FlareSolverSolution(
                url = "http://localhost/target",
                status = 200,
                cookies = listOf(
                    CFClearance.FlareSolverSolutionCookie(
                        name = "cf_clearance",
                        value = "token-1",
                        domain = "localhost",
                        path = "/",
                        expires = 1234.5,
                        secure = true,
                        httpOnly = true,
                    ),
                    CFClearance.FlareSolverSolutionCookie(
                        name = "sessionid",
                        value = "sess",
                        domain = "localhost",
                        path = "/app",
                    ),
                    CFClearance.FlareSolverSolutionCookie(
                        name = "unrelated",
                        value = "nope",
                        domain = "other.test",
                    ),
                ),
                userAgent = "SolutionUA/2.0",
            ),
            message = "Challenge solved!",
        )
        val store = RecordingCookieStore()
        val setUserAgent = AtomicReference<String?>()
        val originalRequest = Request.Builder()
            .url(testUrl("localhost", "/target"))
            .header("Accept", "text/html")
            .header("User-Agent", "OldUA/1.0")
            .build()

        val request = CFClearance.requestWithFlareSolverr(
            flareSolverResponse = response,
            setUserAgent = { setUserAgent.set(it) },
            originalRequest = originalRequest,
            cookieStore = store,
        )

        assertEquals("SolutionUA/2.0", setUserAgent.get())
        assertEquals(1, store.saved.size)
        val saved = store.saved.single()
        assertEquals(3, saved.size)
        val clearance = saved.single { it.name == "cf_clearance" }
        assertEquals("token-1", clearance.value)
        assertEquals("localhost", clearance.domain)
        assertEquals("/", clearance.path)
        assertEquals(1234.5, clearance.expires!!, 0.0001)
        assertTrue(clearance.secure == true)
        assertTrue(clearance.httpOnly == true)
        val sessionCookie = saved.single { it.name == "sessionid" }
        assertEquals("/app", sessionCookie.path)
        assertTrue(saved.any { it.name == "unrelated" && it.domain == "other.test" })

        assertEquals("SolutionUA/2.0", request.header("User-Agent"))
        assertEquals("text/html", request.header("Accept"))
        val cookieHeader = request.header("Cookie")!!
        assertTrue(cookieHeader.contains("cf_clearance=token-1"))
        assertTrue(cookieHeader.contains("sessionid=sess"))
        assertFalse(cookieHeader.contains("unrelated"))
    }

    @Test
    fun buildRequestWithStoredCookiesIncludesOnlyMatchingHostCookies() {
        val store = MemoryCloudflareCookieStore()
        store.saveCookies(
            listOf(
                CloudflareCookie("a", "1", "localhost"),
                CloudflareCookie("b", "2", ".localhost"),
                CloudflareCookie("c", "3", "sub.localhost"),
                CloudflareCookie("d", "4", "elsewhere.test"),
            ),
        )
        val originalRequest = Request.Builder()
            .url(testUrl("localhost", "/target"))
            .header("Cookie", "stale=1")
            .header("User-Agent", "OldUA/1.0")
            .build()

        val request = CFClearance.buildRequestWithStoredCookies(
            originalRequest,
            "Agent/9.0",
            store,
        )

        assertEquals("Agent/9.0", request.header("User-Agent"))
        val cookiePairs = request.header("Cookie")!!.split("; ").toSet()
        assertEquals(setOf("a=1", "b=2"), cookiePairs)

        val noCookieRequest = CFClearance.buildRequestWithStoredCookies(
            requestFor(testUrl("sub.localhost", "/target")),
            "Agent/9.0",
            MemoryCloudflareCookieStore(),
        )
        assertNull(noCookieRequest.header("Cookie"))
        assertEquals("Agent/9.0", noCookieRequest.header("User-Agent"))
    }

    @Test
    fun buildClientAppliesBoundedCallAndReadTimeouts() {
        val base = OkHttpClient()

        val normal = CFClearance.buildClient(base, 10)
        assertEquals(20_000L, normal.callTimeoutMillis.toLong())
        assertEquals(15_000L, normal.readTimeoutMillis.toLong())

        val clampedLow = CFClearance.buildClient(base, -4)
        assertEquals(10_000L, clampedLow.callTimeoutMillis.toLong())
        assertEquals(5_000L, clampedLow.readTimeoutMillis.toLong())

        val clampedHigh = CFClearance.buildClient(base, Int.MAX_VALUE)
        assertEquals(2_000_010_000L, clampedHigh.callTimeoutMillis.toLong())
        assertEquals(2_000_005_000L, clampedHigh.readTimeoutMillis.toLong())
    }

    @Test
    fun resolveWithFlareSolverSerializesConcurrentRequests() {
        val requestCount = AtomicInteger(0)
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondClientCall = CountDownLatch(1)

        LocalHttpServer { exchange ->
            val index = requestCount.getAndIncrement()
            exchange.readBodyText()
            if (index == 0) {
                firstEntered.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
            }
            exchange.respondJson(200, flareResponseJson("Challenge solved!"))
        }.use { server ->
            val settings = CloudflareSettings(enabled = true, url = server.baseUrl, timeoutSeconds = 10)
            val request = requestFor()
            val clientCalls = AtomicInteger(0)
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (clientCalls.incrementAndGet() == 2) secondClientCall.countDown()
                    chain.proceed(chain.request())
                }
                .build()
            val resultA = AtomicReference<CFClearance.FlareSolverResponse?>()
            val resultB = AtomicReference<CFClearance.FlareSolverResponse?>()
            val errorA = AtomicReference<Throwable?>()
            val errorB = AtomicReference<Throwable?>()
            val threadA = Thread {
                try {
                    resultA.set(
                        CFClearance.resolveWithFlareSolver(
                            originalRequest = request,
                            onlyCookies = true,
                            settings = settings,
                            cookieStore = MemoryCloudflareCookieStore(),
                            baseClient = client,
                        ),
                    )
                } catch (t: Throwable) {
                    errorA.set(t)
                }
            }
            val threadB = Thread {
                try {
                    resultB.set(
                        CFClearance.resolveWithFlareSolver(
                            originalRequest = request,
                            onlyCookies = true,
                            settings = settings,
                            cookieStore = MemoryCloudflareCookieStore(),
                            baseClient = client,
                        ),
                    )
                } catch (t: Throwable) {
                    errorB.set(t)
                }
            }

            try {
                threadA.start()
                assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
                threadB.start()
                awaitThreadBlocked(threadB)
                assertTrue(
                    threadB.state == Thread.State.WAITING || threadB.state == Thread.State.TIMED_WAITING,
                )
                assertEquals(1L, secondClientCall.count)
                assertEquals(1, requestCount.get())
            } finally {
                releaseFirst.countDown()
                threadA.join(5000)
                threadB.join(5000)
            }

            assertFalse(threadA.isAlive)
            assertFalse(threadB.isAlive)
            assertNull(errorA.get())
            assertNull(errorB.get())
            assertEquals("Challenge solved!", resultA.get()!!.message)
            assertEquals("Challenge solved!", resultB.get()!!.message)
            assertEquals(2, requestCount.get())
        }
    }
}
