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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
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
import androidx.compose.runtime.key
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.data.VisualizerFeedKey
import com.kanariv.shared.ui.theme.isHorizonStyle
import com.kanariv.shared.ui.components.CavaVisualizer
import com.kanariv.shared.ui.components.FallbackCoverArt
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivSliderRow
import com.kanariv.shared.ui.components.KanarivSwitch
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.components.SheetDragHandle
import com.kanariv.shared.ui.components.ThemedFloatingOverlay
import com.kanariv.shared.ui.components.WaveformSeekbar
import com.kanariv.shared.ui.state.AbRepeatState
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.RepeatMode
import com.kanariv.shared.ui.state.SleepTimerOption
import com.kanariv.shared.ui.state.SleepTimerState
import com.kanariv.shared.ui.state.SyncedLyricLine
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.state.formatDuration
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    fun onStartSleepDuration(minutes: Int, finishTrack: Boolean) {}
    fun onStartSleepTracks(tracksCount: Int) {}
    fun onSetSleepFinishTrack(finishTrack: Boolean) {}
    fun onCancelSleepTimer() {}
    fun onSelectSleepFadeOutSec(sec: Int) {}
    fun onToggleAbCard()
    fun onSetAbPointA()
    fun onSetAbPointB()
    fun onClearAbPoints()
    fun onCoverGesture(action: com.kanariv.shared.ui.theme.CoverGestureAction, verticalDeltaSteps: Int = 0) {}
    fun onToggleCoverLayout()
    fun onOpenTrackOptions() {}
    fun onAddFolder() {}
}

/**
 * Lightweight mutable holder passed from [KanarivAppShell] so the shell's interactive
 * scrubbable tab-swipe gesture can exclude the waveform seekbar and active cover-gesture zone
 * without causing any Compose recompositions.
 */
class NowPlayingGestureZones {
    var rootTopLeft: Offset = Offset.Zero
    var waveformBounds: Rect? = null
    var cardSlotBounds: Rect? = null
    var heroBounds: Rect? = null
    var isFullBleed: Boolean = false
    var coverGesturesEnabled: Boolean = false
    var showLyrics: Boolean = false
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
    gestureZones: NowPlayingGestureZones? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val app = tokens.appearance
    val motionMode = LocalMotionMode.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val latestActions by rememberUpdatedState(actions)
    val track = state.currentTrack
    val wantsFullBleed = app.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
    // Auto-minimize Full-Bleed cover back to Card when paused or no playback is active.
    val isFullBleed = wantsFullBleed && (!app.autoMinimizeOnPause || (state.isPlaying && track != null))
    val showVisualizer = isFullBleed && !state.showLyrics && app.visualizerEnabled && motionMode != MotionMode.OFF
    var showSleepSheet by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    // Direction-aware track transition tracking (+1 forward / -1 backward) computed synchronously
    // before AnimatedContent's transitionSpec runs.
    var trackNavDir by remember { mutableIntStateOf(1) }
    val lastQueueIdxHolder = remember { intArrayOf(-1) }
    val currentQueueIndex = remember(state.queueTracks, track?.id) {
        state.queueTracks.indexOfFirst { it.id == track?.id }
    }
    if (currentQueueIndex >= 0) {
        val prev = lastQueueIdxHolder[0]
        if (prev >= 0 && currentQueueIndex != prev) {
            trackNavDir = if (currentQueueIndex > prev) 1 else -1
        }
        lastQueueIdxHolder[0] = currentQueueIndex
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
    var skipNextTrackCoverAnim by remember { mutableStateOf(false) }
    var coverSwipeSettling by remember { mutableStateOf(false) }
    LaunchedEffect(track?.id, motionMode, app.trackTransitionStyle) {
        val id = track?.id
        if (id != null && lastAnimatedTrackId != null && id != lastAnimatedTrackId &&
            motionMode == MotionMode.FULL && !skipNextTrackCoverAnim && !coverSwipeSettling
        ) {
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

    // Resolve previous & next queue tracks using engine-authoritative peekPrev()/peekNext()
    // (100% shuffle/repeat-aware), falling back to queueTracks when absent (e.g. previews/mocks).
    val prevTrack = remember(state.prevTrackPeek, state.queueTracks, currentQueueIndex, state.repeat) {
        state.prevTrackPeek ?: when {
            currentQueueIndex > 0 -> state.queueTracks.getOrNull(currentQueueIndex - 1)
            state.repeat == RepeatMode.ALL && state.queueTracks.size > 1 -> state.queueTracks.lastOrNull()
            else -> null
        }
    }
    val nextTrack = remember(state.nextTrackPeek, state.queueTracks, currentQueueIndex, state.repeat) {
        state.nextTrackPeek ?: when {
            currentQueueIndex >= 0 && currentQueueIndex + 1 < state.queueTracks.size ->
                state.queueTracks.getOrNull(currentQueueIndex + 1)
            state.repeat == RepeatMode.ALL && state.queueTracks.size > 1 -> state.queueTracks.firstOrNull()
            else -> null
        }
    }
    var prevCoverArt by remember { mutableStateOf<ImageBitmap?>(null) }
    var nextCoverArt by remember { mutableStateOf<ImageBitmap?>(null) }
    // Pre-warm full-res neighbor covers (and blurred backdrops in COVER_BLUR mode) so both the
    // swipe peek AND frame 1 of the next track render instantly with zero placeholder or decode hitch.
    LaunchedEffect(prevTrack?.path, app.backdropMode, app.blurDp) {
        val t = prevTrack
        val p = t?.path.orEmpty()
        val art = if (p.isBlank()) null else {
            PlatformArtwork.peekFullCover(p)
                ?: PlatformArtwork.loadFullCover(p)
                ?: PlatformArtwork.peekThumbnail(p)
        }
        prevCoverArt = art
        if (art != null && app.backdropMode == com.kanariv.shared.ui.theme.BackdropMode.COVER_BLUR) {
            val seed = t?.album ?: "kanariv"
            PlatformArtwork.getBlurredBackdrop("$seed:${System.identityHashCode(art)}", art, app.blurDp)
        }
    }
    LaunchedEffect(nextTrack?.path, app.backdropMode, app.blurDp) {
        val t = nextTrack
        val p = t?.path.orEmpty()
        val art = if (p.isBlank()) null else {
            PlatformArtwork.peekFullCover(p)
                ?: PlatformArtwork.loadFullCover(p)
                ?: PlatformArtwork.peekThumbnail(p)
        }
        nextCoverArt = art
        if (art != null && app.backdropMode == com.kanariv.shared.ui.theme.BackdropMode.COVER_BLUR) {
            val seed = t?.album ?: "kanariv"
            PlatformArtwork.getBlurredBackdrop("$seed:${System.identityHashCode(art)}", art, app.blurDp)
        }
    }

    // Reusable AIMP-style cover gesture modifier:
    // - Shared drag guard ensures swiping a minimized cover NEVER fires onTap / maximizes it.
    // - Horizontal swipes scrub the user's chosen TrackTransitionStyle against the real neighbor cover.
    val coverGestureScope = rememberCoroutineScope()
    val coverSwipeFraction = remember { Animatable(0f) }
    var committedPeekTrack by remember { mutableStateOf<TrackItem?>(null) }
    var committedPeekArt by remember { mutableStateOf<ImageBitmap?>(null) }
    val latestPrevTrack by rememberUpdatedState(prevTrack)
    val latestNextTrack by rememberUpdatedState(nextTrack)
    val latestPrevCoverArt by rememberUpdatedState(prevCoverArt)
    val latestNextCoverArt by rememberUpdatedState(nextCoverArt)
    val dragGuard = remember { BooleanArray(1) }

    // Synchronous handoff flag: on the exact composition frame the engine delivers the track
    // we just swiped to, snap the base AnimatedContent layer to 0f (alpha=1) while keeping
    // the pixel-identical peekOverlay mounted for 1 frame until AnimatedContent has drawn B.
    val swipeTargetArrived = committedPeekTrack != null &&
        track != null &&
        (track.id == committedPeekTrack?.id || (track.path.isNotBlank() && track.path == committedPeekTrack?.path))

    LaunchedEffect(track?.id, swipeTargetArrived) {
        // Wait 1 frame so AnimatedContent has composed & drawn the new track underneath the
        // pixel-identical committed peek overlay, then unmount the overlay with zero-frame gap.
        if (swipeTargetArrived || (skipNextTrackCoverAnim && !coverSwipeSettling)) {
            androidx.compose.runtime.withFrameNanos { }
            coverSwipeFraction.snapTo(0f)
            committedPeekTrack = null
            committedPeekArt = null
            coverSwipeSettling = false
            delay(40)
            skipNextTrackCoverAnim = false
        }
    }

    val coverGestureModifier = Modifier
        .then(
            if (app.coverGesturesEnabled && !state.showLyrics) {
                Modifier.pointerInput(
                    app.gestureSwipeLeft,
                    app.gestureSwipeRight,
                    app.gestureSwipeVertical,
                    motionMode,
                ) {
                    val horizontalThresholdPx = 72.dp.toPx()
                    val fullSwipePx = (size.width * 0.72f).coerceAtLeast(180.dp.toPx())
                    val verticalStepPx = 28.dp.toPx()
                    var totalDx = 0f
                    var totalDy = 0f
                    var verticalStepAccum = 0f
                    var axis = 0 // 0=undecided, 1=horizontal, 2=vertical
                    detectDragGestures(
                        onDragStart = {
                            if (coverSwipeSettling) return@detectDragGestures
                            totalDx = 0f
                            totalDy = 0f
                            verticalStepAccum = 0f
                            axis = 0
                        },
                        onDrag = { change, dragAmount ->
                            if (coverSwipeSettling) return@detectDragGestures
                            totalDx += dragAmount.x
                            totalDy += dragAmount.y
                            if (axis == 0 && (abs(totalDx) > 14f || abs(totalDy) > 14f)) {
                                axis = if (abs(totalDx) >= abs(totalDy) * 1.15f) 1 else 2
                                dragGuard[0] = true
                            }
                            if (axis == 1 && (app.gestureSwipeLeft != CoverGestureAction.NONE || app.gestureSwipeRight != CoverGestureAction.NONE)) {
                                change.consume()
                                val action = if (totalDx < 0f) app.gestureSwipeLeft else app.gestureSwipeRight
                                val isTrackAction = action == CoverGestureAction.NEXT_TRACK || action == CoverGestureAction.PREV_TRACK
                                val norm = if (isTrackAction) {
                                    (totalDx / fullSwipePx).coerceIn(-1f, 1f)
                                } else if (action != CoverGestureAction.NONE) {
                                    (totalDx / (fullSwipePx * 1.4f)).coerceIn(-0.6f, 0.6f)
                                } else {
                                    0f
                                }
                                coverGestureScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    coverSwipeFraction.snapTo(norm)
                                }
                            } else if (axis == 2 && app.gestureSwipeVertical != CoverGestureAction.NONE) {
                                change.consume()
                                if (app.gestureSwipeVertical == CoverGestureAction.SYSTEM_VOLUME) {
                                    verticalStepAccum += dragAmount.y
                                    while (verticalStepAccum <= -verticalStepPx) {
                                        verticalStepAccum += verticalStepPx
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestActions.onCoverGesture(CoverGestureAction.SYSTEM_VOLUME, verticalDeltaSteps = +1)
                                    }
                                    while (verticalStepAccum >= verticalStepPx) {
                                        verticalStepAccum -= verticalStepPx
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestActions.onCoverGesture(CoverGestureAction.SYSTEM_VOLUME, verticalDeltaSteps = -1)
                                    }
                                }
                            }
                        },
                        onDragEnd = {
                            if (axis == 1 && abs(totalDx) >= horizontalThresholdPx) {
                                val action = if (totalDx < 0f) app.gestureSwipeLeft else app.gestureSwipeRight
                                if (action != CoverGestureAction.NONE) {
                                    val isTrackAction = action == CoverGestureAction.NEXT_TRACK || action == CoverGestureAction.PREV_TRACK
                                    if (action == CoverGestureAction.NEXT_TRACK) trackNavDir = 1
                                    else if (action == CoverGestureAction.PREV_TRACK) trackNavDir = -1
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (isTrackAction) {
                                        val endSign = if (totalDx < 0f) -1f else 1f
                                        val frozenTrack = if (action == CoverGestureAction.NEXT_TRACK) latestNextTrack else latestPrevTrack
                                        val frozenArt = if (action == CoverGestureAction.NEXT_TRACK) latestNextCoverArt else latestPrevCoverArt
                                        committedPeekTrack = frozenTrack
                                        committedPeekArt = frozenArt
                                        coverSwipeSettling = true
                                        coverGestureScope.launch {
                                            if (motionMode == MotionMode.OFF) {
                                                coverSwipeFraction.snapTo(endSign)
                                            } else {
                                                coverSwipeFraction.animateTo(
                                                    endSign,
                                                    tween(170, easing = MotionTokens.ExpressiveEasing),
                                                )
                                            }
                                            skipNextTrackCoverAnim = true
                                            latestActions.onCoverGesture(action)
                                            // Fallback reset only if queue has 1 track and track.id never changes.
                                            delay(900)
                                            if (coverSwipeSettling) {
                                                coverSwipeFraction.snapTo(0f)
                                                committedPeekTrack = null
                                                committedPeekArt = null
                                                coverSwipeSettling = false
                                                skipNextTrackCoverAnim = false
                                            }
                                        }
                                    } else {
                                        latestActions.onCoverGesture(action)
                                        coverGestureScope.launch {
                                            coverSwipeFraction.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 500f))
                                        }
                                    }
                                } else {
                                    coverGestureScope.launch {
                                        coverSwipeFraction.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 500f))
                                    }
                                }
                            } else {
                                if (axis == 2 &&
                                    app.gestureSwipeVertical != CoverGestureAction.SYSTEM_VOLUME &&
                                    app.gestureSwipeVertical != CoverGestureAction.NONE &&
                                    abs(totalDy) >= horizontalThresholdPx
                                ) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestActions.onCoverGesture(app.gestureSwipeVertical)
                                }
                                coverGestureScope.launch {
                                    if (motionMode == MotionMode.OFF) {
                                        coverSwipeFraction.snapTo(0f)
                                    } else {
                                        coverSwipeFraction.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 520f))
                                    }
                                }
                            }
                            totalDx = 0f
                            totalDy = 0f
                            verticalStepAccum = 0f
                            axis = 0
                        },
                        onDragCancel = {
                            coverGestureScope.launch {
                                if (motionMode == MotionMode.OFF) {
                                    coverSwipeFraction.snapTo(0f)
                                } else {
                                    coverSwipeFraction.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 520f))
                                }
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
                onPress = {
                    dragGuard[0] = false
                    tryAwaitRelease()
                },
                onTap = {
                    if (!dragGuard[0] && !state.showLyrics) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (wantsFullBleed && app.autoMinimizeOnPause && !state.isPlaying) {
                            latestActions.onTogglePlayPause()
                        } else {
                            latestActions.onToggleCoverLayout()
                        }
                    }
                },
                onDoubleTap = {
                    if (!dragGuard[0] && !state.showLyrics && app.coverGesturesEnabled && app.gestureDoubleTap != CoverGestureAction.NONE) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestActions.onCoverGesture(app.gestureDoubleTap)
                    }
                },
                onLongPress = {
                    if (!dragGuard[0] && !state.showLyrics && app.coverGesturesEnabled && app.gestureLongPress != CoverGestureAction.NONE) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        latestActions.onCoverGesture(app.gestureLongPress)
                    }
                },
            )
        }

    var rootTopLeft by remember { mutableStateOf(Offset.Zero) }
    var cardSlotBounds by remember { mutableStateOf<Rect?>(null) }
    var waveformBounds by remember { mutableStateOf<Rect?>(null) }
    val screenSwipeSlopPx = with(density) { 18.dp.toPx() }
    val screenSwipeThresholdPx = with(density) { 52.dp.toPx() }

    SideEffect {
        gestureZones?.let { z ->
            z.rootTopLeft = rootTopLeft
            z.waveformBounds = waveformBounds
            z.cardSlotBounds = cardSlotBounds
            z.isFullBleed = isFullBleed
            z.coverGesturesEnabled = app.coverGesturesEnabled
            z.showLyrics = state.showLyrics
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val tl = coords.boundsInRoot().topLeft
                if (tl != rootTopLeft) rootTopLeft = tl
                gestureZones?.rootTopLeft = tl
            }
            .then(
                if (gestureZones == null) {
                    Modifier.pointerInput(app.coverGesturesEnabled, isFullBleed, state.showLyrics, screenSwipeSlopPx, screenSwipeThresholdPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val startPos = down.position
                            val rootX = rootTopLeft.x + startPos.x
                            val rootY = rootTopLeft.y + startPos.y

                            val inWaveform = waveformBounds?.contains(Offset(rootX, rootY)) == true
                            val inCoverZone = if (app.coverGesturesEnabled && !state.showLyrics) {
                                if (isFullBleed) {
                                    startPos.y < size.height * 0.54f && startPos.y > 76.dp.toPx()
                                } else {
                                    cardSlotBounds?.contains(Offset(rootX, rootY)) == true
                                }
                            } else {
                                false
                            }
                            if (inWaveform || inCoverZone) return@awaitEachGesture

                            var lockedHorizontal = false
                            var lockedVertical = false
                            var triggered = false

                            while (!triggered) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (lockedHorizontal) change.consume()
                                    break
                                }
                                val dx = change.position.x - startPos.x
                                val dy = change.position.y - startPos.y
                                if (!lockedHorizontal && !lockedVertical) {
                                    if (abs(dy) > screenSwipeSlopPx && abs(dy) > abs(dx) * 1.25f) {
                                        lockedVertical = true
                                    } else if (abs(dx) > screenSwipeSlopPx && abs(dx) > abs(dy) * 1.45f) {
                                        lockedHorizontal = true
                                        change.consume()
                                    }
                                }
                                if (lockedHorizontal) {
                                    change.consume()
                                    if (dx >= screenSwipeThresholdPx) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestActions.onOpenQueue()
                                        triggered = true
                                    } else if (dx <= -screenSwipeThresholdPx) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestActions.onOpenLibrary()
                                        triggered = true
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        val isLandscape = maxWidth > maxHeight && maxWidth >= 560.dp
        val fullW = if (isLandscape) maxWidth * 0.48f else maxWidth
        val fullHeroH = if (isLandscape) maxHeight else minOf(470.dp, maxHeight * 0.54f)
        val fallbackCardSize = if (isLandscape) {
            minOf(maxWidth * 0.42f, (maxHeight - 96.dp).coerceAtLeast(160.dp), 340.dp)
        } else {
            minOf(maxWidth - 40.dp, 356.dp, (maxHeight - 430.dp).coerceAtLeast(200.dp))
        }
        val fallbackCardLeft = if (isLandscape) 24.dp else (fullW - fallbackCardSize) / 2f
        val fallbackCardTop = if (isLandscape) 64.dp else 108.dp

        SideEffect {
            gestureZones?.let { z ->
                val fullWPx = with(density) { fullW.toPx() }
                val fullHPx = with(density) { fullHeroH.toPx() }
                z.heroBounds = Rect(
                    left = rootTopLeft.x,
                    top = rootTopLeft.y,
                    right = rootTopLeft.x + fullWPx,
                    bottom = rootTopLeft.y + fullHPx,
                )
            }
        }

        val cardX = cardSlotBounds?.let { with(density) { (it.left - rootTopLeft.x).toDp() } } ?: fallbackCardLeft
        val cardY = cardSlotBounds?.let { with(density) { (it.top - rootTopLeft.y).toDp() } } ?: fallbackCardTop
        val cardSizeDp = cardSlotBounds?.let { with(density) { minOf(it.width, it.height).toDp() } }?.takeIf { it > 40.dp }
            ?: fallbackCardSize

        // Isolated MorphingCoverLayer: stays visible behind maximized lyrics (and whenever lyrics are off).
        // When minimized (card mode) and lyrics are shown, lyrics cleanly replace the cover card slot.
        if (!state.showLyrics || isFullBleed) {
            MorphingCoverLayer(
                track = track,
                prevTrack = prevTrack,
                prevCoverArt = prevCoverArt,
                nextTrack = nextTrack,
                nextCoverArt = nextCoverArt,
                committedPeekTrack = committedPeekTrack,
                committedPeekArt = committedPeekArt,
                spectrumBands = state.spectrumBands,
                isPlaying = state.isPlaying,
                effectiveFullBleed = isFullBleed,
                isLandscape = isLandscape,
                showVisualizer = showVisualizer,
                trackNavDir = trackNavDir,
                skipNextTrackCoverAnim = skipNextTrackCoverAnim || swipeTargetArrived,
                preBlurredCover = preBlurredCover,
                vinylPeekProgress = { vinylPeekProgress.value },
                blurThroughProgress = { blurThroughProgress.value },
                baseSwipeFraction = { if (swipeTargetArrived) 0f else coverSwipeFraction.value },
                peekSwipeFraction = { coverSwipeFraction.value },
                cardX = cardX,
                cardY = cardY,
                cardSizeDp = cardSizeDp,
                fullW = fullW,
                fullHeroH = fullHeroH,
                coverGestureModifier = coverGestureModifier,
            )
        }

        // Unclipped cover-bottom horizon visualizer layers rendered in list order (first = back).
        val useLiveTelemetry = !LocalInspectionMode.current
        val horizonLayers = app.visualizerLayers.filter { it.enabled && it.style.isHorizonStyle }
        val horizonVizVisible = showVisualizer && horizonLayers.isNotEmpty()
        androidx.compose.animation.AnimatedVisibility(
            visible = horizonVizVisible,
            enter = MotionTokens.cheapFadeEnter(motionMode),
            exit = MotionTokens.cheapFadeExit(motionMode),
            modifier = if (isLandscape) {
                Modifier
                    .align(Alignment.BottomStart)
                    .width(fullW)
                    .height(118.dp)
            } else {
                Modifier
                    .fillMaxWidth()
                    .offset(y = (fullHeroH - 108.dp).coerceAtLeast(0.dp))
                    .height(154.dp)
            },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                horizonLayers.forEach { layer ->
                    key(layer.id) {
                        CavaVisualizer(
                            bands = state.spectrumBands,
                            style = layer.style,
                            alpha = layer.alpha,
                            mirrored = layer.mirrored,
                            showPeakCaps = layer.showPeakCaps,
                            liveFromTelemetry = useLiveTelemetry,
                            feedKey = VisualizerFeedKey(layer.backend.wireName, layer.reactivity.wireName),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // Maximized Full-Bleed Lyrics Overlay: keeps the maximized cover behind a blurred, darkened see-through scrim.
        androidx.compose.animation.AnimatedVisibility(
            visible = state.showLyrics && isFullBleed,
            enter = MotionTokens.cheapFadeEnter(motionMode),
            exit = MotionTokens.cheapFadeExit(motionMode),
            modifier = Modifier
                .width(fullW)
                .height(fullHeroH),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val maskBrush = if (isLandscape) {
                            Brush.horizontalGradient(
                                0.0f to Color.Black,
                                0.78f to Color.Black,
                                0.94f to Color.Black.copy(alpha = 0.35f),
                                1.0f to Color.Transparent,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.0f to Color.Black,
                                0.72f to Color.Black,
                                0.92f to Color.Black.copy(alpha = 0.35f),
                                1.0f to Color.Transparent,
                            )
                        }
                        onDrawWithContent {
                            drawContent()
                            drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                        }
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

        val topBarContent: @Composable () -> Unit = {
            val topBtnSize = if (isLandscape) 38.dp else 44.dp
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isLandscape) 48.dp else 60.dp),
            ) {
                GlassSurface(
                    shape = tokens.buttonShape,
                    isDock = isFullBleed,
                    modifier = Modifier.size(topBtnSize),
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
                            .height(topBtnSize),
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
                            .height(topBtnSize),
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

                // Top-right track operations menu (opens unified Floating Track Options Dock)
                GlassSurface(
                    shape = tokens.buttonShape,
                    isDock = isFullBleed,
                    modifier = Modifier.size(topBtnSize),
                ) {
                    IconButton(onClick = actions::onOpenTrackOptions) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "Track options", tint = tokens.textPrimary)
                    }
                }
            }
        }

        val artworkSlotContent: @Composable (Modifier) -> Unit = { slotModifier ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = slotModifier,
            ) {
                Box(
                    modifier = Modifier
                        .then(
                            if (isLandscape) {
                                Modifier
                                    .widthIn(max = 320.dp)
                                    .fillMaxHeight()
                                    .aspectRatio(1f, matchHeightConstraintsFirst = true)
                            } else {
                                Modifier
                                    .widthIn(max = 356.dp)
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                            },
                        )
                        .onGloballyPositioned { coords ->
                            val rect = coords.boundsInRoot()
                            if (rect.width > 10f && rect.height > 10f && rect != cardSlotBounds) {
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
        }

        val controlsDeckContent: @Composable () -> Unit = {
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
                val titleInteraction = remember { MutableInteractionSource() }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            enabled = track != null,
                            interactionSource = titleInteraction,
                            indication = null,
                            onClick = actions::onInspectCurrentTrack,
                        )
                        .padding(vertical = if (isLandscape) 2.dp else 6.dp),
                ) {
                    Text(
                        text = title ?: "No track loaded",
                        style = if (isLandscape) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    if (track == null && state.libraryTracks.isEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = tokens.accent,
                            onClick = actions::onAddFolder,
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text(
                                text = "Add Music Folder",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.accent,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    } else {
                        Text(
                            text = artist ?: if (track == null) "Pick a track from Library or Queue" else "Unknown Artist",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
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

            Spacer(Modifier.height(if (isLandscape) 6.dp else 10.dp))

            // 5-button Secondary Row below cover: Shuffle · EQ · A-B · Sleep · Repeat
            val abActive = state.abRepeat.visible || state.abRepeat.pointASec != null || state.abRepeat.pointBSec != null
            val secBtnSize = if (isLandscape) 36.dp else 42.dp
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val shuffleIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (state.shuffle) tokens.accent else null,
                    modifier = Modifier.size(secBtnSize).pressScale(shuffleIx),
                ) {
                    IconButton(onClick = actions::onToggleShuffle, interactionSource = shuffleIx) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Toggle shuffle",
                            tint = if (state.shuffle) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(if (isLandscape) 18.dp else 20.dp),
                        )
                    }
                }

                val eqIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (state.dsp.eqEnabled) tokens.accent else null,
                    modifier = Modifier.size(secBtnSize).pressScale(eqIx),
                ) {
                    IconButton(onClick = actions::onOpenEq, interactionSource = eqIx) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Open EQ and DSP",
                            tint = if (state.dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(if (isLandscape) 18.dp else 20.dp),
                        )
                    }
                }

                val abIx = remember { MutableInteractionSource() }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (abActive) tokens.accent else null,
                    modifier = Modifier
                        .height(secBtnSize)
                        .pressScale(abIx, 0.94f)
                        .clickable(interactionSource = abIx, indication = null, onClick = actions::onToggleAbCard),
                ) {
                    Text(
                        text = "A-B",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (abActive) tokens.accent else tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = if (isLandscape) 11.dp else 13.dp),
                    )
                }

                val sleepActive = state.sleepTimerState.isActive
                val sleepIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (sleepActive) tokens.accent else null,
                    modifier = Modifier.size(secBtnSize).pressScale(sleepIx),
                ) {
                    IconButton(onClick = { showSleepSheet = true }, interactionSource = sleepIx) {
                        Icon(
                            imageVector = Icons.Rounded.NightlightRound,
                            contentDescription = "Sleep timer",
                            tint = if (sleepActive) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(if (isLandscape) 18.dp else 20.dp),
                        )
                    }
                }

                val repeatIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (state.repeat != RepeatMode.OFF) tokens.accent else null,
                    modifier = Modifier.size(secBtnSize).pressScale(repeatIx),
                ) {
                    IconButton(onClick = actions::onCycleRepeat, interactionSource = repeatIx) {
                        Icon(
                            imageVector = if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = "Cycle repeat mode",
                            tint = if (state.repeat != RepeatMode.OFF) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(if (isLandscape) 18.dp else 20.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(if (isLandscape) 8.dp else 14.dp))

            // Isolated live waveform seekbar + timestamps (ZERO recompositions to parent!)
            LiveProgressSection(
                peaks = state.waveformPeaks,
                fallbackPosSec = state.positionSec,
                fallbackDurSec = state.durationSec,
                speed = state.dsp.speed,
                onSeekFraction = actions::onSeekFraction,
                onCycleSpeed = actions::onCycleSpeed,
                modifier = Modifier.onGloballyPositioned { coords ->
                    val rect = coords.boundsInRoot()
                    if (rect.width > 10f && rect != waveformBounds) waveformBounds = rect
                },
            )

            Spacer(Modifier.height(if (isLandscape) 6.dp else 10.dp))

            // Symmetric 5-button transport row with hero Play/Pause
            val auxTransportSize = if (isLandscape) 40.dp else 48.dp
            val skipBtnSize = if (isLandscape) 44.dp else 50.dp
            val playBtnSize = if (isLandscape) 60.dp else 76.dp
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (isLandscape) 4.dp else 16.dp),
            ) {
                val bmIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(auxTransportSize).pressScale(bmIx)) {
                    IconButton(onClick = actions::onAddBookmark, interactionSource = bmIx) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Add bookmark", tint = tokens.textPrimary)
                    }
                }

                val prevIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    modifier = Modifier
                        .size(skipBtnSize)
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
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous track (hold for -${app.holdSeekSeconds}s)", tint = tokens.textPrimary, modifier = Modifier.size(if (isLandscape) 24.dp else 28.dp))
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
                        .size(playBtnSize)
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
                                modifier = Modifier.size(if (isLandscape) 28.dp else 34.dp),
                            )
                        }
                    }
                }

                val nextIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    modifier = Modifier
                        .size(skipBtnSize)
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
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next track (hold for +${app.holdSeekSeconds}s)", tint = tokens.textPrimary, modifier = Modifier.size(if (isLandscape) 24.dp else 28.dp))
                }

                val favIx = remember { MutableInteractionSource() }
                GlassIconPill(
                    prominentTint = if (track?.isFavorite == true) tokens.accent else null,
                    modifier = Modifier.size(auxTransportSize).pressScale(favIx),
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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = if (isLandscape) 16.dp else 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            topBarContent()

            if (isLandscape) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 4.dp),
                ) {
                    artworkSlotContent(
                        Modifier
                            .weight(0.44f)
                            .fillMaxHeight()
                            .padding(vertical = 4.dp),
                    )
                    Column(
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(0.56f)
                            .fillMaxHeight(),
                    ) {
                        controlsDeckContent()
                    }
                }
            } else {
                artworkSlotContent(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 6.dp),
                )
                controlsDeckContent()
            }
        }

        // Squeeze-animated floating A-B Repeat card (symmetric enter & exit)
        AnimatedVisibility(
            visible = state.abRepeat.visible,
            enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), initialScale = 0.82f, motionMode = motionMode),
            exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), targetScale = 0.82f, motionMode = motionMode),
            modifier = if (isLandscape) {
                Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(end = 18.dp, bottom = 76.dp)
            } else {
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 178.dp)
            },
        ) {
            AbRepeatCard(
                ab = state.abRepeat,
                onSetA = actions::onSetAbPointA,
                onSetB = actions::onSetAbPointB,
                onClear = actions::onClearAbPoints,
                onDismiss = actions::onToggleAbCard,
            )
        }

        // Floating squeeze-animated Sleep Timer overlay (two sections: By Time & By Songs + live countdown)
        ThemedFloatingOverlay(
            visible = showSleepSheet,
            onDismiss = { showSleepSheet = false },
            anchor = Alignment.BottomCenter,
            maxWidthDp = 380,
        ) {
            SleepTimerSheetContent(
                sleepState = state.sleepTimerState,
                onStartDuration = { mins, finishTrack ->
                    actions.onStartSleepDuration(mins, finishTrack)
                },
                onStartTracks = { tracksCount ->
                    actions.onStartSleepTracks(tracksCount)
                },
                onToggleFinishTrack = actions::onSetSleepFinishTrack,
                onSelectFadeOutSec = actions::onSelectSleepFadeOutSec,
                onCancel = actions::onCancelSleepTimer,
            )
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
    modifier: Modifier = Modifier,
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

    Column(modifier = modifier.fillMaxWidth()) {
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
    prevTrack: TrackItem?,
    prevCoverArt: ImageBitmap?,
    nextTrack: TrackItem?,
    nextCoverArt: ImageBitmap?,
    committedPeekTrack: TrackItem?,
    committedPeekArt: ImageBitmap?,
    spectrumBands: List<Float>,
    isPlaying: Boolean,
    effectiveFullBleed: Boolean,
    isLandscape: Boolean = false,
    showVisualizer: Boolean,
    trackNavDir: Int,
    skipNextTrackCoverAnim: Boolean,
    preBlurredCover: ImageBitmap?,
    vinylPeekProgress: () -> Float,
    blurThroughProgress: () -> Float,
    baseSwipeFraction: () -> Float,
    peekSwipeFraction: () -> Float,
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
    val coverCornerShapes = remember { Array(31) { RoundedCornerShape(it.dp) } }
    val curCornerIdx = lerp(30.dp, 0.dp, clampedT).value.toInt().coerceIn(0, 30)
    val curCornerShape = coverCornerShapes[curCornerIdx]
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
                shape = curCornerShape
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
                .drawWithCache {
                    val maskBrush = if (clampedT > 0.02f) {
                        if (isLandscape) {
                            Brush.horizontalGradient(
                                0.0f to Color.Black,
                                0.66f to Color.Black,
                                0.88f to Color.Black.copy(alpha = 1f - 0.65f * clampedT),
                                1.0f to Color.Black.copy(alpha = 1f - clampedT),
                            )
                        } else {
                            Brush.verticalGradient(
                                0.0f to Color.Black,
                                0.62f to Color.Black,
                                0.88f to Color.Black.copy(alpha = 1f - 0.65f * clampedT),
                                1.0f to Color.Black.copy(alpha = 1f - clampedT),
                            )
                        }
                    } else {
                        null
                    }
                    onDrawWithContent {
                        drawContent()
                        if (maskBrush != null) {
                            drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                        }
                    }
                },
        ) {
            // Procedural spinning vinyl disc peek behind sliding sleeves (fires for BOTH button skip AND live swipe!)
            if (motionMode == MotionMode.FULL && app.trackTransitionStyle == TrackTransitionStyle.SLEEVE_SLIDE) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val swipe = baseSwipeFraction()
                            val vProg = if (abs(swipe) > 0.005f) abs(swipe).coerceIn(0f, 1f) else vinylPeekProgress()
                            val dir = if (abs(swipe) > 0.005f) (if (swipe < 0f) 1 else -1) else trackNavDir
                            val peekFactor = if (vProg > 0.005f && vProg < 0.995f) sin(vProg * PI).toFloat() else 0f
                            alpha = peekFactor
                            translationX = dir * size.width * 0.16f * peekFactor
                            rotationZ = dir * vProg * 210f
                        },
                ) {
                    val swipe = baseSwipeFraction()
                    if (abs(swipe) > 0.005f || vinylPeekProgress() > 0.005f) {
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
            val coverSnapshot = remember(track?.id, track?.path, track?.title, track?.album, track?.artwork) {
                CoverSnapshot(
                    id = track?.id,
                    path = track?.path,
                    title = track?.title,
                    album = track?.album,
                    artwork = track?.artwork,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val swipe = baseSwipeFraction()
                        val p = abs(swipe).coerceIn(0f, 1f)
                        if (p <= 0.002f) {
                            alpha = 1f
                            scaleX = 1f
                            scaleY = 1f
                            translationX = 0f
                            renderEffect = null
                        } else if (motionMode != MotionMode.FULL) {
                            alpha = 1f - p
                            scaleX = 1f
                            scaleY = 1f
                            translationX = 0f
                            renderEffect = null
                        } else {
                            val dir = if (swipe < 0f) 1f else -1f // +1 swiping left (next), -1 swiping right (prev)
                            when (trackStyle) {
                                TrackTransitionStyle.CROSS_DISSOLVE -> {
                                    val s = 1f + 0.03f * p
                                    scaleX = s
                                    scaleY = s
                                    translationX = 0f
                                    alpha = (1f - p).coerceIn(0f, 1f)
                                    renderEffect = null
                                }
                                TrackTransitionStyle.DECK_SWIPE -> {
                                    val s = 1f - 0.09f * p
                                    scaleX = s
                                    scaleY = s
                                    translationX = -dir * size.width * p
                                    alpha = (1f - p * 0.85f).coerceIn(0f, 1f)
                                    renderEffect = null
                                }
                                TrackTransitionStyle.SLEEVE_SLIDE -> {
                                    scaleX = 1f
                                    scaleY = 1f
                                    translationX = -dir * size.width * p
                                    alpha = (1f - p * 0.9f).coerceIn(0f, 1f)
                                    renderEffect = null
                                }
                                TrackTransitionStyle.BLUR_THROUGH -> {
                                    val s = 1f + 0.06f * p
                                    scaleX = s
                                    scaleY = s
                                    translationX = 0f
                                    alpha = (1f - p).coerceIn(0f, 1f)
                                    val bPx = sin(p * PI).toFloat().coerceIn(0f, 1f) * 14.dp.toPx()
                                    renderEffect = if (bPx >= 0.75f) BlurEffect(bPx, bPx, TileMode.Clamp) else null
                                }
                            }
                        }
                    },
            ) {
                AnimatedContent(
                    targetState = coverSnapshot,
                    contentKey = { it.id to it.path },
                    transitionSpec = {
                        when {
                            skipNextTrackCoverAnim || motionMode == MotionMode.OFF ->
                                EnterTransition.None togetherWith ExitTransition.None
                            motionMode == MotionMode.REDUCED ->
                                fadeIn(tween(MotionTokens.REDUCED_ENTER_MS, easing = MotionTokens.StandardEasing)) togetherWith
                                    fadeOut(tween(MotionTokens.REDUCED_EXIT_MS, easing = MotionTokens.ExitEasing))

                            else -> when (trackStyle) {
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
                ) { snap ->
                    CoverArtCard(album = snap.album, title = snap.title, artwork = snap.artwork)
                }
            }

            // Live neighbor cover peek rendered strictly during horizontal cover swipes,
            // matching the user's selected TrackTransitionStyle pixel-for-pixel!
            val swipeNow = peekSwipeFraction()
            if (abs(swipeNow) > 0.002f) {
                val action = if (swipeNow < 0f) app.gestureSwipeLeft else app.gestureSwipeRight
                val peekTrack = committedPeekTrack ?: when (action) {
                    CoverGestureAction.NEXT_TRACK -> nextTrack
                    CoverGestureAction.PREV_TRACK -> prevTrack
                    else -> null
                }
                val peekArt = if (committedPeekTrack != null) {
                    committedPeekArt
                } else {
                    when (action) {
                        CoverGestureAction.NEXT_TRACK -> nextCoverArt
                        CoverGestureAction.PREV_TRACK -> prevCoverArt
                        else -> null
                    }
                }
                if (peekTrack != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val swipe = peekSwipeFraction()
                                val p = abs(swipe).coerceIn(0f, 1f)
                                val dir = if (swipe < 0f) 1f else -1f
                                if (motionMode != MotionMode.FULL) {
                                    alpha = p
                                    scaleX = 1f
                                    scaleY = 1f
                                    translationX = 0f
                                    renderEffect = null
                                } else {
                                    when (trackStyle) {
                                        TrackTransitionStyle.CROSS_DISSOLVE -> {
                                            val s = 0.96f + 0.04f * p
                                            scaleX = s
                                            scaleY = s
                                            translationX = 0f
                                            alpha = p
                                            renderEffect = null
                                        }
                                        TrackTransitionStyle.DECK_SWIPE -> {
                                            val s = 0.91f + 0.09f * p
                                            scaleX = s
                                            scaleY = s
                                            translationX = dir * size.width * (1f - p)
                                            alpha = p
                                            renderEffect = null
                                        }
                                        TrackTransitionStyle.SLEEVE_SLIDE -> {
                                            val s = 0.94f + 0.06f * p
                                            scaleX = s
                                            scaleY = s
                                            translationX = dir * size.width * (1f - p)
                                            alpha = p
                                            renderEffect = null
                                        }
                                        TrackTransitionStyle.BLUR_THROUGH -> {
                                            val s = 1.06f - 0.06f * p
                                            scaleX = s
                                            scaleY = s
                                            translationX = 0f
                                            alpha = p
                                            val bPx = sin(p * PI).toFloat().coerceIn(0f, 1f) * 14.dp.toPx()
                                            renderEffect = if (bPx >= 0.75f) BlurEffect(bPx, bPx, TileMode.Clamp) else null
                                        }
                                    }
                                }
                            },
                    ) {
                        CoverArtCard(
                            album = peekTrack.album,
                            title = peekTrack.title,
                            artwork = peekArt ?: peekTrack.artwork,
                        )
                    }
                }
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
            val fullFrameLayers = app.visualizerLayers.filter { it.enabled && !it.style.isHorizonStyle }
            if (showVisualizer && fullFrameLayers.isNotEmpty()) {
                fullFrameLayers.forEach { layer ->
                    key(layer.id) {
                        CavaVisualizer(
                            bands = spectrumBands,
                            style = layer.style,
                            alpha = layer.alpha * vizRevealAlpha,
                            mirrored = false,
                            showPeakCaps = false,
                            liveFromTelemetry = useLiveTelemetry,
                            feedKey = VisualizerFeedKey(layer.backend.wireName, layer.reactivity.wireName),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

private data class CoverSnapshot(
    val id: Long?,
    val path: String?,
    val title: String?,
    val album: String?,
    val artwork: ImageBitmap?,
)

@Composable
private fun CoverArtCard(album: String?, title: String?, artwork: ImageBitmap?) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
        if (artwork != null) {
            Image(
                bitmap = artwork,
                contentDescription = album,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            FallbackCoverArt(
                seedKey = album.orEmpty().ifBlank { title.orEmpty().ifBlank { "kanariv" } },
                title = title.orEmpty().ifBlank { album.orEmpty() },
                compact = false,
                modifier = Modifier.fillMaxSize(),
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
    val hasTimestamps = remember(lines) { lines.any { it.timeMs != null } }
    val activeIdx by remember(lines, hasTimestamps, previewMode, fallbackPositionSec) {
        PlaybackTelemetry.positionSec
            .map { posSec ->
                if (!hasTimestamps) {
                    -1
                } else {
                    val posMs = ((if (previewMode) fallbackPositionSec else posSec) * 1000.0).toLong()
                    lines.indexOfLast { it.timeMs != null && it.timeMs <= posMs + 150L }
                }
            }
            .distinctUntilChanged()
    }.collectAsState(
        initial = if (!hasTimestamps) {
            -1
        } else {
            val posMs = (fallbackPositionSec * 1000.0).toLong()
            lines.indexOfLast { it.timeMs != null && it.timeMs <= posMs + 150L }
        },
    )

    val listState = rememberLazyListState()
    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0 && !listState.isScrollInProgress) {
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
                itemsIndexed(lines, key = { idx, line -> "${line.timeMs ?: -1L}_$idx" }) { index, line ->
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
internal fun LiveAudioAnalysisSheet(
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
            SheetDragHandle(modifier = Modifier.align(Alignment.CenterHorizontally))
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
                    text = "Play a track to see live loudness, tempo, and frequency stats.",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                // Onset badges row (Kick / Snare / Hi-Hat)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    for (idx in 0..2) {
                        val name = when (idx) {
                            0 -> "Kick"
                            1 -> "Snare"
                            else -> "Hi-Hat"
                        }
                        val lit = when (idx) {
                            0 -> kickLit
                            1 -> snareLit
                            else -> hatLit
                        }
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
private fun SleepTimerSheetContent(
    sleepState: SleepTimerState,
    onStartDuration: (Int, Boolean) -> Unit,
    onStartTracks: (Int) -> Unit,
    onToggleFinishTrack: (Boolean) -> Unit,
    onSelectFadeOutSec: (Int) -> Unit = {},
    onCancel: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val haptics = LocalHapticFeedback.current
    val daemonRemSec by PlaybackTelemetry.sleepRemainingSec.collectAsState()
    var displayRemSec by remember { mutableLongStateOf(daemonRemSec) }
    LaunchedEffect(daemonRemSec, sleepState.mode) {
        displayRemSec = daemonRemSec
        if (sleepState.mode == "duration" && displayRemSec > 0L) {
            while (displayRemSec > 0L) {
                delay(1000L)
                displayRemSec = (displayRemSec - 1L).coerceAtLeast(0L)
            }
        }
    }

    var customMinutes by remember(sleepState.targetMinutes) {
        mutableIntStateOf(sleepState.targetMinutes.coerceIn(5, 180))
    }
    var customTracks by remember(sleepState.targetTracks) {
        mutableIntStateOf(sleepState.targetTracks.coerceIn(1, 20))
    }

    val minutePresets = listOf(15, 30, 45, 60)
    val trackPresets = listOf(1, 2, 3, 5)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetDragHandle(modifier = Modifier.align(Alignment.CenterHorizontally))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Fade-out",
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textMuted,
            )
            Spacer(Modifier.weight(1f))
            listOf(0 to "Off", 10 to "10s", 15 to "15s", 30 to "30s").forEach { (sec, label) ->
                val selected = sleepState.fadeOutSec == sec
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (selected) tokens.accent else null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectFadeOutSec(sec)
                    },
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) tokens.accent else tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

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
            if (sleepState.isActive) {
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = tokens.accent,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCancel()
                    },
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(
                        text = "Turn Off",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.accent,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        }

        // Live countdown card when timer is active
        if (sleepState.isActive) {
            GlassSurface(
                shape = tokens.cardShape,
                prominentTint = tokens.accent,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val primaryReadout = when (sleepState.mode) {
                        "duration" -> formatDuration(displayRemSec.toDouble())
                        "end_of_track" -> "End of current song"
                        "tracks" -> {
                            val rem = sleepState.remainingTracks.coerceAtLeast(1)
                            "$rem ${if (rem == 1) "song" else "songs"} left"
                        }
                        else -> "Active"
                    }
                    val subtitle = when {
                        sleepState.mode == "duration" && sleepState.finishTrack ->
                            "Will finish the active song before pausing"
                        sleepState.mode == "duration" ->
                            "Playback pauses when the timer reaches 0:00"
                        sleepState.mode == "end_of_track" && sleepState.finishTrack ->
                            "Timer ended · finishing current song"
                        else ->
                            "Playback pauses automatically after countdown"
                    }
                    Text(
                        text = primaryReadout,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = tokens.accent,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textMuted,
                    )
                }
            }
        }

        // Section 1: By Time (Minutes)
        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "By Time",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    minutePresets.forEach { mins ->
                        val isSelected = sleepState.mode == "duration" && sleepState.targetMinutes == mins
                        SleepPresetPill(
                            label = "${mins}m",
                            selected = isSelected,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                customMinutes = mins
                                onStartDuration(mins, sleepState.finishTrack)
                            },
                        )
                    }
                }
                KanarivSliderRow(
                    label = "Custom duration",
                    value = customMinutes.toFloat(),
                    range = 5f..180f,
                    step = 5f,
                    defaultValue = 30f,
                    valueText = "$customMinutes min",
                    onValueChange = { customMinutes = it.roundToInt().coerceIn(5, 180) },
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "Finish current track",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = tokens.textPrimary,
                        )
                        Text(
                            text = "Let the song finish when time runs out",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textMuted,
                        )
                    }
                    KanarivSwitch(
                        checked = sleepState.finishTrack,
                        onCheckedChange = onToggleFinishTrack,
                    )
                }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = tokens.accent,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onStartDuration(customMinutes, sleepState.finishTrack)
                    },
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                ) {
                    Text(
                        text = "Start $customMinutes min timer",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.accent,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Section 2: By Songs (Tracks)
        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "By Songs",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    trackPresets.forEach { count ->
                        val isSelected = (sleepState.mode == "tracks" || sleepState.mode == "end_of_track") &&
                            sleepState.targetTracks == count
                        SleepPresetPill(
                            label = if (count == 1) "1 song" else "$count",
                            selected = isSelected,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                customTracks = count
                                onStartTracks(count)
                            },
                        )
                    }
                }
                KanarivSliderRow(
                    label = "Custom songs",
                    value = customTracks.toFloat(),
                    range = 1f..20f,
                    step = 1f,
                    defaultValue = 3f,
                    valueText = "$customTracks ${if (customTracks == 1) "song" else "songs"}",
                    onValueChange = { customTracks = it.roundToInt().coerceIn(1, 20) },
                )
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = tokens.accent,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onStartTracks(customTracks)
                    },
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                ) {
                    Text(
                        text = if (customTracks == 1) "Stop after current song" else "Stop after $customTracks songs",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.accent,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun SleepPresetPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        prominentTint = if (selected) tokens.accent else null,
        onClick = onClick,
        modifier = modifier.height(38.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) tokens.accent else tokens.textPrimary,
            textAlign = TextAlign.Center,
        )
    }
}
