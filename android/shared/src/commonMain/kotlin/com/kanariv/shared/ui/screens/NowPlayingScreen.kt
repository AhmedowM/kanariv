package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.kanariv.shared.data.PlatformArtwork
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
import com.kanariv.shared.ui.theme.CoverTransitionStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.TrackTransitionStyle
import com.kanariv.shared.ui.theme.pressScale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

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
    val motionMode = LocalMotionMode.current
    val reducedMotion = motionMode != MotionMode.FULL
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val track = state.currentTrack
    val wantsFullBleed = app.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
    // Auto-minimize Full-Bleed cover back to Card when paused or no playback is active.
    val isFullBleed = wantsFullBleed && (!app.autoMinimizeOnPause || (state.isPlaying && track != null))
    val effectiveFullBleed = isFullBleed
    val showVisualizer = effectiveFullBleed && !state.showLyrics && app.visualizerEnabled && motionMode != MotionMode.OFF
    val showSecondaryVisualizer = effectiveFullBleed && !state.showLyrics &&
        app.secondaryVisualizerStyle != SecondaryVisualizerStyle.OFF &&
        motionMode == MotionMode.FULL
    var menuExpanded by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var showLiveAnalysis by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    // Direction-aware track transition tracking (+1 forward / -1 backward)
    var trackNavDir by remember { mutableIntStateOf(1) }
    var lastQueueIndex by remember { mutableIntStateOf(-1) }
    val currentQueueIndex = remember(state.queueTracks, track?.id) {
        state.queueTracks.indexOfFirst { it.id == track?.id }
    }
    LaunchedEffect(currentQueueIndex) {
        if (currentQueueIndex >= 0 && lastQueueIndex >= 0 && currentQueueIndex != lastQueueIndex) {
            trackNavDir = if (currentQueueIndex > lastQueueIndex) 1 else -1
        }
        if (currentQueueIndex >= 0) lastQueueIndex = currentQueueIndex
    }

    // Pre-blurred artwork cache for Blur Curtain, Blur Through & Maximized Lyrics frosted overlay
    var preBlurredCover by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(track?.id, track?.artwork, app.coverTransitionStyle, app.trackTransitionStyle, motionMode, isFullBleed, state.showLyrics) {
        val needsBlur = (isFullBleed && state.showLyrics) || (motionMode == MotionMode.FULL && (
            app.coverTransitionStyle == CoverTransitionStyle.BLUR_CURTAIN ||
                app.trackTransitionStyle == TrackTransitionStyle.BLUR_THROUGH
            ))
        if (needsBlur && track?.artwork != null) {
            preBlurredCover = PlatformArtwork.getBlurredBackdrop(
                key = "cover_veil:${track.id}:${track.album}",
                source = track.artwork,
                radiusDp = 18f,
            )
        } else if (!needsBlur) {
            preBlurredCover = null
        }
    }

    // Track-change secondary effect pulses (read strictly in graphicsLayer/Canvas Draw phase!)
    val vinylPeekProgress = remember { Animatable(0f) }
    val blurThroughProgress = remember { Animatable(0f) }
    var lastAnimatedTrackId by remember { mutableStateOf(track?.id) }
    LaunchedEffect(track?.id, motionMode, app.trackTransitionStyle) {
        val id = track?.id
        if (id != null && lastAnimatedTrackId != null && id != lastAnimatedTrackId && motionMode == MotionMode.FULL) {
            when (app.trackTransitionStyle) {
                TrackTransitionStyle.SLEEVE_SLIDE -> {
                    vinylPeekProgress.snapTo(0f)
                    vinylPeekProgress.animateTo(1f, tween(440, easing = MotionTokens.ExpressiveEasing))
                    vinylPeekProgress.snapTo(0f)
                }

                TrackTransitionStyle.BLUR_THROUGH -> {
                    blurThroughProgress.snapTo(0f)
                    blurThroughProgress.animateTo(1f, tween(380, easing = MotionTokens.ExpressiveEasing))
                    blurThroughProgress.snapTo(0f)
                }

                else -> Unit
            }
        }
        lastAnimatedTrackId = id
    }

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
                                    if (action == CoverGestureAction.NEXT_TRACK) trackNavDir = 1
                                    else if (action == CoverGestureAction.PREV_TRACK) trackNavDir = -1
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

    var rootTopLeft by remember { mutableStateOf(Offset.Zero) }
    var cardSlotBounds by remember { mutableStateOf<Rect?>(null) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val tl = coords.boundsInRoot().topLeft
                if (tl != rootTopLeft) rootTopLeft = tl
            }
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
        val fullW = maxWidth
        val fullHeroH = minOf(470.dp, maxHeight * 0.54f)
        val fallbackCardSize = minOf(maxWidth - 40.dp, 356.dp, (maxHeight - 430.dp).coerceAtLeast(200.dp))
        val fallbackCardLeft = (fullW - fallbackCardSize) / 2f
        val fallbackCardTop = 108.dp

        val cardX = cardSlotBounds?.let { with(density) { (it.left - rootTopLeft.x).toDp() } } ?: fallbackCardLeft
        val cardY = cardSlotBounds?.let { with(density) { (it.top - rootTopLeft.y).toDp() } } ?: fallbackCardTop
        val cardSizeDp = cardSlotBounds?.let { with(density) { minOf(it.width, it.height).toDp() } }?.takeIf { it > 40.dp }
            ?: fallbackCardSize

        // Isolated MorphingCoverLayer: stays visible behind maximized lyrics (and whenever lyrics are off).
        // When minimized (card mode) and lyrics are shown, lyrics cleanly replace the cover card slot.
        if (!state.showLyrics || isFullBleed) {
            MorphingCoverLayer(
                track = track,
                spectrumBands = state.spectrumBands,
                isPlaying = state.isPlaying,
                effectiveFullBleed = effectiveFullBleed,
                showVisualizer = showVisualizer,
                showSecondaryVisualizer = showSecondaryVisualizer,
                trackNavDir = trackNavDir,
                preBlurredCover = preBlurredCover,
                vinylPeekProgress = { vinylPeekProgress.value },
                blurThroughProgress = { blurThroughProgress.value },
                cardX = cardX,
                cardY = cardY,
                cardSizeDp = cardSizeDp,
                fullW = fullW,
                fullHeroH = fullHeroH,
                coverGestureModifier = coverGestureModifier,
            )
        }

        // Unclipped cover-bottom horizon visualizers (Bars / Liquid Wave / Silk Waves):
        // Horizon (`axisY`) sits right at `fullHeroH` (the bottom of the maximized cover) so main
        // bars/waves rise into the cover bottom and mirrored reflections extend cleanly BELOW the cover!
        val useLiveTelemetry = !LocalInspectionMode.current
        val isSpectrumPrimary = app.cavaStyle == CavaStyle.BARS ||
            app.cavaStyle == CavaStyle.LIQUID_WAVE ||
            app.cavaStyle == CavaStyle.SILK_WAVES
        val isSpectrumSecondary = app.secondaryVisualizerStyle == SecondaryVisualizerStyle.BARS ||
            app.secondaryVisualizerStyle == SecondaryVisualizerStyle.LIQUID_WAVE ||
            app.secondaryVisualizerStyle == SecondaryVisualizerStyle.SILK_WAVES
        val horizonVizVisible = (showVisualizer && isSpectrumPrimary) || (showSecondaryVisualizer && isSpectrumSecondary)
        androidx.compose.animation.AnimatedVisibility(
            visible = horizonVizVisible,
            enter = MotionTokens.cheapFadeEnter(motionMode),
            exit = MotionTokens.cheapFadeExit(motionMode),
            modifier = Modifier
                .fillMaxWidth()
                .offset(y = (fullHeroH - 108.dp).coerceAtLeast(0.dp))
                .height(154.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (showSecondaryVisualizer && isSpectrumSecondary) {
                    SmartAudioVisualizer(
                        style = app.secondaryVisualizerStyle,
                        intensity = app.secondaryVisualizerIntensity,
                        mirrored = app.secondaryVisualizerMirror,
                        liveFromTelemetry = useLiveTelemetry,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (showVisualizer && isSpectrumPrimary) {
                    CavaVisualizer(
                        bands = state.spectrumBands,
                        style = app.cavaStyle,
                        alpha = app.cavaAlpha,
                        mirrored = app.primaryVisualizerMirror,
                        showPeakCaps = app.primaryVisualizerPeaks,
                        liveFromTelemetry = useLiveTelemetry,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        // Maximized Full-Bleed Lyrics Overlay: keeps the maximized cover behind a blurred, darkened see-through scrim.
        androidx.compose.animation.AnimatedVisibility(
            visible = state.showLyrics && isFullBleed,
            enter = MotionTokens.cheapFadeEnter(motionMode),
            exit = MotionTokens.cheapFadeExit(motionMode),
            modifier = Modifier
                .fillMaxWidth()
                .height(fullHeroH),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.0f to Color.Black,
                                0.72f to Color.Black,
                                0.92f to Color.Black.copy(alpha = 0.35f),
                                1.0f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            ) {
                if (preBlurredCover != null) {
                    Image(
                        bitmap = preBlurredCover!!,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0.42f },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (tokens.isDark) Color.Black.copy(alpha = 0.56f)
                            else Color.Black.copy(alpha = 0.48f),
                        )
                        .statusBarsPadding()
                        .padding(top = 66.dp, start = 16.dp, end = 16.dp, bottom = 26.dp),
                ) {
                    SyncedLyricsOverlayCard(
                        lines = state.lyricsLines,
                        fallbackPositionSec = state.positionSec,
                        onSeekSeconds = actions::onSeekSeconds,
                        onEditLyrics = actions::onEditLyrics,
                        onCloseLyrics = actions::onToggleLyrics,
                        isHeroOverlay = true,
                    )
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

                Spacer(Modifier.width(8.dp))

                // Two crisp side-by-side navigation panels: Queue & Library
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        isDock = isFullBleed,
                        onClick = actions::onOpenQueue,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = null,
                                tint = tokens.textPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Queue",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    GlassSurface(
                        shape = tokens.pillShape,
                        isDock = isFullBleed,
                        onClick = actions::onOpenLibrary,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LibraryMusic,
                                contentDescription = null,
                                tint = tokens.textPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Library",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(Modifier.width(8.dp))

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
                            text = if (showLiveAnalysis) "Hide Live Analysis" else "Live Audio Analysis",
                            leadingIcon = Icons.Rounded.GraphicEq,
                            selected = showLiveAnalysis,
                            onClick = { menuExpanded = false; showLiveAnalysis = !showLiveAnalysis },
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

            // Artwork slot anchor (measures exact Card geometry for unified Hero Morph) & Synced Lyrics overlay
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 356.dp)
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .onGloballyPositioned { coords ->
                            val rect = coords.boundsInRoot()
                            if (rect.width > 10f && rect.height > 10f) {
                                cardSlotBounds = rect
                            }
                        },
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.showLyrics && !isFullBleed,
                        enter = MotionTokens.squeezeEnter(TransformOrigin.Center, initialScale = 0.94f, motionMode = motionMode),
                        exit = MotionTokens.squeezeExit(TransformOrigin.Center, targetScale = 0.94f, motionMode = motionMode),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .shadow(
                                    if (tokens.isDark) 24.dp else 12.dp,
                                    RoundedCornerShape(30.dp),
                                    ambientColor = Color.Black.copy(alpha = 0.25f),
                                )
                                .clip(RoundedCornerShape(30.dp))
                                .background(tokens.elevatedSurface),
                        ) {
                            SyncedLyricsOverlayCard(
                                lines = state.lyricsLines,
                                fallbackPositionSec = state.positionSec,
                                onSeekSeconds = actions::onSeekSeconds,
                                onEditLyrics = actions::onEditLyrics,
                                onCloseLyrics = actions::onToggleLyrics,
                                isHeroOverlay = false,
                            )
                        }
                    }
                }
            }

            // Centered Metadata with direction-aware track-change transition
            AnimatedContent(
                targetState = Triple(track?.title, track?.artist, track?.album),
                transitionSpec = {
                    when (motionMode) {
                        MotionMode.OFF -> EnterTransition.None togetherWith ExitTransition.None
                        MotionMode.REDUCED ->
                            fadeIn(tween(MotionTokens.REDUCED_ENTER_MS, easing = MotionTokens.StandardEasing)) togetherWith
                                fadeOut(tween(MotionTokens.REDUCED_EXIT_MS, easing = MotionTokens.ExitEasing))

                        MotionMode.FULL -> when (app.trackTransitionStyle) {
                            TrackTransitionStyle.DECK_SWIPE ->
                                (slideInHorizontally(tween(270, easing = MotionTokens.ExpressiveEasing)) { trackNavDir * it / 5 } +
                                    fadeIn(tween(230))) togetherWith
                                    (slideOutHorizontally(tween(210, easing = MotionTokens.ExitEasing)) { -trackNavDir * it / 6 } +
                                        fadeOut(tween(180)))

                            else ->
                                (slideInVertically(tween(250, easing = MotionTokens.ExpressiveEasing)) { 12 } +
                                    fadeIn(tween(240))) togetherWith
                                    fadeOut(tween(170, easing = MotionTokens.ExitEasing))
                        }
                    }
                },
                label = "trackMetaSwap",
            ) { (title, artist, album) ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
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
                        text = artist ?: "No artist",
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
                GlassIconPill(
                    prominentTint = if (state.dsp.eqEnabled) tokens.accent else null,
                    modifier = Modifier.size(42.dp).pressScale(eqIx),
                ) {
                    IconButton(onClick = actions::onOpenEq, interactionSource = eqIx) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Open EQ and DSP",
                            tint = if (state.dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(20.dp),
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
                                trackNavDir = -1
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
                                if (motionMode == MotionMode.FULL) {
                                    (fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS)) +
                                        scaleIn(MotionTokens.enterTween(MotionTokens.FAST_MS), initialScale = 0.78f)) togetherWith
                                        (fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS)) +
                                            scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS), targetScale = 0.78f))
                                } else {
                                    MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                                }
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
                                trackNavDir = 1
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

        // Squeeze-animated floating A-B Repeat card (symmetric enter & exit)
        AnimatedVisibility(
            visible = state.abRepeat.visible,
            enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), initialScale = 0.82f, motionMode = motionMode),
            exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), targetScale = 0.82f, motionMode = motionMode),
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

        // Floating Real-Time Audio Analysis overlay (toggled from Track Options menu)
        LiveAudioAnalysisSheet(
            visible = showLiveAnalysis,
            onDismiss = { showLiveAnalysis = false },
        )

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
                Text(
                    text = "Sleep Timer",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = tokens.textPrimary,
                )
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
    val motionMode = LocalMotionMode.current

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
                enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), motionMode = motionMode),
                exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), motionMode = motionMode),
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
private fun MorphingCoverLayer(
    track: TrackItem?,
    spectrumBands: List<Float>,
    isPlaying: Boolean,
    effectiveFullBleed: Boolean,
    showVisualizer: Boolean,
    showSecondaryVisualizer: Boolean,
    trackNavDir: Int,
    preBlurredCover: ImageBitmap?,
    vinylPeekProgress: () -> Float,
    blurThroughProgress: () -> Float,
    cardX: androidx.compose.ui.unit.Dp,
    cardY: androidx.compose.ui.unit.Dp,
    cardSizeDp: androidx.compose.ui.unit.Dp,
    fullW: androidx.compose.ui.unit.Dp,
    fullHeroH: androidx.compose.ui.unit.Dp,
    coverGestureModifier: Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val app = tokens.appearance
    val motionMode = LocalMotionMode.current

    val coverRestScale by animateFloatAsState(
        targetValue = if (isPlaying || motionMode != MotionMode.FULL) 1f else 0.94f,
        animationSpec = if (motionMode == MotionMode.FULL) MotionTokens.GentleSpring else snap(),
        label = "coverRestScale",
    )

    val expandSpec = when {
        motionMode == MotionMode.OFF -> snap<Float>()
        motionMode == MotionMode.REDUCED -> tween(MotionTokens.REDUCED_ENTER_MS, easing = MotionTokens.StandardEasing)
        app.coverTransitionStyle == CoverTransitionStyle.HERO_MORPH -> spring(dampingRatio = 0.78f, stiffness = 360f)
        app.coverTransitionStyle == CoverTransitionStyle.SHARED_BOUNDS -> tween(320, easing = MotionTokens.M3EmphasizedDecel)
        else -> tween(360, easing = MotionTokens.ExpressiveEasing)
    }
    val rawExpandState = animateFloatAsState(
        targetValue = if (effectiveFullBleed) 1f else 0f,
        animationSpec = expandSpec,
        label = "coverExpandMorph",
    )

    val morphT = if (motionMode == MotionMode.REDUCED) {
        if (effectiveFullBleed) 1f else 0f
    } else {
        rawExpandState.value.coerceIn(0f, 1.06f)
    }
    val clampedT = morphT.coerceIn(0f, 1f)

    val curX = lerp(cardX, 0.dp, clampedT)
    val curY = lerp(cardY, 0.dp, clampedT)
    val curW = lerp(cardSizeDp, fullW, clampedT)
    val curH = lerp(cardSizeDp, fullHeroH, clampedT)
    val curCorner = lerp(30.dp, 0.dp, clampedT)
    val curShadowDp = lerp(if (tokens.isDark) 20.dp else 10.dp, 0.dp, clampedT)
    val targetHeroScale = 1f + (morphT - 1f).coerceAtLeast(0f) * 0.35f
    val curScale = coverRestScale + (targetHeroScale - coverRestScale) * clampedT
    val accentColor = tokens.accent

    Box(
        modifier = Modifier
            .offset { IntOffset(curX.roundToPx(), curY.roundToPx()) }
            .size(curW, curH)
            .graphicsLayer {
                scaleX = curScale
                scaleY = curScale
                shadowElevation = curShadowDp.toPx()
                shape = RoundedCornerShape(curCorner)
                clip = true
                if (motionMode == MotionMode.REDUCED) {
                    alpha = 0.85f + 0.15f * abs(rawExpandState.value * 2f - 1f)
                }
            }
            .then(coverGestureModifier),
    ) {
        // Bottom edge fade mask (ramps smoothly in Full-Bleed mode)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (clampedT > 0.02f) compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    if (clampedT > 0.02f) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.0f to Color.Black,
                                0.62f to Color.Black,
                                0.88f to Color.Black.copy(alpha = 1f - 0.65f * clampedT),
                                1.0f to Color.Black.copy(alpha = 1f - clampedT),
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                },
        ) {
            // Procedural spinning vinyl disc peek behind sliding sleeves (Draw-phase only!)
            if (motionMode == MotionMode.FULL && app.trackTransitionStyle == TrackTransitionStyle.SLEEVE_SLIDE) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val vProg = vinylPeekProgress()
                            val peekFactor = if (vProg > 0.005f && vProg < 0.995f) sin(vProg * PI).toFloat() else 0f
                            alpha = peekFactor
                            translationX = trackNavDir * size.width * 0.16f * peekFactor
                            rotationZ = trackNavDir * vProg * 210f
                        },
                ) {
                    if (vinylPeekProgress() > 0.005f) {
                        val r = minOf(size.width, size.height) * 0.42f
                        val c = center
                        drawCircle(color = Color(0xFF121419), radius = r, center = c)
                        drawCircle(color = Color(0xFF232731), radius = r * 0.82f, center = c, style = Stroke(width = 2.dp.toPx()))
                        drawCircle(color = Color(0xFF1F232C), radius = r * 0.62f, center = c, style = Stroke(width = 1.5.dp.toPx()))
                        drawCircle(color = accentColor, radius = r * 0.24f, center = c)
                        drawCircle(color = Color(0xFF0E1014), radius = r * 0.06f, center = c)
                    }
                }
            }

            val trackStyle = app.trackTransitionStyle
            AnimatedContent(
                targetState = Triple(track?.id, track?.album, track?.artwork),
                transitionSpec = {
                    when (motionMode) {
                        MotionMode.OFF -> EnterTransition.None togetherWith ExitTransition.None
                        MotionMode.REDUCED ->
                            fadeIn(tween(MotionTokens.REDUCED_ENTER_MS, easing = MotionTokens.StandardEasing)) togetherWith
                                fadeOut(tween(MotionTokens.REDUCED_EXIT_MS, easing = MotionTokens.ExitEasing))

                        MotionMode.FULL -> when (trackStyle) {
                            TrackTransitionStyle.CROSS_DISSOLVE ->
                                (fadeIn(tween(300, easing = MotionTokens.ExpressiveEasing)) +
                                    scaleIn(tween(300, easing = MotionTokens.ExpressiveEasing), initialScale = 0.96f)) togetherWith
                                    (fadeOut(tween(220, easing = MotionTokens.ExitEasing)) +
                                        scaleOut(tween(220, easing = MotionTokens.ExitEasing), targetScale = 1.03f))

                            TrackTransitionStyle.DECK_SWIPE ->
                                (slideInHorizontally(tween(310, easing = MotionTokens.ExpressiveEasing)) { trackNavDir * it } +
                                    scaleIn(tween(310, easing = MotionTokens.ExpressiveEasing), initialScale = 0.91f) +
                                    fadeIn(tween(240))) togetherWith
                                    (slideOutHorizontally(tween(290, easing = MotionTokens.ExpressiveEasing)) { -trackNavDir * it } +
                                        scaleOut(tween(290, easing = MotionTokens.ExitEasing), targetScale = 0.91f) +
                                        fadeOut(tween(210)))

                            TrackTransitionStyle.SLEEVE_SLIDE ->
                                (slideInHorizontally(tween(320, delayMillis = 50, easing = MotionTokens.ExpressiveEasing)) { trackNavDir * it } +
                                    scaleIn(tween(320, delayMillis = 50, easing = MotionTokens.ExpressiveEasing), initialScale = 0.94f) +
                                    fadeIn(tween(220, delayMillis = 50))) togetherWith
                                    (slideOutHorizontally(tween(260, easing = MotionTokens.ExitEasing)) { -trackNavDir * it } +
                                        fadeOut(tween(220)))

                            TrackTransitionStyle.BLUR_THROUGH ->
                                (fadeIn(tween(320, easing = MotionTokens.ExpressiveEasing)) +
                                    scaleIn(tween(340, easing = MotionTokens.ExpressiveEasing), initialScale = 1.06f)) togetherWith
                                    (fadeOut(tween(240, easing = MotionTokens.ExitEasing)) +
                                        scaleOut(tween(240, easing = MotionTokens.ExitEasing), targetScale = 1.06f))
                        }
                    }
                },
                label = "coverTrackTransition",
            ) { (_, _, _) ->
                CoverArtCard(track = track)
            }

            // Pre-blurred optical veil for Blur Curtain & Blur Through (Draw-phase alpha, zero live blur!)
            if (motionMode == MotionMode.FULL && preBlurredCover != null &&
                (app.coverTransitionStyle == CoverTransitionStyle.BLUR_CURTAIN || app.trackTransitionStyle == TrackTransitionStyle.BLUR_THROUGH)
            ) {
                Image(
                    bitmap = preBlurredCover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val curtainA = if (app.coverTransitionStyle == CoverTransitionStyle.BLUR_CURTAIN) {
                                (sin(clampedT * PI).toFloat() * 0.92f).coerceIn(0f, 0.92f)
                            } else 0f
                            val throughA = if (app.trackTransitionStyle == TrackTransitionStyle.BLUR_THROUGH) {
                                (sin(blurThroughProgress() * PI).toFloat() * 0.92f).coerceIn(0f, 0.92f)
                            } else 0f
                            val a = maxOf(curtainA, throughA)
                            alpha = a
                            val bloom = 1f + a * 0.05f
                            scaleX = bloom
                            scaleY = bloom
                        },
                )
            }

            if (clampedT > 0.02f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = clampedT }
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
        }

        // Ambient full-bleed visualizers (Edge Halo / Fluid Mesh) fade in smoothly on the Hero cover.
        // Spectrum/wave visualizers (Bars / Liquid Wave / Silk Waves) render outside this clipped Box
        // centered on the cover's bottom edge (`fullHeroH`) so reflections extend cleanly below the cover!
        val vizRevealAlpha = ((clampedT - 0.15f) / 0.85f).coerceIn(0f, 1f)
        val useLiveTelemetry = !LocalInspectionMode.current
        if (vizRevealAlpha > 0.02f) {
            val isAmbientSecondary = app.secondaryVisualizerStyle == SecondaryVisualizerStyle.EDGE_HALO ||
                app.secondaryVisualizerStyle == SecondaryVisualizerStyle.FLUID_MESH
            if (showSecondaryVisualizer && isAmbientSecondary) {
                SmartAudioVisualizer(
                    style = app.secondaryVisualizerStyle,
                    intensity = app.secondaryVisualizerIntensity * vizRevealAlpha,
                    mirrored = false,
                    liveFromTelemetry = useLiveTelemetry,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            val isAmbientPrimary = app.cavaStyle == CavaStyle.EDGE_HALO || app.cavaStyle == CavaStyle.FLUID_MESH
            if (showVisualizer && isAmbientPrimary) {
                CavaVisualizer(
                    bands = spectrumBands,
                    style = app.cavaStyle,
                    alpha = app.cavaAlpha * vizRevealAlpha,
                    mirrored = false,
                    showPeakCaps = false,
                    liveFromTelemetry = useLiveTelemetry,
                    modifier = Modifier.fillMaxSize(),
                )
            }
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
    isHeroOverlay: Boolean = false,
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

    val lyricInactiveColor = if (isHeroOverlay) Color.White.copy(alpha = 0.86f) else tokens.textMuted
    val lyricPastColor = if (isHeroOverlay) Color.White.copy(alpha = 0.52f) else tokens.textMuted.copy(alpha = 0.58f)
    val controlTint = if (isHeroOverlay) Color.White.copy(alpha = 0.85f) else tokens.textMuted

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (isHeroOverlay) Modifier else Modifier.background(tokens.scrimBase.copy(alpha = 0.88f)).padding(16.dp),
            ),
    ) {
        if (lines.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Text("No lyrics available", style = MaterialTheme.typography.bodyMedium, color = lyricInactiveColor)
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
                        color = if (active) tokens.accent else if (hasTimestamps && index < activeIdx) lyricPastColor else lyricInactiveColor,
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
                Icon(Icons.Rounded.Edit, contentDescription = "Edit lyrics", tint = controlTint, modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onCloseLyrics, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Hide lyrics", tint = controlTint, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/**
 * Dedicated floating Real-Time Audio Analysis overlay (toggled from Track Options menu).
 * Applies exponential moving-average smoothing and a calm ~4.5 Hz UI refresh cadence so
 * numeric readouts stay steady and readable without rapid flickering.
 */
@Composable
private fun LiveAudioAnalysisSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var smoothRms by remember { mutableFloatStateOf(0f) }
    var smoothPeak by remember { mutableFloatStateOf(0f) }
    var smoothCrest by remember { mutableFloatStateOf(1f) }
    var smoothCentroid by remember { mutableFloatStateOf(0f) }
    var smoothRolloff by remember { mutableFloatStateOf(0f) }
    var smoothFlatness by remember { mutableFloatStateOf(0f) }
    var smoothHarmonic by remember { mutableFloatStateOf(0.5f) }
    var smoothBpm by remember { mutableFloatStateOf(0f) }
    var smoothBeatConf by remember { mutableFloatStateOf(0f) }
    var active by remember(visible) { mutableStateOf(PlaybackTelemetry.audioFeatures.value?.active == true) }
    var kickLit by remember { mutableStateOf(false) }
    var snareLit by remember { mutableStateOf(false) }
    var hatLit by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        var initialized = false
        while (true) {
            val snap = PlaybackTelemetry.audioFeatures.value
            val isLive = snap != null && snap.active && PlaybackTelemetry.isPlaying.value
            active = snap != null && snap.active
            if (snap != null && snap.active) {
                val a = if (!initialized) 1f else 0.28f
                val aSlow = if (!initialized) 1f else 0.16f
                initialized = true
                smoothRms += (snap.rms - smoothRms) * a
                smoothPeak += (snap.peak - smoothPeak) * a
                smoothCrest += (snap.crestFactor.coerceAtLeast(1f) - smoothCrest) * a
                smoothCentroid += (snap.centroidHz - smoothCentroid) * aSlow
                smoothRolloff += (snap.rolloffHz - smoothRolloff) * aSlow
                smoothFlatness += (snap.flatness - smoothFlatness) * aSlow
                smoothHarmonic += (snap.harmonicRatio.coerceIn(0f, 1f) - smoothHarmonic) * aSlow
                if (snap.bpm > 0f) {
                    smoothBpm = if (smoothBpm <= 0f) snap.bpm else smoothBpm + (snap.bpm - smoothBpm) * 0.22f
                    smoothBeatConf += (snap.beatConfidence - smoothBeatConf) * 0.22f
                }
                kickLit = isLive && (snap.kickTriggered || snap.kickStrength > 0.55f)
                snareLit = isLive && (snap.snareTriggered || snap.snareStrength > 0.50f)
                hatLit = isLive && (snap.hatTriggered || snap.hatStrength > 0.45f)
            } else {
                kickLit = false
                snareLit = false
                hatLit = false
            }
            delay(220L)
        }
    }

    fun linearToDbfs(v: Float): String {
        if (v <= 1e-5f) return "-∞ dBFS"
        val db = (20f * log10(v.toDouble())).toFloat()
        return "${formatDecimal(db, 1)} dBFS"
    }

    ThemedFloatingOverlay(
        visible = visible,
        onDismiss = onDismiss,
        anchor = Alignment.BottomCenter,
        maxWidthDp = 368,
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = "Live Audio Analysis",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = tokens.textPrimary,
                )
            }

            if (!active) {
                Text(
                    text = "Play a track to inspect live DSP loudness, spectral centroid, tempo, and harmonic balance.",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                // Onset badges row (Kick / Snare / Hi-Hat)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("Kick" to kickLit, "Snare" to snareLit, "Hi-Hat" to hatLit).forEach { (name, lit) ->
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (lit) tokens.accent else null,
                            modifier = Modifier.weight(1f).height(30.dp),
                        ) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (lit) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = if (lit) tokens.accent else tokens.textMuted,
                            )
                        }
                    }
                }

                HorizontalDivider(color = tokens.pillBorder)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (smoothBpm > 0f) {
                        AnalysisRow(
                            "Tempo",
                            "${smoothBpm.roundToInt()} BPM (${(smoothBeatConf * 100f).roundToInt()}%)",
                        )
                    }
                    AnalysisRow("RMS / Peak", "${linearToDbfs(smoothRms)} / ${linearToDbfs(smoothPeak)}")
                    val crestDb = (20f * log10(smoothCrest.toDouble().coerceAtLeast(1.0))).toFloat()
                    AnalysisRow("Dynamic Crest", "${formatDecimal(crestDb, 1)} dB")
                    if (smoothCentroid > 0f) {
                        AnalysisRow("Spectral Centroid", "${smoothCentroid.roundToInt()} Hz")
                    }
                    if (smoothRolloff > 0f) {
                        AnalysisRow("Spectral Rolloff", "${smoothRolloff.roundToInt()} Hz")
                    }
                    AnalysisRow("Spectral Flatness", "${(smoothFlatness * 100f).roundToInt()}%")
                    val harmonicPct = (smoothHarmonic.coerceIn(0f, 1f) * 100f).roundToInt()
                    AnalysisRow("Harmonic / Percussive", "$harmonicPct% / ${100 - harmonicPct}%")
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(CircleShape)
                        .background(tokens.pillBorder),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(smoothHarmonic.coerceIn(0.05f, 0.95f))
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(tokens.accent),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalysisRow(label: String, value: String) {
    val tokens = LocalKanarivTokens.current
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary)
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
