package com.lagradost.quicknovel.providers

import android.net.Uri
import com.lagradost.quicknovel.*
import java.net.URLEncoder
import java.util.*

object KolNovelProvider : MainAPI() {
    override val name = "KolNovel"
    override val mainUrl = "https://kolnovel.com"
    override val iconId = R.drawable.icon_kolnovel

    override val hasMainPage = true
    override val iconBackgroundId = R.color.kolNovelColor
    override val lang = "ar"

    override val tags = listOf(
        "أكشن" to "action",
        "أصلية" to "original",
        "إثارة" to "excitement",
        "إنتقال الى عالم أخر" to "isekai",
        "إيتشي" to "etchi",
        "بوليسي" to "policy",
        "تقمص شخصيات" to "rpg",
        "جريمة" to "crime",
        "سحر" to "magic",
        "سينن" to "senen",
        "شونين" to "shonen",
        "صيني" to "chinese",
        "غموض" to "mysteries",
        "قوى خارقة" to "superpower",
        "كوري" to "korean",
        "كوميدى" to "comedy",
        "ما بعد الكارثة" to "after-the-disaster",
        "مغامرة" to "adventure",
        "ميكا" to "mechanical",
        "ناضج" to "mature",
        "ياباني" to "japanese",
        "دراما" to "drama",
        "خيالي" to "fantasy",
        "حريم" to "harem",
        "جوسى" to "josei",
        "فنون القتال" to "martial-arts",
        "تاريخي" to "historical",
        "رعب" to "horror",
        "نفسي" to "psychological",
        "رومانسي" to "romantic",
        "حياة مدرسية" to "school-life",
        "الخيال العلمي" to "sci-fi",
        "شريحة من الحياة" to "slice-of-life",
        "خارقة للطبيعة" to "supernatural",
        "مأساوي" to "tragedy",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
    )

    override val orderBys: List<Pair<String, String>> = listOf(
            "إفتراضي" to "",
            "A-Z" to "title",
            "Z-A" to "titlereverse",
            "أخر التحديثات" to "update",
            "أخر الإضافات" to "latest",
            "رائج" to "popular",
        )

    override val mainCategories: List<Pair<String, String>> = listOf(
            "الكل" to "",
            "Ongoing" to "ongoing",
            "Hiatus" to "hiatus",
            "Completed" to "completed",
        )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val url = "$mainUrl/series/?page=$page${if(tag.isNullOrBlank()) "" else "&genre%5B%5D=$tag"}${if(mainCategory.isNullOrBlank()) "" else "&status=$mainCategory"}${if(orderBy.isNullOrBlank()) "" else "&order=$orderBy"}"
        val document = app.get(url).document
        val returnValue = document.select("div.kol-series-archive__grid > article").mapNotNull { h ->
            val a = h.selectFirst("a[title]")
            val cUrl = a?.attr("href") ?: return@mapNotNull null
            val name = a.attr("title")
            newSearchResponse(name = name, url = cUrl) {
                posterUrl = h.selectFirst("img")?.attr("src")
            }
        }
        return HeadMainPageResponse(url, returnValue)
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        return document.selectFirst("div.entry-content")?.html()
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val document = app.get("$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}&post_type=series").document
        return document.select("div.kol-series-archive__grid > article").mapNotNull { h ->
            val a = h.selectFirst("a[title]")
            val cUrl = a?.attr("href") ?: return@mapNotNull null
            val name = a.attr("title")
            newSearchResponse(name = name, url = cUrl) {
                posterUrl = h.selectFirst("img")?.attr("src")
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val name = document.selectFirst("h1.kol-series-dossier__title, h1.entry-title")?.text()?.trim() ?: "Unknown"

        val chapters = mutableListOf<ChapterData>()
        
        var currentPage = 1
        var totalPages = 1
        
        val volumeDetails = document.selectFirst("details.kol-series-editorial__volume")
        if (volumeDetails != null) {
            totalPages = volumeDetails.attr("data-kol-volume-pages").toIntOrNull() ?: 1
        }

        val baseUrl = url.removeSuffix("/")

        //the site does the same, is fast, trust
        while (currentPage <= totalPages) {
            val pageDoc = if (currentPage == 1) {
                document
            } else {
                app.get("$baseUrl/?chapter_volume=__kol_all__&chapter_order=newest&chapter_page=$currentPage#chapters").document
            }

            pageDoc.select("li.kol-series-chapter").forEach { c->
                val a = c.selectFirst("a.kol-series-chapter__link") ?: return@forEach
                val num = c.selectFirst("span.kol-series-chapter__numeral")?.text()?.trim() ?: ""
                val title = c.selectFirst("span.kol-series-chapter__title-copy")?.text()?.trim() ?: ""
                val cName = if (num.isNotBlank() && title.isNotBlank()) "Ch. $num - $title" else (title.ifBlank { "Chapter $num" })
                val added = c.selectFirst("time.kol-series-chapter__date")?.text()?.trim()
                chapters.add(
                    newChapterData(cName, a.attr("href")) {
                        this.dateOfRelease = added
                    }
                )
            }
            currentPage++
        }

        chapters.reverse()

        return newStreamResponse(url = url, name = name, data = chapters) {
            this.author = document.selectFirst("p.kol-series-dossier__byline a")?.text()?.trim()
            this.tags = document.select("p.kol-series-dossier__genres a, p.kol-series-dossier__origin a").mapNotNull { it.text().takeIf { t -> t.isNotBlank() } }
            posterUrl = fixUrlNull(document.selectFirst("div.kol-series-dossier__cover img, figure.cover img")?.let { it.attr("data-src").ifBlank { it.attr("src") } })
            synopsis = document.selectFirst("div.kol-series-dossier__prose, div.entry-content p:first-of-type")?.text()
            
            val statusText = document.selectFirst("div.kol-series-dossier__ledger-status dd")?.text()
            setStatus(statusText)

            val scoreText = document.selectFirst("strong[data-kol-rating-average]")?.text()
            score = Score.from5(scoreText)
        }
    }
}
