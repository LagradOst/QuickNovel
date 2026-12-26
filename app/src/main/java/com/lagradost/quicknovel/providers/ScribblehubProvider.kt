package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.network.WebViewResolver
import com.lagradost.quicknovel.setStatus
import com.lagradost.quicknovel.util.CommonHeaders
import org.jsoup.Jsoup

object ScribblehubProvider : MainAPI() {
    override val rateLimitTime: Long = 1000L
    override val name = "Scribblehub"
    override val iconId = R.drawable.icon_scribblehub
    override val iconBackgroundId = R.color.white
    override val mainUrl = "https://www.scribblehub.com"
    override val usesCloudFlareKiller = true
    override val hasMainPage = true

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/?pg=$page"
        val document = app.get(url).document
        val returnValue =
            document.select("table#main_releases > tbody > tr, table#main_releases > tr")
                .mapNotNull { select ->
                    val a = select.selectFirst("a.fp_title") ?: return@mapNotNull null
                    newSearchResponse(
                        name = a.text(),
                        url = a.attr("href")
                    ) {
                        posterUrl = fixUrlNull(select.selectFirst("img")?.attr("src"))
                    }
                }
        return HeadMainPageResponse(url, returnValue)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/series-finder/?sf=1&sh=$query"
        val document = app.get(url).document
        return document.select("div.search_main_box").mapNotNull { item ->
            val a = item.selectFirst("div.search_title > a") ?: return@mapNotNull null

            newSearchResponse(a.text(), a.attr("href")) {
                posterUrl = fixUrlNull(item.selectFirst("div.search_img img")?.attr("src"))
                score = Score.from5(item.selectFirst("span.search_ratings")?.text()?.trim('(', ')'))
                latestChapter =
                    item.select("span.nl_stat").firstOrNull { it.text().contains("Chapters:") }
                        ?.text()
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val listUrl = document.selectFirst("div[class^=\"read_buttons\"] > a")?.attr("href")
        val id1 = listUrl?.substringAfter("/read/")?.substringBefore("-") ?: ""
        val id2 = listUrl?.substringAfterLast("/chapter/")?.substringBeforeLast("/") ?: ""

        //this because of tls fingerprinting
        val ajaxResponse = WebViewResolver(
            scriptToFinish = """
                fetch('$mainUrl/wp-admin/admin-ajax.php', {
                    method: 'POST',
                    headers: {
                        'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
                        'X-Requested-With': 'XMLHttpRequest'
                    },
                    body: 'action=wi_gettocchp&strSID=$id1&strmypostid=$id2&strFic='
                })
                .then(response => response.text())
                .then(html => NativeAndroid.onElementFound(html));
            """,
            selectorToFinish = "ol.toc_ol"
        ).getHtml(url)

        val doc = Jsoup.parse(ajaxResponse ?: throw ErrorLoadingException("Can't load chapters"))
        val items = doc.select("div.toc_ol > li, ol.toc_ol > li, ol.ol_toc > li")
        val data = items.mapIndexedNotNull { index, element ->
            val aHeader = element.selectFirst("> a")
            val href = aHeader?.attr("href")
            val date = element.selectFirst("> span")?.text()
            val chapterName = aHeader?.ownText()
            newChapterData(
                name = if (chapterName.isNullOrBlank()) "Chapter $index" else chapterName,
                url = href ?: return@mapIndexedNotNull null
            ) {
                dateOfRelease = date
            }
        }

        val title = document.selectFirst("div.fic_title")?.text()

        return newStreamResponse(
            url = url,
            name = title ?: throw ErrorLoadingException("invalid name"),
            data = data
        ) {
            posterUrl = fixUrlNull(document.selectFirst("div.fic_image > img")?.attr("src"))
            synopsis = document.selectFirst("div.wi_fic_desc")?.text()
            val ratings = document.select("span#ratefic_user > span > span")
            tags = document.select("span.wi_fic_genre > span > a.fic_genre").map { it.text() }
            score = Score.from5(ratings.first()?.text())
            peopleVoted =
                ratings.getOrNull(1)?.selectFirst("> span")?.text()?.replace(" ratings", "")
                    ?.toIntOrNull()
            author = document.selectFirst("span.auth_name_fic")?.text()
            val statusSpan =
                document.selectFirst("ul.widget_fic_similar > li > span")?.lastElementSibling()
                    ?.ownText()
            setStatus(statusSpan?.substringBefore("-"))
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        return document
            .selectFirst("div#chp_raw")
            ?.html()
    }
}
