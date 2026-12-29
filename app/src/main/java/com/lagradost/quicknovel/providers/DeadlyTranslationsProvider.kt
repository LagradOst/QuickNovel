package com.lagradost.quicknovel.providers

import android.net.Uri
import com.lagradost.quicknovel.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object DeadlyTranslationsProvider : MainAPI() {
    override val name = "DeadlyTranslations"
    override val mainUrl = "https://deadlytranslations.lol"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_deadlytranslations
    override val iconBackgroundId = R.color.deadlytranslations_header_color
    // free host: bursts can get the site suspended
    override val rateLimitTime = 500L

    private var testCookie: String? = null
    private val hexRegex = Regex("""toNumbers\("([0-9a-f]+)"\)""")

    // .webp covers sit behind the same wall as the pages: it needs the cookie and a browser UA
    private val cookieHeaders
        get() = testCookie?.let { mapOf("Cookie" to "__test=$it", "User-Agent" to USER_AGENT) }

    private fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** The host serves a JS page that sets the `__test` cookie to AES-128-CBC(c, key=a, iv=b). */
    private suspend fun getDoc(url: String): Document {
        var text = app.get(url, cookies = testCookie?.let { mapOf("__test" to it) } ?: emptyMap()).text
        if (text.contains("slowAES.decrypt")) {
            val (a, b, c) = hexRegex.findAll(text).map { it.groupValues[1].hex() }.toList()
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(a, "AES"), IvParameterSpec(b))
            testCookie = cipher.doFinal(c).joinToString("") { "%02x".format(it) }
            text = app.get(url, cookies = mapOf("__test" to testCookie!!)).text
        }
        return Jsoup.parse(text, mainUrl)
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/books.php"
        if (page > 1) return HeadMainPageResponse(url, emptyList())
        val list = getDoc(url).select("article.book-card").mapNotNull { card ->
            val a = card.selectFirst("h2 > a") ?: return@mapNotNull null
            newSearchResponse(name = a.text(), url = a.absUrl("href")) {
                posterUrl = card.selectFirst("img")?.absUrl("src")
                posterHeaders = cookieHeaders
            }
        }
        return HeadMainPageResponse(url, list)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return getDoc("$mainUrl/search.php?q=${Uri.encode(query.trim())}")
            .select("li a[href^='book.php']").map { a ->
                newSearchResponse(name = a.text(), url = a.absUrl("href"))
            }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)
        val header = doc.selectFirst("header.chapter-header") ?: return null
        val name = header.selectFirst("h1")?.text() ?: return null
        val chapters = doc.select("li > a[href^='chapter.php']").map { a ->
            newChapterData(name = a.text(), url = a.absUrl("href")) {
                dateOfRelease = a.nextElementSibling()?.text()
            }
        }
        return newStreamResponse(url = url, name = name, data = chapters) {
            posterUrl = header.selectFirst("img")?.absUrl("src")
            posterHeaders = cookieHeaders
            synopsis = header.selectFirst("div.chapter-meta")?.wholeText()?.trim()
            tags = header.selectFirst("a[href*='genre=']")?.text()?.split(", ")
            setStatus(header.selectFirst("span[style*='border-radius:999px']")?.text())
            score = Score.from5(header.selectFirst("div[style*='font-size: 1.1rem'] > strong")?.text())
        }
    }

    override suspend fun loadHtml(url: String): String? {
        return getDoc(url).selectFirst("article.chapter-content")?.html()
    }
}
