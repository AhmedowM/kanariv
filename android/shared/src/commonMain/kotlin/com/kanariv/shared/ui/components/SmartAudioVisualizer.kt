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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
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
 * Runs **alongside** [CavaVisualizer] at 60 FPS with zero parent recompositions and reused buffers:
 * - [SecondaryVisualizerStyle.EDGE_HALO]: Dynamic perimeter glow reacting to kicks, snares, hats & spectral warmth.
 * - [SecondaryVisualizerStyle.FLUID_MESH]: Apple Music–style swirling reactive harmonic color blobs.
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

    val clampedIntensity = intensity.coerceIn(0.2f, 1f)
    val accent = tokens.accent
    val warmColor = if (tokens.isDark) Color(0xFFF5B553) else Color(0xFFD97706)
    val coolColor = if (tokens.isDark) Color(0xFF7EA6FF) else Color(0xFF2563EB)

    val harmonicSmooth = remember { FloatArray(6) { 0.12f } }
    val percussiveSmooth = remember { FloatArray(6) { 0.08f } }
    val hpssBands24 = remember { FloatArray(24) { 0.08f } }
    val stateScalars = remember { FloatArray(6) } // 0=kick, 1=snare, 2=hat, 3=centroidNorm, 4=harmEnergy, 5=phaseRad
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
                    val phaseNext = (stateScalars[5] + dt * (if (playing) 1.8f else 0.2f)) % (200f * PI.toFloat())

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
        val phase = stateScalars[5]

        val spectralColor = lerp(warmColor, coolColor, centroidNorm)
        val blendedHarmonic = lerp(accent, spectralColor, 0.55f)

        when (style) {
            SecondaryVisualizerStyle.OFF -> Unit

            SecondaryVisualizerStyle.EDGE_HALO -> {
                val edgeW = (w * 0.20f).coerceAtLeast(36.dp.toPx())
                val topH = (h * 0.22f).coerceAtLeast(44.dp.toPx())
                val lowA = ((0.24f + kick * 0.44f) * clampedIntensity).coerceIn(0f, 0.72f)
                val midA = ((0.20f + snare * 0.38f) * clampedIntensity).coerceIn(0f, 0.65f)
                val highA = ((0.18f + hat * 0.40f) * clampedIntensity).coerceIn(0f, 0.65f)

                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(accent.copy(alpha = lowA), Color.Transparent),
                        startX = 0f,
                        endX = edgeW,
                    ),
                    size = Size(edgeW, h),
                )
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, spectralColor.copy(alpha = midA)),
                        startX = w - edgeW,
                        endX = w,
                    ),
                    topLeft = Offset(w - edgeW, 0f),
                    size = Size(edgeW, h),
                )
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(coolColor.copy(alpha = highA), Color.Transparent),
                        startY = 0f,
                        endY = topH,
                    ),
                    size = Size(w, topH),
                )
                val strokePx = (2.2f + kick * 2.6f).dp.toPx()
                drawRect(
                    color = blendedHarmonic.copy(alpha = ((0.22f + kick * 0.42f) * clampedIntensity).coerceIn(0f, 0.7f)),
                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                    size = Size(w - strokePx, h - strokePx),
                    style = Stroke(width = strokePx),
                )
            }

            SecondaryVisualizerStyle.FLUID_MESH -> {
                val bass = (harmonicSmooth[0] + harmonicSmooth[1]) * 0.5f
                val mids = (harmonicSmooth[2] + harmonicSmooth[3]) * 0.5f
                val highs = (harmonicSmooth[4] + harmonicSmooth[5]) * 0.5f
                val baseDim = min(w, h)

                val c1 = Offset(w * (0.30f + sin(phase * 0.55f) * 0.20f), h * (0.36f + cos(phase * 0.42f) * 0.14f))
                val r1 = (baseDim * (0.42f + bass * 0.14f + kick * 0.14f)).coerceAtLeast(12f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = (0.42f * clampedIntensity).coerceIn(0f, 0.55f)),
                            accent.copy(alpha = (0.14f * clampedIntensity).coerceIn(0f, 0.22f)),
                            Color.Transparent,
                        ),
                        center = c1,
                        radius = r1,
                    ),
                    radius = r1,
                    center = c1,
                )

                val c2 = Offset(w * (0.72f + cos(phase * 0.48f) * 0.18f), h * (0.50f + sin(phase * 0.60f) * 0.14f))
                val r2 = (baseDim * (0.40f + mids * 0.14f + snare * 0.12f)).coerceAtLeast(12f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            warmColor.copy(alpha = (0.38f * clampedIntensity).coerceIn(0f, 0.50f)),
                            warmColor.copy(alpha = (0.12f * clampedIntensity).coerceIn(0f, 0.20f)),
                            Color.Transparent,
                        ),
                        center = c2,
                        radius = r2,
                    ),
                    radius = r2,
                    center = c2,
                )

                val c3 = Offset(w * (0.50f + sin(phase * 0.36f + 2f) * 0.22f), h * (0.68f + cos(phase * 0.52f) * 0.12f))
                val r3 = (baseDim * (0.36f + highs * 0.14f + hat * 0.10f)).coerceAtLeast(12f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            coolColor.copy(alpha = (0.36f * clampedIntensity).coerceIn(0f, 0.48f)),
                            coolColor.copy(alpha = (0.12f * clampedIntensity).coerceIn(0f, 0.18f)),
                            Color.Transparent,
                        ),
                        center = c3,
                        radius = r3,
                    ),
                    radius = r3,
                    center = c3,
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
                // Draw in the lower hero band region so it harmonizes smoothly behind the primary visualizer.
                val bandHeightPx = 112.dp.toPx().coerceAtMost(h * 0.45f)
                val bandTop = (h - bandHeightPx - 16.dp.toPx()).coerceAtLeast(0f)
                translate(top = bandTop) {
                    drawSpectrumFormInRegion(
                        regionHeight = bandHeightPx,
                        style = mappedForm,
                        bandCount = hpssBands24.size,
                        ampAt = { i -> hpssBands24[i] },
                        mirrored = mirrored,
                        phase = phase,
                        primaryColor = spectralColor,
                        secondaryColor = coolColor,
                        warmColor = warmColor,
                        alpha = (clampedIntensity * 0.82f).coerceIn(0.15f, 0.88f),
                        linePath = wavePath,
                        fillPath = waveFill,
                    )
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSpectrumFormInRegion(
    regionHeight: Float,
    style: CavaStyle,
    bandCount: Int,
    ampAt: (Int) -> Float,
    mirrored: Boolean,
    phase: Float,
    primaryColor: Color,
    secondaryColor: Color,
    warmColor: Color,
    alpha: Float,
    linePath: Path,
    fillPath: Path,
) {
    // Temporarily render using explicit vertical metrics matching `regionHeight` inside the hero canvas.
    val w = size.width
    val h = regionHeight
    if (w <= 1f || h <= 1f || bandCount <= 1) return

    val bottomY = h - 4.dp.toPx()
    val axisY = if (mirrored) h * 0.64f else bottomY
    val upMaxH = if (mirrored) (axisY - 6.dp.toPx()).coerceAtLeast(10f) else (bottomY - 6.dp.toPx()).coerceAtLeast(10f)
    val downMaxH = if (mirrored) (h - axisY - 4.dp.toPx()).coerceAtLeast(6f) else 0f

    when (style) {
        CavaStyle.BARS -> {
            val gap = 4.dp.toPx()
            val barW = ((w - gap * (bandCount - 1)) / bandCount).coerceAtLeast(2f)
            val radius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f)
            for (i in 0 until bandCount) {
                val amp = ampAt(i).coerceIn(0.05f, 1f)
                val x = i * (barW + gap)
                val upH = upMaxH * amp
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(primaryColor.copy(alpha = alpha), secondaryColor.copy(alpha = alpha * 0.30f)),
                        startY = axisY - upH,
                        endY = axisY,
                    ),
                    topLeft = Offset(x, axisY - upH),
                    size = Size(barW, upH),
                    cornerRadius = radius,
                )
                if (mirrored && downMaxH > 2f) {
                    val dnH = downMaxH * amp
                    val startDn = axisY + 2.dp.toPx()
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(primaryColor.copy(alpha = alpha * 0.38f), Color.Transparent),
                            startY = startDn,
                            endY = startDn + dnH,
                        ),
                        topLeft = Offset(x, startDn),
                        size = Size(barW, dnH),
                        cornerRadius = radius,
                    )
                }
            }
        }

        CavaStyle.LIQUID_WAVE -> {
            val step = w / (bandCount - 1)
            fun pass(dirSign: Float, maxPx: Float, col: Color, sA: Float, fA: Float, strokeDp: Float) {
                linePath.reset()
                fillPath.reset()
                for (i in 0 until bandCount) {
                    val amp = ampAt(i).coerceIn(0.04f, 1f)
                    val x = i * step
                    val y = axisY + dirSign * maxPx * amp
                    if (i == 0) {
                        linePath.moveTo(x, y)
                        fillPath.moveTo(x, axisY)
                        fillPath.lineTo(x, y)
                    } else {
                        val prevX = (i - 1) * step
                        val midX = (prevX + x) * 0.5f
                        val prevY = axisY + dirSign * maxPx * ampAt(i - 1).coerceIn(0.04f, 1f)
                        linePath.cubicTo(midX, prevY, midX, y, x, y)
                        fillPath.cubicTo(midX, prevY, midX, y, x, y)
                    }
                }
                fillPath.lineTo(w, axisY)
                fillPath.close()
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(col.copy(alpha = fA), Color.Transparent),
                        startY = if (dirSign < 0f) axisY - maxPx else axisY,
                        endY = if (dirSign < 0f) axisY else axisY + maxPx,
                    ),
                )
                drawPath(
                    path = linePath,
                    color = col.copy(alpha = sA),
                    style = Stroke(width = strokeDp.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
            pass(-1f, upMaxH, primaryColor, alpha, alpha * 0.28f, 2.2f)
            if (mirrored && downMaxH > 2f) {
                pass(1f, downMaxH, primaryColor, alpha * 0.40f, alpha * 0.14f, 1.4f)
            }
        }

        CavaStyle.SILK_WAVES -> {
            val centerY = if (mirrored) axisY else h * 0.52f
            val waveUpPx = if (mirrored) upMaxH * 0.90f else h * 0.42f
            val waveDnPx = if (mirrored) downMaxH * 0.85f else waveUpPx
            val pts = 40
            val cols = arrayOf(primaryColor, secondaryColor, warmColor)
            val freqs = floatArrayOf(1.9f, 2.8f, 1.3f)
            val speeds = floatArrayOf(-1.4f, 1.7f, -2.0f)
            val muls = floatArrayOf(1.0f, 0.76f, 0.54f)
            val alphas = floatArrayOf(alpha * 0.88f, alpha * 0.62f, alpha * 0.46f)

            fun drawRibbon(wi: Int, signY: Float, maxPx: Float, aScale: Float) {
                linePath.reset()
                for (i in 0..pts) {
                    val frac = i.toFloat() / pts.toFloat()
                    val x = frac * w
                    val env = sin(frac * PI).toFloat()
                    val bIdx = ((frac * bandCount).toInt()).coerceIn(0, bandCount - 1)
                    val energy = (0.14f + ampAt(bIdx).coerceIn(0.04f, 1f) * 0.90f) * muls[wi]
                    val osc = sin((frac * 2.0 * PI * freqs[wi]) + phase * speeds[wi] + wi).toFloat()
                    val dy = if (mirrored) signY * (0.26f + 0.74f * abs(osc)) * maxPx * energy * env else osc * maxPx * energy * env
                    val y = centerY + dy
                    if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
                }
                val baseA = (alphas[wi] * aScale).coerceIn(0f, 1f)
                drawPath(
                    path = linePath,
                    color = cols[wi].copy(alpha = baseA * 0.24f),
                    style = Stroke(width = (if (wi == 0) 7f else 5f).dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
                drawPath(
                    path = linePath,
                    color = cols[wi].copy(alpha = baseA),
                    style = Stroke(width = (if (wi == 0) 2.2f else 1.5f).dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
            for (wi in 0..2) {
                drawRibbon(wi, -1f, waveUpPx, 1.0f)
                if (mirrored && waveDnPx > 2f) drawRibbon(wi, 1f, waveDnPx, 0.45f)
            }
        }
    }
}
