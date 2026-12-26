package com.kanariv.shared.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.LocalKanarivTokens

/**
 * Subtle frosted pill/container that automatically adapts to flat vs. blurred backdrop modes.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    isDock: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val useGlass = tokens.appearance.backdropMode != BackdropMode.FLAT
    val bg = when {
        isDock && useGlass -> tokens.dockBackground
        isDock -> tokens.elevatedSurface
        useGlass -> tokens.pillBackground
        else -> tokens.elevatedSurface
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(BorderStroke(1.dp, tokens.pillBorder), shape),
        content = content,
    )
}

/**
 * Circular frosted touch target container for transport and top-bar icons.
 */
@Composable
fun GlassIconPill(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) = GlassSurface(modifier = modifier, shape = CircleShape, isDock = false, content = content)
