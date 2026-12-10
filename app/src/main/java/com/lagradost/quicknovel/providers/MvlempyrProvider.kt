package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import java.math.BigInteger
import java.util.concurrent.TimeUnit

object MvlempyrProvider : MainAPI() {
    override val name = "MVLEMPYR"
    override val mainUrl = "https://www.mvlempyr.io"
    private const val CHAP_SITE = "https://chap.heliosarchive.online/"
    override val iconId = R.drawable.icon_mvlempyr
    override val lang = "en"
    override val hasMainPage = true

    override val orderBys = listOf(
        "Most Reviewed" to "reviewCount",
        "Latest Added" to "created",
        "Best Rated" to "avgReview",
        "Chapter Count" to "chapterCount",
        "Random" to "random"
    )

    data class MvlNovelDto(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("slug") val slug: String? = null,
        @JsonProperty("novel-code") val novelCode: Any? = null,
        @JsonProperty("average-review") val avgReview: Double? = null,
        @JsonProperty("total-reviews") val totalReviews: Int? = null,
        @JsonProperty("total-chapters") val totalChapters: Int? = null,
        @JsonProperty("createdOn") val createdOn: String? = null,
        @JsonProperty("genre") val genre: List<String>? = null,
        @JsonProperty("tags") val tags: List<String>? = null,
        @JsonProperty("author-name") val authorName: String? = null
    )

    data class WpPostDto(
        @JsonProperty("date") val date: String? = null,
        @JsonProperty("acf") val acf: WpAcfDto? = null
    )

    data class WpAcfDto(
        @JsonProperty("ch_name") val chName: String? = null,
        @JsonProperty("novel_code") val novelCode: Any? = null,
        @JsonProperty("chapter_number") val chapterNumber: Any? = null
    )

    private fun convertNovelId(id: BigInteger): BigInteger {
        var a = 1.toBigInteger()
        var t = 7.toBigInteger()
        val l = 1999999997.toBigInteger()
        var i = id
        while (i > 0.toBigInteger()) {
            if (i and 1.toBigInteger() == 1.toBigInteger()) {
                a = (a * t) % l
            }
            t = (t * t) % l
            i = i shr 1
        }
        return a
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val all = app.get("${CHAP_SITE}wp-json/wp/v2/mvl-novels?per_page=40&page=$page").parsed<Array<MvlNovelDto>>()
        val sorted = when (orderBy) {
            "created" -> all.sortedByDescending { it.createdOn ?: "" }
            "avgReview" -> all.sortedByDescending { it.avgReview ?: 0.0 }
            "chapterCount" -> all.sortedByDescending { it.totalChapters ?: 0 }
            "random" -> all.toList().shuffled()
            else -> all.sortedByDescending { it.totalReviews ?: 0 }
        }

        val items = sorted.mapNotNull { item ->
            val name = item.name ?: return@mapNotNull null
            val slug = item.slug ?: return@mapNotNull null
            val code = item.novelCode?.toString() ?: ""
            val cover = "https://assets.mvlempyr.app/images/600/$code.webp"
            newSearchResponse(name, "$mainUrl/novel/$slug") {
                posterUrl = fixUrlNull(cover)
            }
        }

        return HeadMainPageResponse(mainUrl, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        var page = 1
        var maxPage = 1
        val novels = mutableListOf<SearchResponse>()
        //The creator of this site saves the thousands of novels from his site in the user's cache all at once...
        while(page <= maxPage){
            try {
                val res = app.get("${CHAP_SITE}wp-json/wp/v2/mvl-novels?per_page=1000&page=$page", cacheTime = 1, cacheUnit = TimeUnit.DAYS)
                maxPage = res.headers["X-Wp-Totalpages"]?.toIntOrNull() ?: 0
                res.parsed<Array<MvlNovelDto>>().forEach { item ->
                    val name = item.name ?: return@forEach
                    val slug = item.slug ?: return@forEach
                    val code = item.novelCode?.toString() ?: ""
                    val cover = "https://assets.mvlempyr.app/images/600/$code.webp"
                    if(name.contains(query.trim(), true)) {
                        novels.add(newSearchResponse(name, "$mainUrl/novel/$slug") {
                            posterUrl = fixUrlNull(cover)
                        })
                    }
                }
                page++
            }catch (e: Exception){
                logError(e)
                break
            }
        }
        return novels
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val name = doc.selectFirst("h1.novel-title")?.text()?.trim()
            ?: throw ErrorLoadingException("Title not found")

        val novelCodeStr = doc.selectFirst("#novel-code")?.text()?.trim()
            ?: throw ErrorLoadingException("Error loading novel, code not found.")
        val novelCodeBigInt = novelCodeStr.toBigIntegerOrNull()
            ?: throw ErrorLoadingException("Error loading novel, code not found.")
        val convertedId = convertNovelId(novelCodeBigInt)

        val chapters = mutableListOf<ChapterData>()
        var page = 1
        var totalPages = 1

        //The site does the same thing, so its responses are so fast that it's worth doing it that way
        while (page <= totalPages) {
            val postsUrl = "${CHAP_SITE}wp-json/wp/v2/posts?tags=$convertedId&per_page=500&page=$page"
            val postsRes = app.get(postsUrl, cacheTime = 1, cacheUnit = TimeUnit.DAYS)
            val totalPagesHeader = postsRes.headers["X-Wp-Totalpages"]?.toIntOrNull()
            if (totalPagesHeader != null) totalPages = totalPagesHeader

            postsRes.parsed<Array<WpPostDto>>().forEach { post ->
                val acf = post.acf ?: return@forEach
                val chName = acf.chName ?: return@forEach
                val chNum = acf.chapterNumber?.toString() ?: "1"
                val nCode = acf.novelCode?.toString() ?: novelCodeStr
                val chPath = "/chapter/$nCode-$chNum"
                val ch = newChapterData(chName, fixUrl(chPath))
                ch.dateOfRelease = post.date?.split("T")?.firstOrNull()
                chapters.add(ch)
            }
            page++
        }

        chapters.reverse()

        return newStreamResponse(name, url, chapters) {
            this.posterUrl = fixUrlNull(doc.selectFirst("img.novel-image")?.attr("src"))
            this.author = doc.select("div.additionalinfo.tm10 > div.textwrapper").firstOrNull { el ->
                el.children().size >= 2 && el.child(0).text().contains("Author:", ignoreCase = true)
            }?.child(1)?.text()?.trim()
            this.synopsis = doc.selectFirst("div.synopsis.w-richtext")?.text()?.trim()
            this.tags = doc.select(".genre-tags").map { it.text().trim() }.filter { it.isNotEmpty() }
            doc.selectFirst(".novelstatustextlarge")?.text()?.trim()?.let { statusText ->
                this.status = if (statusText.contains("Ongoing", ignoreCase = true) || statusText.contains("Updating", ignoreCase = true)) {
                     ReleaseStatus.Ongoing
                } else ReleaseStatus.Completed
            }
        }
    }

    override suspend fun loadHtml(url: String): String {
        val doc = app.get(url).document
        val content = doc.selectFirst("#chapter > span")
            ?: throw ErrorLoadingException("Empty content or not found")
        return content.html().ifEmpty { "" }
    }
}
