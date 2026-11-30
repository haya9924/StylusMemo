package com.stylusmemo.app.ui.home

import android.app.Application
import android.util.Log
import androidx.ink.strokes.Stroke
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stylusmemo.app.StylusMemoApp
import com.stylusmemo.app.model.BackgroundSpec
import com.stylusmemo.app.model.Note
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val memoApp = app as StylusMemoApp
    private val noteRepo = memoApp.noteRepository
    private val settingsRepo = memoApp.settingsRepository

    private val _thumbnails = MutableStateFlow<Map<String, List<Stroke>>>(emptyMap())
    val thumbnails: StateFlow<Map<String, List<Stroke>>> = _thumbnails
    private val _createdNoteId = MutableStateFlow<String?>(null)
    val createdNoteId: StateFlow<String?> = _createdNoteId
    private val _currentFolder = MutableStateFlow("")
    val currentFolder: StateFlow<String> = _currentFolder
    private val _visibleNotes = MutableStateFlow<List<Note>>(emptyList())
    val visibleNotes: StateFlow<List<Note>> = _visibleNotes
    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading

    /** True while a background scan is running; the grid stays visible and interactive. */
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing
    private val _folders = MutableStateFlow<List<String>>(emptyList())
    val folders: StateFlow<List<String>> = _folders
    private val _moveTargets = MutableStateFlow<List<String>>(emptyList())
    val moveTargets: StateFlow<List<String>> = _moveTargets
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    var defaultPageSizeMm: Pair<Float, Float> = 210f to 297f
        private set
    var defaultBackground: BackgroundSpec = BackgroundSpec.defaultGrid()
        private set

    private var notesById = emptyMap<String, Note>()
    private var storedFolders = emptyList<String>()
    private var scanVersion: Long? = null
    private var previewJob: Job? = null
    private val previewMutex = Mutex()
    private var homeResumed = false
    private var navigating = false
    private var creating = false

    /** True once a real directory scan has completed for the current root. */
    private var scanned = false

    init {
        viewModelScope.launch {
            noteRepo.library.collect { snapshot ->
                val next = snapshot?.notes.orEmpty().associateBy { it.id }
                _thumbnails.value = if (scanVersion != snapshot?.scanVersion) emptyMap() else {
                    _thumbnails.value.filterKeys { id -> next[id] != null && next[id] == notesById[id] }
                }
                scanVersion = snapshot?.scanVersion
                if (snapshot == null) _currentFolder.value = ""
                notesById = next
                storedFolders = snapshot?.folders.orEmpty()
                recomputeFolder()
                // A cached snapshot renders the grid immediately; a scan only replaces it later.
                // Keep the grid up while the authoritative scan runs, and only fall back to the
                // loading state when there is neither a cache nor a finished scan.
                _loading.value = snapshot == null && !scanned
                if (snapshot != null) {
                    _error.value = null
                    _refreshing.value = false
                }
                restartThumbnails()
            }
        }
        viewModelScope.launch {
            // Cache first, settings later: DataStore can take a second to emit, and the persisted
            // snapshot carries (and adopts) the root it belongs to. Off the main thread, in one read.
            val cached = runCatching { noteRepo.loadCachedLibrary() }.getOrNull()
            if (cached != null) {
                _loading.value = false
            }
        }
        viewModelScope.launch {
            settingsRepo.settings.collect { s ->
                defaultPageSizeMm = s.defaultPageWidthMm to s.defaultPageHeightMm
                defaultBackground = s.defaultBackground
                val rootChanged = noteRepo.setRootUri(s.saveLocationUri)
                if (rootChanged) scanned = false
                if (!rootChanged && scanned) return@collect
                _loading.value = _loading.value && noteRepo.library.value == null
                refreshInBackground()
            }
        }
    }

    /** Re-reads the library without taking the UI back to the loading state. */
    private fun refreshInBackground() {
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            try {
                noteRepo.refreshLibrary()
                scanned = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read library", e)
                if (noteRepo.library.value == null) {
                    _loading.value = false
                    _error.value = "メモ一覧を読み込めませんでした。保存先を確認してください"
                }
            } finally {
                _refreshing.value = false
            }
        }
    }

    fun setHomeResumed(resumed: Boolean) {
        homeResumed = resumed
        if (resumed) navigating = false
        restartThumbnails()
    }

    fun pausePreviewsForNavigation() {
        navigating = true
        restartThumbnails()
    }

    private fun restartThumbnails() {
        previewJob?.cancel()
        if (!homeResumed || navigating || creating) return
        val folder = _currentFolder.value
        val version = scanVersion
        val pending = _visibleNotes.value.filter { it.id !in _thumbnails.value }
        previewJob = viewModelScope.launch {
            // Cancellation may not interrupt a provider read. Only one batch may own the loader.
            previewMutex.withLock {
                // Publish once per chunk instead of once per note: `thumbnails` is collected at the
                // top of HomeScreen, so every emission recomposes the whole grid (and would reset
                // every card's AndroidView, discarding bitmaps that are still being rasterised).
                val batch = LinkedHashMap<String, List<Stroke>>()
                // StateFlow is thread-safe and Compose collects it on the main thread, so the
                // publish must not hop dispatchers: a cancelled job cannot switch context, which
                // would silently drop previews that were already read.
                fun flush() {
                    if (batch.isEmpty()) return
                    _thumbnails.value = _thumbnails.value + batch
                    batch.clear()
                }
                var sinceFlush = 0
                try {
                    for (note in pending) {
                        val strokes = try {
                            noteRepo.loadStrokes(note.id, 0)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not load preview for ${note.id}", e)
                            continue
                        }
                        ensureActive()
                        val latest = noteRepo.library.value
                        if (homeResumed && !navigating && !creating && _currentFolder.value == folder &&
                            latest?.scanVersion == version && latest?.notes?.contains(note) == true
                        ) {
                            batch[note.id] = strokes
                            // First cards appear almost immediately; later ones arrive in small chunks.
                            if (++sinceFlush >= PREVIEW_BATCH_SIZE) {
                                sinceFlush = 0
                                flush()
                            }
                        }
                    }
                } finally {
                    // Publish whatever was already loaded, even when this batch was cancelled.
                    flush()
                }
            }
        }
    }

    private fun recomputeFolder() {
        val folder = _currentFolder.value
        _visibleNotes.value = notesById.values.filter { it.folder == folder }
            .sortedByDescending { it.updatedAt }
        val allFolders = (storedFolders + notesById.values.map { it.folder }).toSet()
        val paths = buildSet {
            for (path in allFolders) {
                var parent = path
                while (parent.isNotEmpty()) {
                    add(parent)
                    parent = parent.substringBeforeLast('/', "")
                }
            }
        }
        _moveTargets.value = paths.sorted()
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        _folders.value = paths.mapNotNull { path ->
            path.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
                ?.takeIf { it.isNotEmpty() && '/' !in it }
        }.sorted()
    }

    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val path = if (_currentFolder.value.isEmpty()) trimmed else "${_currentFolder.value}/$trimmed"
        mutate("フォルダを作成できませんでした") { noteRepo.createFolder(path) }
    }

    fun setFolder(folder: String) {
        _currentFolder.value = folder
        recomputeFolder()
        restartThumbnails()
    }

    fun moveNote(noteId: String, folder: String) {
        mutate("メモを移動できませんでした。保存先と権限を確認してください") {
            noteRepo.setNoteFolder(noteId, folder)
        }
    }

    fun createNote(title: String, widthMm: Float, heightMm: Float, background: BackgroundSpec) {
        if (creating) return
        val folder = _currentFolder.value
        creating = true
        restartThumbnails()
        mutate("メモを作成できませんでした") {
            try {
                val note = noteRepo.createNote(title, widthMm, heightMm, background, folder)
                navigating = true
                _createdNoteId.value = note.id
            } finally {
                creating = false
                restartThumbnails()
            }
        }
    }

    fun renameNote(id: String, title: String) {
        mutate("メモの名前を変更できませんでした") { noteRepo.renameNote(id, title) }
    }

    fun deleteNote(id: String) {
        mutate("メモを削除できませんでした") { noteRepo.deleteNote(id) }
    }

    private fun mutate(message: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, message, e)
                _error.value = message
            }
        }
    }

    fun consumeCreatedNoteId() { _createdNoteId.value = null }
    fun clearError(message: String) { _error.compareAndSet(message, null) }

    private companion object {
        const val TAG = "HomeViewModel"

        /**
         * Cards published per [thumbnails] emission. One emission per note would recompose the
         * whole grid for every preview; one emission for 50 notes would delay the first card.
         */
        const val PREVIEW_BATCH_SIZE = 6
    }
}
