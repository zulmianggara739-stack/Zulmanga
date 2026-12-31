// Manhwa18.cc extension for ZulManga, written by zulmeo from scratch.
// Site structure verified against https://manhwa18.cc on 2026-12-31:
//   list    /webtoons/<page>?orderby=trending|latest|rating|alphabet (24/page)
//   genre   /webtoon-genre/<slug>/<page>   completed /completed/<page>
//   search  /search?q=<query>&page=<page>
//   detail  /webtoon/<slug>                chapter /webtoon/<slug>/chapter-<n>
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.manhwa18cc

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

class Manhwa18cc : HttpSource() {

    override val name = "Manhwa18.cc"
    override val lang = "en"
    override val baseUrl = "https://manhwa18.cc"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        add("Referer", "$baseUrl/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request =
        request("$baseUrl/webtoons/$page?orderby=trending")

    override fun popularMangaParse(response: Response): MangasPage = mangaListParse(response)

    override fun latestUpdatesRequest(page: Int): Request =
        request("$baseUrl/webtoons/$page?orderby=latest")

    override fun latestUpdatesParse(response: Response): MangasPage = mangaListParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        if (query.isNotBlank()) {
            val url = "$baseUrl/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("page", page.toString())
                .build()
            return Request.Builder().url(url).headers(headers).build()
        }
        var order = "latest"
        var genre: String? = null
        var completedOnly = false
        filters.forEach { filter ->
            when (filter) {
                is OrderFilter -> order = ORDER_VALUES[filter.state]
                is GenreFilter -> genre = GENRE_VALUES[filter.state]
                is CompletedFilter -> completedOnly = filter.state
                else -> {}
            }
        }
        val url = when {
            genre != null -> "$baseUrl/webtoon-genre/$genre/$page"
            completedOnly -> "$baseUrl/completed/$page"
            else -> "$baseUrl/webtoons/$page?orderby=$order"
        }
        return request(url)
    }

    override fun searchMangaParse(response: Response): MangasPage = mangaListParse(response)

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("Genre / Completed override the sort order"),
        OrderFilter(),
        GenreFilter(),
        CompletedFilter(),
    )

    private class OrderFilter : Filter.Select<String>(
        "Sort by",
        arrayOf("Latest", "Trending", "Rating", "A-Z"),
    )

    private class GenreFilter : Filter.Select<String>(
        "Genre",
        arrayOf("All") + GENRES.map { it.first }.toTypedArray(),
    )

    private class CompletedFilter : Filter.CheckBox("Completed only")

    private fun mangaListParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val mangas = ITEM_REGEX.findAll(html).map { match ->
            SManga.create().apply {
                url = match.groupValues[1]
                title = decodeHtml(match.groupValues[2])
                thumbnail_url = match.groupValues[3].ifBlank { null }
            }
        }.distinctBy { it.url }.toList()
        val hasNextPage = NEXT_REGEX.containsMatchIn(html)
        return MangasPage(mangas, hasNextPage)
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request = request(baseUrl + manga.url)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        val path = response.request.url.encodedPath
        return SManga.create().apply {
            url = path
            title = TITLE_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeHtml(stripTags(it)).trim().replace(Regex("^18\\+\\s*"), "").trim() }
                ?: path.substringAfterLast('/')
            thumbnail_url = OG_IMAGE_REGEX.find(html)?.groupValues?.get(1)
            author = summaryField(html, "Author\\(s\\)")
            artist = summaryField(html, "Artist\\(s\\)")
            genre = summaryField(html, "Genre\\(s\\)")
            description = DESCRIPTION_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeHtml(stripTags(it)).trim() }?.ifBlank { null }
            status = when (summaryField(html, "Status")?.lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed", "complete" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = mangaDetailsRequest(manga)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        val slugPath = response.request.url.encodedPath.trimEnd('/')
        return CHAPTER_REGEX.findAll(html)
            .filter { it.groupValues[1].startsWith("$slugPath/chapter-") }
            .map { match ->
                val chapterUrl = match.groupValues[1]
                val numberText = chapterUrl.substringAfterLast("chapter-")
                SChapter.create().apply {
                    url = chapterUrl
                    name = decodeHtml(stripTags(match.groupValues[2])).trim()
                        .ifBlank { "Chapter $numberText" }
                    chapter_number = numberText.replace('-', '.').toFloatOrNull() ?: -1f
                    date_upload = parseDate(match.groupValues[3])
                }
            }
            .distinctBy { it.url }
            .toList()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request = request(baseUrl + chapter.url)

    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string()
        return PAGE_IMAGE_REGEX.findAll(html)
            .map { it.groupValues[1] }
            .distinct()
            .map { Page("", it, null) }
            .toList()
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun request(url: String): Request =
        Request.Builder().url(url).headers(headers).build()

    private fun summaryField(html: String, label: String): String? {
        val regex = Regex(
            """<h5>\s*$label\s*</h5>\s*</div>\s*<div class="summary-content"[^>]*>(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val raw = regex.find(html)?.groupValues?.get(1) ?: return null
        // Genre values are separate links; join them with commas.
        val links = LINK_TEXT_REGEX.findAll(raw)
            .map { decodeHtml(stripTags(it.groupValues[1])).trim() }
            .filter { it.isNotBlank() }
            .toList()
        val value = if (links.isNotEmpty()) {
            links.joinToString(", ")
        } else {
            decodeHtml(stripTags(raw)).trim()
        }
        return value.ifBlank { null }
    }

    private fun parseDate(value: String): Long {
        val text = value.trim()
        if (text.isBlank()) return 0L
        return try {
            SimpleDateFormat("dd MMM yyyy", Locale.US).parse(text)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun stripTags(html: String): String =
        html.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("[ \\t]+"), " ")

    private fun decodeHtml(text: String): String = text
        .replace("&ldquo;", "\"").replace("&rdquo;", "\"")
        .replace("&lsquo;", "'").replace("&rsquo;", "'")
        .replace("&hellip;", "...").replace("&mdash;", "-").replace("&ndash;", "-")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
        .replace("&amp;", "&")

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val ORDER_VALUES = arrayOf("latest", "trending", "rating", "alphabet")

        // Genre menu from the site header, verified live 2026-12-31.
        private val GENRES = listOf(
            "Adult" to "adult", "Ecchi" to "ecchi", "Mature" to "mature",
            "Romance" to "romance", "Drama" to "drama", "Seinen" to "seinen",
            "Yaoi" to "yaoi", "Action" to "action", "Fantasy" to "fantasy",
            "Shounen" to "shounen", "Supernatural" to "supernatural",
            "School Life" to "school-life", "Horror" to "horror",
            "Thriller" to "thriller", "Isekai" to "isekai", "Comedy" to "comedy",
            "Harem" to "harem", "Smut" to "smut", "Sports" to "sports",
            "Adventure" to "adventure", "Historical" to "historical",
            "Martial Arts" to "martial-arts", "Psychological" to "psychological",
            "Slice of Life" to "slice-of-life", "Hentai" to "hentai",
            "Shoujo" to "shoujo", "Sci-Fi" to "sci-fi",
            "Gender Bender" to "gender-bender", "Yuri" to "yuri",
            "Mecha" to "mecha", "Tragedy" to "tragedy", "Mystery" to "mystery",
            "GL" to "gl", "Josei" to "josei", "BL" to "bl", "Comics" to "comics",
            "NTR" to "ntr", "Doujinshi" to "doujinshi", "Magic" to "magic",
            "Family" to "family",
        )
        private val GENRE_VALUES: Array<String?> =
            arrayOf<String?>(null) + GENRES.map { it.second }.toTypedArray()

        private val ITEM_REGEX = Regex(
            """class="manga-item">.*?href="(/webtoon/[^"/]+)" title="([^"]*)".*?<img[^>]+(?:data-src|src)="([^"]+)"""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val NEXT_REGEX = Regex("""<li class="next"><a href="""")
        private val TITLE_REGEX = Regex(
            """<h1[^>]*>(.*?)</h1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val OG_IMAGE_REGEX = Regex(
            """<meta property="og:image" content="([^"]+)"""",
        )
        private val DESCRIPTION_REGEX = Regex(
            """class="panel-story-description">.*?<div class="dsct">(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val LINK_TEXT_REGEX = Regex(
            """<a[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val CHAPTER_REGEX = Regex(
            """<a class="chapter-name[^"]*" href="(/webtoon/[^"]+)"[^>]*>(.*?)</a>(?:\s*<span class="chapter-time[^"]*"[^>]*>([^<]*)</span>)?""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val PAGE_IMAGE_REGEX = Regex(
            """<img class="loading[^"]*" data-src="([^"]+)"""",
        )
    }
}
