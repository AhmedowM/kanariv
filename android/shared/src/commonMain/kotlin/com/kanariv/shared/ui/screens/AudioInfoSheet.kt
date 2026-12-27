package com.kanariv.shared.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.components.ThemedFloatingOverlay
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatBytes
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import kotlin.math.log10
import kotlin.math.roundToInt

data class TagEditPayload(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val year: String,
)

/**
 * Floating, squeeze-animated track Audio Info & Tag Editor sheet matching the
 * Floating Top Menu and active surface theme (Frosted Glass / Liquid Glass / Liquid Metal / Material).
 */
@Composable
fun AudioInfoSheet(
    track: TrackItem?,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRate: (Int) -> Unit,
    onSaveTags: (TagEditPayload) -> Unit,
    onPickCover: () -> Unit = {},
    onClearCover: () -> Unit = {},
) {
    // Remember last non-null track briefly so squeeze-out animation doesn't flash blank content.
    var lastTrack by remember { mutableStateOf(track) }
    if (track != null) lastTrack = track
    val displayed = track ?: lastTrack

    ThemedFloatingOverlay(
        visible = track != null,
        onDismiss = onDismiss,
        anchor = Alignment.BottomCenter,
        maxWidthDp = 380,
    ) {
        if (displayed != null) {
            AudioInfoSheetBody(
                track = displayed,
                isFavorite = isFavorite,
                onDismiss = onDismiss,
                onToggleFavorite = onToggleFavorite,
                onRate = onRate,
                onSaveTags = onSaveTags,
                onPickCover = onPickCover,
                onClearCover = onClearCover,
            )
        }
    }
}

@Composable
private fun AudioInfoSheetBody(
    track: TrackItem,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRate: (Int) -> Unit,
    onSaveTags: (TagEditPayload) -> Unit,
    onPickCover: () -> Unit,
    onClearCover: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var cover by remember(track.path, track.artwork) {
        mutableStateOf<ImageBitmap?>(track.artwork ?: PlatformArtwork.peekThumbnail(track.path))
    }
    LaunchedEffect(track.path, track.artwork) {
        if (track.artwork != null) {
            cover = track.artwork
        } else if (cover == null && track.path.isNotBlank()) {
            cover = PlatformArtwork.loadFullCover(track.path)
        }
    }

    var editing by remember(track.id) { mutableStateOf(false) }
    var editTitle by remember(track) { mutableStateOf(track.title) }
    var editArtist by remember(track) { mutableStateOf(track.artist) }
    var editAlbum by remember(track) { mutableStateOf(track.album) }
    var editAlbumArtist by remember(track) { mutableStateOf(track.albumArtist) }
    var editGenre by remember(track) { mutableStateOf(track.genre) }
    var editYear by remember(track) { mutableStateOf(if (track.year > 0) track.year.toString() else "") }
    var dragDownY by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 580.dp)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragDownY = 0f },
                    onVerticalDrag = { _, dy ->
                        dragDownY += dy
                        if (dragDownY > 72f) {
                            onDismiss()
                            dragDownY = 0f
                        }
                    },
                    onDragEnd = { dragDownY = 0f },
                )
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Subtle drag handle
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(36.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(tokens.textMuted.copy(alpha = 0.45f)),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = track.id != 0L, onClick = onPickCover),
            ) {
                if (cover != null) {
                    Image(
                        bitmap = cover!!,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    SeededAmbientGradient(track.album, tokens.isDark, subtle = false, Modifier.fillMaxSize())
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = tokens.textPrimary)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    track.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(track.artist, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            GlassIconPill(modifier = Modifier.size(34.dp)) {
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (isFavorite) tokens.accent else tokens.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            GlassIconPill(modifier = Modifier.size(34.dp), prominentTint = if (editing) tokens.accent else null) {
                IconButton(onClick = { editing = !editing }) {
                    Icon(
                        Icons.Rounded.Edit,
                        contentDescription = "Edit tags",
                        tint = if (editing) tokens.accent else tokens.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            GlassIconPill(modifier = Modifier.size(34.dp)) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close info", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1–5 star rating row
            GlassSurface(shape = tokens.pillShape, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("Rating", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (star in 1..5) {
                            val filled = star <= track.rating
                            Icon(
                                imageVector = if (filled) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = "Rate $star stars",
                                tint = if (filled) tokens.accent else tokens.textMuted,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clickable { onRate(if (track.rating == star) 0 else star) }
                                    .padding(2.dp),
                            )
                        }
                    }
                }
            }

            if (editing) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = tokens.accent,
                        onClick = onPickCover,
                        modifier = Modifier.weight(1f).height(36.dp),
                    ) {
                        Text("Change Cover Art", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                    }
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = onClearCover,
                        modifier = Modifier.height(36.dp),
                    ) {
                        Text("Remove", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted, modifier = Modifier.padding(horizontal = 12.dp))
                    }
                }
                OutlinedTextField(value = editTitle, onValueChange = { editTitle = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = editArtist, onValueChange = { editArtist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = editAlbum, onValueChange = { editAlbum = it }, label = { Text("Album") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = editAlbumArtist, onValueChange = { editAlbumArtist = it }, label = { Text("Album Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = editGenre, onValueChange = { editGenre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.weight(1.4f))
                    OutlinedTextField(value = editYear, onValueChange = { editYear = it.filter(Char::isDigit).take(4) }, label = { Text("Year") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = { editing = false },
                        modifier = Modifier.weight(1f).height(38.dp),
                    ) {
                        Text("Cancel", style = MaterialTheme.typography.labelLarge, color = tokens.textMuted)
                    }
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = tokens.accent,
                        onClick = {
                            onSaveTags(
                                TagEditPayload(
                                    title = editTitle.trim(),
                                    artist = editArtist.trim(),
                                    album = editAlbum.trim(),
                                    albumArtist = editAlbumArtist.trim(),
                                    genre = editGenre.trim(),
                                    year = editYear.trim(),
                                ),
                            )
                            editing = false
                        },
                        modifier = Modifier.weight(1f).height(38.dp),
                    ) {
                        Text("Save Tags", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                    }
                }
            }

            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow("Format", track.formatLabel.ifBlank { track.path.substringAfterLast('.', "—").uppercase() })
                    InfoRow("Duration", formatDuration(track.durationSec))
                    if (track.sampleRate > 0) InfoRow("Sample Rate", "${track.sampleRate} Hz")
                    if (track.channels > 0) InfoRow("Channels", if (track.channels == 1) "Mono" else if (track.channels == 2) "Stereo" else "${track.channels} ch")
                    if (track.bitrate > 0) InfoRow("Bitrate", "${track.bitrate} kbps")
                    if (track.fileSizeBytes > 0) InfoRow("File Size", formatBytes(track.fileSizeBytes))
                    HorizontalDivider(color = tokens.pillBorder)
                    InfoRow("Album", track.album.ifBlank { "—" })
                    if (track.albumArtist.isNotBlank()) InfoRow("Album Artist", track.albumArtist)
                    if (track.genre.isNotBlank()) InfoRow("Genre", track.genre)
                    if (track.year > 0) InfoRow("Year", track.year.toString())
                    if (track.trackNum > 0) InfoRow("Track / Disc", "${track.trackNum}${if (track.discNum > 0) " / ${track.discNum}" else ""}")
                    HorizontalDivider(color = tokens.pillBorder)
                    InfoRow("ReplayGain (Track)", track.replayGainDb?.let { "${formatDecimal(it, 2, signed = true)} dB" } ?: "Not analyzed")
                    InfoRow("ReplayGain (Album)", track.replayGainAlbumDb?.let { "${formatDecimal(it, 2, signed = true)} dB" } ?: "Not analyzed")
                    InfoRow("Play Count", track.playCount.toString())
                    HorizontalDivider(color = tokens.pillBorder)
                    Text("Path", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Text(track.path.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                }
            }

            LiveAudioFeaturesCard()

            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun LiveAudioFeaturesCard() {
    val features by PlaybackTelemetry.audioFeatures.collectAsState()
    val snap = features ?: return
    if (!snap.active) return
    val tokens = LocalKanarivTokens.current

    fun linearToDbfs(v: Float): String {
        if (v <= 1e-5f) return "-∞ dBFS"
        val db = (20f * log10(v.toDouble())).toFloat()
        return "${formatDecimal(db, 1)} dBFS"
    }

    GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Live Audio Analysis",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.accent,
                )
                val beatBadge = buildString {
                    if (snap.kickTriggered) append("K ")
                    if (snap.snareTriggered) append("S ")
                    if (snap.hatTriggered) append("H")
                }.trim()
                if (beatBadge.isNotEmpty()) {
                    Text(
                        beatBadge,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = tokens.accent,
                    )
                }
            }
            if (snap.bpm > 0f) {
                InfoRow(
                    "Tempo (Live BPM)",
                    "${snap.bpm.roundToInt()} BPM (${(snap.beatConfidence * 100f).roundToInt()}% conf)",
                )
            }
            InfoRow("RMS / Peak", "${linearToDbfs(snap.rms)} / ${linearToDbfs(snap.peak)}")
            if (snap.crestFactor > 0f) {
                val crestDb = (20f * log10(snap.crestFactor.toDouble().coerceAtLeast(1.0))).toFloat()
                InfoRow("Dynamic Crest", "${formatDecimal(crestDb, 1)} dB")
            }
            if (snap.centroidHz > 0f) {
                InfoRow("Spectral Centroid", "${snap.centroidHz.roundToInt()} Hz")
            }
            if (snap.rolloffHz > 0f) {
                InfoRow("Spectral Rolloff", "${snap.rolloffHz.roundToInt()} Hz")
            }
            InfoRow("Spectral Flatness", "${(snap.flatness * 100f).roundToInt()}%")
            val harmonicPct = (snap.harmonicRatio.coerceIn(0f, 1f) * 100f).roundToInt()
            InfoRow("Harmonic / Percussive", "$harmonicPct% / ${100 - harmonicPct}%")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(tokens.pillBorder),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(snap.harmonicRatio.coerceIn(0.05f, 0.95f))
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(tokens.accent),
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val tokens = LocalKanarivTokens.current
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
    }
}
