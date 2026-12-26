package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.components.FloatingMiniPlayerDock
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.MiniPlayingVisualizerOverlay
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.LibraryCategory
import com.kanariv.shared.ui.state.LibraryCollection
import com.kanariv.shared.ui.state.PlaylistItem
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens

/**
 * Callbacks emitted by [LibraryScreen].
 */
interface LibraryActions {
    fun onOpenDrawer()
    fun onBackToPlayer()
    fun onSelectCategory(category: LibraryCategory)
    fun onSearchChange(query: String)
    fun onPlayTrack(track: TrackItem)
    fun onPlayTracks(tracks: List<TrackItem>)
    fun onQueueTrack(track: TrackItem)
    fun onQueueTracksBatch(tracks: List<TrackItem>) {}
    fun onInspectTrack(track: TrackItem)
    fun onToggleTrackFavorite(track: TrackItem)
    fun onRemoveTrackFromLibrary(track: TrackItem)
    fun onRemoveTracksFromLibraryBatch(tracks: List<TrackItem>) {}
    fun onAddTrackToPlaylist(playlistId: Long, track: TrackItem)
    fun onAddTracksToPlaylistBatch(playlistId: Long, tracks: List<TrackItem>) {}
    fun onAddFolder()
    fun onRemoveFolder(path: String)
    fun onRescanLibrary()
    fun onOpenCollection(collection: LibraryCollection)
    fun onOpenDrillGroup(title: String, tracks: List<TrackItem>)
    fun onCloseCollection()
    fun onOpenPlaylist(playlist: PlaylistItem)
    fun onLoadPlaylist(playlist: PlaylistItem)
    fun onCreatePlaylist(name: String, smartQuery: String = "")
    fun onRenamePlaylist(playlist: PlaylistItem, newName: String)
    fun onDeletePlaylist(playlist: PlaylistItem)
    fun onOpenBookmark(bookmarkId: Long)
    fun onDeleteBookmark(bookmarkId: Long)
    fun onClearHistory()
    fun onRunAnalyze()
    fun onRunMaintenance(clean: Boolean = false)
    fun onTogglePlayPause()
    fun onNext()
    fun onPrev()
}

/**
 * Unified offline Library screen:
 * - Zero horizontal category chip rows: opens straight into a clean 2-column Collections &
 *   Browse tile grid (All Songs, Most Played, Recently Played, Recently Added, Favorites,
 *   Bookmarks + Artists, Albums, Folders, Statistics, History, New Playlist) followed by
 *   custom & smart Playlists.
 * - Live search immediately filters matching tracks from anywhere in the library.
 * - Multi-select batch actions (Play, Add to Queue, Add to Playlist, Remove) via long-press.
 * - Animated 3-bar mini visualizer on the currently playing track's thumbnail everywhere.
 */
@Composable
fun LibraryScreen(
    state: KanarivUiState,
    actions: LibraryActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val reducedMotion = LocalReducedMotion.current
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<PlaylistItem?>(null) }
    var showCleanConfirm by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var batchPlaylistMenuOpen by remember { mutableStateOf(false) }

    val selectionActive = selectedTrackIds.isNotEmpty()

    // Clear selection when navigating between sub-views
    LaunchedEffect(state.libraryCategory, state.activeCollection, state.activePlaylist, state.activeDrillTitle) {
        selectedTrackIds = emptySet()
    }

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

    val allKnownTracksById = remember(state.libraryTracks, state.collectionTracks) {
        (state.libraryTracks + state.collectionTracks).associateBy { it.id }
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onConfirm = { name, smartQuery ->
                if (name.isNotBlank()) actions.onCreatePlaylist(name.trim(), smartQuery.trim())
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

    if (showCleanConfirm) {
        AlertDialog(
            onDismissRequest = { showCleanConfirm = false },
            title = { Text("Clean Missing Tracks") },
            text = { Text("Remove entries from the library whose audio files no longer exist on disk?") },
            confirmButton = {
                Button(onClick = { showCleanConfirm = false; actions.onRunMaintenance(clean = true) }) {
                    Text("Clean")
                }
            },
            dismissButton = { TextButton(onClick = { showCleanConfirm = false }) { Text("Cancel") } },
        )
    }

    val drillTitle = state.activeCollection?.label ?: state.activePlaylist?.name ?: state.activeDrillTitle
    val isInCategorySubView = state.libraryCategory != LibraryCategory.PLAYLISTS
    val hasActiveSearch = state.librarySearchQuery.isNotBlank()

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Consistent floating glass top header + pinned search bar
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (drillTitle != null || isInCategorySubView) {
                            GlassIconPill(modifier = Modifier.size(38.dp)) {
                                IconButton(
                                    onClick = {
                                        if (drillTitle != null) actions.onCloseCollection()
                                        else actions.onSelectCategory(LibraryCategory.PLAYLISTS)
                                    },
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to Library", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                                }
                            }
                        } else {
                            GlassIconPill(modifier = Modifier.size(38.dp)) {
                                IconButton(onClick = actions::onOpenDrawer) {
                                    Icon(Icons.Rounded.Menu, contentDescription = "Open menu", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        Text(
                            text = drillTitle ?: if (isInCategorySubView) state.libraryCategory.label else "Library",
                            style = MaterialTheme.typography.titleMedium,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = actions::onAddFolder, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Add watched folder", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = actions::onRescanLibrary, enabled = !state.isScanningLibrary, modifier = Modifier.size(36.dp)) {
                            if (state.isScanningLibrary) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = tokens.accent)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                            }
                        }
                        GlassSurface(
                            shape = tokens.pillShape,
                            onClick = actions::onBackToPlayer,
                            modifier = Modifier.height(34.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp),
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
                    trailingIcon = if (hasActiveSearch) {
                        {
                            IconButton(onClick = { actions.onSearchChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                            }
                        }
                    } else null,
                    singleLine = true,
                    shape = tokens.pillShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = tokens.pillBackground,
                        unfocusedContainerColor = tokens.pillBackground,
                        focusedBorderColor = tokens.accent,
                        unfocusedBorderColor = tokens.pillBorder,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Main Library Content
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            if (hasActiveSearch && drillTitle == null && !isInCategorySubView) {
                item {
                    Text(
                        text = "${filteredTracks.size} search result${if (filteredTracks.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                    )
                }
                if (filteredTracks.isEmpty()) {
                    item {
                        EmptyLibraryHint("No matching tracks", "Try another title, artist, or album keyword.")
                    }
                } else {
                    items(filteredTracks, key = { "search_${it.id}_${it.path}" }) { track ->
                        LibraryTrackRow(
                            track = track,
                            isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                            isPlaying = state.isPlaying,
                            isFavorite = track.id in state.favoriteTrackIds,
                            selectionMode = selectionActive,
                            isSelected = track.id in selectedTrackIds,
                            playlists = state.playlists,
                            actions = actions,
                            onToggleSelect = {
                                selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                            },
                        )
                    }
                }
            } else if (drillTitle != null) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "${state.collectionTracks.size} track${if (state.collectionTracks.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textMuted,
                        )
                        if (state.activePlaylist != null) {
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = tokens.accent,
                                onClick = { actions.onLoadPlaylist(state.activePlaylist) },
                                modifier = Modifier.height(34.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp))
                                    Text("Play All", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                                }
                            }
                        } else if (state.collectionTracks.isNotEmpty()) {
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = tokens.accent,
                                onClick = { actions.onPlayTracks(state.collectionTracks) },
                                modifier = Modifier.height(34.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp))
                                    Text("Play All", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                                }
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
                            isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                            isPlaying = state.isPlaying,
                            isFavorite = track.id in state.favoriteTrackIds,
                            selectionMode = selectionActive,
                            isSelected = track.id in selectedTrackIds,
                            playlists = state.playlists,
                            actions = actions,
                            onToggleSelect = {
                                selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                            },
                        )
                    }
                }
            } else {
                when (state.libraryCategory) {
                    LibraryCategory.PLAYLISTS -> {
                        // Unified Collections 2-column tile grid
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Collections",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textMuted,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.LibraryMusic, "All Songs", "${state.libraryTracks.size}", Modifier.weight(1f)) {
                                        actions.onOpenCollection(LibraryCollection.ALL_SONGS)
                                    }
                                    CollectionTile(Icons.AutoMirrored.Rounded.TrendingUp, "Most Played", "Top plays", Modifier.weight(1f)) {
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

                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Browse & Tools",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textMuted,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.Person, "Artists", "${groupedArtists.size}", Modifier.weight(1f)) {
                                        actions.onSelectCategory(LibraryCategory.ARTISTS)
                                    }
                                    CollectionTile(Icons.Rounded.Album, "Albums", "${groupedAlbums.size}", Modifier.weight(1f)) {
                                        actions.onSelectCategory(LibraryCategory.ALBUMS)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.Folder, "Folders", "${maxOf(state.watchedFolders.size, state.folders.size)}", Modifier.weight(1f)) {
                                        actions.onSelectCategory(LibraryCategory.FOLDERS)
                                    }
                                    CollectionTile(Icons.Rounded.BarChart, "Statistics", "${state.stats.totalTracks} tracks", Modifier.weight(1f)) {
                                        actions.onSelectCategory(LibraryCategory.STATS)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    CollectionTile(Icons.Rounded.History, "Play History", "${state.history.size} plays", Modifier.weight(1f)) {
                                        actions.onSelectCategory(LibraryCategory.HISTORY)
                                    }
                                    CollectionTile(Icons.Rounded.Add, "New Playlist", "Create", Modifier.weight(1f)) {
                                        showCreatePlaylist = true
                                    }
                                }
                            }
                        }

                        // User & Smart Playlists underneath
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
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
                                EmptyLibraryHint("No custom playlists yet", "Tap New Playlist or save your queue as a playlist.")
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

                    LibraryCategory.FOLDERS -> {
                        item {
                            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "Watched Folders (auto-import on change)",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = tokens.textMuted,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        Button(onClick = actions::onAddFolder, shape = tokens.pillShape, modifier = Modifier.weight(1f)) { Text("Add Folder") }
                                        OutlinedButton(
                                            onClick = actions::onRescanLibrary,
                                            enabled = !state.isScanningLibrary,
                                            shape = tokens.pillShape,
                                            modifier = Modifier.weight(1f),
                                        ) { Text(if (state.isScanningLibrary) "Scanning..." else "Rescan Now") }
                                    }
                                }
                            }
                        }
                        items(state.watchedFolders) { folder ->
                            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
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
                                    shape = tokens.cardShape,
                                    onClick = { actions.onOpenBookmark(bm.id) },
                                    modifier = Modifier.fillMaxWidth(),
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
                            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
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
                                        OutlinedButton(
                                            onClick = actions::onRunAnalyze,
                                            shape = tokens.pillShape,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Analyze", maxLines = 1, softWrap = false) }
                                        OutlinedButton(
                                            onClick = { actions.onRunMaintenance(clean = false) },
                                            shape = tokens.pillShape,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Check", maxLines = 1, softWrap = false) }
                                        OutlinedButton(
                                            onClick = { showCleanConfirm = true },
                                            shape = tokens.pillShape,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Clean", maxLines = 1, softWrap = false) }
                                    }
                                }
                            }
                        }
                        if (s.topTracks.isNotEmpty()) {
                            item { Text("Top Tracks", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                            items(s.topTracks, key = { "top_${it.id}" }) { track ->
                                LibraryTrackRow(
                                    track = track,
                                    isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                                    isPlaying = state.isPlaying,
                                    isFavorite = track.id in state.favoriteTrackIds,
                                    selectionMode = selectionActive,
                                    isSelected = track.id in selectedTrackIds,
                                    playlists = state.playlists,
                                    actions = actions,
                                    onToggleSelect = {
                                        selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                                    },
                                )
                            }
                        }
                        if (s.topArtists.isNotEmpty()) {
                            item { Text("Top Artists", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                            items(s.topArtists) { a ->
                                SimpleRow(Icons.Rounded.MusicNote, a.name, "${a.trackCount} ${if (a.trackCount == 1) "track" else "tracks"} · ${a.totalPlays} plays")
                            }
                        }
                        if (s.topAlbums.isNotEmpty()) {
                            item { Text("Top Albums", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                            items(s.topAlbums) { a ->
                                SimpleRow(Icons.Rounded.LibraryMusic, a.name, "${a.trackCount} ${if (a.trackCount == 1) "track" else "tracks"} · ${a.totalPlays} plays")
                            }
                        }
                        if (s.topGenres.isNotEmpty()) {
                            item { Text("Top Genres", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted, modifier = Modifier.padding(top = 6.dp)) }
                            items(s.topGenres) { g ->
                                SimpleRow(Icons.AutoMirrored.Rounded.TrendingUp, g.name, "${g.trackCount} ${if (g.trackCount == 1) "track" else "tracks"} · ${g.totalPlays} plays")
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
                                val isCur = state.currentTrack?.id == entry.trackId && entry.trackId != 0L
                                GlassSurface(
                                    shape = tokens.cardShape,
                                    prominentTint = if (isCur) tokens.accent else null,
                                    onClick = {
                                        actions.onPlayTrack(
                                            TrackItem(entry.trackId, entry.title, entry.artist, "", entry.durationSec, path = entry.path),
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(RoundedCornerShape(9.dp))
                                                .background(tokens.accent.copy(alpha = 0.16f)),
                                        ) {
                                            Icon(Icons.Rounded.History, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(18.dp))
                                            if (isCur) MiniPlayingVisualizerOverlay(isPlaying = state.isPlaying, barsSize = 15.dp)
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(entry.title, style = MaterialTheme.typography.bodyMedium, color = if (isCur) tokens.accent else tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${entry.artist} · ${formatDuration(entry.durationSec)} · ${entry.completionPct.toInt()}%", style = MaterialTheme.typography.bodySmall, color = tokens.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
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
                            items(groupedAlbums, key = { "alb_${it.key}" }) { (album, tracks) ->
                                SimpleRow(
                                    Icons.Rounded.Album,
                                    album,
                                    "${tracks.size} track${if (tracks.size == 1) "" else "s"} · ${tracks.first().artist}",
                                    onClick = { actions.onOpenDrillGroup(album, tracks) },
                                )
                            }
                        }
                    }

                    LibraryCategory.ARTISTS -> {
                        if (groupedArtists.isEmpty()) {
                            item { EmptyScanHint(state.isScanningLibrary, actions::onRescanLibrary) }
                        } else {
                            items(groupedArtists, key = { "art_${it.key}" }) { (artist, tracks) ->
                                SimpleRow(
                                    Icons.Rounded.Person,
                                    artist,
                                    "${tracks.size} track${if (tracks.size == 1) "" else "s"}",
                                    onClick = { actions.onOpenDrillGroup(artist, tracks) },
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
                                    isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                                    isPlaying = state.isPlaying,
                                    isFavorite = track.id in state.favoriteTrackIds,
                                    selectionMode = selectionActive,
                                    isSelected = track.id in selectedTrackIds,
                                    playlists = state.playlists,
                                    actions = actions,
                                    onToggleSelect = {
                                        selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating glass batch actions toolbar when Library tracks are multi-selected
        AnimatedVisibility(
            visible = selectionActive,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                slideInVertically(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) { it / 2 },
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                slideOutVertically(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) { it / 2 },
        ) {
            val selectedTracks = remember(selectedTrackIds, allKnownTracksById) {
                selectedTrackIds.mapNotNull { allKnownTracksById[it] }
            }
            GlassSurface(
                shape = tokens.dockShape,
                isDock = true,
                prominentTint = tokens.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(onClick = { selectedTrackIds = emptySet() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear selection", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            text = "${selectedTracks.size} selected",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.accent,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = {
                                selectedTrackIds = emptySet()
                                actions.onPlayTracks(selectedTracks)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Play selected", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = {
                                selectedTrackIds = emptySet()
                                actions.onQueueTracksBatch(selectedTracks)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.Queue, contentDescription = "Add selected to queue", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                        }
                        val userPlaylists = state.playlists.filterNot { it.name.equals("Favorites", ignoreCase = true) || it.isSmart }
                        if (userPlaylists.isNotEmpty()) {
                            Box {
                                IconButton(
                                    onClick = { batchPlaylistMenuOpen = true },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Add selected to playlist", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                                }
                                DropdownMenu(
                                    expanded = batchPlaylistMenuOpen,
                                    onDismissRequest = { batchPlaylistMenuOpen = false },
                                ) {
                                    userPlaylists.forEach { pl ->
                                        DropdownMenuItem(
                                            text = { Text("Add to ${pl.name}") },
                                            onClick = {
                                                batchPlaylistMenuOpen = false
                                                selectedTrackIds = emptySet()
                                                actions.onAddTracksToPlaylistBatch(pl.id, selectedTracks)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                selectedTrackIds = emptySet()
                                actions.onRemoveTracksFromLibraryBatch(selectedTracks)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove selected", tint = tokens.accent, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        // Floating glass mini-player dock
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            FloatingMiniPlayerDock(
                track = state.currentTrack,
                queueName = state.activeQueueName,
                isPlaying = state.isPlaying,
                fallbackProgress = state.progress,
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
    isCurrent: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    playlists: List<PlaylistItem>,
    actions: LibraryActions,
    onToggleSelect: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var menuOpen by remember { mutableStateOf(false) }
    var thumb by remember(track.path) { mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path)) }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = PlatformArtwork.loadThumbnail(track.path)
        }
    }

    GlassSurface(
        shape = tokens.cardShape,
        prominentTint = if (isSelected || isCurrent) tokens.accent else null,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() else actions.onPlayTrack(track) },
                onLongClick = onToggleSelect,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        ) {
            if (selectionMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                    contentDescription = if (isSelected) "Selected" else "Not selected",
                    tint = if (isSelected) tokens.accent else tokens.textMuted,
                    modifier = Modifier.size(20.dp),
                )
            }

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
                    SeededAmbientGradient(track.album, tokens.isDark, subtle = false, Modifier.fillMaxSize())
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = tokens.textPrimary.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
                }
                if (isCurrent) {
                    MiniPlayingVisualizerOverlay(isPlaying = isPlaying)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (isCurrent) tokens.accent else tokens.textPrimary,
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
            if (!selectionMode) {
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
        shape = tokens.cardShape,
        onClick = onClick,
        modifier = modifier.height(64.dp),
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
                    .clip(tokens.buttonShape)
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
        shape = tokens.cardShape,
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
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
private fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, smartQuery: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var smartQuery by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = smartQuery,
                    onValueChange = { smartQuery = it },
                    label = { Text("Smart query (optional, e.g. genre:Ambient)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { Button(onClick = { onConfirm(name, smartQuery) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
        shape = tokens.cardShape,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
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
    GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
        }
    }
}

@Composable
private fun EmptyScanHint(scanning: Boolean, onRescan: () -> Unit) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("No tracks indexed yet", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            Text(
                "Add a folder or scan your Music & Downloads folders to auto-import tracks.",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textMuted,
            )
            Button(onClick = onRescan, enabled = !scanning, shape = tokens.pillShape) {
                Text(if (scanning) "Scanning..." else "Scan Music Folders")
            }
        }
    }
}
