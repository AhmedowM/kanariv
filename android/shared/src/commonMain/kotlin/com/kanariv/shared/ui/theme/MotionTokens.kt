package com.kanariv.shared.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.TransformOrigin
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
    const val PAGE_MS = 280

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

    val GentleSpring = spring<Float>(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessLow,
    )

    /** Cohesive squeeze-in entrance for floating menus, popups, banners, and cards. */
    fun squeezeEnter(
        origin: TransformOrigin = TransformOrigin.Center,
        reducedMotion: Boolean = false,
        initialScale: Float = 0.86f,
    ): EnterTransition =
        fadeIn(enterTween(BASE_MS, reducedMotion)) +
            scaleIn(
                animationSpec = enterTween(PAGE_MS, reducedMotion),
                initialScale = if (reducedMotion) 0.98f else initialScale,
                transformOrigin = origin,
            )

    /** Cohesive faster squeeze-out exit for floating menus, popups, banners, and cards. */
    fun squeezeExit(
        origin: TransformOrigin = TransformOrigin.Center,
        reducedMotion: Boolean = false,
        targetScale: Float = 0.88f,
    ): ExitTransition =
        fadeOut(exitTween(FAST_MS, reducedMotion)) +
            scaleOut(
                animationSpec = exitTween(FAST_MS, reducedMotion),
                targetScale = if (reducedMotion) 0.98f else targetScale,
                transformOrigin = origin,
            )

    /** Smooth directional content enter for sub-tabs and library drill-downs. */
    fun tabSlideEnter(forward: Boolean, reducedMotion: Boolean): EnterTransition =
        if (reducedMotion) {
            fadeIn(enterTween(reducedMotion = true))
        } else {
            slideInHorizontally(enterTween(BASE_MS)) { if (forward) it / 5 else -it / 5 } +
                fadeIn(enterTween(BASE_MS))
        }

    /** Smooth directional content exit for sub-tabs and library drill-downs. */
    fun tabSlideExit(forward: Boolean, reducedMotion: Boolean): ExitTransition =
        if (reducedMotion) {
            fadeOut(exitTween(reducedMotion = true))
        } else {
            slideOutHorizontally(exitTween(EXIT_MS)) { if (forward) -it / 6 else it / 6 } +
                fadeOut(exitTween(EXIT_MS))
        }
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
