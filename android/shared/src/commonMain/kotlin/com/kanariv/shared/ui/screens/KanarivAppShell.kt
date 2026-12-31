package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    LaunchedEffect(state.activeScreen, motionMode, app.navOpticalVeilAlpha) {
        if (state.activeScreen != lastScreenForVeil) {
            lastScreenForVeil = state.activeScreen
            if (motionMode == MotionMode.FULL && app.navOpticalVeilAlpha > 0.02f) {
                navVeilPulse.snapTo(0f)
                navVeilPulse.animateTo(1f, tween(135, easing = MotionTokens.StandardEasing))
                navVeilPulse.animateTo(0f, tween(210, easing = MotionTokens.ExpressiveEasing))
            } else {
                navVeilPulse.snapTo(0f)
            }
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
    val horizLockSlopPx = with(density) { 18.dp.toPx() }
    val tabSwipePx = with(density) { 54.dp.toPx() }
    val bottomDockSafePx = with(density) { 110.dp.toPx() }

    val anyOverlayOpen = showTopMenu ||
        trackOptionsRequest != null ||
        state.inspectedTrack != null ||
        effectiveLiveAnalysis ||
        showBookmarkDialog ||
        showLyricsEditor

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(state.activeScreen, state.activeCollection, anyOverlayOpen, topZonePx, triggerDragPx, horizLockSlopPx, tabSwipePx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (anyOverlayOpen) return@awaitEachGesture
                    val startPos = down.position
                    val inTopZone = startPos.y <= topZonePx
                    val inBottomDockZone = startPos.y >= (size.height - bottomDockSafePx)
                    val inMostPlayedPager = state.activeScreen == AppScreen.LIBRARY &&
                        state.activeCollection == LibraryCollection.MOST_PLAYED
                    val canTabSwipe = (state.activeScreen == AppScreen.QUEUE || state.activeScreen == AppScreen.LIBRARY) &&
                        !inBottomDockZone && !inMostPlayedPager
                    var lockedHorizontal = false
                    var lockedVertical = false
                    var triggered = false

                    while (!triggered) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            // If we locked horizontal, consume the up event too so buttons/rows never fire a tap.
                            if (lockedHorizontal) change.consume()
                            break
                        }
                        val dx = change.position.x - startPos.x
                        val dy = change.position.y - startPos.y

                        // 1. Global top-edge swipe-down -> Floating Top Menu (from any tab)
                        if (!lockedHorizontal && inTopZone && dy > triggerDragPx && dy > abs(dx) * 1.4f) {
                            showTopMenu = true
                            change.consume()
                            triggered = true
                            break
                        }

                        // 2. Early horizontal lock for Queue/Library -> Now Playing tab swipes.
                        // Consuming as soon as horizontal intent exceeds 18dp prevents accidental
                        // button presses and vertical LazyColumn scrolling while swiping one-handed.
                        if (canTabSwipe && !lockedVertical) {
                            val matchingDir = (state.activeScreen == AppScreen.QUEUE && dx < 0f) ||
                                (state.activeScreen == AppScreen.LIBRARY && dx > 0f)
                            if (!lockedHorizontal) {
                                if (abs(dy) > horizLockSlopPx && abs(dy) > abs(dx) * 1.25f) {
                                    lockedVertical = true
                                } else if (matchingDir && abs(dx) > horizLockSlopPx && abs(dx) > abs(dy) * 1.45f) {
                                    lockedHorizontal = true
                                    change.consume()
                                }
                            }
                            if (lockedHorizontal) {
                                change.consume()
                                if (matchingDir && abs(dx) >= tabSwipePx) {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    latestOnNavigate(AppScreen.NOW_PLAYING)
                                    triggered = true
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
        AnimatedContent(
            targetState = state.activeScreen,
            transitionSpec = {
                when (motionMode) {
                    MotionMode.OFF -> EnterTransition.None togetherWith ExitTransition.None
                    MotionMode.REDUCED ->
                        fadeIn(tween(MotionTokens.REDUCED_ENTER_MS, easing = MotionTokens.StandardEasing)) togetherWith
                            fadeOut(tween(MotionTokens.REDUCED_EXIT_MS, easing = MotionTokens.ExitEasing))

                    MotionMode.FULL -> {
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
                    NowPlayingScreen(state, wrappedNow)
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

        // Lightweight GPU optical refraction veil during Liquid Blur navigation transitions.
        // Reads `navVeilPulse.value` strictly inside Canvas Draw phase (zero shell recompositions!).
        if (motionMode == MotionMode.FULL && app.navOpticalVeilAlpha > 0.02f) {
            val veilAccent = tokens.accent
            val veilScrim = tokens.scrimBase
            val veilStrength = app.navOpticalVeilAlpha
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val intensity = navVeilPulse.value * veilStrength * 0.34f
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

        // Floating Settings & About Dock (accessible from ☰ on any screen; opens sections inline!)
        ThemedFloatingOverlay(
            visible = showTopMenu,
            onDismiss = {
                showTopMenu = false
                dockSettingsSection = null
            },
            anchor = Alignment.TopCenter,
            maxWidthDp = 376,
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
