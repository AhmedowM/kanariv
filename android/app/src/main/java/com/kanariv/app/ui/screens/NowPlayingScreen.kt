package com.kanariv.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kanariv.app.ui.components.CavaVisualizer
import com.kanariv.app.ui.components.GlassIconPill
import com.kanariv.app.ui.components.GlassSurface
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.components.SeededAmbientGradient
import com.kanariv.app.ui.components.WaveformSeekbar
import com.kanariv.app.ui.state.AbRepeatState
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.PreviewFixtures
import com.kanariv.app.ui.state.RepeatMode
import com.kanariv.app.ui.state.SleepTimerOption
import com.kanariv.app.ui.state.formatDuration
import com.kanariv.app.ui.theme.AppearanceSettings
import com.kanariv.app.ui.theme.BackdropMode
import com.kanariv.app.ui.theme.CavaStyle
import com.kanariv.app.ui.theme.ColorMode
import com.kanariv.app.ui.theme.CoverLayoutMode
import com.kanariv.app.ui.theme.KanarivTheme
import com.kanariv.app.ui.theme.LocalKanarivTokens
import com.kanariv.app.ui.theme.MotionTokens
import com.kanariv.app.ui.theme.pressScale
import kotlin.math.abs

/**
 * Callbacks emitted by [NowPlayingScreen].
 */
interface NowPlayingActions {
    fun onOpenDrawer()
    fun onOpenQueue()
    fun onOpenLibrary()
    fun onOpenEq()
    fun onInspectCurrentTrack()
    fun onTogglePlayPause()
    fun onNext()
    fun onPrev()
    fun onSeekFraction(fraction: Float)
    fun onToggleShuffle()
    fun onCycleRepeat()
    fun onToggleLyrics()
    fun onCycleSpeed()
    fun onAddBookmark()
    fun onToggleFavorite()
    fun onSelectSleepTimer(option: SleepTimerOption)
    fun onToggleAbCard()
    fun onSetAbPointA()
    fun onSetAbPointB()
    fun onToggleCoverLayout()
}

/**
 * Panini 2–inspired Now Playing screen:
 * - Centered top queue header (tap or swipe left -> Queue, swipe down -> Library)
 * - Rounded square artwork (tap to flip to synced lyrics)
 * - 4-icon secondary row (`Shuffle`, `EQ` pill, `Sleep Timer`, `Repeat`)
 * - Interactive `WaveformSeekbar` + elapsed / WSOLA speed pill / duration
 * - Symmetric 5-button transport with 76 dp Play/Pause hero button
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    state: KanarivUiState,
    actions: NowPlayingActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val track = state.currentTrack
    val isFullBleed = tokens.appearance.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
    val isRoundCava = tokens.appearance.cavaStyle == CavaStyle.ROUND_BARS || tokens.appearance.cavaStyle == CavaStyle.ROUND_SMOOTH
    var menuExpanded by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(isFullBleed) {
                detectDragGestures(
                    onDragStart = { dragX = 0f; dragY = 0f },
                    onDrag = { _, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    },
                    onDragEnd = {
                        when {
                            dragX < -100f && abs(dragX) > abs(dragY) -> actions.onOpenQueue()
                            dragY < -100f && abs(dragY) > abs(dragX) && !isFullBleed -> actions.onToggleCoverLayout()
                            dragY > 100f && abs(dragY) > abs(dragX) && isFullBleed -> actions.onToggleCoverLayout()
                            dragY > 100f && abs(dragY) > abs(dragX) && !isFullBleed -> actions.onOpenLibrary()
                        }
                        dragX = 0f
                        dragY = 0f
                    },
                )
            },
    ) {
        // YT Music-style full-bleed hero cover behind status bar & top chrome + live Cava.
        AnimatedVisibility(
            visible = isFullBleed,
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS)) + scaleIn(MotionTokens.enterTween(MotionTokens.PAGE_MS), initialScale = 1.04f),
            exit = fadeOut(MotionTokens.exitTween()) + scaleOut(MotionTokens.exitTween(), targetScale = 1.02f),
            modifier = Modifier
                .fillMaxWidth()
                .height(470.dp)
                .align(Alignment.TopCenter),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                CoverArtCard(track = track)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to tokens.scrimBase.copy(alpha = 0.58f),
                                0.22f to tokens.scrimBase.copy(alpha = 0.25f),
                                0.36f to Color.Transparent,
                                0.58f to Color.Transparent,
                                0.96f to tokens.baseBackground,
                                1.0f to tokens.baseBackground,
                            ),
                        ),
                )
                val useLiveTelemetry = !androidx.compose.ui.platform.LocalInspectionMode.current
                if (isRoundCava) {
                    CavaVisualizer(
                        bands = state.spectrumBands,
                        style = tokens.appearance.cavaStyle,
                        alpha = tokens.appearance.cavaAlpha,
                        liveFromTelemetry = useLiveTelemetry,
                        modifier = Modifier
                            .size(260.dp)
                            .align(Alignment.Center),
                    )
                } else {
                    CavaVisualizer(
                        bands = state.spectrumBands,
                        style = tokens.appearance.cavaStyle,
                        alpha = tokens.appearance.cavaAlpha,
                        liveFromTelemetry = useLiveTelemetry,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(92.dp)
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 26.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar (Panini 68 dp proportion)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
            ) {
                GlassIconPill(modifier = Modifier.size(44.dp)) {
                    IconButton(onClick = actions::onOpenDrawer) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Open menu", tint = tokens.textPrimary)
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = actions::onOpenQueue)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = state.activeQueueName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val idx = state.queueTracks.indexOfFirst { it.id == track?.id }.takeIf { it >= 0 }?.plus(1)
                        ?: if (track != null) 1 else 0
                    val total = maxOf(state.queueTracks.size, state.queues.firstOrNull { it.id == state.activeQueueId }?.trackCount ?: 0)
                    Text(
                        text = if (total > 0) "$idx / $total · swipe ⌄ library" else "swipe ⌄ library",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box {
                    GlassIconPill(modifier = Modifier.size(44.dp)) {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "Track options", tint = tokens.textPrimary)
                        }
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (isFullBleed) "Switch to Card Cover" else "Switch to Full-Bleed + Cava") },
                            onClick = { menuExpanded = false; actions.onToggleCoverLayout() },
                        )
                        DropdownMenuItem(
                            text = { Text("A-B Repeat") },
                            onClick = { menuExpanded = false; actions.onToggleAbCard() },
                        )
                        DropdownMenuItem(
                            text = { Text(if (state.showLyrics) "Show Cover Art" else "Show Lyrics") },
                            onClick = { menuExpanded = false; actions.onToggleLyrics() },
                        )
                        DropdownMenuItem(
                            text = { Text("Open Queue") },
                            onClick = { menuExpanded = false; actions.onOpenQueue() },
                        )
                        DropdownMenuItem(
                            text = { Text("Open Library") },
                            onClick = { menuExpanded = false; actions.onOpenLibrary() },
                        )
                        DropdownMenuItem(
                            text = { Text("EQ & DSP") },
                            onClick = { menuExpanded = false; actions.onOpenEq() },
                        )
                        DropdownMenuItem(
                            text = { Text("Audio Info & Tags") },
                            onClick = { menuExpanded = false; actions.onInspectCurrentTrack() },
                        )
                        DropdownMenuItem(
                            text = { Text("Sleep Timer") },
                            onClick = { menuExpanded = false; showSleepSheet = true },
                        )
                    }
                }
            }

            // Artwork / Lyrics card (clean — no FLAC/RG noise). In Full-Bleed mode, spacer reveals hero behind.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 8.dp),
            ) {
                if (!isFullBleed || state.showLyrics) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 316.dp)
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .shadow(if (tokens.isDark) 24.dp else 12.dp, RoundedCornerShape(30.dp), ambientColor = Color.Black.copy(alpha = 0.25f))
                            .clip(RoundedCornerShape(30.dp))
                            .background(tokens.elevatedSurface)
                            .border(BorderStroke(1.dp, tokens.pillBorder), RoundedCornerShape(30.dp))
                            .clickable(onClick = actions::onToggleLyrics),
                    ) {
                        AnimatedContent(
                            targetState = state.showLyrics,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "coverLyricsFlip",
                        ) { showLyrics ->
                            if (showLyrics) {
                                LyricsOverlayCard(lines = state.lyricsLines)
                            } else {
                                CoverArtCard(track = track)
                            }
                        }
                    }
                }
            }

            // Centered Metadata
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = actions::onToggleLyrics)
                    .padding(vertical = 6.dp),
            ) {
                Text(
                    text = track?.title ?: "No track loaded",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = track?.artist ?: "Swipe down to browse library",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                if (!track?.album.isNullOrBlank()) {
                    Text(
                        text = track?.album.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textMuted.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 4-icon Secondary Row (Shuffle · EQ Pill · Sleep · Repeat)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                GlassIconPill(modifier = Modifier.size(44.dp)) {
                    IconButton(onClick = actions::onToggleShuffle) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Toggle shuffle",
                            tint = if (state.shuffle) tokens.accent else tokens.textPrimary,
                        )
                    }
                }

                GlassSurface(
                    shape = CircleShape,
                    modifier = Modifier
                        .height(44.dp)
                        .clickable(onClick = actions::onOpenEq),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Open EQ and DSP",
                            tint = if (state.dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "EQ",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (state.dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                        )
                    }
                }

                GlassIconPill(modifier = Modifier.size(44.dp)) {
                    IconButton(onClick = { showSleepSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.NightlightRound,
                            contentDescription = "Sleep timer",
                            tint = if (state.sleepTimer != SleepTimerOption.OFF) tokens.accent else tokens.textPrimary,
                        )
                    }
                }

                GlassIconPill(modifier = Modifier.size(44.dp)) {
                    IconButton(onClick = actions::onCycleRepeat) {
                        Icon(
                            imageVector = if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = "Cycle repeat mode",
                            tint = if (state.repeat != RepeatMode.OFF) tokens.accent else tokens.textPrimary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Waveform Seekbar + Time / WSOLA Speed Pill
            Column(modifier = Modifier.fillMaxWidth()) {
                WaveformSeekbar(
                    peaks = state.waveformPeaks,
                    progress = state.progress,
                    onSeek = actions::onSeekFraction,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = formatDuration(state.positionSec),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                    )
                    GlassSurface(
                        shape = CircleShape,
                        modifier = Modifier.clickable(onClick = actions::onCycleSpeed),
                    ) {
                        Text(
                            text = "${"%.2f".format(state.dsp.speed)}x",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.dsp.speed != 1.0f) tokens.accent else tokens.textMuted,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                    Text(
                        text = formatDuration(state.durationSec),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Symmetric 5-button transport row with 76 dp hero Play/Pause
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            ) {
                GlassIconPill(modifier = Modifier.size(48.dp)) {
                    IconButton(onClick = actions::onAddBookmark) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Add bookmark", tint = tokens.textPrimary)
                    }
                }
                GlassIconPill(modifier = Modifier.size(50.dp)) {
                    IconButton(onClick = actions::onPrev) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous track", tint = tokens.textPrimary, modifier = Modifier.size(28.dp))
                    }
                }
                val playInteraction = remember { MutableInteractionSource() }
                Surface(
                    onClick = actions::onTogglePlayPause,
                    interactionSource = playInteraction,
                    shape = CircleShape,
                    color = tokens.accent,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(76.dp)
                        .pressScale(playInteraction, pressedScale = 0.90f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            tint = tokens.onAccent,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                GlassIconPill(modifier = Modifier.size(50.dp)) {
                    IconButton(onClick = actions::onNext) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next track", tint = tokens.textPrimary, modifier = Modifier.size(28.dp))
                    }
                }
                GlassIconPill(modifier = Modifier.size(48.dp)) {
                    IconButton(onClick = actions::onToggleFavorite) {
                        Icon(
                            imageVector = if (track?.isFavorite == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Toggle favorite",
                            tint = if (track?.isFavorite == true) tokens.accent else tokens.textPrimary,
                        )
                    }
                }
            }
        }

        // Optional Panini floating A-B Repeat card
        if (state.abRepeat.visible) {
            AbRepeatCard(
                ab = state.abRepeat,
                onSetA = actions::onSetAbPointA,
                onSetB = actions::onSetAbPointB,
                onDismiss = actions::onToggleAbCard,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 108.dp),
            )
        }

        if (showSleepSheet) {
            ModalBottomSheet(onDismissRequest = { showSleepSheet = false }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Sleep Timer", style = MaterialTheme.typography.titleMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SleepTimerOption.entries.take(3).forEach { opt ->
                            SleepChip(opt, state.sleepTimer == opt, Modifier.weight(1f)) {
                                actions.onSelectSleepTimer(opt)
                                showSleepSheet = false
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SleepTimerOption.entries.drop(3).forEach { opt ->
                            SleepChip(opt, state.sleepTimer == opt, Modifier.weight(1f)) {
                                actions.onSelectSleepTimer(opt)
                                showSleepSheet = false
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun CoverArtCard(track: com.kanariv.app.ui.state.TrackItem?) {
    val tokens = LocalKanarivTokens.current
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
        if (track?.artwork != null) {
            Image(
                bitmap = track.artwork.asImageBitmap(),
                contentDescription = track.album,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SeededAmbientGradient(
                seedKey = track?.album ?: "kanariv",
                isDark = tokens.isDark,
                subtle = false,
                modifier = Modifier.fillMaxSize(),
            )
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = tokens.textPrimary.copy(alpha = 0.78f),
                modifier = Modifier.size(56.dp),
            )
        }
    }
}

@Composable
private fun LyricsOverlayCard(lines: List<String>) {
    val tokens = LocalKanarivTokens.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.scrimBase.copy(alpha = 0.82f))
            .padding(20.dp),
    ) {
        if (lines.isEmpty()) {
            Text("No lyrics available", style = MaterialTheme.typography.bodyMedium, color = tokens.textMuted)
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                itemsIndexed(lines) { index, line ->
                    val active = index == lines.size / 2
                    Text(
                        text = line,
                        style = if (active) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                        color = if (active) tokens.accent else tokens.textMuted,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun AbRepeatCard(
    ab: AbRepeatState,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = RoundedCornerShape(20.dp), isDock = true, modifier = modifier.width(156.dp)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("A-B Repeat", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close A-B repeat", tint = tokens.textMuted, modifier = Modifier.size(16.dp))
                }
            }
            Surface(onClick = onSetA, shape = CircleShape, color = if (ab.pointASec != null) tokens.accent else tokens.pillBackground) {
                Text(
                    text = "A: ${ab.pointASec?.let(::formatDuration) ?: "—"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (ab.pointASec != null) tokens.onAccent else tokens.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
            Surface(onClick = onSetB, shape = CircleShape, color = if (ab.pointBSec != null) tokens.accent else tokens.pillBackground) {
                Text(
                    text = "B: ${ab.pointBSec?.let(::formatDuration) ?: "—"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (ab.pointBSec != null) tokens.onAccent else tokens.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SleepChip(
    option: SleepTimerOption,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) tokens.accent else tokens.elevatedSurface,
        modifier = modifier,
    ) {
        Text(
            text = option.label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) tokens.onAccent else tokens.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 12.dp),
        )
    }
}

private val NoOpNowPlayingActions = object : NowPlayingActions {
    override fun onOpenDrawer() = Unit
    override fun onOpenQueue() = Unit
    override fun onOpenLibrary() = Unit
    override fun onOpenEq() = Unit
    override fun onInspectCurrentTrack() = Unit
    override fun onTogglePlayPause() = Unit
    override fun onNext() = Unit
    override fun onPrev() = Unit
    override fun onSeekFraction(fraction: Float) = Unit
    override fun onToggleShuffle() = Unit
    override fun onCycleRepeat() = Unit
    override fun onToggleLyrics() = Unit
    override fun onCycleSpeed() = Unit
    override fun onAddBookmark() = Unit
    override fun onToggleFavorite() = Unit
    override fun onSelectSleepTimer(option: SleepTimerOption) = Unit
    override fun onToggleAbCard() = Unit
    override fun onSetAbPointA() = Unit
    override fun onSetAbPointB() = Unit
    override fun onToggleCoverLayout() = Unit
}

@Preview(name = "Now Playing - Dark Cover Blur", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingDarkPreview() {
    KanarivTheme(AppearanceSettings(ColorMode.DARK, BackdropMode.COVER_BLUR)) {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            NowPlayingScreen(PreviewFixtures.sampleState, NoOpNowPlayingActions)
        }
    }
}

@Preview(name = "Now Playing - Abstract 3D", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingAbstractPreview() {
    KanarivTheme(AppearanceSettings(ColorMode.DARK, BackdropMode.ABSTRACT_3D_BLUR)) {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            NowPlayingScreen(PreviewFixtures.sampleState, NoOpNowPlayingActions)
        }
    }
}

@Preview(name = "Now Playing - Light Flat Texture", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingLightPreview() {
    KanarivTheme(AppearanceSettings(ColorMode.LIGHT, BackdropMode.FLAT_TEXTURE)) {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            NowPlayingScreen(PreviewFixtures.sampleState, NoOpNowPlayingActions)
        }
    }
}

@Preview(name = "Now Playing - Full-Bleed Cava Bars", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingFullBleedBarsPreview() {
    KanarivTheme(AppearanceSettings(ColorMode.DARK, BackdropMode.FLAT, coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA, cavaStyle = CavaStyle.BARS)) {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            NowPlayingScreen(PreviewFixtures.sampleState, NoOpNowPlayingActions)
        }
    }
}

@Preview(name = "Now Playing - Full-Bleed Cava Smooth", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingFullBleedSmoothPreview() {
    KanarivTheme(AppearanceSettings(ColorMode.DARK, BackdropMode.FLAT, coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA, cavaStyle = CavaStyle.SMOOTH)) {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            NowPlayingScreen(PreviewFixtures.sampleState, NoOpNowPlayingActions)
        }
    }
}

@Preview(name = "Now Playing - Full-Bleed Round Bars", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingFullBleedRoundBarsPreview() {
    KanarivTheme(AppearanceSettings(ColorMode.DARK, BackdropMode.FLAT, coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA, cavaStyle = CavaStyle.ROUND_BARS)) {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            NowPlayingScreen(PreviewFixtures.sampleState, NoOpNowPlayingActions)
        }
    }
}
