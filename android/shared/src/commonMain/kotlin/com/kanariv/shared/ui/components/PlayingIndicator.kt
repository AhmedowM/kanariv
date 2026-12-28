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
import androidx.compose.runtime.State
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

    val a1: State<Float>?
    val a2: State<Float>?
    val a3: State<Float>?
    if (animate) {
        val transition = rememberInfiniteTransition(label = "miniEq")
        a1 = transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar1",
        )
        a2 = transition.animateFloat(
            initialValue = 0.90f,
            targetValue = 0.30f,
            animationSpec = infiniteRepeatable(tween(540, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar2",
        )
        a3 = transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(360, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar3",
        )
    } else {
        a1 = null
        a2 = null
        a3 = null
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.54f)),
    ) {
        Canvas(modifier = Modifier.size(barsSize)) {
            val h1 = a1?.value ?: if (isPlaying) 0.55f else 0.32f
            val h2 = a2?.value ?: if (isPlaying) 0.92f else 0.44f
            val h3 = a3?.value ?: if (isPlaying) 0.68f else 0.28f
            val barW = size.width * 0.22f
            val gap = (size.width - barW * 3f) / 2f
            val radius = CornerRadius(barW / 2f, barW / 2f)
            for (i in 0..2) {
                val frac = when (i) {
                    0 -> h1
                    1 -> h2
                    else -> h3
                }
                val bh = (size.height * frac).coerceAtLeast(barW)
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
