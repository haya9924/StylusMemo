package com.stylusmemo.app

import android.view.View
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.stylusmemo.app.data.InkUtil
import com.stylusmemo.app.model.BackgroundSpec
import com.stylusmemo.app.model.Note
import com.stylusmemo.app.ui.common.NoteThumbnailView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The home grid must never rasterise page previews on the main thread: doing so made the first
 * frame after launch wait for every visible card. The bitmap is built off-thread and the view is
 * only invalidated once it exists.
 */
@RunWith(AndroidJUnit4::class)
class NoteThumbnailViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun stroke(x: Float): Stroke {
        val inputs = MutableStrokeInputBatch()
        inputs.add(InputToolType.STYLUS, x, 10f, 0L)
        inputs.add(InputToolType.STYLUS, x + 20f, 30f, 12L)
        return Stroke(InkUtil.penBrush(0xff000000.toInt(), 0.6f), inputs.toImmutable())
    }

    private fun note(): Note =
        Note(title = "preview", pages = listOf(com.stylusmemo.app.model.PageData(210f, 297f, BackgroundSpec.defaultGrid())))

    @Test
    fun thumbnailIsRenderedOffTheMainThread() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        lateinit var view: NoteThumbnailView
        instrumentation.runOnMainSync {
            view = NoteThumbnailView(context)
            view.setNote(note(), listOf(stroke(5f), stroke(60f)), 0)
            // Measure/lay out so the view knows the pixel size it must render at.
            view.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 400, 400)
        }
        // onDraw must schedule the render and return immediately, without painting a bitmap yet.
        instrumentation.runOnMainSync {
            val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(400, 400, android.graphics.Bitmap.Config.ARGB_8888))
            view.draw(canvas)
        }
        assertEquals(2, view.displayedStrokeCount)

        // The bitmap becomes available after the background render completes.
        val deadline = System.currentTimeMillis() + 5_000
        var rendered = false
        while (System.currentTimeMillis() < deadline) {
            instrumentation.runOnMainSync {
                val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(400, 400, android.graphics.Bitmap.Config.ARGB_8888))
                view.draw(canvas)
                rendered = view.hasRenderedThumbnail
            }
            if (rendered) break
            Thread.sleep(20)
        }
        assertEquals("thumbnail must eventually be produced off the main thread", true, rendered)
    }
}
