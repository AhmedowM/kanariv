package com.kanariv.shared.data

import com.kanariv.shared.ui.state.AudioFeaturesSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Raw-PCM reactivity snapshot returned alongside spectrum bands by `VisualizerFrameReq`.
 */
data class VisualizerSignalsSnapshot(
    val bassEnergy: Float = 0f,
    val bassPunch: Float = 0f,
    val midPunch: Float = 0f,
    val highEnergy: Float = 0f,
    val overallEnergy: Float = 0f,
)

/**
 * High-frequency playback telemetry isolated from [com.kanariv.shared.ui.state.KanarivUiState]
 * so position ticks, live audio analysis frames, and 60 FPS Cava visualizer frames only recompose
 * the specific seekbar/time, mini-player progress strip, synced lyrics, analyzer, and visualizer
 * composables — never the backdrop or navigation shell.
 */
object PlaybackTelemetry {
    private val _positionSec = MutableStateFlow(0.0)
    val positionSec: StateFlow<Double> = _positionSec.asStateFlow()

    private val _durationSec = MutableStateFlow(0.0)
    val durationSec: StateFlow<Double> = _durationSec.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _spectrumBands = MutableStateFlow(FloatArray(28) { 0.04f })
    val spectrumBands: StateFlow<FloatArray> = _spectrumBands.asStateFlow()

    private val _visualizerSignals = MutableStateFlow<VisualizerSignalsSnapshot?>(null)
    val visualizerSignals: StateFlow<VisualizerSignalsSnapshot?> = _visualizerSignals.asStateFlow()

    private val _audioFeatures = MutableStateFlow<AudioFeaturesSnapshot?>(null)
    val audioFeatures: StateFlow<AudioFeaturesSnapshot?> = _audioFeatures.asStateFlow()

    private val _previewPositionSec = MutableStateFlow(0.0)
    val previewPositionSec: StateFlow<Double> = _previewPositionSec.asStateFlow()

    private val _previewDurationSec = MutableStateFlow(0.0)
    val previewDurationSec: StateFlow<Double> = _previewDurationSec.asStateFlow()

    fun updatePlayback(positionSec: Double, durationSec: Double, isPlaying: Boolean) {
        _positionSec.value = positionSec.coerceAtLeast(0.0)
        if (durationSec > 0.0) {
            _durationSec.value = durationSec
        } else if (!isPlaying) {
            _durationSec.value = 0.0
        }
        _isPlaying.value = isPlaying
    }

    fun updatePreview(positionSec: Double, durationSec: Double) {
        _previewPositionSec.value = positionSec.coerceAtLeast(0.0)
        _previewDurationSec.value = durationSec.coerceAtLeast(0.0)
    }

    fun updateSpectrum(bands: FloatArray) {
        _spectrumBands.value = bands
    }

    fun updateVisualizerFrame(bands: FloatArray, signals: VisualizerSignalsSnapshot?) {
        _spectrumBands.value = bands
        _visualizerSignals.value = signals
    }

    fun updateAudioFeatures(snapshot: AudioFeaturesSnapshot?) {
        _audioFeatures.value = snapshot
    }

    fun reset() {
        _positionSec.value = 0.0
        _durationSec.value = 0.0
        _isPlaying.value = false
        _spectrumBands.value = FloatArray(28) { 0.04f }
        _visualizerSignals.value = null
        _audioFeatures.value = null
        _previewPositionSec.value = 0.0
        _previewDurationSec.value = 0.0
    }
}
