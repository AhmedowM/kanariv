package com.kanariv.app

import android.app.Application
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.KanarivBrandAmber
import com.kanariv.shared.ui.components.KanarivBrandLockup
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.kanariv.app.audio.AudioRouteMonitor
import com.kanariv.app.data.AndroidIpcTransport
import com.kanariv.app.data.AppearanceStore
import com.kanariv.app.data.KanarivStateBus
import com.kanariv.app.data.LibraryWatcher
import com.kanariv.shared.controller.KanarivController
import com.kanariv.shared.controller.KanarivPlatformHooks
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.data.StatusReply
import com.kanariv.shared.ui.KanarivApp
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.ColorMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Thin Android host activity delegating all UI, state, and IPC logic to the shared
 * Compose Multiplatform [KanarivController] + [KanarivApp].
 *
 * Owns Android-specific platform integrations:
 * - Runtime permissions (Android 13–17 `READ_MEDIA_AUDIO` / `POST_NOTIFICATIONS`)
 * - SAF pickers (`OpenDocument`, `OpenDocumentTree`)
 * - Edge-to-edge dynamic light/dark system bar icon contrast
 * - Predictive Back navigation (`BackHandler`)
 * - Foreground `KanarivService` + MediaSession sync & `LibraryWatcher`
 */
class KanarivAppViewModel(application: Application) : AndroidViewModel(application) {
    val appearanceStore = AppearanceStore(application)
    var onMediaChangedCallback: (() -> Unit)? = null
    val libraryWatcher = LibraryWatcher(application) {
        onMediaChangedCallback?.invoke()
    }
    var activityHooks: KanarivPlatformHooks? = null
    private val delegatingHooks = object : KanarivPlatformHooks {
        override fun persistAppearance(settings: AppearanceSettings) = appearanceStore.save(settings)
        override fun onPickCustomBackdrop() { activityHooks?.onPickCustomBackdrop() }
        override fun onAddFolder() { activityHooks?.onAddFolder() }
        override fun onRemoveFolder(path: String) { activityHooks?.onRemoveFolder(path) }
        override fun onRescanLibrary() { activityHooks?.onRescanLibrary() }
        override fun onStartDaemon() { activityHooks?.onStartDaemon() }
        override fun onStopDaemon() { activityHooks?.onStopDaemon() }
        override fun onImportAudio() { activityHooks?.onImportAudio() }
        override fun onExportPlaylist(playlistName: String, format: String, content: String) {
            activityHooks?.onExportPlaylist(playlistName, format, content)
        }
        override fun onImportPlaylist() { activityHooks?.onImportPlaylist() }
        override fun onExportConfig() { activityHooks?.onExportConfig() }
        override fun onImportConfig() { activityHooks?.onImportConfig() }
        override fun onExportLibrary() { activityHooks?.onExportLibrary() }
        override fun onImportLibrary() { activityHooks?.onImportLibrary() }
        override fun onPickTrackCover(trackId: Long) { activityHooks?.onPickTrackCover(trackId) }
        override fun onAdjustSystemVolume(deltaSteps: Int) { activityHooks?.onAdjustSystemVolume(deltaSteps) }
        override fun onStatusSynced(status: StatusReply, displayTitle: String, displayArtist: String, album: String) {
            activityHooks?.onStatusSynced(status, displayTitle, displayArtist, album)
        }
    }
    val controller = KanarivController(
        transport = AndroidIpcTransport,
        scope = viewModelScope,
        hooks = delegatingHooks,
        initialAppearance = appearanceStore.load(),
        initialWatchedFolders = libraryWatcher.getWatchedFolders(),
    )
    var autoScannedOnLaunch = false
    var scanJob: Job? = null

    override fun onCleared() {
        libraryWatcher.stopObserving()
        onMediaChangedCallback = null
        activityHooks = null
        super.onCleared()
    }
}

class MainActivity : ComponentActivity() {

    private lateinit var appVm: KanarivAppViewModel
    private val libraryWatcher: LibraryWatcher get() = appVm.libraryWatcher
    private val controller: KanarivController get() = appVm.controller
    private var pendingPlaylistExportContent: String? = null
    private var pendingCoverTrackId: Long = 0L
    private var shellBackHandler: (() -> Boolean)? = null

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importAudioFile(uri)
    }

    private val exportPlaylistLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri: Uri? ->
        val content = pendingPlaylistExportContent
        pendingPlaylistExportContent = null
        if (uri != null && content != null) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) } != null
                    }.getOrDefault(false)
                }
                controller.showMessage(if (ok) "Playlist exported" else "Export failed")
            }
        }
    }

    private val importPlaylistLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importPlaylistUri(uri)
    }

    private val exportConfigLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) exportConfigToUri(uri)
    }

    private val importConfigLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importConfigFromUri(uri)
    }

    private val exportLibraryLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) exportLibraryToUri(uri)
    }

    private val importLibraryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importLibraryFromUri(uri)
    }

    private val pickTrackCoverLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val tid = pendingCoverTrackId
        pendingCoverTrackId = 0L
        if (uri != null && tid != 0L) applyTrackCoverFromUri(tid, uri)
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            val resolved = libraryWatcher.addDocumentTreeUri(uri)
            controller.updateWatchedFolders(libraryWatcher.getWatchedFolders())
            controller.showMessage(
                if (resolved != null) "Watching: ${resolved.substringAfterLast('/')}" else "Folder added",
            )
            if (KanarivBridge.isDaemonRunning()) triggerLibraryScan(quiet = false)
        }
    }

    private val pickBackdropLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            controller.updateAppearance { it.copy(customImageUri = uri.toString()) }
        }
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        if (results[Manifest.permission.POST_NOTIFICATIONS] == true) {
            KanarivService.refreshNotification()
        }
        val audioGranted = results[Manifest.permission.READ_MEDIA_AUDIO] == true ||
            results[Manifest.permission.READ_EXTERNAL_STORAGE] == true
        if (audioGranted) {
            libraryWatcher.startObserving()
            if (KanarivBridge.isDaemonRunning()) triggerLibraryScan(quiet = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        PlatformArtwork.init(this)
        appVm = ViewModelProvider(this)[KanarivAppViewModel::class.java]
        appVm.activityHooks = androidHooks
        appVm.onMediaChangedCallback = {
            if (KanarivBridge.isDaemonRunning()) triggerLibraryScan(quiet = true)
        }

        requestRequiredPermissions()
        if (hasAudioReadPermission()) libraryWatcher.startObserving()
        ensureDaemonStarted()
        handleIncomingAudioIntent(intent)

        // Monitor active audio output route (Bluetooth / USB DAC / Wired / Speaker)
        // for automatic per-device EQ & audio profile switching.
        val routeMonitor = AudioRouteMonitor(this) { key, name ->
            controller.onActiveAudioDeviceChanged(key, name)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                routeMonitor.start()
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    routeMonitor.stop()
                }
            }
        }

        // Observe foldable hinge posture (TABLETOP / BOOK / FLAT) via Jetpack WindowManager.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@MainActivity)
                    .windowLayoutInfo(this@MainActivity)
                    .collect { info ->
                        val fold = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                        val posture = when {
                            fold == null || fold.state != FoldingFeature.State.HALF_OPENED ->
                                com.kanariv.shared.ui.state.FoldPosture.FLAT
                            fold.orientation == FoldingFeature.Orientation.HORIZONTAL ->
                                com.kanariv.shared.ui.state.FoldPosture.TABLETOP
                            else ->
                                com.kanariv.shared.ui.state.FoldPosture.BOOK
                        }
                        controller.onSetFoldPosture(posture)
                    }
            }
        }

        // Collect live artwork pushed from KanarivService, deduplicating identical
        // Bitmap instances so playback position ticks never recreate ImageBitmap wrappers
        // (which previously caused BackdropLayer Crossfade to flicker/reset animations).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastBusBitmap: android.graphics.Bitmap? = null
                var lastBusTrackId: Long = -1L
                KanarivStateBus.state.collect { snap ->
                    val bmp = snap.artwork
                    if (bmp != null && (bmp !== lastBusBitmap || snap.trackId != lastBusTrackId)) {
                        lastBusBitmap = bmp
                        lastBusTrackId = snap.trackId
                        controller.updateCurrentArtwork(snap.trackId, bmp.asImageBitmap())
                    }
                }
            }
        }

        // Low-frequency status & MediaSession sync loop with automatic daemon watchdog:
        // if the in-process daemon is ever stopped or lost, respawn KanarivService so
        // playback is always guaranteed.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastRespawnAttemptMs = 0L
                while (isActive) {
                    val wasRunning = controller.uiState.daemonRunning
                    if (!KanarivBridge.isDaemonRunning()) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastRespawnAttemptMs >= 2500L) {
                            lastRespawnAttemptMs = now
                            ensureDaemonStarted()
                        }
                    }
                    controller.pollStatusTick(useWaitWhenIdle = true)
                    if (!wasRunning && controller.uiState.daemonRunning && !appVm.autoScannedOnLaunch && hasAudioReadPermission()) {
                        appVm.autoScannedOnLaunch = true
                        triggerLibraryScan(quiet = true)
                    }
                    val activePlayback = controller.uiState.isPlaying || !controller.uiState.previewingTrackPath.isNullOrBlank()
                    delay(if (activePlayback) 250L else 100L)
                }
            }
        }

        // Dedicated isolated 22 Hz Cava spectrum polling loop.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val active = controller.pollSpectrumTick()
                    delay(if (active) 45L else 200L)
                }
            }
        }

        // Isolated live AudioFeatures polling loop (high FPS when secondary Smart DSP visualizer
        // is active on Now Playing, or 4 Hz while inspecting the active track in Audio Info).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val active = controller.pollAudioFeaturesTick()
                    val highRate = active && controller.isSecondaryVisualizerActive()
                    delay(if (highRate) 55L else if (active) 250L else 350L)
                }
            }
        }

        setContent {
            val appearance = controller.uiState.appearance
            val systemDark = isSystemInDarkTheme()
            val isDark = when (appearance.colorMode) {
                ColorMode.DARK, ColorMode.AMOLED -> true
                ColorMode.LIGHT -> false
                ColorMode.SYSTEM -> systemDark
            }

            // Keep status & navigation bar icons legible across Dark, AMOLED, and Light modes.
            LaunchedEffect(isDark) {
                val style = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            // Predictive Back: pop shell overlays, then dialogs/sheets/drill-downs/sub-screens back to Now Playing.
            BackHandler(
                enabled = shellBackHandler != null || controller.canHandleBack,
            ) {
                if (shellBackHandler?.invoke() != true) {
                    controller.handleBack()
                }
            }

            var splashVisible by remember { mutableStateOf(!controller.uiState.daemonRunning) }
            LaunchedEffect(Unit) {
                if (!splashVisible) return@LaunchedEffect
                var waitedMs = 0L
                while (!controller.uiState.daemonRunning && waitedMs < 1300L) {
                    delay(40L)
                    waitedMs += 40L
                }
                if (controller.uiState.daemonRunning) {
                    // Brief grace window so initial track metadata & artwork settle before reveal.
                    delay(180L)
                }
                splashVisible = false
            }

            Box(modifier = Modifier.fillMaxSize()) {
                KanarivApp(
                    controller = controller,
                    onRegisterShellBackHandler = { handler -> shellBackHandler = handler },
                )

                AnimatedVisibility(
                    visible = splashVisible,
                    exit = fadeOut(tween(240)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                if (isDark) androidx.compose.ui.graphics.Color(0xFF14161B)
                                else androidx.compose.ui.graphics.Color(0xFFF2F4F8),
                            ),
                    ) {
                        KanarivBrandLockup(
                            markSize = 44.dp,
                            wordmarkHeight = 32.dp,
                            accentTint = KanarivBrandAmber,
                            textTint = if (isDark) {
                                androidx.compose.ui.graphics.Color(0xFFF2F0EB)
                            } else {
                                androidx.compose.ui.graphics.Color(0xFF14161B)
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAudioIntent(intent)
    }

    private fun handleIncomingAudioIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: return
        lifecycleScope.launch {
            // Wait up to 4 s for in-process daemon startup on cold launch.
            var waited = 0
            while (!KanarivBridge.isDaemonRunning() && waited < 4000) {
                delay(100L)
                waited += 100
            }
            if (!KanarivBridge.isDaemonRunning()) return@launch

            val localPath = if (uri.scheme == "file" && !uri.path.isNullOrBlank() && File(uri.path!!).isFile) {
                uri.path!!
            } else {
                copyUriToTempFile(uri, "opened_audio", resolveDisplayName(uri))?.absolutePath
            }
            if (localPath != null) {
                controller.playAdHocFiles(listOf(localPath), save = false)
            } else {
                controller.showMessage("Could not read audio file")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val running = KanarivBridge.isDaemonRunning()
        controller.setDaemonRunning(running)
        if (running) {
            lifecycleScope.launch {
                controller.syncAll()
                if (!appVm.autoScannedOnLaunch && hasAudioReadPermission()) {
                    appVm.autoScannedOnLaunch = true
                    triggerLibraryScan(quiet = true)
                }
            }
        }
    }

    override fun onDestroy() {
        if (::appVm.isInitialized) {
            appVm.activityHooks = null
        }
        super.onDestroy()
    }

    private val androidHooks = object : KanarivPlatformHooks {
        override fun persistAppearance(settings: AppearanceSettings) {
            appVm.appearanceStore.save(settings)
        }

        override fun onPickCustomBackdrop() {
            pickBackdropLauncher.launch(arrayOf("image/*"))
        }

        override fun onAddFolder() {
            pickFolderLauncher.launch(null)
        }

        override fun onRemoveFolder(path: String) {
            libraryWatcher.removeFolderPath(path)
            controller.updateWatchedFolders(libraryWatcher.getWatchedFolders())
        }

        override fun onRescanLibrary() {
            if (!hasAudioReadPermission()) {
                requestRequiredPermissions()
                return
            }
            PlatformArtwork.clearMissingCache()
            triggerLibraryScan(quiet = false)
        }

        override fun onStartDaemon() {
            ensureDaemonStarted()
            lifecycleScope.launch {
                delay(750)
                val running = KanarivBridge.isDaemonRunning()
                controller.setDaemonRunning(running)
                if (running) controller.syncAll()
            }
        }

        override fun onStopDaemon() {
            stopService(Intent(this@MainActivity, KanarivService::class.java))
            controller.setDaemonRunning(false)
        }

        override fun onImportAudio() {
            pickAudioLauncher.launch(arrayOf("audio/*"))
        }

        override fun onExportPlaylist(playlistName: String, format: String, content: String) {
            pendingPlaylistExportContent = content
            val safe = playlistName.replace(Regex("""[^\w\-. ]"""), "_").ifBlank { "playlist" }
            exportPlaylistLauncher.launch("$safe.$format")
        }

        override fun onImportPlaylist() {
            importPlaylistLauncher.launch(arrayOf("*/*"))
        }

        override fun onExportConfig() {
            exportConfigLauncher.launch("kanariv-config.json")
        }

        override fun onImportConfig() {
            importConfigLauncher.launch(arrayOf("application/json", "*/*"))
        }

        override fun onExportLibrary() {
            exportLibraryLauncher.launch("kanariv-library.json")
        }

        override fun onImportLibrary() {
            importLibraryLauncher.launch(arrayOf("application/json", "*/*"))
        }

        override fun onPickTrackCover(trackId: Long) {
            pendingCoverTrackId = trackId
            pickTrackCoverLauncher.launch(arrayOf("image/*"))
        }

        override fun onAdjustSystemVolume(deltaSteps: Int) {
            if (deltaSteps == 0) return
            val audioManager = getSystemService(AUDIO_SERVICE) as? android.media.AudioManager ?: return
            val direction = if (deltaSteps > 0) {
                android.media.AudioManager.ADJUST_RAISE
            } else {
                android.media.AudioManager.ADJUST_LOWER
            }
            val steps = kotlin.math.abs(deltaSteps).coerceAtMost(5)
            repeat(steps) { idx ->
                val flags = if (idx == steps - 1) android.media.AudioManager.FLAG_SHOW_UI else 0
                audioManager.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, direction, flags)
            }
        }

        override fun onStatusSynced(
            status: StatusReply,
            displayTitle: String,
            displayArtist: String,
            album: String,
        ) {
            val androidState = when (status.stateValue) {
                0 -> PlaybackState.STATE_STOPPED
                1 -> PlaybackState.STATE_NONE
                2 -> PlaybackState.STATE_PLAYING
                3 -> PlaybackState.STATE_PAUSED
                4 -> PlaybackState.STATE_ERROR
                else -> PlaybackState.STATE_NONE
            }
            KanarivService.syncFromStatus(
                status.trackId,
                displayTitle,
                displayArtist,
                album,
                status.path,
                androidState,
                status.posSec,
                status.durSec,
            )
        }
    }

    private fun hasAudioReadPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestRequiredPermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.READ_MEDIA_AUDIO)
                }
                if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.READ_MEDIA_IMAGES)
                }
            } else {
                if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
        }
        if (needed.isNotEmpty()) permissionsLauncher.launch(needed.toTypedArray())
    }

    private fun ensureDaemonStarted() {
        if (KanarivBridge.isDaemonRunning()) return
        val intent = Intent(this, KanarivService::class.java).apply {
            action = "com.kanariv.app.action.START_DAEMON"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun triggerLibraryScan(quiet: Boolean) {
        if (appVm.scanJob?.isActive == true) return
        appVm.scanJob = lifecycleScope.launch {
            controller.setScanningLibrary(true)
            try {
                scanDeviceMusicFolders(quiet = quiet)
            } finally {
                controller.setScanningLibrary(false)
            }
        }
    }

    private suspend fun scanDeviceMusicFolders(quiet: Boolean = false) {
        val watched = libraryWatcher.getWatchedFolders()
        controller.updateWatchedFolders(watched)
        val beforeCount = controller.repository.getLibraryStats(topN = 1)?.totalTracks
        // Fetch the FULL library path set (limit = 0 -> unlimited in C++ dispatch_library.cpp)
        // so we never re-submit already-indexed files or miscount AlreadyExists as newly added.
        val knownPaths = controller.repository.listTracks(query = "", limit = 0)
            ?.mapTo(HashSet()) { it.path }
            ?: controller.uiState.libraryTracks.mapTo(HashSet()) { it.path }

        for (dir in watched) {
            if (File(dir).isDirectory) controller.repository.scanDirectory(dir)
        }
        val mediaPaths = withContext(Dispatchers.IO) { libraryWatcher.queryWatchedAudioPaths() }
        for (path in mediaPaths) {
            if (path !in knownPaths && File(path).isFile) {
                if (controller.repository.libraryAdd(path)) {
                    knownPaths.add(path)
                }
            }
        }
        val afterCount = controller.repository.getLibraryStats(topN = 1)?.totalTracks
        val actuallyAdded = if (beforeCount != null && afterCount != null) {
            (afterCount - beforeCount).coerceAtLeast(0)
        } else {
            0
        }
        controller.refreshLibrary()
        if (!quiet || actuallyAdded > 0) {
            val msg = if (actuallyAdded > 0) {
                "Imported $actuallyAdded new track${if (actuallyAdded == 1) "" else "s"}"
            } else {
                "Library up to date"
            }
            controller.showMessage(msg)
        }
    }

    private fun importAudioFile(uri: Uri) {
        lifecycleScope.launch {
            val (ok, displayName, path) = withContext(Dispatchers.IO) {
                val name = resolveDisplayName(uri)
                val importDir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "imported")
                if (!importDir.exists() && !importDir.mkdirs()) return@withContext Triple(false, name, "")
                val target = File(importDir, name)
                val copied = runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(target).use { output -> input.copyTo(output) }
                    } != null
                }.getOrDefault(false)
                if (!copied) return@withContext Triple(false, name, "")
                Triple(KanarivBridge.libraryAdd(target.absolutePath), name, target.absolutePath)
            }
            if (ok) {
                KanarivBridge.play()
                controller.refreshQueues()
                controller.refreshLibrary()
                if (path.isNotBlank()) {
                    controller.refreshTrackExtras(controller.uiState.currentTrack?.id ?: 0L, path)
                }
            }
            Toast.makeText(
                this@MainActivity,
                if (ok) "Playing: $displayName" else "Failed to import: $displayName",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private suspend fun copyUriToTempFile(uri: Uri, dirName: String, fileName: String): File? =
        withContext(Dispatchers.IO) {
            val dir = File(cacheDir, dirName).apply { mkdirs() }
            val target = File(dir, fileName)
            val copied = runCatching {
                contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(target).use { out -> inp.copyTo(out) }
                } != null
            }.getOrDefault(false)
            if (copied) target else null
        }

    private fun importPlaylistUri(uri: Uri) {
        lifecycleScope.launch {
            val target = copyUriToTempFile(uri, "playlist_imports", resolveDisplayName(uri))
            if (target != null) {
                target.deleteOnExit()
                controller.importPlaylistFromPath(target.absolutePath)
            } else {
                controller.showMessage("Could not read playlist file")
            }
        }
    }

    private fun exportConfigToUri(uri: Uri) {
        lifecycleScope.launch {
            val tempFile = File(cacheDir, "config_export.json")
            try {
                val exported = controller.repository.exportConfig(tempFile.absolutePath)
                val ok = exported && withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            tempFile.inputStream().use { inp -> inp.copyTo(out) }
                        } != null
                    }.getOrDefault(false)
                }
                controller.showMessage(if (ok) "Engine config exported" else "Config export failed")
            } finally {
                tempFile.delete()
            }
        }
    }

    private fun importConfigFromUri(uri: Uri) {
        lifecycleScope.launch {
            val tempFile = copyUriToTempFile(uri, "config_imports", "config_import.json")
            if (tempFile != null) {
                tempFile.deleteOnExit()
                controller.importEngineConfigFromPath(tempFile.absolutePath)
            } else {
                controller.showMessage("Could not read config file")
            }
        }
    }

    private fun exportLibraryToUri(uri: Uri) {
        lifecycleScope.launch {
            val tempFile = File(cacheDir, "library_export.json")
            try {
                val exported = controller.repository.exportLibrary(tempFile.absolutePath)
                val ok = exported && withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            tempFile.inputStream().use { inp -> inp.copyTo(out) }
                        } != null
                    }.getOrDefault(false)
                }
                controller.showMessage(if (ok) "Library exported" else "Library export failed")
            } finally {
                tempFile.delete()
            }
        }
    }

    private fun importLibraryFromUri(uri: Uri) {
        lifecycleScope.launch {
            val tempFile = copyUriToTempFile(uri, "library_imports", "library_import.json")
            if (tempFile != null) {
                tempFile.deleteOnExit()
                controller.importLibraryFromPath(tempFile.absolutePath)
            } else {
                controller.showMessage("Could not read library file")
            }
        }
    }

    private fun applyTrackCoverFromUri(trackId: Long, uri: Uri) {
        lifecycleScope.launch {
            val name = resolveDisplayName(uri)
            val ext = name.substringAfterLast('.', "jpg").lowercase()
                .takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
            val tempFile = copyUriToTempFile(uri, "cover_edits", "cover_${trackId}.$ext")
            if (tempFile != null) {
                tempFile.deleteOnExit()
                controller.setTrackCoverFromPath(trackId, tempFile.absolutePath)
            } else {
                controller.showMessage("Could not read cover image")
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx) ?: "imported_audio"
            }
        }
        return "imported_audio"
    }
}
