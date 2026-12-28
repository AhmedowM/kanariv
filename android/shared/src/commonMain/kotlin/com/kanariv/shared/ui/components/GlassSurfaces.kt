package com.kanariv.shared.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens

/**
 * Unified surface container implementing all 4 cohesive surface themes:
 * - [GlassStyle.FROSTED_GLASS]: Matte satin frost with diffused rim & strong legibility.
 * - [GlassStyle.LIQUID_GLASS]: True optical iOS 26 Liquid Glass — crystal-clear water-drop
 *   translucency with delicate top/bottom caustic refraction rims (no opaque metallic slab).
 * - [GlassStyle.LIQUID_METAL]: Sleek brushed-chrome specular metal with luminous edge reflection.
 * - [GlassStyle.MATERIAL]: Clean opaque Material 3 tonal surface with elevation shadow.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = LocalKanarivTokens.current.cardShape,
    isDock: Boolean = false,
    prominentTint: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val style = tokens.appearance.glassStyle
    val useGlass = tokens.useGlass

    val interactionSource = if (onClick != null) remember { MutableInteractionSource() } else null
    val pressedState = interactionSource?.collectIsPressedAsState()
    val pressed = pressedState?.value == true
    val scale = if (onClick != null) {
        animateFloatAsState(
            targetValue = if (pressed && motionMode == MotionMode.FULL) 0.96f else 1f,
            animationSpec = if (motionMode == MotionMode.FULL) MotionTokens.TactileSpring else MotionTokens.enterSpec(motionMode = motionMode),
            label = "glassPressScale",
        ).value
    } else {
        1f
    }

    val fillBrush: Brush = when {
        style == GlassStyle.MATERIAL || !useGlass -> {
            val base = when {
                isDock && tokens.isDark -> Color(0xFF282B33)
                isDock && !tokens.isDark -> Color(0xFFFFFFFF)
                tokens.isDark -> Color(0xFF23262E)
                else -> Color(0xFFFDFEFF)
            }
            val solid = if (prominentTint != null) {
                blendTint(base, prominentTint, if (tokens.isDark) 0.24f else 0.14f)
            } else {
                base
            }
            Brush.verticalGradient(listOf(solid, solid))
        }

        style == GlassStyle.LIQUID_GLASS -> {
            // True optical Liquid Glass: ultra-clear water-drop translucency letting
            // backdrop & scrolled items shine through, with gentle readability veil on docks.
            val tint = prominentTint
            if (tokens.isDark) {
                val top = if (isDock) Color(0x7410141D) else Color(0x1EFFFFFF)
                val mid = if (isDock) Color(0x5E0C1018) else Color(0x0EFFFFFF)
                val bot = if (isDock) Color(0x780E121B) else Color(0x18FFFFFF)
                Brush.verticalGradient(
                    listOf(
                        if (tint != null) blendTint(top, tint, 0.24f) else top,
                        if (tint != null) blendTint(mid, tint, 0.16f) else mid,
                        if (tint != null) blendTint(bot, tint, 0.20f) else bot,
                    ),
                )
            } else {
                val top = if (isDock) Color(0x9EFFFFFF) else Color(0x5AFFFFFF)
                val mid = if (isDock) Color(0x82FFFFFF) else Color(0x38FFFFFF)
                val bot = if (isDock) Color(0x96F6F9FF) else Color(0x4EFFFFFF)
                Brush.verticalGradient(
                    listOf(
                        if (tint != null) blendTint(top, tint, 0.16f) else top,
                        if (tint != null) blendTint(mid, tint, 0.10f) else mid,
                        if (tint != null) blendTint(bot, tint, 0.14f) else bot,
                    ),
                )
            }
        }

        style == GlassStyle.LIQUID_METAL -> {
            // Sleek brushed liquid-metal chrome with specular gradient & subtle accent cast.
            val tint = prominentTint ?: tokens.accent
            val tintAlpha = if (prominentTint != null) {
                if (tokens.isDark) 0.24f else 0.18f
            } else {
                if (tokens.isDark) 0.06f else 0.05f
            }
            if (tokens.isDark) {
                val topBase = if (isDock) Color(0xCC222732) else Color(0x36FFFFFF)
                val midBase = if (isDock) Color(0xBE151922) else Color(0x1CFFFFFF)
                val botBase = if (isDock) Color(0xD211151D) else Color(0x28FFFFFF)
                Brush.linearGradient(
                    colors = listOf(
                        blendTint(topBase, tint, tintAlpha * 1.15f),
                        blendTint(midBase, tint, tintAlpha * 0.6f),
                        blendTint(botBase, tint, tintAlpha),
                    ),
                )
            } else {
                val topBase = if (isDock) Color(0xE4FFFFFF) else Color(0xD0FFFFFF)
                val midBase = if (isDock) Color(0xCCF2F5FA) else Color(0xA4EEF2F8)
                val botBase = if (isDock) Color(0xDCE8EEF6) else Color(0xBCEAF0F7)
                Brush.linearGradient(
                    colors = listOf(
                        blendTint(topBase, tint, tintAlpha),
                        blendTint(midBase, tint, tintAlpha * 0.5f),
                        blendTint(botBase, tint, tintAlpha * 0.8f),
                    ),
                )
            }
        }

        else -> {
            // Frosted Glass: matte satin translucent diffusion with calm uniform tone.
            val tint = prominentTint
            if (tokens.isDark) {
                val top = if (isDock) Color(0xC2171A21) else Color(0x28FFFFFF)
                val bot = if (isDock) Color(0xB412151B) else Color(0x1AFFFFFF)
                Brush.verticalGradient(
                    listOf(
                        if (tint != null) blendTint(top, tint, 0.22f) else top,
                        if (tint != null) blendTint(bot, tint, 0.16f) else bot,
                    ),
                )
            } else {
                val top = if (isDock) Color(0xD8FFFFFF) else Color(0xBCFFFFFF)
                val bot = if (isDock) Color(0xC8F3F5F8) else Color(0xA6F4F6F9)
                Brush.verticalGradient(
                    listOf(
                        if (tint != null) blendTint(top, tint, 0.14f) else top,
                        if (tint != null) blendTint(bot, tint, 0.10f) else bot,
                    ),
                )
            }
        }
    }

    val borderStroke: BorderStroke = when {
        style == GlassStyle.MATERIAL || !useGlass -> {
            val edge = if (prominentTint != null) {
                prominentTint.copy(alpha = 0.45f)
            } else if (tokens.isDark) {
                Color(0x26FFFFFF)
            } else {
                Color(0x1F000000)
            }
            BorderStroke(1.dp, edge)
        }

        style == GlassStyle.LIQUID_GLASS -> {
            // Delicate optical caustic refraction rim: crisp luminous top lens edge ->
            // near-invisible crystal sides -> subtle bottom light-exit bounce.
            val topCaustic = Color.White.copy(alpha = if (tokens.isDark) 0.68f else 0.96f)
            val midClear = Color.White.copy(alpha = if (tokens.isDark) 0.10f else 0.28f)
            val botBounce = if (prominentTint != null) {
                prominentTint.copy(alpha = if (tokens.isDark) 0.52f else 0.44f)
            } else {
                Color.White.copy(alpha = if (tokens.isDark) 0.34f else 0.66f)
            }
            BorderStroke(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    0.0f to topCaustic,
                    0.35f to midClear,
                    0.70f to midClear,
                    1.0f to botBounce,
                ),
            )
        }

        style == GlassStyle.LIQUID_METAL -> {
            // Diagonal metallic specular rim.
            val specColor = Color.White
            val bounceColor = (prominentTint ?: tokens.accent).copy(alpha = if (tokens.isDark) 0.38f else 0.32f)
            BorderStroke(
                width = 1.25.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        specColor.copy(alpha = if (tokens.isDark) 0.58f else 0.92f),
                        specColor.copy(alpha = if (tokens.isDark) 0.14f else 0.28f),
                        bounceColor,
                    ),
                ),
            )
        }

        else -> {
            // Frosted Glass subtle satin border.
            val topRim = if (tokens.isDark) Color(0x38FFFFFF) else Color(0xB0FFFFFF)
            val botRim = if (tokens.isDark) Color(0x16FFFFFF) else Color(0x2614181E)
            BorderStroke(1.dp, Brush.verticalGradient(listOf(topRim, botRim)))
        }
    }

    val pressGlowAlpha = if (pressed && onClick != null) {
        when (style) {
            GlassStyle.LIQUID_GLASS -> 0.20f
            GlassStyle.LIQUID_METAL -> 0.16f
            else -> 0.10f
        }
    } else {
        0f
    }

    val elevationDp = when {
        style == GlassStyle.MATERIAL && isDock -> 6.dp
        style == GlassStyle.MATERIAL -> 2.dp
        isDock && style == GlassStyle.LIQUID_GLASS -> if (tokens.isDark) 10.dp else 6.dp
        else -> 0.dp
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (elevationDp > 0.dp) {
                    Modifier.shadow(
                        elevation = elevationDp,
                        shape = shape,
                        ambientColor = Color.Black.copy(alpha = if (tokens.isDark) 0.40f else 0.14f),
                        spotColor = Color.Black.copy(alpha = if (tokens.isDark) 0.40f else 0.14f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(fillBrush)
            .drawWithCache {
                val overlayBrush: Brush? = if (size.width > 0f && size.height > 0f && useGlass) {
                    when (style) {
                        GlassStyle.LIQUID_GLASS -> Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = if (tokens.isDark) 0.16f else 0.42f),
                            0.26f to Color.Transparent,
                            0.85f to Color.Transparent,
                            1.0f to Color.White.copy(alpha = if (tokens.isDark) 0.06f else 0.18f),
                        )
                        GlassStyle.LIQUID_METAL -> Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (tokens.isDark) 0.16f else 0.36f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.22f, 0f),
                            radius = size.maxDimension * 0.72f,
                        )
                        else -> null
                    }
                } else {
                    null
                }
                val glowColor = if (pressGlowAlpha > 0f) (prominentTint ?: Color.White).copy(alpha = pressGlowAlpha) else null
                onDrawWithContent {
                    drawContent()
                    if (overlayBrush != null) {
                        drawRect(brush = overlayBrush)
                    }
                    if (glowColor != null) {
                        drawRect(color = glowColor)
                    }
                }
            }
            .border(borderStroke, shape)
            .then(
                if (onClick != null && interactionSource != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        content = content,
    )
}

/**
 * Shape-aware glass touch target container for transport and top-bar icons.
 * Respects [com.kanariv.shared.ui.theme.ShapeStyle] (Circles, Squircles, or Rounded).
 */
@Composable
fun GlassIconPill(
    modifier: Modifier = Modifier,
    prominentTint: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        modifier = modifier,
        shape = tokens.buttonShape,
        isDock = false,
        prominentTint = prominentTint,
        onClick = onClick,
        content = content,
    )
}

private fun blendTint(base: Color, tint: Color, factor: Float): Color =
    lerp(base, tint, factor.coerceIn(0f, 1f)).copy(alpha = base.alpha)
