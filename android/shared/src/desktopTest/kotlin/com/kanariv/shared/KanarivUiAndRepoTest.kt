package com.kanariv.shared

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.kanariv.shared.controller.KanarivController
import com.kanariv.shared.data.KanarivRepository
import com.kanariv.shared.data.MockKanarivTransport
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.KanarivApp
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.LibraryCategory
import com.kanariv.shared.ui.state.ParametricBand
import com.kanariv.shared.ui.state.parseLrcLines
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverLayoutMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class KanarivUiAndRepoTest {

    @Test
    fun repositoryCoversAllIpcMutations() = runBlocking {
        val transport = MockKanarivTransport()
        val repo = KanarivRepository(transport)

        // Status & Waveform & Spectrum
        val status = repo.getStatus()
        assertNotNull(status)
        assertEquals("Midnight Tape", status.title)
        assertTrue((repo.getSpectrum(28)?.size ?: 0) == 28)
        assertTrue((repo.getWaveform()?.size ?: 0) > 10)

        // Queue CRUD: create, switch, move, remove (#pos), clear, delete
        val newQid = repo.createQueue("Workout")
        assertNotNull(newQid)
        assertTrue(repo.switchQueue(1L))
        val moved = repo.moveQueueItem(0, 2)
        assertNotNull(moved)
        assertEquals(2L, moved.first().id)
        val afterRemove = repo.removeQueueAtPosition(0)
        assertNotNull(afterRemove)
        assertEquals(4, afterRemove.size)
        assertTrue(repo.deleteQueue(newQid))

        // Playlists & Favorites CRUD
        val favBefore = repo.getFavoriteTrackIds()
        assertTrue(1L in favBefore)
        assertTrue(repo.toggleFavorite(2L, currentlyFavorite = false))
        assertTrue(2L in repo.getFavoriteTrackIds())
        val pid = repo.createPlaylist("Focus Mix", smartQuery = "")
        assertNotNull(pid)
        assertTrue(repo.addTrackToPlaylist(pid, 3L))
        assertEquals(1, repo.getPlaylistTracks(pid)?.size)
        assertTrue(repo.renamePlaylist(pid, "Deep Focus"))
        assertTrue(repo.listPlaylists(includeTrackCounts = true)?.any { it.name == "Deep Focus" && it.trackCount == 1 } == true)
        assertTrue(repo.deletePlaylist(pid))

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

        // Ratings, Tags, Lyrics, Bookmarks, Stats, History, Devices, Config, BuildInfo
        assertTrue(repo.rateTrack(1L, 5))
        assertTrue(repo.editTag(1L, "genre", "Downtempo"))
        assertEquals("Downtempo", repo.getTrackTag(1L)?.genre)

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
        assertTrue((repo.listHistory()?.size ?: 0) >= 1)
        assertTrue(repo.clearHistory())
        assertTrue((repo.listDevices()?.size ?: 0) >= 2)
        assertTrue(repo.setDevice("dac-1"))
        assertEquals("album", repo.setConfig("replayGain", "album"))
        assertTrue(repo.getBuildInfoJson()?.contains("C++23") == true)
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
        testTimeout = 45.seconds,
    ) {
        val transport = MockKanarivTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = KanarivController(transport, scope)
        runBlocking {
            controller.pollStatusTick()
            controller.pollSpectrumTick()
        }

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

        // 1. Now Playing (Card Cover)
        settle()
        onNodeWithText("Midnight Tape").assertIsDisplayed()
        onNodeWithText("K. Rahman").assertIsDisplayed()
        snap("desktop_01_now_playing_card")

        // 2. Toggle Full-Bleed + Cava Bars (runs real withFrameNanos interpolation!)
        controller.updateAppearance { it.copy(coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA, cavaStyle = CavaStyle.BARS) }
        runBlocking { controller.pollSpectrumTick() }
        snap("desktop_02_now_playing_fullbleed_cava")

        // 3. Toggle Synced Lyrics overlay
        controller.nowPlayingActions.onToggleLyrics()
        settle()
        onNodeWithText("Sodium lights across the glass").assertIsDisplayed()
        snap("desktop_03_lyrics_synced")
        controller.nowPlayingActions.onToggleLyrics()
        controller.updateAppearance { it.copy(coverLayoutMode = CoverLayoutMode.CARD) }

        // 4. Queue Screen + Reorder Mode
        controller.navigateTo(AppScreen.QUEUE)
        settle()
        onNodeWithText("Main Queue").assertIsDisplayed()
        onNodeWithText("5 tracks").assertIsDisplayed()
        controller.queueActions.onToggleReorder()
        snap("desktop_04_queue_reorder")
        controller.queueActions.onToggleReorder()

        // 5. Library Tracks + Collections + Stats
        controller.navigateTo(AppScreen.LIBRARY)
        settle()
        onNodeWithText("Search tracks, artists, albums").assertIsDisplayed()
        snap("desktop_05_library_tracks")

        controller.libraryActions.onSelectCategory(LibraryCategory.PLAYLISTS)
        settle()
        onNodeWithText("All Songs").assertIsDisplayed()
        onNodeWithText("Most Played").assertIsDisplayed()
        onNodeWithText("Favorites").assertIsDisplayed()
        snap("desktop_06_library_collections")

        controller.libraryActions.onSelectCategory(LibraryCategory.STATS)
        settle()
        onNodeWithText("Library Statistics").assertIsDisplayed()
        snap("desktop_07_library_stats")

        // 6. EQ & DSP (Graphic Curve + Parametric + Output)
        controller.navigateTo(AppScreen.EQ)
        settle()
        onNodeWithText("Series DSP · Lock-free").assertIsDisplayed()
        snap("desktop_08_eq_graphic")

        onNodeWithText("Parametric").performClick()
        settle()
        onNodeWithText("Series Parametric EQ").assertIsDisplayed()
        snap("desktop_09_eq_parametric")
        mainClock.autoAdvance = true
        onNodeWithText("Add Parametric Band").performScrollTo().assertIsDisplayed()
        mainClock.autoAdvance = false

        // 7. Settings (Dark + Light mode)
        controller.navigateTo(AppScreen.SETTINGS)
        settle()
        onNodeWithText("Color Mode").assertIsDisplayed()
        snap("desktop_10_settings_dark")
        mainClock.autoAdvance = true
        onNodeWithText("Audio Device & Engine Policy").performScrollTo().assertIsDisplayed()
        mainClock.autoAdvance = false
        snap("desktop_10b_settings_engine")

        controller.updateAppearance { it.copy(colorMode = ColorMode.LIGHT, backdropMode = BackdropMode.FLAT_TEXTURE) }
        controller.navigateTo(AppScreen.NOW_PLAYING)
        snap("desktop_11_now_playing_light")

        // 8. Audio Info Sheet
        controller.updateAppearance { it.copy(colorMode = ColorMode.DARK, backdropMode = BackdropMode.COVER_BLUR) }
        controller.nowPlayingActions.onInspectCurrentTrack()
        settle()
        onNodeWithText("Rating").assertIsDisplayed()
        snap("desktop_12_audio_info_sheet")
        assertTrue(controller.handleBack())
        settle()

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

        scope.cancel()
    }
}
