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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivBackdrop
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens
import kotlinx.coroutines.launch

/**
 * Shared top-level navigation shell hosting backdrop, drawer, screen transitions,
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
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    val tokens = LocalKanarivTokens.current

    val openDrawer: () -> Unit = { scope.launch { drawerState.open() } }
    val wrappedNow = remember(nowPlayingActions, openDrawer) {
        object : NowPlayingActions by nowPlayingActions {
            override fun onOpenDrawer() = openDrawer()
        }
    }
    val wrappedLib = remember(libraryActions, openDrawer) {
        object : LibraryActions by libraryActions {
            override fun onOpenDrawer() = openDrawer()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = modifier,
        drawerContent = {
            ModalDrawerSheet {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("kanariv", style = MaterialTheme.typography.headlineSmall)
                    Text("v3.0.0 · Engine C++23", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                NavigationDrawerItem(
                    label = { Text("Now Playing") },
                    selected = state.activeScreen == AppScreen.NOW_PLAYING,
                    icon = { Icon(Icons.Rounded.PlayCircle, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.NOW_PLAYING) },
                )
                NavigationDrawerItem(
                    label = { Text("Queues") },
                    selected = state.activeScreen == AppScreen.QUEUE,
                    icon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.QUEUE) },
                )
                NavigationDrawerItem(
                    label = { Text("Library") },
                    selected = state.activeScreen == AppScreen.LIBRARY,
                    icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.LIBRARY) },
                )
                NavigationDrawerItem(
                    label = { Text("EQ & DSP") },
                    selected = state.activeScreen == AppScreen.EQ,
                    icon = { Icon(Icons.Rounded.GraphicEq, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.EQ) },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                NavigationDrawerItem(
                    label = { Text("Appearance & Settings") },
                    selected = state.activeScreen == AppScreen.SETTINGS,
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    onClick = { scope.launch { drawerState.close() }; onNavigate(AppScreen.SETTINGS) },
                )
            }
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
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
                            AppScreen.QUEUE -> (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it } + fadeIn(MotionTokens.enterTween())) togetherWith
                                (slideOutHorizontally(MotionTokens.exitTween()) { -it / 5 } + fadeOut(MotionTokens.exitTween()))
                            AppScreen.LIBRARY -> (slideInVertically(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { -it } + fadeIn(MotionTokens.enterTween())) togetherWith
                                (slideOutVertically(MotionTokens.exitTween()) { it / 6 } + fadeOut(MotionTokens.exitTween()))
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
                    AppScreen.QUEUE -> QueueScreen(state, queueActions)
                    AppScreen.LIBRARY -> LibraryScreen(state, wrappedLib)
                    AppScreen.EQ -> EqScreen(state.dsp, eqActions)
                    AppScreen.SETTINGS -> SettingsScreen(state, settingsActions)
                }
            }

            // Transient frosted status banner (cross-platform toast)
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
                GlassSurface(shape = CircleShape, isDock = true) {
                    Text(
                        text = state.statusMessage.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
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
