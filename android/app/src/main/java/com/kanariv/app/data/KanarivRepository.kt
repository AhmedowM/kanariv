package com.kanariv.app.data

import com.kanariv.app.KanarivBridge
import com.kanariv.app.ui.state.CrossfeedPreset
import com.kanariv.app.ui.state.DspState
import com.kanariv.app.ui.state.QueueSummary
import com.kanariv.app.ui.state.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Coroutine-safe repository calling Kanariv's in-process daemon via [KanarivBridge.dispatchJson].
 * Zero external JSON libraries required — uses Android's built-in `org.json`.
 */
object KanarivRepository {

    private suspend fun dispatch(payload: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        if (!KanarivBridge.isDaemonRunning()) return@withContext null
        runCatching {
            val raw = KanarivBridge.dispatchJson(payload.toString())
            if (raw.isNullOrBlank()) null else JSONObject(raw)
        }.getOrNull()
    }

    /** Fetch downsampled waveform overview peaks for the active track (or given path). */
    suspend fun getWaveform(path: String? = null, buckets: Int = 48): List<Float>? {
        val cmd = JSONObject().put("type", "WaveformGet").put("buckets", buckets)
        if (!path.isNullOrBlank()) cmd.put("path", path)
        val res = dispatch(cmd) ?: return null
        val arr = res.optJSONArray("peaks") ?: res.optJSONArray("buckets") ?: return null
        return List(arr.length()) { i -> arr.optDouble(i, 0.25).toFloat().coerceIn(0f, 1f) }
    }

    /** Fetch all saved named EQ presets. */
    suspend fun listEqPresets(): List<String>? {
        val res = dispatch(JSONObject().put("type", "EqPresetList")) ?: return null
        val arr = res.optJSONArray("presets") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                val name = when (item) {
                    is JSONObject -> item.optString("name")
                    is String -> item
                    else -> ""
                }
                if (name.isNotBlank()) add(name)
            }
        }
    }

    /** Apply full inline DSP state live and persist it. */
    suspend fun setDsp(dsp: DspState): Boolean {
        val gains = JSONArray().apply {
            dsp.graphicBandsDb.forEach { put(it.toDouble()) }
        }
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

    /** Load a named EQ preset by name. */
    suspend fun loadEqPreset(name: String): Boolean {
        val res = dispatch(JSONObject().put("type", "EqPresetLoad").put("name", name)) ?: return false
        return res.optBoolean("ok", true)
    }

    /** List all queues for Musicolet-style multi-queue switching. */
    suspend fun listQueues(): List<QueueSummary>? {
        val res = dispatch(JSONObject().put("type", "QueueList")) ?: return null
        val arr = res.optJSONArray("queues") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    QueueSummary(
                        id = obj.optLong("id", i.toLong()),
                        name = obj.optString("name", "Queue ${i + 1}"),
                        trackCount = obj.optInt("count", obj.optInt("track_count", 0)),
                    ),
                )
            }
        }
    }

    /** Create a new named queue. */
    suspend fun createQueue(name: String): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueCreate").put("name", name)) ?: return false
        return res.optBoolean("ok", true)
    }

    /** Switch active queue by ID. */
    suspend fun switchQueue(id: Long): Boolean {
        val res = dispatch(JSONObject().put("type", "QueueSwitch").put("id", id)) ?: return false
        return res.optBoolean("ok", true)
    }

    /** Search or list library tracks via FTS5. */
    suspend fun listTracks(query: String = "", limit: Int = 100): List<TrackItem>? {
        val cmd = if (query.isBlank()) {
            JSONObject().put("type", "LibraryList").put("limit", limit)
        } else {
            JSONObject().put("type", "LibrarySearch").put("query", query).put("limit", limit)
        }
        val res = dispatch(cmd) ?: return null
        val arr = res.optJSONArray("tracks") ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    TrackItem(
                        id = obj.optLong("id", i.toLong()),
                        title = obj.optString("title", "Unknown"),
                        artist = obj.optString("artist", "Unknown Artist"),
                        album = obj.optString("album", "Unknown Album"),
                        durationSec = obj.optDouble("duration", 0.0),
                        path = obj.optString("path", ""),
                    ),
                )
            }
        }
    }

    /** Fetch daemon build provenance JSON for Settings -> About. */
    suspend fun getBuildInfoJson(): String? {
        val res = dispatch(JSONObject().put("type", "BuildInfoReq")) ?: return null
        return res.toString(2)
    }

    /** Convert native crossfeed preset integer ordinal safely. */
    fun crossfeedFromOrdinal(ordinal: Int): CrossfeedPreset =
        CrossfeedPreset.entries.getOrElse(ordinal) { CrossfeedPreset.OFF }
}
