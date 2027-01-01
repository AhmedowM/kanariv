package com.kanariv.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape

@Composable
internal actual fun PlatformStudio3DBackdrop(
    isDark: Boolean,
    accent: Color,
    shape: Abstract3DShape,
    motion: Abstract3DMotion,
    modifier: Modifier,
): Boolean = false
