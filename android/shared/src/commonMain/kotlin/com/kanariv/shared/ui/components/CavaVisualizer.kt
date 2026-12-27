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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * 60 FPS GPU-composited primary audio visualizer supporting all 3 finalist forms
 * with optional mirrored glass reflection and floating peak-hold caps:
 * - [CavaStyle.BARS]: Full-width rounded spectrum pillars + optional peak caps & reflection.
 * - [CavaStyle.LIQUID_WAVE]: Dual-layer cubic spline wave with gradient fill & optional reflection.
 * - [CavaStyle.SILK_WAVES]: 3 phase-shifted glowing harmonic ribbons (fast dual-pass glow, zero blur stall).
 *
 * Reads directly from [PlaybackTelemetry.spectrumBands] inside `withFrameNanos` so
 * the parent Compose tree suffers zero recompositions. Reuses [Path] buffers for zero GC churn.
 */
@Composable
fun CavaVisualizer(
    bands: List<Float>,
    style: CavaStyle,
    alpha: Float,
    mirrored: Boolean = true,
    showPeakCaps: Boolean = true,
    modifier: Modifier = Modifier,
    liveFromTelemetry: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    if (motionMode == MotionMode.OFF) return

    val reducedMotion = motionMode != MotionMode.FULL
    val clampedAlpha = alpha.coerceIn(0.15f, 1f)
    val accent = tokens.accent
    val warmColor = if (tokens.isDark) Color(0xFFF5B553) else Color(0xFFD97706)
    val coolColor = if (tokens.isDark) Color(0xFF7EA6FF) else Color(0xFF2563EB)
    val secondaryTint = lerp(accent, coolColor, 0.45f)

    val barCount = if (bands.isEmpty()) 28 else bands.size
    val displayBands = remember(barCount) {
        FloatArray(barCount) { i -> bands.getOrElse(i) { 0.08f } }
    }
    val peakCaps = remember(barCount) {
        FloatArray(barCount) { i -> bands.getOrElse(i) { 0.08f } }
    }
    val phaseHolder = remember { FloatArray(1) }
    var frameTick by remember { mutableIntStateOf(0) }
    val linePath = remember { Path() }
    val fillPath = remember { Path() }

    if (liveFromTelemetry && !reducedMotion) {
        LaunchedEffect(barCount) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val target = PlaybackTelemetry.spectrumBands.value
                    val playing = PlaybackTelemetry.isPlaying.value
                    var changed = false
                    for (i in displayBands.indices) {
                        val t = if (playing && i < target.size) target[i].coerceIn(0.04f, 1f) else 0.04f
                        val cur = displayBands[i]
                        val rate = if (t > cur) 22f else 9f
                        val next = cur + (t - cur) * (dt * rate).coerceIn(0f, 1f)
                        if (abs(next - cur) > 0.001f) changed = true
                        displayBands[i] = next
                        val nextPeak = maxOf(next, (peakCaps[i] - dt * 0.48f).coerceAtLeast(0.04f))
                        if (abs(nextPeak - peakCaps[i]) > 0.001f) changed = true
                        peakCaps[i] = nextPeak
                    }
                    if (playing) {
                        phaseHolder[0] = (phaseHolder[0] + dt * 1.85f) % (200f * PI.toFloat())
                        changed = true
                    }
                    if (changed) frameTick++
                }
            }
        }
    }

    Canvas(modifier = modifier.clipToBounds()) {
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        val live = liveFromTelemetry && !reducedMotion
        val n = if (live) displayBands.size else barCount
        fun ampAt(i: Int): Float = if (live) displayBands[i] else bands.getOrElse(i) { 0.08f }
        fun peakAt(i: Int): Float = if (live) peakCaps[i] else bands.getOrElse(i) { 0.08f }

        drawSpectrumForm(
            style = style,
            bandCount = n,
            ampAt = ::ampAt,
            peakAt = ::peakAt,
            mirrored = mirrored,
            showPeakCaps = showPeakCaps,
            phase = phaseHolder[0],
            primaryColor = accent,
            secondaryColor = secondaryTint,
            warmColor = warmColor,
            alpha = clampedAlpha,
            isSecondaryLayer = false,
            linePath = linePath,
            fillPath = fillPath,
        )
    }
}

/**
 * Shared high-FPS spectrum/wave renderer reused by both [CavaVisualizer] and
 * [SmartAudioVisualizer] (when secondary is configured to Bars / Liquid Wave / Silk Waves).
 * Uses zero per-frame allocations and zero expensive `BlurMaskFilter` / `shadowBlur` passes.
 */
internal fun DrawScope.drawSpectrumForm(
    style: CavaStyle,
    bandCount: Int,
    ampAt: (Int) -> Float,
    peakAt: (Int) -> Float,
    mirrored: Boolean,
    showPeakCaps: Boolean,
    phase: Float,
    primaryColor: Color,
    secondaryColor: Color,
    warmColor: Color,
    alpha: Float,
    isSecondaryLayer: Boolean,
    linePath: Path,
    fillPath: Path,
) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f || bandCount <= 1) return

    val bottomY = h - (if (isSecondaryLayer) 4.dp else 6.dp).toPx()
    val axisY = if (mirrored) h * 0.64f else bottomY
    val upMaxH = if (mirrored) (axisY - 6.dp.toPx()).coerceAtLeast(10f) else (bottomY - 6.dp.toPx()).coerceAtLeast(10f)
    val downMaxH = if (mirrored) (h - axisY - 4.dp.toPx()).coerceAtLeast(6f) else 0f

    when (style) {
        CavaStyle.BARS -> {
            val gap = 3.dp.toPx()
            val barW = ((w - gap * (bandCount - 1)) / bandCount).coerceAtLeast(2f)
            val radius = CornerRadius(barW / 2f, barW / 2f)
            val capH = 2.2.dp.toPx()
            val capGap = 3.5.dp.toPx()

            if (mirrored) {
                drawLine(
                    color = primaryColor.copy(alpha = alpha * 0.24f),
                    start = Offset(0f, axisY),
                    end = Offset(w, axisY),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            for (i in 0 until bandCount) {
                val amp = ampAt(i).coerceIn(0.05f, 1f)
                val x = i * (barW + gap)
                val upH = upMaxH * amp
                val topY = axisY - upH

                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            primaryColor.copy(alpha = alpha),
                            (if (mirrored) secondaryColor else primaryColor).copy(alpha = alpha * (if (mirrored) 0.56f else 0.34f)),
                        ),
                        startY = topY,
                        endY = axisY,
                    ),
                    topLeft = Offset(x, topY),
                    size = Size(barW, upH),
                    cornerRadius = radius,
                )

                if (showPeakCaps && !isSecondaryLayer) {
                    val peak = peakAt(i).coerceIn(0.05f, 1f)
                    val capY = (axisY - upMaxH * peak - capGap).coerceAtLeast(0f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = (alpha * 0.72f).coerceIn(0f, 0.85f)),
                        topLeft = Offset(x, capY),
                        size = Size(barW, capH),
                        cornerRadius = CornerRadius(capH / 2f, capH / 2f),
                    )
                }

                if (mirrored && downMaxH > 2f) {
                    val dnH = downMaxH * amp
                    val startDn = axisY + 2.dp.toPx()
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                primaryColor.copy(alpha = alpha * 0.42f),
                                Color.Transparent,
                            ),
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
            fun drawSplinePass(
                dirSign: Float,
                maxAmpPx: Float,
                ampScale: Float,
                col: Color,
                strokeAlpha: Float,
                fillAlpha: Float,
                shift: Int,
                strokeWidthDp: Float,
            ) {
                linePath.reset()
                fillPath.reset()
                for (i in 0 until bandCount) {
                    val amp = ampAt((i + shift) % bandCount).coerceIn(0.04f, 1f) * ampScale
                    val x = i * step
                    val y = axisY + dirSign * maxAmpPx * amp
                    if (i == 0) {
                        linePath.moveTo(x, y)
                        fillPath.moveTo(x, axisY)
                        fillPath.lineTo(x, y)
                    } else {
                        val prevX = (i - 1) * step
                        val midX = (prevX + x) * 0.5f
                        val prevAmp = ampAt((i - 1 + shift) % bandCount).coerceIn(0.04f, 1f) * ampScale
                        val prevY = axisY + dirSign * maxAmpPx * prevAmp
                        linePath.cubicTo(midX, prevY, midX, y, x, y)
                        fillPath.cubicTo(midX, prevY, midX, y, x, y)
                    }
                }
                fillPath.lineTo(w, axisY)
                fillPath.close()

                val gradTop = if (dirSign < 0f) axisY - maxAmpPx else axisY
                val gradBot = if (dirSign < 0f) axisY else axisY + maxAmpPx
                val gradColors = if (dirSign < 0f) {
                    listOf(col.copy(alpha = fillAlpha), Color.Transparent)
                } else {
                    listOf(col.copy(alpha = fillAlpha), Color.Transparent)
                }
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = gradColors,
                        startY = gradTop,
                        endY = gradBot,
                    ),
                )
                drawPath(
                    path = linePath,
                    color = col.copy(alpha = strokeAlpha),
                    style = Stroke(width = strokeWidthDp.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            drawSplinePass(-1f, upMaxH, 1.0f, primaryColor, alpha, alpha * 0.30f, 0, if (isSecondaryLayer) 2.2f else 2.8f)
            drawSplinePass(-1f, upMaxH, 0.72f, secondaryColor, alpha * 0.62f, alpha * 0.16f, 3, 1.8f)

            if (mirrored && downMaxH > 2f) {
                drawLine(
                    color = primaryColor.copy(alpha = alpha * 0.22f),
                    start = Offset(0f, axisY),
                    end = Offset(w, axisY),
                    strokeWidth = 1.dp.toPx(),
                )
                drawSplinePass(1f, downMaxH, 0.85f, primaryColor, alpha * 0.42f, alpha * 0.18f, 0, 1.6f)
                drawSplinePass(1f, downMaxH, 0.60f, secondaryColor, alpha * 0.28f, alpha * 0.10f, 3, 1.2f)
            }
        }

        CavaStyle.SILK_WAVES -> {
            val centerY = if (mirrored) axisY else h * 0.52f
            val waveUpPx = if (mirrored) upMaxH * 0.92f else (h * 0.44f)
            val waveDnPx = if (mirrored) downMaxH * 0.90f else waveUpPx
            val pts = 44

            if (mirrored) {
                drawLine(
                    color = primaryColor.copy(alpha = alpha * 0.22f),
                    start = Offset(0f, centerY),
                    end = Offset(w, centerY),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            val colors = arrayOf(primaryColor, secondaryColor, warmColor)
            val ampMuls = floatArrayOf(1.0f, 0.78f, 0.56f)
            val freqs = floatArrayOf(2.1f, 3.0f, 1.5f)
            val speeds = if (isSecondaryLayer) floatArrayOf(-1.4f, 1.7f, -2.0f) else floatArrayOf(1.8f, -1.35f, 2.1f)
            val alphas = floatArrayOf(alpha * 0.92f, alpha * 0.68f, alpha * 0.50f)

            fun drawRibbon(wi: Int, signY: Float, maxAmpPx: Float, alphaScale: Float) {
                linePath.reset()
                for (i in 0..pts) {
                    val frac = i.toFloat() / pts.toFloat()
                    val x = frac * w
                    val env = sin(frac * PI).toFloat()
                    val bIdx = ((frac * bandCount).toInt()).coerceIn(0, bandCount - 1)
                    val energy = (0.14f + ampAt(bIdx).coerceIn(0.04f, 1f) * 0.92f) * ampMuls[wi]
                    val osc = sin((frac * 2.0 * PI * freqs[wi]) + phase * speeds[wi] + wi).toFloat()
                    val dy = if (mirrored) {
                        signY * (0.26f + 0.74f * abs(osc)) * maxAmpPx * energy * env
                    } else {
                        osc * maxAmpPx * energy * env
                    }
                    val y = centerY + dy
                    if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
                }
                val baseA = (alphas[wi] * alphaScale).coerceIn(0f, 1f)
                // Fast dual-pass glow stroke (no BlurMaskFilter / shadowBlur overhead)
                drawPath(
                    path = linePath,
                    color = colors[wi].copy(alpha = baseA * 0.26f),
                    style = Stroke(width = (if (wi == 0) 8f else 5.5f).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    path = linePath,
                    color = colors[wi].copy(alpha = baseA),
                    style = Stroke(width = (if (wi == 0) 2.5f else 1.7f).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            for (wi in 0..2) {
                drawRibbon(wi, -1f, waveUpPx, 1.0f)
                if (mirrored && waveDnPx > 2f) {
                    drawRibbon(wi, 1f, waveDnPx, 0.48f)
                }
            }
        }
    }
}
