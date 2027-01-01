package com.kanariv.shared.ui.state

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Playback repeat modes matching the native engine ordinal convention (`wire.hpp`).
 */
enum class RepeatMode(val nativeOrdinal: Int) {
    OFF(0),
    ALL(1),
    ONE(2),
}

/**
 * Headphone crossfeed preset mirroring `kanariv::player::CrossfeedPreset`.
 */
enum class CrossfeedPreset(val label: String, val description: String) {
    OFF("Off", "Normal stereo separation"),
    DEFAULT("Default", "Natural speaker-like blend (700 Hz, 4.5 dB)"),
    CMOY("Cmoy", "Lighter blend with brighter highs (700 Hz, 6.0 dB)"),
    JMEIER("Jmeier", "Subtle, warm headphone blend (650 Hz, 9.5 dB)"),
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
 * Authoritative sleep timer mode & configuration mirrored from the C++ daemon.
 * Live per-second remaining countdown lives in
 * [com.kanariv.shared.data.PlaybackTelemetry.sleepRemainingSec] so ticking never recomposes the root shell.
 */
@Immutable
data class SleepTimerState(
    val mode: String = "off", // "off", "duration", "tracks", "end_of_track"
    val targetMinutes: Int = 30,
    val targetTracks: Int = 3,
    val remainingTracks: Int = 0,
    val finishTrack: Boolean = false,
    val fadeOutSec: Int = 15,
) {
    val isActive: Boolean get() = mode != "off"
}

/**
 * Library browse categories exposed as filter chips.
 */
enum class LibraryCategory(val label: String) {
    TRACKS("Tracks"),
    PLAYLISTS("Collections"),
    ARTISTS("Artists"),
    ALBUMS("Albums"),
    FOLDERS("Folders"),
    BOOKMARKS("Bookmarks"),
    STATS("Stats"),
    HISTORY("History"),
}

/**
 * Musicolet / YT Music-style quick collection tiles inside the Collections (Playlists) tab.
 */
enum class LibraryCollection(val label: String) {
    ALL_SONGS("All Songs"),
    MOST_PLAYED("Most Played"),
    RECENTLY_PLAYED("Recently Played"),
    RECENTLY_ADDED("Recently Added"),
    FAVOURITES("Favorites"),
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
    val artwork: ImageBitmap? = null,
    val replayGainAlbumDb: Float? = null,
    val albumArtist: String = "",
    val genre: String = "",
    val year: Int = 0,
    val trackNum: Int = 0,
    val discNum: Int = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val bitrate: Int = 0,
    val fileSizeBytes: Long = 0L,
    val rating: Int = 0,
    val playCount: Long = 0L,
    val lastPlayedEpoch: Long = 0L,
    val dateAddedEpoch: Long = 0L,
    val resumePositionMs: Long = 0L,
)

@Immutable
data class FolderPrefsItem(
    val path: String,
    val rememberPosition: Boolean = false,
    val excluded: Boolean = false,
)

@Immutable
data class DuplicateGroupItem(
    val key: String,
    val tracks: List<TrackItem> = emptyList(),
)

/**
 * Parsed LRC lyric line (optional timestamp in milliseconds for synced highlighting).
 */
@Immutable
data class SyncedLyricLine(
    val timeMs: Long?,
    val text: String,
)

/**
 * Audio output device returned by `DeviceList`.
 */
@Immutable
data class AudioDeviceItem(
    val id: String,
    val name: String,
    val isDefault: Boolean = false,
)

/**
 * Saved user or smart playlist entry from `PlaylistList`.
 */
@Immutable
data class PlaylistItem(
    val id: Long,
    val name: String,
    val trackCount: Int = 0,
    val isSmart: Boolean = false,
    val smartQuery: String = "",
)

/**
 * Ranked aggregate row inside [LibraryStatsState].
 */
@Immutable
data class StatRankItem(
    val name: String,
    val trackCount: Int,
    val totalPlays: Long,
)

/**
 * Time-range filter for Most Played charts (`LibraryStats.since_ms`).
 */
enum class StatsTimeRange(val label: String, val days: Int?) {
    ALL_TIME("All Time", null),
    LAST_30_DAYS("30 Days", 30),
    LAST_7_DAYS("7 Days", 7),
}

/**
 * Snapshot returned by `LibraryStats`.
 */
@Immutable
data class LibraryStatsState(
    val totalTracks: Int = 0,
    val totalQueues: Int = 0,
    val totalPlaylists: Int = 0,
    val totalDurationMs: Long = 0L,
    val totalPlayTimeMs: Long = 0L,
    val topTracks: List<TrackItem> = emptyList(),
    val topArtists: List<StatRankItem> = emptyList(),
    val topAlbums: List<StatRankItem> = emptyList(),
    val topGenres: List<StatRankItem> = emptyList(),
)

/**
 * Single playback history row returned by `HistoryList`.
 */
@Immutable
data class HistoryEntryItem(
    val id: Long,
    val trackId: Long,
    val title: String,
    val artist: String,
    val path: String,
    val durationSec: Double,
    val startedAt: Long,
    val completionPct: Float,
)

/**
 * Multi-queue summary entry for Musicolet-style queue switching.
 */
@Immutable
data class QueueSummary(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val isActive: Boolean = false,
    val isTemp: Boolean = false,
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
    val enabled: Boolean = true,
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
        ParametricBand(0, "low_shelf", 85f, 2.5f, 0.7f, true),
        ParametricBand(1, "peaking", 3400f, -1.5f, 1.8f, true),
    ),
    val speed: Float = 1.0f,
    val pitchSemitones: Float = 0.0f,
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

/**
 * Live real-time audio analysis snapshot returned by `AudioFeaturesReq`.
 */
@Immutable
data class AudioFeaturesSnapshot(
    val active: Boolean = false,
    val bpm: Float = 0f,
    val beatConfidence: Float = 0f,
    val beatPhase: Float = 0f,
    val rms: Float = 0f,
    val peak: Float = 0f,
    val crestFactor: Float = 0f,
    val centroidHz: Float = 0f,
    val rolloffHz: Float = 0f,
    val flatness: Float = 0f,
    val harmonicRatio: Float = 0.5f,
    val harmonicEnergy: Float = 0f,
    val percussiveEnergy: Float = 0f,
    val kickTriggered: Boolean = false,
    val snareTriggered: Boolean = false,
    val hatTriggered: Boolean = false,
    val kickStrength: Float = 0f,
    val snareStrength: Float = 0f,
    val hatStrength: Float = 0f,
    val overallStrength: Float = 0f,
    val bands: List<Float> = emptyList(),
    val envelopes: List<Float> = emptyList(),
    val harmonicBands: List<Float> = emptyList(),
    val percussiveBands: List<Float> = emptyList(),
)

@Immutable
data class DailyListeningBucket(
    val dayEpochMs: Long = 0L,
    val listenMs: Long = 0L,
    val playCount: Int = 0,
)

@Immutable
data class ListeningRecapState(
    val totalListenMs: Long = 0L,
    val totalPlays: Int = 0,
    val uniqueTracks: Int = 0,
    val uniqueArtists: Int = 0,
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val peakHour: Int = 0,
    val daily: List<DailyListeningBucket> = emptyList(),
    val topArtists: List<Pair<String, Long>> = emptyList(),
    val topGenres: List<Pair<String, Long>> = emptyList(),
)

@Immutable
data class FolderTreeEntry(
    val path: String = "",
    val name: String = "",
    val trackCount: Int = 0,
    val subfolderCount: Int = 0,
    val excluded: Boolean = false,
    val rememberPosition: Boolean = false,
)

@Immutable
data class FolderTreeState(
    val parentPath: String = "",
    val folders: List<FolderTreeEntry> = emptyList(),
    val tracks: List<TrackItem> = emptyList(),
)

@Immutable
data class DeviceAudioProfileItem(
    val deviceKey: String = "",
    val displayName: String = "",
    val eqPreset: String = "",
    val preampDb: Float = 0f,
    val crossfeedPreset: Int = 0,
    val volume: Float = -1f,
    val autoApply: Boolean = true,
)

@Immutable
data class PatternBatchResultItem(
    val trackId: Long = 0L,
    val source: String = "",
    val target: String = "",
    val applied: Boolean = false,
    val error: String = "",
)

enum class FoldPosture {
    FLAT,
    TABLETOP,
    BOOK,
}

/**
 * Top-level grouped sections in SettingsScreen.
 */
enum class SettingsCategory(val title: String, val subtitle: String) {
    APPEARANCE("Appearance", "Theme, surface glass, backdrop & motion"),
    VISUALIZERS("Visualizers", "Layer stack, DSP backends & reactivity tuning"),
    PLAYBACK("Playback & Engine", "Output device, volume, transitions, queue & history"),
    GESTURES("Cover Gestures", "AIMP-style cover swipes, system volume & taps"),
    BACKUP("Library & Backup", "Export/import library JSON and engine config"),
}
