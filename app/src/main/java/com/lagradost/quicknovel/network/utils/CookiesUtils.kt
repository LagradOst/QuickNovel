package com.lagradost.quicknovel.network.utils

import android.util.Base64
import android.webkit.CookieManager
import com.lagradost.quicknovel.DataStore.mapper
import com.lagradost.quicknovel.DataStore.toKotlinObject
import okhttp3.HttpUrl

data class HostSession(
    val cookies: Map<String, String>,
    val headers: Map<String, String>
)

object CookiesUtils {
    private const val HEADER_COOKIE_NAME = "__quicknovel_headers"
    private const val HEADER_URL_NAME = "https://headers"
    /** Parses a raw cookie string into a key-value Map */
    fun parseCookieMap(cookie: String?): Map<String, String> {
        if (cookie.isNullOrBlank()) return emptyMap()
        return cookie.split(";").mapNotNull { pair ->
            val split = pair.split("=", limit = 2)
            val key = split.getOrNull(0)?.trim() ?: ""
            val value = split.getOrNull(1)?.trim() ?: ""
            if (key.isNotBlank() && value.isNotBlank()) {
                key to value
            } else {
                null
            }
        }.toMap()
    }

    /** Converts a cookie Map back into a single string for HTTP headers */
    fun Map<String, String>.toCookieString() =
        this.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** Retrieves all cookies for a URL from CookieManager */
    fun getAllCookiesForUrl(uri: HttpUrl): Map<String, String> {
        val manager = CookieManager.getInstance()
        val rootCookies = parseCookieMap(manager.getCookie("${uri.scheme}://${uri.topPrivateDomain() ?: uri.host}"))
        val subCookies = parseCookieMap(manager.getCookie(uri.toString()))
        return (rootCookies + subCookies).filter { it.value.isNotBlank() }
    }

    /** Extracts and decodes headers stored inside the header cookie on the pseudo-domain */
    fun getHeadersForUrl(uri: HttpUrl): Map<String, String> {
        val cookies = parseCookieMap(CookieManager.getInstance().getCookie("$HEADER_URL_NAME.${uri.host}/"))
        val headerCookieVal = cookies[HEADER_COOKIE_NAME] ?: return emptyMap()
        return try {
                String(Base64.decode(headerCookieVal, Base64.NO_WRAP), Charsets.UTF_8).toKotlinObject<Map<String, String>>()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /** Saves headers by encoding them into the header cookie and setting it on the pseudo-domain URI */
    fun saveHeadersForUrl(uri: HttpUrl, headers: Map<String, String>?) {
        if (headers.isNullOrEmpty()) return
        val manager = CookieManager.getInstance()
        val json = mapper.writeValueAsString(headers)
        val encoded = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        manager.setCookie("$HEADER_URL_NAME.${uri.host}/", "$HEADER_COOKIE_NAME=$encoded; path=/")
        manager.flush()
    }

    /** Removes cookies and pseudo-domain header cookie for a host */
    fun clearCookiesForHost(url: HttpUrl) {
        val manager = CookieManager.getInstance()
        val scheme = url.scheme
        val host = url.host
        val rootDomain = url.topPrivateDomain() ?: host

        val urlsToCheck = listOf(
            url.toString(),
            "$scheme://$host/",
            "$scheme://$rootDomain/"
        )

        val keys = mutableSetOf<String>()
        urlsToCheck.forEach { u ->
            manager.getCookie(u)?.split(";")?.forEach { cookie ->
                val name = cookie.substringBefore("=").trim()
                if (name.isNotEmpty()) keys.add(name)
            }
        }

        val baseUrl = "$scheme://$host/"
        keys.forEach { name ->
            manager.setCookie(baseUrl, "$name=; Max-Age=0; Path=/")
            manager.setCookie(baseUrl, "$name=; Max-Age=0; Path=/; Secure; Partitioned")

            manager.setCookie(baseUrl, "$name=; Max-Age=0; Path=/; Domain=$rootDomain")
            manager.setCookie(baseUrl, "$name=; Max-Age=0; Path=/; Domain=$rootDomain; Secure; Partitioned")

            manager.setCookie(baseUrl, "$name=; Max-Age=0; Path=/; Domain=.$rootDomain")
            manager.setCookie(baseUrl, "$name=; Max-Age=0; Path=/; Domain=.$rootDomain; Secure; Partitioned")
        }
        
        manager.setCookie("$HEADER_URL_NAME.$host/", "$HEADER_COOKIE_NAME=; Max-Age=0; Path=/")
        manager.flush()
    }
}