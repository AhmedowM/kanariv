package com.kanariv.shared.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Active motion level for the current session (`FULL`, `REDUCED`, or `OFF`).
 */
val LocalMotionMode = compositionLocalOf { MotionMode.FULL }

/**
 * Convenience composition local: true whenever [LocalMotionMode] is `REDUCED` or `OFF`.
 */
val LocalReducedMotion = compositionLocalOf { false }

/**
 * Shared compositor-only motion tokens supporting all 3 [MotionMode] tiers:
 * - [MotionMode.FULL]: Expressive GPU transform/opacity springs, morphs, and sweeps.
 * - [MotionMode.REDUCED]: Cheap, calm short fade-in / fade-out transitions (`110 ms` / `85 ms`)
 *   with zero spatial travel, zero bounce, and zero continuous ambient drift.
 * - [MotionMode.OFF]: Instant `0 ms` `snap()` / `EnterTransition.None` / `ExitTransition.None`.
 */
object MotionTokens {
    const val FAST_MS = 120
    const val BASE_MS = 220
    const val EXIT_MS = 175
    const val PAGE_MS = 290
    const val REDUCED_ENTER_MS = 110
    const val REDUCED_EXIT_MS = 85

    val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExpressiveEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val M3EmphasizedDecel = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val ExitEasing = FastOutLinearInEasing

    fun <T> enterSpec(
        durationMs: Int = BASE_MS,
        motionMode: MotionMode = MotionMode.FULL,
        easing: androidx.compose.animation.core.Easing = StandardEasing,
    ): FiniteAnimationSpec<T> = when (motionMode) {
        MotionMode.OFF -> snap()
        MotionMode.REDUCED -> tween(durationMillis = REDUCED_ENTER_MS, easing = StandardEasing)
        MotionMode.FULL -> tween(durationMillis = durationMs, easing = easing)
    }

    fun <T> exitSpec(
        durationMs: Int = EXIT_MS,
        motionMode: MotionMode = MotionMode.FULL,
        easing: androidx.compose.animation.core.Easing = ExitEasing,
    ): FiniteAnimationSpec<T> = when (motionMode) {
        MotionMode.OFF -> snap()
        MotionMode.REDUCED -> tween(durationMillis = REDUCED_EXIT_MS, easing = ExitEasing)
        MotionMode.FULL -> tween(durationMillis = durationMs, easing = easing)
    }

    fun <T> enterTween(durationMs: Int = BASE_MS, reducedMotion: Boolean = false) =
        tween<T>(durationMillis = if (reducedMotion) REDUCED_ENTER_MS else durationMs, easing = StandardEasing)

    fun <T> exitTween(durationMs: Int = EXIT_MS, reducedMotion: Boolean = false) =
        tween<T>(durationMillis = if (reducedMotion) REDUCED_EXIT_MS else durationMs, easing = ExitEasing)

    fun cheapFadeEnter(motionMode: MotionMode): EnterTransition = when (motionMode) {
        MotionMode.OFF -> EnterTransition.None
        MotionMode.REDUCED -> fadeIn(tween(REDUCED_ENTER_MS, easing = StandardEasing))
        MotionMode.FULL -> fadeIn(tween(BASE_MS, easing = StandardEasing))
    }

    fun cheapFadeExit(motionMode: MotionMode): ExitTransition = when (motionMode) {
        MotionMode.OFF -> ExitTransition.None
        MotionMode.REDUCED -> fadeOut(tween(REDUCED_EXIT_MS, easing = ExitEasing))
        MotionMode.FULL -> fadeOut(tween(EXIT_MS, easing = ExitEasing))
    }

    val TactileSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    val IslandSpring = spring<Float>(
        dampingRatio = 0.72f,
        stiffness = 460f,
    )

    val BloomSpring = spring<Float>(
        dampingRatio = 0.62f,
        stiffness = 420f,
    )

    val SnappySpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    val GentleSpring = spring<Float>(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessLow,
    )

    /** Cohesive squeeze-in entrance for floating cards/banners. */
    fun squeezeEnter(
        origin: TransformOrigin = TransformOrigin.Center,
        reducedMotion: Boolean = false,
        initialScale: Float = 0.86f,
        motionMode: MotionMode = if (reducedMotion) MotionMode.REDUCED else MotionMode.FULL,
    ): EnterTransition = when (motionMode) {
        MotionMode.OFF -> EnterTransition.None
        MotionMode.REDUCED -> fadeIn(tween(REDUCED_ENTER_MS, easing = StandardEasing))
        MotionMode.FULL -> fadeIn(tween(BASE_MS, easing = StandardEasing)) +
            scaleIn(
                animationSpec = tween(PAGE_MS, easing = ExpressiveEasing),
                initialScale = initialScale,
                transformOrigin = origin,
            )
    }

    /** Symmetric squeeze-out exit for floating cards/banners. */
    fun squeezeExit(
        origin: TransformOrigin = TransformOrigin.Center,
        reducedMotion: Boolean = false,
        targetScale: Float = 0.86f,
        motionMode: MotionMode = if (reducedMotion) MotionMode.REDUCED else MotionMode.FULL,
    ): ExitTransition = when (motionMode) {
        MotionMode.OFF -> ExitTransition.None
        MotionMode.REDUCED -> fadeOut(tween(REDUCED_EXIT_MS, easing = ExitEasing))
        MotionMode.FULL -> fadeOut(tween(EXIT_MS, easing = ExitEasing)) +
            scaleOut(
                animationSpec = tween(EXIT_MS, easing = ExitEasing),
                targetScale = targetScale,
                transformOrigin = origin,
            )
    }

    /** Smooth directional content enter for sub-tabs and library drill-downs. */
    fun tabSlideEnter(
        forward: Boolean,
        reducedMotion: Boolean,
        motionMode: MotionMode = if (reducedMotion) MotionMode.REDUCED else MotionMode.FULL,
    ): EnterTransition = when (motionMode) {
        MotionMode.OFF -> EnterTransition.None
        MotionMode.REDUCED -> fadeIn(tween(REDUCED_ENTER_MS, easing = StandardEasing))
        MotionMode.FULL -> slideInHorizontally(tween(BASE_MS, easing = ExpressiveEasing)) { if (forward) it / 5 else -it / 5 } +
            fadeIn(tween(BASE_MS, easing = StandardEasing))
    }

    /** Smooth directional content exit for sub-tabs and library drill-downs. */
    fun tabSlideExit(
        forward: Boolean,
        reducedMotion: Boolean,
        motionMode: MotionMode = if (reducedMotion) MotionMode.REDUCED else MotionMode.FULL,
    ): ExitTransition = when (motionMode) {
        MotionMode.OFF -> ExitTransition.None
        MotionMode.REDUCED -> fadeOut(tween(REDUCED_EXIT_MS, easing = ExitEasing))
        MotionMode.FULL -> slideOutHorizontally(tween(EXIT_MS, easing = ExitEasing)) { if (forward) -it / 6 else it / 6 } +
            fadeOut(tween(EXIT_MS, easing = ExitEasing))
    }

    /** Symmetric enter transition for dialogs/popups/floating overlays matching [MenuTransitionStyle]. */
    fun menuEnter(
        style: MenuTransitionStyle,
        origin: TransformOrigin,
        fromBottom: Boolean,
        motionMode: MotionMode,
    ): EnterTransition = when (motionMode) {
        MotionMode.OFF -> EnterTransition.None
        MotionMode.REDUCED -> fadeIn(tween(REDUCED_ENTER_MS, easing = StandardEasing))
        MotionMode.FULL -> when (style) {
            MenuTransitionStyle.ISLAND_REFRACTION ->
                fadeIn(tween(210, easing = StandardEasing)) +
                    scaleIn(IslandSpring, initialScale = 0.56f, transformOrigin = origin) +
                    slideInVertically(tween(240, easing = ExpressiveEasing)) { if (fromBottom) 24 else -24 }

            MenuTransitionStyle.LIQUID_PILL_BLOOM ->
                fadeIn(tween(220, easing = StandardEasing)) +
                    scaleIn(BloomSpring, initialScale = 0.46f, transformOrigin = origin) +
                    slideInVertically(tween(260, easing = ExpressiveEasing)) { if (fromBottom) 34 else -34 }

            MenuTransitionStyle.CAUSTIC_IRIS ->
                fadeIn(tween(180, easing = StandardEasing)) +
                    scaleIn(tween(240, easing = M3EmphasizedDecel), initialScale = 0.78f, transformOrigin = origin)

            MenuTransitionStyle.SOFT_GLASS_MORPH ->
                fadeIn(tween(240, easing = ExpressiveEasing)) +
                    scaleIn(tween(260, easing = ExpressiveEasing), initialScale = 0.88f, transformOrigin = origin) +
                    slideInVertically(tween(260, easing = ExpressiveEasing)) { if (fromBottom) 18 else -18 }
        }
    }

    /** Symmetric reverse exit transition for dialogs/popups/floating overlays matching [MenuTransitionStyle]. */
    fun menuExit(
        style: MenuTransitionStyle,
        origin: TransformOrigin,
        fromBottom: Boolean,
        motionMode: MotionMode,
    ): ExitTransition = when (motionMode) {
        MotionMode.OFF -> ExitTransition.None
        MotionMode.REDUCED -> fadeOut(tween(REDUCED_EXIT_MS, easing = ExitEasing))
        MotionMode.FULL -> when (style) {
            MenuTransitionStyle.ISLAND_REFRACTION ->
                fadeOut(tween(180, easing = ExitEasing)) +
                    scaleOut(tween(200, easing = ExitEasing), targetScale = 0.56f, transformOrigin = origin) +
                    slideOutVertically(tween(200, easing = ExitEasing)) { if (fromBottom) 24 else -24 }

            MenuTransitionStyle.LIQUID_PILL_BLOOM ->
                fadeOut(tween(190, easing = ExitEasing)) +
                    scaleOut(tween(210, easing = ExitEasing), targetScale = 0.48f, transformOrigin = origin) +
                    slideOutVertically(tween(210, easing = ExitEasing)) { if (fromBottom) 32 else -32 }

            MenuTransitionStyle.CAUSTIC_IRIS ->
                fadeOut(tween(165, easing = ExitEasing)) +
                    scaleOut(tween(190, easing = ExitEasing), targetScale = 0.78f, transformOrigin = origin)

            MenuTransitionStyle.SOFT_GLASS_MORPH ->
                fadeOut(tween(190, easing = ExitEasing)) +
                    scaleOut(tween(200, easing = ExitEasing), targetScale = 0.88f, transformOrigin = origin) +
                    slideOutVertically(tween(200, easing = ExitEasing)) { if (fromBottom) 18 else -18 }
        }
    }
}

/**
 * Subtle spring press-scale feedback (GPU-only `graphicsLayer`) for tactile controls.
 * Automatically disabled in [MotionMode.REDUCED] and [MotionMode.OFF].
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.92f,
): Modifier = composed {
    val motionMode = LocalMotionMode.current
    if (motionMode != MotionMode.FULL) return@composed this
    val pressed by interactionSource.collectIsPressedAsState()
    val target = if (pressed) pressedScale else 1f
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
