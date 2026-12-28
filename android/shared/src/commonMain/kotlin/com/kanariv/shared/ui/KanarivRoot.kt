package com.kanariv.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.kanariv.shared.controller.KanarivController
import com.kanariv.shared.ui.screens.KanarivAppShell
import com.kanariv.shared.ui.theme.KanarivTheme

/**
 * Single multiplatform root composable shared identically by Android and Desktop JVM.
 */
@Composable
fun KanarivApp(
    controller: KanarivController,
    modifier: Modifier = Modifier,
    onRegisterShellBackHandler: ((() -> Boolean) -> Unit)? = null,
) {
    val state = controller.uiState
    KanarivTheme(
        appearance = state.appearance,
        coverBitmap = state.currentTrack?.artwork,
    ) {
        KanarivAppShell(
            state = state,
            onNavigate = controller::navigateTo,
            nowPlayingActions = controller.nowPlayingActions,
            queueActions = controller.queueActions,
            libraryActions = controller.libraryActions,
            eqActions = controller.eqActions,
            settingsActions = controller.settingsActions,
            onDismissInspectedTrack = controller::dismissInspectedTrack,
            onToggleInspectedFavorite = controller::toggleFavoriteForTrack,
            onRateInspectedTrack = controller::rateInspectedTrack,
            onSaveInspectedTags = controller::saveInspectedTags,
            onPickInspectedCover = controller::requestPickTrackCover,
            onClearInspectedCover = { trackId -> controller.setTrackCoverFromPath(trackId, "") },
            showBookmarkDialog = controller.showBookmarkDialog,
            onDismissBookmarkDialog = { controller.showBookmarkDialog = false },
            onSaveBookmark = controller::saveBookmark,
            showLyricsEditor = controller.showLyricsEditor,
            onDismissLyricsEditor = { controller.showLyricsEditor = false },
            onSaveLyrics = controller::saveLyrics,
            onRemoveLyrics = controller::removeLyrics,
            onStopPreview = controller::stopPreview,
            showLiveAnalysis = controller.showLiveAnalysis,
            onToggleLiveAnalysis = { controller.showLiveAnalysis = !controller.showLiveAnalysis },
            onDismissLiveAnalysis = { controller.showLiveAnalysis = false },
            onAddTrackToQueue = controller::addTrackToQueue,
            onCreateQueueAndAdd = controller::createQueueAndAddTrack,
            onCreatePlaylistAndAdd = controller::createPlaylistAndAddTrack,
            onRateAnyTrack = controller::rateAnyTrack,
            onGoToArtist = controller::goToArtist,
            onGoToAlbum = controller::goToAlbum,
            onRemoveTrackFromQueue = controller::removeTrackFromQueue,
            onRemoveTrackFromPlaylist = controller::removeTrackFromPlaylist,
            onRegisterShellBackHandler = onRegisterShellBackHandler,
            modifier = modifier,
        )
    }
}
