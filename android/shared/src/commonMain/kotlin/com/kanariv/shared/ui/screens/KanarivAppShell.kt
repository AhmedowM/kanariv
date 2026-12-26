package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivBackdrop
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens

/**
 * Shared top-level navigation shell hosting backdrop, compact Floating Top Menu
 * (accessible from any screen via top swipe-down or menu button), screen transitions,
 * Audio Info sheet, Bookmark dialog, Lyrics Editor dialog, and status toast banner.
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
    showBookmarkDialog: Boolean,
    onDismissBookmarkDialog: () -> Unit,
    onSaveBookmark: (String) -> Unit,
    showLyricsEditor: Boolean,
    onDismissLyricsEditor: () -> Unit,
    onSaveLyrics: (String) -> Unit,
    onRemoveLyrics: () -> Unit,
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(topZonePx, triggerDragPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.position.y > topZonePx) return@awaitEachGesture
                    val startPos = down.position
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dx = change.position.x - startPos.x
                        val dy = change.position.y - startPos.y
                        if (dy > triggerDragPx && dy > kotlin.math.abs(dx) * 1.4f && !showTopMenu) {
                            showTopMenu = true
                            change.consume()
                            break
                        }
                    }
                }
            },
    ) {
        KanarivBackdrop(
            coverBitmap = state.currentTrack?.artwork,
            seedKey = state.currentTrack?.album ?: "kanariv",
        )

        AnimatedContent(
            targetState = state.activeScreen,
            transitionSpec = {
                if (reducedMotion) {
                    fadeIn(MotionTokens.enterTween(reducedMotion = true)) togetherWith
                        fadeOut(MotionTokens.exitTween(reducedMotion = true))
                } else {
                    when (targetState) {
                        // Swipe right -> Queue slides in from the left
                        AppScreen.QUEUE -> (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { -it } + fadeIn(MotionTokens.enterTween())) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween()) { it / 5 } + fadeOut(MotionTokens.exitTween()))
                        // Swipe left -> Library slides in from the right
                        AppScreen.LIBRARY -> (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it } + fadeIn(MotionTokens.enterTween())) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween()) { -it / 5 } + fadeOut(MotionTokens.exitTween()))
                        AppScreen.EQ, AppScreen.SETTINGS -> (slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it / 2 } + fadeIn(MotionTokens.enterTween())) togetherWith
                            fadeOut(MotionTokens.exitTween())
                        AppScreen.NOW_PLAYING -> fadeIn(MotionTokens.enterTween()) togetherWith fadeOut(MotionTokens.exitTween())
                    }
                }
            },
            label = "kanarivScreenTransition",
        ) { screen ->
            when (screen) {
                AppScreen.NOW_PLAYING -> NowPlayingScreen(state, wrappedNow)
                AppScreen.QUEUE -> QueueScreen(state, wrappedQueue)
                AppScreen.LIBRARY -> LibraryScreen(state, wrappedLib)
                AppScreen.EQ -> EqScreen(state.dsp, wrappedEq)
                AppScreen.SETTINGS -> SettingsScreen(state, wrappedSettings)
            }
        }

        // Compact Floating Top Glass Menu (matches Sleep Timer / Audio Info floating language)
        AnimatedVisibility(
            visible = showTopMenu,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)),
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (tokens.isDark) 0.52f else 0.30f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { showTopMenu = false },
                    ),
            )
        }

        AnimatedVisibility(
            visible = showTopMenu,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) +
                slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS, reducedMotion)) { -it },
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                slideOutVertically(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 20.dp, end = 20.dp),
        ) {
            FloatingTopNavigationMenu(
                activeScreen = state.activeScreen,
                onSelect = { target ->
                    showTopMenu = false
                    onNavigate(target)
                },
                onDismiss = { showTopMenu = false },
            )
        }

        // Transient glass status banner (cross-platform toast)
        AnimatedVisibility(
            visible = !state.statusMessage.isNullOrBlank(),
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                slideInVertically(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) { it / 2 },
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 84.dp, start = 24.dp, end = 24.dp),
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

    // Audio Info & Tag Edit Bottom Sheet
    state.inspectedTrack?.let { track ->
        AudioInfoSheet(
            track = track,
            isFavorite = track.id in state.favoriteTrackIds,
            onDismiss = onDismissInspectedTrack,
            onToggleFavorite = { onToggleInspectedFavorite(track.id) },
            onRate = { rating -> onRateInspectedTrack(track.id, rating) },
            onSaveTags = { payload -> onSaveInspectedTags(track.id, payload) },
        )
    }

    // Add Bookmark dialog
    if (showBookmarkDialog) {
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismissBookmarkDialog,
            title = { Text("Add Bookmark") },
            text = {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    onDismissBookmarkDialog()
                    onSaveBookmark(note.trim())
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = onDismissBookmarkDialog) { Text("Cancel") } },
        )
    }

    // Edit Lyrics dialog (`LyricsSet` / `LyricsRemove`)
    if (showLyricsEditor) {
        var raw by remember(state.lyricsRawText) { mutableStateOf(state.lyricsRawText) }
        AlertDialog(
            onDismissRequest = onDismissLyricsEditor,
            title = { Text("Edit Lyrics (LRC or Plain)") },
            text = {
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    placeholder = { Text("[00:15.00]First line...") },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    onDismissLyricsEditor()
                    if (raw.isBlank()) onRemoveLyrics() else onSaveLyrics(raw)
                }) { Text(if (raw.isBlank()) "Clear" else "Save") }
            },
            dismissButton = {
                TextButton(onClick = onDismissLyricsEditor) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun FloatingTopNavigationMenu(
    activeScreen: AppScreen,
    onSelect: (AppScreen) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var dismissDragY by remember { mutableFloatStateOf(0f) }

    GlassSurface(
        shape = tokens.dockShape,
        isDock = true,
        modifier = Modifier
            .widthIn(max = 312.dp)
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
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                            tint = tokens.textMuted,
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

            // Subtle top-sheet drag handle indicator
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 4.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(tokens.textMuted.copy(alpha = 0.35f)),
            )
        }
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
