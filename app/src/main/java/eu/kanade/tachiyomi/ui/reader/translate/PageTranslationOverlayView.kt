// Adapted from https://github.com/mannu691/TachiyomiAT
// Copyright TachiyomiAT contributors, Apache License 2.0
// ZulManga v1.18: architecture adapted (overlay as child of the page
// holder, blocks in original-image coordinates, smart font fitting);
// oval shape, casual Indonesian and auto-detect are ZulManga's own.
package eu.kanade.tachiyomi.ui.reader.translate

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Chapter translation results shared with page holders. Keyed by
 * chapter id, then 0-based page index. Bubble rects are relative
 * (0..1) to the original page image, so holders only scale by their
 * own size and the overlay scrolls/zooms with the page naturally.
 */
object TranslationStore {
    data class State(
        val chapterId: Long = -1L,
        val pages: Map<Int, List<TranslatedBubble>> = emptyMap(),
        val hidden: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setChapter(chapterId: Long, pages: Map<Int, List<TranslatedBubble>>) {
        _state.update { it.copy(chapterId = chapterId, pages = pages) }
    }

    fun putPage(chapterId: Long, pageIndex: Int, bubbles: List<TranslatedBubble>) {
        _state.update { current ->
            val base = if (current.chapterId == chapterId) current.pages else emptyMap()
            current.copy(chapterId = chapterId, pages = base + (pageIndex to bubbles))
        }
    }

    fun setHidden(hidden: Boolean) {
        _state.update { it.copy(hidden = hidden) }
    }
}

/**
 * Draws translated bubbles as white ovals inside the original balloons.
 * Added as a child of the page holder (MATCH_PARENT), so no screen
 * coordinates are ever computed and nothing can drift while scrolling.
 */
class PageTranslationOverlayView(context: Context) : View(context) {

    private var bubbles: List<TranslatedBubble> = emptyList()

    private val ovalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
    }

    init {
        isClickable = false
        isFocusable = false
        // v1.20: the page image view is added to the holder AFTER this
        // overlay (ReaderPageImageView.setImage addView), so without a
        // raised Z the opaque page image covered every bubble - progress
        // ran, bubbles existed, nothing was visible (v1.19 video).
        elevation = 24f
        translationZ = 24f
    }

    fun setBubbles(newBubbles: List<TranslatedBubble>) {
        if (bubbles == newBubbles) return
        bubbles = newBubbles
        visibility = if (bubbles.isEmpty()) GONE else VISIBLE
        if (bubbles.isNotEmpty()) bringToFront()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bubbles.isEmpty() || width == 0 || height == 0) return
        for (bubble in bubbles) {
            // Relative rect -> holder pixels. Expand a little so the
            // original lettering is fully covered by the oval.
            val rect = RectF(
                bubble.rect.left * width,
                bubble.rect.top * height,
                bubble.rect.right * width,
                bubble.rect.bottom * height,
            )
            val expandX = rect.width() * 0.14f + 4f
            val expandY = rect.height() * 0.28f + 4f
            rect.inset(-expandX, -expandY)
            rect.left = rect.left.coerceAtLeast(0f)
            rect.top = rect.top.coerceAtLeast(0f)
            rect.right = rect.right.coerceAtMost(width.toFloat())
            rect.bottom = rect.bottom.coerceAtMost(height.toFloat())
            if (rect.width() < 24f || rect.height() < 16f) continue
            canvas.drawOval(rect, ovalPaint)
            drawFittedText(canvas, bubble.translated, rect)
        }
    }

    /** Largest font (binary search) whose wrapped text fits the oval. */
    private fun drawFittedText(canvas: Canvas, text: String, rect: RectF) {
        val innerWidth = (rect.width() * 0.78f).toInt().coerceAtLeast(20)
        val innerHeight = rect.height() * 0.82f
        var low = 8f
        var high = (rect.height() * 0.55f).coerceIn(10f, 64f)
        var best: StaticLayout? = null
        repeat(8) {
            val mid = (low + high) / 2f
            textPaint.textSize = mid
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, textPaint, innerWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.0f)
                .setIncludePad(false)
                .build()
            if (layout.height <= innerHeight) {
                best = layout
                low = mid
            } else {
                high = mid
            }
        }
        val layout = best ?: run {
            textPaint.textSize = 8f
            StaticLayout.Builder
                .obtain(text, 0, text.length, textPaint, innerWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build()
        }
        canvas.save()
        canvas.translate(rect.centerX() - innerWidth / 2f, rect.centerY() - layout.height / 2f)
        layout.draw(canvas)
        canvas.restore()
    }
}
