package com.kanariv.shared.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs

/**
 * Secondary Smart Audio DSP visualizer powered by `AudioFeaturesReq`
 * (HPSS harmonic/percussive split, 6-band envelopes, spectral centroid, and
 * smoothly filtered kick/snare/hi-hat onset envelopes).
 *
 * Runs **alongside** [CavaVisualizer] at 60 FPS with zero parent recompositions and reused buffers:
 * - [SecondaryVisualizerStyle.EDGE_HALO]: Smooth, vibrant curved left/right edge aura.
 * - [SecondaryVisualizerStyle.FLUID_MESH]: Lush swirling chromatic harmonic color blobs.
 * - [SecondaryVisualizerStyle.BARS] / [SecondaryVisualizerStyle.LIQUID_WAVE] / [SecondaryVisualizerStyle.SILK_WAVES]:
 *   Any primary visualizer form re-driven by the HPSS harmonic/percussive split & spectral tint!
 *
 * Automatically disabled in [MotionMode.REDUCED] and [MotionMode.OFF].
 */
@Composable
fun SmartAudioVisualizer(
    style: SecondaryVisualizerStyle,
    intensity: Float,
    mirrored: Boolean = false,
    modifier: Modifier = Modifier,
    liveFromTelemetry: Boolean = true,
) {
    if (style == SecondaryVisualizerStyle.OFF) return
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    if (motionMode != MotionMode.FULL) return

    val clampedIntensity = intensity.coerceIn(0f, 1f)
    val accent = tokens.accent
    val palette = remember(accent, tokens.isDark) { VisualizerPalette.forAccent(accent, tokens.isDark) }
    val warmColor = palette.warm
    val coolColor = palette.cool
    val violetColor = palette.violet

    val harmonicSmooth = remember { FloatArray(6) { 0.14f } }
    val percussiveSmooth = remember { FloatArray(6) { 0.08f } }
    val hpssBands24 = remember { FloatArray(24) { 0.08f } }
    // Smoothly filtered scalars: 0=kick, 1=snare, 2=hat, 3=centroidNorm, 4=phaseRad
    val stateScalars = remember { FloatArray(5) { if (it == 3) 0.4f else 0f } }
    var frameTick by remember { mutableIntStateOf(0) }
    val wavePath = remember { Path() }
    val waveFill = remember { Path() }
    val spectrumCache = remember { SpectrumBrushCache() }
    val edgeHaloCache = remember(accent, warmColor, coolColor, violetColor) {
        EdgeHaloBrushCache(accent, warmColor, coolColor, violetColor)
    }
    val fluidMeshCache = remember(accent, warmColor, coolColor, violetColor) {
        FluidMeshBrushCache(accent, warmColor, coolColor, violetColor)
    }

    if (liveFromTelemetry) {
        LaunchedEffect(style) {
            var lastNanos = 0L
            while (true) {
                var shouldSuspendUntilPlaying = false
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val snap = PlaybackTelemetry.audioFeatures.value
                    val playing = PlaybackTelemetry.isPlaying.value && snap != null && snap.active
                    var changed = false

                    val isAmbient = style == SecondaryVisualizerStyle.EDGE_HALO || style == SecondaryVisualizerStyle.FLUID_MESH

                    for (i in 0 until 6) {
                        val hTarget = if (playing) snap.harmonicBands.getOrElse(i) { snap.bands.getOrElse(i) { 0.04f } }.coerceIn(0f, 1f) else 0f
                        val pTarget = if (playing) snap.percussiveBands.getOrElse(i) { 0.02f }.coerceIn(0f, 1f) else 0f
                        val hRate = if (isAmbient) {
                            if (hTarget > harmonicSmooth[i]) 12f else 3.8f
                        } else {
                            if (hTarget > harmonicSmooth[i]) 14f else 5.2f
                        }
                        val pRate = if (isAmbient) {
                            if (pTarget > percussiveSmooth[i]) 16f else 4.5f
                        } else {
                            if (pTarget > percussiveSmooth[i]) 22f else 9.5f
                        }
                        val hNext = harmonicSmooth[i] + (hTarget - harmonicSmooth[i]) * (dt * hRate).coerceIn(0f, 1f)
                        val pNext = percussiveSmooth[i] + (pTarget - percussiveSmooth[i]) * (dt * pRate).coerceIn(0f, 1f)
                        if (abs(hNext - harmonicSmooth[i]) > 0.0005f || abs(pNext - percussiveSmooth[i]) > 0.0005f) changed = true
                        harmonicSmooth[i] = hNext
                        percussiveSmooth[i] = pNext
                    }

                    // Responsive onset strength targets for punchy musical contrast without binary flicker
                    val kickTarget = if (playing) {
                        maxOf(snap.kickStrength, if (snap.kickTriggered) 0.96f else 0f).coerceIn(0f, 1f)
                    } else 0f
                    val snareTarget = if (playing) {
                        maxOf(snap.snareStrength, if (snap.snareTriggered) 0.92f else 0f).coerceIn(0f, 1f)
                    } else 0f
                    val hatTarget = if (playing) {
                        maxOf(snap.hatStrength, if (snap.hatTriggered) 0.88f else 0f).coerceIn(0f, 1f)
                    } else 0f

                    val kickRate = if (kickTarget > stateScalars[0]) 15f else 4.2f
                    val snareRate = if (snareTarget > stateScalars[1]) 16f else 4.8f
                    val hatRate = if (hatTarget > stateScalars[2]) 18f else 5.5f

                    val kickNext = stateScalars[0] + (kickTarget - stateScalars[0]) * (dt * kickRate).coerceIn(0f, 1f)
                    val snareNext = stateScalars[1] + (snareTarget - stateScalars[1]) * (dt * snareRate).coerceIn(0f, 1f)
                    val hatNext = stateScalars[2] + (hatTarget - stateScalars[2]) * (dt * hatRate).coerceIn(0f, 1f)

                    val centroidTarget = if (playing) ((snap.centroidHz - 400f) / 4200f).coerceIn(0f, 1f) else 0.4f
                    val centroidNext = stateScalars[3] + (centroidTarget - stateScalars[3]) * (dt * 3.5f).coerceIn(0f, 1f)
                    val phaseSpeed = if (isAmbient) 1.45f else 1.8f
                    val phaseNext = if (playing) {
                        (stateScalars[4] + dt * phaseSpeed) % (200f * PI.toFloat())
                    } else {
                        stateScalars[4]
                    }

                    // Interpolate 6-band HPSS harmonic/percussive mix into 24 smooth bands for spectrum-style secondaries.
                    for (i in 0 until 24) {
                        val frac = i.toFloat() / 23f
                        val sym = 1f - abs(frac * 2f - 1f)
                        val pos = sym * 5f
                        val b0 = pos.toInt().coerceIn(0, 5)
                        val b1 = (b0 + 1).coerceIn(0, 5)
                        val t = pos - b0
                        val hVal = harmonicSmooth[b0] * (1f - t) + harmonicSmooth[b1] * t
                        val pVal = percussiveSmooth[b0] * (1f - t) + percussiveSmooth[b1] * t
                        val boost = when {
                            b0 <= 1 -> kickNext * 0.28f
                            b0 <= 3 -> snareNext * 0.26f
                            else -> hatNext * 0.24f
                        }
                        hpssBands24[i] = (hVal * 0.72f + pVal * 0.38f + boost).coerceIn(0.04f, 1f)
                    }

                    if (abs(kickNext - stateScalars[0]) > 0.0005f ||
                        abs(snareNext - stateScalars[1]) > 0.0005f ||
                        abs(hatNext - stateScalars[2]) > 0.0005f ||
                        playing
                    ) {
                        changed = true
                    }
                    stateScalars[0] = kickNext
                    stateScalars[1] = snareNext
                    stateScalars[2] = hatNext
                    stateScalars[3] = centroidNext
                    stateScalars[4] = phaseNext

                    if (changed) {
                        frameTick++
                    } else if (!PlaybackTelemetry.isPlaying.value) {
                        shouldSuspendUntilPlaying = true
                    }
                }
                if (shouldSuspendUntilPlaying) {
                    PlaybackTelemetry.isPlaying.first { it }
                    lastNanos = 0L
                }
            }
        }
    }

    Canvas(modifier = modifier.clipToBounds()) {
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        val kick = stateScalars[0]
        val snare = stateScalars[1]
        val hat = stateScalars[2]
        val centroidNorm = stateScalars[3]
        val phase = stateScalars[4]

        val spectralColor = lerp(warmColor, coolColor, centroidNorm)
        val bass = (harmonicSmooth[0] + harmonicSmooth[1]) * 0.5f
        val mids = (harmonicSmooth[2] + harmonicSmooth[3]) * 0.5f
        val highs = (harmonicSmooth[4] + harmonicSmooth[5]) * 0.5f

        when (style) {
            SecondaryVisualizerStyle.OFF -> Unit

            SecondaryVisualizerStyle.EDGE_HALO -> {
                val leftEnergy = (bass * 0.55f + kick * 0.65f).coerceIn(0f, 1f)
                val rightEnergy = ((mids * 0.40f + highs * 0.30f) + (snare * 0.45f + hat * 0.35f)).coerceIn(0f, 1f)
                drawCurvedEdgeHalo(
                    leftEnergy = leftEnergy,
                    rightEnergy = rightEnergy,
                    phase = phase,
                    brushCache = edgeHaloCache,
                    intensity = clampedIntensity,
                    isDark = tokens.isDark,
                )
            }

            SecondaryVisualizerStyle.FLUID_MESH -> {
                drawVibrantFluidMesh(
                    bass = (bass * 0.7f + kick * 0.55f).coerceIn(0f, 1f),
                    mids = (mids * 0.7f + snare * 0.50f).coerceIn(0f, 1f),
                    highs = (highs * 0.7f + hat * 0.45f).coerceIn(0f, 1f),
                    phase = phase,
                    brushCache = fluidMeshCache,
                    intensity = clampedIntensity,
                    isDark = tokens.isDark,
                )
            }

            SecondaryVisualizerStyle.BARS,
            SecondaryVisualizerStyle.LIQUID_WAVE,
            SecondaryVisualizerStyle.SILK_WAVES,
            -> {
                val mappedForm = when (style) {
                    SecondaryVisualizerStyle.BARS -> CavaStyle.BARS
                    SecondaryVisualizerStyle.LIQUID_WAVE -> CavaStyle.LIQUID_WAVE
                    else -> CavaStyle.SILK_WAVES
                }
                // Fill the exact horizon container provided by NowPlayingScreen (aligned to cover bottom!)
                drawSpectrumForm(
                    style = mappedForm,
                    bandCount = hpssBands24.size,
                    ampAt = { i -> hpssBands24[i] },
                    peakAt = { i -> hpssBands24[i] },
                    mirrored = mirrored,
                    showPeakCaps = false,
                    phase = phase,
                    primaryColor = spectralColor,
                    secondaryColor = coolColor,
                    warmColor = warmColor,
                    alpha = (clampedIntensity * 0.82f).coerceIn(0.15f, 0.88f),
                    isSecondaryLayer = true,
                    linePath = wavePath,
                    fillPath = waveFill,
                    brushCache = spectrumCache,
                    regionHeight = h,
                )
            }
        }
    }
}
