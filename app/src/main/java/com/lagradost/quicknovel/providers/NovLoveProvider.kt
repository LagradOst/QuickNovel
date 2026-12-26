package com.lagradost.quicknovel.providers

import android.net.Uri
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.add
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.ifCase
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.toUrlBuilderSafe
import org.jsoup.nodes.Document

object NovLoveProvider : MainAPI() {
    override val name = "NovLove"
    override val mainUrl = "https://novelnice.com"
    override val iconId = R.drawable.icon_novlove
    override val iconBackgroundId = R.color.white
    override val hasMainPage = true
    override val mainCategories = listOf(
        "All" to "",
        "Ongoing" to "ongoing",
        "Completed" to "completed",
        "On Hold" to "hiatus"
    )
    override val orderBys = listOf(
        "Latest Update" to "",
        "Most Viewed" to "views",
        "Top Rated" to "rating",
        "Newest Added" to "newest",
        "A-Z" to "az",
    )
    override val tags = listOf(
        "Action" to "action",
        "Adventure" to "adventure",
        "Comedy" to "comedy",
        "Drama" to "drama",
        "Eastern" to "eastern",
        "Fantasy" to "fantasy",
        "Game" to "game",
        "Historical" to "historical",
        "Horror" to "horror",
        "Josei" to "josei",
        "Martial Arts" to "martial-arts",
        "Mystery" to "mystery",
        "Psychological" to "psychological",
        "Romance" to "romance",
        "School Life" to "school-life",
        "Sci-fi" to "sci-fi",
        "Shounen" to "shounen",
        "Slice of Life" to "slice-of-life",
        "Sports" to "sports",
        "Supernatural" to "supernatural",
        "Urban" to "urban",
        "Video Games" to "video-games",
        "War" to "war",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/novels".toUrlBuilderSafe()
            .ifCase(!mainCategory.isNullOrBlank()) { add("status", mainCategory!!) }
            .ifCase(!orderBy.isNullOrBlank()) { add("sort", orderBy!!) }
            .ifCase(!tag.isNullOrBlank()) { add("genre", tag!!) }
            .ifCase(page > 1) { add("page", page) }
            .toString()

        val document = app.get(url).document
        val returnValue = document.select("div.grid.grid-cols-3.gap-x-3.gap-y-5 > a.group, div.grid article, div.novel-item, .grid > div > a").mapNotNull { a ->
            val title = a.selectFirst("h3")?.text()?.replace("-", "")?.trim() ?: return@mapNotNull null
            newSearchResponse(name = title, url = a.attr("href")) {
                posterUrl = fixUrlNull(a.selectFirst("img")?.attr("src"))
            }
        }
        return HeadMainPageResponse(url, returnValue)
    }

    private fun Document.getMetaContent(selector: String): String? {
        return this.selectFirst("meta[property='$selector']")?.attr("content")
    }

    private fun getChapters(doc: Document, url: String): List<ChapterData> {
        val totalChapters = doc.selectFirst("body > main > div > div.rounded-lg.border > div.flex.flex-col.gap-5.sm\\:flex-row > div.min-w-0.flex-1 > div.mt-3\\.5.grid.grid-cols-4.divide-x > div:nth-child(2) > div.text-xs.font-bold.text-slate-800")
            ?.text()?.replace(".","")?.replace(",","")?.toIntOrNull()
        return if(totalChapters != null){
            val rango = 1..totalChapters
            rango.map{ ch->
                newChapterData("Chapter $ch", "${url.removeSuffix("/")}/chapter-$ch")
            }
        } else emptyList()
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("title")?.text()?.trim()
            ?: throw ErrorLoadingException("Title not found")


        return newStreamResponse(title, url, getChapters(doc, url)) {
            synopsis = doc.getMetaContent("og:description") ?: doc.selectFirst("div.whitespace-pre-line")?.text()?.trim()
            posterUrl = doc.getMetaContent("og:image") ?: fixUrlNull(doc.selectFirst("img.aspect-\\[2\\/3\\]")?.attr("src"))

            author = doc.selectFirst("a[href*='/novel-author/']")?.text()?.trim()
            tags = doc.select("a[href*='/novel-genre/']").mapNotNull { it.text().takeIf { t -> t.isNotBlank() } }

            val statusText = doc.selectFirst("div.text-xs.font-bold")?.text()?.trim()
            setStatus(statusText)
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        return document.selectFirst("div.chapter-prose")?.html()
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val res = app.get("$mainUrl/api/search?q=${Uri.encode(query)}").parsed<SearchRes>()
        return res.results.map { nv->
            newSearchResponse(nv.title, "$mainUrl/read/${nv.slug}"){
                posterUrl = fixUrlNull(nv.coverUrl)
            }
        }
    }

    data class SearchRes(
        @JsonProperty("results") val results: List<Novel>
    )
    data class Novel(
        @JsonProperty("coverUrl") val coverUrl: String?,
        @JsonProperty("id") val id: Int?,
        @JsonProperty("slug") val slug: String,
        @JsonProperty("title") val title: String,

    )
}