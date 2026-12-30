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
import androidx.compose.ui.graphics.drawscope.withTransform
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
    val spectrumCache = remember { SpectrumBrushCache() }
    val edgeHaloCache = remember(accent, warmColor, coolColor, violetColor) {
        EdgeHaloBrushCache(accent, warmColor, coolColor, violetColor)
    }
    val fluidMeshCache = remember(accent, warmColor, coolColor, violetColor) {
        FluidMeshBrushCache(accent, warmColor, coolColor, violetColor)
    }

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

                    // Prefer raw-PCM Butterworth biquad reactivity signals from VisualizerFrameReq
                    // when available (preserves kick/drop contrast & resists sustained-drone inflation);
                    // otherwise fall back cleanly to bar averages.
                    val sig = PlaybackTelemetry.visualizerSignals.value
                    val bTarget = if (!playing) {
                        0f
                    } else if (sig != null) {
                        (sig.bassEnergy * 0.40f + sig.bassPunch * 0.85f).coerceIn(0f, 1f)
                    } else {
                        (bassAcc / third).coerceIn(0f, 1f)
                    }
                    val mTarget = if (!playing) {
                        0f
                    } else if (sig != null) {
                        (sig.overallEnergy * 0.45f + sig.midPunch * 0.75f).coerceIn(0f, 1f)
                    } else {
                        (midAcc / third).coerceIn(0f, 1f)
                    }
                    val hTarget = if (!playing) {
                        0f
                    } else if (sig != null) {
                        sig.highEnergy.coerceIn(0f, 1f)
                    } else {
                        (highAcc / (displayBands.size - third * 2).coerceAtLeast(1)).coerceIn(0f, 1f)
                    }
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
                brushCache = edgeHaloCache,
                intensity = clampedAlpha,
                isDark = tokens.isDark,
            )

            CavaStyle.FLUID_MESH -> drawVibrantFluidMesh(
                bass = if (live) ambientSmooth[0] else 0.45f,
                mids = if (live) ambientSmooth[1] else 0.40f,
                highs = if (live) ambientSmooth[2] else 0.36f,
                phase = phaseHolder[0],
                brushCache = fluidMeshCache,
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
                brushCache = spectrumCache,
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
private val SilkAmpMuls = floatArrayOf(1.0f, 0.78f, 0.56f)
private val SilkFreqs = floatArrayOf(2.1f, 3.0f, 1.5f)
private val SilkSpeedsPrimary = floatArrayOf(1.8f, -1.35f, 2.1f)
private val SilkSpeedsSecondary = floatArrayOf(-1.4f, 1.7f, -2.0f)
private val SilkAlphaScales = floatArrayOf(0.92f, 0.68f, 0.50f)

internal class SpectrumBrushCache {
    private var barKeyPrimary: Color = Color.Unspecified
    private var barKeySecondary: Color = Color.Unspecified
    private var barKeyMirrored: Boolean = false
    private var barKeyAlpha: Float = -1f
    private var barKeyTop: Float = -1f
    private var barKeyAxis: Float = -1f
    private var barKeyDownBot: Float = -1f
    var barUpBrush: Brush? = null
    var barDownBrush: Brush? = null

    fun ensureBarBrushes(
        primary: Color,
        secondary: Color,
        mirrored: Boolean,
        alpha: Float,
        topY: Float,
        axisY: Float,
        downStart: Float,
        downBot: Float,
    ) {
        if (barUpBrush != null &&
            barKeyPrimary == primary &&
            barKeySecondary == secondary &&
            barKeyMirrored == mirrored &&
            abs(barKeyAlpha - alpha) < 0.005f &&
            abs(barKeyTop - topY) < 0.5f &&
            abs(barKeyAxis - axisY) < 0.5f &&
            abs(barKeyDownBot - downBot) < 0.5f
        ) {
            return
        }
        barKeyPrimary = primary
        barKeySecondary = secondary
        barKeyMirrored = mirrored
        barKeyAlpha = alpha
        barKeyTop = topY
        barKeyAxis = axisY
        barKeyDownBot = downBot
        barUpBrush = Brush.verticalGradient(
            colors = listOf(
                primary.copy(alpha = alpha),
                (if (mirrored) secondary else primary).copy(alpha = alpha * (if (mirrored) 0.56f else 0.36f)),
            ),
            startY = topY,
            endY = axisY,
        )
        barDownBrush = Brush.verticalGradient(
            colors = listOf(
                primary.copy(alpha = alpha * 0.44f),
                Color.Transparent,
            ),
            startY = downStart,
            endY = downBot,
        )
    }

    private var waveKeyColor = Array(4) { Color.Unspecified }
    private var waveKeyAlpha = FloatArray(4) { -1f }
    private var waveKeyTop = FloatArray(4) { -1f }
    private var waveKeyBot = FloatArray(4) { -1f }
    private var waveBrushes = arrayOfNulls<Brush>(4)

    fun waveFillBrush(slot: Int, color: Color, fillAlpha: Float, gradTop: Float, gradBot: Float): Brush {
        val existing = waveBrushes[slot]
        if (existing != null &&
            waveKeyColor[slot] == color &&
            abs(waveKeyAlpha[slot] - fillAlpha) < 0.005f &&
            abs(waveKeyTop[slot] - gradTop) < 0.5f &&
            abs(waveKeyBot[slot] - gradBot) < 0.5f
        ) {
            return existing
        }
        val b = Brush.verticalGradient(
            colors = listOf(color.copy(alpha = fillAlpha), Color.Transparent),
            startY = gradTop,
            endY = gradBot,
        )
        waveKeyColor[slot] = color
        waveKeyAlpha[slot] = fillAlpha
        waveKeyTop[slot] = gradTop
        waveKeyBot[slot] = gradBot
        waveBrushes[slot] = b
        return b
    }

    private var lastDensity: Float = -1f
    var strokePrimaryMain: Stroke = Stroke(width = 2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var strokePrimarySec: Stroke = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var strokeWaveThin: Stroke = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var strokeReflMain: Stroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var strokeReflThin: Stroke = Stroke(width = 1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var silkGlowWide: Stroke = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var silkGlowNarrow: Stroke = Stroke(width = 5.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var silkCoreWide: Stroke = Stroke(width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    var silkCoreNarrow: Stroke = Stroke(width = 1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)

    fun ensureStrokes(density: Float) {
        if (abs(lastDensity - density) < 0.001f) return
        lastDensity = density
        strokePrimaryMain = Stroke(width = 2.8f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        strokePrimarySec = Stroke(width = 2.2f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        strokeWaveThin = Stroke(width = 1.8f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        strokeReflMain = Stroke(width = 1.6f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        strokeReflThin = Stroke(width = 1.2f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        silkGlowWide = Stroke(width = 8f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        silkGlowNarrow = Stroke(width = 5.5f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        silkCoreWide = Stroke(width = 2.5f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        silkCoreNarrow = Stroke(width = 1.7f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
}

private fun unitRadialBrush(color: Color): Brush = Brush.radialGradient(
    colors = listOf(color, color.copy(alpha = 0.40f), Color.Transparent),
    center = Offset.Zero,
    radius = 1f,
)

internal class EdgeHaloBrushCache(
    accent: Color,
    warmColor: Color,
    coolColor: Color,
    violetColor: Color,
) {
    val leftBrushes: Array<Brush>
    val rightBrushes: Array<Brush>

    init {
        val leftPrimary = lerp(accent, violetColor, 0.25f)
        val leftSecondary = lerp(accent, coolColor, 0.40f)
        val rightPrimary = lerp(warmColor, accent, 0.28f)
        val rightSecondary = lerp(coolColor, violetColor, 0.35f)
        leftBrushes = Array(5) { k ->
            val t = k / 4f
            unitRadialBrush(lerp(leftPrimary, leftSecondary, t * 0.65f))
        }
        rightBrushes = Array(5) { k ->
            val t = k / 4f
            unitRadialBrush(lerp(rightPrimary, rightSecondary, t * 0.65f))
        }
    }
}

internal class FluidMeshBrushCache(
    accent: Color,
    warmColor: Color,
    coolColor: Color,
    violetColor: Color,
) {
    val accentBrush: Brush = unitRadialBrush(accent)
    val warmBrush: Brush = unitRadialBrush(warmColor)
    val coolBrush: Brush = unitRadialBrush(coolColor)
    val violetBrush: Brush = unitRadialBrush(violetColor)
}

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
    brushCache: SpectrumBrushCache,
    regionHeight: Float = size.height,
) {
    val w = size.width
    val h = regionHeight
    if (w <= 1f || h <= 1f || bandCount <= 1) return

    brushCache.ensureStrokes(density)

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
            val capCorner = CornerRadius(capH / 2f, capH / 2f)
            val startDn = axisY + 2.dp.toPx()

            brushCache.ensureBarBrushes(
                primary = primaryColor,
                secondary = secondaryColor,
                mirrored = mirrored,
                alpha = alpha,
                topY = axisY - upMaxH,
                axisY = axisY,
                downStart = startDn,
                downBot = startDn + downMaxH,
            )
            val upBrush = brushCache.barUpBrush ?: return
            val downBrush = brushCache.barDownBrush
            val capColor = Color.White.copy(alpha = (alpha * 0.72f).coerceIn(0f, 0.85f))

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
                    brush = upBrush,
                    topLeft = Offset(x, topY),
                    size = Size(barW, upH),
                    cornerRadius = radius,
                )

                if (showPeakCaps && !isSecondaryLayer) {
                    val peak = peakAt(i).coerceIn(0.05f, 1f)
                    val capY = (axisY - upMaxH * peak - capGap).coerceAtLeast(0f)
                    drawRoundRect(
                        color = capColor,
                        topLeft = Offset(x, capY),
                        size = Size(barW, capH),
                        cornerRadius = capCorner,
                    )
                }

                if (mirrored && downMaxH > 2f && downBrush != null) {
                    val dnH = downMaxH * amp
                    drawRoundRect(
                        brush = downBrush,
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
                slot: Int,
                dirSign: Float,
                maxAmpPx: Float,
                ampScale: Float,
                col: Color,
                strokeAlpha: Float,
                fillAlpha: Float,
                shift: Int,
                stroke: Stroke,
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
                    brush = brushCache.waveFillBrush(slot, col, fillAlpha, gradTop, gradBot),
                )
                drawPath(
                    path = linePath,
                    color = col.copy(alpha = strokeAlpha),
                    style = stroke,
                )
            }

            val mainStroke = if (isSecondaryLayer) brushCache.strokePrimarySec else brushCache.strokePrimaryMain
            drawSplinePass(0, -1f, upMaxH, 1.0f, primaryColor, alpha, alpha * 0.30f, 0, mainStroke)
            drawSplinePass(1, -1f, upMaxH, 0.72f, secondaryColor, alpha * 0.62f, alpha * 0.16f, 3, brushCache.strokeWaveThin)

            if (mirrored && downMaxH > 2f) {
                drawLine(
                    color = primaryColor.copy(alpha = alpha * 0.22f),
                    start = Offset(0f, axisY),
                    end = Offset(w, axisY),
                    strokeWidth = 1.dp.toPx(),
                )
                drawSplinePass(2, 1f, downMaxH, 0.85f, primaryColor, alpha * 0.44f, alpha * 0.18f, 0, brushCache.strokeReflMain)
                drawSplinePass(3, 1f, downMaxH, 0.60f, secondaryColor, alpha * 0.28f, alpha * 0.10f, 3, brushCache.strokeReflThin)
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

            val speeds = if (isSecondaryLayer) SilkSpeedsSecondary else SilkSpeedsPrimary

            fun drawRibbon(wi: Int, col: Color, signY: Float, maxAmpPx: Float, alphaScale: Float) {
                linePath.reset()
                for (i in 0..pts) {
                    val frac = i.toFloat() / pts.toFloat()
                    val x = frac * w
                    val env = sin(frac * PI).toFloat()
                    val bIdx = ((frac * bandCount).toInt()).coerceIn(0, bandCount - 1)
                    val energy = (0.14f + ampAt(bIdx).coerceIn(0.04f, 1f) * 0.92f) * SilkAmpMuls[wi]
                    val osc = sin((frac * 2.0 * PI * SilkFreqs[wi]) + phase * speeds[wi] + wi).toFloat()
                    val dy = signY * (0.24f + 0.76f * abs(osc)) * maxAmpPx * energy * env
                    val y = centerY + dy
                    if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
                }
                val baseA = (alpha * SilkAlphaScales[wi] * alphaScale).coerceIn(0f, 1f)
                val glowStroke = if (wi == 0) brushCache.silkGlowWide else brushCache.silkGlowNarrow
                val coreStroke = if (wi == 0) brushCache.silkCoreWide else brushCache.silkCoreNarrow
                drawPath(
                    path = linePath,
                    color = col.copy(alpha = baseA * 0.26f),
                    style = glowStroke,
                )
                drawPath(
                    path = linePath,
                    color = col.copy(alpha = baseA),
                    style = coreStroke,
                )
            }

            for (wi in 0..2) {
                val col = when (wi) {
                    0 -> primaryColor
                    1 -> secondaryColor
                    else -> warmColor
                }
                drawRibbon(wi, col, -1f, waveUpPx, 1.0f)
                if (mirrored && waveDnPx > 2f) {
                    drawRibbon(wi, col, 1f, waveDnPx, 0.46f)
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
    brushCache: EdgeHaloBrushCache,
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
    val plumes = 5
    for (k in 0 until plumes) {
        val t = (k + 0.5f) / plumes.toFloat() // 0.10 .. 0.90 along vertical edge
        val env = sin(t * PI).toFloat() // softer near top/bottom corners, fullest in middle
        val waveL = 0.5f + 0.5f * sin(phase * 1.35f + k * 1.15f)
        val waveR = 0.5f + 0.5f * cos(phase * 1.25f + k * 1.20f + 0.8f)

        // Left edge undulating soft halo plume (zero border, cached unit radial gradient)
        val reachL = w * (0.10f + dynL * 0.26f + waveL * dynL * 0.10f) * (0.65f + 0.35f * env)
        val radiusL = maxOf(reachL * 1.45f, h * 0.22f)
        val alphaL = ((0.04f + dynL * 0.84f * (0.72f + 0.28f * waveL)) * env * intensity).coerceIn(0f, maxAlpha)
        if (alphaL > 0.01f) {
            val cy = h * t
            withTransform({
                translate(left = -radiusL * 0.36f, top = cy)
                scale(scaleX = radiusL, scaleY = radiusL, pivot = Offset.Zero)
            }) {
                drawCircle(
                    brush = brushCache.leftBrushes[k],
                    radius = 1f,
                    center = Offset.Zero,
                    alpha = alphaL,
                )
            }
        }

        // Right edge undulating soft halo plume
        val reachR = w * (0.10f + dynR * 0.26f + waveR * dynR * 0.10f) * (0.65f + 0.35f * env)
        val radiusR = maxOf(reachR * 1.45f, h * 0.22f)
        val alphaR = ((0.04f + dynR * 0.84f * (0.72f + 0.28f * waveR)) * env * intensity).coerceIn(0f, maxAlpha)
        if (alphaR > 0.01f) {
            val cy = h * t
            withTransform({
                translate(left = w + radiusR * 0.36f, top = cy)
                scale(scaleX = radiusR, scaleY = radiusR, pivot = Offset.Zero)
            }) {
                drawCircle(
                    brush = brushCache.rightBrushes[k],
                    radius = 1f,
                    center = Offset.Zero,
                    alpha = alphaR,
                )
            }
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
    brushCache: FluidMeshBrushCache,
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

    fun blob(cx: Float, cy: Float, radius: Float, brush: Brush, peakAlpha: Float) {
        val a = (peakAlpha * intensity * boost).coerceIn(0f, 0.88f)
        if (a <= 0.01f) return
        val r = radius.coerceAtLeast(16f)
        withTransform({
            translate(left = cx, top = cy)
            scale(scaleX = r, scaleY = r, pivot = Offset.Zero)
        }) {
            drawCircle(
                brush = brush,
                radius = 1f,
                center = Offset.Zero,
                alpha = a,
            )
        }
    }

    blob(
        cx = w * (0.24f + sin(phase * 0.55f) * 0.20f),
        cy = h * (0.34f + cos(phase * 0.42f) * 0.16f),
        radius = baseDim * (0.26f + dynB * 0.40f),
        brush = brushCache.accentBrush,
        peakAlpha = 0.08f + dynB * 0.78f,
    )
    blob(
        cx = w * (0.76f + cos(phase * 0.48f) * 0.18f),
        cy = h * (0.46f + sin(phase * 0.56f) * 0.16f),
        radius = baseDim * (0.24f + dynM * 0.38f),
        brush = brushCache.warmBrush,
        peakAlpha = 0.07f + dynM * 0.74f,
    )
    blob(
        cx = w * (0.46f + sin(phase * 0.38f + 2.1f) * 0.22f),
        cy = h * (0.68f + cos(phase * 0.50f) * 0.14f),
        radius = baseDim * (0.24f + dynH * 0.36f),
        brush = brushCache.coolBrush,
        peakAlpha = 0.07f + dynH * 0.72f,
    )
    blob(
        cx = w * (0.62f + cos(phase * 0.42f + 4.2f) * 0.20f),
        cy = h * (0.26f + sin(phase * 0.46f + 1.4f) * 0.14f),
        radius = baseDim * (0.22f + (dynB + dynH) * 0.22f),
        brush = brushCache.violetBrush,
        peakAlpha = 0.06f + (dynM * 0.6f + dynB * 0.4f) * 0.66f,
    )
}
