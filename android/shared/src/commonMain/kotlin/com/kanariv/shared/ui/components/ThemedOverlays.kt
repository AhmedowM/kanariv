package com.kanariv.shared.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MenuTransitionStyle
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens

/**
 * Lightweight GPU caustic light sweep drawn across glass overlays on entrance.
 * Returns a lambda read ONLY in the Draw phase (`drawWithContent`) so opening a menu,
 * sheet, or dialog triggers **zero** recompositions. Skipped in Reduced / No Motion modes.
 */
@Composable
private fun rememberCausticSweepProvider(
    trigger: Boolean,
    style: MenuTransitionStyle,
    motionMode: MotionMode,
): () -> Float {
    val progress = remember { Animatable(1f) }
    LaunchedEffect(trigger, style, motionMode) {
        if (trigger && motionMode == MotionMode.FULL) {
            progress.snapTo(0f)
            val durationMs = when (style) {
                MenuTransitionStyle.CAUSTIC_IRIS -> 380
                MenuTransitionStyle.SOFT_GLASS_MORPH -> 440
                else -> 420
            }
            progress.animateTo(1f, animationSpec = tween(durationMs, easing = MotionTokens.ExpressiveEasing))
        } else {
            progress.snapTo(1f)
        }
    }
    return { progress.value }
}

private fun Modifier.causticRefractionSweep(
    progressProvider: () -> Float,
    accent: Color,
    isDark: Boolean,
): Modifier = this.drawWithContent {
    drawContent()
    val progress = progressProvider()
    if (progress <= 0.001f || progress >= 0.999f) return@drawWithContent
    val peakAlpha = (1f - progress).coerceIn(0f, 1f) * if (isDark) 0.30f else 0.42f
    val w = size.width
    val h = size.height
    if (w > 1f && h > 1f) {
        val startX = (-0.6f + progress * 2.2f) * w
        val bandW = w * 0.55f
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.White.copy(alpha = peakAlpha),
                    accent.copy(alpha = peakAlpha * 0.65f),
                    Color.Transparent,
                ),
                start = Offset(startX, 0f),
                end = Offset(startX + bandW, h * 0.65f),
            ),
        )
    }
}

/**
 * Theme-consistent dropdown popup replacing raw Material `DropdownMenu` so every
 * overflow menu, queue picker, playlist picker, and device picker inherits the active
 * surface theme and plays symmetric **opening AND closing** animations (keeps the `Popup`
 * mounted until exit finishes, then unmounts cleanly).
 */
@Composable
fun ThemedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.TopEnd,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val style = tokens.appearance.menuTransitionStyle

    val visibleState = remember { MutableTransitionState(false) }
    SideEffect {
        visibleState.targetState = expanded
    }

    // Keep Popup mounted while animating out so closing plays the exact reverse transition.
    if (!expanded && !visibleState.currentState && visibleState.isIdle) return

    val origin = when (alignment) {
        Alignment.TopStart -> TransformOrigin(0.15f, 0f)
        Alignment.TopCenter -> TransformOrigin(0.5f, 0f)
        Alignment.BottomStart -> TransformOrigin(0.15f, 1f)
        Alignment.BottomCenter -> TransformOrigin(0.5f, 1f)
        Alignment.BottomEnd -> TransformOrigin(0.85f, 1f)
        else -> TransformOrigin(0.85f, 0f)
    }
    val sweep = rememberCausticSweepProvider(expanded, style, motionMode)

    Popup(
        alignment = alignment,
        onDismissRequest = { if (expanded) onDismissRequest() },
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = MotionTokens.menuEnter(style = style, origin = origin, fromBottom = false, motionMode = motionMode),
            exit = MotionTokens.menuExit(style = style, origin = origin, fromBottom = false, motionMode = motionMode),
        ) {
            GlassSurface(
                shape = tokens.cardShape,
                isDock = true,
                modifier = modifier
                    .padding(top = 6.dp)
                    .widthIn(min = 196.dp, max = 280.dp)
                    .causticRefractionSweep(sweep, tokens.accent, tokens.isDark),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Single row inside [ThemedDropdownMenu] with high-contrast label & optional icon/trailing content.
 */
@Composable
fun ThemedDropdownItem(
    text: String,
    onClick: () -> Unit,
    leadingIcon: ImageVector? = null,
    selected: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        prominentTint = if (selected) tokens.accent else null,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (selected) tokens.accent else tokens.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) tokens.accent else tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
    }
}

/**
 * Floating modal dialog styled identically to the active glass/Material theme,
 * playing symmetric enter AND exit animations before completing dismiss/confirm.
 */
@Composable
fun ThemedDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    dismissText: String = "Cancel",
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val style = tokens.appearance.menuTransitionStyle

    val visibleState = remember { MutableTransitionState(false).apply { targetState = true } }
    var pendingCompletion by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun finishWith(action: () -> Unit) {
        if (motionMode == MotionMode.OFF) {
            action()
        } else if (pendingCompletion == null) {
            pendingCompletion = action
            visibleState.targetState = false
        }
    }

    LaunchedEffect(pendingCompletion, visibleState.isIdle, visibleState.currentState) {
        val action = pendingCompletion
        if (action != null && !visibleState.currentState && visibleState.isIdle) {
            pendingCompletion = null
            action()
        }
    }

    val sweep = rememberCausticSweepProvider(visibleState.targetState, style, motionMode)

    Dialog(
        onDismissRequest = { finishWith(onDismissRequest) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = MotionTokens.menuEnter(
                style = style,
                origin = TransformOrigin.Center,
                fromBottom = false,
                motionMode = motionMode,
            ),
            exit = MotionTokens.menuExit(
                style = style,
                origin = TransformOrigin.Center,
                fromBottom = false,
                motionMode = motionMode,
            ),
        ) {
            GlassSurface(
                shape = tokens.dockShape,
                isDock = true,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .causticRefractionSweep(sweep, tokens.accent, tokens.isDark),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = tokens.textPrimary,
                    )
                    content()
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        GlassSurface(
                            shape = tokens.pillShape,
                            onClick = { finishWith(onDismissRequest) },
                            modifier = Modifier.height(38.dp),
                        ) {
                            Text(
                                text = dismissText,
                                style = MaterialTheme.typography.labelLarge,
                                color = tokens.textMuted,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(38.dp)
                                .background(tokens.accent, tokens.pillShape)
                                .clickable { finishWith(onConfirm) }
                                .padding(horizontal = 18.dp),
                        ) {
                            Text(
                                text = confirmText,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onAccent,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Floating top or bottom glass overlay card with symmetric Dynamic Island + Liquid Refraction
 * open/close animation (used for Floating Top Menu, Sleep Timer sheet, and Audio Info & Tags sheet).
 */
@Composable
fun ThemedFloatingOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    anchor: Alignment = Alignment.BottomCenter,
    maxWidthDp: Int = 360,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val style = tokens.appearance.menuTransitionStyle
    val fromBottom = anchor == Alignment.BottomCenter
    val origin = when (anchor) {
        Alignment.TopCenter -> TransformOrigin(0.5f, 0f)
        Alignment.BottomCenter -> TransformOrigin(0.5f, 1f)
        else -> TransformOrigin(0.5f, 0.5f)
    }
    val sweep = rememberCausticSweepProvider(visible, style, motionMode)

    AnimatedVisibility(
        visible = visible,
        enter = MotionTokens.cheapFadeEnter(motionMode),
        exit = MotionTokens.cheapFadeExit(motionMode),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (tokens.isDark) 0.54f else 0.32f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = MotionTokens.menuEnter(
                style = style,
                origin = origin,
                fromBottom = fromBottom,
                motionMode = motionMode,
            ),
            exit = MotionTokens.menuExit(
                style = style,
                origin = origin,
                fromBottom = fromBottom,
                motionMode = motionMode,
            ),
            modifier = Modifier
                .align(anchor)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            GlassSurface(
                shape = tokens.dockShape,
                isDock = true,
                modifier = Modifier
                    .widthIn(max = maxWidthDp.dp)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .causticRefractionSweep(sweep, tokens.accent, tokens.isDark),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    content = content,
                )
            }
        }
    }
}
