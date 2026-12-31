// Doujinku extension for ZulManga, written by zulmeo from scratch.
// Domain verified 2026-12-31: doujinku.link (official link page) points to
// https://doujinku.org as the website. The site sits behind a Cloudflare
// managed challenge, so no custom User-Agent is set here: Mihon's own
// browser User-Agent must stay intact for its Cloudflare clearance to work.
// URL shapes confirmed from indexed pages: detail /manga/<slug>/,
// chapter /<slug>-chapter-<n>/ (WordPress Themesia-style theme).
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.doujinku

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

class Doujinku : HttpSource() {

    override val name = "Doujinku"
    override val lang = "id"
    override val baseUrl = "https://doujinku.org"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("Referer", "$baseUrl/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request = listRequest(page, order = "popular")

    override fun popularMangaParse(response: Response): MangasPage = mangaListParse(response)

    override fun latestUpdatesRequest(page: Int): Request = listRequest(page, order = "update")

    override fun latestUpdatesParse(response: Response): MangasPage = mangaListParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var order = "update"
        var type: String? = null
        var status: String? = null
        var genres: List<String> = emptyList()
        filters.forEach { filter ->
            when (filter) {
                is OrderFilter -> order = ORDER_VALUES[filter.state]
                is TypeFilter -> type = TYPE_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                is GenreFilter -> genres = filter.state.filter { it.state }.map { it.slug }
                else -> {}
            }
        }
        return listRequest(
            page = page,
            order = order,
            title = query.ifBlank { null },
            type = type,
            status = status,
            genres = genres,
        )
    }

    override fun searchMangaParse(response: Response): MangasPage = mangaListParse(response)

    override fun getFilterList(): FilterList = FilterList(
        OrderFilter(),
        TypeFilter(),
        StatusFilter(),
        GenreFilter(),
    )

    private class OrderFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Terbaru update", "Terpopuler", "Judul A-Z", "Judul Z-A"),
    )

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Doujinshi"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    )

    private class GenreCheckBox(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreFilter : Filter.Group<GenreCheckBox>(
        "Genre",
        GENRES.map { (name, slug) -> GenreCheckBox(name, slug) },
    )

    private fun listRequest(
        page: Int,
        order: String,
        title: String? = null,
        type: String? = null,
        status: String? = null,
        genres: List<String> = emptyList(),
    ): Request {
        val url = "$baseUrl/manga/".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("order", order)
            .apply {
                if (title != null) addQueryParameter("title", title)
                if (type != null) addQueryParameter("type", type)
                if (status != null) addQueryParameter("status", status)
                genres.forEach { addQueryParameter("genre[]", it) }
            }
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    private fun mangaListParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val mangas = CARD_REGEX.findAll(html).map { match ->
            SManga.create().apply {
                url = match.groupValues[1]
                title = decodeHtml(match.groupValues[2]).trim()
                thumbnail_url = match.groupValues[3].ifBlank { null }
            }
        }.filter { it.title.isNotBlank() }
            .distinctBy { it.url }
            .toList()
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
                ?.let { decodeHtml(stripTags(it)).trim() }
                ?.removeSuffix("Bahasa Indonesia")?.trim()
                ?: path.trim('/').substringAfterLast('/')
            thumbnail_url = THUMB_REGEX.find(html)?.groupValues?.get(1)
                ?: OG_IMAGE_REGEX.find(html)?.groupValues?.get(1)
            author = infoField(html, "Author")
            artist = infoField(html, "Artist")
            genre = GENRE_LINK_REGEX.findAll(html)
                .map { decodeHtml(stripTags(it.groupValues[1])).trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(", ")
                .ifBlank { null }
            description = DESCRIPTION_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeHtml(stripTags(it)).trim() }?.ifBlank { null }
            status = when (infoField(html, "Status")?.lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed", "complete", "tamat" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = mangaDetailsRequest(manga)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        val chapters = CHAPTER_REGEX.findAll(html).map { match ->
            val chapterUrl = match.groupValues[2]
            val number = match.groupValues[1].toFloatOrNull()
                ?: CHAPTER_NUMBER_REGEX.find(chapterUrl)?.groupValues?.get(1)?.toFloatOrNull()
                ?: -1f
            SChapter.create().apply {
                url = chapterUrl
                name = decodeHtml(stripTags(match.groupValues[3])).trim()
                    .ifBlank { "Chapter ${formatNumber(number)}" }
                chapter_number = number
                date_upload = parseDate(match.groupValues[4])
            }
        }.distinctBy { it.url }.toList()
        if (chapters.isNotEmpty()) return chapters
        // Fallback: any chapter-shaped link on the page.
        return CHAPTER_LINK_REGEX.findAll(html).map { match ->
            val chapterUrl = match.groupValues[1]
            val number = CHAPTER_NUMBER_REGEX.find(chapterUrl)
                ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
            SChapter.create().apply {
                url = chapterUrl
                name = "Chapter ${formatNumber(number)}"
                chapter_number = number
            }
        }.distinctBy { it.url }.toList()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request = request(baseUrl + chapter.url)

    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string()
        // Themesia reader embeds the page list as JSON in a ts_reader script.
        val fromScript = TS_READER_REGEX.find(html)?.groupValues?.get(1)
            ?.let { block ->
                IMAGE_URL_REGEX.findAll(block)
                    .map { it.groupValues[1].replace("\\/", "/") }
                    .toList()
            }
            .orEmpty()
        val urls = if (fromScript.isNotEmpty()) {
            fromScript
        } else {
            READER_IMG_REGEX.findAll(html)
                .map { it.groupValues[1] }
                .filter { IMAGE_EXT_REGEX.containsMatchIn(it) }
                .toList()
        }
        return urls.distinct().map { Page("", it, null) }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun request(url: String): Request =
        Request.Builder().url(url).headers(headers).build()

    private fun infoField(html: String, label: String): String? {
        // Themesia info rows look like:
        // <div class="imptdt">Status <i>Ongoing</i></div> or a table row.
        val patterns = listOf(
            Regex(
                """class="imptdt">\s*$label\s*<i>(.*?)</i>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            Regex(
                """<td[^>]*>\s*$label\s*</td>\s*<td[^>]*>(.*?)</td>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            Regex(
                """<b>\s*$label\s*:?\s*</b>\s*(?:<span[^>]*>)?([^<]+)""",
                RegexOption.IGNORE_CASE,
            ),
        )
        for (pattern in patterns) {
            val value = pattern.find(html)?.groupValues?.get(1)
                ?.let { decodeHtml(stripTags(it)).trim() }
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun parseDate(value: String): Long {
        val text = value.trim()
        if (text.isBlank()) return 0L
        for (format in DATE_FORMATS) {
            try {
                return SimpleDateFormat(format, Locale.US).parse(text)?.time ?: continue
            } catch (_: Exception) {
                // try next format
            }
        }
        return 0L
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun stripTags(html: String): String =
        html.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p>"), "\n\n")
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
        private val ORDER_VALUES = arrayOf("update", "popular", "title", "titlereverse")
        private val TYPE_VALUES = arrayOf<String?>(null, "Manga", "Manhwa", "Manhua", "Doujinshi")
        private val STATUS_VALUES = arrayOf<String?>(null, "ongoing", "completed", "hiatus")
        private val DATE_FORMATS = listOf("MMMM d, yyyy", "d MMMM yyyy", "dd/MM/yyyy", "yyyy-MM-dd")

        // Standard genre slugs for this theme family; unknown slugs simply
        // return an empty list on the site.
        private val GENRES = listOf(
            "Action" to "action", "Adventure" to "adventure", "Adult" to "adult",
            "Ahegao" to "ahegao", "Anal" to "anal", "Big Breasts" to "big-breasts",
            "Blowjob" to "blowjob", "Bondage" to "bondage", "Cheating" to "cheating",
            "Comedy" to "comedy", "Creampie" to "creampie", "Drama" to "drama",
            "Ecchi" to "ecchi", "Elf" to "elf", "Fantasy" to "fantasy",
            "Femdom" to "femdom", "Futanari" to "futanari", "Gyaru" to "gyaru",
            "Harem" to "harem", "Horror" to "horror", "Incest" to "incest",
            "Isekai" to "isekai", "Josei" to "josei", "Loli" to "loli",
            "Maid" to "maid", "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Milf" to "milf", "Mind Break" to "mind-break", "Mystery" to "mystery",
            "Netorare" to "netorare", "Paizuri" to "paizuri",
            "Psychological" to "psychological", "Rape" to "rape",
            "Romance" to "romance", "School Life" to "school-life",
            "Sci-Fi" to "sci-fi", "Seinen" to "seinen", "Shota" to "shota",
            "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Smut" to "smut",
            "Sports" to "sports", "Supernatural" to "supernatural",
            "Teacher" to "teacher", "Tentacles" to "tentacles",
            "Thriller" to "thriller", "Tragedy" to "tragedy",
            "X-Ray" to "x-ray", "Yaoi" to "yaoi", "Yuri" to "yuri",
        )

        // Card: <div class="bsx"><a href="/manga/slug/" title="Title">...<img src="cover">
        private val CARD_REGEX = Regex(
            """<a href="(?:https?://[^"/]+)?(/manga/[^"/]+/)" title="([^"]*)">.*?<img[^>]+(?:data-src|src)="([^"]+)"""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val NEXT_REGEX = Regex(
            """class="[^"]*(?:next page-numbers|pagination[^"]*next)[^"]*"|rel="next"""",
        )
        private val TITLE_REGEX = Regex(
            """<h1[^>]*class="[^"]*entry-title[^"]*"[^>]*>(.*?)</h1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val THUMB_REGEX = Regex(
            """class="thumb"[^>]*>\s*<img[^>]+(?:data-src|src)="([^"]+)"""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val OG_IMAGE_REGEX = Regex(
            """<meta property="og:image" content="([^"]+)"""",
        )
        private val GENRE_LINK_REGEX = Regex(
            """<a[^>]+href="(?:https?://[^"/]+)?/genres?/[^"]+"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val DESCRIPTION_REGEX = Regex(
            """class="entry-content[^"]*"[^>]*>(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        // <li data-num="12"><div class="eph-num"><a href="/slug-chapter-12/">
        //   <span class="chapternum">Chapter 12</span>
        //   <span class="chapterdate">January 1, 2026</span></a>
        private val CHAPTER_REGEX = Regex(
            """<li data-num="([\d.]+)">.*?<a href="(?:https?://[^"/]+)?(/[^"]+)"[^>]*>.*?<span class="chapternum">(.*?)</span>(?:.*?<span class="chapterdate">(.*?)</span>)?""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val CHAPTER_LINK_REGEX = Regex(
            """<a[^>]+href="(?:https?://[^"/]+)?(/[^"/]*-chapter-[\d.]+[^"/]*/)" """.trim(),
        )
        private val CHAPTER_NUMBER_REGEX = Regex("""-chapter-([\d.]+)""")
        private val TS_READER_REGEX = Regex(
            """ts_reader\.run\((\{.*?\})\)""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val IMAGE_URL_REGEX = Regex(
            """"(https?:\\?/\\?/[^"]+\.(?:jpe?g|png|webp)[^"]*)"""",
            RegexOption.IGNORE_CASE,
        )
        private val READER_IMG_REGEX = Regex(
            """<img[^>]+(?:data-src|src)="([^"]+)"""",
        )
        private val IMAGE_EXT_REGEX = Regex("""\.(?:jpe?g|png|webp)(?:\?|$)""", RegexOption.IGNORE_CASE)
    }
}
