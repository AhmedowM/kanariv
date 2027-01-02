package com.kanariv.shared.data

import com.kanariv.shared.ui.state.PreviewFixtures
import com.kanariv.shared.ui.state.TrackItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.sin

/**
 * Full stateful in-memory mock of Kanariv's C++23 JSON IPC engine used for:
 * - Automated Compose Desktop UI & integration tests (`:shared:desktopTest`)
 * - Offline desktop UI preview / responsiveness benchmarking when no daemon is attached.
 */
class MockKanarivTransport(
    initialTracks: List<TrackItem> = PreviewFixtures.sampleTracks,
) : KanarivTransport {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val stateMutex = Mutex()
    var running: Boolean = true

    private val tracks = initialTracks.map { it.copy() }.toMutableList()
    private val queues = mutableListOf(
        MockQueue(1L, "Main Queue", tracks.map { it.id }.toMutableList()),
        MockQueue(2L, "Late Night", tracks.take(2).map { it.id }.toMutableList()),
    )
    private var activeQueueId: Long = 1L
    private var currentTrackId: Long = tracks.firstOrNull()?.id ?: 0L
    private var stateValue: Int = 2 // Playing
    private var posSec: Double = 64.0
    private var shuffle: Boolean = false
    private var repeatValue: Int = 0
    private var volumePct: Double = 100.0
    private var muted: Boolean = false
    private var spectrumTick: Int = 0
    var previewingFile: String? = null
        private set
    private var previewPosSec: Double = 0.0
    private var previewDurSec: Double = 180.0
    private var previewPausedQueue: Boolean = false
    private var sleepMode: String = "off"
    private var sleepRemSec: Long = 0L
    private var sleepRemTracks: Int = 0
    private var sleepFinishTrack: Boolean = false

    private val playlists = mutableListOf(
        MockPlaylist(1L, "Favorites", mutableListOf(1L, 4L)),
        MockPlaylist(2L, "Reference FLAC", mutableListOf(1L, 2L, 4L)),
    )
    private var nextPlaylistId = 10L
    private var nextQueueId = 10L
    private var nextBookmarkId = 10L

    private val bookmarks = mutableListOf(
        MockBookmark(1L, 1L, 92_000L, "Warm synth break"),
        MockBookmark(2L, 2L, 130_000L, "Drum entry"),
    )
    private val lyricsMap = mutableMapOf(
        1L to "[00:15.00]Sodium lights across the glass\n[00:45.00]Tape hiss hums a quiet chord\n[01:00.00]Waiting for the second verse\n[01:30.00]Low horizon, steady pulse\n[02:00.00]Let the vinyl find its groove",
    )
    private val history = mutableListOf(
        MockHistory(1L, 1L, 98.0),
        MockHistory(2L, 2L, 74.0),
    )
    private val eqPresets = linkedMapOf(
        "Flat" to List(10) { 0.0 },
        "Studio Reference" to listOf(1.5, 2.0, 1.0, 0.0, -0.5, 0.0, 1.5, 2.5, 2.0, 1.0),
        "Warm Bass" to listOf(4.5, 3.5, 2.0, 0.5, 0.0, 0.0, 0.5, 1.0, 1.0, 0.5),
    )
    private var eqEnabled = true
    private var limiterEnabled = true
    private var preampDb = 0.0
    private var gainsDb = listOf(1.5, 2.0, 1.0, 0.0, -0.5, 0.0, 1.5, 2.5, 2.0, 1.0)
    private var balance = 0.0
    private var mono = false
    private var crossfeed = 1
    private var speed = 1.0
    private var pitchSemitones = 0.0
    private var parametricEnabled = false
    private var parametricBands = mutableListOf(
        MockParametric("low_shelf", 85.0, 0.7, 2.5, true),
        MockParametric("peaking", 3400.0, 1.8, -1.5, true),
    )
    private val config = linkedMapOf(
        "device" to "auto",
        "replayGain" to "track",
        "crossfadeMs" to "0",
        "fadeInMs" to "15",
        "fadeOutMs" to "15",
        "interTrackGapMs" to "0",
        "clearStopsPlayback" to "true",
        "playingEntryPolicy" to "finish_current",
        "queueActivationPolicy" to "saved_position",
        "shuffleMode" to "upcoming",
        "shuffleCyclePolicy" to "reshuffle",
    )
    private val exportedConfigs = mutableMapOf<String, Map<String, String>>()

    private data class MockQueue(val id: Long, val name: String, val trackIds: MutableList<Long>)
    private data class MockPlaylist(val id: Long, var name: String, val trackIds: MutableList<Long>, val smartQuery: String = "")
    private data class MockBookmark(val id: Long, val trackId: Long, val posMs: Long, val note: String)
    private data class MockHistory(val id: Long, val trackId: Long, val pct: Double)
    private data class MockParametric(val type: String, val freq: Double, val q: Double, val gain: Double, val enabled: Boolean)

    private fun activeQueue(): MockQueue = queues.firstOrNull { it.id == activeQueueId } ?: queues.first()
    private fun currentTrack(): TrackItem? = tracks.firstOrNull { it.id == currentTrackId }

    override fun isDaemonRunning(): Boolean = running

    override fun play() { stateValue = 2 }
    override fun pause() { stateValue = 3 }
    override fun stop() { stateValue = 0; posSec = 0.0 }
    override fun togglePlayPause() { stateValue = if (stateValue == 2) 3 else 2 }
    override fun seekTo(positionSec: Double) {
        val dur = currentTrack()?.durationSec ?: 300.0
        posSec = positionSec.coerceIn(0.0, dur)
    }
    override fun setShuffle(enabled: Boolean) { shuffle = enabled }
    override fun setRepeat(nativeOrdinal: Int) { repeatValue = nativeOrdinal.coerceIn(0, 2) }

    override fun next() {
        val ids = activeQueue().trackIds
        if (ids.isEmpty()) return
        val idx = ids.indexOf(currentTrackId)
        currentTrackId = ids[(idx + 1).mod(ids.size)]
        posSec = 0.0
    }

    override fun prev() {
        val ids = activeQueue().trackIds
        if (ids.isEmpty()) return
        val idx = ids.indexOf(currentTrackId)
        currentTrackId = ids[(idx - 1).mod(ids.size)]
        posSec = 0.0
    }

    override suspend fun dispatchJson(commandJson: String): String = stateMutex.withLock {
        val cmd = json.parseToJsonElement(commandJson).jsonObject
        val type = cmd["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        when (type) {
            "StatusReq" -> {
                if (stateValue == 2) {
                    val dur = currentTrack()?.durationSec ?: 240.0
                    posSec = (posSec + 0.25).let { if (it >= dur) 0.0 else it }
                }
                if (previewingFile != null) {
                    previewPosSec = (previewPosSec + 0.25).coerceAtMost(previewDurSec)
                }
                statusJson().toString()
            }
            "StatusWait" -> {
                statusJson().toString()
            }
            "Next" -> {
                next()
                statusJson().toString()
            }
            "Prev" -> {
                prev()
                statusJson().toString()
            }
            "AudioFeaturesReq" -> buildJsonObject {
                val active = stateValue == 2
                put("type", "AudioFeatures")
                put("active", active)
                put("bpm", if (active) 118.4 else 0.0)
                put("beat_confidence", if (active) 0.86 else 0.0)
                put("beat_phase", ((spectrumTick % 16) / 16.0))
                put("rms", if (active) 0.24 else 0.0)
                put("peak", if (active) 0.82 else 0.0)
                put("crest_factor", if (active) 3.42 else 0.0)
                put("centroid_hz", if (active) 1840.0 else 0.0)
                put("rolloff_hz", if (active) 6420.0 else 0.0)
                put("flatness", if (active) 0.14 else 0.0)
                put("harmonic_ratio", if (active) 0.68 else 0.5)
                put("harmonic_energy", if (active) 0.61 else 0.0)
                put("percussive_energy", if (active) 0.29 else 0.0)
                put("kick_triggered", active && (spectrumTick % 4 == 0))
                put("snare_triggered", active && (spectrumTick % 4 == 2))
                put("hat_triggered", active && (spectrumTick % 2 == 1))
                put("kick_strength", if (active && spectrumTick % 4 == 0) 0.88 else 0.12)
                put("snare_strength", if (active && spectrumTick % 4 == 2) 0.72 else 0.08)
                put("hat_strength", if (active && spectrumTick % 2 == 1) 0.58 else 0.10)
                put("overall_strength", if (active) 0.54 else 0.0)
                put("bands", buildJsonArray { repeat(6) { i -> add(JsonPrimitive(if (active) (0.35 + 0.45 * sin(spectrumTick * 0.3 + i)).coerceIn(0.05, 1.0) else 0.0)) } })
                put("envelopes", buildJsonArray { repeat(6) { i -> add(JsonPrimitive(if (active) (0.3 + 0.4 * sin(spectrumTick * 0.22 + i)).coerceIn(0.05, 1.0) else 0.0)) } })
                put("harmonic_bands", buildJsonArray { repeat(6) { i -> add(JsonPrimitive(if (active) (0.4 + 0.4 * sin(spectrumTick * 0.18 + i * 0.7)).coerceIn(0.05, 1.0) else 0.0)) } })
                put("percussive_bands", buildJsonArray { repeat(6) { i -> add(JsonPrimitive(if (active) (0.25 + 0.5 * sin(spectrumTick * 0.55 + i)).coerceIn(0.05, 1.0) else 0.0)) } })
                put("frame_index", spectrumTick.toLong())
            }.toString()
            "Preview" -> {
                val stop = cmd["stop"]?.jsonPrimitive?.booleanOrNull ?: false
                val seekSec = cmd["seek_sec"]?.jsonPrimitive?.doubleOrNull
                val file = cmd["file"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (stop) {
                    previewingFile = null
                    previewPosSec = 0.0
                    if (previewPausedQueue) {
                        previewPausedQueue = false
                        if (stateValue == 3) stateValue = 2
                    }
                    """{"type":"Empty"}"""
                } else if (seekSec != null) {
                    if (previewingFile == null) {
                        """{"type":"ErrState","message":"preview: no active preview"}"""
                    } else {
                        previewPosSec = seekSec.coerceIn(0.0, previewDurSec)
                        """{"type":"Empty"}"""
                    }
                } else if (file.isBlank()) {
                    """{"type":"ErrInvalidArg","message":"preview: missing file path"}"""
                } else {
                    if (stateValue == 2) {
                        stateValue = 3
                        previewPausedQueue = true
                    }
                    previewingFile = file
                    previewPosSec = 0.0
                    previewDurSec = tracks.firstOrNull { it.path == file }?.durationSec ?: 180.0
                    """{"type":"Empty"}"""
                }
            }
            "PlayFiles" -> {
                previewingFile = null
                val paths = (cmd["paths"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
                val save = cmd["save"]?.jsonPrimitive?.booleanOrNull ?: false
                if (paths.isEmpty()) {
                    """{"type":"ErrInvalidArg","message":"play files: missing paths"}"""
                } else {
                    val matchedIds = mutableListOf<Long>()
                    for (p in paths) {
                        val existing = tracks.firstOrNull { it.path == p }
                        if (existing != null) {
                            matchedIds.add(existing.id)
                        } else {
                            val newId = (tracks.maxOfOrNull { it.id } ?: 0L) + 1L
                            val title = p.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.').ifBlank { "Track $newId" }
                            tracks.add(TrackItem(newId, title, "External File", "Ad-hoc", 210.0, path = p))
                            matchedIds.add(newId)
                        }
                    }
                    val qid = nextQueueId++
                    val label = if (save) "Opened Files" else "temp: ${paths.first().replace('\\', '/').substringAfterLast('/')}"
                    queues.add(MockQueue(qid, label, matchedIds))
                    activeQueueId = qid
                    currentTrackId = matchedIds.first()
                    posSec = 0.0
                    stateValue = 2
                    statusJson().toString()
                }
            }
            "SeekBy" -> {
                val delta = cmd["delta"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val dur = currentTrack()?.durationSec ?: 300.0
                posSec = (posSec + delta).coerceIn(0.0, dur)
                statusJson().toString()
            }
            "AbRepeatSet" -> statusJson().toString()
            "SleepTimerSet" -> {
                val mode = cmd["mode"]?.jsonPrimitive?.contentOrNull ?: "off"
                val dur = cmd["duration_sec"]?.jsonPrimitive?.longOrNull ?: 0L
                val tracksCount = cmd["tracks_count"]?.jsonPrimitive?.intOrNull ?: 0
                val finish = cmd["finish_track"]?.jsonPrimitive?.booleanOrNull ?: false
                when {
                    mode == "duration" && dur > 0L -> {
                        sleepMode = "duration"
                        sleepRemSec = dur
                        sleepRemTracks = 0
                        sleepFinishTrack = finish
                    }
                    mode == "tracks" && tracksCount > 0 -> {
                        sleepMode = "tracks"
                        sleepRemSec = 0L
                        sleepRemTracks = tracksCount
                        sleepFinishTrack = false
                    }
                    mode == "end_of_track" -> {
                        sleepMode = "end_of_track"
                        sleepRemSec = 0L
                        sleepRemTracks = 1
                        sleepFinishTrack = false
                    }
                    else -> {
                        sleepMode = "off"
                        sleepRemSec = 0L
                        sleepRemTracks = 0
                        sleepFinishTrack = false
                    }
                }
                statusJson().toString()
            }
            "Restart" -> {
                posSec = 0.0
                stateValue = 2
                statusJson().toString()
            }
            "VolumeSet" -> {
                cmd["level"]?.jsonPrimitive?.doubleOrNull?.let { volumePct = it.coerceIn(0.0, 100.0) }
                cmd["delta"]?.jsonPrimitive?.doubleOrNull?.let { volumePct = (volumePct + it).coerceIn(0.0, 100.0) }
                cmd["mute"]?.jsonPrimitive?.booleanOrNull?.let { muted = it }
                buildJsonObject {
                    put("type", "VolumeInfo")
                    put("volume", volumePct / 100.0)
                    put("muted", muted)
                }.toString()
            }
            "SpectrumReq" -> {
                val n = cmd["bands"]?.jsonPrimitive?.intOrNull ?: 28
                spectrumTick++
                buildJsonObject {
                    put("type", "Spectrum")
                    put("active", stateValue == 2)
                    put(
                        "bands",
                        buildJsonArray {
                            for (i in 0 until n) {
                                val v = if (stateValue == 2) {
                                    val wave = 0.5 + 0.45 * sin(spectrumTick * 0.28 + i * 0.36) * sin(i * 0.14 + 0.4)
                                    (wave * 240).toInt().coerceIn(12, 255)
                                } else {
                                    0
                                }
                                add(JsonPrimitive(v))
                            }
                        },
                    )
                }.toString()
            }
            "VisualizerFrameReq" -> {
                val n = cmd["bands"]?.jsonPrimitive?.intOrNull ?: 28
                val backend = cmd["backend"]?.jsonPrimitive?.contentOrNull ?: "cava"
                val reactivity = cmd["reactivity"]?.jsonPrimitive?.contentOrNull ?: "balanced"
                spectrumTick++
                val active = stateValue == 2
                val pulse = if (active) (0.5 + 0.5 * sin(spectrumTick * 0.35)).coerceIn(0.0, 1.0) else 0.0
                buildJsonObject {
                    put("type", "VisualizerFrame")
                    put("active", active)
                    put("backend", backend)
                    put("reactivity", reactivity)
                    put("bass_energy", if (active) 0.35 + 0.35 * pulse else 0.0)
                    put("bass_punch", if (active) (pulse * pulse) else 0.0)
                    put("mid_punch", if (active) 0.25 + 0.35 * (1.0 - pulse) else 0.0)
                    put("high_energy", if (active) 0.30 + 0.25 * pulse else 0.0)
                    put("overall_energy", if (active) 0.55 else 0.0)
                    put(
                        "bands",
                        buildJsonArray {
                            for (i in 0 until n) {
                                val v = if (active) {
                                    val wave = 0.5 + 0.45 * sin(spectrumTick * 0.28 + i * 0.36) * sin(i * 0.14 + 0.4)
                                    (wave * 240).toInt().coerceIn(12, 255)
                                } else {
                                    0
                                }
                                add(JsonPrimitive(v))
                            }
                        },
                    )
                }.toString()
            }
            "WaveformGet" -> buildJsonObject {
                put("type", "WaveformData")
                put("path", currentTrack()?.path.orEmpty())
                put("peaks", buildJsonArray { PreviewFixtures.sampleState.waveformPeaks.forEach { add(JsonPrimitive((it * 255).toInt())) } })
            }.toString()
            "DspGet" -> dspJson().toString()
            "FolderPrefsSet", "FolderPrefsList" -> """{"type":"FolderPrefsResult","items":[]}"""
            "TrackResumeSet" -> """{"type":"Empty"}"""
            "LibraryDuplicates" -> """{"type":"DuplicatesResult","groups":[]}"""
            "StatsRecap" -> """{"type":"ListeningRecapResult","from_ms":0,"to_ms":0,"total_listen_ms":14400000,"total_plays":42,"unique_tracks":18,"unique_artists":7,"current_streak_days":5,"longest_streak_days":9,"peak_hour":21,"daily":[],"top_artists":[{"name":"Mock Artist","plays":12}],"top_albums":[],"top_genres":[{"name":"Electronic","plays":18}],"top_tracks":[]}"""
            "LibraryFolderTree" -> """{"type":"FolderTreeResult","parent_path":"","folders":[],"tracks":[]}"""
            "DeviceProfileList", "DeviceProfileSave", "DeviceProfileDelete" -> """{"type":"DeviceProfilesResult","profiles":[]}"""
            "TagsFromFilename", "RenameFromTags" -> """{"type":"PatternBatchResult","dry_run":true,"items":[]}"""
            "AudioExport" -> """{"type":"Empty"}"""
            "EqImportAutoEq" -> {
                val text = cmd["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val bands = mutableListOf<MockParametric>()
                var parsedPreamp = preampDb
                text.lines().forEach { raw ->
                    val line = raw.trim()
                    if (line.startsWith("Preamp:", ignoreCase = true)) {
                        line.substringAfter(":").trim().split(Regex("\\s+")).firstOrNull()
                            ?.toDoubleOrNull()?.let { parsedPreamp = it.coerceIn(-36.0, 24.0) }
                    } else if (line.startsWith("Filter", ignoreCase = true) && line.contains(":")) {
                        val parts = line.substringAfter(":").trim().split(Regex("\\s+"))
                        if (parts.size >= 4) {
                            val enabled = parts[0].equals("ON", ignoreCase = true)
                            val type = when (parts[1].uppercase()) {
                                "LSC", "LS", "LOWSHELF" -> "low_shelf"
                                "HSC", "HS", "HIGHSHELF" -> "high_shelf"
                                "LP", "LOWPASS" -> "low_pass"
                                "HP", "HIGHPASS" -> "high_pass"
                                "NO", "NOTCH" -> "notch"
                                "BP", "BANDPASS" -> "band_pass"
                                else -> "peaking"
                            }
                            var freq = 1000.0
                            var gain = 0.0
                            var q = 0.707
                            for (i in 2 until parts.size - 1) {
                                when (parts[i].uppercase()) {
                                    "FC" -> parts[i + 1].toDoubleOrNull()?.let { freq = it }
                                    "GAIN" -> parts[i + 1].toDoubleOrNull()?.let { gain = it }
                                    "Q" -> parts[i + 1].toDoubleOrNull()?.let { q = it }
                                }
                            }
                            bands.add(MockParametric(type, freq, q, gain, enabled))
                        }
                    }
                }
                if (bands.isEmpty()) {
                    """{"type":"Error","code":1,"message":"no valid AutoEQ filter lines found"}"""
                } else {
                    preampDb = parsedPreamp
                    parametricEnabled = true
                    parametricBands = bands
                    dspJson().toString()
                }
            }
            "DspSet" -> {
                eqEnabled = cmd["eq_enabled"]?.jsonPrimitive?.booleanOrNull ?: eqEnabled
                limiterEnabled = cmd["limiter_enabled"]?.jsonPrimitive?.booleanOrNull ?: limiterEnabled
                preampDb = cmd["preamp_db"]?.jsonPrimitive?.doubleOrNull ?: preampDb
                (cmd["gains_db"] as? JsonArray)?.let { arr ->
                    if (arr.size >= 10) gainsDb = List(10) { i -> arr[i].jsonPrimitive.doubleOrNull ?: 0.0 }
                }
                balance = cmd["balance"]?.jsonPrimitive?.doubleOrNull ?: balance
                mono = cmd["mono"]?.jsonPrimitive?.booleanOrNull ?: mono
                crossfeed = cmd["crossfeed_preset"]?.jsonPrimitive?.intOrNull ?: crossfeed
                speed = cmd["speed"]?.jsonPrimitive?.doubleOrNull ?: speed
                pitchSemitones = cmd["pitch_semitones"]?.jsonPrimitive?.doubleOrNull ?: pitchSemitones
                parametricEnabled = cmd["parametric_enabled"]?.jsonPrimitive?.booleanOrNull ?: parametricEnabled
                (cmd["parametric_bands"] as? JsonArray)?.let { arr ->
                    parametricBands = arr.mapNotNull { el ->
                        val o = el as? JsonObject ?: return@mapNotNull null
                        MockParametric(
                            type = o["type"]?.jsonPrimitive?.contentOrNull ?: "peaking",
                            freq = o["frequency_hz"]?.jsonPrimitive?.doubleOrNull ?: 1000.0,
                            q = o["q"]?.jsonPrimitive?.doubleOrNull ?: 1.0,
                            gain = o["gain_db"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                            enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                        )
                    }.toMutableList()
                }
                dspJson().toString()
            }
            "EqPresetList" -> eqPresetsJson().toString()
            "EqPresetSave" -> {
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val raw = cmd["bands_json"]?.jsonPrimitive?.contentOrNull ?: "[]"
                val parsed = runCatching { json.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.doubleOrNull ?: 0.0 } }.getOrDefault(List(10) { 0.0 })
                if (name.isNotBlank()) eqPresets[name] = parsed
                eqPresetsJson().toString()
            }
            "EqPresetLoad" -> {
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                eqPresets[name]?.let { gainsDb = it; eqEnabled = true }
                dspJson().toString()
            }
            "EqPresetDelete" -> {
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                eqPresets.remove(name)
                """{"type":"Empty"}"""
            }
            "QueueQueues" -> buildJsonObject {
                put("type", "Queues")
                put(
                    "queues",
                    buildJsonArray {
                        queues.forEach { q ->
                            add(
                                buildJsonObject {
                                    put("id", q.id)
                                    put("name", q.name)
                                    put("tracks", q.trackIds.size)
                                    put("active", q.id == activeQueueId)
                                    put("temp", false)
                                },
                            )
                        }
                    },
                )
            }.toString()
            "QueueList" -> {
                val qid = cmd["qid"]?.jsonPrimitive?.longOrNull
                val order = cmd["order"]?.jsonPrimitive?.contentOrNull ?: "playback"
                queueTracksJson(qid, reverseForShuffle = (order == "playback" && shuffle)).toString()
            }
            "QueueCreate" -> {
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull ?: "Queue"
                val id = nextQueueId++
                queues.add(MockQueue(id, name, mutableListOf()))
                buildJsonObject { put("type", "QueueCreated"); put("id", id); put("name", name) }.toString()
            }
            "QueueDelete" -> {
                val qid = cmd["qid"]?.jsonPrimitive?.longOrNull ?: -1L
                if (queues.size > 1) {
                    queues.removeAll { it.id == qid }
                    if (activeQueueId == qid) activeQueueId = queues.first().id
                }
                """{"type":"Empty"}"""
            }
            "QueueSwitch" -> {
                val qid = cmd["qid"]?.jsonPrimitive?.longOrNull ?: activeQueueId
                if (queues.any { it.id == qid }) activeQueueId = qid
                statusJson().toString()
            }
            "QueueJump" -> {
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: 0L
                if (tracks.any { it.id == tid }) { currentTrackId = tid; posSec = 0.0; stateValue = 2 }
                statusJson().toString()
            }
            "QueueAdd" -> {
                val q = cmd["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val targetQid = cmd["qid"]?.jsonPrimitive?.longOrNull
                val playNext = cmd["play_next"]?.jsonPrimitive?.booleanOrNull ?: false
                val targetQueue = targetQid?.let { id -> queues.firstOrNull { it.id == id } } ?: activeQueue()
                val match = tracks.firstOrNull { it.path == q || it.id.toString() == q || it.title.contains(q, true) }
                if (match != null) {
                    if (playNext && targetQueue.id == activeQueueId && targetQueue.trackIds.isNotEmpty()) {
                        val curIdx = targetQueue.trackIds.indexOf(currentTrackId).coerceAtLeast(0)
                        val insertAt = (curIdx + 1).coerceIn(0, targetQueue.trackIds.size)
                        targetQueue.trackIds.add(insertAt, match.id)
                    } else {
                        targetQueue.trackIds.add(match.id)
                    }
                }
                """{"type":"QueueAddReport","items":[]}"""
            }
            "QueueAddBatch" -> {
                val queries = (cmd["queries"] as? JsonArray).orEmpty()
                val targetQid = cmd["qid"]?.jsonPrimitive?.longOrNull
                val playNext = cmd["play_next"]?.jsonPrimitive?.booleanOrNull ?: false
                val targetQueue = targetQid?.let { id -> queues.firstOrNull { it.id == id } } ?: activeQueue()
                var insertAt = if (playNext && targetQueue.id == activeQueueId && targetQueue.trackIds.isNotEmpty()) {
                    val curIdx = targetQueue.trackIds.indexOf(currentTrackId).coerceAtLeast(0)
                    (curIdx + 1).coerceIn(0, targetQueue.trackIds.size)
                } else {
                    -1
                }
                for (el in queries) {
                    val q = el.jsonPrimitive.contentOrNull.orEmpty()
                    val match = tracks.firstOrNull { it.path == q || it.id.toString() == q || it.title.contains(q, true) }
                    if (match != null) {
                        if (insertAt >= 0) {
                            targetQueue.trackIds.add(insertAt, match.id)
                            insertAt++
                        } else {
                            targetQueue.trackIds.add(match.id)
                        }
                    }
                }
                """{"type":"QueueAddReport","items":[]}"""
            }
            "QueueRemoveBatch" -> {
                val selectors = (cmd["selectors"] as? JsonArray).orEmpty()
                val q = activeQueue()
                for (el in selectors) {
                    val spec = el.jsonPrimitive.contentOrNull.orEmpty()
                    when {
                        spec.startsWith("#pos:") -> {
                            val idx = spec.removePrefix("#pos:").toIntOrNull()
                            if (idx != null && idx in q.trackIds.indices) q.trackIds.removeAt(idx)
                        }
                        spec.startsWith("#id:") -> {
                            val tid = spec.removePrefix("#id:").toLongOrNull()
                            if (tid != null) q.trackIds.remove(tid)
                        }
                    }
                }
                """{"type":"QueueRemoveReport","items":[]}"""
            }
            "QueueRemove" -> {
                val spec = cmd["idOrIndex"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val q = activeQueue()
                when {
                    spec.startsWith("#pos:") -> {
                        val idx = spec.removePrefix("#pos:").toIntOrNull()
                        if (idx != null && idx in q.trackIds.indices) q.trackIds.removeAt(idx)
                    }
                    spec.startsWith("#id:") -> {
                        val tid = spec.removePrefix("#id:").toLongOrNull()
                        if (tid != null) q.trackIds.remove(tid)
                    }
                }
                queueTracksJson().toString()
            }
            "QueueMove" -> {
                val from = cmd["from"]?.jsonPrimitive?.intOrNull ?: -1
                val to = cmd["to"]?.jsonPrimitive?.intOrNull ?: -1
                val ids = activeQueue().trackIds
                if (from in ids.indices && to in ids.indices) {
                    val moved = ids.removeAt(from)
                    ids.add(to, moved)
                }
                queueTracksJson().toString()
            }
            "QueueClear" -> {
                activeQueue().trackIds.clear()
                queueTracksJson().toString()
            }
            "LibraryList", "LibrarySearch" -> {
                val q = cmd["query"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().lowercase()
                val sort = cmd["sort"]?.jsonPrimitive?.contentOrNull
                val order = cmd["order"]?.jsonPrimitive?.contentOrNull ?: "asc"
                var list = if (q.isEmpty()) tracks.toList() else tracks.filter {
                    it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album.lowercase().contains(q)
                }
                list = when (sort) {
                    "play_count" -> if (order == "desc") list.sortedByDescending { it.playCount } else list.sortedBy { it.playCount }
                    "last_played" -> list.sortedByDescending { it.lastPlayedEpoch }
                    "date_added" -> list.sortedByDescending { it.dateAddedEpoch }
                    else -> list.sortedBy { it.title.lowercase() }
                }
                buildJsonObject {
                    put("type", if (type == "LibrarySearch") "SearchResults" else "Tracks")
                    put("tracks", buildJsonArray { list.forEach { add(trackToJson(it)) } })
                }.toString()
            }
            "LibraryRemove" -> {
                val q = cmd["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                tracks.removeAll { it.id.toString() == q || it.path == q }
                """{"type":"Empty"}"""
            }
            "LibraryScan" -> """{"type":"ScanReport","added":0}"""
            "LibraryAnalyze" -> buildJsonObject {
                put("type", "AnalyzeReport")
                put("tracks", tracks.size)
                put("analyzed", tracks.size)
                put("skipped", 0)
                put("failed", 0)
            }.toString()
            "LibraryMaintenance" -> {
                val action = cmd["action"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val dryRun = cmd["dry_run"]?.jsonPrimitive?.booleanOrNull ?: true
                if (action == "prune" && !dryRun) {
                    """{"type":"Empty"}"""
                } else {
                    buildJsonObject {
                        put("type", "LibraryMaintenanceReport")
                        put("tracks_checked", tracks.size)
                        put("missing_tracks", buildJsonArray {})
                        put("duplicate_groups", 0)
                    }.toString()
                }
            }
            "LibraryExport", "LibraryImport", "TagSetCover" -> """{"type":"Empty"}"""
            "LibraryStats" -> {
                val sinceMs = cmd["since_ms"]?.jsonPrimitive?.longOrNull
                val scopedTracks = if (sinceMs != null && sinceMs > 0L) tracks.take(3) else tracks
                buildJsonObject {
                    put("type", "LibraryStats")
                    put("tracks", tracks.size)
                    put("queues", queues.size)
                    put("playlists", playlists.size)
                    put("total_duration_ms", tracks.sumOf { (it.durationSec * 1000).toLong() })
                    put("total_play_time_ms", scopedTracks.sumOf { (it.durationSec * 1000).toLong() * it.playCount.coerceAtLeast(1) })
                    put("top_tracks", buildJsonArray { scopedTracks.sortedByDescending { it.playCount }.take(5).forEach { add(trackToJson(it)) } })
                    put("top_artists", buildJsonArray {
                        scopedTracks.groupBy { it.artist }.entries.take(5).forEach { (k, v) ->
                            add(buildJsonObject { put("name", k); put("track_count", v.size); put("total_plays", v.sumOf { it.playCount }) })
                        }
                    })
                    put("top_albums", buildJsonArray {
                        scopedTracks.groupBy { it.album }.entries.take(5).forEach { (k, v) ->
                            add(buildJsonObject { put("name", k); put("track_count", v.size); put("total_plays", v.sumOf { it.playCount }) })
                        }
                    })
                    put("top_genres", buildJsonArray {
                        scopedTracks.groupBy { it.genre.ifBlank { "Ambient" } }.entries.take(5).forEach { (k, v) ->
                            add(buildJsonObject { put("name", k); put("track_count", v.size); put("total_plays", v.sumOf { it.playCount }) })
                        }
                    })
                }.toString()
            }
            "PlaylistList" -> buildJsonObject {
                put("type", "Playlists")
                put(
                    "playlists",
                    buildJsonArray {
                        playlists.forEach { p ->
                            add(
                                buildJsonObject {
                                    put("id", p.id)
                                    put("name", p.name)
                                    put("type", if (p.smartQuery.isBlank()) 0 else 1)
                                    put("smart_query", p.smartQuery)
                                },
                            )
                        }
                    },
                )
            }.toString()
            "PlaylistTracks" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val pl = playlists.firstOrNull { it.id == pid }
                val plTracks = pl?.trackIds?.mapNotNull { id -> tracks.firstOrNull { it.id == id } }.orEmpty()
                buildJsonObject {
                    put("type", "PlaylistData")
                    put("tracks", buildJsonArray { plTracks.forEach { add(trackToJson(it)) } })
                }.toString()
            }
            "PlaylistCreate" -> {
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull ?: "Playlist"
                val sq = cmd["smart_query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val id = nextPlaylistId++
                playlists.add(MockPlaylist(id, name, mutableListOf(), sq))
                buildJsonObject { put("type", "PlaylistCreated"); put("id", id); put("name", name) }.toString()
            }
            "PlaylistRename" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val newName = cmd["newName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                playlists.firstOrNull { it.id == pid }?.let { if (newName.isNotBlank()) it.name = newName }
                """{"type":"Empty"}"""
            }
            "PlaylistDelete" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                playlists.removeAll { it.id == pid }
                """{"type":"Empty"}"""
            }
            "PlaylistAdd" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: 0L
                playlists.firstOrNull { it.id == pid }?.let { if (tid !in it.trackIds) it.trackIds.add(tid) }
                """{"type":"Empty"}"""
            }
            "PlaylistRemove" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: 0L
                playlists.firstOrNull { it.id == pid }?.trackIds?.remove(tid)
                """{"type":"Empty"}"""
            }
            "PlaylistReorder" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val from = cmd["from"]?.jsonPrimitive?.intOrNull ?: -1
                val to = cmd["to"]?.jsonPrimitive?.intOrNull ?: -1
                val pl = playlists.firstOrNull { it.id == pid }
                if (pl != null && from in pl.trackIds.indices && to in pl.trackIds.indices) {
                    val moved = pl.trackIds.removeAt(from)
                    pl.trackIds.add(to, moved)
                }
                """{"type":"Empty"}"""
            }
            "PlaylistExport" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val fmt = cmd["format"]?.jsonPrimitive?.contentOrNull ?: "m3u"
                val pl = playlists.firstOrNull { it.id == pid }
                val plTracks = pl?.trackIds?.mapNotNull { id -> tracks.firstOrNull { it.id == id } }.orEmpty()
                buildJsonObject {
                    put("type", "PlaylistData")
                    put("format", fmt)
                    put("tracks", buildJsonArray { plTracks.forEach { add(trackToJson(it)) } })
                }.toString()
            }
            "PlaylistImport" -> {
                val path = cmd["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull
                    ?: path.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.').ifBlank { "Imported" }
                val id = nextPlaylistId++
                val matchedIds = tracks.take(2).map { it.id }.toMutableList()
                playlists.add(MockPlaylist(id, name, matchedIds))
                buildJsonObject {
                    put("type", "PlaylistImportReport")
                    put("pid", id)
                    put("name", name)
                    put("matched", matchedIds.size)
                    put("skipped", 0)
                    put("duplicates", 0)
                    put("tracks", buildJsonArray { tracks.take(2).forEach { add(trackToJson(it)) } })
                }.toString()
            }
            "PlaylistSave" -> {
                val name = cmd["name"]?.jsonPrimitive?.contentOrNull ?: "Saved Queue"
                playlists.add(MockPlaylist(nextPlaylistId++, name, activeQueue().trackIds.distinct().toMutableList()))
                """{"type":"Empty"}"""
            }
            "PlaylistLoad" -> {
                val pid = cmd["pid"]?.jsonPrimitive?.longOrNull ?: -1L
                val pl = playlists.firstOrNull { it.id == pid }
                if (pl != null) {
                    activeQueue().trackIds.clear()
                    activeQueue().trackIds.addAll(pl.trackIds)
                    pl.trackIds.firstOrNull()?.let { currentTrackId = it; posSec = 0.0; stateValue = 2 }
                }
                buildJsonObject { put("type", "PlaylistLoaded"); put("queue_id", activeQueueId) }.toString()
            }
            "TrackRate" -> {
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: 0L
                val r = cmd["rating"]?.jsonPrimitive?.intOrNull ?: 0
                val idx = tracks.indexOfFirst { it.id == tid }
                if (idx >= 0) tracks[idx] = tracks[idx].copy(rating = r)
                """{"type":"Empty"}"""
            }
            "TagGet" -> {
                val tid = cmd["id"]?.jsonPrimitive?.longOrNull
                val path = cmd["path"]?.jsonPrimitive?.contentOrNull
                val t = tracks.firstOrNull { (tid != null && it.id == tid) || (!path.isNullOrBlank() && it.path == path) } ?: currentTrack()
                if (t == null) """{"type":"ErrNotFound","message":"not found"}"""
                else buildJsonObject { put("type", "SingleTrack"); put("track", trackToJson(t)) }.toString()
            }
            "TagEdit" -> {
                val tid = cmd["id"]?.jsonPrimitive?.longOrNull ?: 0L
                val field = cmd["field"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val value = cmd["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                applyTagEdit(tid, field, value)
                """{"type":"Empty"}"""
            }
            "TagBatchEdit" -> {
                val dryRun = cmd["dry_run"]?.jsonPrimitive?.booleanOrNull ?: false
                val entries = (cmd["entries"] as? JsonArray).orEmpty()
                var succeeded = 0
                var failed = 0
                for (el in entries) {
                    val o = el as? JsonObject ?: continue
                    val tid = o["id"]?.jsonPrimitive?.longOrNull ?: 0L
                    val field = o["field"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val value = o["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val exists = tracks.any { it.id == tid }
                    if (exists && field.isNotBlank()) {
                        if (!dryRun) applyTagEdit(tid, field, value)
                        succeeded++
                    } else {
                        failed++
                    }
                }
                buildJsonObject {
                    put("type", "TagBatchEditResult")
                    put("succeeded", succeeded)
                    put("failed", failed)
                    put("results", buildJsonArray {})
                }.toString()
            }
            "Info" -> {
                val t = currentTrack()
                if (t == null) """{"type":"ErrNotFound","message":"no track"}"""
                else buildJsonObject {
                    put("type", "TrackInfo")
                    put("track", trackToJson(t))
                    put("play_count", t.playCount)
                    put("last_played", t.lastPlayedEpoch)
                }.toString()
            }
            "HistoryList" -> buildJsonObject {
                put("type", "History")
                put(
                    "entries",
                    buildJsonArray {
                        history.forEach { h ->
                            val t = tracks.firstOrNull { it.id == h.trackId }
                            add(
                                buildJsonObject {
                                    put("id", h.id)
                                    put("track_id", h.trackId)
                                    put("title", t?.title ?: "Track #${h.trackId}")
                                    put("artist", t?.artist ?: "Unknown")
                                    put("path", t?.path.orEmpty())
                                    put("duration", t?.durationSec ?: 0.0)
                                    put("started_at", 0L)
                                    put("completion_pct", h.pct)
                                },
                            )
                        }
                    },
                )
            }.toString()
            "HistoryClear" -> { history.clear(); """{"type":"Empty"}""" }
            "BookmarkList" -> {
                val filterTid = cmd["track_id"]?.jsonPrimitive?.longOrNull
                val list = if (filterTid != null) bookmarks.filter { it.trackId == filterTid } else bookmarks
                buildJsonObject {
                    put("type", "Bookmarks")
                    put(
                        "entries",
                        buildJsonArray {
                            list.forEach { b ->
                                add(
                                    buildJsonObject {
                                        put("id", b.id)
                                        put("track_id", b.trackId)
                                        put("position_ms", b.posMs)
                                        put("note", b.note)
                                    },
                                )
                            }
                        },
                    )
                }.toString()
            }
            "BookmarkAdd" -> {
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: currentTrackId
                val posMs = cmd["position_ms"]?.jsonPrimitive?.longOrNull ?: 0L
                val note = cmd["note"]?.jsonPrimitive?.contentOrNull.orEmpty()
                bookmarks.add(MockBookmark(nextBookmarkId++, tid, posMs, note))
                """{"type":"Empty"}"""
            }
            "BookmarkRemove" -> {
                val id = cmd["id"]?.jsonPrimitive?.longOrNull ?: -1L
                bookmarks.removeAll { it.id == id }
                """{"type":"Empty"}"""
            }
            "BookmarkGoto" -> {
                val id = cmd["id"]?.jsonPrimitive?.longOrNull ?: -1L
                bookmarks.firstOrNull { it.id == id }?.let {
                    currentTrackId = it.trackId
                    posSec = it.posMs / 1000.0
                    stateValue = 2
                }
                statusJson().toString()
            }
            "LyricsGet" -> {
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: currentTrackId
                val text = lyricsMap[tid].orEmpty()
                buildJsonObject {
                    put("type", "Lyrics")
                    put("track_id", tid)
                    put("lrc_text", text)
                    put("is_synced", text.contains("["))
                    put("source", "local")
                }.toString()
            }
            "LyricsSet" -> {
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: currentTrackId
                val text = cmd["lrc_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (text.isNotBlank()) lyricsMap[tid] = text
                """{"type":"Empty"}"""
            }
            "LyricsRemove" -> {
                val tid = cmd["track_id"]?.jsonPrimitive?.longOrNull ?: currentTrackId
                lyricsMap.remove(tid)
                """{"type":"Empty"}"""
            }
            "DeviceList" -> buildJsonObject {
                put("type", "Devices")
                put(
                    "devices",
                    buildJsonArray {
                        add(buildJsonObject { put("id", "auto"); put("name", "System Default Audio"); put("isDefault", true) })
                        add(buildJsonObject { put("id", "dac-1"); put("name", "USB-C Hi-Res DAC (96kHz)"); put("isDefault", false) })
                    },
                )
            }.toString()
            "DeviceSet" -> {
                config["device"] = cmd["id"]?.jsonPrimitive?.contentOrNull ?: "auto"
                """{"type":"Empty"}"""
            }
            "DeviceTest" -> """{"type":"Empty"}"""
            "ConfigList" -> buildJsonObject {
                put("type", "ConfigValues")
                put(
                    "values",
                    buildJsonArray {
                        config.forEach { (k, v) -> add(buildJsonObject { put("key", k); put("value", v) }) }
                    },
                )
            }.toString()
            "ConfigGet" -> {
                val k = cmd["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val v = config[k]
                if (v == null) """{"type":"ErrNotFound","message":"key not found"}"""
                else buildJsonObject { put("type", "ConfigValue"); put("key", k); put("value", v) }.toString()
            }
            "ConfigSet" -> {
                val k = cmd["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val v = cmd["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (k.isNotBlank()) config[k] = v
                buildJsonObject { put("type", "ConfigValue"); put("key", k); put("value", v) }.toString()
            }
            "ConfigExport" -> {
                val path = cmd["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (path.isBlank()) """{"type":"ErrInvalidArg","message":"missing path"}"""
                else {
                    exportedConfigs[path] = config.toMap()
                    """{"type":"Empty"}"""
                }
            }
            "ConfigImport" -> {
                val path = cmd["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val saved = exportedConfigs[path]
                if (saved != null) {
                    config.clear()
                    config.putAll(saved)
                }
                """{"type":"Empty"}"""
            }
            "ConfigReset" -> {
                val key = cmd["key"]?.jsonPrimitive?.contentOrNull
                if (key.isNullOrBlank()) {
                    config.clear()
                    config.putAll(
                        mapOf(
                            "device" to "auto",
                            "replayGain" to "off",
                            "crossfadeMs" to "0",
                            "fadeInMs" to "0",
                            "fadeOutMs" to "0",
                            "interTrackGapMs" to "0",
                            "clearStopsPlayback" to "true",
                            "playingEntryPolicy" to "finish_current",
                            "queueActivationPolicy" to "saved_position",
                            "shuffleMode" to "upcoming",
                            "shuffleCyclePolicy" to "reshuffle",
                        ),
                    )
                } else {
                    config.remove(key)
                }
                """{"type":"Empty"}"""
            }
            "BuildInfoReq" -> buildJsonObject {
                put("type", "BuildInfo")
                put("json", """{"version":"3.3.0","engine":"C++23","dsp":true,"cava":true,"mode":"desktop-mock"}""")
            }.toString()
            else -> """{"type":"Empty"}"""
        }
    }

    private fun statusJson(): JsonObject {
        val t = currentTrack()
        val ids = activeQueue().trackIds
        return buildJsonObject {
            put("type", "Status")
            put("state_value", stateValue)
            put("state", if (stateValue == 2) "Playing" else if (stateValue == 3) "Paused" else "Stopped")
            put("pos", posSec)
            put("dur", t?.durationSec ?: 0.0)
            put("vol", volumePct / 100.0)
            put("muted", muted)
            put("shuffle", shuffle)
            put("repeat_value", repeatValue)
            put("track_id", t?.id ?: 0L)
            put("title", t?.title.orEmpty())
            put("artist", t?.artist.orEmpty())
            put("path", t?.path.orEmpty())
            put("q_size", ids.size)
            put("q_idx", ids.indexOf(currentTrackId).coerceAtLeast(0))
            if (previewingFile != null) {
                put("preview_active", true)
                put("preview_pos", previewPosSec)
                put("preview_dur", previewDurSec)
                put("preview_file", previewingFile)
            }
            if (sleepMode != "off") {
                put("sleep_mode", sleepMode)
                put("sleep_rem_sec", sleepRemSec)
                if (sleepRemTracks > 0) put("sleep_rem_tracks", sleepRemTracks)
                if (sleepFinishTrack) put("sleep_finish_track", true)
            }
        }
    }

    private fun applyTagEdit(tid: Long, field: String, value: String) {
        val idx = tracks.indexOfFirst { it.id == tid }
        if (idx < 0) return
        val cur = tracks[idx]
        tracks[idx] = when (field) {
            "title" -> cur.copy(title = value)
            "artist" -> cur.copy(artist = value)
            "album" -> cur.copy(album = value)
            "album_artist" -> cur.copy(albumArtist = value)
            "genre" -> cur.copy(genre = value)
            "year" -> cur.copy(year = value.toIntOrNull() ?: cur.year)
            "track_number" -> cur.copy(trackNum = value.toIntOrNull() ?: cur.trackNum)
            "disc_number" -> cur.copy(discNum = value.toIntOrNull() ?: cur.discNum)
            else -> cur
        }
    }

    private fun queueTracksJson(qid: Long? = null, reverseForShuffle: Boolean = false): JsonObject {
        val target = if (qid != null) queues.firstOrNull { it.id == qid } ?: activeQueue() else activeQueue()
        val orderedIds = if (reverseForShuffle && target.trackIds.size > 1) target.trackIds.reversed() else target.trackIds
        val list = orderedIds.mapNotNull { id -> tracks.firstOrNull { it.id == id } }
        return buildJsonObject {
            put("type", "QueueTracks")
            put("tracks", buildJsonArray { list.forEach { add(trackToJson(it)) } })
        }
    }

    private fun dspJson(): JsonObject = buildJsonObject {
        put("type", "DspSettings")
        put("eq_enabled", eqEnabled)
        put("limiter_enabled", limiterEnabled)
        put("preamp_db", preampDb)
        put("gains_db", buildJsonArray { gainsDb.forEach { add(JsonPrimitive(it)) } })
        put("balance", balance)
        put("mono", mono)
        put("crossfeed_preset", crossfeed)
        put("speed", speed)
        put("pitch_semitones", pitchSemitones)
        put("parametric_enabled", parametricEnabled)
        put(
            "parametric_bands",
            buildJsonArray {
                parametricBands.forEach { b ->
                    add(
                        buildJsonObject {
                            put("type", b.type)
                            put("frequency_hz", b.freq)
                            put("q", b.q)
                            put("gain_db", b.gain)
                            put("enabled", b.enabled)
                        },
                    )
                }
            },
        )
    }

    private fun eqPresetsJson(): JsonObject = buildJsonObject {
        put("type", "EqPresets")
        put(
            "presets",
            buildJsonArray {
                eqPresets.entries.forEachIndexed { i, (name, gains) ->
                    add(
                        buildJsonObject {
                            put("id", i + 1)
                            put("name", name)
                            put("bands_json", buildJsonArray { gains.forEach { add(JsonPrimitive(it)) } }.toString())
                        },
                    )
                }
            },
        )
    }

    private fun trackToJson(t: TrackItem): JsonObject = buildJsonObject {
        put("id", t.id)
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("album_artist", t.albumArtist)
        put("genre", t.genre)
        put("year", t.year)
        put("track_num", t.trackNum)
        put("disc_num", t.discNum)
        put("duration", t.durationSec)
        put("path", t.path)
        put("sample_rate", t.sampleRate)
        put("channels", t.channels)
        put("bitrate", t.bitrate)
        put("size", t.fileSizeBytes)
        put("rating", t.rating)
        put("play_count", t.playCount)
        put("last_played", t.lastPlayedEpoch)
        put("date_added", t.dateAddedEpoch)
        t.replayGainDb?.let { put("replay_gain_track", it.toDouble()) }
        t.replayGainAlbumDb?.let { put("replay_gain_album", it.toDouble()) }
    }
}
