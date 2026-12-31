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

    private val cache = LruCache<String, List<TranslatedBubble>>(24)

    suspend fun translatePage(rawBitmap: Bitmap): TranslateResult = withContext(Dispatchers.Default) {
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
        val scaled = if (tall) bitmap else scaleDown(bitmap, MAX_DIMENSION)
        val scaleX = bitmap.width.toFloat() / scaled.width
        val scaleY = bitmap.height.toFloat() / scaled.height

        val blocks = if (tall) recognizeTiled(bitmap) else recognize(scaled)
        diag.append(" OCR ${blocks.size} blok/${charCount(blocks)} huruf")
        if (blocks.isEmpty()) {
            return@withContext TranslateResult(emptyList(), diag.toString(), 0, 0, lastOcrError)
        }

        val bubbles = groupBlocks(blocks, scaled.width)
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
                OcrBlock(rect, ordered.joinToString(joiner) { it.text.trim() }, vertical)
            }
            .filter { isLikelyDialogue(it, scaled.width, scaled.height) }

        diag.append(" dialog ${bubbles.size}")
        val result = bubbles.mapNotNull { bubble ->
            val translated = translateText(bubble.text) ?: return@mapNotNull null
            if (translated.isBlank()) return@mapNotNull null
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
        diag.append(" hasil ${result.size} via $lastTranslateRoute")
        if (result.isNotEmpty()) cache.put(key, result)
        TranslateResult(result, diag.toString(), blocks.size, bubbles.size, lastOcrError)
    }

    /**
     * OCR for tall webtoon pages: overlapping horizontal tiles at native
     * width (upscaled when narrow), blocks merged back to page coordinates
     * and de-duplicated across tile overlaps.
     */
    private suspend fun recognizeTiled(bitmap: Bitmap): List<OcrBlock> {
        val tileHeight = min(1800, max(900, (bitmap.width * 1.6f).toInt()))
        val step = (tileHeight * 0.75f).toInt().coerceAtLeast(1)
        val all = mutableListOf<OcrBlock>()
        var top = 0
        while (top < bitmap.height) {
            val height = min(tileHeight, bitmap.height - top)
            if (height < 80) break
            val tile = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, height)
            // Narrow pages read better upscaled; ML Kit likes ~1000px+ width.
            val ocrBitmap = if (tile.width < 1000) {
                val ratio = 1200f / tile.width
                Bitmap.createScaledBitmap(
                    tile,
                    1200,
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


    private suspend fun recognize(bitmap: Bitmap): List<OcrBlock> {
        val latin = latinRecognizer
        val chinese = chineseRecognizer
        val japanese = japaneseRecognizer
        val korean = koreanRecognizer
        try {
            // Latin first: Spanish/English/etc. pages must never lose to a CJK
            // recognizer hallucinating more characters from the artwork.
            val latinBlocks = runOcr(latin, bitmap, rotation = 0)
            val latinChars = charCount(latinBlocks)
            // Clear Latin page (English/Spanish/...): skip the CJK passes.
            // This also keeps tiled OCR of tall pages fast.
            if (latinChars >= 40) return latinBlocks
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
    private fun groupBlocks(blocks: List<OcrBlock>, pageWidth: Int): List<List<OcrBlock>> {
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
                if (RectF.intersects(a, blocks[j].rect)) {
                    parent[find(i)] = find(j)
                }
            }
        }
        return blocks.indices.groupBy { find(it) }.values.map { indexes -> indexes.map { blocks[it] } }
    }

    private fun isLikelyDialogue(block: OcrBlock, pageWidth: Int, pageHeight: Int): Boolean {
        val letters = block.text.count { it.isLetter() }
        if (letters < 2) return false
        val area = block.rect.width() * block.rect.height()
        if (area > pageWidth * pageHeight * 0.45f) return false
        if (block.rect.width() < 12f || block.rect.height() < 12f) return false
        return true
    }

    private suspend fun translateText(text: String): String? {
        val source = detectLanguage(text)
        if (source == TranslateLanguage.INDONESIAN) return text
        // Auto-detect chain: detected language first, then likely Latin
        // fallbacks, so a failed model download never silently drops a page.
        val attempts = listOfNotNull(
            source,
            spanishHeuristic(text)?.let { TranslateLanguage.SPANISH },
            TranslateLanguage.ENGLISH,
            TranslateLanguage.SPANISH,
        ).distinct()
        for (candidate in attempts) {
            val translated = translateWith(candidate, text)
            if (!translated.isNullOrBlank()) {
                lastTranslateRoute = "ML Kit $candidate"
                return translated
            }
        }
        // ML Kit model download fails silently on some phones (no/blocked
        // Play services), which used to drop every bubble. Online fallback
        // with auto source-language detection keeps translation working.
        val online = translateOnline(text)
        if (!online.isNullOrBlank()) {
            lastTranslateRoute = "online"
            return online
        }
        lastTranslateRoute = "ML Kit+online gagal"
        return null
    }

    /** Free Google Translate web endpoint, source language auto-detected. */
    private suspend fun translateOnline(text: String): String? = withContext(Dispatchers.IO) {
        try {
            val query = java.net.URLEncoder.encode(text.take(1200), "UTF-8")
            val url = java.net.URL(
                "https://translate.googleapis.com/translate_a/single" +
                    "?client=gtx&sl=auto&tl=id&dt=t&q=$query",
            )
            val connection = url.openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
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
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(TranslateLanguage.INDONESIAN)
            .build()
        val translator = Translation.getClient(options)
        return try {
            // First use downloads the language model (~30 MB) on device.
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            translator.translate(text).await()
        } catch (e: Exception) {
            null
        } finally {
            translator.close()
        }
    }

    /** Strong Spanish signals that language ID sometimes misses on short text. */
    private fun spanishHeuristic(text: String): Boolean? {
        val lower = " " + text.lowercase() + " "
        if (lower.any { it in "ñ¿¡" }) return true
        val words = listOf(
            " que ", " las ", " los ", " una ", " para ", " con ", " esta ",
            " este ", " hasta ", " cuando ", " donde ", " porque ", " pero ",
            " todas ", " solo ", " horas ", " mañana", " deber", " tengo ",
        )
        return if (words.count { it in lower } >= 2) true else null
    }

    private suspend fun detectLanguage(text: String): String {
        // Script is a stronger signal than language ID for CJK comic text.
        when {
            text.any { it in '\u3040'..'\u30FF' } -> return TranslateLanguage.JAPANESE
            text.any { it in '\uAC00'..'\uD7A3' } -> return TranslateLanguage.KOREAN
            text.any { it in '\u4E00'..'\u9FFF' } -> return TranslateLanguage.CHINESE
        }
        if (spanishHeuristic(text) == true) return TranslateLanguage.SPANISH
        val identifier = LanguageIdentification.getClient()
        return try {
            val code = identifier.identifyLanguage(text).await()
            // "und" (undetermined) and unsupported codes fall back to English.
            TranslateLanguage.fromLanguageTag(code) ?: TranslateLanguage.ENGLISH
        } catch (e: Exception) {
            TranslateLanguage.ENGLISH
        } finally {
            identifier.close()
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

    private const val MAX_DIMENSION = 1800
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
            // Inset keeps the oval inside the bubble instead of over the art.
            val insetX = rect.width() * 0.04f
            val insetY = rect.height() * 0.04f
            val widthPx = max(24f, rect.width() - insetX * 2)
            val heightPx = max(24f, rect.height() - insetY * 2)
            val text = if (showOriginal) bubble.original else bubble.translated
            val fontSize = with(density) {
                val fit = sqrt(widthPx * heightPx / max(8, text.length)) * 0.92f
                min(30f, max(9f, fit)).toSp()
            }
            Box(
                modifier = Modifier
                    .offset { IntOffset((rect.left + insetX).toInt(), (rect.top + insetY).toInt()) }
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
