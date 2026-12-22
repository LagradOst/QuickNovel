package com.lagradost.quicknovel.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareSettingsTest {
    @Test
    fun defaultsAndKeyConstantsMatchContract() {
        val defaults = CloudflareSettings()

        assertFalse(defaults.enabled)
        assertEquals("http://localhost:8191", defaults.url)
        assertEquals(60, defaults.timeoutSeconds)
        assertEquals("quicknovel", defaults.sessionName)
        assertEquals(15, defaults.sessionTtlMinutes)
        assertFalse(defaults.responseFallback)

        assertEquals("flare_solverr_enabled", CloudflareSettings.KEY_ENABLED)
        assertEquals("flare_solverr_url", CloudflareSettings.KEY_URL)
        assertEquals("flare_solverr_timeout", CloudflareSettings.KEY_TIMEOUT)
        assertEquals("flare_solverr_session_name", CloudflareSettings.KEY_SESSION_NAME)
        assertEquals("flare_solverr_session_ttl", CloudflareSettings.KEY_SESSION_TTL)
        assertEquals("flare_solverr_response_fallback", CloudflareSettings.KEY_RESPONSE_FALLBACK)
        assertFalse(CloudflareSettings.DEFAULT_ENABLED)
        assertEquals("http://localhost:8191", CloudflareSettings.DEFAULT_URL)
        assertEquals(60, CloudflareSettings.DEFAULT_TIMEOUT_SECONDS)
        assertEquals("quicknovel", CloudflareSettings.DEFAULT_SESSION_NAME)
        assertEquals(15, CloudflareSettings.DEFAULT_SESSION_TTL_MINUTES)
        assertFalse(CloudflareSettings.DEFAULT_RESPONSE_FALLBACK)
    }

    @Test
    fun fromValuesParsesValidTypedAndStringValues() {
        val typed = CloudflareSettings.fromValues(
            mapOf<String, Any?>(
                CloudflareSettings.KEY_ENABLED to true,
                CloudflareSettings.KEY_URL to "http://localhost:9191/",
                CloudflareSettings.KEY_TIMEOUT to 30,
                CloudflareSettings.KEY_SESSION_NAME to "custom-session",
                CloudflareSettings.KEY_SESSION_TTL to 25,
                CloudflareSettings.KEY_RESPONSE_FALLBACK to true,
            ),
        )
        assertEquals(
            CloudflareSettings(
                enabled = true,
                url = "http://localhost:9191/",
                timeoutSeconds = 30,
                sessionName = "custom-session",
                sessionTtlMinutes = 25,
                responseFallback = true,
            ),
            typed,
        )

        val stringy = CloudflareSettings.fromValues(
            mapOf<String, Any?>(
                CloudflareSettings.KEY_ENABLED to " TRUE ",
                CloudflareSettings.KEY_URL to "  http://localhost:7777  ",
                CloudflareSettings.KEY_TIMEOUT to "45",
                CloudflareSettings.KEY_SESSION_NAME to "  padded  ",
                CloudflareSettings.KEY_SESSION_TTL to 18.9,
                CloudflareSettings.KEY_RESPONSE_FALLBACK to "false",
                "unrelated_key" to "ignored",
            ),
        )
        assertTrue(stringy.enabled)
        assertEquals("http://localhost:7777", stringy.url)
        assertEquals(45, stringy.timeoutSeconds)
        assertEquals("padded", stringy.sessionName)
        assertEquals(18, stringy.sessionTtlMinutes)
        assertFalse(stringy.responseFallback)
    }

    @Test
    fun fromValuesUsesDefaultsForMissingInvalidBlankAndNullValues() {
        assertEquals(CloudflareSettings(), CloudflareSettings.fromValues(emptyMap()))
        assertEquals(
            CloudflareSettings(),
            CloudflareSettings.fromValues(
                mapOf<String, Any?>(
                    CloudflareSettings.KEY_ENABLED to "yes",
                    CloudflareSettings.KEY_URL to "   ",
                    CloudflareSettings.KEY_TIMEOUT to "not-a-number",
                    CloudflareSettings.KEY_SESSION_NAME to 42,
                    CloudflareSettings.KEY_SESSION_TTL to null,
                    CloudflareSettings.KEY_RESPONSE_FALLBACK to "maybe",
                ),
            ),
        )
        assertEquals(
            CloudflareSettings(),
            CloudflareSettings.fromValues(
                mapOf<String, Any?>(
                    CloudflareSettings.KEY_ENABLED to 1,
                    CloudflareSettings.KEY_URL to 99,
                    CloudflareSettings.KEY_TIMEOUT to true,
                    CloudflareSettings.KEY_SESSION_TTL to "12.5",
                    CloudflareSettings.KEY_RESPONSE_FALLBACK to " ",
                ),
            ),
        )
    }

    @Test
    fun fromValuesClampsNegativeNumbersToZero() {
        val fromNumbers = CloudflareSettings.fromValues(
            mapOf<String, Any?>(
                CloudflareSettings.KEY_TIMEOUT to -5,
                CloudflareSettings.KEY_SESSION_TTL to -1L,
            ),
        )
        assertEquals(0, fromNumbers.timeoutSeconds)
        assertEquals(0, fromNumbers.sessionTtlMinutes)

        val fromStrings = CloudflareSettings.fromValues(
            mapOf<String, Any?>(
                CloudflareSettings.KEY_TIMEOUT to " -9 ",
                CloudflareSettings.KEY_SESSION_TTL to "-3",
            ),
        )
        assertEquals(0, fromStrings.timeoutSeconds)
        assertEquals(0, fromStrings.sessionTtlMinutes)
    }

    @Test
    fun fromValuesClampsNumbersToUiMaximums() {
        val settings = CloudflareSettings.fromValues(
            mapOf<String, Any?>(
                CloudflareSettings.KEY_TIMEOUT to 10_000,
                CloudflareSettings.KEY_SESSION_TTL to 10_000,
            ),
        )

        assertEquals(CloudflareSettings.MAX_TIMEOUT_SECONDS, settings.timeoutSeconds)
        assertEquals(CloudflareSettings.MAX_SESSION_TTL_MINUTES, settings.sessionTtlMinutes)
    }
}
