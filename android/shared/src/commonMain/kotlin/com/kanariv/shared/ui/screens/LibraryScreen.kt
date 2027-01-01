package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.components.FloatingMiniPlayerDock
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.MiniPlayingVisualizerOverlay
import com.kanariv.shared.ui.components.ReorderEntry
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.components.dragReorderContainer
import com.kanariv.shared.ui.components.rememberDragReorderState
import com.kanariv.shared.ui.components.ThemedDialog
import com.kanariv.shared.ui.components.ThemedDropdownItem
import com.kanariv.shared.ui.components.ThemedDropdownMenu
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.LibraryCategory
import com.kanariv.shared.ui.state.LibraryCollection
import com.kanariv.shared.ui.state.PlaylistItem
import com.kanariv.shared.ui.state.StatRankItem
import com.kanariv.shared.ui.state.StatsTimeRange
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import kotlinx.coroutines.launch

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
    fun onPreviewTrack(track: TrackItem) {}
    fun onStopPreview() {}
    fun onSeekPreview(seconds: Double) {}
    fun onOpenTrackOptions(track: TrackItem, playlistId: Long? = null) {}
    fun onToggleTrackFavorite(track: TrackItem)
    fun onRemoveTrackFromLibrary(track: TrackItem)
    fun onRemoveTracksFromLibraryBatch(tracks: List<TrackItem>) {}
    fun onAddTrackToPlaylist(playlistId: Long, track: TrackItem)
    fun onAddTracksToPlaylistBatch(playlistId: Long, tracks: List<TrackItem>) {}
    fun onBatchEditTags(
        tracks: List<TrackItem>,
        artist: String?,
        album: String?,
        albumArtist: String?,
        genre: String?,
        year: String?,
    ) {}
    fun onReorderPlaylistTrack(playlistId: Long, from: Int, to: Int) {}
    fun onExportPlaylist(playlist: PlaylistItem, format: String) {}
    fun onImportPlaylist() {}
    fun onAddFolder()
    fun onImportAudio() {}
    fun onRemoveFolder(path: String)
    fun onRescanLibrary()
    fun onOpenCollection(collection: LibraryCollection)
    fun onSelectStatsTimeRange(range: StatsTimeRange) {}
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
 * Unified offline Library screen with:
 * - Truly floating top & bottom glass docks (tiles and tracks scroll underneath!)
 * - Import Audio File icon button right next to Add Folder (no redundant "Player" button)
 * - Clean 2-column Collections & Browse tile grid (no duplicate New Playlist or Statistics tile)
 * - Most Played drill view with 4 swipeable & tappable sub-tabs (Tracks | Artists | Albums | Genres)
 *   strictly excluding 0-play entries
 * - Library Statistics & Maintenance card anchored at the bottom of the Library root screen
 * - Consistent themed squeeze popups & dialogs across every menu
 */
@Composable
fun LibraryScreen(
    state: KanarivUiState,
    actions: LibraryActions,
    onRegisterBackHandler: ((() -> Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val reducedMotion = motionMode != MotionMode.FULL
    val haptics = LocalHapticFeedback.current
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<PlaylistItem?>(null) }
    var showCleanConfirm by remember { mutableStateOf(false) }
    var showBatchTagDialog by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var batchPlaylistMenuOpen by remember { mutableStateOf(false) }
    var drillSortKey by remember { mutableStateOf("default") }
    var sortMenuOpen by remember { mutableStateOf(false) }

    val selectionActive = selectedTrackIds.isNotEmpty()

    LaunchedEffect(state.libraryCategory, state.activeCollection, state.activePlaylist, state.activeDrillTitle) {
        selectedTrackIds = emptySet()
        drillSortKey = "default"
    }

    androidx.compose.runtime.SideEffect {
        onRegisterBackHandler?.invoke {
            if (selectedTrackIds.isNotEmpty()) {
                selectedTrackIds = emptySet()
                true
            } else {
                false
            }
        }
    }

    val sortedCollectionTracks = remember(state.collectionTracks, drillSortKey) {
        when (drillSortKey) {
            "title" -> state.collectionTracks.sortedBy { it.title.lowercase() }
            "artist" -> state.collectionTracks.sortedBy { it.artist.lowercase() }
            "album" -> state.collectionTracks.sortedBy { it.album.lowercase() }
            "duration" -> state.collectionTracks.sortedByDescending { it.durationSec }
            "plays" -> state.collectionTracks.sortedByDescending { it.playCount }
            else -> state.collectionTracks
        }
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
        ThemedDialog(
            onDismissRequest = { showCleanConfirm = false },
            title = "Clean Missing Tracks",
            confirmText = "Clean",
            onConfirm = { showCleanConfirm = false; actions.onRunMaintenance(clean = true) },
        ) {
            Text(
                text = "Remove entries from the library whose audio files no longer exist on disk?",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textMuted,
            )
        }
    }

    if (showBatchTagDialog && selectedTrackIds.isNotEmpty()) {
        val batchTargets = remember(selectedTrackIds, allKnownTracksById) {
            selectedTrackIds.mapNotNull { allKnownTracksById[it] }
        }
        BatchTagEditDialog(
            trackCount = batchTargets.size,
            onDismiss = { showBatchTagDialog = false },
            onConfirm = { artist, album, albumArtist, genre, year ->
                showBatchTagDialog = false
                selectedTrackIds = emptySet()
                actions.onBatchEditTags(batchTargets, artist, album, albumArtist, genre, year)
            },
        )
    }

    val drillTitle = state.activeCollection?.label ?: state.activePlaylist?.name ?: state.activeDrillTitle
    val isInCategorySubView = state.libraryCategory != LibraryCategory.PLAYLISTS
    val hasActiveSearch = state.librarySearchQuery.isNotBlank()
    val isMostPlayedView = state.activeCollection == LibraryCollection.MOST_PLAYED
    val totalSongCount = maxOf(state.stats.totalTracks, state.libraryTracks.size)

    // Full-screen BoxWithConstraints so content scrolls BEHIND the floating docks
    // and switches to single-row top dock + 4-column tiles in landscape!
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding(),
    ) {
        val isLandscape = maxWidth > maxHeight && maxWidth >= 560.dp
        val topContentPad = if (isLandscape) 78.dp else 132.dp
        val bottomContentPad = if (selectionActive) 144.dp else 90.dp

        // Smooth directional AnimatedContent across Library root, categories, and drill-downs!
        val viewKey = Triple(state.libraryCategory, drillTitle, isMostPlayedView)
        AnimatedContent(
            targetState = viewKey,
            transitionSpec = {
                val enteringDrill = (targetState.second != null && initialState.second == null) ||
                    (targetState.first != LibraryCategory.PLAYLISTS && initialState.first == LibraryCategory.PLAYLISTS)
                MotionTokens.tabSlideEnter(forward = enteringDrill, reducedMotion = reducedMotion, motionMode = motionMode) togetherWith
                    MotionTokens.tabSlideExit(forward = enteringDrill, reducedMotion = reducedMotion, motionMode = motionMode)
            },
            label = "libraryViewTransition",
            modifier = Modifier.fillMaxSize(),
        ) { (cat, currentDrill, mostPlayed) ->
        if (mostPlayed) {
            // Swipeable & tappable 4-tab Most Played experience (Tracks | Artists | Albums | Genres)
            MostPlayedTabbedContent(
                state = state,
                actions = actions,
                selectionActive = selectionActive,
                selectedTrackIds = selectedTrackIds,
                onToggleSelect = { id ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    selectedTrackIds = if (id in selectedTrackIds) selectedTrackIds - id else selectedTrackIds + id
                },
                topPadding = topContentPad,
                bottomPadding = bottomContentPad,
            )
        } else {
            val colBaseEntries = remember(sortedCollectionTracks) {
                val seen = HashMap<String, Int>()
                sortedCollectionTracks.map { t ->
                    val base = "${t.id}_${t.path}"
                    val occ = seen[base] ?: 0
                    seen[base] = occ + 1
                    ReorderEntry(
                        key = "col_${base}_$occ",
                        value = t,
                    )
                }
            }
            val libraryListState = rememberLazyListState()
            val activeManualPlForReorder = state.activePlaylist?.takeIf { !it.isSmart }
            val plReorderState = rememberDragReorderState<TrackItem>(
                listState = libraryListState,
                headerItemCount = 1,
                onSwapTick = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                onCommitMove = { from, to ->
                    activeManualPlForReorder?.let { pl ->
                        actions.onReorderPlaylistTrack(pl.id, from, to)
                    }
                },
            )
            val plPlacementSpring = remember {
                spring(
                    dampingRatio = 0.85f,
                    stiffness = 500f,
                    visibilityThreshold = IntOffset.VisibilityThreshold,
                )
            }
            val userPlaylists = remember(state.playlists) {
                state.playlists.filterNot { it.name.equals("Favorites", ignoreCase = true) }
            }
            val indexedOnly = remember(state.folders, state.watchedFolders) {
                val watchedSet = state.watchedFolders.toHashSet()
                state.folders.filterNot { it in watchedSet }
            }
            val canReorderManualPlaylist = currentDrill != null &&
                activeManualPlForReorder != null &&
                drillSortKey == "default" &&
                !selectionActive
            LazyColumn(
                state = libraryListState,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = topContentPad, bottom = bottomContentPad),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .dragReorderContainer(
                        state = plReorderState,
                        enabled = canReorderManualPlaylist,
                        entries = colBaseEntries,
                        handleHitWidth = 54.dp,
                        onDragStartHaptic = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                    ),
            ) {
                if (hasActiveSearch && currentDrill == null && cat == LibraryCategory.PLAYLISTS) {
                    item {
                        Text(
                            text = "${filteredTracks.size} search result${if (filteredTracks.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textMuted,
                        )
                    }
                    if (filteredTracks.isEmpty()) {
                        item { EmptyLibraryHint("No matching tracks", "Try another title, artist, or album keyword.") }
                    } else {
                        items(filteredTracks, key = { "search_${it.id}_${it.path}" }) { track ->
                            LibraryTrackRow(
                                track = track,
                                isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                                isPlaying = state.isPlaying,
                                isFavorite = track.id in state.favoriteTrackIds,
                                selectionMode = selectionActive,
                                isSelected = track.id in selectedTrackIds,
                                actions = actions,
                                onToggleSelect = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                                },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                } else if (currentDrill != null) {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "${sortedCollectionTracks.size} track${if (sortedCollectionTracks.size == 1) "" else "s"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textMuted,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (sortedCollectionTracks.size > 1) {
                                    Box {
                                        GlassSurface(
                                            shape = tokens.pillShape,
                                            prominentTint = if (drillSortKey != "default") tokens.accent else null,
                                            onClick = { sortMenuOpen = true },
                                            modifier = Modifier.height(34.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                            ) {
                                                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort tracks", tint = if (drillSortKey != "default") tokens.accent else tokens.textPrimary, modifier = Modifier.size(16.dp))
                                                Text("Sort", style = MaterialTheme.typography.labelMedium, color = if (drillSortKey != "default") tokens.accent else tokens.textPrimary)
                                            }
                                        }
                                        ThemedDropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                                            listOf(
                                                "default" to "Default Order",
                                                "title" to "Title (A–Z)",
                                                "artist" to "Artist (A–Z)",
                                                "album" to "Album (A–Z)",
                                                "duration" to "Longest First",
                                                "plays" to "Most Played",
                                            ).forEach { (k, lbl) ->
                                                ThemedDropdownItem(
                                                    text = lbl,
                                                    selected = drillSortKey == k,
                                                    onClick = { sortMenuOpen = false; drillSortKey = k },
                                                )
                                            }
                                        }
                                    }
                                }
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
                                } else if (sortedCollectionTracks.isNotEmpty()) {
                                    GlassSurface(
                                        shape = tokens.pillShape,
                                        prominentTint = tokens.accent,
                                        onClick = { actions.onPlayTracks(sortedCollectionTracks) },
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
                    }
                    if (sortedCollectionTracks.isEmpty()) {
                        item {
                            val hint = when (state.activeCollection) {
                                LibraryCollection.RECENTLY_PLAYED -> "Tracks you listen to will appear here — unplayed tracks are excluded."
                                LibraryCollection.FAVOURITES -> "Tap the heart icon on any track to add it to Favorites."
                                else -> "Add tracks or scan folders to populate this collection."
                            }
                            EmptyLibraryHint("No tracks in $currentDrill", hint)
                        }
                    } else {
                        val activeManualPl = state.activePlaylist?.takeIf { !it.isSmart }
                        val canReorderPl = activeManualPl != null && drillSortKey == "default" && !selectionActive
                        val activeColEntries = plReorderState.workingItems ?: colBaseEntries
                        itemsIndexed(activeColEntries, key = { _, entry -> entry.key }) { _, entry ->
                            val track = entry.value
                            val isDragging = canReorderPl && plReorderState.draggingKey == entry.key
                            LibraryTrackRow(
                                track = track,
                                isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                                isPlaying = state.isPlaying,
                                isFavorite = track.id in state.favoriteTrackIds,
                                selectionMode = selectionActive,
                                isSelected = track.id in selectedTrackIds,
                                actions = actions,
                                activePlaylistId = state.activePlaylist?.id,
                                onToggleSelect = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                                },
                                canDragReorder = canReorderPl,
                                isDragging = isDragging,
                                modifier = Modifier
                                    .zIndex(if (isDragging) 10f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDragging) plReorderState.currentTranslationY(entry.key) else 0f
                                    }
                                    .animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = if (isDragging || reducedMotion) null else plPlacementSpring,
                                    ),
                            )
                        }
                    }
                } else {
                    when (cat) {
                        LibraryCategory.PLAYLISTS -> {
                            // Unified Collections & Browse tile grid
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "Collections",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = tokens.textMuted,
                                    )
                                    if (isLandscape) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            CollectionTile(Icons.Rounded.LibraryMusic, "All Songs", "$totalSongCount", Modifier.weight(1f)) {
                                                actions.onOpenCollection(LibraryCollection.ALL_SONGS)
                                            }
                                            CollectionTile(Icons.AutoMirrored.Rounded.TrendingUp, "Most Played", "Top charts", Modifier.weight(1f)) {
                                                actions.onOpenCollection(LibraryCollection.MOST_PLAYED)
                                            }
                                            CollectionTile(Icons.Rounded.History, "Recently Played", "Latest plays", Modifier.weight(1f)) {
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
                                            CollectionTile(Icons.Rounded.History, "Play History", "${state.history.size} plays", Modifier.weight(1f)) {
                                                actions.onSelectCategory(LibraryCategory.HISTORY)
                                            }
                                            Spacer(Modifier.weight(2f))
                                        }
                                    } else {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            CollectionTile(Icons.Rounded.LibraryMusic, "All Songs", "$totalSongCount", Modifier.weight(1f)) {
                                                actions.onOpenCollection(LibraryCollection.ALL_SONGS)
                                            }
                                            CollectionTile(Icons.AutoMirrored.Rounded.TrendingUp, "Most Played", "Top charts", Modifier.weight(1f)) {
                                                actions.onOpenCollection(LibraryCollection.MOST_PLAYED)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            CollectionTile(Icons.Rounded.History, "Recently Played", "Latest plays", Modifier.weight(1f)) {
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
                                            text = "Browse",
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
                                            CollectionTile(Icons.Rounded.History, "Play History", "${state.history.size} plays", Modifier.weight(1f)) {
                                                actions.onSelectCategory(LibraryCategory.HISTORY)
                                            }
                                        }
                                    }
                                }
                            }

                            // Playlists section (single "+ New" button — zero redundancy!)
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
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        GlassSurface(
                                            shape = tokens.pillShape,
                                            onClick = actions::onImportPlaylist,
                                            modifier = Modifier.height(32.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                            ) {
                                                Icon(Icons.Rounded.FileUpload, contentDescription = null, tint = tokens.textPrimary, modifier = Modifier.size(15.dp))
                                                Text("Import", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                                            }
                                        }
                                        GlassSurface(
                                            shape = tokens.pillShape,
                                            prominentTint = tokens.accent,
                                            onClick = { showCreatePlaylist = true },
                                            modifier = Modifier.height(32.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                            ) {
                                                Icon(Icons.Rounded.Add, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp))
                                                Text("New", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                                            }
                                        }
                                    }
                                }
                            }

                            if (userPlaylists.isEmpty()) {
                                item {
                                    EmptyLibraryHint("No custom playlists yet", "Tap + New or save your active queue as a playlist.")
                                }
                            } else {
                                items(userPlaylists, key = { "pl_${it.id}" }) { pl ->
                                    PlaylistRow(
                                        playlist = pl,
                                        onOpen = { actions.onOpenPlaylist(pl) },
                                        onPlay = { actions.onLoadPlaylist(pl) },
                                        onRename = { renameTarget = pl },
                                        onExport = { fmt -> actions.onExportPlaylist(pl, fmt) },
                                        onDelete = { actions.onDeletePlaylist(pl) },
                                    )
                                }
                            }

                            // Library Statistics & Maintenance card anchored at the bottom of Library!
                            item {
                                Spacer(Modifier.height(6.dp))
                                LibraryStatsSummaryCard(
                                    state = state,
                                    onAnalyze = actions::onRunAnalyze,
                                    onCheck = { actions.onRunMaintenance(clean = false) },
                                    onClean = { showCleanConfirm = true },
                                )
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
                                            GlassSurface(
                                                shape = tokens.pillShape,
                                                prominentTint = tokens.accent,
                                                onClick = actions::onAddFolder,
                                                modifier = Modifier.weight(1f).height(38.dp),
                                            ) {
                                                Text("Add Folder", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                                            }
                                            GlassSurface(
                                                shape = tokens.pillShape,
                                                onClick = if (!state.isScanningLibrary) actions::onRescanLibrary else null,
                                                modifier = Modifier.weight(1f).height(38.dp),
                                            ) {
                                                Text(if (state.isScanningLibrary) "Scanning..." else "Rescan Now", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                                            }
                                        }
                                    }
                                }
                            }
                            items(state.watchedFolders, key = { "wf_$it" }) { folder ->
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
                            items(indexedOnly, key = { "if_$it" }) { folder ->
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

                        LibraryCategory.HISTORY -> {
                            if (state.history.isNotEmpty()) {
                                item {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("${state.history.size} recent plays", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                                        GlassSurface(shape = tokens.pillShape, onClick = actions::onClearHistory, modifier = Modifier.height(32.dp)) {
                                            Text("Clear History", style = MaterialTheme.typography.labelSmall, color = tokens.accent, modifier = Modifier.padding(horizontal = 12.dp))
                                        }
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
                                item { EmptyLibraryHint("No playback history yet", "Tracks you listen to will appear here.") }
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
                                        actions = actions,
                                        onToggleSelect = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selectedTrackIds = if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
                                        },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        // Truly Floating Top Dock (header + Import Audio + Add Folder + Rescan + Search)
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            val navAndTitle: @Composable () -> Unit = {
                if (drillTitle != null || isInCategorySubView) {
                    GlassIconPill(modifier = Modifier.size(if (isLandscape) 34.dp else 38.dp)) {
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
                    GlassIconPill(modifier = Modifier.size(if (isLandscape) 34.dp else 38.dp)) {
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

            val topActions: @Composable () -> Unit = {
                val btnSize = if (isLandscape) 34.dp else 36.dp
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GlassIconPill(modifier = Modifier.size(btnSize)) {
                        IconButton(onClick = actions::onImportAudio) {
                            Icon(Icons.Rounded.AudioFile, contentDescription = "Import audio file", tint = tokens.textPrimary, modifier = Modifier.size(19.dp))
                        }
                    }
                    GlassIconPill(modifier = Modifier.size(btnSize)) {
                        IconButton(onClick = actions::onAddFolder) {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Add watched folder", tint = tokens.textPrimary, modifier = Modifier.size(19.dp))
                        }
                    }
                    GlassIconPill(modifier = Modifier.size(btnSize)) {
                        IconButton(onClick = actions::onRescanLibrary, enabled = !state.isScanningLibrary) {
                            if (state.isScanningLibrary) {
                                CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 2.dp, color = tokens.accent)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library", tint = tokens.textPrimary, modifier = Modifier.size(19.dp))
                            }
                        }
                    }
                }
            }

            val searchField: @Composable (Modifier) -> Unit = { fieldMod ->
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
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedBorderColor = tokens.accent,
                        unfocusedBorderColor = tokens.pillBorder,
                    ),
                    modifier = fieldMod,
                )
            }

            if (isLandscape) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    navAndTitle()
                    searchField(Modifier.weight(1f))
                    topActions()
                }
            } else {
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            navAndTitle()
                        }
                        topActions()
                    }
                    searchField(Modifier.fillMaxWidth())
                }
            }
        }

        // Outside-tap dismissal layer while quick-audition preview is active
        if (!state.previewingTrackPath.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = actions::onStopPreview,
                    ),
            )
        }

        // Truly Floating Bottom Dock Cluster (Batch Toolbar + Mini-Player / Preview Dock)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedVisibility(
                visible = selectionActive,
                enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), initialScale = 0.88f, motionMode = motionMode),
                exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), targetScale = 0.88f, motionMode = motionMode),
            ) {
                val selectedTracks = remember(selectedTrackIds, allKnownTracksById) {
                    selectedTrackIds.mapNotNull { allKnownTracksById[it] }
                }
                GlassSurface(
                    shape = tokens.dockShape,
                    isDock = true,
                    prominentTint = tokens.accent,
                    modifier = Modifier.fillMaxWidth(),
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
                                    ThemedDropdownMenu(
                                        expanded = batchPlaylistMenuOpen,
                                        onDismissRequest = { batchPlaylistMenuOpen = false },
                                    ) {
                                        userPlaylists.forEach { pl ->
                                            ThemedDropdownItem(
                                                text = "Add to ${pl.name}",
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
                                onClick = { showBatchTagDialog = true },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Batch edit tags", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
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

            FloatingMiniPlayerDock(
                track = state.currentTrack,
                queueName = state.activeQueueName,
                isPlaying = state.isPlaying,
                fallbackProgress = state.progress,
                onTogglePlayPause = actions::onTogglePlayPause,
                onNext = actions::onNext,
                onPrev = actions::onPrev,
                onExpand = actions::onBackToPlayer,
                previewActive = !state.previewingTrackPath.isNullOrBlank(),
                previewTitle = state.previewingTrackTitle,
                onSeekPreview = actions::onSeekPreview,
                onStopPreview = actions::onStopPreview,
            )
        }
    }
}

/**
 * Swipeable & tappable 4-tab Most Played screen (`Tracks | Artists | Albums | Genres`),
 * strictly excluding 0-play entries across all four tabs.
 */
@Composable
private fun MostPlayedTabbedContent(
    state: KanarivUiState,
    actions: LibraryActions,
    selectionActive: Boolean,
    selectedTrackIds: Set<Long>,
    onToggleSelect: (Long) -> Unit,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
) {
    val tokens = LocalKanarivTokens.current
    val tabs = listOf("Tracks", "Artists", "Albums", "Genres", "Recap")
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    val playedTracks = remember(state.collectionTracks, state.stats.topTracks) {
        val base = if (state.collectionTracks.isNotEmpty()) state.collectionTracks else state.stats.topTracks
        base.filter { it.playCount > 0L }
    }
    val topArtists = remember(state.stats.topArtists) { state.stats.topArtists.filter { it.totalPlays > 0L } }
    val topAlbums = remember(state.stats.topAlbums) { state.stats.topAlbums.filter { it.totalPlays > 0L } }
    val topGenres = remember(state.stats.topGenres) { state.stats.topGenres.filter { it.totalPlays > 0L } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding),
    ) {
        // Time-range chips (`All Time | 30 Days | 7 Days`) powered by LibraryStats(since_ms)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp),
        ) {
            StatsTimeRange.entries.forEach { range ->
                val selected = state.statsTimeRange == range
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (selected) tokens.accent else null,
                    onClick = { actions.onSelectStatsTimeRange(range) },
                    modifier = Modifier.weight(1f).height(30.dp),
                ) {
                    Text(
                        text = range.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (selected) tokens.accent else tokens.textMuted,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }

        // Glass tab bar (tap OR swipe left/right between pages!)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = pagerState.currentPage == idx
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (selected) tokens.accent else null,
                    onClick = { scope.launch { pagerState.animateScrollToPage(idx) } },
                    modifier = Modifier.weight(1f).height(34.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (selected) tokens.accent else tokens.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { page ->
            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                when (page) {
                    0 -> {
                        if (playedTracks.isEmpty()) {
                            item { EmptyLibraryHint("No played tracks yet", "Tracks with at least 1 play will be ranked here.") }
                        } else {
                            items(playedTracks, key = { "mp_t_${it.id}" }) { track ->
                                LibraryTrackRow(
                                    track = track,
                                    isCurrent = state.currentTrack?.id == track.id && track.id != 0L,
                                    isPlaying = state.isPlaying,
                                    isFavorite = track.id in state.favoriteTrackIds,
                                    selectionMode = selectionActive,
                                    isSelected = track.id in selectedTrackIds,
                                    actions = actions,
                                    onToggleSelect = { onToggleSelect(track.id) },
                                    playCountBadge = "${track.playCount}x",
                                )
                            }
                        }
                    }

                    1 -> {
                        if (topArtists.isEmpty()) {
                            item { EmptyLibraryHint("No played artists yet", "Artists with at least 1 play will appear here.") }
                        } else {
                            items(topArtists, key = { "mp_ar_${it.name}" }) { artist ->
                                RankEntityRow(Icons.Rounded.Person, artist) {
                                    val matching = state.libraryTracks.filter { it.artist.equals(artist.name, ignoreCase = true) }
                                    if (matching.isNotEmpty()) actions.onOpenDrillGroup(artist.name, matching)
                                }
                            }
                        }
                    }

                    2 -> {
                        if (topAlbums.isEmpty()) {
                            item { EmptyLibraryHint("No played albums yet", "Albums with at least 1 play will appear here.") }
                        } else {
                            items(topAlbums, key = { "mp_al_${it.name}" }) { album ->
                                RankEntityRow(Icons.Rounded.Album, album) {
                                    val matching = state.libraryTracks.filter { it.album.equals(album.name, ignoreCase = true) }
                                    if (matching.isNotEmpty()) actions.onOpenDrillGroup(album.name, matching)
                                }
                            }
                        }
                    }

                    3 -> {
                        if (topGenres.isEmpty()) {
                            item { EmptyLibraryHint("No played genres yet", "Genres with at least 1 play will appear here.") }
                        } else {
                            items(topGenres, key = { "mp_g_${it.name}" }) { genre ->
                                RankEntityRow(Icons.AutoMirrored.Rounded.TrendingUp, genre) {
                                    val matching = state.libraryTracks.filter { it.genre.equals(genre.name, ignoreCase = true) }
                                    if (matching.isNotEmpty()) actions.onOpenDrillGroup(genre.name, matching)
                                }
                            }
                        }
                    }
                    else -> {
                        item(key = "recap_summary") {
                            ListeningRecapCard(recap = state.listeningRecap)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningRecapCard(
    recap: com.kanariv.shared.ui.state.ListeningRecapState,
) {
    val tokens = LocalKanarivTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "On-Device Listening Recap",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                )
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    StatMetric("Listen Time", formatDuration(recap.totalListenMs / 1000.0))
                    StatMetric("Plays", recap.totalPlays.toString())
                    StatMetric("Artists", recap.uniqueArtists.toString())
                }
                HorizontalDivider(color = tokens.pillBorder)
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    StatMetric("Current Streak", "${recap.currentStreakDays}d")
                    StatMetric("Best Streak", "${recap.longestStreakDays}d")
                    StatMetric("Peak Hour", "${recap.peakHour.toString().padStart(2, '0')}:00")
                }
            }
        }
        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Listening Calendar (Last 12 Weeks)",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                )
                val maxPlays = (recap.daily.maxOfOrNull { it.playCount } ?: 1).coerceAtLeast(1)
                val last84 = recap.daily.takeLast(84)
                if (last84.isEmpty()) {
                    Text(
                        text = "Play tracks to populate your on-device listening calendar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textMuted,
                    )
                } else {
                    val cols = 12
                    val rows = 7
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        for (c in 0 until cols) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                for (r in 0 until rows) {
                                    val idx = c * rows + r
                                    val bucket = last84.getOrNull(idx)
                                    val intensity = if (bucket == null || bucket.playCount <= 0) {
                                        0.08f
                                    } else {
                                        (0.22f + 0.78f * (bucket.playCount.toFloat() / maxPlays.toFloat())).coerceIn(0.22f, 1f)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(12.dp)
                                            .clip(tokens.pillShape)
                                            .background(tokens.accent.copy(alpha = intensity)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (recap.topArtists.isNotEmpty() || recap.topGenres.isNotEmpty()) {
            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Top Highlights",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                    )
                    recap.topArtists.take(5).forEachIndexed { idx, (name, plays) ->
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "${idx + 1}. $name",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "$plays plays",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.accent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RankEntityRow(
    icon: ImageVector,
    item: StatRankItem,
    onClick: () -> Unit,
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .clip(tokens.buttonShape)
                    .background(tokens.accent.copy(alpha = 0.16f)),
            ) {
                Icon(icon, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(19.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${item.trackCount} ${if (item.trackCount == 1) "track" else "tracks"}", style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
            }
            GlassSurface(shape = tokens.pillShape, prominentTint = tokens.accent) {
                Text(
                    text = "${item.totalPlays} ${if (item.totalPlays == 1L) "play" else "plays"}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.accent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun LibraryStatsSummaryCard(
    state: KanarivUiState,
    onAnalyze: () -> Unit,
    onCheck: () -> Unit,
    onClean: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val s = state.stats
    GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Library Statistics",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.textPrimary,
            )
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                StatMetric("Tracks", maxOf(s.totalTracks, state.libraryTracks.size).toString())
                StatMetric("Playlists", s.totalPlaylists.toString())
                StatMetric("Queues", maxOf(s.totalQueues, state.queues.size).toString())
            }
            HorizontalDivider(color = tokens.pillBorder)
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                StatMetric("Total Duration", formatDuration(s.totalDurationMs / 1000.0))
                StatMetric("Total Played", formatDuration(s.totalPlayTimeMs / 1000.0))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                GlassSurface(shape = tokens.pillShape, onClick = onAnalyze, modifier = Modifier.weight(1f).height(34.dp)) {
                    Text("Analyze RG", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                }
                GlassSurface(shape = tokens.pillShape, onClick = onCheck, modifier = Modifier.weight(1f).height(34.dp)) {
                    Text("Check", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                }
                GlassSurface(shape = tokens.pillShape, onClick = onClean, modifier = Modifier.weight(1f).height(34.dp)) {
                    Text("Clean", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                }
            }
            Text(
                text = "Analyze RG measures ReplayGain loudness · Check audits missing files · Clean prunes stale rows",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textMuted,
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
    actions: LibraryActions,
    onToggleSelect: () -> Unit,
    activePlaylistId: Long? = null,
    playCountBadge: String? = null,
    canDragReorder: Boolean = false,
    isDragging: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var thumb by remember(track.path) { mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path)) }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = PlatformArtwork.loadThumbnail(track.path)
        }
    }

    GlassSurface(
        shape = tokens.cardShape,
        isDock = isDragging,
        prominentTint = if (isDragging || isSelected || isCurrent) tokens.accent else null,
        modifier = modifier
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
            if (canDragReorder) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = "Reorder track",
                    tint = if (isDragging) tokens.accent else tokens.textMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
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
            if (playCountBadge != null) {
                Text(
                    text = playCountBadge,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.accent,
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
                IconButton(
                    onClick = { actions.onOpenTrackOptions(track, playlistId = activePlaylistId) },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Track options",
                        tint = tokens.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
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
    onExport: (String) -> Unit,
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
                ThemedDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    ThemedDropdownItem(text = "Play All", onClick = { menuOpen = false; onPlay() })
                    ThemedDropdownItem(text = "Rename", onClick = { menuOpen = false; onRename() })
                    ThemedDropdownItem(text = "Export (.m3u)", onClick = { menuOpen = false; onExport("m3u") })
                    ThemedDropdownItem(text = "Export (.pls)", onClick = { menuOpen = false; onExport("pls") })
                    ThemedDropdownItem(text = "Export (.json)", onClick = { menuOpen = false; onExport("json") })
                    ThemedDropdownItem(text = "Delete", onClick = { menuOpen = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun BatchTagEditDialog(
    trackCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (artist: String?, album: String?, albumArtist: String?, genre: String?, year: String?) -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }
    var albumArtist by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    ThemedDialog(
        onDismissRequest = onDismiss,
        title = "Batch Edit Tags ($trackCount tracks)",
        confirmText = "Apply",
        onConfirm = {
            onConfirm(
                artist.takeIf { it.isNotBlank() },
                album.takeIf { it.isNotBlank() },
                albumArtist.takeIf { it.isNotBlank() },
                genre.takeIf { it.isNotBlank() },
                year.takeIf { it.isNotBlank() },
            )
        },
    ) {
        Text(
            text = "Leave fields blank to keep existing values.",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.textMuted,
        )
        OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Album") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = albumArtist, onValueChange = { albumArtist = it }, label = { Text("Album Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(value = genre, onValueChange = { genre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.weight(1.4f))
            OutlinedTextField(value = year, onValueChange = { year = it.filter(Char::isDigit).take(4) }, label = { Text("Year") }, singleLine = true, modifier = Modifier.weight(1f))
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
    ThemedDialog(
        onDismissRequest = onDismiss,
        title = "New Playlist",
        confirmText = "Create",
        onConfirm = { onConfirm(name, smartQuery) },
    ) {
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
    ThemedDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmText = confirmLabel,
        onConfirm = { onConfirm(value) },
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = { value = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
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
            GlassSurface(
                shape = tokens.pillShape,
                prominentTint = tokens.accent,
                onClick = if (!scanning) onRescan else null,
                modifier = Modifier.height(38.dp),
            ) {
                Text(
                    text = if (scanning) "Scanning..." else "Scan Music Folders",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.accent,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }
}
