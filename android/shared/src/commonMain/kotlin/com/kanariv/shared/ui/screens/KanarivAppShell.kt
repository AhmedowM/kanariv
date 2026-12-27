package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivBackdrop
import com.kanariv.shared.ui.components.ThemedDialog
import com.kanariv.shared.ui.components.ThemedFloatingOverlay
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.LibraryCollection
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens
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
    onSeekPreview: (Double) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showTopMenu by remember { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val tokens = LocalKanarivTokens.current

    val openMenu: () -> Unit = { showTopMenu = true }
    val wrappedNow = remember(nowPlayingActions) {
        object : NowPlayingActions by nowPlayingActions {
            override fun onOpenDrawer() = openMenu()
        }
    }
    val wrappedQueue = remember(queueActions) {
        object : QueueActions by queueActions {
            override fun onOpenMenu() = openMenu()
        }
    }
    val wrappedLib = remember(libraryActions) {
        object : LibraryActions by libraryActions {
            override fun onOpenDrawer() = openMenu()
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
    val topZonePx = with(density) { 120.dp.toPx() }
    val triggerDragPx = with(density) { 56.dp.toPx() }
    val tabSwipePx = with(density) { 96.dp.toPx() }
    val bottomDockSafePx = with(density) { 110.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(state.activeScreen, state.activeCollection, showTopMenu, topZonePx, triggerDragPx, tabSwipePx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val startPos = down.position
                    val inTopZone = startPos.y <= topZonePx
                    val inBottomDockZone = startPos.y >= (size.height - bottomDockSafePx)
                    val inMostPlayedPager = state.activeScreen == AppScreen.LIBRARY &&
                        state.activeCollection == LibraryCollection.MOST_PLAYED
                    var triggered = false

                    while (!triggered) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dx = change.position.x - startPos.x
                        val dy = change.position.y - startPos.y

                        // 1. Global top-edge swipe-down -> Floating Top Menu (from any tab)
                        if (inTopZone && dy > triggerDragPx && dy > abs(dx) * 1.4f && !showTopMenu) {
                            showTopMenu = true
                            change.consume()
                            triggered = true
                            break
                        }

                        // 2. Bidirectional horizontal tab swipes (ignore bottom dock track-skip swipes)
                        if (!showTopMenu && !inBottomDockZone && !inMostPlayedPager &&
                            abs(dx) > tabSwipePx && abs(dx) > abs(dy) * 1.6f
                        ) {
                            when (state.activeScreen) {
                                AppScreen.QUEUE -> if (dx < 0f) {
                                    onNavigate(AppScreen.NOW_PLAYING)
                                    change.consume()
                                    triggered = true
                                }
                                AppScreen.LIBRARY -> if (dx > 0f) {
                                    onNavigate(AppScreen.NOW_PLAYING)
                                    change.consume()
                                    triggered = true
                                }
                                else -> Unit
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
        AnimatedContent(
            targetState = state.activeScreen,
            transitionSpec = {
                if (reducedMotion) {
                    fadeIn(MotionTokens.enterTween(reducedMotion = true)) togetherWith
                        fadeOut(MotionTokens.exitTween(reducedMotion = true))
                } else {
                    when {
                        // Now Playing -> Queue: squeeze player smoothly into bottom dock while Queue glides in from left
                        initialState == AppScreen.NOW_PLAYING && targetState == AppScreen.QUEUE ->
                            (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { -it / 2 } +
                                fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS))) togetherWith
                                (scaleOut(MotionTokens.exitTween(MotionTokens.PAGE_MS), targetScale = 0.26f, transformOrigin = dockOrigin) +
                                    slideOutVertically(MotionTokens.exitTween(MotionTokens.PAGE_MS)) { it / 3 } +
                                    fadeOut(MotionTokens.exitTween(MotionTokens.BASE_MS)))

                        // Now Playing -> Library: squeeze player smoothly into bottom dock while Library glides in from right
                        initialState == AppScreen.NOW_PLAYING && targetState == AppScreen.LIBRARY ->
                            (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it / 2 } +
                                fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS))) togetherWith
                                (scaleOut(MotionTokens.exitTween(MotionTokens.PAGE_MS), targetScale = 0.26f, transformOrigin = dockOrigin) +
                                    slideOutVertically(MotionTokens.exitTween(MotionTokens.PAGE_MS)) { it / 3 } +
                                    fadeOut(MotionTokens.exitTween(MotionTokens.BASE_MS)))

                        // Queue -> Now Playing: expand Now Playing cleanly out from the bottom dock
                        initialState == AppScreen.QUEUE && targetState == AppScreen.NOW_PLAYING ->
                            (scaleIn(MotionTokens.enterTween(MotionTokens.PAGE_MS), initialScale = 0.26f, transformOrigin = dockOrigin) +
                                slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it / 3 } +
                                fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS))) togetherWith
                                (slideOutHorizontally(MotionTokens.exitTween(MotionTokens.BASE_MS)) { -it / 3 } +
                                    fadeOut(MotionTokens.exitTween(MotionTokens.BASE_MS)))

                        // Library -> Now Playing: expand Now Playing cleanly out from the bottom dock
                        initialState == AppScreen.LIBRARY && targetState == AppScreen.NOW_PLAYING ->
                            (scaleIn(MotionTokens.enterTween(MotionTokens.PAGE_MS), initialScale = 0.26f, transformOrigin = dockOrigin) +
                                slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it / 3 } +
                                fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS))) togetherWith
                                (slideOutHorizontally(MotionTokens.exitTween(MotionTokens.BASE_MS)) { it / 3 } +
                                    fadeOut(MotionTokens.exitTween(MotionTokens.BASE_MS)))

                        targetState == AppScreen.QUEUE ->
                            (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { -it } + fadeIn(MotionTokens.enterTween())) togetherWith
                                (slideOutHorizontally(MotionTokens.exitTween()) { it / 4 } + fadeOut(MotionTokens.exitTween()))

                        targetState == AppScreen.LIBRARY ->
                            (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it } + fadeIn(MotionTokens.enterTween())) togetherWith
                                (slideOutHorizontally(MotionTokens.exitTween()) { -it / 4 } + fadeOut(MotionTokens.exitTween()))

                        targetState == AppScreen.EQ || targetState == AppScreen.SETTINGS ->
                            (scaleIn(MotionTokens.enterTween(MotionTokens.PAGE_MS), initialScale = 0.92f) + fadeIn(MotionTokens.enterTween())) togetherWith
                                fadeOut(MotionTokens.exitTween())

                        else -> fadeIn(MotionTokens.enterTween()) togetherWith fadeOut(MotionTokens.exitTween())
                    }
                }
            },
            label = "kanarivScreenTransition",
        ) { screen ->
            when (screen) {
                AppScreen.NOW_PLAYING -> NowPlayingScreen(state, wrappedNow)
                AppScreen.QUEUE -> QueueScreen(state, wrappedQueue)
                AppScreen.LIBRARY -> LibraryScreen(state, wrappedLib)
                AppScreen.EQ -> EqScreen(state.dsp, state.engineConfig, wrappedEq)
                AppScreen.SETTINGS -> SettingsScreen(state, wrappedSettings)
            }
        }

        // Compact Squeeze-Animated Floating Top Menu (accessible from any screen)
        ThemedFloatingOverlay(
            visible = showTopMenu,
            onDismiss = { showTopMenu = false },
            anchor = Alignment.TopCenter,
            maxWidthDp = 312,
        ) {
            FloatingTopNavigationMenuContent(
                activeScreen = state.activeScreen,
                onSelect = { target ->
                    showTopMenu = false
                    onNavigate(target)
                },
                onDismiss = { showTopMenu = false },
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

        // Active quick-audition preview card (seekable progress + auto-resume on Stop)
        AnimatedVisibility(
            visible = !state.previewingTrackPath.isNullOrBlank(),
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion), initialScale = 0.88f),
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion), targetScale = 0.90f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 136.dp, start = 16.dp, end = 16.dp),
        ) {
            SeekablePreviewBanner(
                title = state.previewingTrackTitle.orEmpty(),
                onSeek = onSeekPreview,
                onStop = onStopPreview,
            )
        }

        // Transient glass status banner (cross-platform toast)
        AnimatedVisibility(
            visible = !state.statusMessage.isNullOrBlank(),
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion), initialScale = 0.88f),
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion), targetScale = 0.90f),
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
        var raw by remember(state.lyricsRawText) { mutableStateOf(state.lyricsRawText) }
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

@Composable
private fun SeekablePreviewBanner(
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

    GlassSurface(
        shape = tokens.cardShape,
        isDock = true,
        prominentTint = tokens.accent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayCircle,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Previewing: ${title.ifBlank { "Audio clip" }}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                        maxLines = 1,
                    )
                    Text(
                        text = if (dur > 0.0) {
                            "${formatDuration(displayPos)} / ${formatDuration(dur)} · Queue paused"
                        } else {
                            "Queue paused · Auditioning"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                    )
                }
                GlassIconPill(modifier = Modifier.size(34.dp), prominentTint = tokens.accent) {
                    IconButton(onClick = onStop) {
                        Icon(
                            imageVector = Icons.Rounded.StopCircle,
                            contentDescription = "Stop preview",
                            tint = tokens.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (dur > 0.5) {
                Slider(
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
                    modifier = Modifier.fillMaxWidth().height(28.dp),
                )
            }
        }
    }
}

@Composable
private fun FloatingTopNavigationMenuContent(
    activeScreen: AppScreen,
    onSelect: (AppScreen) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var dismissDragY by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dismissDragY = 0f },
                    onVerticalDrag = { _, dy ->
                        dismissDragY += dy
                        if (dismissDragY < -52f) {
                            onDismiss()
                            dismissDragY = 0f
                        }
                    },
                    onDragEnd = { dismissDragY = 0f },
                )
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Column {
                Text(
                    text = "kanariv",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = tokens.textPrimary,
                )
                Text(
                    text = "v3.0.0 · Engine C++23",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
            }
            GlassIconPill(modifier = Modifier.size(34.dp)) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close menu",
                        tint = tokens.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = tokens.pillBorder)

        FloatingMenuRow(
            label = "Now Playing",
            icon = Icons.Rounded.PlayCircle,
            selected = activeScreen == AppScreen.NOW_PLAYING,
            onClick = { onSelect(AppScreen.NOW_PLAYING) },
        )
        FloatingMenuRow(
            label = "Queues",
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            selected = activeScreen == AppScreen.QUEUE,
            onClick = { onSelect(AppScreen.QUEUE) },
        )
        FloatingMenuRow(
            label = "Library",
            icon = Icons.Rounded.LibraryMusic,
            selected = activeScreen == AppScreen.LIBRARY,
            onClick = { onSelect(AppScreen.LIBRARY) },
        )
        FloatingMenuRow(
            label = "EQ & DSP",
            icon = Icons.Rounded.GraphicEq,
            selected = activeScreen == AppScreen.EQ,
            onClick = { onSelect(AppScreen.EQ) },
        )

        HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))

        FloatingMenuRow(
            label = "Appearance & Settings",
            icon = Icons.Rounded.Settings,
            selected = activeScreen == AppScreen.SETTINGS,
            onClick = { onSelect(AppScreen.SETTINGS) },
        )

        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 4.dp)
                .width(36.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(tokens.textMuted.copy(alpha = 0.45f)),
        )
    }
}

@Composable
private fun FloatingMenuRow(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        prominentTint = if (selected) tokens.accent else null,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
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
                tint = if (selected) tokens.accent else tokens.textMuted,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) tokens.accent else tokens.textPrimary,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(tokens.accent),
                )
            }
        }
    }
}
