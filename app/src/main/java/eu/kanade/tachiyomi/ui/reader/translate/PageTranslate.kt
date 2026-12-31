// Adapted from https://github.com/mannu691/TachiyomiAT (smartMergeBlocks architecture)
// Copyright TachiyomiAT contributors, Apache License 2.0
package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.google.android.gms.tasks.Task
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One translated speech bubble, in screen pixels of the captured page. */
data class TranslatedBubble(
    val rect: RectF,
    val original: String,
    val translated: String,
)

private data class OcrBlock(val rect: RectF, val text: String, val vertical: Boolean)

/** Bubbles plus a human-readable diagnostic for the failure toast. */
data class TranslateResult(
    val bubbles: List<TranslatedBubble>,
    val diagnostic: String,
    val ocrBlocks: Int = 0,
    val dialogCount: Int = 0,
    val error: String? = null,
)

/**
 * On-device comic page translation for ZulManga: ML Kit OCR (Latin, Chinese,
 * Japanese, Korean) plus ML Kit Translate into Indonesian. Vertical CJK text
 * is read by rotating the page 90 degrees, which turns columns into rows.
 */
object PageTranslator {

    private val cache = LruCache<String, List<TranslatedBubble>>(128)
    private val textCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun translatePage(rawBitmap: Bitmap, fastVisible: Boolean = false): TranslateResult = withContext(Dispatchers.Default) {
        // ML Kit rejects some decoded configs (HARDWARE/RGB_565 on some
        // devices); always OCR an ARGB_8888 copy.
        val bitmap = if (rawBitmap.config == Bitmap.Config.ARGB_8888) {
            rawBitmap
        } else {
            rawBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: rawBitmap
        }
        lastOcrError = null
        val key = cacheKey(bitmap)
        cache.get(key)?.let { return@withContext TranslateResult(it, "cache") }
        val diag = StringBuilder("bitmap ${bitmap.width}x${bitmap.height}")

        // Tall webtoon pages (e.g. 720x12000) must NOT be scaled down by
        // their longest side: that shrinks the width to ~130px and OCR reads
        // nothing (v1.9: 0 bubbles on Manhwa18.cc, 15/15 pages loaded).
        // Slice them into overlapping tiles at native width instead.
        val tall = bitmap.height > bitmap.width * 1.8f
        val scaled = if (tall) bitmap else scaleDown(bitmap, if (fastVisible) 1000 else MAX_DIMENSION)
        val scaleX = bitmap.width.toFloat() / scaled.width
        val scaleY = bitmap.height.toFloat() / scaled.height

        val blocks = if (tall && !fastVisible) recognizeTiled(bitmap) else recognize(scaled, latinOnly = fastVisible)
        diag.append(" OCR ${blocks.size} blok/${charCount(blocks)} huruf")
        if (blocks.isEmpty()) {
            return@withContext TranslateResult(emptyList(), diag.toString(), 0, 0, lastOcrError)
        }

        val bubbles = smartMergeBlocks(blocks, scaled.width)
            .map { group ->
                val rect = RectF(group.first().rect)
                group.drop(1).forEach { rect.union(it.rect) }
                val vertical = group.any { it.vertical }
                val ordered = if (vertical) {
                    group.sortedWith(compareByDescending<OcrBlock> { it.rect.centerX() }.thenBy { it.rect.centerY() })
                } else {
                    group.sortedWith(compareBy<OcrBlock> { it.rect.top }.thenBy { it.rect.left })
                }
                val joiner = if (vertical) "" else " "
                OcrBlock(rect, cleanOcrText(ordered.joinToString(joiner) { it.text.trim() }), vertical)
            }
            .filter { isLikelyDialogue(it, scaled.width, scaled.height) }

        diag.append(" dialog ${bubbles.size}")
        // v1.13: one batched translation for the whole page instead of a
        // sequential request (and translator setup) per bubble.
        val translations = translateTexts(bubbles.map { dedupeClauses(it.text) })
        val result = bubbles.mapIndexedNotNull { i, bubble ->
            val translated = translations.getOrNull(i) ?: return@mapIndexedNotNull null
            if (translated.isBlank()) return@mapIndexedNotNull null
            TranslatedBubble(
                rect = RectF(
                    bubble.rect.left * scaleX,
                    bubble.rect.top * scaleY,
                    bubble.rect.right * scaleX,
                    bubble.rect.bottom * scaleY,
                ),
                original = bubble.text,
                translated = translated,
            )
        }
        val dedupedResult = dedupeResultBubbles(result)
        diag.append(" hasil ${dedupedResult.size} via $lastTranslateRoute")
        if (dedupedResult.isNotEmpty()) cache.put(key, dedupedResult)
        TranslateResult(dedupedResult, diag.toString(), blocks.size, bubbles.size, lastOcrError)
    }

    /**
     * OCR for tall webtoon pages: overlapping horizontal tiles at native
     * width (upscaled when narrow), blocks merged back to page coordinates
     * and de-duplicated across tile overlaps.
     */
    private suspend fun recognizeTiled(bitmap: Bitmap): List<OcrBlock> {
        val tileHeight = min(1600, max(1000, (bitmap.width * 1.8f).toInt()))
        val step = (tileHeight * 0.82f).toInt().coerceAtLeast(1)
        val all = mutableListOf<OcrBlock>()
        var top = 0
        while (top < bitmap.height) {
            val height = min(tileHeight, bitmap.height - top)
            if (height < 80) break
            val tile = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, height)
            // Narrow pages read better upscaled; ML Kit likes ~1000px+ width.
            val ocrBitmap = if (tile.width < 850) {
                val ratio = 1000f / tile.width
                Bitmap.createScaledBitmap(
                    tile,
                    1000,
                    (tile.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                tile
            }
            val sx = tile.width.toFloat() / ocrBitmap.width
            val sy = tile.height.toFloat() / ocrBitmap.height
            recognize(ocrBitmap).forEach { block ->
                all += block.copy(
                    rect = RectF(
                        block.rect.left * sx,
                        block.rect.top * sy + top,
                        block.rect.right * sx,
                        block.rect.bottom * sy + top,
                    ),
                )
            }
            if (top + height >= bitmap.height) break
            top += step
        }
        // De-duplicate blocks found twice in tile overlaps.
        val deduped = mutableListOf<OcrBlock>()
        for (block in all.sortedBy { it.rect.top }) {
            val duplicate = deduped.any { kept ->
                kept.text == block.text &&
                    kotlin.math.abs(kept.rect.centerX() - block.rect.centerX()) < bitmap.width * 0.08f &&
                    kotlin.math.abs(kept.rect.centerY() - block.rect.centerY()) < tileHeight * 0.15f
            }
            if (!duplicate) deduped += block
        }
        return deduped
    }

    @Volatile
    private var lastTranslateRoute: String = "-"

    /** First OCR exception of the current page, surfaced in the toast. */
    @Volatile
    var lastOcrError: String? = null
        private set

    // Recognizers are expensive native detectors. v1.10 created and closed
    // all four for EVERY tile of EVERY page, which can throw / exhaust
    // native resources on low-RAM phones (62/62 pages "gagal" in v1.10
    // toast: loaded fine, then translate threw). Keep singletons for the
    // process lifetime; ML Kit clients are thread-safe for process().
    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val chineseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val japaneseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }


    private suspend fun recognize(bitmap: Bitmap, latinOnly: Boolean = false): List<OcrBlock> {
        val latin = latinRecognizer
        val chinese = chineseRecognizer
        val japanese = japaneseRecognizer
        val korean = koreanRecognizer
        try {
            // Latin first: Spanish/English/etc. pages must never lose to a CJK
            // recognizer hallucinating more characters from the artwork.
            val latinBlocks = runOcr(latin, bitmap, rotation = 0)
            val latinChars = charCount(latinBlocks)
            // v1.16 visible-page fast path: Latin only, no CJK passes or
            // contrast retries (chapter job still runs the full pipeline).
            if (latinOnly) return latinBlocks
            // Clear Latin page (English/Spanish/...): skip the CJK passes.
            // This also keeps tiled OCR of tall pages fast.
            if (latinChars >= 20) return latinBlocks
            val candidates = mutableListOf<List<OcrBlock>>()
            candidates += runOcr(korean, bitmap, rotation = 0)
            // Vertical CJK columns only read cleanly once rotated into rows.
            for (recognizer in listOf(chinese, japanese)) {
                candidates += runOcr(recognizer, bitmap, rotation = 90)
                candidates += runOcr(recognizer, bitmap, rotation = 270)
            }
            candidates += runOcr(chinese, bitmap, rotation = 0)
            val bestOther = candidates.maxByOrNull { charCount(it) }.orEmpty()
            if (latinChars >= 20 && latinChars >= charCount(bestOther) / 2) {
                return latinBlocks
            }
            val best = if (latinChars >= charCount(bestOther)) latinBlocks else bestOther
            if (charCount(best) >= 20) return best

            // Weak/empty result: retry Latin on a contrast-boosted upscale and
            // on overlapping page halves, which rescues big comic lettering
            // that full-page detection sometimes skips.
            val boosted = contrastBoost(bitmap)
            val retries = mutableListOf<List<OcrBlock>>()
            retries += runOcr(latin, boosted, rotation = 0).map { block ->
                val sx = bitmap.width.toFloat() / boosted.width
                val sy = bitmap.height.toFloat() / boosted.height
                block.copy(
                    rect = RectF(
                        block.rect.left * sx, block.rect.top * sy,
                        block.rect.right * sx, block.rect.bottom * sy,
                    ),
                )
            }
            val half = (bitmap.height * 0.55f).toInt().coerceAtLeast(1)
            for (top in listOf(0, bitmap.height - half)) {
                val crop = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, half)
                retries += runOcr(latin, crop, rotation = 0).map { block ->
                    block.copy(
                        rect = RectF(
                            block.rect.left, block.rect.top + top,
                            block.rect.right, block.rect.bottom + top,
                        ),
                    )
                }
            }
            val bestRetry = retries.maxByOrNull { charCount(it) }.orEmpty()
            return if (charCount(bestRetry) > charCount(best)) bestRetry else best
        } catch (e: Exception) {
            if (lastOcrError == null) {
                lastOcrError = e.javaClass.simpleName + ": " + (e.message ?: "-")
            }
            return emptyList()
        }
    }

    private fun charCount(blocks: List<OcrBlock>): Int =
        blocks.sumOf { block -> block.text.count { !it.isWhitespace() } }

    /** Grayscale + contrast upscale so faint/small lettering reads better. */
    private fun contrastBoost(bitmap: Bitmap): Bitmap {
        val scale = if (max(bitmap.width, bitmap.height) < 1600) 1.5f else 1f
        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val matrix = ColorMatrix().apply {
            setSaturation(0f)
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.6f, 0f, 0f, 0f, -70f,
                        0f, 1.6f, 0f, 0f, -70f,
                        0f, 0f, 1.6f, 0f, -70f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
        Canvas(out).drawBitmap(bitmap, null, Rect(0, 0, width, height), paint)
        return out
    }

    private suspend fun runOcr(recognizer: TextRecognizer, bitmap: Bitmap, rotation: Int): List<OcrBlock> {
        val input = if (rotation == 0) bitmap else rotate(bitmap, rotation.toFloat())
        val text = try {
            recognizer.process(InputImage.fromBitmap(input, 0)).await()
        } catch (e: Exception) {
            if (lastOcrError == null) {
                lastOcrError = e.javaClass.simpleName + ": " + (e.message ?: "-")
            }
            return emptyList()
        }
        return text.textBlocks.mapNotNull { block ->
            val box = block.boundingBox ?: return@mapNotNull null
            val content = block.text.trim()
            if (content.isEmpty()) return@mapNotNull null
            OcrBlock(
                rect = mapRectBack(box, rotation, bitmap.width, bitmap.height),
                text = content,
                vertical = rotation != 0,
            )
        }
    }

    /** Maps a rect found on the rotated bitmap back to original page coordinates. */
    private fun mapRectBack(box: Rect, rotation: Int, width: Int, height: Int): RectF {
        return when (rotation) {
            // Bitmap rotated 90 CW for OCR: (x, y) there is (y, height - x) here.
            90 -> RectF(
                box.top.toFloat(),
                height - box.right.toFloat(),
                box.bottom.toFloat(),
                height - box.left.toFloat(),
            )
            // Bitmap rotated 270 CW for OCR: (x, y) there is (width - y, x) here.
            270 -> RectF(
                width - box.bottom.toFloat(),
                box.left.toFloat(),
                width - box.top.toFloat(),
                box.right.toFloat(),
            )
            else -> RectF(box)
        }
    }

    /** Merges OCR blocks that sit close together into one speech bubble. */
    // Adapted from TachiyomiAT smartMergeBlocks (Apache-2.0): merge blocks
    // of similar width, close x, sequential y into one balloon, plus
    // ZulManga proximity grouping.
    private fun smartMergeBlocks(blocks: List<OcrBlock>, pageWidth: Int): List<List<OcrBlock>> {
        val gap = pageWidth * 0.035f
        val parent = IntArray(blocks.size) { it }
        fun find(i: Int): Int {
            var root = i
            while (parent[root] != root) root = parent[root]
            return root
        }
        for (i in blocks.indices) {
            for (j in i + 1 until blocks.size) {
                val a = RectF(blocks[i].rect).apply { inset(-gap, -gap) }
                val bi = blocks[i].rect
                val bj = blocks[j].rect
                val similarWidth = kotlin.math.abs(bi.width() - bj.width()) <
                    0.45f * maxOf(bi.width(), bj.width())
                val closeX = kotlin.math.abs(bi.centerX() - bj.centerX()) < pageWidth * 0.22f
                val sequentialY = kotlin.math.abs(bi.centerY() - bj.centerY()) <
                    maxOf(bi.height(), bj.height()) * 2.2f + gap
                if (RectF.intersects(a, blocks[j].rect) ||
                    (similarWidth && closeX && sequentialY)
                ) {
                    parent[find(i)] = find(j)
                }
            }
        }
        return blocks.indices.groupBy { find(it) }.values.map { indexes -> indexes.map { blocks[it] } }
    }

    /** v1.17: strip page-indicator / hash garbage OCR tokens. */
    private fun cleanOcrText(text: String): String {
        return text.split(Regex("\\s+")).filter { token ->
            val w = token.trim('.', ',', '!', '?')
            !w.matches(Regex("\\d+/\\d+")) &&
                !w.matches(Regex("(?i)(?=.*\\d)[0-9a-f]{5,}")) &&
                !w.matches(Regex("(?i)\\d+[a-z]{2,}\\d*")) &&
                !w.matches(Regex("(?i)[a-z]*\\d+[a-z]+\\d+"))
        }.joinToString(" ").trim()
    }

    private fun dedupeResultBubbles(list: List<TranslatedBubble>): List<TranslatedBubble> {
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
        val kept = mutableListOf<TranslatedBubble>()
        for (b in list) {
            val dup = kept.any { k ->
                val inter = RectF(k.rect)
                val overlaps = inter.intersect(b.rect) &&
                    inter.width() * inter.height() >
                    0.30f * min(k.rect.width() * k.rect.height(), b.rect.width() * b.rect.height())
                overlaps || (norm(k.original) == norm(b.original) &&
                    kotlin.math.abs(k.rect.centerX() - b.rect.centerX()) < k.rect.width())
            }
            if (!dup) kept += b
        }
        return kept
    }

    private fun isLikelyDialogue(block: OcrBlock, pageWidth: Int, pageHeight: Int): Boolean {
        val text = block.text.trim()
        // v1.17: page indicator / progress chip / hash garbage.
        if (text.matches(Regex(".*\\b\\d+\\s*/\\s*\\d+\\b.*")) &&
            text.count { it.isLetter() } < 12
        ) return false
        if (text.split(Regex("\\s+")).any { it.matches(Regex("(?i)(?=.*\\d)[0-9a-f]{6,}")) }) return false
        val letters = text.count { it.isLetter() }
        if (letters < 2) return false
        val area = block.rect.width() * block.rect.height()
        if (area > pageWidth * pageHeight * 0.45f) return false
        if (block.rect.width() < 12f || block.rect.height() < 12f) return false
        // v1.13: drop sound-effect lettering drawn on the artwork (STEP,
        // THUD, ...) that OCR picks up outside speech bubbles.
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        val small = block.rect.height() < pageWidth * 0.045f
        val mostlySymbols = text.count { !it.isLetterOrDigit() && !it.isWhitespace() } > letters / 2
        if (mostlySymbols) return false
        val upper = text.count { it.isUpperCase() }
        val lower = text.count { it.isLowerCase() }
        if (words.size == 1 && upper >= 3 && lower == 0 && small) return false
        if (words.size == 1 && letters <= 4 && small &&
            text.lowercase().trim('.', '!', '?', ',') !in SHORT_DIALOGUE
        ) return false
        if (small && letters < 6 && words.size < 3) return false
        // v1.14: scanlation credits page garbage (Discord links, staff
        // lists) is not dialogue.
        val lowerText = text.lowercase()
        if (CREDIT_MARKERS.any { lowerText.contains(it) }) return false
        // v1.18: clear multi-word sentences are dialogue even when small
        // or all-caps (THAT'LL BE IT FOR TODAY was filtered in v1.17).
        if (words.size >= 3 && letters >= 8) return true
        return true
    }

    private val CREDIT_MARKERS = listOf(
        "discord", "gg/", ".gg", "http", "www.", "staff", "translator:",
        "proofreader", "typesetter", "cleaner:", "redrawer", "scanlator",
        "do not repost", "read at", "support the author",
        "menerjemahkan chapter", "terjemah chapter", "balon,", "halaman termuat",
    )

    private val SHORT_DIALOGUE = setOf(
        "ya", "iya", "tidak", "no", "yes", "hah", "eh", "oh", "ah", "hmm",
        "apa", "siapa", "kenapa", "tunggu", "stop", "oke", "ok", "baik",
    )

    // Translator clients + model downloads are cached per language for the
    // process lifetime; v1.12 recreated a translator and re-checked the
    // model download for every bubble of every page.
    private val translators = java.util.concurrent.ConcurrentHashMap<String, com.google.mlkit.nl.translate.Translator>()
    private val mlKitUnavailable = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val mlKitReady = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val languageIdentifier by lazy { LanguageIdentification.getClient() }

    /**
     * Translates all bubbles of a page in one go: language is detected once,
     * ML Kit clients are reused, and the online fallback sends ONE request
     * with separator-joined bubbles instead of one request per bubble.
     */
    private suspend fun translateTexts(texts: List<String>): List<String?> {
        if (texts.isEmpty()) return emptyList()
        if (texts.all { textCache.containsKey(it) }) {
            return texts.map { textCache[it] }
        }
        val sample = texts.joinToString(" ").take(400)
        val source = detectLanguage(sample)
        if (source == TranslateLanguage.INDONESIAN) {
            return texts.map { casualize(dedupeClauses(it)) }.also { out -> texts.forEachIndexed { i, t -> textCache[t] = out[i] } }
        }
        val attempts = listOfNotNull(
            spanishHeuristic(sample)?.let { TranslateLanguage.SPANISH },
            source,
            TranslateLanguage.ENGLISH,
            TranslateLanguage.SPANISH,
        ).distinct()
        for (candidate in attempts) {
            if (candidate in mlKitUnavailable) continue
            val out = coroutineScope {
                texts.map { t -> async { translateWith(candidate, t) } }
                    .map { it.await() }
            }
            if (out.all { !it.isNullOrBlank() } &&
                out.indices.any { i -> out[i]!!.trim().lowercase() != texts[i].trim().lowercase() }
            ) {
                lastTranslateRoute = "ML Kit $candidate"
                return out.map { casualize(dedupeClauses(it!!)) }.also { done -> texts.forEachIndexed { i, t -> textCache[t] = done[i] } }
            }
            // Model missing/blocked: remember it so later pages go straight
            // online instead of retrying a failing download per bubble.
            mlKitUnavailable += candidate
        }
        val online = translateOnlineBatch(texts)
        if (online != null) {
            lastTranslateRoute = "online batch"
            return online.map { it?.let { t -> casualize(dedupeClauses(t)) } }.also { done -> texts.forEachIndexed { i, t -> done[i]?.let { textCache[t] = it } } }
        }
        lastTranslateRoute = "ML Kit+online gagal"
        return texts.map { null }
    }

    /** One online request for the whole page; separator survives MT. */
    private suspend fun translateOnlineBatch(texts: List<String>): List<String?>? {
        val joined = texts.joinToString("\n@@@\n")
        val body = translateOnline(joined) ?: return null
        val parts = body.split(Regex("\\s*@@@\\s*"))
        if (parts.size == texts.size) return parts.map { it.trim().ifBlank { null } }
        // Separator mangled: fall back to per-bubble requests.
        return texts.map { translateOnline(it) }
    }

    /** Free Google Translate web endpoint, source language auto-detected. */
    private suspend fun translateOnline(text: String): String? = withContext(Dispatchers.IO) {
        try {
            val query = java.net.URLEncoder.encode(text.take(4000), "UTF-8")
            val url = java.net.URL(
                "https://translate.googleapis.com/translate_a/single" +
                    "?client=gtx&sl=auto&tl=id&dt=t&q=$query",
            )
            val connection = url.openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 6000
            connection.readTimeout = 6000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val sentences = org.json.JSONArray(body).getJSONArray(0)
            buildString {
                for (i in 0 until sentences.length()) {
                    append(sentences.getJSONArray(i).optString(0))
                }
            }.trim().ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun translateWith(source: String, text: String): String? {
        val translator = translators.getOrPut(source) {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(TranslateLanguage.INDONESIAN)
                    .build(),
            )
        }
        return try {
            if (source !in mlKitReady) {
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                mlKitReady += source
            }
            translator.translate(text).await()
        } catch (e: Exception) {
            null
        }
    }

    /** Drops repeated clauses ("...bangunkah Haesong? Dan bangun Haesong?"). */
    private fun dedupeClauses(text: String): String {
        val clauses = text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (clauses.size < 2) return text.trim()
        val kept = mutableListOf<String>()
        val keptWords = mutableListOf<Set<String>>()
        for (clause in clauses) {
            val words = clause.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length > 2 }.toSet()
            val duplicate = keptWords.any { prev ->
                words.isNotEmpty() && (prev.containsAll(words) ||
                    words.intersect(prev).size >= (words.size * 0.8f).coerceAtLeast(1f))
            }
            if (!duplicate) {
                kept += clause
                keptWords += words
            }
        }
        return kept.joinToString(" ")
    }

    /**
     * Casual Indonesian post-processing: MT output is formal ("Bisakah Anda
     * naik..."), comics read better as "Bisa nggak kamu naik...". This is a
     * word-level rewrite, so it cannot fully rephrase stiff MT sentences.
     */
    private fun casualize(text: String): String {
        var out = text
        val rules = listOf(
            Regex("(?i)\\bbisakah anda\\b") to "bisa nggak kamu",
            Regex("(?i)\\bapakah anda\\b") to "kamu",
            Regex("(?i)\\bapakah kamu\\b") to "kamu",
            Regex("\\bAnda\\b") to "kamu",
            Regex("\\banda\\b") to "kamu",
            Regex("\\bSaya\\b") to "Aku",
            Regex("\\bsaya\\b") to "aku",
            Regex("\\bTidak\\b") to "Nggak",
            Regex("\\btidak\\b") to "nggak",
            Regex("\\bBagaimana\\b") to "Gimana",
            Regex("\\bbagaimana\\b") to "gimana",
            Regex("\\bMengapa\\b") to "Kenapa",
            Regex("\\bmengapa\\b") to "kenapa",
            Regex("\\bsedang\\b") to "lagi",
            Regex("\\bSedang\\b") to "Lagi",
            Regex("\\bakan\\b") to "bakal",
            Regex("\\bAkan\\b") to "Bakal",
            Regex("\\bingin\\b") to "pengen",
            Regex("\\bIngin\\b") to "Pengen",
            Regex("\\bmohon\\b") to "tolong",
            Regex("\\bMohon\\b") to "Tolong",
            Regex("\\btersebut\\b") to "itu",
            Regex("\\bsangat\\b") to "banget",
            Regex("\\bSangat\\b") to "Banget",
            Regex("\\bbelum\\b") to "belum",
            Regex("\\bSilakan\\b") to "Ayo",
            Regex("\\bsilakan\\b") to "ayo",
        )
        for ((regex, replacement) in rules) out = regex.replace(out, replacement)
        // Re-capitalize sentence starts after replacements.
        out = Regex("(^|[.!?]\\s+)([a-z])").replace(out) { m ->
            m.groupValues[1] + m.groupValues[2].uppercase()
        }
        return out
    }

    /** Strong Spanish signals that language ID sometimes misses on short text. */
    private fun spanishHeuristic(text: String): Boolean? {
        val lower = " " + text.lowercase() + " "
        if (lower.any { it in "ñ¿¡" }) return true
        val words = listOf(
            " que ", " las ", " los ", " una ", " para ", " con ", " esta ",
            " este ", " hasta ", " cuando ", " donde ", " porque ", " pero ",
            " todas ", " solo ", " horas ", " mañana", " deber", " tengo ",
            " empu", " pueden ", " siguiente ", " tren", " metanse", " adentro",
            " mas ", " más ", " vamos ", " quiero ", " tienes ", " donde ",
            " estacion", " estación", " puerta", " cuidado", " espera",
        )
        if (words.any { it in lower }) return true
        if (lower.any { it in "áéíóú" }) return true
        return null
    }

    private suspend fun detectLanguage(text: String): String {
        // Script is a stronger signal than language ID for CJK comic text.
        when {
            text.any { it in '\u3040'..'\u30FF' } -> return TranslateLanguage.JAPANESE
            text.any { it in '\uAC00'..'\uD7A3' } -> return TranslateLanguage.KOREAN
            text.any { it in '\u4E00'..'\u9FFF' } -> return TranslateLanguage.CHINESE
        }
        if (spanishHeuristic(text) == true) return TranslateLanguage.SPANISH
        return try {
            val code = languageIdentifier.identifyLanguage(text).await()
            // "und" (undetermined) and unsupported codes fall back to English.
            TranslateLanguage.fromLanguageTag(code) ?: TranslateLanguage.ENGLISH
        } catch (e: Exception) {
            TranslateLanguage.ENGLISH
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val largest = max(bitmap.width, bitmap.height)
        if (largest <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / largest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun rotate(bitmap: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun cacheKey(bitmap: Bitmap): String {
        // Sample the middle of the page so page indicators do not bust the cache.
        var hash = bitmap.width * 31 + bitmap.height
        val stepX = max(1, bitmap.width / 16)
        val stepY = max(1, bitmap.height / 16)
        var x = bitmap.width / 4
        while (x < bitmap.width * 3 / 4) {
            var y = bitmap.height / 4
            while (y < bitmap.height * 3 / 4) {
                hash = hash * 31 + bitmap.getPixel(x, y)
                y += stepY
            }
            x += stepX
        }
        return hash.toString()
    }

    private const val MAX_DIMENSION = 1400
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result -> continuation.resume(result) }
    addOnFailureListener { error -> continuation.resumeWithException(error) }
    addOnCanceledListener { continuation.cancel() }
}

/**
 * Draws each translation as a white oval fitted inside its original speech
 * bubble, so artwork outside the bubbles is never covered. Tapping a bubble
 * toggles between the translation and the original text.
 */
@Composable
fun TranslationOverlay(bubbles: List<TranslatedBubble>, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    Box(modifier = modifier.fillMaxSize()) {
        bubbles.forEach { bubble ->
            var showOriginal by remember(bubble) { mutableStateOf(false) }
            val rect = bubble.rect
            // OCR rect is only the text block; expand the oval so it covers
            // the original lettering fully instead of leaving English
            // peeking out around the edges (v1.12 screenshot).
            val expandX = rect.width() * 0.16f + 6f
            val expandY = rect.height() * 0.30f + 6f
            val widthPx = max(32f, rect.width() + expandX * 2)
            val heightPx = max(32f, rect.height() + expandY * 2)
            val text = if (showOriginal) bubble.original else bubble.translated
            val fontSize = with(density) {
                val fit = sqrt(widthPx * heightPx / max(8, text.length)) * 0.92f
                min(30f, max(9f, fit)).toSp()
            }
            Box(
                modifier = Modifier
                    .offset { IntOffset((rect.left - expandX).toInt(), (rect.top - expandY).toInt()) }
                    .size(with(density) { widthPx.toDp() }, with(density) { heightPx.toDp() })
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.96f))
                    .clickable { showOriginal = !showOriginal }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    color = Color.Black,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    lineHeight = fontSize * 1.15f,
                )
            }
        }
    }
}
