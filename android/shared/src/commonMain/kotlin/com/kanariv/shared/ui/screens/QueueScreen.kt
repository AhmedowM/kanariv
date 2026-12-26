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
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerticalAlignTop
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.MiniPlayingVisualizerOverlay
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens
import kotlin.math.roundToInt

/**
 * Callbacks emitted by [QueueScreen].
 */
interface QueueActions {
    fun onBack()
    fun onOpenMenu() {}
    /** Inspects [queueId] without interrupting active playback (Musicolet behavior). */
    fun onSelectQueue(queueId: Long)
    fun onCreateQueue(name: String)
    fun onDeleteQueue(queueId: Long)
    /** Toggles Play/Pause on the active queue, or activates & plays the inspected queue. */
    fun onResumeQueue()
    fun onToggleReorder() {}
    fun onMoveTrack(from: Int, to: Int)
    fun onRemoveTrack(index: Int)
    fun onRemoveTracksBatch(indices: Set<Int>) {}
    fun onMoveTracksToTop(indices: Set<Int>) {}
    fun onAddTracksToPlaylist(playlistId: Long, tracks: List<TrackItem>) {}
    fun onClearQueue()
    fun onSaveQueueAsPlaylist(name: String)
    fun onSearchChange(query: String)
    fun onJumpToTrack(index: Int)
}

/**
 * Musicolet-inspired multi-queue screen with:
 * - Non-interrupting queue inspection (other queues display muted/grayed while active audio continues)
 * - Active queue badge in the switcher
 * - Dynamic Resume/Pause/Play Queue control
 * - Direct pointer drag-and-drop reordering on each row's drag handle
 * - Long-press / toggle multi-select with floating glass batch toolbar (Move to Top, Add to Playlist, Remove)
 * - Animated 3-bar mini visualizer on the currently playing track's thumbnail
 */
@Composable
fun QueueScreen(
    state: KanarivUiState,
    actions: QueueActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current

    var queueDropdownOpen by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var batchPlaylistMenuOpen by remember { mutableStateOf(false) }

    // Live drag-and-drop reordering state (operates on displayed tracks of active queue)
    var draggingFromIndex by remember { mutableIntStateOf(-1) }
    var draggingCurrentIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val displayedTracks = state.displayedQueueTracks
    val isInspectingOther = state.isInspectingOtherQueue
    val canDragReorder = !isInspectingOther && state.queueSearchQuery.isBlank() && !selectionMode

    // Reset selection if displayed queue changes
    LaunchedEffect(state.displayedQueueId) {
        selectionMode = false
        selectedIndices = emptySet()
    }

    val filtered = remember(displayedTracks, state.queueSearchQuery) {
        val q = state.queueSearchQuery.trim().lowercase()
        if (q.isEmpty()) {
            displayedTracks.mapIndexed { idx, track -> idx to track }
        } else {
            displayedTracks.mapIndexedNotNull { idx, track ->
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
        var name by remember { mutableStateOf("${state.displayedQueueName} (saved)") }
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
            text = { Text("Remove all ${displayedTracks.size} tracks from \"${state.displayedQueueName}\"?") },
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
        // Consistent floating glass 2-row queue header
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
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    GlassIconPill(modifier = Modifier.size(38.dp)) {
                        IconButton(onClick = actions::onBack) {
                            Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back to Now Playing", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (!isInspectingOther) tokens.accent else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                                .clickable { queueDropdownOpen = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (!isInspectingOther) tokens.accent else tokens.textMuted.copy(alpha = 0.5f)),
                                    )
                                    Text(
                                        text = state.displayedQueueName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = tokens.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Switch queue", tint = tokens.textMuted)
                            }
                        }

                        DropdownMenu(
                            expanded = queueDropdownOpen,
                            onDismissRequest = { queueDropdownOpen = false },
                        ) {
                            state.queues.forEach { queue ->
                                val isActive = queue.id == state.activeQueueId
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isActive) tokens.accent else Color.Transparent),
                                            )
                                            Text(
                                                text = "${queue.name} (${queue.trackCount})",
                                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isActive) tokens.accent else tokens.textPrimary,
                                            )
                                            if (isActive) {
                                                Text(
                                                    text = "· Active",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = tokens.accent,
                                                )
                                            }
                                        }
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
                                    text = { Text("Delete \"${state.displayedQueueName}\"") },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                                    onClick = {
                                        queueDropdownOpen = false
                                        actions.onDeleteQueue(state.displayedQueueId)
                                    },
                                )
                            }
                        }
                    }

                    GlassIconPill(modifier = Modifier.size(38.dp)) {
                        IconButton(onClick = { showCreateDialog = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = "Create new queue", tint = tokens.accent, modifier = Modifier.size(20.dp))
                        }
                    }

                    GlassIconPill(modifier = Modifier.size(38.dp)) {
                        IconButton(onClick = actions::onOpenMenu) {
                            Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                        }
                    }
                }

                // Action row: dynamic Resume/Pause/Play Queue · Select · Count · Clear · Save
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val showPause = !isInspectingOther && state.isPlaying
                    val transportLabel = when {
                        isInspectingOther -> "Play Queue"
                        showPause -> "Pause"
                        else -> "Resume"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (showPause || isInspectingOther) tokens.accent else null,
                            onClick = actions::onResumeQueue,
                            modifier = Modifier.height(34.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                Icon(
                                    imageVector = if (showPause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = transportLabel,
                                    tint = if (showPause || isInspectingOther) tokens.accent else tokens.textPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = transportLabel,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (showPause || isInspectingOther) tokens.accent else tokens.textPrimary,
                                )
                            }
                        }

                        if (!isInspectingOther && displayedTracks.isNotEmpty()) {
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = if (selectionMode) tokens.accent else null,
                                onClick = {
                                    selectionMode = !selectionMode
                                    if (!selectionMode) selectedIndices = emptySet()
                                },
                                modifier = Modifier.height(34.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Checklist,
                                        contentDescription = "Select tracks",
                                        tint = if (selectionMode) tokens.accent else tokens.textMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = if (selectionMode) "Done" else "Select",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selectionMode) tokens.accent else tokens.textMuted,
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "${filtered.size} tracks",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                    )

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (!isInspectingOther && displayedTracks.isNotEmpty()) {
                            IconButton(onClick = { showClearConfirm = true }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.ClearAll, contentDescription = "Clear queue", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                        if (!isInspectingOther) {
                            IconButton(onClick = { showSaveDialog = true }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Save, contentDescription = "Save as playlist", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // Musicolet-style non-active queue inspection banner
        if (isInspectingOther) {
            GlassSurface(
                shape = tokens.pillShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "Inspecting queue · Playing \"${state.activeQueueName}\"",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "Back to active",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.accent,
                        modifier = Modifier
                            .clickable { actions.onSelectQueue(state.activeQueueId) }
                            .padding(start = 8.dp),
                    )
                }
            }
        }

        // Track list with live drag-and-drop reordering & multi-select
        val rowHeightPx = with(density) { 64.dp.toPx() }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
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
                itemsIndexed(filtered, key = { idx, (actualIdx, item) -> "${state.displayedQueueId}_${item.id}_${actualIdx}_$idx" }) { _, (actualIndex, track) ->
                    val isDragging = draggingFromIndex == actualIndex
                    val isCurrentTrack = !isInspectingOther && track.id != 0L && track.id == state.currentTrack?.id
                    val isSelected = actualIndex in selectedIndices

                    // Compute smooth displacement for neighboring rows during active drag
                    val neighborShiftPx = if (draggingFromIndex >= 0 && !isDragging) {
                        when {
                            draggingFromIndex < draggingCurrentIndex && actualIndex in (draggingFromIndex + 1)..draggingCurrentIndex -> -rowHeightPx
                            draggingFromIndex > draggingCurrentIndex && actualIndex in draggingCurrentIndex until draggingFromIndex -> rowHeightPx
                            else -> 0f
                        }
                    } else {
                        0f
                    }

                    QueueTrackRow(
                        track = track,
                        isCurrent = isCurrentTrack,
                        isPlaying = state.isPlaying,
                        isMutedPreview = isInspectingOther,
                        selectionMode = selectionMode,
                        isSelected = isSelected,
                        canDrag = canDragReorder,
                        isDragging = isDragging,
                        onTap = {
                            if (selectionMode) {
                                selectedIndices = if (isSelected) selectedIndices - actualIndex else selectedIndices + actualIndex
                            } else {
                                actions.onJumpToTrack(actualIndex)
                            }
                        },
                        onLongPress = {
                            if (!isInspectingOther) {
                                selectionMode = true
                                selectedIndices = selectedIndices + actualIndex
                            }
                        },
                        onRemove = { actions.onRemoveTrack(actualIndex) },
                        onDragStart = {
                            draggingFromIndex = actualIndex
                            draggingCurrentIndex = actualIndex
                            dragOffsetY = 0f
                        },
                        onDragDelta = { dy ->
                            if (draggingFromIndex == actualIndex) {
                                dragOffsetY += dy
                                val deltaSlots = (dragOffsetY / rowHeightPx).roundToInt()
                                draggingCurrentIndex = (draggingFromIndex + deltaSlots)
                                    .coerceIn(0, (displayedTracks.size - 1).coerceAtLeast(0))
                            }
                        },
                        onDragEnd = {
                            val from = draggingFromIndex
                            val to = draggingCurrentIndex
                            draggingFromIndex = -1
                            draggingCurrentIndex = -1
                            dragOffsetY = 0f
                            if (from >= 0 && to >= 0 && from != to) {
                                actions.onMoveTrack(from, to)
                            }
                        },
                        modifier = Modifier
                            .zIndex(if (isDragging) 10f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else neighborShiftPx
                                scaleX = if (isDragging) 1.02f else 1f
                                scaleY = if (isDragging) 1.02f else 1f
                            }
                            .then(if (draggingFromIndex < 0) Modifier.animateItem() else Modifier),
                    )
                }
            }
        }

        // Floating glass batch actions toolbar when tracks are selected
        AnimatedVisibility(
            visible = selectionMode && selectedIndices.isNotEmpty() && !isInspectingOther,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                slideInVertically(MotionTokens.enterTween(MotionTokens.BASE_MS, reducedMotion)) { it / 2 },
            exit = fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                slideOutVertically(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) { it / 2 },
        ) {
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
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(
                            onClick = { selectionMode = false; selectedIndices = emptySet() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cancel selection", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            text = "${selectedIndices.size} selected",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.accent,
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(
                            onClick = {
                                val targets = selectedIndices
                                selectionMode = false
                                selectedIndices = emptySet()
                                actions.onMoveTracksToTop(targets)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.VerticalAlignTop, contentDescription = "Move selected to top", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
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
                                                val tracks = selectedIndices.sorted().mapNotNull { displayedTracks.getOrNull(it) }
                                                selectionMode = false
                                                selectedIndices = emptySet()
                                                actions.onAddTracksToPlaylist(pl.id, tracks)
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                val targets = selectedIndices
                                selectionMode = false
                                selectedIndices = emptySet()
                                actions.onRemoveTracksBatch(targets)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove selected", tint = tokens.accent, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        // Pinned glass in-queue search bar
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            OutlinedTextField(
                value = state.queueSearchQuery,
                onValueChange = actions::onSearchChange,
                placeholder = { Text("Search in this queue", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = tokens.dockShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedBorderColor = tokens.accent,
                    unfocusedBorderColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueTrackRow(
    track: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isMutedPreview: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    canDrag: Boolean,
    isDragging: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onRemove: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var thumb by remember(track.path) { mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path)) }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = PlatformArtwork.loadThumbnail(track.path)
        }
    }

    val rowAlpha = if (isMutedPreview) 0.54f else 1f
    val rowTint = when {
        isDragging -> tokens.accent
        isSelected -> tokens.accent
        isCurrent -> tokens.accent
        else -> null
    }

    GlassSurface(
        shape = tokens.cardShape,
        isDock = isDragging,
        prominentTint = rowTint,
        modifier = modifier
            .fillMaxWidth()
            .alpha(rowAlpha)
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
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
                    .size(42.dp)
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
                    SeededAmbientGradient(
                        seedKey = track.album,
                        isDark = tokens.isDark,
                        subtle = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = tokens.textPrimary.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp),
                    )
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
                    text = track.artist,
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

            if (!isMutedPreview && !selectionMode) {
                IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Remove from queue", tint = tokens.textMuted, modifier = Modifier.size(17.dp))
                }
                if (canDrag) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .pointerInput(track.id) {
                                detectDragGestures(
                                    onDragStart = { onDragStart() },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        onDragDelta(dragAmount.y)
                                    },
                                    onDragEnd = { onDragEnd() },
                                    onDragCancel = { onDragEnd() },
                                )
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = "Drag to reorder",
                            tint = if (isDragging) tokens.accent else tokens.textMuted,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
