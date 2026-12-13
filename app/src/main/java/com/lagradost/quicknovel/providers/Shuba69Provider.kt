package com.lagradost.quicknovel.providers

import com.lagradost.nicehttp.NiceResponse
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newReview
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.nio.charset.Charset

object Shuba69Provider : MainAPI() {
    override val name = "69shuba"
    override val mainUrl = "https://www.69shuba.com"
    override val iconId = R.drawable.icon_shuba
    override val lang = "zh"
    override val hasMainPage = true
    override val usesCloudFlareKiller = true

    private val gbkCharset = Charset.forName("GBK")

    private fun getMetaContent(document: Document, property: String): String? {
        val s = document.selectFirst("meta[property='$property']")?.attr("content")
        return if (!s.isNullOrBlank()) s.trim() else null
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/novels/monthvisit_0_0_$page.htm"
        val res = app.get(url, headers = cloudflareHeaders(waitSelector = "ul#article_list_content"))
        return HeadMainPageResponse(url, getBody(res).select("ul#article_list_content li").mapNotNull { li ->
            val titleEl = li.selectFirst("div.newnav h3 a") ?: return@mapNotNull null
            val title = titleEl.text().trim()
            val href = titleEl.attr("href")
            val cover = li.selectFirst("a.imgbox img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            if (title.isBlank() || href.isBlank()) return@mapNotNull null
            newSearchResponse(title, fixUrl(href)) {
                posterUrl = fixUrlNull(cover)
            }
        })
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val response = app.post(
            "$mainUrl/modules/article/search.php",
            data = mapOf("searchkey" to query.trim(), "searchtype" to "all"),
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "Referer" to "$mainUrl/"
            ),
            allowRedirects = true
        )

        return getBody(response).select("div.newbox ul li").mapNotNull { li ->
            val titleEl = li.selectFirst("h3 a:last-child") ?: return@mapNotNull null
            val title = titleEl.text().trim()
            val href = titleEl.attr("href")
            val cover = li.selectFirst("a.imgbox img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            if (title.isBlank() || href.isBlank()) return@mapNotNull null
            newSearchResponse(title, fixUrl(href)) {
                posterUrl = fixUrlNull(cover)
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val res = app.get(url, headers = cloudflareHeaders(waitSelector = "div.booknav2"))
        val document = getBody(res)

        val title = document.selectFirst("div.booknav2 h1 a")?.text()?.trim()
            ?: getMetaContent(document, "og:novel:book_name")
            ?: throw ErrorLoadingException("Title not found")

        val bookId = Regex("/(\\d+)\\.htm\$").find(url)?.groupValues?.get(1)
            ?: Regex("/book/(\\d+)").find(url)?.groupValues?.get(1)
            ?: Regex("(\\d+)").find(url.removeSuffix(".htm").substringAfterLast("/"))?.groupValues?.get(1)

        val chapters = mutableListOf<ChapterData>()
        if (bookId != null) {
            val r = app.get("$mainUrl/$bookId/")
            if (r.isSuccessful) {
                val elements = getBody(r).select("div#catalog ul li a")
                for (i in elements.size - 1 downTo 0) {
                    val a = elements[i]
                    val chUrl = fixUrl(a.attr("href"))
                    val chTitle = a.text().trim()
                    if (chUrl.isNotBlank() && chTitle.isNotBlank()) {
                        chapters.add(newChapterData(chTitle, chUrl))
                    }
                }
            }
        }

        if (chapters.isEmpty()) {
            val elements = document.select("div#catalog ul li a, .chapter-list a, .list a")
            for (i in elements.size - 1 downTo 0) {
                val a = elements[i]
                val chUrl = fixUrl(a.attr("href"))
                val chTitle = a.text().trim()
                if (chUrl.isNotBlank() && chTitle.isNotBlank()) {
                    chapters.add(newChapterData(chTitle, chUrl))
                }
            }
        }

        return newStreamResponse(title, url, chapters) {
            this.posterUrl = fixUrlNull(document.selectFirst("div.bookimg2 img")?.attr("src") ?: getMetaContent(document, "og:image"))
            this.author = getMetaContent(document, "og:novel:author") ?: document.selectFirst("div.booknav2 p:contains(作者)")?.text()?.substringAfter("作者：")?.trim()
            this.synopsis = document.selectFirst("div.navtxt")?.text()?.trim() ?: getMetaContent(document, "og:description")
            
            val status = getMetaContent(document, "og:novel:status")
            if (status != null) {
                setStatus(if (status == "連載") "Ongoing" else if (status == "完結") "Complete" else status)
            } else {
                document.selectFirst("div.booknav2")?.text()?.let { text ->
                    if (text.contains("連載")) this.status = ReleaseStatus.Ongoing
                    else if (text.contains("完結")) this.status = ReleaseStatus.Completed
                }
            }

            val scriptHtml = document.select("script").html()
            val tagMatch = Regex("""tags:\s*['"]([^'"]+)['"]""").find(scriptHtml)
            if (tagMatch != null) {
                this.tags = tagMatch.groupValues[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                getMetaContent(document, "og:novel:category")?.let { cat ->
                    this.tags = listOf(cat)
                }
            }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val res = app.get(url, headers = cloudflareHeaders(waitSelector = "div.txtnav"))
        val content = getBody(res).selectFirst("div.txtnav") ?: return null
        content.select("h1, div.txtinfo, div.bottom-ad, div.bottem2, .visible-xs, script, style, ins, iframe, [class*=ads], [id*=ads]").remove()
        return content.html()
    }

    private fun getBody(response: NiceResponse): Document{
        val bytes = response.body.bytes()
        return Jsoup.parse(String(bytes, gbkCharset))
    }
}
