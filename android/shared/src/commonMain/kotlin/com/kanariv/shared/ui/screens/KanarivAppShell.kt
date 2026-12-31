package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.background
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivBackdrop
import com.kanariv.shared.ui.components.KanarivBrandLockup
import com.kanariv.shared.ui.components.SheetDragHandle
import com.kanariv.shared.ui.components.ThemedDialog
import com.kanariv.shared.ui.components.ThemedFloatingOverlay
import com.kanariv.shared.ui.components.TrackMenuSource
import com.kanariv.shared.ui.components.TrackOptionsRequest
import com.kanariv.shared.ui.components.TrackOptionsSheet
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.LibraryCollection
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.NavigationTransitionStyle
import kotlin.math.abs

/**
 * Shared top-level navigation shell hosting backdrop, compact squeeze-animated Floating Top Menu,
 * bidirectional swipe navigation (`[Queue] <-> [Now Playing] <-> [Library]`),
 * squeeze-into-dock hero transitions, floating Audio Info sheet, and themed dialogs.
 */
@Composable
fun KanarivAppShell(
    state: KanarivUiState,
    onNavigate: (AppScreen) -> Unit,
    nowPlayingActions: NowPlayingActions,
    queueActions: QueueActions,
    libraryActions: LibraryActions,
    eqActions: EqActions,
    settingsActions: SettingsActions,
    onDismissInspectedTrack: () -> Unit,
    onToggleInspectedFavorite: (Long) -> Unit,
    onRateInspectedTrack: (Long, Int) -> Unit,
    onSaveInspectedTags: (Long, TagEditPayload) -> Unit,
    onPickInspectedCover: (Long) -> Unit = {},
    onClearInspectedCover: (Long) -> Unit = {},
    showBookmarkDialog: Boolean,
    onDismissBookmarkDialog: () -> Unit,
    onSaveBookmark: (String) -> Unit,
    showLyricsEditor: Boolean,
    onDismissLyricsEditor: () -> Unit,
    onSaveLyrics: (String) -> Unit,
    onRemoveLyrics: () -> Unit,
    onStopPreview: () -> Unit = {},
    showLiveAnalysis: Boolean = false,
    onToggleLiveAnalysis: () -> Unit = {},
    onDismissLiveAnalysis: () -> Unit = {},
    onAddTrackToQueue: (track: TrackItem, qid: Long?, playNext: Boolean) -> Unit = { track, _, _ -> libraryActions.onQueueTrack(track) },
    onCreateQueueAndAdd: (name: String, track: TrackItem) -> Unit = { name, _ -> queueActions.onCreateQueue(name) },
    onCreatePlaylistAndAdd: (name: String, track: TrackItem) -> Unit = { name, _ -> libraryActions.onCreatePlaylist(name, "") },
    onRateAnyTrack: (Long, Int) -> Unit = { id, rating -> onRateInspectedTrack(id, rating) },
    onGoToArtist: (String) -> Unit = {},
    onGoToAlbum: (String) -> Unit = {},
    onRemoveTrackFromQueue: (TrackItem, Int?) -> Unit = { _, idx ->
        if (idx != null) queueActions.onRemoveTrack(idx) else nowPlayingActions.onRemoveCurrentFromQueue()
    },
    onRemoveTrackFromPlaylist: (Long, TrackItem) -> Unit = { _, _ -> },
    onRegisterShellBackHandler: ((() -> Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var showTopMenu by remember { mutableStateOf(false) }
    var dockSettingsSection by remember { mutableStateOf<FloatingDockSection?>(null) }
    var showDockResetConfigConfirm by remember { mutableStateOf(false) }
    var trackOptionsRequest by remember { mutableStateOf<TrackOptionsRequest?>(null) }
    var screenBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    val effectiveLiveAnalysis = showLiveAnalysis
    val latestOnNavigate by rememberUpdatedState(onNavigate)
    val latestOnDismissLiveAnalysis by rememberUpdatedState(onDismissLiveAnalysis)
    SideEffect {
        onRegisterShellBackHandler?.invoke {
            when {
                showDockResetConfigConfirm -> { showDockResetConfigConfirm = false; true }
                dockSettingsSection != null -> { dockSettingsSection = null; true }
                showTopMenu -> { showTopMenu = false; true }
                trackOptionsRequest != null -> { trackOptionsRequest = null; true }
                effectiveLiveAnalysis -> {
                    latestOnDismissLiveAnalysis()
                    true
                }
                screenBackHandler?.invoke() == true -> true
                else -> false
            }
        }
    }
    val motionMode = LocalMotionMode.current
    val tokens = LocalKanarivTokens.current
    val app = tokens.appearance

    // Dismiss active preview and resume queue playback when switching tabs.
    var prevScreenForPreview by remember { mutableStateOf(state.activeScreen) }
    LaunchedEffect(state.activeScreen) {
        if (state.activeScreen != prevScreenForPreview) {
            prevScreenForPreview = state.activeScreen
            if (!state.previewingTrackPath.isNullOrBlank()) {
                onStopPreview()
            }
        }
    }

    // Lightweight GPU optical veil pulse during Liquid Blur navigation transitions (zero live blur cost).
    val navVeilPulse = remember { Animatable(0f) }
    var lastScreenForVeil by remember { mutableStateOf(state.activeScreen) }

    // Interactive scrubbable tab-transition state (Queue <-> Now Playing <-> Library, plus Mini-Player swipe-up).
    val coroutineScope = rememberCoroutineScope()
    val nowPlayingGestureZones = remember { NowPlayingGestureZones() }
    val interactiveProgress = remember { Animatable(0f) }
    var interactiveFrom by remember { mutableStateOf<AppScreen?>(null) }
    var interactiveTarget by remember { mutableStateOf<AppScreen?>(null) }
    var interactiveSettling by remember { mutableStateOf(false) }
    var skipNavTarget by remember { mutableStateOf<AppScreen?>(null) }
    // Crucially: stop applying outgoing/incoming GPU transforms synchronously on the exact frame
    // state.activeScreen flips to interactiveTarget so there is ZERO 1-frame alpha=0 flicker!
    val isInteractiveTransition = interactiveFrom != null &&
        interactiveTarget != null &&
        state.activeScreen != interactiveTarget

    // Interactive scrubbable Top-Edge Pull-Down -> Floating Settings & About Dock.
    val topMenuProgress = remember { Animatable(0f) }
    var topMenuScrubbing by remember { mutableStateOf(false) }
    var topMenuSettling by remember { mutableStateOf(false) }
    var skipTopMenuEnter by remember { mutableStateOf(false) }

    LaunchedEffect(state.activeScreen, motionMode, app.navOpticalVeilAlpha) {
        if (interactiveTarget != null && state.activeScreen == interactiveTarget) {
            interactiveFrom = null
            interactiveTarget = null
            interactiveSettling = false
            interactiveProgress.snapTo(0f)
        }
        if (state.activeScreen != lastScreenForVeil) {
            lastScreenForVeil = state.activeScreen
            if (skipNavTarget == state.activeScreen) {
                skipNavTarget = null
                navVeilPulse.snapTo(0f)
            } else if (motionMode == MotionMode.FULL && app.navOpticalVeilAlpha > 0.02f) {
                navVeilPulse.snapTo(0f)
                navVeilPulse.animateTo(1f, tween(135, easing = MotionTokens.StandardEasing))
                navVeilPulse.animateTo(0f, tween(210, easing = MotionTokens.ExpressiveEasing))
            } else {
                navVeilPulse.snapTo(0f)
            }
        }
    }

    LaunchedEffect(showTopMenu) {
        if (showTopMenu && topMenuScrubbing) {
            topMenuScrubbing = false
            topMenuSettling = false
            topMenuProgress.snapTo(0f)
        }
        if (!showTopMenu) {
            skipTopMenuEnter = false
        }
    }

    val openMenu: () -> Unit = { showTopMenu = true }
    val wrappedNow = remember(nowPlayingActions, libraryActions, state.currentTrack) {
        object : NowPlayingActions by nowPlayingActions {
            override fun onOpenDrawer() = openMenu()
            override fun onAddFolder() = libraryActions.onAddFolder()
            override fun onOpenTrackOptions() {
                state.currentTrack?.let { cur ->
                    trackOptionsRequest = TrackOptionsRequest(track = cur, source = TrackMenuSource.NOW_PLAYING)
                }
            }
        }
    }
    val wrappedQueue = remember(queueActions) {
        object : QueueActions by queueActions {
            override fun onOpenMenu() = openMenu()
            override fun onOpenTrackOptions(track: TrackItem, queueIndex: Int) {
                trackOptionsRequest = TrackOptionsRequest(
                    track = track,
                    source = TrackMenuSource.QUEUE,
                    queueIndex = queueIndex,
                )
            }
        }
    }
    val wrappedLib = remember(libraryActions) {
        object : LibraryActions by libraryActions {
            override fun onOpenDrawer() = openMenu()
            override fun onOpenTrackOptions(track: TrackItem, playlistId: Long?) {
                trackOptionsRequest = TrackOptionsRequest(
                    track = track,
                    source = TrackMenuSource.LIBRARY,
                    playlistId = playlistId,
                )
            }
        }
    }
    val wrappedEq = remember(eqActions) {
        object : EqActions by eqActions {
            override fun onOpenMenu() = openMenu()
        }
    }
    val wrappedSettings = remember(settingsActions) {
        object : SettingsActions by settingsActions {
            override fun onOpenMenu() = openMenu()
        }
    }

    val density = LocalDensity.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val topZonePx = with(density) { 120.dp.toPx() }
    val triggerDragPx = with(density) { 56.dp.toPx() }
    val horizLockSlopPx = with(density) { 16.dp.toPx() }
    val bottomDockSafePx = with(density) { 110.dp.toPx() }
    val fullBleedTopSafePx = with(density) { 76.dp.toPx() }
    val minFullTravelPx = with(density) { 210.dp.toPx() }
    val flingCommitVelPx = with(density) { 440.dp.toPx() }
    val flingCancelVelPx = with(density) { 340.dp.toPx() }
    val maxScrubBlurPx = with(density) { 10.dp.toPx() }

    val anyOverlayOpen = showTopMenu ||
        trackOptionsRequest != null ||
        state.inspectedTrack != null ||
        effectiveLiveAnalysis ||
        showBookmarkDialog ||
        showLyricsEditor

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(
                state.activeScreen,
                state.activeCollection,
                anyOverlayOpen,
                motionMode,
                topZonePx,
                triggerDragPx,
                horizLockSlopPx,
            ) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (anyOverlayOpen || interactiveSettling || topMenuSettling) return@awaitEachGesture
                    val activeScreen = state.activeScreen
                    val startPos = down.position
                    val inTopZone = startPos.y <= topZonePx
                    val inBottomDockZone = startPos.y >= (size.height - bottomDockSafePx)
                    val inMostPlayedPager = activeScreen == AppScreen.LIBRARY &&
                        state.activeCollection == LibraryCollection.MOST_PLAYED
                    val canMiniPlayerSwipeUp = (activeScreen == AppScreen.QUEUE || activeScreen == AppScreen.LIBRARY) &&
                        inBottomDockZone

                    val excludedOnNowPlaying = if (activeScreen == AppScreen.NOW_PLAYING) {
                        val rootPt = Offset(
                            nowPlayingGestureZones.rootTopLeft.x + startPos.x,
                            nowPlayingGestureZones.rootTopLeft.y + startPos.y,
                        )
                        val inWaveform = nowPlayingGestureZones.waveformBounds?.contains(rootPt) == true
                        val inCover = if (nowPlayingGestureZones.coverGesturesEnabled && !nowPlayingGestureZones.showLyrics) {
                            if (nowPlayingGestureZones.isFullBleed) {
                                startPos.y > fullBleedTopSafePx && startPos.y < size.height * 0.54f
                            } else {
                                nowPlayingGestureZones.cardSlotBounds?.contains(rootPt) == true
                            }
                        } else {
                            false
                        }
                        inWaveform || inCover
                    } else {
                        false
                    }

                    val canTabSwipe = when (activeScreen) {
                        AppScreen.NOW_PLAYING -> !excludedOnNowPlaying
                        AppScreen.QUEUE -> !inBottomDockZone
                        AppScreen.LIBRARY -> !inBottomDockZone && !inMostPlayedPager
                        else -> false
                    }

                    // Gesture mode: 0 = undecided, 1 = horizontal tab scrub, 2 = top-edge menu scrub, 3 = mini-player swipe-up scrub
                    var gestureMode = 0
                    var lockedVerticalOther = false
                    var lockOriginX = startPos.x
                    var lockOriginY = startPos.y
                    var activeTarget: AppScreen? = null
                    var lastSignedDelta = 0f
                    var lastProgress = 0f
                    var lastEventTimeMs = down.uptimeMillis
                    var smoothedVelPxPerSec = 0f
                    val fullTravelPx = (size.width * 0.72f).coerceAtLeast(minFullTravelPx)
                    val topMenuTravelPx = (size.height * 0.30f).coerceAtLeast(180f)
                    val miniDockTravelPx = (size.height * 0.38f).coerceAtLeast(220f)

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            when (gestureMode) {
                                1, 3 -> {
                                    change.consume()
                                    val target = activeTarget
                                    if (target != null) {
                                        val commit = (lastProgress >= 0.32f && smoothedVelPxPerSec > -flingCancelVelPx) ||
                                            (lastProgress >= 0.12f && smoothedVelPxPerSec >= flingCommitVelPx)
                                        interactiveSettling = true
                                        coroutineScope.launch {
                                            if (commit) {
                                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                                if (motionMode == MotionMode.OFF) {
                                                    interactiveProgress.snapTo(1f)
                                                } else {
                                                    interactiveProgress.animateTo(
                                                        1f,
                                                        spring(dampingRatio = 0.92f, stiffness = 460f),
                                                    )
                                                }
                                                skipNavTarget = target
                                                latestOnNavigate(target)
                                                delay(64)
                                                if (interactiveTarget == target) {
                                                    interactiveFrom = null
                                                    interactiveTarget = null
                                                    interactiveSettling = false
                                                    interactiveProgress.snapTo(0f)
                                                }
                                            } else {
                                                if (motionMode == MotionMode.OFF) {
                                                    interactiveProgress.snapTo(0f)
                                                } else {
                                                    interactiveProgress.animateTo(
                                                        0f,
                                                        spring(dampingRatio = 0.88f, stiffness = 520f),
                                                    )
                                                }
                                                interactiveFrom = null
                                                interactiveTarget = null
                                                interactiveSettling = false
                                            }
                                        }
                                    }
                                }
                                2 -> {
                                    change.consume()
                                    val commit = (lastProgress >= 0.28f && smoothedVelPxPerSec > -flingCancelVelPx) ||
                                        (lastProgress >= 0.10f && smoothedVelPxPerSec >= flingCommitVelPx)
                                    topMenuSettling = true
                                    coroutineScope.launch {
                                        if (commit) {
                                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                            if (motionMode == MotionMode.OFF) {
                                                topMenuProgress.snapTo(1f)
                                            } else {
                                                topMenuProgress.animateTo(
                                                    1f,
                                                    spring(dampingRatio = 0.90f, stiffness = 480f),
                                                )
                                            }
                                            skipTopMenuEnter = true
                                            showTopMenu = true
                                            delay(64)
                                            if (topMenuScrubbing) {
                                                topMenuScrubbing = false
                                                topMenuSettling = false
                                                topMenuProgress.snapTo(0f)
                                            }
                                        } else {
                                            if (motionMode == MotionMode.OFF) {
                                                topMenuProgress.snapTo(0f)
                                            } else {
                                                topMenuProgress.animateTo(
                                                    0f,
                                                    spring(dampingRatio = 0.88f, stiffness = 520f),
                                                )
                                            }
                                            topMenuScrubbing = false
                                            topMenuSettling = false
                                        }
                                    }
                                }
                            }
                            break
                        }

                        val dx = change.position.x - startPos.x
                        val dy = change.position.y - startPos.y

                        if (gestureMode == 0 && !lockedVerticalOther) {
                            // 1. Top-edge pull-down -> interactive scrubbable Floating Settings Dock
                            if (inTopZone && dy > horizLockSlopPx && dy > abs(dx) * 1.35f) {
                                gestureMode = 2
                                lockOriginY = change.position.y
                                lastSignedDelta = 0f
                                lastProgress = 0f
                                lastEventTimeMs = change.uptimeMillis
                                smoothedVelPxPerSec = 0f
                                topMenuScrubbing = true
                                change.consume()
                            } else if (canMiniPlayerSwipeUp && dy < -horizLockSlopPx && abs(dy) > abs(dx) * 1.35f) {
                                // 2. Bottom Mini-Player Dock swipe-up -> interactive bloom to Now Playing
                                gestureMode = 3
                                lockOriginY = change.position.y
                                activeTarget = AppScreen.NOW_PLAYING
                                lastSignedDelta = 0f
                                lastProgress = 0f
                                lastEventTimeMs = change.uptimeMillis
                                smoothedVelPxPerSec = 0f
                                interactiveFrom = activeScreen
                                interactiveTarget = AppScreen.NOW_PLAYING
                                change.consume()
                            } else if (canTabSwipe) {
                                val candidateTarget = when {
                                    activeScreen == AppScreen.NOW_PLAYING && dx > 0f -> AppScreen.QUEUE
                                    activeScreen == AppScreen.NOW_PLAYING && dx < 0f -> AppScreen.LIBRARY
                                    activeScreen == AppScreen.QUEUE && dx < 0f -> AppScreen.NOW_PLAYING
                                    activeScreen == AppScreen.LIBRARY && dx > 0f -> AppScreen.NOW_PLAYING
                                    else -> null
                                }
                                if (abs(dy) > horizLockSlopPx && abs(dy) > abs(dx) * 1.25f) {
                                    lockedVerticalOther = true
                                } else if (candidateTarget != null && abs(dx) > horizLockSlopPx && abs(dx) > abs(dy) * 1.35f) {
                                    gestureMode = 1
                                    lockOriginX = change.position.x
                                    activeTarget = candidateTarget
                                    lastSignedDelta = 0f
                                    lastProgress = 0f
                                    lastEventTimeMs = change.uptimeMillis
                                    smoothedVelPxPerSec = 0f
                                    interactiveFrom = activeScreen
                                    interactiveTarget = candidateTarget
                                    change.consume()
                                }
                            }
                        }

                        when (gestureMode) {
                            1 -> {
                                change.consume()
                                val travelDx = change.position.x - lockOriginX
                                if (activeScreen == AppScreen.NOW_PLAYING) {
                                    val switched = when {
                                        travelDx > 2f -> AppScreen.QUEUE
                                        travelDx < -2f -> AppScreen.LIBRARY
                                        else -> activeTarget
                                    }
                                    if (switched != null && switched != activeTarget) {
                                        activeTarget = switched
                                        interactiveTarget = switched
                                        lastSignedDelta = 0f
                                        smoothedVelPxPerSec = 0f
                                    }
                                }
                                val target = activeTarget ?: continue
                                val signedDx = when {
                                    activeScreen == AppScreen.NOW_PLAYING && target == AppScreen.QUEUE -> travelDx
                                    activeScreen == AppScreen.NOW_PLAYING && target == AppScreen.LIBRARY -> -travelDx
                                    activeScreen == AppScreen.QUEUE -> -travelDx
                                    else -> travelDx
                                }
                                val dtMs = (change.uptimeMillis - lastEventTimeMs).coerceAtLeast(1L)
                                val instVel = ((signedDx - lastSignedDelta) / dtMs) * 1000f
                                smoothedVelPxPerSec = smoothedVelPxPerSec * 0.6f + instVel * 0.4f
                                lastSignedDelta = signedDx
                                lastEventTimeMs = change.uptimeMillis
                                lastProgress = (signedDx / fullTravelPx).coerceIn(0f, 1f)
                                coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    interactiveProgress.snapTo(lastProgress)
                                }
                            }
                            2 -> {
                                change.consume()
                                val signedDy = change.position.y - lockOriginY
                                val dtMs = (change.uptimeMillis - lastEventTimeMs).coerceAtLeast(1L)
                                val instVel = ((signedDy - lastSignedDelta) / dtMs) * 1000f
                                smoothedVelPxPerSec = smoothedVelPxPerSec * 0.6f + instVel * 0.4f
                                lastSignedDelta = signedDy
                                lastEventTimeMs = change.uptimeMillis
                                lastProgress = (signedDy / topMenuTravelPx).coerceIn(0f, 1f)
                                coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    topMenuProgress.snapTo(lastProgress)
                                }
                            }
                            3 -> {
                                change.consume()
                                val signedUp = lockOriginY - change.position.y
                                val dtMs = (change.uptimeMillis - lastEventTimeMs).coerceAtLeast(1L)
                                val instVel = ((signedUp - lastSignedDelta) / dtMs) * 1000f
                                smoothedVelPxPerSec = smoothedVelPxPerSec * 0.6f + instVel * 0.4f
                                lastSignedDelta = signedUp
                                lastEventTimeMs = change.uptimeMillis
                                lastProgress = (signedUp / miniDockTravelPx).coerceIn(0f, 1f)
                                coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    interactiveProgress.snapTo(lastProgress)
                                }
                            }
                        }
                    }
                }
            },
    ) {
        KanarivBackdrop(
            coverBitmap = state.currentTrack?.artwork,
            seedKey = state.currentTrack?.album ?: "kanariv",
        )

        val dockOrigin = TransformOrigin(0.5f, 0.94f)
        val islandOrigin = TransformOrigin(0.5f, 0.95f)
        val liftOrigin = TransformOrigin(0.5f, 0.85f)
        val navStyle = app.navTransitionStyle
        val scrubBlurStrength = when {
            motionMode != MotionMode.FULL -> 0f
            navStyle == NavigationTransitionStyle.LIQUID_BLUR_LIFT -> 1f
            app.navOpticalVeilAlpha > 0.02f -> app.navOpticalVeilAlpha
            else -> 0f
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = state.activeScreen,
                modifier = Modifier
                    .fillMaxSize()
                    .interactiveTabLayer(
                        active = isInteractiveTransition,
                        isIncoming = false,
                        from = interactiveFrom,
                        target = interactiveTarget,
                        progressProvider = { interactiveProgress.value },
                        navStyle = navStyle,
                        motionMode = motionMode,
                        maxBlurPx = maxScrubBlurPx * scrubBlurStrength,
                        dockOrigin = dockOrigin,
                        islandOrigin = islandOrigin,
                        liftOrigin = liftOrigin,
                    ),
                transitionSpec = {
                    when {
                        targetState == skipNavTarget || motionMode == MotionMode.OFF ->
                            EnterTransition.None togetherWith ExitTransition.None
                        motionMode == MotionMode.REDUCED ->
                            fadeIn(tween(MotionTokens.REDUCED_ENTER_MS, easing = MotionTokens.StandardEasing)) togetherWith
                                fadeOut(tween(MotionTokens.REDUCED_EXIT_MS, easing = MotionTokens.ExitEasing))

                        else -> {
                        val leavingNP = initialState == AppScreen.NOW_PLAYING &&
                            (targetState == AppScreen.QUEUE || targetState == AppScreen.LIBRARY)
                        val returningNP = targetState == AppScreen.NOW_PLAYING &&
                            (initialState == AppScreen.QUEUE || initialState == AppScreen.LIBRARY)
                        val dir = when {
                            targetState == AppScreen.QUEUE || initialState == AppScreen.LIBRARY -> -1
                            else -> 1
                        }

                        when {
                            leavingNP -> when (navStyle) {
                                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE ->
                                    (slideInHorizontally(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing)) { dir * it / 3 } +
                                        scaleIn(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing), initialScale = 0.95f) +
                                        fadeIn(tween(MotionTokens.PAGE_MS, easing = MotionTokens.StandardEasing))) togetherWith
                                        (scaleOut(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExitEasing), targetScale = 0.24f, transformOrigin = dockOrigin) +
                                            slideOutVertically(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExitEasing)) { it / 4 } +
                                            fadeOut(tween(MotionTokens.BASE_MS, easing = MotionTokens.ExitEasing)))

                                NavigationTransitionStyle.DYNAMIC_ISLAND_MORPH ->
                                    (slideInHorizontally(tween(300, easing = MotionTokens.ExpressiveEasing)) { dir * it / 6 } +
                                        scaleIn(tween(300, easing = MotionTokens.ExpressiveEasing), initialScale = 0.96f) +
                                        fadeIn(tween(260, easing = MotionTokens.StandardEasing))) togetherWith
                                        (scaleOut(tween(280, easing = MotionTokens.ExitEasing), targetScale = 0.18f, transformOrigin = islandOrigin) +
                                            slideOutVertically(tween(280, easing = MotionTokens.ExitEasing)) { it / 5 } +
                                            fadeOut(tween(220, easing = MotionTokens.ExitEasing)))

                                NavigationTransitionStyle.LIQUID_BLUR_LIFT ->
                                    (slideInHorizontally(tween(310, easing = MotionTokens.ExpressiveEasing)) { dir * it / 10 } +
                                        scaleIn(tween(310, easing = MotionTokens.ExpressiveEasing), initialScale = 1.04f) +
                                        fadeIn(tween(280, easing = MotionTokens.StandardEasing))) togetherWith
                                        (scaleOut(tween(270, easing = MotionTokens.ExitEasing), targetScale = 0.76f, transformOrigin = liftOrigin) +
                                            slideOutVertically(tween(270, easing = MotionTokens.ExitEasing)) { it / 10 } +
                                            fadeOut(tween(230, easing = MotionTokens.ExitEasing)))

                                NavigationTransitionStyle.ELASTIC_CAPSULE_WARP ->
                                    (slideInHorizontally(tween(280, easing = MotionTokens.ExpressiveEasing)) { dir * it / 4 } +
                                        scaleIn(tween(280, easing = MotionTokens.ExpressiveEasing), initialScale = 0.94f) +
                                        fadeIn(tween(230, easing = MotionTokens.StandardEasing))) togetherWith
                                        (scaleOut(tween(250, easing = MotionTokens.ExitEasing), targetScale = 0.28f, transformOrigin = dockOrigin) +
                                            slideOutVertically(tween(250, easing = MotionTokens.ExitEasing)) { it / 4 } +
                                            fadeOut(tween(200, easing = MotionTokens.ExitEasing)))
                            }

                            returningNP -> when (navStyle) {
                                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE ->
                                    (scaleIn(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing), initialScale = 0.24f, transformOrigin = dockOrigin) +
                                        slideInVertically(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing)) { it / 4 } +
                                        fadeIn(tween(MotionTokens.BASE_MS, easing = MotionTokens.StandardEasing))) togetherWith
                                        (slideOutHorizontally(tween(MotionTokens.BASE_MS, easing = MotionTokens.ExitEasing)) { -dir * it / 3 } +
                                            scaleOut(tween(MotionTokens.BASE_MS, easing = MotionTokens.ExitEasing), targetScale = 0.95f) +
                                            fadeOut(tween(MotionTokens.BASE_MS, easing = MotionTokens.ExitEasing)))

                                NavigationTransitionStyle.DYNAMIC_ISLAND_MORPH ->
                                    (scaleIn(MotionTokens.IslandSpring, initialScale = 0.18f, transformOrigin = islandOrigin) +
                                        slideInVertically(tween(300, easing = MotionTokens.ExpressiveEasing)) { it / 5 } +
                                        fadeIn(tween(220, easing = MotionTokens.StandardEasing))) togetherWith
                                        (slideOutHorizontally(tween(220, easing = MotionTokens.ExitEasing)) { -dir * it / 6 } +
                                            scaleOut(tween(220, easing = MotionTokens.ExitEasing), targetScale = 0.96f) +
                                            fadeOut(tween(200, easing = MotionTokens.ExitEasing)))

                                NavigationTransitionStyle.LIQUID_BLUR_LIFT ->
                                    (scaleIn(tween(310, easing = MotionTokens.ExpressiveEasing), initialScale = 0.76f, transformOrigin = liftOrigin) +
                                        slideInVertically(tween(310, easing = MotionTokens.ExpressiveEasing)) { it / 10 } +
                                        fadeIn(tween(260, easing = MotionTokens.StandardEasing))) togetherWith
                                        (slideOutHorizontally(tween(240, easing = MotionTokens.ExitEasing)) { -dir * it / 10 } +
                                            scaleOut(tween(240, easing = MotionTokens.ExitEasing), targetScale = 0.94f) +
                                            fadeOut(tween(220, easing = MotionTokens.ExitEasing)))

                                NavigationTransitionStyle.ELASTIC_CAPSULE_WARP ->
                                    (scaleIn(MotionTokens.BloomSpring, initialScale = 0.28f, transformOrigin = dockOrigin) +
                                        slideInVertically(tween(280, easing = MotionTokens.ExpressiveEasing)) { it / 4 } +
                                        fadeIn(tween(210, easing = MotionTokens.StandardEasing))) togetherWith
                                        (slideOutHorizontally(tween(210, easing = MotionTokens.ExitEasing)) { -dir * it / 4 } +
                                            scaleOut(tween(210, easing = MotionTokens.ExitEasing), targetScale = 0.94f) +
                                            fadeOut(tween(190, easing = MotionTokens.ExitEasing)))
                            }

                            targetState == AppScreen.QUEUE ->
                                (slideInHorizontally(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing)) { -it / 2 } + fadeIn(tween(MotionTokens.BASE_MS))) togetherWith
                                    (slideOutHorizontally(tween(MotionTokens.BASE_MS, easing = MotionTokens.ExitEasing)) { it / 4 } + fadeOut(tween(MotionTokens.EXIT_MS)))

                            targetState == AppScreen.LIBRARY ->
                                (slideInHorizontally(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing)) { it / 2 } + fadeIn(tween(MotionTokens.BASE_MS))) togetherWith
                                    (slideOutHorizontally(tween(MotionTokens.BASE_MS, easing = MotionTokens.ExitEasing)) { -it / 4 } + fadeOut(tween(MotionTokens.EXIT_MS)))

                            targetState == AppScreen.EQ || targetState == AppScreen.SETTINGS ->
                                (scaleIn(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing), initialScale = 0.92f) + fadeIn(tween(MotionTokens.BASE_MS))) togetherWith
                                    (scaleOut(tween(MotionTokens.EXIT_MS, easing = MotionTokens.ExitEasing), targetScale = 0.96f) + fadeOut(tween(MotionTokens.EXIT_MS)))

                            initialState == AppScreen.EQ || initialState == AppScreen.SETTINGS ->
                                (scaleIn(tween(MotionTokens.PAGE_MS, easing = MotionTokens.ExpressiveEasing), initialScale = 0.96f) + fadeIn(tween(MotionTokens.BASE_MS))) togetherWith
                                    (scaleOut(tween(MotionTokens.EXIT_MS, easing = MotionTokens.ExitEasing), targetScale = 0.92f) + fadeOut(tween(MotionTokens.EXIT_MS)))

                            else -> fadeIn(tween(MotionTokens.BASE_MS)) togetherWith fadeOut(tween(MotionTokens.EXIT_MS))
                        }
                    }
                }
            },
            label = "kanarivScreenTransition",
        ) { screen ->
            when (screen) {
                AppScreen.NOW_PLAYING -> {
                    SideEffect { screenBackHandler = null }
                    NowPlayingScreen(state, wrappedNow, gestureZones = nowPlayingGestureZones)
                }
                AppScreen.QUEUE -> QueueScreen(state, wrappedQueue, onRegisterBackHandler = { screenBackHandler = it })
                AppScreen.LIBRARY -> LibraryScreen(state, wrappedLib, onRegisterBackHandler = { screenBackHandler = it })
                AppScreen.EQ -> {
                    SideEffect { screenBackHandler = null }
                    EqScreen(state.dsp, state.engineConfig, wrappedEq)
                }
                AppScreen.SETTINGS -> {
                    SideEffect { screenBackHandler = null }
                    SettingsScreen(state, wrappedSettings)
                }
            }
        }

            // Live incoming preview layer rendered strictly while scrubbing/settling a tab swipe.
            val incomingScreen = interactiveTarget
            if (isInteractiveTransition && incomingScreen != null && incomingScreen != state.activeScreen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .interactiveTabLayer(
                            active = true,
                            isIncoming = true,
                            from = interactiveFrom,
                            target = incomingScreen,
                            progressProvider = { interactiveProgress.value },
                            navStyle = navStyle,
                            motionMode = motionMode,
                            maxBlurPx = maxScrubBlurPx * scrubBlurStrength,
                            dockOrigin = dockOrigin,
                            islandOrigin = islandOrigin,
                            liftOrigin = liftOrigin,
                        ),
                ) {
                    when (incomingScreen) {
                        AppScreen.NOW_PLAYING -> NowPlayingScreen(state, wrappedNow, gestureZones = null)
                        AppScreen.QUEUE -> QueueScreen(state, wrappedQueue)
                        AppScreen.LIBRARY -> LibraryScreen(state, wrappedLib)
                        else -> Unit
                    }
                }
            }
        }

        // Lightweight GPU optical refraction veil during navigation transitions & interactive half-swipe holds.
        // Reads `interactiveProgress.value` / `navVeilPulse.value` strictly inside Canvas Draw phase (zero recompositions!).
        if (motionMode == MotionMode.FULL && (app.navOpticalVeilAlpha > 0.02f || navStyle == NavigationTransitionStyle.LIQUID_BLUR_LIFT)) {
            val veilAccent = tokens.accent
            val veilScrim = tokens.scrimBase
            val veilStrength = if (navStyle == NavigationTransitionStyle.LIQUID_BLUR_LIFT) {
                maxOf(app.navOpticalVeilAlpha, 0.55f)
            } else {
                app.navOpticalVeilAlpha
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val pulse = if (isInteractiveTransition) {
                            sin(interactiveProgress.value * PI).toFloat().coerceIn(0f, 1f)
                        } else {
                            navVeilPulse.value
                        }
                        val intensity = pulse * veilStrength * 0.34f
                        if (intensity > 0.005f) {
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        veilAccent.copy(alpha = intensity * 0.45f),
                                        veilScrim.copy(alpha = intensity * 0.85f),
                                    ),
                                ),
                            )
                        }
                    },
            )
        }

        // Floating Settings & About Dock (accessible from ☰ or top-edge pull-down on any screen)
        ThemedFloatingOverlay(
            visible = showTopMenu,
            onDismiss = {
                showTopMenu = false
                dockSettingsSection = null
            },
            anchor = Alignment.TopCenter,
            maxWidthDp = 376,
            interactiveOpenActive = topMenuScrubbing && !showTopMenu,
            interactiveOpenProgress = { topMenuProgress.value },
            skipNextEnter = skipTopMenuEnter,
        ) {
            FloatingSettingsDockContent(
                state = state,
                activeSection = dockSettingsSection,
                settingsActions = wrappedSettings,
                onSelectSection = { section ->
                    dockSettingsSection = section
                    if (section == FloatingDockSection.ABOUT && state.daemonRunning && state.buildInfoText.isBlank()) {
                        wrappedSettings.onLoadBuildInfo()
                    }
                },
                onBackToHub = { dockSettingsSection = null },
                onRequestResetConfig = { showDockResetConfigConfirm = true },
                onDismiss = {
                    showTopMenu = false
                    dockSettingsSection = null
                },
            )
        }

        // Floating squeeze-animated Audio Info & Tag Edit Sheet
        AudioInfoSheet(
            track = state.inspectedTrack,
            isFavorite = state.inspectedTrack != null && state.inspectedTrack.id in state.favoriteTrackIds,
            onDismiss = onDismissInspectedTrack,
            onToggleFavorite = { state.inspectedTrack?.let { onToggleInspectedFavorite(it.id) } },
            onRate = { rating -> state.inspectedTrack?.let { onRateInspectedTrack(it.id, rating) } },
            onSaveTags = { payload -> state.inspectedTrack?.let { onSaveInspectedTags(it.id, payload) } },
            onPickCover = { state.inspectedTrack?.let { onPickInspectedCover(it.id) } },
            onClearCover = { state.inspectedTrack?.let { onClearInspectedCover(it.id) } },
        )

        // Unified Floating Track Options Dock (Now Playing, Queue, and Library)
        TrackOptionsSheet(
            request = trackOptionsRequest,
            state = state,
            showLiveAnalysis = effectiveLiveAnalysis,
            onDismiss = { trackOptionsRequest = null },
            onPlayNow = libraryActions::onPlayTrack,
            onPreviewTrack = libraryActions::onPreviewTrack,
            onAddToQueue = onAddTrackToQueue,
            onCreateQueueAndAdd = onCreateQueueAndAdd,
            onAddToPlaylist = libraryActions::onAddTrackToPlaylist,
            onCreatePlaylistAndAdd = onCreatePlaylistAndAdd,
            onToggleFavorite = { track -> libraryActions.onToggleTrackFavorite(track) },
            onRateTrack = { track, rating -> onRateAnyTrack(track.id, rating) },
            onInspectTrack = { track ->
                if (state.currentTrack != null && track.id == state.currentTrack.id) {
                    nowPlayingActions.onInspectCurrentTrack()
                } else {
                    libraryActions.onInspectTrack(track)
                }
            },
            onToggleLyrics = {
                if (state.activeScreen != AppScreen.NOW_PLAYING) onNavigate(AppScreen.NOW_PLAYING)
                nowPlayingActions.onToggleLyrics()
            },
            onEditLyrics = nowPlayingActions::onEditLyrics,
            onAddBookmark = nowPlayingActions::onAddBookmark,
            onToggleLiveAnalysis = onToggleLiveAnalysis,
            onRestartTrack = nowPlayingActions::onRestartTrack,
            onStopPlayback = nowPlayingActions::onStopPlayback,
            onGoToArtist = onGoToArtist,
            onGoToAlbum = onGoToAlbum,
            onRemoveFromQueue = onRemoveTrackFromQueue,
            onRemoveFromPlaylist = onRemoveTrackFromPlaylist,
            onRemoveFromLibrary = libraryActions::onRemoveTrackFromLibrary,
        )

        // Floating Real-Time Audio Analysis overlay (toggled from Track Options Dock)
        LiveAudioAnalysisSheet(
            visible = effectiveLiveAnalysis,
            onDismiss = onDismissLiveAnalysis,
        )

        // Transient glass status banner (cross-platform toast)
        AnimatedVisibility(
            visible = !state.statusMessage.isNullOrBlank(),
            enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), initialScale = 0.88f, motionMode = motionMode),
            exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), targetScale = 0.88f, motionMode = motionMode),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 88.dp, start = 24.dp, end = 24.dp),
        ) {
            GlassSurface(shape = tokens.pillShape, isDock = true) {
                Text(
                    text = state.statusMessage.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textPrimary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                )
            }
        }
    }

    // Themed Reset Engine Settings confirmation (from Floating Settings Dock)
    if (showDockResetConfigConfirm) {
        com.kanariv.shared.ui.components.ResetEngineConfigDialog(
            onDismiss = { showDockResetConfigConfirm = false },
            onConfirm = wrappedSettings::onResetEngineConfig,
        )
    }

    // Themed Add Bookmark dialog
    if (showBookmarkDialog) {
        var note by remember { mutableStateOf("") }
        ThemedDialog(
            onDismissRequest = onDismissBookmarkDialog,
            title = "Add Bookmark",
            confirmText = "Save",
            onConfirm = {
                onDismissBookmarkDialog()
                onSaveBookmark(note.trim())
            },
        ) {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Note (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // Themed Edit Lyrics dialog (`LyricsSet` / `LyricsRemove`)
    if (showLyricsEditor) {
        var raw by remember(showLyricsEditor) { mutableStateOf(state.lyricsRawText) }
        ThemedDialog(
            onDismissRequest = onDismissLyricsEditor,
            title = "Edit Lyrics (LRC or Plain)",
            confirmText = if (raw.isBlank()) "Clear" else "Save",
            onConfirm = {
                onDismissLyricsEditor()
                if (raw.isBlank()) onRemoveLyrics() else onSaveLyrics(raw)
            },
        ) {
            OutlinedTextField(
                value = raw,
                onValueChange = { raw = it },
                placeholder = { Text("[00:15.00]First line...") },
                minLines = 6,
                maxLines = 12,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private enum class FloatingDockSection(val title: String, val icon: ImageVector) {
    APPEARANCE("Appearance", Icons.Rounded.Palette),
    VISUALIZERS("Visualizers", Icons.Rounded.GraphicEq),
    PLAYBACK("Playback & Engine", Icons.Rounded.Tune),
    GESTURES("Cover Gestures", Icons.Rounded.TouchApp),
    BACKUP("Library & Backup", Icons.Rounded.Backup),
    ABOUT("About", Icons.Rounded.Info),
}

@Composable
private fun FloatingSettingsDockContent(
    state: KanarivUiState,
    activeSection: FloatingDockSection?,
    settingsActions: SettingsActions,
    onSelectSection: (FloatingDockSection) -> Unit,
    onBackToHub: () -> Unit,
    onRequestResetConfig: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    var dismissDragY by remember { mutableFloatStateOf(0f) }

    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val dismissThresholdPx = with(LocalDensity.current) { 28.dp.toPx() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 580.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header (drag up to dismiss; back chevron when inside a settings section — no redundant X button)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { dismissDragY = 0f },
                        onVerticalDrag = { _, dy ->
                            dismissDragY += dy
                            if (dismissDragY < -dismissThresholdPx) {
                                latestOnDismiss()
                                dismissDragY = 0f
                            }
                        },
                        onDragEnd = { dismissDragY = 0f },
                        onDragCancel = { dismissDragY = 0f },
                    )
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            if (activeSection != null) {
                GlassIconPill(modifier = Modifier.size(34.dp)) {
                    IconButton(onClick = onBackToHub) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowBackIosNew,
                            contentDescription = "Back to settings menu",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = activeSection.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.weight(1f),
                ) {
                    KanarivBrandLockup(
                        markSize = 24.dp,
                        wordmarkHeight = 17.dp,
                        accentTint = tokens.accent,
                        textTint = tokens.textPrimary,
                    )
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                    )
                }
            }
        }

        HorizontalDivider(color = tokens.pillBorder)

        AnimatedContent(
            targetState = activeSection,
            transitionSpec = {
                when (motionMode) {
                    MotionMode.OFF -> EnterTransition.None togetherWith ExitTransition.None
                    MotionMode.REDUCED ->
                        MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                    MotionMode.FULL -> if (targetState != null) {
                        (slideInHorizontally(MotionTokens.enterTween(MotionTokens.BASE_MS)) { it / 4 } +
                            fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS))) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween(MotionTokens.FAST_MS)) { -it / 5 } +
                                fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS)))
                    } else {
                        (slideInHorizontally(MotionTokens.enterTween(MotionTokens.BASE_MS)) { -it / 4 } +
                            fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS))) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween(MotionTokens.FAST_MS)) { it / 5 } +
                                fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS)))
                    }
                }
            },
            label = "floatingSettingsDockSection",
            modifier = Modifier.weight(1f, fill = false),
        ) { section ->
            when (section) {
                null -> Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FloatingDockSection.entries.forEach { entry ->
                        FloatingMenuRow(
                            label = entry.title,
                            icon = entry.icon,
                            onClick = { onSelectSection(entry) },
                        )
                    }
                }

                FloatingDockSection.APPEARANCE -> Box(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    AppearanceSectionContent(state = state, actions = settingsActions, inFloatingDock = true)
                }

                FloatingDockSection.VISUALIZERS -> Box(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    VisualizersSectionContent(state = state, actions = settingsActions, inFloatingDock = true)
                }

                FloatingDockSection.PLAYBACK -> Box(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    PlaybackSectionContent(state = state, actions = settingsActions, inFloatingDock = true)
                }

                FloatingDockSection.GESTURES -> Box(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    CoverGesturesSectionContent(state = state, actions = settingsActions, inFloatingDock = true)
                }

                FloatingDockSection.BACKUP -> Box(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    BackupSectionContent(
                        actions = settingsActions,
                        onRequestResetConfig = onRequestResetConfig,
                        inFloatingDock = true,
                    )
                }

                FloatingDockSection.ABOUT -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                ) {
                    BuildInfoCard(
                        daemonRunning = state.daemonRunning,
                        rawBuildInfoJson = state.buildInfoText,
                        onRefresh = settingsActions::onLoadBuildInfo,
                    )
                }
            }
        }

        SheetDragHandle(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 2.dp),
        )
    }
}

@Composable
private fun FloatingMenuRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tokens.accent,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = tokens.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = tokens.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

/**
 * Pure GPU-layer continuous transform for interactive scrubbable tab swipes
 * (`Queue <-> Now Playing <-> Library`). Reads [progressProvider] strictly inside
 * `graphicsLayer` so scrubbing causes zero Compose recompositions and mirrors
 * all 4 [NavigationTransitionStyle]s plus live optical blur on half-swipe holds.
 */
private fun Modifier.interactiveTabLayer(
    active: Boolean,
    isIncoming: Boolean,
    from: AppScreen?,
    target: AppScreen?,
    progressProvider: () -> Float,
    navStyle: NavigationTransitionStyle,
    motionMode: MotionMode,
    maxBlurPx: Float,
    dockOrigin: TransformOrigin,
    islandOrigin: TransformOrigin,
    liftOrigin: TransformOrigin,
): Modifier = graphicsLayer {
    if (!active || from == null || target == null) {
        alpha = 1f
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        renderEffect = null
        return@graphicsLayer
    }

    val p = progressProvider().coerceIn(0f, 1f)
    val w = size.width
    val h = size.height

    if (motionMode != MotionMode.FULL) {
        alpha = if (isIncoming) p else (1f - p)
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        renderEffect = null
        return@graphicsLayer
    }

    val leavingNP = from == AppScreen.NOW_PLAYING && (target == AppScreen.QUEUE || target == AppScreen.LIBRARY)
    val returningNP = target == AppScreen.NOW_PLAYING && (from == AppScreen.QUEUE || from == AppScreen.LIBRARY)
    val dir = if (target == AppScreen.QUEUE || from == AppScreen.LIBRARY) -1f else 1f

    val blurPx = if (maxBlurPx > 0.5f) {
        maxBlurPx * sin(p * PI).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    renderEffect = if (blurPx >= 0.75f) BlurEffect(blurPx, blurPx, TileMode.Clamp) else null

    when {
        leavingNP && !isIncoming -> {
            // Outgoing Now Playing shrinking/squeezing toward the bottom dock/island
            val (targetScale, yDiv, origin, fadeRate) = when (navStyle) {
                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE -> Quad(0.24f, 4f, dockOrigin, 1.15f)
                NavigationTransitionStyle.DYNAMIC_ISLAND_MORPH -> Quad(0.18f, 5f, islandOrigin, 1.25f)
                NavigationTransitionStyle.LIQUID_BLUR_LIFT -> Quad(0.76f, 10f, liftOrigin, 1.10f)
                NavigationTransitionStyle.ELASTIC_CAPSULE_WARP -> Quad(0.28f, 4f, dockOrigin, 1.20f)
            }
            transformOrigin = origin
            val s = lerpFloat(1f, targetScale, p)
            scaleX = s
            scaleY = s
            translationX = 0f
            translationY = lerpFloat(0f, h / yDiv, p)
            alpha = (1f - p * fadeRate).coerceIn(0f, 1f)
        }

        leavingNP && isIncoming -> {
            // Incoming Queue or Library gliding in from its side
            val (xDiv, initScale) = when (navStyle) {
                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE -> 3f to 0.95f
                NavigationTransitionStyle.DYNAMIC_ISLAND_MORPH -> 6f to 0.96f
                NavigationTransitionStyle.LIQUID_BLUR_LIFT -> 10f to 1.04f
                NavigationTransitionStyle.ELASTIC_CAPSULE_WARP -> 4f to 0.94f
            }
            transformOrigin = TransformOrigin.Center
            val s = lerpFloat(initScale, 1f, p)
            scaleX = s
            scaleY = s
            translationX = lerpFloat(dir * w / xDiv, 0f, p)
            translationY = 0f
            alpha = p.coerceIn(0f, 1f)
        }

        returningNP && !isIncoming -> {
            // Outgoing Queue or Library sliding away to its side
            val (xDiv, endScale) = when (navStyle) {
                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE -> 3f to 0.95f
                NavigationTransitionStyle.DYNAMIC_ISLAND_MORPH -> 6f to 0.96f
                NavigationTransitionStyle.LIQUID_BLUR_LIFT -> 10f to 0.94f
                NavigationTransitionStyle.ELASTIC_CAPSULE_WARP -> 4f to 0.94f
            }
            transformOrigin = TransformOrigin.Center
            val s = lerpFloat(1f, endScale, p)
            scaleX = s
            scaleY = s
            translationX = lerpFloat(0f, -dir * w / xDiv, p)
            translationY = 0f
            alpha = (1f - p * 1.15f).coerceIn(0f, 1f)
        }

        returningNP && isIncoming -> {
            // Incoming Now Playing blooming/lifting up from the dock/island
            val (initScale, yDiv, origin) = when (navStyle) {
                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE -> Triple(0.24f, 4f, dockOrigin)
                NavigationTransitionStyle.DYNAMIC_ISLAND_MORPH -> Triple(0.18f, 5f, islandOrigin)
                NavigationTransitionStyle.LIQUID_BLUR_LIFT -> Triple(0.76f, 10f, liftOrigin)
                NavigationTransitionStyle.ELASTIC_CAPSULE_WARP -> Triple(0.28f, 4f, dockOrigin)
            }
            transformOrigin = origin
            val s = lerpFloat(initScale, 1f, p)
            scaleX = s
            scaleY = s
            translationX = 0f
            translationY = lerpFloat(h / yDiv, 0f, p)
            alpha = (p * 1.15f).coerceIn(0f, 1f)
        }

        else -> {
            transformOrigin = TransformOrigin.Center
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            alpha = if (isIncoming) p else (1f - p)
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
