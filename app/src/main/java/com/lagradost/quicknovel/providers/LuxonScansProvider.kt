package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.add
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newReview
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.toUrlBuilderSafe

object LuxonScansProvider : MainAPI() {
    override val name = "Luxon Scan"
    override val mainUrl = "https://lunoxscans.com"
    private const val API_LUXON = "https://api.lunoxscans.com"
    override val iconId = R.drawable.icon_luxoscan
    override val iconBackgroundId = R.color.black
    override val hasMainPage = true
    override val rateLimitTime = 800L
    override val hasReviews = true
    override val mainCategories = listOf(
        "All" to "All",
        "Ongoing" to "Ongoing",
        "Hiatus" to "Hiatus",
        "Dropped" to "Dropped",
        "Completed" to "Completed"
    )

    override val orderBys = listOf(
        "Default" to "latest",
        "New" to "created_at",
        "Most Views" to "total_views",
        "Most bookmarked" to "bookmarks",
        "Rating" to "rating",
    )


    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {

        val url = "$API_LUXON/query?".toUrlBuilderSafe()
            .add("page" to page)
            .add("perPage" to 20)
            .add("series_type" to "Novel")
            .add("orderBy" to (orderBy ?: ""))
            .add("adult" to "true")
            .add("status" to (mainCategory?:""))
            .toString()
        val res = app.get(url).parsed<MainPageResponse>()

        val returnValue = res.data.mapNotNull { h ->
            newSearchResponse(
                name = h.title ?: return@mapNotNull null,
                url = "$mainUrl/series/novels/${h.serieSlug}"
            ) {
                posterUrl = fixUrlNull(h.thumbnail)
            }
        }

        return HeadMainPageResponse(url, returnValue)
    }


    override suspend fun load(url: String): LoadResponse {
        val slug = url.substringAfterLast("/series/novels/").removeSuffix("/")

        val queryUrl = "$API_LUXON/query?".toUrlBuilderSafe()
            .add("page" to 1)
            .add("perPage" to 20)
            .add("series_type" to "Novel")
            .add("query_string" to slug)
            .add("adult" to "true")
            .toString()

        val res = app.get(queryUrl).parsed<MainPageResponse>()
        val novel = res.data.firstOrNull { it.serieSlug == slug }
            ?: res.data.firstOrNull()
            ?: throw ErrorLoadingException("Novel not found")

        val realSlug = novel.serieSlug ?: slug
        val realUrl = "$mainUrl/series/novels/$realSlug"

        val chapters = app.get("$API_LUXON/chapter/all/$realSlug").parsed<Array<ChapterInfo>>().map { ch ->
            newChapterData(ch.chName ?: "", "$realUrl/${ch.chSlug}") {
                this.dateOfRelease = ch.createdAt
            }
        }.reversed()

        return newStreamResponse(novel.title ?: throw ErrorLoadingException("Title not found"), realUrl, chapters) {
            posterUrl = fixUrlNull(novel.thumbnail)
            synopsis = novel.description
            setStatus(novel.status)
            score = Score.from10(novel.rating?.toDouble())
            views = novel.totalViews
            reviewData = realSlug
            related = getRelated(slug)
        }
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val comments = app.get("$API_LUXON/series/$data/comments?sort=newest&page=$page").parsed<ReviewsResponse>()
        return comments.data?.map { comment->
            newReview(comment.body ?: ""){
                username = comment.user?.name
                date = comment.createdAt
                avatarUrl = comment.user?.avatar
                containsSpoilers = comment.isSpoiler ?: false
                rating = comment.likes ?: 0
            }
        }.orEmpty()
    }

    private suspend fun getRelated(slug: String): List<SearchResponse>{
        val res = app.get("$API_LUXON/series/$slug/similar").parsed<Array<NovelInfo>>()
        return res.mapNotNull { similar->
            val similarUrl = "$mainUrl/series/novels/${similar.serieSlug}"
            newSearchResponse(similar.title ?: return@mapNotNull null, similarUrl){
                posterUrl = similar.thumbnail
            }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        val res = document.selectFirst("div[data-reader-text]")
        return res?.html()
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$API_LUXON/query?".toUrlBuilderSafe()
            .add("page" to 1)
            .add("perPage" to 20)
            .add("series_type" to "Novel")
            .add("query_string" to query.trim())
            .add("adult" to "true")
            .toString()

        val res = app.get(url).parsed<MainPageResponse>()

        return res.data.mapNotNull { h ->
            newSearchResponse(
                name = h.title ?: return@mapNotNull null,
                url = "$mainUrl/series/novels/${h.serieSlug}"
            ) {
                posterUrl = fixUrlNull(h.thumbnail)
            }
        }
    }

    data class MainPageResponse(
        val data: List<NovelInfo>
    )
    data class NovelInfo(
        @JsonProperty("alternative_names")
        val alternativaName: String? = null,
        @JsonProperty("description")
        val description: String? = null,
        @JsonProperty("free_chapters")
        val freeChapters: List<ChapterInfo>? = null,
        @JsonProperty("id")
        val id: Int? = null,
        @JsonProperty("rating")
        val rating: Int? = null,
        @JsonProperty("series_slug")
        val serieSlug: String? = null,
        @JsonProperty("status")
        val status: String? = null,
        @JsonProperty("thumbnail")
        val thumbnail: String? = null,
        @JsonProperty("title")
        val title: String? = null,
        @JsonProperty("total_views")
        val totalViews: Int? = null
    )

    data class ChapterInfo(
        @JsonProperty("chapter_name")
        val chName: String?,
        @JsonProperty("chapter_slug")
        val chSlug: String?,
        @JsonProperty("created_at")
        val createdAt: String?,
        @JsonProperty("id")
        val id: Int?,
        @JsonProperty("index")
        val index: String?,
        @JsonProperty("series_id")
        val seriesId: String?
    )
    data class ReviewsResponse(
        @JsonProperty("data")
        val data: List<Comment>?
    )
    data class Comment(
        @JsonProperty("body") val body: String?,
        @JsonProperty("created_at") val createdAt: String?,
        @JsonProperty("is_spoiler") val isSpoiler: Boolean?,
        @JsonProperty("likes_count") val likes: Int?,
        @JsonProperty("user") val user: User?,
    )
    data class User(
        @JsonProperty("avatar") val avatar: String?,
        @JsonProperty("name") val name: String?
    )
}