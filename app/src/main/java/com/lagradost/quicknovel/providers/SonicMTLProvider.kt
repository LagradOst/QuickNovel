package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.*
import org.jsoup.nodes.Element
import java.net.URLDecoder

object SonicMTLProvider : MainAPI() {
    override val name = "SonicMTL"
    override val mainUrl = "https://www.sonicmtl.com"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_sonicmtl
    override val iconBackgroundId = R.color.colorPrimaryWhite
    override val tags = listOf(
        "All" to "",
        "Action" to "action",
        "Adventure" to "adventure",
        "Comedy" to "comedy",
        "Drama" to "genre",
        "Ecchi" to "ecchi",
        "Fantasy" to "fantasy",
        "Harem" to "harem",
        "Josei" to "josei",
        "Martial Arts" to "martial-arts",
        "Gender Bender" to "gender-bender",
        "Historical" to "historical",
        "Horror" to "horror",
        "Mature" to "mature",
        "Mecha" to "mecha",
        "Mystery" to "mystery",
        "Psychological" to "psychological",
        "Romance" to "romance",
        "School Life" to "school-life",
        "Sci-fi" to "sci-fi",
        "Seinen" to "seinen",
        "Shoujo" to "shoujo",
        "Shounen" to "shounen",
        "Slice of Life" to "slice-of-life",
        "Sports" to "sports",
        "Supernatural" to "supernatural",
        "Tragedy" to "tragedy",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
    )

    override val orderBys = listOf(
        "New" to "new-manga",
        "Most Views" to "views",
        "Trending" to "trending",
        "Rating" to "rating",
        "A-Z" to "alphabet",
        "Latest" to "latest",
    )

    private fun Element?.getImage(): String? {
        return this?.let {
            val thumb = if (it.hasAttr("data-src")) it.attr("data-src") else it.attr("src")
            if (thumb.isBlank()) return@let null
            return thumb.replace(Regex("-\\d+x\\d+(?=\\.\\w+\$)"), "")
        }
    }

    private fun String.clean() = this.replace(Regex("\\s+"), " ").trim()

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val url = mainUrl.toUrlBuilderSafe()
            .ifCase(tag == ""){ addPath("novel") }
            .ifCase(tag != ""){ addPath("novel-genre/$tag") }
            .addPath("page").addPath("$page")
            .add("m_orderby" to orderBy!!)
            .toString()
        val document = app.get(url).document

        val returnValue = document.select("article.m-card").mapNotNull { h ->
            val a = h.selectFirst("a.m-card__cover") ?: return@mapNotNull null
            val name = h.selectFirst("h3")?.text() ?: return@mapNotNull null

            newSearchResponse(name = name, url = a.attr("href")) {
                posterUrl = a.selectFirst("img").getImage()
            }
        }

        return HeadMainPageResponse(url, returnValue)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val document = app.get("$mainUrl/?s=${URLDecoder.decode(query, "UTF-8")}&post_type=wp-manga").document
        return document.select("article.m-card").mapNotNull { h ->
            val a = h.selectFirst("a.m-card__cover") ?: return@mapNotNull null
            val name = h.selectFirst("h3")?.text() ?: return@mapNotNull null

            newSearchResponse(name = name, url = a.attr("href")) {
                posterUrl = a.selectFirst("img").getImage()
            }
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val name = document.selectFirst("h1.novel-title")?.text() ?: return null

        val chapterDoc = app.post("${url.removeSuffix("/")}/ajax/chapters/").document
        val chapters = chapterDoc.select("li.wp-manga-chapter").mapNotNull { c ->
            val a = c.selectFirst("a") ?: return@mapNotNull null
            val cName = a.text().clean()
            val added = c.selectFirst("span.chapter-release-date")?.text()
            newChapterData(name = cName, url = a.attr("href")) {
                dateOfRelease = added
            }
        }.reversed()

        return newStreamResponse(url = url, name = name, data = chapters) {
            tags = document.select("div.novel-meta > div:nth-child(6) > div > a").map { it.text() }
            author = document.selectFirst("div.novel-info > div.novel-meta > div:nth-child(5) > div > a:nth-child(1)")?.text()

            synopsis = document.select("#novel-summary-body").html()

            setStatus(document.select("div.novel-info > div.novel-meta > div:nth-child(1) > div").text())
            posterUrl = document.selectFirst("div.novel-cover > img").getImage()

            score = Score.from5(document.selectFirst("div.novel-info > div.novel-meta > div.novel-meta__row.novel-meta__row--rating > div > div > div.post-total-rating.allow_vote > span")?.text()?.toFloatOrNull())
            peopleVoted = document.selectFirst("div.novel-info > div.novel-meta > div.novel-meta__row.novel-meta__row--rating > div > span")?.text()?.substringBefore(" ")?.toIntOrNull()
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        val content = document.selectFirst("div.text-left") ?: return null

        if (content.text().isBlank()) return null

        val ads = listOf(
            "myboxnovel.com",
            "BoxNovel.Com",
            "Read latest Chapters at",
            "If you have problems with this website"
        )

        // Limpiar párrafos que contienen spam/ads
        content.select("p").forEach { p ->
            if (ads.any { ad -> p.text().contains(ad, ignoreCase = true) }) {
                p.remove()
            }
        }

        return content.html()
    }
}