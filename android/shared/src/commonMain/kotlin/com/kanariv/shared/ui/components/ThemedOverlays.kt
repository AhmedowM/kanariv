package com.kanariv.shared.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens

/**
 * Theme-consistent dropdown popup replacing raw Material `DropdownMenu` so every
 * overflow menu, queue picker, playlist picker, and device picker inherits the exact
 * active surface theme (Frosted Glass, Liquid Glass, Liquid Metal, or Material)
 * with tactile squeeze in/out motion.
 */
@Composable
fun ThemedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.TopEnd,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    if (!expanded) return
    Popup(
        alignment = alignment,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        val origin = if (alignment == Alignment.TopStart) {
            TransformOrigin(0.15f, 0f)
        } else {
            TransformOrigin(0.85f, 0f)
        }
        AnimatedVisibility(
            visible = true,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleIn(
                    animationSpec = MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion),
                    initialScale = 0.86f,
                    transformOrigin = origin,
                ),
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleOut(
                    animationSpec = MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion),
                    targetScale = 0.88f,
                    transformOrigin = origin,
                ),
        ) {
            GlassSurface(
                shape = LocalKanarivTokens.current.cardShape,
                isDock = true,
                modifier = modifier
                    .padding(top = 6.dp)
                    .widthIn(min = 196.dp, max = 280.dp),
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
 * replacing default opaque Material `AlertDialog`s across the entire app.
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
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 360.dp)
                .fillMaxWidth(),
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
                        onClick = onDismissRequest,
                        modifier = Modifier.height(38.dp),
                    ) {
                        Text(
                            text = dismissText,
                            style = MaterialTheme.typography.labelLarge,
                            color = tokens.textMuted,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = tokens.accent,
                        onClick = onConfirm,
                        modifier = Modifier.height(38.dp),
                    ) {
                        Text(
                            text = confirmText,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.accent,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Floating top or bottom glass overlay card with squeeze in/out animation
 * (used for Floating Top Menu, Sleep Timer sheet, and Audio Info & Tags sheet).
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
    val reducedMotion = LocalReducedMotion.current
    val origin = when (anchor) {
        Alignment.TopCenter -> TransformOrigin(0.5f, 0f)
        Alignment.BottomCenter -> TransformOrigin(0.5f, 1f)
        else -> TransformOrigin(0.5f, 0.5f)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)),
        exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)),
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
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) +
                scaleIn(
                    animationSpec = MotionTokens.enterTween(MotionTokens.PAGE_MS, reducedMotion),
                    initialScale = if (reducedMotion) 0.98f else 0.80f,
                    transformOrigin = origin,
                ),
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleOut(
                    animationSpec = MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion),
                    targetScale = if (reducedMotion) 0.98f else 0.82f,
                    transformOrigin = origin,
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
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    content = content,
                )
            }
        }
    }
}
