// Hentai20.ink extension for ZulManga, written by zulmeo.
// Site structure verified against https://www.hentai20.ink on 2026-12-31.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.hentai20ink

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.text.SimpleDateFormat
import java.util.Locale

class Hentai20ink : HttpSource() {

    override val name = "Hentai20.ink"
    override val lang = "en"
    override val baseUrl = "https://www.hentai20.ink"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        add("Referer", "$baseUrl/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request = listRequest(page, "views")

    override fun popularMangaParse(response: Response): MangasPage = listParse(response)

    override fun latestUpdatesRequest(page: Int): Request = listRequest(page, "latest")

    override fun latestUpdatesParse(response: Response): MangasPage = listParse(response)

    private fun listRequest(page: Int, orderBy: String): Request {
        val path = if (page > 1) "/manga/page/$page/" else "/manga/"
        val url = "$baseUrl$path".toHttpUrl().newBuilder()
            .addQueryParameter("m_orderby", orderBy)
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var sort = "latest"
        var status: String? = null
        var genreOp = ""
        var genres = emptyList<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = SORT_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                is GenreOpFilter -> genreOp = if (filter.state == 1) "1" else ""
                is GenreFilter -> genres = filter.state.filter { it.state }.map { it.slug }
                else -> {}
            }
        }
        if (query.isBlank() && genres.isEmpty() && status == null) {
            return listRequest(page, sort)
        }
        val path = if (page > 1) "/page/$page/" else "/"
        val url = "$baseUrl$path".toHttpUrl().newBuilder()
            .addQueryParameter("s", query)
            .addQueryParameter("post_type", "wp-manga")
            .apply {
                genres.forEach { addQueryParameter("genre[]", it) }
                if (genres.isNotEmpty()) addQueryParameter("op", genreOp)
                if (status != null) addQueryParameter("status[]", status)
            }
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    override fun searchMangaParse(response: Response): MangasPage = listParse(response)

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("Sort applies when browsing without a search query or genre/status filter"),
        SortFilter(),
        StatusFilter(),
        GenreOpFilter(),
        GenreFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "Sort by",
        arrayOf("Latest update", "Most views", "Rating", "New", "A-Z"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("All", "OnGoing", "Completed", "Canceled", "On Hold", "Upcoming"),
    )

    private class GenreOpFilter : Filter.Select<String>(
        "Genre match",
        arrayOf("Any selected genre", "All selected genres"),
    )

    private class GenreCheckBox(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreFilter : Filter.Group<GenreCheckBox>(
        "Genres",
        GENRES.map { (name, slug) -> GenreCheckBox(name, slug) },
    )

    private fun listParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val mangas = mutableListOf<SManga>()
        val seen = mutableSetOf<String>()
        TITLE_REGEX.findAll(html).forEach { match ->
            val href = match.groupValues[1]
            val title = cleanText(match.groupValues[2])
            val path = toPath(href)
            if (title.isBlank() || !seen.add(path)) return@forEach
            // The cover <img> sits just before the title link in both the
            // browse grid and the search-result layout.
            val windowStart = maxOf(0, match.range.first - 2500)
            val window = html.substring(windowStart, match.range.first)
            val thumb = DATA_SRC_REGEX.findAll(window).lastOrNull()?.groupValues?.get(1)?.trim()
            mangas.add(SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = thumb?.let { absolute(it) }
            })
        }
        val hasNext = html.contains("nextpostslink")
        return MangasPage(mangas, hasNext)
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request =
        Request.Builder().url(baseUrl + manga.url).headers(headers).build()

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        val path = toPath(response.request.url.toString())
        return SManga.create().apply {
            url = path
            title = TITLE_H1_REGEX.find(html)?.groupValues?.get(1)?.let { cleanText(it) }
                ?: path.trim('/').substringAfterLast('/')
            thumbnail_url = SUMMARY_IMAGE_REGEX.find(html)?.groupValues?.get(1)?.trim()
                ?.let { absolute(it) }
            author = infoLinks(html, "Author(s)")
            artist = infoLinks(html, "Artist(s)")
            genre = infoLinks(html, "Genre(s)")
            description = DESCRIPTION_REGEX.find(html)?.groupValues?.get(1)
                ?.let { cleanText(it) }?.ifBlank { null }
            status = when (infoText(html, "Status")?.lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed", "complete" -> SManga.COMPLETED
                "canceled", "cancelled" -> SManga.CANCELLED
                "on hold", "on-hold" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        Request.Builder()
            .url(baseUrl + manga.url.trimEnd('/') + "/ajax/chapters/")
            .headers(headers)
            .post(FormBody.Builder().build())
            .build()

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        return CHAPTER_REGEX.findAll(html).map { match ->
            val name = cleanText(match.groupValues[2])
            SChapter.create().apply {
                url = toPath(match.groupValues[1])
                this.name = name.ifBlank { "Chapter" }
                chapter_number = NUMBER_REGEX.find(name)?.groupValues?.get(1)
                    ?.toFloatOrNull() ?: -1f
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
        return PAGE_IMAGE_REGEX.findAll(html).map { match ->
            Page("", absolute(match.groupValues[1].trim()), null)
        }.toList()
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    // region Helpers

    private fun infoBlock(html: String, label: String): String? {
        val regex = Regex(
            """<h5>\s*${Regex.escape(label)}\s*</h5>\s*</div>\s*<div class="summary-content">(.*?)</div>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        return regex.find(html)?.groupValues?.get(1)
    }

    private fun infoLinks(html: String, label: String): String? {
        val block = infoBlock(html, label) ?: return null
        val links = LINK_TEXT_REGEX.findAll(block)
            .map { cleanText(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .toList()
        return links.joinToString(", ").ifBlank { cleanText(block).ifBlank { null } }
    }

    private fun infoText(html: String, label: String): String? =
        infoBlock(html, label)?.let { cleanText(it) }?.ifBlank { null }

    private fun toPath(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
            .removePrefix(baseUrl)
            .removePrefix("https://hentai20.ink")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absolute(url: String): String = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    private fun cleanText(html: String): String = html
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</p>"), "\n\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ")
        .replace("&#8217;", "'")
        .replace("&rsquo;", "'")
        .replace("&#8216;", "'")
        .replace("&lsquo;", "'")
        .replace("&#8220;", "\"")
        .replace("&ldquo;", "\"")
        .replace("&#8221;", "\"")
        .replace("&rdquo;", "\"")
        .replace("&hellip;", "...")
        .replace("&mdash;", "-")
        .replace("&ndash;", "-")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    private fun parseDate(value: String): Long {
        val text = cleanText(value)
        if (text.isBlank()) return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                return SimpleDateFormat(pattern, Locale.US).parse(text)?.time ?: continue
            } catch (_: Exception) {
                // try next pattern; relative dates ("1 hour ago") stay 0
            }
        }
        return 0L
    }

    // endregion

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; SM-A515F) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        private val SORT_VALUES = arrayOf("latest", "views", "rating", "new-manga", "alphabet")
        private val STATUS_VALUES = arrayOf<String?>(
            null, "on-going", "end", "canceled", "on-hold", "upcoming",
        )
        private val DATE_PATTERNS = arrayOf("MMM dd, yyyy", "MMMM dd, yyyy", "yyyy-MM-dd")
        private val TITLE_REGEX = Regex(
            """<h3 class="h[45]">\s*<a href="([^"]+)"[^>]*>(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val DATA_SRC_REGEX = Regex("""data-src="([^"]+)"""")
        private val TITLE_H1_REGEX = Regex(
            """<div class="post-title">.*?<h1>(.*?)</h1>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val SUMMARY_IMAGE_REGEX = Regex(
            """<div class="summary_image">.*?<img[^>]+data-src="([^"]+)"""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val DESCRIPTION_REGEX = Regex(
            """<div class="description-summary">\s*<div class="summary__content[^"]*">(.*?)</div>\s*<!--""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val CHAPTER_REGEX = Regex(
            """<li class="wp-manga-chapter[^"]*">\s*<a href="([^"]+)">(.*?)</a>\s*<span class="chapter-release-date">(.*?)</span>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val PAGE_IMAGE_REGEX = Regex(
            """<img[^>]+data-src="([^"]+)"[^>]+class="[^"]*wp-manga-chapter-img""",
        )
        private val LINK_TEXT_REGEX = Regex("""<a[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        private val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        // Genre list from the site's advanced-search form, verified live 2026-12-31.
        private val GENRES = listOf(
            "Action" to "action",
            "Adult" to "adult",
            "Adventure" to "adventure",
            "Comedy" to "comedy",
            "Cooking" to "cooking",
            "Crime" to "crime",
            "Drama" to "drama",
            "Ecchi" to "ecchi",
            "Fantasy" to "fantasy",
            "Gender Bender" to "gender-bender",
            "Harem" to "harem",
            "Hentai" to "hentai",
            "Historical" to "historical",
            "Horror" to "horror",
            "Isekai" to "isekai",
            "Josei" to "josei",
            "Magic" to "magic",
            "Manhua" to "manhua",
            "Manhwa" to "manhwa",
            "Martial Arts" to "martial-arts",
            "Mature" to "mature",
            "Mystery" to "mystery",
            "Psychological" to "psychological",
            "Revenge" to "revenge",
            "Romance" to "romance",
            "School Life" to "school-life",
            "Seinen" to "seinen",
            "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life",
            "Smut" to "smut",
            "Sports" to "sports",
            "Supernatural" to "supernatural",
            "Thriller" to "thriller",
            "Uncensored" to "uncensored",
            "Villainess" to "villainess",
            "Webtoon" to "webtoon",
            "Webtoons" to "webtoons",
        )
    }
}
