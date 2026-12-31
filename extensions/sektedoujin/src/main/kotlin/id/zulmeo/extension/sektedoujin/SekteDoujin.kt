// Sekte Doujin extension for ZulManga, written by zulmeo.
// Site API structure verified against https://sektedoujin.cc on 2026-12-31.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.sektedoujin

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
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class SekteDoujin : HttpSource() {

    override val name = "Sekte Doujin"
    override val lang = "id"
    override val baseUrl = "https://sektedoujin.cc"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        add("Referer", "$baseUrl/")
    }

    // region Browse

    // The site has no paginated popular endpoint; its homepage bootstrap
    // carries the popular ranking (popularSidebar.all + popularToday).
    override fun popularMangaRequest(page: Int): Request =
        Request.Builder().url("$baseUrl/api/bootstrap").headers(headers).build()

    override fun popularMangaParse(response: Response): MangasPage {
        val root = JSONObject(response.body!!.string())
        val mangas = mutableListOf<SManga>()
        val seen = mutableSetOf<String>()
        val sidebar = root.optJSONObject("popularSidebar")?.optJSONArray("all")
        val today = root.optJSONArray("popularToday")
        for (array in listOfNotNull(sidebar, today)) {
            for (i in 0 until array.length()) {
                val item = mangaFromJson(array.getJSONObject(i))
                if (seen.add(item.url)) mangas.add(item)
            }
        }
        return MangasPage(mangas, false)
    }

    override fun latestUpdatesRequest(page: Int): Request = latestRequest(page)

    override fun latestUpdatesParse(response: Response): MangasPage = latestParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var genre: String? = null
        var type: String? = null
        var status: String? = null
        filters.forEach { filter ->
            when (filter) {
                is GenreFilter -> genre = GENRE_VALUES[filter.state]
                is TypeFilter -> type = TYPE_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                else -> {}
            }
        }
        return latestRequest(
            page = page,
            query = query.ifBlank { null },
            genre = genre,
            type = type,
            status = status,
        )
    }

    override fun searchMangaParse(response: Response): MangasPage = latestParse(response)

    override fun getFilterList(): FilterList = FilterList(
        GenreFilter(),
        TypeFilter(),
        StatusFilter(),
    )

    private class GenreFilter : Filter.Select<String>(
        "Genre",
        arrayOf("Semua") + GENRE_VALUES.filterNotNull().toTypedArray(),
    )

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manhwa", "Manga", "Manhua", "Doujinshi"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    )

    private fun latestRequest(
        page: Int,
        query: String? = null,
        genre: String? = null,
        type: String? = null,
        status: String? = null,
    ): Request {
        val url = "$baseUrl/api/latest".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .apply {
                if (query != null) addQueryParameter("q", query)
                if (genre != null) addQueryParameter("genre", genre)
                if (type != null) addQueryParameter("type", type)
                if (status != null) addQueryParameter("status", status)
            }
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    private fun latestParse(response: Response): MangasPage {
        val root = JSONObject(response.body!!.string())
        val items = root.optJSONArray("items") ?: JSONArray()
        val mangas = (0 until items.length()).map { mangaFromJson(items.getJSONObject(it)) }
        val page = root.optInt("page", 1)
        val totalPages = root.optInt("totalPages", page)
        return MangasPage(mangas, page < totalPages)
    }

    private fun mangaFromJson(obj: JSONObject): SManga = SManga.create().apply {
        url = "/manga/${obj.getString("slug")}"
        title = obj.getString("title")
        thumbnail_url = obj.optString("cover_image").ifBlank { null }?.let { absolute(it) }
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request = seriesRequest(manga.url)

    override fun mangaDetailsParse(response: Response): SManga {
        val series = JSONObject(response.body!!.string()).getJSONObject("series")
        return SManga.create().apply {
            url = "/manga/${series.getString("slug")}"
            title = series.getString("title")
            thumbnail_url = series.optString("cover_image").ifBlank { null }
                ?.let { absolute(it) }
            author = series.optString("author").ifBlank { null }
            artist = series.optString("artist").ifBlank { null }
            description = series.optString("synopsis").ifBlank { null }
            genre = series.optString("genres")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(", ")
                .ifBlank { null }
            status = when (series.optString("status").lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed", "complete" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = seriesRequest(manga.url)

    override fun chapterListParse(response: Response): List<SChapter> {
        val root = JSONObject(response.body!!.string())
        val slug = root.getJSONObject("series").getString("slug")
        val chapters = root.optJSONArray("chapters") ?: return emptyList()
        return (0 until chapters.length()).map { i ->
            val chapter = chapters.getJSONObject(i)
            val number = chapter.optString("chapter_number")
            SChapter.create().apply {
                url = "/read/$slug/chapter-$number"
                name = chapter.optString("title").ifBlank { "Chapter $number" }
                chapter_number = number.toFloatOrNull() ?: -1f
                date_upload = parseDate(chapter.optString("published_at"))
            }
        }
    }

    private fun seriesRequest(mangaUrl: String): Request {
        val slug = mangaUrl.trim('/').substringAfterLast('/')
        return Request.Builder().url("$baseUrl/api/series/$slug").headers(headers).build()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request {
        // Chapter url is /read/<slug>/chapter-<number>; the API wants
        // /api/read/<slug>/<number>.
        val parts = chapter.url.trim('/').split("/")
        val slug = parts.getOrNull(1).orEmpty()
        val number = parts.getOrNull(2).orEmpty().removePrefix("chapter-")
        return Request.Builder()
            .url("$baseUrl/api/read/$slug/$number")
            .headers(headers)
            .build()
    }

    override fun pageListParse(response: Response): List<Page> {
        val images = JSONObject(response.body!!.string())
            .optJSONObject("chapter")
            ?.optJSONArray("images")
            ?: return emptyList()
        return (0 until images.length()).map { i ->
            Page("", absolute(images.getString(i)), null)
        }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun absolute(url: String): String = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    private fun parseDate(value: String): Long {
        if (value.isBlank()) return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                return SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(value)?.time ?: continue
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    companion object {
        private const val PAGE_SIZE = 24
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; SM-A515F) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        private val DATE_PATTERNS = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
        )
        private val TYPE_VALUES = arrayOf<String?>(
            null, "Manhwa", "Manga", "Manhua", "Doujinshi",
        )
        private val STATUS_VALUES = arrayOf<String?>(
            null, "Ongoing", "Completed", "Hiatus",
        )
        // Most-used genres from GET /api/bootstrap, verified live 2026-12-31.
        // The site's genre parameter takes a single genre name.
        private val GENRE_VALUES = arrayOf<String?>(
            null,
            "Adult", "Romance", "Mature", "MILF", "Drama", "Femdom", "Nakadashi",
            "Cheating", "Big Breasts", "Comedy", "Seinen", "Netorare", "Manhwa",
            "Harem", "Rape", "Parody", "Ahegao", "Virgin", "Mantap", "Vanilla",
            "Shotacon", "Incest", "Blowjob", "School Girl", "Fantasy", "Threesome",
            "Busty", "Sole Female", "Ecchi", "Full Color", "Sole Male", "Smut",
            "Big Ass", "School Life", "Action", "Creampie", "Big Areolae",
            "Pregnant", "Blackmail", "Pubic hair", "Booty", "Huge boobs",
            "Squirting", "Slice of Life", "Big Dick", "hairy", "HouseWife",
            "Adventure", "Huge breasts", "Group", "Impregnation", "Dilf",
            "Shounen", "Uncensored", "Beauty Mark", "Supernatural", "Glasses",
            "Anal", "Lingerie", "Isekai",
        )
    }
}
