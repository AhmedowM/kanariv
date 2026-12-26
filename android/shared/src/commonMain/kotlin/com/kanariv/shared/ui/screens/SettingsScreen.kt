package com.kanariv.shared.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.LocalKanarivTokens

/**
 * Callbacks emitted by [SettingsScreen].
 */
interface SettingsActions {
    fun onBack()
    fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings)
    fun onPickCustomBackdropImage()
    fun onStartDaemon()
    fun onStopDaemon()
    fun onImportAudio()
    fun onSelectDevice(deviceId: String)
    fun onTestDevice(deviceId: String?)
    fun onSetEngineConfig(key: String, value: String)
    fun onLoadBuildInfo()
}

/**
 * Appearance & engine settings screen exposing all 4 ColorModes, all 5 BackdropModes,
 * AccentModes, blur/scrim/texture sliders, reduced motion, Audio Device selection & tone test,
 * Engine config (`ReplayGain`, `queueActivationPolicy`, `shuffleMode`), and Build Info.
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        GlassSurface(shape = RoundedCornerShape(0.dp), isDock = true) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 8.dp),
            ) {
                IconButton(onClick = actions::onBack) {
                    Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back", tint = tokens.textPrimary)
                }
                Text("Appearance & Settings", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
            }
        }
        HorizontalDivider(color = tokens.pillBorder)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Color Mode
            SettingsSection("Color Mode") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ColorMode.entries.forEach { mode ->
                        val selected = app.colorMode == mode
                        Surface(
                            onClick = { actions.onUpdateAppearance { it.copy(colorMode = mode) } },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tokens.accent else tokens.pillBackground,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) tokens.onAccent else tokens.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 10.dp),
                            )
                        }
                    }
                }
            }

            // 5 Backdrop Modes
            SettingsSection("Backdrop Mode") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BackdropMode.entries.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { mode ->
                                val selected = app.backdropMode == mode
                                Surface(
                                    onClick = { actions.onUpdateAppearance { it.copy(backdropMode = mode) } },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) tokens.accent else tokens.pillBackground,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) tokens.onAccent else tokens.textPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 10.dp),
                                    )
                                }
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }

                if (app.backdropMode == BackdropMode.CUSTOM_IMAGE) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = actions::onPickCustomBackdropImage, modifier = Modifier.fillMaxWidth()) {
                        Text(if (app.customImageUri != null) "Change custom image" else "Choose custom image")
                    }
                }
            }

            // Cover Layout & Cava Visualizer
            SettingsSection("Now Playing Cover & Visualizer") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    CoverLayoutMode.entries.forEach { mode ->
                        val selected = app.coverLayoutMode == mode
                        Surface(
                            onClick = { actions.onUpdateAppearance { it.copy(coverLayoutMode = mode) } },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tokens.accent else tokens.pillBackground,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) tokens.onAccent else tokens.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 10.dp),
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CavaStyle.entries.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { style ->
                                val selected = app.cavaStyle == style
                                Surface(
                                    onClick = { actions.onUpdateAppearance { it.copy(cavaStyle = style) } },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) tokens.accent else tokens.pillBackground,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = style.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) tokens.onAccent else tokens.textPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                SliderRow("Cava opacity", "${(app.cavaAlpha * 100).toInt()}%", app.cavaAlpha, 0.2f..1f) { v ->
                    actions.onUpdateAppearance { it.copy(cavaAlpha = v) }
                }
            }

            // Accent Mode
            SettingsSection("Accent Color") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    AccentMode.entries.forEach { mode ->
                        val selected = app.accentMode == mode
                        Surface(
                            onClick = { actions.onUpdateAppearance { it.copy(accentMode = mode) } },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tokens.accent else tokens.pillBackground,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) tokens.onAccent else tokens.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 10.dp),
                            )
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

            // Audio Output Device & Engine Playback Config
            SettingsSection("Audio Device & Engine Policy") {
                val activeDeviceId = state.engineConfig["device"].orEmpty().ifBlank { "auto" }
                val activeDeviceName = state.devices.firstOrNull { it.id == activeDeviceId }?.name
                    ?: if (activeDeviceId == "auto") "System Default Audio" else activeDeviceId

                Box {
                    GlassSurface(
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp).clickable { deviceMenuOpen = true },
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
                    DropdownMenu(expanded = deviceMenuOpen, onDismissRequest = { deviceMenuOpen = false }) {
                        state.devices.forEach { dev ->
                            DropdownMenuItem(
                                text = { Text("${dev.name}${if (dev.isDefault) " (Default)" else ""}") },
                                onClick = {
                                    deviceMenuOpen = false
                                    actions.onSelectDevice(dev.id)
                                },
                            )
                        }
                    }
                }

                if (state.devices.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { actions.onTestDevice(activeDeviceId.takeIf { it != "auto" }) },
                        enabled = state.daemonRunning,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Play 440 Hz Test Tone")
                    }
                }

                val rgMode = state.engineConfig["replayGain"] ?: "off"
                Text("ReplayGain Mode", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("off" to "Off", "track" to "Track", "album" to "Album").forEach { (key, label) ->
                        val selected = rgMode.equals(key, ignoreCase = true)
                        Surface(
                            onClick = { actions.onSetEngineConfig("replayGain", key) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tokens.accent else tokens.pillBackground,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = if (selected) tokens.onAccent else tokens.textPrimary, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }
                }

                val shuffleMode = state.engineConfig["shuffleMode"] ?: "upcoming"
                Text("Shuffle Mode", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("upcoming" to "Upcoming", "all" to "All", "next_cycle" to "Next Cycle").forEach { (key, label) ->
                        val selected = shuffleMode.equals(key, ignoreCase = true)
                        Surface(
                            onClick = { actions.onSetEngineConfig("shuffleMode", key) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tokens.accent else tokens.pillBackground,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = if (selected) tokens.onAccent else tokens.textPrimary, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }
                }

                val activation = state.engineConfig["queueActivationPolicy"] ?: "saved_position"
                Text("Queue Switch Resume", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("saved_position" to "Saved Position", "track_start" to "Track Start").forEach { (key, label) ->
                        val selected = activation.equals(key, ignoreCase = true)
                        Surface(
                            onClick = { actions.onSetEngineConfig("queueActivationPolicy", key) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tokens.accent else tokens.pillBackground,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = if (selected) tokens.onAccent else tokens.textPrimary, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }
                }
            }

            // Engine & Library controls
            SettingsSection("Engine & Audio") {
                Text(
                    text = if (state.daemonRunning) "Daemon: running" else "Daemon: stopped",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.daemonRunning) tokens.accent else tokens.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = if (state.daemonRunning) actions::onStopDaemon else actions::onStartDaemon,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (state.daemonRunning) "Stop Daemon" else "Start Daemon")
                    }
                    OutlinedButton(
                        onClick = actions::onImportAudio,
                        enabled = state.daemonRunning,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Import Audio")
                    }
                }
            }

            // About / Build Info
            SettingsSection("About / Build") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("kanariv v3.0.0 · Engine C++23", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                        Text("Frontend: Kotlin + Compose Multiplatform + Material 3", style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
                    }
                    TextButton(onClick = {
                        showBuildInfo = !showBuildInfo
                        if (showBuildInfo && state.buildInfoText.isBlank()) actions.onLoadBuildInfo()
                    }) {
                        Text(if (showBuildInfo) "Hide" else "Build Info")
                    }
                }
                if (showBuildInfo && state.buildInfoText.isNotBlank()) {
                    Text(
                        text = state.buildInfoText,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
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
