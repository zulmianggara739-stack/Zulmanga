// Komikindo extension for ZulManga, written by zulmeo.
// Site structure verified against https://komikindo.to on 2026-12-31.
// Chapter lists and reader pages live on the site's alternate domain
// s1.komikindo.ceo, which the main site itself links to.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.komikindo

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

class Komikindo : HttpSource() {

    override val name = "Komikindo"
    override val lang = "id"
    override val baseUrl = "https://komikindo.to"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        // Reader page images reject a komikindo.to referer (403) but accept
        // the alternate domain; covers and lists accept it too.
        add("Referer", "$ALT_BASE_URL/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request =
        listRequest(page, sort = "harian")

    override fun popularMangaParse(response: Response): MangasPage =
        mangaListParse(response.body!!.string())

    override fun latestUpdatesRequest(page: Int): Request =
        if (page <= 1) get("$baseUrl/komik-terbaru/")
        else get("$baseUrl/komik-terbaru/page/$page/")

    override fun latestUpdatesParse(response: Response): MangasPage =
        mangaListParse(response.body!!.string())

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var type = "komik"
        var status: String? = null
        var sort = "baru"
        var genre: String? = null
        filters.forEach { filter ->
            when (filter) {
                is TypeFilter -> type = TYPE_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                is SortFilter -> sort = SORT_VALUES[filter.state]
                is GenreFilter -> genre = GENRE_VALUES[filter.state]
                else -> {}
            }
        }
        return listRequest(
            page = page,
            type = type,
            query = query.ifBlank { null },
            status = status,
            sort = sort,
            genre = genre,
        )
    }

    override fun searchMangaParse(response: Response): MangasPage =
        mangaListParse(response.body!!.string())

    override fun getFilterList(): FilterList = FilterList(
        TypeFilter(),
        StatusFilter(),
        SortFilter(),
        GenreFilter(),
    )

    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES)
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES)
    private class SortFilter : Filter.Select<String>("Urutkan", SORT_NAMES)
    private class GenreFilter : Filter.Select<String>("Genre", GENRE_NAMES)

    private fun listRequest(
        page: Int,
        type: String = "komik",
        query: String? = null,
        status: String? = null,
        sort: String? = null,
        genre: String? = null,
    ): Request {
        val url = "$baseUrl/$type/".toHttpUrl().newBuilder()
            .apply {
                if (query != null) addQueryParameter("s", query)
                if (genre != null) addQueryParameter("genre", genre)
                if (status != null) addQueryParameter("status", status)
                if (sort != null) addQueryParameter("urut", sort)
            }
            .addQueryParameter("hal", page.toString())
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    private fun mangaListParse(html: String): MangasPage {
        val mangas = CARD_REGEX.findAll(html).mapNotNull { match ->
            val body = match.groupValues[2]
            val title = CARD_TITLE_REGEX.find(body)?.groupValues?.get(1)
                ?.let(::cleanText)?.ifBlank { null } ?: return@mapNotNull null
            SManga.create().apply {
                url = match.groupValues[1]
                this.title = title
                thumbnail_url = IMG_SRC_REGEX.find(body)?.groupValues?.get(1)
                    ?.let(::absoluteUrl)
                    ?.takeUnless { it.contains("belum-ada-gambar") }
            }
        }.toList()
        return MangasPage(mangas, html.contains("rel=\"next\""))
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
            // Detail pages title the series "Komik <title>".
            title = H1_REGEX.find(html)?.groupValues?.get(1)?.let(::cleanText)
                ?.removePrefix("Komik ") ?: ""
            thumbnail_url = OG_IMAGE_REGEX.find(html)?.groupValues?.get(1)
                ?.let(::cleanText)?.ifBlank { null }
                ?.takeUnless { it.contains("belum-ada-gambar") }
            author = infoField(html, "Penulis")
            artist = infoField(html, "Ilustrator")
            genre = factField(html, "Genre")
            description = SYNOPSIS_REGEX.find(html)?.groupValues?.get(1)
                ?.let(::cleanText)?.ifBlank { null }
            status = when (factField(html, "Status")?.lowercase()) {
                "ongoing", "berjalan" -> SManga.ONGOING
                "completed", "tamat" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    // The main site has no chapter list; it links to the alternate domain,
    // which redirects /komik/<slug>/ to its numeric series page.
    override fun chapterListRequest(manga: SManga): Request =
        get(ALT_BASE_URL + manga.url)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        return CHAPTER_REGEX.findAll(html).map { match ->
            val chapterName = cleanText(match.groupValues[2])
            SChapter.create().apply {
                url = match.groupValues[1]
                name = chapterName
                chapter_number = NUMBER_REGEX.find(chapterName)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                date_upload = parseRelativeDate(cleanText(match.groupValues[3]))
            }
        }.toList()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request =
        get(ALT_BASE_URL + chapter.url)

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

    private fun absoluteUrl(url: String): String = when {
        url.startsWith("http") -> cleanText(url)
        url.startsWith("//") -> "https:" + cleanText(url)
        url.startsWith("/") -> baseUrl + cleanText(url)
        else -> "$baseUrl/" + cleanText(url)
    }

    private fun factField(html: String, label: String): String? {
        val regex = Regex(
            "<dt>" + Regex.escape(label) + """</dt><dd>(.*?)</dd>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        // Genre pills sit side by side without separators in the markup.
        return regex.find(html)?.groupValues?.get(1)
            ?.replace("</a><a", "</a>, <a")
            ?.let(::cleanText)?.ifBlank { null }
    }

    private fun infoField(html: String, label: String): String? = factField(html, label)

    private fun parseRelativeDate(value: String): Long {
        // Chapter dates are relative, e.g. "18 jam lalu", "1 minggu lalu".
        val match = RELATIVE_DATE_REGEX.find(value.lowercase())
        if (match != null) {
            val amount = match.groupValues[1].toLongOrNull() ?: return 0L
            val unitMillis = when (match.groupValues[2]) {
                "detik" -> 1_000L
                "menit" -> 60_000L
                "jam" -> 3_600_000L
                "hari" -> 86_400_000L
                "minggu" -> 604_800_000L
                "bulan" -> 2_592_000_000L
                "tahun" -> 31_536_000_000L
                else -> return 0L
            }
            return System.currentTimeMillis() - amount * unitMillis
        }
        for (pattern in arrayOf("dd MMM yyyy", "d MMMM yyyy", "yyyy-MM-dd")) {
            try {
                SimpleDateFormat(pattern, Locale("id", "ID")).parse(value)?.let {
                    return it.time
                }
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    private fun cleanText(raw: String): String = raw
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&#038;", "&")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        private const val ALT_BASE_URL = "https://s1.komikindo.ceo"

        // Filter values verified against the site's catalog form, 2026-12-31.
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua")
        private val TYPE_VALUES = arrayOf("komik", "manga", "manhwa", "manhua")
        private val STATUS_NAMES = arrayOf("Semua status", "Tamat")
        private val STATUS_VALUES = arrayOf<String?>(null, "Completed")
        private val SORT_NAMES = arrayOf(
            "Seri terbaru", "Chapter terbaru",
            "Populer hari ini", "Populer minggu ini",
        )
        private val SORT_VALUES = arrayOf("baru", "terbaru", "harian", "mingguan")

        // Genre list from the catalog page, verified live 2026-12-31.
        private val GENRE_NAMES = arrayOf(
            "Semua genre", "Action", "Adult", "Adventure", "Boys' Love",
            "Comedy", "Crime", "Demons", "Drama", "Drama Supernatural",
            "Ecchi", "Fantasy", "Game", "Gender Bender", "Girls' Love",
            "Harem", "Historical", "Horror", "Isekai", "Josei", "Life",
            "Magic", "Magical Girls", "Martial Arts", "Mature", "Mecha",
            "Medical", "Music", "Mystery", "Philosophical", "Psychological",
            "Romance", "School", "School Life", "Sci-Fi", "Seinen", "Shoujo",
            "Shoujo Ai", "Shounen", "Shounen Ai", "Slice of Life", "Smut",
            "Sports", "Superhero", "Supernatural", "Thriller", "Tragedy",
            "Wuxia", "Yaoi", "Yuri",
        )
        private val GENRE_VALUES: Array<String?> =
            arrayOf<String?>(null) + GENRE_NAMES.drop(1).toTypedArray()

        private val CARD_REGEX = Regex(
            """(?s)<a class="bookcard"[^>]*href="(/komik/[^"]+)"[^>]*>(.*?)</a>""",
        )
        private val CARD_TITLE_REGEX = Regex("""(?s)<h3>(.*?)</h3>""")
        private val IMG_SRC_REGEX = Regex("""<img[^>]+src="([^"]+)"""")
        private val H1_REGEX = Regex("""(?s)<h1[^>]*>(.*?)</h1>""")
        private val OG_URL_REGEX =
            Regex("""property="og:url" content="([^"]+)"""")
        private val OG_IMAGE_REGEX =
            Regex("""property="og:image" content="([^"]+)"""")
        private val SYNOPSIS_REGEX =
            Regex("""(?s)<h2>Sinopsis</h2><p>(.*?)</p>""")
        private val CHAPTER_REGEX = Regex(
            """(?s)<li itemscope itemtype="https://schema\.org/Chapter">\s*""" +
                """<span class="lchx"[^>]*>\s*<a href="https://s1\.komikindo\.ceo(/[^"]+)"[^>]*>(.*?)</a></span>""" +
                """\s*<span class="dt"><a[^>]*>([^<]+)</a>""",
        )
        private val PAGE_REGEX =
            Regex("""<img src="([^"]+)" alt="[^"]*halaman \d+"""")
        private val NUMBER_REGEX = Regex("""([0-9]+(?:\.[0-9]+)?)""")
        private val RELATIVE_DATE_REGEX =
            Regex("""(\d+)\s*(detik|menit|jam|hari|minggu|bulan|tahun)\s*lalu""")
    }
}
