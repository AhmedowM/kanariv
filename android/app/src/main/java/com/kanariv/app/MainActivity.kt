package com.kanariv.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.session.PlaybackState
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.kanariv.app.data.LibraryWatcher
import com.kanariv.app.data.PlaybackTelemetry
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.screens.AudioInfoSheet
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
import com.kanariv.app.ui.state.DspState
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.LibraryCategory
import com.kanariv.app.ui.state.LibraryCollection
import com.kanariv.app.ui.state.PlaylistItem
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
 * Auto-starts the in-process [KanarivService] daemon on launch, isolates
 * high-frequency Cava spectrum updates into [PlaybackTelemetry], and wires
 * the full Kanariv IPC surface.
 */
class MainActivity : ComponentActivity() {

    private var uiState by mutableStateOf(KanarivUiState())
    private var showBookmarkDialog by mutableStateOf(false)
    private lateinit var appearanceStore: AppearanceStore
    private lateinit var libraryWatcher: LibraryWatcher
    private var sleepTimerJob: Job? = null
    private var dspPushJob: Job? = null
    private var searchJob: Job? = null
    private var scanJob: Job? = null
    private var lastLoadedTrackKey: String = ""
    private var syncedOnce = false
    private var autoScannedOnLaunch = false

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importAudioFile(uri)
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            val resolved = libraryWatcher.addDocumentTreeUri(uri)
            uiState = uiState.copy(watchedFolders = libraryWatcher.getWatchedFolders())
            Toast.makeText(
                this,
                if (resolved != null) "Watching: ${resolved.substringAfterLast('/')}" else "Folder added",
                Toast.LENGTH_SHORT,
            ).show()
            if (KanarivBridge.isDaemonRunning()) triggerLibraryScan(quiet = false)
        }
    }

    private val pickBackdropLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val updated = uiState.appearance.copy(customImageUri = uri.toString())
            appearanceStore.save(updated)
            uiState = uiState.copy(appearance = updated)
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

        appearanceStore = AppearanceStore(this)
        libraryWatcher = LibraryWatcher(this) {
            if (KanarivBridge.isDaemonRunning()) triggerLibraryScan(quiet = true)
        }
        uiState = uiState.copy(
            daemonRunning = KanarivBridge.isDaemonRunning(),
            appearance = appearanceStore.load(),
            watchedFolders = libraryWatcher.getWatchedFolders(),
        )

        requestRequiredPermissions()
        if (hasAudioReadPermission()) libraryWatcher.startObserving()
        ensureDaemonStarted()

        // Collect live artwork updates pushed from KanarivService.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                KanarivStateBus.state.collect { snap ->
                    val current = uiState.currentTrack
                    if (snap.artwork != null && current != null && (current.artwork == null || snap.trackId == current.id)) {
                        uiState = uiState.copy(currentTrack = current.copy(artwork = snap.artwork))
                    }
                }
            }
        }

        // Low-frequency status & MediaSession sync loop (never recomposes shell for spectrum).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val running = KanarivBridge.isDaemonRunning()
                    if (running && !syncedOnce) {
                        syncedOnce = true
                        uiState = uiState.copy(daemonRunning = true)
                        syncDaemonState()
                    }
                    if (running) {
                        val status = KanarivRepository.getStatus()
                        if (status != null) {
                            // Matches include/kanariv/types/wire.hpp PlaybackState ordinals:
                            // Stopped=0, Ready=1, Playing=2, Paused=3, Error=4
                            val androidState = when (status.stateValue) {
                                0 -> PlaybackState.STATE_STOPPED
                                1 -> PlaybackState.STATE_NONE
                                2 -> PlaybackState.STATE_PLAYING
                                3 -> PlaybackState.STATE_PAUSED
                                4 -> PlaybackState.STATE_ERROR
                                else -> PlaybackState.STATE_NONE
                            }
                            val playing = androidState == PlaybackState.STATE_PLAYING
                            val trackKey = "${status.trackId}:${status.path}:${status.title}"
                            val trackChanged = trackKey != lastLoadedTrackKey &&
                                (status.trackId != 0L || status.path.isNotBlank() || status.title.isNotBlank())

                            val existingArt = if (trackChanged) null else uiState.currentTrack?.artwork
                            val displayTitle = status.title.ifBlank {
                                status.path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "No track loaded" }
                            }
                            val displayArtist = status.artist.ifBlank {
                                if (status.path.isNotBlank()) "Unknown Artist" else ""
                            }

                            val isFav = status.trackId != 0L && status.trackId in uiState.favoriteTrackIds
                            val track = if (status.trackId != 0L || status.path.isNotBlank() || status.title.isNotBlank()) {
                                TrackItem(
                                    id = status.trackId,
                                    title = displayTitle,
                                    artist = displayArtist,
                                    album = uiState.currentTrack?.takeIf { !trackChanged }?.album.orEmpty(),
                                    durationSec = status.durSec,
                                    isFavorite = isFav,
                                    path = status.path,
                                    artwork = existingArt,
                                )
                            } else {
                                uiState.currentTrack
                            }

                            PlaybackTelemetry.updatePlayback(status.posSec, status.durSec, playing)

                            val posChanged = kotlin.math.abs(status.posSec - uiState.positionSec) >= 0.35
                            if (trackChanged || playing != uiState.isPlaying || posChanged ||
                                status.shuffle != uiState.shuffle ||
                                status.repeatValue != uiState.repeat.nativeOrdinal ||
                                (status.durSec > 0.0 && kotlin.math.abs(status.durSec - uiState.durationSec) > 0.2)
                            ) {
                                uiState = uiState.copy(
                                    daemonRunning = true,
                                    currentTrack = track,
                                    isPlaying = playing,
                                    positionSec = status.posSec,
                                    durationSec = if (status.durSec > 0.0) status.durSec else uiState.durationSec,
                                    shuffle = status.shuffle,
                                    repeat = RepeatMode.entries.getOrElse(status.repeatValue) { RepeatMode.OFF },
                                )
                            }

                            KanarivService.syncFromStatus(
                                status.trackId,
                                displayTitle,
                                displayArtist,
                                track?.album ?: "",
                                status.path,
                                androidState,
                                status.posSec,
                                status.durSec,
                            )

                            if (trackChanged) {
                                lastLoadedTrackKey = trackKey
                                launch { refreshTrackExtras(status.trackId, status.path) }
                            }

                            val ab = uiState.abRepeat
                            if (playing && ab.pointASec != null && ab.pointBSec != null &&
                                ab.pointBSec > ab.pointASec && status.posSec >= ab.pointBSec
                            ) {
                                KanarivBridge.seekTo(ab.pointASec)
                            }
                        }
                    } else if (uiState.daemonRunning) {
                        uiState = uiState.copy(daemonRunning = false)
                        PlaybackTelemetry.updatePlayback(0.0, 0.0, false)
                        syncedOnce = false
                    }
                    delay(250L)
                }
            }
        }

        // Dedicated isolated Cava spectrum polling loop (updates ONLY PlaybackTelemetry, NEVER uiState!).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val active = KanarivBridge.isDaemonRunning() &&
                        PlaybackTelemetry.isPlaying.value &&
                        uiState.activeScreen == AppScreen.NOW_PLAYING &&
                        uiState.appearance.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
                    if (active) {
                        KanarivRepository.getSpectrum(bars = 28)?.let { bands ->
                            PlaybackTelemetry.updateSpectrum(bands)
                        }
                        delay(45L)
                    } else {
                        delay(200L)
                    }
                }
            }
        }

        setContent {
            KanarivTheme(appearance = uiState.appearance) {
                KanarivAppShell(
                    state = uiState,
                    onNavigate = { screen ->
                        uiState = uiState.copy(activeScreen = screen)
                        if (uiState.daemonRunning) {
                            lifecycleScope.launch {
                                when (screen) {
                                    AppScreen.QUEUE -> refreshQueues()
                                    AppScreen.LIBRARY -> refreshLibrary()
                                    AppScreen.EQ -> refreshDsp()
                                    else -> Unit
                                }
                            }
                        }
                    },
                    nowPlayingActions = nowPlayingActions,
                    queueActions = queueActions,
                    libraryActions = libraryActions,
                    eqActions = eqActions,
                    settingsActions = settingsActions,
                )

                // Audio Info & Tag Edit Bottom Sheet
                uiState.inspectedTrack?.let { track ->
                    AudioInfoSheet(
                        track = track,
                        isFavorite = track.id in uiState.favoriteTrackIds,
                        onDismiss = { uiState = uiState.copy(inspectedTrack = null) },
                        onToggleFavorite = { toggleFavoriteForTrack(track.id) },
                        onRate = { rating ->
                            lifecycleScope.launch {
                                if (KanarivRepository.rateTrack(track.id, rating)) {
                                    uiState = uiState.copy(inspectedTrack = track.copy(rating = rating))
                                    refreshLibrary()
                                }
                            }
                        },
                        onSaveTags = { title, artist, album, genre ->
                            lifecycleScope.launch {
                                var ok = true
                                if (title != track.title) ok = KanarivRepository.editTag(track.id, "title", title) && ok
                                if (artist != track.artist) ok = KanarivRepository.editTag(track.id, "artist", artist) && ok
                                if (album != track.album) ok = KanarivRepository.editTag(track.id, "album", album) && ok
                                if (genre != track.genre) ok = KanarivRepository.editTag(track.id, "genre", genre) && ok
                                Toast.makeText(this@MainActivity, if (ok) "Tags saved" else "Some tags failed to save", Toast.LENGTH_SHORT).show()
                                refreshLibrary()
                                KanarivRepository.getTrackTag(track.id)?.let { updated ->
                                    uiState = uiState.copy(inspectedTrack = updated)
                                }
                            }
                        },
                    )
                }

                // Bookmark note dialog
                if (showBookmarkDialog) {
                    var note by remember { mutableStateOf("") }
                    AlertDialog(
                        onDismissRequest = { showBookmarkDialog = false },
                        title = { Text("Add Bookmark") },
                        text = {
                            OutlinedTextField(
                                value = note,
                                onValueChange = { note = it },
                                label = { Text("Note (optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                showBookmarkDialog = false
                                val track = uiState.currentTrack ?: return@Button
                                lifecycleScope.launch {
                                    if (KanarivRepository.addBookmark(track.id, uiState.positionSec, note.trim())) {
                                        refreshBookmarks()
                                        Toast.makeText(this@MainActivity, "Bookmark saved", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text("Save") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showBookmarkDialog = false }) { Text("Cancel") }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val running = KanarivBridge.isDaemonRunning()
        uiState = uiState.copy(daemonRunning = running)
        if (running) lifecycleScope.launch { syncDaemonState() }
    }

    override fun onDestroy() {
        if (::libraryWatcher.isInitialized) libraryWatcher.stopObserving()
        super.onDestroy()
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

    private fun toggleFavoriteForTrack(trackId: Long) {
        if (trackId == 0L || !uiState.daemonRunning) return
        val wasFav = trackId in uiState.favoriteTrackIds
        lifecycleScope.launch {
            if (KanarivRepository.toggleFavorite(trackId, wasFav)) {
                val favs = KanarivRepository.getFavoriteTrackIds()
                val cur = uiState.currentTrack
                uiState = uiState.copy(
                    favoriteTrackIds = favs,
                    currentTrack = cur?.copy(isFavorite = cur.id in favs),
                )
                refreshLibrary()
                Toast.makeText(
                    this@MainActivity,
                    if (wasFav) "Removed from Favorites" else "Added to Favorites",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private val nowPlayingActions = object : NowPlayingActions {
        override fun onOpenDrawer() = Unit
        override fun onOpenQueue() {
            uiState = uiState.copy(activeScreen = AppScreen.QUEUE)
            lifecycleScope.launch { refreshQueues() }
        }
        override fun onOpenLibrary() {
            uiState = uiState.copy(activeScreen = AppScreen.LIBRARY)
            lifecycleScope.launch { refreshLibrary() }
        }
        override fun onOpenEq() {
            uiState = uiState.copy(activeScreen = AppScreen.EQ)
            lifecycleScope.launch { refreshDsp() }
        }
        override fun onInspectCurrentTrack() {
            val cur = uiState.currentTrack ?: return
            lifecycleScope.launch {
                val full = KanarivRepository.getCurrentTrackInfo()
                    ?: KanarivRepository.getTrackTag(cur.id, cur.path)
                    ?: cur
                uiState = uiState.copy(inspectedTrack = full.copy(artwork = cur.artwork))
            }
        }
        override fun onTogglePlayPause() { if (uiState.daemonRunning) KanarivBridge.togglePlayPause() }
        override fun onNext() { if (uiState.daemonRunning) KanarivBridge.next() }
        override fun onPrev() { if (uiState.daemonRunning) KanarivBridge.prev() }
        override fun onSeekFraction(fraction: Float) {
            val pos = (fraction * uiState.durationSec).coerceIn(0.0, uiState.durationSec)
            if (uiState.daemonRunning) KanarivBridge.seekTo(pos)
            PlaybackTelemetry.updatePlayback(pos, uiState.durationSec, uiState.isPlaying)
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
        override fun onToggleLyrics() {
            val show = !uiState.showLyrics
            uiState = uiState.copy(showLyrics = show)
            val id = uiState.currentTrack?.id ?: 0L
            if (show && id != 0L && uiState.daemonRunning) {
                lifecycleScope.launch {
                    KanarivRepository.getLyrics(id)?.let { uiState = uiState.copy(lyricsLines = it) }
                }
            }
        }
        override fun onCycleSpeed() {
            val next = when (uiState.dsp.speed) {
                1.0f -> 1.25f
                1.25f -> 1.5f
                1.5f -> 0.75f
                else -> 1.0f
            }
            updateDspAndPush(uiState.dsp.copy(speed = next))
        }
        override fun onAddBookmark() {
            if (uiState.daemonRunning && (uiState.currentTrack?.id ?: 0L) != 0L) {
                showBookmarkDialog = true
            }
        }
        override fun onToggleFavorite() {
            toggleFavoriteForTrack(uiState.currentTrack?.id ?: 0L)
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
        override fun onToggleAbCard() { uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(visible = !uiState.abRepeat.visible)) }
        override fun onSetAbPointA() { uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointASec = uiState.positionSec)) }
        override fun onSetAbPointB() { uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointBSec = uiState.positionSec)) }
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
        override fun onSelectQueue(queueId: Long) {
            uiState = uiState.copy(activeQueueId = queueId)
            lifecycleScope.launch {
                KanarivRepository.switchQueue(queueId)
                refreshQueues()
            }
        }
        override fun onCreateQueue() {
            val name = "Queue ${uiState.queues.size + 1}"
            lifecycleScope.launch {
                if (KanarivRepository.createQueue(name)) refreshQueues()
            }
        }
        override fun onResumeQueue() { if (uiState.daemonRunning) KanarivBridge.play() }
        override fun onToggleReorder() { uiState = uiState.copy(queueReorderMode = !uiState.queueReorderMode) }
        override fun onSaveQueueAsPlaylist() {
            val name = "${uiState.activeQueueName} (saved)"
            lifecycleScope.launch {
                val ok = KanarivRepository.saveQueueAsPlaylist(name)
                Toast.makeText(this@MainActivity, if (ok) "Saved playlist: $name" else "Save failed", Toast.LENGTH_SHORT).show()
                refreshLibrary()
            }
        }
        override fun onSearchChange(query: String) { uiState = uiState.copy(queueSearchQuery = query) }
        override fun onJumpToTrack(index: Int) {
            val targetId = uiState.queueTracks.getOrNull(index)?.id ?: return
            lifecycleScope.launch {
                if (KanarivRepository.jumpQueueByTrackId(targetId)) {
                    KanarivBridge.play()
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
    }

    private val libraryActions = object : LibraryActions {
        override fun onOpenDrawer() = Unit
        override fun onBackToPlayer() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onSelectCategory(category: LibraryCategory) {
            uiState = uiState.copy(libraryCategory = category, activeCollection = null, activePlaylist = null)
            lifecycleScope.launch { refreshLibrary() }
        }
        override fun onSearchChange(query: String) {
            uiState = uiState.copy(librarySearchQuery = query)
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(180)
                KanarivRepository.listTracks(query)?.let { uiState = uiState.copy(libraryTracks = it) }
            }
        }
        override fun onPlayTrack(track: TrackItem) {
            lifecycleScope.launch {
                if (track.path.isNotBlank()) {
                    KanarivRepository.queueAdd(track.path, isSearch = false)
                    val qTracks = KanarivRepository.listActiveQueueTracks()
                    val match = qTracks?.firstOrNull { it.path == track.path }
                    if (match != null && match.id != 0L) KanarivRepository.jumpQueueByTrackId(match.id)
                    KanarivBridge.play()
                    refreshQueues()
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
        override fun onQueueTrack(track: TrackItem) {
            lifecycleScope.launch {
                if (track.path.isNotBlank() && KanarivRepository.queueAdd(track.path, isSearch = false)) {
                    refreshQueues()
                    Toast.makeText(this@MainActivity, "Added to queue", Toast.LENGTH_SHORT).show()
                }
            }
        }
        override fun onInspectTrack(track: TrackItem) {
            lifecycleScope.launch {
                val full = KanarivRepository.getTrackTag(track.id, track.path) ?: track
                uiState = uiState.copy(inspectedTrack = full)
            }
        }
        override fun onToggleTrackFavorite(track: TrackItem) = toggleFavoriteForTrack(track.id)
        override fun onRemoveTrackFromLibrary(track: TrackItem) {
            lifecycleScope.launch {
                if (KanarivRepository.removeLibraryTrack(track.id.toString())) {
                    refreshLibrary()
                    Toast.makeText(this@MainActivity, "Removed from library", Toast.LENGTH_SHORT).show()
                }
            }
        }
        override fun onAddTrackToPlaylist(playlistId: Long, track: TrackItem) {
            lifecycleScope.launch {
                val ok = KanarivRepository.addTrackToPlaylist(playlistId, track.id)
                Toast.makeText(this@MainActivity, if (ok) "Added to playlist" else "Already in playlist", Toast.LENGTH_SHORT).show()
                refreshLibrary()
            }
        }
        override fun onAddFolder() { pickFolderLauncher.launch(null) }
        override fun onRemoveFolder(path: String) {
            libraryWatcher.removeFolderPath(path)
            uiState = uiState.copy(watchedFolders = libraryWatcher.getWatchedFolders())
        }
        override fun onRescanLibrary() {
            if (!hasAudioReadPermission()) { requestRequiredPermissions(); return }
            triggerLibraryScan(quiet = false)
        }
        override fun onOpenCollection(collection: LibraryCollection) {
            lifecycleScope.launch {
                val tracks = when (collection) {
                    LibraryCollection.ALL_SONGS -> KanarivRepository.listTracks(sort = "title", order = "asc")
                    LibraryCollection.MOST_PLAYED -> KanarivRepository.listTracks(sort = "play_count", order = "desc")
                    LibraryCollection.RECENTLY_PLAYED -> KanarivRepository.listTracks(sort = "last_played", order = "desc")
                    LibraryCollection.RECENTLY_ADDED -> KanarivRepository.listTracks(sort = "date_added", order = "desc")
                    LibraryCollection.FAVOURITES -> {
                        val pid = KanarivRepository.listPlaylists()
                            ?.firstOrNull { it.name.equals(KanarivRepository.FAVORITES_PLAYLIST_NAME, ignoreCase = true) }?.id
                        if (pid != null) KanarivRepository.getPlaylistTracks(pid) else emptyList()
                    }
                }.orEmpty()
                uiState = uiState.copy(activeCollection = collection, activePlaylist = null, collectionTracks = tracks)
            }
        }
        override fun onCloseCollection() {
            uiState = uiState.copy(activeCollection = null, activePlaylist = null, collectionTracks = emptyList())
        }
        override fun onOpenPlaylist(playlist: PlaylistItem) {
            lifecycleScope.launch {
                val tracks = KanarivRepository.getPlaylistTracks(playlist.id).orEmpty()
                uiState = uiState.copy(activePlaylist = playlist, activeCollection = null, collectionTracks = tracks)
            }
        }
        override fun onLoadPlaylist(playlist: PlaylistItem) {
            lifecycleScope.launch {
                if (KanarivRepository.loadPlaylist(playlist.id, play = true, replace = true)) {
                    refreshQueues()
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
        override fun onCreatePlaylist(name: String) {
            lifecycleScope.launch {
                if (KanarivRepository.createPlaylist(name) != null) refreshLibrary()
            }
        }
        override fun onRenamePlaylist(playlist: PlaylistItem, newName: String) {
            lifecycleScope.launch {
                if (KanarivRepository.renamePlaylist(playlist.id, newName)) refreshLibrary()
            }
        }
        override fun onDeletePlaylist(playlist: PlaylistItem) {
            lifecycleScope.launch {
                if (KanarivRepository.deletePlaylist(playlist.id)) refreshLibrary()
            }
        }
        override fun onOpenBookmark(bookmarkId: Long) {
            lifecycleScope.launch {
                if (KanarivRepository.gotoBookmark(bookmarkId)) {
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
        override fun onDeleteBookmark(bookmarkId: Long) {
            lifecycleScope.launch {
                if (KanarivRepository.removeBookmark(bookmarkId)) refreshBookmarks()
            }
        }
        override fun onClearHistory() {
            lifecycleScope.launch {
                if (KanarivRepository.clearHistory()) {
                    uiState = uiState.copy(history = emptyList())
                    Toast.makeText(this@MainActivity, "History cleared", Toast.LENGTH_SHORT).show()
                }
            }
        }
        override fun onRunAnalyze() {
            lifecycleScope.launch {
                val msg = KanarivRepository.runLibraryAnalyze(reanalyze = false)
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                refreshLibrary()
            }
        }
        override fun onRunMaintenance() {
            lifecycleScope.launch {
                val msg = KanarivRepository.runLibraryMaintenance(action = "check", dryRun = true)
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }
        override fun onTogglePlayPause() = nowPlayingActions.onTogglePlayPause()
        override fun onNext() = nowPlayingActions.onNext()
        override fun onPrev() = nowPlayingActions.onPrev()
    }

    private val eqActions = object : EqActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onToggleEqEnabled() = updateDspAndPush(uiState.dsp.copy(eqEnabled = !uiState.dsp.eqEnabled))
        override fun onToggleCurveMode() { uiState = uiState.copy(dsp = uiState.dsp.copy(curveMode = !uiState.dsp.curveMode)) }
        override fun onSelectPreset(name: String) {
            uiState = uiState.copy(dsp = uiState.dsp.copy(selectedPreset = name))
            lifecycleScope.launch {
                KanarivRepository.loadEqPreset(name)
                refreshDsp()
            }
        }
        override fun onSetPreamp(db: Float) = updateDspAndPush(uiState.dsp.copy(preampDb = db))
        override fun onSetBand(index: Int, db: Float) {
            val updated = uiState.dsp.graphicBandsDb.toMutableList()
            if (index in updated.indices) updated[index] = db
            updateDspAndPush(uiState.dsp.copy(graphicBandsDb = updated))
        }
        override fun onToggleParametric() = updateDspAndPush(uiState.dsp.copy(parametricEnabled = !uiState.dsp.parametricEnabled))
        override fun onSetBalance(value: Float) = updateDspAndPush(uiState.dsp.copy(balance = value))
        override fun onSetSpeed(rate: Float) = updateDspAndPush(uiState.dsp.copy(speed = rate))
        override fun onSetMono(mono: Boolean) = updateDspAndPush(uiState.dsp.copy(mono = mono))
        override fun onCycleCrossfeed() {
            val presets = CrossfeedPreset.entries
            val next = presets[(uiState.dsp.crossfeed.ordinal + 1) % presets.size]
            updateDspAndPush(uiState.dsp.copy(crossfeed = next))
        }
        override fun onToggleLimiter() = updateDspAndPush(uiState.dsp.copy(limiterEnabled = !uiState.dsp.limiterEnabled))
    }

    private val settingsActions = object : SettingsActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) {
            val updated = transform(uiState.appearance)
            appearanceStore.save(updated)
            uiState = uiState.copy(appearance = updated)
        }
        override fun onPickCustomBackdropImage() { pickBackdropLauncher.launch(arrayOf("image/*")) }
        override fun onStartDaemon() {
            ensureDaemonStarted()
            lifecycleScope.launch {
                delay(750)
                val running = KanarivBridge.isDaemonRunning()
                uiState = uiState.copy(daemonRunning = running)
                if (running) syncDaemonState()
            }
        }
        override fun onStopDaemon() {
            stopService(Intent(this@MainActivity, KanarivService::class.java))
            syncedOnce = false
            uiState = uiState.copy(daemonRunning = false)
        }
        override fun onImportAudio() { pickAudioLauncher.launch(arrayOf("audio/*")) }
    }

    private fun updateDspAndPush(next: DspState) {
        uiState = uiState.copy(dsp = next)
        dspPushJob?.cancel()
        dspPushJob = lifecycleScope.launch {
            delay(60)
            KanarivRepository.setDsp(next)
        }
    }

    private suspend fun syncDaemonState() {
        refreshQueues()
        refreshLibrary()
        refreshDsp()
        if (!autoScannedOnLaunch && hasAudioReadPermission()) {
            autoScannedOnLaunch = true
            triggerLibraryScan(quiet = true)
        }
    }

    private suspend fun refreshQueues() {
        KanarivRepository.listQueues()?.let { qs -> if (qs.isNotEmpty()) uiState = uiState.copy(queues = qs) }
        KanarivRepository.listActiveQueueTracks()?.let { tracks -> uiState = uiState.copy(queueTracks = tracks) }
    }

    private suspend fun refreshBookmarks() {
        val map = uiState.libraryTracks.associateBy { it.id }
        KanarivRepository.listBookmarks(trackId = null, knownTracks = map)?.let {
            uiState = uiState.copy(bookmarks = it)
        }
    }

    private suspend fun refreshLibrary() {
        val tracks = KanarivRepository.listTracks(uiState.librarySearchQuery)
        val folders = tracks?.mapNotNull { it.path.substringBeforeLast('/', "").takeIf(String::isNotBlank) }?.distinct()
        val playlists = KanarivRepository.listPlaylists()
        val favs = KanarivRepository.getFavoriteTrackIds()
        val map = (tracks ?: uiState.libraryTracks).associateBy { it.id }
        val bookmarks = KanarivRepository.listBookmarks(trackId = null, knownTracks = map)
        val stats = KanarivRepository.getLibraryStats(topN = 5)
        val history = KanarivRepository.listHistory(limit = 80)

        uiState = uiState.copy(
            libraryTracks = tracks ?: uiState.libraryTracks,
            folders = folders ?: uiState.folders,
            playlists = playlists ?: uiState.playlists,
            favoriteTrackIds = favs,
            bookmarks = bookmarks ?: uiState.bookmarks,
            stats = stats ?: uiState.stats,
            history = history ?: uiState.history,
            currentTrack = uiState.currentTrack?.let { it.copy(isFavorite = it.id in favs) },
        )
    }

    private suspend fun refreshDsp() {
        KanarivRepository.getDsp()?.let { dsp ->
            val presets = KanarivRepository.listEqPresets().orEmpty()
            uiState = uiState.copy(dsp = if (presets.isNotEmpty()) dsp.copy(presets = presets) else dsp)
        }
    }

    private suspend fun refreshTrackExtras(trackId: Long, path: String) {
        KanarivRepository.getWaveform(path)?.let { uiState = uiState.copy(waveformPeaks = it) }
        KanarivRepository.getLyrics(trackId)?.let { uiState = uiState.copy(lyricsLines = it) }
        if (path.isNotBlank()) {
            KanarivRepository.loadEmbeddedArtwork(path)?.let { bmp ->
                uiState.currentTrack?.let { cur ->
                    uiState = uiState.copy(currentTrack = cur.copy(artwork = bmp))
                }
            }
        }
    }

    private fun triggerLibraryScan(quiet: Boolean) {
        if (scanJob?.isActive == true) return
        scanJob = lifecycleScope.launch {
            uiState = uiState.copy(isScanningLibrary = true)
            try {
                scanDeviceMusicFolders(quiet = quiet)
            } finally {
                uiState = uiState.copy(isScanningLibrary = false)
            }
        }
    }

    private suspend fun scanDeviceMusicFolders(quiet: Boolean = false) {
        val watched = libraryWatcher.getWatchedFolders()
        uiState = uiState.copy(watchedFolders = watched)
        var added = 0
        for (dir in watched) {
            if (File(dir).isDirectory) added += KanarivRepository.scanDirectory(dir)
        }
        val mediaPaths = withContext(Dispatchers.IO) { libraryWatcher.queryWatchedAudioPaths() }
        val knownPaths = uiState.libraryTracks.mapTo(HashSet()) { it.path }
        for (path in mediaPaths) {
            if (path !in knownPaths && File(path).isFile && KanarivRepository.libraryAdd(path)) {
                added++
            }
        }
        refreshLibrary()
        if (!quiet || added > 0) {
            val msg = if (added > 0) "Imported $added new track${if (added == 1) "" else "s"}" else "Library up to date"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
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
                refreshQueues()
                refreshLibrary()
                if (path.isNotBlank()) refreshTrackExtras(uiState.currentTrack?.id ?: 0L, path)
            }
            Toast.makeText(this@MainActivity, if (ok) "Playing: $displayName" else "Failed to import: $displayName", Toast.LENGTH_SHORT).show()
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
