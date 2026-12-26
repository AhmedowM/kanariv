package com.kanariv.shared.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
expect fun platformDynamicColorScheme(isDark: Boolean): ColorScheme?

/**
 * Surface and glass tokens shared across Kanariv's custom player chrome.
 */
@Immutable
data class KanarivTokens(
    val isDark: Boolean,
    val baseBackground: Color,
    val elevatedSurface: Color,
    val pillBackground: Color,
    val pillBorder: Color,
    val dockBackground: Color,
    val waveformInactive: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val scrimBase: Color,
    val appearance: AppearanceSettings,
)

val LocalKanarivTokens = staticCompositionLocalOf {
    KanarivTokens(
        isDark = true,
        baseBackground = Color(0xFF202124),
        elevatedSurface = Color(0xFF272A2F),
        pillBackground = Color(0x18FFFFFF),
        pillBorder = Color(0x24FFFFFF),
        dockBackground = Color(0xB8181A1E),
        waveformInactive = Color(0x38FFFFFF),
        textPrimary = Color(0xFFE8EAED),
        textMuted = Color(0xFF9AA0A6),
        accent = Color(0xFF7CD4C0),
        onAccent = Color(0xFF0D1715),
        scrimBase = Color(0xFF0E1014),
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

private fun resolveAccent(mode: AccentMode, isDark: Boolean, dynamicPrimary: Color?): Pair<Color, Color> =
    when (mode) {
        AccentMode.KANARIV_TEAL -> if (isDark) {
            Color(0xFF7CD4C0) to Color(0xFF0D1715)
        } else {
            Color(0xFF0F766E) to Color(0xFFFFFFFF)
        }

        AccentMode.AMBER_RIM -> if (isDark) {
            Color(0xFFF5B553) to Color(0xFF1A1307)
        } else {
            Color(0xFFB45309) to Color(0xFFFFFFFF)
        }

        AccentMode.MATERIAL_YOU -> {
            val primary = dynamicPrimary ?: if (isDark) Color(0xFF7CD4C0) else Color(0xFF0F766E)
            primary to if (isDark) Color(0xFF0D1715) else Color(0xFFFFFFFF)
        }
    }

/**
 * Root theme wrapper providing Material 3 colors, [LocalKanarivTokens], and [LocalReducedMotion].
 */
@Composable
fun KanarivTheme(
    appearance: AppearanceSettings = AppearanceSettings(),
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

    val (accent, onAccent) = resolveAccent(
        mode = appearance.accentMode,
        isDark = isDark,
        dynamicPrimary = dynamicScheme?.primary,
    )

    val baseBg = when {
        !isDark -> Color(0xFFF4F5F7)
        isAmoled -> Color(0xFF121212)
        else -> Color(0xFF202124)
    }
    val elevated = when {
        !isDark -> Color(0xFFFFFFFF)
        isAmoled -> Color(0xFF1B1C1E)
        else -> Color(0xFF272A2F)
    }
    val textPrimary = if (isDark) Color(0xFFE8EAED) else Color(0xFF181A1F)
    val textMuted = if (isDark) Color(0xFF9AA0A6) else Color(0xFF5F6368)

    val colorScheme = dynamicScheme?.copy(
        background = baseBg,
        surface = elevated,
        onBackground = textPrimary,
        onSurface = textPrimary,
    ) ?: if (isDark) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            secondary = accent,
            background = baseBg,
            surface = elevated,
            surfaceVariant = elevated,
            onBackground = textPrimary,
            onSurface = textPrimary,
            onSurfaceVariant = textMuted,
            outline = Color(0x28FFFFFF),
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            secondary = accent,
            background = baseBg,
            surface = elevated,
            surfaceVariant = Color(0xFFE8EAEE),
            onBackground = textPrimary,
            onSurface = textPrimary,
            onSurfaceVariant = textMuted,
            outline = Color(0x22000000),
        )
    }

    val tokens = KanarivTokens(
        isDark = isDark,
        baseBackground = baseBg,
        elevatedSurface = elevated,
        pillBackground = if (isDark) Color(0x18FFFFFF) else Color(0xA6FFFFFF),
        pillBorder = if (isDark) Color(0x26FFFFFF) else Color(0x2214181E),
        dockBackground = if (isDark) Color(0xC2181A1E) else Color(0xD8FFFFFF),
        waveformInactive = if (isDark) Color(0x38FFFFFF) else Color(0x2E14181E),
        textPrimary = textPrimary,
        textMuted = textMuted,
        accent = accent,
        onAccent = onAccent,
        scrimBase = if (isDark) Color(0xFF0E1014) else Color(0xFFF4F5F7),
        appearance = appearance,
    )

    CompositionLocalProvider(
        LocalKanarivTokens provides tokens,
        LocalReducedMotion provides appearance.reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KanarivTypography,
            content = content,
        )
    }
}
