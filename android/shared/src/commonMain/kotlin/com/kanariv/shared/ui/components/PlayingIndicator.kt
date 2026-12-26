package com.kanariv.shared.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion

/**
 * Compact 3-bar equalizer overlay drawn on top of the currently playing track's
 * thumbnail in Queue, Library, Collections, Stats, and History lists.
 */
@Composable
fun MiniPlayingVisualizerOverlay(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barsSize: Dp = 18.dp,
) {
    val tokens = LocalKanarivTokens.current
    val reducedMotion = LocalReducedMotion.current
    val animate = isPlaying && !reducedMotion

    val h1: Float
    val h2: Float
    val h3: Float
    if (animate) {
        val transition = rememberInfiniteTransition(label = "miniEq")
        val a1 by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar1",
        )
        val a2 by transition.animateFloat(
            initialValue = 0.90f,
            targetValue = 0.30f,
            animationSpec = infiniteRepeatable(tween(540, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar2",
        )
        val a3 by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(360, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar3",
        )
        h1 = a1
        h2 = a2
        h3 = a3
    } else if (isPlaying) {
        h1 = 0.55f
        h2 = 0.92f
        h3 = 0.68f
    } else {
        // Paused indicator: calm resting bars so the loaded track is still recognizable.
        h1 = 0.32f
        h2 = 0.44f
        h3 = 0.28f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.54f)),
    ) {
        Canvas(modifier = Modifier.size(barsSize)) {
            val barW = size.width * 0.22f
            val gap = (size.width - barW * 3f) / 2f
            val heights = floatArrayOf(h1, h2, h3)
            val radius = CornerRadius(barW / 2f, barW / 2f)
            for (i in 0..2) {
                val bh = (size.height * heights[i]).coerceAtLeast(barW)
                val x = i * (barW + gap)
                val y = size.height - bh
                drawRoundRect(
                    color = tokens.accent,
                    topLeft = Offset(x, y),
                    size = Size(barW, bh),
                    cornerRadius = radius,
                )
            }
        }
    }
}
