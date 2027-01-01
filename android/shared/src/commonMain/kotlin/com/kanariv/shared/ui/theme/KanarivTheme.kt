package com.kanariv.shared.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

@Composable
expect fun platformDynamicColorScheme(isDark: Boolean): ColorScheme?

/**
 * Mathematical continuous superellipse (squircle) Compose [Shape]: `|x|^n + |y|^n = 1`.
 * Precomputes normalized unit vertices once so `createOutline` performs zero trig/pow calls.
 */
private class SquircleShape(
    private val exponent: Float = 4.0f,
) : Shape {
    private val unitVertices: FloatArray

    init {
        val steps = 64
        val exp = 2.0 / exponent.toDouble()
        val verts = FloatArray((steps + 1) * 2)
        for (i in 0..steps) {
            val theta = (2.0 * PI * i) / steps
            val ct = cos(theta)
            val st = sin(theta)
            verts[i * 2] = (sign(ct) * abs(ct).pow(exp)).toFloat()
            verts[i * 2 + 1] = (sign(st) * abs(st).pow(exp)).toFloat()
        }
        unitVertices = verts
    }

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = size.width
        val h = size.height
        val path = Path()
        if (w <= 0f || h <= 0f) return Outline.Generic(path)
        val rx = w * 0.5f
        val ry = h * 0.5f
        val count = unitVertices.size / 2
        for (i in 0 until count) {
            val x = rx + rx * unitVertices[i * 2]
            val y = ry + ry * unitVertices[i * 2 + 1]
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        return other is SquircleShape && exponent == other.exponent
    }

    override fun hashCode(): Int = exponent.hashCode()
}

/**
 * Density-aware continuous-corner squircle [Shape] for rectangular pills, cards, headers, and docks:
 * keeps edges straight while giving each corner a smooth superellipse curvature
 * (`exponent = 3.2`) bounded by [cornerRadius] so wide cards never bow into ovals
 * or clip section headers at any display density.
 *
 * Precomputes the 4 unit corner arcs once so `createOutline` performs zero trig/pow calls.
 */
private class ContinuousSquircleShape(
    private val cornerRadius: Dp,
    private val exponent: Float = 3.2f,
) : Shape {
    private val seg = 14
    private val cornerOffsets: FloatArray // (seg + 1) * 4 corners * 2 (x, y)

    init {
        val exp = 2.0 / exponent.toDouble()
        val ptsPerCorner = seg + 1
        val offsets = FloatArray(ptsPerCorner * 4 * 2)
        val startAngles = doubleArrayOf(-PI / 2.0, 0.0, PI / 2.0, PI)
        var idx = 0
        for (c in 0 until 4) {
            val start = startAngles[c]
            for (i in 0..seg) {
                val angle = start + (PI / 2.0) * i / seg
                val ct = cos(angle)
                val st = sin(angle)
                offsets[idx++] = (sign(ct) * abs(ct).pow(exp)).toFloat()
                offsets[idx++] = (sign(st) * abs(st).pow(exp)).toFloat()
            }
        }
        cornerOffsets = offsets
    }

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = size.width
        val h = size.height
        val path = Path()
        if (w <= 0f || h <= 0f) return Outline.Generic(path)
        val r = with(density) { cornerRadius.toPx() }.coerceAtMost(minOf(w, h) * 0.48f)
        val ptsPerCorner = seg + 1
        var idx = 0

        for (c in 0 until 4) {
            val cx = if (c == 0 || c == 1) w - r else r
            val cy = if (c == 1 || c == 2) h - r else r
            for (i in 0 until ptsPerCorner) {
                val x = cx + r * cornerOffsets[idx++]
                val y = cy + r * cornerOffsets[idx++]
                if (c == 0 && i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
        }
        path.close()
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContinuousSquircleShape) return false
        return cornerRadius == other.cornerRadius && exponent == other.exponent
    }

    override fun hashCode(): Int = 31 * cornerRadius.hashCode() + exponent.hashCode()
}

/**
 * Surface, glass, and shape tokens shared across Kanariv's custom player chrome.
 */
@Immutable
data class KanarivTokens(
    val isDark: Boolean,
    val isAmoled: Boolean = false,
    val baseBackground: Color,
    val elevatedSurface: Color,
    val pillBackground: Color,
    val pillBorder: Color,
    val waveformInactive: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val scrimBase: Color,
    val buttonShape: Shape,
    val pillShape: Shape,
    val cardShape: Shape,
    val dockShape: Shape,
    val playButtonShape: Shape,
    val appearance: AppearanceSettings,
) {
    val useGlass: Boolean
        get() = appearance.glassStyle != GlassStyle.MATERIAL
}

private val DefaultSquircleButton = SquircleShape(3.8f)
private val DefaultSquirclePill = ContinuousSquircleShape(14.dp, exponent = 3.2f)
private val DefaultSquircleCard = ContinuousSquircleShape(18.dp, exponent = 3.2f)
private val DefaultSquircleDock = ContinuousSquircleShape(22.dp, exponent = 3.2f)

val LocalKanarivTokens = compositionLocalOf {
    KanarivTokens(
        isDark = true,
        baseBackground = Color(0xFF202124),
        elevatedSurface = Color(0xFF272A2F),
        pillBackground = Color(0x22FFFFFF),
        pillBorder = Color(0x2EFFFFFF),
        waveformInactive = Color(0x38FFFFFF),
        textPrimary = Color(0xFFE8EAED),
        textMuted = Color(0xFF9AA0A6),
        accent = Color(0xFF7CD4C0),
        onAccent = Color(0xFF0D1715),
        scrimBase = Color(0xFF0E1014),
        buttonShape = CircleShape,
        pillShape = RoundedCornerShape(16.dp),
        cardShape = RoundedCornerShape(20.dp),
        dockShape = RoundedCornerShape(24.dp),
        playButtonShape = CircleShape,
        appearance = AppearanceSettings(),
    )
}

private val KanarivTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 21.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
)

private fun resolveAccent(
    mode: AccentMode,
    isDark: Boolean,
    dynamicPrimary: Color?,
    dynamicOnPrimary: Color? = null,
    coverAccent: Pair<Color, Color>?,
): Pair<Color, Color> =
    when (mode) {
        AccentMode.KANARIV_TEAL -> if (isDark) {
            Color(0xFF6EE7CC) to Color(0xFF071A17)
        } else {
            Color(0xFF0D7A71) to Color(0xFFFFFFFF)
        }

        AccentMode.AMBER_RIM -> if (isDark) {
            Color(0xFFFBBF58) to Color(0xFF1F1404)
        } else {
            Color(0xFFB45309) to Color(0xFFFFFFFF)
        }

        AccentMode.MATERIAL_YOU -> {
            if (dynamicPrimary != null) {
                dynamicPrimary to (dynamicOnPrimary ?: if (isDark) Color(0xFF071A17) else Color(0xFFFFFFFF))
            } else {
                if (isDark) Color(0xFF6EE7CC) to Color(0xFF071A17) else Color(0xFF0D7A71) to Color(0xFFFFFFFF)
            }
        }

        AccentMode.ADAPTIVE_COVER -> {
            coverAccent ?: if (isDark) {
                Color(0xFF6EE7CC) to Color(0xFF071A17)
            } else {
                Color(0xFF0D7A71) to Color(0xFFFFFFFF)
            }
        }
    }

/**
 * Root theme wrapper providing Material 3 colors, [LocalKanarivTokens], and [LocalReducedMotion].
 *
 * When [AppearanceSettings.accentMode] is [AccentMode.ADAPTIVE_COVER], [coverBitmap] is sampled
 * cleanly and the resulting accent smoothly crossfades across track changes.
 */
@Composable
fun KanarivTheme(
    appearance: AppearanceSettings = AppearanceSettings(),
    coverBitmap: ImageBitmap? = null,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (appearance.colorMode) {
        ColorMode.DARK, ColorMode.AMOLED -> true
        ColorMode.LIGHT -> false
        ColorMode.SYSTEM -> systemDark
    }
    val isAmoled = appearance.colorMode == ColorMode.AMOLED

    val dynamicScheme: ColorScheme? = if (appearance.accentMode == AccentMode.MATERIAL_YOU) {
        platformDynamicColorScheme(isDark)
    } else {
        null
    }

    var extractedCoverAccent by remember(isDark, appearance.accentMode) {
        mutableStateOf<Pair<Color, Color>?>(null)
    }
    LaunchedEffect(coverBitmap, isDark, appearance.accentMode) {
        extractedCoverAccent = if (appearance.accentMode == AccentMode.ADAPTIVE_COVER && coverBitmap != null) {
            withContext(Dispatchers.Default) {
                CoverAccentExtractor.extractAccent(coverBitmap, isDark)
            }
        } else {
            null
        }
    }

    val (targetAccent, targetOnAccent) = resolveAccent(
        mode = appearance.accentMode,
        isDark = isDark,
        dynamicPrimary = dynamicScheme?.primary,
        dynamicOnPrimary = dynamicScheme?.onPrimary,
        coverAccent = extractedCoverAccent,
    )

    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = MotionTokens.enterSpec(durationMs = 360, motionMode = appearance.motionMode),
        label = "kanarivAccent",
    )
    val onAccent by animateColorAsState(
        targetValue = targetOnAccent,
        animationSpec = MotionTokens.enterSpec(durationMs = 280, motionMode = appearance.motionMode),
        label = "kanarivOnAccent",
    )

    val baseBg = when {
        !isDark -> Color(0xFFF2F4F8)
        isAmoled -> Color(0xFF0E0F12)
        else -> Color(0xFF1B1D22)
    }
    val elevated = when {
        !isDark -> Color(0xFFFFFFFF)
        isAmoled -> Color(0xFF17191E)
        else -> Color(0xFF252830)
    }
    val textPrimary = if (isDark) Color(0xFFF3F6FA) else Color(0xFF101318)
    val textMuted = if (isDark) Color(0xFFBAC2CE) else Color(0xFF424A57)

    val shapeBundle = remember(appearance.shapeStyle) {
        when (appearance.shapeStyle) {
            ShapeStyle.CIRCLE -> ShapeBundle(
                button = CircleShape,
                pill = CircleShape,
                card = RoundedCornerShape(22.dp),
                dock = RoundedCornerShape(26.dp),
                playButton = CircleShape,
            )

            ShapeStyle.SQUIRCLE -> ShapeBundle(
                button = DefaultSquircleButton,
                pill = DefaultSquirclePill,
                card = DefaultSquircleCard,
                dock = DefaultSquircleDock,
                playButton = DefaultSquircleButton,
            )

            ShapeStyle.ROUNDED -> ShapeBundle(
                button = RoundedCornerShape(12.dp),
                pill = RoundedCornerShape(10.dp),
                card = RoundedCornerShape(14.dp),
                dock = RoundedCornerShape(18.dp),
                playButton = RoundedCornerShape(20.dp),
            )
        }
    }

    val colorScheme = remember(dynamicScheme, accent, onAccent, baseBg, elevated, textPrimary, textMuted, isDark, isAmoled) {
        val primaryContainer = if (isDark) {
            lerp(elevated, accent, 0.24f)
        } else {
            lerp(Color.White, accent, 0.16f)
        }
        val onPrimaryContainer = if (isDark) Color(0xFFF3F6FA) else Color(0xFF0E1716)
        val secondary = lerp(accent, if (isDark) Color(0xFFA5B4FC) else Color(0xFF4F46E5), 0.30f)
        val secondaryContainer = if (isDark) lerp(elevated, secondary, 0.20f) else lerp(Color.White, secondary, 0.14f)
        val tertiary = lerp(accent, if (isDark) Color(0xFFFBBF58) else Color(0xFFD97706), 0.45f)
        val surfaceLow = when {
            !isDark -> Color(0xFFF7F9FC)
            isAmoled -> Color(0xFF13151A)
            else -> Color(0xFF20232A)
        }
        val surfaceHigh = when {
            !isDark -> Color(0xFFEAEEF5)
            isAmoled -> Color(0xFF1E2128)
            else -> Color(0xFF2C303A)
        }
        val surfaceHighest = when {
            !isDark -> Color(0xFFE1E6F0)
            isAmoled -> Color(0xFF252932)
            else -> Color(0xFF343945)
        }

        dynamicScheme?.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            background = baseBg,
            surface = elevated,
            surfaceContainerLowest = baseBg,
            surfaceContainerLow = surfaceLow,
            surfaceContainer = elevated,
            surfaceContainerHigh = surfaceHigh,
            surfaceContainerHighest = surfaceHighest,
            onBackground = textPrimary,
            onSurface = textPrimary,
            onSurfaceVariant = textMuted,
        ) ?: if (isDark) {
            darkColorScheme(
                primary = accent,
                onPrimary = onAccent,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onAccent,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = textPrimary,
                tertiary = tertiary,
                background = baseBg,
                surface = elevated,
                surfaceVariant = surfaceHigh,
                surfaceContainerLowest = baseBg,
                surfaceContainerLow = surfaceLow,
                surfaceContainer = elevated,
                surfaceContainerHigh = surfaceHigh,
                surfaceContainerHighest = surfaceHighest,
                onBackground = textPrimary,
                onSurface = textPrimary,
                onSurfaceVariant = textMuted,
                outline = Color(0x38FFFFFF),
                outlineVariant = Color(0x1EFFFFFF),
                error = Color(0xFFFF7B7B),
                onError = Color(0xFF2B0909),
            )
        } else {
            lightColorScheme(
                primary = accent,
                onPrimary = onAccent,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = Color.White,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = textPrimary,
                tertiary = tertiary,
                background = baseBg,
                surface = elevated,
                surfaceVariant = surfaceHigh,
                surfaceContainerLowest = Color.White,
                surfaceContainerLow = surfaceLow,
                surfaceContainer = elevated,
                surfaceContainerHigh = surfaceHigh,
                surfaceContainerHighest = surfaceHighest,
                onBackground = textPrimary,
                onSurface = textPrimary,
                onSurfaceVariant = textMuted,
                outline = Color(0x2E101624),
                outlineVariant = Color(0x1A101624),
                error = Color(0xFFDC2626),
                onError = Color.White,
            )
        }
    }

    val tokens = remember(
        isDark,
        isAmoled,
        baseBg,
        elevated,
        textPrimary,
        textMuted,
        accent,
        onAccent,
        shapeBundle,
        appearance,
    ) {
        KanarivTokens(
            isDark = isDark,
            isAmoled = isAmoled,
            baseBackground = baseBg,
            elevatedSurface = elevated,
            pillBackground = if (isDark) Color(0x28FFFFFF) else Color(0xCCFFFFFF),
            pillBorder = if (isDark) Color(0x36FFFFFF) else Color(0x2814181E),
            waveformInactive = if (isDark) Color(0x44FFFFFF) else Color(0x3814181E),
            textPrimary = textPrimary,
            textMuted = textMuted,
            accent = accent,
            onAccent = onAccent,
            scrimBase = if (isDark) Color(0xFF0A0C10) else Color(0xFFF2F4F8),
            buttonShape = shapeBundle.button,
            pillShape = shapeBundle.pill,
            cardShape = shapeBundle.card,
            dockShape = shapeBundle.dock,
            playButtonShape = shapeBundle.playButton,
            appearance = appearance,
        )
    }

    CompositionLocalProvider(
        LocalKanarivTokens provides tokens,
        LocalMotionMode provides appearance.motionMode,
        LocalReducedMotion provides appearance.reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KanarivTypography,
            content = content,
        )
    }
}

private data class ShapeBundle(
    val button: Shape,
    val pill: Shape,
    val card: Shape,
    val dock: Shape,
    val playButton: Shape,
)
