package com.lagradost.quicknovel.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareCookieStoreTest {
    @Test
    fun savedCookiesAreReturnedForMatchingHost() {
        val store = MemoryCloudflareCookieStore()
        store.saveCookies(
            listOf(
                CloudflareCookie("cf_clearance", "token", "example.com"),
                CloudflareCookie(
                    name = "session",
                    value = "abc",
                    domain = "example.com",
                    path = "/",
                    secure = true,
                    httpOnly = true,
                ),
            ),
        )

        assertEquals(
            mapOf("cf_clearance" to "token", "session" to "abc"),
            store.getCookies(testUrl("example.com", "/any/path")),
        )
    }

    @Test
    fun domainMatchingHandlesLeadingDotSubdomainsAndCase() {
        val store = MemoryCloudflareCookieStore()
        store.saveCookies(listOf(CloudflareCookie("cf_clearance", "parent", ".Example.com")))

        assertEquals(mapOf("cf_clearance" to "parent"), store.getCookies(testUrl("example.com")))
        assertEquals(
            mapOf("cf_clearance" to "parent"),
            store.getCookies(testUrl("sub.example.com")),
        )
        assertEquals(
            mapOf("cf_clearance" to "parent"),
            store.getCookies(testUrl("deep.sub.example.com")),
        )
        assertTrue(store.getCookies(testUrl("notexample.com")).isEmpty())
        assertTrue(store.getCookies(testUrl("example.com.evil.test")).isEmpty())
    }

    @Test
    fun blankValuesAndBlankDomainsAreFiltered() {
        val store = MemoryCloudflareCookieStore()
        store.saveCookies(
            listOf(
                CloudflareCookie("valid", "keep", "example.com"),
                CloudflareCookie("spaces", "   ", "example.com"),
                CloudflareCookie("empty", "", "example.com"),
                CloudflareCookie("no_domain", "value", ""),
                CloudflareCookie("dot_only", "value", " . "),
            ),
        )

        assertEquals(mapOf("valid" to "keep"), store.getCookies(testUrl("example.com")))
    }

    @Test
    fun savingSameDomainAndNameReplacesPreviousValue() {
        val store = MemoryCloudflareCookieStore()
        store.saveCookies(listOf(CloudflareCookie("cf_clearance", "old", "example.com")))
        store.saveCookies(listOf(CloudflareCookie("cf_clearance", "new", "example.com")))

        assertEquals(mapOf("cf_clearance" to "new"), store.getCookies(testUrl("example.com")))
    }

    @Test
    fun clearCookiesForHostRemovesOnlyMatchingDomains() {
        val store = MemoryCloudflareCookieStore()
        store.saveCookies(
            listOf(
                CloudflareCookie("parent", "one", "example.com"),
                CloudflareCookie("dot_parent", "two", ".example.com"),
                CloudflareCookie("other", "three", "other.test"),
            ),
        )

        store.clearCookiesForHost(testUrl("example.com"))

        assertTrue(store.getCookies(testUrl("example.com")).isEmpty())
        assertTrue(store.getCookies(testUrl("sub.example.com")).isEmpty())
        assertEquals(mapOf("other" to "three"), store.getCookies(testUrl("other.test")))
    }

    @Test
    fun androidSetCookieSerializationIncludesScopingAttributes() {
        val formatted = AndroidCloudflareCookieStore.buildSetCookie(
            CloudflareCookie(
                name = "cf_clearance",
                value = "token",
                domain = ".example.com",
                path = "/",
                expires = 1_700_000_000.0,
                secure = true,
                httpOnly = true,
            ),
        )

        assertEquals(
            "cf_clearance=token; Domain=.example.com; Path=/; " +
                "Expires=Tue, 14 Nov 2023 22:13:20 GMT; Secure; HttpOnly",
            formatted,
        )
    }

    @Test
    fun androidSetCookieSerializationOmitsUnsetAttributes() {
        val formatted = AndroidCloudflareCookieStore.buildSetCookie(
            CloudflareCookie(
                name = "session",
                value = "abc",
                domain = "example.com",
            ),
        )

        assertEquals("session=abc; Domain=example.com", formatted)
    }
}
