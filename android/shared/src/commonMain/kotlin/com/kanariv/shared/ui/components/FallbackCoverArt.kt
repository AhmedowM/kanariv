package com.kanariv.shared.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kanariv.shared.ui.theme.FallbackCoverStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import kotlin.math.abs

/**
 * Deterministic, zero-per-frame-allocation procedural artwork rendered for tracks that have
 * no embedded or custom cover art. Adapts to [FallbackCoverStyle] and dark/light theme.
 */
@Composable
fun FallbackCoverArt(
    seedKey: String,
    title: String = "",
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val style = tokens.appearance.fallbackCoverStyle
    val isDark = tokens.isDark
    val seed = remember(seedKey, title) {
        val raw = (seedKey.ifBlank { title }.ifBlank { "kanariv" }).hashCode()
        abs(raw)
    }
    val colors = remember(seed, isDark) { coverPaletteFor(seed, isDark) }
    val monogram = remember(title, seedKey) {
        val src = title.ifBlank { seedKey }.trim()
        src.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "K"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clipToBounds()
            .drawWithCache {
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@drawWithCache onDrawBehind {}
                val minDim = minOf(w, h)
                val (c1, c2, c3) = colors

                when (style) {
                    FallbackCoverStyle.GRADIENT -> {
                        val angle = ((seed % 4) * 90f)
                        val base = Brush.linearGradient(
                            colors = listOf(c1, c2, c3),
                            start = if (angle == 0f || angle == 90f) Offset.Zero else Offset(w, 0f),
                            end = if (angle == 0f || angle == 180f) Offset(w, h) else Offset(0f, h),
                        )
                        val bloom1 = Brush.radialGradient(
                            colors = listOf(c3.copy(alpha = 0.72f), Color.Transparent),
                            center = Offset(w * (0.22f + (seed % 5) * 0.06f), h * 0.24f),
                            radius = minDim * 0.78f,
                        )
                        val bloom2 = Brush.radialGradient(
                            colors = listOf(c1.copy(alpha = 0.65f), Color.Transparent),
                            center = Offset(w * 0.78f, h * 0.78f),
                            radius = minDim * 0.72f,
                        )
                        onDrawBehind {
                            drawRect(brush = base)
                            drawRect(brush = bloom1)
                            drawRect(brush = bloom2)
                        }
                    }

                    FallbackCoverStyle.TEXTURE -> {
                        val bg = Brush.verticalGradient(listOf(c1, c2))
                        val center = Offset(w * 0.5f, h * 0.5f)
                        val grooveColor = (if (isDark) Color.White else Color.Black).copy(alpha = if (compact) 0.10f else 0.07f)
                        val discFill = Brush.radialGradient(
                            colors = listOf(c3.copy(alpha = 0.38f), Color.Transparent),
                            center = Offset(w * 0.35f, h * 0.32f),
                            radius = minDim * 0.70f,
                        )
                        val ringCount = if (compact) 4 else 10
                        onDrawBehind {
                            drawRect(brush = bg)
                            drawRect(brush = discFill)
                            for (i in 1..ringCount) {
                                val r = minDim * (0.14f + i * (0.36f / ringCount))
                                drawCircle(
                                    color = grooveColor,
                                    radius = r,
                                    center = center,
                                    style = Stroke(width = if (compact) 0.8f else 1.1f),
                                )
                            }
                            // Center label spindle
                            drawCircle(
                                color = c3.copy(alpha = 0.75f),
                                radius = minDim * 0.11f,
                                center = center,
                            )
                            drawCircle(
                                color = c2,
                                radius = minDim * 0.032f,
                                center = center,
                            )
                        }
                    }

                    FallbackCoverStyle.GEOMETRIC -> {
                        val bg = Brush.linearGradient(
                            colors = listOf(c2, c1),
                            start = Offset.Zero,
                            end = Offset(w, h),
                        )
                        val variant = seed % 3
                        val diagPath = Path().apply {
                            moveTo(0f, h * 0.62f)
                            lineTo(w, h * 0.24f)
                            lineTo(w, h)
                            lineTo(0f, h)
                            close()
                        }
                        val accentInk = c3.copy(alpha = 0.82f)
                        val lineInk = (if (isDark) Color.White else Color.Black).copy(alpha = 0.16f)
                        onDrawBehind {
                            drawRect(brush = bg)
                            when (variant) {
                                0 -> {
                                    // Bauhaus diagonal + overlapping circle + crisp ring
                                    drawPath(diagPath, color = c1.copy(alpha = 0.55f))
                                    drawCircle(
                                        color = accentInk,
                                        radius = minDim * 0.26f,
                                        center = Offset(w * 0.66f, h * 0.34f),
                                    )
                                    drawCircle(
                                        color = lineInk,
                                        radius = minDim * 0.34f,
                                        center = Offset(w * 0.34f, h * 0.62f),
                                        style = Stroke(width = minDim * 0.035f),
                                    )
                                }

                                1 -> {
                                    // Swiss grid blocks + rotated square
                                    rotate(degrees = 18f, pivot = Offset(w * 0.5f, h * 0.5f)) {
                                        drawRoundRect(
                                            color = accentInk,
                                            topLeft = Offset(w * 0.24f, h * 0.22f),
                                            size = Size(w * 0.52f, h * 0.52f),
                                            cornerRadius = CornerRadius(minDim * 0.08f, minDim * 0.08f),
                                        )
                                    }
                                    drawCircle(
                                        color = c2.copy(alpha = 0.90f),
                                        radius = minDim * 0.18f,
                                        center = Offset(w * 0.35f, h * 0.36f),
                                    )
                                    drawCircle(
                                        color = lineInk,
                                        radius = minDim * 0.42f,
                                        center = Offset(w * 0.72f, h * 0.74f),
                                        style = Stroke(width = minDim * 0.025f),
                                    )
                                }

                                else -> {
                                    // Concentric offset arches
                                    for (k in 0..3) {
                                        val r = minDim * (0.18f + k * 0.14f)
                                        drawCircle(
                                            color = if (k == 1) accentInk else lineInk,
                                            radius = r,
                                            center = Offset(w * 0.5f, h * 0.68f),
                                            style = Stroke(width = minDim * 0.045f),
                                        )
                                    }
                                    drawCircle(
                                        color = accentInk,
                                        radius = minDim * 0.09f,
                                        center = Offset(w * 0.5f, h * 0.26f),
                                    )
                                }
                            }
                        }
                    }

                    FallbackCoverStyle.ABSTRACT_3D -> {
                        val bg = Brush.radialGradient(
                            colors = listOf(c2, c1),
                            center = Offset(w * 0.5f, h * 0.45f),
                            radius = minDim * 0.92f,
                        )
                        val rMain = minDim * 0.31f
                        val cMain = Offset(w * 0.48f, h * 0.48f)
                        val sphereMain = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isDark) 0.88f else 0.96f),
                                c3,
                                c1.copy(alpha = 0.92f),
                            ),
                            center = Offset(cMain.x - rMain * 0.34f, cMain.y - rMain * 0.36f),
                            radius = rMain * 1.45f,
                        )
                        val rSat = minDim * 0.13f
                        val cSat = Offset(
                            w * (if (seed % 2 == 0) 0.75f else 0.25f),
                            h * (if ((seed / 2) % 2 == 0) 0.26f else 0.72f),
                        )
                        val sphereSat = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.90f),
                                c1,
                                c2,
                            ),
                            center = Offset(cSat.x - rSat * 0.3f, cSat.y - rSat * 0.3f),
                            radius = rSat * 1.4f,
                        )
                        val shadowBrush = Brush.radialGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.36f), Color.Transparent),
                            center = Offset(cMain.x, cMain.y + rMain * 1.12f),
                            radius = rMain * 0.95f,
                        )
                        onDrawBehind {
                            drawRect(brush = bg)
                            drawCircle(brush = shadowBrush, radius = rMain * 0.95f, center = Offset(cMain.x, cMain.y + rMain * 1.12f))
                            drawCircle(brush = sphereMain, radius = rMain, center = cMain)
                            drawCircle(brush = sphereSat, radius = rSat, center = cSat)
                        }
                    }

                    FallbackCoverStyle.MINIMAL -> {
                        val bg = Brush.verticalGradient(listOf(c2, c1))
                        val borderInk = c3.copy(alpha = 0.28f)
                        onDrawBehind {
                            drawRect(brush = bg)
                            if (!compact) {
                                drawRoundRect(
                                    color = borderInk,
                                    topLeft = Offset(minDim * 0.08f, minDim * 0.08f),
                                    size = Size(w - minDim * 0.16f, h - minDim * 0.16f),
                                    cornerRadius = CornerRadius(minDim * 0.06f, minDim * 0.06f),
                                    style = Stroke(width = 1.5.dp.toPx()),
                                )
                            }
                        }
                    }
                }
            },
    ) {
        when (style) {
            FallbackCoverStyle.MINIMAL -> {
                Text(
                    text = monogram,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = if (compact) 16.sp else 58.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = colors.third.copy(alpha = 0.90f),
                )
            }

            FallbackCoverStyle.GRADIENT -> {
                KanarivLogoMark(
                    size = if (compact) 18.dp else 48.dp,
                    tint = Color.White.copy(alpha = if (isDark) 0.78f else 0.90f),
                )
            }

            else -> Unit
        }
    }
}

private fun coverPaletteFor(seed: Int, isDark: Boolean): Triple<Color, Color, Color> {
    val palettesDark = listOf(
        Triple(Color(0xFF0F3D4C), Color(0xFF161E2E), Color(0xFF6EE7CC)),
        Triple(Color(0xFF4C1D3D), Color(0xFF1B1626), Color(0xFFF59E56)),
        Triple(Color(0xFF1E2D5F), Color(0xFF131826), Color(0xFF818CF8)),
        Triple(Color(0xFF4A2C16), Color(0xFF1C1714), Color(0xFFE59A3C)),
        Triple(Color(0xFF1A3F35), Color(0xFF141F1D), Color(0xFF34D399)),
        Triple(Color(0xFF3D1F5E), Color(0xFF181428), Color(0xFFC084FC)),
    )
    val palettesLight = listOf(
        Triple(Color(0xFFB2F0E2), Color(0xFFE2F1FA), Color(0xFF0D7A71)),
        Triple(Color(0xFFFCD9B6), Color(0xFFFCE7EC), Color(0xFFC2410C)),
        Triple(Color(0xFFC7D7FE), Color(0xFFE8EDFF), Color(0xFF3730A3)),
        Triple(Color(0xFFFDE6B0), Color(0xFFFAF3E1), Color(0xFFB45309)),
        Triple(Color(0xFFA7F3D0), Color(0xFFE6F9F1), Color(0xFF047857)),
        Triple(Color(0xFFE5D4FF), Color(0xFFF3EBFF), Color(0xFF6D28D9)),
    )
    val list = if (isDark) palettesDark else palettesLight
    return list[seed % list.size]
}
