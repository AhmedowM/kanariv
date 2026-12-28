package com.kanariv.shared.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens

enum class TrackMenuSource { NOW_PLAYING, QUEUE, LIBRARY }

data class TrackOptionsRequest(
    val track: TrackItem,
    val source: TrackMenuSource,
    val queueIndex: Int? = null,
    val playlistId: Long? = null,
)

private enum class TrackMenuSubView { MAIN, ADD_TO_QUEUE, ADD_TO_PLAYLIST }

/**
 * Unified Floating Track Options Dock matching the Floating Settings Dock ("main menu") style
 * across Now Playing, Queue, and Library.
 *
 * Strictly context-aware: playback-only entries (`Restart Track`, `Stop Playback`, `Live Audio Analysis`)
 * are only shown when the selected track is currently playing. Includes inline `Add to Queue`
 * (Play Next + target any queue + New Queue) and `Add to Playlist` (all user playlists + New Playlist)
 * sub-views with smooth horizontal slide transitions.
 */
@Composable
fun TrackOptionsSheet(
    request: TrackOptionsRequest?,
    state: KanarivUiState,
    showLiveAnalysis: Boolean,
    onDismiss: () -> Unit,
    onPlayNow: (TrackItem) -> Unit,
    onPreviewTrack: (TrackItem) -> Unit,
    onAddToQueue: (track: TrackItem, qid: Long?, playNext: Boolean) -> Unit,
    onCreateQueueAndAdd: (name: String, track: TrackItem) -> Unit,
    onAddToPlaylist: (playlistId: Long, track: TrackItem) -> Unit,
    onCreatePlaylistAndAdd: (name: String, track: TrackItem) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onRateTrack: (TrackItem, Int) -> Unit,
    onInspectTrack: (TrackItem) -> Unit,
    onToggleLyrics: () -> Unit,
    onEditLyrics: () -> Unit,
    onAddBookmark: () -> Unit,
    onToggleLiveAnalysis: () -> Unit,
    onRestartTrack: () -> Unit,
    onStopPlayback: () -> Unit,
    onGoToArtist: (String) -> Unit,
    onGoToAlbum: (String) -> Unit,
    onRemoveFromQueue: (TrackItem, Int?) -> Unit,
    onRemoveFromPlaylist: (Long, TrackItem) -> Unit,
    onRemoveFromLibrary: (TrackItem) -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    var subView by remember(request) { mutableStateOf(TrackMenuSubView.MAIN) }
    var showNewQueueDialog by remember(request) { mutableStateOf(false) }
    var showNewPlaylistDialog by remember(request) { mutableStateOf(false) }
    var lastRequest by remember { mutableStateOf(request) }
    LaunchedEffect(request) {
        if (request != null) lastRequest = request
    }
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val dismissThresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.toPx() }
    val userPlaylists = remember(state.playlists) {
        state.playlists.filterNot { it.name.equals("Favorites", ignoreCase = true) || it.isSmart }
    }

    ThemedFloatingOverlay(
        visible = request != null,
        onDismiss = {
            subView = TrackMenuSubView.MAIN
            latestOnDismiss()
        },
        anchor = Alignment.BottomCenter,
        maxWidthDp = 376,
    ) {
        val activeReq = request ?: lastRequest ?: return@ThemedFloatingOverlay
        val liveTrack = remember(activeReq.track, state.currentTrack, state.libraryTracks) {
            state.currentTrack?.takeIf { it.id != 0L && it.id == activeReq.track.id }
                ?: state.libraryTracks.firstOrNull { it.id != 0L && it.id == activeReq.track.id }
                ?: activeReq.track
        }
        val isCurrentTrack = remember(liveTrack, state.currentTrack) {
            val cur = state.currentTrack
            cur != null && (
                (liveTrack.id != 0L && liveTrack.id == cur.id) ||
                    (liveTrack.path.isNotBlank() && liveTrack.path == cur.path)
                )
        }
        val isFavorite = liveTrack.id != 0L && liveTrack.id in state.favoriteTrackIds
        var dismissDragY by remember { mutableFloatStateOf(0f) }

        var thumb by remember(liveTrack.path, liveTrack.artwork) {
            mutableStateOf<ImageBitmap?>(liveTrack.artwork ?: PlatformArtwork.peekThumbnail(liveTrack.path))
        }
        LaunchedEffect(liveTrack.path) {
            if (thumb == null && liveTrack.path.isNotBlank()) {
                thumb = PlatformArtwork.loadThumbnail(liveTrack.path)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Drag handle (drag down to dismiss — no redundant X button)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dismissDragY = 0f },
                            onVerticalDrag = { _, dy ->
                                dismissDragY += dy
                                if (dismissDragY > dismissThresholdPx) {
                                    subView = TrackMenuSubView.MAIN
                                    latestOnDismiss()
                                    dismissDragY = 0f
                                }
                            },
                            onDragEnd = { dismissDragY = 0f },
                            onDragCancel = { dismissDragY = 0f },
                        )
                    }
                    .padding(bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(tokens.textMuted.copy(alpha = 0.45f)),
                )
            }

            // Header: Back chevron in sub-views, or rich Track Header in MAIN view
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
            ) {
                if (subView != TrackMenuSubView.MAIN) {
                    GlassIconPill(modifier = Modifier.size(34.dp)) {
                        IconButton(onClick = { subView = TrackMenuSubView.MAIN }) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowBackIosNew,
                                contentDescription = "Back to track options",
                                tint = tokens.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (subView == TrackMenuSubView.ADD_TO_QUEUE) "Add to Queue" else "Add to Playlist",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = tokens.textPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = liveTrack.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    ) {
                        if (thumb != null) {
                            Image(
                                bitmap = thumb!!,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            SeededAmbientGradient(liveTrack.album, tokens.isDark, subtle = false, Modifier.fillMaxSize())
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = tokens.textPrimary.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = liveTrack.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                append(liveTrack.artist.ifBlank { "Unknown Artist" })
                                if (liveTrack.album.isNotBlank()) append(" · ${liveTrack.album}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (liveTrack.id != 0L) {
                        GlassIconPill(
                            prominentTint = if (isFavorite) tokens.accent else null,
                            modifier = Modifier.size(36.dp),
                        ) {
                            IconButton(onClick = { onToggleFavorite(liveTrack) }) {
                                Icon(
                                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = if (isFavorite) "Remove from Favorites" else "Add to Favorites",
                                    tint = if (isFavorite) tokens.accent else tokens.textPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Inline 1–5 star rating row in MAIN view
            if (subView == TrackMenuSubView.MAIN && liveTrack.id != 0L) {
                GlassSurface(
                    shape = tokens.pillShape,
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = "Rating",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (star in 1..5) {
                                val filled = star <= liveTrack.rating
                                Icon(
                                    imageVector = if (filled) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = "Rate $star",
                                    tint = if (filled) tokens.accent else tokens.textMuted,
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clickable {
                                            onRateTrack(liveTrack, if (liveTrack.rating == star) 0 else star)
                                        }
                                        .padding(2.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = tokens.pillBorder)

            AnimatedContent(
                targetState = subView,
                transitionSpec = {
                    when (motionMode) {
                        MotionMode.OFF -> EnterTransition.None togetherWith ExitTransition.None
                        MotionMode.REDUCED ->
                            MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)
                        MotionMode.FULL -> if (targetState != TrackMenuSubView.MAIN) {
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
                label = "trackOptionsSubView",
                modifier = Modifier.weight(1f, fill = false),
            ) { view ->
                when (view) {
                    TrackMenuSubView.MAIN -> Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        // Playback actions for non-NowPlaying sources
                        if (activeReq.source != TrackMenuSource.NOW_PLAYING) {
                            TrackMenuRow(
                                label = "Play Now",
                                icon = Icons.Rounded.PlayArrow,
                                accentTint = true,
                                onClick = { onDismiss(); onPlayNow(liveTrack) },
                            )
                        }
                        if (!isCurrentTrack && liveTrack.path.isNotBlank()) {
                            TrackMenuRow(
                                label = "Audition Preview",
                                icon = Icons.Rounded.Headphones,
                                onClick = { onDismiss(); onPreviewTrack(liveTrack) },
                            )
                        }

                        // Queue & Playlist operations (available everywhere)
                        TrackMenuRow(
                            label = "Play Next",
                            subtitle = "After current track",
                            icon = Icons.Rounded.QueuePlayNext,
                            onClick = { onDismiss(); onAddToQueue(liveTrack, null, true) },
                        )
                        TrackMenuRow(
                            label = "Add to Queue",
                            subtitle = if (state.queues.size > 1) "${state.queues.size} queues" else state.activeQueueName,
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            showChevron = true,
                            onClick = { subView = TrackMenuSubView.ADD_TO_QUEUE },
                        )
                        if (liveTrack.id != 0L) {
                            TrackMenuRow(
                                label = "Add to Playlist",
                                subtitle = if (userPlaylists.isEmpty()) "Create new" else "${userPlaylists.size} playlists",
                                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                showChevron = true,
                                onClick = { subView = TrackMenuSubView.ADD_TO_PLAYLIST },
                            )
                        }

                        // Playback-only controls: strictly omitted when track is NOT currently playing!
                        if (isCurrentTrack) {
                            HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                            TrackMenuRow(
                                label = if (state.showLyrics) "Hide Lyrics" else "Show Lyrics",
                                icon = Icons.Rounded.Lyrics,
                                selected = state.showLyrics,
                                onClick = { onDismiss(); onToggleLyrics() },
                            )
                            TrackMenuRow(
                                label = "Edit Lyrics",
                                icon = Icons.Rounded.Edit,
                                onClick = { onDismiss(); onEditLyrics() },
                            )
                            TrackMenuRow(
                                label = "Add Bookmark",
                                icon = Icons.Rounded.BookmarkAdd,
                                onClick = { onDismiss(); onAddBookmark() },
                            )
                            TrackMenuRow(
                                label = if (showLiveAnalysis) "Hide Live Analysis" else "Live Audio Analysis",
                                icon = Icons.Rounded.GraphicEq,
                                selected = showLiveAnalysis,
                                onClick = { onDismiss(); onToggleLiveAnalysis() },
                            )
                            TrackMenuRow(
                                label = "Restart Track",
                                icon = Icons.Rounded.Replay,
                                onClick = { onDismiss(); onRestartTrack() },
                            )
                            TrackMenuRow(
                                label = "Stop Playback",
                                icon = Icons.Rounded.Stop,
                                onClick = { onDismiss(); onStopPlayback() },
                            )
                        }

                        // Metadata & Discovery
                        HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                        TrackMenuRow(
                            label = "Audio Info & Tags",
                            icon = Icons.Rounded.Info,
                            onClick = { onDismiss(); onInspectTrack(liveTrack) },
                        )
                        if (liveTrack.artist.isNotBlank() && !liveTrack.artist.equals("Unknown Artist", ignoreCase = true)) {
                            TrackMenuRow(
                                label = "Go to Artist",
                                subtitle = liveTrack.artist,
                                icon = Icons.Rounded.Person,
                                onClick = { onDismiss(); onGoToArtist(liveTrack.artist) },
                            )
                        }
                        if (liveTrack.album.isNotBlank()) {
                            TrackMenuRow(
                                label = "Go to Album",
                                subtitle = liveTrack.album,
                                icon = Icons.Rounded.Album,
                                onClick = { onDismiss(); onGoToAlbum(liveTrack.album) },
                            )
                        }

                        // Context-specific removal
                        HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                        if (activeReq.source == TrackMenuSource.NOW_PLAYING || activeReq.source == TrackMenuSource.QUEUE) {
                            TrackMenuRow(
                                label = "Remove from Queue",
                                icon = Icons.Rounded.DeleteOutline,
                                onClick = { onDismiss(); onRemoveFromQueue(liveTrack, activeReq.queueIndex) },
                            )
                        }
                        if (activeReq.playlistId != null) {
                            TrackMenuRow(
                                label = "Remove from Playlist",
                                icon = Icons.Rounded.DeleteOutline,
                                onClick = { onDismiss(); onRemoveFromPlaylist(activeReq.playlistId, liveTrack) },
                            )
                        }
                        if (activeReq.source == TrackMenuSource.LIBRARY && liveTrack.id != 0L) {
                            TrackMenuRow(
                                label = "Remove from Library",
                                icon = Icons.Rounded.DeleteOutline,
                                onClick = { onDismiss(); onRemoveFromLibrary(liveTrack) },
                            )
                        }
                    }

                    TrackMenuSubView.ADD_TO_QUEUE -> Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        TrackMenuRow(
                            label = "Play Next",
                            subtitle = "Insert after current track in \"${state.activeQueueName}\"",
                            icon = Icons.Rounded.QueuePlayNext,
                            accentTint = true,
                            onClick = { onDismiss(); onAddToQueue(liveTrack, state.activeQueueId, true) },
                        )

                        HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))

                        state.queues.forEach { q ->
                            val isActive = q.id == state.activeQueueId
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = if (isActive) tokens.accent else null,
                                onClick = {
                                    onDismiss()
                                    onAddToQueue(liveTrack, q.id, false)
                                },
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxSize().padding(start = 14.dp, end = 8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isActive) tokens.accent else tokens.textMuted.copy(alpha = 0.5f)),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = q.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = tokens.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${q.trackCount} track${if (q.trackCount == 1) "" else "s"}${if (isActive) " · Active" else ""}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isActive) tokens.accent else tokens.textMuted,
                                        )
                                    }
                                    GlassSurface(
                                        shape = tokens.pillShape,
                                        onClick = {
                                            onDismiss()
                                            onAddToQueue(liveTrack, q.id, true)
                                        },
                                        modifier = Modifier.height(30.dp),
                                    ) {
                                        Text(
                                            text = "Next",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = tokens.accent,
                                            modifier = Modifier.padding(horizontal = 10.dp),
                                        )
                                    }
                                }
                            }
                        }

                        TrackMenuRow(
                            label = "New Queue & Add",
                            icon = Icons.Rounded.Add,
                            accentTint = true,
                            onClick = { showNewQueueDialog = true },
                        )
                    }

                    TrackMenuSubView.ADD_TO_PLAYLIST -> Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (userPlaylists.isEmpty()) {
                            Text(
                                text = "No user playlists yet. Create one below.",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textMuted,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        } else {
                            userPlaylists.forEach { pl ->
                                TrackMenuRow(
                                    label = pl.name,
                                    subtitle = "${pl.trackCount} track${if (pl.trackCount == 1) "" else "s"}",
                                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    onClick = {
                                        onDismiss()
                                        onAddToPlaylist(pl.id, liveTrack)
                                    },
                                )
                            }
                        }

                        TrackMenuRow(
                            label = "New Playlist & Add",
                            icon = Icons.Rounded.Add,
                            accentTint = true,
                            onClick = { showNewPlaylistDialog = true },
                        )
                    }
                }
            }
        }
    }

    val dialogTrack = remember(request, state.currentTrack, state.libraryTracks) {
        request?.track?.let { rt ->
            state.currentTrack?.takeIf { it.id != 0L && it.id == rt.id }
                ?: state.libraryTracks.firstOrNull { it.id != 0L && it.id == rt.id }
                ?: rt
        }
    }

    if (showNewQueueDialog && dialogTrack != null) {
        var name by remember { mutableStateOf("Queue ${state.queues.size + 1}") }
        ThemedDialog(
            onDismissRequest = { showNewQueueDialog = false },
            title = "New Queue & Add",
            confirmText = "Create & Add",
            onConfirm = {
                val trimmed = name.trim()
                showNewQueueDialog = false
                if (trimmed.isNotEmpty()) {
                    latestOnDismiss()
                    onCreateQueueAndAdd(trimmed, dialogTrack)
                }
            },
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Queue name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showNewPlaylistDialog && dialogTrack != null) {
        var name by remember { mutableStateOf("") }
        ThemedDialog(
            onDismissRequest = { showNewPlaylistDialog = false },
            title = "New Playlist & Add",
            confirmText = "Create & Add",
            onConfirm = {
                val trimmed = name.trim()
                showNewPlaylistDialog = false
                if (trimmed.isNotEmpty()) {
                    latestOnDismiss()
                    onCreatePlaylistAndAdd(trimmed, dialogTrack)
                }
            },
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Playlist name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun TrackMenuRow(
    label: String,
    icon: ImageVector,
    subtitle: String? = null,
    selected: Boolean = false,
    accentTint: Boolean = false,
    showChevron: Boolean = false,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        prominentTint = if (selected) tokens.accent else null,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(if (subtitle != null) 48.dp else 44.dp),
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
                tint = if (selected || accentTint) tokens.accent else tokens.textPrimary,
                modifier = Modifier.size(19.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) tokens.accent else tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showChevron) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = tokens.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
