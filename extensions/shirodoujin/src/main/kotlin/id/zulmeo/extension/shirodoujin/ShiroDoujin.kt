// Shiro Doujin extension for ZulManga, written by zulmeo.
// Site structure verified against https://shirodoujin.com on 2026-12-31.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.shirodoujin

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response

class ShiroDoujin : HttpSource() {

    override val name = "Shiro Doujin"
    override val lang = "id"
    override val baseUrl = "https://shirodoujin.com"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("User-Agent", USER_AGENT)
        add("Referer", "$baseUrl/")
    }

    // region Browse
    // The site returns every matching series on one page (no server
    // pagination), so results are sliced client-side. The requested page
    // travels in a dummy query parameter the site ignores.

    override fun popularMangaRequest(page: Int): Request =
        advancedSearchRequest(page, order = "popular")

    override fun popularMangaParse(response: Response): MangasPage = listParse(response)

    override fun latestUpdatesRequest(page: Int): Request =
        advancedSearchRequest(page, order = "update")

    override fun latestUpdatesParse(response: Response): MangasPage = listParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        if (query.isNotBlank()) {
            // Title search endpoint; it does not accept the filters below.
            val url = "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .addQueryParameter(PAGE_PARAM, page.toString())
                .build()
            return Request.Builder().url(url).headers(headers).build()
        }
        var order = "update"
        var type: String? = null
        var status: String? = null
        var genres: List<String> = emptyList()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> order = SORT_VALUES[filter.state]
                is TypeFilter -> type = TYPE_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                is GenreFilter -> genres = filter.state.filter { it.state }.map { it.slug }
                else -> {}
            }
        }
        return advancedSearchRequest(page, order, type, status, genres)
    }

    override fun searchMangaParse(response: Response): MangasPage = listParse(response)

    private fun advancedSearchRequest(
        page: Int,
        order: String,
        type: String? = null,
        status: String? = null,
        genres: List<String> = emptyList(),
    ): Request {
        val builder: HttpUrl.Builder = "$baseUrl/advanced-search/".toHttpUrl().newBuilder()
            .addQueryParameter("order", order)
            .addQueryParameter(PAGE_PARAM, page.toString())
        if (type != null) builder.addQueryParameter("type", type)
        if (status != null) builder.addQueryParameter("status", status)
        genres.forEach { builder.addQueryParameter("genre[]", it) }
        return Request.Builder().url(builder.build()).headers(headers).build()
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        TypeFilter(),
        StatusFilter(),
        GenreFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Update terbaru", "Popular", "Terbaru", "Rating", "A-Z", "Z-A"),
    )

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manhwa", "Doujinshi"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed"),
    )

    private class GenreCheckBox(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreFilter : Filter.Group<GenreCheckBox>(
        "Genre",
        GENRES.map { (name, slug) -> GenreCheckBox(name, slug) },
    )

    private fun listParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val page = response.request.url.queryParameter(PAGE_PARAM)?.toIntOrNull() ?: 1
        val all = html.split("flexbox4-item").drop(1).mapNotNull { card ->
            val link = SERIES_LINK_REGEX.find(card) ?: return@mapNotNull null
            SManga.create().apply {
                url = link.groupValues[1]
                title = decodeEntities(link.groupValues[2]).trim()
                thumbnail_url = COVER_REGEX.find(card)?.groupValues?.get(1)
            }
        }.distinctBy { it.url }
        val from = (page - 1) * PAGE_SIZE
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + PAGE_SIZE, all.size))
        return MangasPage(slice, from + PAGE_SIZE < all.size)
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request =
        Request.Builder().url(baseUrl + manga.url).headers(headers).build()

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        return SManga.create().apply {
            url = response.request.url.encodedPath
            title = TITLE_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(stripTags(it)).trim() }.orEmpty()
            thumbnail_url = DETAIL_COVER_REGEX.find(html)?.groupValues?.get(1)
            author = AUTHOR_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(stripTags(it)).trim() }
                ?.ifBlank { null }
            genre = GENRE_LINK_REGEX.findAll(html)
                .map { decodeEntities(stripTags(it.groupValues[1])).trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(", ")
                .ifBlank { null }
            description = DESCRIPTION_REGEX.find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(stripTags(it)).trim() }
                ?.ifBlank { null }
            status = when (
                SUBLINE_REGEX.find(html)?.groupValues?.get(1)?.trim()?.lowercase()
            ) {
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
        val listStart = html.indexOf("series-chapter-list")
        val scoped = if (listStart >= 0) html.substring(listStart) else html
        return CHAPTER_REGEX.findAll(scoped).map { match ->
            val name = decodeEntities(stripTags(match.groupValues[3])).trim()
            SChapter.create().apply {
                url = match.groupValues[2]
                this.name = name
                chapter_number = NUMBER_REGEX.find(name)?.value?.toFloatOrNull() ?: -1f
                date_upload = parseRelativeDate(match.groupValues[4])
            }
        }.toList()
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request =
        Request.Builder().url(baseUrl + chapter.url).headers(headers).build()

    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string()
        val images = IMAGE_REGEX.findAll(html).map { it.groupValues[1] }.toList()
        val urls = images.ifEmpty {
            CDN_IMAGE_REGEX.findAll(html).map { it.groupValues[1] }.toList()
        }
        return urls.distinct().map { Page("", it, null) }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    private fun parseRelativeDate(value: String): Long {
        val match = RELATIVE_DATE_REGEX.find(value.trim()) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMillis = when (match.groupValues[2]) {
            "m", "min" -> 60_000L
            "h" -> 3_600_000L
            "d" -> 86_400_000L
            "w" -> 604_800_000L
            "mo" -> 2_592_000_000L
            "y" -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMillis
    }

    private fun stripTags(html: String): String =
        html.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("[ \\t]+"), " ")

    private fun decodeEntities(text: String): String = text
        .replace("&#8217;", "'")
        .replace("&#8230;", "…")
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
        private const val PAGE_PARAM = "zulpage"
        private const val PAGE_SIZE = 30
        private val SORT_VALUES = arrayOf("update", "popular", "latest", "rating", "title", "titlereverse")
        private val TYPE_VALUES = arrayOf<String?>(null, "Manhwa", "Doujinshi")
        private val STATUS_VALUES = arrayOf<String?>(null, "Ongoing", "Completed")
        private val SERIES_LINK_REGEX = Regex(
            """<a href="https://shirodoujin\.com(/series/[^"]+)" title="([^"]*)"""",
        )
        private val COVER_REGEX = Regex(
            """<div class="flexbox4-thumb">\s*<img[^>]+src="([^"]+)"""",
        )
        private val TITLE_REGEX = Regex(
            """<h1 id="series-title"[^>]*>(.*?)</h1>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val DETAIL_COVER_REGEX = Regex(
            """series-cover-card"><img src="([^"]+)"""",
        )
        private val SUBLINE_REGEX = Regex(
            """series-subline"><span>[^<]*</span><span[^>]*>/</span><span>([^<]*)</span>""",
        )
        private val AUTHOR_REGEX = Regex(
            """<dt>Author</dt><dd>(.*?)</dd>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val GENRE_LINK_REGEX = Regex(
            """<a href="https://shirodoujin\.com/genre/[^"]+" rel="tag">(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val DESCRIPTION_REGEX = Regex(
            """series-description-content"[^>]*>(.*?)</div>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val CHAPTER_REGEX = Regex(
            """<li data-reading-chapter="\d+" data-chapter-number="([^"]*)">\s*""" +
                """<a href="https://shirodoujin\.com(/[^"]+)"[^>]*>""" +
                """<strong>(.*?)</strong><span class="series-chapter-date">""" +
                """(?:<i[^>]*></i>)?\s*([^<]*)</span>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val IMAGE_REGEX = Regex(
            """<img src='([^']+)' data-gambar='\d+'""",
        )
        private val CDN_IMAGE_REGEX = Regex(
            """<img[^>]+src=["'](https?://[^"']+/cdn-uploads/[^"']+\.(?:jpg|jpeg|png|webp))["']""",
            RegexOption.IGNORE_CASE,
        )
        private val NUMBER_REGEX = Regex("""\d+(?:\.\d+)?""")
        private val RELATIVE_DATE_REGEX = Regex("""(\d+)\s*(min|mo|m|h|d|w|y) ago""")
        // Genre list from the site advanced-search form, verified live 2026-12-31.
        private val GENRES = listOf(
            "Adult" to "adult",
            "Ahegao" to "ahegao",
            "Anal" to "anal",
            "Apron" to "apron",
            "Aunt" to "aunt",
            "Bbm" to "bbm",
            "beauty mark" to "beauty-mark",
            "Big Areolae" to "big-areolae",
            "Big Ass" to "big-ass",
            "Big Ass Big Breast" to "big-ass-big-breast",
            "Big Breast" to "big-breast",
            "big breasts" to "big-breasts",
            "Big Dick" to "big-dick",
            "Big Penis" to "big-penis",
            "Bike Short" to "bike-short",
            "Bikini" to "bikini",
            "Bisexual" to "bisexual",
            "Blackmai" to "blackmai",
            "Blackmail" to "blackmail",
            "Blindfold" to "blindfold",
            "Blowjob" to "blowjob",
            "Blowjob Face" to "blowjob-face",
            "Body Swap" to "body-swap",
            "Bodysuit" to "bodysuit",
            "Bondage" to "bondage",
            "Booty" to "booty",
            "Bunny Girl" to "bunny-girl",
            "Business" to "business",
            "Business Suit" to "business-suit",
            "Busty" to "busty",
            "Catgirl" to "catgirl",
            "Censored" to "censored",
            "Cheating" to "cheating",
            "Collar" to "collar",
            "Colored" to "colored",
            "Comedy" to "comedy",
            "Condom" to "condom",
            "Cosplay" to "cosplay",
            "Cousin" to "cousin",
            "Cowgirl" to "cowgirl",
            "Creampie" to "creampie",
            "Crossdressing" to "crossdressing",
            "Cunnilingus" to "cunnilingus",
            "Dark Skin" to "dark-skin",
            "Daughter" to "daughter",
            "Deepthroat" to "deepthroat",
            "Defloration" to "defloration",
            "Demon" to "demon",
            "Demon Girl" to "demon-girl",
            "Dilf" to "dilf",
            "Double Penetration" to "double-penetration",
            "Drama" to "drama",
            "Drugs" to "drugs",
            "Drunk" to "drunk",
            "Elf" to "elf",
            "Emotionless Sex" to "emotionless-sex",
            "Exhibitionism" to "exhibitionism",
            "facial hair" to "facial-hair",
            "Fangs" to "fangs",
            "Fantasy" to "fantasy",
            "Female Only" to "female-only",
            "Femdom" to "femdom",
            "Ffm Threesome" to "ffm-threesome",
            "Filming" to "filming",
            "Fingering" to "fingering",
            "Footjob" to "footjob",
            "full" to "full",
            "Full Censorship" to "full-censorship",
            "Full Color" to "full-color",
            "Furry" to "furry",
            "Garter Belt" to "garter-belt",
            "Gender Bender" to "gender-bender",
            "Ghost" to "ghost",
            "Girl Monster" to "girl-monster",
            "Glasses" to "glasses",
            "Gloves" to "gloves",
            "Group" to "group",
            "Gyaru" to "gyaru",
            "gyaru-oh" to "gyaru-oh",
            "Hairy" to "hairy",
            "Handjob" to "handjob",
            "Harem" to "harem",
            "Heart Pupils" to "heart-pupils",
            "Hidden Sex" to "hidden-sex",
            "Horns" to "horns",
            "Housewife" to "housewife",
            "Huge Breast" to "huge-breast",
            "Humiliating" to "humiliating",
            "Humiliation" to "humiliation",
            "ig Breasts" to "ig-breasts",
            "Impregnation" to "impregnation",
            "Incest" to "incest",
            "Inflation" to "inflation",
            "Inseki" to "inseki",
            "Inverted" to "inverted",
            "Inverted Nipples" to "inverted-nipples",
            "Invisible" to "invisible",
            "Kemomimi" to "kemomimi",
            "Kemonomimi" to "kemonomimi",
        )
    }
}
