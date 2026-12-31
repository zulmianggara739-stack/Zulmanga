// HentaiFox extension for ZulManga, written by zulmeo.
// Site structure verified against https://hentaifox.com on 2026-12-31.
// Galleries map to manga, each gallery is a single chapter.
package id.zulmeo.extension.hentaifox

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
import java.net.URLEncoder

class HentaiFox : HttpSource() {

    override val name = "HentaiFox"
    override val lang = "en"
    override val baseUrl = "https://hentaifox.com"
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

    // Popular = most viewed English galleries; site paginates with /pag/N/.
    override fun popularMangaRequest(page: Int): Request =
        get("$baseUrl/language/english/popular/" + if (page > 1) "pag/$page/" else "")

    override fun popularMangaParse(response: Response): MangasPage = listParse(response)

    // Latest = home list. Page 2 is /page/2/, page 3+ is /pag/N/ (verified live).
    override fun latestUpdatesRequest(page: Int): Request = get(
        when (page) {
            1 -> "$baseUrl/"
            2 -> "$baseUrl/page/2/"
            else -> "$baseUrl/pag/$page/"
        },
    )

    override fun latestUpdatesParse(response: Response): MangasPage = listParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var sort = "latest"
        var category: String? = null
        var language: String? = null
        var tags = emptyList<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = SORT_VALUES[filter.state]
                is CategoryFilter -> category = CATEGORY_VALUES[filter.state]
                is LanguageFilter -> language = LANGUAGE_VALUES[filter.state]
                is TagFilter -> tags = filter.state.filter { it.state }.map { it.slug }
                else -> {}
            }
        }
        val popularSuffix = if (sort == "popular") "popular/" else ""
        val pagSuffix = if (page > 1) "pag/$page/" else ""
        return when {
            query.isNotBlank() || tags.size > 1 -> {
                val q = (listOf(query) + tags.map { it.replace('-', ' ') })
                    .filter { it.isNotBlank() }.joinToString(" ")
                val url = "$baseUrl/search/".toHttpUrl().newBuilder()
                    .addQueryParameter("q", q)
                    .apply {
                        if (sort == "popular") addQueryParameter("sort", "popular")
                        if (page > 1) addQueryParameter("page", page.toString())
                    }.build()
                Request.Builder().url(url).headers(headers).build()
            }
            tags.size == 1 -> get("$baseUrl/tag/${tags[0]}/$popularSuffix$pagSuffix")
            category != null -> get("$baseUrl/category/$category/$popularSuffix$pagSuffix")
            language != null -> get("$baseUrl/language/$language/$popularSuffix$pagSuffix")
            else -> get("$baseUrl/language/english/$popularSuffix$pagSuffix")
        }
    }

    override fun searchMangaParse(response: Response): MangasPage = listParse(response)

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        CategoryFilter(),
        LanguageFilter(),
        TagFilter(),
    )

    private class SortFilter : Filter.Select<String>("Sort", arrayOf("Latest", "Popular"))

    private class CategoryFilter : Filter.Select<String>(
        "Category",
        arrayOf("All", "Doujinshi", "Manga", "Artist CG", "Western", "Image Set"),
    )

    private class LanguageFilter : Filter.Select<String>(
        "Language",
        arrayOf("English", "Japanese", "Spanish", "Chinese", "Korean"),
    )

    private class TagCheckBox(name: String, val slug: String) : Filter.CheckBox(name)

    private class TagFilter : Filter.Group<TagCheckBox>(
        "Tags",
        TAGS.map { TagCheckBox(it.replace('-', ' '), it) },
    )

    // Cards: <div class="thumb"> ... data-src=".../thumb.jpg" ...
    //        <h2 class="g_title"><a href="/gallery/ID/">Title</a></h2>
    private fun listParse(response: Response): MangasPage {
        val html = response.body!!.string()
        val seen = mutableSetOf<String>()
        val mangas = mutableListOf<SManga>()
        for (match in CARD_REGEX.findAll(html)) {
            val id = match.groupValues[1]
            if (!seen.add(id)) continue
            val title = clean(match.groupValues[2])
            if (title.isBlank()) continue
            // Cover is the thumb data-src just before this title link.
            val before = html.substring(maxOf(0, match.range.first - 1200), match.range.first)
            val thumb = THUMB_REGEX.findAll(before).lastOrNull()?.groupValues?.get(1)
            mangas.add(
                SManga.create().apply {
                    url = "/gallery/$id/"
                    this.title = title
                    thumbnail_url = thumb
                },
            )
        }
        val hasNext = html.contains(">Next</a>") && mangas.isNotEmpty()
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request = get(baseUrl + manga.url)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body!!.string()
        val id = Regex("""name="gallery_id" id="gallery_id" value="(\d+)"""")
            .find(html)?.groupValues?.get(1)
        return SManga.create().apply {
            url = if (id != null) "/gallery/$id/" else ""
            title = clean(
                Regex("""<div class="info">\s*<h1>(.*?)</h1>""", RegexOption.DOT_MATCHES_ALL)
                    .find(html)?.groupValues?.get(1).orEmpty(),
            )
            thumbnail_url = Regex("""<div class="cover">\s*<img src="([^"]+)"""")
                .find(html)?.groupValues?.get(1)
            author = infoList(html, "artists").ifBlank { null }
            artist = author
            genre = listOf(
                infoList(html, "tags"),
                infoList(html, "parodies"),
                infoList(html, "characters"),
                infoList(html, "categories"),
            ).filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }
            val pages = Regex("""Pages:\s*(\d+)""").find(html)?.groupValues?.get(1)
            val posted = Regex("""Posted:\s*([^<]+)""").find(html)?.groupValues?.get(1)?.trim()
            description = listOfNotNull(
                pages?.let { "Pages: $it" },
                posted?.let { "Posted: $it" },
                infoList(html, "groups").ifBlank { null }?.let { "Group: $it" },
                infoList(html, "languages").ifBlank { null }?.let { "Language: $it" },
            ).joinToString("\n").ifBlank { null }
            status = SManga.COMPLETED
            initialized = true
        }
    }

    // <ul class="tags"><span...>Tags:</span><li><a ...>name <span class='t_badge'>N</span></a>
    private fun infoList(html: String, cls: String): String {
        val block = Regex(
            """<ul class="$cls">(.*?)</ul>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html)?.groupValues?.get(1) ?: return ""
        return Regex("""<a[^>]*>([^<]+)<span""").findAll(block)
            .map { clean(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .joinToString(", ")
    }

    override fun chapterListRequest(manga: SManga): Request = get(baseUrl + manga.url)

    override fun chapterListParse(response: Response): List<SChapter> {
        val html = response.body!!.string()
        val id = Regex("""name="gallery_id" id="gallery_id" value="(\d+)"""")
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        val pages = Regex("""Pages:\s*(\d+)""").find(html)?.groupValues?.get(1)
        return listOf(
            SChapter.create().apply {
                url = "/g/$id/1/"
                name = if (pages != null) "Chapter 1 ($pages pages)" else "Chapter 1"
                chapter_number = 1f
            },
        )
    }

    override fun pageListRequest(chapter: SChapter): Request = get(baseUrl + chapter.url)

    // Reader page has hidden pages count + first full image URL
    // (https://i3.hentaifoxcd.com/005/4444664/1.webp); rest follow N.<ext>.
    override fun pageListParse(response: Response): List<Page> {
        val html = response.body!!.string()
        val count = Regex("""name="pages" id="pages" value="(\d+)"""")
            .find(html)?.groupValues?.get(1)?.toIntOrNull() ?: return emptyList()
        val first = Regex("""id="gimg"[^>]*data-src="([^"]+)"""")
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        val match = Regex("""^(.*/)\d+(\.\w+)$""").find(first) ?: return listOf(Page("", first, null))
        val (prefix, ext) = match.destructured
        return (1..count).map { Page("", "$prefix$it$ext", null) }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    private fun clean(text: String): String = text
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#039;", "'").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .trim()

    companion object {
        private val CARD_REGEX =
            Regex("""g_title"><a href="/gallery/(\d+)/">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        private val THUMB_REGEX = Regex("""data-src="(https://[^"]+/thumb\.jpg)"""")
        private val SORT_VALUES = arrayOf("latest", "popular")
        private val CATEGORY_VALUES =
            arrayOf<String?>(null, "doujinshi", "manga", "artist-cg", "western", "image-set")
        private val LANGUAGE_VALUES =
            arrayOf<String?>("english", "japanese", "spanish", "chinese", "korean")
        private val TAGS = listOf(
            "ahegao", "anal", "big-ass", "big-breasts", "blowjob", "bondage", "cheating",
            "condom", "cosplay", "creampie", "dark-skin", "defloration", "demon-girl",
            "elf", "femdom", "full-color", "futanari", "glasses", "group", "gyaru",
            "harem", "incest", "kemonomimi", "lactation", "lingerie", "lolicon", "maid",
            "milf", "mind-break", "mother", "netorare", "nun", "oral", "paizuri",
            "pantyhose", "pregnant", "rape", "school-uniform", "sex-toys", "sister",
            "stockings", "swimsuit", "teacher", "tentacles", "threesome", "tomboy",
            "uncensored", "virgin", "webtoon", "x-ray", "yaoi", "yuri",
        )
    }
}
