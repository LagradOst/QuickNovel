package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.add
import com.lagradost.quicknovel.addPath
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.ifCase
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.toUrlBuilderSafe
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

object RanovelProvider: MainAPI() {
    override val name = "Ranovel"
    override val mainUrl = "https://ranovel.com"
    override val lang = "en"
    override val iconId = R.drawable.icon_ranovel
    override val iconBackgroundId = R.color.black
    override val hasMainPage = true
    override val usesCloudFlareKiller = true
    override val orderBys = listOf(
        "Relevance" to "",
        "Latest" to "latest",
        "A-Z" to "alphabet",
        "Rating" to "rating",
        "Trending" to "trending",
        "Most Views" to "views",
        "New" to "new-manga",
    )

    private fun Element.toSearchResponse(): SearchResponse? {
        val titleA = selectFirst("div.post-title h3 a") ?: selectFirst("div.post-title a") ?: selectFirst("a[title]") ?: return null
        val name = titleA.text().takeIf { it.isNotBlank() } ?: titleA.attr("title").takeIf { it.isNotBlank() } ?: return null
        val url = titleA.attr("href").takeIf { it.isNotBlank() } ?: return null
        val img = selectFirst("div.tab-thumb img, div.item-thumb img, img")
        return newSearchResponse(name = name, url = url) {
            posterUrl = fixUrlNull(img?.let { if (it.hasAttr("data-src")) it.attr("data-src") else it.attr("src") })
        }
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = mainUrl.toUrlBuilderSafe()
            .ifCase(page > 1){ addPath("page").addPath("$page") }
            .add("s" to "").add("post_type" to "wp-manga")
            .ifCase(!orderBy.isNullOrBlank()){ add("m_orderby" to orderBy!!) }
            .toString()
        val doc = app.get(url).document
        val items = doc.select("div.c-tabs-item__content, div.page-item-detail").mapNotNull { it.toSearchResponse() }
        return HeadMainPageResponse(url, items)
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val name = document.selectFirst("div.post-title > h1")?.text() ?: throw ErrorLoadingException("title don't found")

        val chapterDoc = app.post("${url.removeSuffix("/")}/ajax/chapters/").document
        val chapters = chapterDoc.select("li.wp-manga-chapter").mapNotNull { c ->
            val a = c.selectFirst("a") ?: return@mapNotNull null
            newChapterData(a.text(), a.attr("href")) {
                dateOfRelease = c.selectFirst("span.chapter-release-date")?.text()
            }
        }.reversed()

        return newStreamResponse(url = url, name = name, data = chapters) {
            tags = document.select("div.genres-content > a").map { it.text() }
            author = document.selectFirst("div.author-content > a")?.text()

            val synopsisParts = document.select(".summary__content p, #editdescription p, .j_synopsis p, .description-summary .summary__content p")
            synopsis = if (synopsisParts.isNotEmpty()) {
                synopsisParts.map { it.text().trim() }.filter { it.isNotEmpty() && !it.contains(mainUrl, ignoreCase = true) }.joinToString("\n\n")
            } else {
                document.selectFirst("div.summary__content")?.text()
            }

            setStatus(document.select("div.post-status .summary-content").lastOrNull()?.text())
            posterUrl = fixUrlNull(document.selectFirst("div.summary_image img")?.let {
                if (it.hasAttr("data-src")) it.attr("data-src") else it.attr("src")
            } ?: document.selectFirst("meta[property=og:image]")?.attr("content"))

            score = Score.from5(document.selectFirst("#averagerate")?.text())

            document.selectFirst("#countrate")?.text()?.let { votes ->
                peopleVoted = votes.uppercase()
                    .replace(".", "")
                    .replace("K", if (votes.contains(".")) "00" else "000")
                    .toIntOrNull() ?: 0
            }
            related = getRelated(document)
        }
    }

    private fun getRelated(doc: Document): List<SearchResponse>{
        return doc.select(".related-reading-wrap").mapNotNull { nv->
            val a = nv.selectFirst("a") ?: return@mapNotNull null
            val title = a.attr("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            newSearchResponse(title, a.attr("href")){
                val img = a.selectFirst("img")
                posterUrl = fixUrlNull(img?.let { if (it.hasAttr("data-src")) it.attr("data-src") else it.attr("src") })
            }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        val content = document.selectFirst("div.text-left") ?: return null
        val ads = listOf(
            "ranovel.com",
            "Ranovel",
            "Read latest Chapters at",
            "If you have problems with this website"
        )

        content.select("p").forEach { p ->
            if (ads.any { ad -> p.text().contains(ad, ignoreCase = true) }) {
                p.remove()
            }
        }
        content.select(".code-block").remove()
        return content.html()
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}&post_type=wp-manga"
        val doc = app.get(url).document
        return doc.select("div.c-tabs-item__content, div.page-item-detail").mapNotNull { it.toSearchResponse() }
    }
}
