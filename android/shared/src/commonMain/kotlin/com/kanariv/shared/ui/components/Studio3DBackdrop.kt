package com.kanariv.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape

/**
 * Platform-accelerated SDF raymarched 3D studio backdrop (Android 13+ AGSL `RuntimeShader`).
 * Returns `true` when rendered by the native GPU shader, or `false` to fall back to the
 * lightweight cross-platform Canvas renderer.
 */
@Composable
internal expect fun PlatformStudio3DBackdrop(
    isDark: Boolean,
    accent: Color,
    shape: Abstract3DShape,
    motion: Abstract3DMotion,
    modifier: Modifier,
): Boolean
