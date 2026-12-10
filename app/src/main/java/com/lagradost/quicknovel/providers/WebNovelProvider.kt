package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.util.AppUtils.parseJson
import org.jsoup.nodes.Document
import java.net.URLEncoder

object WebNovelProvider : MainAPI() {
    override val name = "WebNovel"
    override val mainUrl = "https://www.webnovel.com"
    override val iconId = R.drawable.icon_webnovel
    override val lang = "en"
    override val hasMainPage = true
    override val usesCloudFlareKiller = true

    override val mainCategories = listOf(
        "All" to "0",
        "Ongoing" to "1",
        "Completed" to "2"
    )

    override val orderBys = listOf(
        "Popular" to "1",
        "Recommended" to "2",
        "Most Collections" to "3",
        "Rating" to "4",
        "Time Updated" to "5"
    )

    override val tags = listOf(
        "All" to "0",
        "Action" to "41000121",
        "Adventure" to "41000120",
        "Romance" to "41000010",
        "Fantasy" to "41000884",
        "Sci-fi" to "41000861",
        "System" to "41000016",
        "Cultivation" to "41000224",
        "Isekai" to "41000057",
        "Harem" to "41000037",
        "Reincarnation" to "41000075",
        "Transmigration" to "41000132",
        "Level Up" to "41000578",
        "Magic" to "41000884",
        "Superpowers" to "41001330",
        "Urban" to "41002630",
        "Xianxia" to "41000298",
        "Xuanhuan" to "41001307",
        "Martial Arts" to "51065843"
    )

    data class CategoryResponse(
        @JsonProperty("code") val code: Int? = null,
        @JsonProperty("data") val data: CategoryDataObj? = null
    )

    data class CategoryDataObj(
        @JsonProperty("items") val items: List<BookItem>? = null,
        @JsonProperty("isLast") val isLast: Any? = null
    )

    data class BookItem(
        @JsonProperty("bookId") val bookId: Any? = null,
        @JsonProperty("bookName") val bookName: String? = null,
        @JsonProperty("totalScore") val totalScore: Any? = null,
        @JsonProperty("coverUpdateTime") val coverUpdateTime: Any? = null
    )

    private fun getMetaContent(document: Document, property: String): String? {
        val s = document.selectFirst("meta[property='$property']")?.attr("content")
            ?: document.selectFirst("meta[name='$property']")?.attr("content")
        return if (!s.isNullOrBlank()) s.trim() else null
    }

    private fun ratingFromText(t: String?): String? {
        if (t.isNullOrBlank()) return null
        return Regex("\\d+\\.\\d+|\\d+").find(t)?.value
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/go/pcm/category/categoryAjax?pageIndex=$page&categoryId=$tag&categoryType=1&bookStatus=$mainCategory&orderBy=$orderBy"
        val res = app.get(url, headers = mapOf("X-Requested-With" to "XMLHttpRequest")).parsed<CategoryResponse>()
        val items = mutableListOf<SearchResponse>()
        res.data?.items?.forEach { b ->
            val bookId = b.bookId?.toString() ?: return@forEach
            val title = b.bookName ?: return@forEach
            val cover = "https://book-pic.webnovel.com/bookcover/$bookId?imageMogr2/thumbnail/150x&imageId=${b.coverUpdateTime ?: ""}"
            val score = b.totalScore?.toString()
            items.add(
                newSearchResponse(title, "$mainUrl/book/$bookId") {
                    posterUrl = fixUrlNull(cover)
                }
            )
        }

        if (items.isEmpty()) {
            val htmlUrl = "$mainUrl/stories/novel?pageIndex=$page&bookStatus=$mainCategory&orderBy=$orderBy"
            val doc = app.get(htmlUrl, headers = cloudflareHeaders(waitSelector = ".j_category_wrapper")).document
            doc.select(".j_category_wrapper li").forEach { li ->
                val gt = li.selectFirst(".g_thumb") ?: return@forEach
                val title = gt.attr("title")
                val href = gt.attr("href")
                val cover = li.selectFirst(".g_thumb img")?.attr("data-original") ?: li.selectFirst(".g_thumb img")?.attr("src")
                if (title.isNotBlank() && href.isNotBlank()) {
                    items.add(
                        newSearchResponse(title.trim(), href) {
                            posterUrl = fixUrlNull(cover)
                        }
                    )
                }
            }
        }

        return HeadMainPageResponse(url, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = app.get("$mainUrl/search?keywords=$encoded&pageIndex=1").document

        return doc.select(".j_list_container li, .g_book_item").mapNotNull { li ->
            val a = li.selectFirst("h3 a, a.c_000") ?: return@mapNotNull null
            val title = a.attr("title").ifBlank { a.text() }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val href = a.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cover = li.selectFirst("img")?.let { it.attr("data-original").ifBlank { it.attr("data-src") }?.ifBlank { it.attr("src") } }
            newSearchResponse(title.trim(), href) {
                posterUrl = fixUrlNull(cover)
            }

        }
    }


    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val title = getMetaContent(document, "og:title")
            ?: document.selectFirst("h1")?.text()
            ?: throw ErrorLoadingException("Title not found")

        val catalogUrl = url.replace(Regex("[?#].*$"), "")
            .replace(Regex("/+$"), "")
            .replace(Regex("/catalog$"), "") + "/catalog"
        val catalogRes = app.get(catalogUrl).document
        val chapters = catalogRes.select(".content-list li").mapNotNull { li ->
            val a = li.selectFirst("a[href]") ?: return@mapNotNull null
            val href = a.attr("href")
            val chTitle = a.attr("title").ifBlank { a.text() }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val isLocked = li.selectFirst("svg") != null
            if (isLocked) return@mapNotNull null

            return@mapNotNull newChapterData(chTitle.trim(), href)
        }


        return newStreamResponse(title, url, chapters) {
            this.posterUrl = fixUrlNull(getMetaContent(document, "og:image"))
            this.author = getMetaContent(document, "og:novel:author")
            this.synopsis = getMetaContent(document, "description")?.substringAfter("synopsis is: ")

            val status = getMetaContent(document, "og:novel:status")
            if (status != null) {
                setStatus(if (status.contains("Ongoing", ignoreCase = true) || status == "連載") "Ongoing" else "Complete")
            }

            this.tags = document.select(".m-tags a, .book-info a[href*='/tags/']").map { it.text().trim() }.filter { it.isNotEmpty() }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url, headers = cloudflareHeaders(waitSelector = ".cha-words")).document
        val content = document.selectFirst(".cha-words") ?: return null
        content.select("script, style, .para-comment, nav, header, footer").remove()
        return content.html()
    }
}
