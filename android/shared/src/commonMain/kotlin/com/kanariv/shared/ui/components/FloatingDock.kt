package com.kanariv.shared.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.pressScale
import kotlin.math.abs

/**
 * Floating mini-player dock for Library and Queue views with:
 * - Rubber-band horizontal swipe left/right to skip Next/Previous track
 * - Swipe UP gesture (in addition to tap) to expand smoothly into Now Playing
 * - Animated track crossfade & Play/Pause icon morph
 * - Isolated live progress bar reading [PlaybackTelemetry] (0 parent recompositions)
 */
@Composable
fun FloatingMiniPlayerDock(
    track: TrackItem?,
    queueName: String,
    isPlaying: Boolean,
    fallbackProgress: Float,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onExpand: () -> Unit,
    previewActive: Boolean = false,
    previewTitle: String? = null,
    onSeekPreview: (Double) -> Unit = {},
    onStopPreview: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val reducedMotion = motionMode != MotionMode.FULL
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val expandSwipePx = with(density) { 26.dp.toPx() }
    val skipSwipePx = with(density) { 38.dp.toPx() }
    val maxShiftXPx = with(density) { 14.dp.toPx() }
    val minShiftYPx = with(density) { -9.dp.toPx() }
    val maxShiftYPx = with(density) { 3.dp.toPx() }
    val latestOnNext by rememberUpdatedState(onNext)
    val latestOnPrev by rememberUpdatedState(onPrev)
    val latestOnExpand by rememberUpdatedState(onExpand)
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val playInteraction = remember { MutableInteractionSource() }

    LaunchedEffect(previewActive) {
        if (previewActive) {
            dragX = 0f
            dragY = 0f
        }
    }

    val animatedShiftX by animateFloatAsState(
        targetValue = if (reducedMotion || previewActive) 0f else (dragX * 0.28f).coerceIn(-maxShiftXPx, maxShiftXPx),
        animationSpec = if (reducedMotion) MotionTokens.enterSpec(motionMode = motionMode) else MotionTokens.TactileSpring,
        label = "dockRubberBandX",
    )
    val animatedShiftY by animateFloatAsState(
        targetValue = if (reducedMotion || previewActive) 0f else (dragY * 0.22f).coerceIn(minShiftYPx, maxShiftYPx),
        animationSpec = if (reducedMotion) MotionTokens.enterSpec(motionMode = motionMode) else MotionTokens.TactileSpring,
        label = "dockRubberBandY",
    )

    GlassSurface(
        shape = if (previewActive) tokens.cardShape else tokens.dockShape,
        isDock = true,
        prominentTint = if (previewActive) tokens.accent else null,
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = MotionTokens.enterSpec(MotionTokens.BASE_MS, motionMode))
            .graphicsLayer {
                translationX = animatedShiftX
                translationY = animatedShiftY
            }
            .then(
                if (previewActive) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                } else {
                    Modifier
                        .height(58.dp)
                        .clickable(onClick = onExpand)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { dragX = 0f; dragY = 0f },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragX += dragAmount.x
                                    dragY += dragAmount.y
                                },
                                onDragEnd = {
                                    when {
                                        dragY < -expandSwipePx && abs(dragY) > abs(dragX) -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            latestOnExpand()
                                        }
                                        dragX < -skipSwipePx && abs(dragX) > abs(dragY) -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            latestOnNext()
                                        }
                                        dragX > skipSwipePx && abs(dragX) > abs(dragY) -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            latestOnPrev()
                                        }
                                    }
                                    dragX = 0f
                                    dragY = 0f
                                },
                                onDragCancel = { dragX = 0f; dragY = 0f },
                            )
                        }
                },
            ),
    ) {
        AnimatedContent(
            targetState = previewActive,
            transitionSpec = {
                MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
            },
            label = "dockPreviewMorph",
        ) { inPreview ->
            if (inPreview) {
                PreviewDockContent(
                    title = previewTitle.orEmpty(),
                    onSeek = onSeekPreview,
                    onStop = onStopPreview,
                )
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp),
                    ) {
                        AnimatedContent(
                            targetState = Triple(track?.id, track?.path, track?.album to track?.artwork),
                            transitionSpec = {
                                MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                            },
                            label = "dockArtSwap",
                        ) { (_, _, albumAndArt) ->
                            val (album, artwork) = albumAndArt
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(tokens.pillBackground),
                            ) {
                                if (artwork != null) {
                                    Image(
                                        bitmap = artwork,
                                        contentDescription = album,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    SeededAmbientGradient(
                                        seedKey = album ?: "kanariv",
                                        isDark = tokens.isDark,
                                        subtle = false,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        tint = tokens.textPrimary.copy(alpha = 0.85f),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        AnimatedContent(
                            targetState = Triple(track?.title, track?.artist, queueName),
                            transitionSpec = {
                                MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                            },
                            label = "dockMetaSwap",
                            modifier = Modifier.weight(1f),
                        ) { (title, artist, qName) ->
                            Column(verticalArrangement = Arrangement.Center) {
                                Text(
                                    text = title ?: "Nothing playing",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (title != null) "${artist.orEmpty()} · $qName" else "Tap or swipe up to open player",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        GlassIconPill(
                            modifier = Modifier
                                .size(40.dp)
                                .pressScale(playInteraction, pressedScale = 0.88f),
                        ) {
                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTogglePlayPause()
                                },
                                interactionSource = playInteraction,
                            ) {
                                AnimatedContent(
                                    targetState = isPlaying,
                                    transitionSpec = {
                                        if (motionMode == MotionMode.FULL) {
                                            (fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS)) +
                                                scaleIn(MotionTokens.enterTween(MotionTokens.FAST_MS), initialScale = 0.78f)) togetherWith
                                                (fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS)) +
                                                    scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS), targetScale = 0.78f))
                                        } else {
                                            MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                                        }
                                    },
                                    label = "dockPlayPauseMorph",
                                ) { playing ->
                                    Icon(
                                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (playing) "Pause" else "Play",
                                        tint = tokens.textPrimary,
                                    )
                                }
                            }
                        }
                    }

                    DockProgressBar(
                        fallbackProgress = fallbackProgress,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewDockContent(
    title: String,
    onSeek: (Double) -> Unit,
    onStop: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val pos by PlaybackTelemetry.previewPositionSec.collectAsState()
    val dur by PlaybackTelemetry.previewDurationSec.collectAsState()
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    val displayPos = if (scrubbing) scrubValue.toDouble() else pos

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tokens.accent.copy(alpha = 0.18f)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayCircle,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title.ifBlank { "Audio preview" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (dur > 0.0) {
                        "Preview · ${formatDuration(displayPos)} / ${formatDuration(dur)} · Queue paused"
                    } else {
                        "Previewing · Tap outside to resume queue"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            GlassIconPill(modifier = Modifier.size(38.dp), prominentTint = tokens.accent) {
                IconButton(onClick = onStop) {
                    Icon(
                        imageVector = Icons.Rounded.StopCircle,
                        contentDescription = "Stop preview",
                        tint = tokens.accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        if (dur > 0.5) {
            KanarivSlider(
                value = displayPos.toFloat().coerceIn(0f, dur.toFloat()),
                onValueChange = { v ->
                    scrubbing = true
                    scrubValue = v
                },
                onValueChangeFinished = {
                    scrubbing = false
                    onSeek(scrubValue.toDouble())
                },
                valueRange = 0f..dur.toFloat(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DockProgressBar(
    fallbackProgress: Float,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val progress = if (LocalInspectionMode.current) {
        fallbackProgress
    } else {
        val pos by PlaybackTelemetry.positionSec.collectAsState()
        val dur by PlaybackTelemetry.durationSec.collectAsState()
        if (dur > 0.0) (pos / dur).toFloat().coerceIn(0f, 1f) else fallbackProgress
    }

    Box(
        modifier = modifier
            .height(2.dp)
            .clip(CircleShape)
            .drawBehind {
                drawRect(color = tokens.waveformInactive)
                val p = progress.coerceIn(0f, 1f)
                if (p > 0f) {
                    drawRect(
                        color = tokens.accent,
                        size = Size(size.width * p, size.height),
                    )
                }
            },
    )
}
