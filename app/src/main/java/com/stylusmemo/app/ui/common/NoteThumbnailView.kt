package com.stylusmemo.app.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import androidx.ink.strokes.Stroke
import com.stylusmemo.app.model.BackgroundSpec
import com.stylusmemo.app.model.BackgroundType
import com.stylusmemo.app.model.Note
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight preview of a note page: white page, background template and committed strokes.
 * Used on the home screen list. Thumbnails intentionally omit image/PDF backgrounds. The whole
 * page (background + strokes) is baked into one bitmap so scrolling does not re-path strokes.
 */
class NoteThumbnailView @JvmOverloads constructor(
    context: Context,
) : View(context) {

    private var note: Note? = null
    private var strokes: List<Stroke> = emptyList()
    internal val displayedStrokeCount: Int get() = strokes.size
    private var pageIndex: Int = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
    private val shadowPaint = Paint().apply { color = Color.argb(40, 0, 0, 0) }
    private var thumbnail: Bitmap? = null

    /** Pixel width the thumbnail was generated for; a re-render happens when the view differs. */
    private var renderedWidth = 0
    private var renderGeneration = 0
    private var renderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Visible for tests: true once the off-thread bitmap has been published. */
    internal val hasRenderedThumbnail: Boolean get() = thumbnail != null

    fun setNote(note: Note, strokes: List<Stroke>, pageIndex: Int) {
        if (this.note == note && this.strokes === strokes && this.pageIndex == pageIndex) return
        this.note = note
        this.strokes = strokes
        this.pageIndex = pageIndex
        thumbnail = null
        renderedWidth = 0
        renderGeneration++
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleRender()
    }

    override fun onDetachedFromWindow() {
        renderGeneration++
        // Cards are recycled while scrolling; drop any pending render with the view.
        renderScope.cancel()
        renderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) scheduleRender()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = note ?: return
        val page = n.pages.getOrNull(pageIndex) ?: return
        val pad = 4f * resources.displayMetrics.density
        val availW = (width - pad * 2f).coerceAtLeast(1f)
        val availH = (height - pad * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / page.widthMm, availH / page.heightMm)
        val w = page.widthMm * scale
        val h = page.heightMm * scale
        val left = (width - w) / 2f
        val top = (height - h) / 2f

        canvas.drawRect(left + 2f, top + 3f, left + w + 2f, top + h + 3f, shadowPaint)
        canvas.drawRect(left, top, left + w, top + h, paint.apply { color = Color.WHITE })

        if (thumbnail == null) scheduleRender()
        thumbnail?.let {
            canvas.drawBitmap(it, null, Rect(left.toInt(), top.toInt(), (left + w).toInt(), (top + h).toInt()), paint)
        }
    }

    /**
     * Rasterising a page (grid lines, highlighters, hundreds of strokes) used to happen inside
     * onDraw, so a freshly shown grid blocked the first frame for every visible card. Build the
     * bitmap on a background thread and only draw it once it is ready.
     */
    private fun scheduleRender() {
        val n = note ?: return
        if (width <= 0 || height <= 0) return
        val page = n.pages.getOrNull(pageIndex) ?: return
        val pad = 4f * resources.displayMetrics.density
        val availW = (width - pad * 2f).coerceAtLeast(1f)
        val availH = (height - pad * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / page.widthMm, availH / page.heightMm)
        val target = (page.widthMm * scale * 2f).toInt().coerceAtLeast(64)
        if (thumbnail != null && renderedWidth == target) return
        val generation = ++renderGeneration
        val strokesSnapshot = strokes
        val pageSnapshot = page
        renderScope.launch {
            val bmp = runCatching {
                renderBitmap(pageSnapshot.widthMm, pageSnapshot.heightMm, pageSnapshot.background,
                    strokesSnapshot, target)
            }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                if (generation != renderGeneration) {
                    bmp.recycle()
                    return@withContext
                }
                thumbnail?.recycle()
                thumbnail = bmp
                renderedWidth = target
                invalidate()
            }
        }
    }

    private fun renderBitmap(wMm: Float, hMm: Float, bg: BackgroundSpec, strokes: List<Stroke>, maxDim: Int): Bitmap {
        val scale = maxDim / maxOf(wMm, hMm)
        val w = (wMm * scale).toInt().coerceIn(32, 4096)
        val h = (hMm * scale).toInt().coerceIn(32, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        drawBackground(c, bg, wMm, hMm, w, h)
        drawStrokes(c, strokes, w / wMm)
        return bmp
    }

    private fun drawStrokes(c: Canvas, strokes: List<Stroke>, scale: Float) {
        if (strokes.isEmpty()) return
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        for (s in strokes) {
            val batch = s.inputs
            if (batch.size == 0) continue
            strokePaint.color = s.brush.colorIntArgb
            strokePaint.strokeWidth = (s.brush.size * scale).coerceAtLeast(1f)
            path.reset()
            val p0 = batch.get(0)
            path.moveTo(p0.x * scale, p0.y * scale)
            for (k in 1 until batch.size) {
                val p = batch.get(k)
                path.lineTo(p.x * scale, p.y * scale)
            }
            c.drawPath(path, strokePaint)
        }
    }

    private fun drawBackground(c: Canvas, bg: BackgroundSpec, wMm: Float, hMm: Float, wPx: Int, hPx: Int) {
        val scale = wPx / wMm
        when (bg.type) {
            BackgroundType.BLANK -> {}
            BackgroundType.GRID -> {
                val spacing = (bg.spacingMm * scale).coerceAtLeast(1f)
                val minor = Paint().apply { color = bg.minorColorArgb.toInt(); strokeWidth = 1f }
                val major = Paint().apply { color = bg.majorColorArgb.toInt(); strokeWidth = 1.5f }
                var x = spacing
                var step = 1
                while (x < wPx) {
                    c.drawLine(x, 0f, x, hPx.toFloat(), if (bg.majorEvery > 1 && step % bg.majorEvery == 0) major else minor)
                    x += spacing; step++
                }
                x = spacing; step = 1
                while (x < hPx) {
                    c.drawLine(0f, x, wPx.toFloat(), x, if (bg.majorEvery > 1 && step % bg.majorEvery == 0) major else minor)
                    x += spacing; step++
                }
            }
            BackgroundType.RULED -> {
                val spacing = (bg.spacingMm * scale).coerceAtLeast(1f)
                val line = Paint().apply { color = bg.ruledColorArgb.toInt(); strokeWidth = 1f }
                var y = spacing
                while (y < hPx) {
                    c.drawLine(0f, y, wPx.toFloat(), y, line)
                    y += spacing
                }
                if (bg.showMargin) {
                    c.drawLine(bg.marginXMm * scale, 0f, bg.marginXMm * scale, hPx.toFloat(), line)
                }
            }
            BackgroundType.DOT -> {
                val spacing = (bg.spacingMm * scale).coerceAtLeast(2f)
                val dot = Paint().apply { color = bg.dotColorArgb.toInt() }
                var y = spacing
                while (y < hPx) {
                    var x = spacing
                    while (x < wPx) {
                        c.drawCircle(x, y, 0.8f, dot)
                        x += spacing
                    }
                    y += spacing
                }
            }
        }
    }
}
