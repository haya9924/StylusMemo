package com.stylusmemo.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.stylusmemo.app.data.NoteRepository
import com.stylusmemo.app.model.BackgroundSpec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * The note list must be renderable straight after launch, before the (possibly slow) scan of the
 * notes tree. These tests pin the contract the home screen relies on.
 */
@RunWith(AndroidJUnit4::class)
class NoteRepositoryStartupCacheTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var repo: NoteRepository

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = File(app.cacheDir, "startup-cache-${UUID.randomUUID()}")
        assertTrue(root.mkdirs())
        context = object : ContextWrapper(app) {
            override fun getExternalFilesDir(type: String?): File = root
            override fun getFilesDir(): File = root
        }
        repo = NoteRepository(context)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun cacheFile() = File(root, "library-cache.json")

    /** The cache is written asynchronously; poll briefly instead of sleeping a fixed time. */
    private fun awaitCache() {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (cacheFile().isFile && cacheFile().length() > 0) return
            Thread.sleep(20)
        }
        throw AssertionError("library cache was not persisted: ${cacheFile().absolutePath}")
    }

    /**
     * A mutation schedules its cache write asynchronously (coalesced, off the storage lock), so
     * poll the file contents instead of assuming a fixed delay is enough.
     */
    private fun awaitPersisted(contains: String?, absent: String? = null) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val text = if (cacheFile().isFile) cacheFile().readText() else ""
            val okContains = contains == null || text.contains(contains)
            val okAbsent = absent == null || !text.contains(absent)
            if (okContains && okAbsent) return
            Thread.sleep(20)
        }
        throw AssertionError("cache did not reach the expected state (contains=$contains absent=$absent)")
    }

    /** Waits until the cache file is gone (a root switch must also defeat an in-flight write). */
    private fun awaitNoCache() {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (!cacheFile().exists()) return
            Thread.sleep(20)
        }
        throw AssertionError("cache should have been deleted: " + cacheFile().absolutePath)
    }

    @Test
    fun cachedLibraryRendersWithoutScanningAndSurvivesRestart() = runBlocking {
        repo.refreshLibrary()
        val note = repo.createNote("起動テスト", 210f, 297f, BackgroundSpec.defaultGrid(), "仕事/資料")
        awaitCache()
        awaitPersisted(contains = note.id)

        // A fresh repository with an empty cache in memory: this is the cold-start path.
        val cold = NoteRepository(context)
        val cached = cold.loadCachedLibrary()
        assertNotNull("cold start should serve the persisted snapshot", cached)
        assertEquals(listOf(note.id), cached!!.notes.map { it.id })
        assertEquals("起動テスト", cached.notes.single().title)
        assertEquals("仕事/資料", cached.notes.single().folder)
        assertEquals(listOf("仕事/資料"), cached.folders)
    }

    @Test
    fun mutationIsReflectedInNextColdStart() = runBlocking {
        repo.refreshLibrary()
        val note = repo.createNote("A", 210f, 297f, BackgroundSpec.defaultGrid())
        awaitPersisted(contains = note.id)
        val second = repo.createNote("B", 210f, 297f, BackgroundSpec.defaultGrid())
        awaitPersisted(contains = second.id)
        repo.setNoteFolder(note.id, "移した")
        awaitPersisted(contains = "移した")
        repo.deleteNote(note.id)
        awaitPersisted(contains = null, absent = note.id)

        val titles = NoteRepository(context).loadCachedLibrary()!!.notes.map { it.title }
        assertEquals(listOf("B"), titles)
    }

    @Test
    fun corruptOrStaleCacheNeverBreaksStartup() = runBlocking {
        repo.refreshLibrary()
        val seeded = repo.createNote("A", 210f, 297f, BackgroundSpec.defaultGrid())
        awaitPersisted(contains = seeded.id)

        // Truncated JSON: must look like "no cache" and the scan must still work.
        cacheFile().writeText("{\"notes\":[")
        val corrupt = NoteRepository(context)
        assertNull(corrupt.loadCachedLibrary())
        assertEquals(1, corrupt.refreshLibrary().notes.size)
        // The scan rewrites the cache asynchronously; the truncated stub must be fully replaced.
        awaitPersisted(contains = "\"savedAt\":")

        // A cache older than the maximum age is ignored and removed. (setLastModified on the file
        // itself is unreliable on emulated storage, so rewrite it with an old savedAt instead.)
        val stale = cacheFile().readText().let { text ->
            val marker = "\"savedAt\":"
            val start = text.indexOf(marker)
            assertTrue("cache must contain savedAt", start >= 0)
            val end = text.indexOfAny(charArrayOf(',', '}'), start + marker.length)
            text.substring(0, start + marker.length) + "1" + text.substring(end)
        }
        assertTrue("cache must be stale", stale.contains("\"savedAt\":1"))
        cacheFile().writeText(stale)
        val expired = NoteRepository(context)
        assertNull(expired.loadCachedLibrary())
        assertFalse("an expired cache is deleted", cacheFile().exists())
        assertEquals(1, expired.refreshLibrary().notes.size)
    }

    @Test
    fun changingStorageRootDropsTheCache() = runBlocking {
        repo.refreshLibrary()
        val note = repo.createNote("A", 210f, 297f, BackgroundSpec.defaultGrid())
        awaitPersisted(contains = note.id)
        assertTrue(cacheFile().isFile)

        // A different root must never see the previous root's list, even before its scan finishes.
        assertTrue(repo.setRootUri("content://test/other-root"))
        awaitNoCache()
        assertNull(NoteRepository(context).loadCachedLibrary())
    }

    @Test
    fun cachedRootIsAdoptedSoACustomRootStillGetsAFastStart() = runBlocking {
        repo.refreshLibrary()
        val note = repo.createNote("A", 210f, 297f, BackgroundSpec.defaultGrid())
        // Wait for the mutation's write, not for whatever write happened first.
        awaitPersisted(contains = note.id)
        // The app-private root is recorded as "" in the snapshot.
        assertTrue(cacheFile().readText().contains("\"rootUri\":\"\""))

        // A cold start does not know its root yet; the cache must still be usable.
        val cold = NoteRepository(context)
        assertEquals("", cold.adoptCachedRoot())
        assertEquals(listOf("A"), cold.loadCachedLibrary()!!.notes.map { it.title })
        // Adopting the root must not make the next settings emission look like a root change.
        assertFalse("same root is not a change", cold.setRootUri(""))
        assertEquals(listOf("A"), cold.loadCachedLibrary()!!.notes.map { it.title })
    }
}
