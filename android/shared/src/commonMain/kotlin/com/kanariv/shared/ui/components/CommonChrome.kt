package com.kanariv.shared.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.theme.LocalKanarivTokens

/** Shared pill drag handle used at the top of floating bottom sheets/docks. */
@Composable
fun SheetDragHandle(modifier: Modifier = Modifier) {
    val tokens = LocalKanarivTokens.current
    Box(
        modifier = modifier
            .width(36.dp)
            .height(4.dp)
            .clip(CircleShape)
            .background(tokens.textMuted.copy(alpha = 0.45f)),
    )
}

/**
 * Shared track artwork thumbnail with async [PlatformArtwork.loadThumbnail],
 * deterministic [SeededAmbientGradient] fallback, and optional [MiniPlayingVisualizerOverlay].
 */
@Composable
fun TrackArtworkThumbnail(
    track: TrackItem,
    size: Dp = 44.dp,
    shape: Shape = RoundedCornerShape(10.dp),
    showPlayingOverlay: Boolean = false,
    isPlaying: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var thumb by remember(track.path, track.artwork) {
        mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path))
    }
    LaunchedEffect(track.path) {
        if (thumb == null && track.path.isNotBlank()) {
            thumb = PlatformArtwork.loadThumbnail(track.path)
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(tokens.pillBackground),
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!,
                contentDescription = track.album,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SeededAmbientGradient(
                seedKey = track.album.ifBlank { track.title },
                isDark = tokens.isDark,
                subtle = false,
                modifier = Modifier.fillMaxSize(),
            )
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = tokens.textPrimary.copy(alpha = 0.85f),
                modifier = Modifier.size(size * 0.45f),
            )
        }
        if (showPlayingOverlay) {
            MiniPlayingVisualizerOverlay(isPlaying = isPlaying)
        }
    }
}

/** Shared single-field text input modal dialog. */
@Composable
fun SingleFieldTextDialog(
    title: String,
    label: String,
    confirmText: String,
    initialValue: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(title, initialValue) { mutableStateOf(initialValue) }
    ThemedDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmText = confirmText,
        onConfirm = {
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) {
                onConfirm(trimmed)
                onDismiss()
            }
        },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Shared Reset Engine Settings confirmation dialog. */
@Composable
fun ResetEngineConfigDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ThemedDialog(
        onDismissRequest = onDismiss,
        title = "Reset Engine Settings?",
        confirmText = "Reset",
        onConfirm = {
            onConfirm()
            onDismiss()
        },
    ) {
        Text(
            "Reset all playback, crossfade, ReplayGain, and queue rules to their factory defaults?",
        )
    }
}
