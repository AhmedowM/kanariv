package com.kanariv.shared.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import com.kanariv.shared.data.VisualizerFeedKey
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
    feedKey: VisualizerFeedKey? = null,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    if (motionMode == MotionMode.OFF) return

    val reducedMotion = motionMode != MotionMode.FULL
    val clampedAlpha = alpha.coerceIn(0f, 1f)
    val accent = tokens.accent
    val palette = remember(accent, tokens.isDark) { VisualizerPalette.forAccent(accent, tokens.isDark) }
    val warmColor = palette.warm
    val coolColor = palette.cool
    val violetColor = palette.violet
    val secondaryTint = palette.analogous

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
    // Zero-allocation ring buffer for 3D wireframe terrain waterfall (14 rows x 28 cols).
    val terrainRows = 14
    val terrainCols = 28
    val terrainHistory = remember { Array(terrainRows) { FloatArray(terrainCols) { 0.04f } } }
    val terrainMeta = remember { IntArray(1) } // [0] = head index
    val terrainScrollAccum = remember { FloatArray(1) }
    // Zero-allocation pooled particle buffer: [angle, dist, speed, life, colorSlot] per particle.
    val particleCount = 96
    val particlePool = remember {
        FloatArray(particleCount * 5) { idx ->
            val p = idx / 5
            when (idx % 5) {
                0 -> (p * 2.399963f) % (2f * PI.toFloat()) // golden-angle spread
                1 -> (p % 17) / 17f * 0.9f
                2 -> 0.25f + ((p * 37) % 100) / 160f
                3 -> 0.1f + ((p * 53) % 100) / 120f
                else -> (p % 4).toFloat()
            }
        }
    }
    val punchSmooth = remember { FloatArray(3) } // [0]=bassPunch, [1]=midPunch, [2]=highEnergy

    val currentFeedKey by rememberUpdatedState(feedKey)
    val currentHighRefreshRate by rememberUpdatedState(tokens.appearance.visualizerHighRefreshRate)
    if (liveFromTelemetry && !reducedMotion) {
        LaunchedEffect(barCount, style) {
            var lastNanos = 0L
            while (true) {
                var shouldSuspendUntilPlaying = false
                withFrameNanos { nanos ->
                    // Pace to ~60 FPS by default (skipping every 2nd Vsync on 120 Hz displays)
                    // unless the user opts into native 120 Hz in Visualizers settings.
                    val minFrameNanos = if (currentHighRefreshRate) 0L else 15_500_000L
                    if (lastNanos != 0L && (nanos - lastNanos) < minFrameNanos) return@withFrameNanos
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val feed = PlaybackTelemetry.feedFor(currentFeedKey)
                    val target = feed?.bands ?: PlaybackTelemetry.spectrumBands.value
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
                    val sig = feed?.signals ?: PlaybackTelemetry.visualizerSignals.value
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

                    val bpTarget = if (playing && sig != null) sig.bassPunch.coerceIn(0f, 1f) else if (playing) (bassAcc / third).coerceIn(0f, 1f) else 0f
                    val mpTarget = if (playing && sig != null) sig.midPunch.coerceIn(0f, 1f) else if (playing) (midAcc / third).coerceIn(0f, 1f) else 0f
                    val hiTarget = if (playing && sig != null) sig.highEnergy.coerceIn(0f, 1f) else if (playing) (highAcc / (displayBands.size - third * 2).coerceAtLeast(1)).coerceIn(0f, 1f) else 0f
                    punchSmooth[0] += (bpTarget - punchSmooth[0]) * (dt * if (bpTarget > punchSmooth[0]) 24f else 6.5f).coerceIn(0f, 1f)
                    punchSmooth[1] += (mpTarget - punchSmooth[1]) * (dt * if (mpTarget > punchSmooth[1]) 20f else 7.5f).coerceIn(0f, 1f)
                    punchSmooth[2] += (hiTarget - punchSmooth[2]) * (dt * if (hiTarget > punchSmooth[2]) 18f else 8.5f).coerceIn(0f, 1f)

                    if (playing && style == CavaStyle.TERRAIN_3D) {
                        terrainScrollAccum[0] += dt
                        if (terrainScrollAccum[0] >= 0.045f) {
                            terrainScrollAccum[0] = 0f
                            val head = (terrainMeta[0] + terrainRows - 1) % terrainRows
                            terrainMeta[0] = head
                            val row = terrainHistory[head]
                            for (c in 0 until terrainCols) {
                                val srcIdx = (c * displayBands.size / terrainCols).coerceIn(0, displayBands.lastIndex)
                                row[c] = displayBands[srcIdx]
                            }
                        }
                    }

                    if (playing && style == CavaStyle.PARTICLES) {
                        val speedBoost = 0.55f + punchSmooth[0] * 2.1f + punchSmooth[1] * 0.7f
                        for (p in 0 until particleCount) {
                            val base = p * 5
                            var dist = particlePool[base + 1] + particlePool[base + 2] * speedBoost * dt
                            var life = particlePool[base + 3] - dt * (0.42f + (1f - punchSmooth[0]) * 0.25f)
                            if (life <= 0f || dist > 1.25f) {
                                particlePool[base] = (particlePool[base] + 0.618f + punchSmooth[1] * 0.9f) % (2f * PI.toFloat())
                                dist = 0.06f + (p % 7) * 0.015f
                                particlePool[base + 2] = 0.24f + ((p * 29) % 100) / 150f + punchSmooth[0] * 0.45f
                                life = 0.65f + ((p * 41) % 35) / 100f
                            }
                            particlePool[base + 1] = dist
                            particlePool[base + 3] = life
                        }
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

            CavaStyle.RADIAL_RING -> drawRadialPhonkRing(
                bandCount = n,
                ampAt = ::ampAt,
                bassPunch = if (live) punchSmooth[0] else 0.45f,
                midPunch = if (live) punchSmooth[1] else 0.30f,
                highEnergy = if (live) punchSmooth[2] else 0.35f,
                phase = phaseHolder[0],
                primaryColor = accent,
                secondaryColor = secondaryTint,
                warmColor = warmColor,
                alpha = clampedAlpha,
                linePath = linePath,
                fillPath = fillPath,
            )

            CavaStyle.TERRAIN_3D -> drawTerrain3D(
                history = terrainHistory,
                head = terrainMeta[0],
                bassPunch = if (live) punchSmooth[0] else 0.35f,
                primaryColor = accent,
                secondaryColor = coolColor,
                alpha = clampedAlpha,
                rowPath = linePath,
            )

            CavaStyle.PARTICLES -> drawParticleBurst(
                pool = particlePool,
                count = particleCount,
                bassPunch = if (live) punchSmooth[0] else 0.42f,
                midPunch = if (live) punchSmooth[1] else 0.28f,
                highEnergy = if (live) punchSmooth[2] else 0.36f,
                primaryColor = accent,
                warmColor = warmColor,
                coolColor = coolColor,
                violetColor = violetColor,
                alpha = clampedAlpha,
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

        CavaStyle.LED_BARS -> {
            val gap = 3.dp.toPx()
            val barW = ((w - gap * (bandCount - 1)) / bandCount).coerceAtLeast(2f)
            val segCount = 12
            val segGap = 2.dp.toPx()
            val segH = ((upMaxH - segGap * (segCount - 1)) / segCount).coerceAtLeast(2f)
            val segRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
            val startDn = axisY + 2.dp.toPx()
            val dnSegCount = 5
            val dnSegH = ((downMaxH - segGap * (dnSegCount - 1)) / dnSegCount).coerceAtLeast(1.5f)

            for (i in 0 until bandCount) {
                val amp = ampAt(i).coerceIn(0.05f, 1f)
                val lit = (amp * segCount).toInt().coerceIn(1, segCount)
                val x = i * (barW + gap)
                for (s in 0 until lit) {
                    val frac = s.toFloat() / (segCount - 1).coerceAtLeast(1)
                    val col = when {
                        frac > 0.78f -> warmColor
                        frac > 0.48f -> lerp(primaryColor, warmColor, (frac - 0.48f) / 0.30f)
                        else -> lerp(secondaryColor, primaryColor, frac / 0.48f)
                    }
                    val y = axisY - (s + 1) * segH - s * segGap
                    drawRoundRect(
                        color = col.copy(alpha = (alpha * (0.68f + 0.32f * frac)).coerceIn(0f, 1f)),
                        topLeft = Offset(x, y),
                        size = Size(barW, segH),
                        cornerRadius = segRadius,
                    )
                }
                if (showPeakCaps && !isSecondaryLayer) {
                    val peakIdx = ((peakAt(i).coerceIn(0.05f, 1f)) * segCount).toInt().coerceIn(1, segCount) - 1
                    val py = axisY - (peakIdx + 1) * segH - peakIdx * segGap
                    drawRoundRect(
                        color = Color.White.copy(alpha = (alpha * 0.78f).coerceIn(0f, 0.9f)),
                        topLeft = Offset(x, py),
                        size = Size(barW, segH * 0.7f),
                        cornerRadius = segRadius,
                    )
                }
                if (mirrored && downMaxH > 4f) {
                    val dnLit = (amp * dnSegCount).toInt().coerceIn(0, dnSegCount)
                    for (s in 0 until dnLit) {
                        val fade = 1f - s.toFloat() / dnSegCount
                        val y = startDn + s * (dnSegH + segGap)
                        drawRoundRect(
                            color = primaryColor.copy(alpha = (alpha * 0.34f * fade).coerceIn(0f, 0.45f)),
                            topLeft = Offset(x, y),
                            size = Size(barW, dnSegH),
                            cornerRadius = segRadius,
                        )
                    }
                }
            }
        }

        CavaStyle.EDGE_HALO, CavaStyle.FLUID_MESH, CavaStyle.RADIAL_RING, CavaStyle.TERRAIN_3D, CavaStyle.PARTICLES -> Unit
    }
}

/**
 * Borderless, undulating **left & right edge-only** soft light halo.
 * Uses overlapping edge-anchored soft radial plumes whose reach undulates smoothly like waves
 * with strong musical dynamic range (subtle at quiet passages, vivid on kicks/snares/swells).
 */
internal data class HarmonizedVisualizerPalette(
    val primary: Color,
    val analogous: Color,
    val warm: Color,
    val cool: Color,
    val violet: Color,
)

internal object VisualizerPalette {
    fun forAccent(accent: Color, isDark: Boolean): HarmonizedVisualizerPalette {
        val (hue, sat, _) = rgbToHsv(accent)
        val baseSat = sat.coerceIn(if (isDark) 0.56f else 0.64f, if (isDark) 0.86f else 0.90f)
        val baseVal = if (isDark) 0.95f else 0.68f
        val primary = Color.hsv(hue, baseSat, baseVal)
        val analogous = Color.hsv((hue + 34f) % 360f, (baseSat * 0.95f).coerceIn(0.45f, 0.88f), if (isDark) 0.94f else 0.64f)
        val warm = Color.hsv((hue + 318f) % 360f, (baseSat * 1.05f).coerceIn(0.62f, 0.92f), if (isDark) 0.98f else 0.72f)
        val cool = Color.hsv((hue + 142f) % 360f, (baseSat * 0.96f).coerceIn(0.55f, 0.88f), if (isDark) 0.94f else 0.62f)
        val violet = Color.hsv((hue + 228f) % 360f, (baseSat * 0.94f).coerceIn(0.52f, 0.86f), if (isDark) 0.92f else 0.60f)
        return HarmonizedVisualizerPalette(
            primary = primary,
            analogous = analogous,
            warm = warm,
            cool = cool,
            violet = violet,
        )
    }

    private fun rgbToHsv(color: Color): Triple<Float, Float, Float> {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val delta = maxC - minC
        val hue = when {
            delta < 1e-5f -> 168f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val sat = if (maxC < 1e-5f) 0f else delta / maxC
        return Triple(hue, sat, maxC)
    }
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

/**
 * Trap Nation / Phonk style circular mirrored spectrum ring:
 * - `bassPunch` expands the entire ring outward ("trying to escape")
 * - `midPunch` flashes a crisp outer harmonic ring
 * - `highEnergy` drives outer spike shimmer
 */
private fun DrawScope.drawRadialPhonkRing(
    bandCount: Int,
    ampAt: (Int) -> Float,
    bassPunch: Float,
    midPunch: Float,
    highEnergy: Float,
    phase: Float,
    primaryColor: Color,
    secondaryColor: Color,
    warmColor: Color,
    alpha: Float,
    linePath: Path,
    fillPath: Path,
) {
    val w = size.width
    val h = size.height
    if (w <= 4f || h <= 4f || bandCount < 4) return

    val cx = w * 0.5f
    val cy = h * 0.46f
    val minDim = min(w, h)
    // Dramatic bassPunch scale expansion (up to +24% radius on hard kicks/drops).
    val punchScale = 1f + bassPunch * bassPunch * 0.24f + bassPunch * 0.05f
    val baseRadius = minDim * 0.22f * punchScale
    val maxSpike = minDim * 0.19f * (0.85f + bassPunch * 0.45f)

    // Soft glowing bloom backdrop ring.
    drawCircle(
        color = primaryColor.copy(alpha = (alpha * (0.14f + bassPunch * 0.34f)).coerceIn(0f, 0.55f)),
        radius = baseRadius * (1.06f + bassPunch * 0.12f),
        center = Offset(cx, cy),
        style = Stroke(width = (10f + bassPunch * 18f).dp.toPx() * 0.35f),
    )

    // Mirrored radial spikes (64 points around 360 deg).
    val pts = 64
    linePath.reset()
    fillPath.reset()
    val rot = phase * 0.08f
    for (i in 0 until pts) {
        val half = pts / 2
        val sym = if (i < half) i else (pts - 1 - i)
        val bandIdx = (sym * (bandCount - 1) / half.coerceAtLeast(1)).coerceIn(0, bandCount - 1)
        val amp = ampAt(bandIdx).coerceIn(0.04f, 1f)
        val shimmer = 1f + highEnergy * 0.18f * sin(phase * 3.2f + i * 0.7f)
        val angle = rot + (i.toFloat() / pts) * 2f * PI.toFloat() - (PI.toFloat() / 2f)
        val rOut = baseRadius + amp * maxSpike * shimmer
        val x = cx + cos(angle) * rOut
        val y = cy + sin(angle) * rOut
        if (i == 0) {
            linePath.moveTo(x, y)
            fillPath.moveTo(x, y)
        } else {
            linePath.lineTo(x, y)
            fillPath.lineTo(x, y)
        }
    }
    linePath.close()
    fillPath.close()

    drawPath(
        path = fillPath,
        color = lerp(primaryColor, warmColor, bassPunch * 0.55f).copy(alpha = (alpha * 0.18f).coerceIn(0f, 0.35f)),
    )
    drawPath(
        path = linePath,
        color = primaryColor.copy(alpha = (alpha * 0.38f).coerceIn(0f, 0.55f)),
        style = Stroke(width = 7.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round),
    )
    drawPath(
        path = linePath,
        color = lerp(secondaryColor, Color.White, bassPunch * 0.45f).copy(alpha = (alpha * 0.92f).coerceIn(0f, 1f)),
        style = Stroke(width = 2.2.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round),
    )

    // Crisp inner ring & midPunch outer pulse ring.
    drawCircle(
        color = Color.White.copy(alpha = (alpha * (0.45f + bassPunch * 0.45f)).coerceIn(0f, 0.95f)),
        radius = baseRadius,
        center = Offset(cx, cy),
        style = Stroke(width = 1.6.dp.toPx()),
    )
    if (midPunch > 0.08f) {
        drawCircle(
            color = warmColor.copy(alpha = (alpha * midPunch * 0.65f).coerceIn(0f, 0.72f)),
            radius = baseRadius * (1.12f + midPunch * 0.25f),
            center = Offset(cx, cy),
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

/**
 * 3D perspective scrolling wireframe terrain / waterfall receding into the horizon.
 * Reuses a single [Path] and ring buffer for zero per-frame allocations.
 */
private fun DrawScope.drawTerrain3D(
    history: Array<FloatArray>,
    head: Int,
    bassPunch: Float,
    primaryColor: Color,
    secondaryColor: Color,
    alpha: Float,
    rowPath: Path,
) {
    val w = size.width
    val h = size.height
    if (w <= 4f || h <= 4f) return
    val rows = history.size
    val cols = history[0].size
    val horizonY = h * (0.28f - bassPunch * 0.04f)
    val floorY = h * 0.92f
    val cx = w * 0.5f

    for (r in rows - 1 downTo 0) {
        val depth = r.toFloat() / (rows - 1).coerceAtLeast(1) // 0=nearest, 1=horizon
        val persp = 1f - depth * 0.72f
        val yBase = floorY + (horizonY - floorY) * (depth * 0.85f + depth * depth * 0.15f)
        val rowSpanW = w * (1.12f - depth * 0.66f)
        val ampScale = h * 0.17f * persp * (0.85f + bassPunch * 0.40f)
        val data = history[(head + r) % rows]

        rowPath.reset()
        for (c in 0 until cols) {
            val t = c.toFloat() / (cols - 1).coerceAtLeast(1) - 0.5f
            val x = cx + t * rowSpanW
            val ridge = data[c].coerceIn(0f, 1f)
            val y = yBase - ridge * ampScale
            if (c == 0) rowPath.moveTo(x, y) else rowPath.lineTo(x, y)
        }
        val rowAlpha = ((1f - depth * 0.82f) * alpha * (0.65f + bassPunch * 0.35f)).coerceIn(0f, 0.95f)
        val col = lerp(primaryColor, secondaryColor, depth)
        drawPath(
            path = rowPath,
            color = col.copy(alpha = rowAlpha),
            style = Stroke(width = (1.1f + (1f - depth) * 1.4f).dp.toPx(), join = StrokeJoin.Round),
        )
    }
}

/**
 * Pooled radial particle burst field (zero per-frame allocations).
 * `bassPunch` accelerates radial burst velocity & dot size; `highEnergy` brightens sparks.
 */
private fun DrawScope.drawParticleBurst(
    pool: FloatArray,
    count: Int,
    bassPunch: Float,
    midPunch: Float,
    highEnergy: Float,
    primaryColor: Color,
    warmColor: Color,
    coolColor: Color,
    violetColor: Color,
    alpha: Float,
) {
    val w = size.width
    val h = size.height
    if (w <= 4f || h <= 4f) return
    val cx = w * 0.5f
    val cy = h * 0.46f
    val maxR = min(w, h) * 0.52f

    // Subtle central pulse core.
    drawCircle(
        color = primaryColor.copy(alpha = (alpha * (0.10f + bassPunch * 0.25f)).coerceIn(0f, 0.4f)),
        radius = min(w, h) * (0.10f + bassPunch * 0.11f),
        center = Offset(cx, cy),
    )

    for (p in 0 until count) {
        val base = p * 5
        val angle = pool[base]
        val dist = pool[base + 1]
        val life = pool[base + 3].coerceIn(0f, 1f)
        val slot = pool[base + 4].toInt()
        val r = dist * maxR
        val x = cx + cos(angle) * r
        val y = cy + sin(angle) * r
        val col = when (slot) {
            0 -> primaryColor
            1 -> warmColor
            2 -> coolColor
            else -> violetColor
        }
        val dotR = ((1.8f + life * 2.8f + bassPunch * 2.2f) * 0.55f).dp.toPx()
        val dotA = (life * (0.55f + highEnergy * 0.35f + midPunch * 0.20f) * alpha).coerceIn(0f, 0.95f)
        drawCircle(
            color = col.copy(alpha = dotA),
            radius = dotR,
            center = Offset(x, y),
        )
    }
}
