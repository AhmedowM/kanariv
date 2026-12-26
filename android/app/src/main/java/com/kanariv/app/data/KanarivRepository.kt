package com.kanariv.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import com.kanariv.app.KanarivBridge
import com.kanariv.app.ui.state.BookmarkItem
import com.kanariv.app.ui.state.CrossfeedPreset
import com.kanariv.app.ui.state.DspState
import com.kanariv.app.ui.state.ParametricBand
import com.kanariv.app.ui.state.QueueSummary
import com.kanariv.app.ui.state.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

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
)

/**
 * Coroutine-safe repository calling Kanariv's in-process daemon via [KanarivBridge.dispatchJson].
 * Field names match `src/ipc/command_json.cpp` and `src/ipc/result_json.cpp` verbatim.
 */
object KanarivRepository {

    private const val TAG = "KanarivRepo"

    private suspend fun dispatch(payload: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        if (!KanarivBridge.isDaemonRunning()) return@withContext null
        runCatching {
            val raw = KanarivBridge.dispatchJson(payload.toString())
            if (raw.isNullOrBlank()) return@withContext null
            val obj = JSONObject(raw)
            if (obj.optString("type").startsWith("Err", ignoreCase = true)) {
                Log.w(TAG, "${payload.optString("type")} -> ${obj.optString("type")}: ${obj.optString("message", obj.optString("error", raw))}")
            }
            obj
        }.onFailure { err ->
            Log.w(TAG, "${payload.optString("type")} dispatch failed", err)
        }.getOrNull()
    }

    /** Poll authoritative engine status (`StatusReq` -> `Status`). */
    suspend fun getStatus(): StatusReply? {
        val res = dispatch(JSONObject().put("type", "StatusReq")) ?: return null
        if (res.optString("type") != "Status") return null
        return StatusReply(
            stateValue = res.optInt("state_value", 0),
            stateName = res.optString("state", ""),
            posSec = res.optDouble("pos", 0.0).coerceAtLeast(0.0),
            durSec = res.optDouble("dur", 0.0).coerceAtLeast(0.0),
            volPct = res.optDouble("vol", 100.0),
            muted = res.optBoolean("muted", false),
            shuffle = res.optBoolean("shuffle", false),
            repeatValue = res.optInt("repeat_value", 0),
            trackId = res.optLong("track_id", 0L),
            title = res.optString("title", ""),
            artist = res.optString("artist", ""),
            path = res.optString("path", ""),
            qSize = res.optInt("q_size", 0),
            qIdx = res.optInt("q_idx", 0),
        )
    }

    /** Decode embedded album artwork for a local audio file path via Android's retriever. */
    suspend fun loadEmbeddedArtwork(path: String): Bitmap? = withContext(Dispatchers.IO) {
        if (path.isBlank()) return@withContext null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val bytes = retriever.embeddedPicture ?: return@withContext null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Fetch live Cava spectrum bars (`uint8` 0..255 -> normalized 0f..1f). */
    suspend fun getSpectrum(bars: Int = 28): List<Float>? {
        val cmd = JSONObject().put("type", "SpectrumReq").put("bands", bars).put("backend", "cava")
        val res = dispatch(cmd) ?: return null
        if (res.optString("type") != "Spectrum") return null
        val arr = res.optJSONArray("bands") ?: return null
        if (arr.length() == 0) return null
        return List(arr.length()) { i -> (arr.optInt(i, 0) / 255f).coerceIn(0f, 1f) }
    }

    /** Fetch downsampled waveform overview peaks (`uint8` 0..255 -> normalized 0f..1f). */
    suspend fun getWaveform(path: String? = null, buckets: Int = 48): List<Float>? {
        val cmd = JSONObject().put("type", "WaveformGet").put("buckets", buckets)
        if (!path.isNullOrBlank()) cmd.put("path", path)
        val res = dispatch(cmd) ?: return null
        if (res.optString("type") != "WaveformData") return null
        val arr = res.optJSONArray("peaks") ?: return null
        if (arr.length() == 0) return null
        return List(arr.length()) { i -> (arr.optInt(i, 0) / 255f).coerceIn(0f, 1f) }
    }

    /** Fetch current inline DSP settings (`DspGet` -> `DspSettings`). */
    suspend fun getDsp(): DspState? {
        val res = dispatch(JSONObject().put("type", "DspGet")) ?: return null
        if (res.optString("type") != "DspSettings") return null
        val gainsArr = res.optJSONArray("gains_db")
        val gains = if (gainsArr != null && gainsArr.length() >= 10) {
            List(10) { i -> gainsArr.optDouble(i, 0.0).toFloat() }
        } else {
            List(10) { 0f }
        }
        val pArr = res.optJSONArray("parametric_bands")
        val pBands = buildList {
            if (pArr != null) {
                for (i in 0 until pArr.length()) {
                    val o = pArr.optJSONObject(i) ?: continue
                    add(
                        ParametricBand(
                            index = i,
                            type = o.optString("type", "peaking"),
                            freqHz = o.optDouble("frequency_hz", 1000.0).toFloat(),
                            gainDb = o.optDouble("gain_db", 0.0).toFloat(),
                            q = o.optDouble("q", 0.707).toFloat(),
                        ),
                    )
                }
            }
        }
        return DspState(
            eqEnabled = res.optBoolean("eq_enabled", false),
            limiterEnabled = res.optBoolean("limiter_enabled", true),
            preampDb = res.optDouble("preamp_db", 0.0).toFloat(),
            graphicBandsDb = gains,
            balance = res.optDouble("balance", 0.0).toFloat(),
            mono = res.optBoolean("mono", false),
            crossfeed = crossfeedFromOrdinal(res.optInt("crossfeed_preset", 0)),
            speed = res.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            parametricEnabled = res.optBoolean("parametric_enabled", false),
            parametricBands = pBands,
        )
    }

    /** Apply full inline DSP state live and persist it. */
    suspend fun setDsp(dsp: DspState): Boolean {
        val gains = JSONArray().apply { dsp.graphicBandsDb.forEach { put(it.toDouble()) } }
        val cmd = JSONObject()
            .put("type", "DspSet")
            .put("eq_enabled", dsp.eqEnabled)
            .put("limiter_enabled", dsp.limiterEnabled)
            .put("preamp_db", dsp.preampDb.toDouble())
            .put("gains_db", gains)
            .put("balance", dsp.balance.toDouble())
            .put("mono", dsp.mono)
            .put("crossfeed_preset", dsp.crossfeed.ordinal)
            .put("speed", dsp.speed.toDouble())
            .put("parametric_enabled", dsp.parametricEnabled)
        val res = dispatch(cmd) ?: return false
        return res.optBoolean("ok", true)
    }

    /** Fetch all saved named EQ presets (`EqPresetList` -> `EqPresets`). */
    suspend fun listEqPresets(): List<String>? {
        val res = dispatch(JSONObject().put("type", "EqPresetList")) ?: return null
        if (res.optString("type") != "EqPresets") return null
        val arr = res.optJSONArray("presets") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                if (name.isNotBlank()) add(name)
            }
        }
    }

    /** Save current EQ bands under a preset name. */
    suspend fun saveEqPreset(name: String, bandsDb: List<Float>): Boolean {
        val bandsJson = JSONArray().apply { bandsDb.forEach { put(it.toDouble()) } }.toString()
        val res = dispatch(
            JSONObject()
                .put("type", "EqPresetSave")
                .put("name", name)
                .put("bands_json", bandsJson),
        ) ?: return false
        return res.optBoolean("ok", true)
    }

    /** Load a named EQ preset by name. */
    suspend fun loadEqPreset(name: String): Boolean {
        val res = dispatch(JSONObject().put("type", "EqPresetLoad").put("name", name)) ?: return false
        return res.optBoolean("ok", true)
    }

    /** List all queues (`QueueQueues` -> `Queues`). */
    suspend fun listQueues(): List<QueueSummary>? {
        val res = dispatch(JSONObject().put("type", "QueueQueues")) ?: return null
        if (res.optString("type") != "Queues") return null
        val arr = res.optJSONArray("queues") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    QueueSummary(
                        id = obj.optLong("id", i.toLong()),
                        name = obj.optString("name", "Queue ${i + 1}"),
                        trackCount = obj.optInt("tracks", 0),
                    ),
                )
            }
        }
    }

    /** Fetch tracks inside the active queue (`QueueList` -> `QueueTracks`). */
    suspend fun listActiveQueueTracks(): List<TrackItem>? {
        val res = dispatch(JSONObject().put("type", "QueueList").put("order", "playback")) ?: return null
        if (res.optString("type") != "QueueTracks") return null
        return parseTrackArray(res.optJSONArray("tracks"))
    }

    /** Create a new named queue (`QueueCreate`). */
    suspend fun createQueue(name: String): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueCreate").put("name", name)) ?: return false
        return res.optString("type") == "QueueCreated" || res.optBoolean("ok", false)
    }

    /** Switch active queue by ID (`QueueSwitch`). */
    suspend fun switchQueue(qid: Long): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueSwitch").put("qid", qid)) ?: return false
        return res.optString("type") == "Ok" || res.optBoolean("ok", false)
    }

    /** Jump playback to a specific track ID in the active queue (`QueueJump`). */
    suspend fun jumpQueueByTrackId(trackId: Long): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueJump").put("track_id", trackId)) ?: return false
        return res.optString("type") == "Ok" || res.optBoolean("ok", false)
    }

    /** Add a track path or query to the active queue (`QueueAdd`). */
    suspend fun queueAdd(query: String, isSearch: Boolean = false): Boolean {
        val res = dispatch(
            JSONObject()
                .put("type", "QueueAdd")
                .put("query", query)
                .put("search", isSearch),
        ) ?: return false
        return res.optString("type") == "QueueAddReport" || res.optBoolean("ok", false)
    }

    /** Save current queue as a playlist (`PlaylistSave`). */
    suspend fun saveQueueAsPlaylist(name: String): Boolean {
        val res = dispatch(JSONObject().put("type", "PlaylistSave").put("name", name)) ?: return false
        return res.optString("type") == "PlaylistCreated" || res.optBoolean("ok", false)
    }

    /** Scan a filesystem directory into the Kanariv SQLite library (`LibraryScan`). */
    suspend fun scanDirectory(path: String): Int {
        val res = dispatch(
            JSONObject()
                .put("type", "LibraryScan")
                .put("path", path)
                .put("full_hash", false),
        ) ?: return 0
        return res.optInt("added", 0)
    }

    /** Load a saved playlist by display name (`PlaylistList` -> `PlaylistLoad`). */
    suspend fun loadPlaylist(name: String): Boolean {
        val cleanName = name.substringBeforeLast(" (").trim().ifBlank { name }
        val listRes = dispatch(JSONObject().put("type", "PlaylistList")) ?: return false
        val arr = listRes.optJSONArray("playlists") ?: return false
        var pid: Long? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("name").equals(cleanName, ignoreCase = true)) {
                pid = obj.optLong("id", -1L).takeIf { it > 0L }
                break
            }
        }
        if (pid == null) return false
        val res = dispatch(
            JSONObject()
                .put("type", "PlaylistLoad")
                .put("pid", pid)
                .put("play", true)
                .put("replace", true),
        ) ?: return false
        return res.optString("type") == "PlaylistLoaded" || res.optBoolean("ok", false)
    }

    /** Add a single file path to the SQLite library (`LibraryAdd`). */
    suspend fun libraryAdd(path: String): Boolean {
        if (path.isBlank()) return false
        val res = dispatch(
            JSONObject()
                .put("type", "LibraryAdd")
                .put("path", path)
                .put("recursive", false),
        ) ?: return false
        return res.optString("type") == "ScanReport" || res.optInt("added", 0) > 0 || res.optBoolean("ok", false)
    }

    /** List playlists (`PlaylistList` -> `Playlists`). */
    suspend fun listPlaylists(): List<String>? {
        val res = dispatch(JSONObject().put("type", "PlaylistList")) ?: return null
        if (res.optString("type") != "Playlists") return null
        val arr = res.optJSONArray("playlists") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                val count = obj.optInt("track_count", obj.optInt("count", 0))
                if (name.isNotBlank()) add(if (count > 0) "$name ($count)" else name)
            }
        }
    }

    /** Search or list library tracks via FTS5 (`LibraryList` / `LibrarySearch`). */
    suspend fun listTracks(query: String = "", limit: Int = 200): List<TrackItem>? {
        val cmd = if (query.isBlank()) {
            JSONObject()
                .put("type", "LibraryList")
                .put("limit", limit)
                .put("offset", 0)
        } else {
            JSONObject()
                .put("type", "LibrarySearch")
                .put("query", query)
                .put("limit", limit)
        }
        val res = dispatch(cmd) ?: return null
        return parseTrackArray(res.optJSONArray("tracks"))
    }

    /** Fetch lyrics lines for the active track ID (`LyricsGet` -> `Lyrics`). */
    suspend fun getLyrics(trackId: Long): List<String>? {
        if (trackId == 0L) return null
        val res = dispatch(JSONObject().put("type", "LyricsGet").put("track_id", trackId)) ?: return null
        if (res.optString("type") != "Lyrics") return emptyList()
        val text = res.optString("lrc_text", "")
        if (text.isBlank()) return emptyList()
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** Fetch saved bookmarks (`BookmarkList` -> `Bookmarks`). */
    suspend fun listBookmarks(): List<BookmarkItem>? {
        val res = dispatch(JSONObject().put("type", "BookmarkList")) ?: return null
        if (res.optString("type") != "Bookmarks") return null
        val arr = res.optJSONArray("entries") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    BookmarkItem(
                        id = obj.optLong("id", i.toLong()),
                        trackId = obj.optLong("track_id", 0L),
                        trackTitle = obj.optString("note", "Bookmark").ifBlank { "Track #${obj.optLong("track_id")}" },
                        positionSec = obj.optLong("position_ms", 0L) / 1000.0,
                        note = obj.optString("note", ""),
                    ),
                )
            }
        }
    }

    /** Add a bookmark at the given track timestamp (`BookmarkAdd`). */
    suspend fun addBookmark(trackId: Long, positionSec: Double, note: String = ""): Boolean {
        val cmd = JSONObject()
            .put("type", "BookmarkAdd")
            .put("track_id", trackId)
            .put("position_ms", (positionSec * 1000.0).toLong())
            .put("note", note)
        val res = dispatch(cmd) ?: return false
        return res.optString("type") == "Ok" || res.optBoolean("ok", false)
    }

    /** Fetch daemon build provenance JSON for Settings -> About. */
    suspend fun getBuildInfoJson(): String? {
        val res = dispatch(JSONObject().put("type", "BuildInfoReq")) ?: return null
        return res.toString(2)
    }

    private fun parseTrackArray(arr: JSONArray?): List<TrackItem> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    TrackItem(
                        id = obj.optLong("id", i.toLong()),
                        title = obj.optString("title", "").ifBlank {
                            obj.optString("path", "Unknown").substringAfterLast('/')
                        },
                        artist = obj.optString("artist", "Unknown Artist").ifBlank { "Unknown Artist" },
                        album = obj.optString("album", "").ifBlank { "Unknown Album" },
                        durationSec = obj.optDouble("duration", obj.optDouble("duration_sec", 0.0)),
                        path = obj.optString("path", ""),
                    ),
                )
            }
        }
    }

    fun crossfeedFromOrdinal(ordinal: Int): CrossfeedPreset =
        CrossfeedPreset.entries.getOrElse(ordinal) { CrossfeedPreset.OFF }
}
