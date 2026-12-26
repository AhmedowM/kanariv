package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.components.CavaVisualizer
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.SeededAmbientGradient
import com.kanariv.shared.ui.components.WaveformSeekbar
import com.kanariv.shared.ui.state.AbRepeatState
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.RepeatMode
import com.kanariv.shared.ui.state.SleepTimerOption
import com.kanariv.shared.ui.state.SyncedLyricLine
import com.kanariv.shared.ui.state.TrackItem
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.state.formatDuration
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.pressScale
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
    fun onSeekSeconds(seconds: Double)
    fun onToggleShuffle()
    fun onCycleRepeat()
    fun onToggleLyrics()
    fun onEditLyrics()
    fun onCycleSpeed()
    fun onAddBookmark()
    fun onToggleFavorite()
    fun onSelectSleepTimer(option: SleepTimerOption)
    fun onToggleAbCard()
    fun onSetAbPointA()
    fun onSetAbPointB()
    fun onClearAbPoints()
    fun onToggleCoverLayout()
}

/**
 * Panini 2–inspired Now Playing screen with isolated live progress & 60 FPS Cava telemetry,
 * synced LRC lyrics with tap-to-seek, tactile spring micro-interactions, and Full-Bleed mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    state: KanarivUiState,
    actions: NowPlayingActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val reducedMotion = LocalReducedMotion.current
    val track = state.currentTrack
    val isFullBleed = tokens.appearance.coverLayoutMode == CoverLayoutMode.FULL_BLEED_CAVA
    val isRoundCava = tokens.appearance.cavaStyle == CavaStyle.ROUND_BARS || tokens.appearance.cavaStyle == CavaStyle.ROUND_SMOOTH
    var menuExpanded by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var dragStartY by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(isFullBleed) {
                detectDragGestures(
                    onDragStart = { offset ->
                        dragX = 0f
                        dragY = 0f
                        dragStartY = offset.y
                    },
                    onDrag = { _, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    },
                    onDragEnd = {
                        when {
                            // Swipe right -> Queue
                            dragX > 95f && abs(dragX) > abs(dragY) -> actions.onOpenQueue()
                            // Swipe left -> Library
                            dragX < -95f && abs(dragX) > abs(dragY) -> actions.onOpenLibrary()
                            // Swipe down from top area -> Floating Top Menu
                            dragY > 80f && abs(dragY) > abs(dragX) && dragStartY < 320f -> actions.onOpenDrawer()
                            // Swipe up on cover -> Full-Bleed + Cava
                            dragY < -95f && abs(dragY) > abs(dragX) && !isFullBleed -> actions.onToggleCoverLayout()
                            // Swipe down below top bar in Full-Bleed -> Card mode
                            dragY > 95f && abs(dragY) > abs(dragX) && isFullBleed -> actions.onToggleCoverLayout()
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
            enter = fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS, reducedMotion)) +
                if (reducedMotion) fadeIn() else scaleIn(MotionTokens.enterTween(MotionTokens.PAGE_MS), initialScale = 1.04f),
            exit = fadeOut(MotionTokens.exitTween(reducedMotion = reducedMotion)) +
                if (reducedMotion) fadeOut() else scaleOut(MotionTokens.exitTween(), targetScale = 1.02f),
            modifier = Modifier
                .fillMaxWidth()
                .height(470.dp)
                .align(Alignment.TopCenter),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Feather the bottom edge with true alpha masking so Full-Bleed dissolves
                // seamlessly into ANY backdrop (Cover Blur, Abstract 3D, Flat, Light) with zero seam.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Black,
                                    0.62f to Color.Black,
                                    0.88f to Color.Black.copy(alpha = 0.35f),
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    CoverArtCard(track = track)
                    // Strong top gradient + subtle darker canopy so status bar, queue pill,
                    // and top icon buttons remain razor-sharp even on bright album art.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = if (tokens.isDark) 0.78f else 0.56f),
                                    0.18f to Color.Black.copy(alpha = if (tokens.isDark) 0.52f else 0.34f),
                                    0.36f to Color.Black.copy(alpha = 0.12f),
                                    0.52f to Color.Transparent,
                                ),
                            ),
                    )
                }
                val useLiveTelemetry = !LocalInspectionMode.current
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
            // Top bar (extra-frosted pill canopy in Full-Bleed mode for high readability)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
            ) {
                GlassSurface(
                    shape = tokens.buttonShape,
                    isDock = isFullBleed,
                    modifier = Modifier.size(44.dp),
                ) {
                    IconButton(onClick = actions::onOpenDrawer) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Open menu", tint = tokens.textPrimary)
                    }
                }

                Spacer(Modifier.width(10.dp))

                GlassSurface(
                    shape = tokens.pillShape,
                    isDock = isFullBleed,
                    onClick = actions::onOpenQueue,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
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
                        val total = maxOf(
                            state.queueTracks.size,
                            state.queues.firstOrNull { it.id == state.activeQueueId }?.trackCount ?: 0,
                        )
                        Text(
                            text = if (total > 0) "$idx / $total · queue → · ← library" else "queue → · ← library",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                Box {
                    GlassSurface(
                        shape = tokens.buttonShape,
                        isDock = isFullBleed,
                        modifier = Modifier.size(44.dp),
                    ) {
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
                            text = { Text("Edit Lyrics") },
                            onClick = { menuExpanded = false; actions.onEditLyrics() },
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

            // Artwork / Synced Lyrics card (clean — no FLAC/RG noise).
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
                            .shadow(
                                if (tokens.isDark) 24.dp else 12.dp,
                                RoundedCornerShape(30.dp),
                                ambientColor = Color.Black.copy(alpha = 0.25f),
                            )
                            .clip(RoundedCornerShape(30.dp))
                            .background(tokens.elevatedSurface)
                            .border(BorderStroke(1.dp, tokens.pillBorder), RoundedCornerShape(30.dp))
                            .clickable(onClick = actions::onToggleLyrics),
                    ) {
                        AnimatedContent(
                            targetState = state.showLyrics,
                            transitionSpec = {
                                fadeIn(MotionTokens.enterTween(reducedMotion = reducedMotion)) togetherWith
                                    fadeOut(MotionTokens.exitTween(reducedMotion = reducedMotion))
                            },
                            label = "coverLyricsFlip",
                        ) { showLyrics ->
                            if (showLyrics) {
                                SyncedLyricsOverlayCard(
                                    lines = state.lyricsLines,
                                    fallbackPositionSec = state.positionSec,
                                    onSeekSeconds = actions::onSeekSeconds,
                                    onEditLyrics = actions::onEditLyrics,
                                )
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
                    .clickable(onClick = actions::onInspectCurrentTrack)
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
                        text = track.album,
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
                val shuffleIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(44.dp).pressScale(shuffleIx)) {
                    IconButton(onClick = actions::onToggleShuffle, interactionSource = shuffleIx) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Toggle shuffle",
                            tint = if (state.shuffle) tokens.accent else tokens.textPrimary,
                        )
                    }
                }

                val eqIx = remember { MutableInteractionSource() }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = if (state.dsp.eqEnabled) tokens.accent else null,
                    modifier = Modifier
                        .height(44.dp)
                        .pressScale(eqIx, 0.94f)
                        .clickable(interactionSource = eqIx, indication = null, onClick = actions::onOpenEq),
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

                val sleepIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(44.dp).pressScale(sleepIx)) {
                    IconButton(onClick = { showSleepSheet = true }, interactionSource = sleepIx) {
                        Icon(
                            imageVector = Icons.Rounded.NightlightRound,
                            contentDescription = "Sleep timer",
                            tint = if (state.sleepTimer != SleepTimerOption.OFF) tokens.accent else tokens.textPrimary,
                        )
                    }
                }

                val repeatIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(44.dp).pressScale(repeatIx)) {
                    IconButton(onClick = actions::onCycleRepeat, interactionSource = repeatIx) {
                        Icon(
                            imageVector = if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = "Cycle repeat mode",
                            tint = if (state.repeat != RepeatMode.OFF) tokens.accent else tokens.textPrimary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Isolated live waveform seekbar + timestamps (ZERO recompositions to parent!)
            LiveProgressSection(
                peaks = state.waveformPeaks,
                fallbackPosSec = state.positionSec,
                fallbackDurSec = state.durationSec,
                speed = state.dsp.speed,
                onSeekFraction = actions::onSeekFraction,
                onCycleSpeed = actions::onCycleSpeed,
            )

            Spacer(Modifier.height(10.dp))

            // Symmetric 5-button transport row with 76 dp hero Play/Pause
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            ) {
                val bmIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(48.dp).pressScale(bmIx)) {
                    IconButton(onClick = actions::onAddBookmark, interactionSource = bmIx) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Add bookmark", tint = tokens.textPrimary)
                    }
                }

                val prevIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(50.dp).pressScale(prevIx)) {
                    IconButton(onClick = actions::onPrev, interactionSource = prevIx) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous track", tint = tokens.textPrimary, modifier = Modifier.size(28.dp))
                    }
                }

                val playIx = remember { MutableInteractionSource() }
                Surface(
                    onClick = actions::onTogglePlayPause,
                    interactionSource = playIx,
                    shape = tokens.playButtonShape,
                    color = tokens.accent,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(76.dp)
                        .pressScale(playIx, pressedScale = 0.90f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        AnimatedContent(
                            targetState = state.isPlaying,
                            transitionSpec = {
                                (fadeIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion)) +
                                    scaleIn(MotionTokens.enterTween(MotionTokens.FAST_MS, reducedMotion), initialScale = 0.78f)) togetherWith
                                    (fadeOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion)) +
                                        scaleOut(MotionTokens.exitTween(MotionTokens.FAST_MS, reducedMotion), targetScale = 0.78f))
                            },
                            label = "playPauseMorph",
                        ) { playing ->
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (playing) "Pause" else "Play",
                                tint = tokens.onAccent,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }

                val nextIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(50.dp).pressScale(nextIx)) {
                    IconButton(onClick = actions::onNext, interactionSource = nextIx) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next track", tint = tokens.textPrimary, modifier = Modifier.size(28.dp))
                    }
                }

                val favIx = remember { MutableInteractionSource() }
                GlassIconPill(modifier = Modifier.size(48.dp).pressScale(favIx)) {
                    IconButton(onClick = actions::onToggleFavorite, interactionSource = favIx) {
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
                onClear = actions::onClearAbPoints,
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
private fun LiveProgressSection(
    peaks: List<Float>,
    fallbackPosSec: Double,
    fallbackDurSec: Double,
    speed: Float,
    onSeekFraction: (Float) -> Unit,
    onCycleSpeed: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val previewMode = LocalInspectionMode.current
    val livePos by PlaybackTelemetry.positionSec.collectAsState()
    val liveDur by PlaybackTelemetry.durationSec.collectAsState()

    val duration = if (!previewMode && liveDur > 0.0) liveDur else fallbackDurSec
    val position = if (!previewMode && (liveDur > 0.0 || livePos > 0.0)) livePos else fallbackPosSec
    var scrubFrac by remember { mutableStateOf<Float?>(null) }

    val shownPos = if (scrubFrac != null && duration > 0.0) scrubFrac!! * duration else position
    val progress = if (duration > 0.0) (shownPos / duration).toFloat().coerceIn(0f, 1f) else 0f

    Column(modifier = Modifier.fillMaxWidth()) {
        WaveformSeekbar(
            peaks = peaks,
            progress = progress,
            onSeek = onSeekFraction,
            onScrubPreview = { scrubFrac = it },
        )
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = formatDuration(shownPos),
                style = MaterialTheme.typography.labelMedium,
                color = if (scrubFrac != null) tokens.accent else tokens.textMuted,
            )
            GlassSurface(
                shape = tokens.pillShape,
                modifier = Modifier.clickable(onClick = onCycleSpeed),
            ) {
                Text(
                    text = "${formatDecimal(speed, 2)}x",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (speed != 1.0f) tokens.accent else tokens.textMuted,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            Text(
                text = formatDuration(duration),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textMuted,
            )
        }
    }
}

@Composable
private fun CoverArtCard(track: TrackItem?) {
    val tokens = LocalKanarivTokens.current
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
        if (track?.artwork != null) {
            Image(
                bitmap = track.artwork,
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
private fun SyncedLyricsOverlayCard(
    lines: List<SyncedLyricLine>,
    fallbackPositionSec: Double,
    onSeekSeconds: (Double) -> Unit,
    onEditLyrics: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val previewMode = LocalInspectionMode.current
    val livePos by PlaybackTelemetry.positionSec.collectAsState()
    val posMs = ((if (previewMode) fallbackPositionSec else livePos) * 1000.0).toLong()

    val hasTimestamps = remember(lines) { lines.any { it.timeMs != null } }
    val activeIdx = remember(lines, posMs, hasTimestamps) {
        if (!hasTimestamps) {
            -1
        } else {
            lines.indexOfLast { it.timeMs != null && it.timeMs <= posMs + 150L }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0) {
            val target = (activeIdx - 2).coerceAtLeast(0)
            listState.animateScrollToItem(target)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.scrimBase.copy(alpha = 0.86f))
            .padding(16.dp),
    ) {
        if (lines.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Text("No lyrics available", style = MaterialTheme.typography.bodyMedium, color = tokens.textMuted)
                TextButton(onClick = onEditLyrics) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Lyrics")
                }
            }
        } else {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 24.dp),
            ) {
                itemsIndexed(lines) { index, line ->
                    val active = index == activeIdx
                    Text(
                        text = line.text,
                        style = if (active) {
                            MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        } else {
                            MaterialTheme.typography.bodyMedium
                        },
                        color = if (active) tokens.accent else tokens.textMuted.copy(alpha = if (hasTimestamps && index < activeIdx) 0.55f else 0.85f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .then(
                                if (line.timeMs != null) {
                                    Modifier.clickable { onSeekSeconds(line.timeMs / 1000.0) }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(vertical = 2.dp, horizontal = 6.dp),
                    )
                }
            }
            IconButton(
                onClick = onEditLyrics,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(32.dp),
            ) {
                Icon(Icons.Rounded.Edit, contentDescription = "Edit lyrics", tint = tokens.textMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun AbRepeatCard(
    ab: AbRepeatState,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = RoundedCornerShape(20.dp), isDock = true, modifier = modifier.width(164.dp)) {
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
            if (ab.pointASec != null || ab.pointBSec != null) {
                TextButton(onClick = onClear, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear A-B", style = MaterialTheme.typography.labelSmall)
                }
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
