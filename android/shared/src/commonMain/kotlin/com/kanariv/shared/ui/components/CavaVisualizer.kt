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
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 60 FPS GPU-composited primary audio visualizer supporting all 5 styles:
 * - [CavaStyle.BARS]: Full-width rounded spectrum pillars + optional peak caps & reflection below baseline.
 * - [CavaStyle.LIQUID_WAVE]: Dual-layer cubic spline wave with gradient fill & optional reflection below baseline.
 * - [CavaStyle.SILK_WAVES]: 3 phase-shifted glowing harmonic ribbons (fast dual-pass glow, zero blur stall).
 * - [CavaStyle.EDGE_HALO]: Smooth, vibrant curved left/right edge aura driven by live spectrum bands.
 * - [CavaStyle.FLUID_MESH]: Lush swirling chromatic harmonic blobs driven by bass, mids & highs.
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
    val clampedAlpha = alpha.coerceIn(0f, 1f)
    val accent = tokens.accent
    val warmColor = VisualizerPalette.warm(tokens.isDark)
    val coolColor = VisualizerPalette.cool(tokens.isDark)
    val violetColor = VisualizerPalette.violet(tokens.isDark)
    val secondaryTint = lerp(accent, coolColor, 0.45f)

    val barCount = if (bands.isEmpty()) 28 else bands.size
    val displayBands = remember(barCount) {
        FloatArray(barCount) { i -> bands.getOrElse(i) { 0.08f } }
    }
    val peakCaps = remember(barCount) {
        FloatArray(barCount) { i -> bands.getOrElse(i) { 0.08f } }
    }
    // Smooth ambient energy scalars (0=bass, 1=mids, 2=highs) for Edge Halo & Fluid Mesh
    val ambientSmooth = remember { FloatArray(3) { 0.18f } }
    val phaseHolder = remember { FloatArray(1) }
    var frameTick by remember { mutableIntStateOf(0) }
    val linePath = remember { Path() }
    val fillPath = remember { Path() }

    if (liveFromTelemetry && !reducedMotion) {
        LaunchedEffect(barCount, style) {
            var lastNanos = 0L
            while (true) {
                var shouldSuspendUntilPlaying = false
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val target = PlaybackTelemetry.spectrumBands.value
                    val playing = PlaybackTelemetry.isPlaying.value
                    var changed = false

                    var bassAcc = 0f
                    var midAcc = 0f
                    var highAcc = 0f
                    val third = (displayBands.size / 3).coerceAtLeast(1)

                    for (i in displayBands.indices) {
                        val t = if (playing && i < target.size) target[i].coerceIn(0.04f, 1f) else 0.04f
                        val cur = displayBands[i]
                        val rate = if (t > cur) 20f else 8.5f
                        val next = cur + (t - cur) * (dt * rate).coerceIn(0f, 1f)
                        if (abs(next - cur) > 0.001f) changed = true
                        displayBands[i] = next
                        val nextPeak = maxOf(next, (peakCaps[i] - dt * 0.48f).coerceAtLeast(0.04f))
                        if (abs(nextPeak - peakCaps[i]) > 0.001f) changed = true
                        peakCaps[i] = nextPeak

                        when {
                            i < third -> bassAcc += next
                            i < third * 2 -> midAcc += next
                            else -> highAcc += next
                        }
                    }

                    // Responsive musical EMA for ambient primary styles (Edge Halo / Fluid Mesh):
                    // punchy contrast on beats & swells without harsh binary flicker
                    val bTarget = if (playing) (bassAcc / third).coerceIn(0f, 1f) else 0f
                    val mTarget = if (playing) (midAcc / third).coerceIn(0f, 1f) else 0f
                    val hTarget = if (playing) (highAcc / (displayBands.size - third * 2).coerceAtLeast(1)).coerceIn(0f, 1f) else 0f
                    for (k in 0..2) {
                        val targetVal = when (k) {
                            0 -> bTarget
                            1 -> mTarget
                            else -> hTarget
                        }
                        val rate = if (targetVal > ambientSmooth[k]) 13.5f else 4.0f
                        val next = ambientSmooth[k] + (targetVal - ambientSmooth[k]) * (dt * rate).coerceIn(0f, 1f)
                        if (abs(next - ambientSmooth[k]) > 0.0005f) changed = true
                        ambientSmooth[k] = next
                    }

                    if (playing) {
                        val phaseSpeed = if (style == CavaStyle.EDGE_HALO || style == CavaStyle.FLUID_MESH) 1.45f else 1.85f
                        phaseHolder[0] = (phaseHolder[0] + dt * phaseSpeed) % (200f * PI.toFloat())
                        changed = true
                    }
                    if (changed) {
                        frameTick++
                    } else if (!playing) {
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
        val live = liveFromTelemetry && !reducedMotion
        val n = if (live) displayBands.size else barCount
        fun ampAt(i: Int): Float = if (live) displayBands[i] else bands.getOrElse(i) { 0.08f }
        fun peakAt(i: Int): Float = if (live) peakCaps[i] else bands.getOrElse(i) { 0.08f }

        when (style) {
            CavaStyle.EDGE_HALO -> drawCurvedEdgeHalo(
                leftEnergy = if (live) ambientSmooth[0] else 0.45f,
                rightEnergy = if (live) (ambientSmooth[1] * 0.65f + ambientSmooth[2] * 0.35f) else 0.42f,
                phase = phaseHolder[0],
                accent = accent,
                warmColor = warmColor,
                coolColor = coolColor,
                violetColor = violetColor,
                intensity = clampedAlpha,
                isDark = tokens.isDark,
            )

            CavaStyle.FLUID_MESH -> drawVibrantFluidMesh(
                bass = if (live) ambientSmooth[0] else 0.45f,
                mids = if (live) ambientSmooth[1] else 0.40f,
                highs = if (live) ambientSmooth[2] else 0.36f,
                phase = phaseHolder[0],
                accent = accent,
                warmColor = warmColor,
                coolColor = coolColor,
                violetColor = violetColor,
                intensity = clampedAlpha,
                isDark = tokens.isDark,
            )

            else -> drawSpectrumForm(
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
}

/**
 * Shared high-FPS spectrum/wave renderer reused by both [CavaVisualizer] and
 * [SmartAudioVisualizer] (when secondary is configured to Bars / Liquid Wave / Silk Waves).
 *
 * Baseline (`axisY`) is fixed at the same vertical position whether [mirrored] is true or false;
 * enabling [mirrored] extends reflections **below** `axisY` into the darkened cover-to-background
 * transition zone without ever shifting the main visualizer upward.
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
    regionHeight: Float = size.height,
) {
    val w = size.width
    val h = regionHeight
    if (w <= 1f || h <= 1f || bandCount <= 1) return

    // Fixed horizon baseline: main visualizer sits above `axisY` (at cover bottom),
    // reflections extend below `axisY` into the background without shifting the main visualizer.
    val reflectionZonePx = 46.dp.toPx().coerceAtMost(h * 0.34f)
    val axisY = (h - reflectionZonePx).coerceAtLeast(h * 0.55f)
    val upMaxH = (axisY - 6.dp.toPx()).coerceAtLeast(12f)
    val downMaxH = (h - axisY - 2.dp.toPx()).coerceAtLeast(6f)

    when (style) {
        CavaStyle.BARS -> {
            val gap = 3.dp.toPx()
            val barW = ((w - gap * (bandCount - 1)) / bandCount).coerceAtLeast(2f)
            val radius = CornerRadius(barW / 2f, barW / 2f)
            val capH = 2.2.dp.toPx()
            val capGap = 3.5.dp.toPx()

            if (mirrored) {
                drawLine(
                    color = primaryColor.copy(alpha = alpha * 0.22f),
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
                            (if (mirrored) secondaryColor else primaryColor).copy(alpha = alpha * (if (mirrored) 0.56f else 0.36f)),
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
                                primaryColor.copy(alpha = alpha * 0.44f),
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
            fun mirroredIndex(idx: Int): Int {
                val period = (bandCount - 1).coerceAtLeast(1)
                val m = idx.mod(period * 2)
                return if (m < period) m else period * 2 - m
            }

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
                    val amp = ampAt(mirroredIndex(i + shift)).coerceIn(0.04f, 1f) * ampScale
                    val x = i * step
                    val y = axisY + dirSign * maxAmpPx * amp
                    if (i == 0) {
                        linePath.moveTo(x, y)
                        fillPath.moveTo(x, axisY)
                        fillPath.lineTo(x, y)
                    } else {
                        val prevX = (i - 1) * step
                        val midX = (prevX + x) * 0.5f
                        val prevAmp = ampAt(mirroredIndex(i - 1 + shift)).coerceIn(0.04f, 1f) * ampScale
                        val prevY = axisY + dirSign * maxAmpPx * prevAmp
                        linePath.cubicTo(midX, prevY, midX, y, x, y)
                        fillPath.cubicTo(midX, prevY, midX, y, x, y)
                    }
                }
                fillPath.lineTo(w, axisY)
                fillPath.close()

                val gradTop = if (dirSign < 0f) axisY - maxAmpPx else axisY
                val gradBot = if (dirSign < 0f) axisY else axisY + maxAmpPx
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(col.copy(alpha = fillAlpha), Color.Transparent),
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
                drawSplinePass(1f, downMaxH, 0.85f, primaryColor, alpha * 0.44f, alpha * 0.18f, 0, 1.6f)
                drawSplinePass(1f, downMaxH, 0.60f, secondaryColor, alpha * 0.28f, alpha * 0.10f, 3, 1.2f)
            }
        }

        CavaStyle.SILK_WAVES -> {
            // Keep baseline anchored at `axisY` so toggling mirror never jumps the waves upward.
            val centerY = axisY
            val waveUpPx = upMaxH * 0.92f
            val waveDnPx = downMaxH * 0.92f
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
                    val dy = signY * (0.24f + 0.76f * abs(osc)) * maxAmpPx * energy * env
                    val y = centerY + dy
                    if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
                }
                val baseA = (alphas[wi] * alphaScale).coerceIn(0f, 1f)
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
                    drawRibbon(wi, 1f, waveDnPx, 0.46f)
                }
            }
        }

        CavaStyle.EDGE_HALO, CavaStyle.FLUID_MESH -> Unit
    }
}

/**
 * Borderless, undulating **left & right edge-only** soft light halo.
 * Uses overlapping edge-anchored soft radial plumes whose reach undulates smoothly like waves
 * with strong musical dynamic range (subtle at quiet passages, vivid on kicks/snares/swells).
 */
internal object VisualizerPalette {
    fun warm(isDark: Boolean): Color = if (isDark) Color(0xFFFF9F43) else Color(0xFFEA580C)
    fun cool(isDark: Boolean): Color = if (isDark) Color(0xFF64A6FF) else Color(0xFF2563EB)
    fun violet(isDark: Boolean): Color = if (isDark) Color(0xFFC084FC) else Color(0xFF7C3AED)
}

internal fun DrawScope.drawCurvedEdgeHalo(
    leftEnergy: Float,
    rightEnergy: Float,
    phase: Float,
    accent: Color,
    warmColor: Color,
    coolColor: Color,
    violetColor: Color,
    intensity: Float,
    isDark: Boolean,
) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f) return

    // Expand musical dynamic range so quiet vs loud beats are unmistakably distinct
    val eL = leftEnergy.coerceIn(0f, 1f)
    val eR = rightEnergy.coerceIn(0f, 1f)
    val dynL = (eL * eL * 0.55f + eL * 0.45f).coerceIn(0f, 1f)
    val dynR = (eR * eR * 0.55f + eR * 0.45f).coerceIn(0f, 1f)

    val maxAlpha = if (isDark) 0.92f else 0.78f
    val leftPrimary = lerp(accent, violetColor, 0.25f)
    val leftSecondary = lerp(accent, coolColor, 0.40f)
    val rightPrimary = lerp(warmColor, accent, 0.28f)
    val rightSecondary = lerp(coolColor, violetColor, 0.35f)

    val plumes = 5
    for (k in 0 until plumes) {
        val t = (k + 0.5f) / plumes.toFloat() // 0.10 .. 0.90 along vertical edge
        val env = sin(t * PI).toFloat() // softer near top/bottom corners, fullest in middle
        val waveL = 0.5f + 0.5f * sin(phase * 1.35f + k * 1.15f)
        val waveR = 0.5f + 0.5f * cos(phase * 1.25f + k * 1.20f + 0.8f)

        // Left edge undulating soft halo plume (zero border, pure radial light)
        val reachL = w * (0.10f + dynL * 0.26f + waveL * dynL * 0.10f) * (0.65f + 0.35f * env)
        val radiusL = maxOf(reachL * 1.45f, h * 0.22f)
        val alphaL = ((0.04f + dynL * 0.84f * (0.72f + 0.28f * waveL)) * env * intensity).coerceIn(0f, maxAlpha)
        if (alphaL > 0.01f) {
            val colL = lerp(leftPrimary, leftSecondary, waveL * 0.65f)
            val centerL = Offset(-radiusL * 0.36f, h * t)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colL.copy(alpha = alphaL),
                        colL.copy(alpha = alphaL * 0.38f),
                        Color.Transparent,
                    ),
                    center = centerL,
                    radius = radiusL,
                ),
                radius = radiusL,
                center = centerL,
            )
        }

        // Right edge undulating soft halo plume
        val reachR = w * (0.10f + dynR * 0.26f + waveR * dynR * 0.10f) * (0.65f + 0.35f * env)
        val radiusR = maxOf(reachR * 1.45f, h * 0.22f)
        val alphaR = ((0.04f + dynR * 0.84f * (0.72f + 0.28f * waveR)) * env * intensity).coerceIn(0f, maxAlpha)
        if (alphaR > 0.01f) {
            val colR = lerp(rightPrimary, rightSecondary, waveR * 0.65f)
            val centerR = Offset(w + radiusR * 0.36f, h * t)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colR.copy(alpha = alphaR),
                        colR.copy(alpha = alphaR * 0.38f),
                        Color.Transparent,
                    ),
                    center = centerR,
                    radius = radiusR,
                ),
                radius = radiusR,
                center = centerR,
            )
        }
    }
}

/**
 * Vibrant, dynamically pulsing 4-blob chromatic Fluid Mesh shared by both
 * [CavaVisualizer] (primary) and [SmartAudioVisualizer] (secondary).
 * Strong contrast between quiet passages and energetic beats/swells.
 */
internal fun DrawScope.drawVibrantFluidMesh(
    bass: Float,
    mids: Float,
    highs: Float,
    phase: Float,
    accent: Color,
    warmColor: Color,
    coolColor: Color,
    violetColor: Color,
    intensity: Float,
    isDark: Boolean,
) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f) return

    val b = bass.coerceIn(0f, 1f)
    val m = mids.coerceIn(0f, 1f)
    val hi = highs.coerceIn(0f, 1f)
    val dynB = (b * b * 0.5f + b * 0.5f).coerceIn(0f, 1f)
    val dynM = (m * m * 0.5f + m * 0.5f).coerceIn(0f, 1f)
    val dynH = (hi * hi * 0.5f + hi * 0.5f).coerceIn(0f, 1f)

    val baseDim = min(w, h)
    val boost = if (isDark) 1.0f else 0.84f

    fun blob(cx: Float, cy: Float, radius: Float, color: Color, peakAlpha: Float) {
        val a = (peakAlpha * intensity * boost).coerceIn(0f, 0.88f)
        if (a <= 0.01f) return
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    color.copy(alpha = a),
                    color.copy(alpha = a * 0.42f),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = radius.coerceAtLeast(16f),
            ),
            radius = radius.coerceAtLeast(16f),
            center = Offset(cx, cy),
        )
    }

    blob(
        cx = w * (0.24f + sin(phase * 0.55f) * 0.20f),
        cy = h * (0.34f + cos(phase * 0.42f) * 0.16f),
        radius = baseDim * (0.26f + dynB * 0.40f),
        color = accent,
        peakAlpha = 0.08f + dynB * 0.78f,
    )
    blob(
        cx = w * (0.76f + cos(phase * 0.48f) * 0.18f),
        cy = h * (0.46f + sin(phase * 0.56f) * 0.16f),
        radius = baseDim * (0.24f + dynM * 0.38f),
        color = warmColor,
        peakAlpha = 0.07f + dynM * 0.74f,
    )
    blob(
        cx = w * (0.46f + sin(phase * 0.38f + 2.1f) * 0.22f),
        cy = h * (0.68f + cos(phase * 0.50f) * 0.14f),
        radius = baseDim * (0.24f + dynH * 0.36f),
        color = coolColor,
        peakAlpha = 0.07f + dynH * 0.72f,
    )
    blob(
        cx = w * (0.62f + cos(phase * 0.42f + 4.2f) * 0.20f),
        cy = h * (0.26f + sin(phase * 0.46f + 1.4f) * 0.14f),
        radius = baseDim * (0.22f + (dynB + dynH) * 0.22f),
        color = violetColor,
        peakAlpha = 0.06f + (dynM * 0.6f + dynB * 0.4f) * 0.66f,
    )
}
