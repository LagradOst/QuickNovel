package com.lagradost.quicknovel.network

import android.webkit.CookieManager
import com.lagradost.quicknovel.network.utils.CookiesUtils
import okhttp3.HttpUrl
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object AndroidCloudflareCookieStore : CloudflareCookieStore {
    override fun getCookies(url: HttpUrl): Map<String, String> =
        CookiesUtils.getAllCookiesForUrl(url.toString())

    override fun saveCookies(cookies: List<CloudflareCookie>) {
        val manager = CookieManager.getInstance()
        cookies.forEach { cookie ->
            val domain = cookie.domain.trim().removePrefix(".")
            if (cookie.name.isBlank() || domain.isBlank()) return@forEach
            manager.setCookie("https://$domain", buildSetCookie(cookie))
        }
        manager.flush()
    }

    override fun clearCookiesForHost(url: HttpUrl) {
        CookiesUtils.clearCookiesForHost(url)
    }

    internal fun buildSetCookie(cookie: CloudflareCookie): String {
        val parts = mutableListOf("${cookie.name}=${cookie.value}")
        if (cookie.domain.isNotBlank()) {
            parts.add("Domain=${cookie.domain}")
        }
        cookie.path?.takeIf { it.isNotBlank() }?.let { parts.add("Path=$it") }
        val expires = cookie.expires
        if (expires != null && expires > 0) {
            val formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
            parts.add("Expires=${formatter.format(Date((expires * 1000).toLong()))}")
        }
        if (cookie.secure == true) parts.add("Secure")
        if (cookie.httpOnly == true) parts.add("HttpOnly")
        return parts.joinToString("; ")
    }
}
