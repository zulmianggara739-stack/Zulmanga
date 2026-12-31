// Manhwa18 extension for ZulManga, written by zulmeo.
// Site structure verified against https://manhwa18.com on 2026-12-31.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.manhwa18

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.text.SimpleDateFormat
import java.util.Locale

class Manhwa18 : HttpSource() {

    override val name = "Manhwa18"
    override val lang = "en"
    override val baseUrl = "https://manhwa18.com"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        add("Referer", "$baseUrl/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request = listRequest("top", page)

    override fun popularMangaParse(response: Response): MangasPage = listParse(response)

    override fun latestUpdatesRequest(page: Int): Request = listRequest("update", page)

    override fun latestUpdatesParse(response: Response): MangasPage = listParse(response)

    private fun listRequest(sort: String, page: Int): Request {
        val url = "$baseUrl/manga-list".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var sort = "update"
        var status: String? = null
        var genre: String? = null
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = SORT_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                is GenreFilter -> genre = GENRE_VALUES[filter.state]
                else -> {}
            }
        }
        // Genre browsing lives on /genre/<slug>; the text search endpoint
        // ignores genre parameters, so genre only applies without a query.
        val url = if (query.isBlank() && genre != null) {
            "$baseUrl/genre/$genre".toHttpUrl().newBuilder()
                .addQueryParameter("sort", sort)
                .addQueryParameter("page", page.toString())
                .build()
        } else {
            "$baseUrl/tim-kiem".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .apply { if (status != null) addQueryParameter("status", status) }
                .addQueryParameter("sort", sort)
                .addQueryParameter("page", page.toString())
                .build()
        }
        return Request.Builder().url(url).headers(headers).build()
    }

    override fun searchMangaParse(response: Response): MangasPage = listParse(response)

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        GenreFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Latest update", "Most views", "Most liked", "New manga", "A - Z", "Z - A"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("All", "Ongoing", "On hold", "Completed"),
    )

    private class GenreFilter : Filter.Select<String>(
        "Genre (without search text)",
        arrayOf("All") + GENRES.map { it.first }.toTypedArray(),
    )

    private fun listParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val currentPage = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val mangas = html.split("thumb-item-flow").drop(1).mapNotNull { card ->
            val link = SERIES_TITLE_REGEX.find(card) ?: return@mapNotNull null
            SManga.create().apply {
                url = link.groupValues[1]
                title = decodeEntities(link.groupValues[2]).trim()
                thumbnail_url = DATA_BG_REGEX.find(card)?.groupValues?.get(1)
            }
        }.distinctBy { it.url }
        val maxPage = PAGE_LINK_REGEX.findAll(html)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull() ?: currentPage
        return MangasPage(mangas, currentPage < maxPage)
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request =
        Request.Builder().url(baseUrl + manga.url).headers(headers).build()

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        return SManga.create().apply {
            url = response.request.url.encodedPath
            title = SERIES_NAME_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(stripTags(it)).trim() }.orEmpty()
            thumbnail_url = OG_IMAGE_REGEX.find(html)?.groupValues?.get(1)
            author = infoValue(html, "Author")
            genre = GENRE_LINK_REGEX.findAll(html)
                .map { decodeEntities(stripTags(it.groupValues[1])).trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(", ")
                .ifBlank { null }
            description = SUMMARY_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(stripTags(it)).trim() }
                ?.ifBlank { null }
            status = when (infoValue(html, "Status")?.lowercase()) {
                "on going", "ongoing" -> SManga.ONGOING
                "completed", "complete" -> SManga.COMPLETED
                "on hold", "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun infoValue(html: String, label: String): String? =
        Regex(
            """info-name">${Regex.escape(label)}:</span><span class="info-value[^"]*">(.*?)</span>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html)?.groupValues?.get(1)
            ?.let { decodeEntities(stripTags(it)).trim() }
            ?.ifBlank { null }

    override fun chapterListRequest(manga: SManga): Request = mangaDetailsRequest(manga)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        val listStart = html.indexOf("list-chapters")
        val scoped = if (listStart >= 0) html.substring(listStart) else html
        return CHAPTER_REGEX.findAll(scoped).map { match ->
            val name = decodeEntities(match.groupValues[2]).trim()
            SChapter.create().apply {
                url = match.groupValues[1]
                this.name = name
                chapter_number = NUMBER_REGEX.find(name)?.value?.toFloatOrNull() ?: -1f
                date_upload = parseDate(match.groupValues[3])
            }
        }.toList()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request =
        Request.Builder().url(baseUrl + chapter.url).headers(headers).build()

    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string()
        return IMAGE_REGEX.findAll(html)
            .map { it.groupValues[1] }
            .distinct()
            .map { Page("", it, null) }
            .toList()
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun parseDate(value: String): Long {
        val date = DATE_REGEX.find(value)?.value ?: return 0L
        return try {
            SimpleDateFormat("dd/MM/yyyy", Locale.US).parse(date)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun stripTags(html: String): String =
        html.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("[ \\t]+"), " ")

    private fun decodeEntities(text: String): String = text
        .replace("&#039;", "'")
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace(Regex("&#(\\d+);")) { match ->
            match.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: match.value
        }
        .replace("&amp;", "&")

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; vivo 1819) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        private val SORT_VALUES = arrayOf("update", "top", "like", "new", "az", "za")
        private val STATUS_VALUES = arrayOf<String?>(null, "1", "2", "3")
        private val SERIES_TITLE_REGEX = Regex(
            """series-title"><a href="(?:https://manhwa18\.com)?(/manga/[^"]+)" title="([^"]*)"""",
        )
        private val DATA_BG_REGEX = Regex("""data-bg="([^"]+)"""")
        private val PAGE_LINK_REGEX = Regex("""page=(\d+)""")
        private val SERIES_NAME_REGEX = Regex(
            """series-name"><a[^>]*>(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val OG_IMAGE_REGEX = Regex("""property="og:image" content="([^"]+)"""")
        private val GENRE_LINK_REGEX = Regex(
            """<a href="https://manhwa18\.com/genre/[^"]+"><span[^>]*>(.*?)</span></a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val SUMMARY_REGEX = Regex(
            """summary-content">(.*?)</div>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val CHAPTER_REGEX = Regex(
            """<a href="(?:https://manhwa18\.com)?(/manga/[^"]+)" title="([^"]*)"><li>""" +
                """<div class="chapter-name[^"]*">.*?</div>""" +
                """<div class="chapter-time">(.*?)</div>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val IMAGE_REGEX = Regex(
            """<img[^>]+data-src="(https?://[^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""",
            RegexOption.IGNORE_CASE,
        )
        private val NUMBER_REGEX = Regex("""\d+(?:\.\d+)?""")
        private val DATE_REGEX = Regex("""\d{2}/\d{2}/\d{4}""")
        // Genre list from the site navigation, verified live 2026-12-31.
        private val GENRES = listOf(
            "Adult" to "adult",
            "Doujinshi" to "doujinshi",
            "Harem" to "harem",
            "Manga" to "manga",
            "Manhwa" to "manhwa",
            "Mature" to "mature",
            "NTR" to "ntr",
            "Romance" to "romance",
            "Webtoon" to "webtoon",
            "Action" to "action",
            "Comedy" to "comedy",
            "BL" to "bl",
            "Horror" to "horror",
            "Raw" to "raw",
            "Uncensore" to "uncensore",
            "Art" to "art",
            "M18Scan" to "m18scan",
            "Drama" to "drama",
            "Supernatural" to "supernatural",
            "Seinen" to "seinen",
            "Borderline H" to "borderline-h",
            "Full Color" to "full-color",
            "Slice of Life" to "slice-of-life",
            "Smut" to "smut",
            "Uncensored" to "uncensored",
            "Webtoons" to "webtoons",
            "Explicit Sex" to "explicit-sex",
            "Cohabitation" to "cohabitation",
            "Delinquents" to "delinquents",
            "Fetish" to "fetish",
            "Nudity" to "nudity",
            "Sexual Abuse" to "sexual-abuse",
            "Sexual Content" to "sexual-content",
            "Fantasy" to "fantasy",
            "Ghosts" to "ghosts",
            "Historical" to "historical",
            "School Life" to "school-life",
            "Psychological" to "psychological",
            "Incest" to "incest",
            "Japanese Webtoons" to "japanese-webtoons",
            "Coworkers" to "coworkers",
            "Salaryman" to "salaryman",
            "Siblings" to "siblings",
            "Work Life" to "work-life",
            "Gyaru" to "gyaru",
            "Based on Another Work" to "based-on-another-work",
            "Demons" to "demons",
            "Crime" to "crime",
            "Mystery" to "mystery",
            "Reverse Harem" to "reverse-harem",
            "Adventure" to "adventure",
            "Isekai" to "isekai",
            "Magic" to "magic",
            "Thriller" to "thriller",
            "Time Travel" to "time-travel",
            "Reincarnation" to "reincarnation",
            "Sports" to "sports",
            "Medical" to "medical",
            "Sci Fi" to "sci-fi",
            "AI Art" to "ai-art",
            "Animal Characteristics" to "animal-characteristics",
            "Monster Girls" to "monster-girls",
            "Violence" to "violence",
            "Collection of Stories" to "collection-of-stories",
            "Ecchi" to "ecchi",
            "Monsters" to "monsters",
            "Survival" to "survival",
            "Summoned Into Another World" to "summoned-into-another-world",
        )
        private val GENRE_VALUES: Array<String?> =
            arrayOf<String?>(null) + GENRES.map { it.second }.toTypedArray()
    }
}
