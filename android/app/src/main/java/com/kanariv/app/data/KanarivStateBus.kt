package com.kanariv.app.data

import android.graphics.Bitmap
import android.media.session.PlaybackState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Snapshot of live playback events pushed from [com.kanariv.app.KanarivService].
 */
data class DaemonSnapshot(
    val running: Boolean = false,
    val trackId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artwork: Bitmap? = null,
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val shuffle: Boolean = false,
    val repeatOrdinal: Int = 0,
)

/**
 * Process-local reactive bridge between the foreground service and Compose UI.
 */
object KanarivStateBus {
    private val _state = MutableStateFlow(DaemonSnapshot())
    val state: StateFlow<DaemonSnapshot> = _state.asStateFlow()

    @JvmStatic
    fun setRunning(running: Boolean) {
        _state.update { it.copy(running = running) }
    }

    @JvmStatic
    fun updateMetadata(
        trackId: Long,
        title: String?,
        artist: String?,
        album: String?,
        artwork: Bitmap?,
    ) {
        _state.update {
            it.copy(
                trackId = trackId,
                title = title.orEmpty(),
                artist = artist.orEmpty(),
                album = album.orEmpty(),
                artwork = artwork,
            )
        }
    }

    @JvmStatic
    fun updatePlaybackState(androidState: Int, positionSec: Double, durationSec: Double) {
        _state.update {
            it.copy(
                isPlaying = androidState == PlaybackState.STATE_PLAYING,
                positionSec = positionSec.coerceAtLeast(0.0),
                durationSec = durationSec.coerceAtLeast(0.0),
            )
        }
    }

    @JvmStatic
    fun updatePlaybackMode(shuffle: Boolean, repeatOrdinal: Int) {
        _state.update { it.copy(shuffle = shuffle, repeatOrdinal = repeatOrdinal) }
    }
}
