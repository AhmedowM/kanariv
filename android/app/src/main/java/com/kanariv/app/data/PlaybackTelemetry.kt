package com.kanariv.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * High-frequency playback telemetry isolated from [com.kanariv.app.ui.state.KanarivUiState]
 * so position ticks and 60 FPS Cava visualizer frames only recompose the specific
 * seekbar/time and visualizer composables — never the backdrop or navigation shell.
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

    fun updatePlayback(positionSec: Double, durationSec: Double, isPlaying: Boolean) {
        _positionSec.value = positionSec
        if (durationSec > 0.0) _durationSec.value = durationSec
        _isPlaying.value = isPlaying
    }

    fun updateSpectrum(bands: FloatArray) {
        _spectrumBands.value = bands
    }
}
