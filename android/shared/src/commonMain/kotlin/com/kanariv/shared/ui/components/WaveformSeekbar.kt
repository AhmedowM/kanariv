package com.kanariv.shared.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.LocalKanarivTokens

/**
 * Panini-inspired interactive waveform seekbar driven by normalized peak amplitudes (`[0f, 1f]`).
 * Supports instant zero-latency local scrubbing preview during horizontal drags and commits
 * seek position on drag release or tap.
 */
@Composable
fun WaveformSeekbar(
    peaks: List<Float>,
    progress: Float,
    onSeek: (Float) -> Unit,
    onScrubPreview: ((Float?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val safePeaks = peaks.ifEmpty { listOf(0.3f, 0.5f, 0.7f, 0.4f, 0.6f) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val clampedProgress = (dragFraction ?: progress).coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics {
                contentDescription = "Playback waveform seekbar"
                progressBarRangeInfo = ProgressBarRangeInfo(clampedProgress, 0f..1f)
            }
            .pointerInput(onSeek) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        val f = (offset.x / size.width).coerceIn(0f, 1f)
                        onSeek(f)
                    }
                }
            }
            .pointerInput(onSeek, onScrubPreview) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (size.width > 0) {
                            val f = (offset.x / size.width).coerceIn(0f, 1f)
                            dragFraction = f
                            onScrubPreview?.invoke(f)
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        if (size.width > 0) {
                            val f = (change.position.x / size.width).coerceIn(0f, 1f)
                            dragFraction = f
                            onScrubPreview?.invoke(f)
                        }
                    },
                    onDragEnd = {
                        val finalFrac = dragFraction
                        dragFraction = null
                        onScrubPreview?.invoke(null)
                        if (finalFrac != null) onSeek(finalFrac)
                    },
                    onDragCancel = {
                        dragFraction = null
                        onScrubPreview?.invoke(null)
                    },
                )
            },
    ) {
        val count = safePeaks.size
        val gap = 3.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)

        safePeaks.forEachIndexed { index, raw ->
            val amp = raw.coerceIn(0.14f, 1f)
            val barHeight = size.height * amp
            val x = index * (barWidth + gap)
            val y = (size.height - barHeight) / 2f
            val fraction = index.toFloat() / count.coerceAtLeast(1)
            val color = if (fraction <= clampedProgress) tokens.accent else tokens.waveformInactive

            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = radius,
            )
        }
    }
}
