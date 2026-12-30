package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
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
import androidx.compose.ui.unit.sp
import com.google.android.gms.tasks.Task
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.DownloadConditions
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

/**
 * On-device comic page translation for ZulManga: ML Kit OCR (Latin, Chinese,
 * Japanese, Korean) plus ML Kit Translate into Indonesian. Vertical CJK text
 * is read by rotating the page 90 degrees, which turns columns into rows.
 */
object PageTranslator {

    private val cache = LruCache<String, List<TranslatedBubble>>(24)

    suspend fun translatePage(bitmap: Bitmap): List<TranslatedBubble> = withContext(Dispatchers.Default) {
        val key = cacheKey(bitmap)
        cache.get(key)?.let { return@withContext it }

        val scaled = scaleDown(bitmap, MAX_DIMENSION)
        val scaleX = bitmap.width.toFloat() / scaled.width
        val scaleY = bitmap.height.toFloat() / scaled.height

        val blocks = recognize(scaled)
        if (blocks.isEmpty()) return@withContext emptyList()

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
        cache.put(key, result)
        result
    }

    private suspend fun recognize(bitmap: Bitmap): List<OcrBlock> {
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val chinese = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        val japanese = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        val recognizers = listOf(latin, chinese, japanese, korean)
        try {
            val candidates = mutableListOf<List<OcrBlock>>()
            candidates += runOcr(latin, bitmap, rotation = 0)
            candidates += runOcr(korean, bitmap, rotation = 0)
            // Vertical CJK columns only read cleanly once rotated into rows.
            for (recognizer in listOf(chinese, japanese)) {
                candidates += runOcr(recognizer, bitmap, rotation = 90)
                candidates += runOcr(recognizer, bitmap, rotation = 270)
            }
            candidates += runOcr(chinese, bitmap, rotation = 0)
            return candidates.maxByOrNull { blocks ->
                blocks.sumOf { block -> block.text.count { !it.isWhitespace() } }
            }.orEmpty()
        } finally {
            recognizers.forEach { it.close() }
        }
    }

    private suspend fun runOcr(recognizer: TextRecognizer, bitmap: Bitmap, rotation: Int): List<OcrBlock> {
        val input = if (rotation == 0) bitmap else rotate(bitmap, rotation.toFloat())
        val text = try {
            recognizer.process(InputImage.fromBitmap(input, 0)).await()
        } catch (e: Exception) {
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
        val source = detectLanguage(text) ?: return null
        if (source == TranslateLanguage.INDONESIAN) return text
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

    private suspend fun detectLanguage(text: String): String? {
        // Script is a stronger signal than language ID for CJK comic text.
        when {
            text.any { it in '\u3040'..'\u30FF' } -> return TranslateLanguage.JAPANESE
            text.any { it in '\uAC00'..'\uD7A3' } -> return TranslateLanguage.KOREAN
            text.any { it in '\u4E00'..'\u9FFF' } -> return TranslateLanguage.CHINESE
        }
        val identifier = LanguageIdentification.getClient()
        return try {
            val code = identifier.identifyLanguage(text).await()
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
