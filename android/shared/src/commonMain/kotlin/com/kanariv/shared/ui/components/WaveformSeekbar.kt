package com.kanariv.shared.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import kotlin.math.abs

private val DEFAULT_FALLBACK_PEAKS = listOf(0.3f, 0.5f, 0.7f, 0.4f, 0.6f)

/**
 * Panini-inspired interactive waveform seekbar driven by normalized peak amplitudes (`[0f, 1f]`).
 * Features:
 * - Zero-latency local scrubbing preview with gentle wave magnification around the active thumb
 * - Luminous animated playhead needle during scrub
 * - Tactile haptic feedback on seek start and commit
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
    val motionMode = LocalMotionMode.current
    val haptics = LocalHapticFeedback.current
    val safePeaks = peaks.ifEmpty { DEFAULT_FALLBACK_PEAKS }
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnScrubPreview by rememberUpdatedState(onScrubPreview)
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val isScrubbing = dragFraction != null
    val clampedProgress = (dragFraction ?: progress).coerceIn(0f, 1f)

    val scrubScale by animateFloatAsState(
        targetValue = if (isScrubbing && motionMode == MotionMode.FULL) 1f else 0f,
        animationSpec = if (motionMode == MotionMode.FULL) MotionTokens.TactileSpring else snap(),
        label = "waveformScrubScale",
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .semantics {
                contentDescription = "Playback waveform seekbar"
                progressBarRangeInfo = ProgressBarRangeInfo(clampedProgress, 0f..1f)
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        val f = (offset.x / size.width).coerceIn(0f, 1f)
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnSeek(f)
                    }
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (size.width > 0) {
                            val f = (offset.x / size.width).coerceIn(0f, 1f)
                            dragFraction = f
                            latestOnScrubPreview?.invoke(f)
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        if (size.width > 0) {
                            val f = (change.position.x / size.width).coerceIn(0f, 1f)
                            dragFraction = f
                            latestOnScrubPreview?.invoke(f)
                        }
                    },
                    onDragEnd = {
                        val finalFrac = dragFraction
                        dragFraction = null
                        latestOnScrubPreview?.invoke(null)
                        if (finalFrac != null) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnSeek(finalFrac)
                        }
                    },
                    onDragCancel = {
                        dragFraction = null
                        latestOnScrubPreview?.invoke(null)
                    },
                )
            },
    ) {
        val count = safePeaks.size
        val gap = 3.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        if (size.width <= barWidth * 2f || size.height <= 0f) return@Canvas
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        val activeSlot = clampedProgress * (count - 1).coerceAtLeast(1)

        safePeaks.forEachIndexed { index, raw ->
            val proximity = (1f - (abs(index - activeSlot) / 3.2f)).coerceIn(0f, 1f)
            val boost = 1f + scrubScale * proximity * 0.24f
            val amp = (raw.coerceIn(0.14f, 1f) * boost).coerceAtMost(1f)
            val barHeight = size.height * amp * 0.88f
            val x = index * (barWidth + gap)
            val y = (size.height - barHeight) / 2f
            val fraction = (index + 0.5f) / count.coerceAtLeast(1)
            val isPassed = clampedProgress > 0.0005f &&
                (clampedProgress >= 0.999f || fraction < clampedProgress)
            val color = if (isPassed) tokens.accent else tokens.waveformInactive

            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = radius,
            )
        }

        // Crisp glowing playhead indicator when actively scrubbing
        if (scrubScale > 0.02f) {
            val needleX = (clampedProgress * size.width).coerceIn(barWidth, size.width - barWidth)
            val needleW = (2.5.dp.toPx())
            drawRoundRect(
                color = tokens.accent.copy(alpha = 0.28f * scrubScale),
                topLeft = Offset(needleX - needleW * 2f, 0f),
                size = Size(needleW * 4f, size.height),
                cornerRadius = CornerRadius(needleW * 2f, needleW * 2f),
            )
            drawRoundRect(
                color = tokens.accent.copy(alpha = scrubScale),
                topLeft = Offset(needleX - needleW / 2f, 2.dp.toPx()),
                size = Size(needleW, size.height - 4.dp.toPx()),
                cornerRadius = CornerRadius(needleW / 2f, needleW / 2f),
            )
        }
    }
}
