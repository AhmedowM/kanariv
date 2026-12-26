package com.kanariv.shared.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens

/**
 * Callbacks emitted by [QueueScreen].
 */
interface QueueActions {
    fun onBack()
    fun onSelectQueue(queueId: Long)
    fun onCreateQueue(name: String)
    fun onDeleteQueue(queueId: Long)
    fun onResumeQueue()
    fun onToggleReorder()
    fun onMoveTrack(from: Int, to: Int)
    fun onRemoveTrack(index: Int)
    fun onClearQueue()
    fun onSaveQueueAsPlaylist(name: String)
    fun onSearchChange(query: String)
    fun onJumpToTrack(index: Int)
}

/**
 * Musicolet-inspired multi-queue screen with queue CRUD (create/switch/delete),
 * reorder controls (`QueueMove`), per-track removal (`QueueRemove`), clear queue,
 * save as playlist, async thumbnails, and pinned in-queue search.
 */
@Composable
fun QueueScreen(
    state: KanarivUiState,
    actions: QueueActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var queueDropdownOpen by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val filtered = remember(state.queueTracks, state.queueSearchQuery) {
        val q = state.queueSearchQuery.trim().lowercase()
        if (q.isEmpty()) {
            state.queueTracks.mapIndexed { idx, track -> idx to track }
        } else {
            state.queueTracks.mapIndexedNotNull { idx, track ->
                if (track.title.lowercase().contains(q) || track.artist.lowercase().contains(q)) idx to track else null
            }
        }
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("Queue ${state.queues.size + 1}") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New Queue") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Queue name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) actions.onCreateQueue(trimmed)
                    showCreateDialog = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") } },
        )
    }

    if (showSaveDialog) {
        var name by remember { mutableStateOf("${state.activeQueueName} (saved)") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Queue as Playlist") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) actions.onSaveQueueAsPlaylist(trimmed)
                    showSaveDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") } },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear Queue") },
            text = { Text("Remove all ${state.queueTracks.size} tracks from \"${state.activeQueueName}\"?") },
            confirmButton = {
                Button(onClick = {
                    showClearConfirm = false
                    actions.onClearQueue()
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") } },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 2-row Musicolet-inspired queue header
        GlassSurface(shape = RoundedCornerShape(0.dp), isDock = true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    IconButton(onClick = actions::onBack) {
                        Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back to Now Playing", tint = tokens.textPrimary)
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        GlassSurface(
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clickable { queueDropdownOpen = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                            ) {
                                Text(
                                    text = state.activeQueueName,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Switch queue", tint = tokens.textMuted)
                            }
                        }

                        DropdownMenu(
                            expanded = queueDropdownOpen,
                            onDismissRequest = { queueDropdownOpen = false },
                        ) {
                            state.queues.forEach { queue ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "${queue.name} (${queue.trackCount})",
                                            fontWeight = if (queue.id == state.activeQueueId) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                    },
                                    onClick = {
                                        queueDropdownOpen = false
                                        actions.onSelectQueue(queue.id)
                                    },
                                )
                            }
                            if (state.queues.size > 1) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Delete \"${state.activeQueueName}\"") },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                                    onClick = {
                                        queueDropdownOpen = false
                                        actions.onDeleteQueue(state.activeQueueId)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = "Create new queue", tint = tokens.accent)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = actions::onResumeQueue) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Resume", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(onClick = actions::onToggleReorder) {
                            Icon(
                                Icons.Rounded.SwapVert,
                                contentDescription = null,
                                tint = if (state.queueReorderMode) tokens.accent else tokens.textMuted,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.size(4.dp))
                            Text(
                                text = if (state.queueReorderMode) "Done" else "Reorder",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.queueReorderMode) tokens.accent else tokens.textMuted,
                            )
                        }
                    }

                    Text(
                        text = "${filtered.size} tracks",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.queueTracks.isNotEmpty()) {
                            IconButton(onClick = { showClearConfirm = true }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.ClearAll, contentDescription = "Clear queue", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                        TextButton(onClick = { showSaveDialog = true }) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Save", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = tokens.pillBorder)

        // Track list
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            if (filtered.isEmpty()) {
                item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                    ) {
                        Text("No queued tracks", style = MaterialTheme.typography.bodyMedium, color = tokens.textMuted)
                    }
                }
            } else {
                itemsIndexed(filtered, key = { idx, (actualIdx, item) -> "${item.id}_${actualIdx}_$idx" }) { _, (actualIndex, track) ->
                    QueueTrackRow(
                        track = track,
                        actualIndex = actualIndex,
                        totalSize = state.queueTracks.size,
                        isCurrent = track.id == state.currentTrack?.id,
                        reorderMode = state.queueReorderMode && state.queueSearchQuery.isBlank(),
                        onJump = { actions.onJumpToTrack(actualIndex) },
                        onMoveUp = { if (actualIndex > 0) actions.onMoveTrack(actualIndex, actualIndex - 1) },
                        onMoveDown = { if (actualIndex + 1 < state.queueTracks.size) actions.onMoveTrack(actualIndex, actualIndex + 1) },
                        onRemove = { actions.onRemoveTrack(actualIndex) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }

        // Pinned in-queue search bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            OutlinedTextField(
                value = state.queueSearchQuery,
                onValueChange = actions::onSearchChange,
                placeholder = { Text("Search in this queue", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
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
}

@Composable
private fun QueueTrackRow(
    track: TrackItem,
    actualIndex: Int,
    totalSize: Int,
    isCurrent: Boolean,
    reorderMode: Boolean,
    onJump: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var thumb by remember(track.path) { mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path)) }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = PlatformArtwork.loadThumbnail(track.path)
        }
    }

    val bg = if (isCurrent) tokens.accent.copy(alpha = 0.14f) else Color.Transparent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onJump)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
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
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = tokens.textPrimary.copy(alpha = 0.85f), modifier = Modifier.size(16.dp))
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal),
                color = if (isCurrent) tokens.accent else tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${track.artist} · ${track.album}",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (reorderMode) {
            IconButton(onClick = onMoveUp, enabled = actualIndex > 0, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = "Move track up",
                    tint = if (actualIndex > 0) tokens.accent else tokens.textMuted.copy(alpha = 0.3f),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onMoveDown, enabled = actualIndex + 1 < totalSize, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Rounded.ArrowDownward,
                    contentDescription = "Move track down",
                    tint = if (actualIndex + 1 < totalSize) tokens.accent else tokens.textMuted.copy(alpha = 0.3f),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Remove from queue", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
            }
        } else {
            Text(
                text = formatDuration(track.durationSec),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textMuted,
            )
            IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Remove from queue", tint = tokens.textMuted.copy(alpha = 0.65f), modifier = Modifier.size(16.dp))
            }
            Icon(
                imageVector = Icons.Rounded.DragHandle,
                contentDescription = "Reorder handle",
                tint = tokens.textMuted.copy(alpha = 0.5f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
