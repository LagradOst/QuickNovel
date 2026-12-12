package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newReview
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


object RanobeHubProvider : MainAPI() {
    override val name = "RanobeHub"
    override val mainUrl = "https://ranobehub.org"
    override val iconId = R.drawable.icon_ranobehub
    override val hasMainPage = true
    override val lang = "ru"
    override val rateLimitTime = 1000L
    override val hasReviews = true

    override val orderBys = listOf(
        "Обновления" to "updated",
        "Популярное" to "popular",
        "Лучшее" to "rating",
        "Новинки" to "new",
        "Больше глав" to "chapters"
    )
    override val tags = listOf(
        "Любой" to "",
        "В процессе" to "1",
        "Завершено" to "2",
        "Заморожено" to "3",
        "Неизвестно" to "4"
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val statusParam = if (tag.isNullOrEmpty()) "" else "&status=$tag"
        val url = "$mainUrl/api/catalog?page=$page&sort=$orderBy$statusParam&take=40"

        val response = app.get(url).parsed<SearchApiResponse>()
        val novels = response.items.mapNotNull { item ->
            val title = item.title ?: item.originalTitle ?: return@mapNotNull null
            newSearchResponse(title, "/ranobe/${item.id}-${item.slug}") {
                posterUrl = fixUrlNull(item.posterUrl)
            }
        }
        return HeadMainPageResponse(url, novels)
    }

    override suspend fun load(url: String): LoadResponse {
        val id = url.split("-", limit = 2)[0].removeSuffix("/").substringAfterLast("/")

        val doc = app.get(url).document

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("h1.book-title")?.text()?.trim()
            ?: throw ErrorLoadingException("Title not found")

        val chapters = mutableListOf<ChapterData>()
        val limit = 250
        val firstChaptersUrl = "$mainUrl/api/books/$id/chapters?limit=$limit&offset=0"
        val firstResponse = app.get(firstChaptersUrl).parsed<ChaptersResponse>()

        val allChapterItems = mutableListOf<ChapterItem>()
        allChapterItems.addAll(firstResponse.items)

        val total = firstResponse.total ?: allChapterItems.size
        val offsets = (limit until total step limit)
        //is fast, trust
        for (offset in offsets) {
            val pageChaptersUrl = "$mainUrl/api/books/$id/chapters?limit=$limit&offset=$offset"
            val pageResponse = app.get(pageChaptersUrl).parsed<ChaptersResponse>()
            allChapterItems.addAll(pageResponse.items)
        }

        allChapterItems.forEach { item ->
            val dateStr = when (val changed = item.effectiveChangedAt) {
                is Number -> {
                    val timestamp = changed.toLong()
                    if (timestamp > 0) SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(timestamp * 1000)) else null
                }
                is String -> {
                    changed.split("T").firstOrNull()
                }
                else -> null
            }

            chapters.add(
                newChapterData(name = item.title, url = "$url/chapter/${item.id}", fix = false) {
                    this.dateOfRelease = dateStr
                }
            )
        }

        return newStreamResponse(title, url, chapters) {
            posterUrl = fixUrlNull(doc.selectFirst("img[src*=\"/_next/image\"]")?.attr("src")
                ?: doc.selectFirst("div.book-poster img, figure.book-poster img, img.poster")?.attr("src")
            )
            this.author = doc.selectFirst("div.book-author-byline strong, .author-name, span.author")?.text()?.trim()
            this.synopsis = doc.selectFirst("div#book-description")?.text()
                ?: doc.select("div.book-description").text()
            this.reviewData = id
            this.tags = doc.select("div.book-hero-taxonomy a").mapNotNull{ tg->
                tg.text().ifBlank { null }
            }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val chapterId = url.split("/chapter/").lastOrNull() ?: return null
        val apiUrl = "$mainUrl/api/chapters/$chapterId"
        val res = app.get(apiUrl).parsed<ChapterApiResponse>()
        val html = res.chapter?.html ?: return null
        return html.replace(Regex("src=\"/(api/media/[^\"]*)\""), "src=\"$mainUrl/$1\"")
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/api/search?q=${URLEncoder.encode(query, "UTF-8")}"
        val res = app.get(url).parsed<SearchApiResponse>()
        val items = res.books.ifEmpty { res.items }
        return items.mapNotNull { item ->
            val title = item.title ?: item.originalTitle ?: return@mapNotNull null
            newSearchResponse(title, "/ranobe/${item.id}-${item.slug}") {
                posterUrl = fixUrlNull(item.posterUrl)
            }
        }
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val key = data ?: return emptyList()
        val apiUrl = "$mainUrl/api/comments?targetType=ranobe&targetId=$key&page=$page"
        val response = app.get(apiUrl).parsed<CommentsResponse>()
        return response.items.mapNotNull { comment ->
            val commentText = comment.text ?: return@mapNotNull null
            newReview(commentText) {
                username = comment.userName ?: "User"
                date = comment.createdAt?.split("T")?.firstOrNull()
                avatarUrl = fixUrlNull(comment.avatarUrl)
                rating = comment.score?.let { it * 10 }
                containsSpoilers = comment.isSpoiler == true
            }
        }
    }

    data class SearchApiResponse(
        @JsonProperty("items") val items: List<SearchItem> = emptyList(),
        @JsonProperty("books") val books: List<SearchItem> = emptyList()
    )

    data class SearchItem(
        @JsonProperty("id") val id: Int,
        @JsonProperty("slug") val slug: String,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("originalTitle") val originalTitle: String? = null,
        @JsonProperty("posterUrl") val posterUrl: String? = null
    )

    data class ChaptersResponse(
        @JsonProperty("total") val total: Int? = null,
        @JsonProperty("items") val items: List<ChapterItem> = emptyList()
    )

    data class ChapterItem(
        @JsonProperty("id") val id: Int,
        @JsonProperty("num") val num: Int,
        @JsonProperty("title") val title: String,
        @JsonProperty("changed_at") val changedAt: Any? = null,
        @JsonProperty("changedAt") val changedAtAlt: Any? = null
    ) {
        val effectiveChangedAt: Any? get() = changedAt ?: changedAtAlt
    }

    data class ChapterApiResponse(
        @JsonProperty("chapter") val chapter: ChapterDetail? = null
    )

    data class ChapterDetail(
        @JsonProperty("html") val html: String? = null
    )

    data class CommentsResponse(
        @JsonProperty("items") val items: List<CommentItem> = emptyList()
    )

    data class CommentItem(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("userName") val userName: String? = null,
        @JsonProperty("text") val text: String? = null,
        @JsonProperty("createdAt") val createdAt: String? = null,
        @JsonProperty("score") val score: Int? = null,
        @JsonProperty("isSpoiler") val isSpoiler: Boolean? = null,
        @JsonProperty("avatarUrl") val avatarUrl: String? = null
    )
}
