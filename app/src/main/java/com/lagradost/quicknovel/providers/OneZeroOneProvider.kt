package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newReview
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import org.jsoup.nodes.Document
import java.net.URLEncoder

object OneZeroOneKksProvider : OneZeroOneProvider()

open class OneZeroOneProvider : MainAPI() {
    override val name = "101看書"
    override val mainUrl = "https://101kks.com"
    override val iconId = R.drawable.icon_onezeroone
    override val iconBackgroundId = R.color.white
    override val lang = "zh"
    override val hasMainPage = true
    override val usesCloudFlareKiller = true
    override val hasReviews = true

    private fun parseBookCards(document: Document): List<SearchResponse> {
        return document.select("#article_list_content li a.imgbox").mapNotNull { el ->
            val img = el.selectFirst("img") ?: return@mapNotNull null
            val cover = img.attr("data-src").ifBlank { img.attr("src") }
            val title = img.attr("alt")
            val href = el.attr("href")
            if (title.isBlank() || href.isBlank()) return@mapNotNull null
            newSearchResponse(title.trim(), fixUrl(href)) {
                posterUrl = fixUrlNull(cover)
            }
        }
    }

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
        val url = "$mainUrl/novels/newhot_0_0_$page.html"
        val document = app.get(url).document
        val items = parseBookCards(document)
        return HeadMainPageResponse(url, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/search/$encoded/1.html"
        val document = app.get(url).document

        // When search finds only one book, it redirects to the book page
        if (document.selectFirst("meta[property='og:book_id']") != null) {
            val title = getMetaContent(document, "og:novel:book_name") ?: return emptyList()
            val bookUrl = getMetaContent(document, "og:url") ?: return emptyList()
            val cover = getMetaContent(document, "og:image")
            return listOf(
                newSearchResponse(title, fixUrl(bookUrl)) {
                    posterUrl = fixUrlNull(cover)
                }
            )
        } else {
            return parseBookCards(document)
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val title = getMetaContent(document, "og:novel:book_name")
            ?: document.selectFirst("h1")?.text()
            ?: throw ErrorLoadingException("Title not found")

        val bookId = getMetaContent(document, "og:book_id")
            ?: document.selectFirst("meta[property='og:book_id']")?.attr("content")
            ?: Regex("/book/([^/.]+)\\.html").find(url)?.groupValues?.get(1)
            ?: Regex("/book/(\\d+)").find(url)?.groupValues?.get(1)
            ?: Regex("book_id['\"]?\\s*[:=]\\s*['\"]?(\\d+)").find(document.html())?.groupValues?.get(1)

        val chapters = mutableListOf<ChapterData>()
        if (bookId != null) {
            val ajaxUrl = "$mainUrl/ajax_novels/chapterlist/$bookId.html"
            val r = app.get(ajaxUrl)
            if (r.isSuccessful) {
                r.document.select("ul li a[href], .chapter-list a, .list a").forEach { a ->
                    val chUrl = fixUrl(a.attr("href"))
                    val chTitle = a.text().trim()
                    if (chUrl.isNotBlank() && chTitle.isNotBlank()) {
                        chapters.add(newChapterData(chTitle, chUrl))
                    }
                }
            }
        }

        if (chapters.isEmpty()) {
            document.select("ul li a[href], .chapter-list a, .list a, ul.chapter-list li a, #list a").forEach { a ->
                val chUrl = fixUrl(a.attr("href"))
                val chTitle = a.text().trim()
                if (chUrl.isNotBlank() && chTitle.isNotBlank()) {
                    chapters.add(newChapterData(chTitle, chUrl))
                }
            }
        }

        return newStreamResponse(title, url, chapters) {
            this.posterUrl = fixUrlNull(getMetaContent(document, "og:image"))
            this.author = getMetaContent(document, "og:novel:author")
            this.synopsis = getMetaContent(document, "og:description")
            
            val status = getMetaContent(document, "og:novel:status")
            if (status != null) {
                setStatus(if (status == "連載") "Ongoing" else if (status == "全本") "Complete" else status)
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
        val document = app.get(url, headers = cloudflareHeaders(waitSelector = "#txtcontent")).document

        val content = document.selectFirst("#txtcontent") ?: return null

        content.select("script, style, ins, iframe, [class*=ads], [id*=ads], div.ads").remove()
        return content.html()
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val document = app.get(url).document
        return document.select("div.review-item").mapNotNull { item ->
            val username = item.selectFirst("div.user strong")?.text() ?: return@mapNotNull null
            val avatarUrl = fixUrlNull(item.selectFirst("div.user img")?.attr("src"))
            val text = item.selectFirst("p.review-text")?.text() ?: return@mapNotNull null
            
            var dateStr: String? = null
            item.select("div.c_tag span.c_value").forEach { span ->
                val prevText = span.previousElementSibling()?.text()
                if (prevText?.contains("時間") == true) {
                    dateStr = span.text()
                }
            }

            newReview(text) {
                this.username = username
                this.avatarUrl = avatarUrl
                this.date = dateStr?.split(" ")?.firstOrNull()
            }
        }
    }
}
