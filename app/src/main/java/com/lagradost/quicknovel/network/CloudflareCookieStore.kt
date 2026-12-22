package com.lagradost.quicknovel.network

import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

data class CloudflareCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String? = null,
    val expires: Double? = null,
    val secure: Boolean? = null,
    val httpOnly: Boolean? = null,
)

interface CloudflareCookieStore {
    fun getCookies(url: HttpUrl): Map<String, String>

    fun saveCookies(cookies: List<CloudflareCookie>)

    fun clearCookiesForHost(url: HttpUrl)
}

/** Simplified in-memory store for JVM tests; path, secure and expiry scoping is handled by the Android store. */
class MemoryCloudflareCookieStore : CloudflareCookieStore {
    private val cookies = ConcurrentHashMap<String, CloudflareCookie>()

    override fun getCookies(url: HttpUrl): Map<String, String> {
        return cookies.values
            .filter { it.value.isNotBlank() && domainMatches(it.domain, url.host) }
            .associate { it.name to it.value }
    }

    override fun saveCookies(cookies: List<CloudflareCookie>) {
        cookies.forEach { cookie ->
            this.cookies["${cookie.domain}|${cookie.name}"] = cookie
        }
    }

    override fun clearCookiesForHost(url: HttpUrl) {
        val host = url.host
        cookies.entries.removeAll { domainMatches(it.value.domain, host) }
    }

    private fun domainMatches(domain: String, host: String): Boolean {
        val normalizedDomain = domain.trim().removePrefix(".").lowercase()
        val normalizedHost = host.lowercase()
        if (normalizedDomain.isEmpty()) return false
        return normalizedHost == normalizedDomain || normalizedHost.endsWith(".$normalizedDomain")
    }
}
