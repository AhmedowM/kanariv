package com.kanariv.shared.data

import com.kanariv.shared.ui.state.AudioDeviceItem
import com.kanariv.shared.ui.state.AudioFeaturesSnapshot
import com.kanariv.shared.ui.state.BookmarkItem
import com.kanariv.shared.ui.state.CrossfeedPreset
import com.kanariv.shared.ui.state.DspState
import com.kanariv.shared.ui.state.HistoryEntryItem
import com.kanariv.shared.ui.state.LibraryStatsState
import com.kanariv.shared.ui.state.ParametricBand
import com.kanariv.shared.ui.state.PlaylistItem
import com.kanariv.shared.ui.state.QueueSummary
import com.kanariv.shared.ui.state.StatRankItem
import com.kanariv.shared.ui.state.SyncedLyricLine
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.parseLrcLines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Typed snapshot returned by `StatusReq`.
 */
data class StatusReply(
    val stateValue: Int,
    val stateName: String,
    val posSec: Double,
    val durSec: Double,
    val volPct: Double,
    val muted: Boolean,
    val shuffle: Boolean,
    val repeatValue: Int,
    val trackId: Long,
    val title: String,
    val artist: String,
    val path: String,
    val qSize: Int,
    val qIdx: Int,
    val previewActive: Boolean = false,
    val previewPosSec: Double = 0.0,
    val previewDurSec: Double = 0.0,
    val previewFile: String = "",
    val abPointA: Double? = null,
    val abPointB: Double? = null,
    val sleepTimerMode: String = "off",
    val sleepTimerRemainingSec: Long = 0L,
    val sleepTimerRemainingTracks: Int = 0,
    val sleepTimerFinishTrack: Boolean = false,
    val prevTrackId: Long = 0L,
    val prevTitle: String = "",
    val prevArtist: String = "",
    val prevAlbum: String = "",
    val prevPath: String = "",
    val prevDurSec: Double = 0.0,
    val nextTrackId: Long = 0L,
    val nextTitle: String = "",
    val nextArtist: String = "",
    val nextAlbum: String = "",
    val nextPath: String = "",
    val nextDurSec: Double = 0.0,
)

data class LyricsPayload(
    val rawText: String,
    val lines: List<SyncedLyricLine>,
    val isSynced: Boolean,
    val source: String,
)

data class BatchTagEditEntry(
    val trackId: Long,
    val field: String,
    val value: String,
)

data class BatchTagEditSummary(
    val succeeded: Int,
    val failed: Int,
)

data class PlaylistImportSummary(
    val pid: Long,
    val name: String,
    val matched: Int,
    val skipped: Int,
    val duplicates: Int,
)

/**
 * Multiplatform coroutine repository speaking Kanariv's verified C++23 JSON IPC protocol
 * over any [KanarivTransport] (Android JNI, Desktop Named Pipe, or Mock test engine).
 *
 * Every request and reply shape matches:
 * - `src/ipc/command_json.cpp`
 * - `src/ipc/result_json.cpp`
 * - `src/utils/record_json.cpp`
 * - `src/service/dispatch_*.cpp`
 */
class KanarivRepository(val transport: KanarivTransport) {

    companion object {
        private const val TAG = "KanarivRepo"
        const val FAVORITES_PLAYLIST_NAME = "Favorites"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun crossfeedFromOrdinal(ordinal: Int): CrossfeedPreset =
            CrossfeedPreset.entries.getOrElse(ordinal) { CrossfeedPreset.OFF }
    }

    private fun JsonObject.str(key: String, default: String = ""): String =
        (this[key] as? JsonPrimitive)?.contentOrNull ?: default

    private fun JsonObject.int(key: String, default: Int = 0): Int =
        (this[key] as? JsonPrimitive)?.intOrNull ?: default

    private fun JsonObject.long(key: String, default: Long = 0L): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: default

    private fun JsonObject.dbl(key: String, default: Double = 0.0): Double =
        (this[key] as? JsonPrimitive)?.doubleOrNull ?: default

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun isOk(res: JsonObject?, vararg acceptedTypes: String): Boolean {
        if (res == null) return false
        val t = res.str("type")
        if (t.startsWith("Err", ignoreCase = true) || res.str("code").isNotBlank() && t.isEmpty()) {
            return false
        }
        if (t == "Empty" || t == "Ok" || res.bool("ok", false)) return true
        return acceptedTypes.any { it == t }
    }

    private suspend fun dispatch(payload: JsonObject): JsonObject? = withContext(Dispatchers.Default) {
        if (!transport.isDaemonRunning()) return@withContext null
        try {
            val raw = transport.dispatchJson(payload.toString())
            if (raw.isNullOrBlank()) return@withContext null
            val obj = json.parseToJsonElement(raw).jsonObject
            val type = obj.str("type")
            if (type.startsWith("Err", ignoreCase = true)) {
                transport.logWarning(TAG, "${payload.str("type")} -> $type: ${obj.str("message", obj.str("error", raw))}")
            }
            obj
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            transport.logWarning(TAG, "${payload.str("type")} dispatch failed: ${err.message}")
            null
        }
    }

    // ---- Status, Spectrum, Waveform, AudioFeatures, Preview, PlayFiles ---

    private fun parseStatusReply(res: JsonObject): StatusReply? {
        if (res.str("type") != "Status") return null
        val rawVol = res.dbl("vol", 1.0)
        val normalizedVolPct = if (rawVol <= 1.0001) rawVol * 100.0 else rawVol
        return StatusReply(
            stateValue = res.int("state_value", 0),
            stateName = res.str("state", ""),
            posSec = res.dbl("pos", 0.0).coerceAtLeast(0.0),
            durSec = res.dbl("dur", 0.0).coerceAtLeast(0.0),
            volPct = normalizedVolPct.coerceIn(0.0, 100.0),
            muted = res.bool("muted", false),
            shuffle = res.bool("shuffle", false),
            repeatValue = res.int("repeat_value", 0),
            trackId = res.long("track_id", 0L),
            title = res.str("title", ""),
            artist = res.str("artist", ""),
            path = res.str("path", ""),
            qSize = res.int("q_size", 0),
            qIdx = res.int("q_idx", 0),
            previewActive = res.bool("preview_active", false),
            previewPosSec = res.dbl("preview_pos", 0.0).coerceAtLeast(0.0),
            previewDurSec = res.dbl("preview_dur", 0.0).coerceAtLeast(0.0),
            previewFile = res.str("preview_file", ""),
            abPointA = (res["ab_a"] as? JsonPrimitive)?.doubleOrNull,
            abPointB = (res["ab_b"] as? JsonPrimitive)?.doubleOrNull,
            sleepTimerMode = res.str("sleep_mode", "off"),
            sleepTimerRemainingSec = res.long("sleep_rem_sec", 0L).coerceAtLeast(0L),
            sleepTimerRemainingTracks = res.int("sleep_rem_tracks", 0).coerceAtLeast(0),
            sleepTimerFinishTrack = res.bool("sleep_finish_track", false),
            prevTrackId = res.long("prev_track_id", 0L),
            prevTitle = res.str("prev_title", ""),
            prevArtist = res.str("prev_artist", ""),
            prevAlbum = res.str("prev_album", ""),
            prevPath = res.str("prev_path", ""),
            prevDurSec = res.dbl("prev_dur", 0.0).coerceAtLeast(0.0),
            nextTrackId = res.long("next_track_id", 0L),
            nextTitle = res.str("next_title", ""),
            nextArtist = res.str("next_artist", ""),
            nextAlbum = res.str("next_album", ""),
            nextPath = res.str("next_path", ""),
            nextDurSec = res.dbl("next_dur", 0.0).coerceAtLeast(0.0),
        )
    }

    suspend fun getStatus(): StatusReply? {
        val res = dispatch(buildJsonObject { put("type", "StatusReq") }) ?: return null
        return parseStatusReply(res)
    }

    /** Advances to the next track via IPC and returns the authoritative post-change [StatusReply]. */
    suspend fun nextTrack(): StatusReply? {
        val res = dispatch(buildJsonObject { put("type", "Next") }) ?: return null
        return parseStatusReply(res)
    }

    /** Steps to the previous track via IPC and returns the authoritative post-change [StatusReply]. */
    suspend fun prevTrack(): StatusReply? {
        val res = dispatch(buildJsonObject { put("type", "Prev") }) ?: return null
        return parseStatusReply(res)
    }

    /**
     * Long-polls the daemon via `StatusWait` until playback state changes or [timeoutMs] elapses.
     * Both `Service::Impl::dispatch` and `android/jni_bridge.cpp` run this outside their command
     * locks so interactive transport commands remain immediately responsive.
     */
    suspend fun waitStatus(timeoutMs: Int = 2500): StatusReply? {
        val res = dispatch(
            buildJsonObject {
                put("type", "StatusWait")
                put("timeout_ms", timeoutMs.coerceIn(100, 30_000))
                put("subscribe", false)
            },
        ) ?: return null
        return parseStatusReply(res)
    }

    suspend fun getAudioFeatures(): AudioFeaturesSnapshot? {
        val res = dispatch(buildJsonObject { put("type", "AudioFeaturesReq") }) ?: return null
        if (res.str("type") != "AudioFeatures") return null
        fun floatList(key: String): List<Float> =
            res.arr(key)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toFloat()?.coerceIn(0f, 1f) }.orEmpty()
        return AudioFeaturesSnapshot(
            active = res.bool("active", false),
            bpm = res.dbl("bpm", 0.0).toFloat(),
            beatConfidence = res.dbl("beat_confidence", 0.0).toFloat().coerceIn(0f, 1f),
            beatPhase = res.dbl("beat_phase", 0.0).toFloat(),
            rms = res.dbl("rms", 0.0).toFloat(),
            peak = res.dbl("peak", 0.0).toFloat(),
            crestFactor = res.dbl("crest_factor", 0.0).toFloat(),
            centroidHz = res.dbl("centroid_hz", 0.0).toFloat(),
            rolloffHz = res.dbl("rolloff_hz", 0.0).toFloat(),
            flatness = res.dbl("flatness", 0.0).toFloat().coerceIn(0f, 1f),
            harmonicRatio = res.dbl("harmonic_ratio", 0.5).toFloat().coerceIn(0f, 1f),
            harmonicEnergy = res.dbl("harmonic_energy", 0.0).toFloat(),
            percussiveEnergy = res.dbl("percussive_energy", 0.0).toFloat(),
            kickTriggered = res.bool("kick_triggered", false),
            snareTriggered = res.bool("snare_triggered", false),
            hatTriggered = res.bool("hat_triggered", false),
            kickStrength = res.dbl("kick_strength", 0.0).toFloat().coerceIn(0f, 1f),
            snareStrength = res.dbl("snare_strength", 0.0).toFloat().coerceIn(0f, 1f),
            hatStrength = res.dbl("hat_strength", 0.0).toFloat().coerceIn(0f, 1f),
            overallStrength = res.dbl("overall_strength", 0.0).toFloat().coerceIn(0f, 1f),
            bands = floatList("bands"),
            envelopes = floatList("envelopes"),
            harmonicBands = floatList("harmonic_bands"),
            percussiveBands = floatList("percussive_bands"),
        )
    }

    /** Starts a non-blocking quick audition of [filePath] without altering queues. */
    suspend fun previewTrack(filePath: String): Boolean {
        if (filePath.isBlank()) return false
        return isOk(
            dispatch(
                buildJsonObject {
                    put("type", "Preview")
                    put("file", filePath)
                    put("stop", false)
                },
            ),
        )
    }

    /** Stops any active non-blocking audio preview (and auto-resumes ducked queue). */
    suspend fun stopPreview(): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "Preview")
                    put("file", "")
                    put("stop", true)
                },
            ),
        )

    /** Seeks the active non-blocking preview clip to [seconds]. */
    suspend fun seekPreview(seconds: Double): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "Preview")
                    put("file", "")
                    put("stop", false)
                    put("seek_sec", seconds.coerceAtLeast(0.0))
                },
            ),
        )

    /** Embeds [imagePath] as front-cover art on [trackId] (or clears it when [imagePath] is blank). */
    suspend fun setTrackCover(trackId: Long, imagePath: String): Boolean {
        if (trackId == 0L) return false
        return isOk(
            dispatch(
                buildJsonObject {
                    put("type", "TagSetCover")
                    put("id", trackId)
                    put("image_path", imagePath)
                },
            ),
        )
    }

    /** Exports the full library catalog to a JSON file at [path]. */
    suspend fun exportLibrary(path: String): Boolean {
        if (path.isBlank()) return false
        return isOk(
            dispatch(
                buildJsonObject {
                    put("type", "LibraryExport")
                    put("path", path)
                },
            ),
        )
    }

    /** Imports library catalog data from a JSON file at [path]. */
    suspend fun importLibrary(path: String): Boolean {
        if (path.isBlank()) return false
        return isOk(
            dispatch(
                buildJsonObject {
                    put("type", "LibraryImport")
                    put("path", path)
                },
            ),
        )
    }

    /** Plays ad-hoc local audio files in a temporary (or saved) queue via `PlayFiles`. */
    suspend fun playFiles(paths: List<String>, save: Boolean = false): Boolean {
        val clean = paths.filter { it.isNotBlank() }
        if (clean.isEmpty()) return false
        return isOk(
            dispatch(
                buildJsonObject {
                    put("type", "PlayFiles")
                    put("paths", buildJsonArray { clean.forEach { add(JsonPrimitive(it)) } })
                    put("save", save)
                },
            ),
            "Status",
        )
    }

    suspend fun getSpectrum(bars: Int = 28): FloatArray? {
        val res = dispatch(
            buildJsonObject {
                put("type", "SpectrumReq")
                put("bands", bars)
                put("backend", "cava")
            },
        ) ?: return null
        if (res.str("type") != "Spectrum") return null
        val arr = res.arr("bands") ?: return null
        if (arr.isEmpty()) return null
        return FloatArray(arr.size) { i ->
            (((arr[i] as? JsonPrimitive)?.intOrNull ?: 0) / 255f).coerceIn(0f, 1f)
        }
    }

    /**
     * Fetches a synchronized spectrum + raw-PCM reactivity frame via `VisualizerFrameReq`,
     * falling back gracefully to [getSpectrum] if connected to an older daemon.
     */
    suspend fun getVisualizerFrame(
        bars: Int = 28,
        backend: String = "cava",
        reactivity: String = "balanced",
    ): Pair<FloatArray, VisualizerSignalsSnapshot?>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "VisualizerFrameReq")
                put("bands", bars)
                put("backend", backend)
                put("reactivity", reactivity)
            },
        )
        if (res != null && res.str("type") == "VisualizerFrame") {
            val arr = res.arr("bands")
            if (arr != null && arr.isNotEmpty()) {
                val bands = FloatArray(arr.size) { i ->
                    (((arr[i] as? JsonPrimitive)?.intOrNull ?: 0) / 255f).coerceIn(0f, 1f)
                }
                val signals = VisualizerSignalsSnapshot(
                    bassEnergy = res.dbl("bass_energy").toFloat().coerceIn(0f, 1f),
                    bassPunch = res.dbl("bass_punch").toFloat().coerceIn(0f, 1f),
                    midPunch = res.dbl("mid_punch").toFloat().coerceIn(0f, 1f),
                    highEnergy = res.dbl("high_energy").toFloat().coerceIn(0f, 1f),
                    overallEnergy = res.dbl("overall_energy").toFloat().coerceIn(0f, 1f),
                )
                return bands to signals
            }
        }
        val fallback = getSpectrum(bars) ?: return null
        return fallback to null
    }

    suspend fun getWaveform(path: String? = null, buckets: Int = 48): List<Float>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "WaveformGet")
                put("buckets", buckets)
                if (!path.isNullOrBlank()) put("path", path)
            },
        ) ?: return null
        if (res.str("type") != "WaveformData") return null
        val arr = res.arr("peaks") ?: return null
        if (arr.isEmpty()) return null
        return List(arr.size) { i ->
            (((arr[i] as? JsonPrimitive)?.intOrNull ?: 0) / 255f).coerceIn(0f, 1f)
        }
    }

    suspend fun seekBy(deltaSec: Double): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "SeekBy"); put("delta", deltaSec) }), "Status")

    suspend fun setAbRepeat(
        pointA: Double? = null,
        pointB: Double? = null,
        clear: Boolean = false,
    ): Boolean = isOk(
        dispatch(
            buildJsonObject {
                put("type", "AbRepeatSet")
                if (clear) put("clear", true)
                if (pointA != null) put("point_a", pointA)
                if (pointB != null) put("point_b", pointB)
            },
        ),
        "Status",
    )

    suspend fun setSleepTimer(
        mode: String,
        durationSec: Long = 0L,
        tracksCount: Int = 0,
        finishTrack: Boolean = false,
        fadeOutSec: Int = -1,
    ): Boolean = isOk(
        dispatch(
            buildJsonObject {
                put("type", "SleepTimerSet")
                put("mode", mode)
                if (durationSec > 0L) put("duration_sec", durationSec)
                if (tracksCount > 0) put("tracks_count", tracksCount)
                if (finishTrack) put("finish_track", true)
                if (fadeOutSec >= 0) put("fade_out_sec", fadeOutSec)
            },
        ),
        "Status",
    )

    suspend fun restartTrack(): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "Restart") }), "Status")

    suspend fun setVolume(levelPct: Float? = null, mute: Boolean? = null): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "VolumeSet")
                    if (levelPct != null) put("level", levelPct.coerceIn(0f, 100f).toDouble())
                    if (mute != null) put("mute", mute)
                },
            ),
            "VolumeInfo",
            "Status",
        )

    // ---- DSP & EQ --------------------------------------------------------

    suspend fun getDsp(): DspState? {
        val res = dispatch(buildJsonObject { put("type", "DspGet") }) ?: return null
        if (res.str("type") != "DspSettings") return null
        return parseDspObject(res)
    }

    suspend fun setDsp(dsp: DspState): DspState? {
        val cmd = buildJsonObject {
            put("type", "DspSet")
            put("eq_enabled", dsp.eqEnabled)
            put("limiter_enabled", dsp.limiterEnabled)
            put("preamp_db", dsp.preampDb.toDouble())
            put("gains_db", buildJsonArray { dsp.graphicBandsDb.forEach { add(JsonPrimitive(it.toDouble())) } })
            put("balance", dsp.balance.toDouble())
            put("mono", dsp.mono)
            put("crossfeed_preset", dsp.crossfeed.ordinal)
            put("speed", dsp.speed.toDouble())
            put("pitch_semitones", dsp.pitchSemitones.toDouble())
            put("parametric_enabled", dsp.parametricEnabled)
            put(
                "parametric_bands",
                buildJsonArray {
                    dsp.parametricBands.forEach { b ->
                        add(
                            buildJsonObject {
                                put("type", b.type)
                                put("frequency_hz", b.freqHz.toDouble())
                                put("q", b.q.toDouble())
                                put("gain_db", b.gainDb.toDouble())
                                put("enabled", b.enabled)
                            },
                        )
                    }
                },
            )
        }
        val res = dispatch(cmd) ?: return null
        return if (res.str("type") == "DspSettings") parseDspObject(res) else null
    }

    private fun parseDspObject(res: JsonObject): DspState {
        val gainsArr = res.arr("gains_db")
        val gains = if (gainsArr != null && gainsArr.size >= 10) {
            List(10) { i -> ((gainsArr[i] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toFloat() }
        } else {
            List(10) { 0f }
        }
        val pArr = res.arr("parametric_bands")
        val pBands = buildList {
            if (pArr != null) {
                pArr.forEachIndexed { i, elem ->
                    val o = elem as? JsonObject ?: return@forEachIndexed
                    add(
                        ParametricBand(
                            index = i,
                            type = o.str("type", "peaking"),
                            freqHz = o.dbl("frequency_hz", 1000.0).toFloat(),
                            gainDb = o.dbl("gain_db", 0.0).toFloat(),
                            q = o.dbl("q", 0.707).toFloat(),
                            enabled = o.bool("enabled", true),
                        ),
                    )
                }
            }
        }
        return DspState(
            eqEnabled = res.bool("eq_enabled", false),
            limiterEnabled = res.bool("limiter_enabled", true),
            preampDb = res.dbl("preamp_db", 0.0).toFloat(),
            graphicBandsDb = gains,
            balance = res.dbl("balance", 0.0).toFloat(),
            mono = res.bool("mono", false),
            crossfeed = crossfeedFromOrdinal(res.int("crossfeed_preset", 0)),
            speed = res.dbl("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            pitchSemitones = res.dbl("pitch_semitones", 0.0).toFloat().coerceIn(-12.0f, 12.0f),
            parametricEnabled = res.bool("parametric_enabled", false),
            parametricBands = pBands,
        )
    }

    suspend fun listEqPresets(): List<String>? {
        val res = dispatch(buildJsonObject { put("type", "EqPresetList") }) ?: return null
        if (res.str("type") != "EqPresets") return null
        return parseEqPresetNames(res)
    }

    suspend fun saveEqPreset(name: String, bandsDb: List<Float>): List<String>? {
        val bandsJson = buildJsonArray { bandsDb.forEach { add(JsonPrimitive(it.toDouble())) } }.toString()
        val res = dispatch(
            buildJsonObject {
                put("type", "EqPresetSave")
                put("name", name)
                put("bands_json", bandsJson)
            },
        ) ?: return null
        return when {
            res.str("type") == "EqPresets" -> parseEqPresetNames(res)
            isOk(res) -> listEqPresets()
            else -> null
        }
    }

    suspend fun loadEqPreset(name: String): DspState? {
        val res = dispatch(
            buildJsonObject {
                put("type", "EqPresetLoad")
                put("name", name)
            },
        ) ?: return null
        return when {
            res.str("type") == "DspSettings" -> parseDspObject(res)
            isOk(res) -> getDsp()
            else -> null
        }
    }

    suspend fun deleteEqPreset(name: String): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "EqPresetDelete"); put("name", name) }))

    suspend fun importAutoEq(name: String, text: String, applyNow: Boolean = true): DspState? {
        val res = dispatch(
            buildJsonObject {
                put("type", "EqImportAutoEq")
                put("name", name)
                put("text", text)
                put("apply_now", applyNow)
            },
        ) ?: return null
        return if (res.str("type") == "DspSettings") parseDspObject(res) else null
    }

    suspend fun setFolderPrefs(path: String, rememberPosition: Boolean? = null, excluded: Boolean? = null): List<com.kanariv.shared.ui.state.FolderPrefsItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "FolderPrefsSet")
                put("path", path)
                if (rememberPosition != null) put("remember_position", rememberPosition)
                if (excluded != null) put("excluded", excluded)
            },
        ) ?: return null
        if (res.str("type") != "FolderPrefsResult") return null
        val arr = res.arr("items") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            com.kanariv.shared.ui.state.FolderPrefsItem(
                path = o.str("path"),
                rememberPosition = o.bool("remember_position", false),
                excluded = o.bool("excluded", false),
            )
        }
    }

    suspend fun listFolderPrefs(): List<com.kanariv.shared.ui.state.FolderPrefsItem>? {
        val res = dispatch(buildJsonObject { put("type", "FolderPrefsList") }) ?: return null
        if (res.str("type") != "FolderPrefsResult") return null
        val arr = res.arr("items") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            com.kanariv.shared.ui.state.FolderPrefsItem(
                path = o.str("path"),
                rememberPosition = o.bool("remember_position", false),
                excluded = o.bool("excluded", false),
            )
        }
    }

    suspend fun setTrackResumePosition(trackId: Long, positionMs: Long): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "TrackResumeSet")
                    put("track_id", trackId)
                    put("position_ms", positionMs)
                },
            ),
        )

    suspend fun findDuplicates(): List<com.kanariv.shared.ui.state.DuplicateGroupItem>? {
        val res = dispatch(buildJsonObject { put("type", "LibraryDuplicates") }) ?: return null
        if (res.str("type") != "DuplicatesResult") return null
        val arr = res.arr("groups") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val tArr = o.arr("tracks")
            val tracks = tArr?.mapNotNull { te ->
                val to = te as? JsonObject ?: return@mapNotNull null
                TrackItem(
                    id = to.long("id"),
                    title = to.str("title"),
                    artist = to.str("artist"),
                    album = to.str("album"),
                    durationSec = to.dbl("duration"),
                    path = to.str("path"),
                    fileSizeBytes = to.long("size"),
                )
            } ?: emptyList()
            com.kanariv.shared.ui.state.DuplicateGroupItem(
                key = o.str("key"),
                tracks = tracks,
            )
        }
    }

    suspend fun getListeningRecap(
        fromMs: Long = 0L,
        toMs: Long = 0L,
        topN: Int = 10,
    ): com.kanariv.shared.ui.state.ListeningRecapState? {
        val res = dispatch(
            buildJsonObject {
                put("type", "StatsRecap")
                if (fromMs > 0L) put("from_ms", fromMs)
                if (toMs > 0L) put("to_ms", toMs)
                put("top_n", topN)
            },
        ) ?: return null
        if (res.str("type") != "ListeningRecapResult") return null
        val daily = res.arr("daily")?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            com.kanariv.shared.ui.state.DailyListeningBucket(
                dayEpochMs = o.long("day_epoch_ms"),
                listenMs = o.long("listen_ms"),
                playCount = o.int("play_count"),
            )
        } ?: emptyList()
        fun parseTop(key: String): List<Pair<String, Long>> =
            res.arr(key)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                o.str("name") to o.long("plays")
            } ?: emptyList()
        return com.kanariv.shared.ui.state.ListeningRecapState(
            totalListenMs = res.long("total_listen_ms"),
            totalPlays = res.int("total_plays"),
            uniqueTracks = res.int("unique_tracks"),
            uniqueArtists = res.int("unique_artists"),
            currentStreakDays = res.int("current_streak_days"),
            longestStreakDays = res.int("longest_streak_days"),
            peakHour = res.int("peak_hour"),
            daily = daily,
            topArtists = parseTop("top_artists"),
            topGenres = parseTop("top_genres"),
        )
    }

    suspend fun getFolderTree(parentPath: String = ""): com.kanariv.shared.ui.state.FolderTreeState? {
        val res = dispatch(
            buildJsonObject {
                put("type", "LibraryFolderTree")
                if (parentPath.isNotEmpty()) put("parent_path", parentPath)
            },
        ) ?: return null
        if (res.str("type") != "FolderTreeResult") return null
        val folders = res.arr("folders")?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            com.kanariv.shared.ui.state.FolderTreeEntry(
                path = o.str("path"),
                name = o.str("name"),
                trackCount = o.int("track_count"),
                subfolderCount = o.int("subfolder_count"),
                excluded = o.bool("excluded"),
                rememberPosition = o.bool("remember_position"),
            )
        } ?: emptyList()
        val tracks = res.arr("tracks")?.mapNotNull { el ->
            (el as? JsonObject)?.let(::parseTrackObject)
        } ?: emptyList()
        return com.kanariv.shared.ui.state.FolderTreeState(
            parentPath = res.str("parent_path"),
            folders = folders,
            tracks = tracks,
        )
    }

    suspend fun listDeviceProfiles(): List<com.kanariv.shared.ui.state.DeviceAudioProfileItem>? {
        val res = dispatch(buildJsonObject { put("type", "DeviceProfileList") }) ?: return null
        return parseDeviceProfiles(res)
    }

    suspend fun saveDeviceProfile(
        profile: com.kanariv.shared.ui.state.DeviceAudioProfileItem,
    ): List<com.kanariv.shared.ui.state.DeviceAudioProfileItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "DeviceProfileSave")
                put("device_key", profile.deviceKey)
                put("display_name", profile.displayName)
                put("eq_preset", profile.eqPreset)
                put("preamp_db", profile.preampDb.toDouble())
                put("crossfeed_preset", profile.crossfeedPreset)
                put("volume", profile.volume.toDouble())
                put("auto_apply", profile.autoApply)
            },
        ) ?: return null
        return parseDeviceProfiles(res)
    }

    suspend fun deleteDeviceProfile(
        deviceKey: String,
    ): List<com.kanariv.shared.ui.state.DeviceAudioProfileItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "DeviceProfileDelete")
                put("device_key", deviceKey)
            },
        ) ?: return null
        return parseDeviceProfiles(res)
    }

    private fun parseDeviceProfiles(res: JsonObject): List<com.kanariv.shared.ui.state.DeviceAudioProfileItem>? {
        if (res.str("type") != "DeviceProfilesResult") return null
        val arr = res.arr("profiles") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            com.kanariv.shared.ui.state.DeviceAudioProfileItem(
                deviceKey = o.str("device_key"),
                displayName = o.str("display_name"),
                eqPreset = o.str("eq_preset"),
                preampDb = o.dbl("preamp_db").toFloat(),
                crossfeedPreset = o.int("crossfeed_preset"),
                volume = o.dbl("volume", -1.0).toFloat(),
                autoApply = o.bool("auto_apply", true),
            )
        }
    }

    suspend fun tagsFromFilename(
        trackIds: List<Long>,
        pattern: String,
        dryRun: Boolean = true,
    ): List<com.kanariv.shared.ui.state.PatternBatchResultItem>? =
        runPatternBatch("TagsFromFilename", trackIds, pattern, dryRun)

    suspend fun renameFromTags(
        trackIds: List<Long>,
        pattern: String,
        dryRun: Boolean = true,
    ): List<com.kanariv.shared.ui.state.PatternBatchResultItem>? =
        runPatternBatch("RenameFromTags", trackIds, pattern, dryRun)

    private suspend fun runPatternBatch(
        type: String,
        trackIds: List<Long>,
        pattern: String,
        dryRun: Boolean,
    ): List<com.kanariv.shared.ui.state.PatternBatchResultItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", type)
                put("pattern", pattern)
                put("dry_run", dryRun)
                put("track_ids", buildJsonArray { trackIds.forEach { add(JsonPrimitive(it)) } })
            },
        ) ?: return null
        if (res.str("type") != "PatternBatchResult") return null
        val arr = res.arr("items") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            com.kanariv.shared.ui.state.PatternBatchResultItem(
                trackId = o.long("track_id"),
                source = o.str("source"),
                target = o.str("target"),
                applied = o.bool("applied"),
                error = o.str("error"),
            )
        }
    }

    suspend fun exportAudioClip(
        trackId: Long,
        outputPath: String,
        format: String = "wav",
        startMs: Long = 0L,
        endMs: Long = 0L,
        fadeInMs: Int = 0,
        fadeOutMs: Int = 0,
    ): Boolean {
        val res = dispatch(
            buildJsonObject {
                put("type", "AudioExport")
                put("track_id", trackId)
                put("output_path", outputPath)
                put("format", format)
                if (startMs > 0L) put("start_ms", startMs)
                if (endMs > 0L) put("end_ms", endMs)
                if (fadeInMs > 0) put("fade_in_ms", fadeInMs)
                if (fadeOutMs > 0) put("fade_out_ms", fadeOutMs)
            },
        ) ?: return false
        return res.str("type") == "Empty"
    }

    private fun parseEqPresetNames(res: JsonObject): List<String> {
        val arr = res.arr("presets") ?: return emptyList()
        return buildList {
            for (elem in arr) {
                val obj = elem as? JsonObject ?: continue
                val name = obj.str("name")
                if (name.isNotBlank()) add(name)
            }
        }
    }

    // ---- Queues ----------------------------------------------------------

    suspend fun listQueues(): List<QueueSummary>? {
        val res = dispatch(buildJsonObject { put("type", "QueueQueues") }) ?: return null
        if (res.str("type") != "Queues") return null
        val arr = res.arr("queues") ?: return null
        return buildList {
            arr.forEachIndexed { i, elem ->
                val obj = elem as? JsonObject ?: return@forEachIndexed
                add(
                    QueueSummary(
                        id = obj.long("id", i.toLong()),
                        name = obj.str("name", "Queue ${i + 1}"),
                        trackCount = obj.int("tracks", 0),
                        isActive = obj.bool("active", false),
                        isTemp = obj.bool("temp", false),
                    ),
                )
            }
        }
    }

    suspend fun listActiveQueueTracks(order: String = "playback"): List<TrackItem>? =
        listQueueTracks(qid = null, order = order)

    /**
     * Lists tracks for a specific queue [qid] without switching the active queue or interrupting
     * playback (uses `QueueList`'s optional `qid` and `order` fields in `dispatch_queue.cpp`).
     */
    suspend fun listQueueTracks(qid: Long? = null, order: String = "playback"): List<TrackItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueList")
                put("order", if (order == "added") "added" else "playback")
                if (qid != null) put("qid", qid)
            },
        ) ?: return null
        if (res.str("type") != "QueueTracks") return null
        return parseTrackArray(res.arr("tracks"))
    }

    suspend fun createQueue(name: String): Long? {
        val res = dispatch(buildJsonObject { put("type", "QueueCreate"); put("name", name) }) ?: return null
        return if (res.str("type") == "QueueCreated") res.long("id", -1L).takeIf { it > 0L } else null
    }

    suspend fun deleteQueue(qid: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "QueueDelete"); put("qid", qid) }))

    suspend fun switchQueue(qid: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "QueueSwitch"); put("qid", qid) }), "Status")

    suspend fun jumpQueueByTrackId(trackId: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "QueueJump"); put("track_id", trackId) }), "Status")

    suspend fun queueAdd(
        query: String,
        isSearch: Boolean = false,
        qid: Long? = null,
        playNext: Boolean = false,
    ): Boolean {
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueAdd")
                put("query", query)
                put("search", isSearch)
                if (qid != null) put("qid", qid)
                if (playNext) put("play_next", true)
            },
        )
        return isOk(res, "QueueAddReport")
    }

    suspend fun queueAddBatch(
        queries: List<String>,
        isSearch: Boolean = false,
        qid: Long? = null,
        playNext: Boolean = false,
    ): Boolean {
        if (queries.isEmpty()) return true
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueAddBatch")
                put("queries", buildJsonArray { queries.forEach { add(JsonPrimitive(it)) } })
                put("search", isSearch)
                if (qid != null) put("qid", qid)
                if (playNext) put("play_next", true)
            },
        )
        return isOk(res, "QueueAddReport")
    }

    /** Removes multiple zero-based positions from the active queue in descending order so indices don't shift. */
    suspend fun removeQueuePositionsBatch(indices: Collection<Int>): Boolean {
        if (indices.isEmpty()) return true
        val sortedDesc = indices.distinct().sortedDescending()
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueRemoveBatch")
                put("selectors", buildJsonArray { sortedDesc.forEach { add(JsonPrimitive("#pos:$it")) } })
            },
        )
        return isOk(res, "QueueRemoveReport")
    }

    /** Removes a queue entry by zero-based position (`#pos:<index>`) or track id (`#id:<trackId>`). */
    suspend fun removeQueueAtPosition(index: Int): List<TrackItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueRemove")
                put("idOrIndex", "#pos:$index")
            },
        ) ?: return null
        return if (res.str("type") == "QueueTracks") parseTrackArray(res.arr("tracks")) else null
    }

    suspend fun removeQueueByTrackId(trackId: Long): List<TrackItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueRemove")
                put("idOrIndex", "#id:$trackId")
            },
        ) ?: return null
        return if (res.str("type") == "QueueTracks") parseTrackArray(res.arr("tracks")) else null
    }

    suspend fun moveQueueItem(from: Int, to: Int): List<TrackItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "QueueMove")
                put("from", from)
                put("to", to)
            },
        ) ?: return null
        return if (res.str("type") == "QueueTracks") parseTrackArray(res.arr("tracks")) else null
    }

    suspend fun clearQueue(): Boolean {
        val res = dispatch(buildJsonObject { put("type", "QueueClear") })
        return isOk(res, "QueueTracks")
    }

    // ---- Playlists & Favorites -------------------------------------------

    suspend fun listPlaylists(includeTrackCounts: Boolean = true): List<PlaylistItem>? {
        val res = dispatch(buildJsonObject { put("type", "PlaylistList") }) ?: return null
        if (res.str("type") != "Playlists") return null
        val arr = res.arr("playlists") ?: return null
        return buildList {
            for (elem in arr) {
                val obj = elem as? JsonObject ?: continue
                val id = obj.long("id", 0L)
                val name = obj.str("name")
                if (name.isBlank()) continue
                var count = obj.int("track_count", obj.int("count", -1))
                if (count < 0 && includeTrackCounts && id > 0L) {
                    count = getPlaylistTracks(id)?.size ?: 0
                }
                add(
                    PlaylistItem(
                        id = id,
                        name = name,
                        trackCount = count.coerceAtLeast(0),
                        isSmart = obj.int("type", 0) != 0,
                        smartQuery = obj.str("smart_query", ""),
                    ),
                )
            }
        }
    }

    suspend fun getPlaylistTracks(pid: Long): List<TrackItem>? {
        val res = dispatch(buildJsonObject { put("type", "PlaylistTracks"); put("pid", pid) }) ?: return null
        if (res.str("type") != "PlaylistData") return null
        return parseTrackArray(res.arr("tracks"))
    }

    suspend fun createPlaylist(name: String, smartQuery: String = ""): Long? {
        val res = dispatch(
            buildJsonObject {
                put("type", "PlaylistCreate")
                put("name", name)
                put("smart_query", smartQuery)
            },
        ) ?: return null
        return if (res.str("type") == "PlaylistCreated") res.long("id", -1L).takeIf { it > 0L } else null
    }

    suspend fun renamePlaylist(pid: Long, newName: String): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "PlaylistRename"); put("pid", pid); put("newName", newName) }))

    suspend fun deletePlaylist(pid: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "PlaylistDelete"); put("pid", pid) }))

    suspend fun addTrackToPlaylist(pid: Long, trackId: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "PlaylistAdd"); put("pid", pid); put("track_id", trackId) }))

    suspend fun removeTrackFromPlaylist(pid: Long, trackId: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "PlaylistRemove"); put("pid", pid); put("track_id", trackId) }))

    suspend fun reorderPlaylistTrack(pid: Long, from: Int, to: Int): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "PlaylistReorder")
                    put("pid", pid)
                    put("from", from)
                    put("to", to)
                },
            ),
        )

    /**
     * Requests playlist tracks via `PlaylistExport` and serializes them into `.m3u`, `.pls`, or `.json`.
     */
    suspend fun exportPlaylistContent(pid: Long, format: String = "m3u"): String? {
        val normFmt = format.lowercase().takeIf { it in setOf("m3u", "pls", "json") } ?: "m3u"
        val res = dispatch(
            buildJsonObject {
                put("type", "PlaylistExport")
                put("pid", pid)
                put("path", "")
                put("format", normFmt)
            },
        ) ?: return null
        if (res.str("type") != "PlaylistData") return null
        val tracks = parseTrackArray(res.arr("tracks"))
        return formatPlaylistContent(tracks, normFmt)
    }

    fun formatPlaylistContent(tracks: List<TrackItem>, format: String): String = when (format.lowercase()) {
        "pls" -> buildString {
            appendLine("[playlist]")
            tracks.forEachIndexed { idx, t ->
                val n = idx + 1
                appendLine("File$n=${t.path}")
                appendLine("Title$n=${t.artist} - ${t.title}")
                appendLine("Length$n=${t.durationSec.toInt()}")
            }
            appendLine("NumberOfEntries=${tracks.size}")
            appendLine("Version=2")
        }
        "json" -> buildJsonObject {
            put(
                "tracks",
                buildJsonArray {
                    tracks.forEach { t ->
                        add(
                            buildJsonObject {
                                put("id", t.id)
                                put("title", t.title)
                                put("artist", t.artist)
                                put("album", t.album)
                                put("duration", t.durationSec)
                                put("path", t.path)
                            },
                        )
                    }
                },
            )
        }.toString()
        else -> buildString {
            appendLine("#EXTM3U")
            tracks.forEach { t ->
                appendLine("#EXTINF:${t.durationSec.toInt()},${t.artist} - ${t.title}")
                appendLine(t.path)
            }
        }
    }

    suspend fun importPlaylist(path: String, name: String? = null): PlaylistImportSummary? {
        if (path.isBlank()) return null
        val res = dispatch(
            buildJsonObject {
                put("type", "PlaylistImport")
                put("path", path)
                if (!name.isNullOrBlank()) put("name", name)
            },
        ) ?: return null
        if (res.str("type") != "PlaylistImportReport") return null
        return PlaylistImportSummary(
            pid = res.long("pid", 0L),
            name = res.str("name", "Imported"),
            matched = res.int("matched", 0),
            skipped = res.int("skipped", 0),
            duplicates = res.int("duplicates", 0),
        )
    }

    suspend fun saveQueueAsPlaylist(name: String): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "PlaylistSave"); put("name", name) }))

    suspend fun loadPlaylist(pid: Long, play: Boolean = true, replace: Boolean = true): Boolean {
        val res = dispatch(
            buildJsonObject {
                put("type", "PlaylistLoad")
                put("pid", pid)
                put("play", play)
                put("replace", replace)
            },
        )
        return isOk(res, "PlaylistLoaded")
    }

    suspend fun ensureFavoritesPlaylistId(): Long? {
        val existing = listPlaylists(includeTrackCounts = false)
            ?.firstOrNull { it.name.equals(FAVORITES_PLAYLIST_NAME, ignoreCase = true) }
        if (existing != null && existing.id > 0L) return existing.id
        return createPlaylist(FAVORITES_PLAYLIST_NAME, smartQuery = "")
    }

    suspend fun getFavoriteTrackIdsOrNull(): Set<Long>? {
        val playlists = listPlaylists(includeTrackCounts = false) ?: return null
        val pid = playlists.firstOrNull { it.name.equals(FAVORITES_PLAYLIST_NAME, ignoreCase = true) }?.id
            ?: return emptySet()
        return getPlaylistTracks(pid)?.mapTo(HashSet()) { it.id }
    }

    suspend fun getFavoriteTrackIds(): Set<Long> = getFavoriteTrackIdsOrNull() ?: emptySet()

    suspend fun toggleFavorite(trackId: Long, currentlyFavorite: Boolean): Boolean {
        if (trackId == 0L) return false
        val pid = ensureFavoritesPlaylistId() ?: return false
        return if (currentlyFavorite) removeTrackFromPlaylist(pid, trackId) else addTrackToPlaylist(pid, trackId)
    }

    // ---- Library, Tags, Ratings, Maintenance -----------------------------

    suspend fun scanDirectory(path: String): Int {
        val res = dispatch(
            buildJsonObject {
                put("type", "LibraryScan")
                put("path", path)
                put("full_hash", false)
            },
        ) ?: return 0
        return res.int("added", 0)
    }

    suspend fun libraryAdd(path: String, recursive: Boolean = false): Boolean {
        if (path.isBlank()) return false
        val res = dispatch(
            buildJsonObject {
                put("type", "LibraryAdd")
                put("path", path)
                put("recursive", recursive)
            },
        )
        return isOk(res, "ScanReport")
    }

    suspend fun removeLibraryTrack(trackIdOrPath: String): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "LibraryRemove"); put("query", trackIdOrPath) }))

    suspend fun listTracks(
        query: String = "",
        limit: Int = 0,
        offset: Int = 0,
        sort: String? = null,
        order: String? = null,
        rating: Int? = null,
    ): List<TrackItem>? {
        val cmd = if (query.isNotBlank() && sort == null && rating == null) {
            buildJsonObject {
                put("type", "LibrarySearch")
                put("query", query)
                put("limit", if (limit > 0) limit else 500)
            }
        } else {
            buildJsonObject {
                put("type", "LibraryList")
                put("limit", limit)
                put("offset", offset)
                if (query.isNotBlank()) put("query", query)
                if (!sort.isNullOrBlank()) put("sort", sort)
                if (!order.isNullOrBlank()) put("order", order)
                if (rating != null) put("rating", rating)
            }
        }
        val res = dispatch(cmd) ?: return null
        val resType = res.str("type")
        if (resType != "Tracks" && resType != "SearchResults") return null
        return parseTrackArray(res.arr("tracks"))
    }

    suspend fun rateTrack(trackId: Long, rating: Int): Boolean {
        if (trackId == 0L) return false
        return isOk(
            dispatch(
                buildJsonObject {
                    put("type", "TrackRate")
                    put("track_id", trackId)
                    put("rating", rating.coerceIn(0, 5))
                },
            ),
        )
    }

    suspend fun editTag(trackId: Long, field: String, value: String): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "TagEdit")
                    put("id", trackId)
                    put("field", field)
                    put("value", value)
                },
            ),
        )

    suspend fun batchEditTags(
        entries: List<BatchTagEditEntry>,
        dryRun: Boolean = false,
    ): BatchTagEditSummary? {
        if (entries.isEmpty()) return BatchTagEditSummary(0, 0)
        val res = dispatch(
            buildJsonObject {
                put("type", "TagBatchEdit")
                put("dry_run", dryRun)
                put(
                    "entries",
                    buildJsonArray {
                        entries.forEach { e ->
                            add(
                                buildJsonObject {
                                    put("id", e.trackId)
                                    put("field", e.field)
                                    put("value", e.value)
                                },
                            )
                        }
                    },
                )
            },
        ) ?: return null
        if (res.str("type") != "TagBatchEditResult") return null
        return BatchTagEditSummary(
            succeeded = res.int("succeeded", 0),
            failed = res.int("failed", 0),
        )
    }

    suspend fun getTrackTag(trackId: Long? = null, path: String? = null): TrackItem? {
        val res = dispatch(
            buildJsonObject {
                put("type", "TagGet")
                put("cover", false)
                if (trackId != null && trackId != 0L) put("id", trackId)
                if (!path.isNullOrBlank()) put("path", path)
            },
        ) ?: return null
        val tObj = res.obj("track") ?: return null
        return parseTrackObject(tObj)
    }

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun getTrackCoverBytes(trackId: Long? = null, path: String? = null): ByteArray? {
        val res = dispatch(
            buildJsonObject {
                put("type", "TagGet")
                put("cover", true)
                if (trackId != null && trackId != 0L) put("id", trackId)
                if (!path.isNullOrBlank()) put("path", path)
            },
        ) ?: return null
        val b64 = res.str("cover_data")
        if (b64.isBlank()) return null
        return withContext(Dispatchers.Default) {
            runCatching { Base64.decode(b64) }.getOrNull()
        }
    }

    suspend fun getCurrentTrackInfo(): TrackItem? {
        val res = dispatch(buildJsonObject { put("type", "Info") }) ?: return null
        if (res.str("type") != "TrackInfo") return null
        val tObj = res.obj("track") ?: return null
        return parseTrackObject(tObj).copy(
            playCount = res.long("play_count", tObj.long("play_count", 0L)),
            lastPlayedEpoch = res.long("last_played", tObj.long("last_played", 0L)),
        )
    }

    suspend fun runLibraryAnalyze(reanalyze: Boolean = false): String {
        val res = dispatch(
            buildJsonObject {
                put("type", "LibraryAnalyze")
                put("reanalyze", reanalyze)
            },
        ) ?: return "Analyze failed"
        if (res.str("type") != "AnalyzeReport") return "Analyze failed"
        return "Analyzed ${res.int("analyzed")}/${res.int("tracks")} (skipped ${res.int("skipped")}, failed ${res.int("failed")})"
    }

    suspend fun runLibraryMaintenance(clean: Boolean = false, libraryId: Long = 1L): String {
        val action = if (clean) "prune" else "report"
        val res = dispatch(
            buildJsonObject {
                put("type", "LibraryMaintenance")
                put("action", action)
                put("dry_run", !clean)
                put("library_id", libraryId.coerceAtLeast(1L))
            },
        ) ?: return "Maintenance failed"
        val type = res.str("type")
        if (clean && (type == "Empty" || type == "Ok")) {
            return "Library cleaned (pruned missing files)"
        }
        if (type != "LibraryMaintenanceReport") return "Maintenance failed"
        val missing = res.arr("missing_tracks")?.size ?: 0
        val dupGroups = res.int("duplicate_groups", 0)
        val checked = res.int("tracks_checked", 0)
        val verb = if (!clean) "Checked" else "Cleaned"
        return "$verb $checked tracks · $missing missing · $dupGroups duplicate groups"
    }

    // ---- Stats & History -------------------------------------------------

    suspend fun getLibraryStats(topN: Int = 50, sinceMs: Long? = null): LibraryStatsState? {
        val res = dispatch(
            buildJsonObject {
                put("type", "LibraryStats")
                put("top_tracks", topN)
                put("top_albums", topN)
                put("top_artists", topN)
                put("top_genres", topN)
                if (sinceMs != null && sinceMs > 0L) put("since_ms", sinceMs)
            },
        ) ?: return null
        if (res.str("type") != "LibraryStats") return null
        fun parseRanks(key: String): List<StatRankItem> {
            val arr = res.arr(key) ?: return emptyList()
            return buildList {
                for (elem in arr) {
                    val o = elem as? JsonObject ?: continue
                    val plays = o.long("total_plays", 0L)
                    if (plays <= 0L) continue
                    add(
                        StatRankItem(
                            name = o.str("name", "Unknown").ifBlank { "Unknown" },
                            trackCount = o.int("track_count", 0),
                            totalPlays = plays,
                        ),
                    )
                }
            }
        }
        return LibraryStatsState(
            totalTracks = res.int("tracks", 0),
            totalQueues = res.int("queues", 0),
            totalPlaylists = res.int("playlists", 0),
            totalDurationMs = res.long("total_duration_ms", 0L),
            totalPlayTimeMs = res.long("total_play_time_ms", 0L),
            topTracks = parseTrackArray(res.arr("top_tracks")).filter { it.playCount > 0L },
            topArtists = parseRanks("top_artists"),
            topAlbums = parseRanks("top_albums"),
            topGenres = parseRanks("top_genres"),
        )
    }

    suspend fun listHistory(limit: Int = 80): List<HistoryEntryItem>? {
        val res = dispatch(buildJsonObject { put("type", "HistoryList"); put("limit", limit) }) ?: return null
        if (res.str("type") != "History") return null
        val arr = res.arr("entries") ?: return null
        return buildList {
            arr.forEachIndexed { i, elem ->
                val o = elem as? JsonObject ?: return@forEachIndexed
                add(
                    HistoryEntryItem(
                        id = o.long("id", i.toLong()),
                        trackId = o.long("track_id", 0L),
                        title = o.str("title").ifBlank { o.str("path", "Unknown").substringAfterLast('/') },
                        artist = o.str("artist", "Unknown Artist").ifBlank { "Unknown Artist" },
                        path = o.str("path"),
                        durationSec = o.dbl("duration", 0.0),
                        startedAt = o.long("started_at", 0L),
                        completionPct = o.dbl("completion_pct", 0.0).toFloat(),
                    ),
                )
            }
        }
    }

    suspend fun clearHistory(): Boolean = isOk(dispatch(buildJsonObject { put("type", "HistoryClear") }))

    // ---- Lyrics & Bookmarks ----------------------------------------------

    suspend fun getLyrics(trackId: Long): LyricsPayload? {
        if (trackId == 0L) return null
        val res = dispatch(buildJsonObject { put("type", "LyricsGet"); put("track_id", trackId) }) ?: return null
        if (res.str("type") != "Lyrics") return null
        val raw = res.str("lrc_text", "")
        val sdkLines = res.arr("lines")?.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val text = o.str("text")
            if (text.isBlank()) return@mapNotNull null
            val timeMs = (o["time_ms"] as? JsonPrimitive)?.longOrNull
            SyncedLyricLine(timeMs = timeMs, text = text)
        }?.takeIf { it.isNotEmpty() }
        return LyricsPayload(
            rawText = raw,
            lines = sdkLines ?: parseLrcLines(raw),
            isSynced = res.bool("is_synced", false),
            source = res.str("source", ""),
        )
    }

    suspend fun setLyrics(trackId: Long, lrcText: String, isSynced: Boolean, source: String = "manual"): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "LyricsSet")
                    put("track_id", trackId)
                    put("lrc_text", lrcText)
                    put("is_synced", isSynced)
                    put("source", source)
                },
            ),
        )

    suspend fun removeLyrics(trackId: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "LyricsRemove"); put("track_id", trackId) }))

    suspend fun listBookmarks(trackId: Long? = null, knownTracks: Map<Long, TrackItem> = emptyMap()): List<BookmarkItem>? {
        val res = dispatch(
            buildJsonObject {
                put("type", "BookmarkList")
                if (trackId != null && trackId != 0L) put("track_id", trackId)
            },
        ) ?: return null
        if (res.str("type") != "Bookmarks") return null
        val arr = res.arr("entries") ?: return null
        return buildList {
            arr.forEachIndexed { i, elem ->
                val obj = elem as? JsonObject ?: return@forEachIndexed
                val tid = obj.long("track_id", 0L)
                val trackTitle = knownTracks[tid]?.title?.takeIf { it.isNotBlank() } ?: "Track #$tid"
                add(
                    BookmarkItem(
                        id = obj.long("id", i.toLong()),
                        trackId = tid,
                        trackTitle = trackTitle,
                        positionSec = obj.long("position_ms", 0L) / 1000.0,
                        note = obj.str("note", ""),
                    ),
                )
            }
        }
    }

    suspend fun addBookmark(trackId: Long, positionSec: Double, note: String = ""): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "BookmarkAdd")
                    put("track_id", trackId)
                    put("position_ms", (positionSec * 1000.0).toLong())
                    put("note", note)
                },
            ),
        )

    suspend fun removeBookmark(id: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "BookmarkRemove"); put("id", id) }))

    suspend fun gotoBookmark(id: Long): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "BookmarkGoto"); put("id", id) }), "Status")

    // ---- Devices, Config, BuildInfo --------------------------------------

    suspend fun listDevices(): List<AudioDeviceItem>? {
        val res = dispatch(buildJsonObject { put("type", "DeviceList") }) ?: return null
        if (res.str("type") != "Devices") return null
        val arr = res.arr("devices") ?: return null
        return buildList {
            for (elem in arr) {
                val o = elem as? JsonObject ?: continue
                add(
                    AudioDeviceItem(
                        id = o.str("id"),
                        name = o.str("name", o.str("id")),
                        isDefault = o.bool("isDefault", false),
                    ),
                )
            }
        }
    }

    suspend fun setDevice(deviceId: String): Boolean =
        isOk(dispatch(buildJsonObject { put("type", "DeviceSet"); put("id", deviceId) }))

    suspend fun testDevice(deviceId: String? = null, tone: Boolean = true): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "DeviceTest")
                    if (!deviceId.isNullOrBlank()) put("id", deviceId)
                    put("tone", tone)
                },
            ),
        )

    suspend fun listConfig(): Map<String, String>? {
        val res = dispatch(buildJsonObject { put("type", "ConfigList") }) ?: return null
        if (res.str("type") != "ConfigValues") return null
        val arr = res.arr("values") ?: return null
        return buildMap {
            for (elem in arr) {
                val o = elem as? JsonObject ?: continue
                val k = o.str("key")
                if (k.isNotBlank()) put(k, o.str("value"))
            }
        }
    }

    suspend fun setConfig(key: String, value: String): String? {
        val res = dispatch(
            buildJsonObject {
                put("type", "ConfigSet")
                put("key", key)
                put("value", value)
            },
        ) ?: return null
        return if (res.str("type") == "ConfigValue") res.str("value") else null
    }

    suspend fun getConfig(key: String): String? {
        if (key.isBlank()) return null
        val res = dispatch(buildJsonObject { put("type", "ConfigGet"); put("key", key) }) ?: return null
        return if (res.str("type") == "ConfigValue") res.str("value") else null
    }

    suspend fun exportConfig(path: String): Boolean {
        if (path.isBlank()) return false
        return isOk(dispatch(buildJsonObject { put("type", "ConfigExport"); put("path", path) }))
    }

    suspend fun importConfig(path: String): Boolean {
        if (path.isBlank()) return false
        return isOk(dispatch(buildJsonObject { put("type", "ConfigImport"); put("path", path) }))
    }

    suspend fun resetConfig(key: String? = null): Boolean =
        isOk(
            dispatch(
                buildJsonObject {
                    put("type", "ConfigReset")
                    if (!key.isNullOrBlank()) put("key", key)
                },
            ),
        )

    suspend fun getBuildInfoJson(): String? {
        val res = dispatch(buildJsonObject { put("type", "BuildInfoReq") }) ?: return null
        if (res.str("type") == "BuildInfo") return res.str("json").ifBlank { res.toString() }
        return res.toString()
    }

    // ---- Track Parsing ---------------------------------------------------

    private fun parseTrackArray(arr: JsonArray?): List<TrackItem> {
        if (arr == null) return emptyList()
        return buildList {
            for (elem in arr) {
                val obj = elem as? JsonObject ?: continue
                add(parseTrackObject(obj))
            }
        }
    }

    private fun parseTrackObject(obj: JsonObject): TrackItem {
        val path = obj.str("path", "")
        val ext = path.substringAfterLast('.', "").uppercase()
        val sr = obj.int("sample_rate", 0)
        val br = obj.int("bitrate", 0)
        val formatLabel = buildString {
            if (ext.isNotBlank()) append(ext)
            if (sr > 0) {
                if (isNotEmpty()) append(' ')
                append("${sr / 1000}k")
            } else if (br > 0) {
                if (isNotEmpty()) append(' ')
                append("${br}kbps")
            }
        }
        val rgTrack = obj.dbl("replay_gain_track", 0.0).toFloat()
        val rgAlbum = obj.dbl("replay_gain_album", 0.0).toFloat()
        val fileName = path.replace('\\', '/').substringAfterLast('/').ifBlank { "Unknown" }
        return TrackItem(
            id = obj.long("id", 0L),
            title = obj.str("title").ifBlank { fileName },
            artist = obj.str("artist", "Unknown Artist").ifBlank { "Unknown Artist" },
            album = obj.str("album", "Unknown Album").ifBlank { "Unknown Album" },
            durationSec = obj.dbl("duration", obj.dbl("duration_sec", 0.0)),
            formatLabel = formatLabel,
            replayGainDb = rgTrack.takeIf { it != 0f },
            replayGainAlbumDb = rgAlbum.takeIf { it != 0f },
            path = path,
            albumArtist = obj.str("album_artist", ""),
            genre = obj.str("genre", ""),
            year = obj.int("year", 0),
            trackNum = obj.int("track_num", 0),
            discNum = obj.int("disc_num", 0),
            sampleRate = sr,
            channels = obj.int("channels", 0),
            bitrate = br,
            fileSizeBytes = obj.long("size", 0L),
            rating = obj.int("rating", 0),
            playCount = obj.long("play_count", 0L),
            lastPlayedEpoch = obj.long("last_played", 0L),
            dateAddedEpoch = obj.long("date_added", 0L),
        )
    }
}
