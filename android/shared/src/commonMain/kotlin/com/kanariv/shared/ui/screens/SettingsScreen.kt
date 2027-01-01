package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivBrandLockup
import com.kanariv.shared.ui.components.KanarivSliderRow
import com.kanariv.shared.ui.components.KanarivSwitch
import com.kanariv.shared.ui.components.ThemedDialog
import com.kanariv.shared.ui.components.ThemedDropdownItem
import com.kanariv.shared.ui.components.ThemedDropdownMenu
import com.kanariv.shared.ui.state.KanarivUiState
import com.kanariv.shared.ui.state.SettingsCategory
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverTransitionStyle
import com.kanariv.shared.ui.theme.FallbackCoverStyle
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MenuTransitionStyle
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
import com.kanariv.shared.ui.theme.NavigationTransitionStyle
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.ShapeStyle
import com.kanariv.shared.ui.theme.MAX_VISUALIZER_LAYERS
import com.kanariv.shared.ui.theme.TrackTransitionStyle
import com.kanariv.shared.ui.theme.VisualizerBackend
import com.kanariv.shared.ui.theme.VisualizerLayer
import com.kanariv.shared.ui.theme.VisualizerReactivity
import com.kanariv.shared.ui.theme.defaultVisualizerLayers
import com.kanariv.shared.ui.theme.isHorizonStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToInt

private val GLASS_STYLE_ROWS = GlassStyle.entries.chunked(2)
private val BACKDROP_MODE_ROWS = BackdropMode.entries.chunked(2)
private val ABSTRACT_3D_SHAPE_ROWS = Abstract3DShape.entries.chunked(2)
private val ACCENT_MODE_ROWS = AccentMode.entries.chunked(2)
private val FALLBACK_COVER_ROWS = FallbackCoverStyle.entries.chunked(2)
private val CAVA_STYLE_ROWS = CavaStyle.entries.chunked(2)
private val SECONDARY_VIS_ROWS = SecondaryVisualizerStyle.entries.chunked(2)
private val NAV_TRANSITION_ROWS = NavigationTransitionStyle.entries.chunked(2)
private val MENU_TRANSITION_ROWS = MenuTransitionStyle.entries.chunked(2)
private val TRACK_TRANSITION_ROWS = TrackTransitionStyle.entries.chunked(2)
private val NON_VOLUME_GESTURES = CoverGestureAction.entries.filterNot { it == CoverGestureAction.SYSTEM_VOLUME }
private val VERTICAL_GESTURES = listOf(
    CoverGestureAction.SYSTEM_VOLUME,
    CoverGestureAction.TOGGLE_FULL_BLEED,
    CoverGestureAction.TOGGLE_LYRICS,
    CoverGestureAction.OPEN_INFO,
    CoverGestureAction.NONE,
)

/**
 * Callbacks emitted by [SettingsScreen].
 */
interface SettingsActions {
    fun onBack()
    fun onOpenMenu() {}
    fun onSelectCategory(category: SettingsCategory?) {}
    fun onUpdateAppearance(transform: (AppearanceSettings) -> AppearanceSettings)
    fun onPickCustomBackdropImage()
    fun onStartDaemon()
    fun onStopDaemon()
    fun onImportAudio()
    fun onSelectDevice(deviceId: String)
    fun onTestDevice(deviceId: String?)
    fun onSetEngineConfig(key: String, value: String)
    fun onSetEngineVolume(levelPct: Float) {}
    fun onExportConfig() {}
    fun onImportConfig() {}
    fun onResetEngineConfig() {}
    fun onExportLibrary() {}
    fun onImportLibrary() {}
    fun onSetMinTrackDurationSec(sec: Int) {}
    fun onSetAutoResumeMinDurationSec(sec: Int) {}
    fun onScanDuplicates() {}
    fun onLoadBuildInfo()
}

private val buildInfoParser = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * Grouped Settings screen with a clean top-level section hub (Appearance & Visuals,
 * Playback & Engine, Cover Gestures, Library & Backup, and a rich human-readable
 * Build Info card) plus animated drill-down into each section.
 */
@Composable
fun SettingsScreen(
    state: KanarivUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val activeCategory = state.activeSettingsCategory
    var showResetConfigConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(state.daemonRunning, state.buildInfoText) {
        if (state.daemonRunning && state.buildInfoText.isBlank()) {
            actions.onLoadBuildInfo()
        }
    }

    if (showResetConfigConfirm) {
        com.kanariv.shared.ui.components.ResetEngineConfigDialog(
            onDismiss = { showResetConfigConfirm = false },
            onConfirm = actions::onResetEngineConfig,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        AnimatedContent(
            targetState = activeCategory,
            transitionSpec = {
                when (motionMode) {
                    MotionMode.OFF -> EnterTransition.None togetherWith ExitTransition.None
                    MotionMode.REDUCED ->
                        MotionTokens.cheapFadeEnter(motionMode) togetherWith MotionTokens.cheapFadeExit(motionMode)

                    MotionMode.FULL -> if (targetState != null) {
                        (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { it / 3 } +
                            fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS))) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween(MotionTokens.BASE_MS)) { -it / 4 } +
                                fadeOut(MotionTokens.exitTween(MotionTokens.BASE_MS)))
                    } else {
                        (slideInHorizontally(MotionTokens.enterTween(MotionTokens.PAGE_MS)) { -it / 3 } +
                            fadeIn(MotionTokens.enterTween(MotionTokens.PAGE_MS))) togetherWith
                            (slideOutHorizontally(MotionTokens.exitTween(MotionTokens.BASE_MS)) { it / 4 } +
                                fadeOut(MotionTokens.exitTween(MotionTokens.BASE_MS)))
                    }
                }
            },
            label = "settingsCategoryTransition",
        ) { category ->
            when (category) {
                null -> SettingsHubContent(
                    state = state,
                    onSelectCategory = { actions.onSelectCategory(it) },
                    onRefreshBuildInfo = actions::onLoadBuildInfo,
                )

                SettingsCategory.APPEARANCE -> AppearanceSectionContent(
                    state = state,
                    actions = actions,
                )

                SettingsCategory.VISUALIZERS -> VisualizersSectionContent(
                    state = state,
                    actions = actions,
                )

                SettingsCategory.PLAYBACK -> PlaybackSectionContent(
                    state = state,
                    actions = actions,
                )

                SettingsCategory.GESTURES -> CoverGesturesSectionContent(
                    state = state,
                    actions = actions,
                )

                SettingsCategory.BACKUP -> BackupSectionContent(
                    actions = actions,
                    onRequestResetConfig = { showResetConfigConfirm = true },
                )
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
                        Icon(
                            Icons.Rounded.ArrowBackIosNew,
                            contentDescription = "Back",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = activeCategory?.title ?: "Settings",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                GlassIconPill(modifier = Modifier.size(38.dp)) {
                    IconButton(onClick = actions::onOpenMenu) {
                        Icon(
                            Icons.Rounded.Menu,
                            contentDescription = "Menu",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsHubContent(
    state: KanarivUiState,
    onSelectCategory: (SettingsCategory) -> Unit,
    onRefreshBuildInfo: () -> Unit,
) {
    val app = state.appearance
    val gaplessMs = state.engineConfig["gaplessMs"]?.toIntOrNull() ?: 300
    val crossfadeMs = state.engineConfig["crossfadeMs"]?.toIntOrNull() ?: 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, top = 78.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SettingsCategoryTile(
            icon = Icons.Rounded.Palette,
            title = SettingsCategory.APPEARANCE.title,
            subtitle = "${app.colorMode.label} · ${app.glassStyle.label} · ${app.backdropMode.label}",
            onClick = { onSelectCategory(SettingsCategory.APPEARANCE) },
        )

        val activeLayers = app.visualizerLayers.filter { it.enabled }
        SettingsCategoryTile(
            icon = Icons.Rounded.GraphicEq,
            title = SettingsCategory.VISUALIZERS.title,
            subtitle = if (!app.visualizerEnabled) {
                "Disabled · ${app.visualizerLayers.size}/$MAX_VISUALIZER_LAYERS layers configured"
            } else if (activeLayers.isEmpty()) {
                "No active layers · Tap to add"
            } else {
                "${activeLayers.size}/$MAX_VISUALIZER_LAYERS active · " +
                    activeLayers.joinToString(", ") { it.style.label }
            },
            onClick = { onSelectCategory(SettingsCategory.VISUALIZERS) },
        )

        SettingsCategoryTile(
            icon = Icons.Rounded.Tune,
            title = SettingsCategory.PLAYBACK.title,
            subtitle = "Engine Vol ${state.volumePct.roundToInt()}% · " +
                if (crossfadeMs > 0) "Crossfade ${crossfadeMs / 1000f}s" else "Gapless ${gaplessMs}ms",
            onClick = { onSelectCategory(SettingsCategory.PLAYBACK) },
        )

        SettingsCategoryTile(
            icon = Icons.Rounded.TouchApp,
            title = SettingsCategory.GESTURES.title,
            subtitle = if (app.coverGesturesEnabled) {
                "Enabled · ${app.gestureSwipeLeft.label} / ${app.gestureSwipeRight.label} / ${app.gestureSwipeVertical.label}"
            } else {
                "Disabled · Tap to configure cover gestures"
            },
            onClick = { onSelectCategory(SettingsCategory.GESTURES) },
        )

        SettingsCategoryTile(
            icon = Icons.Rounded.Backup,
            title = SettingsCategory.BACKUP.title,
            subtitle = "Back up or restore your library and settings",
            onClick = { onSelectCategory(SettingsCategory.BACKUP) },
        )

        Spacer(Modifier.height(2.dp))

        BuildInfoCard(
            daemonRunning = state.daemonRunning,
            rawBuildInfoJson = state.buildInfoText,
            onRefresh = onRefreshBuildInfo,
        )
    }
}

@Composable
private fun SettingsCategoryTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    GlassSurface(
        shape = tokens.cardShape,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
        ) {
            GlassSurface(
                shape = tokens.buttonShape,
                prominentTint = tokens.accent,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(21.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = tokens.textMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun BuildInfoCard(
    daemonRunning: Boolean,
    rawBuildInfoJson: String,
    onRefresh: () -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    val parsed = remember(rawBuildInfoJson) { parseBuildInfo(rawBuildInfoJson) }
    val cppStd = parsed["std"]?.takeIf(String::isNotBlank) ?: "C++23"
    val shortCompiler = remember(parsed["compiler"]) { formatShortCompiler(parsed["compiler"].orEmpty()) }
    val buildCapsules = remember(parsed, shortCompiler, cppStd) {
        buildList {
            add("Frontend" to "Compose MP")
            add("Standard" to cppStd)
            if (shortCompiler.isNotBlank()) add("Compiler" to shortCompiler)
            parsed["runtime"]?.takeIf(String::isNotBlank)?.let { add("Runtime" to it) }
            val platform = listOfNotNull(
                parsed["os"]?.takeIf(String::isNotBlank),
                parsed["arch"]?.takeIf(String::isNotBlank),
            ).joinToString(" · ")
            if (platform.isNotBlank()) add("Platform" to platform)
            val buildDesc = listOfNotNull(
                parsed["build"]?.takeIf(String::isNotBlank),
                parsed["linkage"]?.takeIf(String::isNotBlank),
            ).joinToString(" · ")
            if (buildDesc.isNotBlank()) add("Build" to buildDesc)
            parsed["commit"]?.takeIf(String::isNotBlank)?.let { add("Commit" to it.take(8)) }
        }
    }
    val libCapsules = remember(parsed) { parseBundledComponents(parsed) }

    GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    KanarivBrandLockup(
                        markSize = 28.dp,
                        wordmarkHeight = 20.dp,
                        accentTint = tokens.accent,
                        textTint = tokens.textPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (daemonRunning) tokens.accent else tokens.textMuted),
                        )
                        Text(
                            text = "${parsed["version"]?.ifBlank { "v3.1.0" } ?: "v3.1.0"} · " +
                                if (daemonRunning) "Audio engine running" else "Starting audio engine...",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (daemonRunning) tokens.accent else tokens.textMuted,
                        )
                    }
                    Text(
                        text = "Offline Hi-Res Audio Player · MIT License",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                    )
                }
                GlassIconPill(modifier = Modifier.size(34.dp)) {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh build info",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = tokens.pillBorder)

            CapsuleInfoGrid(items = buildCapsules, accentHighlight = false)

            if (libCapsules.isNotEmpty()) {
                HorizontalDivider(color = tokens.pillBorder)
                Text(
                    text = "Bundled Components",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textMuted,
                )
                CapsuleInfoGrid(items = libCapsules, accentHighlight = true)
            }
        }
    }
}

@Composable
private fun CapsuleInfoGrid(
    items: List<Pair<String, String>>,
    accentHighlight: Boolean,
) {
    val tokens = LocalKanarivTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        items.chunked(2).forEach { rowItems ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                rowItems.forEach { (name, version) ->
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = if (accentHighlight) tokens.accent else null,
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp),
                        ) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (version.isNotBlank()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = version,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal),
                                    color = if (accentHighlight) tokens.accent else tokens.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.End,
                                )
                            }
                        }
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private fun formatShortCompiler(raw: String): String {
    if (raw.isBlank()) return ""
    // Strip verbose "(https://android.googlesource.com/...)" suffix while preserving Clang & NDK info
    val beforeParen = raw.substringBefore('(').trim()
    val hasAndroidNdk = raw.contains("android", ignoreCase = true) || raw.contains("ndk", ignoreCase = true)
    val ndkMatch = Regex("""r\d+[a-z]?""", RegexOption.IGNORE_CASE).find(raw)?.value
    return when {
        beforeParen.isNotBlank() && ndkMatch != null && hasAndroidNdk -> "$beforeParen · NDK $ndkMatch"
        beforeParen.isNotBlank() && hasAndroidNdk -> "$beforeParen · NDK"
        beforeParen.isNotBlank() -> beforeParen
        else -> raw.take(24)
    }
}

private fun parseBundledComponents(parsed: Map<String, String>): List<Pair<String, String>> {
    val rawLibs = parsed["libs"].orEmpty()
    if (rawLibs.isBlank()) {
        return buildList {
            if (parsed["dsp"] == "true") add("DSP" to "enabled")
            if (parsed["cava"] == "true") add("Cava" to "enabled")
        }
    }
    return rawLibs.split(',', ';')
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .map { entry ->
            val parts = entry.split(Regex("\\s+"), limit = 2)
            val rawName = parts[0]
            val displayName = when (rawName.lowercase()) {
                "cava" -> "Cava"
                "ffmpeg" -> "FFmpeg"
                "sqlite" -> "SQLite"
                "blake3" -> "BLAKE3"
                "taglib" -> "TagLib"
                "kissfft" -> "KissFFT"
                else -> rawName
            }
            val rawVer = parts.getOrNull(1)?.trim().orEmpty()
            val displayVer = when {
                rawVer.isBlank() -> "bundled"
                rawName.equals("ffmpeg", ignoreCase = true) && rawVer.all(Char::isDigit) -> "libav $rawVer"
                else -> rawVer
            }
            displayName to displayVer
        }
}

private fun parseBuildInfo(rawJson: String): Map<String, String> {
    if (rawJson.isBlank()) return emptyMap()
    return runCatching {
        val obj = buildInfoParser.parseToJsonElement(rawJson).jsonObject
        obj.entries.associate { (k, v) ->
            k to ((v as? JsonPrimitive)?.contentOrNull ?: v.toString())
        }
    }.getOrDefault(emptyMap())
}

@Composable
internal fun AppearanceSectionContent(
    state: KanarivUiState,
    actions: SettingsActions,
    inFloatingDock: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    val app = state.appearance
    val motionMode = LocalMotionMode.current
    val sectionEnter = if (motionMode == MotionMode.FULL) {
        fadeIn(MotionTokens.enterTween()) + expandVertically()
    } else {
        MotionTokens.cheapFadeEnter(motionMode)
    }
    val sectionExit = if (motionMode == MotionMode.FULL) {
        fadeOut(MotionTokens.exitTween()) + shrinkVertically()
    } else {
        MotionTokens.cheapFadeExit(motionMode)
    }

    LazyColumn(
        modifier = if (inFloatingDock) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = if (inFloatingDock) 0.dp else 14.dp,
            end = if (inFloatingDock) 0.dp else 14.dp,
            top = if (inFloatingDock) 4.dp else 78.dp,
            bottom = if (inFloatingDock) 8.dp else 28.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "app_color") {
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
        }

        item(key = "app_surface") {
            SettingsSection("Surface Theme & Geometry") {
            Text("Surface Material", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GLASS_STYLE_ROWS.forEach { rowItems ->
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
        }

        item(key = "app_backdrop") {
            SettingsSection("Backdrop Mode") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BACKDROP_MODE_ROWS.forEach { rowItems ->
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
            AnimatedVisibility(
                visible = app.backdropMode == BackdropMode.ABSTRACT_3D_BLUR,
                enter = sectionEnter,
                exit = sectionExit,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = tokens.pillBorder)
                    Text("3D Studio Scene", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ABSTRACT_3D_SHAPE_ROWS.forEach { rowItems ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                rowItems.forEach { shape ->
                                    GlassOptionPill(
                                        label = shape.label,
                                        selected = app.abstract3DShape == shape,
                                        onClick = { actions.onUpdateAppearance { it.copy(abstract3DShape = shape) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    Text("Motion & Audio Reactivity", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Abstract3DMotion.entries.forEach { m ->
                            GlassOptionPill(
                                label = m.label,
                                selected = app.abstract3DMotion == m,
                                onClick = { actions.onUpdateAppearance { it.copy(abstract3DMotion = m) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = app.backdropMode == BackdropMode.CUSTOM_IMAGE,
                enter = sectionEnter,
                exit = sectionExit,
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
        }

        item(key = "app_accent") {
            SettingsSection("Accent Color") {
            Text(
                text = if (app.accentMode == AccentMode.ADAPTIVE_COVER) {
                    "Matches colors from the current album cover"
                } else {
                    "Uses one consistent accent across all tracks"
                },
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textMuted,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ACCENT_MODE_ROWS.forEach { rowItems ->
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
        }

        item(key = "app_cover_behavior") {
            SettingsSection("Cover Art & Behavior") {
                Text(
                    text = "Built-in cover style when a track has no album art",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FALLBACK_COVER_ROWS.forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { style ->
                                GlassOptionPill(
                                    label = style.label,
                                    selected = app.fallbackCoverStyle == style,
                                    onClick = { actions.onUpdateAppearance { it.copy(fallbackCoverStyle = style) } },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                HorizontalDivider(color = tokens.pillBorder)
                SwitchRow(
                    title = "Auto-Minimize Cover When Paused",
                    subtitle = "Return to card view when paused or stopped",
                    checked = app.autoMinimizeOnPause,
                    onCheckedChange = { v -> actions.onUpdateAppearance { it.copy(autoMinimizeOnPause = v) } },
                )
            }
        }

        item(key = "app_animations") {
            SettingsSection("Animations & Transitions") {
            Text("Motion Level", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                MotionMode.entries.forEach { mode ->
                    GlassOptionPill(
                        label = mode.label,
                        selected = app.motionMode == mode,
                        onClick = { actions.onUpdateAppearance { it.copy(motionMode = mode) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text(
                text = app.motionMode.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textMuted,
            )

            AnimatedVisibility(
                visible = app.motionMode == MotionMode.FULL,
                enter = sectionEnter,
                exit = sectionExit,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(color = tokens.pillBorder)

                    Text("Screen Navigation (Now Playing ↔ Queue / Library)", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NAV_TRANSITION_ROWS.forEach { rowItems ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                rowItems.forEach { style ->
                                    GlassOptionPill(
                                        label = style.label,
                                        selected = app.navTransitionStyle == style,
                                        onClick = { actions.onUpdateAppearance { it.copy(navTransitionStyle = style) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    SliderRow(
                        label = "Transition dim",
                        valueText = "${(app.navOpticalVeilAlpha * 100).roundToInt()}%",
                        value = app.navOpticalVeilAlpha,
                        range = 0f..1f,
                        step = 0.05f,
                        defaultValue = 0.55f,
                    ) { v ->
                        actions.onUpdateAppearance { it.copy(navOpticalVeilAlpha = v) }
                    }

                    HorizontalDivider(color = tokens.pillBorder)

                    Text("Menus, Sheets & Dialogs (Open + Close)", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MENU_TRANSITION_ROWS.forEach { rowItems ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                rowItems.forEach { style ->
                                    GlassOptionPill(
                                        label = style.label,
                                        selected = app.menuTransitionStyle == style,
                                        onClick = { actions.onUpdateAppearance { it.copy(menuTransitionStyle = style) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = tokens.pillBorder)

                    Text("Cover Maximize ↔ Minimize", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        CoverTransitionStyle.entries.forEach { style ->
                            GlassOptionPill(
                                label = style.label,
                                selected = app.coverTransitionStyle == style,
                                onClick = { actions.onUpdateAppearance { it.copy(coverTransitionStyle = style) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    HorizontalDivider(color = tokens.pillBorder)

                    Text("Track Change Transition", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TRACK_TRANSITION_ROWS.forEach { rowItems ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                rowItems.forEach { style ->
                                    GlassOptionPill(
                                        label = style.label,
                                        selected = app.trackTransitionStyle == style,
                                        onClick = { actions.onUpdateAppearance { it.copy(trackTransitionStyle = style) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        item(key = "app_tuning") {
            SettingsSection("Backdrop Tuning") {
                SliderRow("Blur radius", "${app.blurDp.roundToInt()} dp", app.blurDp, 0f..80f, step = 2f, defaultValue = 44f) { v ->
                    actions.onUpdateAppearance { it.copy(blurDp = v) }
                }
                SliderRow("Readability scrim", "${(app.scrimAlpha * 100).roundToInt()}%", app.scrimAlpha, 0f..0.95f, step = 0.05f, defaultValue = 0.62f) { v ->
                    actions.onUpdateAppearance { it.copy(scrimAlpha = v) }
                }
                SliderRow("Texture intensity", "${(app.textureIntensity * 100).roundToInt()}%", app.textureIntensity, 0f..1f, step = 0.05f, defaultValue = 0.55f) { v ->
                    actions.onUpdateAppearance { it.copy(textureIntensity = v) }
                }
            }
        }
    }
}

@Composable
internal fun VisualizersSectionContent(
    state: KanarivUiState,
    actions: SettingsActions,
    inFloatingDock: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val sectionEnter = if (motionMode == MotionMode.FULL) {
        fadeIn(MotionTokens.enterTween()) + expandVertically()
    } else {
        MotionTokens.cheapFadeEnter(motionMode)
    }
    val sectionExit = if (motionMode == MotionMode.FULL) {
        fadeOut(MotionTokens.exitTween()) + shrinkVertically()
    } else {
        MotionTokens.cheapFadeExit(motionMode)
    }
    val app = state.appearance
    val layers = app.visualizerLayers
    var expandedLayerId by remember { mutableStateOf<String?>(layers.firstOrNull()?.id) }

    fun updateLayer(id: String, transform: (VisualizerLayer) -> VisualizerLayer) {
        actions.onUpdateAppearance { cur ->
            cur.copy(visualizerLayers = cur.visualizerLayers.map { if (it.id == id) transform(it) else it })
        }
    }

    fun moveLayer(index: Int, delta: Int) {
        actions.onUpdateAppearance { cur ->
            val target = index + delta
            if (target !in cur.visualizerLayers.indices) return@onUpdateAppearance cur
            val mutable = cur.visualizerLayers.toMutableList()
            val item = mutable.removeAt(index)
            mutable.add(target, item)
            cur.copy(visualizerLayers = mutable)
        }
    }

    fun removeLayer(id: String) {
        actions.onUpdateAppearance { cur ->
            cur.copy(visualizerLayers = cur.visualizerLayers.filterNot { it.id == id })
        }
        if (expandedLayerId == id) expandedLayerId = null
    }

    fun addLayer() {
        val nextStyle = CavaStyle.entries.firstOrNull { st -> layers.none { it.style == st } }
            ?: CavaStyle.RADIAL_RING
        val newId = "layer_${layers.size + 1}_${(layers.maxOfOrNull { it.id.hashCode() } ?: 0) + 1}"
        val added = VisualizerLayer(
            id = newId,
            enabled = true,
            style = nextStyle,
            backend = if (nextStyle.isHorizonStyle) VisualizerBackend.CAVA else VisualizerBackend.SMART_FFT,
            reactivity = VisualizerReactivity.BALANCED,
            alpha = 0.85f,
            mirrored = nextStyle.isHorizonStyle,
            showPeakCaps = nextStyle == CavaStyle.BARS || nextStyle == CavaStyle.LED_BARS,
        )
        actions.onUpdateAppearance { cur ->
            if (cur.visualizerLayers.size >= MAX_VISUALIZER_LAYERS) cur
            else cur.copy(visualizerLayers = cur.visualizerLayers + added)
        }
        expandedLayerId = newId
    }

    LazyColumn(
        modifier = if (inFloatingDock) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
        contentPadding = if (inFloatingDock) {
            PaddingValues(horizontal = 4.dp, vertical = 4.dp)
        } else {
            PaddingValues(start = 14.dp, end = 14.dp, top = 78.dp, bottom = 28.dp)
        },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "vis_master") {
            SettingsSection("Visualizer Stack (${layers.size} / $MAX_VISUALIZER_LAYERS)") {
                SwitchRow(
                    title = "Enable Visualizers",
                    subtitle = "Show active layers in full-bleed mode",
                    checked = app.visualizerEnabled,
                    onCheckedChange = { enabled -> actions.onUpdateAppearance { it.copy(visualizerEnabled = enabled) } },
                )
                SwitchRow(
                    title = "High Refresh Rate (120 Hz)",
                    subtitle = "Off caps visualizers at 60 FPS for lower CPU and battery use",
                    checked = app.visualizerHighRefreshRate,
                    onCheckedChange = { highHz -> actions.onUpdateAppearance { it.copy(visualizerHighRefreshRate = highHz) } },
                )
                Text(
                    text = "Top layers draw behind bottom layers.",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
                val canAdd = layers.size < MAX_VISUALIZER_LAYERS
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = if (canAdd) ::addLayer else null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp, horizontal = 10.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                tint = if (canAdd) tokens.accent else tokens.textMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (canAdd) {
                                    "Add Layer"
                                } else {
                                    "Max $MAX_VISUALIZER_LAYERS/$MAX_VISUALIZER_LAYERS"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (canAdd) tokens.accent else tokens.textMuted,
                            )
                        }
                    }
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = {
                            val defaults = defaultVisualizerLayers()
                            actions.onUpdateAppearance {
                                it.copy(visualizerEnabled = true, visualizerLayers = defaults)
                            }
                            expandedLayerId = defaults.firstOrNull()?.id
                        },
                    ) {
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = tokens.textMuted,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 14.dp),
                        )
                    }
                }
            }
        }

        layers.forEachIndexed { index, layer ->
            item(key = "vis_layer_${layer.id}") {
                val expanded = expandedLayerId == layer.id
                SettingsSection("Layer ${index + 1} · ${layer.style.label}") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${layer.backend.label} · ${layer.reactivity.label} · ${(layer.alpha * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textMuted,
                            )
                        }
                        IconButton(
                            onClick = { moveLayer(index, -1) },
                            enabled = index > 0,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.ArrowUpward,
                                contentDescription = "Move layer behind",
                                tint = if (index > 0) tokens.textPrimary else tokens.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = { moveLayer(index, 1) },
                            enabled = index < layers.lastIndex,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.ArrowDownward,
                                contentDescription = "Move layer forward",
                                tint = if (index < layers.lastIndex) tokens.textPrimary else tokens.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = { removeLayer(layer.id) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "Remove layer",
                                tint = tokens.textMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = { expandedLayerId = if (expanded) null else layer.id },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (expanded) "Collapse" else "Expand",
                                tint = tokens.textPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    SwitchRow(
                        title = "Layer Enabled",
                        subtitle = if (layer.style.isHorizonStyle) "Bottom edge" else "Full cover",
                        checked = layer.enabled,
                        onCheckedChange = { on -> updateLayer(layer.id) { it.copy(enabled = on) } },
                    )

                    AnimatedVisibility(
                        visible = expanded,
                        enter = sectionEnter,
                        exit = sectionExit,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Style", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                CAVA_STYLE_ROWS.forEach { rowItems ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        rowItems.forEach { st ->
                                            GlassOptionPill(
                                                label = st.label,
                                                selected = layer.style == st,
                                                onClick = { updateLayer(layer.id) { it.copy(style = st) } },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }

                            Text("Backend", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                VisualizerBackend.entries.forEach { be ->
                                    GlassOptionPill(
                                        label = be.label,
                                        selected = layer.backend == be,
                                        onClick = { updateLayer(layer.id) { it.copy(backend = be) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            Text("Reactivity", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                VisualizerReactivity.entries.forEach { rx ->
                                    GlassOptionPill(
                                        label = rx.label,
                                        selected = layer.reactivity == rx,
                                        onClick = { updateLayer(layer.id) { it.copy(reactivity = rx) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            SliderRow(
                                label = "Opacity / intensity",
                                valueText = "${(layer.alpha * 100).roundToInt()}%",
                                value = layer.alpha,
                                range = 0.2f..1f,
                                step = 0.05f,
                                defaultValue = 0.85f,
                            ) { v ->
                                updateLayer(layer.id) { it.copy(alpha = v) }
                            }

                            if (layer.style.isHorizonStyle) {
                                SwitchRow(
                                    title = "Mirrored Reflection",
                                    subtitle = "Mirror bars and waves below the baseline",
                                    checked = layer.mirrored,
                                    onCheckedChange = { m -> updateLayer(layer.id) { it.copy(mirrored = m) } },
                                )
                            }
                            if (layer.style == CavaStyle.BARS || layer.style == CavaStyle.LED_BARS) {
                                SwitchRow(
                                    title = "Floating Peak Caps",
                                    subtitle = "Show falling peak markers above each bar",
                                    checked = layer.showPeakCaps,
                                    onCheckedChange = { p -> updateLayer(layer.id) { it.copy(showPeakCaps = p) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaybackSectionContent(
    state: KanarivUiState,
    actions: SettingsActions,
    inFloatingDock: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    val app = state.appearance
    var deviceMenuOpen by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = if (inFloatingDock) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = if (inFloatingDock) 0.dp else 14.dp,
            end = if (inFloatingDock) 0.dp else 14.dp,
            top = if (inFloatingDock) 4.dp else 78.dp,
            bottom = if (inFloatingDock) 8.dp else 28.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Audio Output Device & Internal Engine Volume
        item(key = "pb_output") {
            SettingsSection("Audio Output & Engine Gain") {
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
                        Text(
                            activeDeviceName,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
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
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                ) {
                    Text("Play 440 Hz Test Tone", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                }
            }

            HorizontalDivider(color = tokens.pillBorder)

            var localEngineVol by remember(state.volumePct) { mutableStateOf(state.volumePct.coerceIn(0f, 100f)) }
            Text(
                text = "Leave at 100% to use your phone's hardware volume buttons",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textMuted,
            )
            ConfigSliderRow(
                label = "Internal Engine Volume",
                valueText = "${localEngineVol.roundToInt()}%",
                value = localEngineVol,
                range = 0f..100f,
                step = 1f,
                defaultValue = 100f,
                onValueChange = { localEngineVol = it },
                onFinished = { actions.onSetEngineVolume(localEngineVol) },
            )
        }

        }

        // Headphones & Bluetooth
        item(key = "pb_headset") {
            SettingsSection("Headphones & Bluetooth") {
                SwitchRow(
                    title = "Pause on Disconnect",
                    subtitle = "Pause playback automatically when headphones or Bluetooth audio disconnect",
                    checked = app.pauseOnHeadsetDisconnect,
                    onCheckedChange = { v -> actions.onUpdateAppearance { it.copy(pauseOnHeadsetDisconnect = v) } },
                )
                SwitchRow(
                    title = "Auto-Play on Connect",
                    subtitle = "Resume playback automatically when wired or Bluetooth headphones connect",
                    checked = app.resumeOnHeadsetConnect,
                    onCheckedChange = { v -> actions.onUpdateAppearance { it.copy(resumeOnHeadsetConnect = v) } },
                )
            }
        }

        // Transitions & Gapless
        item(key = "pb_transitions") {
            SettingsSection("Transitions & Gapless") {
            Text(
                text = "Crossfade overlaps the end of one track with the start of the next. Gapless lookahead preloads the next track to prevent silence between seamless songs.",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textMuted,
            )
            val crossfadeMs = state.engineConfig["crossfadeMs"]?.toIntOrNull()?.coerceIn(0, 8000) ?: 0
            var localCrossfadeSec by remember(crossfadeMs) { mutableStateOf(crossfadeMs / 1000f) }
            ConfigSliderRow(
                label = "Track Crossfade",
                valueText = if (localCrossfadeSec < 0.1f) "Off (Gapless)" else "${(localCrossfadeSec * 10f).roundToInt() / 10f}s",
                value = localCrossfadeSec,
                range = 0f..8f,
                step = 0.5f,
                defaultValue = 0f,
                onValueChange = { localCrossfadeSec = it },
                onFinished = { actions.onSetEngineConfig("crossfadeMs", (localCrossfadeSec * 1000f).roundToInt().toString()) },
            )

            val gaplessMs = state.engineConfig["gaplessMs"]?.toIntOrNull()?.coerceIn(0, 1500) ?: 300
            var localGapless by remember(gaplessMs) { mutableStateOf(gaplessMs.toFloat()) }
            ConfigSliderRow(
                label = "Gapless Lookahead",
                valueText = "${localGapless.roundToInt()} ms",
                value = localGapless,
                range = 0f..1500f,
                step = 50f,
                defaultValue = 300f,
                onValueChange = { localGapless = it },
                onFinished = { actions.onSetEngineConfig("gaplessMs", localGapless.roundToInt().toString()) },
            )

            val fadeInMs = state.engineConfig["fadeInMs"]?.toIntOrNull()?.coerceIn(0, 2000) ?: 0
            var localFadeIn by remember(fadeInMs) { mutableStateOf(fadeInMs.toFloat()) }
            ConfigSliderRow(
                label = "Fade In",
                valueText = if (localFadeIn < 1f) "Off" else "${localFadeIn.roundToInt()} ms",
                value = localFadeIn,
                range = 0f..2000f,
                step = 50f,
                defaultValue = 0f,
                onValueChange = { localFadeIn = it },
                onFinished = { actions.onSetEngineConfig("fadeInMs", localFadeIn.roundToInt().toString()) },
            )

            val fadeOutMs = state.engineConfig["fadeOutMs"]?.toIntOrNull()?.coerceIn(0, 2000) ?: 0
            var localFadeOut by remember(fadeOutMs) { mutableStateOf(fadeOutMs.toFloat()) }
            ConfigSliderRow(
                label = "Fade Out",
                valueText = if (localFadeOut < 1f) "Off" else "${localFadeOut.roundToInt()} ms",
                value = localFadeOut,
                range = 0f..2000f,
                step = 50f,
                defaultValue = 0f,
                onValueChange = { localFadeOut = it },
                onFinished = { actions.onSetEngineConfig("fadeOutMs", localFadeOut.roundToInt().toString()) },
            )

            val gapMs = state.engineConfig["interTrackGapMs"]?.toIntOrNull()?.coerceIn(0, 3000) ?: 0
            var localGap by remember(gapMs) { mutableStateOf(gapMs.toFloat()) }
            ConfigSliderRow(
                label = "Inter-Track Silence Gap",
                valueText = if (localGap < 1f) "Gapless" else "${localGap.roundToInt()} ms",
                value = localGap,
                range = 0f..3000f,
                step = 100f,
                defaultValue = 0f,
                onValueChange = { localGap = it },
                onFinished = { actions.onSetEngineConfig("interTrackGapMs", localGap.roundToInt().toString()) },
            )
        }

        }

        // Queue & Startup Policies
        item(key = "pb_queue") {
            SettingsSection("Queue & Startup Behavior") {
            val autoResume = state.engineConfig["autoResumeOnPlay"]?.equals("true", ignoreCase = true) ?: false
            SwitchRow(
                title = "Auto-Resume Saved Position",
                subtitle = "Pick up where you left off after restarting the app",
                checked = autoResume,
                onCheckedChange = { actions.onSetEngineConfig("autoResumeOnPlay", it.toString()) },
            )

            val autostart = state.engineConfig["autostart"]?.equals("true", ignoreCase = true) ?: false
            SwitchRow(
                title = "Auto-Start on First Queue Add",
                subtitle = "Start playing as soon as you add tracks to an empty queue",
                checked = autostart,
                onCheckedChange = { actions.onSetEngineConfig("autostart", it.toString()) },
            )

            val clearStops = state.engineConfig["clearStopsPlayback"]?.equals("true", ignoreCase = true) ?: true
            SwitchRow(
                title = "Clear Queue Stops Playback",
                subtitle = "Stop playback when you clear the active queue",
                checked = clearStops,
                onCheckedChange = { actions.onSetEngineConfig("clearStopsPlayback", it.toString()) },
            )

            HorizontalDivider(color = tokens.pillBorder)

            val repeatDef = state.engineConfig["repeatDefault"] ?: "off"
            Text("Default Repeat Mode (New Queues)", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf("off" to "Off", "all" to "All", "one" to "One").forEach { (key, label) ->
                    GlassOptionPill(
                        label = label,
                        selected = repeatDef.equals(key, ignoreCase = true),
                        onClick = { actions.onSetEngineConfig("repeatDefault", key) },
                        modifier = Modifier.weight(1f),
                    )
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

            Text("Hold-to-Seek & Gesture Skip Interval", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(5, 10, 15, 30).forEach { secs ->
                    GlassOptionPill(
                        label = "${secs}s",
                        selected = app.holdSeekSeconds == secs,
                        onClick = { actions.onUpdateAppearance { it.copy(holdSeekSeconds = secs) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        }

        // Play History Thresholds & Engine Diagnostics
        item(key = "pb_history") {
            SettingsSection("Play History & Diagnostics") {
            val histPct = state.engineConfig["historyThresholdPct"]?.toIntOrNull()?.coerceIn(10, 100) ?: 60
            var localHistPct by remember(histPct) { mutableStateOf(histPct.toFloat()) }
            ConfigSliderRow(
                label = "History Completion Threshold",
                valueText = "${localHistPct.roundToInt()}%",
                value = localHistPct,
                range = 10f..100f,
                step = 5f,
                defaultValue = 60f,
                onValueChange = { localHistPct = it },
                onFinished = { actions.onSetEngineConfig("historyThresholdPct", localHistPct.roundToInt().toString()) },
            )

            val histSecs = state.engineConfig["historyThresholdSecs"]?.toIntOrNull()?.coerceIn(10, 300) ?: 90
            var localHistSecs by remember(histSecs) { mutableStateOf(histSecs.toFloat()) }
            ConfigSliderRow(
                label = "History Min Elapsed Time",
                valueText = "${localHistSecs.roundToInt()}s",
                value = localHistSecs,
                range = 10f..300f,
                step = 5f,
                defaultValue = 90f,
                onValueChange = { localHistSecs = it },
                onFinished = { actions.onSetEngineConfig("historyThresholdSecs", localHistSecs.roundToInt().toString()) },
            )

            HorizontalDivider(color = tokens.pillBorder)
            val rawLevel = state.engineConfig["logLevel"] ?: "2"
            val normalizedLevel = when (rawLevel.lowercase()) {
                "0", "trace" -> "0"
                "1", "debug" -> "1"
                "3", "warn" -> "3"
                "4", "error" -> "4"
                else -> "2"
            }
            Text("Engine Log Verbosity", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                listOf("0" to "Trace", "1" to "Debug", "2" to "Info", "3" to "Warn", "4" to "Error").forEach { (key, label) ->
                    GlassOptionPill(
                        label = label,
                        selected = normalizedLevel == key,
                        onClick = { actions.onSetEngineConfig("logLevel", key) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        }
    }
}

@Composable
internal fun CoverGesturesSectionContent(
    state: KanarivUiState,
    actions: SettingsActions,
    inFloatingDock: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    val app = state.appearance
    val motionMode = LocalMotionMode.current

    Column(
        modifier = Modifier
            .then(if (inFloatingDock) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
            .verticalScroll(rememberScrollState())
            .padding(
                start = if (inFloatingDock) 0.dp else 14.dp,
                end = if (inFloatingDock) 0.dp else 14.dp,
                top = if (inFloatingDock) 4.dp else 78.dp,
                bottom = if (inFloatingDock) 8.dp else 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsSection("Cover Gestures") {
            SwitchRow(
                title = "Enable Cover Art Gestures",
                subtitle = "Control playback by swiping or tapping the album cover",
                checked = app.coverGesturesEnabled,
                onCheckedChange = { enabled -> actions.onUpdateAppearance { it.copy(coverGesturesEnabled = enabled) } },
            )
            AnimatedVisibility(
                visible = app.coverGesturesEnabled,
                enter = if (motionMode == MotionMode.FULL) fadeIn(MotionTokens.enterTween()) + expandVertically() else MotionTokens.cheapFadeEnter(motionMode),
                exit = if (motionMode == MotionMode.FULL) fadeOut(MotionTokens.exitTween()) + shrinkVertically() else MotionTokens.cheapFadeExit(motionMode),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = tokens.pillBorder)
                    GestureMappingRow(
                        gestureLabel = "Swipe Left on Cover",
                        selected = app.gestureSwipeLeft,
                        options = NON_VOLUME_GESTURES,
                        onSelect = { act -> actions.onUpdateAppearance { it.copy(gestureSwipeLeft = act) } },
                    )
                    GestureMappingRow(
                        gestureLabel = "Swipe Right on Cover",
                        selected = app.gestureSwipeRight,
                        options = NON_VOLUME_GESTURES,
                        onSelect = { act -> actions.onUpdateAppearance { it.copy(gestureSwipeRight = act) } },
                    )
                    GestureMappingRow(
                        gestureLabel = "Swipe Up / Down on Cover",
                        selected = app.gestureSwipeVertical,
                        options = VERTICAL_GESTURES,
                        onSelect = { act -> actions.onUpdateAppearance { it.copy(gestureSwipeVertical = act) } },
                    )
                    GestureMappingRow(
                        gestureLabel = "Double-Tap Cover",
                        selected = app.gestureDoubleTap,
                        options = NON_VOLUME_GESTURES,
                        onSelect = { act -> actions.onUpdateAppearance { it.copy(gestureDoubleTap = act) } },
                    )
                    GestureMappingRow(
                        gestureLabel = "Long-Press Cover",
                        selected = app.gestureLongPress,
                        options = NON_VOLUME_GESTURES,
                        onSelect = { act -> actions.onUpdateAppearance { it.copy(gestureLongPress = act) } },
                    )
                    Spacer(Modifier.height(2.dp))
                    GlassSurface(
                        shape = tokens.pillShape,
                        onClick = {
                            actions.onUpdateAppearance {
                                it.copy(
                                    coverGesturesEnabled = true,
                                    gestureSwipeLeft = CoverGestureAction.NEXT_TRACK,
                                    gestureSwipeRight = CoverGestureAction.PREV_TRACK,
                                    gestureSwipeVertical = CoverGestureAction.SYSTEM_VOLUME,
                                    gestureDoubleTap = CoverGestureAction.PLAY_PAUSE,
                                    gestureLongPress = CoverGestureAction.OPEN_INFO,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Text("Reset to Defaults", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun GestureMappingRow(
    gestureLabel: String,
    selected: CoverGestureAction,
    options: List<CoverGestureAction>,
    onSelect: (CoverGestureAction) -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text(gestureLabel, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
        Box {
            GlassSurface(
                shape = tokens.pillShape,
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth().height(40.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                ) {
                    Text(
                        text = selected.label,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = if (selected == CoverGestureAction.NONE) tokens.textMuted else tokens.textPrimary,
                    )
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = tokens.textMuted)
                }
            }
            ThemedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                alignment = Alignment.TopEnd,
            ) {
                options.forEach { action ->
                    ThemedDropdownItem(
                        text = action.label,
                        selected = action == selected,
                        onClick = {
                            expanded = false
                            onSelect(action)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun BackupSectionContent(
    actions: SettingsActions,
    onRequestResetConfig: () -> Unit,
    inFloatingDock: Boolean = false,
) {
    val tokens = LocalKanarivTokens.current
    Column(
        modifier = Modifier
            .then(if (inFloatingDock) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
            .verticalScroll(rememberScrollState())
            .padding(
                start = if (inFloatingDock) 0.dp else 14.dp,
                end = if (inFloatingDock) 0.dp else 14.dp,
                top = if (inFloatingDock) 4.dp else 78.dp,
                bottom = if (inFloatingDock) 8.dp else 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsSection("Library Catalog Backup") {
            Text(
                text = "Save or restore your library, ratings, play counts, and playlists as a JSON file.",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textMuted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = tokens.accent,
                    onClick = actions::onExportLibrary,
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Text("Export Library", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                }
                GlassSurface(
                    shape = tokens.pillShape,
                    onClick = actions::onImportLibrary,
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Text("Import Library", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Minimum Track Duration (skip short clips)",
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textPrimary,
            )
            var minDurSec by remember { mutableStateOf(0) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(0 to "Off", 10 to "10s", 30 to "30s", 60 to "60s").forEach { (sec, label) ->
                    val selected = minDurSec == sec
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = if (selected) tokens.accent else null,
                        onClick = {
                            minDurSec = sec
                            actions.onSetMinTrackDurationSec(sec)
                        },
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            Text(
                text = "Audiobook Auto-Resume",
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textPrimary,
            )
            var autoResumeSec by remember { mutableStateOf(900) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(0 to "Off", 900 to "15m", 1800 to "30m").forEach { (sec, label) ->
                    val selected = autoResumeSec == sec
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = if (selected) tokens.accent else null,
                        onClick = {
                            autoResumeSec = sec
                            actions.onSetAutoResumeMinDurationSec(sec)
                        },
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            GlassSurface(
                shape = tokens.pillShape,
                onClick = actions::onScanDuplicates,
                modifier = Modifier.fillMaxWidth().height(40.dp),
            ) {
                Text("Scan for Duplicates", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
            }
        }

        SettingsSection("Engine Configuration Backup") {
            Text(
                text = "Save or restore your playback, EQ, queue, and device settings.",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textMuted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                GlassSurface(
                    shape = tokens.pillShape,
                    onClick = actions::onExportConfig,
                    modifier = Modifier.weight(1f).height(38.dp),
                ) {
                    Text("Export", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                }
                GlassSurface(
                    shape = tokens.pillShape,
                    onClick = actions::onImportConfig,
                    modifier = Modifier.weight(1f).height(38.dp),
                ) {
                    Text("Import", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                }
                GlassSurface(
                    shape = tokens.pillShape,
                    prominentTint = tokens.accent,
                    onClick = onRequestResetConfig,
                    modifier = Modifier.weight(1f).height(38.dp),
                ) {
                    Text("Reset", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
        }
        KanarivSwitch(checked = checked, onCheckedChange = onCheckedChange)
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
    step: Float = (range.endInclusive - range.start) / 20f,
    defaultValue: Float? = null,
    onChange: (Float) -> Unit,
) {
    KanarivSliderRow(
        label = label,
        valueText = valueText,
        value = value,
        range = range,
        step = step,
        defaultValue = defaultValue,
        onValueChange = onChange,
    )
}

@Composable
private fun ConfigSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float = (range.endInclusive - range.start) / 20f,
    defaultValue: Float? = null,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    KanarivSliderRow(
        label = label,
        valueText = valueText,
        value = value,
        range = range,
        step = step,
        defaultValue = defaultValue,
        onValueChange = onValueChange,
        onFinished = onFinished,
    )
}
