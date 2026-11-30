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

    /**
     * Runs [PluginRegistry] discovery now, on a background thread.
     *
     * Discovery is lazy: [pluginRegistry] only creates a loader, and the actual `ServiceLoader`
     * instantiation happens on the first `.plugins` access. That access used to be the first
     * editor composition on the main thread, so it is warmed here instead.
     */
    fun warmUpPlugins() {
        startupScope.launch { runCatching { pluginRegistry.plugins } }
    }

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        noteRepository = NoteRepository(this)
        // Load the last known note list while the first frame is being drawn, so the home grid
        // can appear before the (potentially slow) SAF scan of the real library completes.
        startupScope.launch { runCatching { noteRepository.loadCachedLibrary() } }
        warmUpPlugins()
    }
}
