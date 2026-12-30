// Doujindesu extension for ZulManga, written by zulmeo.
// Site API structure verified against https://doujin.desu.xxx on 2026-12-30.
// Mihon extension API 1.6 (Apache-2.0, mihonapp/mihon).
package id.zulmeo.extension.doujindesu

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
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class Doujindesu : HttpSource() {

    override val name = "Doujindesu"
    override val lang = "id"
    override val baseUrl = "https://doujin.desu.xxx"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("X-App-Secret", APP_SECRET)
        add("x-device-id", "dev_zulmeo_extension")
        add("x-device-name", "Chrome on Android")
        add("Referer", "$baseUrl/")
    }

    // region Browse

    override fun popularMangaRequest(page: Int): Request = mangaListRequest(
        page = page,
        sort = "views",
    )

    override fun popularMangaParse(response: Response): MangasPage = mangaListParse(response)

    override fun latestUpdatesRequest(page: Int): Request = mangaListRequest(
        page = page,
        sort = "latest_chapter",
    )

    override fun latestUpdatesParse(response: Response): MangasPage = mangaListParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var sort = "latest_chapter"
        var status: String? = null
        var type: String? = null
        var genre: String? = null
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = SORT_VALUES[filter.state]
                is StatusFilter -> status = STATUS_VALUES[filter.state]
                is TypeFilter -> type = TYPE_VALUES[filter.state]
                is GenreFilter -> genre = filter.state
                    .filter { it.state }
                    .joinToString(",") { it.slug }
                    .ifBlank { null }
                else -> {}
            }
        }
        return mangaListRequest(
            page = page,
            sort = sort,
            search = query.ifBlank { null },
            status = status,
            type = type,
            genre = genre,
        )
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        GenreFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Chapter terbaru", "Terpopuler", "Rating tertinggi"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    )

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Doujinshi"),
    )

    private class GenreCheckBox(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreFilter : Filter.Group<GenreCheckBox>(
        "Genre",
        GENRES.map { (name, slug) -> GenreCheckBox(name, slug) },
    )

    override fun searchMangaParse(response: Response): MangasPage = mangaListParse(response)

    private fun mangaListRequest(
        page: Int,
        sort: String,
        search: String? = null,
        status: String? = null,
        type: String? = null,
        genre: String? = null,
    ): Request {
        val url = "$baseUrl/api/manga".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", ((page - 1) * PAGE_SIZE).toString())
            .addQueryParameter("sort", sort)
            .apply {
                if (search != null) addQueryParameter("search", search)
                if (status != null) addQueryParameter("status", status)
                if (type != null) addQueryParameter("type", type)
                if (genre != null) addQueryParameter("genre", genre)
            }
            .build()
        return Request.Builder().url(url).headers(headers).build()
    }

    private fun mangaListParse(response: Response): MangasPage {
        val array = JSONArray(decrypt(response.body!!.string()))
        val mangas = (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            SManga.create().apply {
                url = "/manga/${obj.getString("slug")}"
                title = obj.getString("title")
                thumbnail_url = obj.optString("cover_url").ifBlank { null }
            }
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    // endregion

    // region Details & chapters

    override fun mangaDetailsRequest(manga: SManga): Request =
        Request.Builder().url("$baseUrl/api${manga.url}").headers(headers).build()

    override fun mangaDetailsParse(response: Response): SManga {
        val obj = JSONObject(decrypt(response.body!!.string()))
        return SManga.create().apply {
            url = "/manga/${obj.getString("slug")}"
            title = obj.getString("title")
            thumbnail_url = obj.optString("cover_url").ifBlank { null }
            author = obj.optString("author").ifBlank { null }
            artist = obj.optString("artist").ifBlank { null }
            description = stripHtml(obj.optString("description"))
            genre = obj.optJSONArray("manga_genres")?.let { genres ->
                (0 until genres.length()).joinToString(", ") { i ->
                    genres.getJSONObject(i).optJSONObject("genres")?.optString("name").orEmpty()
                }.ifBlank { null }
            }
            status = when (obj.optString("status").lowercase()) {
                "publishing", "ongoing" -> SManga.ONGOING
                "completed", "complete", "finished" -> SManga.COMPLETED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    override fun chapterListRequest(manga: SManga): Request = mangaDetailsRequest(manga)

    override fun chapterListParse(response: Response): List<SChapter> {
        val obj = JSONObject(decrypt(response.body!!.string()))
        val chapters = obj.optJSONArray("chapters") ?: return emptyList()
        return (0 until chapters.length()).map { i ->
            val chapter = chapters.getJSONObject(i)
            val number = chapter.optDouble("chapter_number", 0.0)
            SChapter.create().apply {
                url = "/chapters/${chapter.getString("id")}"
                name = chapter.optString("title").ifBlank {
                    "Chapter ${formatNumber(number)}"
                }
                chapter_number = number.toFloat()
                date_upload = parseDate(chapter.optString("created_at"))
            }
        }
    }

    // endregion

    // region Pages

    override fun pageListRequest(chapter: SChapter): Request =
        Request.Builder().url("$baseUrl/api${chapter.url}").headers(headers).build()

    override fun pageListParse(response: Response): List<Page> {
        val obj = JSONObject(decrypt(response.body!!.string()))
        val urls = obj.optJSONArray("content_urls") ?: return emptyList()
        return (0 until urls.length()).map { i ->
            Page("", urls.getString(i), null)
        }
    }

    override fun imageUrlParse(response: Response): String =
        throw UnsupportedOperationException()

    // endregion

    // region Site response decoding
    // The site wraps API JSON in an hourly-keyed XOR envelope (_enc_resp_).
    // Algorithm mirrors the site's own web client so responses can be read.

    private fun decrypt(body: String): String {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return body
        val obj = JSONObject(trimmed)
        val encoded = obj.optString("_enc_resp_")
        if (encoded.isBlank()) return body
        val bucket = System.currentTimeMillis() / 3_600_000L
        for (candidate in longArrayOf(bucket, bucket - 1, bucket + 1)) {
            try {
                return URLDecoder.decode(xorDecode(encoded, hourlyKey(candidate)), "UTF-8")
            } catch (_: Exception) {
                // try next hour bucket
            }
        }
        throw IllegalStateException("Failed to decode Doujindesu response")
    }

    private fun hourlyKey(bucket: Long): String {
        val seed = "${SALT}_$bucket"
        var hash = 0
        for (c in seed) {
            hash = (hash shl 5) - hash + c.code
        }
        var state = (if (hash == Int.MIN_VALUE) 123456789L else kotlin.math.abs(hash).toLong())
        if (state == 0L) state = 123456789L
        val key = StringBuilder()
        repeat(32) {
            state = (state * 1664525L + 1013904223L) % 4294967296L
            key.append((33 + (state % 93)).toInt().toChar())
        }
        return key.toString()
    }

    private fun xorDecode(hex: String, key: String): String {
        val out = StringBuilder()
        var carry = 42
        var index = 0
        while (index + 1 < hex.length) {
            val byte = hex.substring(index, index + 2).toInt(16)
            val position = index / 2
            val decoded = byte xor key[position % key.length].code xor (position * 13) xor carry
            out.append((decoded and 0xFF).toChar())
            carry = (carry + byte) % 256
            index += 2
        }
        return out.toString()
    }

    // endregion

    private fun stripHtml(html: String): String? {
        if (html.isBlank()) return null
        return html
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .trim()
            .ifBlank { null }
    }

    private fun formatNumber(number: Double): String =
        if (number % 1.0 == 0.0) number.toInt().toString() else number.toString()

    private fun parseDate(value: String): Long {
        if (value.isBlank()) return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(value)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    companion object {
        private const val PAGE_SIZE = 24
        private val SORT_VALUES = arrayOf("latest_chapter", "views", "rating")
        private val STATUS_VALUES = arrayOf<String?>(null, "publishing", "completed", "hiatus")
        private val TYPE_VALUES = arrayOf<String?>(null, "manga", "manhwa", "manhua", "doujinshi")
        // Genre list from GET /api/genres, verified live 2026-12-31.
        private val GENRES = listOf(
            "Humilation" to "humilation",
            "Age Progression" to "age-progression",
            "Age Regression" to "age-regression",
            "Ahegao" to "ahegao",
            "All The Way Through" to "all-the-way-through",
            "Amputee" to "amputee",
            "Anal" to "anal",
            "Anorexia" to "anorexia",
            "Apron" to "apron",
            "Artist CG" to "artist-cg",
            "Aunt" to "aunt",
            "Bald" to "bald",
            "Bestiality" to "bestiality",
            "Big Ass" to "big-ass",
            "Big Breast" to "big-breast",
            "Big Penis" to "big-penis",
            "Bike Shorts" to "bike-shorts",
            "Bikini" to "bikini",
            "Birth" to "birth",
            "Bisexual" to "bisexual",
            "Blackmail" to "blackmail",
            "Blindfold" to "blindfold",
            "Bloomers" to "bloomers",
            "Blowjob" to "blowjob",
            "Body Swap" to "body-swap",
            "Bodysuit" to "bodysuit",
            "Bondage" to "bondage",
            "Business Suit" to "business-suit",
            "Cheating" to "cheating",
            "Collar" to "collar",
            "Condom" to "condom",
            "Cousin" to "cousin",
            "Crossdressing" to "crossdressing",
            "Cunnilingus" to "cunnilingus",
            "Dark Skin" to "dark-skin",
            "Daughter" to "daughter",
            "Defloration" to "defloration",
            "Demon" to "demon",
            "Demon Girl" to "demon-girl",
            "Dick Growth" to "dick-growth",
            "DILF" to "dilf",
            "Double Penetration" to "double-penetration",
            "Drugs" to "drugs",
            "Drunk" to "drunk",
            "Elf" to "elf",
            "Emotionless Sex" to "emotionless-sex",
            "Exhibitionism" to "exhibitionism",
            "Eyepatch" to "eyepatch",
            "Females Only" to "females-only",
            "Femdom" to "femdom",
            "Filming" to "filming",
            "Fingerin" to "fingerin",
            "Fingering" to "fingering",
            "Foot" to "foot",
            "Footjob" to "footjob",
            "Full Color" to "full-color",
            "Furry" to "furry",
            "Futanari" to "futanari",
            "Garter Belt" to "garter-belt",
            "Gender Bender" to "gender-bender",
            "Ghost" to "ghost",
            "Glasses" to "glasses",
            "Group" to "group",
            "Guro" to "guro",
            "Gyaru" to "gyaru",
            "Hairy" to "hairy",
            "Handjob" to "handjob",
            "Harem" to "harem",
            "Horns" to "horns",
            "Huge Breast" to "huge-breast",
            "Huge Breastm Condom" to "huge-breastm-condom",
            "Huge Penis" to "huge-penis",
            "Humiliation" to "humiliation",
            "Impregnation" to "impregnation",
            "Incest" to "incest",
            "Inflation" to "inflation",
            "Insect" to "insect",
            "Inseki" to "inseki",
            "Inverted Nipples" to "inverted-nipples",
            "Invisible" to "invisible",
            "Kemomi" to "kemomi",
            "Kemomimi" to "kemomimi",
            "Kimono" to "kimono",
            "Lactation" to "lactation",
            "Leotard" to "leotard",
            "Lingerie" to "lingerie",
            "Loli" to "loli",
            "Lolipai" to "lolipai",
            "Maid" to "maid",
            "Males Only" to "males-only",
            "Masturbation" to "masturbation",
            "Miko" to "miko",
            "MILF" to "milf",
            "Mind Break" to "mind-break",
            "Mind Control" to "mind-control",
            "Minigirl" to "minigirl",
            "Miniguy" to "miniguy",
            "Monster" to "monster",
            "Monster Girl" to "monster-girl",
            "Mother" to "mother",
            "Multi-work Series" to "multi-work-series",
            "Muscle" to "muscle",
            "Musscle" to "musscle",
            "Nakadashi" to "nakadashi",
            "Necrophilia" to "necrophilia",
            "Netorare" to "netorare",
            "Niece" to "niece",
            "Nipple Fuck" to "nipple-fuck",
            "Nurse" to "nurse",
            "Old Man" to "old-man",
            "Oyakodon" to "oyakodon",
            "Paizuri" to "paizuri",
            "Pantyhose" to "pantyhose",
            "Possession" to "possession",
            "Pregnant" to "pregnant",
            "Prostitution" to "prostitution",
            "Rape" to "rape",
            "Rimjob" to "rimjob",
            "Scat" to "scat",
            "School Uniform" to "school-uniform",
            "Sex Toys" to "sex-toys",
            "Shemale" to "shemale",
            "Shota" to "shota",
            "Sister" to "sister",
            "Sleeping" to "sleeping",
            "Slime" to "slime",
            "Small Breast" to "small-breast",
            "Snuff" to "snuff",
            "Sole Female" to "sole-female",
            "Sole Male" to "sole-male",
            "Stocking" to "stocking",
            "Story Arc" to "story-arc",
            "Sumata" to "sumata",
            "Sweating" to "sweating",
            "Swimsuit" to "swimsuit",
            "Tanlines" to "tanlines",
            "Tanliness" to "tanliness",
            "Teacher" to "teacher",
            "Tentacles" to "tentacles",
            "Tomboy" to "tomboy",
            "Tomgirl" to "tomgirl",
            "Torture" to "torture",
            "Twins" to "twins",
            "Twintails" to "twintails",
            "Uncensored" to "uncensored",
            "Uncesored" to "uncesored",
            "Unusual Pupils" to "unusual-pupils",
            "Virginity" to "virginity",
            "Webtoon" to "webtoon",
            "Widow" to "widow",
            "X-Ray" to "x-ray",
            "Yandere" to "yandere",
            "Yaoi" to "yaoi",
            "Yuri" to "yuri"
        )
        private const val APP_SECRET = "dfdf72051dbfdc7d76889ebd31324e74"
        private const val SALT =
            "doujindesu-scrapers-cannot-read-this-super-secret-salt-2026-v2"
    }
}
