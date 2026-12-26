package com.kanariv.shared.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 60 FPS interpolated Cava spectrum visualizer.
 *
 * When [liveFromTelemetry] is true, reads directly from [PlaybackTelemetry.spectrumBands]
 * and exponentially smooths toward targets inside `withFrameNanos`, keeping the rest of
 * the Compose tree completely isolated from spectrum updates. Reuses [Path] instances to
 * eliminate per-frame allocations.
 */
@Composable
fun CavaVisualizer(
    bands: List<Float>,
    style: CavaStyle,
    alpha: Float,
    modifier: Modifier = Modifier,
    liveFromTelemetry: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    val reducedMotion = LocalReducedMotion.current
    val clampedAlpha = alpha.coerceIn(0.15f, 1f)
    val accent = tokens.accent

    val barCount = if (bands.isEmpty()) 28 else bands.size
    val displayBands = remember(barCount) {
        FloatArray(barCount) { i -> bands.getOrElse(i) { 0.06f } }
    }
    var frameTick by remember { mutableIntStateOf(0) }
    val linePath = remember { Path() }
    val fillPath = remember { Path() }

    if (liveFromTelemetry && !reducedMotion) {
        LaunchedEffect(barCount) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val target = PlaybackTelemetry.spectrumBands.value
                    val playing = PlaybackTelemetry.isPlaying.value
                    var changed = false
                    for (i in displayBands.indices) {
                        val t = if (playing && i < target.size) target[i].coerceIn(0.04f, 1f) else 0.04f
                        val cur = displayBands[i]
                        // Fast attack, graceful release for crisp musical motion.
                        val rate = if (t > cur) 22f else 9f
                        val next = cur + (t - cur) * (dt * rate).coerceIn(0f, 1f)
                        if (abs(next - cur) > 0.001f) changed = true
                        displayBands[i] = next
                    }
                    if (changed) frameTick++
                }
            }
        }
    }

    Canvas(modifier = modifier.clipToBounds()) {
        // Read frameTick so only the Draw phase invalidates when bands interpolate.
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        val w = size.width
        val h = size.height
        val live = liveFromTelemetry && !reducedMotion
        val n = if (live) displayBands.size else barCount
        fun ampAt(i: Int): Float = if (live) displayBands[i] else bands.getOrElse(i) { 0.06f }

        when (style) {
            CavaStyle.BARS -> {
                val hPad = 16.dp.toPx()
                val gap = 4.dp.toPx()
                val barW = ((w - hPad * 2f - gap * (n - 1)) / n).coerceAtLeast(2f)
                val radius = CornerRadius(barW / 2f, barW / 2f)
                for (i in 0 until n) {
                    val amp = ampAt(i).coerceIn(0.05f, 1f)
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
                linePath.reset()
                fillPath.reset()
                for (i in 0 until n) {
                    val amp = ampAt(i).coerceIn(0.04f, 1f)
                    val x = hPad + i * step
                    val y = h - 4.dp.toPx() - (h - 14.dp.toPx()) * amp
                    if (i == 0) {
                        linePath.moveTo(x, y)
                        fillPath.moveTo(x, h)
                        fillPath.lineTo(x, y)
                    } else {
                        val prevX = hPad + (i - 1) * step
                        val midX = (prevX + x) / 2f
                        val prevAmp = ampAt(i - 1).coerceIn(0.04f, 1f)
                        val prevY = h - 4.dp.toPx() - (h - 14.dp.toPx()) * prevAmp
                        linePath.cubicTo(midX, prevY, midX, y, x, y)
                        fillPath.cubicTo(midX, prevY, midX, y, x, y)
                    }
                }
                fillPath.lineTo(w - hPad, h)
                fillPath.close()
                drawPath(path = fillPath, color = accent.copy(alpha = clampedAlpha * 0.28f))
                drawPath(
                    path = linePath,
                    color = accent.copy(alpha = clampedAlpha),
                    style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            CavaStyle.ROUND_BARS -> {
                val center = Offset(w / 2f, h / 2f)
                val baseRadius = min(w, h) * 0.28f
                val maxBarLen = min(w, h) * 0.20f
                val angleStep = (2.0 * PI) / n
                for (i in 0 until n) {
                    val amp = ampAt(i).coerceIn(0.06f, 1f)
                    val angle = i * angleStep - PI / 2.0
                    val cosA = cos(angle).toFloat()
                    val sinA = sin(angle).toFloat()
                    drawLine(
                        color = accent.copy(alpha = clampedAlpha),
                        start = Offset(center.x + cosA * baseRadius, center.y + sinA * baseRadius),
                        end = Offset(
                            center.x + cosA * (baseRadius + maxBarLen * amp),
                            center.y + sinA * (baseRadius + maxBarLen * amp),
                        ),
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
                linePath.reset()
                for (i in 0 until n) {
                    val amp = ampAt(i).coerceIn(0.06f, 1f)
                    val r = baseRadius + maxAmp * amp
                    val angle = i * angleStep - PI / 2.0
                    val x = center.x + (cos(angle) * r).toFloat()
                    val y = center.y + (sin(angle) * r).toFloat()
                    if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
                }
                linePath.close()
                drawPath(path = linePath, color = accent.copy(alpha = clampedAlpha * 0.22f))
                drawPath(
                    path = linePath,
                    color = accent.copy(alpha = clampedAlpha),
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}
