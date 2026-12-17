package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.DownloadLink
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newEpubResponse
import com.lagradost.quicknovel.newSearchResponse
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.net.URLEncoder

object GutenbergProvider : MainAPI() {
    override val name = "Project Gutenberg"
    override val mainUrl = "https://www.gutenberg.org"
    override val lang = "en"
    override val iconId = R.drawable.book_2_24px
    override val hasMainPage = true
    override val mainCategories = listOf(
        "Popular" to "downloads",
        "Newest" to "release_date",
    )

    private const val PAGE_SIZE = 25
    private val bookPath = Regex("^/ebooks/\\d+\\.opds$")

    private fun searchUrl(sortOrder: String?, page: Int): String {
        val params = mutableListOf<String>()
        if (!sortOrder.isNullOrBlank()) params.add("sort_order=$sortOrder")
        if (page > 1) params.add("start_index=${(page - 1) * PAGE_SIZE + 1}")
        val query = params.joinToString("&")
        return "$mainUrl/ebooks/search.opds/" + if (query.isEmpty()) "" else "?$query"
    }

    private fun parseFeed(xml: String): Document = Jsoup.parse(xml, mainUrl, Parser.xmlParser())

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val url = searchUrl(mainCategory ?: "downloads", page)
        val document = parseFeed(app.get(url).text)
        return HeadMainPageResponse(url, parseSearch(document))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/ebooks/search.opds/?query=${URLEncoder.encode(query, "UTF-8")}"
        val document = parseFeed(app.get(url).text)
        return parseSearch(document)
    }

    private fun parseSearch(document: Document): List<SearchResponse> {
        return document.select("entry").mapNotNull { entry ->
            val href = entry.select("link")
                .firstOrNull { it.attr("rel") == "subsection" && bookPath.matches(it.attr("href")) }
                ?.attr("href") ?: return@mapNotNull null
            val title = entry.selectFirst("title")?.text()?.trim() ?: return@mapNotNull null
            val id = href.removePrefix("/ebooks/").removeSuffix(".opds")
            newSearchResponse(name = title, url = href) {
                posterUrl = "$mainUrl/cache/epub/$id/pg$id.cover.medium.jpg"
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = parseFeed(app.get(url).text)
        if (document.selectFirst("entry") == null) throw ErrorLoadingException("No book data")

        val fields = document.select("content p").mapNotNull { p ->
            val text = p.text()
            val split = text.indexOf(": ")
            if (split <= 0) null else text.take(split) to text.substring(split + 2)
        }.groupBy({ it.first }, { it.second })

        val title = fields["Title"]?.firstOrNull()
            ?: document.selectFirst("title")?.text()?.substringBefore(" by ")?.trim()
            ?: throw ErrorLoadingException("Title not found")

        val links = parseEpubLinks(document)
        if (links.isEmpty()) throw ErrorLoadingException("No EPUB download found")

        return newEpubResponse(title, url, links) {
            author = fields["Author"]?.firstOrNull()?.let(::formatAuthor)
            posterUrl = document.select("link")
                .firstOrNull { it.attr("rel") == "http://opds-spec.org/image" }
                ?.attr("href")?.let(::fixUrlNull)
            synopsis = fields["Summary"]?.firstOrNull()
            tags = fields["Subject"]?.distinct()
            views = fields["Downloads"]?.firstOrNull()?.toIntOrNull()
            status = ReleaseStatus.Completed
        }
    }

    private fun parseEpubLinks(document: Document): List<DownloadLink> {
        return document.select("link").filter { it.attr("type") == "application/epub+zip" }.mapNotNull { link ->
            val href = link.attr("href").trim().ifBlank { return@mapNotNull null }
            val quality = when {
                href.contains(".epub3.") -> 0
                href.endsWith(".images") -> 1
                else -> 2
            }
            Triple(quality, href, link.attr("title").trim())
        }.sortedBy { it.first }.distinctBy { it.second }.map { (_, href, label) ->
            DownloadLink(
                url = href,
                name = label.ifBlank { "EPUB" },
            )
        }
    }

    private fun formatAuthor(author: String): String {
        val parts = author.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return author
        val name = parts[1]
        if (name.firstOrNull()?.isDigit() == true) return parts[0]
        // Multi-part names without dates are organisations, e.g. "United States, Congress, House".
        if (parts.size > 2 && parts.none { it.firstOrNull()?.isDigit() == true }) return author
        if (name.contains(" ")) return author
        return "$name ${parts[0]}"
    }
}
