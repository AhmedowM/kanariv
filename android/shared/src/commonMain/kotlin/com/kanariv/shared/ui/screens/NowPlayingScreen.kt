package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.components.CavaVisualizer
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.components.SmartAudioVisualizer
import com.kanariv.shared.ui.components.ThemedDropdownItem
import com.kanariv.shared.ui.components.ThemedDropdownMenu
import com.kanariv.shared.ui.components.ThemedFloatingOverlay
import com.kanariv.shared.ui.components.WaveformSeekbar
import com.kanariv.shared.ui.state.AbRepeatState
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.RepeatMode
import com.kanariv.shared.ui.state.SleepTimerOption
import com.kanariv.shared.ui.state.SyncedLyricLine
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.pressScale
import kotlin.math.abs

/**
 * Callbacks emitted by [NowPlayingScreen].
 */
interface NowPlayingActions {
    fun onOpenDrawer()
    fun onOpenQueue()
    fun onOpenLibrary()
    fun onOpenEq()
    fun onInspectCurrentTrack()
    fun onTogglePlayPause()
    fun onRestartTrack() {}
    fun onStopPlayback() {}
    fun onSetVolume(levelPct: Float) {}
    fun onToggleMute() {}
    fun onNext()
    fun onPrev()
    fun onSeekFraction(fraction: Float)
    fun onSeekSeconds(seconds: Double)
    fun onSeekBy(deltaSeconds: Double) {}
    fun onToggleShuffle()
    fun onCycleRepeat()
    fun onToggleLyrics()
    fun onEditLyrics()
    fun onCycleSpeed()
    fun onAddBookmark()
    fun onToggleFavorite()
    fun onRateCurrentTrack(rating: Int) {}
    fun onRemoveCurrentFromQueue() {}
    fun onAddCurrentToPlaylist(playlistId: Long) {}
    fun onSelectSleepTimer(option: SleepTimerOption)
    fun onToggleAbCard()
    fun onSetAbPointA()
    fun onSetAbPointB()
    fun onClearAbPoints()
    fun onCoverGesture(action: com.kanariv.shared.ui.theme.CoverGestureAction, verticalDeltaSteps: Int = 0) {}
    fun onToggleCoverLayout()
}

/**
 * Panini 2–inspired Now Playing screen with:
 * - Tap cover to maximize / minimize between Card Cover and Full-Bleed hero cover
 * - Toggleable live 60 FPS Cava visualizer (Settings)
 * - Track-focused overflow menu (Lyrics, Tags/Info, Rating, Add to Playlist, Remove from Queue)
 * - Dedicated A-B Repeat pill button below the cover alongside Shuffle, EQ, Sleep, Repeat
 * - Floating squeeze-animated Sleep Timer overlay matching the active theme
 * - Bidirectional swipes (right -> Queue, left -> Library, top-down -> Floating Top Menu)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(
    state: KanarivUiState,
    actions: NowPlayingActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val app = tokens.appearance
    val reducedMotion = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val track = state.currentTrack
    val wantsFullBleed = app.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
    // Auto-minimize Full-Bleed cover back to Card when paused or no playback is active.
    val isFullBleed = wantsFullBleed && (!app.autoMinimizeOnPause || (state.isPlaying && track != null))
    val showVisualizer = isFullBleed && app.visualizerEnabled
    val showSecondaryVisualizer = isFullBleed && app.secondaryVisualizerStyle != SecondaryVisualizerStyle.OFF
    val isRoundCava = app.cavaStyle == CavaStyle.ROUND_BARS || app.cavaStyle == CavaStyle.ROUND_SMOOTH
    var menuExpanded by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    // Reusable AIMP-style cover gesture modifier (Swipe Left/Right, Swipe Up/Down system volume,
    // Tap to expand/minimize, Double-Tap, Long-Press).
    val coverGestureModifier = Modifier
        .pointerInput(
            app.coverGesturesEnabled,
            app.gestureDoubleTap,
            app.gestureLongPress,
            app.autoMinimizeOnPause,
            wantsFullBleed,
            state.isPlaying,
            state.showLyrics,
        ) {
            detectTapGestures(
                onTap = {
                    if (!state.showLyrics) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (wantsFullBleed && app.autoMinimizeOnPause && !state.isPlaying) {
                            actions.onTogglePlayPause()
                        } else {
                            actions.onToggleCoverLayout()
                        }
                    }
                },
                onDoubleTap = {
                    if (!state.showLyrics && app.coverGesturesEnabled && app.gestureDoubleTap != CoverGestureAction.NONE) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onCoverGesture(app.gestureDoubleTap)
                    }
                },
                onLongPress = {
                    if (!state.showLyrics && app.coverGesturesEnabled && app.gestureLongPress != CoverGestureAction.NONE) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        actions.onCoverGesture(app.gestureLongPress)
                    }
                },
            )
        }
        .then(
            if (app.coverGesturesEnabled && !state.showLyrics) {
                Modifier.pointerInput(
                    app.gestureSwipeLeft,
                    app.gestureSwipeRight,
                    app.gestureSwipeVertical,
                ) {
                    val horizontalThresholdPx = 68.dp.toPx()
                    val verticalStepPx = 28.dp.toPx()
                    var totalDx = 0f
                    var totalDy = 0f
                    var verticalStepAccum = 0f
                    var axis = 0 // 0=undecided, 1=horizontal, 2=vertical
                    detectDragGestures(
                        onDragStart = {
                            totalDx = 0f
                            totalDy = 0f
                            verticalStepAccum = 0f
                            axis = 0
                        },
                        onDrag = { change, dragAmount ->
                            totalDx += dragAmount.x
                            totalDy += dragAmount.y
                            if (axis == 0 && (abs(totalDx) > 16f || abs(totalDy) > 16f)) {
                                axis = if (abs(totalDx) >= abs(totalDy) * 1.15f) 1 else 2
                            }
                            if (axis == 1 && (app.gestureSwipeLeft != CoverGestureAction.NONE || app.gestureSwipeRight != CoverGestureAction.NONE)) {
                                change.consume()
                            } else if (axis == 2 && app.gestureSwipeVertical != CoverGestureAction.NONE) {
                                change.consume()
                                if (app.gestureSwipeVertical == CoverGestureAction.SYSTEM_VOLUME) {
                                    verticalStepAccum += dragAmount.y
                                    while (verticalStepAccum <= -verticalStepPx) {
                                        verticalStepAccum += verticalStepPx
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        actions.onCoverGesture(CoverGestureAction.SYSTEM_VOLUME, verticalDeltaSteps = +1)
                                    }
                                    while (verticalStepAccum >= verticalStepPx) {
                                        verticalStepAccum -= verticalStepPx
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        actions.onCoverGesture(CoverGestureAction.SYSTEM_VOLUME, verticalDeltaSteps = -1)
                                    }
                                }
                            }
                        },
                        onDragEnd = {
                            if (axis == 1 && abs(totalDx) >= horizontalThresholdPx) {
                                val action = if (totalDx < 0f) app.gestureSwipeLeft else app.gestureSwipeRight
                                if (action != CoverGestureAction.NONE) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    actions.onCoverGesture(action)
                                }
                            } else if (axis == 2 &&
                                app.gestureSwipeVertical != CoverGestureAction.SYSTEM_VOLUME &&
                                app.gestureSwipeVertical != CoverGestureAction.NONE &&
                                abs(totalDy) >= horizontalThresholdPx
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                actions.onCoverGesture(app.gestureSwipeVertical)
                            }
                            totalDx = 0f
                            totalDy = 0f
                            verticalStepAccum = 0f
                            axis = 0
                        },
                    )
                }
            } else {
                Modifier
            },
        )

    // Subtle Apple Music-style cover breathing scale: 1.0f playing vs 0.94f paused (GPU-only).
    val coverRestScale by animateFloatAsState(
        targetValue = if (state.isPlaying || reducedMotion || state.showLyrics) 1f else 0.94f,
        animationSpec = MotionTokens.GentleSpring,
        label = "coverRestScale",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(isFullBleed) {
                detectDragGestures(
                    onDragStart = {
                        dragX = 0f
                        dragY = 0f
                    },
                    onDrag = { _, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    },
                    onDragEnd = {
                        when {
                            // Swipe right -> Queue
                            dragX > 95f && abs(dragX) > abs(dragY) -> actions.onOpenQueue()
                            // Swipe left -> Library
                            dragX < -95f && abs(dragX) > abs(dragY) -> actions.onOpenLibrary()
                        }
                        dragX = 0f
                        dragY = 0f
                    },
                )
            },
    ) {
        // Maximized Full-Bleed hero cover behind status bar & top chrome + optional live Cava.
        AnimatedVisibility(
            visible = isFullBleed,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS, reducedMotion)) +
                if (reducedMotion) fadeIn() else scaleIn(MotionTokens.enterTween(MotionTokens.PAGE_MS), initialScale = 1.04f),
            exit = fadeOut(MotionTokens.exitTween(reducedMotion = reducedMotion)) +
                if (reducedMotion) fadeOut() else scaleOut(MotionTokens.exitTween(), targetScale = 1.02f),
            modifier = Modifier
                .fillMaxWidth()
                .height(470.dp)
                .align(Alignment.TopCenter),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Black,
                                    0.62f to Color.Black,
                                    0.88f to Color.Black.copy(alpha = 0.35f),
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    CoverArtCard(track = track)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = if (tokens.isDark) 0.78f else 0.56f),
                                    0.18f to Color.Black.copy(alpha = if (tokens.isDark) 0.52f else 0.32f),
                                    0.36f to Color.Black.copy(alpha = 0.12f),
                                    0.52f to Color.Transparent,
                                ),
                            ),
                    )
                }
                val useLiveTelemetry = !LocalInspectionMode.current
                if (showSecondaryVisualizer) {
                    SmartAudioVisualizer(
                        style = app.secondaryVisualizerStyle,
                        intensity = app.secondaryVisualizerIntensity,
                        liveFromTelemetry = useLiveTelemetry,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (showVisualizer) {
                    if (isRoundCava) {
                        CavaVisualizer(
                            bands = state.spectrumBands,
                            style = app.cavaStyle,
                            alpha = app.cavaAlpha,
                            liveFromTelemetry = useLiveTelemetry,
                            modifier = Modifier
                                .size(260.dp)
                                .align(Alignment.Center),
                        )
                    } else {
                        CavaVisualizer(
                            bands = state.spectrumBands,
                            style = app.cavaStyle,
                            alpha = app.cavaAlpha,
                            liveFromTelemetry = useLiveTelemetry,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(92.dp)
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 26.dp),
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar (extra-contrasted dock backing in Full-Bleed mode for high readability)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
            ) {
                GlassSurface(
                    shape = tokens.buttonShape,
                    isDock = isFullBleed,
                    modifier = Modifier.size(44.dp),
                ) {
                    IconButton(onClick = actions::onOpenDrawer) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Open menu", tint = tokens.textPrimary)
                    }
                }

                Spacer(Modifier.width(10.dp))

                GlassSurface(
                    shape = tokens.pillShape,
                    isDock = isFullBleed,
                    onClick = actions::onOpenQueue,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = state.activeQueueName,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val idx = state.queueTracks.indexOfFirst { it.id == track?.id }.takeIf { it >= 0 }?.plus(1)
                            ?: if (track != null) 1 else 0
                        val total = maxOf(
                            state.queueTracks.size,
                            state.queues.firstOrNull { it.id == state.activeQueueId }?.trackCount ?: 0,
                        )
                        Text(
                            text = if (total > 0) "$idx / $total · queue → · ← library" else "queue → · ← library",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                // Top-right track operations menu (themed, squeeze-animated, strictly track-scoped)
                Box {
                    GlassSurface(
                        shape = tokens.buttonShape,
                        isDock = isFullBleed,
                        modifier = Modifier.size(44.dp),
                    ) {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "Track options", tint = tokens.textPrimary)
                        }
                    }
                    ThemedDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        alignment = Alignment.TopEnd,
                    ) {
                        // Inline 1–5 star quick track rating
                        if (track != null && track.id != 0L) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                            ) {
                                for (star in 1..5) {
                                    val filled = star <= track.rating
                                    Icon(
                                        imageVector = if (filled) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                        contentDescription = "Rate $star",
                                        tint = if (filled) tokens.accent else tokens.textMuted,
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clickable {
                                                actions.onRateCurrentTrack(if (track.rating == star) 0 else star)
                                                menuExpanded = false
                                            }
                                            .padding(2.dp),
                                    )
                                }
                            }
                            HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                        }

                        ThemedDropdownItem(
                            text = if (state.showLyrics) "Hide Lyrics" else "Show Lyrics",
                            leadingIcon = Icons.Rounded.Lyrics,
                            selected = state.showLyrics,
                            onClick = { menuExpanded = false; actions.onToggleLyrics() },
                        )
                        ThemedDropdownItem(
                            text = "Edit Lyrics",
                            leadingIcon = Icons.Rounded.Edit,
                            onClick = { menuExpanded = false; actions.onEditLyrics() },
                        )
                        ThemedDropdownItem(
                            text = "Audio Info & Tags",
                            leadingIcon = Icons.Rounded.Info,
                            onClick = { menuExpanded = false; actions.onInspectCurrentTrack() },
                        )
                        ThemedDropdownItem(
                            text = "Restart Track",
                            leadingIcon = Icons.Rounded.Replay,
                            onClick = { menuExpanded = false; actions.onRestartTrack() },
                        )
                        ThemedDropdownItem(
                            text = "Stop Playback",
                            leadingIcon = Icons.Rounded.Stop,
                            onClick = { menuExpanded = false; actions.onStopPlayback() },
                        )

                        val userPlaylists = state.playlists.filterNot { it.name.equals("Favorites", ignoreCase = true) || it.isSmart }
                        if (userPlaylists.isNotEmpty() && track != null && track.id != 0L) {
                            HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                            userPlaylists.take(3).forEach { pl ->
                                ThemedDropdownItem(
                                    text = "Add to ${pl.name}",
                                    leadingIcon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    onClick = { menuExpanded = false; actions.onAddCurrentToPlaylist(pl.id) },
                                )
                            }
                        }

                        if (track != null && track.id != 0L) {
                            HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                            ThemedDropdownItem(
                                text = "Remove from Queue",
                                leadingIcon = Icons.Rounded.DeleteOutline,
                                onClick = { menuExpanded = false; actions.onRemoveCurrentFromQueue() },
                            )
                        }
                    }
                }
            }

            // Artwork / Synced Lyrics area: tap to maximize/minimize + AIMP cover gestures!
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 6.dp)
                    .then(if (isFullBleed && !state.showLyrics) coverGestureModifier else Modifier),
            ) {
                if (!isFullBleed || state.showLyrics) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 356.dp)
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .graphicsLayer {
                                scaleX = coverRestScale
                                scaleY = coverRestScale
                            }
                            .shadow(
                                if (tokens.isDark) 24.dp else 12.dp,
                                RoundedCornerShape(30.dp),
                                ambientColor = Color.Black.copy(alpha = 0.25f),
                            )
                            .clip(RoundedCornerShape(30.dp))
                            .background(tokens.elevatedSurface)
                            .border(BorderStroke(1.dp, tokens.pillBorder), RoundedCornerShape(30.dp))
                            .then(if (!state.showLyrics) coverGestureModifier else Modifier),
                    ) {
                        AnimatedContent(
                            targetState = Triple(state.showLyrics, track?.id, track?.artwork),
                            transitionSpec = {
                                (fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) +
                                    scaleIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion), initialScale = if (reducedMotion) 1f else 0.95f)) togetherWith
                                    (fadeOut(MotionTokens.exitTween(MotionTokens.EXIT_MS, reducedMotion)) +
                                        scaleOut(MotionTokens.exitTween(MotionTokens.EXIT_MS, reducedMotion), targetScale = if (reducedMotion) 1f else 0.97f))
                            },
                            label = "coverLyricsFlip",
                        ) { (showLyrics, _, _) ->
                            if (showLyrics) {
                                SyncedLyricsOverlayCard(
                                    lines = state.lyricsLines,
                                    fallbackPositionSec = state.positionSec,
                                    onSeekSeconds = actions::onSeekSeconds,
                                    onEditLyrics = actions::onEditLyrics,
                                    onCloseLyrics = actions::onToggleLyrics,
                                )
                            } else {
                                CoverArtCard(track = track)
                            }
                        }
                    }
                }
            }

            // Centered Metadata with smooth track-change crossfade
            AnimatedContent(
                targetState = Triple(track?.title, track?.artist, track?.album),
                transitionSpec = {
                    fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) togetherWith
                        fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion))
                },
                label = "trackMetaSwap",
            ) { (title, artist, album) ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = actions::onInspectCurrentTrack)
                        .padding(vertical = 6.dp),
                ) {
                    Text(
                        text = title ?: "No track loaded",
                        style = MaterialTheme.typography.headlineSmall,
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = artist ?: "Swipe left to browse library",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (!album.isNullOrBlank()) {
                        Text(
                            text = album,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textMuted.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 5-button Secondary Row below cover: Shuffle · EQ · A-B · Sleep · Repeat
            val abActive = state.abRepeat.visible || state.abRepeat.pointASec != null || state.abRepeat.pointBSec != null
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val shuffleIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (state.shuffle) tokens.accent else null,
                    modifier = Modifier.size(42.dp).pressScale(shuffleIx),
                ) {
                    IconButton(onClick = actions::onToggleShuffle, interactionSource = shuffleIx) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Toggle shuffle",
                            tint = if (state.shuffle) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                val eqIx = remember { MutableInteractionSource() }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (state.dsp.eqEnabled) tokens.accent else null,
                    modifier = Modifier
                        .height(42.dp)
                        .pressScale(eqIx, 0.94f)
                        .clickable(interactionSource = eqIx, indication = null, onClick = actions::onOpenEq),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(horizontal = 14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Open EQ and DSP",
                            tint = if (state.dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "EQ",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (state.dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                        )
                    }
                }

                val abIx = remember { MutableInteractionSource() }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (abActive) tokens.accent else null,
                    modifier = Modifier
                        .height(42.dp)
                        .pressScale(abIx, 0.94f)
                        .clickable(interactionSource = abIx, indication = null, onClick = actions::onToggleAbCard),
                ) {
                    Text(
                        text = "A-B",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (abActive) tokens.accent else tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = 13.dp),
                    )
                }

                val sleepIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (state.sleepTimer != SleepTimerOption.OFF) tokens.accent else null,
                    modifier = Modifier.size(42.dp).pressScale(sleepIx),
                ) {
                    IconButton(onClick = { showSleepSheet = true }, interactionSource = sleepIx) {
                        Icon(
                            imageVector = Icons.Rounded.NightlightRound,
                            contentDescription = "Sleep timer",
                            tint = if (state.sleepTimer != SleepTimerOption.OFF) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                val repeatIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (state.repeat != RepeatMode.OFF) tokens.accent else null,
                    modifier = Modifier.size(42.dp).pressScale(repeatIx),
                ) {
                    IconButton(onClick = actions::onCycleRepeat, interactionSource = repeatIx) {
                        Icon(
                            imageVector = if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = "Cycle repeat mode",
                            tint = if (state.repeat != RepeatMode.OFF) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Isolated live waveform seekbar + timestamps (ZERO recompositions to parent!)
            LiveProgressSection(
                peaks = state.waveformPeaks,
                fallbackPosSec = state.positionSec,
                fallbackDurSec = state.durationSec,
                speed = state.dsp.speed,
                onSeekFraction = actions::onSeekFraction,
                onCycleSpeed = actions::onCycleSpeed,
            )

            Spacer(Modifier.height(10.dp))

            // Symmetric 5-button transport row with 76 dp hero Play/Pause
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            ) {
                val bmIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(48.dp).pressScale(bmIx)) {
                    IconButton(onClick = actions::onAddBookmark, interactionSource = bmIx) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Add bookmark", tint = tokens.textPrimary)
                    }
                }

                val prevIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    modifier = Modifier
                        .size(50.dp)
                        .pressScale(prevIx)
                        .combinedClickable(
                            interactionSource = prevIx,
                            indication = null,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                actions.onPrev()
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                actions.onSeekBy(-app.holdSeekSeconds.toDouble())
                            },
                        ),
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous track (hold for -10s)", tint = tokens.textPrimary, modifier = Modifier.size(28.dp))
                }

                val playIx = remember { MutableInteractionSource() }
                Surface(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onTogglePlayPause()
                    },
                    interactionSource = playIx,
                    shape = tokens.playButtonShape,
                    color = tokens.accent,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(76.dp)
                        .pressScale(playIx, pressedScale = 0.90f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        AnimatedContent(
                            targetState = state.isPlaying,
                            transitionSpec = {
                                (fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                                    scaleIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion), initialScale = 0.78f)) togetherWith
                                    (fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                                        scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion), targetScale = 0.78f))
                            },
                            label = "playPauseMorph",
                        ) { playing ->
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (playing) "Pause" else "Play",
                                tint = tokens.onAccent,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }

                val nextIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    modifier = Modifier
                        .size(50.dp)
                        .pressScale(nextIx)
                        .combinedClickable(
                            interactionSource = nextIx,
                            indication = null,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                actions.onNext()
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                actions.onSeekBy(app.holdSeekSeconds.toDouble())
                            },
                        ),
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next track (hold for +10s)", tint = tokens.textPrimary, modifier = Modifier.size(28.dp))
                }

                val favIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (track?.isFavorite == true) tokens.accent else null,
                    modifier = Modifier.size(48.dp).pressScale(favIx),
                ) {
                    IconButton(onClick = actions::onToggleFavorite, interactionSource = favIx) {
                        Icon(
                            imageVector = if (track?.isFavorite == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Toggle favorite",
                            tint = if (track?.isFavorite == true) tokens.accent else tokens.textPrimary,
                        )
                    }
                }
            }
        }

        // Squeeze-animated floating A-B Repeat card
        AnimatedVisibility(
            visible = state.abRepeat.visible,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion), initialScale = 0.80f, transformOrigin = TransformOrigin(0.5f, 1f)),
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion), targetScale = 0.82f, transformOrigin = TransformOrigin(0.5f, 1f)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 178.dp),
        ) {
            AbRepeatCard(
                ab = state.abRepeat,
                onSetA = actions::onSetAbPointA,
                onSetB = actions::onSetAbPointB,
                onClear = actions::onClearAbPoints,
                onDismiss = actions::onToggleAbCard,
            )
        }

        // Floating squeeze-animated Sleep Timer overlay (matches Top Menu & Audio Info theme!)
        ThemedFloatingOverlay(
            visible = showSleepSheet,
            onDismiss = { showSleepSheet = false },
            anchor = Alignment.BottomCenter,
            maxWidthDp = 360,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(tokens.textMuted.copy(alpha = 0.45f)),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Sleep Timer",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = tokens.textPrimary,
                    )
                    GlassIconPill(modifier = Modifier.size(32.dp)) {
                        IconButton(onClick = { showSleepSheet = false }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close sleep timer", tint = tokens.textPrimary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SleepTimerOption.entries.take(3).forEach { opt ->
                        SleepChip(opt, state.sleepTimer == opt, Modifier.weight(1f)) {
                            actions.onSelectSleepTimer(opt)
                            showSleepSheet = false
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SleepTimerOption.entries.drop(3).forEach { opt ->
                        SleepChip(opt, state.sleepTimer == opt, Modifier.weight(1f)) {
                            actions.onSelectSleepTimer(opt)
                            showSleepSheet = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveProgressSection(
    peaks: List<Float>,
    fallbackPosSec: Double,
    fallbackDurSec: Double,
    speed: Float,
    onSeekFraction: (Float) -> Unit,
    onCycleSpeed: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val previewMode = LocalInspectionMode.current
    val livePos by PlaybackTelemetry.positionSec.collectAsState()
    val liveDur by PlaybackTelemetry.durationSec.collectAsState()

    val duration = if (!previewMode && liveDur > 0.0) liveDur else fallbackDurSec
    val position = if (!previewMode && (liveDur > 0.0 || livePos > 0.0)) livePos else fallbackPosSec
    var scrubFrac by remember { mutableStateOf<Float?>(null) }

    val shownPos = if (scrubFrac != null && duration > 0.0) scrubFrac!! * duration else position
    val progress = if (duration > 0.0) (shownPos / duration).toFloat().coerceIn(0f, 1f) else 0f
    val reducedMotion = LocalReducedMotion.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.fillMaxWidth()) {
            WaveformSeekbar(
                peaks = peaks,
                progress = progress,
                onSeek = onSeekFraction,
                onScrubPreview = { scrubFrac = it },
            )
            // Floating live scrub timestamp pill above the waveform while dragging
            androidx.compose.animation.AnimatedVisibility(
                visible = scrubFrac != null,
                enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), reducedMotion),
                exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), reducedMotion),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                GlassSurface(
                    shape = tokens.pillShape,
                    isDock = true,
                    prominentTint = tokens.accent,
                ) {
                    Text(
                        text = "${formatDuration(shownPos)} / ${formatDuration(duration)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = tokens.accent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = formatDuration(shownPos),
                style = MaterialTheme.typography.labelMedium,
                color = if (scrubFrac != null) tokens.accent else tokens.textMuted,
            )
            GlassSurface(
                shape = tokens.pillShape,
                onClick = onCycleSpeed,
            ) {
                Text(
                    text = "${formatDecimal(speed, 2)}x",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (speed != 1.0f) tokens.accent else tokens.textPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            Text(
                text = formatDuration(duration),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textMuted,
            )
        }
    }
}

@Composable
private fun CoverArtCard(track: TrackItem?) {
    val tokens = LocalKanarivTokens.current
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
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
                modifier = Modifier.size(56.dp),
            )
        }
    }
}

@Composable
private fun SyncedLyricsOverlayCard(
    lines: List<SyncedLyricLine>,
    fallbackPositionSec: Double,
    onSeekSeconds: (Double) -> Unit,
    onEditLyrics: () -> Unit,
    onCloseLyrics: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val previewMode = LocalInspectionMode.current
    val livePos by PlaybackTelemetry.positionSec.collectAsState()
    val posMs = ((if (previewMode) fallbackPositionSec else livePos) * 1000.0).toLong()

    val hasTimestamps = remember(lines) { lines.any { it.timeMs != null } }
    val activeIdx = remember(lines, posMs, hasTimestamps) {
        if (!hasTimestamps) {
            -1
        } else {
            lines.indexOfLast { it.timeMs != null && it.timeMs <= posMs + 150L }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0) {
            val target = (activeIdx - 2).coerceAtLeast(0)
            listState.animateScrollToItem(target)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.scrimBase.copy(alpha = 0.88f))
            .padding(16.dp),
    ) {
        if (lines.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Text("No lyrics available", style = MaterialTheme.typography.bodyMedium, color = tokens.textMuted)
                TextButton(onClick = onEditLyrics) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Lyrics")
                }
            }
        } else {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 28.dp),
            ) {
                itemsIndexed(lines) { index, line ->
                    val active = index == activeIdx
                    Text(
                        text = line.text,
                        style = if (active) {
                            MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        } else {
                            MaterialTheme.typography.bodyMedium
                        },
                        color = if (active) tokens.accent else tokens.textMuted.copy(alpha = if (hasTimestamps && index < activeIdx) 0.58f else 0.90f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .then(
                                if (line.timeMs != null) {
                                    Modifier.clickable { onSeekSeconds(line.timeMs / 1000.0) }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(vertical = 2.dp, horizontal = 6.dp),
                    )
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            IconButton(onClick = onEditLyrics, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Edit, contentDescription = "Edit lyrics", tint = tokens.textMuted, modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onCloseLyrics, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Hide lyrics", tint = tokens.textMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun AbRepeatCard(
    ab: AbRepeatState,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = tokens.dockShape, isDock = true, modifier = modifier.width(240.dp)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("A-B Repeat", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary)
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close A-B repeat", tint = tokens.textMuted, modifier = Modifier.size(16.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (ab.pointASec != null) tokens.accent else null,
                    onClick = onSetA,
                    modifier = Modifier.weight(1f).height(38.dp),
                ) {
                    Text(
                        text = "A: ${ab.pointASec?.let(::formatDuration) ?: "Set"}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (ab.pointASec != null) tokens.accent else tokens.textPrimary,
                    )
                }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (ab.pointBSec != null) tokens.accent else null,
                    onClick = onSetB,
                    modifier = Modifier.weight(1f).height(38.dp),
                ) {
                    Text(
                        text = "B: ${ab.pointBSec?.let(::formatDuration) ?: "Set"}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (ab.pointBSec != null) tokens.accent else tokens.textPrimary,
                    )
                }
            }
            if (ab.pointASec != null || ab.pointBSec != null) {
                GlassSurface(
                    shape = tokens.pillShape,
                    onClick = onClear,
                    modifier = Modifier.fillMaxWidth().height(34.dp),
                ) {
                    Text("Clear A-B", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                }
            }
        }
    }
}

@Composable
private fun SleepChip(
    option: SleepTimerOption,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        prominentTint = if (selected) tokens.accent else null,
        onClick = onClick,
        modifier = modifier.height(42.dp),
    ) {
        Text(
            text = option.label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) tokens.accent else tokens.textPrimary,
            textAlign = TextAlign.Center,
        )
    }
}
