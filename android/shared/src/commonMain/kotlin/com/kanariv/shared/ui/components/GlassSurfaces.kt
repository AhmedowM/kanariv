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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens

/**
 * Unified glass material container supporting both upgraded **Frosted Glass** and
 * iOS 26-inspired **Liquid Glass** (refraction gradient, specular light-catch rim,
 * subtle accent reflection, and interactive spring press glow).
 *
 * Adapts automatically across Dark, AMOLED, Light, and Flat backdrop modes so headers,
 * floating menus, toolbars, cards, chips, and docks share one cohesive material language.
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
    val reducedMotion = LocalReducedMotion.current
    val useGlass = tokens.appearance.backdropMode != BackdropMode.FLAT
    val isLiquid = tokens.appearance.glassStyle == GlassStyle.LIQUID_GLASS

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && onClick != null && !reducedMotion) 0.965f else 1f,
        animationSpec = MotionTokens.TactileSpring,
        label = "glassPressScale",
    )

    val fillBrush: Brush = when {
        !useGlass -> {
            val solid = when {
                prominentTint != null -> prominentTint.copy(alpha = if (tokens.isDark) 0.24f else 0.16f)
                isDock -> tokens.elevatedSurface
                else -> tokens.elevatedSurface
            }
            Brush.verticalGradient(listOf(solid, solid))
        }

        isLiquid -> {
            // Optical Liquid Glass: translucent refractive depth + top specular sheen + subtle accent reflection.
            val tint = prominentTint ?: tokens.accent
            val tintAlpha = if (prominentTint != null) {
                if (tokens.isDark) 0.24f else 0.18f
            } else {
                if (tokens.isDark) 0.06f else 0.05f
            }
            if (tokens.isDark) {
                val topBase = if (isDock) Color(0xC81C2029) else Color(0x30FFFFFF)
                val midBase = if (isDock) Color(0xBA14171F) else Color(0x19FFFFFF)
                val botBase = if (isDock) Color(0xCC11141B) else Color(0x22FFFFFF)
                Brush.linearGradient(
                    colors = listOf(
                        blendTint(topBase, tint, tintAlpha * 1.15f),
                        blendTint(midBase, tint, tintAlpha * 0.6f),
                        blendTint(botBase, tint, tintAlpha),
                    ),
                )
            } else {
                val topBase = if (isDock) Color(0xE0FFFFFF) else Color(0xC8FFFFFF)
                val midBase = if (isDock) Color(0xC8F5F7FA) else Color(0x98FFFFFF)
                val botBase = if (isDock) Color(0xD8EDF1F7) else Color(0xB4F2F5FA)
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
            // Improved Frosted Glass: richer etched depth + subtle top-to-bottom frost luminance.
            val tint = prominentTint
            if (tokens.isDark) {
                val top = if (isDock) Color(0xD61D2027) else Color(0x2BFFFFFF)
                val bot = if (isDock) Color(0xC814161C) else Color(0x18FFFFFF)
                Brush.verticalGradient(
                    listOf(
                        if (tint != null) blendTint(top, tint, 0.22f) else top,
                        if (tint != null) blendTint(bot, tint, 0.14f) else bot,
                    ),
                )
            } else {
                val top = if (isDock) Color(0xE8FFFFFF) else Color(0xCCFFFFFF)
                val bot = if (isDock) Color(0xD6F1F3F6) else Color(0xAEF5F7FA)
                Brush.verticalGradient(
                    listOf(
                        if (tint != null) blendTint(top, tint, 0.14f) else top,
                        if (tint != null) blendTint(bot, tint, 0.08f) else bot,
                    ),
                )
            }
        }
    }

    val borderStroke: BorderStroke = when {
        !useGlass -> BorderStroke(1.dp, tokens.pillBorder)
        isLiquid -> {
            // Prismatic diagonal specular rim: luminous top-left light catch -> soft bottom-right bounce.
            val specColor = if (tokens.isDark) Color.White else Color.White
            val bounceColor = (prominentTint ?: tokens.accent).copy(alpha = if (tokens.isDark) 0.34f else 0.28f)
            BorderStroke(
                width = 1.25.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        specColor.copy(alpha = if (tokens.isDark) 0.54f else 0.92f),
                        specColor.copy(alpha = if (tokens.isDark) 0.12f else 0.26f),
                        bounceColor,
                    ),
                ),
            )
        }
        else -> {
            // Upgraded Frosted Glass top-lit hairline rim.
            val topRim = if (tokens.isDark) Color(0x42FFFFFF) else Color(0xB8FFFFFF)
            val botRim = if (tokens.isDark) Color(0x1AFFFFFF) else Color(0x2A14181E)
            BorderStroke(1.dp, Brush.verticalGradient(listOf(topRim, botRim)))
        }
    }

    val pressGlowAlpha = if (pressed && onClick != null) (if (isLiquid) 0.16f else 0.10f) else 0f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(fillBrush)
            .drawWithContent {
                drawContent()
                if (useGlass && isLiquid) {
                    // Subtle optical inner top-edge specular crescent.
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (tokens.isDark) 0.15f else 0.38f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.22f, 0f),
                            radius = size.maxDimension * 0.72f,
                        ),
                    )
                }
                if (pressGlowAlpha > 0f) {
                    drawRect(
                        color = (prominentTint ?: Color.White).copy(alpha = pressGlowAlpha),
                    )
                }
            }
            .border(borderStroke, shape)
            .then(
                if (onClick != null) {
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

private fun blendTint(base: Color, tint: Color, factor: Float): Color {
    val f = factor.coerceIn(0f, 1f)
    return Color(
        red = base.red * (1f - f) + tint.red * f,
        green = base.green * (1f - f) + tint.green * f,
        blue = base.blue * (1f - f) + tint.blue * f,
        alpha = base.alpha,
    )
}
