package com.kanariv.shared.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.pressScale

/**
 * Spotify-inspired 56 dp floating frosted mini-player dock for Library and Queue views.
 * Isolates live progress bar ticks inside a dedicated sub-composable reading [PlaybackTelemetry]
 * so the surrounding screen never recomposes during playback.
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
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val playInteraction = remember { MutableInteractionSource() }

    GlassSurface(
        shape = tokens.dockShape,
        isDock = true,
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .clickable(onClick = onExpand)
            .pointerInput(onNext, onPrev) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, dragAmount -> dragAccum += dragAmount },
                    onDragEnd = {
                        when {
                            dragAccum < -90f -> onNext()
                            dragAccum > 90f -> onPrev()
                        }
                        dragAccum = 0f
                    },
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
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tokens.pillBackground),
                ) {
                    if (track?.artwork != null) {
                        Image(
                            bitmap = track.artwork,
                            contentDescription = track.album,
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

                Column(
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = track?.title ?: "Nothing playing",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (track != null) "${track.artist} · $queueName" else "Tap to open player",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                GlassIconPill(
                    modifier = Modifier
                        .size(40.dp)
                        .pressScale(playInteraction, pressedScale = 0.88f),
                ) {
                    IconButton(
                        onClick = onTogglePlayPause,
                        interactionSource = playInteraction,
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = tokens.textPrimary,
                        )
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
