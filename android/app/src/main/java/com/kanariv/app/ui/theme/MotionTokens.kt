package com.kanariv.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Shared motion tokens following compositor-only transform/opacity guidelines.
 * Exits are intentionally shorter than entrances for crisp, responsive feel.
 */
object MotionTokens {
    const val FAST_MS = 130
    const val BASE_MS = 220
    const val EXIT_MS = 170
    const val PAGE_MS = 280

    val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExitEasing = FastOutLinearInEasing

    fun <T> enterTween(durationMs: Int = BASE_MS) =
        tween<T>(durationMillis = durationMs, easing = StandardEasing)

    fun <T> exitTween(durationMs: Int = EXIT_MS) =
        tween<T>(durationMillis = durationMs, easing = ExitEasing)

    val TactileSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium,
    )
}

/**
 * Subtle spring press-scale feedback (GPU-only `graphicsLayer`) for tactile controls.
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.92f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = MotionTokens.TactileSpring,
        label = "pressScale",
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
