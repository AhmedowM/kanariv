package com.kanariv.app.data

import android.graphics.Bitmap
import android.util.Log
import com.kanariv.app.KanarivBridge
import com.kanariv.app.ui.state.BookmarkItem
import com.kanariv.app.ui.state.CrossfeedPreset
import com.kanariv.app.ui.state.DspState
import com.kanariv.app.ui.state.HistoryEntryItem
import com.kanariv.app.ui.state.LibraryStatsState
import com.kanariv.app.ui.state.ParametricBand
import com.kanariv.app.ui.state.PlaylistItem
import com.kanariv.app.ui.state.QueueSummary
import com.kanariv.app.ui.state.StatRankItem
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
 *
 * Every request and response shape below is verified verbatim against:
 * - `src/ipc/command_json.cpp`
 * - `src/ipc/result_json.cpp` (note: `Empty{}` serializes as `"type": "Empty"`)
 * - `src/utils/record_json.cpp`
 * - `src/service/dispatch_*.cpp`
 */
object KanarivRepository {

    private const val TAG = "KanarivRepo"
    const val FAVORITES_PLAYLIST_NAME = "Favorites"

    private fun isOk(res: JSONObject?): Boolean {
        if (res == null) return false
        val t = res.optString("type")
        if (t.startsWith("Err", ignoreCase = true)) return false
        return t == "Empty" || t == "Ok" || res.optBoolean("ok", false)
    }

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

    /** Decode scaled embedded cover art via [ArtworkCache] (off main thread). */
    suspend fun loadEmbeddedArtwork(path: String): Bitmap? = ArtworkCache.loadFullCover(path)

    /** Fetch live Cava spectrum bars (`SpectrumReq` -> `Spectrum`, `uint8` 0..255). */
    suspend fun getSpectrum(bars: Int = 28): FloatArray? {
        val cmd = JSONObject().put("type", "SpectrumReq").put("bands", bars).put("backend", "cava")
        val res = dispatch(cmd) ?: return null
        if (res.optString("type") != "Spectrum") return null
        val arr = res.optJSONArray("bands") ?: return null
        if (arr.length() == 0) return null
        return FloatArray(arr.length()) { i -> (arr.optInt(i, 0) / 255f).coerceIn(0f, 1f) }
    }

    /** Fetch downsampled waveform overview peaks (`WaveformGet` -> `WaveformData`). */
    suspend fun getWaveform(path: String? = null, buckets: Int = 48): List<Float>? {
        val cmd = JSONObject().put("type", "WaveformGet").put("buckets", buckets)
        if (!path.isNullOrBlank()) cmd.put("path", path)
        val res = dispatch(cmd) ?: return null
        if (res.optString("type") != "WaveformData") return null
        val arr = res.optJSONArray("peaks") ?: return null
        if (arr.length() == 0) return null
        return List(arr.length()) { i -> (arr.optInt(i, 0) / 255f).coerceIn(0f, 1f) }
    }

    // ---- DSP & EQ --------------------------------------------------------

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
        return isOk(dispatch(cmd))
    }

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

    suspend fun saveEqPreset(name: String, bandsDb: List<Float>): Boolean {
        val bandsJson = JSONArray().apply { bandsDb.forEach { put(it.toDouble()) } }.toString()
        val res = dispatch(
            JSONObject()
                .put("type", "EqPresetSave")
                .put("name", name)
                .put("bands_json", bandsJson),
        )
        return isOk(res)
    }

    suspend fun loadEqPreset(name: String): Boolean {
        return isOk(dispatch(JSONObject().put("type", "EqPresetLoad").put("name", name)))
    }

    suspend fun deleteEqPreset(name: String): Boolean {
        return isOk(dispatch(JSONObject().put("type", "EqPresetDelete").put("name", name)))
    }

    // ---- Queues ----------------------------------------------------------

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

    suspend fun listActiveQueueTracks(): List<TrackItem>? {
        val res = dispatch(JSONObject().put("type", "QueueList").put("order", "playback")) ?: return null
        if (res.optString("type") != "QueueTracks") return null
        return parseTrackArray(res.optJSONArray("tracks"))
    }

    suspend fun createQueue(name: String): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueCreate").put("name", name)) ?: return false
        return res.optString("type") == "QueueCreated" || isOk(res)
    }

    suspend fun deleteQueue(qid: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "QueueDelete").put("qid", qid)))
    }

    suspend fun switchQueue(qid: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "QueueSwitch").put("qid", qid)))
    }

    suspend fun jumpQueueByTrackId(trackId: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "QueueJump").put("track_id", trackId)))
    }

    suspend fun queueAdd(query: String, isSearch: Boolean = false): Boolean {
        val res = dispatch(
            JSONObject()
                .put("type", "QueueAdd")
                .put("query", query)
                .put("search", isSearch),
        ) ?: return false
        return res.optString("type") == "QueueAddReport" || isOk(res)
    }

    suspend fun removeQueueItem(idOrIndex: String): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueRemove").put("idOrIndex", idOrIndex)) ?: return false
        return res.optString("type") == "QueueRemoveReport" || isOk(res)
    }

    suspend fun moveQueueItem(from: Int, to: Int): Boolean {
        return isOk(dispatch(JSONObject().put("type", "QueueMove").put("from", from).put("to", to)))
    }

    suspend fun clearQueue(): Boolean {
        return isOk(dispatch(JSONObject().put("type", "QueueClear")))
    }

    // ---- Playlists & Favorites -------------------------------------------

    suspend fun listPlaylists(): List<PlaylistItem>? {
        val res = dispatch(JSONObject().put("type", "PlaylistList")) ?: return null
        if (res.optString("type") != "Playlists") return null
        val arr = res.optJSONArray("playlists") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                val name = obj.optString("name")
                if (name.isBlank()) continue
                add(
                    PlaylistItem(
                        id = id,
                        name = name,
                        trackCount = obj.optInt("track_count", obj.optInt("count", 0)),
                        isSmart = obj.optInt("type", 0) != 0,
                        smartQuery = obj.optString("smart_query", ""),
                    ),
                )
            }
        }
    }

    suspend fun getPlaylistTracks(pid: Long): List<TrackItem>? {
        val res = dispatch(JSONObject().put("type", "PlaylistTracks").put("pid", pid)) ?: return null
        if (res.optString("type") != "PlaylistData") return null
        return parseTrackArray(res.optJSONArray("tracks"))
    }

    suspend fun createPlaylist(name: String, smartQuery: String = ""): Long? {
        val res = dispatch(
            JSONObject()
                .put("type", "PlaylistCreate")
                .put("name", name)
                .put("smart_query", smartQuery),
        ) ?: return null
        return if (res.optString("type") == "PlaylistCreated") res.optLong("id", -1L).takeIf { it > 0L } else null
    }

    suspend fun renamePlaylist(pid: Long, newName: String): Boolean {
        return isOk(dispatch(JSONObject().put("type", "PlaylistRename").put("pid", pid).put("newName", newName)))
    }

    suspend fun deletePlaylist(pid: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "PlaylistDelete").put("pid", pid)))
    }

    suspend fun addTrackToPlaylist(pid: Long, trackId: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "PlaylistAdd").put("pid", pid).put("track_id", trackId)))
    }

    suspend fun removeTrackFromPlaylist(pid: Long, trackId: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "PlaylistRemove").put("pid", pid).put("track_id", trackId)))
    }

    suspend fun saveQueueAsPlaylist(name: String): Boolean {
        return isOk(dispatch(JSONObject().put("type", "PlaylistSave").put("name", name)))
    }

    suspend fun loadPlaylist(pid: Long, play: Boolean = true, replace: Boolean = true): Boolean {
        val res = dispatch(
            JSONObject()
                .put("type", "PlaylistLoad")
                .put("pid", pid)
                .put("play", play)
                .put("replace", replace),
        ) ?: return false
        return res.optString("type") == "PlaylistLoaded" || isOk(res)
    }

    /** Ensures the dedicated SQLite `"Favorites"` playlist exists and returns its `pid`. */
    suspend fun ensureFavoritesPlaylistId(): Long? {
        val existing = listPlaylists()?.firstOrNull { it.name.equals(FAVORITES_PLAYLIST_NAME, ignoreCase = true) }
        if (existing != null && existing.id > 0L) return existing.id
        return createPlaylist(FAVORITES_PLAYLIST_NAME, smartQuery = "")
    }

    suspend fun getFavoriteTrackIds(): Set<Long> {
        val pid = listPlaylists()?.firstOrNull { it.name.equals(FAVORITES_PLAYLIST_NAME, ignoreCase = true) }?.id
            ?: return emptySet()
        return getPlaylistTracks(pid)?.mapTo(HashSet()) { it.id } ?: emptySet()
    }

    suspend fun toggleFavorite(trackId: Long, currentlyFavorite: Boolean): Boolean {
        if (trackId == 0L) return false
        val pid = ensureFavoritesPlaylistId() ?: return false
        return if (currentlyFavorite) {
            removeTrackFromPlaylist(pid, trackId)
        } else {
            addTrackToPlaylist(pid, trackId)
        }
    }

    // ---- Library, Tags, Ratings, Maintenance -----------------------------

    suspend fun scanDirectory(path: String): Int {
        val res = dispatch(
            JSONObject()
                .put("type", "LibraryScan")
                .put("path", path)
                .put("full_hash", false),
        ) ?: return 0
        return res.optInt("added", 0)
    }

    suspend fun libraryAdd(path: String, recursive: Boolean = false): Boolean {
        if (path.isBlank()) return false
        val res = dispatch(
            JSONObject()
                .put("type", "LibraryAdd")
                .put("path", path)
                .put("recursive", recursive),
        )
        return isOk(res) || res?.optString("type") == "ScanReport"
    }

    suspend fun removeLibraryTrack(trackIdOrPath: String): Boolean {
        return isOk(dispatch(JSONObject().put("type", "LibraryRemove").put("query", trackIdOrPath)))
    }

    suspend fun listTracks(
        query: String = "",
        limit: Int = 250,
        offset: Int = 0,
        sort: String? = null,
        order: String? = null,
        rating: Int? = null,
    ): List<TrackItem>? {
        val cmd = if (query.isNotBlank() && sort == null && rating == null) {
            JSONObject()
                .put("type", "LibrarySearch")
                .put("query", query)
                .put("limit", limit)
        } else {
            JSONObject()
                .put("type", "LibraryList")
                .put("limit", limit)
                .put("offset", offset)
                .apply {
                    if (query.isNotBlank()) put("query", query)
                    if (!sort.isNullOrBlank()) put("sort", sort)
                    if (!order.isNullOrBlank()) put("order", order)
                    if (rating != null) put("rating", rating)
                }
        }
        val res = dispatch(cmd) ?: return null
        return parseTrackArray(res.optJSONArray("tracks"))
    }

    suspend fun rateTrack(trackId: Long, rating: Int): Boolean {
        if (trackId == 0L) return false
        val res = dispatch(
            JSONObject()
                .put("type", "TrackRate")
                .put("track_id", trackId)
                .put("rating", rating.coerceIn(0, 5)),
        )
        return isOk(res)
    }

    suspend fun editTag(trackId: Long, field: String, value: String): Boolean {
        val res = dispatch(
            JSONObject()
                .put("type", "TagEdit")
                .put("id", trackId)
                .put("field", field)
                .put("value", value),
        )
        return isOk(res)
    }

    suspend fun getTrackTag(trackId: Long? = null, path: String? = null): TrackItem? {
        val cmd = JSONObject().put("type", "TagGet").put("cover", false)
        if (trackId != null && trackId != 0L) cmd.put("id", trackId)
        if (!path.isNullOrBlank()) cmd.put("path", path)
        val res = dispatch(cmd) ?: return null
        val tObj = res.optJSONObject("track") ?: return null
        return parseTrackObject(tObj)
    }

    suspend fun getCurrentTrackInfo(): TrackItem? {
        val res = dispatch(JSONObject().put("type", "Info")) ?: return null
        if (res.optString("type") != "TrackInfo") return null
        val tObj = res.optJSONObject("track") ?: return null
        return parseTrackObject(tObj).copy(
            playCount = res.optLong("play_count", tObj.optLong("play_count", 0L)),
            lastPlayedEpoch = res.optLong("last_played", tObj.optLong("last_played", 0L)),
        )
    }

    suspend fun runLibraryAnalyze(reanalyze: Boolean = false): String {
        val res = dispatch(
            JSONObject()
                .put("type", "LibraryAnalyze")
                .put("reanalyze", reanalyze),
        ) ?: return "Analyze failed"
        if (res.optString("type") != "AnalyzeReport") return "Analyze failed"
        return "Analyzed ${res.optInt("analyzed", 0)}/${res.optInt("tracks", 0)} (skipped ${res.optInt("skipped", 0)}, failed ${res.optInt("failed", 0)})"
    }

    suspend fun runLibraryMaintenance(action: String = "check", dryRun: Boolean = true): String {
        val res = dispatch(
            JSONObject()
                .put("type", "LibraryMaintenance")
                .put("action", action)
                .put("dry_run", dryRun)
                .put("library_id", 0),
        ) ?: return "Maintenance failed"
        if (res.optString("type") != "LibraryMaintenanceReport") return "Maintenance failed"
        val missing = res.optJSONArray("missing_tracks")?.length() ?: 0
        val dupGroups = res.optInt("duplicate_groups", 0)
        val checked = res.optInt("tracks_checked", 0)
        return "Checked $checked tracks · $missing missing · $dupGroups duplicate groups"
    }

    // ---- Stats & History -------------------------------------------------

    suspend fun getLibraryStats(topN: Int = 5): LibraryStatsState? {
        val cmd = JSONObject()
            .put("type", "LibraryStats")
            .put("top_tracks", topN)
            .put("top_albums", topN)
            .put("top_artists", topN)
            .put("top_genres", topN)
        val res = dispatch(cmd) ?: return null
        if (res.optString("type") != "LibraryStats") return null
        fun parseRanks(key: String): List<StatRankItem> {
            val arr = res.optJSONArray(key) ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        StatRankItem(
                            name = o.optString("name", "Unknown").ifBlank { "Unknown" },
                            trackCount = o.optInt("track_count", 0),
                            totalPlays = o.optLong("total_plays", 0L),
                        ),
                    )
                }
            }
        }
        return LibraryStatsState(
            totalTracks = res.optInt("tracks", 0),
            totalQueues = res.optInt("queues", 0),
            totalPlaylists = res.optInt("playlists", 0),
            totalDurationMs = res.optLong("total_duration_ms", 0L),
            totalPlayTimeMs = res.optLong("total_play_time_ms", 0L),
            topTracks = parseTrackArray(res.optJSONArray("top_tracks")),
            topArtists = parseRanks("top_artists"),
            topAlbums = parseRanks("top_albums"),
            topGenres = parseRanks("top_genres"),
        )
    }

    suspend fun listHistory(limit: Int = 80): List<HistoryEntryItem>? {
        val res = dispatch(JSONObject().put("type", "HistoryList").put("limit", limit)) ?: return null
        if (res.optString("type") != "History") return null
        val arr = res.optJSONArray("entries") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    HistoryEntryItem(
                        id = o.optLong("id", i.toLong()),
                        trackId = o.optLong("track_id", 0L),
                        title = o.optString("title", "").ifBlank { o.optString("path", "Unknown").substringAfterLast('/') },
                        artist = o.optString("artist", "Unknown Artist").ifBlank { "Unknown Artist" },
                        path = o.optString("path", ""),
                        durationSec = o.optDouble("duration", 0.0),
                        startedAt = o.optLong("started_at", 0L),
                        completionPct = o.optDouble("completion_pct", 0.0).toFloat(),
                    ),
                )
            }
        }
    }

    suspend fun clearHistory(): Boolean = isOk(dispatch(JSONObject().put("type", "HistoryClear")))

    // ---- Lyrics & Bookmarks ----------------------------------------------

    suspend fun getLyrics(trackId: Long): List<String>? {
        if (trackId == 0L) return null
        val res = dispatch(JSONObject().put("type", "LyricsGet").put("track_id", trackId)) ?: return null
        if (res.optString("type") != "Lyrics") return emptyList()
        val text = res.optString("lrc_text", "")
        if (text.isBlank()) return emptyList()
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** Global bookmarks when [trackId] is null (enabled via `BookmarkStore::listAll()`). */
    suspend fun listBookmarks(trackId: Long? = null, knownTracks: Map<Long, TrackItem> = emptyMap()): List<BookmarkItem>? {
        val cmd = JSONObject().put("type", "BookmarkList")
        if (trackId != null && trackId != 0L) cmd.put("track_id", trackId)
        val res = dispatch(cmd) ?: return null
        if (res.optString("type") != "Bookmarks") return null
        val arr = res.optJSONArray("entries") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val tid = obj.optLong("track_id", 0L)
                val trackTitle = knownTracks[tid]?.title?.takeIf { it.isNotBlank() } ?: "Track #$tid"
                add(
                    BookmarkItem(
                        id = obj.optLong("id", i.toLong()),
                        trackId = tid,
                        trackTitle = trackTitle,
                        positionSec = obj.optLong("position_ms", 0L) / 1000.0,
                        note = obj.optString("note", ""),
                    ),
                )
            }
        }
    }

    suspend fun addBookmark(trackId: Long, positionSec: Double, note: String = ""): Boolean {
        val cmd = JSONObject()
            .put("type", "BookmarkAdd")
            .put("track_id", trackId)
            .put("position_ms", (positionSec * 1000.0).toLong())
            .put("note", note)
        return isOk(dispatch(cmd))
    }

    suspend fun removeBookmark(id: Long): Boolean {
        return isOk(dispatch(JSONObject().put("type", "BookmarkRemove").put("id", id)))
    }

    suspend fun gotoBookmark(id: Long): Boolean {
        val res = dispatch(JSONObject().put("type", "BookmarkGoto").put("id", id)) ?: return false
        return res.optString("type") == "Status" || isOk(res)
    }

    // ---- Build Info & Helpers --------------------------------------------

    suspend fun getBuildInfoJson(): String? {
        val res = dispatch(JSONObject().put("type", "BuildInfoReq")) ?: return null
        return res.toString(2)
    }

    private fun parseTrackArray(arr: JSONArray?): List<TrackItem> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseTrackObject(obj))
            }
        }
    }

    private fun parseTrackObject(obj: JSONObject): TrackItem {
        val path = obj.optString("path", "")
        val ext = path.substringAfterLast('.', "").uppercase()
        val sr = obj.optInt("sample_rate", 0)
        val br = obj.optInt("bitrate", 0)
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
        val rgTrack = obj.optDouble("replay_gain_track", 0.0).toFloat()
        val rgAlbum = obj.optDouble("replay_gain_album", 0.0).toFloat()
        return TrackItem(
            id = obj.optLong("id", 0L),
            title = obj.optString("title", "").ifBlank { path.substringAfterLast('/').ifBlank { "Unknown" } },
            artist = obj.optString("artist", "").ifBlank { "Unknown Artist" },
            album = obj.optString("album", "").ifBlank { "Unknown Album" },
            durationSec = obj.optDouble("duration", obj.optDouble("duration_sec", 0.0)),
            formatLabel = formatLabel,
            replayGainDb = rgTrack.takeIf { it != 0f },
            replayGainAlbumDb = rgAlbum.takeIf { it != 0f },
            path = path,
            albumArtist = obj.optString("album_artist", ""),
            genre = obj.optString("genre", ""),
            year = obj.optInt("year", 0),
            trackNum = obj.optInt("track_num", 0),
            discNum = obj.optInt("disc_num", 0),
            sampleRate = sr,
            channels = obj.optInt("channels", 0),
            bitrate = br,
            fileSizeBytes = obj.optLong("size", 0L),
            rating = obj.optInt("rating", 0),
            playCount = obj.optLong("play_count", 0L),
            lastPlayedEpoch = obj.optLong("last_played", 0L),
            dateAddedEpoch = obj.optLong("date_added", 0L),
        )
    }

    fun crossfeedFromOrdinal(ordinal: Int): CrossfeedPreset =
        CrossfeedPreset.entries.getOrElse(ordinal) { CrossfeedPreset.OFF }
}
