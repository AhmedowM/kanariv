package com.kanariv.shared.ui.components

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.state.TrackItem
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
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val reducedMotion = motionMode != MotionMode.FULL
    val haptics = LocalHapticFeedback.current
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val playInteraction = remember { MutableInteractionSource() }

    val animatedShiftX by animateFloatAsState(
        targetValue = if (reducedMotion) 0f else (dragX * 0.28f).coerceIn(-34f, 34f),
        animationSpec = if (reducedMotion) MotionTokens.enterSpec(motionMode = motionMode) else MotionTokens.TactileSpring,
        label = "dockRubberBandX",
    )
    val animatedShiftY by animateFloatAsState(
        targetValue = if (reducedMotion) 0f else (dragY * 0.22f).coerceIn(-22f, 6f),
        animationSpec = if (reducedMotion) MotionTokens.enterSpec(motionMode = motionMode) else MotionTokens.TactileSpring,
        label = "dockRubberBandY",
    )

    GlassSurface(
        shape = tokens.dockShape,
        isDock = true,
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .graphicsLayer {
                translationX = animatedShiftX
                translationY = animatedShiftY
            }
            .clickable(onClick = onExpand)
            .pointerInput(onNext, onPrev, onExpand) {
                detectDragGestures(
                    onDragStart = { dragX = 0f; dragY = 0f },
                    onDrag = { _, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    },
                    onDragEnd = {
                        when {
                            dragY < -52f && abs(dragY) > abs(dragX) -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onExpand()
                            }
                            dragX < -80f && abs(dragX) > abs(dragY) -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onNext()
                            }
                            dragX > 80f && abs(dragX) > abs(dragY) -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onPrev()
                            }
                        }
                        dragX = 0f
                        dragY = 0f
                    },
                    onDragCancel = { dragX = 0f; dragY = 0f },
                )
            },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
            ) {
                AnimatedContent(
                    targetState = track?.id to track?.artwork,
                    transitionSpec = {
                        MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                    },
                    label = "dockArtSwap",
                ) { (_, artwork) ->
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
                                contentDescription = track?.album,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            SeededAmbientGradient(
                                seedKey = track?.album ?: "kanariv",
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
            .background(tokens.waveformInactive),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .background(tokens.accent),
        )
    }
}
