package com.kanariv.shared.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full-bleed backdrop supporting all 5 configurable modes:
 * Flat, Flat Texture, Cover Blur (pre-blurred off-main-thread for 60 FPS),
 * procedural Abstract 3D Blur, and Custom Image.
 *
 * The outer Crossfade is keyed ONLY on [BackdropMode] so playback ticks and track
 * changes NEVER destroy or reset [ProceduralAbstract3DBackdrop]'s infinite animation.
 */
@Composable
fun KanarivBackdrop(
    coverBitmap: ImageBitmap?,
    seedKey: String,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val reducedMotion = motionMode != MotionMode.FULL
    val settings = tokens.appearance

    Crossfade(
        targetState = settings.backdropMode,
        animationSpec = MotionTokens.enterSpec(durationMs = 380, motionMode = motionMode),
        label = "backdropModeCrossfade",
        modifier = modifier.fillMaxSize(),
    ) { mode ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(tokens.baseBackground),
        ) {
            when (mode) {
                BackdropMode.FLAT -> Unit

                BackdropMode.FLAT_TEXTURE -> {
                    Crossfade(
                        targetState = seedKey,
                        animationSpec = MotionTokens.enterSpec(durationMs = 340, motionMode = motionMode),
                        label = "flatTextureSeed",
                        modifier = Modifier.fillMaxSize(),
                    ) { key ->
                        SeededAmbientGradient(
                            seedKey = key,
                            isDark = tokens.isDark,
                            subtle = true,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    GrainOverlay(
                        intensity = settings.textureIntensity,
                        isDark = tokens.isDark,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                BackdropMode.COVER_BLUR -> {
                    // Constant-opacity alpha-over blend: keep the previous blurred backdrop at
                    // full alpha=1 underneath and fade ONLY the incoming blurred bitmap 0->1 on top.
                    // This eliminates the mid-fade luminance dip/flash of standard Crossfade!
                    var previousBlurred by remember { mutableStateOf<ImageBitmap?>(null) }
                    var currentBlurred by remember { mutableStateOf<ImageBitmap?>(null) }
                    var lastComputedKey by remember { mutableStateOf<String?>(null) }
                    val blendAlpha = remember { Animatable(1f) }
                    val blurBucket = (settings.blurDp / 4f).toInt()
                    val bmpIdentity = coverBitmap?.let { System.identityHashCode(it) } ?: 0
                    val cacheKey = "$seedKey:$blurBucket:$bmpIdentity"

                    LaunchedEffect(cacheKey, coverBitmap, motionMode) {
                        val nextBmp = if (coverBitmap == null) {
                            null
                        } else if (lastComputedKey != cacheKey || currentBlurred == null) {
                            PlatformArtwork.getBlurredBackdrop("$seedKey:$bmpIdentity", coverBitmap, settings.blurDp)
                        } else {
                            currentBlurred
                        }
                        lastComputedKey = cacheKey
                        if (nextBmp !== currentBlurred) {
                            previousBlurred = currentBlurred
                            currentBlurred = nextBmp
                            if (motionMode == MotionMode.OFF || previousBlurred == null) {
                                blendAlpha.snapTo(1f)
                                previousBlurred = null
                            } else {
                                blendAlpha.snapTo(0f)
                                blendAlpha.animateTo(
                                    1f,
                                    tween(
                                        durationMillis = if (motionMode == MotionMode.REDUCED) 200 else 420,
                                        easing = MotionTokens.ExpressiveEasing,
                                    ),
                                )
                                previousBlurred = null
                            }
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        val prev = previousBlurred
                        val cur = currentBlurred
                        if (prev != null) {
                            Image(
                                bitmap = prev,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else if (cur == null) {
                            SeededAmbientGradient(
                                seedKey = seedKey,
                                isDark = tokens.isDark,
                                subtle = false,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (cur != null) {
                            Image(
                                bitmap = cur,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = blendAlpha.value },
                            )
                        } else if (prev != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = blendAlpha.value },
                            ) {
                                SeededAmbientGradient(
                                    seedKey = seedKey,
                                    isDark = tokens.isDark,
                                    subtle = false,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                    if (settings.textureIntensity > 0f) {
                        GrainOverlay(
                            intensity = settings.textureIntensity * 0.45f,
                            isDark = tokens.isDark,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(tokens.scrimBase.copy(alpha = settings.scrimAlpha)),
                    )
                }

                BackdropMode.ABSTRACT_3D_BLUR -> {
                    val effectiveMotion = if (reducedMotion) Abstract3DMotion.STATIC else settings.abstract3DMotion
                    val renderedNative = PlatformStudio3DBackdrop(
                        isDark = tokens.isDark,
                        accent = tokens.accent,
                        shape = settings.abstract3DShape,
                        motion = effectiveMotion,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!renderedNative) {
                        ProceduralAbstract3DBackdrop(
                            isDark = tokens.isDark,
                            accent = tokens.accent,
                            shape = settings.abstract3DShape,
                            motion = effectiveMotion,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (settings.textureIntensity > 0f && !renderedNative) {
                        GrainOverlay(
                            intensity = settings.textureIntensity * 0.35f,
                            isDark = tokens.isDark,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                tokens.scrimBase.copy(
                                    alpha = when {
                                        renderedNative && tokens.isDark -> settings.scrimAlpha * 0.32f
                                        renderedNative -> settings.scrimAlpha * 0.22f
                                        tokens.isDark -> settings.scrimAlpha
                                        else -> settings.scrimAlpha * 0.55f
                                    },
                                ),
                            ),
                    )
                }

                BackdropMode.CUSTOM_IMAGE -> {
                    var customBlurred by remember { mutableStateOf<ImageBitmap?>(null) }
                    LaunchedEffect(settings.customImageUri, settings.blurDp) {
                        val uri = settings.customImageUri
                        customBlurred = if (uri.isNullOrBlank()) {
                            null
                        } else {
                            val raw = PlatformArtwork.decodeCustomImage(uri)
                            PlatformArtwork.getBlurredBackdrop("custom:$uri", raw, settings.blurDp)
                        }
                    }
                    if (customBlurred != null) {
                        Image(
                            bitmap = customBlurred!!,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        SeededAmbientGradient(
                            seedKey = seedKey,
                            isDark = tokens.isDark,
                            subtle = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(tokens.scrimBase.copy(alpha = settings.scrimAlpha)),
                    )
                }
            }
        }
    }
}

/**
 * Deterministic album-seeded gradient palette so coverless tracks still look intentional.
 */
@Composable
fun SeededAmbientGradient(
    seedKey: String,
    isDark: Boolean,
    subtle: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = remember(seedKey, isDark) { seededColors(seedKey, isDark) }
    val alpha = if (subtle) 0.22f else 0.85f
    Box(
        modifier = modifier
            .clipToBounds()
            .drawWithCache {
                if (size.width <= 0f || size.height <= 0f) {
                    return@drawWithCache onDrawBehind {}
                }
                val linear = Brush.linearGradient(
                    colors = listOf(
                        palette.first.copy(alpha = alpha),
                        palette.second.copy(alpha = alpha * 0.7f),
                        palette.third.copy(alpha = alpha),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val rad1 = Brush.radialGradient(
                    colors = listOf(palette.first.copy(alpha = alpha * 0.9f), Color.Transparent),
                    center = Offset(size.width * 0.2f, size.height * 0.22f),
                    radius = size.maxDimension * 0.65f,
                )
                val rad2 = Brush.radialGradient(
                    colors = listOf(palette.third.copy(alpha = alpha * 0.8f), Color.Transparent),
                    center = Offset(size.width * 0.82f, size.height * 0.74f),
                    radius = size.maxDimension * 0.65f,
                )
                onDrawBehind {
                    drawRect(brush = linear)
                    drawRect(brush = rad1)
                    drawRect(brush = rad2)
                }
            },
    )
}

/**
 * Purely procedural Compose Canvas 3D-object backdrop supporting 4 rendered 3D objects
 * ([Abstract3DShape.ORBS], [Abstract3DShape.CRYSTAL], [Abstract3DShape.TORUS_RINGS],
 * [Abstract3DShape.RIBBON_HELIX]) and 3 motion modes ([Abstract3DMotion.REACTIVE],
 * [Abstract3DMotion.ACTIVE], [Abstract3DMotion.STATIC]).
 *
 * Uses cached unit radial brushes and pre-allocated projection buffers for zero per-frame
 * heap allocations, reading [PlaybackTelemetry.visualizerSignals] inside `withFrameNanos`
 * so the parent Compose tree incurs zero recompositions.
 */
private val ICO_PHI = ((1.0 + sqrt(5.0)) * 0.5).toFloat()
private val ICO_VERTICES: FloatArray = run {
    val raw = floatArrayOf(
        -1f, ICO_PHI, 0f, 1f, ICO_PHI, 0f, -1f, -ICO_PHI, 0f, 1f, -ICO_PHI, 0f,
        0f, -1f, ICO_PHI, 0f, 1f, ICO_PHI, 0f, -1f, -ICO_PHI, 0f, 1f, -ICO_PHI,
        ICO_PHI, 0f, -1f, ICO_PHI, 0f, 1f, -ICO_PHI, 0f, -1f, -ICO_PHI, 0f, 1f,
    )
    for (i in 0 until 12) {
        val b = i * 3
        val len = sqrt(raw[b] * raw[b] + raw[b + 1] * raw[b + 1] + raw[b + 2] * raw[b + 2])
        raw[b] /= len
        raw[b + 1] /= len
        raw[b + 2] /= len
    }
    raw
}
private val ICO_FACES: IntArray = intArrayOf(
    0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11,
    1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
    3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9,
    4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1,
)

@Composable
private fun ProceduralAbstract3DBackdrop(
    isDark: Boolean,
    accent: Color,
    shape: Abstract3DShape,
    motion: Abstract3DMotion,
    modifier: Modifier = Modifier,
) {
    val palette = remember(accent, isDark) { VisualizerPalette.forAccent(accent, isDark) }
    val c1 = palette.primary
    val c2 = palette.cool
    val c3 = palette.warm
    val c4 = palette.violet

    val orbBrushes = remember(c1, c2, c3, isDark) {
        val boost = if (isDark) 1f else 0.78f
        Triple(
            Brush.radialGradient(
                colors = listOf(c1.copy(alpha = 0.62f * boost), c1.copy(alpha = 0.22f * boost), Color.Transparent),
                center = Offset.Zero,
                radius = 1f,
            ),
            Brush.radialGradient(
                colors = listOf(c2.copy(alpha = 0.56f * boost), c2.copy(alpha = 0.20f * boost), Color.Transparent),
                center = Offset.Zero,
                radius = 1f,
            ),
            Brush.radialGradient(
                colors = listOf(c3.copy(alpha = 0.44f * boost), c3.copy(alpha = 0.14f * boost), Color.Transparent),
                center = Offset.Zero,
                radius = 1f,
            ),
        )
    }

    val phaseHolder = remember { FloatArray(1) { 0.75f } }
    // Smoothed reactivity scalars: [0]=bassPunch, [1]=midPunch, [2]=highEnergy
    val energySmooth = remember { FloatArray(3) }
    var frameTick by remember { mutableIntStateOf(0) }
    val projectedPts = remember { FloatArray(12 * 3) } // x, y, z per icosahedron vertex
    val faceOrder = remember { IntArray(20) { it } }
    val faceDepths = remember { FloatArray(20) }
    val polyPath = remember { Path() }

    LaunchedEffect(motion) {
        if (motion == Abstract3DMotion.STATIC) {
            energySmooth[0] = 0f
            energySmooth[1] = 0f
            energySmooth[2] = 0f
            frameTick++
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                // Pace Compose 3D fallback to ~60 FPS on 120 Hz displays to halve GPU/CPU power.
                if (lastNanos != 0L && (nanos - lastNanos) < 15_500_000L) return@withFrameNanos
                val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = nanos
                val reactive = motion == Abstract3DMotion.REACTIVE && PlaybackTelemetry.isPlaying.value
                val sig = if (reactive) PlaybackTelemetry.visualizerSignals.value else null
                val bTarget = sig?.bassPunch?.coerceIn(0f, 1f) ?: 0f
                val mTarget = sig?.midPunch?.coerceIn(0f, 1f) ?: 0f
                val hTarget = sig?.highEnergy?.coerceIn(0f, 1f) ?: 0f

                energySmooth[0] += (bTarget - energySmooth[0]) * (dt * if (bTarget > energySmooth[0]) 18f else 5.5f).coerceIn(0f, 1f)
                energySmooth[1] += (mTarget - energySmooth[1]) * (dt * if (mTarget > energySmooth[1]) 15f else 5.5f).coerceIn(0f, 1f)
                energySmooth[2] += (hTarget - energySmooth[2]) * (dt * if (hTarget > energySmooth[2]) 14f else 6.0f).coerceIn(0f, 1f)

                val spinBoost = if (reactive) 1f + energySmooth[0] * 1.85f + energySmooth[1] * 0.55f else 1f
                phaseHolder[0] = (phaseHolder[0] + dt * 0.42f * spinBoost) % (200f * PI.toFloat())
                frameTick++
            }
        }
    }

    Canvas(modifier = modifier.clipToBounds()) {
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        val phase = phaseHolder[0]
        val bass = energySmooth[0]
        val mid = energySmooth[1]
        val high = energySmooth[2]

        // Soft ambient lighting wash behind every 3D object
        val r1 = w * (0.78f + bass * 0.16f)
        withTransform({
            translate(left = w * (0.20f + 0.08f * cos(phase)), top = h * (0.22f + 0.06f * sin(phase)))
            scale(scaleX = r1, scaleY = r1, pivot = Offset.Zero)
        }) {
            drawCircle(brush = orbBrushes.first, radius = 1f, center = Offset.Zero)
        }
        val r2 = w * (0.84f + mid * 0.14f)
        withTransform({
            translate(left = w * (0.82f - 0.08f * sin(phase)), top = h * (0.76f + 0.05f * cos(phase)))
            scale(scaleX = r2, scaleY = r2, pivot = Offset.Zero)
        }) {
            drawCircle(brush = orbBrushes.second, radius = 1f, center = Offset.Zero)
        }

        when (shape) {
            Abstract3DShape.LIQUID_CLAY -> {
                val r3 = w * (0.64f + high * 0.14f)
                withTransform({
                    translate(left = w * (0.52f + 0.10f * sin(phase * 0.8f)), top = h * (0.48f - 0.06f * cos(phase * 0.8f)))
                    scale(scaleX = r3, scaleY = r3, pivot = Offset.Zero)
                }) {
                    drawCircle(brush = orbBrushes.third, radius = 1f, center = Offset.Zero)
                }
                // Orbiting 3D-shaded specular spheres
                val cx = w * 0.5f
                val cy = h * 0.44f
                val orbitR = min(w, h) * (0.26f + bass * 0.06f)
                for (i in 0 until 4) {
                    val a = phase * (0.8f + i * 0.18f) + i * 1.57f
                    val z = sin(a)
                    val depth = (z + 1.4f) / 2.4f
                    val sx = cx + cos(a) * orbitR * (0.85f + 0.35f * depth)
                    val sy = cy + sin(a * 0.7f + i) * orbitR * 0.58f
                    val sr = min(w, h) * (0.045f + 0.055f * depth + bass * 0.028f)
                    val col = when (i) {
                        0 -> c1
                        1 -> c2
                        2 -> c3
                        else -> c4
                    }
                    drawCircle(
                        color = col.copy(alpha = (0.22f + 0.34f * depth + mid * 0.18f).coerceIn(0f, 0.82f)),
                        radius = sr,
                        center = Offset(sx, sy),
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = (0.25f + high * 0.35f) * depth),
                        radius = sr * 0.32f,
                        center = Offset(sx - sr * 0.28f, sy - sr * 0.28f),
                    )
                }
            }

            Abstract3DShape.MONOLITH_CLUSTER, Abstract3DShape.ZEN_STONES -> {
                drawReactivePolyhedron(
                    phase = phase,
                    bass = bass,
                    mid = mid,
                    high = high,
                    primary = c1,
                    secondary = c2,
                    highlight = c3,
                    isDark = isDark,
                    projected = projectedPts,
                    faceOrder = faceOrder,
                    faceDepths = faceDepths,
                    polyPath = polyPath,
                )
            }

            Abstract3DShape.OBSIDIAN_ARCH -> {
                drawReactiveTorusRings(
                    phase = phase,
                    bass = bass,
                    mid = mid,
                    high = high,
                    c1 = c1,
                    c2 = c2,
                    c3 = c3,
                    ringPath = polyPath,
                )
            }

            Abstract3DShape.SCULPTED_WAVES -> {
                drawReactiveHelix(
                    phase = phase,
                    bass = bass,
                    mid = mid,
                    high = high,
                    c1 = c1,
                    c2 = c2,
                    c3 = c3,
                    strandPath = polyPath,
                )
            }
        }
    }
}

private fun DrawScope.drawReactivePolyhedron(
    phase: Float,
    bass: Float,
    mid: Float,
    high: Float,
    primary: Color,
    secondary: Color,
    highlight: Color,
    isDark: Boolean,
    projected: FloatArray,
    faceOrder: IntArray,
    faceDepths: FloatArray,
    polyPath: Path,
) {
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val cy = h * 0.44f
    val scale = min(w, h) * (0.31f + bass * 0.085f)
    val camDist = 3.2f

    val ax = phase * 0.72f
    val ay = phase * 0.95f
    val az = phase * 0.35f
    val cxA = cos(ax); val sxA = sin(ax)
    val cyA = cos(ay); val syA = sin(ay)
    val czA = cos(az); val szA = sin(az)

    for (i in 0 until 12) {
        val b = i * 3
        val vx = ICO_VERTICES[b]
        val vy = ICO_VERTICES[b + 1]
        val vz = ICO_VERTICES[b + 2]

        // Rotate X -> Y -> Z
        val y1 = vy * cxA - vz * sxA
        val z1 = vy * sxA + vz * cxA
        val x2 = vx * cyA + z1 * syA
        val z2 = -vx * syA + z1 * cyA
        val x3 = x2 * czA - y1 * szA
        val y3 = x2 * szA + y1 * czA

        val persp = camDist / (camDist - z2)
        projected[b] = cx + x3 * scale * persp
        projected[b + 1] = cy + y3 * scale * persp
        projected[b + 2] = z2
    }

    for (f in 0 until 20) {
        val fb = f * 3
        val zAvg = (projected[ICO_FACES[fb] * 3 + 2] +
            projected[ICO_FACES[fb + 1] * 3 + 2] +
            projected[ICO_FACES[fb + 2] * 3 + 2]) / 3f
        faceDepths[f] = zAvg
        faceOrder[f] = f
    }

    // Painter's algorithm insertion sort (20 faces, zero allocation)
    for (i in 1 until 20) {
        val key = faceOrder[i]
        val keyDepth = faceDepths[key]
        var j = i - 1
        while (j >= 0 && faceDepths[faceOrder[j]] > keyDepth) {
            faceOrder[j + 1] = faceOrder[j]
            j--
        }
        faceOrder[j + 1] = key
    }

    val edgeStroke = Stroke(width = (1.15f + bass * 1.1f).dp.toPx(), join = StrokeJoin.Round)
    val baseFillAlpha = if (isDark) 0.24f else 0.18f

    for (k in 0 until 20) {
        val f = faceOrder[k]
        val fb = f * 3
        val i0 = ICO_FACES[fb] * 3
        val i1 = ICO_FACES[fb + 1] * 3
        val i2 = ICO_FACES[fb + 2] * 3
        val zNorm = ((faceDepths[f] + 1f) * 0.5f).coerceIn(0f, 1f)

        polyPath.reset()
        polyPath.moveTo(projected[i0], projected[i0 + 1])
        polyPath.lineTo(projected[i1], projected[i1 + 1])
        polyPath.lineTo(projected[i2], projected[i2 + 1])
        polyPath.close()

        val faceColor = lerp(secondary, primary, zNorm)
        val fillA = (baseFillAlpha * (0.35f + 0.65f * zNorm) + mid * 0.16f).coerceIn(0f, 0.55f)
        drawPath(path = polyPath, color = faceColor.copy(alpha = fillA))

        val edgeCol = lerp(primary, highlight, high * 0.6f)
        val edgeA = ((0.18f + 0.56f * zNorm) + bass * 0.22f).coerceIn(0f, 0.90f)
        drawPath(path = polyPath, color = edgeCol.copy(alpha = edgeA), style = edgeStroke)
    }
}

private fun DrawScope.drawReactiveTorusRings(
    phase: Float,
    bass: Float,
    mid: Float,
    high: Float,
    c1: Color,
    c2: Color,
    c3: Color,
    ringPath: Path,
) {
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val cy = h * 0.44f
    val baseR = min(w, h) * (0.30f + bass * 0.08f)
    val segs = 48
    val camDist = 3.4f

    for (ring in 0 until 3) {
        val rRadius = baseR * (0.64f + ring * 0.24f)
        val tiltX = phase * (0.65f + ring * 0.22f) + ring * 0.95f
        val tiltY = phase * (0.48f - ring * 0.16f) + ring * 1.3f
        val cxA = cos(tiltX); val sxA = sin(tiltX)
        val cyA = cos(tiltY); val syA = sin(tiltY)

        ringPath.reset()
        for (i in 0..segs) {
            val theta = (i.toFloat() / segs) * 2f * PI.toFloat()
            val x0 = cos(theta)
            val y0 = sin(theta)
            val z0 = 0f

            val y1 = y0 * cxA - z0 * sxA
            val z1 = y0 * sxA + z0 * cxA
            val x2 = x0 * cyA + z1 * syA
            val z2 = -x0 * syA + z1 * cyA

            val persp = camDist / (camDist - z2)
            val px = cx + x2 * rRadius * persp
            val py = cy + y1 * rRadius * persp
            if (i == 0) ringPath.moveTo(px, py) else ringPath.lineTo(px, py)
        }
        ringPath.close()

        val col = when (ring) {
            0 -> c1
            1 -> c2
            else -> c3
        }
        val glowW = (5.5f + bass * 5f).dp.toPx()
        val coreW = (1.6f + mid * 1.4f).dp.toPx()
        drawPath(
            path = ringPath,
            color = col.copy(alpha = (0.18f + bass * 0.24f).coerceIn(0f, 0.50f)),
            style = Stroke(width = glowW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path = ringPath,
            color = lerp(col, Color.White, high * 0.45f).copy(alpha = (0.55f + mid * 0.35f).coerceIn(0f, 0.92f)),
            style = Stroke(width = coreW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Glowing orbital node on each ring
        val nodeAngle = phase * (1.8f + ring * 0.5f) + ring * 2.1f
        val nx0 = cos(nodeAngle); val ny0 = sin(nodeAngle)
        val ny1 = ny0 * cxA; val nz1 = ny0 * sxA
        val nx2 = nx0 * cyA + nz1 * syA; val nz2 = -nx0 * syA + nz1 * cyA
        val nPersp = camDist / (camDist - nz2)
        drawCircle(
            color = Color.White.copy(alpha = (0.65f + high * 0.30f).coerceIn(0f, 0.95f)),
            radius = (3.6f + bass * 3.0f).dp.toPx() * nPersp,
            center = Offset(cx + nx2 * rRadius * nPersp, cy + ny1 * rRadius * nPersp),
        )
    }
}

private fun DrawScope.drawReactiveHelix(
    phase: Float,
    bass: Float,
    mid: Float,
    high: Float,
    c1: Color,
    c2: Color,
    c3: Color,
    strandPath: Path,
) {
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val ampX = min(w, h) * (0.24f + bass * 0.08f)
    val topY = h * 0.14f
    val spanY = h * 0.68f
    val steps = 22

    for (strand in 0..1) {
        val offset = if (strand == 0) 0f else PI.toFloat()
        val col = if (strand == 0) c1 else c2
        strandPath.reset()
        for (i in 0 until steps) {
            val t = i.toFloat() / (steps - 1)
            val ang = t * 3.4f * PI.toFloat() + phase * 1.6f + offset
            val z = cos(ang)
            val depth = (z + 1.4f) / 2.4f
            val x = cx + sin(ang) * ampX * (0.78f + 0.34f * depth)
            val y = topY + t * spanY
            if (i == 0) strandPath.moveTo(x, y) else strandPath.lineTo(x, y)
        }
        drawPath(
            path = strandPath,
            color = col.copy(alpha = (0.48f + mid * 0.32f).coerceIn(0f, 0.85f)),
            style = Stroke(width = (2.2f + bass * 1.6f).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    // Connecting rungs + depth-scaled glowing nodes
    for (i in 0 until steps) {
        val t = i.toFloat() / (steps - 1)
        val ang = t * 3.4f * PI.toFloat() + phase * 1.6f
        val zA = cos(ang)
        val dA = (zA + 1.4f) / 2.4f
        val xA = cx + sin(ang) * ampX * (0.78f + 0.34f * dA)
        val zB = -zA
        val dB = (zB + 1.4f) / 2.4f
        val xB = cx - sin(ang) * ampX * (0.78f + 0.34f * dB)
        val y = topY + t * spanY

        if (i % 2 == 0) {
            drawLine(
                color = c3.copy(alpha = (0.20f + mid * 0.30f).coerceIn(0f, 0.60f)),
                start = Offset(xA, y),
                end = Offset(xB, y),
                strokeWidth = 1.2.dp.toPx(),
            )
        }
        drawCircle(
            color = lerp(c1, Color.White, high * 0.4f).copy(alpha = (0.35f + 0.55f * dA).coerceIn(0f, 0.92f)),
            radius = (2.4f + 3.0f * dA + bass * 2.2f).dp.toPx(),
            center = Offset(xA, y),
        )
        drawCircle(
            color = lerp(c2, Color.White, high * 0.4f).copy(alpha = (0.35f + 0.55f * dB).coerceIn(0f, 0.92f)),
            radius = (2.4f + 3.0f * dB + bass * 2.2f).dp.toPx(),
            center = Offset(xB, y),
        )
    }
}

/**
 * Lightweight dotted noise grain overlay that removes digital flatness.
 * Renders a small repeating tile into an [ImageBitmap] once per theme/intensity/density
 * so redraws execute a single [drawRect] with a repeating [ImageShader] instead of
 * looping thousands of `drawCircle` calls.
 */
@Composable
private fun GrainOverlay(
    intensity: Float,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (isDark) Color.White.copy(alpha = intensity * 0.055f) else Color.Black.copy(alpha = intensity * 0.045f)
    Box(
        modifier = modifier
            .clipToBounds()
            .drawWithCache {
                if (size.width <= 0f || size.height <= 0f || intensity <= 0f) {
                    return@drawWithCache onDrawBehind {}
                }
                val stepPx = 18.dp.toPx().toInt().coerceAtLeast(8)
                val tileW = stepPx
                val tileH = stepPx * 2
                val tile = ImageBitmap(tileW, tileH)
                val canvas = androidx.compose.ui.graphics.Canvas(tile)
                val paint = androidx.compose.ui.graphics.Paint().apply {
                    color = dotColor
                    isAntiAlias = true
                }
                // Matches the staggered hex grid: row 0 at x=0, row 1 at x=step/2
                canvas.drawCircle(Offset(0f, 0f), 1.2f, paint)
                canvas.drawCircle(Offset(tileW.toFloat(), 0f), 1.2f, paint)
                canvas.drawCircle(Offset(stepPx * 0.5f, stepPx.toFloat()), 1.2f, paint)
                canvas.drawCircle(Offset(0f, tileH.toFloat()), 1.2f, paint)
                canvas.drawCircle(Offset(tileW.toFloat(), tileH.toFloat()), 1.2f, paint)
                val brush = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
                onDrawBehind {
                    drawRect(brush = brush)
                }
            },
    )
}

private fun seededColors(seed: String, isDark: Boolean): Triple<Color, Color, Color> {
    val h = seed.ifBlank { "kanariv" }.hashCode() and 0x7FFFFFFF
    val palettesDark = listOf(
        Triple(Color(0xFF1F6F78), Color(0xFF1E293B), Color(0xFF4F46E5)),
        Triple(Color(0xFF92400E), Color(0xFF27182B), Color(0xFFBE123C)),
        Triple(Color(0xFF1E3A8A), Color(0xFF181E2E), Color(0xFF0F766E)),
        Triple(Color(0xFF6B21A8), Color(0xFF1E1B4B), Color(0xFF2563EB)),
    )
    val palettesLight = listOf(
        Triple(Color(0xFF99F6E4), Color(0xFFE0F2FE), Color(0xFFC7D2FE)),
        Triple(Color(0xFFFDE68A), Color(0xFFFFE4E6), Color(0xFFFECDD3)),
        Triple(Color(0xFFBFDBFE), Color(0xFFE0E7FF), Color(0xFFCCFBF1)),
        Triple(Color(0xFFE9D5FF), Color(0xFFDBEAFE), Color(0xFFFCE7F3)),
    )
    val list = if (isDark) palettesDark else palettesLight
    return list[h % list.size]
}
