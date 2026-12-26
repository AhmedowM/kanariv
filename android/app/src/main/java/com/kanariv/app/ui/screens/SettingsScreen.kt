package com.kanariv.app.ui.screens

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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kanariv.app.ui.components.GlassSurface
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.state.KanarivUiState
import com.kanariv.app.ui.state.PreviewFixtures
import com.kanariv.app.ui.theme.AccentMode
import com.kanariv.app.ui.theme.AppearanceSettings
import com.kanariv.app.ui.theme.BackdropMode
import com.kanariv.app.ui.theme.CavaStyle
import com.kanariv.app.ui.theme.ColorMode
import com.kanariv.app.ui.theme.CoverLayoutMode
import com.kanariv.app.ui.theme.KanarivTheme
import com.kanariv.app.ui.theme.LocalKanarivTokens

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
}

/**
 * Appearance & engine settings screen exposing all 4 ColorModes, all 5 BackdropModes,
 * AccentModes, blur/scrim/texture sliders, custom image picker, and daemon controls.
 */
@Composable
fun SettingsScreen(
    state: KanarivUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val app = state.appearance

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

            // Backdrop Sliders
            SettingsSection("Backdrop Tuning") {
                SliderRow("Blur radius", "${app.blurDp.toInt()} dp", app.blurDp, 0f..80f) { v ->
                    actions.onUpdateAppearance { it.copy(blurDp = v) }
                }
                SliderRow("Readability scrim", "${(app.scrimAlpha * 100).toInt()}%", app.scrimAlpha, 0f..0.95f) { v ->
                    actions.onUpdateAppearance { it.copy(scrimAlpha = v) }
                }
                SliderRow("Texture intensity", "${(app.textureIntensity * 100).toInt()}%", app.textureIntensity, 0f..1f) { v ->
                    actions.onUpdateAppearance { it.copy(textureIntensity = v) }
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

            // About
            SettingsSection("About / Build") {
                Text("kanariv v3.0.0 · Engine C++23", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                Text("Frontend: Kotlin + Jetpack Compose + Material 3", style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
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

private val NoOpSettingsActions = object : SettingsActions {
    override fun onBack() = Unit
    override fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) = Unit
    override fun onPickCustomBackdropImage() = Unit
    override fun onStartDaemon() = Unit
    override fun onStopDaemon() = Unit
    override fun onImportAudio() = Unit
}

@Preview(name = "Settings - Dark", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SettingsScreenPreview() {
    KanarivTheme {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            SettingsScreen(PreviewFixtures.sampleState, NoOpSettingsActions)
        }
    }
}
