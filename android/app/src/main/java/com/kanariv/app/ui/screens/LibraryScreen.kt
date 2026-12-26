package com.kanariv.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kanariv.app.ui.components.FloatingMiniPlayerDock
import com.kanariv.app.ui.components.GlassSurface
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.components.SeededAmbientGradient
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.LibraryCategory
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
    fun onAddFolder()
    fun onRemoveFolder(path: String)
    fun onRescanLibrary()
    fun onLoadPlaylist(name: String)
    fun onOpenBookmark(trackId: Long, positionSec: Double)
    fun onTogglePlayPause()
    fun onNext()
    fun onPrev()
}

/**
 * Offline library screen reached by swiping down from Now Playing.
 * Includes FTS5 search pill, Spotify-style 12 dp fade-gradient filter chips,
 * and the persistent 56 dp floating frosted mini-player dock.
 */
@Composable
fun LibraryScreen(
    state: KanarivUiState,
    actions: LibraryActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header + pill search + fade-gradient category chips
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

                // Spotify-style 12 dp leading fade mask.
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
                LibraryCategory.FOLDERS -> {
                    item {
                        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "Watched Folders (auto-import on change)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textMuted,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Button(onClick = actions::onAddFolder, modifier = Modifier.weight(1f)) {
                                        Text("Add Folder")
                                    }
                                    OutlinedButton(
                                        onClick = actions::onRescanLibrary,
                                        enabled = !state.isScanningLibrary,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (state.isScanningLibrary) "Scanning..." else "Rescan Now")
                                    }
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
                                    Text(
                                        folder.substringAfterLast('/').ifBlank { folder },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = tokens.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        folder,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { actions.onRemoveFolder(folder) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove folder", tint = tokens.textMuted)
                                }
                            }
                        }
                    }
                    val indexedOnly = state.folders.filterNot { it in state.watchedFolders }
                    if (indexedOnly.isNotEmpty()) {
                        items(indexedOnly) { folder ->
                            SimpleRow(Icons.Rounded.Folder, folder.substringAfterLast('/').ifBlank { folder }, folder)
                        }
                    }
                }

                LibraryCategory.PLAYLISTS -> {
                    if (state.playlists.isEmpty()) {
                        item {
                            EmptyLibraryHint("No playlists yet", "Save your active queue as a playlist from the Queue tab.")
                        }
                    } else {
                        items(state.playlists) { playlist ->
                            SimpleRow(
                                Icons.AutoMirrored.Rounded.QueueMusic,
                                playlist,
                                "Tap to load into queue",
                                onClick = { actions.onLoadPlaylist(playlist) },
                            )
                        }
                    }
                }

                LibraryCategory.BOOKMARKS -> {
                    if (state.bookmarks.isEmpty()) {
                        item {
                            EmptyLibraryHint("No bookmarks yet", "Tap the bookmark icon on Now Playing to save a timestamp.")
                        }
                    } else {
                        items(state.bookmarks) { bm ->
                            SimpleRow(
                                Icons.Rounded.Bookmark,
                                "${bm.trackTitle} · ${formatDuration(bm.positionSec)}",
                                bm.note.ifBlank { "Tap to jump to position" },
                                onClick = { actions.onOpenBookmark(bm.trackId, bm.positionSec) },
                            )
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
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { actions.onPlayTrack(track) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                ) {
                                    if (track.artwork != null) {
                                        Image(
                                            bitmap = track.artwork.asImageBitmap(),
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
                                Text(
                                    text = formatDuration(track.durationSec),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tokens.textMuted,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Spotify-inspired 56 dp floating frosted mini-player dock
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

@Composable
private fun SimpleRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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
    override fun onAddFolder() = Unit
    override fun onRemoveFolder(path: String) = Unit
    override fun onRescanLibrary() = Unit
    override fun onLoadPlaylist(name: String) = Unit
    override fun onOpenBookmark(trackId: Long, positionSec: Double) = Unit
    override fun onTogglePlayPause() = Unit
    override fun onNext() = Unit
    override fun onPrev() = Unit
}

@Preview(name = "Library Screen - Dark", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LibraryScreenPreview() {
    KanarivTheme {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            LibraryScreen(PreviewFixtures.sampleState, NoOpLibraryActions)
        }
    }
}
