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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kanariv.app.ui.components.GlassSurface
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.components.SeededAmbientGradient
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.PreviewFixtures
import com.kanariv.app.ui.state.formatDuration
import com.kanariv.app.ui.theme.KanarivTheme
import com.kanariv.app.ui.theme.LocalKanarivTokens

/**
 * Callbacks emitted by [QueueScreen].
 */
interface QueueActions {
    fun onBack()
    fun onSelectQueue(queueId: Long)
    fun onCreateQueue()
    fun onResumeQueue()
    fun onToggleReorder()
    fun onSaveQueueAsPlaylist()
    fun onSearchChange(query: String)
    fun onJumpToTrack(index: Int)
}

/**
 * Musicolet-inspired multi-queue screen with queue switcher, compact action strip,
 * right-edge drag handle rows, and pinned in-queue search.
 */
@Composable
fun QueueScreen(
    state: KanarivUiState,
    actions: QueueActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var queueDropdownOpen by remember { mutableStateOf(false) }

    val filtered = remember(state.queueTracks, state.queueSearchQuery) {
        val q = state.queueSearchQuery.trim().lowercase()
        if (q.isEmpty()) state.queueTracks
        else state.queueTracks.filter {
            it.title.lowercase().contains(q) || it.artist.lowercase().contains(q)
        }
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                    text = { Text("${queue.name} (${queue.trackCount})") },
                                    onClick = {
                                        queueDropdownOpen = false
                                        actions.onSelectQueue(queue.id)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(onClick = actions::onCreateQueue) {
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
                                text = "Reorder",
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

                    TextButton(onClick = actions::onSaveQueueAsPlaylist) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Save", style = MaterialTheme.typography.labelMedium)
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
                itemsIndexed(filtered, key = { idx, item -> "${item.id}_$idx" }) { index, track ->
                    val actualIndex = state.queueTracks.indexOfFirst { it.id == track.id && it.path == track.path }.takeIf { it >= 0 } ?: index
                    val isCurrent = track.id == state.currentTrack?.id
                    val bg = if (isCurrent) tokens.accent.copy(alpha = 0.14f) else Color.Transparent
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(bg)
                            .clickable { actions.onJumpToTrack(actualIndex) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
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

                        Text(
                            text = formatDuration(track.durationSec),
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textMuted,
                        )
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = "Reorder track",
                            tint = if (state.queueReorderMode) tokens.accent else tokens.textMuted.copy(alpha = 0.6f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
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

private val NoOpQueueActions = object : QueueActions {
    override fun onBack() = Unit
    override fun onSelectQueue(queueId: Long) = Unit
    override fun onCreateQueue() = Unit
    override fun onResumeQueue() = Unit
    override fun onToggleReorder() = Unit
    override fun onSaveQueueAsPlaylist() = Unit
    override fun onSearchChange(query: String) = Unit
    override fun onJumpToTrack(index: Int) = Unit
}

@Preview(name = "Queue Screen - Dark", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun QueueScreenPreview() {
    KanarivTheme {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            QueueScreen(PreviewFixtures.sampleState, NoOpQueueActions)
        }
    }
}
