package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.VerticalAlignTop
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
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
import com.kanariv.shared.ui.components.ThemedDialog
import com.kanariv.shared.ui.components.ThemedDropdownItem
import com.kanariv.shared.ui.components.ThemedDropdownMenu
import com.kanariv.shared.ui.components.dragReorderContainer
import com.kanariv.shared.ui.components.rememberDragReorderState
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens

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
    fun onToggleQueueOrder() {}
    fun onMoveTrack(from: Int, to: Int)
    fun onRemoveTrack(index: Int)
    fun onRemoveTracksBatch(indices: Set<Int>) {}
    fun onMoveTracksToTop(indices: Set<Int>) {}
    fun onAddTracksToPlaylist(playlistId: Long, tracks: List<TrackItem>) {}
    fun onClearQueue()
    fun onSaveQueueAsPlaylist(name: String)
    fun onSearchChange(query: String)
    fun onJumpToTrack(index: Int)
    fun onTogglePlayPause() {}
    fun onNext() {}
    fun onPrev() {}
    fun onStopPreview() {}
    fun onSeekPreview(seconds: Double) {}
    fun onOpenTrackOptions(track: TrackItem, queueIndex: Int) {}
}

/**
 * Musicolet-inspired multi-queue screen with truly floating top & bottom glass docks
 * (track rows scroll underneath!), bottom Now Playing mini-player dock, non-interrupting
 * queue inspection, live pointer drag-and-drop reordering, multi-select batch toolbar,
 * and themed squeeze popups/dialogs.
 */
@Composable
fun QueueScreen(
    state: KanarivUiState,
    actions: QueueActions,
    onRegisterBackHandler: ((() -> Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val reducedMotion = motionMode != MotionMode.FULL
    val haptics = LocalHapticFeedback.current

    var queueDropdownOpen by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var batchPlaylistMenuOpen by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val reorderState = rememberDragReorderState<Pair<Int, TrackItem>>(
        listState = listState,
        headerItemCount = 0,
        onSwapTick = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
        onCommitMove = { from, to -> actions.onMoveTrack(from, to) },
    )

    val displayedTracks = state.displayedQueueTracks
    val isInspectingOther = state.isInspectingOtherQueue
    val isAddedOrder = state.queueViewOrder == "added"
    val canDragReorder = !isInspectingOther && state.queueSearchQuery.isBlank() && !selectionMode && !isAddedOrder

    LaunchedEffect(state.displayedQueueId) {
        selectionMode = false
        selectedIndices = emptySet()
        reorderState.cancelDrag()
    }

    androidx.compose.runtime.SideEffect {
        onRegisterBackHandler?.invoke {
            if (selectionMode || selectedIndices.isNotEmpty()) {
                selectionMode = false
                selectedIndices = emptySet()
                true
            } else {
                false
            }
        }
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
        ThemedDialog(
            onDismissRequest = { showCreateDialog = false },
            title = "New Queue",
            confirmText = "Create",
            onConfirm = {
                val trimmed = name.trim()
                if (trimmed.isNotEmpty()) actions.onCreateQueue(trimmed)
                showCreateDialog = false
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

    if (showSaveDialog) {
        var name by remember { mutableStateOf("${state.displayedQueueName} (saved)") }
        ThemedDialog(
            onDismissRequest = { showSaveDialog = false },
            title = "Save Queue as Playlist",
            confirmText = "Save",
            onConfirm = {
                val trimmed = name.trim()
                if (trimmed.isNotEmpty()) actions.onSaveQueueAsPlaylist(trimmed)
                showSaveDialog = false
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

    if (showClearConfirm) {
        ThemedDialog(
            onDismissRequest = { showClearConfirm = false },
            title = "Clear Queue",
            confirmText = "Clear",
            onConfirm = {
                showClearConfirm = false
                actions.onClearQueue()
            },
        ) {
            Text(
                text = "Remove all ${displayedTracks.size} tracks from \"${state.displayedQueueName}\"?",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textMuted,
            )
        }
    }

    // Full-screen BoxWithConstraints so track list genuinely scrolls BEHIND top & bottom floating docks
    // and collapses into sleek single-row docks in landscape!
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding(),
    ) {
        val isLandscape = maxWidth > maxHeight && maxWidth >= 560.dp
        val topPad = if (isLandscape) {
            if (isInspectingOther) 104.dp else 68.dp
        } else {
            if (isInspectingOther) 156.dp else 118.dp
        }
        val bottomPad = if (isLandscape) {
            if (selectionMode && selectedIndices.isNotEmpty()) 134.dp else 84.dp
        } else {
            if (selectionMode && selectedIndices.isNotEmpty()) 206.dp else 154.dp
        }
        val baseEntries = remember(state.displayedQueueId, filtered) {
            val seen = HashMap<Long, Int>()
            filtered.map { pair ->
                val (_, item) = pair
                val occ = seen[item.id] ?: 0
                seen[item.id] = occ + 1
                ReorderEntry(
                    key = "${state.displayedQueueId}_${item.id}_$occ",
                    value = pair,
                )
            }
        }
        val activeEntries = reorderState.workingItems ?: baseEntries
        val placementSpring = remember {
            spring(
                dampingRatio = 0.85f,
                stiffness = 500f,
                visibilityThreshold = IntOffset.VisibilityThreshold,
            )
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topPad, bottom = bottomPad),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxSize()
                .dragReorderContainer(
                    state = reorderState,
                    enabled = canDragReorder,
                    entries = baseEntries,
                    handleHitWidth = 56.dp,
                    onDragStartHaptic = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                ),
        ) {
            if (activeEntries.isEmpty()) {
                item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 56.dp),
                    ) {
                        Text("No queued tracks", style = MaterialTheme.typography.bodyMedium, color = tokens.textMuted)
                    }
                }
            } else {
                itemsIndexed(activeEntries, key = { _, entry -> entry.key }) { _, entry ->
                    val (actualIndex, track) = entry.value
                    val isDragging = reorderState.draggingKey == entry.key
                    val isCurrentTrack = !isInspectingOther && track.id != 0L && track.id == state.currentTrack?.id
                    val isSelected = actualIndex in selectedIndices

                    val dragScale by animateFloatAsState(
                        targetValue = if (isDragging && !reducedMotion) 1.03f else 1f,
                        animationSpec = MotionTokens.TactileSpring,
                        label = "queueDragScale",
                    )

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
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val next = if (isSelected) selectedIndices - actualIndex else selectedIndices + actualIndex
                                selectedIndices = next
                                if (next.isEmpty()) selectionMode = false
                            } else {
                                actions.onJumpToTrack(actualIndex)
                            }
                        },
                        onLongPress = {
                            if (!isInspectingOther) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectionMode = true
                                selectedIndices = selectedIndices + actualIndex
                            }
                        },
                        onOpenOptions = {
                            actions.onOpenTrackOptions(track, actualIndex)
                        },
                        modifier = Modifier
                            .zIndex(if (isDragging) 10f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) reorderState.currentTranslationY(entry.key) else 0f
                                scaleX = dragScale
                                scaleY = dragScale
                            }
                            .animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = null,
                                placementSpec = if (isDragging || reducedMotion) null else placementSpring,
                            ),
                    )
                }
            }
        }

        // Truly Floating Top Header Dock + optional Inspection Banner
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GlassSurface(
                shape = tokens.dockShape,
                isDock = true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val showPause = !isInspectingOther && state.isPlaying
                val transportLabel = when {
                    isInspectingOther -> "Play Queue"
                    showPause -> "Pause"
                    else -> "Resume"
                }
                val queueDropdownPill: @Composable (Modifier) -> Unit = { pillMod ->
                    Box(modifier = pillMod) {
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (!isInspectingOther) tokens.accent else null,
                            onClick = { queueDropdownOpen = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isLandscape) 36.dp else 40.dp),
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
                                            .background(if (!isInspectingOther) tokens.accent else tokens.textMuted.copy(alpha = 0.55f)),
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

                        ThemedDropdownMenu(
                            expanded = queueDropdownOpen,
                            onDismissRequest = { queueDropdownOpen = false },
                            alignment = Alignment.TopStart,
                        ) {
                            state.queues.forEach { queue ->
                                val isActive = queue.id == state.activeQueueId
                                ThemedDropdownItem(
                                    text = "${queue.name} (${queue.trackCount})",
                                    selected = isActive,
                                    onClick = {
                                        queueDropdownOpen = false
                                        actions.onSelectQueue(queue.id)
                                    },
                                    trailing = if (isActive) {
                                        {
                                            Text(
                                                text = "Active",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = tokens.accent,
                                            )
                                        }
                                    } else null,
                                )
                            }
                            if (state.queues.size > 1) {
                                HorizontalDivider(color = tokens.pillBorder, modifier = Modifier.padding(vertical = 2.dp))
                                ThemedDropdownItem(
                                    text = "Delete \"${state.displayedQueueName}\"",
                                    leadingIcon = Icons.Rounded.DeleteOutline,
                                    onClick = {
                                        queueDropdownOpen = false
                                        actions.onDeleteQueue(state.displayedQueueId)
                                    },
                                )
                            }
                        }
                    }
                }

                if (isLandscape) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        queueDropdownPill(Modifier.weight(1f))

                        GlassIconPill(modifier = Modifier.size(34.dp)) {
                            IconButton(onClick = { showCreateDialog = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = "Create new queue", tint = tokens.accent, modifier = Modifier.size(18.dp))
                            }
                        }

                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (showPause || isInspectingOther) tokens.accent else null,
                            onClick = actions::onResumeQueue,
                            modifier = Modifier.height(34.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp),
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
                                    modifier = Modifier.padding(horizontal = 9.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Checklist,
                                        contentDescription = "Select tracks",
                                        tint = if (selectionMode) tokens.accent else tokens.textMuted,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = if (selectionMode) "Done" else "Select",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selectionMode) tokens.accent else tokens.textPrimary,
                                    )
                                }
                            }
                        }

                        if (displayedTracks.size > 1) {
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = if (isAddedOrder) tokens.accent else null,
                                onClick = actions::onToggleQueueOrder,
                                modifier = Modifier.height(34.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SwapVert,
                                        contentDescription = "Toggle queue order",
                                        tint = if (isAddedOrder) tokens.accent else tokens.textMuted,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = if (isAddedOrder) "Added" else "Order",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isAddedOrder) tokens.accent else tokens.textPrimary,
                                    )
                                }
                            }
                        }

                        Text(
                            text = "${filtered.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                        )

                        if (!isInspectingOther && displayedTracks.isNotEmpty()) {
                            IconButton(onClick = { showClearConfirm = true }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.ClearAll, contentDescription = "Clear queue", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                        if (!isInspectingOther) {
                            IconButton(onClick = { showSaveDialog = true }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Save, contentDescription = "Save as playlist", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
                        GlassIconPill(modifier = Modifier.size(34.dp)) {
                            IconButton(onClick = actions::onOpenMenu) {
                                Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            queueDropdownPill(Modifier.weight(1f))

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

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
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
                                                color = if (selectionMode) tokens.accent else tokens.textPrimary,
                                            )
                                        }
                                    }
                                }

                                if (displayedTracks.size > 1) {
                                    GlassSurface(
                                        shape = tokens.pillShape,
                                        prominentTint = if (isAddedOrder) tokens.accent else null,
                                        onClick = actions::onToggleQueueOrder,
                                        modifier = Modifier.height(34.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            modifier = Modifier.padding(horizontal = 9.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.SwapVert,
                                                contentDescription = "Toggle queue order",
                                                tint = if (isAddedOrder) tokens.accent else tokens.textMuted,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                text = if (isAddedOrder) "Added" else "Order",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (isAddedOrder) tokens.accent else tokens.textPrimary,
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
            }

            AnimatedVisibility(
                visible = isInspectingOther,
                enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 0f), motionMode = motionMode),
                exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 0f), motionMode = motionMode),
            ) {
                GlassSurface(
                    shape = tokens.pillShape,
                    isDock = true,
                    modifier = Modifier.fillMaxWidth(),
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

        // Truly Floating Bottom Dock Cluster (Batch Bar + Search Bar + Now Playing / Preview Dock)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedVisibility(
                visible = selectionMode && selectedIndices.isNotEmpty() && !isInspectingOther,
                enter = MotionTokens.squeezeEnter(TransformOrigin(0.5f, 1f), initialScale = 0.88f, motionMode = motionMode),
                exit = MotionTokens.squeezeExit(TransformOrigin(0.5f, 1f), targetScale = 0.88f, motionMode = motionMode),
            ) {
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
                                    ThemedDropdownMenu(
                                        expanded = batchPlaylistMenuOpen,
                                        onDismissRequest = { batchPlaylistMenuOpen = false },
                                    ) {
                                        userPlaylists.forEach { pl ->
                                            ThemedDropdownItem(
                                                text = "Add to ${pl.name}",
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

            val searchPill: @Composable (Modifier) -> Unit = { pillMod ->
                GlassSurface(
                    shape = tokens.dockShape,
                    isDock = true,
                    modifier = pillMod,
                ) {
                    OutlinedTextField(
                        value = state.queueSearchQuery,
                        onValueChange = actions::onSearchChange,
                        placeholder = { Text("Search in this queue", style = MaterialTheme.typography.bodySmall) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = if (state.queueSearchQuery.isNotBlank()) {
                            {
                                IconButton(onClick = { actions.onSearchChange("") }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                                }
                            }
                        } else null,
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

            if (isLandscape) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    searchPill(Modifier.weight(0.40f))
                    Box(modifier = Modifier.weight(0.60f)) {
                        FloatingMiniPlayerDock(
                            track = state.currentTrack,
                            queueName = state.activeQueueName,
                            isPlaying = state.isPlaying,
                            fallbackProgress = state.progress,
                            onTogglePlayPause = actions::onTogglePlayPause,
                            onNext = actions::onNext,
                            onPrev = actions::onPrev,
                            onExpand = actions::onBack,
                            previewActive = !state.previewingTrackPath.isNullOrBlank(),
                            previewTitle = state.previewingTrackTitle,
                            onSeekPreview = actions::onSeekPreview,
                            onStopPreview = actions::onStopPreview,
                        )
                    }
                }
            } else {
                // Floating Search Pill
                searchPill(Modifier.fillMaxWidth())

                // Floating Now Playing Mini Dock (morphs into seekable Preview Dock when previewing!)
                FloatingMiniPlayerDock(
                    track = state.currentTrack,
                    queueName = state.activeQueueName,
                    isPlaying = state.isPlaying,
                    fallbackProgress = state.progress,
                    onTogglePlayPause = actions::onTogglePlayPause,
                    onNext = actions::onNext,
                    onPrev = actions::onPrev,
                    onExpand = actions::onBack,
                    previewActive = !state.previewingTrackPath.isNullOrBlank(),
                    previewTitle = state.previewingTrackTitle,
                    onSeekPreview = actions::onSeekPreview,
                    onStopPreview = actions::onStopPreview,
                )
            }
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
    onOpenOptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var thumb by remember(track.path) { mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path)) }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = PlatformArtwork.loadThumbnail(track.path)
        }
    }

    val rowAlpha = if (isMutedPreview) 0.56f else 1f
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
            } else if (!isMutedPreview && canDrag) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = "Drag to reorder",
                        tint = if (isDragging) tokens.accent else tokens.textMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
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

            if (!selectionMode) {
                IconButton(onClick = onOpenOptions, modifier = Modifier.size(34.dp)) {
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
