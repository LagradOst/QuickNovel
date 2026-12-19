package com.lagradost.quicknovel.providers

import android.net.Uri
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.addPath
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.ifCase
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.toUrlBuilderSafe
import com.lagradost.quicknovel.util.DefaultImagesHeaders

object ReadOnlineFreeBookProvider : MainAPI() {
    override val name = "ReadNovelFreeBook"
    override val mainUrl = "https://readonlinefreebook.com"
    override val iconId = R.drawable.icon_readonlinefreebooks
    override val iconBackgroundId = R.color.black
    override val hasMainPage = true
    override val mainCategories = listOf(
        "Romance" to "romance-c9",
        "Newest" to "new",
        "Billonaire romance" to "billionaire-romance-c15",
        "Mystery & Suspense" to "mystery-suspense-c16",
        "Adventure" to "adventure-c2",
        "Thriller" to "thriller-c3",
        "Fantasy" to "fantasy-c1",
        "Young adult" to "young-adult-c8",
        "Mystery" to "mystery-c4",
        "Historical" to "historical-c6",
        "Horror" to "horror-c5",
        "Science" to "science-fiction-c7",
        "Humorous" to "humorous-c10",
        "Christian" to "christian-c11",
        "Western" to "western-c12"
    )
    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = mainUrl.toUrlBuilderSafe()
            .addPath(mainCategory!!)
            .ifCase(page > 1) { addPath("p", page.toString()) }
            .toString()
        val res = app.get(url).document.select("div.section-bottom.box-shadow > div > div.item").mapNotNull { div->
            val title = div.selectFirst("div.title")?.text()?.trim() ?: return@mapNotNull null
            val novelUrl = fixUrlNull(div.selectFirst("a")?.attr("href")) ?: return@mapNotNull null
            newSearchResponse(title, novelUrl) {
                posterUrl = fixUrlNull(div.selectFirst("img")?.attr("src"))
                posterHeaders = mapOf(DefaultImagesHeaders.useIgnore500Header)
            }
        }
        return HeadMainPageResponse(url, res)
    }


    override suspend fun loadHtml(url: String): String? {
        val document = app.get(url).document
        val intro = document.selectFirst("div.intro_novel")?:return null
        val title = intro.selectFirst("div.title")?.html()?:""
        val content = intro.selectFirst("div.content_novel")?.html()?:return null
        return "$title<br>$content"
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val document =
                app.get("$mainUrl/index/search/q/${Uri.encode(query)}").document

        return document.select("div.section-bottom > div").mapNotNull { parent ->
            val title = parent.selectFirst("div.title")?.text()?.trim() ?: return@mapNotNull null
            val novelUrl = fixUrlNull(parent.selectFirst("a")?.attr("href"))?: return@mapNotNull null
            newSearchResponse(title, novelUrl) {
                posterHeaders = mapOf(DefaultImagesHeaders.useIgnore500Header)
                posterUrl =  fixUrlNull(parent.selectFirst("img")?.attr("src"))
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val name =
            document.selectFirst("div.title")?.text() ?: throw ErrorLoadingException("invalid name")
        val chapterData = document.select("div.list_chapter div.list-page-novel table tbody tr")

        val data = chapterData.mapNotNull { c ->
            val a = c.selectFirst("td a")?:return@mapNotNull null
            val cUrl = a.attr("href")
            val cName = a.text()
            newChapterData(cName, cUrl)
        }

        return newStreamResponse(name, url, data) {
            val infoDivs = document.select("div.desc > ul")

            author = infoDivs.find { it.text().contains("Author") }?.selectFirst("a")?.text()
            tags = infoDivs.find { it.text().contains("Category") }?.select("a")?.mapNotNull { it.text().takeIf { t -> t.trim().isNotBlank() } }
            status = ReleaseStatus.Completed
            val imgElement = document.selectFirst("div.images img")
            posterUrl = fixUrlNull(imgElement?.attr("src"))
            posterHeaders = mapOf(DefaultImagesHeaders.useIgnore500Header)
            synopsis = document.selectFirst("div.des_novel")?.text()
        }
    }
}
