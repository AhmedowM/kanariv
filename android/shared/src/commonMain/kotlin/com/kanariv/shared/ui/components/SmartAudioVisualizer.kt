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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Secondary Smart Audio DSP visualizer powered by `AudioFeaturesReq`
 * (HPSS harmonic/percussive split, 6-band envelopes, spectral centroid, and
 * kick/snare/hi-hat onset detectors).
 *
 * Designed to run **alongside** [CavaVisualizer] at 60 FPS with zero parent
 * recompositions and reused [Path] buffers:
 * - [SecondaryVisualizerStyle.AURORA_PULSE]: Beat/kick-reactive harmonic aurora & percussive pulse rings.
 * - [SecondaryVisualizerStyle.RIBBON_SPARKS]: Edge-to-edge harmonic ribbon wave + percussive onset sparks.
 * - [SecondaryVisualizerStyle.BOTH]: Renders both complementary DSP layers together.
 */
@Composable
fun SmartAudioVisualizer(
    style: SecondaryVisualizerStyle,
    intensity: Float,
    modifier: Modifier = Modifier,
    liveFromTelemetry: Boolean = true,
) {
    if (style == SecondaryVisualizerStyle.OFF) return
    val tokens = LocalKanarivTokens.current
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) return

    val clampedIntensity = intensity.coerceIn(0.2f, 1f)
    val accent = tokens.accent
    val warmColor = if (tokens.isDark) Color(0xFFF5B553) else Color(0xFFD97706)
    val coolColor = if (tokens.isDark) Color(0xFF7EA6FF) else Color(0xFF2563EB)

    // Smoothed DSP state updated inside withFrameNanos without allocating per frame.
    val harmonicSmooth = remember { FloatArray(6) { 0.12f } }
    val percussiveSmooth = remember { FloatArray(6) { 0.08f } }
    val stateScalars = remember { FloatArray(7) } // 0=kickPulse, 1=snarePulse, 2=hatSpark, 3=centroidNorm, 4=harmonicEnergy, 5=phaseRad, 6=kickRing
    var frameTick by remember { mutableIntStateOf(0) }
    val wavePath = remember { Path() }
    val waveFill = remember { Path() }

    if (liveFromTelemetry) {
        LaunchedEffect(style) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val snap = PlaybackTelemetry.audioFeatures.value
                    val playing = PlaybackTelemetry.isPlaying.value && snap != null && snap.active
                    var changed = false

                    for (i in 0 until 6) {
                        val hTarget = if (playing) snap!!.harmonicBands.getOrElse(i) { snap.bands.getOrElse(i) { 0.1f } }.coerceIn(0.04f, 1f) else 0.04f
                        val pTarget = if (playing) snap!!.percussiveBands.getOrElse(i) { 0.04f }.coerceIn(0.02f, 1f) else 0.02f
                        val hRate = if (hTarget > harmonicSmooth[i]) 14f else 5.5f
                        val pRate = if (pTarget > percussiveSmooth[i]) 26f else 11f
                        val hNext = harmonicSmooth[i] + (hTarget - harmonicSmooth[i]) * (dt * hRate).coerceIn(0f, 1f)
                        val pNext = percussiveSmooth[i] + (pTarget - percussiveSmooth[i]) * (dt * pRate).coerceIn(0f, 1f)
                        if (abs(hNext - harmonicSmooth[i]) > 0.001f || abs(pNext - percussiveSmooth[i]) > 0.001f) changed = true
                        harmonicSmooth[i] = hNext
                        percussiveSmooth[i] = pNext
                    }

                    val kickHit = playing && (snap!!.kickTriggered || snap.kickStrength > 0.58f)
                    val snareHit = playing && (snap!!.snareTriggered || snap.snareStrength > 0.52f)
                    val hatHit = playing && (snap!!.hatTriggered || snap.hatStrength > 0.48f)

                    val kickNext = if (kickHit) 1f else (stateScalars[0] - dt * 3.2f).coerceAtLeast(0f)
                    val snareNext = if (snareHit) 1f else (stateScalars[1] - dt * 4.5f).coerceAtLeast(0f)
                    val hatNext = if (hatHit) 1f else (stateScalars[2] - dt * 6.0f).coerceAtLeast(0f)
                    val centroidTarget = if (playing) ((snap!!.centroidHz - 400f) / 4200f).coerceIn(0f, 1f) else 0.4f
                    val centroidNext = stateScalars[3] + (centroidTarget - stateScalars[3]) * (dt * 4f).coerceIn(0f, 1f)
                    val harmTarget = if (playing) snap!!.harmonicEnergy.coerceIn(0f, 1f) else 0f
                    val harmNext = stateScalars[4] + (harmTarget - stateScalars[4]) * (dt * 8f).coerceIn(0f, 1f)
                    val phaseNext = (stateScalars[5] + dt * (if (playing) 1.8f else 0.2f)) % (2f * PI.toFloat())
                    val ringNext = if (kickHit && stateScalars[6] > 0.55f) 0f else (stateScalars[6] + dt * 1.45f).coerceAtMost(1f)

                    if (abs(kickNext - stateScalars[0]) > 0.001f ||
                        abs(snareNext - stateScalars[1]) > 0.001f ||
                        abs(hatNext - stateScalars[2]) > 0.001f ||
                        abs(harmNext - stateScalars[4]) > 0.001f ||
                        playing
                    ) {
                        changed = true
                    }
                    stateScalars[0] = kickNext
                    stateScalars[1] = snareNext
                    stateScalars[2] = hatNext
                    stateScalars[3] = centroidNext
                    stateScalars[4] = harmNext
                    stateScalars[5] = phaseNext
                    stateScalars[6] = ringNext

                    if (changed) frameTick++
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
        val harmEnergy = stateScalars[4]
        val phase = stateScalars[5]
        val ringProgress = stateScalars[6]

        // Shift secondary hue dynamically with spectral brightness (warm bass -> cool bright highs).
        val spectralColor = lerp(warmColor, coolColor, centroidNorm)
        val blendedHarmonic = lerp(accent, spectralColor, 0.55f)

        // Layer A: Ambient Beat/Kick-Reactive Harmonic Aurora + Percussive Pulse Rings
        if (style == SecondaryVisualizerStyle.AURORA_PULSE || style == SecondaryVisualizerStyle.BOTH) {
            val driftX = cos(phase) * w * 0.14f
            val driftY = sin(phase * 0.7f) * h * 0.08f
            val bassEnergy = (harmonicSmooth[0] + harmonicSmooth[1]) * 0.5f
            val midHighEnergy = (harmonicSmooth[3] + harmonicSmooth[4] + harmonicSmooth[5]) / 3f

            // Low-frequency harmonic warm bloom
            val r1 = min(w, h) * (0.42f + bassEnergy * 0.24f + kick * 0.12f)
            val c1 = Offset(w * 0.34f + driftX, h * 0.48f + driftY)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        blendedHarmonic.copy(alpha = (0.28f * clampedIntensity * (0.4f + harmEnergy + kick * 0.5f)).coerceIn(0f, 0.52f)),
                        Color.Transparent,
                    ),
                    center = c1,
                    radius = r1.coerceAtLeast(10f),
                ),
                radius = r1.coerceAtLeast(10f),
                center = c1,
            )

            // High-frequency spectral shimmer bloom
            val r2 = min(w, h) * (0.34f + midHighEnergy * 0.22f + snare * 0.10f)
            val c2 = Offset(w * 0.68f - driftX * 0.8f, h * 0.36f - driftY)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        spectralColor.copy(alpha = (0.24f * clampedIntensity * (0.35f + midHighEnergy + snare * 0.4f)).coerceIn(0f, 0.45f)),
                        Color.Transparent,
                    ),
                    center = c2,
                    radius = r2.coerceAtLeast(10f),
                ),
                radius = r2.coerceAtLeast(10f),
                center = c2,
            )

            // Expanding kick shockwave halo ring around the cover center
            val center = Offset(w * 0.5f, h * 0.47f)
            if (ringProgress < 0.99f && (kick > 0.05f || ringProgress < 0.85f)) {
                val ringRadius = min(w, h) * (0.18f + ringProgress * 0.38f)
                val ringAlpha = ((1f - ringProgress) * 0.42f * clampedIntensity).coerceIn(0f, 0.45f)
                drawCircle(
                    color = accent.copy(alpha = ringAlpha),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = (2.2f + kick * 2f).dp.toPx()),
                )
            }

            // Crisp hi-hat shimmer dots along upper rim
            if (hat > 0.06f) {
                val count = 12
                for (i in 0 until count) {
                    val angle = (2.0 * PI * i / count) + phase * 0.5
                    val dist = min(w, h) * (0.30f + 0.06f * sin(phase * 2f + i))
                    val px = center.x + (cos(angle) * dist).toFloat()
                    val py = center.y + (sin(angle) * dist).toFloat()
                    drawCircle(
                        color = Color.White.copy(alpha = (hat * 0.55f * clampedIntensity).coerceIn(0f, 0.6f)),
                        radius = (1.6f + hat * 1.8f).dp.toPx(),
                        center = Offset(px, py),
                    )
                }
            }
        }

        // Layer B: Dual-Layer Edge-to-Edge Harmonic Ribbon Wave + Percussive Onset Sparks
        if (style == SecondaryVisualizerStyle.RIBBON_SPARKS || style == SecondaryVisualizerStyle.BOTH) {
            val baseBottom = h - 22.dp.toPx()
            val bandH = 88.dp.toPx()
            val pts = 18
            wavePath.reset()
            waveFill.reset()
            for (i in 0..pts) {
                val frac = i.toFloat() / pts.toFloat()
                val x = frac * w
                // Interpolate smoothly across the 6 harmonic bands (mirrored symmetrically for visual balance)
                val sym = 1f - abs(frac * 2f - 1f)
                val bandPos = sym * 5f
                val b0 = bandPos.toInt().coerceIn(0, 5)
                val b1 = (b0 + 1).coerceIn(0, 5)
                val t = bandPos - b0
                val hAmp = (harmonicSmooth[b0] * (1f - t) + harmonicSmooth[b1] * t)
                val waveMod = 0.85f + 0.15f * sin(frac * 2f * PI.toFloat() + phase * 1.4f)
                val y = baseBottom - (bandH * hAmp * waveMod * clampedIntensity)
                if (i == 0) {
                    wavePath.moveTo(x, y)
                    waveFill.moveTo(x, baseBottom)
                    waveFill.lineTo(x, y)
                } else {
                    val prevFrac = (i - 1).toFloat() / pts.toFloat()
                    val prevX = prevFrac * w
                    val midX = (prevX + x) * 0.5f
                    wavePath.quadraticTo(midX, y, x, y)
                    waveFill.quadraticTo(midX, y, x, y)
                }
            }
            waveFill.lineTo(w, baseBottom)
            waveFill.close()

            drawPath(
                path = waveFill,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        spectralColor.copy(alpha = 0.24f * clampedIntensity),
                        Color.Transparent,
                    ),
                    startY = baseBottom - bandH,
                    endY = baseBottom,
                ),
            )
            drawPath(
                path = wavePath,
                color = spectralColor.copy(alpha = (0.72f * clampedIntensity).coerceIn(0.15f, 0.85f)),
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            // Percussive onset sparks across the full width (sub-bass kick center, snare mids, hats edges)
            val sparkCount = 12
            for (i in 0 until sparkCount) {
                val bIdx = (i / 2).coerceIn(0, 5)
                val pVal = percussiveSmooth[bIdx]
                val boost = when (bIdx) {
                    0, 1 -> kick * 0.55f
                    2, 3 -> snare * 0.55f
                    else -> hat * 0.55f
                }
                val energy = (pVal + boost).coerceIn(0f, 1f)
                if (energy > 0.14f) {
                    val x = ((i + 0.5f) / sparkCount) * w
                    val sparkLen = energy * 34.dp.toPx() * clampedIntensity
                    val sparkColor = if (bIdx <= 1) warmColor else if (bIdx <= 3) accent else coolColor
                    drawLine(
                        color = sparkColor.copy(alpha = (energy * 0.85f * clampedIntensity).coerceIn(0f, 0.9f)),
                        start = Offset(x, baseBottom),
                        end = Offset(x, baseBottom - sparkLen),
                        strokeWidth = 2.4.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = (energy * 0.7f * clampedIntensity).coerceIn(0f, 0.8f)),
                        radius = (1.5f + energy * 1.6f).dp.toPx(),
                        center = Offset(x, baseBottom - sparkLen),
                    )
                }
            }
        }
    }
}
