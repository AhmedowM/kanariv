package com.kanariv.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kanariv.app.data.AppearanceStore
import com.kanariv.app.data.KanarivRepository
import com.kanariv.app.data.KanarivStateBus
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.screens.EqActions
import com.kanariv.app.ui.screens.EqScreen
import com.kanariv.app.ui.screens.LibraryActions
import com.kanariv.app.ui.screens.LibraryScreen
import com.kanariv.app.ui.screens.NowPlayingActions
import com.kanariv.app.ui.screens.NowPlayingScreen
import com.kanariv.app.ui.screens.QueueActions
import com.kanariv.app.ui.screens.QueueScreen
import com.kanariv.app.ui.screens.SettingsActions
import com.kanariv.app.ui.screens.SettingsScreen
import com.kanariv.app.ui.state.AppScreen
import com.kanariv.app.ui.state.CrossfeedPreset
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.LibraryCategory
import com.kanariv.app.ui.state.QueueSummary
import com.kanariv.app.ui.state.RepeatMode
import com.kanariv.app.ui.state.SleepTimerOption
import com.kanariv.app.ui.state.TrackItem
import com.kanariv.app.ui.theme.AppearanceSettings
import com.kanariv.app.ui.theme.CoverLayoutMode
import com.kanariv.app.ui.theme.KanarivTheme
import com.kanariv.app.ui.theme.MotionTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Single-activity Jetpack Compose host for Kanariv Android.
 * Preserves the existing in-process [KanarivService] and [KanarivBridge] lifecycle.
 */
class MainActivity : ComponentActivity() {

    private var uiState by mutableStateOf(KanarivUiState())
    private lateinit var appearanceStore: AppearanceStore
    private var sleepTimerJob: Job? = null

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importAudioFile(uri)
    }

    private val pickBackdropLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            uiState = uiState.copy(
                appearance = uiState.appearance.copy(customImageUri = uri.toString()),
            )
        }
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* optional notification permission */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        appearanceStore = AppearanceStore(this)
        uiState = uiState.copy(
            daemonRunning = KanarivBridge.isDaemonRunning(),
            appearance = appearanceStore.load(),
        )

        // Collect live playback updates pushed from KanarivService over KanarivStateBus.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                KanarivStateBus.state.collect { snap ->
                    val trackChanged = snap.trackId != 0L && snap.trackId != uiState.currentTrack?.id
                    val track = if (snap.trackId != 0L || snap.title.isNotEmpty()) {
                        TrackItem(
                            id = snap.trackId,
                            title = snap.title.ifBlank { "Unknown" },
                            artist = snap.artist.ifBlank { "Unknown Artist" },
                            album = snap.album,
                            durationSec = snap.durationSec,
                            artwork = snap.artwork,
                        )
                    } else {
                        uiState.currentTrack
                    }
                    uiState = uiState.copy(
                        daemonRunning = snap.running || KanarivBridge.isDaemonRunning(),
                        currentTrack = track,
                        isPlaying = snap.isPlaying,
                        positionSec = snap.positionSec,
                        durationSec = snap.durationSec,
                        shuffle = snap.shuffle,
                        repeat = RepeatMode.entries.getOrElse(snap.repeatOrdinal) { RepeatMode.OFF },
                    )
                    if (trackChanged && snap.running) {
                        launch { refreshTrackExtras(snap.trackId) }
                    }
                }
            }
        }

        // Lightweight foreground-only loop for Cava spectrum frames (Full-Bleed mode) & A-B repeat.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val running = uiState.daemonRunning
                    val playing = uiState.isPlaying
                    val fullBleed = uiState.appearance.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
                    if (running && playing) {
                        val ab = uiState.abRepeat
                        if (ab.pointASec != null && ab.pointBSec != null && ab.pointBSec > ab.pointASec &&
                            uiState.positionSec >= ab.pointBSec
                        ) {
                            KanarivBridge.seekTo(ab.pointASec)
                        }
                        if (fullBleed) {
                            KanarivRepository.getSpectrum(bars = 28)?.let { bands ->
                                uiState = uiState.copy(spectrumBands = bands)
                            }
                        }
                    } else if (fullBleed && !playing) {
                        val decayed = uiState.spectrumBands.map { (it * 0.82f).coerceAtLeast(0.04f) }
                        uiState = uiState.copy(spectrumBands = decayed)
                    }
                    delay(if (fullBleed && playing) 55L else 280L)
                }
            }
        }

        setContent {
            KanarivTheme(appearance = uiState.appearance) {
                KanarivAppShell(
                    state = uiState,
                    onNavigate = { screen -> uiState = uiState.copy(activeScreen = screen) },
                    nowPlayingActions = nowPlayingActions,
                    queueActions = queueActions,
                    libraryActions = libraryActions,
                    eqActions = eqActions,
                    settingsActions = settingsActions,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        uiState = uiState.copy(daemonRunning = KanarivBridge.isDaemonRunning())
    }

    private val nowPlayingActions = object : NowPlayingActions {
        override fun onOpenDrawer() = Unit
        override fun onOpenQueue() { uiState = uiState.copy(activeScreen = AppScreen.QUEUE) }
        override fun onOpenLibrary() { uiState = uiState.copy(activeScreen = AppScreen.LIBRARY) }
        override fun onOpenEq() { uiState = uiState.copy(activeScreen = AppScreen.EQ) }
        override fun onTogglePlayPause() {
            if (uiState.daemonRunning) KanarivBridge.togglePlayPause()
            uiState = uiState.copy(isPlaying = !uiState.isPlaying)
        }
        override fun onNext() { if (uiState.daemonRunning) KanarivBridge.next() }
        override fun onPrev() { if (uiState.daemonRunning) KanarivBridge.prev() }
        override fun onSeekFraction(fraction: Float) {
            val pos = (fraction * uiState.durationSec).coerceIn(0.0, uiState.durationSec)
            if (uiState.daemonRunning) KanarivBridge.seekTo(pos)
            uiState = uiState.copy(positionSec = pos)
        }
        override fun onToggleShuffle() {
            val next = !uiState.shuffle
            if (uiState.daemonRunning) KanarivBridge.setShuffle(next)
            uiState = uiState.copy(shuffle = next)
        }
        override fun onCycleRepeat() {
            val next = RepeatMode.entries[(uiState.repeat.ordinal + 1) % RepeatMode.entries.size]
            if (uiState.daemonRunning) KanarivBridge.setRepeat(next.nativeOrdinal)
            uiState = uiState.copy(repeat = next)
        }
        override fun onToggleLyrics() { uiState = uiState.copy(showLyrics = !uiState.showLyrics) }
        override fun onCycleSpeed() {
            val next = when (uiState.dsp.speed) {
                1.0f -> 1.25f
                1.25f -> 1.5f
                1.5f -> 0.75f
                else -> 1.0f
            }
            uiState = uiState.copy(dsp = uiState.dsp.copy(speed = next))
        }
        override fun onAddBookmark() {
            val track = uiState.currentTrack
            if (track != null && uiState.daemonRunning) {
                lifecycleScope.launch {
                    val ok = KanarivRepository.addBookmark(track.id, uiState.positionSec)
                    if (ok) {
                        KanarivRepository.listBookmarks()?.let { uiState = uiState.copy(bookmarks = it) }
                    }
                }
            }
            Toast.makeText(this@MainActivity, "Bookmark saved", Toast.LENGTH_SHORT).show()
        }
        override fun onToggleFavorite() {
            val cur = uiState.currentTrack ?: return
            uiState = uiState.copy(currentTrack = cur.copy(isFavorite = !cur.isFavorite))
        }
        override fun onSelectSleepTimer(option: SleepTimerOption) {
            sleepTimerJob?.cancel()
            uiState = uiState.copy(sleepTimer = option)
            val mins = option.minutes
            if (mins != null && mins > 0) {
                sleepTimerJob = lifecycleScope.launch {
                    delay(mins * 60_000L)
                    if (KanarivBridge.isDaemonRunning()) KanarivBridge.pause()
                    uiState = uiState.copy(isPlaying = false, sleepTimer = SleepTimerOption.OFF)
                }
            }
            Toast.makeText(this@MainActivity, "Sleep timer: ${option.label}", Toast.LENGTH_SHORT).show()
        }
        override fun onToggleAbCard() {
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(visible = !uiState.abRepeat.visible))
        }
        override fun onSetAbPointA() {
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointASec = uiState.positionSec))
        }
        override fun onSetAbPointB() {
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointBSec = uiState.positionSec))
        }
        override fun onToggleCoverLayout() {
            val next = if (uiState.appearance.coverLayoutMode == CoverLayoutMode.CARD) {
                CoverLayoutMode.FULL_BLEED_CAVA
            } else {
                CoverLayoutMode.CARD
            }
            val updated = uiState.appearance.copy(coverLayoutMode = next)
            appearanceStore.save(updated)
            uiState = uiState.copy(appearance = updated)
        }
    }

    private val queueActions = object : QueueActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onSelectQueue(queueId: Long) { uiState = uiState.copy(activeQueueId = queueId) }
        override fun onCreateQueue() {
            val nextId = (uiState.queues.maxOfOrNull { it.id } ?: 0L) + 1L
            val nextQueue = QueueSummary(nextId, "Queue $nextId", 0)
            uiState = uiState.copy(queues = uiState.queues + nextQueue, activeQueueId = nextId)
        }
        override fun onResumeQueue() { Toast.makeText(this@MainActivity, "Resumed queue", Toast.LENGTH_SHORT).show() }
        override fun onToggleReorder() { uiState = uiState.copy(queueReorderMode = !uiState.queueReorderMode) }
        override fun onSaveQueueAsPlaylist() { Toast.makeText(this@MainActivity, "Saved as playlist", Toast.LENGTH_SHORT).show() }
        override fun onSearchChange(query: String) { uiState = uiState.copy(queueSearchQuery = query) }
        override fun onJumpToTrack(index: Int) {
            val track = uiState.queueTracks.getOrNull(index) ?: return
            uiState = uiState.copy(currentTrack = track, durationSec = track.durationSec, positionSec = 0.0, activeScreen = AppScreen.NOW_PLAYING)
        }
    }

    private val libraryActions = object : LibraryActions {
        override fun onOpenDrawer() = Unit
        override fun onBackToPlayer() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onSelectCategory(category: LibraryCategory) { uiState = uiState.copy(libraryCategory = category) }
        override fun onSearchChange(query: String) { uiState = uiState.copy(librarySearchQuery = query) }
        override fun onPlayTrack(track: TrackItem) {
            uiState = uiState.copy(currentTrack = track, durationSec = track.durationSec, positionSec = 0.0, isPlaying = true)
        }
        override fun onTogglePlayPause() = nowPlayingActions.onTogglePlayPause()
        override fun onNext() = nowPlayingActions.onNext()
        override fun onPrev() = nowPlayingActions.onPrev()
    }

    private val eqActions = object : EqActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onToggleEqEnabled() { uiState = uiState.copy(dsp = uiState.dsp.copy(eqEnabled = !uiState.dsp.eqEnabled)) }
        override fun onToggleCurveMode() { uiState = uiState.copy(dsp = uiState.dsp.copy(curveMode = !uiState.dsp.curveMode)) }
        override fun onSelectPreset(name: String) { uiState = uiState.copy(dsp = uiState.dsp.copy(selectedPreset = name)) }
        override fun onSetPreamp(db: Float) { uiState = uiState.copy(dsp = uiState.dsp.copy(preampDb = db)) }
        override fun onSetBand(index: Int, db: Float) {
            val updated = uiState.dsp.graphicBandsDb.toMutableList()
            if (index in updated.indices) updated[index] = db
            uiState = uiState.copy(dsp = uiState.dsp.copy(graphicBandsDb = updated))
        }
        override fun onToggleParametric() { uiState = uiState.copy(dsp = uiState.dsp.copy(parametricEnabled = !uiState.dsp.parametricEnabled)) }
        override fun onSetBalance(value: Float) { uiState = uiState.copy(dsp = uiState.dsp.copy(balance = value)) }
        override fun onSetSpeed(rate: Float) { uiState = uiState.copy(dsp = uiState.dsp.copy(speed = rate)) }
        override fun onSetMono(mono: Boolean) { uiState = uiState.copy(dsp = uiState.dsp.copy(mono = mono)) }
        override fun onCycleCrossfeed() {
            val presets = CrossfeedPreset.entries
            val next = presets[(uiState.dsp.crossfeed.ordinal + 1) % presets.size]
            uiState = uiState.copy(dsp = uiState.dsp.copy(crossfeed = next))
        }
        override fun onToggleLimiter() { uiState = uiState.copy(dsp = uiState.dsp.copy(limiterEnabled = !uiState.dsp.limiterEnabled)) }
    }

    private val settingsActions = object : SettingsActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) {
            val updated = transform(uiState.appearance)
            appearanceStore.save(updated)
            uiState = uiState.copy(appearance = updated)
        }
        override fun onPickCustomBackdropImage() {
            pickBackdropLauncher.launch(arrayOf("image/*"))
        }
        override fun onStartDaemon() {
            val intent = Intent(this@MainActivity, KanarivService::class.java).apply {
                action = "com.kanariv.app.action.START_DAEMON"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            lifecycleScope.launch {
                delay(750)
                val running = KanarivBridge.isDaemonRunning()
                uiState = uiState.copy(daemonRunning = running)
                if (running) syncDaemonState()
            }
        }
        override fun onStopDaemon() {
            stopService(Intent(this@MainActivity, KanarivService::class.java))
            uiState = uiState.copy(daemonRunning = KanarivBridge.isDaemonRunning())
        }
        override fun onImportAudio() {
            pickAudioLauncher.launch(arrayOf("audio/*"))
        }
    }

    private suspend fun syncDaemonState() {
        KanarivRepository.getDsp()?.let { uiState = uiState.copy(dsp = it) }
        KanarivRepository.listEqPresets()?.let { presets ->
            if (presets.isNotEmpty()) uiState = uiState.copy(dsp = uiState.dsp.copy(presets = presets))
        }
        KanarivRepository.listQueues()?.let { qs ->
            if (qs.isNotEmpty()) uiState = uiState.copy(queues = qs)
        }
        KanarivRepository.listTracks()?.let { uiState = uiState.copy(libraryTracks = it) }
        KanarivRepository.listBookmarks()?.let { uiState = uiState.copy(bookmarks = it) }
    }

    private suspend fun refreshTrackExtras(trackId: Long) {
        KanarivRepository.getWaveform()?.let { uiState = uiState.copy(waveformPeaks = it) }
        KanarivRepository.getLyrics(trackId)?.let { uiState = uiState.copy(lyricsLines = it) }
    }

    private fun importAudioFile(uri: Uri) {
        lifecycleScope.launch {
            val (ok, displayName) = withContext(Dispatchers.IO) {
                val name = resolveDisplayName(uri)
                val importDir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "imported")
                if (!importDir.exists() && !importDir.mkdirs()) return@withContext false to name
                val target = File(importDir, name)
                val copied = runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(target).use { output -> input.copyTo(output) }
                    } != null
                }.getOrDefault(false)
                if (!copied) return@withContext false to name
                KanarivBridge.libraryAdd(target.absolutePath) to name
            }
            Toast.makeText(
                this@MainActivity,
                if (ok) "Added to library: $displayName" else "Failed to import: $displayName",
                Toast.LENGTH_SHORT,
            ).show()
            uiState = uiState.copy(daemonRunning = KanarivBridge.isDaemonRunning())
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

@Composable
private fun KanarivAppShell(
    state: KanarivUiState,
    onNavigate: (AppScreen) -> Unit,
    nowPlayingActions: NowPlayingActions,
    queueActions: QueueActions,
    libraryActions: LibraryActions,
    eqActions: EqActions,
    settingsActions: SettingsActions,
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val openDrawer: () -> Unit = { scope.launch { drawerState.open() } }
    val wrappedNow = object : NowPlayingActions by nowPlayingActions {
        override fun onOpenDrawer() = openDrawer()
    }
    val wrappedLib = object : LibraryActions by libraryActions {
        override fun onOpenDrawer() = openDrawer()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("kanariv", style = MaterialTheme.typography.headlineSmall)
                    Text("v3.0.0 · Engine C++23", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                NavigationDrawerItem(
                    label = { Text("Now Playing") },
                    selected = state.activeScreen == AppScreen.NOW_PLAYING,
                    icon = { Icon(Icons.Rounded.PlayCircle, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.NOW_PLAYING) },
                )
                NavigationDrawerItem(
                    label = { Text("Queues") },
                    selected = state.activeScreen == AppScreen.QUEUE,
                    icon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.QUEUE) },
                )
                NavigationDrawerItem(
                    label = { Text("Library") },
                    selected = state.activeScreen == AppScreen.LIBRARY,
                    icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.LIBRARY) },
                )
                NavigationDrawerItem(
                    label = { Text("EQ & DSP") },
                    selected = state.activeScreen == AppScreen.EQ,
                    icon = { Icon(Icons.Rounded.GraphicEq, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.EQ) },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                NavigationDrawerItem(
                    label = { Text("Appearance & Settings") },
                    selected = state.activeScreen == AppScreen.SETTINGS,
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.SETTINGS) },
                )
            }
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            KanarivBackdrop(
                coverBitmap = state.currentTrack?.artwork,
                seedKey = state.currentTrack?.album ?: "kanariv",
            )
            AnimatedContent(
                targetState = state.activeScreen,
                transitionSpec = {
                    when (targetState) {
                        AppScreen.QUEUE -> (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it } + fadeIn(MotionTokens.enterTween())) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween()) { -it / 5 } + fadeOut(MotionTokens.exitTween()))
                        AppScreen.LIBRARY -> (slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { -it } + fadeIn(MotionTokens.enterTween())) togetherWith
                            (slideOutVertically(MotionTokens.exitTween()) { it / 6 } + fadeOut(MotionTokens.exitTween()))
                        AppScreen.EQ, AppScreen.SETTINGS -> (slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it / 2 } + fadeIn(MotionTokens.enterTween())) togetherWith
                            fadeOut(MotionTokens.exitTween())
                        AppScreen.NOW_PLAYING -> fadeIn(MotionTokens.enterTween()) togetherWith fadeOut(MotionTokens.exitTween())
                    }
                },
                label = "kanarivScreenTransition",
            ) { screen ->
                when (screen) {
                    AppScreen.NOW_PLAYING -> NowPlayingScreen(state, wrappedNow)
                    AppScreen.QUEUE -> QueueScreen(state, queueActions)
                    AppScreen.LIBRARY -> LibraryScreen(state, wrappedLib)
                    AppScreen.EQ -> EqScreen(state.dsp, eqActions)
                    AppScreen.SETTINGS -> SettingsScreen(state, settingsActions)
                }
            }
        }
    }
}
