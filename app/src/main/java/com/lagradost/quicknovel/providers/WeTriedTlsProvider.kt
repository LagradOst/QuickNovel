package com.lagradost.quicknovel.providers

import android.net.Uri
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.*
import org.jsoup.Jsoup

object WeTriedTlsProvider : MainAPI() {
    override val name = "WeTried Translations"
    override val mainUrl = "https://wetriedtls.com"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_wetriedtls
    override val iconBackgroundId = R.color.wetriedtls_header_color
    override val rateLimitTime = 1000L

    private const val API = "https://api.wetriedtls.com"

    override val orderBys = listOf(
        "Latest" to "orderBy=updated_at&order=desc",
        "New" to "orderBy=created_at&order=desc",
        "Popular" to "orderBy=total_views&order=desc",
        "Title" to "orderBy=title&order=asc",
    )

    // ids from $API/tags, only those with at least one novel
    override val tags = listOf(
        "All" to "",
        "Academy" to "47",
        "Action" to "13",
        "Adult" to "22",
        "Adventure" to "14",
        "Alternate History" to "48",
        "Antihero" to "49",
        "Apocalypse" to "50",
        "Assassins" to "51",
        "Body Horror" to "52",
        "Childhood Friends" to "53",
        "Clever MC" to "54",
        "Comedy" to "15",
        "Cooking" to "55",
        "Cosmic Horror" to "56",
        "Crazy MC" to "57",
        "Cultivation" to "58",
        "Cyberpunk" to "125",
        "Dark Fantasy" to "59",
        "Death Game" to "60",
        "Demons" to "61",
        "Detective" to "62",
        "Drama" to "16",
        "Dungeon" to "63",
        "Ecchi" to "23",
        "Entertainment Industry" to "64",
        "Fantasy" to "17",
        "Female Protagonist" to "66",
        "Found Family" to "67",
        "Game Elements" to "68",
        "Gender Bender" to "24",
        "Genius MC" to "69",
        "God Protagonist" to "70",
        "Guns" to "71",
        "Harem" to "25",
        "Hidden Identity" to "72",
        "Historical" to "26",
        "Horror" to "6",
        "Hunters" to "73",
        "Isekai" to "75",
        "Kingdom Building" to "76",
        "LitRPG" to "77",
        "Love Triangle" to "78",
        "Magic" to "79",
        "Male Protagonist" to "80",
        "Martial Arts" to "20",
        "Mature" to "28",
        "Mecha" to "29",
        "Military" to "81",
        "Mind Reading" to "82",
        "Misunderstandings" to "83",
        "Modern Fantasy" to "84",
        "Monsters" to "85",
        "Multiple Protagonists" to "86",
        "Murim" to "87",
        "Mystery" to "30",
        "Necromancy" to "88",
        "No Romance" to "89",
        "Non-Human Protagonist" to "90",
        "Overpowered MC" to "92",
        "Politics" to "93",
        "Possession" to "94",
        "Post-Apocalyptic" to "95",
        "Precognition" to "96",
        "Progression Fantasy" to "97",
        "Psychological" to "18",
        "Pure Love" to "98",
        "Regression" to "21",
        "Reincarnation" to "99",
        "Returnee" to "100",
        "Revenge" to "101",
        "Romance" to "31",
        "Romantic Comedy" to "102",
        "School Life" to "32",
        "Science Fiction" to "8",
        "Seafaring" to "103",
        "Seinen" to "33",
        "Shounen" to "36",
        "Slice of Life" to "38",
        "Slow Romance" to "104",
        "Streaming" to "105",
        "Superheroes" to "106",
        "Supernatural" to "41",
        "Survival" to "107",
        "Survival Game" to "108",
        "Sword and Magic" to "109",
        "System" to "110",
        "Time Loop" to "111",
        "Time Stop" to "112",
        "Time Travel" to "113",
        "Tower Climbing" to "114",
        "Tragedy" to "19",
        "Transmigration" to "115",
        "Urban Fantasy" to "117",
        "Villain Protagonist" to "118",
        "Virtual Reality" to "119",
        "War" to "120",
        "Weak to Strong" to "121",
        "Workplace" to "122",
        "World Hopping" to "123",
        "Wuxia" to "42",
        "Xianxia" to "43",
        "Yuri" to "46",
        "Zombies" to "124",
    )

    data class Page(@JsonProperty("data") val data: List<Series>)

    data class Tag(@JsonProperty("name") val name: String)

    data class Series(
        @JsonProperty("id") val id: Int,
        @JsonProperty("title") val title: String,
        @JsonProperty("series_slug") val slug: String,
        @JsonProperty("thumbnail") val thumbnail: String?,
        @JsonProperty("description") val description: String?,
        @JsonProperty("status") val status: String?,
        @JsonProperty("author") val author: String?,
        @JsonProperty("rating") val rating: Double?,
        @JsonProperty("tags") val tags: List<Tag>?,
    )

    data class Chapter(
        @JsonProperty("chapter_slug") val slug: String,
        @JsonProperty("chapter_name") val name: String,
        @JsonProperty("chapter_title") val title: String?,
        @JsonProperty("price") val price: Int,
        @JsonProperty("created_at") val createdAt: String?,
    )

    data class ChapterList(@JsonProperty("data") val data: List<Chapter>)

    data class ChapterContent(@JsonProperty("chapter_content") val content: String?)

    data class ChapterResponse(@JsonProperty("chapter") val chapter: ChapterContent?)

    // Originals are multi-MB; use the site's Next.js resizer. Cloudflare caches it per URL and
    // ignores Accept, so our own `src` param keeps a cache entry that is always WebP (no AVIF on old Android).
    private fun cover(url: String?) =
        url?.let { "$mainUrl/_next/image?url=${Uri.encode(it)}&w=384&q=75&src=quicknovel" }

    private val coverHeaders = mapOf("Accept" to "image/webp")

    private suspend fun query(
        page: Int,
        sort: String,
        search: String = "",
        tag: String = ""
    ): List<SearchResponse> =
        app.get(
            "$API/query?series_type=Novel&query_string=${Uri.encode(search)}&tags_ids=%5B$tag%5D" +
                    "&tag_match=all&$sort&status=All&page=$page&perPage=20&adult=false&language=en"
        ).parsed<Page>().data.map { s ->
            newSearchResponse(name = s.title, url = "$mainUrl/series/${s.slug}") {
                posterUrl = cover(s.thumbnail)
                posterHeaders = coverHeaders
            }
        }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val sort = orderBy ?: orderBys.first().second
        return HeadMainPageResponse("$mainUrl/novels", query(page, sort, tag = tag.orEmpty()))
    }

    override suspend fun search(query: String): List<SearchResponse> =
        query(1, orderBys.first().second, query.trim())

    override suspend fun load(url: String): LoadResponse {
        val slug = url.substringAfter("/series/").substringBefore("/")
        val series = app.get("$API/series/$slug").parsed<Series>()
        // paid chapters are left out: the API returns only a paywall for them
        val chapters = app.get("$API/chapters/${series.id}?page=1&perPage=10000&query=&order=asc")
            .parsed<ChapterList>().data.filter { it.price == 0 }.map { c ->
                val name = if (c.title.isNullOrBlank()) c.name else "${c.name}: ${c.title}"
                newChapterData(name = name, url = "$mainUrl/series/$slug/${c.slug}") {
                    dateOfRelease = c.createdAt?.substringBefore("T")
                }
            }
        return newStreamResponse(url = url, name = series.title, data = chapters) {
            posterUrl = cover(series.thumbnail)
            posterHeaders = coverHeaders
            author = series.author
            synopsis = series.description?.let { Jsoup.parse(it).text() }
            tags = series.tags?.map { it.name }
            setStatus(series.status)
            score = Score.from5(series.rating?.takeIf { it > 0 })
        }
    }

    override suspend fun loadHtml(url: String): String? {
        val path = url.substringAfter("/series/")
        return app.get("$API/chapter/$path").parsed<ChapterResponse>().chapter?.content
    }
}
