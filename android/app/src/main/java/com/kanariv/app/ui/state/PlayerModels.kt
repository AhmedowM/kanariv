package com.kanariv.app.ui.state

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable

/**
 * Playback repeat modes matching the native engine ordinal convention.
 */
enum class RepeatMode(val nativeOrdinal: Int) {
    OFF(0),
    ALL(1),
    ONE(2),
}

/**
 * Headphone crossfeed preset mirroring `kanariv::player::CrossfeedPreset`.
 */
enum class CrossfeedPreset(val label: String) {
    OFF("Off"),
    DEFAULT("Default"),
    CMOY("Cmoy"),
    JMEIER("Jmeier"),
}

/**
 * Preset options for the sleep timer bottom sheet.
 */
enum class SleepTimerOption(val label: String, val minutes: Int?) {
    OFF("Off", null),
    MIN_15("15 min", 15),
    MIN_30("30 min", 30),
    MIN_45("45 min", 45),
    MIN_60("60 min", 60),
    END_OF_TRACK("End of track", -1),
}

/**
 * Library browse categories exposed as filter chips.
 */
enum class LibraryCategory(val label: String) {
    TRACKS("Tracks"),
    PLAYLISTS("Playlists"),
    ARTISTS("Artists"),
    ALBUMS("Albums"),
    FOLDERS("Folders"),
    BOOKMARKS("Bookmarks"),
    HISTORY("History"),
}

/**
 * Active top-level destination in Kanariv's gesture-driven navigation graph.
 */
enum class AppScreen {
    NOW_PLAYING,
    QUEUE,
    LIBRARY,
    EQ,
    SETTINGS,
}

/**
 * Immutable track model used by Now Playing, Queue, and Library lists.
 */
@Immutable
data class TrackItem(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Double,
    val formatLabel: String = "",
    val replayGainDb: Float? = null,
    val isFavorite: Boolean = false,
    val path: String = "",
    val artwork: Bitmap? = null,
)

/**
 * Multi-queue summary entry for Musicolet-style queue switching.
 */
@Immutable
data class QueueSummary(
    val id: Long,
    val name: String,
    val trackCount: Int,
)

/**
 * Bookmark entry pinned to a specific track timestamp.
 */
@Immutable
data class BookmarkItem(
    val id: Long,
    val trackId: Long,
    val trackTitle: String,
    val positionSec: Double,
    val note: String = "",
)

/**
 * Single series parametric EQ filter band.
 */
@Immutable
data class ParametricBand(
    val index: Int,
    val type: String,
    val freqHz: Float,
    val gainDb: Float,
    val q: Float,
)

/**
 * Full DSP & EQ state mirroring Kanariv's `OutputDspSettings` and `EqPresetStore`.
 */
@Immutable
data class DspState(
    val eqEnabled: Boolean = true,
    val curveMode: Boolean = true,
    val selectedPreset: String = "Studio Reference",
    val presets: List<String> = listOf("Flat", "Studio Reference", "Warm Bass", "Vocal Clarity"),
    val preampDb: Float = 0f,
    /** 10-band ISO graphic gains in dB (`[-12f, +12f]`). */
    val graphicBandsDb: List<Float> = listOf(1.5f, 2f, 1f, 0f, -0.5f, 0f, 1.5f, 2.5f, 2f, 1f),
    val parametricEnabled: Boolean = false,
    val parametricBands: List<ParametricBand> = listOf(
        ParametricBand(0, "Low Shelf", 85f, 2.5f, 0.7f),
        ParametricBand(1, "Peaking", 3400f, -1.5f, 1.8f),
    ),
    val speed: Float = 1.0f,
    val balance: Float = 0f,
    val mono: Boolean = false,
    val crossfeed: CrossfeedPreset = CrossfeedPreset.DEFAULT,
    val limiterEnabled: Boolean = true,
)

/**
 * A-B repeat loop markers in seconds.
 */
@Immutable
data class AbRepeatState(
    val visible: Boolean = false,
    val pointASec: Double? = null,
    val pointBSec: Double? = null,
)
