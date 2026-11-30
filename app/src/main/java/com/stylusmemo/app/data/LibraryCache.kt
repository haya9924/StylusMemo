package com.stylusmemo.app.data

import android.content.Context
import com.stylusmemo.app.model.Note
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Snapshot of the last known library, persisted so the note list can be rendered at startup
 * without walking the whole notes tree first.
 *
 * This is a pure cache: it lives in the app-private [Context.getFilesDir] (never inside the
 * user-visible notes tree / SAF root) and is always discarded as soon as a full scan finishes.
 */
@Serializable
internal data class CachedLibrary(
    val notes: List<Note> = emptyList(),
    val folders: List<String> = emptyList(),
    val savedAt: Long = 0L,
    /** Storage root this snapshot was taken from, so another root's list can never be served. */
    val rootUri: String = "",
)

/**
 * Blocking [File] IO for [CachedLibrary]. Every entry point is exception-safe: a missing or corrupt
 * cache must never crash the app, it only costs one full scan.
 */
internal object LibraryCache {

    /** Kept separate from [NoteRepository]'s json so the cache format can evolve independently. */
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * The single cache file. Deliberately not under getExternalFilesDir: the cache must stay with
     * the app and must not show up in the user's notes folder.
     */
    fun file(context: Context): File = File(context.filesDir, "library-cache.json")

    /** Returns null when the file is absent, unreadable or corrupt. */
    fun load(file: File): CachedLibrary? = runCatching {
        if (file.isFile) json.decodeFromString<CachedLibrary>(file.readText()) else null
    }.getOrNull()

    /** Writes to a sibling temp file first and renames over [file], so readers never see a partial write. */
    fun save(file: File, library: CachedLibrary): Boolean = runCatching {
        val dir = file.parentFile
        when {
            dir == null -> false
            !dir.isDirectory && !dir.mkdirs() -> false
            else -> {
                val temp = File(dir, "${file.name}.tmp")
                temp.writeText(json.encodeToString(CachedLibrary.serializer(), library))
                if (temp.renameTo(file)) {
                    true
                } else {
                    // Some file systems refuse to rename over an existing file.
                    file.delete()
                    if (!temp.renameTo(file)) temp.delete()
                    file.isFile
                }
            }
        }
    }.getOrDefault(false)
}
