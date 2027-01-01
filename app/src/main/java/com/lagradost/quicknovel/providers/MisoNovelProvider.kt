package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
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
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

object MisoNovelProvider : MainAPI() {
    override val name = "MisoNovel"
    override val mainUrl = "https://misonovel.com"
    override val lang = "en"
    override val iconId = R.drawable.icon_misonovel
    override val hasMainPage = true
    override val usesCloudFlareKiller = true
    override val rateLimitTime = 500L

    override val mainCategories = listOf(
        "All" to "",
        "Ongoing" to "ongoing",
        "Completed" to "completed",
        "Hiatus" to "hiatus",
    )

    override val orderBys = listOf(
        "Popular" to "popular",
        "Recently Updated" to "updated",
        "Newest" to "new",
        "Top Rated" to "rating",
        "Most Chapters" to "chapters",
    )

    override val tags = listOf(
        "All" to "",
        "Action" to "action",
        "Adventure" to "adventure",
        "Comedy" to "comedy",
        "Drama" to "drama",
        "Fantasy" to "fantasy",
        "Gender-Bender" to "gender-bender",
        "Harem" to "harem",
        "Horror" to "horror",
        "Martial Arts" to "martial-arts",
        "Mystery" to "mystery",
        "Psychological" to "psychological",
        "Romance" to "romance",
        "Sci-Fi" to "sci-fi",
        "Slice of Life" to "slice-of-life",
        "Supernatural" to "supernatural",
        "Tragedy" to "tragedy",
        "Yuri" to "yuri",
    )

    private val CHAPTER_NUM_REGEX = Regex("""/chapter/(\d+)$""")
    private val CHAPTER_COUNT_REGEX = Regex("""^\d[\d,]*\s+Chapters?$""", RegexOption.IGNORE_CASE)
    private val CHAPTER_PREFIX_REGEX = Regex("""^chapter\s+\d+""", RegexOption.IGNORE_CASE)

    private fun resolveCoverUrl(raw: String?): String? {
        val absolute = fixUrlNull(raw?.trim()) ?: return null
        val uri = runCatching { URI(absolute) }.getOrNull() ?: return absolute
        if (uri.path != "/_next/image") return absolute
        val inner = uri.rawQuery
            ?.split("&")
            ?.firstOrNull { it.startsWith("url=") }
            ?.substringAfter("url=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        return if (!inner.isNullOrBlank()) fixUrl(inner) else absolute
    }

    private fun parseBrowseList(document: Document): List<SearchResponse> =
        document.select("ul[aria-label=\"Results\"] > li").mapNotNull { row ->
            val link = row.selectFirst("h3 a[href^=\"/book/\"]") ?: return@mapNotNull null
            val href = link.attr("href").trim().substringBefore("?").substringBefore("#")
            if (href.isEmpty()) return@mapNotNull null

            val titleClone = link.clone()
            titleClone.select("span").remove()
            val title = titleClone.text().trim().ifEmpty { link.text().trim() }
            if (title.isEmpty()) return@mapNotNull null

            val cover = resolveCoverUrl(row.selectFirst("img")?.attr("src"))
            val chapterCount = row.select("p span").firstOrNull { span ->
                CHAPTER_COUNT_REGEX.matches(span.text().trim())
            }?.text()?.trim()

            newSearchResponse(name = title, url = href) {
                posterUrl = cover
                latestChapter = chapterCount
            }
        }

    private fun findLdBook(document: Document): LdNode? {
        for (script in document.select("script[type=\"application/ld+json\"]")) {
            val rawJson = script.data().trim()
            if (rawJson.isEmpty()) continue
            val graph = runCatching { parseJson<LdGraph>(rawJson) }.getOrNull()?.graph ?: continue
            graph.firstOrNull { it.type == "Book" && !it.url.isNullOrBlank() }?.let { return it }
        }
        return null
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val params = mutableListOf<String>()
        val sort = orderBy?.takeIf { it.isNotBlank() } ?: "popular"
        params.add("sort=${URLEncoder.encode(sort, "UTF-8")}")
        if (!mainCategory.isNullOrBlank()) {
            params.add("status=${URLEncoder.encode(mainCategory, "UTF-8")}")
        }
        if (!tag.isNullOrBlank()) {
            params.add("genre=${URLEncoder.encode(tag, "UTF-8")}")
        }
        if (page > 1) {
            params.add("page=$page")
        }

        val url = "$mainUrl/browse?${params.joinToString("&")}"
        val document = app.get(url).document

        if (page > 1) {
            val currentPage = document
                .selectFirst("nav[aria-label=\"Results pages\"] [aria-current=\"page\"]")
                ?.text()
                ?.trim()
                ?.toIntOrNull()
            if (currentPage == null || page > currentPage) {
                return HeadMainPageResponse(url, emptyList())
            }
        }

        return HeadMainPageResponse(url, parseBrowseList(document))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val url = "$mainUrl/browse?q=${URLEncoder.encode(trimmed, "UTF-8")}&page=1"
        val document = app.get(url).document
        return parseBrowseList(document)
    }

    override suspend fun load(url: String): LoadResponse {
        val cleanUrl = fixUrl(url).substringBefore("?").substringBefore("#").trimEnd('/')
        val document = app.get(cleanUrl).document

        val titleElement = document.selectFirst("h1")?.clone()?.apply { select("span").remove() }
        val title = titleElement?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: document.selectFirst("meta[property=\"og:title\"]")?.attr("content")?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: throw ErrorLoadingException("Title not found")

        val ldBook = findLdBook(document)

        val domAuthor = document.select("aside details dl > div").firstNotNullOfOrNull { row ->
            val dt = row.selectFirst("dt")?.text()?.trim()?.lowercase() ?: return@firstNotNullOfOrNull null
            if (!dt.contains("author")) return@firstNotNullOfOrNull null
            row.selectFirst("dd")?.text()?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("not listed", ignoreCase = true) }
        }
        val bookAuthor = domAuthor ?: ldBook?.author?.name?.trim()?.takeIf { it.isNotEmpty() }

        val coverSrc = document.selectFirst("aside img")?.attr("src")?.takeIf { it.isNotBlank() }
            ?: ldBook?.image?.trim()?.takeIf { it.isNotEmpty() }
            ?: document.selectFirst("meta[property=\"og:image\"]")?.attr("content")

        val synopsisParts = document.select("section[aria-labelledby=\"book-description-title\"] p")
            .mapNotNull { it.text().trim().takeIf { t -> t.isNotEmpty() } }
            .ifEmpty {
                document.select("section[aria-labelledby=\"reader-guide-title\"] p")
                    .mapNotNull { it.text().trim().takeIf { t -> t.isNotEmpty() } }
            }
        val bookSynopsis = synopsisParts.joinToString("\n\n").ifEmpty {
            document.selectFirst("meta[name=\"description\"]")?.attr("content")?.trim() ?: ""
        }

        val bookGenres = document.select("ul[aria-label=\"Genres\"] a")
            .mapNotNull { it.text().trim().takeIf { t -> t.isNotEmpty() } }
            .distinct()
        val genreSet = bookGenres.toSet()
        val bookTags = document.select("ul[aria-label=\"Tags\"] a, ul[aria-label=\"Fandoms\"] a")
            .mapNotNull { it.text().trim().takeIf { t -> t.isNotEmpty() && t !in genreSet } }
            .distinct()

        val bookPath = runCatching { URI(cleanUrl).path?.trimEnd('/') }.getOrNull().orEmpty()
        val chapterPrefix = if (bookPath.isNotEmpty()) "$bookPath/chapter/" else "/chapter/"
        val chapters = document.select("section#chapters a[href^=\"$chapterPrefix\"]")
            .mapNotNull { link ->
                val href = link.attr("href").trim().substringBefore("?").substringBefore("#")
                if (href.isEmpty()) return@mapNotNull null

                val chapterNumber = CHAPTER_NUM_REGEX.find(href)?.groupValues?.get(1)?.toIntOrNull()
                val releaseDate = link.selectFirst("time")?.attr("datetime")?.trim()
                    ?.substringBefore("T")
                    ?.takeIf { it.isNotEmpty() }

                val rawTitle = link.selectFirst("span[class*=\"chapterTitleWrap\"] > span")
                    ?.text()
                    ?.trim()
                    .orEmpty()

                val chapterName = when {
                    chapterNumber == null -> rawTitle.ifEmpty { "Chapter" }
                    rawTitle.isEmpty() || rawTitle == chapterNumber.toString() ->
                        "Chapter $chapterNumber"
                    CHAPTER_PREFIX_REGEX.containsMatchIn(rawTitle) -> rawTitle
                    else -> "Chapter $chapterNumber: $rawTitle"
                }

                (chapterNumber ?: Int.MAX_VALUE) to newChapterData(
                    name = chapterName,
                    url = href
                ) {
                    dateOfRelease = releaseDate
                }
            }
            .sortedBy { it.first }
            .map { it.second }

        val relatedBooks = document.select("section[aria-labelledby=\"related-title\"] ul > li")
            .mapNotNull { item ->
                val link = item.selectFirst("a[href^=\"/book/\"]") ?: return@mapNotNull null
                val href = link.attr("href").trim().substringBefore("?").substringBefore("#")
                val relTitle = link.selectFirst("strong")?.text()?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                newSearchResponse(name = relTitle, url = href) {
                    posterUrl = resolveCoverUrl(link.selectFirst("img")?.attr("src"))
                }
            }

        val rawStatus = document.selectFirst("dd[data-status]")?.attr("data-status")
        val ratingValue = ldBook?.aggregateRating?.ratingValue?.takeIf { it > 0.0 }
        val ratingCount = ldBook?.aggregateRating?.ratingCount?.takeIf { it > 0 }

        return newStreamResponse(name = title, url = cleanUrl, data = chapters) {
            posterUrl = resolveCoverUrl(coverSrc)
            author = bookAuthor
            synopsis = bookSynopsis
            genre = bookGenres.ifEmpty { null }
            tags = bookTags.ifEmpty { null }
            score = Score.from5(ratingValue)
            peopleVoted = ratingCount
            related = relatedBooks.ifEmpty { null }
            setStatus(
                if (rawStatus.equals("cancelled", ignoreCase = true)) "dropped" else rawStatus
            )
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        val body = document.selectFirst("article div[translate=\"yes\"]") ?: return null
        body.select("script, style, iframe, form, button, svg").remove()
        return body.html().trim().ifEmpty { null }
    }

    data class LdGraph(
        @JsonProperty("@graph") val graph: List<LdNode>? = null,
    )

    data class LdNode(
        @JsonProperty("@type") val type: String? = null,
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("author") val author: LdAuthor? = null,
        @JsonProperty("image") val image: String? = null,
        @JsonProperty("aggregateRating") val aggregateRating: LdAggregateRating? = null,
    )

    data class LdAuthor(
        @JsonProperty("name") val name: String? = null,
    )

    data class LdAggregateRating(
        @JsonProperty("ratingValue") val ratingValue: Double? = null,
        @JsonProperty("ratingCount") val ratingCount: Int? = null,
    )
}
