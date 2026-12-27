package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.ThemedDialog
import com.kanariv.shared.ui.components.ThemedDropdownItem
import com.kanariv.shared.ui.components.ThemedDropdownMenu
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalReducedMotion
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.ShapeStyle
import kotlin.math.roundToInt

/**
 * Callbacks emitted by [SettingsScreen].
 */
interface SettingsActions {
    fun onBack()
    fun onOpenMenu() {}
    fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings)
    fun onPickCustomBackdropImage()
    fun onStartDaemon()
    fun onStopDaemon()
    fun onImportAudio()
    fun onSelectDevice(deviceId: String)
    fun onTestDevice(deviceId: String?)
    fun onSetEngineConfig(key: String, value: String)
    fun onExportConfig() {}
    fun onImportConfig() {}
    fun onResetEngineConfig() {}
    fun onLoadBuildInfo()
}

/**
 * Appearance & engine settings screen with truly floating top glass dock, all 4 Surface Themes
 * (Frosted Glass, Liquid Glass, Liquid Metal, Material), Shape Geometry, Fixed vs Adaptive Cover
 * Accent, Live Visualizer toggle + Cava styling, Backdrop Tuning, Audio Device, and Build Info.
 */
@Composable
fun SettingsScreen(
    state: KanarivUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val app = state.appearance
    var deviceMenuOpen by remember { mutableStateOf(false) }
    var showBuildInfo by remember { mutableStateOf(false) }
    var showResetConfigConfirm by remember { mutableStateOf(false) }

    if (showResetConfigConfirm) {
        ThemedDialog(
            onDismissRequest = { showResetConfigConfirm = false },
            title = "Reset Engine Settings",
            confirmText = "Reset",
            onConfirm = {
                showResetConfigConfirm = false
                actions.onResetEngineConfig()
            },
        ) {
            Text(
                text = "Reset all playback engine settings (crossfade, fades, ReplayGain, queue policies) to defaults?",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textMuted,
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Scrollable content genuinely glides behind the floating top glass header!
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 78.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Color Mode
            SettingsSection("Color Mode") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ColorMode.entries.forEach { mode ->
                        GlassOptionPill(
                            label = mode.label,
                            selected = app.colorMode == mode,
                            onClick = { actions.onUpdateAppearance { it.copy(colorMode = mode) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Surface Theme (Frosted Glass · Liquid Glass · Liquid Metal · Material) & Shape
            SettingsSection("Surface Theme & Geometry") {
                Text("Surface Material", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassStyle.entries.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { style ->
                                GlassOptionPill(
                                    label = style.label,
                                    selected = app.glassStyle == style,
                                    onClick = { actions.onUpdateAppearance { it.copy(glassStyle = style) } },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text("Buttons & Cards Shape", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ShapeStyle.entries.forEach { shape ->
                        GlassOptionPill(
                            label = shape.label,
                            selected = app.shapeStyle == shape,
                            onClick = { actions.onUpdateAppearance { it.copy(shapeStyle = shape) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 5 Backdrop Modes
            SettingsSection("Backdrop Mode") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BackdropMode.entries.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { mode ->
                                GlassOptionPill(
                                    label = mode.label,
                                    selected = app.backdropMode == mode,
                                    onClick = { actions.onUpdateAppearance { it.copy(backdropMode = mode) } },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }

                val reducedMotion = LocalReducedMotion.current
                AnimatedVisibility(
                    visible = app.backdropMode == BackdropMode.CUSTOM_IMAGE,
                    enter = fadeIn(MotionTokens.enterTween(reducedMotion = reducedMotion)) + expandVertically(),
                    exit = fadeOut(MotionTokens.exitTween(reducedMotion = reducedMotion)) + shrinkVertically(),
                ) {
                    Column {
                        Spacer(Modifier.height(6.dp))
                        GlassSurface(
                            shape = tokens.pillShape,
                            onClick = actions::onPickCustomBackdropImage,
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                        ) {
                            Text(
                                text = if (app.customImageUri != null) "Change custom image" else "Choose custom image",
                                style = MaterialTheme.typography.labelLarge,
                                color = tokens.accent,
                            )
                        }
                    }
                }
            }

            // Accent Mode (Fixed vs Adaptive Cover Art)
            SettingsSection("Accent Color") {
                Text(
                    text = if (app.accentMode == AccentMode.ADAPTIVE_COVER) {
                        "Adapts dynamically to the current track's album art"
                    } else {
                        "Locked to a consistent accent across all tracks"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AccentMode.entries.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { mode ->
                                GlassOptionPill(
                                    label = mode.label,
                                    selected = app.accentMode == mode,
                                    onClick = { actions.onUpdateAppearance { it.copy(accentMode = mode) } },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            // Live Visualizer (tap cover on Now Playing to maximize/minimize!)
            SettingsSection("Visualizer") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live Cava Visualizer", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
                        Text("Shown when cover art is maximized (tap cover to expand)", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    }
                    Switch(
                        checked = app.visualizerEnabled,
                        onCheckedChange = { enabled -> actions.onUpdateAppearance { it.copy(visualizerEnabled = enabled) } },
                    )
                }
                val visReduced = LocalReducedMotion.current
                AnimatedVisibility(
                    visible = app.visualizerEnabled,
                    enter = fadeIn(MotionTokens.enterTween(reducedMotion = visReduced)) + expandVertically(),
                    exit = fadeOut(MotionTokens.exitTween(reducedMotion = visReduced)) + shrinkVertically(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CavaStyle.entries.chunked(2).forEach { rowItems ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                    rowItems.forEach { style ->
                                        GlassOptionPill(
                                            label = style.label,
                                            selected = app.cavaStyle == style,
                                            onClick = { actions.onUpdateAppearance { it.copy(cavaStyle = style) } },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                        SliderRow("Visualizer opacity", "${(app.cavaAlpha * 100).toInt()}%", app.cavaAlpha, 0.2f..1f) { v ->
                            actions.onUpdateAppearance { it.copy(cavaAlpha = v) }
                        }
                    }
                }
            }

            // Backdrop Tuning & Motion Accessibility
            SettingsSection("Backdrop Tuning & Motion") {
                SliderRow("Blur radius", "${app.blurDp.toInt()} dp", app.blurDp, 0f..80f) { v ->
                    actions.onUpdateAppearance { it.copy(blurDp = v) }
                }
                SliderRow("Readability scrim", "${(app.scrimAlpha * 100).toInt()}%", app.scrimAlpha, 0f..0.95f) { v ->
                    actions.onUpdateAppearance { it.copy(scrimAlpha = v) }
                }
                SliderRow("Texture intensity", "${(app.textureIntensity * 100).toInt()}%", app.textureIntensity, 0f..1f) { v ->
                    actions.onUpdateAppearance { it.copy(textureIntensity = v) }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Reduced Motion", style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                        Text("Replace slides and orb drift with subtle fades", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    }
                    Switch(
                        checked = app.reducedMotion,
                        onCheckedChange = { enabled -> actions.onUpdateAppearance { it.copy(reducedMotion = enabled) } },
                    )
                }
            }

            // Audio Output Device & Engine Playback Policy (ReplayGain lives in EQ & DSP)
            SettingsSection("Audio Device & Engine Policy") {
                val activeDeviceId = state.engineConfig["device"].orEmpty().ifBlank { "auto" }
                val activeDeviceName = state.devices.firstOrNull { it.id == activeDeviceId }?.name
                    ?: if (activeDeviceId == "auto") "System Default Audio" else activeDeviceId

                Box {
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = { deviceMenuOpen = true },
                        modifier = Modifier.fillMaxWidth().height(42.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        ) {
                            Text(activeDeviceName, style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Select device", tint = tokens.textMuted)
                        }
                    }
                    ThemedDropdownMenu(
                        expanded = deviceMenuOpen,
                        onDismissRequest = { deviceMenuOpen = false },
                        alignment = Alignment.TopStart,
                    ) {
                        state.devices.forEach { dev ->
                            ThemedDropdownItem(
                                text = "${dev.name}${if (dev.isDefault) " (Default)" else ""}",
                                selected = dev.id == activeDeviceId,
                                onClick = {
                                    deviceMenuOpen = false
                                    actions.onSelectDevice(dev.id)
                                },
                            )
                        }
                    }
                }

                if (state.devices.isNotEmpty()) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = if (state.daemonRunning) {
                            { actions.onTestDevice(activeDeviceId.takeIf { it != "auto" }) }
                        } else null,
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Text("Play 440 Hz Test Tone", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                    }
                }

                val shuffleMode = state.engineConfig["shuffleMode"] ?: "upcoming"
                Text("Shuffle Mode", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("upcoming" to "Upcoming", "all" to "All", "next_cycle" to "Next Cycle").forEach { (key, label) ->
                        GlassOptionPill(
                            label = label,
                            selected = shuffleMode.equals(key, ignoreCase = true),
                            onClick = { actions.onSetEngineConfig("shuffleMode", key) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val crossfadeMs = state.engineConfig["crossfadeMs"]?.toIntOrNull()?.coerceIn(0, 8000) ?: 0
                var localCrossfadeSec by remember(crossfadeMs) { mutableStateOf(crossfadeMs / 1000f) }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Track Crossfade", style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                        Text(
                            text = if (localCrossfadeSec < 0.1f) "Off (Gapless)" else "${(localCrossfadeSec * 10f).roundToInt() / 10f}s",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.accent,
                        )
                    }
                    Slider(
                        value = localCrossfadeSec,
                        onValueChange = { localCrossfadeSec = it },
                        onValueChangeFinished = {
                            actions.onSetEngineConfig("crossfadeMs", (localCrossfadeSec * 1000f).roundToInt().toString())
                        },
                        valueRange = 0f..8f,
                    )
                }

                val activation = state.engineConfig["queueActivationPolicy"] ?: "saved_position"
                Text("Queue Switch Resume", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("saved_position" to "Saved Position", "track_start" to "Track Start").forEach { (key, label) ->
                        GlassOptionPill(
                            label = label,
                            selected = activation.equals(key, ignoreCase = true),
                            onClick = { actions.onSetEngineConfig("queueActivationPolicy", key) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val shuffleCycle = state.engineConfig["shuffleCyclePolicy"] ?: "reshuffle"
                Text("Shuffle Cycle End", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("reshuffle" to "Reshuffle", "reuse" to "Keep Order").forEach { (key, label) ->
                        GlassOptionPill(
                            label = label,
                            selected = shuffleCycle.equals(key, ignoreCase = true),
                            onClick = { actions.onSetEngineConfig("shuffleCyclePolicy", key) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val playingPolicy = state.engineConfig["playingEntryPolicy"] ?: "finish_current"
                Text("On Removing Playing Track", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(
                        "finish_current" to "Finish",
                        "stop_and_advance" to "Advance",
                        "stop" to "Stop",
                    ).forEach { (key, label) ->
                        GlassOptionPill(
                            label = label,
                            selected = playingPolicy.equals(key, ignoreCase = true),
                            onClick = { actions.onSetEngineConfig("playingEntryPolicy", key) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val fadeInMs = state.engineConfig["fadeInMs"]?.toIntOrNull()?.coerceIn(0, 2000) ?: 0
                var localFadeIn by remember(fadeInMs) { mutableStateOf(fadeInMs.toFloat()) }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Fade In", style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                        Text(if (localFadeIn < 1f) "Off" else "${localFadeIn.roundToInt()} ms", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                    }
                    Slider(
                        value = localFadeIn,
                        onValueChange = { localFadeIn = it },
                        onValueChangeFinished = { actions.onSetEngineConfig("fadeInMs", localFadeIn.roundToInt().toString()) },
                        valueRange = 0f..2000f,
                    )
                }

                val fadeOutMs = state.engineConfig["fadeOutMs"]?.toIntOrNull()?.coerceIn(0, 2000) ?: 0
                var localFadeOut by remember(fadeOutMs) { mutableStateOf(fadeOutMs.toFloat()) }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Fade Out", style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                        Text(if (localFadeOut < 1f) "Off" else "${localFadeOut.roundToInt()} ms", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                    }
                    Slider(
                        value = localFadeOut,
                        onValueChange = { localFadeOut = it },
                        onValueChangeFinished = { actions.onSetEngineConfig("fadeOutMs", localFadeOut.roundToInt().toString()) },
                        valueRange = 0f..2000f,
                    )
                }

                val gapMs = state.engineConfig["interTrackGapMs"]?.toIntOrNull()?.coerceIn(0, 3000) ?: 0
                var localGap by remember(gapMs) { mutableStateOf(gapMs.toFloat()) }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Inter-Track Silence Gap", style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                        Text(if (localGap < 1f) "Gapless" else "${localGap.roundToInt()} ms", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                    }
                    Slider(
                        value = localGap,
                        onValueChange = { localGap = it },
                        onValueChangeFinished = { actions.onSetEngineConfig("interTrackGapMs", localGap.roundToInt().toString()) },
                        valueRange = 0f..3000f,
                    )
                }

                val clearStops = state.engineConfig["clearStopsPlayback"]?.equals("true", ignoreCase = true) ?: true
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Clear Queue Stops Playback", style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
                        Text("Stop audio immediately when clearing active queue", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    }
                    Switch(
                        checked = clearStops,
                        onCheckedChange = { checked -> actions.onSetEngineConfig("clearStopsPlayback", checked.toString()) },
                    )
                }

                Text("Configuration Backup", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = actions::onExportConfig,
                        modifier = Modifier.weight(1f).height(36.dp),
                    ) {
                        Text("Export", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                    }
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = actions::onImportConfig,
                        modifier = Modifier.weight(1f).height(36.dp),
                    ) {
                        Text("Import", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                    }
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = tokens.accent,
                        onClick = { showResetConfigConfirm = true },
                        modifier = Modifier.weight(1f).height(36.dp),
                    ) {
                        Text("Reset", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                    }
                }
            }

            // Engine Status & About
            SettingsSection("Engine & Build") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (state.daemonRunning) tokens.accent else tokens.textMuted),
                    )
                    Text(
                        text = if (state.daemonRunning) "Audio engine active · Auto-managed" else "Starting audio engine...",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.daemonRunning) tokens.textPrimary else tokens.textMuted,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("kanariv v3.0.0 · Engine C++23", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                        Text("Frontend: Kotlin + Compose Multiplatform", style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
                    }
                    TextButton(onClick = {
                        showBuildInfo = !showBuildInfo
                        if (showBuildInfo && state.buildInfoText.isBlank()) actions.onLoadBuildInfo()
                    }) {
                        Text(if (showBuildInfo) "Hide" else "Build Info")
                    }
                }
                val buildReduced = LocalReducedMotion.current
                AnimatedVisibility(
                    visible = showBuildInfo && state.buildInfoText.isNotBlank(),
                    enter = fadeIn(MotionTokens.enterTween(reducedMotion = buildReduced)) + expandVertically(),
                    exit = fadeOut(MotionTokens.exitTween(reducedMotion = buildReduced)) + shrinkVertically(),
                ) {
                    Text(
                        text = state.buildInfoText,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                    )
                }
            }
        }

        // Truly Floating Top Header Dock
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(horizontal = 8.dp),
            ) {
                GlassIconPill(modifier = Modifier.size(38.dp)) {
                    IconButton(onClick = actions::onBack) {
                        Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Appearance & Settings",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                GlassIconPill(modifier = Modifier.size(38.dp)) {
                    IconButton(onClick = actions::onOpenMenu) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.pillShape,
        prominentTint = if (selected) tokens.accent else null,
        onClick = onClick,
        modifier = modifier.height(38.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) tokens.accent else tokens.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.textMuted,
            )
            content()
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = tokens.textPrimary)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = tokens.accent)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
