package com.kanariv.app.ui.state

import androidx.compose.runtime.Immutable
import com.kanariv.app.ui.theme.AppearanceSettings

/**
 * Single immutable UI state snapshot rendered by Kanariv's Compose screens.
 */
@Immutable
data class KanarivUiState(
    val daemonRunning: Boolean = false,
    val activeScreen: AppScreen = AppScreen.NOW_PLAYING,
    val currentTrack: TrackItem? = null,
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val showLyrics: Boolean = false,
    val lyricsLines: List<String> = emptyList(),
    val activeQueueId: Long = 1L,
    val queues: List<QueueSummary> = listOf(QueueSummary(1L, "Main Queue", 0)),
    val queueTracks: List<TrackItem> = emptyList(),
    val queueSearchQuery: String = "",
    val queueReorderMode: Boolean = false,
    val libraryCategory: LibraryCategory = LibraryCategory.TRACKS,
    val activeCollection: LibraryCollection? = null,
    val activePlaylist: PlaylistItem? = null,
    val librarySearchQuery: String = "",
    val libraryTracks: List<TrackItem> = emptyList(),
    val collectionTracks: List<TrackItem> = emptyList(),
    val favoriteTrackIds: Set<Long> = emptySet(),
    val playlists: List<PlaylistItem> = emptyList(),
    val folders: List<String> = emptyList(),
    val watchedFolders: List<String> = emptyList(),
    val isScanningLibrary: Boolean = false,
    val bookmarks: List<BookmarkItem> = emptyList(),
    val stats: LibraryStatsState = LibraryStatsState(),
    val history: List<HistoryEntryItem> = emptyList(),
    val inspectedTrack: TrackItem? = null,
    val waveformPeaks: List<Float> = DEFAULT_WAVEFORM,
    val spectrumBands: List<Float> = DEFAULT_SPECTRUM,
    val dsp: DspState = DspState(),
    val sleepTimer: SleepTimerOption = SleepTimerOption.OFF,
    val abRepeat: AbRepeatState = AbRepeatState(),
    val appearance: AppearanceSettings = AppearanceSettings(),
    val statusMessage: String? = null,
) {
    /** Normalized playback progress in `[0f, 1f]`. */
    val progress: Float
        get() = if (durationSec > 0.0) (positionSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f

    /** Display title for the currently active queue. */
    val activeQueueName: String
        get() = queues.firstOrNull { it.id == activeQueueId }?.name ?: "Main Queue"
}

/** Fallback normalized peaks used when `WaveformGet` has not returned yet. */
val DEFAULT_WAVEFORM: List<Float> = listOf(
    0.24f, 0.40f, 0.58f, 0.44f, 0.70f, 0.88f, 0.64f, 0.48f, 0.76f, 0.92f,
    0.66f, 0.52f, 0.82f, 0.58f, 0.42f, 0.66f, 0.90f, 0.74f, 0.56f, 0.42f,
    0.68f, 0.86f, 0.60f, 0.48f, 0.38f, 0.56f, 0.78f, 0.84f, 0.58f, 0.44f,
    0.64f, 0.38f, 0.28f, 0.46f, 0.66f, 0.76f, 0.52f, 0.36f, 0.26f, 0.20f,
)

/** Sample spectrum bands used by `@Preview` and before live `SpectrumReq` frames arrive. */
val DEFAULT_SPECTRUM: List<Float> = listOf(
    0.18f, 0.32f, 0.54f, 0.70f, 0.86f, 0.74f, 0.58f, 0.66f,
    0.88f, 0.95f, 0.78f, 0.62f, 0.50f, 0.72f, 0.84f, 0.68f,
    0.55f, 0.42f, 0.60f, 0.76f, 0.64f, 0.48f, 0.36f, 0.44f,
    0.52f, 0.38f, 0.26f, 0.16f,
)

/** Format seconds into `M:SS` with zero-padded seconds. */
fun formatDuration(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val mins = total / 60
    val secs = total % 60
    return "$mins:${secs.toString().padStart(2, '0')}"
}

/** Curated fixtures used exclusively by `@Preview` functions. */
object PreviewFixtures {
    val sampleTracks = listOf(
        TrackItem(1L, "Midnight Tape", "K. Rahman", "Echoes in Glass", 238.0, "FLAC 96k/24b", -5.8f, true),
        TrackItem(2L, "Rain on Cedar", "N. Lindqvist", "Northbound", 261.0, "FLAC 48k/24b", -7.1f, false),
        TrackItem(3L, "Analog Harbor", "T. Sato", "Quiet Circuits", 194.0, "OPUS 192k", -4.2f, false),
        TrackItem(4L, "Paper Lanterns", "A. Morales", "Late Hours", 302.0, "FLAC 44k/16b", -6.4f, true),
        TrackItem(5L, "Blue Hour Static", "M. Patel", "Analog Postcards", 169.0, "FLAC 48k/24b", -5.1f, false),
    )

    val sampleState = KanarivUiState(
        daemonRunning = true,
        currentTrack = sampleTracks.first(),
        isPlaying = true,
        positionSec = 92.0,
        durationSec = 238.0,
        lyricsLines = listOf(
            "Sodium lights across the glass",
            "Tape hiss hums a quiet chord",
            "Waiting for the second verse",
            "Low horizon, steady pulse",
            "Let the vinyl find its groove",
        ),
        queues = listOf(
            QueueSummary(1L, "Main Queue", 5),
            QueueSummary(2L, "Commute", 12),
            QueueSummary(3L, "Late Night", 8),
        ),
        queueTracks = sampleTracks,
        libraryTracks = sampleTracks,
        favoriteTrackIds = setOf(1L, 4L),
        playlists = listOf(
            PlaylistItem(1L, "Favorites", 2),
            PlaylistItem(2L, "Late Night Drive", 18),
            PlaylistItem(3L, "Reference FLAC", 24),
            PlaylistItem(4L, "Morning Focus", 12),
        ),
        folders = listOf("Music/Lossless/FLAC", "Music/Jazz", "Music/Ambient", "Music/Live"),
        bookmarks = listOf(
            BookmarkItem(1L, 1L, "Midnight Tape", 92.0, "Warm synth break"),
            BookmarkItem(2L, 2L, "Rain on Cedar", 130.0, "Drum entry"),
        ),
        stats = LibraryStatsState(
            totalTracks = 5,
            totalQueues = 3,
            totalPlaylists = 4,
            totalDurationMs = 1_164_000L,
            totalPlayTimeMs = 2_480_000L,
            topTracks = sampleTracks.take(3),
            topArtists = listOf(StatRankItem("K. Rahman", 1, 14), StatRankItem("N. Lindqvist", 1, 9)),
            topAlbums = listOf(StatRankItem("Echoes in Glass", 1, 14)),
            topGenres = listOf(StatRankItem("Ambient", 2, 18), StatRankItem("Electronic", 3, 21)),
        ),
        history = listOf(
            HistoryEntryItem(1L, 1L, "Midnight Tape", "K. Rahman", "", 238.0, 0L, 98f),
            HistoryEntryItem(2L, 2L, "Rain on Cedar", "N. Lindqvist", "", 261.0, 0L, 74f),
        ),
    )
}
