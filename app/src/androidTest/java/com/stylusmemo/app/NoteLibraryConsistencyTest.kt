package com.stylusmemo.app

import android.content.Context
import android.content.ContextWrapper
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.stylusmemo.app.data.InkUtil
import com.stylusmemo.app.data.NoteRepository
import com.stylusmemo.app.data.StrokeCodec
import com.stylusmemo.app.model.BackgroundSpec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NoteLibraryConsistencyTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var repo: NoteRepository
    private val notesDir get() = File(root, "notes/notes")

    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = File(app.cacheDir, "library-${UUID.randomUUID()}")
        context = object : ContextWrapper(app) {
            override fun getExternalFilesDir(type: String?): File = root
            override fun getFilesDir(): File = root
        }
        repo = NoteRepository(context)
    }

    @After fun cleanup() { root.deleteRecursively() }

    private suspend fun create(title: String, folder: String = "") =
        repo.createNote(title, 210f, 297f, BackgroundSpec.defaultGrid(), folder)

    private fun ink(): List<Stroke> {
        val inputs = MutableStrokeInputBatch()
        inputs.add(InputToolType.STYLUS, 5f, 7f, 0L)
        inputs.add(InputToolType.STYLUS, 7f, 9f, 10L)
        return listOf(Stroke(InkUtil.penBrush(0xff000000.toInt(), 0.5f), inputs.toImmutable()))
    }

    @Test fun committedChangesUpdateLibraryWithoutRescan() = runBlocking {
        repo.refreshLibrary()
        val version = repo.library.value!!.scanVersion
        val note = create("A")
        assertEquals(note, repo.library.value!!.notes.single())
        assertTrue(repo.loadStrokes(note.id, 0).isEmpty())
        val written = ink()
        repo.saveNote(note, listOf(written), requireExisting = true)
        assertNotEquals(note.updatedAt, repo.library.value!!.notes.single().updatedAt)
        assertArrayEquals(StrokeCodec.toBytes(written), StrokeCodec.toBytes(repo.loadStrokes(note.id, 0)))
        repo.renameNote(note.id, "B")
        assertEquals("B", repo.library.value!!.notes.single().title)
        repo.createFolder("Empty")
        assertTrue("Empty" in repo.library.value!!.folders)
        repo.deleteNote(note.id)
        assertTrue(repo.library.value!!.notes.isEmpty())
        assertEquals(version, repo.library.value!!.scanVersion)
    }

    @Test fun physicalMovePreservesIdInkAndAssetsAcrossReopenAndStaleSave() = runBlocking {
        repo.refreshLibrary()
        val note = create("Same")
        val existing = create("Same", "Folder/Nested")
        val ink = ink()
        repo.saveNote(note, listOf(ink), requireExisting = true)
        val bytes = byteArrayOf(1, 3, 5)
        val asset = repo.importAsset(note.id, ByteArrayInputStream(bytes), "image/png")
        repo.setNoteFolder(note.id, "Folder/Nested")
        val afterMove = repo.library.value!!.notes.associateBy { it.id }
        assertEquals("Folder/Nested", afterMove.getValue(note.id).folder)
        assertEquals(existing, afterMove.getValue(existing.id))
        assertFalse(File(notesDir, "Same").exists())
        assertTrue(File(notesDir, "Folder/Nested/Same (2)/assets/$asset").exists())
        repo.saveNote(note, listOf(ink), requireExisting = true)
        val fresh = NoteRepository(context)
        assertEquals("Folder/Nested", fresh.loadNoteOrNull(note.id)?.folder)
        assertArrayEquals(bytes, fresh.readAsset(note.id, asset))
        assertArrayEquals(StrokeCodec.toBytes(ink), StrokeCodec.toBytes(fresh.loadStrokes(note.id, 0)))
        repo.setNoteFolder(note.id, "")
        assertTrue(File(notesDir, "Same (2)").isDirectory)
        assertEquals("", NoteRepository(context).loadNoteOrNull(note.id)?.folder)
    }

    @Test fun failedMoveNeverPublishesDestinationAndScanEvictsExternallyDeletedNote() = runBlocking {
        repo.refreshLibrary()
        val note = create("A")
        File(notesDir, "blocked").writeText("not a folder")
        assertTrue(runCatching { repo.setNoteFolder(note.id, "blocked") }.isFailure)
        assertEquals(note, repo.library.value!!.notes.single())
        assertTrue(File(notesDir, "A").isDirectory)
        assertTrue(File(notesDir, "A").deleteRecursively())
        assertTrue(repo.listNotes().isEmpty())
        assertNull(repo.loadNoteOrNull(note.id))
        assertTrue(runCatching { repo.saveNote(note, listOf(ink()), requireExisting = true) }.isFailure)
        assertFalse(File(notesDir, "A").exists())
    }
}
