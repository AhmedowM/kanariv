package com.kanariv.shared.controller

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.kanariv.shared.data.BatchTagEditEntry
import com.kanariv.shared.data.KanarivRepository
import com.kanariv.shared.data.KanarivTransport
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.data.StatusReply
import com.kanariv.shared.data.currentEpochMillis
import com.kanariv.shared.ui.screens.EqActions
import com.kanariv.shared.ui.screens.LibraryActions
import com.kanariv.shared.ui.screens.NowPlayingActions
import com.kanariv.shared.ui.screens.QueueActions
import com.kanariv.shared.ui.screens.SettingsActions
import com.kanariv.shared.ui.screens.TagEditPayload
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.CrossfeedPreset
import com.kanariv.shared.ui.state.DspState
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.LibraryCategory
import com.kanariv.shared.ui.state.LibraryCollection
import com.kanariv.shared.ui.state.ParametricBand
import com.kanariv.shared.ui.state.PlaylistItem
import com.kanariv.shared.ui.state.RepeatMode
import com.kanariv.shared.ui.state.SettingsCategory
import com.kanariv.shared.ui.state.SleepTimerOption
import com.kanariv.shared.ui.state.StatsTimeRange
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.extractTitleFromPath
import com.kanariv.shared.ui.state.parseLrcLines
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Platform-specific hooks injected by Android (`MainActivity`) or Desktop (`Main.kt`).
 */
interface KanarivPlatformHooks {
    fun persistAppearance(settings: AppearanceSettings) {}
    fun onPickCustomBackdrop() {}
    fun onAddFolder() {}
    fun onRemoveFolder(path: String) {}
    fun onRescanLibrary() {}
    fun onStartDaemon() {}
    fun onStopDaemon() {}
    fun onImportAudio() {}
    fun onExportPlaylist(playlistName: String, format: String, content: String) {}
    fun onImportPlaylist() {}
    fun onExportConfig() {}
    fun onImportConfig() {}
    fun onExportLibrary() {}
    fun onImportLibrary() {}
    fun onPickTrackCover(trackId: Long) {}
    fun onAdjustSystemVolume(deltaSteps: Int) {}
    fun onStatusSynced(status: StatusReply, displayTitle: String, displayArtist: String, album: String) {}
    fun onShowToast(message: String) {}
}

/**
 * Shared application controller managing all UI state, repository IPC, debounced DSP writes,
 * isolated telemetry updates, sleep timer, A-B repeat, and navigation across Android & Desktop.
 */
class KanarivController(
    val transport: KanarivTransport,
    private val scope: CoroutineScope,
    private val hooks: KanarivPlatformHooks = object : KanarivPlatformHooks {},
    initialAppearance: AppearanceSettings = AppearanceSettings(),
    initialWatchedFolders: List<String> = emptyList(),
) {
    val repository = KanarivRepository(transport)

    var uiState by mutableStateOf(
        KanarivUiState(
            daemonRunning = transport.isDaemonRunning(),
            appearance = initialAppearance,
            watchedFolders = initialWatchedFolders,
        ),
    )
        private set

    var showBookmarkDialog by mutableStateOf(false)
    var showLyricsEditor by mutableStateOf(false)
    var showLiveAnalysis by mutableStateOf(false)

    val canHandleBack: Boolean
        get() = showLiveAnalysis ||
            uiState.inspectedTrack != null ||
            showBookmarkDialog ||
            showLyricsEditor ||
            uiState.activeScreen != AppScreen.NOW_PLAYING ||
            uiState.showLyrics

    private var sleepTimerJob: Job? = null
    private var dspPushJob: Job? = null
    private var searchJob: Job? = null
    private var toastJob: Job? = null
    private var trackCoverJob: Job? = null
    private var trackLyricsJob: Job? = null
    private var trackWaveformJob: Job? = null
    private var lastLoadedTrackKey: String = ""
    private var syncedOnce: Boolean = false
    private var initialStatusFetched: Boolean = false
    private var pendingSwitchFromKey: String? = null
    private var pendingSwitchTargetKey: String? = null
    private var pendingSwitchExpiresAtMs: Long = 0L
    private var trackSwitchSeq: Long = 0L

    fun showMessage(message: String) {
        hooks.onShowToast(message)
        uiState = uiState.copy(statusMessage = message)
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2400L)
            if (uiState.statusMessage == message) {
                uiState = uiState.copy(statusMessage = null)
            }
        }
    }

    fun updateWatchedFolders(folders: List<String>) {
        uiState = uiState.copy(watchedFolders = folders)
    }

    fun onSetFoldPosture(posture: com.kanariv.shared.ui.state.FoldPosture) {
        if (uiState.foldPosture != posture) {
            uiState = uiState.copy(foldPosture = posture)
        }
    }

    fun onOpenFolderTree(parentPath: String = "") {
        scope.launch {
            val tree = repository.getFolderTree(parentPath)
            if (tree != null) {
                uiState = uiState.copy(folderTree = tree)
            }
        }
    }

    fun onActiveAudioDeviceChanged(deviceKey: String, displayName: String) {
        if (deviceKey.isBlank()) return
        val changed = uiState.activeAudioDeviceKey != deviceKey
        uiState = uiState.copy(
            activeAudioDeviceKey = deviceKey,
            activeAudioDeviceName = displayName,
        )
        if (!changed) return
        scope.launch {
            val profiles = repository.listDeviceProfiles() ?: uiState.deviceProfiles
            uiState = uiState.copy(deviceProfiles = profiles)
            val match = profiles.firstOrNull { it.deviceKey == deviceKey && it.autoApply } ?: return@launch
            if (match.eqPreset.isNotBlank()) {
                repository.loadEqPreset(match.eqPreset)?.let { loaded ->
                    uiState = uiState.copy(dsp = loaded)
                }
            }
            val updatedDsp = uiState.dsp.copy(
                preampDb = match.preampDb,
                crossfeed = com.kanariv.shared.ui.state.CrossfeedPreset.entries.getOrElse(match.crossfeedPreset) { uiState.dsp.crossfeed },
            )
            repository.setDsp(updatedDsp)?.let { applied ->
                uiState = uiState.copy(dsp = applied)
            }
            if (match.volume in 0f..1f) {
                repository.setVolume(levelPct = match.volume * 100f)
            }
            showMessage("Applied audio profile for ${match.displayName.ifBlank { displayName }}")
        }
    }

    fun onSaveCurrentDeviceProfile() {
        val key = uiState.activeAudioDeviceKey
        if (key.isBlank()) {
            showMessage("No active audio output detected")
            return
        }
        val name = uiState.activeAudioDeviceName.ifBlank { key }
        val profile = com.kanariv.shared.ui.state.DeviceAudioProfileItem(
            deviceKey = key,
            displayName = name,
            eqPreset = uiState.dsp.selectedPreset,
            preampDb = uiState.dsp.preampDb,
            crossfeedPreset = uiState.dsp.crossfeed.ordinal,
            volume = uiState.volumePct / 100f,
            autoApply = true,
        )
        scope.launch {
            val updated = repository.saveDeviceProfile(profile)
            if (updated != null) {
                uiState = uiState.copy(deviceProfiles = updated)
                showMessage("Saved audio profile for $name")
            } else {
                showMessage("Could not save device profile")
            }
        }
    }

    fun onDeleteDeviceProfile(deviceKey: String) {
        scope.launch {
            val updated = repository.deleteDeviceProfile(deviceKey)
            if (updated != null) {
                uiState = uiState.copy(deviceProfiles = updated)
                showMessage("Removed device profile")
            }
        }
    }

    fun onTagsFromFilename(trackIds: List<Long>, pattern: String, dryRun: Boolean = false) {
        scope.launch {
            val res = repository.tagsFromFilename(trackIds, pattern, dryRun)
            if (res == null) {
                showMessage("Tag extraction failed")
            } else {
                val okCount = res.count { it.error.isEmpty() }
                showMessage(if (dryRun) "Preview matched $okCount/${res.size} tracks" else "Updated tags for $okCount/${res.size} tracks")
            }
        }
    }

    fun onRenameFromTags(trackIds: List<Long>, pattern: String, dryRun: Boolean = false) {
        scope.launch {
            val res = repository.renameFromTags(trackIds, pattern, dryRun)
            if (res == null) {
                showMessage("Rename failed")
            } else {
                val okCount = res.count { it.error.isEmpty() }
                showMessage(if (dryRun) "Preview ready for $okCount/${res.size} files" else "Renamed $okCount/${res.size} files")
            }
        }
    }

    fun onExportAudioClip(
        trackId: Long,
        outputPath: String,
        format: String = "wav",
        startMs: Long = 0L,
        endMs: Long = 0L,
    ) {
        scope.launch {
            val ok = repository.exportAudioClip(trackId, outputPath, format, startMs, endMs, 15, 15)
            showMessage(if (ok) "Exported clip to ${outputPath.substringAfterLast('/')}" else "Audio export failed")
        }
    }

    fun setScanningLibrary(scanning: Boolean) {
        uiState = uiState.copy(isScanningLibrary = scanning)
    }

    fun setDaemonRunning(running: Boolean) {
        if (!running) {
            resetDaemonSessionState()
        } else {
            uiState = uiState.copy(daemonRunning = true)
        }
    }

    private fun resetDaemonSessionState() {
        sleepTimerJob?.cancel()
        dspPushJob?.cancel()
        searchJob?.cancel()
        trackCoverJob?.cancel()
        trackLyricsJob?.cancel()
        trackWaveformJob?.cancel()
        lastLoadedTrackKey = ""
        syncedOnce = false
        initialStatusFetched = false
        pendingSwitchFromKey = null
        pendingSwitchTargetKey = null
        pendingSwitchExpiresAtMs = 0L
        trackSwitchSeq = 0L
        PlaybackTelemetry.reset()
        uiState = uiState.copy(
            daemonRunning = false,
            isPlaying = false,
            previewingTrackPath = null,
            previewingTrackTitle = null,
        )
    }

    fun updateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) {
        val updated = transform(uiState.appearance)
        hooks.persistAppearance(updated)
        uiState = uiState.copy(appearance = updated)
    }

    fun updateCurrentArtwork(trackId: Long, artwork: ImageBitmap) {
        val cur = uiState.currentTrack
        // Only fill missing artwork from MediaSession/StateBus; never overwrite an already-loaded full-res cover.
        if (cur != null && cur.artwork == null && (cur.id == trackId || trackId == 0L)) {
            uiState = uiState.copy(currentTrack = cur.copy(artwork = artwork))
        }
    }

    /**
     * Handles platform back navigation (Android Predictive Back / Desktop Esc).
     * Returns true if consumed; false if already at root Now Playing screen.
     */
    fun handleBack(): Boolean {
        if (showLiveAnalysis) {
            showLiveAnalysis = false
            return true
        }
        if (uiState.inspectedTrack != null) {
            uiState = uiState.copy(inspectedTrack = null)
            return true
        }
        if (showBookmarkDialog) {
            showBookmarkDialog = false
            return true
        }
        if (showLyricsEditor) {
            showLyricsEditor = false
            return true
        }
        if (uiState.activeScreen == AppScreen.LIBRARY &&
            (uiState.activeCollection != null || uiState.activePlaylist != null || uiState.activeDrillTitle != null)
        ) {
            uiState = uiState.copy(
                activeCollection = null,
                activePlaylist = null,
                activeDrillTitle = null,
                collectionTracks = emptyList(),
            )
            return true
        }
        if (uiState.activeScreen == AppScreen.LIBRARY && uiState.libraryCategory != LibraryCategory.PLAYLISTS) {
            uiState = uiState.copy(libraryCategory = LibraryCategory.PLAYLISTS)
            return true
        }
        if (uiState.activeScreen == AppScreen.SETTINGS && uiState.activeSettingsCategory != null) {
            uiState = uiState.copy(activeSettingsCategory = null)
            return true
        }
        if (uiState.activeScreen != AppScreen.NOW_PLAYING) {
            uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING, activeSettingsCategory = null)
            return true
        }
        if (uiState.showLyrics) {
            uiState = uiState.copy(showLyrics = false)
            return true
        }
        return false
    }

    fun navigateTo(screen: AppScreen) {
        if (screen != uiState.activeScreen && !uiState.previewingTrackPath.isNullOrBlank()) {
            stopPreview()
        }
        uiState = uiState.copy(
            activeScreen = screen,
            activeSettingsCategory = if (screen == AppScreen.SETTINGS) null else uiState.activeSettingsCategory,
        )
        if (uiState.daemonRunning) {
            scope.launch {
                when (screen) {
                    AppScreen.QUEUE -> refreshQueues()
                    AppScreen.LIBRARY -> refreshLibrary()
                    AppScreen.EQ -> {
                        refreshDsp()
                        refreshSettingsData()
                    }
                    AppScreen.SETTINGS -> {
                        refreshSettingsData()
                        if (uiState.buildInfoText.isBlank()) {
                            repository.getBuildInfoJson()?.let { text ->
                                uiState = uiState.copy(buildInfoText = text)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * One iteration of the status sync loop.
     * Deliberately NEVER writes `positionSec` into `uiState` on steady playback ticks —
     * `PlaybackTelemetry` receives every tick so the root Compose tree incurs 0 recompositions.
     *
     * When [useWaitWhenIdle] is true and playback is paused/stopped, this long-polls via
     * `StatusWait` (unlocked in both C++ Service and Android JNI) so idle CPU/battery usage
     * drops dramatically while waking instantly on headset/notification/CLI state changes.
     */
    suspend fun pollStatusTick(useWaitWhenIdle: Boolean = false) {
        val running = transport.isDaemonRunning()
        if (!running) {
            if (uiState.daemonRunning) {
                resetDaemonSessionState()
            }
            return
        }
        val needsInitialSync = !syncedOnce
        if (needsInitialSync) {
            syncedOnce = true
        }

        val previewing = !uiState.previewingTrackPath.isNullOrBlank()
        val shouldWait = useWaitWhenIdle && initialStatusFetched && !uiState.isPlaying && !previewing
        val status = if (shouldWait) {
            repository.waitStatus(timeoutMs = 2500) ?: repository.getStatus()
        } else {
            repository.getStatus()
        } ?: return
        applyStatusReply(status, needsInitialSync = needsInitialSync)
    }

    private fun applyStatusReply(status: StatusReply, needsInitialSync: Boolean = false) {
        initialStatusFetched = true
        // PlaybackState wire ordinals (`wire.hpp`): Stopped=0, Ready=1, Playing=2, Paused=3, Error=4
        val playing = status.stateValue == 2
        val trackKey = "${status.trackId}:${status.path}"
        val hasTrackPayload = status.trackId != 0L || status.path.isNotBlank() || status.title.isNotBlank()

        // Guard against stale StatusReq/StatusWait polls arriving while an optimistic Next/Prev
        // command is still executing on the C++ engine, preventing a B -> A -> B visual bounce.
        if (pendingSwitchTargetKey != null) {
            if (trackKey == pendingSwitchFromKey && currentEpochMillis() < pendingSwitchExpiresAtMs) {
                return
            }
            pendingSwitchFromKey = null
            pendingSwitchTargetKey = null
        }

        val trackChanged = trackKey != lastLoadedTrackKey && hasTrackPayload
        val trackCleared = !hasTrackPayload && uiState.currentTrack != null

        // High-frequency sleep timer countdown goes straight to PlaybackTelemetry (0 shell recompositions).
        PlaybackTelemetry.updateSleepRemainingSec(status.sleepTimerRemainingSec)

        // Sync daemon-authoritative sleep timer mode/track-count changes back to UI state.
        val curSleep = uiState.sleepTimerState
        val sleepModeChanged = status.sleepTimerMode != curSleep.mode ||
            status.sleepTimerRemainingTracks != curSleep.remainingTracks ||
            (status.sleepTimerMode != "off" && status.sleepTimerFinishTrack != curSleep.finishTrack)
        if (sleepModeChanged) {
            val nextSleepState = curSleep.copy(
                mode = status.sleepTimerMode,
                remainingTracks = status.sleepTimerRemainingTracks,
                finishTrack = if (status.sleepTimerMode == "off") curSleep.finishTrack else status.sleepTimerFinishTrack,
            )
            val nextLegacyOption = when (status.sleepTimerMode) {
                "off" -> SleepTimerOption.OFF
                "end_of_track" -> SleepTimerOption.END_OF_TRACK
                else -> uiState.sleepTimer
            }
            uiState = uiState.copy(sleepTimer = nextLegacyOption, sleepTimerState = nextSleepState)
        }

        val fileName = extractTitleFromPath(status.path)
        val displayTitle = if (hasTrackPayload) {
            status.title.ifBlank { if (status.path.isNotBlank()) fileName else "No track loaded" }
        } else {
            "No track loaded"
        }
        val displayArtist = if (hasTrackPayload) {
            status.artist.ifBlank { if (status.path.isNotBlank()) "Unknown Artist" else "" }
        } else {
            ""
        }

        // High-frequency telemetry update ONLY (0 shell recompositions!).
        if (hasTrackPayload) {
            PlaybackTelemetry.updatePlayback(status.posSec, status.durSec, playing)
        } else {
            PlaybackTelemetry.updatePlayback(0.0, 0.0, false)
        }
        if (status.previewActive) {
            PlaybackTelemetry.updatePreview(status.previewPosSec, status.previewDurSec)
        } else if (PlaybackTelemetry.previewDurationSec.value > 0.0 || PlaybackTelemetry.previewPositionSec.value > 0.0) {
            PlaybackTelemetry.updatePreview(0.0, 0.0)
        }

        // Resolve preview banner state from authoritative daemon status.
        val nextPreviewPath = if (status.previewActive) {
            status.previewFile.ifBlank { uiState.previewingTrackPath }
        } else {
            null
        }
        val previewSwitched = nextPreviewPath != uiState.previewingTrackPath
        val nextPreviewTitle = if (status.previewActive) {
            if (!previewSwitched && uiState.previewingTrackTitle != null) {
                uiState.previewingTrackTitle
            } else {
                status.previewFile.takeIf { it.isNotBlank() }?.let(::extractTitleFromPath)
                    ?: uiState.previewingTrackTitle
            }
        } else {
            null
        }

        val durChanged = status.durSec > 0.0 && abs(status.durSec - uiState.durationSec) > 0.25
        val nextVol = status.volPct.toFloat().coerceIn(0f, 100f)
        val volChanged = abs(nextVol - uiState.volumePct) >= 0.5f || status.muted != uiState.isMuted
        val curTrack = uiState.currentTrack
        val titleOrArtistChanged = hasTrackPayload && curTrack != null &&
            (curTrack.title != displayTitle || curTrack.artist != displayArtist)
        val prevPeekChanged = (status.prevTrackId != (uiState.prevTrackPeek?.id ?: 0L)) ||
            (status.prevTrackId != 0L && status.prevPath != (uiState.prevTrackPeek?.path ?: ""))
        val nextPeekChanged = (status.nextTrackId != (uiState.nextTrackPeek?.id ?: 0L)) ||
            (status.nextTrackId != 0L && status.nextPath != (uiState.nextTrackPeek?.path ?: ""))
        val needsStateWrite = trackChanged || trackCleared || titleOrArtistChanged || playing != uiState.isPlaying ||
            status.shuffle != uiState.shuffle ||
            status.repeatValue != uiState.repeat.nativeOrdinal ||
            durChanged || volChanged || previewSwitched || prevPeekChanged || nextPeekChanged || !uiState.daemonRunning

        var syncedAlbum = if (hasTrackPayload) curTrack?.album.orEmpty() else ""
        if (needsStateWrite) {
            val isFav = status.trackId != 0L && status.trackId in uiState.favoriteTrackIds
            val track = if (hasTrackPayload) {
                if (!trackChanged && curTrack != null) {
                    curTrack.copy(
                        title = displayTitle,
                        artist = displayArtist,
                        durationSec = if (status.durSec > 0.0) status.durSec else curTrack.durationSec,
                        isFavorite = isFav,
                    )
                } else {
                    val knownAlbum = uiState.libraryTracks.firstOrNull { it.id == status.trackId }?.album
                        ?: uiState.queueTracks.firstOrNull { it.id == status.trackId }?.album
                        ?: ""
                    syncedAlbum = knownAlbum
                    TrackItem(
                        id = status.trackId,
                        title = displayTitle,
                        artist = displayArtist,
                        album = knownAlbum,
                        durationSec = status.durSec,
                        isFavorite = isFav,
                        path = status.path,
                        artwork = if (status.path.isNotBlank()) {
                            PlatformArtwork.peekFullCover(status.path)
                                ?: PlatformArtwork.peekThumbnail(status.path)
                        } else {
                            null
                        },
                    )
                }
            } else {
                null
            }

            if (trackCleared) {
                lastLoadedTrackKey = ""
            }

            val prevPeek = if (hasTrackPayload && status.prevTrackId != 0L) {
                TrackItem(
                    id = status.prevTrackId,
                    title = status.prevTitle.ifBlank { extractTitleFromPath(status.prevPath) },
                    artist = status.prevArtist.ifBlank { if (status.prevPath.isNotBlank()) "Unknown Artist" else "" },
                    album = status.prevAlbum,
                    durationSec = status.prevDurSec,
                    path = status.prevPath,
                )
            } else {
                null
            }
            val nextPeek = if (hasTrackPayload && status.nextTrackId != 0L) {
                TrackItem(
                    id = status.nextTrackId,
                    title = status.nextTitle.ifBlank { extractTitleFromPath(status.nextPath) },
                    artist = status.nextArtist.ifBlank { if (status.nextPath.isNotBlank()) "Unknown Artist" else "" },
                    album = status.nextAlbum,
                    durationSec = status.nextDurSec,
                    path = status.nextPath,
                )
            } else {
                null
            }

            uiState = uiState.copy(
                daemonRunning = true,
                currentTrack = track,
                prevTrackPeek = prevPeek,
                nextTrackPeek = nextPeek,
                isPlaying = playing,
                durationSec = if (track == null) 0.0 else if (status.durSec > 0.0) status.durSec else uiState.durationSec,
                volumePct = nextVol,
                isMuted = status.muted,
                shuffle = status.shuffle,
                repeat = RepeatMode.entries.getOrElse(status.repeatValue) { RepeatMode.OFF },
                previewingTrackPath = nextPreviewPath,
                previewingTrackTitle = nextPreviewTitle,
                waveformPeaks = if (trackCleared) emptyList() else uiState.waveformPeaks,
                lyricsLines = if (trackCleared) emptyList() else uiState.lyricsLines,
                lyricsRawText = if (trackCleared) "" else uiState.lyricsRawText,
                abRepeat = if (trackChanged || trackCleared) {
                    uiState.abRepeat.copy(pointASec = null, pointBSec = null)
                } else {
                    uiState.abRepeat
                },
            )
        }

        hooks.onStatusSynced(status, displayTitle, displayArtist, syncedAlbum)

        if (needsInitialSync) {
            // Hydrate library/queues/DSP asynchronously AFTER initial status & currentTrack
            // are already committed to uiState so syncAll() never races with initial track display.
            scope.launch { syncAll() }
        }

        if (trackChanged) {
            lastLoadedTrackKey = trackKey
            scope.launch { refreshTrackExtras(status.trackId, status.path) }
        }
    }

    /** Polls deduplicated `(backend, reactivity)` feeds for all enabled visualizer layers and reactive 3D backdrop. */
    suspend fun pollSpectrumTick(): Boolean {
        val enabledLayers = uiState.appearance.visualizerLayers.filter { it.enabled }
        val app = uiState.appearance
        val visActive = transport.isDaemonRunning() &&
            PlaybackTelemetry.isPlaying.value &&
            uiState.activeScreen == AppScreen.NOW_PLAYING &&
            app.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA &&
            app.visualizerEnabled &&
            !app.reducedMotion &&
            enabledLayers.isNotEmpty()
        val reactive3DBackdrop = transport.isDaemonRunning() &&
            PlaybackTelemetry.isPlaying.value &&
            app.backdropMode == com.kanariv.shared.ui.theme.BackdropMode.ABSTRACT_3D_BLUR &&
            app.abstract3DMotion == com.kanariv.shared.ui.theme.Abstract3DMotion.REACTIVE &&
            !app.reducedMotion
        val active = visActive || reactive3DBackdrop
        if (active) {
            val uniqueKeys = LinkedHashSet<com.kanariv.shared.data.VisualizerFeedKey>()
            if (visActive) {
                for (layer in enabledLayers) {
                    uniqueKeys.add(
                        com.kanariv.shared.data.VisualizerFeedKey(
                            backend = layer.backend.wireName,
                            reactivity = layer.reactivity.wireName,
                        ),
                    )
                }
            }
            if (uniqueKeys.isEmpty() && reactive3DBackdrop) {
                uniqueKeys.add(
                    com.kanariv.shared.data.VisualizerFeedKey(
                        backend = "cava",
                        reactivity = "balanced",
                    ),
                )
            }
            uniqueKeys.forEachIndexed { idx, key ->
                repository.getVisualizerFrame(
                    bars = 28,
                    backend = key.backend,
                    reactivity = key.reactivity,
                )?.let { (bands, signals) ->
                    PlaybackTelemetry.updateVisualizerFeed(
                        key = key,
                        bands = bands,
                        signals = signals,
                        isPrimary = idx == 0,
                    )
                }
            }
        }
        return active
    }

    /**
     * Polls live `AudioFeaturesReq` into [PlaybackTelemetry] while either:
     * 1) The secondary Smart Audio DSP visualizer is active on Now Playing (high rate), or
     * 2) The user is inspecting the active playing track in Audio Info & Tags.
     */
    suspend fun pollAudioFeaturesTick(): Boolean {
        val inspected = uiState.inspectedTrack
        val cur = uiState.currentTrack
        val inspectingActive = inspected != null && cur != null &&
            ((inspected.id != 0L && inspected.id == cur.id) ||
                (inspected.path.isNotBlank() && inspected.path == cur.path))
        val active = transport.isDaemonRunning() &&
            PlaybackTelemetry.isPlaying.value &&
            (inspectingActive || isSecondaryVisualizerActive() || showLiveAnalysis)
        if (active) {
            PlaybackTelemetry.updateAudioFeatures(repository.getAudioFeatures())
        } else if (PlaybackTelemetry.audioFeatures.value != null) {
            PlaybackTelemetry.updateAudioFeatures(null)
        }
        return active
    }

    /** Returns true when high-FPS AudioFeatures polling is needed for the secondary visualizer. */
    fun isSecondaryVisualizerActive(): Boolean =
        transport.isDaemonRunning() &&
            PlaybackTelemetry.isPlaying.value &&
            uiState.activeScreen == AppScreen.NOW_PLAYING &&
            uiState.appearance.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA &&
            uiState.appearance.secondaryVisualizerStyle != SecondaryVisualizerStyle.OFF &&
            !uiState.appearance.reducedMotion

    /** Plays ad-hoc local audio files via `PlayFiles` (e.g. Android `ACTION_VIEW` intent). */
    fun playAdHocFiles(paths: List<String>, save: Boolean = false) {
        if (paths.isEmpty()) return
        scope.launch {
            if (repository.playFiles(paths, save = save)) {
                uiState = uiState.copy(
                    previewingTrackPath = null,
                    previewingTrackTitle = null,
                    activeScreen = AppScreen.NOW_PLAYING,
                )
                refreshQueues()
                pollStatusTick(useWaitWhenIdle = false)
            } else {
                showMessage("Could not open audio file")
            }
        }
    }

    /** Imports a `.m3u` / `.pls` / `.json` playlist file path via `PlaylistImport`. */
    fun importPlaylistFromPath(path: String, name: String? = null) {
        scope.launch {
            val report = repository.importPlaylist(path, name)
            if (report != null) {
                refreshLibrary()
                showMessage("Imported \"${report.name}\" (${report.matched} tracks)")
            } else {
                showMessage("Playlist import failed")
            }
        }
    }

    /** Exports engine configuration JSON to [path] via `ConfigExport`. */
    fun exportEngineConfigToPath(path: String, onDone: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = repository.exportConfig(path)
            showMessage(if (ok) "Engine config exported" else "Config export failed")
            onDone(ok)
        }
    }

    /** Imports engine configuration JSON from [path] via `ConfigImport` and refreshes live config. */
    fun importEngineConfigFromPath(path: String) {
        scope.launch {
            val ok = repository.importConfig(path)
            if (ok) {
                refreshSettingsData()
                showMessage("Engine config imported & applied")
            } else {
                showMessage("Invalid config file")
            }
        }
    }

    /** Adds [track] to [qid] (or active queue when null), either appending or inserting after current track. */
    fun addTrackToQueue(track: TrackItem, qid: Long? = null, playNext: Boolean = false) {
        val q = track.path.ifBlank { track.id.toString() }
        if (q.isBlank()) return
        scope.launch {
            if (repository.queueAdd(q, isSearch = false, qid = qid, playNext = playNext)) {
                refreshQueues()
                val queueLabel = qid?.let { id -> uiState.queues.firstOrNull { it.id == id }?.name }
                val msg = when {
                    playNext && queueLabel != null && qid != uiState.activeQueueId -> "Playing next in \"$queueLabel\""
                    playNext -> "Will play next"
                    queueLabel != null && qid != uiState.activeQueueId -> "Added to \"$queueLabel\""
                    else -> "Added to queue"
                }
                showMessage(msg)
            }
        }
    }

    /** Creates a new queue named [name] and immediately adds [track] to it. */
    fun createQueueAndAddTrack(name: String, track: TrackItem) {
        val trimmed = name.trim()
        val q = track.path.ifBlank { track.id.toString() }
        if (trimmed.isEmpty() || q.isBlank()) return
        scope.launch {
            val newId = repository.createQueue(trimmed)
            if (newId != null) {
                repository.queueAdd(q, isSearch = false, qid = newId, playNext = false)
                refreshQueues()
                showMessage("Added to \"$trimmed\"")
            }
        }
    }

    /** Creates a new playlist named [name] and immediately adds [track] to it. */
    fun createPlaylistAndAddTrack(name: String, track: TrackItem) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || track.id == 0L) return
        scope.launch {
            val newId = repository.createPlaylist(trimmed)
            if (newId != null) {
                repository.addTrackToPlaylist(newId, track.id)
                refreshLibrary()
                showMessage("Added to \"$trimmed\"")
            }
        }
    }

    /** Rates any track (updates currentTrack, inspectedTrack, library, and queue in-memory). */
    fun rateAnyTrack(trackId: Long, rating: Int) {
        if (trackId == 0L) return
        scope.launch {
            if (repository.rateTrack(trackId, rating)) {
                uiState = uiState.copy(
                    currentTrack = uiState.currentTrack?.let { if (it.id == trackId) it.copy(rating = rating) else it },
                    inspectedTrack = uiState.inspectedTrack?.let { if (it.id == trackId) it.copy(rating = rating) else it },
                    libraryTracks = uiState.libraryTracks.map { if (it.id == trackId) it.copy(rating = rating) else it },
                    queueTracks = uiState.queueTracks.map { if (it.id == trackId) it.copy(rating = rating) else it },
                    collectionTracks = uiState.collectionTracks.map { if (it.id == trackId) it.copy(rating = rating) else it },
                )
                showMessage(if (rating > 0) "Rated $rating / 5" else "Rating cleared")
            }
        }
    }

    private fun navigateToLibraryDrill(title: String, predicate: (TrackItem) -> Boolean) {
        val matching = uiState.libraryTracks.filter(predicate)
        if (!uiState.previewingTrackPath.isNullOrBlank()) stopPreview()
        uiState = uiState.copy(
            activeScreen = AppScreen.LIBRARY,
            activeCollection = null,
            activePlaylist = null,
            activeDrillTitle = title,
            collectionTracks = matching,
        )
    }

    /** Navigates to Library drilled into all tracks by [artist]. */
    fun goToArtist(artist: String) =
        navigateToLibraryDrill(artist) { it.artist.equals(artist, ignoreCase = true) }

    /** Navigates to Library drilled into all tracks from [album]. */
    fun goToAlbum(album: String) =
        navigateToLibraryDrill(album) { it.album.equals(album, ignoreCase = true) }

    /** Removes [track] from the active queue by position [queueIndex] or track ID. */
    fun removeTrackFromQueue(track: TrackItem, queueIndex: Int? = null) {
        if (uiState.isInspectingOtherQueue) return
        scope.launch {
            if (queueIndex != null) {
                repository.removeQueueAtPosition(queueIndex)?.let { updated ->
                    uiState = uiState.copy(queueTracks = updated)
                }
            } else if (track.id != 0L) {
                repository.removeQueueByTrackId(track.id)
            }
            refreshQueues()
            showMessage("Removed from queue")
        }
    }

    /** Removes [track] from playlist [playlistId] and refreshes active playlist tracks. */
    fun removeTrackFromPlaylist(playlistId: Long, track: TrackItem) {
        if (track.id == 0L) return
        scope.launch {
            if (repository.removeTrackFromPlaylist(playlistId, track.id)) {
                if (uiState.activePlaylist?.id == playlistId) {
                    repository.getPlaylistTracks(playlistId)?.let { tracks ->
                        uiState = uiState.copy(collectionTracks = tracks)
                    }
                }
                refreshLibrary()
                showMessage("Removed from playlist")
            }
        }
    }

    /** Stops any active quick-audition preview (auto-resuming paused queue playback). */
    fun stopPreview() {
        uiState = uiState.copy(previewingTrackPath = null, previewingTrackTitle = null)
        PlaybackTelemetry.updatePreview(0.0, 0.0)
        if (!uiState.daemonRunning) return
        scope.launch {
            repository.stopPreview()
            pollStatusTick(useWaitWhenIdle = false)
        }
    }

    /** Seeks the active quick-audition preview to [seconds]. */
    fun seekPreview(seconds: Double) {
        if (!uiState.daemonRunning) return
        val dur = PlaybackTelemetry.previewDurationSec.value
        val target = if (dur > 0.0) seconds.coerceIn(0.0, dur) else seconds.coerceAtLeast(0.0)
        PlaybackTelemetry.updatePreview(target, dur)
        scope.launch { repository.seekPreview(target) }
    }

    /** Exports the entire library catalog JSON to [path] via `LibraryExport`. */
    fun exportLibraryToPath(path: String, onDone: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = repository.exportLibrary(path)
            showMessage(if (ok) "Library exported" else "Library export failed")
            onDone(ok)
        }
    }

    /** Imports library catalog JSON from [path] via `LibraryImport` and refreshes library. */
    fun importLibraryFromPath(path: String) {
        scope.launch {
            val ok = repository.importLibrary(path)
            if (ok) {
                refreshLibrary()
                showMessage("Library imported")
            } else {
                showMessage("Invalid library JSON file")
            }
        }
    }

    /** Opens the platform image picker to replace embedded front-cover art on [trackId]. */
    fun requestPickTrackCover(trackId: Long) {
        if (trackId != 0L) hooks.onPickTrackCover(trackId)
    }

    /** Embeds [imagePath] (or removes cover when blank) on [trackId] and evicts artwork caches. */
    fun setTrackCoverFromPath(trackId: Long, imagePath: String) {
        if (trackId == 0L) return
        scope.launch {
            val ok = repository.setTrackCover(trackId, imagePath)
            if (!ok) {
                showMessage("Failed to update embedded cover art")
                return@launch
            }
            val targetPath = uiState.inspectedTrack?.takeIf { it.id == trackId }?.path
                ?: uiState.currentTrack?.takeIf { it.id == trackId }?.path
                ?: uiState.libraryTracks.firstOrNull { it.id == trackId }?.path
                ?: ""
            if (targetPath.isNotBlank()) {
                PlatformArtwork.evictCachedCover(targetPath)
            }
            val refreshedArt = if (imagePath.isNotBlank() && targetPath.isNotBlank()) {
                PlatformArtwork.loadFullCover(targetPath)
                    ?: repository.getTrackCoverBytes(trackId = trackId, path = targetPath)
                        ?.let { bytes -> withContext(Dispatchers.Default) { PlatformArtwork.decodeEncodedBytes(bytes) } }
            } else {
                null
            }
            if (refreshedArt != null && targetPath.isNotBlank()) {
                PlatformArtwork.putCachedThumbnail(targetPath, refreshedArt)
            }
            if (uiState.inspectedTrack?.id == trackId) {
                uiState = uiState.copy(inspectedTrack = uiState.inspectedTrack?.copy(artwork = refreshedArt))
            }
            if (uiState.currentTrack?.id == trackId) {
                uiState = uiState.copy(currentTrack = uiState.currentTrack?.copy(artwork = refreshedArt))
            }
            refreshLibrary()
            showMessage(if (imagePath.isBlank()) "Embedded cover removed" else "Embedded cover updated")
        }
    }

    /** Dispatches an AIMP-style cover art gesture action. */
    fun performCoverGesture(action: CoverGestureAction, verticalDeltaSteps: Int = 0) {
        val seekSec = uiState.appearance.holdSeekSeconds.toDouble()
        when (action) {
            CoverGestureAction.NONE -> Unit
            CoverGestureAction.NEXT_TRACK -> nowPlayingActions.onNext()
            CoverGestureAction.PREV_TRACK -> nowPlayingActions.onPrev()
            CoverGestureAction.PLAY_PAUSE -> nowPlayingActions.onTogglePlayPause()
            CoverGestureAction.SYSTEM_VOLUME -> if (verticalDeltaSteps != 0) {
                hooks.onAdjustSystemVolume(verticalDeltaSteps)
            }
            CoverGestureAction.TOGGLE_FULL_BLEED -> nowPlayingActions.onToggleCoverLayout()
            CoverGestureAction.TOGGLE_LYRICS -> nowPlayingActions.onToggleLyrics()
            CoverGestureAction.TOGGLE_FAVORITE -> nowPlayingActions.onToggleFavorite()
            CoverGestureAction.SEEK_FORWARD -> nowPlayingActions.onSeekBy(seekSec)
            CoverGestureAction.SEEK_BACKWARD -> nowPlayingActions.onSeekBy(-seekSec)
            CoverGestureAction.OPEN_INFO -> nowPlayingActions.onInspectCurrentTrack()
        }
    }

    suspend fun syncAll() {
        refreshQueues()
        refreshLibrary()
        refreshDsp()
        refreshSettingsData()
    }

    suspend fun refreshQueues() {
        repository.listQueues()?.let { qs ->
            if (qs.isNotEmpty()) {
                val activeId = qs.firstOrNull { it.isActive }?.id ?: uiState.activeQueueId
                val stillValidInspected = uiState.inspectedQueueId?.takeIf { id -> qs.any { it.id == id } && id != activeId }
                uiState = uiState.copy(
                    queues = qs,
                    activeQueueId = activeId,
                    inspectedQueueId = stillValidInspected,
                )
            }
        }
        repository.listActiveQueueTracks(order = uiState.queueViewOrder)?.let { tracks ->
            uiState = uiState.copy(queueTracks = tracks)
        }
        val inspectedId = uiState.inspectedQueueId
        if (inspectedId != null && inspectedId != uiState.activeQueueId) {
            repository.listQueueTracks(qid = inspectedId, order = uiState.queueViewOrder)?.let { tracks ->
                uiState = uiState.copy(inspectedQueueTracks = tracks)
            }
        }
    }

    suspend fun refreshBookmarks() {
        val map = uiState.libraryTracks.associateBy { it.id }
        repository.listBookmarks(trackId = null, knownTracks = map)?.let {
            uiState = uiState.copy(bookmarks = it)
        }
    }

    suspend fun refreshLibrary() = coroutineScope {
        val tracksDef = async { repository.listTracks(query = uiState.librarySearchQuery, limit = 0) }
        val allTracksForMetaDef = if (uiState.librarySearchQuery.isNotBlank()) {
            async { repository.listTracks(query = "", limit = 0) }
        } else {
            null
        }
        val playlistsDef = async { repository.listPlaylists(includeTrackCounts = true) }
        val favsDef = async { repository.getFavoriteTrackIdsOrNull() }
        val statsDef = async { repository.getLibraryStats(topN = 50) }
        val historyDef = async { repository.listHistory(limit = 120) }

        val tracks = tracksDef.await()
        val metaTracks = allTracksForMetaDef?.await() ?: tracks
        val folders = metaTracks?.mapNotNull {
            it.path.replace('\\', '/').substringBeforeLast('/', "").takeIf(String::isNotBlank)
        }?.distinct()
        val playlists = playlistsDef.await()
        val favs = favsDef.await()
        val effectiveFavs = favs ?: uiState.favoriteTrackIds
        val map = (metaTracks ?: uiState.libraryTracks).associateBy { it.id }
        val bookmarks = repository.listBookmarks(trackId = null, knownTracks = map)
        val stats = statsDef.await()
        val history = historyDef.await()

        uiState = uiState.copy(
            libraryTracks = tracks ?: uiState.libraryTracks,
            folders = folders ?: uiState.folders,
            playlists = playlists ?: uiState.playlists,
            favoriteTrackIds = effectiveFavs,
            bookmarks = bookmarks ?: uiState.bookmarks,
            stats = stats ?: uiState.stats,
            history = history ?: uiState.history,
            currentTrack = uiState.currentTrack?.let { it.copy(isFavorite = it.id in effectiveFavs) },
        )
    }

    suspend fun refreshDsp() {
        repository.getDsp()?.let { dsp ->
            val presets = repository.listEqPresets().orEmpty()
            uiState = uiState.copy(
                dsp = dsp.copy(
                    curveMode = uiState.dsp.curveMode,
                    selectedPreset = uiState.dsp.selectedPreset,
                    presets = if (presets.isNotEmpty()) presets else uiState.dsp.presets,
                ),
            )
        }
    }

    suspend fun refreshSettingsData() {
        val devs = repository.listDevices()
        val cfg = repository.listConfig()
        uiState = uiState.copy(
            devices = devs ?: uiState.devices,
            engineConfig = cfg ?: uiState.engineConfig,
        )
    }

    fun refreshTrackExtras(trackId: Long, path: String) {
        trackCoverJob?.cancel()
        trackLyricsJob?.cancel()
        trackWaveformJob?.cancel()

        // Clear stale lyrics/waveform from the previous track immediately.
        uiState = uiState.copy(
            lyricsRawText = "",
            lyricsLines = emptyList(),
            waveformPeaks = emptyList(),
        )

        // 1. Fast path: if the full-res cover was already pre-warmed (e.g. from neighbor peek),
        // avoid any redundant decode or second uiState artwork swap!
        if (path.isNotBlank()) {
            val cachedFull = PlatformArtwork.peekFullCover(path)
            if (cachedFull != null) {
                if (uiState.currentTrack?.path == path && uiState.currentTrack?.artwork !== cachedFull) {
                    uiState.currentTrack?.let { cur ->
                        uiState = uiState.copy(currentTrack = cur.copy(artwork = cachedFull))
                    }
                }
            } else {
                val cachedThumb = PlatformArtwork.peekThumbnail(path)
                if (cachedThumb != null && uiState.currentTrack?.artwork == null && uiState.currentTrack?.path == path) {
                    uiState.currentTrack?.let { cur ->
                        uiState = uiState.copy(currentTrack = cur.copy(artwork = cachedThumb))
                    }
                }
                trackCoverJob = scope.launch {
                    val bmp = PlatformArtwork.loadFullCover(path)
                        ?: repository.getTrackCoverBytes(trackId, path)?.let { bytes ->
                            withContext(Dispatchers.Default) { PlatformArtwork.decodeEncodedBytes(bytes) }
                        }
                    if (bmp != null && uiState.currentTrack?.path == path) {
                        uiState.currentTrack?.let { cur ->
                            uiState = uiState.copy(currentTrack = cur.copy(artwork = bmp))
                        }
                    }
                }
            }
        }

        // 2. Concurrent lyrics fetch (~5 ms).
        if (trackId != 0L) {
            trackLyricsJob = scope.launch {
                repository.getLyrics(trackId)?.let { payload ->
                    if (uiState.currentTrack?.id == trackId) {
                        uiState = uiState.copy(lyricsRawText = payload.rawText, lyricsLines = payload.lines)
                    }
                }
            }
        }

        // 3. Independent background waveform decode (can take 1-3 s; never blocks cover art!).
        if (path.isNotBlank()) {
            trackWaveformJob = scope.launch {
                repository.getWaveform(path)?.let { peaks ->
                    if (uiState.currentTrack?.path == path) {
                        uiState = uiState.copy(waveformPeaks = peaks)
                    }
                }
            }
        }
    }

    private fun optimisticSwitchToPeek(peek: TrackItem?) {
        val cur = uiState.currentTrack
        val fromKey = if (cur != null) "${cur.id}:${cur.path}" else ""
        if (peek == null || peek.id == 0L) {
            pendingSwitchFromKey = null
            pendingSwitchTargetKey = null
            return
        }
        val targetKey = "${peek.id}:${peek.path}"
        if (targetKey == fromKey) {
            pendingSwitchFromKey = null
            pendingSwitchTargetKey = null
            return
        }
        val art = if (peek.path.isNotBlank()) {
            PlatformArtwork.peekFullCover(peek.path) ?: PlatformArtwork.peekThumbnail(peek.path)
        } else {
            null
        }
        val promoted = peek.copy(
            isFavorite = peek.id in uiState.favoriteTrackIds,
            artwork = art,
        )
        val dur = if (promoted.durationSec > 0.0) promoted.durationSec else uiState.durationSec
        pendingSwitchFromKey = fromKey
        pendingSwitchTargetKey = targetKey
        pendingSwitchExpiresAtMs = currentEpochMillis() + 1500L
        lastLoadedTrackKey = targetKey
        PlaybackTelemetry.updatePlayback(0.0, dur, uiState.isPlaying)
        uiState = uiState.copy(
            currentTrack = promoted,
            durationSec = dur,
            abRepeat = uiState.abRepeat.copy(pointASec = null, pointBSec = null),
        )
        refreshTrackExtras(promoted.id, promoted.path)
    }

    private fun updateDspAndPush(next: DspState) {
        uiState = uiState.copy(dsp = next)
        dspPushJob?.cancel()
        dspPushJob = scope.launch {
            delay(50)
            repository.setDsp(next)
        }
    }

    fun toggleFavoriteForTrack(trackId: Long) {
        if (trackId == 0L || !uiState.daemonRunning) return
        val wasFav = trackId in uiState.favoriteTrackIds
        scope.launch {
            if (repository.toggleFavorite(trackId, wasFav)) {
                val nextFavs = if (wasFav) uiState.favoriteTrackIds - trackId else uiState.favoriteTrackIds + trackId
                val cur = uiState.currentTrack
                uiState = uiState.copy(
                    favoriteTrackIds = nextFavs,
                    currentTrack = cur?.let { if (it.id == trackId) it.copy(isFavorite = !wasFav) else it },
                )
                repository.listPlaylists(includeTrackCounts = true)?.let { pls ->
                    uiState = uiState.copy(playlists = pls)
                }
                showMessage(if (wasFav) "Removed from Favorites" else "Added to Favorites")
            }
        }
    }

    fun dismissInspectedTrack() {
        uiState = uiState.copy(inspectedTrack = null)
    }

    fun rateInspectedTrack(trackId: Long, rating: Int) = rateAnyTrack(trackId, rating)

    fun saveInspectedTags(trackId: Long, payload: TagEditPayload) {
        val track = uiState.inspectedTrack ?: return
        val entries = buildList {
            if (payload.title != track.title) add(BatchTagEditEntry(trackId, "title", payload.title))
            if (payload.artist != track.artist) add(BatchTagEditEntry(trackId, "artist", payload.artist))
            if (payload.album != track.album) add(BatchTagEditEntry(trackId, "album", payload.album))
            if (payload.albumArtist != track.albumArtist) add(BatchTagEditEntry(trackId, "album_artist", payload.albumArtist))
            if (payload.genre != track.genre) add(BatchTagEditEntry(trackId, "genre", payload.genre))
            if (payload.year.isNotBlank() && payload.year != track.year.toString()) {
                add(BatchTagEditEntry(trackId, "year", payload.year))
            }
        }
        scope.launch {
            val ok = if (entries.isEmpty()) true else {
                val res = repository.batchEditTags(entries)
                res != null && res.failed == 0
            }
            showMessage(if (ok) "Tags saved" else "Some tags failed to save")
            refreshLibrary()
            repository.getTrackTag(trackId)?.let { updated ->
                if (uiState.inspectedTrack?.id == trackId) {
                    uiState = uiState.copy(inspectedTrack = updated.copy(artwork = track.artwork))
                }
            }
        }
    }

    fun saveBookmark(note: String) {
        val track = uiState.currentTrack ?: return
        val pos = PlaybackTelemetry.positionSec.value.takeIf { it > 0.0 } ?: uiState.positionSec
        scope.launch {
            if (repository.addBookmark(track.id, pos, note)) {
                refreshBookmarks()
                showMessage("Bookmark saved")
            }
        }
    }

    fun saveLyrics(rawText: String) {
        val tid = uiState.currentTrack?.id ?: return
        val synced = rawText.contains('[')
        scope.launch {
            if (repository.setLyrics(tid, rawText, synced)) {
                uiState = uiState.copy(lyricsRawText = rawText, lyricsLines = parseLrcLines(rawText), showLyrics = true)
                showMessage("Lyrics saved")
            }
        }
    }

    fun removeLyrics() {
        val tid = uiState.currentTrack?.id ?: return
        scope.launch {
            if (repository.removeLyrics(tid)) {
                uiState = uiState.copy(lyricsRawText = "", lyricsLines = emptyList())
                showMessage("Lyrics cleared")
            }
        }
    }

    // ---- Action Interfaces -----------------------------------------------

    val nowPlayingActions = object : NowPlayingActions {
        override fun onOpenDrawer() = Unit
        override fun onOpenQueue() = navigateTo(AppScreen.QUEUE)
        override fun onOpenLibrary() = navigateTo(AppScreen.LIBRARY)
        override fun onOpenEq() = navigateTo(AppScreen.EQ)
        override fun onInspectCurrentTrack() {
            val cur = uiState.currentTrack ?: return
            scope.launch {
                val full = repository.getCurrentTrackInfo()
                    ?: repository.getTrackTag(cur.id, cur.path)
                    ?: cur
                uiState = uiState.copy(inspectedTrack = full.copy(artwork = cur.artwork))
            }
        }
        override fun onTogglePlayPause() {
            if (uiState.daemonRunning) {
                transport.togglePlayPause()
                val next = !uiState.isPlaying
                uiState = uiState.copy(
                    isPlaying = next,
                    previewingTrackPath = if (next) null else uiState.previewingTrackPath,
                    previewingTrackTitle = if (next) null else uiState.previewingTrackTitle,
                )
                PlaybackTelemetry.updatePlayback(PlaybackTelemetry.positionSec.value, uiState.durationSec, next)
            }
        }
        override fun onRestartTrack() {
            if (!uiState.daemonRunning) return
            scope.launch {
                if (repository.restartTrack()) {
                    PlaybackTelemetry.updatePlayback(0.0, uiState.durationSec, true)
                    uiState = uiState.copy(isPlaying = true, previewingTrackPath = null, previewingTrackTitle = null)
                    showMessage("Track restarted")
                }
            }
        }
        override fun onStopPlayback() {
            if (!uiState.daemonRunning) return
            transport.stop()
            PlaybackTelemetry.updatePlayback(0.0, uiState.durationSec, false)
            uiState = uiState.copy(isPlaying = false, previewingTrackPath = null, previewingTrackTitle = null)
            showMessage("Playback stopped")
        }
        override fun onSetVolume(levelPct: Float) {
            val clamped = levelPct.coerceIn(0f, 100f)
            uiState = uiState.copy(volumePct = clamped, isMuted = clamped <= 0.01f)
            if (!uiState.daemonRunning) return
            scope.launch { repository.setVolume(levelPct = clamped) }
        }
        override fun onToggleMute() {
            val nextMute = !uiState.isMuted
            uiState = uiState.copy(isMuted = nextMute)
            if (!uiState.daemonRunning) return
            scope.launch {
                repository.setVolume(mute = nextMute)
                pollStatusTick(useWaitWhenIdle = false)
            }
        }
        override fun onNext() {
            if (!uiState.daemonRunning) return
            val seq = ++trackSwitchSeq
            optimisticSwitchToPeek(uiState.nextTrackPeek)
            scope.launch {
                val reply = repository.nextTrack()
                if (seq == trackSwitchSeq) {
                    pendingSwitchFromKey = null
                    pendingSwitchTargetKey = null
                    if (reply != null) {
                        applyStatusReply(reply)
                    } else {
                        pollStatusTick(useWaitWhenIdle = false)
                    }
                }
            }
        }
        override fun onPrev() {
            if (!uiState.daemonRunning) return
            val seq = ++trackSwitchSeq
            optimisticSwitchToPeek(uiState.prevTrackPeek)
            scope.launch {
                val reply = repository.prevTrack()
                if (seq == trackSwitchSeq) {
                    pendingSwitchFromKey = null
                    pendingSwitchTargetKey = null
                    if (reply != null) {
                        applyStatusReply(reply)
                    } else {
                        pollStatusTick(useWaitWhenIdle = false)
                    }
                }
            }
        }
        override fun onSeekFraction(fraction: Float) {
            val dur = PlaybackTelemetry.durationSec.value.takeIf { it > 0.0 } ?: uiState.durationSec
            val pos = (fraction * dur).coerceIn(0.0, dur)
            if (uiState.daemonRunning) transport.seekTo(pos)
            PlaybackTelemetry.updatePlayback(pos, dur, uiState.isPlaying)
        }
        override fun onSeekSeconds(seconds: Double) {
            val dur = PlaybackTelemetry.durationSec.value.takeIf { it > 0.0 } ?: uiState.durationSec
            val pos = if (dur > 0.0) seconds.coerceIn(0.0, dur) else seconds.coerceAtLeast(0.0)
            if (uiState.daemonRunning) transport.seekTo(pos)
            PlaybackTelemetry.updatePlayback(pos, dur, uiState.isPlaying)
        }
        override fun onSeekBy(deltaSeconds: Double) {
            if (!uiState.daemonRunning) return
            val dur = PlaybackTelemetry.durationSec.value.takeIf { it > 0.0 } ?: uiState.durationSec
            val cur = PlaybackTelemetry.positionSec.value
            val nextPos = (cur + deltaSeconds).coerceIn(0.0, dur.coerceAtLeast(0.0))
            PlaybackTelemetry.updatePlayback(nextPos, dur, uiState.isPlaying)
            scope.launch {
                if (!repository.seekBy(deltaSeconds)) {
                    transport.seekTo(nextPos)
                }
            }
            val label = if (deltaSeconds > 0) "+${deltaSeconds.toInt()}s" else "${deltaSeconds.toInt()}s"
            showMessage("Seek $label")
        }
        override fun onToggleShuffle() {
            val next = !uiState.shuffle
            if (uiState.daemonRunning) transport.setShuffle(next)
            uiState = uiState.copy(shuffle = next)
        }
        override fun onCycleRepeat() {
            val next = RepeatMode.entries[(uiState.repeat.ordinal + 1) % RepeatMode.entries.size]
            if (uiState.daemonRunning) transport.setRepeat(next.nativeOrdinal)
            uiState = uiState.copy(repeat = next)
        }
        override fun onToggleLyrics() {
            val show = !uiState.showLyrics
            uiState = uiState.copy(showLyrics = show)
            val id = uiState.currentTrack?.id ?: 0L
            if (show && id != 0L && uiState.daemonRunning) {
                scope.launch {
                    repository.getLyrics(id)?.let { payload ->
                        uiState = uiState.copy(lyricsRawText = payload.rawText, lyricsLines = payload.lines)
                    }
                }
            }
        }
        override fun onEditLyrics() {
            if ((uiState.currentTrack?.id ?: 0L) != 0L) showLyricsEditor = true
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
        override fun onToggleFavorite() = toggleFavoriteForTrack(uiState.currentTrack?.id ?: 0L)
        override fun onRateCurrentTrack(rating: Int) {
            val tid = uiState.currentTrack?.id ?: return
            rateAnyTrack(tid, rating)
        }
        override fun onRemoveCurrentFromQueue() {
            val tid = uiState.currentTrack?.id ?: return
            if (tid == 0L) return
            scope.launch {
                repository.removeQueueByTrackId(tid)
                refreshQueues()
                showMessage("Removed from queue")
            }
        }
        override fun onAddCurrentToPlaylist(playlistId: Long) {
            val tid = uiState.currentTrack?.id ?: return
            if (tid == 0L) return
            scope.launch {
                val ok = repository.addTrackToPlaylist(playlistId, tid)
                refreshLibrary()
                showMessage(if (ok) "Added to playlist" else "Already in playlist")
            }
        }
        override fun onSelectSleepTimer(option: SleepTimerOption) {
            sleepTimerJob?.cancel()
            when (option) {
                SleepTimerOption.OFF -> onCancelSleepTimer()
                SleepTimerOption.END_OF_TRACK -> onStartSleepTracks(1)
                else -> {
                    val mins = option.minutes ?: 30
                    onStartSleepDuration(mins, uiState.sleepTimerState.finishTrack)
                }
            }
        }
        override fun onStartSleepDuration(minutes: Int, finishTrack: Boolean) {
            sleepTimerJob?.cancel()
            val clamped = minutes.coerceIn(1, 360)
            val sec = clamped * 60L
            val legacy = SleepTimerOption.entries.firstOrNull { it.minutes == clamped } ?: SleepTimerOption.MIN_30
            PlaybackTelemetry.updateSleepRemainingSec(sec)
            uiState = uiState.copy(
                sleepTimer = legacy,
                sleepTimerState = uiState.sleepTimerState.copy(
                    mode = "duration",
                    targetMinutes = clamped,
                    remainingTracks = 0,
                    finishTrack = finishTrack,
                ),
            )
            scope.launch {
                repository.setSleepTimer(mode = "duration", durationSec = sec, finishTrack = finishTrack)
            }
            val suffix = if (finishTrack) " · finish track" else ""
            showMessage("Sleep timer: ${clamped} min$suffix")
        }
        override fun onStartSleepTracks(tracksCount: Int) {
            sleepTimerJob?.cancel()
            val clamped = tracksCount.coerceIn(1, 50)
            PlaybackTelemetry.updateSleepRemainingSec(0L)
            uiState = uiState.copy(
                sleepTimer = if (clamped == 1) SleepTimerOption.END_OF_TRACK else SleepTimerOption.MIN_15,
                sleepTimerState = uiState.sleepTimerState.copy(
                    mode = if (clamped == 1) "end_of_track" else "tracks",
                    targetTracks = clamped,
                    remainingTracks = clamped,
                ),
            )
            scope.launch {
                if (clamped == 1) {
                    repository.setSleepTimer(mode = "end_of_track")
                } else {
                    repository.setSleepTimer(mode = "tracks", tracksCount = clamped)
                }
            }
            showMessage(if (clamped == 1) "Sleep after current song" else "Sleep after $clamped songs")
        }
        override fun onSetSleepFinishTrack(finishTrack: Boolean) {
            val cur = uiState.sleepTimerState
            uiState = uiState.copy(sleepTimerState = cur.copy(finishTrack = finishTrack))
            if (cur.mode == "duration") {
                val remSec = PlaybackTelemetry.sleepRemainingSec.value.coerceAtLeast(1L)
                scope.launch {
                    repository.setSleepTimer(
                        mode = "duration",
                        durationSec = remSec,
                        finishTrack = finishTrack,
                        fadeOutSec = cur.fadeOutSec,
                    )
                }
            }
        }
        override fun onSelectSleepFadeOutSec(sec: Int) {
            val clamped = sec.coerceIn(0, 120)
            val cur = uiState.sleepTimerState
            uiState = uiState.copy(sleepTimerState = cur.copy(fadeOutSec = clamped))
            if (cur.isActive) {
                scope.launch {
                    when (cur.mode) {
                        "duration" -> repository.setSleepTimer(
                            mode = "duration",
                            durationSec = PlaybackTelemetry.sleepRemainingSec.value.coerceAtLeast(1L),
                            finishTrack = cur.finishTrack,
                            fadeOutSec = clamped,
                        )
                        "tracks", "end_of_track" -> repository.setSleepTimer(
                            mode = cur.mode,
                            tracksCount = cur.remainingTracks.coerceAtLeast(1),
                            fadeOutSec = clamped,
                        )
                    }
                }
            }
        }
        override fun onCancelSleepTimer() {
            sleepTimerJob?.cancel()
            PlaybackTelemetry.updateSleepRemainingSec(0L)
            uiState = uiState.copy(
                sleepTimer = SleepTimerOption.OFF,
                sleepTimerState = uiState.sleepTimerState.copy(
                    mode = "off",
                    remainingTracks = 0,
                ),
            )
            scope.launch { repository.setSleepTimer(mode = "off") }
            showMessage("Sleep timer off")
        }
        override fun onToggleAbCard() {
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(visible = !uiState.abRepeat.visible))
        }
        override fun onSetAbPointA() {
            val pos = PlaybackTelemetry.positionSec.value.takeIf { it > 0.0 } ?: uiState.positionSec
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointASec = pos))
            scope.launch { repository.setAbRepeat(pointA = pos) }
        }
        override fun onSetAbPointB() {
            val pos = PlaybackTelemetry.positionSec.value.takeIf { it > 0.0 } ?: uiState.positionSec
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointBSec = pos))
            scope.launch { repository.setAbRepeat(pointB = pos) }
        }
        override fun onClearAbPoints() {
            uiState = uiState.copy(abRepeat = uiState.abRepeat.copy(pointASec = null, pointBSec = null))
            scope.launch { repository.setAbRepeat(clear = true) }
        }
        override fun onToggleCoverLayout() {
            val next = if (uiState.appearance.coverLayoutMode == CoverLayoutMode.CARD) {
                CoverLayoutMode.FULL_BLEED_CAVA
            } else {
                CoverLayoutMode.CARD
            }
            updateAppearance { it.copy(coverLayoutMode = next) }
        }
        override fun onCoverGesture(action: CoverGestureAction, verticalDeltaSteps: Int) {
            performCoverGesture(action, verticalDeltaSteps)
        }
    }

    val queueActions = object : QueueActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onSelectQueue(queueId: Long) {
            // Musicolet behavior: inspect non-active queues WITHOUT switching or stopping playback.
            if (queueId == uiState.activeQueueId) {
                uiState = uiState.copy(inspectedQueueId = null, inspectedQueueTracks = emptyList())
                scope.launch { refreshQueues() }
            } else {
                uiState = uiState.copy(inspectedQueueId = queueId)
                scope.launch {
                    val tracks = repository.listQueueTracks(qid = queueId, order = uiState.queueViewOrder).orEmpty()
                    uiState = uiState.copy(inspectedQueueTracks = tracks)
                }
            }
        }
        override fun onToggleQueueOrder() {
            val next = if (uiState.queueViewOrder == "added") "playback" else "added"
            uiState = uiState.copy(queueViewOrder = next)
            scope.launch { refreshQueues() }
            showMessage(if (next == "added") "Showing insertion order" else "Showing playback order")
        }
        override fun onCreateQueue(name: String) {
            scope.launch {
                val created = repository.createQueue(name)
                if (created != null) {
                    uiState = uiState.copy(inspectedQueueId = created, inspectedQueueTracks = emptyList())
                    refreshQueues()
                    showMessage("Created queue: $name")
                }
            }
        }
        override fun onDeleteQueue(queueId: Long) {
            scope.launch {
                if (repository.deleteQueue(queueId)) {
                    if (uiState.inspectedQueueId == queueId) {
                        uiState = uiState.copy(inspectedQueueId = null, inspectedQueueTracks = emptyList())
                    }
                    refreshQueues()
                    showMessage("Queue deleted")
                }
            }
        }
        override fun onResumeQueue() {
            if (!uiState.daemonRunning) return
            if (uiState.isInspectingOtherQueue) {
                val targetQid = uiState.displayedQueueId
                scope.launch {
                    if (repository.switchQueue(targetQid)) {
                        uiState = uiState.copy(
                            activeQueueId = targetQid,
                            inspectedQueueId = null,
                            inspectedQueueTracks = emptyList(),
                        )
                        transport.play()
                        refreshQueues()
                    }
                }
            } else if (uiState.isPlaying) {
                transport.pause()
                uiState = uiState.copy(isPlaying = false)
                PlaybackTelemetry.updatePlayback(PlaybackTelemetry.positionSec.value, uiState.durationSec, false)
            } else {
                transport.play()
                uiState = uiState.copy(isPlaying = true)
                PlaybackTelemetry.updatePlayback(PlaybackTelemetry.positionSec.value, uiState.durationSec, true)
            }
        }
        override fun onMoveTrack(from: Int, to: Int) {
            if (uiState.isInspectingOtherQueue) return
            // Optimistic local reorder so drag release feels instant with zero snap-back.
            val current = uiState.queueTracks.toMutableList()
            if (from in current.indices && to in current.indices && from != to) {
                val moved = current.removeAt(from)
                current.add(to, moved)
                uiState = uiState.copy(queueTracks = current)
            }
            scope.launch {
                repository.moveQueueItem(from, to)?.let { updated ->
                    uiState = uiState.copy(queueTracks = updated)
                } ?: refreshQueues()
            }
        }
        override fun onRemoveTrack(index: Int) {
            if (uiState.isInspectingOtherQueue) return
            scope.launch {
                repository.removeQueueAtPosition(index)?.let { updated ->
                    uiState = uiState.copy(queueTracks = updated)
                }
                refreshQueues()
            }
        }
        override fun onRemoveTracksBatch(indices: Set<Int>) {
            if (uiState.isInspectingOtherQueue || indices.isEmpty()) return
            scope.launch {
                if (repository.removeQueuePositionsBatch(indices)) {
                    refreshQueues()
                    showMessage("Removed ${indices.size} track${if (indices.size == 1) "" else "s"}")
                }
            }
        }
        override fun onMoveTracksToTop(indices: Set<Int>) {
            if (uiState.isInspectingOtherQueue || indices.isEmpty()) return
            val sorted = indices.sorted()
            scope.launch {
                sorted.forEachIndexed { dest, originalIdx ->
                    if (originalIdx != dest) {
                        repository.moveQueueItem(originalIdx, dest)
                    }
                }
                refreshQueues()
                showMessage("Moved ${sorted.size} track${if (sorted.size == 1) "" else "s"} to top")
            }
        }
        override fun onAddTracksToPlaylist(playlistId: Long, tracks: List<TrackItem>) {
            if (tracks.isEmpty()) return
            scope.launch {
                var added = 0
                for (t in tracks) {
                    if (t.id != 0L && repository.addTrackToPlaylist(playlistId, t.id)) added++
                }
                refreshLibrary()
                showMessage("Added $added track${if (added == 1) "" else "s"} to playlist")
            }
        }
        override fun onClearQueue() {
            if (uiState.isInspectingOtherQueue) return
            scope.launch {
                if (repository.clearQueue()) {
                    refreshQueues()
                    showMessage("Queue cleared")
                }
            }
        }
        override fun onSaveQueueAsPlaylist(name: String) {
            scope.launch {
                val ok = repository.saveQueueAsPlaylist(name)
                showMessage(if (ok) "Saved playlist: $name" else "Save failed")
                refreshLibrary()
            }
        }
        override fun onSearchChange(query: String) { uiState = uiState.copy(queueSearchQuery = query) }
        override fun onTogglePlayPause() = nowPlayingActions.onTogglePlayPause()
        override fun onNext() = nowPlayingActions.onNext()
        override fun onPrev() = nowPlayingActions.onPrev()
        override fun onStopPreview() = stopPreview()
        override fun onSeekPreview(seconds: Double) = seekPreview(seconds)
        override fun onJumpToTrack(index: Int) {
            val targetId = uiState.displayedQueueTracks.getOrNull(index)?.id ?: return
            val targetQid = uiState.displayedQueueId
            val needsSwitch = uiState.isInspectingOtherQueue
            scope.launch {
                if (needsSwitch) {
                    if (!repository.switchQueue(targetQid)) return@launch
                    uiState = uiState.copy(
                        activeQueueId = targetQid,
                        inspectedQueueId = null,
                        inspectedQueueTracks = emptyList(),
                    )
                }
                if (repository.jumpQueueByTrackId(targetId)) {
                    transport.play()
                    refreshQueues()
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
    }

    val libraryActions = object : LibraryActions {
        override fun onOpenDrawer() = Unit
        override fun onBackToPlayer() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onSelectCategory(category: LibraryCategory) {
            uiState = uiState.copy(
                libraryCategory = category,
                activeCollection = null,
                activePlaylist = null,
                activeDrillTitle = null,
            )
            scope.launch { refreshLibrary() }
        }
        override fun onSearchChange(query: String) {
            uiState = uiState.copy(librarySearchQuery = query)
            searchJob?.cancel()
            searchJob = scope.launch {
                delay(160)
                repository.listTracks(query)?.let { uiState = uiState.copy(libraryTracks = it) }
            }
        }
        override fun onPlayTrack(track: TrackItem) {
            scope.launch {
                val query = track.path.ifBlank { track.id.toString() }
                if (query.isNotBlank()) {
                    repository.queueAdd(query, isSearch = false)
                    val qTracks = repository.listActiveQueueTracks()
                    val match = qTracks?.firstOrNull { (track.id != 0L && it.id == track.id) || it.path == track.path }
                    if (match != null && match.id != 0L) repository.jumpQueueByTrackId(match.id)
                    transport.play()
                    refreshQueues()
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
        override fun onPlayTracks(tracks: List<TrackItem>) {
            if (tracks.isEmpty()) return
            scope.launch {
                repository.clearQueue()
                val queries = tracks.mapNotNull { t -> t.path.ifBlank { t.id.toString() }.takeIf(String::isNotBlank) }
                if (queries.isNotEmpty()) {
                    repository.queueAddBatch(queries, isSearch = false)
                }
                val firstId = tracks.first().id
                if (firstId != 0L) repository.jumpQueueByTrackId(firstId)
                transport.play()
                refreshQueues()
                uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
            }
        }
        override fun onQueueTrack(track: TrackItem) {
            scope.launch {
                val q = track.path.ifBlank { track.id.toString() }
                if (q.isNotBlank() && repository.queueAdd(q, isSearch = false)) {
                    refreshQueues()
                    showMessage("Added to queue")
                }
            }
        }
        override fun onQueueTracksBatch(tracks: List<TrackItem>) {
            val queries = tracks.mapNotNull { it.path.ifBlank { it.id.toString() }.takeIf(String::isNotBlank) }
            if (queries.isEmpty()) return
            scope.launch {
                if (repository.queueAddBatch(queries, isSearch = false)) {
                    refreshQueues()
                    showMessage("Added ${queries.size} track${if (queries.size == 1) "" else "s"} to queue")
                }
            }
        }
        override fun onInspectTrack(track: TrackItem) {
            scope.launch {
                val full = repository.getTrackTag(track.id, track.path) ?: track
                uiState = uiState.copy(inspectedTrack = full.copy(artwork = track.artwork))
            }
        }
        override fun onPreviewTrack(track: TrackItem) {
            if (!uiState.daemonRunning || track.path.isBlank()) return
            if (uiState.previewingTrackPath == track.path) {
                stopPreview()
                return
            }
            scope.launch {
                if (repository.previewTrack(track.path)) {
                    uiState = uiState.copy(
                        previewingTrackPath = track.path,
                        previewingTrackTitle = track.title,
                    )
                    showMessage("Auditioning: ${track.title}")
                } else {
                    showMessage("Preview unavailable for this track")
                }
            }
        }
        override fun onStopPreview() = stopPreview()
        override fun onToggleTrackFavorite(track: TrackItem) = toggleFavoriteForTrack(track.id)
        override fun onRemoveTrackFromLibrary(track: TrackItem) {
            scope.launch {
                if (repository.removeLibraryTrack(track.id.toString())) {
                    refreshLibrary()
                    showMessage("Removed from library")
                }
            }
        }
        override fun onRemoveTracksFromLibraryBatch(tracks: List<TrackItem>) {
            if (tracks.isEmpty()) return
            scope.launch {
                var removed = 0
                for (t in tracks) {
                    if (t.id != 0L && repository.removeLibraryTrack(t.id.toString())) removed++
                }
                refreshLibrary()
                showMessage("Removed $removed track${if (removed == 1) "" else "s"} from library")
            }
        }
        override fun onAddTrackToPlaylist(playlistId: Long, track: TrackItem) {
            scope.launch {
                val ok = repository.addTrackToPlaylist(playlistId, track.id)
                showMessage(if (ok) "Added to playlist" else "Already in playlist")
                refreshLibrary()
            }
        }
        override fun onAddTracksToPlaylistBatch(playlistId: Long, tracks: List<TrackItem>) {
            if (tracks.isEmpty()) return
            scope.launch {
                var added = 0
                for (t in tracks) {
                    if (t.id != 0L && repository.addTrackToPlaylist(playlistId, t.id)) added++
                }
                refreshLibrary()
                showMessage("Added $added track${if (added == 1) "" else "s"} to playlist")
            }
        }
        override fun onBatchEditTags(
            tracks: List<TrackItem>,
            artist: String?,
            album: String?,
            albumArtist: String?,
            genre: String?,
            year: String?,
        ) {
            val entries = buildList {
                for (t in tracks) {
                    if (t.id == 0L) continue
                    if (!artist.isNullOrBlank()) add(BatchTagEditEntry(t.id, "artist", artist.trim()))
                    if (!album.isNullOrBlank()) add(BatchTagEditEntry(t.id, "album", album.trim()))
                    if (!albumArtist.isNullOrBlank()) add(BatchTagEditEntry(t.id, "album_artist", albumArtist.trim()))
                    if (!genre.isNullOrBlank()) add(BatchTagEditEntry(t.id, "genre", genre.trim()))
                    if (!year.isNullOrBlank()) add(BatchTagEditEntry(t.id, "year", year.trim()))
                }
            }
            if (entries.isEmpty()) return
            scope.launch {
                val res = repository.batchEditTags(entries)
                if (res != null) {
                    refreshLibrary()
                    showMessage("Updated ${res.succeeded} tag${if (res.succeeded == 1) "" else "s"}" +
                        if (res.failed > 0) " (${res.failed} failed)" else "")
                } else {
                    showMessage("Batch tag edit failed")
                }
            }
        }
        override fun onReorderPlaylistTrack(playlistId: Long, from: Int, to: Int) {
            val current = uiState.collectionTracks.toMutableList()
            if (from in current.indices && to in current.indices && from != to) {
                val moved = current.removeAt(from)
                current.add(to, moved)
                uiState = uiState.copy(collectionTracks = current)
            }
            scope.launch {
                if (!repository.reorderPlaylistTrack(playlistId, from, to)) {
                    repository.getPlaylistTracks(playlistId)?.let { fresh ->
                        uiState = uiState.copy(collectionTracks = fresh)
                    }
                    showMessage("Reorder failed")
                }
            }
        }
        override fun onExportPlaylist(playlist: PlaylistItem, format: String) {
            scope.launch {
                val content = repository.exportPlaylistContent(playlist.id, format)
                if (content != null) {
                    hooks.onExportPlaylist(playlist.name, format, content)
                } else {
                    showMessage("Playlist export failed")
                }
            }
        }
        override fun onImportPlaylist() = hooks.onImportPlaylist()
        override fun onAddFolder() = hooks.onAddFolder()
        override fun onImportAudio() = hooks.onImportAudio()
        override fun onRemoveFolder(path: String) = hooks.onRemoveFolder(path)
        override fun onRescanLibrary() = hooks.onRescanLibrary()
        override fun onOpenCollection(collection: LibraryCollection) {
            scope.launch {
                val tracks = when (collection) {
                    LibraryCollection.ALL_SONGS -> repository.listTracks(limit = 0, sort = "title", order = "asc")
                    LibraryCollection.MOST_PLAYED -> {
                        val days = uiState.statsTimeRange.days
                        val sinceMs = days?.let { currentEpochMillis() - it.toLong() * 86_400_000L }
                        val st = repository.getLibraryStats(topN = 50, sinceMs = sinceMs)
                        val recap = repository.getListeningRecap(fromMs = sinceMs ?: 0L, toMs = 0L, topN = 10)
                        if (st != null) uiState = uiState.copy(stats = st)
                        if (recap != null) uiState = uiState.copy(listeningRecap = recap)
                        if (sinceMs != null && st != null) {
                            st.topTracks.filter { it.playCount > 0L }
                        } else {
                            repository.listTracks(limit = 0, sort = "play_count", order = "desc")
                                ?.filter { it.playCount > 0L }
                        }
                    }
                    LibraryCollection.RECENTLY_PLAYED -> repository.listTracks(limit = 0, sort = "last_played", order = "desc")
                        ?.filter { it.lastPlayedEpoch > 0L || it.playCount > 0L }
                    LibraryCollection.RECENTLY_ADDED -> repository.listTracks(limit = 0, sort = "date_added", order = "desc")
                    LibraryCollection.FAVOURITES -> {
                        val pid = repository.listPlaylists(includeTrackCounts = false)
                            ?.firstOrNull { it.name.equals(KanarivRepository.FAVORITES_PLAYLIST_NAME, ignoreCase = true) }?.id
                        if (pid != null) repository.getPlaylistTracks(pid) else emptyList()
                    }
                }.orEmpty()
                uiState = uiState.copy(
                    activeCollection = collection,
                    activePlaylist = null,
                    activeDrillTitle = null,
                    collectionTracks = tracks,
                )
            }
        }
        override fun onSelectStatsTimeRange(range: StatsTimeRange) {
            if (uiState.statsTimeRange == range) return
            uiState = uiState.copy(statsTimeRange = range)
            scope.launch {
                val sinceMs = range.days?.let { currentEpochMillis() - it.toLong() * 86_400_000L }
                val st = repository.getLibraryStats(topN = 50, sinceMs = sinceMs)
                val recap = repository.getListeningRecap(fromMs = sinceMs ?: 0L, toMs = 0L, topN = 10)
                if (recap != null) uiState = uiState.copy(listeningRecap = recap)
                if (st != null) {
                    val tracks = if (sinceMs != null) {
                        st.topTracks.filter { it.playCount > 0L }
                    } else {
                        repository.listTracks(limit = 0, sort = "play_count", order = "desc")
                            ?.filter { it.playCount > 0L }
                            ?: st.topTracks
                    }
                    uiState = uiState.copy(
                        stats = st,
                        collectionTracks = if (uiState.activeCollection == LibraryCollection.MOST_PLAYED) tracks else uiState.collectionTracks,
                    )
                }
            }
        }
        override fun onOpenDrillGroup(title: String, tracks: List<TrackItem>) {
            uiState = uiState.copy(
                activeCollection = null,
                activePlaylist = null,
                activeDrillTitle = title,
                collectionTracks = tracks,
            )
        }
        override fun onCloseCollection() {
            uiState = uiState.copy(
                activeCollection = null,
                activePlaylist = null,
                activeDrillTitle = null,
                collectionTracks = emptyList(),
            )
        }
        override fun onOpenPlaylist(playlist: PlaylistItem) {
            scope.launch {
                val tracks = repository.getPlaylistTracks(playlist.id).orEmpty()
                uiState = uiState.copy(
                    activePlaylist = playlist,
                    activeCollection = null,
                    activeDrillTitle = null,
                    collectionTracks = tracks,
                )
            }
        }
        override fun onLoadPlaylist(playlist: PlaylistItem) {
            scope.launch {
                if (repository.loadPlaylist(playlist.id, play = true, replace = true)) {
                    refreshQueues()
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
        override fun onCreatePlaylist(name: String, smartQuery: String) {
            scope.launch {
                if (repository.createPlaylist(name, smartQuery) != null) {
                    refreshLibrary()
                    showMessage("Created playlist: $name")
                }
            }
        }
        override fun onRenamePlaylist(playlist: PlaylistItem, newName: String) {
            scope.launch {
                if (repository.renamePlaylist(playlist.id, newName)) {
                    refreshLibrary()
                    showMessage("Renamed to $newName")
                }
            }
        }
        override fun onDeletePlaylist(playlist: PlaylistItem) {
            scope.launch {
                if (repository.deletePlaylist(playlist.id)) {
                    refreshLibrary()
                    showMessage("Deleted playlist")
                }
            }
        }
        override fun onOpenBookmark(bookmarkId: Long) {
            scope.launch {
                if (repository.gotoBookmark(bookmarkId)) {
                    uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
                }
            }
        }
        override fun onDeleteBookmark(bookmarkId: Long) {
            scope.launch {
                if (repository.removeBookmark(bookmarkId)) {
                    refreshBookmarks()
                    showMessage("Bookmark deleted")
                }
            }
        }
        override fun onClearHistory() {
            scope.launch {
                if (repository.clearHistory()) {
                    uiState = uiState.copy(history = emptyList())
                    showMessage("History cleared")
                }
            }
        }
        override fun onRunAnalyze() {
            scope.launch {
                val msg = repository.runLibraryAnalyze(reanalyze = false)
                showMessage(msg)
                refreshLibrary()
            }
        }
        override fun onRunMaintenance(clean: Boolean) {
            scope.launch {
                val msg = repository.runLibraryMaintenance(clean = clean)
                showMessage(msg)
                if (clean) refreshLibrary()
            }
        }
        override fun onTogglePlayPause() = nowPlayingActions.onTogglePlayPause()
        override fun onNext() = nowPlayingActions.onNext()
        override fun onPrev() = nowPlayingActions.onPrev()
        override fun onSeekPreview(seconds: Double) = seekPreview(seconds)
    }

    val eqActions = object : EqActions {
        override fun onBack() { uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING) }
        override fun onToggleEqEnabled() = updateDspAndPush(uiState.dsp.copy(eqEnabled = !uiState.dsp.eqEnabled))
        override fun onToggleCurveMode() { uiState = uiState.copy(dsp = uiState.dsp.copy(curveMode = !uiState.dsp.curveMode)) }
        override fun onSelectPreset(name: String) {
            dspPushJob?.cancel()
            uiState = uiState.copy(dsp = uiState.dsp.copy(selectedPreset = name))
            scope.launch {
                val updated = repository.loadEqPreset(name)
                if (updated != null) {
                    uiState = uiState.copy(
                        dsp = updated.copy(
                            curveMode = uiState.dsp.curveMode,
                            selectedPreset = name,
                            presets = uiState.dsp.presets,
                        ),
                    )
                } else {
                    refreshDsp()
                }
            }
        }
        override fun onSavePreset(name: String) {
            scope.launch {
                val presets = repository.saveEqPreset(name, uiState.dsp.graphicBandsDb)
                if (presets != null) {
                    uiState = uiState.copy(dsp = uiState.dsp.copy(selectedPreset = name, presets = presets))
                    showMessage("Saved preset: $name")
                }
            }
        }
        override fun onDeletePreset(name: String) {
            scope.launch {
                if (repository.deleteEqPreset(name)) {
                    val presets = repository.listEqPresets().orEmpty()
                    uiState = uiState.copy(
                        dsp = uiState.dsp.copy(
                            selectedPreset = presets.firstOrNull().orEmpty(),
                            presets = presets,
                        ),
                    )
                    showMessage("Deleted preset: $name")
                }
            }
        }
        override fun onResetGraphic() = updateDspAndPush(uiState.dsp.copy(preampDb = 0f, graphicBandsDb = List(10) { 0f }))
        override fun onSetPreamp(db: Float) = updateDspAndPush(uiState.dsp.copy(preampDb = db))
        override fun onSetBand(index: Int, db: Float) {
            val updated = uiState.dsp.graphicBandsDb.toMutableList()
            if (index in updated.indices) updated[index] = db
            updateDspAndPush(uiState.dsp.copy(graphicBandsDb = updated))
        }
        override fun onToggleParametric() = updateDspAndPush(uiState.dsp.copy(parametricEnabled = !uiState.dsp.parametricEnabled))
        override fun onAddParametricBand() {
            val list = uiState.dsp.parametricBands.toMutableList()
            list.add(ParametricBand(list.size, "peaking", 1000f, 0f, 1.0f, true))
            updateDspAndPush(uiState.dsp.copy(parametricEnabled = true, parametricBands = list))
        }
        override fun onUpdateParametricBand(index: Int, band: ParametricBand) {
            val list = uiState.dsp.parametricBands.toMutableList()
            if (index in list.indices) {
                list[index] = band.copy(index = index)
                updateDspAndPush(uiState.dsp.copy(parametricBands = list))
            }
        }
        override fun onRemoveParametricBand(index: Int) {
            val list = uiState.dsp.parametricBands.toMutableList()
            if (index in list.indices) {
                list.removeAt(index)
                updateDspAndPush(uiState.dsp.copy(parametricBands = list.mapIndexed { i, b -> b.copy(index = i) }))
            }
        }
        override fun onSetBalance(value: Float) = updateDspAndPush(uiState.dsp.copy(balance = value))
        override fun onSetSpeed(rate: Float) = updateDspAndPush(uiState.dsp.copy(speed = rate))
        override fun onSetPitchSemitones(semitones: Float) =
            updateDspAndPush(uiState.dsp.copy(pitchSemitones = semitones.coerceIn(-12f, 12f)))
        override fun onImportAutoEq(name: String, text: String) {
            scope.launch {
                val updated = repository.importAutoEq(name, text, applyNow = true)
                if (updated != null) {
                    val presets = repository.listEqPresets()
                    uiState = uiState.copy(
                        dsp = updated.copy(
                            presets = if (presets.isNullOrEmpty()) uiState.dsp.presets else presets,
                            selectedPreset = name,
                        ),
                    )
                    showMessage("Applied AutoEQ: $name")
                } else {
                    showMessage("Invalid AutoEQ profile")
                }
            }
        }
        override fun onSetMono(mono: Boolean) = updateDspAndPush(uiState.dsp.copy(mono = mono))
        override fun onCycleCrossfeed() {
            val presets = CrossfeedPreset.entries
            val next = presets[(uiState.dsp.crossfeed.ordinal + 1) % presets.size]
            updateDspAndPush(uiState.dsp.copy(crossfeed = next))
        }
        override fun onToggleLimiter() = updateDspAndPush(uiState.dsp.copy(limiterEnabled = !uiState.dsp.limiterEnabled))
        override fun onSetReplayGain(mode: String) {
            scope.launch {
                val applied = repository.setConfig("replayGain", mode)
                if (applied != null) {
                    uiState = uiState.copy(engineConfig = uiState.engineConfig + ("replayGain" to applied))
                    showMessage("ReplayGain: $applied")
                }
            }
        }
    }

    val settingsActions = object : SettingsActions {
        override fun onBack() {
            if (uiState.activeSettingsCategory != null) {
                uiState = uiState.copy(activeSettingsCategory = null)
            } else {
                uiState = uiState.copy(activeScreen = AppScreen.NOW_PLAYING)
            }
        }
        override fun onSelectCategory(category: SettingsCategory?) {
            uiState = uiState.copy(activeSettingsCategory = category)
            if (category == SettingsCategory.PLAYBACK && uiState.daemonRunning) {
                scope.launch { refreshSettingsData() }
            }
        }
        override fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) = updateAppearance(transform)
        override fun onPickCustomBackdropImage() = hooks.onPickCustomBackdrop()
        override fun onStartDaemon() = hooks.onStartDaemon()
        override fun onStopDaemon() = hooks.onStopDaemon()
        override fun onImportAudio() = hooks.onImportAudio()
        override fun onSelectDevice(deviceId: String) {
            scope.launch {
                if (repository.setDevice(deviceId)) {
                    refreshSettingsData()
                    showMessage("Output device updated")
                }
            }
        }
        override fun onTestDevice(deviceId: String?) {
            scope.launch {
                showMessage("Playing 440 Hz test tone...")
                val ok = repository.testDevice(deviceId, tone = true)
                showMessage(if (ok) "Test tone finished" else "Audio device test failed")
            }
        }
        override fun onSetEngineConfig(key: String, value: String) {
            scope.launch {
                val stored = repository.setConfig(key, value)
                if (stored != null) {
                    val updated = uiState.engineConfig.toMutableMap().apply { put(key, stored) }
                    uiState = uiState.copy(engineConfig = updated)
                    showMessage("Saved $key = $stored")
                }
            }
        }
        override fun onExportConfig() = hooks.onExportConfig()
        override fun onImportConfig() = hooks.onImportConfig()
        override fun onExportLibrary() = hooks.onExportLibrary()
        override fun onImportLibrary() = hooks.onImportLibrary()
        override fun onSetMinTrackDurationSec(sec: Int) {
            onSetEngineConfig("minTrackDurationSec", sec.coerceIn(0, 3600).toString())
        }
        override fun onSetAutoResumeMinDurationSec(sec: Int) {
            onSetEngineConfig("autoResumeMinDurationSec", sec.coerceIn(0, 86400).toString())
        }
        override fun onScanDuplicates() {
            scope.launch {
                val groups = repository.findDuplicates()
                if (groups == null) {
                    showMessage("Could not scan for duplicates")
                } else if (groups.isEmpty()) {
                    showMessage("No duplicate tracks found")
                } else {
                    val total = groups.sumOf { it.tracks.size }
                    showMessage("Found ${groups.size} duplicate group(s) ($total tracks)")
                }
            }
        }
        override fun onSetEngineVolume(levelPct: Float) = nowPlayingActions.onSetVolume(levelPct)
        override fun onResetEngineConfig() {
            scope.launch {
                if (repository.resetConfig(key = null)) {
                    refreshSettingsData()
                    showMessage("Engine settings reset to defaults")
                } else {
                    showMessage("Reset failed")
                }
            }
        }
        override fun onLoadBuildInfo() {
            scope.launch {
                repository.getBuildInfoJson()?.let { text ->
                    uiState = uiState.copy(buildInfoText = text)
                }
            }
        }
    }
}
