package com.stylusmemo.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.stylusmemo.app.data.NoteRepository
import com.stylusmemo.app.model.Note
import com.stylusmemo.app.model.PageData
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NoteRepositoryMediaExclusionTest {
    private lateinit var root: File
    private lateinit var repository: NoteRepository
    private val note = Note(title = "media-exclusion", pages = listOf(PageData()))
    private val noteDir get() = File(root, "notes/notes/${note.title}")
    private val assets get() = File(noteDir, "assets")
    private val marker get() = File(assets, ".nomedia")

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = File(app.cacheDir, "media-exclusion-${UUID.randomUUID()}")
        assertTrue(root.mkdirs())
        val context = object : ContextWrapper(app) {
            override fun getExternalFilesDir(type: String?): File = root
            override fun getFilesDir(): File = root
        }
        repository = NoteRepository(context)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun importsCreateOneExactMarkerOnlyInsideAssetsAndPreserveBytes() = runBlocking {
        repository.saveNote(note, listOf(emptyList()))
        val bytes = byteArrayOf(1, 2, 3, 4)
        repeat(2) {
            val name = repository.importAsset(note.id, bytes.inputStream(), "image/png")
            assertArrayEquals(bytes, repository.readAsset(note.id, name))
        }
        assertTrue(marker.isFile)
        assertEquals(0L, marker.length())
        assertEquals(listOf(marker), root.walkTopDown().filter { it.name == ".nomedia" }.toList())
        assertEquals(1, assets.listFiles()!!.count { it.name.startsWith(".nomedia") })
    }

    @Test
    fun existingMarkerDirectoryIsNotReplacedAndImportStillWorks() = runBlocking {
        repository.saveNote(note, listOf(emptyList()))
        assertTrue(marker.mkdirs())
        val bytes = byteArrayOf(5, 6, 7)
        val name = repository.importAsset(note.id, bytes.inputStream(), "image/png")
        assertTrue(marker.isDirectory)
        assertArrayEquals(bytes, repository.readAsset(note.id, name))
    }

    @Test
    fun savingLegacyAssetsRestoresMarkerWithoutChangingImageBytes() = runBlocking {
        repository.saveNote(note, listOf(emptyList()))
        val bytes = byteArrayOf(8, 9, 10)
        val name = repository.importAsset(note.id, bytes.inputStream(), "image/png")
        assertTrue(marker.delete())
        repeat(2) { repository.saveNote(note, listOf(emptyList())) }
        assertTrue(marker.isFile)
        assertEquals(1, assets.listFiles()!!.count { it.name.startsWith(".nomedia") })
        assertArrayEquals(bytes, repository.readAsset(note.id, name))
    }

    @Test
    fun existingSuffixedDocumentIsNeverRenamedOrOverwritten() = runBlocking {
        repository.saveNote(note, listOf(emptyList()))
        assertTrue(assets.mkdirs())
        val collision = File(assets, ".nomedia.bin")
        val sentinel = byteArrayOf(11, 12, 13)
        collision.writeBytes(sentinel)
        val name = repository.importAsset(note.id, sentinel.inputStream(), "image/png")
        repository.saveNote(note, listOf(emptyList()))
        assertTrue(collision.isFile)
        assertArrayEquals(sentinel, collision.readBytes())
        assertFalse(marker.exists())
        assertArrayEquals(sentinel, repository.readAsset(note.id, name))
    }

    @Test
    fun savingWithoutAssetsDoesNotCreateAssetsDirectory() = runBlocking {
        repeat(2) { repository.saveNote(note, listOf(emptyList())) }
        assertFalse(assets.exists())
        assertFalse(root.walkTopDown().any { it.name == ".nomedia" })
    }
}
