package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.add
import com.lagradost.quicknovel.addPath
import com.lagradost.quicknovel.ifCase
import com.lagradost.quicknovel.network.WebViewResolver
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.toUrlBuilderSafe
import com.lagradost.quicknovel.util.AppUtils.parseJson
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

object SkyNovelsProvider : MainAPI() {
    override val name = "SkyNovels"
    override val mainUrl = "https://www.skynovels.net"
    override val lang = "es"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_skynovel
    override val iconBackgroundId = R.color.colorPrimaryWhite

    override val mainCategories = listOf(
        "Todo" to "active",
        "Finalizadas" to "finished"
    )

    override val orderBys = listOf(
        "Recientes" to "updated",
        "Más antiguas" to "created",
        "Más leídas" to "views",
        "Mejor valoradas" to "rating",
        "Más capítulos" to "chapters",
        "A-Z" to "title"
    )

    override val tags = listOf(
        "Todos" to "",
        "Acción" to "9",
        "Adulto" to "38",
        "Artes marciales" to "3",
        "Aventura" to "2",
        "BL" to "40",
        "Comedia" to "7",
        "Cosas de la Vida" to "26",
        "Cultivación" to "19",
        "Drama" to "8",
        "Ecchi" to "21",
        "Fantasía" to "4",
        "GL" to "41",
        "Gender Bender" to "10",
        "Harem" to "12",
        "Histórico" to "32",
        "Horror" to "39",
        "LitRPG" to "31",
        "Maduro" to "1",
        "Magia" to "16",
        "Misterio" to "22",
        "Mundo Moderno" to "34",
        "Psicológico" to "27",
        "Recuentos de la vida" to "36",
        "Reencarnación" to "23",
        "Romance" to "5",
        "Sci-Fi" to "17",
        "Seinen" to "18",
        "Shoujo" to "33",
        "Shounen" to "13",
        "Sin género" to "37",
        "Sobrenatural" to "20",
        "Supervivencia" to "25",
        "Suspenso" to "35",
        "Tragedia" to "14",
        "Transmigración" to "24",
        "Vida Escolar" to "29",
        "Xianxia" to "6",
        "Xuanhuan" to "11",
        "Yaoi" to "30"
    )

    private val apiBase = "https://api.skynovels.net/v1"

    private fun buildPoster(image: String?): String? {
        return image?.let { "${apiBase}/media/a/${it.replace(".webp", "")}/w900.webp" }
    }

    private fun toSearchResponse(novel: Novel): SearchResponse? {
        val slug = novel.slug ?: return null
        return newSearchResponse(
            name = novel.title,
            url = "$mainUrl/novelas/${novel.id}/$slug"
        ) {
            posterUrl = buildPoster(novel.image)
            score = Score.from5(novel.rating)
            latestChapter = novel.chapters?.let { "Capítulos: $it" }
        }
    }

    private data class NovelListResponse(
        @JsonProperty("items") val novels: List<Novel> = emptyList()
    )

    private data class Novel(
        val id: Int,
        @JsonProperty("title") val title: String,
        @JsonProperty("slug") val slug: String? = null,
        @JsonProperty("writer") val writer: String? = null,
        @JsonProperty("synopsis_excerpt") val summary: String? = null,
        @JsonProperty("status") val status: String? = null,
        @JsonProperty("rating") val rating: Double? = null,
        @JsonProperty("image") val image: String? = null,
        @JsonProperty("genres") val genres: List<Genre> = emptyList(),
        @JsonProperty("nvl_chapters") val chapters: Int? = null
    )

    private data class Genre(
        @JsonProperty("name") val name: String? = null
    )

    private data class NovelDetail(
        @JsonProperty("acronym") val acronym: String? = null,
        @JsonProperty("id") val id: Int,
        @JsonProperty("title") val title: String,
        @JsonProperty("slug") val slug: String? = null,
        @JsonProperty("writer") val writer: String? = null,
        @JsonProperty("synopsis") val content: String? = null,
        @JsonProperty("status") val status: String? = null,
        @JsonProperty("image") val image: String? = null,
        @JsonProperty("genres") val genres: List<Genre> = emptyList(),
        @JsonProperty("volumes") val volumes: List<Volume> = emptyList()
    )

    private data class Volume(
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("chapters") val chapters: Int? = null,
        @JsonProperty("id") val id: Int? = null
    )

    private data class ChapterListRes(
        @JsonProperty("items") val items: List<Chapter>
    )
    private data class Chapter(
        @JsonProperty("id") val id: Int,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("slug") val slug: String? = null,
        @JsonProperty("created_at") val date: String? = null,
        @JsonProperty("number") val number: Int? = null
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val url = apiBase.toUrlBuilderSafe()
            .addPath("novels")
            .add("page" to page)
            .add("limit" to 50)
            .ifCase(!orderBy.isNullOrBlank()) {add("order"  to orderBy!!)}
            .add("direction", "desc")
            .ifCase(!mainCategory.isNullOrBlank()) {add("status"  to mainCategory!!)}
            .ifCase(!tag.isNullOrBlank()) {add("genres"  to tag!!)}
            .add("fields", "card")
            .toString()
        val root = app.get(url, referer = mainUrl).parsed<NovelListResponse>()
        return HeadMainPageResponse(url, root.novels.mapNotNull(::toSearchResponse))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val root = app.get("${apiBase}/novels?page=1&limit=20&q=${URLEncoder.encode(query, "UTF-8")}&order=updated&direction=desc&status=active%2Cinactive%2Cfinished&fields=card",
            referer = mainUrl)
            .parsed<NovelListResponse>()
        return root.novels.mapNotNull(::toSearchResponse)
    }

    override suspend fun load(url: String): LoadResponse? {
        val id = url.substringAfter("/novelas/").substringBefore("/").toIntOrNull() ?: return null
        val slug = url.removeSuffix("/").substringAfterLast("/").substringBeforeLast("#")
        val novel = app.get("${apiBase}/novels/$id?include=stats%2Cvolumes%2Cedges", referer = mainUrl, timeout = 60, cacheTime = 1, cacheUnit = TimeUnit.DAYS).parsed<NovelDetail>()
        if(novel.volumes.isEmpty()) throw ErrorLoadingException("No se cargo correctamente la novela")
        val chapters = mutableListOf<ChapterData>()
        novel.volumes.forEach { v->
            val volRes = app.get("$apiBase/novels/$id/chapters/search?page=1&limit=100&order=asc&volume=${v.id}", cacheTime = 1, cacheUnit = TimeUnit.DAYS).parsed<ChapterListRes>()
            volRes.items.forEach { ch->
                chapters.add(
                    newChapterData(ch.title ?: "", "$mainUrl/novelas/$id/$slug/${ch.id}/${ch.slug}"){
                        dateOfRelease = ch.date
                    }
                )
            }
            if (volRes.items.size < (v.chapters ?: 0)) {
                val lastChapter = volRes.items.last()
                val firstNum = volRes.items.first().number ?: 1
                val totalChapters = v.chapters ?: 0
                val lastNum = lastChapter.number ?: volRes.items.size

                var currentId = 1
                for (i in (lastNum + 1) .. (firstNum + totalChapters)) {
                    chapters.add(
                        newChapterData(
                            "Capitulo $i",
                            "$mainUrl/novelas/$id/$slug/${lastChapter.id + currentId}/${novel.acronym}-$i"
                        )
                    )
                    currentId++
                }
            }
            delay(3.seconds)
        }
        return newStreamResponse(
            name = novel.title,
            url = "$mainUrl/novelas/${novel.id}/${novel.slug}",
            data = chapters
        ) {
            author = novel.writer
            posterUrl = buildPoster(novel.image)
            synopsis = novel.content
            tags = novel.genres.mapNotNull { it.name }
            this.setStatus(novel.status)
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val html = WebViewResolver(selectorToFinish = "p[data-paragraph-id]").getHtml(url) ?: return null
        val doc = org.jsoup.Jsoup.parse(html)
        doc.select("img").forEach { img ->
            val src = img.attr("src")
            if (src.isNotBlank()) {
                img.attr("src", fixUrl(src))
            }
        }
        doc.select(".chapter-ad-slot, .chapter-completion, .chapter-navigation, .reactions-section, .reaction-save-status, .reaction-login-callout, .chapter-meta-toggle, .chapter-action-bar, .skm-inline-banner--compact").remove()
        return doc.selectFirst("div.skn-chp-chapter")?.html()
    }
}