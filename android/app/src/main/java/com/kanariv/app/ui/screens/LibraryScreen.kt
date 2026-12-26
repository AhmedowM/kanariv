package com.kanariv.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kanariv.app.data.ArtworkCache
import com.kanariv.app.ui.components.FloatingMiniPlayerDock
import com.kanariv.app.ui.components.GlassSurface
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.components.SeededAmbientGradient
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.LibraryCategory
import com.kanariv.app.ui.state.LibraryCollection
import com.kanariv.app.ui.state.PlaylistItem
import com.kanariv.app.ui.state.PreviewFixtures
import com.kanariv.app.ui.state.TrackItem
import com.kanariv.app.ui.state.formatDuration
import com.kanariv.app.ui.theme.KanarivTheme
import com.kanariv.app.ui.theme.LocalKanarivTokens

/**
 * Callbacks emitted by [LibraryScreen].
 */
interface LibraryActions {
    fun onOpenDrawer()
    fun onBackToPlayer()
    fun onSelectCategory(category: LibraryCategory)
    fun onSearchChange(query: String)
    fun onPlayTrack(track: TrackItem)
    fun onQueueTrack(track: TrackItem)
    fun onInspectTrack(track: TrackItem)
    fun onToggleTrackFavorite(track: TrackItem)
    fun onRemoveTrackFromLibrary(track: TrackItem)
    fun onAddTrackToPlaylist(playlistId: Long, track: TrackItem)
    fun onAddFolder()
    fun onRemoveFolder(path: String)
    fun onRescanLibrary()
    fun onOpenCollection(collection: LibraryCollection)
    fun onCloseCollection()
    fun onOpenPlaylist(playlist: PlaylistItem)
    fun onLoadPlaylist(playlist: PlaylistItem)
    fun onCreatePlaylist(name: String)
    fun onRenamePlaylist(playlist: PlaylistItem, newName: String)
    fun onDeletePlaylist(playlist: PlaylistItem)
    fun onOpenBookmark(bookmarkId: Long)
    fun onDeleteBookmark(bookmarkId: Long)
    fun onClearHistory()
    fun onRunAnalyze()
    fun onRunMaintenance()
    fun onTogglePlayPause()
    fun onNext()
    fun onPrev()
}

/**
 * Offline library screen with:
 * - Spotify / YT Music-style 2-column quick collection tiles inside Collections (Playlists)
 * - Async `LruCache` embedded thumbnails on every track row
 * - Overflow / long-press Audio Info, Favorite, Add to Queue/Playlist, Remove actions
 * - Full global Bookmarks management, Statistics & Maintenance, and History
 */
@Composable
fun LibraryScreen(
    state: KanarivUiState,
    actions: LibraryActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<PlaylistItem?>(null) }

    val filteredTracks = remember(state.libraryTracks, state.librarySearchQuery) {
        val q = state.librarySearchQuery.trim().lowercase()
        if (q.isEmpty()) state.libraryTracks
        else state.libraryTracks.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }
    }
    val groupedAlbums = remember(filteredTracks) {
        filteredTracks.groupBy { it.album.ifBlank { "Unknown Album" } }
            .entries.sortedBy { it.key.lowercase() }
    }
    val groupedArtists = remember(filteredTracks) {
        filteredTracks.groupBy { it.artist.ifBlank { "Unknown Artist" } }
            .entries.sortedBy { it.key.lowercase() }
    }

    if (showCreatePlaylist) {
        TextInputDialog(
            title = "New Playlist",
            initial = "",
            confirmLabel = "Create",
            onDismiss = { showCreatePlaylist = false },
            onConfirm = { name ->
                if (name.isNotBlank()) actions.onCreatePlaylist(name.trim())
                showCreatePlaylist = false
            },
        )
    }

    renameTarget?.let { target ->
        TextInputDialog(
            title = "Rename Playlist",
            initial = target.name,
            confirmLabel = "Rename",
            onDismiss = { renameTarget = null },
            onConfirm = { name ->
                if (name.isNotBlank()) actions.onRenamePlaylist(target, name.trim())
                renameTarget = null
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header + search + category chips
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                IconButton(onClick = actions::onOpenDrawer) {
                    Icon(Icons.Rounded.Menu, contentDescription = "Open menu", tint = tokens.textPrimary)
                }
                Text("Library", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = actions::onAddFolder) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Add watched folder", tint = tokens.textPrimary)
                    }
                    IconButton(onClick = actions::onRescanLibrary, enabled = !state.isScanningLibrary) {
                        if (state.isScanningLibrary) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = tokens.accent)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library", tint = tokens.textPrimary)
                        }
                    }
                    GlassSurface(
                        shape = CircleShape,
                        modifier = Modifier.clickable(onClick = actions::onBackToPlayer),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Player", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Back to player", tint = tokens.textPrimary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            OutlinedTextField(
                value = state.librarySearchQuery,
                onValueChange = actions::onSearchChange,
                placeholder = { Text("Search tracks, artists, albums", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = tokens.pillBackground,
                    unfocusedContainerColor = tokens.pillBackground,
                    focusedBorderColor = tokens.accent,
                    unfocusedBorderColor = tokens.pillBorder,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(end = 12.dp),
                ) {
                    items(LibraryCategory.entries) { cat ->
                        val selected = cat == state.libraryCategory
                        Surface(
                            onClick = { actions.onSelectCategory(cat) },
                            shape = CircleShape,
                            color = if (selected) tokens.accent else tokens.pillBackground,
                        ) {
                            Text(
                                text = cat.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (selected) tokens.onAccent else tokens.textPrimary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(12.dp)
                        .height(34.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(tokens.baseBackground.copy(alpha = 0.65f), Color.Transparent),
                            ),
                        ),
                )
            }
        }

        // Content list
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            when (state.libraryCategory) {
                LibraryCategory.PLAYLISTS -> {
                    val drillTitle = state.activeCollection?.label ?: state.activePlaylist?.name
                    if (drillTitle != null) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            ) {
                                IconButton(onClick = actions::onCloseCollection) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = tokens.textPrimary)
                                }
                                Text(
                                    drillTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                state.activePlaylist?.let { pl ->
                                    TextButton(onClick = { actions.onLoadPlaylist(pl) }) {
                                        Text("Play All")
                                    }
                                }
                            }
                        }
                        if (state.collectionTracks.isEmpty()) {
                            item {
                                EmptyLibraryHint("No tracks in $drillTitle", "Add tracks or play music to populate this collection.")
                            }
                        } else {
                            items(state.collectionTracks, key = { "col_${it.id}_${it.path}" }) { track ->
                                LibraryTrackRow(
                                    track = track,
                                    isFavorite = track.id in state.favoriteTrackIds,
                                    playlists = state.playlists,
                                    actions = actions,
                                )
                            }
                        }
                    } else {
                        // Spotify / YT Music-style 2-column quick collection tiles
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.LibraryMusic, "All Songs", "${state.libraryTracks.size}", Modifier.weight(1f)) {
                                        actions.onOpenCollection(LibraryCollection.ALL_SONGS)
                                    }
                                    CollectionTile(Icons.Rounded.TrendingUp, "Most Played", "Top plays", Modifier.weight(1f)) {
                                        actions.onOpenCollection(LibraryCollection.MOST_PLAYED)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.History, "Recently Played", "History", Modifier.weight(1f)) {
                                        actions.onOpenCollection(LibraryCollection.RECENTLY_PLAYED)
                                    }
                                    CollectionTile(Icons.Rounded.Schedule, "Recently Added", "Newest", Modifier.weight(1f)) {
                                        actions.onOpenCollection(LibraryCollection.RECENTLY_ADDED)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.Favorite, "Favorites", "${state.favoriteTrackIds.size}", Modifier.weight(1f)) {
                                        actions.onOpenCollection(LibraryCollection.FAVOURITES)
                                    }
                                    CollectionTile(Icons.Rounded.Bookmark, "Bookmarks", "${state.bookmarks.size}", Modifier.weight(1f)) {
                                        actions.onSelectCategory(LibraryCategory.BOOKMARKS)
                                    }
                                }
                            }
                        }

                        // User & Smart Playlists section underneath
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
                            ) {
                                Text(
                                    "Playlists",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textMuted,
                                )
                                TextButton(onClick = { showCreatePlaylist = true }) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("New")
                                }
                            }
                        }

                        val userPlaylists = state.playlists.filterNot { it.name.equals("Favorites", ignoreCase = true) }
                        if (userPlaylists.isEmpty()) {
                            item {
                                EmptyLibraryHint("No custom playlists yet", "Tap + New or save your queue as a playlist.")
                            }
                        } else {
                            items(userPlaylists, key = { "pl_${it.id}" }) { pl ->
                                PlaylistRow(
                                    playlist = pl,
                                    onOpen = { actions.onOpenPlaylist(pl) },
                                    onPlay = { actions.onLoadPlaylist(pl) },
                                    onRename = { renameTarget = pl },
                                    onDelete = { actions.onDeletePlaylist(pl) },
                                )
                            }
                        }
                    }
                }

                LibraryCategory.FOLDERS -> {
                    item {
                        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Watched Folders (auto-import on change)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textMuted,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Button(onClick = actions::onAddFolder, modifier = Modifier.weight(1f)) { Text("Add Folder") }
                                    OutlinedButton(
                                        onClick = actions::onRescanLibrary,
                                        enabled = !state.isScanningLibrary,
                                        modifier = Modifier.weight(1f),
                                    ) { Text(if (state.isScanningLibrary) "Scanning..." else "Rescan Now") }
                                }
                            }
                        }
                    }
                    items(state.watchedFolders) { folder ->
                        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            ) {
                                Icon(Icons.Rounded.Folder, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(20.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(folder.substringAfterLast('/').ifBlank { folder }, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(folder, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { actions.onRemoveFolder(folder) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove folder", tint = tokens.textMuted)
                                }
                            }
                        }
                    }
                    val indexedOnly = state.folders.filterNot { it in state.watchedFolders }
                    items(indexedOnly) { folder ->
                        SimpleRow(Icons.Rounded.Folder, folder.substringAfterLast('/').ifBlank { folder }, folder)
                    }
                }

                LibraryCategory.BOOKMARKS -> {
                    if (state.bookmarks.isEmpty()) {
                        item {
                            EmptyLibraryHint("No bookmarks yet", "Tap the bookmark icon on Now Playing to save a timestamp with a note.")
                        }
                    } else {
                        items(state.bookmarks, key = { "bm_${it.id}" }) { bm ->
                            GlassSurface(
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().clickable { actions.onOpenBookmark(bm.id) },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                ) {
                                    Icon(Icons.Rounded.Bookmark, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(20.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${bm.trackTitle} · ${formatDuration(bm.positionSec)}", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(bm.note.ifBlank { "Tap to jump to position" }, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    IconButton(onClick = { actions.onDeleteBookmark(bm.id) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete bookmark", tint = tokens.textMuted)
                                    }
                                }
                            }
                        }
                    }
                }

                LibraryCategory.STATS -> {
                    val s = state.stats
                    item {
                        GlassSurface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Library Statistics", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary)
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    StatMetric("Tracks", s.totalTracks.toString())
                                    StatMetric("Playlists", s.totalPlaylists.toString())
                                    StatMetric("Queues", s.totalQueues.toString())
                                }
                                HorizontalDivider(color = tokens.pillBorder)
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    StatMetric("Total Duration", formatDuration(s.totalDurationMs / 1000.0))
                                    StatMetric("Total Played", formatDuration(s.totalPlayTimeMs / 1000.0))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(onClick = actions::onRunAnalyze, modifier = Modifier.weight(1f)) { Text("Analyze RG") }
                                    OutlinedButton(onClick = actions::onRunMaintenance, modifier = Modifier.weight(1f)) { Text("Check Library") }
                                }
                            }
                        }
                    }
                    if (s.topTracks.isNotEmpty()) {
                        item { Text("Top Tracks", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                        items(s.topTracks, key = { "top_${it.id}" }) { track ->
                            LibraryTrackRow(track, track.id in state.favoriteTrackIds, state.playlists, actions)
                        }
                    }
                    if (s.topArtists.isNotEmpty()) {
                        item { Text("Top Artists", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                        items(s.topArtists) { a ->
                            SimpleRow(Icons.Rounded.MusicNote, a.name, "${a.trackCount} tracks · ${a.totalPlays} plays")
                        }
                    }
                    if (s.topAlbums.isNotEmpty()) {
                        item { Text("Top Albums", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                        items(s.topAlbums) { a ->
                            SimpleRow(Icons.Rounded.LibraryMusic, a.name, "${a.trackCount} tracks · ${a.totalPlays} plays")
                        }
                    }
                    if (s.topGenres.isNotEmpty()) {
                        item { Text("Top Genres", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                        items(s.topGenres) { g ->
                            SimpleRow(Icons.Rounded.TrendingUp, g.name, "${g.trackCount} tracks · ${g.totalPlays} plays")
                        }
                    }
                }

                LibraryCategory.HISTORY -> {
                    if (state.history.isNotEmpty()) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("${state.history.size} recent plays", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                                TextButton(onClick = actions::onClearHistory) { Text("Clear History") }
                            }
                        }
                        items(state.history, key = { "h_${it.id}" }) { entry ->
                            SimpleRow(
                                Icons.Rounded.History,
                                entry.title,
                                "${entry.artist} · ${formatDuration(entry.durationSec)} · ${entry.completionPct.toInt()}%",
                                onClick = {
                                    actions.onPlayTrack(
                                        TrackItem(entry.trackId, entry.title, entry.artist, "", entry.durationSec, path = entry.path),
                                    )
                                },
                            )
                        }
                    } else {
                        item {
                            EmptyLibraryHint("No playback history yet", "Tracks you listen to will appear here.")
                        }
                    }
                }

                LibraryCategory.ALBUMS -> {
                    if (groupedAlbums.isEmpty()) {
                        item { EmptyScanHint(state.isScanningLibrary, actions::onRescanLibrary) }
                    } else {
                        items(groupedAlbums) { (album, tracks) ->
                            SimpleRow(
                                Icons.Rounded.MusicNote,
                                album,
                                "${tracks.size} track${if (tracks.size == 1) "" else "s"} · ${tracks.first().artist}",
                                onClick = { actions.onPlayTrack(tracks.first()) },
                            )
                        }
                    }
                }

                LibraryCategory.ARTISTS -> {
                    if (groupedArtists.isEmpty()) {
                        item { EmptyScanHint(state.isScanningLibrary, actions::onRescanLibrary) }
                    } else {
                        items(groupedArtists) { (artist, tracks) ->
                            SimpleRow(
                                Icons.Rounded.MusicNote,
                                artist,
                                "${tracks.size} track${if (tracks.size == 1) "" else "s"}",
                                onClick = { actions.onPlayTrack(tracks.first()) },
                            )
                        }
                    }
                }

                else -> {
                    if (filteredTracks.isEmpty()) {
                        item { EmptyScanHint(state.isScanningLibrary, actions::onRescanLibrary) }
                    } else {
                        items(filteredTracks, key = { "${it.id}:${it.path}" }) { track ->
                            LibraryTrackRow(
                                track = track,
                                isFavorite = track.id in state.favoriteTrackIds,
                                playlists = state.playlists,
                                actions = actions,
                            )
                        }
                    }
                }
            }
        }

        // Floating frosted mini-player dock
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            FloatingMiniPlayerDock(
                track = state.currentTrack,
                queueName = state.activeQueueName,
                isPlaying = state.isPlaying,
                progress = state.progress,
                onTogglePlayPause = actions::onTogglePlayPause,
                onNext = actions::onNext,
                onPrev = actions::onPrev,
                onExpand = actions::onBackToPlayer,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryTrackRow(
    track: TrackItem,
    isFavorite: Boolean,
    playlists: List<PlaylistItem>,
    actions: LibraryActions,
) {
    val tokens = LocalKanarivTokens.current
    var menuOpen by remember { mutableStateOf(false) }
    var thumb by remember(track.path) { mutableStateOf<Bitmap?>(track.artwork ?: ArtworkCache.peekThumbnail(track.path)) }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = ArtworkCache.loadThumbnail(track.path)
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = { actions.onPlayTrack(track) },
                onLongClick = { actions.onInspectTrack(track) },
            )
            .padding(start = 8.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp)),
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb!!.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SeededAmbientGradient(track.album, tokens.isDark, subtle = false, Modifier.fillMaxSize())
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = tokens.textPrimary.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${track.artist}${if (track.formatLabel.isNotBlank()) " · ${track.formatLabel}" else ""}",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isFavorite) {
            Icon(Icons.Rounded.Favorite, contentDescription = "Favorited", tint = tokens.accent, modifier = Modifier.size(14.dp))
        }
        Text(
            text = formatDuration(track.durationSec),
            style = MaterialTheme.typography.labelMedium,
            color = tokens.textMuted,
        )
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Track options", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Play Now") }, onClick = { menuOpen = false; actions.onPlayTrack(track) })
                DropdownMenuItem(text = { Text("Add to Queue") }, onClick = { menuOpen = false; actions.onQueueTrack(track) })
                DropdownMenuItem(
                    text = { Text(if (isFavorite) "Remove from Favorites" else "Add to Favorites") },
                    onClick = { menuOpen = false; actions.onToggleTrackFavorite(track) },
                )
                DropdownMenuItem(text = { Text("Audio Info & Tags") }, onClick = { menuOpen = false; actions.onInspectTrack(track) })
                playlists.filterNot { it.name.equals("Favorites", ignoreCase = true) || it.isSmart }.take(3).forEach { pl ->
                    DropdownMenuItem(
                        text = { Text("Add to ${pl.name}") },
                        onClick = { menuOpen = false; actions.onAddTrackToPlaylist(pl.id, track) },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Remove from Library") },
                    onClick = { menuOpen = false; actions.onRemoveTrackFromLibrary(track) },
                )
            }
        }
    }
}

@Composable
private fun CollectionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.height(62.dp).clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(tokens.accent.copy(alpha = 0.18f)),
            ) {
                Icon(icon, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(18.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted, maxLines = 1)
            }
        }
    }
}

@Composable
private fun PlaylistRow(
    playlist: PlaylistItem,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var menuOpen by remember { mutableStateOf(false) }
    GlassSurface(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${if (playlist.isSmart) "Smart · " else ""}${playlist.trackCount} track${if (playlist.trackCount == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textMuted,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Playlist options", tint = tokens.textMuted)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Play All") }, onClick = { menuOpen = false; onPlay() })
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menuOpen = false; onRename() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun StatMetric(label: String, value: String) {
    val tokens = LocalKanarivTokens.current
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
        Text(label, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { Button(onClick = { onConfirm(value) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SimpleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(20.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun EmptyLibraryHint(title: String, subtitle: String) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
        }
    }
}

@Composable
private fun EmptyScanHint(scanning: Boolean, onRescan: () -> Unit) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("No tracks indexed yet", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            Text(
                "Add a folder or scan your Music & Downloads folders to auto-import tracks.",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textMuted,
            )
            Button(onClick = onRescan, enabled = !scanning) {
                Text(if (scanning) "Scanning..." else "Scan Music Folders")
            }
        }
    }
}

private val NoOpLibraryActions = object : LibraryActions {
    override fun onOpenDrawer() = Unit
    override fun onBackToPlayer() = Unit
    override fun onSelectCategory(category: LibraryCategory) = Unit
    override fun onSearchChange(query: String) = Unit
    override fun onPlayTrack(track: TrackItem) = Unit
    override fun onQueueTrack(track: TrackItem) = Unit
    override fun onInspectTrack(track: TrackItem) = Unit
    override fun onToggleTrackFavorite(track: TrackItem) = Unit
    override fun onRemoveTrackFromLibrary(track: TrackItem) = Unit
    override fun onAddTrackToPlaylist(playlistId: Long, track: TrackItem) = Unit
    override fun onAddFolder() = Unit
    override fun onRemoveFolder(path: String) = Unit
    override fun onRescanLibrary() = Unit
    override fun onOpenCollection(collection: LibraryCollection) = Unit
    override fun onCloseCollection() = Unit
    override fun onOpenPlaylist(playlist: PlaylistItem) = Unit
    override fun onLoadPlaylist(playlist: PlaylistItem) = Unit
    override fun onCreatePlaylist(name: String) = Unit
    override fun onRenamePlaylist(playlist: PlaylistItem, newName: String) = Unit
    override fun onDeletePlaylist(playlist: PlaylistItem) = Unit
    override fun onOpenBookmark(bookmarkId: Long) = Unit
    override fun onDeleteBookmark(bookmarkId: Long) = Unit
    override fun onClearHistory() = Unit
    override fun onRunAnalyze() = Unit
    override fun onRunMaintenance() = Unit
    override fun onTogglePlayPause() = Unit
    override fun onNext() = Unit
    override fun onPrev() = Unit
}

@Preview(name = "Library - Collections Tiles", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LibraryCollectionsPreview() {
    KanarivTheme {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            LibraryScreen(
                PreviewFixtures.sampleState.copy(libraryCategory = LibraryCategory.PLAYLISTS),
                NoOpLibraryActions,
            )
        }
    }
}

@Preview(name = "Library - Stats", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LibraryStatsPreview() {
    KanarivTheme {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            LibraryScreen(
                PreviewFixtures.sampleState.copy(libraryCategory = LibraryCategory.STATS),
                NoOpLibraryActions,
            )
        }
    }
}
