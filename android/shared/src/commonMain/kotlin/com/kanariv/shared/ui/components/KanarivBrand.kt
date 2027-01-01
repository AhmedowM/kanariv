package com.kanariv.shared.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.LocalKanarivTokens

/** Signature Kanariv brand amber matching `docs-site/src/assets/logo-mark.svg`. */
val KanarivBrandAmber = Color(0xFFE59A3C)

/**
 * Pure-vector Kanariv emblem faithfully reproducing `docs-site/src/assets/logo-mark.svg`
 * (`32x32` viewBox: rounded frame + 4 asymmetric equalizer pillars).
 */
@Composable
fun KanarivLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    tint: Color = LocalKanarivTokens.current.accent,
) {
    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 32f
        val sy = this.size.height / 32f
        val s = minOf(sx, sy)
        val ox = (this.size.width - 32f * s) * 0.5f
        val oy = (this.size.height - 32f * s) * 0.5f

        withTransform({
            translate(left = ox, top = oy)
            scale(scaleX = s, scaleY = s, pivot = Offset.Zero)
        }) {
            drawRoundRect(
                color = tint,
                topLeft = Offset(2f, 2f),
                size = Size(28f, 28f),
                cornerRadius = CornerRadius(6f, 6f),
                style = Stroke(width = 2.5f),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(8.5f, 8f),
                size = Size(3.5f, 16f),
                cornerRadius = CornerRadius(1f, 1f),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(14.2f, 13f),
                size = Size(3.5f, 6f),
                cornerRadius = CornerRadius(1f, 1f),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(20f, 9f),
                size = Size(3.5f, 5.5f),
                cornerRadius = CornerRadius(1f, 1f),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(20f, 17.5f),
                size = Size(3.5f, 6.5f),
                cornerRadius = CornerRadius(1f, 1f),
            )
        }
    }
}

/**
 * Pure-vector Kanariv wordmark faithfully reproducing `docs-site/src/assets/logo-wordmark.svg`
 * (`165x40` viewBox with accent-tinted dot above `i`).
 */
@Composable
fun KanarivWordmark(
    modifier: Modifier = Modifier,
    height: Dp = 24.dp,
    textTint: Color = LocalKanarivTokens.current.textPrimary,
    dotTint: Color = LocalKanarivTokens.current.accent,
) {
    val aspect = 165f / 40f
    val paths = remember {
        val kDiag = Path().apply {
            moveTo(5f, 21f)
            lineTo(17.5f, 11f)
            lineTo(23f, 11f)
            lineTo(9.5f, 22.5f)
            lineTo(23.5f, 36f)
            lineTo(17.5f, 36f)
            lineTo(5f, 24f)
            close()
        }
        val a1 = PathParser()
            .parsePathString("M37.5 11c-6.6 0-11.5 5.2-11.5 12.5S30.9 36 37.5 36c3.2 0 5.8-1.2 7.5-3.2V36h5V11h-5v3.2C43.3 12.2 40.7 11 37.5 11Zm.5 4.6c4.1 0 7 3.3 7 7.9s-2.9 7.9-7 7.9-7-3.3-7-7.9 2.9-7.9 7-7.9Z")
            .toPath()
            .apply { fillType = PathFillType.EvenOdd }
        val nPath = PathParser()
            .parsePathString("M55.5 11h5v3.1c1.7-2.2 4.3-3.4 7.3-3.4 5.2 0 8.7 3.6 8.7 9.4V36h-5V20.9c0-3.5-2-5.6-5.2-5.6-3.4 0-5.8 2.4-5.8 6.1V36h-5V11Z")
            .toPath()
        val a2 = PathParser()
            .parsePathString("M93.5 11c-6.6 0-11.5 5.2-11.5 12.5S86.9 36 93.5 36c3.2 0 5.8-1.2 7.5-3.2V36h5V11h-5v3.2c-1.7-2-4.3-3.2-7.5-3.2Zm.5 4.6c4.1 0 7 3.3 7 7.9s-2.9 7.9-7 7.9-7-3.3-7-7.9 2.9-7.9 7-7.9Z")
            .toPath()
            .apply { fillType = PathFillType.EvenOdd }
        val rPath = PathParser()
            .parsePathString("M111.5 11h5v3.8c1.4-2.5 3.8-4 7-4h1.2v4.9h-1.5c-4.2 0-6.7 2.5-6.7 7V36h-5V11Z")
            .toPath()
        val vPath = Path().apply {
            moveTo(138f, 11f)
            lineTo(143.5f, 11f)
            lineTo(150.5f, 29.5f)
            lineTo(157.5f, 11f)
            lineTo(163f, 11f)
            lineTo(153.2f, 36f)
            lineTo(147.8f, 36f)
            close()
        }
        listOf(kDiag, a1, nPath, a2, rPath, vPath)
    }

    Canvas(
        modifier = modifier
            .height(height)
            .width(height * aspect),
    ) {
        val s = minOf(size.width / 165f, size.height / 40f)
        withTransform({
            scale(scaleX = s, scaleY = s, pivot = Offset.Zero)
        }) {
            // k stem & i stem
            drawRoundRect(
                color = textTint,
                topLeft = Offset(0f, 3f),
                size = Size(5f, 33f),
                cornerRadius = CornerRadius(1f, 1f),
            )
            drawRoundRect(
                color = textTint,
                topLeft = Offset(128f, 11f),
                size = Size(5f, 25f),
                cornerRadius = CornerRadius(1f, 1f),
            )
            for (p in paths) {
                drawPath(path = p, color = textTint)
            }
            // Signature dot over 'i'
            drawCircle(
                color = dotTint,
                radius = 2.8f,
                center = Offset(130.5f, 5.5f),
            )
        }
    }
}

/**
 * Horizontal brand lockup combining [KanarivLogoMark] and [KanarivWordmark].
 */
@Composable
fun KanarivBrandLockup(
    modifier: Modifier = Modifier,
    markSize: Dp = 30.dp,
    wordmarkHeight: Dp = 22.dp,
    accentTint: Color = LocalKanarivTokens.current.accent,
    textTint: Color = LocalKanarivTokens.current.textPrimary,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier,
    ) {
        KanarivLogoMark(size = markSize, tint = accentTint)
        KanarivWordmark(height = wordmarkHeight, textTint = textTint, dotTint = accentTint)
    }
}
