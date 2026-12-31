package com.kanariv.shared.ui.components

import androidx.compose.animation.Crossfade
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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
                    // Keep the previously blurred bitmap displayed while the next track's blur
                    // computes off-thread so the backdrop never flashes back to a fallback gradient.
                    var displayedBlurred by remember { mutableStateOf<ImageBitmap?>(null) }
                    var lastComputedKey by remember { mutableStateOf<String?>(null) }
                    val blurBucket = (settings.blurDp / 4f).toInt()
                    val bmpIdentity = coverBitmap?.let { System.identityHashCode(it) } ?: 0
                    val cacheKey = "$seedKey:$blurBucket:$bmpIdentity"

                    LaunchedEffect(cacheKey, coverBitmap) {
                        if (coverBitmap == null) {
                            displayedBlurred = null
                            lastComputedKey = cacheKey
                        } else if (lastComputedKey != cacheKey || displayedBlurred == null) {
                            val blurred = PlatformArtwork.getBlurredBackdrop(seedKey, coverBitmap, settings.blurDp)
                            displayedBlurred = blurred
                            lastComputedKey = cacheKey
                        }
                    }

                    Crossfade(
                        targetState = displayedBlurred,
                        animationSpec = MotionTokens.enterSpec(durationMs = 420, motionMode = motionMode),
                        label = "coverBlurCrossfade",
                        modifier = Modifier.fillMaxSize(),
                    ) { blurredBmp ->
                        if (blurredBmp != null) {
                            Image(
                                bitmap = blurredBmp,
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
                    ProceduralAbstract3DBackdrop(
                        isDark = tokens.isDark,
                        animate = !reducedMotion,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (settings.textureIntensity > 0f) {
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
                                    alpha = if (tokens.isDark) settings.scrimAlpha else settings.scrimAlpha * 0.55f,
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
 * Purely procedural Compose Canvas luminous 3D-style orbs/mesh. Zero bundled assets and zero
 * expensive full-screen GPU `Modifier.blur` passes (softness is baked into the radial gradients).
 */
@Composable
private fun ProceduralAbstract3DBackdrop(
    isDark: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val phaseState = if (animate) {
        val transition = rememberInfiniteTransition(label = "abstract3d")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (PI * 2.0).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 18000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "orbPhase",
        )
    } else {
        null
    }

    val orb1 = if (isDark) Color(0xFF2DD4BF) to Color(0xFF0F766E) else Color(0xFF5EEAD4) to Color(0xFF99F6E4)
    val orb2 = if (isDark) Color(0xFF818CF8) to Color(0xFF312E81) else Color(0xFFA5B4FC) to Color(0xFFC7D2FE)
    val orb3 = if (isDark) Color(0xFFF5B553) to Color(0xFF78350F) else Color(0xFFFCD34D) to Color(0xFFFDE68A)

    val orbBrushes = remember(isDark) {
        Triple(
            Brush.radialGradient(
                colors = listOf(orb1.first.copy(alpha = 0.68f), orb1.second.copy(alpha = 0.28f), Color.Transparent),
                center = Offset.Zero,
                radius = 1f,
            ),
            Brush.radialGradient(
                colors = listOf(orb2.first.copy(alpha = 0.64f), orb2.second.copy(alpha = 0.26f), Color.Transparent),
                center = Offset.Zero,
                radius = 1f,
            ),
            Brush.radialGradient(
                colors = listOf(orb3.first.copy(alpha = 0.42f), orb3.second.copy(alpha = 0.14f), Color.Transparent),
                center = Offset.Zero,
                radius = 1f,
            ),
        )
    }

    Canvas(modifier = modifier.clipToBounds()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val phase = phaseState?.value ?: 0.6f

        val r1 = w * 0.88f
        withTransform({
            translate(left = w * (0.18f + 0.08f * cos(phase)), top = h * (0.20f + 0.06f * sin(phase)))
            scale(scaleX = r1, scaleY = r1, pivot = Offset.Zero)
        }) {
            drawCircle(brush = orbBrushes.first, radius = 1f, center = Offset.Zero)
        }

        val r2 = w * 0.94f
        withTransform({
            translate(left = w * (0.82f - 0.08f * sin(phase)), top = h * (0.76f + 0.05f * cos(phase)))
            scale(scaleX = r2, scaleY = r2, pivot = Offset.Zero)
        }) {
            drawCircle(brush = orbBrushes.second, radius = 1f, center = Offset.Zero)
        }

        val r3 = w * 0.68f
        withTransform({
            translate(left = w * (0.52f + 0.10f * sin(phase * 0.8f)), top = h * (0.48f - 0.06f * cos(phase * 0.8f)))
            scale(scaleX = r3, scaleY = r3, pivot = Offset.Zero)
        }) {
            drawCircle(brush = orbBrushes.third, radius = 1f, center = Offset.Zero)
        }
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
