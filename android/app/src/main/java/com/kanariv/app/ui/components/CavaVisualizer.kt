package com.kanariv.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.kanariv.app.ui.theme.CavaStyle
import com.kanariv.app.ui.theme.LocalKanarivTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Live Cava spectrum visualizer supporting Bars, Smooth, Round Bars, and Round Smooth styles.
 */
@Composable
fun CavaVisualizer(
    bands: List<Float>,
    style: CavaStyle,
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val safeBands = if (bands.isEmpty()) List(28) { 0.08f } else bands
    val clampedAlpha = alpha.coerceIn(0.15f, 1f)
    val accent = tokens.accent

    Canvas(modifier = modifier.clipToBounds()) {
        val w = size.width
        val h = size.height
        val n = safeBands.size

        when (style) {
            CavaStyle.BARS -> {
                val hPad = 16.dp.toPx()
                val gap = 4.dp.toPx()
                val barW = ((w - hPad * 2f - gap * (n - 1)) / n).coerceAtLeast(2f)
                val radius = CornerRadius(barW / 2f, barW / 2f)
                safeBands.forEachIndexed { i, raw ->
                    val amp = raw.coerceIn(0.05f, 1f)
                    val bh = (h - 8.dp.toPx()) * amp
                    val x = hPad + i * (barW + gap)
                    drawRoundRect(
                        color = accent.copy(alpha = clampedAlpha),
                        topLeft = Offset(x, h - bh),
                        size = Size(barW, bh),
                        cornerRadius = radius,
                    )
                }
            }

            CavaStyle.SMOOTH -> {
                val hPad = 12.dp.toPx()
                val step = if (n > 1) (w - hPad * 2f) / (n - 1) else w
                val line = Path()
                val fill = Path()
                safeBands.forEachIndexed { i, raw ->
                    val amp = raw.coerceIn(0.04f, 1f)
                    val x = hPad + i * step
                    val y = h - 4.dp.toPx() - (h - 14.dp.toPx()) * amp
                    if (i == 0) {
                        line.moveTo(x, y)
                        fill.moveTo(x, h)
                        fill.lineTo(x, y)
                    } else {
                        val prevX = hPad + (i - 1) * step
                        val midX = (prevX + x) / 2f
                        val prevAmp = safeBands[i - 1].coerceIn(0.04f, 1f)
                        val prevY = h - 4.dp.toPx() - (h - 14.dp.toPx()) * prevAmp
                        line.cubicTo(midX, prevY, midX, y, x, y)
                        fill.cubicTo(midX, prevY, midX, y, x, y)
                    }
                }
                fill.lineTo(w - hPad, h)
                fill.close()
                drawPath(path = fill, color = accent.copy(alpha = clampedAlpha * 0.28f))
                drawPath(
                    path = line,
                    color = accent.copy(alpha = clampedAlpha),
                    style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            CavaStyle.ROUND_BARS -> {
                val center = Offset(w / 2f, h / 2f)
                val baseRadius = min(w, h) * 0.28f
                val maxBarLen = min(w, h) * 0.20f
                val angleStep = (2.0 * PI) / n
                safeBands.forEachIndexed { i, raw ->
                    val amp = raw.coerceIn(0.06f, 1f)
                    val angle = i * angleStep - PI / 2.0
                    val cosA = cos(angle).toFloat()
                    val sinA = sin(angle).toFloat()
                    val start = Offset(center.x + cosA * baseRadius, center.y + sinA * baseRadius)
                    val end = Offset(
                        center.x + cosA * (baseRadius + maxBarLen * amp),
                        center.y + sinA * (baseRadius + maxBarLen * amp),
                    )
                    drawLine(
                        color = accent.copy(alpha = clampedAlpha),
                        start = start,
                        end = end,
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }

            CavaStyle.ROUND_SMOOTH -> {
                val center = Offset(w / 2f, h / 2f)
                val baseRadius = min(w, h) * 0.28f
                val maxAmp = min(w, h) * 0.18f
                val angleStep = (2.0 * PI) / n
                val path = Path()
                safeBands.forEachIndexed { i, raw ->
                    val amp = raw.coerceIn(0.06f, 1f)
                    val r = baseRadius + maxAmp * amp
                    val angle = i * angleStep - PI / 2.0
                    val x = center.x + (cos(angle) * r).toFloat()
                    val y = center.y + (sin(angle) * r).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                drawPath(path = path, color = accent.copy(alpha = clampedAlpha * 0.22f))
                drawPath(
                    path = path,
                    color = accent.copy(alpha = clampedAlpha),
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}
