package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.*
import com.lagradost.quicknovel.util.AppUtils.parseJson
import org.jsoup.Jsoup

object GenesisProvider : MainAPI() {
    override val name = "Genesis"
    override val mainUrl = "https://genesistudio.com"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_genesis
    override val iconBackgroundId = R.color.genesis_header_color
    override val rateLimitTime = 1000L

    // Supabase's resizer: ~1/3 the size of the original. Without Accept: image/webp it answers PNG,
    // larger than the original; it never sends AVIF, so this is safe on old Android
    private const val RENDER = "https://api.genesistudio.com/storage/v1/render/image/public/directus"
    private const val RESIZE = "width=400&height=600&resize=cover&quality=82"
    private val coverHeaders = mapOf("Accept" to "image/webp")
    private const val PAGE_SIZE = 30
    private const val LIST_FIELDS = "%5B%22id%22%2C%22novel_title%22%2C%22cover%22%2C%22abbreviation%22%5D"

    override val orderBys = listOf(
        "Popular" to "-total_views",
        "New" to "-date_created",
    )

    data class CoverFile(@JsonProperty("filename_disk") val filenameDisk: String?)

    data class Genre(@JsonProperty("genres_id") val genre: GenreId?)
    data class GenreId(@JsonProperty("label") val label: String?)

    data class Novel(
        @JsonProperty("id") val id: String,
        @JsonProperty("novel_title") val title: String,
        @JsonProperty("abbreviation") val abbreviation: String,
        @JsonProperty("cover") val cover: String?,
        @JsonProperty("coverFile") val coverFile: CoverFile?,
        @JsonProperty("synopsis") val synopsis: String?,
        @JsonProperty("author") val author: String?,
        @JsonProperty("serialization") val serialization: String?,
        @JsonProperty("free_week_until_chapter") val freeWeekUntil: Int?,
        @JsonProperty("genres") val genres: List<Genre>?,
    )

    data class Chapter(
        @JsonProperty("id") val id: Long,
        @JsonProperty("chapter_number") val number: Double,
        @JsonProperty("chapter_title") val title: String,
        @JsonProperty("status") val status: String?,
        @JsonProperty("tier") val tier: String?,
        @JsonProperty("date_published") val published: String?,
    )

    data class ChapterList(@JsonProperty("chapters") val chapters: List<Chapter>)
    data class ChapterListResponse(@JsonProperty("data") val data: ChapterList)

    data class Content(@JsonProperty("chapter_content") val content: String?)
    data class ContentResponse(@JsonProperty("data") val data: Content?)

    // The cover id has no extension; coverFile.filename_disk has the real one (jpg/webp/png...)
    private fun coverUrl(file: String) = "$RENDER/$file?$RESIZE"

    private fun Novel.coverUrl() =
        (coverFile?.filenameDisk ?: cover?.let { "$it.png" })?.let { coverUrl(it) }

    private fun Novel.toSearch() =
        newSearchResponse(name = title.trim(), url = "$mainUrl/novels/$abbreviation") {
            posterUrl = coverUrl()
            posterHeaders = coverHeaders
        }

    // parseJson keeps the List element type; parsed<List<..>>() would yield maps
    private suspend fun novels(query: String) = parseJson<List<Novel>>(
        app.get("$mainUrl/api/directus/novels?status=published&fields=$LIST_FIELDS&$query").text
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val sort = orderBy ?: orderBys.first().second
        val list = novels("sort=$sort&limit=$PAGE_SIZE&offset=${(page - 1) * PAGE_SIZE}")
        return HeadMainPageResponse("$mainUrl/novels", list.map { it.toSearch() })
    }

    private fun String.normalize() = lowercase().replace(Regex("[^a-z0-9]"), "")

    // The API ignores `search`, and the whole catalog is a few hundred entries
    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.normalize()
        return novels("limit=-1").filter { it.title.normalize().contains(q) }.map { it.toSearch() }
    }

    override suspend fun load(url: String): LoadResponse {
        val abbreviation = url.substringAfter("/novels/").substringBefore("/")
        val novel = app.get("$mainUrl/api/directus/novels/by-abbreviation/$abbreviation")
            .parsed<Novel>()
        // Anonymous readers get the "free" tier, plus freemium chapters up to the
        // current free-week promotion; everything else answers 401
        val freeWeek = novel.freeWeekUntil ?: 0
        val chapters = app.get("$mainUrl/api/novels-chapter/${novel.id}")
            .parsed<ChapterListResponse>().data.chapters
            .filter { it.status == "released" && (it.tier == "free" || it.number <= freeWeek) }
            .sortedBy { it.number }
            .map { c ->
                newChapterData(name = c.title, url = "$mainUrl/viewer/${c.id}") {
                    dateOfRelease = c.published?.substringBefore("T")
                }
            }
        val cover = novel.cover?.let {
            app.get("$mainUrl/api/directus-file/$it").parsedSafe<CoverFile>()?.filenameDisk
        }
        return newStreamResponse(url = url, name = novel.title.trim(), data = chapters) {
            posterUrl = cover?.let { coverUrl(it) } ?: novel.coverUrl()
            posterHeaders = coverHeaders
            author = novel.author
            synopsis = novel.synopsis?.let { Jsoup.parse(it).text() }
            tags = novel.genres?.mapNotNull { it.genre?.label }
            setStatus(novel.serialization)
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val id = url.substringAfter("/viewer/").substringBefore("/")
        val content = app.get("$mainUrl/api/chapters/$id/content")
            .parsedSafe<ContentResponse>()?.data?.content
        return content?.takeIf { it != "None" }?.replace("\n", "<br/>")
    }
}
