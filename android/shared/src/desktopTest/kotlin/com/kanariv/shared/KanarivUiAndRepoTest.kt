package com.kanariv.shared

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.kanariv.shared.controller.KanarivController
import com.kanariv.shared.controller.KanarivPlatformHooks
import com.kanariv.shared.data.BatchTagEditEntry
import com.kanariv.shared.data.KanarivRepository
import com.kanariv.shared.data.KanarivTransport
import com.kanariv.shared.data.MockKanarivTransport
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.KanarivApp
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.ParametricBand
import com.kanariv.shared.ui.state.SettingsCategory
import com.kanariv.shared.ui.state.formatBytes
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.state.parseLrcLines
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.CoverTransitionStyle
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.MenuTransitionStyle
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.NavigationTransitionStyle
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.ShapeStyle
import com.kanariv.shared.ui.theme.TrackTransitionStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class KanarivUiAndRepoTest {

    @Test
    fun repositoryCoversAllIpcMutations() = runBlocking {
        val transport = MockKanarivTransport()
        val repo = KanarivRepository(transport)

        // Status & Waveform & Spectrum & Relative Seek / Restart / Volume
        val status = repo.getStatus()
        assertNotNull(status)
        assertEquals("Midnight Tape", status.title)
        assertTrue(repo.seekBy(10.0))
        val afterSeekBy = repo.getStatus()
        assertNotNull(afterSeekBy)
        assertTrue(afterSeekBy.posSec >= status.posSec + 9.0)
        assertTrue(repo.restartTrack())
        val afterRestart = repo.getStatus()
        assertNotNull(afterRestart)
        assertTrue(afterRestart.posSec <= 0.5)
        assertTrue(repo.setVolume(levelPct = 75f, mute = false))
        val afterVol = repo.getStatus()
        assertNotNull(afterVol)
        assertEquals(75.0, afterVol.volPct)
        assertTrue((repo.getSpectrum(28)?.size ?: 0) == 28)
        assertTrue((repo.getWaveform()?.size ?: 0) > 10)

        // Queue CRUD: create, inspect without switching, switch, move, remove (#pos & batch), delete
        val newQid = repo.createQueue("Workout")
        assertNotNull(newQid)
        val lateNightTracks = repo.listQueueTracks(qid = 2L)
        assertNotNull(lateNightTracks)
        assertEquals(2, lateNightTracks.size)
        assertTrue(repo.switchQueue(1L))
        val moved = repo.moveQueueItem(0, 2)
        assertNotNull(moved)
        assertEquals(2L, moved.first().id)
        val afterRemove = repo.removeQueueAtPosition(0)
        assertNotNull(afterRemove)
        assertEquals(4, afterRemove.size)
        assertTrue(repo.removeQueuePositionsBatch(setOf(1, 3)))
        assertEquals(2, repo.listActiveQueueTracks()?.size)
        assertTrue(repo.queueAddBatch(listOf("1", "3")))
        assertEquals(4, repo.listActiveQueueTracks()?.size)
        assertTrue(repo.deleteQueue(newQid))

        // Playlists & Favorites CRUD
        val favBefore = repo.getFavoriteTrackIds()
        assertTrue(1L in favBefore)
        assertTrue(repo.toggleFavorite(2L, currentlyFavorite = false))
        assertTrue(2L in repo.getFavoriteTrackIds())
        val pid = repo.createPlaylist("Focus Mix", smartQuery = "")
        assertNotNull(pid)
        assertTrue(repo.addTrackToPlaylist(pid, 3L))
        assertTrue(repo.addTrackToPlaylist(pid, 2L))
        assertEquals(2, repo.getPlaylistTracks(pid)?.size)
        assertTrue(repo.reorderPlaylistTrack(pid, 0, 1))
        assertEquals(2L, repo.getPlaylistTracks(pid)?.first()?.id)
        val m3u = repo.exportPlaylistContent(pid, "m3u")
        assertNotNull(m3u)
        assertTrue(m3u.startsWith("#EXTM3U"))
        val pls = repo.exportPlaylistContent(pid, "pls")
        assertNotNull(pls)
        assertTrue(pls.contains("[playlist]"))
        val imported = repo.importPlaylist("/tmp/imported_mix.m3u", "Imported Mix")
        assertNotNull(imported)
        assertEquals("Imported Mix", imported.name)
        assertTrue(imported.matched >= 1)
        assertTrue(repo.renamePlaylist(pid, "Deep Focus"))
        assertTrue(repo.listPlaylists(includeTrackCounts = true)?.any { it.name == "Deep Focus" && it.trackCount == 2 } == true)
        assertTrue(repo.deletePlaylist(pid))
        assertTrue(repo.deletePlaylist(imported.pid))

        // DSP & Parametric EQ & Presets CRUD
        val dsp0 = repo.getDsp()
        assertNotNull(dsp0)
        val updatedDsp = dsp0.copy(
            eqEnabled = true,
            speed = 1.25f,
            parametricEnabled = true,
            parametricBands = listOf(ParametricBand(0, "peaking", 2400f, 3.5f, 1.4f, true)),
        )
        val savedDsp = repo.setDsp(updatedDsp)
        assertNotNull(savedDsp)
        assertEquals(1.25f, savedDsp.speed)
        assertTrue(savedDsp.parametricEnabled)
        assertEquals(1, savedDsp.parametricBands.size)
        assertEquals(2400f, savedDsp.parametricBands.first().freqHz)

        val presetsAfterSave = repo.saveEqPreset("My Custom", listOf(3f, 2f, 1f, 0f, 0f, 0f, 1f, 2f, 3f, 2f))
        assertNotNull(presetsAfterSave)
        assertTrue("My Custom" in presetsAfterSave)
        val loadedPreset = repo.loadEqPreset("My Custom")
        assertNotNull(loadedPreset)
        assertEquals(3f, loadedPreset.graphicBandsDb.first())
        assertTrue(repo.deleteEqPreset("My Custom"))

        // Ratings, Tags (single & batch), Lyrics, Bookmarks, Stats, History, Devices, Config, BuildInfo
        assertTrue(repo.rateTrack(1L, 5))
        assertTrue(repo.editTag(1L, "genre", "Downtempo"))
        assertEquals("Downtempo", repo.getTrackTag(1L)?.genre)
        val batchSummary = repo.batchEditTags(
            listOf(
                BatchTagEditEntry(1L, "album", "Batch Album"),
                BatchTagEditEntry(2L, "album", "Batch Album"),
            ),
        )
        assertNotNull(batchSummary)
        assertEquals(2, batchSummary.succeeded)
        assertEquals("Batch Album", repo.getTrackTag(2L)?.album)

        // QueueList insertion order vs playback order when shuffle is active
        transport.setShuffle(true)
        val playbackOrder = repo.listActiveQueueTracks(order = "playback")
        val addedOrder = repo.listActiveQueueTracks(order = "added")
        assertNotNull(playbackOrder)
        assertNotNull(addedOrder)
        assertEquals(playbackOrder.size, addedOrder.size)
        if (playbackOrder.size > 1) {
            assertEquals(addedOrder.first().id, playbackOrder.last().id)
        }
        transport.setShuffle(false)

        assertTrue(repo.setLyrics(1L, "[00:05.00]Hello world\n[00:10.00]Second line", isSynced = true))
        val lyr = repo.getLyrics(1L)
        assertNotNull(lyr)
        assertEquals(2, lyr.lines.size)
        assertEquals(5_000L, lyr.lines.first().timeMs)
        assertTrue(repo.removeLyrics(1L))

        assertTrue(repo.addBookmark(1L, 42.0, "Bridge"))
        val bms = repo.listBookmarks(trackId = null)
        assertNotNull(bms)
        assertTrue(bms.any { it.note == "Bridge" })
        val bridgeId = bms.first { it.note == "Bridge" }.id
        assertTrue(repo.gotoBookmark(bridgeId))
        assertTrue(repo.removeBookmark(bridgeId))

        assertTrue((repo.getLibraryStats()?.totalTracks ?: 0) >= 5)
        val windowedStats = repo.getLibraryStats(topN = 10, sinceMs = 1_700_000_000_000L)
        assertNotNull(windowedStats)
        assertEquals(3, windowedStats.topTracks.size)
        assertTrue((repo.listHistory()?.size ?: 0) >= 1)
        assertTrue(repo.clearHistory())
        assertTrue((repo.listDevices()?.size ?: 0) >= 2)
        assertTrue(repo.setDevice("dac-1"))
        assertEquals("album", repo.setConfig("replayGain", "album"))
        assertEquals("album", repo.getConfig("replayGain"))
        assertTrue(repo.exportConfig("/tmp/test_cfg.json"))
        assertTrue(repo.resetConfig())
        assertEquals("off", repo.getConfig("replayGain"))
        assertTrue(repo.importConfig("/tmp/test_cfg.json"))
        assertEquals("album", repo.getConfig("replayGain"))
        assertTrue(repo.getBuildInfoJson()?.contains("C++23") == true)

        // StatusWait, AudioFeaturesReq, non-blocking Preview, PlayFiles
        val waited = repo.waitStatus(timeoutMs = 500)
        assertNotNull(waited)
        assertEquals("Midnight Tape", waited.title)

        val features = repo.getAudioFeatures()
        assertNotNull(features)
        assertTrue(features.active)
        assertTrue(features.bpm > 100f)
        assertTrue(features.centroidHz > 500f)
        assertEquals(6, features.bands.size)
        assertEquals(6, features.harmonicBands.size)
        assertEquals(6, features.percussiveBands.size)

        // Preview auto-pauses active playback, supports seeking, and resumes on stop
        assertEquals(2, repo.getStatus()?.stateValue)
        assertTrue(repo.previewTrack("/music/Echoes/01_midnight_tape.flac"))
        assertEquals("/music/Echoes/01_midnight_tape.flac", transport.previewingFile)
        val duringPreview = repo.getStatus()
        assertNotNull(duringPreview)
        assertTrue(duringPreview.previewActive)
        assertEquals(3, duringPreview.stateValue, "Queue playback must auto-pause while preview is active")
        assertTrue(repo.seekPreview(42.5))
        val afterPreviewSeek = repo.getStatus()
        assertNotNull(afterPreviewSeek)
        assertTrue(afterPreviewSeek.previewPosSec >= 42.5 && afterPreviewSeek.previewPosSec <= 43.0)
        assertTrue(repo.stopPreview())
        assertEquals(null, transport.previewingFile)
        val afterPreviewStop = repo.getStatus()
        assertNotNull(afterPreviewStop)
        assertFalse(afterPreviewStop.previewActive)
        assertEquals(2, afterPreviewStop.stateValue, "Queue playback must auto-resume when preview stops")

        // Library maintenance report ("Check") & prune ("Clean")
        val checkReport = repo.runLibraryMaintenance(clean = false)
        assertNotNull(checkReport)
        val cleanReport = repo.runLibraryMaintenance(clean = true)
        assertNotNull(cleanReport)

        // Embedded cover art edit & clear
        assertTrue(repo.setTrackCover(1L, "/tmp/custom_cover.jpg"))
        assertTrue(repo.setTrackCover(1L, ""))

        // Library catalog JSON export & import
        assertTrue(repo.exportLibrary("/tmp/test_library_backup.json"))
        assertTrue(repo.importLibrary("/tmp/test_library_backup.json"))

        assertTrue(repo.playFiles(listOf("/external/demo_clip.flac"), save = false))
        val afterPlayFiles = repo.getStatus()
        assertNotNull(afterPlayFiles)
        assertEquals("demo_clip", afterPlayFiles.title)
    }

    @Test
    fun coverGesturesAndSettingsCategoryNavigationWork() = runBlocking {
        val transport = MockKanarivTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var volumeDeltaSum = 0
            val controller = KanarivController(
                transport = transport,
                scope = scope,
                hooks = object : KanarivPlatformHooks {
                    override fun onAdjustSystemVolume(deltaSteps: Int) {
                        volumeDeltaSum += deltaSteps
                    }
                },
            )
            controller.pollStatusTick()
            controller.syncAll()

            // Cover gesture dispatching (system volume, play/pause, next/prev)
            controller.nowPlayingActions.onCoverGesture(CoverGestureAction.SYSTEM_VOLUME, verticalDeltaSteps = +2)
            controller.nowPlayingActions.onCoverGesture(CoverGestureAction.SYSTEM_VOLUME, verticalDeltaSteps = -1)
            assertEquals(1, volumeDeltaSum)

            val initialTrackId = controller.uiState.currentTrack?.id
            controller.nowPlayingActions.onCoverGesture(CoverGestureAction.NEXT_TRACK)
            repeat(20) {
                controller.pollStatusTick()
                if (controller.uiState.currentTrack?.id != initialTrackId) return@repeat
                delay(15L)
            }
            assertTrue(controller.uiState.currentTrack?.id != initialTrackId)

            // 2-level Settings Hub back navigation
            controller.navigateTo(AppScreen.SETTINGS)
            assertEquals(null, controller.uiState.activeSettingsCategory)
            controller.settingsActions.onSelectCategory(SettingsCategory.GESTURES)
            assertEquals(SettingsCategory.GESTURES, controller.uiState.activeSettingsCategory)
            assertTrue(controller.handleBack(), "Back from Settings sub-section returns to Settings hub")
            assertEquals(AppScreen.SETTINGS, controller.uiState.activeScreen)
            assertEquals(null, controller.uiState.activeSettingsCategory)
            assertTrue(controller.handleBack(), "Back from Settings hub returns to Now Playing")
            assertEquals(AppScreen.NOW_PLAYING, controller.uiState.activeScreen)
        } finally {
            scope.cancel()
            PlaybackTelemetry.reset()
        }
    }

    @Test
    fun lrcParserHandlesTimestampsAndMetadataHeaders() {
        val parsed = parseLrcLines(
            """
            [ar:K. Rahman]
            [ti:Midnight Tape]
            [00:12.50]First synced line
            [01:05.2]Second synced line
            Plain fallback line
            """.trimIndent(),
        )
        assertEquals(3, parsed.size)
        assertEquals(12_500L, parsed[0].timeMs)
        assertEquals("First synced line", parsed[0].text)
        assertEquals(65_200L, parsed[1].timeMs)
        assertEquals(null, parsed[2].timeMs)
    }

    @Test
    fun playbackTicksTriggerZeroShellRecompositions() = runDesktopComposeUiTest(
        width = 412,
        height = 915,
        testTimeout = 30.seconds,
    ) {
        val transport = MockKanarivTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = KanarivController(transport, scope)
        runBlocking { controller.pollStatusTick() }

        var shellCompositions = 0
        setContent {
            SideEffect { shellCompositions++ }
            KanarivApp(controller = controller)
        }
        mainClock.autoAdvance = false
        mainClock.advanceTimeBy(450L)
        val baseline = shellCompositions

        // Simulate 40 status ticks (10 seconds of steady playback).
        runBlocking {
            repeat(40) {
                controller.pollStatusTick()
            }
        }
        mainClock.advanceTimeBy(450L)

        // Root shell MUST NOT recompose on playback position ticks!
        assertEquals(baseline, shellCompositions, "Steady playback ticks must not recompose the root shell")
        assertTrue(PlaybackTelemetry.positionSec.value > 64.0)
        scope.cancel()
    }

    @Test
    fun fullUiNavigationAndScreenshotCapture() = runDesktopComposeUiTest(
        width = 412,
        height = 915,
        testTimeout = 90.seconds,
    ) {
        val transport = MockKanarivTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = KanarivController(transport, scope)
        runBlocking {
            controller.pollStatusTick()
            controller.pollSpectrumTick()
        }

        try {
            mainClock.autoAdvance = false
            setContent {
                KanarivApp(controller = controller)
            }

        val shotDir = System.getProperty("kanariv.screenshotDir")?.let { File(it) }?.also { it.mkdirs() }
        fun settle() {
            repeat(8) { mainClock.advanceTimeBy(64L) }
        }
        fun snap(name: String) {
            settle()
            if (shotDir == null) return
            val img: ImageBitmap = onAllNodes(isRoot()).onLast().captureToImage()
            ImageIO.write(img.toAwtImage(), "png", File(shotDir, "$name.png"))
        }

        // 1. Now Playing (Card Cover + Real Optical Liquid Glass + A-B button below cover)
        settle()
        onNodeWithText("Midnight Tape").assertIsDisplayed()
        onNodeWithText("K. Rahman").assertIsDisplayed()
        onNodeWithText("A-B").assertIsDisplayed()
        snap("desktop_01_now_playing_card")

        // 1b. Open Floating Settings & About Dock via ☰ menu button and drill into About inline
        onNodeWithContentDescription("Open menu").performClick()
        settle()
        onNodeWithText("Appearance").assertIsDisplayed()
        onNodeWithText("Visualizers").assertIsDisplayed()
        onNodeWithText("About").assertIsDisplayed().performClick()
        settle()
        onNodeWithContentDescription("Back to settings menu").assertIsDisplayed().performClick()
        settle()
        snap("desktop_01b_floating_top_menu")
        // Dismiss floating overlay by tapping backdrop area below it
        onNodeWithText("A-B").performClick()
        settle()
        // Close A-B if toggled, or just ensure Now Playing is clean
        if (controller.uiState.abRepeat.visible) {
            controller.nowPlayingActions.onToggleAbCard()
            settle()
        }

        // 2. Toggle Full-Bleed + Cava Bars + Liquid Metal + Squircles
        controller.updateAppearance {
            it.copy(
                coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA,
                cavaStyle = CavaStyle.BARS,
                glassStyle = GlassStyle.LIQUID_METAL,
                shapeStyle = ShapeStyle.SQUIRCLE,
            )
        }
        runBlocking { controller.pollSpectrumTick() }
        snap("desktop_02_now_playing_fullbleed_cava")

        // 3. Toggle Synced Lyrics overlay
        controller.nowPlayingActions.onToggleLyrics()
        settle()
        onNodeWithText("Sodium lights across the glass").assertIsDisplayed()
        snap("desktop_03_lyrics_synced")
        controller.nowPlayingActions.onToggleLyrics()
        controller.updateAppearance { it.copy(coverLayoutMode = CoverLayoutMode.CARD, glassStyle = GlassStyle.LIQUID_GLASS) }

        // 4. Queue Screen: floating docks, Pause button, bottom Now Playing dock, non-interrupting inspection
        controller.navigateTo(AppScreen.QUEUE)
        settle()
        onNodeWithText("Main Queue").assertIsDisplayed()
        onNodeWithText("5 tracks").assertIsDisplayed()
        onNodeWithText("Pause").assertIsDisplayed()
        onNodeWithText("Order").assertIsDisplayed().performClick()
        settle()
        onNodeWithText("Added").assertIsDisplayed().performClick()
        settle()
        snap("desktop_04_queue_active")

        // Inspect Late Night queue WITHOUT stopping playback!
        controller.queueActions.onSelectQueue(2L)
        settle()
        assertTrue(controller.uiState.isPlaying, "Inspecting another queue must NOT stop active playback")
        assertTrue(controller.uiState.isInspectingOtherQueue)
        onNodeWithText("Play Queue").assertIsDisplayed()
        snap("desktop_04b_queue_inspecting")
        controller.queueActions.onSelectQueue(1L)
        settle()

        // 5. Library unified Collections + Browse grid + Import Audio + bottom Statistics card
        controller.navigateTo(AppScreen.LIBRARY)
        settle()
        onNodeWithText("Search tracks, artists, albums").assertIsDisplayed()
        onNodeWithText("All Songs").assertIsDisplayed()
        onNodeWithText("Most Played").assertIsDisplayed()
        onNodeWithText("Favorites").assertIsDisplayed()
        onNodeWithText("Artists").assertIsDisplayed()
        onNodeWithText("Albums").assertIsDisplayed()
        onNodeWithContentDescription("Import audio file").assertIsDisplayed()
        snap("desktop_06_library_collections")

        // Open All Songs -> verify Sort pill exists and opens themed sort dropdown
        onNodeWithText("All Songs").performClick()
        settle()
        onNodeWithText("Sort").assertIsDisplayed().performClick()
        settle()
        onNodeWithText("Title (A–Z)").assertIsDisplayed().performClick()
        settle()
        assertTrue(controller.handleBack(), "Back from All Songs returns to Library root")
        settle()

        // Open Most Played -> verify 4 swipeable/tappable sub-tabs + time-range filter chips
        onNodeWithText("Most Played").performClick()
        settle()
        onNodeWithText("All Time").assertIsDisplayed()
        onNodeWithText("30 Days").assertIsDisplayed()
        onNodeWithText("7 Days").assertIsDisplayed().performClick()
        settle()
        onNodeWithText("Tracks").assertIsDisplayed()
        onNodeWithText("Artists").assertIsDisplayed()
        onNodeWithText("Albums").assertIsDisplayed()
        onNodeWithText("Genres").assertIsDisplayed()
        snap("desktop_07_most_played_tabs")
        assertTrue(controller.handleBack(), "Back from Most Played returns to Library root")

        // 6. EQ & DSP (Graphic Curve + Parametric + Output with ReplayGain)
        controller.navigateTo(AppScreen.EQ)
        settle()
        onNodeWithText("Series DSP · Lock-free").assertIsDisplayed()
        snap("desktop_08_eq_graphic")

        onNodeWithText("Output").performClick()
        settle()
        onNodeWithText("ReplayGain Mode").assertIsDisplayed()
        snap("desktop_09_eq_output_rg")

        // 7. Grouped Settings Hub + Appearance & Visuals drill-down + Human-readable Build Info card
        controller.navigateTo(AppScreen.SETTINGS)
        settle()
        onNodeWithText("Appearance").assertIsDisplayed()
        onNodeWithText("Visualizers").assertIsDisplayed()
        onNodeWithText("Playback & Engine").assertIsDisplayed()
        onNodeWithText("Cover Gestures").assertIsDisplayed()
        onNodeWithText("Library & Backup").assertIsDisplayed()
        snap("desktop_10a_settings_hub")

        onNodeWithText("Appearance").performClick()
        settle()
        onNodeWithText("Color Mode").assertIsDisplayed()
        onNodeWithText("Liquid Glass").assertIsDisplayed()
        onNodeWithText("Liquid Metal").assertIsDisplayed()
        onNodeWithText("Material").assertIsDisplayed()
        snap("desktop_10_settings_dark")

        // Back from Appearance sub-section returns to Settings hub
        assertTrue(controller.handleBack())
        settle()
        assertEquals(AppScreen.SETTINGS, controller.uiState.activeScreen)
        assertEquals(null, controller.uiState.activeSettingsCategory)

        controller.updateAppearance {
            it.copy(
                colorMode = ColorMode.LIGHT,
                backdropMode = BackdropMode.COVER_BLUR,
                glassStyle = GlassStyle.LIQUID_GLASS,
                accentMode = AccentMode.ADAPTIVE_COVER,
                secondaryVisualizerStyle = SecondaryVisualizerStyle.FLUID_MESH,
            )
        }
        controller.navigateTo(AppScreen.NOW_PLAYING)
        snap("desktop_11_now_playing_light")

        // 8. Material theme comparison + Floating Squeeze Audio Info Sheet + extracted Live Audio Analysis
        controller.updateAppearance { it.copy(colorMode = ColorMode.DARK, backdropMode = BackdropMode.COVER_BLUR, glassStyle = GlassStyle.MATERIAL) }
        controller.nowPlayingActions.onInspectCurrentTrack()
        runBlocking { controller.pollAudioFeaturesTick() }
        settle()
        onNodeWithText("Rating").assertIsDisplayed()
        snap("desktop_12_audio_info_sheet")
        assertTrue(controller.handleBack())
        settle()

        // Verify extracted Live Audio Analysis toggle from Track Options menu
        onNodeWithContentDescription("Track options").performClick()
        settle()
        onNodeWithText("Live Audio Analysis").assertIsDisplayed().performClick()
        settle()
        onNodeWithText("Harmonic / Percussive").assertIsDisplayed()
        // Dismiss Live Audio Analysis via Predictive Back
        assertTrue(controller.handleBack())
        settle()
        assertFalse(controller.showLiveAnalysis)

        // 9. Predictive Back behavior
        controller.navigateTo(AppScreen.SETTINGS)
        assertTrue(controller.handleBack())
        assertEquals(AppScreen.NOW_PLAYING, controller.uiState.activeScreen)
        assertFalse(controller.handleBack())

        // 10. Play/Pause toggle button
        settle()
        onNodeWithContentDescription("Pause").performClick()
        settle()
        assertFalse(controller.uiState.isPlaying)
        onNodeWithContentDescription("Play").assertIsDisplayed()
        } finally {
            scope.cancel()
            PlaybackTelemetry.reset()
        }
    }

    @Test
    fun motionModesAndFinalistTransitionsRenderCleanly() = runDesktopComposeUiTest(
        width = 412,
        height = 915,
        testTimeout = 60.seconds,
    ) {
        val transport = MockKanarivTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = KanarivController(transport, scope)
            runBlocking {
                controller.pollStatusTick()
                controller.pollSpectrumTick()
                controller.pollAudioFeaturesTick()
            }

            mainClock.autoAdvance = false
            setContent { KanarivApp(controller = controller) }
            fun settle() = repeat(5) { mainClock.advanceTimeBy(90L) }

            // Cycle finalist Navigation transitions (Liquid Blur + Squeeze-to-Dock / Dynamic Island)
            for (nav in NavigationTransitionStyle.entries) {
                controller.updateAppearance { it.copy(navTransitionStyle = nav) }
                controller.navigateTo(AppScreen.QUEUE)
                settle()
                controller.navigateTo(AppScreen.NOW_PLAYING)
                settle()
                controller.navigateTo(AppScreen.LIBRARY)
                settle()
                controller.navigateTo(AppScreen.NOW_PLAYING)
                settle()
            }

            // Open & symmetrically close Track Options dropdown across MenuTransitionStyle finalists
            for (menuStyle in MenuTransitionStyle.entries) {
                controller.updateAppearance { it.copy(menuTransitionStyle = menuStyle) }
                onNodeWithContentDescription("Track options").performClick()
                settle()
                onNodeWithText("Restart Track").assertIsDisplayed().performClick()
                settle()
            }

            // Exercise all 3 Cover Max/Min styles & all 4 Track Change styles + dual visualizers
            controller.updateAppearance {
                it.copy(
                    coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA,
                    cavaStyle = CavaStyle.SILK_WAVES,
                    primaryVisualizerMirror = true,
                    secondaryVisualizerStyle = SecondaryVisualizerStyle.EDGE_HALO,
                )
            }
            settle()
            for (coverStyle in CoverTransitionStyle.entries) {
                controller.updateAppearance {
                    it.copy(
                        coverTransitionStyle = coverStyle,
                        coverLayoutMode = CoverLayoutMode.CARD,
                    )
                }
                settle()
                controller.updateAppearance { it.copy(coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA) }
                settle()
            }
            for (trackStyle in TrackTransitionStyle.entries) {
                controller.updateAppearance { it.copy(trackTransitionStyle = trackStyle) }
                controller.nowPlayingActions.onNext()
                runBlocking { controller.pollStatusTick() }
                settle()
            }

            // Verify Animations & Transitions section and Reduced / No Motion modes in Appearance Settings
            controller.navigateTo(AppScreen.SETTINGS)
            settle()
            onNodeWithText("Appearance").performClick()
            settle()
            repeat(6) {
                if (onAllNodes(androidx.compose.ui.test.hasText("Animations & Transitions")).fetchSemanticsNodes().isNotEmpty()) {
                    return@repeat
                }
                onNode(hasScrollAction()).performTouchInput { swipeUp() }
                settle()
            }
            onNodeWithText("Animations & Transitions").assertExists()
            onNodeWithText("Liquid Dock Squeeze").assertExists()
            onNodeWithText("Island + Refraction").assertExists()
            onNodeWithText("Hero Morph").assertExists()
            onNodeWithText("Cross Dissolve").assertExists()
            onNodeWithText("Reduced").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(MotionMode.REDUCED, controller.uiState.appearance.motionMode)
            assertTrue(controller.uiState.appearance.reducedMotion)
            assertFalse(controller.uiState.appearance.noMotion)

            onNodeWithText("No Motion").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(MotionMode.OFF, controller.uiState.appearance.motionMode)
            assertTrue(controller.uiState.appearance.noMotion)

            // Exercise navigation & floating settings dock under No Motion (instant 0 ms cut)
            controller.navigateTo(AppScreen.NOW_PLAYING)
            settle()
            onNodeWithContentDescription("Open menu").performClick()
            settle()
            onNodeWithText("About").assertIsDisplayed().performClick()
            settle()
            onNodeWithContentDescription("Back to settings menu").assertIsDisplayed().performClick()
            settle()
        } finally {
            scope.cancel()
            PlaybackTelemetry.reset()
        }
    }

    @Test
    fun repositoryPropagatesCancellationAndHandlesErrorsCleanly() = runBlocking {
        val cancellingTransport = object : KanarivTransport {
            override fun isDaemonRunning(): Boolean = true
            override suspend fun dispatchJson(commandJson: String): String {
                delay(5_000L)
                return """{"type":"Status"}"""
            }
            override fun play() {}
            override fun pause() {}
            override fun stop() {}
            override fun next() {}
            override fun prev() {}
            override fun togglePlayPause() {}
            override fun seekTo(positionSec: Double) {}
            override fun setShuffle(enabled: Boolean) {}
            override fun setRepeat(nativeOrdinal: Int) {}
        }
        val repo = KanarivRepository(cancellingTransport)
        val job = async { repo.getStatus() }
        delay(20L)
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }

        val errTransport = object : KanarivTransport {
            override fun isDaemonRunning(): Boolean = true
            override suspend fun dispatchJson(commandJson: String): String =
                if (commandJson.contains("VolumeSet")) """{"type":"VolumeInfo","volume":0.5}"""
                else """{"type":"ErrState","message":"busy"}"""
            override fun play() {}
            override fun pause() {}
            override fun stop() {}
            override fun next() {}
            override fun prev() {}
            override fun togglePlayPause() {}
            override fun seekTo(positionSec: Double) {}
            override fun setShuffle(enabled: Boolean) {}
            override fun setRepeat(nativeOrdinal: Int) {}
        }
        val errRepo = KanarivRepository(errTransport)
        assertTrue(errRepo.setVolume(levelPct = 50f))
        assertNull(errRepo.listTracks())
        assertNull(errRepo.getLyrics(1L))
    }

    @Test
    fun lrcMultiTagSortingAndFormattingEdgeCases() {
        val parsed = parseLrcLines(
            """
            [ar:Artist]
            [01:00.00][00:10.00]Chorus line
            [00:30.00]Verse line
            [Chorus: All]
            """.trimIndent(),
        )
        assertEquals(4, parsed.size)
        assertEquals(10_000L, parsed[0].timeMs)
        assertEquals("Chorus line", parsed[0].text)
        assertEquals(30_000L, parsed[1].timeMs)
        assertEquals(60_000L, parsed[2].timeMs)
        assertEquals("[Chorus: All]", parsed[3].text)

        assertEquals("512 B", formatBytes(512L))
        assertEquals("1.50 GB", formatBytes(1_610_612_736L))
        assertEquals("0", formatDecimal(Float.NaN, 1))
    }

    @Test
    fun controllerSeekClampRateSyncAndAbResetOnTrackChange() = runBlocking {
        val transport = MockKanarivTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = KanarivController(transport, scope)
            controller.pollStatusTick()
            controller.syncAll()

            val dur = controller.uiState.durationSec
            assertTrue(dur > 10.0)
            controller.nowPlayingActions.onSeekSeconds(dur + 500.0)
            assertEquals(dur, PlaybackTelemetry.positionSec.value, 0.01)

            controller.nowPlayingActions.onInspectCurrentTrack()
            delay(50L)
            val tid = controller.uiState.currentTrack?.id ?: 0L
            assertTrue(tid != 0L)
            controller.rateAnyTrack(tid, 4)
            delay(50L)
            assertEquals(4, controller.uiState.currentTrack?.rating)
            assertEquals(4, controller.uiState.inspectedTrack?.rating)

            controller.nowPlayingActions.onSetAbPointA()
            controller.nowPlayingActions.onSetAbPointB()
            assertNotNull(controller.uiState.abRepeat.pointASec)
            assertNotNull(controller.uiState.abRepeat.pointBSec)

            controller.nowPlayingActions.onNext()
            repeat(20) {
                controller.pollStatusTick()
                if (controller.uiState.currentTrack?.id != tid) return@repeat
                delay(15L)
            }
            assertTrue(controller.uiState.currentTrack?.id != tid)
            assertNull(controller.uiState.abRepeat.pointASec)
            assertNull(controller.uiState.abRepeat.pointBSec)
        } finally {
            scope.cancel()
            PlaybackTelemetry.reset()
        }
    }
}
