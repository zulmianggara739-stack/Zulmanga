// Manga18fx extension for ZulManga, written by zulmeo.
// Site structure verified against https://manga18fx.com on 2026-12-31.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.manga18fx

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

class Manga18fx : HttpSource() {

    override val name = "Manga18fx"
    override val lang = "all"
    override val baseUrl = "https://manga18fx.com"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        add("Referer", "$baseUrl/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request =
        get("$baseUrl/hot-manga?page=$page")

    override fun popularMangaParse(response: Response): MangasPage =
        mangaListParse(response.body!!.string())

    override fun latestUpdatesRequest(page: Int): Request =
        get("$baseUrl/page/$page")

    override fun latestUpdatesParse(response: Response): MangasPage =
        mangaListParse(response.body!!.string())

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var genre: String? = null
        filters.forEach { filter ->
            if (filter is GenreFilter) genre = GENRE_VALUES[filter.state]
        }
        return when {
            query.isNotBlank() -> {
                val url = "$baseUrl/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query)
                    .addQueryParameter("page", page.toString())
                    .build()
                Request.Builder().url(url).headers(headers).build()
            }
            genre == RAW_PATH -> get("$baseUrl$RAW_PATH?page=$page")
            genre != null -> get("$baseUrl/manga-genre/$genre?page=$page")
            else -> latestUpdatesRequest(page)
        }
    }

    override fun searchMangaParse(response: Response): MangasPage =
        mangaListParse(response.body!!.string())

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("Genre applies when the search box is empty"),
        GenreFilter(),
    )

    private class GenreFilter : Filter.Select<String>("Genre", GENRE_NAMES)

    private fun mangaListParse(html: String): MangasPage {
        val mangas = mutableListOf<SManga>()
        val seen = mutableSetOf<String>()
        // List pages use page-item blocks; the latest/home page uses manga-item.
        val chunks = html.split(ITEM_SPLIT)
        for (chunk in chunks) {
            if (!chunk.startsWith("<div class=\"page-item\">") &&
                !chunk.startsWith("<div class=\"manga-item\">")
            ) continue
            val slug = SLUG_REGEX.find(chunk)?.groupValues?.get(1) ?: continue
            if (!seen.add(slug)) continue
            val title = TITLE_REGEX.find(chunk)?.groupValues?.get(1)?.let(::cleanText)
                ?: IMG_ALT_REGEX.find(chunk)?.groupValues?.get(1)?.let(::cleanText)
                ?: continue
            if (title.isBlank()) continue
            mangas += SManga.create().apply {
                url = "/manga/$slug"
                this.title = title
                thumbnail_url = IMG_SRC_REGEX.find(chunk)?.groupValues?.get(1)
                    ?.let(::cleanText)?.ifBlank { null }
            }
        }
        return MangasPage(mangas, html.contains("<li class=\"next\">"))
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request =
        get(baseUrl + manga.url)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        return SManga.create().apply {
            url = OG_URL_REGEX.find(html)?.groupValues?.get(1)
                ?.removePrefix(baseUrl)?.ifBlank { null } ?: ""
            title = H1_REGEX.find(html)?.groupValues?.get(1)?.let(::cleanText) ?: ""
            thumbnail_url = OG_IMAGE_REGEX.find(html)?.groupValues?.get(1)
                ?.let(::cleanText)?.ifBlank { null }
            author = summaryField(html, "Author(s)")
            artist = summaryField(html, "Artist(s)")
            genre = GENRES_REGEX.find(html)?.groupValues?.get(1)
                ?.let { block ->
                    GENRE_LINK_REGEX.findAll(block)
                        .map { cleanText(it.groupValues[1]) }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(", ")
                        .ifBlank { null }
                }
            description = SUMMARY_REGEX.find(html)?.groupValues?.get(1)
                ?.let(::cleanText)?.ifBlank { null }
            status = when (summaryField(html, "Status")?.lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed", "complete" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                "canceled", "cancelled" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = mangaDetailsRequest(manga)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        return CHAPTER_REGEX.findAll(html).map { match ->
            val chapterName = cleanText(match.groupValues[2])
            SChapter.create().apply {
                url = match.groupValues[1]
                name = chapterName
                chapter_number = NUMBER_REGEX.find(chapterName)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                date_upload = parseDate(cleanText(match.groupValues[3]))
            }
        }.toList()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request =
        get(baseUrl + chapter.url)

    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string()
        return PAGE_REGEX.findAll(html)
            .map { Page("", cleanText(it.groupValues[1]), null) }
            .toList()
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun get(url: String): Request =
        Request.Builder().url(url).headers(headers).build()

    private fun summaryField(html: String, label: String): String? {
        val regex = Regex(
            Regex.escape(label) +
                """\s*</h5>.*?<div class="summary-content"[^>]*>(.*?)</div>\s*</div>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        return regex.find(html)?.groupValues?.get(1)
            ?.let(::cleanText)?.ifBlank { null }
    }

    private fun parseDate(value: String): Long {
        // Site shows dates like "26 Nov 26".
        return try {
            SimpleDateFormat("dd MMM yy", Locale.US).parse(value)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun cleanText(raw: String): String = raw
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        private const val RAW_PATH = "/manhwa-raw"

        // Genre/category slugs from the site navigation, verified live 2026-12-31.
        private val GENRE_NAMES = arrayOf(
            "All", "Manhwa", "Manhua", "Manhwa Raw", "Uncensored Manhwa",
            "Adult", "Action", "Adventure", "Comedy", "Drama", "Ecchi",
            "Fantasy", "Harem", "Isekai", "Mature", "Mystery", "Psychological",
            "Reincarnation", "Romance", "School Life", "Seinen", "Shoujo",
            "Shounen", "Slice of Life", "Supernatural", "Thriller", "Tragedy",
        )
        private val GENRE_VALUES = arrayOf<String?>(
            null, "manhwa", "manhua", RAW_PATH, "uncensored-manhwa",
            "adult", "action", "adventure", "comedy", "drama", "ecchi",
            "fantasy", "harem", "isekai", "mature", "mystery", "psychological",
            "reincarnation", "romance", "school-life", "seinen", "shoujo",
            "shounen", "slice-of-life", "supernatural", "thriller", "tragedy",
        )

        private val ITEM_SPLIT =
            Regex("""(?=<div class="(?:page-item|manga-item)">)""")
        private val SLUG_REGEX = Regex("""href="/(?:manga|webtoon)/([a-z0-9-]+)"""")
        private val TITLE_REGEX =
            Regex("""(?s)<h3[^>]*>\s*<a[^>]*>(.*?)</a>""")
        private val IMG_SRC_REGEX = Regex("""<img[^>]+src="([^"]+)"""")
        private val IMG_ALT_REGEX = Regex("""<img[^>]+alt="([^"]*)"""")
        private val H1_REGEX = Regex("""(?s)<h1[^>]*>(.*?)</h1>""")
        private val OG_URL_REGEX =
            Regex("""property="og:url" content="([^"]+)"""")
        private val OG_IMAGE_REGEX =
            Regex("""property="og:image" content="([^"]+)"""")
        private val GENRES_REGEX =
            Regex("""(?s)genres-content">(.*?)</div>""")
        private val GENRE_LINK_REGEX =
            Regex("""manga-genre/[a-z0-9-]+"[^>]*>([^<]+)</a>""")
        private val SUMMARY_REGEX =
            Regex("""(?s)<div class="dsct">(.*?)</div>""")
        private val CHAPTER_REGEX = Regex(
            """<li class="a-h">\s*<a class="chapter-name[^"]*" href="([^"]+)"[^>]*>([^<]+)</a>""" +
                """\s*<span class="chapter-time[^"]*"[^>]*>([^<]+)</span>""",
        )
        private val PAGE_REGEX =
            Regex("""<img class="loading p\d+" data-src="([^"]+)"""")
        private val NUMBER_REGEX = Regex("""([0-9]+(?:\.[0-9]+)?)""")
    }
}
