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

    val fillBrush: Brush = remember(style, useGlass, tokens.isDark, tokens.isAmoled, isDock, prominentTint, tokens.accent) {
        when {
            style == GlassStyle.MATERIAL || !useGlass -> {
                val base = when {
                    !tokens.isDark && isDock -> Color(0xFFFFFFFF)
                    !tokens.isDark -> Color(0xFFFDFEFF)
                    tokens.isAmoled && isDock -> Color(0xFF1E2128)
                    tokens.isAmoled -> Color(0xFF16181E)
                    isDock -> Color(0xFF2B2F3A)
                    else -> Color(0xFF232730)
                }
                val tonalBase = blendTint(base, tokens.accent, if (isDock) 0.045f else 0.025f)
                val solid = if (prominentTint != null) {
                    blendTint(tonalBase, prominentTint, if (tokens.isDark) 0.24f else 0.14f)
                } else {
                    tonalBase
                }
                Brush.verticalGradient(listOf(solid, solid))
            }

            style == GlassStyle.LIQUID_GLASS -> {
                // Optical Liquid Glass: crystal-clear translucency with balanced legibility
                // across both dark/AMOLED and bright daylight surfaces.
                val tint = prominentTint
                if (tokens.isDark) {
                    val top = if (isDock) Color(0x8A121722) else Color(0x36141926)
                    val mid = if (isDock) Color(0x740D111A) else Color(0x260F141F)
                    val bot = if (isDock) Color(0x8C101520) else Color(0x32121824)
                    Brush.verticalGradient(
                        listOf(
                            if (tint != null) blendTint(top, tint, 0.24f) else top,
                            if (tint != null) blendTint(mid, tint, 0.16f) else mid,
                            if (tint != null) blendTint(bot, tint, 0.20f) else bot,
                        ),
                    )
                } else {
                    val top = if (isDock) Color(0xB8FFFFFF) else Color(0x88FFFFFF)
                    val mid = if (isDock) Color(0x98F8FAFF) else Color(0x64F7FAFF)
                    val bot = if (isDock) Color(0xB0F2F6FD) else Color(0x7CF4F8FF)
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
                // Brushed liquid-metal chrome with 4-stop specular sheen & subtle accent reflection.
                val tint = prominentTint ?: tokens.accent
                val tintAlpha = if (prominentTint != null) {
                    if (tokens.isDark) 0.24f else 0.18f
                } else {
                    if (tokens.isDark) 0.065f else 0.055f
                }
                if (tokens.isDark) {
                    val c0 = if (isDock) Color(0xDA2D3342) else Color(0x9E2B313F)
                    val c1 = if (isDock) Color(0xCE1C212C) else Color(0x8C1C202B)
                    val c2 = if (isDock) Color(0xD8151922) else Color(0x94161A24)
                    val c3 = if (isDock) Color(0xE0212734) else Color(0xA4222835)
                    Brush.linearGradient(
                        colors = listOf(
                            blendTint(c0, tint, tintAlpha * 1.15f),
                            blendTint(c1, tint, tintAlpha * 0.55f),
                            blendTint(c2, tint, tintAlpha * 0.70f),
                            blendTint(c3, tint, tintAlpha * 1.05f),
                        ),
                    )
                } else {
                    val c0 = if (isDock) Color(0xF0FFFFFF) else Color(0xE2FFFFFF)
                    val c1 = if (isDock) Color(0xDCEAF0F7) else Color(0xCCE8EEF6)
                    val c2 = if (isDock) Color(0xE6DEE6F1) else Color(0xD4DCE4F0)
                    val c3 = if (isDock) Color(0xEEF5F8FC) else Color(0xE0F2F6FB)
                    Brush.linearGradient(
                        colors = listOf(
                            blendTint(c0, tint, tintAlpha),
                            blendTint(c1, tint, tintAlpha * 0.5f),
                            blendTint(c2, tint, tintAlpha * 0.7f),
                            blendTint(c3, tint, tintAlpha * 0.9f),
                        ),
                    )
                }
            }

            else -> {
                // Frosted Glass: matte satin translucent diffusion with calm uniform tone.
                val tint = prominentTint
                if (tokens.isDark) {
                    val top = if (isDock) Color(0xD2191D26) else Color(0x6E1B202A)
                    val bot = if (isDock) Color(0xC613171F) else Color(0x5E151922)
                    Brush.verticalGradient(
                        listOf(
                            if (tint != null) blendTint(top, tint, 0.22f) else top,
                            if (tint != null) blendTint(bot, tint, 0.16f) else bot,
                        ),
                    )
                } else {
                    val top = if (isDock) Color(0xE6FFFFFF) else Color(0xD2FFFFFF)
                    val bot = if (isDock) Color(0xD8F2F5FA) else Color(0xC2F1F4F9)
                    Brush.verticalGradient(
                        listOf(
                            if (tint != null) blendTint(top, tint, 0.14f) else top,
                            if (tint != null) blendTint(bot, tint, 0.10f) else bot,
                        ),
                    )
                }
            }
        }
    }

    val borderStroke: BorderStroke = remember(style, useGlass, tokens.isDark, prominentTint, tokens.accent) {
        when {
            style == GlassStyle.MATERIAL || !useGlass -> {
                val edge = if (prominentTint != null) {
                    prominentTint.copy(alpha = 0.48f)
                } else if (tokens.isDark) {
                    Color(0x24FFFFFF)
                } else {
                    Color(0x1E101624)
                }
                BorderStroke(1.dp, edge)
            }

            style == GlassStyle.LIQUID_GLASS -> {
                // Optical caustic refraction rim: luminous top lens edge, subtle crystal sides,
                // and tinted bottom light-exit bounce (darkened sides in light mode for crisp definition).
                val topCaustic = Color.White.copy(alpha = if (tokens.isDark) 0.64f else 0.98f)
                val midClear = if (tokens.isDark) Color.White.copy(alpha = 0.12f) else Color(0x26101624)
                val botBounce = if (prominentTint != null) {
                    prominentTint.copy(alpha = if (tokens.isDark) 0.56f else 0.48f)
                } else if (tokens.isDark) {
                    Color.White.copy(alpha = 0.32f)
                } else {
                    Color(0x30101624)
                }
                BorderStroke(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        0.0f to topCaustic,
                        0.32f to midClear,
                        0.72f to midClear,
                        1.0f to botBounce,
                    ),
                )
            }

            style == GlassStyle.LIQUID_METAL -> {
                // Diagonal metallic specular rim.
                val specColor = Color.White
                val midMetal = if (tokens.isDark) Color.White.copy(alpha = 0.16f) else Color(0x34101624)
                val bounceColor = (prominentTint ?: tokens.accent).copy(alpha = if (tokens.isDark) 0.42f else 0.36f)
                BorderStroke(
                    width = 1.25.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            specColor.copy(alpha = if (tokens.isDark) 0.62f else 0.95f),
                            midMetal,
                            bounceColor,
                        ),
                    ),
                )
            }

            else -> {
                // Frosted Glass subtle satin border.
                val topRim = if (tokens.isDark) Color(0x3CFFFFFF) else Color(0xC8FFFFFF)
                val botRim = if (tokens.isDark) Color(0x18FFFFFF) else Color(0x2814181E)
                BorderStroke(1.dp, Brush.verticalGradient(listOf(topRim, botRim)))
            }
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
        isDock && style == GlassStyle.LIQUID_METAL -> if (tokens.isDark) 8.dp else 5.dp
        isDock && style == GlassStyle.FROSTED_GLASS -> if (tokens.isDark) 6.dp else 4.dp
        !tokens.isDark && style == GlassStyle.LIQUID_GLASS -> 2.dp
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
