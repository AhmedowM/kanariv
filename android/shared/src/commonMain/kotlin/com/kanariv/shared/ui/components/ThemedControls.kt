package com.kanariv.shared.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.ShapeStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Theme-matched custom switch adapting to the active [GlassStyle]
 * (`LIQUID_GLASS`, `FROSTED_GLASS`, `LIQUID_METAL`, `MATERIAL`), [ShapeStyle],
 * and [MotionMode] (`FULL`, `REDUCED`, `OFF`).
 */
@Composable
fun KanarivSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val haptics = LocalHapticFeedback.current
    val style = tokens.appearance.glassStyle
    val useGlass = tokens.useGlass

    val trackShape = when (tokens.appearance.shapeStyle) {
        ShapeStyle.CIRCLE -> CircleShape
        ShapeStyle.SQUIRCLE -> RoundedCornerShape(12.dp)
        ShapeStyle.ROUNDED -> RoundedCornerShape(8.dp)
    }
    val thumbShape = when (tokens.appearance.shapeStyle) {
        ShapeStyle.CIRCLE -> CircleShape
        ShapeStyle.SQUIRCLE -> RoundedCornerShape(9.dp)
        ShapeStyle.ROUNDED -> RoundedCornerShape(6.dp)
    }

    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 3.dp,
        animationSpec = when (motionMode) {
            MotionMode.OFF -> snap()
            MotionMode.REDUCED -> MotionTokens.enterTween(MotionTokens.REDUCED_ENTER_MS)
            MotionMode.FULL -> spring(dampingRatio = 0.72f, stiffness = 520f)
        },
        label = "kanarivSwitchOffset",
    )

    val trackFillTarget = when {
        checked && style == GlassStyle.LIQUID_GLASS && useGlass ->
            tokens.accent.copy(alpha = if (tokens.isDark) 0.42f else 0.34f)
        checked && style == GlassStyle.LIQUID_METAL && useGlass ->
            tokens.accent.copy(alpha = if (tokens.isDark) 0.56f else 0.44f)
        checked && style == GlassStyle.FROSTED_GLASS && useGlass ->
            tokens.accent.copy(alpha = if (tokens.isDark) 0.52f else 0.42f)
        checked -> tokens.accent
        style == GlassStyle.LIQUID_GLASS && useGlass ->
            if (tokens.isDark) Color(0x26FFFFFF) else Color(0x52FFFFFF)
        style == GlassStyle.LIQUID_METAL && useGlass ->
            if (tokens.isDark) Color(0x34FFFFFF) else Color(0xB8E6ECF5)
        style == GlassStyle.FROSTED_GLASS && useGlass ->
            if (tokens.isDark) Color(0x2EFFFFFF) else Color(0xAAECEFF4)
        else -> if (tokens.isDark) Color(0xFF343842) else Color(0xFFD6DBE3)
    }
    val trackFill by animateColorAsState(
        targetValue = trackFillTarget,
        animationSpec = MotionTokens.enterSpec(MotionTokens.FAST_MS, motionMode),
        label = "kanarivSwitchTrack",
    )

    val trackBorder = when {
        style == GlassStyle.LIQUID_GLASS && useGlass -> BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    (if (checked) tokens.accent else Color.White).copy(alpha = if (tokens.isDark) 0.65f else 0.90f),
                    Color.White.copy(alpha = if (tokens.isDark) 0.14f else 0.30f),
                    (if (checked) tokens.accent else Color.White).copy(alpha = if (tokens.isDark) 0.38f else 0.58f),
                ),
            ),
        )
        style == GlassStyle.LIQUID_METAL && useGlass -> BorderStroke(
            width = 1.1.dp,
            brush = Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = if (tokens.isDark) 0.58f else 0.88f),
                    (if (checked) tokens.accent else tokens.pillBorder).copy(alpha = 0.50f),
                ),
            ),
        )
        style == GlassStyle.FROSTED_GLASS && useGlass -> BorderStroke(
            width = 1.dp,
            color = if (checked) tokens.accent.copy(alpha = 0.52f) else tokens.pillBorder,
        )
        else -> BorderStroke(
            width = 1.dp,
            color = if (checked) tokens.accent else tokens.pillBorder,
        )
    }

    val thumbColor = when {
        style == GlassStyle.MATERIAL || !useGlass ->
            if (checked) tokens.onAccent else if (tokens.isDark) Color(0xFFE2E5EC) else Color.White
        checked -> if (tokens.isDark) Color(0xFFF6FFFD) else Color.White
        else -> if (tokens.isDark) Color(0xD8F1F4F9) else Color.White
    }

    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .width(48.dp)
            .height(28.dp)
            .semantics {
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
            }
            .alpha(if (enabled) 1f else 0.45f)
            .clip(trackShape)
            .background(trackFill)
            .border(trackBorder, trackShape)
            .clickable(
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = null,
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            },
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .size(22.dp)
                .shadow(
                    elevation = if (style == GlassStyle.MATERIAL) 2.dp else 4.dp,
                    shape = thumbShape,
                    ambientColor = Color.Black.copy(alpha = 0.30f),
                    spotColor = Color.Black.copy(alpha = 0.30f),
                )
                .clip(thumbShape)
                .background(
                    if (style == GlassStyle.LIQUID_METAL && useGlass) {
                        Brush.verticalGradient(
                            listOf(
                                thumbColor,
                                thumbColor.copy(alpha = 0.82f),
                            ),
                        )
                    } else {
                        Brush.verticalGradient(listOf(thumbColor, thumbColor))
                    },
                )
                .border(
                    width = if (style == GlassStyle.LIQUID_GLASS && useGlass) 1.dp else 0.5.dp,
                    color = if (checked) tokens.accent.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.45f),
                    shape = thumbShape,
                ),
        )
    }
}

/**
 * Theme-matched custom slider with:
 * - Cohesive styling for `LIQUID_GLASS`, `FROSTED_GLASS`, `LIQUID_METAL`, and `MATERIAL`
 * - Smooth tap & horizontal drag scrubbing
 * - Optional hold-to-default (long-press on track resets to [defaultValue] with haptic pulse)
 */
@Composable
fun KanarivSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    defaultValue: Float? = null,
    step: Float = 0f,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val haptics = LocalHapticFeedback.current
    val style = tokens.appearance.glassStyle
    val useGlass = tokens.useGlass

    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    val latestRange by rememberUpdatedState(valueRange)
    val latestDefault by rememberUpdatedState(defaultValue)
    val latestStep by rememberUpdatedState(step)

    var dragging by remember { mutableStateOf(false) }

    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val activeThumbScale by animateFloatAsState(
        targetValue = if (dragging && motionMode == MotionMode.FULL) 1.18f else 1f,
        animationSpec = if (motionMode == MotionMode.FULL) MotionTokens.TactileSpring else snap(),
        label = "kanarivSliderThumbScale",
    )

    fun quantize(raw: Float): Float {
        val clamped = raw.coerceIn(latestRange.start, latestRange.endInclusive)
        val s = latestStep
        return if (s > 0f) {
            val steps = ((clamped - latestRange.start) / s).roundToInt()
            (latestRange.start + steps * s).coerceIn(latestRange.start, latestRange.endInclusive)
        } else {
            clamped
        }
    }

    val accent = tokens.accent
    val trackInactive = when {
        style == GlassStyle.LIQUID_GLASS && useGlass ->
            if (tokens.isDark) Color(0x28FFFFFF) else Color(0x54FFFFFF)
        style == GlassStyle.LIQUID_METAL && useGlass ->
            if (tokens.isDark) Color(0x30FFFFFF) else Color(0x96D6DFEC)
        style == GlassStyle.FROSTED_GLASS && useGlass ->
            if (tokens.isDark) Color(0x2AFFFFFF) else Color(0x9CE2E7EE)
        else -> if (tokens.isDark) Color(0xFF353944) else Color(0xFFD5DAE2)
    }
    val rimColor = when {
        style == GlassStyle.LIQUID_GLASS && useGlass -> Color.White.copy(alpha = if (tokens.isDark) 0.45f else 0.86f)
        style == GlassStyle.LIQUID_METAL && useGlass -> Color.White.copy(alpha = if (tokens.isDark) 0.36f else 0.72f)
        style == GlassStyle.FROSTED_GLASS && useGlass -> tokens.pillBorder
        else -> Color.Transparent
    }
    val thumbCore = when {
        style == GlassStyle.MATERIAL || !useGlass -> accent
        tokens.isDark -> Color(0xFFF4FFFD)
        else -> Color.White
    }
    val isSquircle = tokens.appearance.shapeStyle != ShapeStyle.CIRCLE

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(valueRange), valueRange)
                setProgress { target ->
                    val q = quantize(target)
                    latestOnChange(q)
                    latestOnFinished?.invoke()
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset ->
                        val pad = 12.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        val f = ((offset.x - pad) / usable).coerceIn(0f, 1f)
                        val v = quantize(latestRange.start + f * (latestRange.endInclusive - latestRange.start))
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnChange(v)
                        latestOnFinished?.invoke()
                    },
                    onLongPress = {
                        if (dragging) return@detectTapGestures
                        val def = latestDefault
                        if (def != null) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestOnChange(def.coerceIn(latestRange.start, latestRange.endInclusive))
                            latestOnFinished?.invoke()
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        val pad = 12.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        val f = ((offset.x - pad) / usable).coerceIn(0f, 1f)
                        val v = quantize(latestRange.start + f * (latestRange.endInclusive - latestRange.start))
                        latestOnChange(v)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val pad = 12.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        val f = ((change.position.x - pad) / usable).coerceIn(0f, 1f)
                        val v = quantize(latestRange.start + f * (latestRange.endInclusive - latestRange.start))
                        latestOnChange(v)
                    },
                    onDragEnd = {
                        dragging = false
                        latestOnFinished?.invoke()
                    },
                    onDragCancel = {
                        dragging = false
                        latestOnFinished?.invoke()
                    },
                )
            },
    ) {
        val pad = 12.dp.toPx()
        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
        val centerY = size.height / 2f
        val trackH = if (style == GlassStyle.LIQUID_GLASS && useGlass) 8.dp.toPx() else 6.dp.toPx()
        val trackR = CornerRadius(trackH / 2f, trackH / 2f)
        val thumbX = pad + fraction * usable

        // Inactive track
        drawRoundRect(
            color = trackInactive,
            topLeft = Offset(pad, centerY - trackH / 2f),
            size = Size(usable, trackH),
            cornerRadius = trackR,
        )

        // Subtle glass rim on inactive track
        if (rimColor != Color.Transparent) {
            drawRoundRect(
                color = rimColor.copy(alpha = rimColor.alpha * 0.45f),
                topLeft = Offset(pad, centerY - trackH / 2f),
                size = Size(usable, trackH),
                cornerRadius = trackR,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 0.85.dp.toPx()),
            )
        }

        // Default notch indicator when defaultValue is provided
        if (defaultValue != null) {
            val defFrac = ((defaultValue - valueRange.start) / span).coerceIn(0f, 1f)
            val defX = pad + defFrac * usable
            drawCircle(
                color = tokens.textMuted.copy(alpha = 0.55f),
                radius = 2.dp.toPx(),
                center = Offset(defX, centerY + trackH * 0.95f),
            )
        }

        // Active filled track
        val activeW = (thumbX - pad).coerceAtLeast(0f)
        if (activeW > 0.5f) {
            val fillBrush = when {
                style == GlassStyle.LIQUID_GLASS && useGlass -> Brush.horizontalGradient(
                    listOf(accent.copy(alpha = 0.62f), accent.copy(alpha = 0.92f)),
                    startX = pad,
                    endX = thumbX,
                )
                style == GlassStyle.LIQUID_METAL && useGlass -> Brush.verticalGradient(
                    listOf(accent.copy(alpha = 0.95f), accent.copy(alpha = 0.65f)),
                    startY = centerY - trackH / 2f,
                    endY = centerY + trackH / 2f,
                )
                else -> Brush.horizontalGradient(listOf(accent, accent))
            }
            drawRoundRect(
                brush = fillBrush,
                topLeft = Offset(pad, centerY - trackH / 2f),
                size = Size(activeW, trackH),
                cornerRadius = trackR,
            )
        }

        // Tactile thumb
        val thumbR = 9.dp.toPx() * activeThumbScale
        if (dragging) {
            drawCircle(
                color = accent.copy(alpha = 0.22f),
                radius = thumbR * 1.55f,
                center = Offset(thumbX, centerY),
            )
        }
        if (isSquircle) {
            val s = thumbR * 1.9f
            val corner = if (tokens.appearance.shapeStyle == ShapeStyle.SQUIRCLE) s * 0.34f else s * 0.22f
            drawRoundRect(
                color = thumbCore,
                topLeft = Offset(thumbX - s / 2f, centerY - s / 2f),
                size = Size(s, s),
                cornerRadius = CornerRadius(corner, corner),
            )
            drawRoundRect(
                color = accent.copy(alpha = 0.65f),
                topLeft = Offset(thumbX - s / 2f, centerY - s / 2f),
                size = Size(s, s),
                cornerRadius = CornerRadius(corner, corner),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.4.dp.toPx()),
            )
        } else {
            drawCircle(
                color = Color.Black.copy(alpha = 0.22f),
                radius = thumbR,
                center = Offset(thumbX, centerY + 1.dp.toPx()),
            )
            drawCircle(
                color = thumbCore,
                radius = thumbR,
                center = Offset(thumbX, centerY),
            )
            drawCircle(
                color = accent.copy(alpha = if (style == GlassStyle.MATERIAL) 0.25f else 0.72f),
                radius = thumbR,
                center = Offset(thumbX, centerY),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6.dp.toPx()),
            )
        }
    }
}

/**
 * Full-featured precision slider row with:
 * - Label + hold-to-default value pill (shows subtle reset affordance when non-default)
 * - Compact `-` and `+` step buttons flanking [KanarivSlider] so exact values are effortless
 * - Hold-to-default on both the slider track and the value pill
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KanarivSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    defaultValue: Float? = null,
    onValueChange: (Float) -> Unit,
    onFinished: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val haptics = LocalHapticFeedback.current
    val isNonDefault = defaultValue != null && abs(value - defaultValue) > (step.coerceAtLeast(0.001f) * 0.45f)

    fun stepBy(delta: Float) {
        val raw = value + delta
        val snapped = if (step > 0f) {
            val steps = ((raw - range.start) / step).roundToInt()
            range.start + steps * step
        } else {
            raw
        }
        val next = snapped.coerceIn(range.start, range.endInclusive)
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onValueChange(next)
        onFinished?.invoke()
    }

    fun resetDefault() {
        val def = defaultValue ?: return
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        onValueChange(def.coerceIn(range.start, range.endInclusive))
        onFinished?.invoke()
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (isNonDefault) "$valueText · hold" else valueText,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isNonDefault) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = tokens.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .combinedClickable(
                        enabled = defaultValue != null,
                        onClick = {},
                        onLongClick = ::resetDefault,
                    )
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            GlassSurface(
                shape = tokens.buttonShape,
                onClick = { stepBy(-step) },
                modifier = Modifier
                    .size(28.dp)
                    .semantics { contentDescription = "Decrease $label" },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = null,
                    tint = tokens.textPrimary,
                    modifier = Modifier.size(15.dp),
                )
            }
            KanarivSlider(
                value = value,
                onValueChange = onValueChange,
                onValueChangeFinished = onFinished,
                valueRange = range,
                defaultValue = defaultValue,
                step = step,
                modifier = Modifier.weight(1f),
            )
            GlassSurface(
                shape = tokens.buttonShape,
                onClick = { stepBy(step) },
                modifier = Modifier
                    .size(28.dp)
                    .semantics { contentDescription = "Increase $label" },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = tokens.textPrimary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}
