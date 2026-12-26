package com.lagradost.quicknovel.providers

import android.net.Uri
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.add
import com.lagradost.quicknovel.ifCase
import com.lagradost.quicknovel.network.WebViewResolver
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.toUrlBuilderSafe
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

object MeioNovelProvider : MeioNovelAPI()

open class MeioNovelAPI : MainAPI() {
    override val name = "MeioNovel"
    override val mainUrl = "https://meionovels.com"
    override val lang = "id"
    override val iconId = R.drawable.icon_meionovel
    override val iconBackgroundId = R.color.colorPrimaryBlue
    override val hasMainPage = true
    override val usesCloudFlareKiller = true

    override val mainCategories = listOf(
        "All" to "",
        "Light Novel" to "light_novel_jepang",
        "Web Novel China" to "web_novel_china",
        "Web Novel Korea" to "web_novel_korea",
        "Web Novel Japang" to "web_novel_jepang",
        "Web Novel Original" to "web_novel_original"
    )
    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val url = "$mainUrl/update".toUrlBuilderSafe()
            .ifCase(mainCategory != "") { add("type" to mainCategory!!) }
            .ifCase(page > 1){ add("page" to page) }
            .toString()

        val document = app.get(url).document
        val returnValue = document.select("#konten > div > div.mt-5.grid.grid-cols-2.gap-3 > article").mapNotNull { h ->
            val a = h.selectFirst("a")
            val title = h.selectFirst("h2")?.text() ?: return@mapNotNull null
            newSearchResponse(title, a?.attr("href") ?: return@mapNotNull null) {
                posterUrl = a.selectFirst("img")?.attr("src")
            }
        }

        return HeadMainPageResponse(url, returnValue)
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val name = document.selectFirst("h1")?.text()?.clean() ?: return null

        return newStreamResponse(name, url, getChapters(document, url)) {
            tags = document.select("#konten > div > div > div > div.grid.grid-cols-1.gap-6.pb-\\[10px\\].pt-\\[26px\\].md\\:grid-cols-\\[250px_1fr\\].md\\:gap-9.md\\:pt-10 > div.min-w-0 > div.mb-\\[11px\\].flex.flex-wrap.gap-\\[5px\\]")
                .mapNotNull { tg -> tg.takeIf { it.text().isNotBlank() }?.text() }
            author = document.selectFirst("#konten > div > div > div > div.grid.grid-cols-1.gap-6.pb-\\[10px\\].pt-\\[26px\\].md\\:grid-cols-\\[250px_1fr\\].md\\:gap-9.md\\:pt-10 > div.min-w-0 > p")?.text()

            synopsis =
                document.select("#sinopsis").html()

            status = ReleaseStatus.Ongoing

            posterUrl = document.selectFirst("meta[property='og:image']")?.attr("content")

            score = Score.from5(document.selectFirst("#konten > div > div > div > div.grid.grid-cols-1.gap-6.pb-\\[10px\\].pt-\\[26px\\].md\\:grid-cols-\\[250px_1fr\\].md\\:gap-9.md\\:pt-10 > div.min-w-0 > section > div.flex.items-center.gap-3.sm\\:border-r.sm\\:border-line-soft.sm\\:pr-6 > span")?.text())
            peopleVoted = document.selectFirst("#konten > div > div > div > div.grid.grid-cols-1.gap-6.pb-\\[10px\\].pt-\\[26px\\].md\\:grid-cols-\\[250px_1fr\\].md\\:gap-9.md\\:pt-10 > div.min-w-0 > section > div.flex.items-center.gap-3.sm\\:border-r.sm\\:border-line-soft.sm\\:pr-6 > div > p")?.text()?.split(" ")?.firstOrNull()?.toIntOrNull()

            related = getRelated(document)
        }
    }

    suspend fun getChapters(doc: Document, url: String): List<ChapterData> {
        val totalChapters = doc.selectFirst("#konten > div > div > div > div.grid.grid-cols-1.gap-6.pb-\\[10px\\].pt-\\[26px\\].md\\:grid-cols-\\[250px_1fr\\].md\\:gap-9.md\\:pt-10 > div.min-w-0 > dl > div:nth-child(1) > dd")?.text()?.replace(".", "")?.toIntOrNull()
        val slug = url.substringAfter("/novel/").substringBefore("/")

        return if(totalChapters != null){
            val interval = 0 .. totalChapters
            interval.map{ ch->
                newChapterData("Chapter $ch", "$mainUrl/novel/$slug/mtl/chapter-$ch")
            }
        } else emptyList()
    }

    fun getRelated(dc: Document): List<SearchResponse> {
        return dc.select("#konten > div > div > aside > div.panel.px-\\[14px\\].py-\\[6px\\] > a").mapNotNull { a ->
            val title = a.selectFirst("span > span.line-clamp-2.text-sm.font-bold")?.text()
            val url = a.attr("href")
            newSearchResponse(title ?: return@mapNotNull null, url) {
                posterUrl = a.selectFirst("img")?.attr("src")
            }
        }
    }

    override suspend fun loadHtml(url: String): String? {
        //Getting all the chapters is really complicated because they use ciphers, hidden passwords, and obfuscation.
        // So I just estimate the number of chapters instead. The only issue is that sometimes chapter 0 doesn't exist.
        val res = WebViewResolver(selectorToFinish = "#halaman-baca > div > div.reader-body > p:nth-child(2)").getHtml(url)
        return Jsoup.parse(res ?: return "Chapter 0 don't exists").selectFirst("div.reader-body")?.html()
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/cari/saran?q=${Uri.encode(query)}"
        val res = app.get(url).parsed<SearchRes>()
        return res.items?.mapNotNull { nv->
            newSearchResponse(nv.title ?: return@mapNotNull null, nv.url ?: return@mapNotNull null){
                posterUrl = nv.cover
            }
        }.orEmpty()
    }

    fun String.clean() = this.replace(Regex("\\s+"), " ").trim()

    data class SearchRes(
        @JsonProperty("items") val items: List<Novel>? = null
    )
    data class Novel(
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("cover") val cover: String? = null
    )
}