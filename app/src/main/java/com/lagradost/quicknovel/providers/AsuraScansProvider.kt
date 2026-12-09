package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.util.CommonHeaders
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

object AsuraScansProvider : MainAPI() {
    override val name = "Asura Scans"
    override val mainUrl = "https://asurascans.com"
    private const val API_URL = "https://api.asurascans.com/api"
    override val iconId = R.drawable.icon_asurascan
    override val hasMainPage = true
    override val usesCloudFlareKiller = true
    override val hasReviews = true

    override val orderBys = listOf(
        "Popular" to "popular",
        "Latest Update" to "update",
        "Rating" to "rating",
        "Newest" to "newest",
        "Name" to "name"
    )

    override val mainCategories = listOf(
        "All" to "",
        "Ongoing" to "ongoing",
        "Completed" to "complete",
        "Hiatus" to "hiatus"
    )

    override val tags = listOf(
        "Action" to "action",
        "Adventure" to "adventure",
        "Comedy" to "comedy",
        "Dark Fantasy" to "dark-fantasy",
        "Demon" to "demon",
        "Drama" to "drama",
        "Dungeons" to "dungeons",
        "Fantasy" to "fantasy",
        "Game" to "game",
        "Genius MC" to "genius-mc",
        "Isekai" to "isekai",
        "Magic" to "magic",
        "Martial Arts" to "martial-arts",
        "Murim" to "murim",
        "Mystery" to "mystery",
        "Overpowered" to "overpowered",
        "Psychological" to "psychological",
        "Regression" to "regression",
        "Reincarnation" to "reincarnation",
        "Revenge" to "revenge",
        "Romance" to "romance",
        "School Life" to "school-life",
        "Sci-fi" to "scifi",
        "Shounen" to "shounen",
        "Supernatural" to "supernatural",
        "System" to "system",
        "Tragedy" to "tragedy",
        "Transmigration" to "transmigration",
        "Villain" to "villain"
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val limit = 20
        val offset = (page - 1) * limit

        val queryParams = mutableListOf("limit=$limit", "offset=$offset", "sort=$orderBy")
        if (mainCategory!!.isNotBlank()) queryParams.add("status=$mainCategory")
        queryParams.add("genres=$tag")

        val url = "$API_URL/novel-series?${queryParams.joinToString("&")}"
        val response = app.get(url).parsed<ApiResponse>()

        val items = response.data?.mapNotNull { item ->
            val title = item.title ?: return@mapNotNull null
            val slug = item.slug ?: return@mapNotNull null
            newSearchResponse(title, "$mainUrl/novels/$slug") {
                posterUrl = item.coverUrl
            }
        }.orEmpty()

        return HeadMainPageResponse(url, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "$API_URL/novel-series?search=$encoded"
        val response = app.get(url).parsed<ApiResponse>()

        return response.data?.mapNotNull { item ->
            val title = item.title ?: return@mapNotNull null
            val slug = item.slug ?: return@mapNotNull null
            newSearchResponse(title, "$mainUrl/novels/$slug") {
                posterUrl = item.coverUrl
            }
        }.orEmpty()
    }

    override suspend fun load(url: String): LoadResponse {
        val slug = url.removeSuffix("/").substringAfterLast("/")
        val res = app.get("$API_URL/novel-series/$slug").parsed<ApiDetailResponse>()
        val document = app.get(url).document
        val series = res.series ?: throw ErrorLoadingException("Series not found")
        val chaptersList = res.chapters.orEmpty()

        val title = series.title ?: throw ErrorLoadingException("Title not found")
        val chapters = chaptersList.mapNotNull { ch ->
            val chNum = ch.number ?: 0.0
            val chTitle = ch.title?.trim().let { if (it.isNullOrEmpty()) "" else ": $it" }
            val name = "Chapter $chNum$chTitle"
            if (ch.isLocked == true) return@mapNotNull null
            newChapterData(name, "$mainUrl/novels/$slug/chapter/$chNum") {
                dateOfRelease = ch.publishedAt?.split("T")?.getOrNull(0)
            }
        }

        return newStreamResponse(title, url, chapters) {
            posterUrl = series.coverUrl
            author = series.author
            tags = series.genres
            setStatus(series.status)
            synopsis = series.description
            related = getRelated(document)
            reviewData = series.id?.toString()
        }
    }

    private fun getRelated(document: Document): List<SearchResponse> {
        return document.select("h2:contains(Recommended Novels)").first()
            ?.parent()
            ?.select("a.block.group")
            ?.mapNotNull { element ->
                val href = element.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = element.selectFirst("img")?.attr("alt")
                    ?: element.select("span.font-bold").last()?.text()
                    ?: return@mapNotNull null
                val poster = element.selectFirst("img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                newSearchResponse(title, href.substringBeforeLast("-")) {
                    posterUrl = fixUrlNull(poster)
                }
            } ?: emptyList()
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val seriesId = data ?: return emptyList()
        val limit = 20
        val offset = (page - 1) * limit

        return try {
            val res = app.get("$API_URL/novel-series/$seriesId/comments?sort=top&limit=$limit&offset=$offset&fresh=1").parsed<ApiCommentRoot>()
            res.data?.map { comment ->
                UserReview(
                    review = comment.content ?: "",
                    username = comment.user?.username ?: "Anonymous",
                    date = comment.createdAt,
                    avatarUrl = comment.user?.profilePictureUrl.takeIf { !it.isNullOrEmpty() } ?: "https://asurascans.com/images/default-pp.webp",
                    avatarHeaders = mapOf(CommonHeaders.useCloudflareKillerHeader to "true")
                )
            }.orEmpty()
        } catch (e: Exception) {
            logError(e)
            emptyList()
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val parts = url.removeSuffix("/").split("/")
        val number = parts.last()
        val slug = parts[parts.size - 3]

        val chapterRes = app.get("$API_URL/novel-series/$slug/chapter/$number").parsed<ApiChapterResponse>()
        val htmlContent = chapterRes.contentHtml
        val doc = Jsoup.parse(htmlContent ?: throw ErrorLoadingException("No content, empty response"))
        val lastP = doc.select("p").last()
        if (lastP != null && lastP.text().contains("Back to homepage") && lastP.text().contains("Reporting chapter:")) {
            lastP.remove()
        }
        doc.select("script, style, iframe").remove()
        return doc.select("body").html()
    }

    data class ApiResponse(
        @JsonProperty("data") val data: List<ApiNovel>?
    )

    data class ApiNovel(
        @JsonProperty("title") val title: String?,
        @JsonProperty("slug") val slug: String?,
        @JsonProperty("cover_url") val coverUrl: String?
    )

    data class ApiDetailResponse(
        @JsonProperty("series") val series: ApiSeries?,
        @JsonProperty("chapters") val chapters: List<ApiChapter>?
    )

    data class ApiSeries(
        @JsonProperty("id") val id: Int?,
        @JsonProperty("title") val title: String?,
        @JsonProperty("cover_url") val coverUrl: String?,
        @JsonProperty("author") val author: String?,
        @JsonProperty("genres") val genres: List<String>?,
        @JsonProperty("status") val status: String?,
        @JsonProperty("description") val description: String?
    )

    data class ApiChapter(
        @JsonProperty("title") val title: String?,
        @JsonProperty("number") val number: Double?,
        @JsonProperty("is_locked") val isLocked: Boolean?,
        @JsonProperty("published_at") val publishedAt: String?
    )

    data class ApiChapterResponse(
        @JsonProperty("content_html") val contentHtml: String?,
        @JsonProperty("is_locked") val isLocked: Boolean?
    )

    data class ApiCommentRoot(
        @JsonProperty("data") val data: List<ApiComment>?
    )

    data class ApiComment(
        @JsonProperty("content") val content: String?,
        @JsonProperty("created_at") val createdAt: String?,
        @JsonProperty("user") val user: ApiUser?
    )

    data class ApiUser(
        @JsonProperty("username") val username: String?,
        @JsonProperty("profile_picture_url") val profilePictureUrl: String?
    )
}
