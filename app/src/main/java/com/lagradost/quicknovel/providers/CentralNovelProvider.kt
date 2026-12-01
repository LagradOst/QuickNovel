package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import org.jsoup.nodes.Document

object CentralNovelProvider : MainAPI() {
    override val name = "CentralNovel"
    override val mainUrl = "https://centralnovel.com"
    override val iconId = R.drawable.icon_centralnovel
    override val hasMainPage = true
    override val rateLimitTime = 800L
    override val usesCloudFlareKiller = true
    override val lang = "pt"
    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/series/?page=$page"
        val document = app.get(url, headers = cloudflareHeaders(waitSelector = "div.listupd > article")).document

        val returnValue = document.select("div.listupd > article").mapNotNull { novel ->
            val a = novel.selectFirst("a.tip") ?: return@mapNotNull null
            newSearchResponse(
                name = a.attr("oldtitle").takeIf { it.isNotBlank() } ?: novel.selectFirst("h2")?.text() ?: return@mapNotNull null,
                url = a.attr("href")
            ) {
                posterUrl = a.selectFirst("img")?.attr("src")
            }

        }
        return HeadMainPageResponse(url, returnValue)
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, cloudflareHeaders(waitSelector = "h1.entry-title")).document
        document.select("style, iframe, svg, noscript").remove()


        val chapters = document.select("div.ts-chl-collapsible-content > div.eplister > ul > li").mapNotNull { ch->
            val vol = ch.selectFirst("div.epl-num")?.text()
            val title = ch.selectFirst("div.epl-title")?.text() ?: return@mapNotNull null
            val chapterUrl = ch.selectFirst("a")?.attr("href") ?: return@mapNotNull null
            newChapterData(name = if(!vol.isNullOrBlank()) "$vol - $title" else title, url = chapterUrl){
                this.dateOfRelease = ch.selectFirst("div.epl-date")?.text()
            }
        }.reversed()

        val title = document.selectFirst("h1.entry-title")?.text() ?: throw Exception("Title not found")

        return newStreamResponse(title, url, chapters) {
            val authorSpan = document.selectFirst("div.spe span:contains(Autor)")
            this.author = authorSpan?.selectFirst("a")?.text() ?: authorSpan?.text()?.substringAfter("Autor:")?.trim()

            val statusSpan = document.selectFirst("div.spe span:contains(Status)")?.text()?.substringAfter("Status:")?.trim()
            if (statusSpan?.contains("andamento", true) == true) {
                this.status = ReleaseStatus.Ongoing
            } else if (statusSpan?.contains("completo", true) == true || statusSpan?.contains("concluído", true) == true) {
                this.status = ReleaseStatus.Completed
            } else {
                setStatus(statusSpan)
            }

            this.tags = document.select("div.genxed a").mapNotNull { it.text().trim().takeIf { text -> text.isNotEmpty() } }
            this.synopsis = document.selectFirst("div.desc")?.text() ?: document.selectFirst("div.synopsis")?.text()
            this.posterUrl = document.selectFirst("meta[property=og:image]")?.attr("content") ?: document.selectFirst("div.thumb img")?.attr("src")
            this.related = getRelated(document)
        }
    }

    fun getRelated(doc: Document):List<SearchResponse>{
        val novels = doc.select("div.listupd > article").mapNotNull { nv->
            val title = nv.selectFirst("span.ntitle")?.text() ?: return@mapNotNull null
            val url = nv.selectFirst("a")?.attr("href") ?: return@mapNotNull null
            val img = nv.selectFirst("img")?.attr("src")
            newSearchResponse(title, url){
                this.posterUrl = img
            }
        }
        return novels
    }

    override suspend fun loadHtml(url: String): String? {
        val doc = app.get(url, cloudflareHeaders(waitSelector = "div.epcontent")).document
        val chapterHtml = doc.selectFirst("div.epcontent")
        chapterHtml?.select("script, style, iframe, svg, noscript")?.remove()
        return chapterHtml?.html()
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val res = app.post("$mainUrl//wp-admin/admin-ajax.php", data = mapOf(
            "action" to "ts_ac_do_search",
            "ts_ac_query" to query
        )).parsed<Series>()
        println(res)
        return res.series.first().all.map {
            newSearchResponse(it.postTitle, it.postLink){
                this.posterUrl = it.postImage
            }
        }
    }

    data class Series(
        @JsonProperty("series")
        val series: List<Response>
    )
    data class Response(
        @JsonProperty("all")
        val all: List<Novel>
    )
    data class Novel(
        @JsonProperty("post_image")
        val postImage: String?,
        @JsonProperty("post_link")
        val postLink: String,
        @JsonProperty("post_title")
        val postTitle: String
    )
}