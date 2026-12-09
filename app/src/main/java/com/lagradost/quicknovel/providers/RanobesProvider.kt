package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.*
import com.lagradost.quicknovel.util.AppUtils.parseJson
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.util.Collections
import kotlin.coroutines.cancellation.CancellationException

/**
 * Ranobes provider.
 *
 * Chapters are NOT downloaded up front: [getChapters] returns placeholders ("Chapter N", url =
 * `<chapter list url>-------<index>-------<total>`) and [loadHtml] looks the real chapter up in
 * the site's chapter list page when it is opened. That keeps opening a novel to a single request.
 *
 * The chapter list pages (`/chapters/<id>/page/N/`) embed a JSON block (`pages_count`, `count_all`,
 * `limit` and the rows of that page, newest first). Page 1 holds the newest chapters, the last page
 * the oldest, and the pages in between hold a fixed number of rows each. WHICH page is the short
 * one differs (page 1 can hold only "what is left", and the page size is not always `limit`), so the
 * layout is measured from the pages themselves (first, second and last) instead of being assumed,
 * and a chapter is located by counting from the oldest end.
 *
 * Requests go through `app`, which uses the CloudflareKiller interceptor (usesCloudFlareKiller):
 * Cloudflare and Ranobes' own "security check" captcha are solved there, in a WebView. No custom
 * headers are sent here on purpose, so the interceptor's captured browser session stays valid.
 */
object RanobesProvider : MainAPI() {
    override val name = "Ranobes"
    override val mainUrl = "https://ranobes.net"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_ranobes
    override val iconBackgroundId = R.color.white
    override val usesCloudFlareKiller = true
    override val rateLimitTime = 2000L
    override val hasReviews = true

    override val tags = listOf(
        "Action" to "Action",
        "Adult" to "Adult",
        "Adventure" to "Adventure",
        "Comedy" to "Comedy",
        "Drama" to "Drama",
        "Ecchi" to "Ecchi",
        "Fantasy" to "Fantasy",
        "Game" to "Game",
        "Gender Bender" to "Gender%20Bender",
        "Harem" to "Harem",
        "Josei" to "Josei",
        "Historical" to "Historical",
        "Horror" to "Horror",
        "Martial Arts" to "Martial%20Arts",
        "Mature" to "Mature",
        "Mecha" to "Mecha",
        "Mystery" to "Mystery",
        "Psychological" to "Psychological",
        "Romance" to "Romance",
        "School Life" to "School%20Life",
        "Sci-fi" to "Sci-fi",
        "Seinen" to "Seinen",
        "Shoujo" to "Shoujo",
        "Shounen" to "Shounen",
        "Slice of Life" to "Slice%20of%20Life",
        "Shounen Ai" to "Shounen%20Ai",
        "Sports" to "Sports",
        "Supernatural" to "Supernatural",
        "Smut" to "Smut",
        "Tragedy" to "Tragedy",
        "Xianxia" to "Xianxia",
        "Xuanhuan" to "Xuanhuan",
        "Wuxia" to "Wuxia",
        "Yaoi" to "Yaoi",
    )

    /** Chapters per page of the site's chapter list. */
    private const val ITEMS_PER_PAGE = 25

    /** Separates `<chapter list url>`, `<index>` and `<total>` in a placeholder chapter url. */
    private const val SEPARATOR = "-------"

    /** A chapter list page is reused for this long: neighbouring chapters share the same page. */
    private const val LIST_PAGE_TTL_MS = 120_000L

    /** The site serves few novels per page, so one app page / search is built from several. */
    private const val SITE_PAGES_PER_APP_PAGE = 3
    private const val SEARCH_SITE_PAGES = 4

    private val coverUrlRegex = Regex("""url\(\s*['"]?([^'")\s]+)""")
    private val bookIdRegex = Regex("""/novels/(\d+)""")

    /**
     * One page of the chapter list: its chapter links OLDEST first, plus what the page says about
     * the whole list: number of pages, number of chapters and rows per page (null if missing).
     */
    private class ChapterListPage(
        val links: List<String>,
        val pagesCount: Int?,
        val count: Int?,
        val limit: Int?
    )

    /** page url -> (fetched at, page), most recently used pages only. */
    private val listPageCache: MutableMap<String, Pair<Long, ChapterListPage>> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Pair<Long, ChapterListPage>>(8, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, Pair<Long, ChapterListPage>>?
                ) = size > 6
            }
        )

    // ---- helpers -------------------------------------------------------------------------

    /** Ranobes' custom captcha was not solved (the dialog was cancelled or timed out). */
    private fun requireNoCaptcha(document: Document) {
        if (document.selectFirst("#vb-challenge-form, [name=vb_challenge]") != null) {
            throw ErrorLoadingException("Ranobes security check not solved, try again and solve the captcha")
        }
    }

    /** "background-image: url(...)" style of a cover element -> absolute image url. */
    private fun coverFromStyle(style: String?): String? {
        val match = coverUrlRegex.find(style ?: return null) ?: return null
        return fixUrlNull(match.groupValues[1])
    }

    /** Novel cards of /tags/genre/.. and /f/.. pages (article.shortstory, formerly div.short-cont). */
    private fun parseCards(document: Document): List<SearchResponse> {
        requireNoCaptcha(document)
        return document.select("article.shortstory").ifEmpty { document.select("div.short-cont") }
            .mapNotNull { card ->
                val link = card.selectFirst("h2.title > a") ?: return@mapNotNull null
                val url = fixUrlNull(link.attr("href")) ?: return@mapNotNull null
                newSearchResponse(name = link.text(), url = url) {
                    posterUrl = coverFromStyle(
                        (card.selectFirst("figure.cover")
                            ?: card.selectFirst("div.cont.showcont > div > a > figure"))?.attr("style")
                    )
                }
            }
    }

    // ---- browse and search ---------------------------------------------------------------

    override suspend fun loadMainPage(
        page: Int, mainCategory: String?, orderBy: String?, tag: String?
    ): HeadMainPageResponse {
        val base = if (tag.isNullOrBlank()) "$mainUrl/novels/" else "$mainUrl/tags/genre/$tag/"
        fun pageUrl(sitePage: Int) = if (sitePage <= 1) base else "${base}page/$sitePage/"

        // One app page spans several site pages, so the list always fills the screen and can scroll.
        val firstSitePage = (page.coerceAtLeast(1) - 1) * SITE_PAGES_PER_APP_PAGE + 1
        val cards = fetchCards(firstSitePage, SITE_PAGES_PER_APP_PAGE, ::pageUrl)
        return HeadMainPageResponse(pageUrl(firstSitePage), cards)
    }

    /**
     * Cards of [count] consecutive site pages starting at [first], without duplicates. Stops at the
     * first empty / repeated page (end of the list). A failure on the first page is reported, a
     * failure on a later one just ends the list there so the pages already loaded are kept.
     */
    private suspend fun fetchCards(
        first: Int,
        count: Int,
        pageUrl: (Int) -> String
    ): List<SearchResponse> {
        val found = LinkedHashMap<String, SearchResponse>()
        for (sitePage in first until first + count) {
            val cards = try {
                parseCards(app.get(pageUrl(sitePage)).document)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (sitePage == first) throw e
                break
            }
            val before = found.size
            cards.forEach { found.putIfAbsent(it.url, it) }
            if (found.size == before) break
        }
        return found.values.toList()
    }

    override suspend fun search(query: String): List<SearchResponse> {
        // The site's own search page is filled by JavaScript, so use the catalogue title filter.
        val title = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        val base = "$mainUrl/f/l.title=$title/sort=news_read/order=desc/"
        return fetchCards(1, SEARCH_SITE_PAGES) { sitePage ->
            if (sitePage <= 1) base else "${base}page/$sitePage/"
        }
    }

    // ---- novel page ----------------------------------------------------------------------

    private suspend fun getChapters(document: Document, bookUrl: String): List<ChapterData> {
        // a.read-continue exists twice: "Continue" (a chapter) and "Chapters list" (rel=index)
        val chapterListUrl = fixUrlNull(
            (document.selectFirst("a.read-continue[rel=index]")
                ?: document.selectFirst("a.read-continue[href*=/chapters/]"))?.attr("href")
        ) ?: bookIdRegex.find(bookUrl)?.groupValues?.get(1)?.let { "$mainUrl/chapters/$it/" }

        val novelPageTotal = document.selectFirst("li[title^=Glossary] span")?.text()
            ?.filter { it.isDigit() }?.toIntOrNull() ?: 0

        // The chapter list knows the real count; the novel page can be off, which hides or shifts
        // chapters. One extra request, and the page is cached for opening the first chapters.
        val listCount = if (chapterListUrl == null) null else try {
            getListPage(chapterListUrl.removeSuffix("/"), 1).count
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        val totalChapters = listCount ?: novelPageTotal

        if (chapterListUrl != null && totalChapters > ITEMS_PER_PAGE) {
            return (0..<totalChapters).map { index ->
                newChapterData(
                    "Chapter ${index + 1}",
                    "$chapterListUrl$SEPARATOR$index$SEPARATOR$totalChapters"
                )
            }
        }

        // Short novels: the newest ITEMS_PER_PAGE chapters are on the novel page itself.
        return document.select("ul.chapters-scroll-list li").reversed()
            .mapIndexedNotNull { index, li ->
                val url = fixUrlNull(li.selectFirst("a")?.attr("href")) ?: return@mapIndexedNotNull null
                newChapterData(li.selectFirst("span.title")?.text() ?: "Chapter ${index + 1}", url)
            }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        requireNoCaptcha(document)
        val name = document.selectFirst("h1.title")?.ownText()?.trim() ?: return null
        val chapters = getChapters(document, url)
        return newStreamResponse(url = url, name = name, data = chapters) {
            // h1.title > span is the original-language title, the authors are in the spec list
            author = document.select(".r-fullstory-spec li")
                .firstOrNull { it.text().trim().startsWith("Authors:") }
                ?.select("a")?.joinToString(", ") { it.text() }?.takeIf { it.isNotBlank() }
                ?: document.select("h1.title > span").last()?.text()
            tags = document.select("#mc-fs-genre a").map { it.text() }
            try {
                score = Score.from5(
                    document.selectFirst("#rate_b > div > div > div > span.bold")?.text()
                        ?.substringBefore("/")
                )

                peopleVoted = document.selectFirst("div.rate-stat-num > span.small.grey")?.text()!!
                    .filter { it.isDigit() }.toInt()
            } catch (_: Throwable) {
            }
            synopsis = document.selectFirst("div.moreless")?.text()
            views =
                document.selectFirst("#fs-info > div.r-fullstory-spec > ul:nth-child(2) > li:nth-child(1) > span")
                    ?.text()?.filter { it.isDigit() }?.toIntOrNull()
            posterUrl = fixUrlNull(document.selectFirst("div.poster > a > img")?.attr("src"))
            val statusHeader =
                document.selectFirst("li[title=Original status in: Chinese, Japanese, English, etc.] > span")
            setStatus(statusHeader?.text())
            related = getRelated(document)
            reviewData = document.selectFirst("input[name=newsid]")?.attr("value")?.takeIf { it.isNotBlank() }
                ?: bookIdRegex.find(url)?.groupValues?.get(1)
        }
    }

    private fun getRelated(dc: Document): List<SearchResponse> {
        return dc.select("div.tab-content > div.tab-pane > div.story_line").mapNotNull { element ->
            val href = element.selectFirst("a")?.attr("href") ?: return@mapNotNull null
            val title = element.selectFirst("span.title")?.text() ?: return@mapNotNull null
            newSearchResponse(
                name = title,
                url = href
            ) {
                posterUrl =
                    element.selectFirst("i.image.cover")?.attr("style")?.substringAfter(":url(")
                        ?.substringBefore(")")
            }
        }
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val id = data ?: return emptyList()
        val ajaxUrl =
            "$mainUrl/engine/ajax/controller.php?mod=comments&cstart=$page&news_id=$id&skin=Dark"

        val res = app.get(ajaxUrl).parsedSafe<RanobesCommentsResponse>()
        val htmlContent = res?.comments ?: return emptyList()
        val document = Jsoup.parse(htmlContent)

        return document.select("div.comment").mapNotNull { item ->
            val info = item.selectFirst("div.com_info")
            val body = item.selectFirst("div.com_content")

            val contentElement = body?.selectFirst("div.cont-text")

            val isSpoiler =
                contentElement?.getElementsByClass("spoiler-cont")?.isNotEmpty() == true

            val reviewTxt = contentElement?.text() ?: ""
            if (reviewTxt.isBlank()) return@mapNotNull null

            val scoreRaw = item.selectFirst("span.review-rating-num")?.text()?.toFloatOrNull()
            val overallScore = scoreRaw?.times(200)?.toInt()

            newReview(reviewTxt) {
                username = info?.selectFirst(".name")?.text()
                date = info?.selectFirst("time")?.text()
                avatarUrl = info?.selectFirst(".avatar .cover")?.attr("style")
                    ?.substringAfter("url(")
                    ?.substringBefore(")")
                    ?.replace("'", "")

                rating = overallScore
                containsSpoilers = isSpoiler
            }
        }
    }

    // ---- chapters ------------------------------------------------------------------------

    /** Parses the JSON block of a chapter list page; null if there is none or it is unreadable. */
    private fun parseListPage(document: Document): ChapterListPage? {
        // Current site: <script id="chapters-data">{json}</script>
        val json = document.selectFirst("script#chapters-data")?.data()?.trim()?.takeIf { it.isNotBlank() }
            // Old site: window.__DATA__ = {json}
            ?: document.selectFirst("script:containsData(window.__DATA__)")?.data()
                ?.substringAfter("window.__DATA__ =")?.substringBeforeLast("}")?.trim()?.plus("}")
            ?: return null
        return try {
            val root = parseJson<Root>(json)
            ChapterListPage(
                links = root.chapters.mapNotNull { it.link }.reversed(),
                pagesCount = root.pagesCount?.takeIf { it > 0 },
                count = root.countAll?.takeIf { it > 0 },
                limit = root.limit?.takeIf { it > 0 }
            )
        } catch (_: Throwable) {
            null
        }
    }

    /** List page [page] (1 = newest chapters). Neighbouring chapters share pages. */
    private suspend fun getListPage(listUrl: String, page: Int): ChapterListPage {
        val pageUrl = if (page <= 1) "$listUrl/" else "$listUrl/page/$page/"
        val now = System.currentTimeMillis()
        listPageCache[pageUrl]?.takeIf { now - it.first < LIST_PAGE_TTL_MS }?.let { return it.second }

        val document = app.get(pageUrl).document
        requireNoCaptcha(document)
        val listPage = parseListPage(document)
            ?: throw ErrorLoadingException("Ranobes chapter list not readable: $pageUrl")
        if (listPage.links.isNotEmpty()) listPageCache[pageUrl] = now to listPage
        return listPage
    }

    /**
     * Url of chapter [index] (0 = oldest), counted from the oldest end with the real layout:
     * the last page holds the oldest chapters (however many rows it has), every page in between has
     * as many rows as page 2, and page 1 holds the rest. Works whether the short page is the first
     * or the last one.
     */
    private suspend fun resolveChapterUrl(listUrl: String, index: Int, fallbackTotal: Int): String? {
        if (index < 0) return null
        val first = getListPage(listUrl, 1)
        val limit = first.limit ?: ITEMS_PER_PAGE
        val pages = (first.pagesCount
            ?: first.count?.let { (it + limit - 1) / limit }
            ?: ((fallbackTotal + limit - 1) / limit)).coerceAtLeast(1)
        if (pages == 1) return first.links.getOrNull(index)

        val oldest = getListPage(listUrl, pages).links
        if (index < oldest.size) return oldest[index]

        // Rows of a page between the first and the last one (measured on page 2).
        val perPage = (if (pages >= 3) getListPage(listUrl, 2).links.size else 0)
            .takeIf { it > 0 } ?: limit

        val fromOldest = index - oldest.size
        // block 0 = the page just before the last one; the first page ends the list
        val block = (fromOldest / perPage).coerceAtMost(pages - 2)
        val page = pages - 1 - block
        return getListPage(listUrl, page).links.getOrNull(fromOldest - block * perPage)
    }

    /** The h1 also holds a link to the novel now, so only its own text is the chapter title. */
    private fun chapterHtml(document: Document): String? {
        requireNoCaptcha(document)
        val title = (document.selectFirst("#dle-content article h1") ?: document.selectFirst("h1"))
            ?.ownText()?.trim().orEmpty()
        val content = document.selectFirst("#arrticle") ?: return null

        content.select("img").forEach { img ->
            val src = img.attr("src")
            if (src.isNotBlank()) {
                fixUrlNull(src)?.let { fixed -> img.attr("src", fixed) }
            }
        }

        return title + content.html()
    }

    override suspend fun loadHtml(url: String): String? {
        val parts = url.split(SEPARATOR)
        if (parts.size < 3) {
            return chapterHtml(app.get(url).document)
        }

        val index = parts[1].toIntOrNull() ?: return null
        val total = parts[2].toIntOrNull() ?: return null

        val chapterUrl = resolveChapterUrl(parts[0].removeSuffix("/"), index, total)
            ?: return null
        return chapterHtml(app.get(chapterUrl).document)
    }

    // ---- json ----------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Root(
        @JsonProperty("chapters")
        val chapters: List<Chapter> = emptyList(),
        @JsonProperty("pages_count")
        val pagesCount: Int? = null,
        @JsonProperty("count_all")
        val countAll: Int? = null,
        @JsonProperty("limit")
        val limit: Int? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Chapter(
        @JsonProperty("link")
        val link: String? = null,
    )

    data class RanobesCommentsResponse(
        @JsonProperty("comments") val comments: String? = null
    )
}
