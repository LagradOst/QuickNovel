package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import kotlinx.coroutines.delay
import org.jsoup.nodes.Document
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

object TuNovelaLigeraProvider : MainAPI() {
    override val name = "TuNovelaLigera"
    override val mainUrl = "https://tunovelaligera.com"
    override val iconId = R.drawable.icon_tunovelaligera
    override val iconBackgroundId = R.color.white
    override val lang = "es"
    override val hasMainPage = true
    override val usesCloudFlareKiller = true

    override val orderBys = listOf(
        "Clasificación" to "rating",
        "Trending" to "trending",
        "Más visto" to "views",
        "Nuevo" to "new-manga",
        "A-Z" to "alphabet"
    )

    override val tags = listOf(
        "None" to "",
        "Acción" to "accion",
        "Adulto" to "adulto",
        "Artes Marciales" to "artes-marciales",
        "Aventura" to "aventura",
        "Ciencia Ficción" to "ciencia-ficcion",
        "Comedia" to "comedia",
        "Deportes" to "deportes",
        "Drama" to "drama",
        "Eastern Fantasy" to "eastern-fantasy",
        "Ecchi" to "ecchi",
        "FanFiction" to "fan-fiction",
        "Fantasía" to "fantasia",
        "Fantasía oriental" to "fantasia-oriental",
        "Ficción Romántica" to "ficcion-romantica",
        "Gender Bender" to "gender-bender",
        "Harem" to "harem",
        "Histórico" to "historico",
        "Horror" to "horror",
        "Josei" to "josei",
        "Maduro" to "maduro",
        "Mecha" to "mecha",
        "Misterio" to "misterio",
        "Novela China" to "novela-china",
        "Novela FanFiction" to "novela-fanfiction",
        "Novela Japonesa" to "novela-japonesa",
        "Novela Koreana" to "novela-koreana",
        "Novela ligera" to "novela-ligera",
        "Novela original" to "novela-original",
        "Novela Web" to "web-novel",
        "Psicológico" to "psicologico",
        "Realismo Mágico" to "realismo-magico",
        "Recuento de vida" to "recuento-de-vida",
        "Romance" to "romance",
        "Romance contemporáneo" to "romance-contemporaneo",
        "Romance Moderno" to "romance-moderno",
        "Seinen" to "seinen",
        "Shoujo" to "shoujo",
        "Shounen" to "shounen",
        "Sobrenatural" to "sobrenatural",
        "Tragedia" to "tragedia",
        "Vampiros" to "vampiros",
        "Vida Escolar" to "vida-escolar",
        "Western Fantasy" to "western-fantasy",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
        "Yaoi" to "yaoi"
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val order = orderBy ?: "rating"
        val genre = tag ?: ""
        val isNotRating = order != "rating"

        val doc = if (isNotRating) {
            val pageStr = if (page > 1) "page/$page/" else ""
            app.get("$mainUrl/novelas/$pageStr?m_orderby=$order").document
        } else {
            val form = mutableMapOf(
                "action" to "madara_load_more",
                "page" to page.toString(),
                "template" to "madara-core/content/content-archive",
                "vars[post_type]" to "wp-manga"
            )
            if (genre.isNotBlank()) form["vars[wp-manga-genre]"] = genre
            app.post("$mainUrl/wp-admin/admin-ajax.php", data = form).document
        }

        val items = doc.select(".page-item-detail").mapNotNull { item ->
            val a = item.selectFirst(".h5 > a, .post-title > h3 > a") ?: return@mapNotNull null
            val title = a.text().trim()
            val href = a.attr("href")
            val cover = item.selectFirst("img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            if (title.isBlank() || href.isBlank()) return@mapNotNull null
            newSearchResponse(title, fixUrl(href)) {
                posterUrl = fixUrlNull(cover)
            }
        }

        return HeadMainPageResponse(mainUrl, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/?s=$query&post_type=wp-manga").document
        return doc.select(".c-tabs-item__content").mapNotNull { item ->
            val a = item.selectFirst(".h4 > a, .post-title > h3 > a") ?: return@mapNotNull null
            val title = a.text().trim()
            val href = a.attr("href")
            val cover = item.selectFirst("img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            if (title.isBlank() || href.isBlank()) return@mapNotNull null
            newSearchResponse(title, fixUrl(href)) {
                posterUrl = fixUrlNull(cover)
            }
        }
    }

    private suspend fun getChapters(document: Document, url: String): List<ChapterData> {
        val cleanUrl = url.removeSuffix("/").substringBeforeLast("=1")
        val chapters = mutableListOf<ChapterData>()

        val parseDoc = { docToParse: Document ->
            docToParse.select("ul[id*='lcp_instance'] > li, ul[class*='version-chap'] > li").forEach{ li ->
                val a = li.selectFirst("a") ?: return@forEach
                val chTitle = a.text().trim()
                val chUrl = a.attr("href")
                chapters.add(newChapterData(chTitle, chUrl))
            }
        }

        parseDoc(document)

        val paginator = document.select("ul[id*='lcp_paginator'] a")
        val lastPageNumber = paginator.mapNotNull {
            it.text().trim().toIntOrNull() ?: it.attr("title").trim().toIntOrNull()
        }.maxOrNull() ?: 1
        //They’re very clever: it’s paginated, with random amounts, and each URL is unique
        for (page in 2..lastPageNumber) {
            val pageDoc = app.get("$cleanUrl=$page", cacheTime = 1, cacheUnit = TimeUnit.DAYS).document
            parseDoc(pageDoc)
            delay(1.seconds)
        }

        if (chapters.isEmpty()) {
            val ajaxRes = app.post("${cleanUrl.substringBeforeLast("/?lcp_page0")}/ajax/chapters/")
            parseDoc(ajaxRes.document)
        }
        return chapters
    }
    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val name = doc.selectFirst(".post-title > h1")?.text()?.trim()
            ?: throw ErrorLoadingException("TuNovelaLigera: título no encontrado.")

        val chapters = getChapters(doc,url)

        var author: String? = null
        var status: String? = null
        val genres = mutableListOf<String>()

        doc.select(".post-content_item").forEach { item ->
            val heading = item.selectFirst(".summary-heading > h5")?.text()?.trim() ?: ""
            val content = item.selectFirst(".summary-content")?.text()?.trim() ?: ""
            when (heading) {
                "Autor(es)" -> author = content
                "Estado" -> status = if (content.contains("OnGoing", ignoreCase = true) || content.contains("Updating", ignoreCase = true)) "Ongoing" else "Complete"
                "Género(s)" -> content.split(",").forEach { g -> if (g.isNotBlank()) genres.add(g.trim()) }
            }
        }

        val summary = doc.select("div.summary__content > p").text().trim()

        return newStreamResponse(name, url, chapters) {
            val coverImg = doc.selectFirst(".summary_image img, .tab-thumb img, .summary_image > a > img")
            this.posterUrl = fixUrlNull(coverImg?.attr("src"))
            this.author = author
            this.synopsis = summary.ifBlank { null }
            this.tags = genres.ifEmpty { null }
            status?.let { setStatus(it) }
        }
    }

    override suspend fun loadHtml(url: String): String {
        val doc = app.get(url).document
        val content = doc.select("div.entry-content_wrap").first()
            ?: throw ErrorLoadingException("TuNovelaLigera: no se encontró el texto del capítulo.")

        content.select("script, noscript, style, ins, iframe").remove()
        content.select("h2").first()?.remove()
        content.select("h3").forEach { h3 ->
            if (Regex("Leer .+ en Español", RegexOption.IGNORE_CASE).matches(h3.text().trim())) {
                var next = h3.nextElementSibling()
                while (next != null) {
                    val toRemove = next
                    next = next.nextElementSibling()
                    toRemove.remove()
                }
                h3.remove()
            }
        }
        return content.html().ifEmpty { "" }
    }
}
