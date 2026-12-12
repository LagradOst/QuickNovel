package com.lagradost.quicknovel.providers

import android.net.Uri
import com.fasterxml.jackson.annotation.JsonProperty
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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

object AsianNovelProvider : MainAPI() {
    override val name = "Asian Novel"
    override val mainUrl = "https://www.asianovel.net"
    override val iconId = R.drawable.icon_asianovel
    override val lang = "en"
    override val hasMainPage = true
    override val hasReviews = true

    override val rateLimitTime = 3000L

    override val orderBys = listOf(
        "Recently Updated" to "updated",
        "Newest" to "newest",
        "Most Liked" to "likes",
        "Title A-Z" to "title"
    )

    override val tags = listOf(
        "All" to "",
        "Action" to "action",
        "Adult" to "adult",
        "Adventure" to "adventure",
        "BL" to "boylove",
        "Comedy" to "comedy",
        "Drama" to "drama",
        "Ecchi" to "ecchi",
        "Fantasy" to "fantasy",
        "Gender Bender" to "gender-bender",
        "GL & Lesbian" to "girllove",
        "Harem" to "harem",
        "Historical" to "historical",
        "Horror" to "horror",
        "Josei" to "josei",
        "Martial Arts" to "martial-arts",
        "Mature" to "mature",
        "Mecha" to "mecha",
        "Mystery" to "mystery",
        "Post-Editing" to "post-editing",
        "Psychological" to "psychological",
        "Romance" to "romance",
        "School Life" to "school-life",
        "Sci-fi" to "sci-fi",
        "Seinen" to "seinen",
        "Shoujo Ai" to "shoujo-ai",
        "Shounen" to "shounen",
        "Shounen Ai" to "shounen-ai",
        "Slice of Life" to "slice-of-life",
        "Smut" to "smut",
        "Sports" to "sports",
        "Supernatural" to "supernatural",
        "Tragedy" to "tragedy",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Yaoi" to "yaoi",
        "Yuri" to "yuri"
    )

    private fun String.fixApostrophes(): String = replace("#*#", "'")

    private fun Document.cards(): List<SearchResponse> {
        val newCards = select("article.fcv3-card").mapNotNull { card ->
            val href = card.selectFirst("a.fcv3-card__link")?.attr("href") ?: return@mapNotNull null
            val img = card.selectFirst("img")
            val title = img?.attr("alt")?.trim()?.ifBlank { null }
                ?: card.selectFirst(".fcv3-card__title")?.text()?.replace("#*#", "'")?.trim()
                ?: return@mapNotNull null
            val fullUrl = fixUrl(href)
            val poster = fixUrlNull(img?.attr("src")?.takeUnless { it.startsWith("data:") })
            newSearchResponse(title, fullUrl) {
                this.posterUrl = poster
            }
        }
        if (newCards.isNotEmpty()) return newCards

        return select("li.card, section > ul > li").mapNotNull { card ->
            val href = card.selectFirst("a")?.attr("href") ?: return@mapNotNull null
            val title = card.selectFirst("h3")?.text()?.trim() ?: return@mapNotNull null
            newSearchResponse(title, fixUrl(href)) {
                this.posterUrl = fixUrlNull(card.selectFirst("img")?.attr("src"))
            }
        }
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val base = if (tag.isNullOrBlank()) "$mainUrl/stories/" else "$mainUrl/genre/$tag/"
        val url = (if (page <= 1) base else "${base}page/$page/") + "?orderby=$orderBy"
        val res = app.get(url).document
        val novels = res.cards().distinctBy { it.url }
        return HeadMainPageResponse(url, novels)
    }

    private fun getRelated(document: Document): List<SearchResponse> {
        return document.select("div.yarpp-related > div > a, div.yarpp > div > a").mapNotNull { element ->
            val title = element.attr("title").ifBlank { element.text() }.fixApostrophes()
            val href = element.attr("href")
            if (title.isBlank() || href.isBlank()) return@mapNotNull null
            newSearchResponse(
                name = title,
                url = fixUrl(href)
            ) {
                posterUrl = fixUrlNull(
                    element.selectFirst("img")?.attr("src")
                )
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        document.select("script, style, svg, iframe, noscript").remove()

        val postId = document.selectFirst("link[rel=shortlink]")?.attr("href")?.substringAfter("p=")
            ?: document.selectFirst("div#fictioneer-story-data")?.attr("data-post-id")
            ?: ""

        val rawTitle = document.selectFirst("h1.story__identity-title")?.text()?.trim()
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: throw ErrorLoadingException("Title not found")
        val title = rawTitle.fixApostrophes()

        val chapters = document.select("div.chapter-group > ol > li").mapNotNull { li ->
            val a = li.selectFirst("a.chapter-group__list-item-link") ?: return@mapNotNull null
            val chapterName = a.text().trim().fixApostrophes()
            val chapterUrl = fixUrl(a.attr("href"))
            val releaseDate = li.selectFirst("time span.list-view")?.text()?.trim()
                ?: li.selectFirst("div.pseudo-separator")?.text()?.trim()
            newChapterData(chapterName, chapterUrl) {
                dateOfRelease = releaseDate
            }
        }


        return newStreamResponse(title, url, chapters) {
            this.posterUrl = fixUrlNull(
                document.selectFirst("figure.story__thumbnail img")?.attr("src")
                    ?: document.selectFirst("img.wp-post-image")?.attr("src")
            )

            val summary = document.selectFirst("section.story__summary")?.apply {
                select(".yarpp, .yarpp-related").remove()
            }
            this.synopsis = summary?.select("p")?.map { it.text().trim() }?.filter { it.isNotBlank() }
                ?.joinToString("\n\n")?.ifBlank { null }
                ?: summary?.html()
            this.author = document.selectFirst("div.story__identity-meta > a.author")?.text()
            this.tags = document.select("div#edit-genre > a").map { it.text() }

            val statusText = document.selectFirst("span.story__status")?.text()?.trim()?.lowercase().orEmpty()
            if ("oneshot" in statusText) {
                this.status = ReleaseStatus.Completed
            } else {
                this.setStatus(statusText)
            }
            this.related = getRelated(document)
            this.reviewData = postId
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        document.select("script, style, svg, iframe, noscript").remove()
        val content = document.selectFirst("section#chapter-content > div")
            ?: document.selectFirst("section#chapter-content")
            ?: return null
        return content.html()
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = Uri.encode(query.trim())
        val res1 = app.get("$mainUrl/stories/?s=$q").document
        res1.select("script, style, svg, iframe, noscript").remove()
        val results = res1.cards()
        if (results.isNotEmpty()) return results

        val url = "$mainUrl/?s=$q&post_type=fcn_story&sentence=0&orderby=modified&order=desc"
        val res2 = app.get(url).document
        res2.select("script, style, svg, iframe, noscript").remove()
        return res2.cards()
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val postId = data ?: return emptyList()
        val apiUrl =
            "$mainUrl/wp-json/fictioneer/v1/get_story_comments?nonce=50aeb0e8c2&post_id=$postId&page=$page"
        val res = app.get(apiUrl).parsed<CommentResponse>().data.html ?: return emptyList()
        val document = Jsoup.parseBodyFragment(res)
        val reviews = document.select("li.fictioneer-comment").mapNotNull { element ->
            val body = element.selectFirst(".fictioneer-comment__body")?.html() ?: return@mapNotNull null

            newReview(body) {
                username = element.selectFirst(".fictioneer-comment__author")?.text()
                date = element.selectFirst(".fictioneer-comment__date")?.text()
            }
        }
        return reviews
    }

    data class CommentResponse(
        @JsonProperty("data") val data: CommentData,
        @JsonProperty("success") val success: Boolean? = null
    )

    data class CommentData(
        @JsonProperty("html") val html: String?
    )
}