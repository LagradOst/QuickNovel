package com.lagradost.quicknovel.providers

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
import org.jsoup.nodes.Document

object BdBooksPovider : MainAPI() {
    override val name = "BdeBooks"
    override val mainUrl = "https://bdebooks.com"
    override val iconId = R.drawable.icon_bdbooks
    override val hasMainPage = true
    override val usesCloudFlareKiller = true

    override val orderBys = listOf(
        "All" to "ebook-directory",
        "Latest" to "books/latest",
        "Popular" to "books/popular",
        "Featured" to "books/featured"
    )

    override val tags = listOf(
        "History" to "read-history-books-online",
        "All" to "",
        "Fiction" to "fiction-reading-library",
        "Romance" to "romance-reads",
        "Adventure" to "read-action-adventure-online",
        "Childrens classic" to "childrens-classics",
    )

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/en/$orderBy/?_genres%5B%5D=$tag&_paged=$page/"

        val document = app.get(url).document
        val novels = document.select("ul.grid-books > li").mapNotNull { book ->
            val a = book.selectFirst("a.book-title") ?: return@mapNotNull null
            val title = a.text()
            val url = a.attr("href")
            newSearchResponse(title, url){
                posterUrl = book.selectFirst("img")?.attr("src")
            }
        }
        return HeadMainPageResponse(url, novels)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/search-suggest?q=${query.replace(" ", "+")}"
        val res = app.get(url).parsed<SearchRes>()
        return res.books.map {
            newSearchResponse(it.title, it.url) {
                posterUrl = it.cover
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val title = document.selectFirst("h1.bk-title")?.text()
            ?: throw ErrorLoadingException("Invalid name")

        val chaptersUrl = "${url.removeSuffix("/")}/read/#chapter-1"
        val chaptersDoc = app.get(chaptersUrl)
        val chapters = chaptersDoc.document.select("nav#contents > ol > li").mapNotNull { ch->
            val button = ch.selectFirst("button") ?: return@mapNotNull null
            val title = button.ownText()
            newChapterData(title, chaptersUrl.replace("chapter-1", button.attr("value")))
        }

        return newStreamResponse(title, url, chapters) {
            this.posterUrl = document.selectFirst("div.bk-cover img")?.attr("src")
            this.author = document.selectFirst("p.bkp-byline a")?.text()
            this.tags = document.select("dd.bkp-info__subjects").mapNotNull { a->a.text().takeIf { text-> !text.isBlank() } }
            this.synopsis = document.selectFirst("div.bkp-desc")?.html()
            setStatus("Completed")
        }
    }

    override suspend fun loadHtml(url: String): String? {
        println(url)
        val chapterUrl = url.substringBefore("#chapter.")
        val chapterNumber = url.substringAfterLast("/#chapter.")
        println(chapterUrl)
        println(chapterNumber)
        val document = app.post(chapterUrl, data = mapOf("go" to "chapter.$chapterNumber")).document
        val contentEl = document.selectFirst("article#chapter")
            ?: return null

        contentEl.select("script, style, .ads, .share-buttons, .related-posts, .social-share").remove()
        return contentEl.html()
    }

    data class SearchRes(
        val books: List<BookInfo>
    )
    data class BookInfo(
        val title: String,
        val cover: String?,
        val url: String
    )
}
