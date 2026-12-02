package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.util.AppUtils.parseJson
import org.jsoup.nodes.Document

object LightNovelToProvider : MainAPI() {
    override val name = "LightNovel.to"
    override val mainUrl = "https://lightnovel.to"
    override val lang = "en"
    override val iconId = R.drawable.icon_lightnovelto
    override val hasMainPage = true

    private val baseHeaders = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "$mainUrl/"
    )

    override val tags = listOf(
        "All" to "",
        "Action" to "action",
        "Adult" to "adult",
        "Adventure" to "adventure",
        "Apocalypse" to "apocalypse",
        "Comedy" to "comedy",
        "Cultivation" to "cultivation",
        "Drama" to "drama",
        "Eastern" to "eastern",
        "Ecchi" to "ecchi",
        "Fantasy" to "fantasy",
        "Female Protagonist" to "female-protagonist",
        "Game Elements" to "game-elements",
        "Gender Bender" to "gender-bender",
        "Harem" to "harem",
        "Historical" to "historical",
        "Horror" to "horror",
        "Isekai" to "isekai",
        "Josei" to "josei",
        "Kingdom Building" to "kingdom-building",
        "Magic" to "magic",
        "Male Protagonist" to "male-protagonist",
        "Martial Arts" to "martial-arts",
        "Mature" to "mature",
        "Mecha" to "mecha",
        "Modern Day" to "modern-day",
        "Mystery" to "mystery",
        "Overpowered Protagonist" to "overpowered-protagonist",
        "Psychological" to "psychological",
        "Reincarnation" to "reincarnation",
        "Revenge" to "revenge",
        "Romance" to "romance",
        "School Life" to "school-life",
        "Sci-Fi" to "sci-fi",
        "Seinen" to "seinen",
        "Shoujo" to "shoujo",
        "Shounen" to "shounen",
        "Slice of Life" to "slice-of-life",
        "Sports" to "sports",
        "Supernatural" to "supernatural",
        "Survival" to "survival",
        "System" to "system",
        "Tragedy" to "tragedy",
        "Transmigration" to "transmigration",
        "Urban" to "urban",
        "Weak to Strong" to "weak-to-strong",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
        "Yaoi" to "yaoi",
        "Yuri" to "yuri"
    )

    override val orderBys = listOf(
        "Popular" to "popular",
        "Latest Update" to "latest",
        "Newest" to "newest",
        "Top Rated" to "rating",
        "Most Chapters" to "chapters",
        "A-Z" to "title"
    )

    private fun parseNovels(document: Document): List<SearchResponse> =
        document.select("a.ln-ncard").mapNotNull { a ->
            val href = a.attr("href")
            val img = a.selectFirst("img")
            val title = a.selectFirst("h3")?.text()
                ?: img?.attr("alt")
                ?: return@mapNotNull null

            newSearchResponse(
                name = title,
                url = href
            ) {
                posterUrl = fixUrlNull((img?.attr("src")?.replace("_thumb.", ".")))
            }
        }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = if (!tag.isNullOrBlank()) {
            "$mainUrl/genre/$tag?page=$page"
        } else {
            "$mainUrl/novels?sort=$orderBy&page=$page"
        }
        val document = app.get(url, headers = baseHeaders).document
        return HeadMainPageResponse(url = url, list = parseNovels(document))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val document = app.get("$mainUrl/novels?search=$q&page=1", headers = baseHeaders).document
        return parseNovels(document)
    }

    private fun findLdBook(document: Document): LdBook? {
        for (script in document.select("script[type=application/ld+json]")) {
            val text = script.data()
            val root = runCatching { parseJson<LdRoot>(text) }.getOrNull()
            root?.graph?.find { it.type == "Book" }?.let { return it }

            val book = runCatching { parseJson<LdBook>(text) }.getOrNull()
            if (book?.type == "Book") return book
        }
        return null
    }

    override suspend fun load(url: String): LoadResponse {
        val novelUrl = url.substringBefore("?").trimEnd('/')
        val slug = novelUrl.substringAfter("/novel/").substringBefore("/")
        val document = app.get(novelUrl, headers = baseHeaders).document
        val book = findLdBook(document)

        val title = book?.name?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")
            ?: throw ErrorLoadingException("No title found")

        val chapters = loadChapters(slug)

        return newStreamResponse(title, novelUrl, chapters) {
            this.posterUrl = document.selectFirst("meta[property='og:image']")?.attr("content")
            this.author = book?.author?.mapNotNull { it.name?.trim()?.takeIf { n -> n.isNotEmpty() } }
                ?.joinToString(", ")?.takeIf { it.isNotBlank() }
            this.synopsis = document.selectFirst("meta[name='description']")?.attr("content")
            this.tags = book?.genre?.mapNotNull { it.trim().takeIf { g -> g.isNotEmpty() } }
            setStatus(book?.creativeWorkStatus)
        }
    }

    private suspend fun loadChapters(slug: String): List<ChapterData> {
        val url = "$mainUrl/api/novel-chapters?slug=${java.net.URLEncoder.encode(slug, "UTF-8")}"
        val response = app.get(url, headers = baseHeaders + ("Accept" to "application/json"))
            .parsedSafe<ChaptersResponse>()
        val chapters = response?.chapters ?: return emptyList()

        return chapters.mapIndexedNotNull { i, ch ->
            val chSlug = ch.slug?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            val number = ch.number ?: (i + 1)
            newChapterData(
                name = ch.title?.takeIf { it.isNotBlank() }
                    ?: "Chapter $number",
                url = "$mainUrl/novel/$slug/$chSlug"
            ) {
                dateOfRelease = ch.createdAt?.substringBefore("T")?.takeIf { it.isNotBlank() }
            }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url, headers = baseHeaders).document
        val content = document.selectFirst("div.ln-prose") ?: return null
        content.select("script, style, noscript, iframe, form, ins").remove()
        return content.html().takeIf { it.isNotBlank() }
    }

    data class ChaptersResponse(
        @JsonProperty("chapters") val chapters: List<ChapterDto>?
    )

    data class ChapterDto(
        @JsonProperty("slug") val slug: String?,
        @JsonProperty("number") val number: Double?,
        @JsonProperty("title") val title: String?,
        @JsonProperty("createdAt") val createdAt: String?
    )

    data class LdRoot(
        @JsonProperty("@graph") val graph: List<LdBook>?
    )

    data class LdBook(
        @JsonProperty("@type") val type: String?,
        @JsonProperty("name") val name: String?,
        @JsonProperty("creativeWorkStatus") val creativeWorkStatus: String?,
        @JsonProperty("genre") val genre: List<String>?,
        @JsonProperty("author") val author: List<LdAuthor>?
    )

    data class LdAuthor(
        @JsonProperty("name") val name: String?
    )
}
