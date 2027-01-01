package com.kanariv.shared.ui.state

import androidx.compose.runtime.Immutable
import com.kanariv.shared.ui.theme.AppearanceSettings
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Single immutable UI state snapshot rendered by Kanariv's Compose screens.
 *
 * High-frequency playback position ticks and 60 FPS Cava spectrum bands live in
 * [com.kanariv.shared.data.PlaybackTelemetry] so playback causes zero root recompositions.
 */
@Immutable
data class KanarivUiState(
    val daemonRunning: Boolean = false,
    val activeScreen: AppScreen = AppScreen.NOW_PLAYING,
    val currentTrack: TrackItem? = null,
    val prevTrackPeek: TrackItem? = null,
    val nextTrackPeek: TrackItem? = null,
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val volumePct: Float = 100f,
    val isMuted: Boolean = false,
    val previewingTrackPath: String? = null,
    val previewingTrackTitle: String? = null,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val showLyrics: Boolean = false,
    val lyricsRawText: String = "",
    val lyricsLines: List<SyncedLyricLine> = emptyList(),
    val activeQueueId: Long = 1L,
    /** Non-null when inspecting a different queue in [QueueScreen] without interrupting playback. */
    val inspectedQueueId: Long? = null,
    val queues: List<QueueSummary> = listOf(QueueSummary(1L, "Main Queue", 0, isActive = true)),
    val queueTracks: List<TrackItem> = emptyList(),
    val inspectedQueueTracks: List<TrackItem> = emptyList(),
    val queueSearchQuery: String = "",
    /** `"playback"` (shuffle order) or `"added"` (insertion order). */
    val queueViewOrder: String = "playback",
    val libraryCategory: LibraryCategory = LibraryCategory.PLAYLISTS,
    val activeCollection: LibraryCollection? = null,
    val activePlaylist: PlaylistItem? = null,
    val activeDrillTitle: String? = null,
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
    val statsTimeRange: StatsTimeRange = StatsTimeRange.ALL_TIME,
    val listeningRecap: ListeningRecapState = ListeningRecapState(),
    val folderTree: FolderTreeState = FolderTreeState(),
    val deviceProfiles: List<DeviceAudioProfileItem> = emptyList(),
    val activeAudioDeviceKey: String = "",
    val activeAudioDeviceName: String = "",
    val foldPosture: FoldPosture = FoldPosture.FLAT,
    val history: List<HistoryEntryItem> = emptyList(),
    val inspectedTrack: TrackItem? = null,
    val waveformPeaks: List<Float> = DEFAULT_WAVEFORM,
    val spectrumBands: List<Float> = DEFAULT_SPECTRUM,
    val dsp: DspState = DspState(),
    val sleepTimer: SleepTimerOption = SleepTimerOption.OFF,
    val sleepTimerState: SleepTimerState = SleepTimerState(),
    val abRepeat: AbRepeatState = AbRepeatState(),
    val appearance: AppearanceSettings = AppearanceSettings(),
    val activeSettingsCategory: SettingsCategory? = null,
    val devices: List<AudioDeviceItem> = emptyList(),
    val engineConfig: Map<String, String> = emptyMap(),
    val buildInfoText: String = "",
    val statusMessage: String? = null,
) {
    /** Normalized playback progress in `[0f, 1f]` (used in previews / initial frames). */
    val progress: Float
        get() = if (durationSec > 0.0) (positionSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f

    /** Display title for the currently active queue. */
    val activeQueueName: String
        get() = queues.firstOrNull { it.id == activeQueueId }?.name
            ?: queues.firstOrNull { it.isActive }?.name
            ?: "Main Queue"

    /** Queue currently being viewed in the Queue tab (may differ from [activeQueueId]). */
    val displayedQueueId: Long
        get() = inspectedQueueId ?: activeQueueId

    /** True when browsing another queue without interrupting active playback. */
    val isInspectingOtherQueue: Boolean
        get() = inspectedQueueId != null && inspectedQueueId != activeQueueId

    val displayedQueueName: String
        get() = queues.firstOrNull { it.id == displayedQueueId }?.name ?: activeQueueName

    val displayedQueueTracks: List<TrackItem>
        get() = if (isInspectingOtherQueue) inspectedQueueTracks else queueTracks
}

/** Fallback normalized peaks used when `WaveformGet` has not returned yet. */
val DEFAULT_WAVEFORM: List<Float> = listOf(
    0.24f, 0.40f, 0.58f, 0.44f, 0.70f, 0.88f, 0.64f, 0.48f, 0.76f, 0.92f,
    0.66f, 0.52f, 0.82f, 0.58f, 0.42f, 0.66f, 0.90f, 0.74f, 0.56f, 0.42f,
    0.68f, 0.86f, 0.60f, 0.48f, 0.38f, 0.56f, 0.78f, 0.84f, 0.58f, 0.44f,
    0.64f, 0.38f, 0.28f, 0.46f, 0.66f, 0.76f, 0.52f, 0.36f, 0.26f, 0.20f,
)

/** Sample spectrum bands used by previews and before live `SpectrumReq` frames arrive. */
val DEFAULT_SPECTRUM: List<Float> = listOf(
    0.18f, 0.32f, 0.54f, 0.70f, 0.86f, 0.74f, 0.58f, 0.66f,
    0.88f, 0.95f, 0.78f, 0.62f, 0.50f, 0.72f, 0.84f, 0.68f,
    0.55f, 0.42f, 0.60f, 0.76f, 0.64f, 0.48f, 0.36f, 0.44f,
    0.52f, 0.38f, 0.26f, 0.16f,
)

/** Format seconds into `M:SS` (or `H:MM:SS` when >= 1 hour) with zero-padded fields. */
fun formatDuration(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val hours = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        "$hours:${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    } else {
        "$mins:${secs.toString().padStart(2, '0')}"
    }
}

/** Locale-invariant fixed-point decimal formatting safe in `commonMain`. */
fun formatDecimal(value: Float, decimals: Int = 1, signed: Boolean = false): String {
    if (!value.isFinite()) return "0"
    val factor = 10.0.pow(decimals).toLong()
    val scaled = (value * factor).roundToLong()
    val sign = when {
        scaled < 0 -> "-"
        signed && scaled > 0 -> "+"
        else -> ""
    }
    val absScaled = abs(scaled)
    val whole = absScaled / factor
    val frac = absScaled % factor
    return if (decimals <= 0) {
        "$sign$whole"
    } else {
        "$sign$whole.${frac.toString().padStart(decimals, '0')}"
    }
}

/** Format byte size into B / KB / MB / GB without locale formatting quirks. */
fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    if (bytes < 1024L) return "$bytes B"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return "${formatDecimal(gb.toFloat(), 2)} GB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) "${formatDecimal(mb.toFloat(), 2)} MB" else "${bytes / 1024} KB"
}

/** Extracts a clean fallback track title from a file path. */
internal fun extractTitleFromPath(path: String): String =
    path.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.').ifBlank { "Untitled" }

private val LRC_TAG_PREFIX_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?]""")
private val LRC_META_HEADER_REGEX = Regex("""^\[(ar|ti|al|au|by|length|offset|re|ve):.*]$""", RegexOption.IGNORE_CASE)

/**
 * Parse LRC or plain-text lyrics into [SyncedLyricLine] rows.
 * Supports multiple `[mm:ss.xx]` / `[mm:ss]` timestamps per line, sorts synced lines
 * chronologically, and ignores standard LRC metadata headers like `[ar:...]`.
 */
fun parseLrcLines(raw: String): List<SyncedLyricLine> {
    if (raw.isBlank()) return emptyList()
    val synced = mutableListOf<SyncedLyricLine>()
    val plain = mutableListOf<SyncedLyricLine>()
    for (rawLine in raw.lines()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        val matches = LRC_TAG_PREFIX_REGEX.findAll(line).toList()
        if (matches.isNotEmpty() && matches.first().range.first == 0) {
            val text = LRC_TAG_PREFIX_REGEX.replace(line, "").trim()
            if (text.isNotEmpty()) {
                for (m in matches) {
                    val mins = m.groupValues[1].toLongOrNull() ?: 0L
                    val secs = m.groupValues[2].toLongOrNull() ?: 0L
                    val fracRaw = m.groupValues[3]
                    val millis = when (fracRaw.length) {
                        0 -> 0L
                        1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                        else -> fracRaw.take(3).toLongOrNull() ?: 0L
                    }
                    synced.add(SyncedLyricLine(mins * 60_000L + secs * 1_000L + millis, text))
                }
            }
        } else if (!LRC_META_HEADER_REGEX.matches(line)) {
            plain.add(SyncedLyricLine(null, line))
        }
    }
    synced.sortBy { it.timeMs }
    return synced + plain
}

/** Curated fixtures used by `@Preview`, desktop demo mode, and Compose UI tests. */
object PreviewFixtures {
    val sampleTracks = listOf(
        TrackItem(
            id = 1L,
            title = "Midnight Tape",
            artist = "K. Rahman",
            album = "Echoes in Glass",
            durationSec = 238.0,
            formatLabel = "FLAC 96k/24b",
            replayGainDb = -5.8f,
            isFavorite = true,
            path = "/music/Echoes/01_midnight_tape.flac",
            genre = "Ambient",
            year = 2025,
            sampleRate = 96000,
            channels = 2,
            bitrate = 2840,
            fileSizeBytes = 84_200_000L,
            rating = 5,
            playCount = 14,
        ),
        TrackItem(
            id = 2L,
            title = "Rain on Cedar",
            artist = "N. Lindqvist",
            album = "Northbound",
            durationSec = 261.0,
            formatLabel = "FLAC 48k/24b",
            replayGainDb = -7.1f,
            isFavorite = false,
            path = "/music/Northbound/02_rain_on_cedar.flac",
            genre = "Electronic",
            year = 2024,
            sampleRate = 48000,
            channels = 2,
            bitrate = 1650,
            fileSizeBytes = 53_800_000L,
            rating = 4,
            playCount = 9,
        ),
        TrackItem(
            id = 3L,
            title = "Analog Harbor",
            artist = "T. Sato",
            album = "Quiet Circuits",
            durationSec = 194.0,
            formatLabel = "OPUS 192k",
            replayGainDb = -4.2f,
            isFavorite = false,
            path = "/music/QuietCircuits/03_analog_harbor.opus",
            genre = "Electronic",
            year = 2023,
            sampleRate = 48000,
            channels = 2,
            bitrate = 192,
            fileSizeBytes = 4_650_000L,
            rating = 3,
            playCount = 6,
        ),
        TrackItem(
            id = 4L,
            title = "Paper Lanterns",
            artist = "A. Morales",
            album = "Late Hours",
            durationSec = 302.0,
            formatLabel = "FLAC 44k/16b",
            replayGainDb = -6.4f,
            isFavorite = true,
            path = "/music/LateHours/04_paper_lanterns.flac",
            genre = "Ambient",
            year = 2025,
            sampleRate = 44100,
            channels = 2,
            bitrate = 920,
            fileSizeBytes = 34_700_000L,
            rating = 5,
            playCount = 11,
        ),
        TrackItem(
            id = 5L,
            title = "Blue Hour Static",
            artist = "M. Patel",
            album = "Analog Postcards",
            durationSec = 169.0,
            formatLabel = "FLAC 48k/24b",
            replayGainDb = -5.1f,
            isFavorite = false,
            path = "/music/Postcards/05_blue_hour_static.flac",
            genre = "Electronic",
            year = 2024,
            sampleRate = 48000,
            channels = 2,
            bitrate = 1420,
            fileSizeBytes = 29_900_000L,
            rating = 4,
            playCount = 4,
        ),
    )

    private val sampleLrc = """
        [00:15.00]Sodium lights across the glass
        [00:45.00]Tape hiss hums a quiet chord
        [01:20.00]Waiting for the second verse
        [01:55.00]Low horizon, steady pulse
        [02:30.00]Let the vinyl find its groove
    """.trimIndent()

    val sampleState = KanarivUiState(
        daemonRunning = true,
        currentTrack = sampleTracks.first(),
        isPlaying = true,
        positionSec = 92.0,
        durationSec = 238.0,
        lyricsRawText = sampleLrc,
        lyricsLines = parseLrcLines(sampleLrc),
        queues = listOf(
            QueueSummary(1L, "Main Queue", 5, isActive = true),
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
        watchedFolders = listOf("Music/Lossless/FLAC", "Music/Ambient"),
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
            HistoryEntryItem(1L, 1L, "Midnight Tape", "K. Rahman", sampleTracks[0].path, 238.0, 0L, 98f),
            HistoryEntryItem(2L, 2L, "Rain on Cedar", "N. Lindqvist", sampleTracks[1].path, 261.0, 0L, 74f),
        ),
        devices = listOf(
            AudioDeviceItem("auto", "System Default Audio", isDefault = true),
            AudioDeviceItem("usb-dac", "USB-C Hi-Res DAC (96kHz/24-bit)"),
        ),
        engineConfig = mapOf(
            "replayGain" to "track",
            "crossfadeMs" to "0",
            "fadeInMs" to "15",
            "fadeOutMs" to "15",
            "queueActivationPolicy" to "saved_position",
            "shuffleMode" to "upcoming",
        ),
    )
}
