package com.stylusmemo.app

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.stylusmemo.app.model.BackgroundSpec
import com.stylusmemo.app.ui.common.NoteThumbnailView
import com.stylusmemo.app.ui.editor.EditorView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FirstInkNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun firstStylusStrokeSurvivesImmediateBackAndHomeShowsCommittedNote() {
        val app = instrumentation.targetContext.applicationContext as StylusMemoApp
        val repository = app.noteRepository
        val title = "Ink-${UUID.randomUUID().toString().take(8)}"
        val note = runBlocking { repository.createNote(title, 210f, 297f, BackgroundSpec.defaultGrid()) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var cardBounds: Rect
                waitUntil("Home card") {
                    var found = false
                    scenario.onActivity { activity ->
                        val card = activity.window.decorView.findViewWithTag<NoteThumbnailView>(note.id)
                        if (card != null) {
                            val bounds = Rect()
                            found = card.getGlobalVisibleRect(bounds) && !bounds.isEmpty
                            if (found) cardBounds = bounds
                        }
                    }
                    found
                }
                tap(cardBounds.exactCenterX(), cardBounds.exactCenterY())
                waitUntil("Editor ready") {
                    var ready = false
                    scenario.onActivity { ready = editor(it.window.decorView)?.buildSnapshot()?.note?.id == note.id }
                    ready
                }
                scenario.onActivity { activity ->
                    val editor = checkNotNull(editor(activity.window.decorView))
                    val start = SystemClock.uptimeMillis()
                    val x = editor.width * 0.50f
                    val y = editor.height * 0.50f
                    sendStylus(editor, MotionEvent.ACTION_DOWN, start, 0, x, y)
                    sendStylus(editor, MotionEvent.ACTION_MOVE, start, 12, x + 20, y + 20)
                    sendStylus(editor, MotionEvent.ACTION_UP, start, 24, x + 40, y + 40)
                    activity.onBackPressedDispatcher.onBackPressed()
                }
                waitUntil("Home returned and thumbnail shows saved stroke") {
                    var returned = false
                    scenario.onActivity { activity ->
                        returned = editor(activity.window.decorView) == null &&
                            activity.window.decorView.findViewWithTag<NoteThumbnailView>(note.id)
                                ?.displayedStrokeCount == 1
                    }
                    returned
                }
                val stored = runBlocking { repository.loadStrokes(note.id, 0) }
                assertEquals(1, stored.size)
                assertTrue(stored.single().inputs.size >= 2)
                val committed = repository.library.value!!.notes.first { it.id == note.id }
                assertTrue(committed.updatedAt > note.updatedAt)
            }
        } finally {
            runBlocking { repository.deleteNote(note.id) }
        }
    }

    private fun sendStylus(view: EditorView, action: Int, down: Long, elapsed: Long, x: Float, y: Float) {
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val point = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.7f; size = 1f }
        val event = MotionEvent.obtain(down, down + elapsed, action, 1, arrayOf(props), arrayOf(point),
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    private fun editor(view: View): EditorView? {
        if (view is EditorView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) editor(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun tap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
    }

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(40)
        }
        error("Timed out: $description")
    }
}
