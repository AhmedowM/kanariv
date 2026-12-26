package com.kanariv.shared.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Whether reduced motion is active for the current user session.
 */
val LocalReducedMotion = compositionLocalOf { false }

/**
 * Shared motion tokens following compositor-only transform/opacity guidelines.
 * Exits are intentionally shorter than entrances for crisp, interruptible feel.
 */
object MotionTokens {
    const val FAST_MS = 120
    const val BASE_MS = 220
    const val EXIT_MS = 160
    const val PAGE_MS = 260

    val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExitEasing = FastOutLinearInEasing

    fun <T> enterTween(durationMs: Int = BASE_MS, reducedMotion: Boolean = false) =
        tween<T>(durationMillis = if (reducedMotion) 90 else durationMs, easing = StandardEasing)

    fun <T> exitTween(durationMs: Int = EXIT_MS, reducedMotion: Boolean = false) =
        tween<T>(durationMillis = if (reducedMotion) 70 else durationMs, easing = ExitEasing)

    val TactileSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    val SnappySpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
}

/**
 * Subtle spring press-scale feedback (GPU-only `graphicsLayer`) for tactile controls.
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.92f,
): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val pressed by interactionSource.collectIsPressedAsState()
    val target = if (pressed && !reduced) pressedScale else 1f
    val scale by animateFloatAsState(
        targetValue = target,
        animationSpec = MotionTokens.TactileSpring,
        label = "pressScale",
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
