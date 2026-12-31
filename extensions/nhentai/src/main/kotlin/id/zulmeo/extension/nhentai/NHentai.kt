// NHentai extension for ZulManga, written from scratch by zulmeo.
// Uses the public nhentai API v2 (https://nhentai.net/api/v2/docs);
// the old /api/galleries/* endpoints now return 403 pointing there.
// API shape verified live against nhentai.net on 2026-12-31.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.nhentai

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
import org.json.JSONObject

class NHentai : HttpSource() {

    override val name = "NHentai"
    override val lang = "en"
    override val baseUrl = "https://nhentai.net"
    override val supportsLatest = true
    override val versionId = 1

    private val apiUrl = "$baseUrl/api/v2"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        // The API docs ask for a descriptive User-Agent.
        add("User-Agent", "ZulManga-NHentai/1.6.1 (zulmeo extension)")
        add("Referer", "$baseUrl/")
        add("Accept", "application/json")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request =
        searchRequest(page, "*", "popular")

    override fun popularMangaParse(response: Response): MangasPage = listParse(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val url = "$apiUrl/galleries".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("per_page", PAGE_SIZE.toString())
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    override fun latestUpdatesParse(response: Response): MangasPage = listParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var sort = "date"
        val parts = mutableListOf<String>()
        if (query.isNotBlank()) parts += query.trim()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = SORT_VALUES[filter.state]
                is LanguageFilter -> LANGUAGE_VALUES[filter.state]?.let {
                    parts += "language:$it"
                }
                is TagFilter -> filter.state.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { parts += "tag:\"$it\"" }
                is ArtistFilter -> filter.state.trim().takeIf { it.isNotEmpty() }
                    ?.let { parts += "artist:\"$it\"" }
                else -> {}
            }
        }
        // A bare gallery id / URL searches that gallery directly.
        val id = galleryId(query)
        val searchQuery = when {
            id != null && parts.size == 1 -> id
            parts.isEmpty() -> "*"
            else -> parts.joinToString(" ")
        }
        return searchRequest(page, searchQuery, sort)
    }

    override fun searchMangaParse(response: Response): MangasPage = listParse(response)

    private fun searchRequest(page: Int, query: String, sort: String): Request {
        val url = "$apiUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    private fun listParse(response: Response): MangasPage {
        val obj = JSONObject(response.body!!.string())
        val result = obj.optJSONArray("result") ?: return MangasPage(emptyList(), false)
        val mangas = (0 until result.length()).map { i ->
            val item = result.getJSONObject(i)
            SManga.create().apply {
                url = "/g/${item.getLong("id")}/"
                title = item.optString("english_title")
                    .ifBlank { item.optString("japanese_title") }
                    .ifBlank { "Gallery ${item.getLong("id")}" }
                thumbnail_url = mediaUrl(THUMB_SERVER, item.optString("thumbnail"))
            }
        }
        val page = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val numPages = obj.optInt("num_pages", page)
        return MangasPage(mangas, page < numPages)
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("Pencarian mendukung sintaks nhentai, mis. artist:nama tag:\"big breasts\" -tag:yaoi"),
        SortFilter(),
        LanguageFilter(),
        TagFilter(),
        ArtistFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Terbaru", "Terpopuler", "Populer minggu ini", "Populer hari ini", "Populer bulan ini"),
    )

    private class LanguageFilter : Filter.Select<String>(
        "Bahasa",
        arrayOf("Semua", "English", "Japanese", "Chinese", "Korean", "Indonesian"),
    )

    private class TagFilter : Filter.Text("Tag (pisahkan dengan koma)")

    private class ArtistFilter : Filter.Text("Artist")

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request = galleryRequest(manga.url)

    override fun mangaDetailsParse(response: Response): SManga {
        val obj = JSONObject(response.body!!.string())
        val titleObj = obj.optJSONObject("title")
        val tags = tagsByType(obj)
        val artists = tags["artist"].orEmpty()
        val groups = tags["group"].orEmpty()
        return SManga.create().apply {
            url = "/g/${obj.getLong("id")}/"
            title = titleObj?.optString("english").orEmpty()
                .ifBlank { titleObj?.optString("pretty").orEmpty() }
                .ifBlank { "Gallery ${obj.getLong("id")}" }
            thumbnail_url = mediaUrl(
                THUMB_SERVER,
                obj.optJSONObject("cover")?.optString("path").orEmpty()
                    .ifBlank { obj.optJSONObject("thumbnail")?.optString("path").orEmpty() },
            )
            artist = artists.joinToString(", ").ifBlank { null }
            author = (groups.ifEmpty { artists }).joinToString(", ").ifBlank { null }
            genre = listOf("tag", "category", "parody", "character", "language")
                .flatMap { tags[it].orEmpty() }
                .distinct()
                .joinToString(", ")
                .ifBlank { null }
            description = buildString {
                titleObj?.optString("pretty")?.takeIf { it.isNotBlank() }
                    ?.let { appendLine(it) }
                fun line(label: String, values: List<String>) {
                    if (values.isNotEmpty()) appendLine("$label: ${values.joinToString(", ")}")
                }
                line("Group", groups)
                line("Artist", artists)
                line("Parody", tags["parody"].orEmpty())
                line("Character", tags["character"].orEmpty())
                line("Language", tags["language"].orEmpty())
                line("Category", tags["category"].orEmpty())
                appendLine("Pages: ${obj.optInt("num_pages")}")
                appendLine("Favorites: ${obj.optInt("num_favorites")}")
                append("Gallery ID: ${obj.getLong("id")}")
            }
            status = SManga.COMPLETED
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = galleryRequest(manga.url)

    override fun chapterListParse(response: Response): List<SChapter> {
        val obj = JSONObject(response.body!!.string())
        val pages = obj.optInt("num_pages")
        return listOf(
            SChapter.create().apply {
                url = "/g/${obj.getLong("id")}/"
                name = if (pages > 0) "Gallery ($pages pages)" else "Gallery"
                chapter_number = 1f
                scanlator = obj.optString("scanlator").ifBlank { null }
                date_upload = obj.optLong("upload_date") * 1000L
            },
        )
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request = galleryRequest(chapter.url)

    override fun pageListParse(response: Response): List<Page> {
        val obj = JSONObject(response.body!!.string())
        val pages = obj.optJSONArray("pages") ?: return emptyList()
        return (0 until pages.length())
            .map { pages.getJSONObject(it) }
            .sortedBy { it.optInt("number") }
            .map { page ->
                Page("", mediaUrl(IMAGE_SERVER, page.optString("path")), null)
            }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun galleryRequest(mangaUrl: String): Request {
        val id = galleryId(mangaUrl) ?: throw IllegalArgumentException("Bad gallery url: $mangaUrl")
        return Request.Builder().url("$apiUrl/galleries/$id").headers(headers).build()
    }

    private fun galleryId(value: String): String? {
        val trimmed = value.trim()
        Regex("""/g/(\d+)""").find(trimmed)?.let { return it.groupValues[1] }
        return trimmed.takeIf { it.matches(Regex("""\d{3,}""")) }
    }

    private fun tagsByType(obj: JSONObject): Map<String, List<String>> {
        val tags = obj.optJSONArray("tags") ?: return emptyMap()
        val byType = mutableMapOf<String, MutableList<String>>()
        for (i in 0 until tags.length()) {
            val tag = tags.getJSONObject(i)
            val type = tag.optString("type")
            val name = tag.optString("name")
            if (type.isNotBlank() && name.isNotBlank()) {
                byType.getOrPut(type) { mutableListOf() } += name
            }
        }
        return byType
    }

    // API paths are relative to a CDN server (see GET /api/v2/cdn:
    // image_servers i1-i4.nhentai.net, thumb_servers t1-t4.nhentai.net).
    private fun mediaUrl(server: String, path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        else -> "$server/${path.trimStart('/')}"
    }

    companion object {
        private const val PAGE_SIZE = 25
        private const val THUMB_SERVER = "https://t1.nhentai.net"
        private const val IMAGE_SERVER = "https://i1.nhentai.net"
        private val SORT_VALUES =
            arrayOf("date", "popular", "popular-week", "popular-today", "popular-month")
        private val LANGUAGE_VALUES =
            arrayOf<String?>(null, "english", "japanese", "chinese", "korean", "indonesian")
    }
}
