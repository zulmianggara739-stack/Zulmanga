// ManhwaDesu extension for ZulManga, written by zulmeo.
// Site structure verified 2026-12-31 via public crawl of
// https://manhwadesu.email (WordPress, mdreader theme; the domain sits
// behind Cloudflare, solved in-app through Mihon's WebView interceptor):
//   detail  /komik/<slug>/        chapters /<slug>-chapter-<n>/
//   search  /?s=<query>           genre    /genres/<slug>/
//   list    /komik/ (daftar)      home     / (latest updates)
package id.zulmeo.extension.manhwadesu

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

class ManhwaDesu : HttpSource() {

    override val name = "ManhwaDesu"
    override val lang = "id"
    override val baseUrl = "https://manhwadesu.email"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 11; SM-A125F) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
        )
        add("Referer", "$baseUrl/")
    }

    private fun get(url: String): Request =
        Request.Builder().url(url).headers(headers).build()

    private fun paged(path: String, page: Int): String =
        baseUrl + path + if (page > 1) "page/$page/" else ""

    // Home shows "Pick For You" + newest updates; daftar komik is A-Z.
    override fun popularMangaRequest(page: Int): Request = get(paged("/", page))

    override fun popularMangaParse(response: Response): MangasPage = listParse(response)

    override fun latestUpdatesRequest(page: Int): Request = get(paged("/", page))

    override fun latestUpdatesParse(response: Response): MangasPage = listParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var type: String? = null
        var genres = emptyList<String>()
        filters.forEach { filter ->
            when (filter) {
                is TypeFilter -> type = TYPE_VALUES[filter.state]
                is GenreFilter -> genres = filter.state.filter { it.state }.map { it.slug }
                else -> {}
            }
        }
        return when {
            query.isNotBlank() -> {
                val url = "$baseUrl/".toHttpUrl().newBuilder()
                    .addQueryParameter("s", query)
                    .apply { if (page > 1) addQueryParameter("paged", page.toString()) }
                    .build()
                Request.Builder().url(url).headers(headers).build()
            }
            genres.isNotEmpty() -> get(paged("/genres/${genres[0]}/", page))
            type != null -> get(paged("/genres/$type/", page))
            else -> get(paged("/komik/", page))
        }
    }

    override fun searchMangaParse(response: Response): MangasPage = listParse(response)

    override fun getFilterList(): FilterList = FilterList(TypeFilter(), GenreFilter())

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manhwa", "Manga", "Manhua"),
    )

    private class GenreCheckBox(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreFilter : Filter.Group<GenreCheckBox>(
        "Genre",
        GENRES.map { (name, slug) -> GenreCheckBox(name, slug) },
    )

    // Cards link to /komik/<slug>/ with a thumbs cover nearby. Parse every
    // such link, taking the title from link text or img alt and the cover
    // from the closest uploads image around the link.
    private fun listParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val seen = mutableSetOf<String>()
        val mangas = mutableListOf<SManga>()
        for (match in KOMIK_LINK_REGEX.findAll(html)) {
            val slug = match.groupValues[1]
            if (slug.isBlank() || !seen.add(slug)) continue
            val windowStart = maxOf(0, match.range.first - 600)
            val window = html.substring(windowStart, minOf(html.length, match.range.last + 600))
            val inner = match.groupValues[2]
            val title = clean(inner).ifBlank {
                Regex("""alt="([^"]+)"""").find(inner)?.groupValues?.get(1)?.let { clean(it) }
                    .orEmpty()
            }.ifBlank {
                Regex("""alt="([^"]+)"""").find(window)?.groupValues?.get(1)?.let { clean(it) }
                    .orEmpty()
            }
            if (title.isBlank() || title.length < 2) {
                seen.remove(slug)
                continue
            }
            val cover = COVER_REGEX.findAll(window).firstOrNull()?.groupValues?.get(1)
            mangas.add(
                SManga.create().apply {
                    url = "/komik/$slug/"
                    this.title = title
                    thumbnail_url = cover
                },
            )
        }
        val hasNext = mangas.size >= 10 &&
            (html.contains("Berikutnya") || html.contains("/page/") || html.contains("paged="))
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request = get(baseUrl + manga.url)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        val ogTitle = meta(html, "og:title")
            ?.replace(Regex("""\s*[-|]\s*Manhwadesu.*$""", RegexOption.IGNORE_CASE), "")
        val h1 = Regex("""<h1[^>]*>(.*?)</h1>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)?.let { clean(it) }
        return SManga.create().apply {
            title = h1?.ifBlank { null } ?: ogTitle.orEmpty()
            thumbnail_url = meta(html, "og:image")
                ?: COVER_REGEX.find(html)?.groupValues?.get(1)
            author = Regex("""oleh\s*(?:<[^>]+>)*\s*([^<\n]+)""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)?.let { clean(it) }?.ifBlank { null }
            artist = author
            genre = Regex("""href="[^"]*/genres/([a-z0-9-]+)/"[^>]*>([^<]+)</a>""")
                .findAll(html).map { clean(it.groupValues[2]) }
                .filter { it.isNotBlank() }.distinct()
                .joinToString(", ").ifBlank { null }
            description = meta(html, "og:description") ?: meta(html, "description")
            status = when {
                Regex("""(?i)\bCompleted\b""").containsMatchIn(html) -> SManga.COMPLETED
                Regex("""(?i)\bOngoing\b""").containsMatchIn(html) -> SManga.ONGOING
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = get(baseUrl + manga.url)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        val seen = mutableSetOf<String>()
        val chapters = mutableListOf<SChapter>()
        for (match in CHAPTER_LINK_REGEX.findAll(html)) {
            val path = match.groupValues[1]
            if (!seen.add(path)) continue
            val number = match.groupValues[2].replace(',', '.').toFloatOrNull() ?: continue
            val label = clean(match.groupValues[3])
            chapters.add(
                SChapter.create().apply {
                    url = "/$path/"
                    name = label.substringBefore("Chapter").trim()
                        .ifBlank { "Chapter ${formatNumber(number)}" }
                        .let {
                            if (it.startsWith("Chapter", true)) it
                            else "Chapter ${formatNumber(number)}"
                        }
                    chapter_number = number
                },
            )
        }
        return chapters.sortedByDescending { it.chapter_number }
    }

    override fun pageListRequest(chapter: SChapter): Request = get(baseUrl + chapter.url)

    // Reader images live under wp-content/uploads (not the thumbs folder,
    // not theme/ads assets). Collect them in document order, de-duplicated;
    // also catch escaped URLs inside inline scripts/JSON.
    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string().replace("\\/", "/")
        val urls = PAGE_IMAGE_REGEX.findAll(html)
            .map { it.groupValues[1] }
            .filter { url ->
                !url.contains("/thumbs/") && !url.contains("logo") &&
                    !url.contains("banner") && !url.contains("noimg")
            }
            .distinct()
            .toList()
        return urls.map { Page("", it, null) }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    private fun meta(html: String, property: String): String? =
        Regex(
            """<meta[^>]+(?:property|name)="$property"[^>]+content="([^"]*)"""",
        ).find(html)?.groupValues?.get(1)?.let { clean(it) }?.ifBlank { null }
            ?: Regex(
                """<meta[^>]+content="([^"]*)"[^>]+(?:property|name)="$property"""",
            ).find(html)?.groupValues?.get(1)?.let { clean(it) }?.ifBlank { null }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun clean(text: String): String = text
        .replace(Regex("<[^>]+>"), " ")
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#039;", "'").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    companion object {
        private val KOMIK_LINK_REGEX = Regex(
            """href="(?:https?://[^"/]+)?/komik/([a-z0-9][a-z0-9-]*)/"[^>]*>(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val CHAPTER_LINK_REGEX = Regex(
            """href="(?:https?://[^"/]+)?/([a-z0-9][a-z0-9-]*-chapter-([0-9]+(?:[.,][0-9]+)?))/"[^>]*>(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val COVER_REGEX = Regex(
            """(?:src|data-src|data-lazy-src)="(https://[^"]+/wp-content/uploads/[^"]+\.(?:jpg|jpeg|png|webp))"""",
        )
        private val PAGE_IMAGE_REGEX = Regex(
            """(https://[^"'\s]+/wp-content/uploads/[^"'\s]+\.(?:jpg|jpeg|png|webp))""",
        )
        private val TYPE_VALUES = arrayOf<String?>(null, "manhwa", "manga", "manhua")
        private val GENRES = listOf(
            "Adult" to "adult", "Adventure" to "adventure", "Comedy" to "comedy",
            "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy",
            "Full Color" to "full-color", "Harem" to "harem", "Horror" to "horror",
            "Josei" to "josei", "Manhwa" to "manhwa", "Martial Arts" to "martial-arts",
            "Mature" to "mature", "MILF" to "milf", "Romance" to "romance",
            "School Life" to "school-life", "Seinen" to "seinen", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Supernatural" to "supernatural",
            "Yaoi" to "yaoi", "Yuri" to "yuri",
        )
    }
}
