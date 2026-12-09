package com.lagradost.quicknovel.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.util.AppUtils.parseJson
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.TimeUnit

object NovelaEnEspanolProvider : MainAPI() {
    override val name = "NovelaenEspanol"
    override val mainUrl = "https://novelaenespanol.com"
    override val iconId = R.drawable.icon_novelaenespanol
    override val lang = "es"
    override val hasMainPage = true

    override val mainCategories = listOf(
        "Todos" to "all",
        "En curso" to "ongoing",
        "Terminado" to "completed"
    )

    override val orderBys = listOf(
        "Más populares" to "likes",
        "Más recientes" to "date",
        "Más capítulos" to "chapters"
    )

    data class NovelCatItem(
        @JsonProperty("cat_title") val catTitle: String? = null,
        @JsonProperty("cat_link") val catLink: String? = null,
        @JsonProperty("cat_img") val catImg: String? = null,
        @JsonProperty("completed") val completed: String? = null,
        @JsonProperty("date") val date: String? = null,
        @JsonProperty("chapters") val chapters: Any? = null,
        @JsonProperty("likes") val likes: Any? = null,
        @JsonProperty("author") val author: String? = null
    )

    data class ChapterQueryItem(
        @JsonProperty("post_title") val postTitle: String? = null,
        @JsonProperty("post_name") val postName: String? = null
    )

    private suspend fun getCatalogue(): List<NovelCatItem> {
        val res = app.get("$mainUrl/search/", cacheTime = 1, cacheUnit = TimeUnit.DAYS)
        val match = Regex("let cat = (\\[[\\s\\S]*?\\]);\\s*let").find(res.text)
            //the site is in spanish, so spanish error, no?
            ?: throw ErrorLoadingException("No se encontró el catálogo de novelas.")
        return parseJson<List<NovelCatItem>>(match.groupValues[1])
    }

    private fun normalizeQuery(q: String): String {
        return q.lowercase().replace(Regex("[̀-ͯ]"), "")
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {

        val list = when (mainCategory) {
            "completed" -> {
                getCatalogue().filter { it.completed == "1" }
            }
            "ongoing" -> {
                getCatalogue().filter { it.completed != "1" }
            }
            else -> getCatalogue()
        }.toMutableList()

        when (orderBy) {
            "date" -> list.sortByDescending { it.date ?: "" }
            "chapters" -> list.sortByDescending { it.chapters?.toString()?.toIntOrNull() ?: 0 }
            else -> list.sortByDescending { it.likes?.toString()?.toIntOrNull() ?: 0 }
        }

        val limit = 20
        val start = (page - 1) * limit
        val sliced = list.drop(start).take(limit)

        val items = sliced.mapNotNull { item ->
            val title = item.catTitle ?: return@mapNotNull null
            val link = item.catLink ?: return@mapNotNull null
            val slug = link.replace(Regex("^https?://[^/]+/?"), "").split("/").firstOrNull() ?: return@mapNotNull null
            val path = "/novela-ligera/$slug/"
            newSearchResponse(title, "$mainUrl$path") {
                posterUrl = fixUrlNull(item.catImg)
            }
        }

        return HeadMainPageResponse("$mainUrl/search/", items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = normalizeQuery(query.trim())
        val list = getCatalogue()
        val filtered = list.filter { item ->
            val title = normalizeQuery(item.catTitle ?: return@filter false)
            val author = normalizeQuery(item.author ?: "")
            title.contains(q) || author.contains(q)
        }

        return filtered.mapNotNull { item ->
            val link = item.catLink ?: return@mapNotNull null
            val slug = link.replace(Regex("^https?://[^/]+/?"), "").split("/").firstOrNull() ?: return@mapNotNull null
            val path = "/novela-ligera/$slug/"
            newSearchResponse(item.catTitle ?: return@mapNotNull null, "$mainUrl$path") {
                posterUrl = fixUrlNull(item.catImg)
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val name = document.selectFirst(".category-title")?.text()?.trim().takeIf { !it.isNullOrEmpty() } ?: throw ErrorLoadingException("Error en el load, no se hayó titulo. Error de selectores")



        val catData = document.select(".js-cat-data").first()
            ?: throw ErrorLoadingException("No se encontró la lista de capítulos.")
        val catId = catData.attr("data-category")
        val slug = catData.attr("data-slug")
        val count = catData.attr("data-count").toIntOrNull() ?: 0

        val queryRes = app.post(
            "$mainUrl/wp-content/themes/ranobe-novels/template-parts/category/chapters-query.php",
            data = mapOf(
                "cat_id" to catId,
                "limit" to (count + 50).toString(),
                "offset" to "0"
            ),
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to url
            )
        ).parsed<Array<ChapterQueryItem>>()//NiceHttp has an error if you use list instead of Array

        val chapters = mutableListOf<ChapterData>()
        queryRes.reversed().forEach { ch ->
            val chTitle = ch.postTitle ?: return@forEach
            val chSlug = ch.postName ?: return@forEach
            val chPath = "/$slug/novela-ligera/$chSlug/"
            chapters.add(newChapterData(chTitle, "$mainUrl$chPath"))
        }


        return newStreamResponse(name, url, chapters) {
            this.posterUrl = fixUrlNull(document.select("img.category-img").attr("src"))
            this.author = document.select(".cat-author [itemprop=creator]").first()?.text()?.trim()

            val ignorePattern = Regex("^(?:nombres asociados|autor\\s*\\(es\\))$", RegexOption.IGNORE_CASE)
            this.synopsis = document.select(".category-exerpt.description p").map { it.text().trim() }
                .filter { it.isNotEmpty() && !ignorePattern.matches(it) }
                .joinToString("\n\n")

            val genres = mutableListOf<String>()
            document.select(".post_tags a, .attribute a").mapNotNull { el ->
                val g = el.text().trim()
                if (g.isNotEmpty() && !genres.contains(g)) genres.add(g)
            }
            this.tags = genres

            val statusSpan = document.select(".cat-status span").first()
            setStatus(if (statusSpan?.hasClass("completed") == true) {
                "Complete"
            } else if (statusSpan?.hasClass("ongoing") == true) {
                "Ongoing"
            } else null)
        }
    }

    override suspend fun loadHtml(url: String): String {
        val document = app.get(url).document
        val content = document.selectFirst(".js-full-content") ?: throw ErrorLoadingException("No se encontró el texto del capítulo.")
        content.select("script, noscript, style, ins, iframe").remove()
        content.selectFirst("h2")?.remove()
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
        return content.html()
    }
}
