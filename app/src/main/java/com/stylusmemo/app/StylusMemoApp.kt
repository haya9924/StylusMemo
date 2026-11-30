package com.stylusmemo.app

import android.app.Application
import com.stylusmemo.app.data.AssetBitmapCache
import com.stylusmemo.app.data.NoteRepository
import com.stylusmemo.app.data.SettingsRepository
import com.stylusmemo.app.plugin.PluginRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StylusMemoApp : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var noteRepository: NoteRepository
        private set

    /** Shared decoded-asset cache so reopening notes does not re-decode PNG backgrounds. */
    val assetCache: AssetBitmapCache by lazy { AssetBitmapCache() }

    /** Discovery of the available plugins (ServiceLoader based). */
    val pluginRegistry: PluginRegistry by lazy {
        PluginRegistry.discover()
    }

    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        noteRepository = NoteRepository(this)
        // Load the last known note list while the first frame is being drawn, so the home grid
        // can appear before the (potentially slow) SAF scan of the real library completes.
        startupScope.launch {
            runCatching { noteRepository.loadCachedLibrary() }
            // Discovery is CPU-only; doing it here keeps the first editor open fast.
            runCatching { pluginRegistry }
        }
    }
}
