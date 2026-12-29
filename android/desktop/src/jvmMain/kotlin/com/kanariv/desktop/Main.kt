package com.kanariv.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.kanariv.shared.controller.KanarivController
import com.kanariv.shared.controller.KanarivPlatformHooks
import com.kanariv.shared.data.DesktopIpcTransport
import com.kanariv.shared.data.KanarivTransport
import com.kanariv.shared.data.MockKanarivTransport
import com.kanariv.shared.data.PlatformArtwork
import com.kanariv.shared.ui.KanarivApp
import com.kanariv.shared.ui.components.KanarivSlider
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.CoverTransitionStyle
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.KanarivTheme
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.MenuTransitionStyle
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.NavigationTransitionStyle
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.ShapeStyle
import com.kanariv.shared.ui.theme.TrackTransitionStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Properties
import kotlin.math.roundToInt

fun main(args: Array<String>) = application {
    val pipeArg = args.firstOrNull { it.startsWith("--pipe=") }?.removePrefix("--pipe=")
        ?: System.getProperty("kanariv.pipe")
        ?: DesktopIpcTransport.defaultEndpoint()
    val forceMock = args.contains("--mock") || System.getProperty("kanariv.mock") == "true"

    var transport by remember { mutableStateOf<KanarivTransport>(MockKanarivTransport()) }
    LaunchedEffect(pipeArg, forceMock) {
        if (!forceMock) {
            val probed = withContext(Dispatchers.IO) {
                val ipc = DesktopIpcTransport(pipeArg)
                if (ipc.probeAlive()) ipc else {
                    ipc.close()
                    null
                }
            }
            if (probed != null) {
                transport = probed
            }
        }
    }
    val isLiveEngine = transport is DesktopIpcTransport

    DisposableEffect(transport) {
        onDispose {
            (transport as? DesktopIpcTransport)?.close()
            PlatformArtwork.remoteCoverProvider = null
        }
    }

    var phoneFrame by remember { mutableStateOf(false) }
    var showPerfHud by remember { mutableStateOf(false) }
    val windowState = rememberWindowState(size = DpSize(520.dp, 920.dp))

    val scope = rememberCoroutineScope()
    lateinit var controller: KanarivController
    controller = remember(transport) {
        KanarivController(
            transport = transport,
            scope = scope,
            hooks = object : KanarivPlatformHooks {
                override fun persistAppearance(settings: AppearanceSettings) {
                    scope.launch(Dispatchers.IO) { saveDesktopAppearance(settings) }
                }
                override fun onExportPlaylist(playlistName: String, format: String, content: String) {
                    val safe = playlistName.replace(Regex("""[^\w\-. ]"""), "_").ifBlank { "playlist" }
                    pickDesktopFile("Export Playlist", FileDialog.SAVE, "$safe.$format")?.let { file ->
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching { file.writeText(content, Charsets.UTF_8); true }.getOrDefault(false)
                            }
                            controller.showMessage(if (ok) "Exported to ${file.name}" else "Export failed")
                        }
                    }
                }
                override fun onImportPlaylist() {
                    pickDesktopFile("Import Playlist (.m3u / .pls / .json)", FileDialog.LOAD)?.let { file ->
                        controller.importPlaylistFromPath(file.absolutePath)
                    }
                }
                override fun onExportConfig() {
                    pickDesktopFile("Export Engine Config", FileDialog.SAVE, "kanariv-config.json")?.let { file ->
                        controller.exportEngineConfigToPath(file.absolutePath)
                    }
                }
                override fun onImportConfig() {
                    pickDesktopFile("Import Engine Config", FileDialog.LOAD)?.let { file ->
                        controller.importEngineConfigFromPath(file.absolutePath)
                    }
                }
                override fun onExportLibrary() {
                    pickDesktopFile("Export Library JSON", FileDialog.SAVE, "kanariv-library.json")?.let { file ->
                        controller.exportLibraryToPath(file.absolutePath)
                    }
                }
                override fun onImportLibrary() {
                    pickDesktopFile("Import Library JSON", FileDialog.LOAD)?.let { file ->
                        controller.importLibraryFromPath(file.absolutePath)
                    }
                }
                override fun onPickTrackCover(trackId: Long) {
                    pickDesktopFile("Choose Embedded Cover Image", FileDialog.LOAD)?.let { file ->
                        controller.setTrackCoverFromPath(trackId, file.absolutePath)
                    }
                }
                override fun onAdjustSystemVolume(deltaSteps: Int) {
                    controller.nowPlayingActions.onSetVolume(controller.uiState.volumePct + deltaSteps * 5f)
                }
            },
            initialAppearance = loadDesktopAppearance(),
        )
    }

    LaunchedEffect(controller) {
        PlatformArtwork.remoteCoverProvider = { path ->
            controller.repository.getTrackCoverBytes(path = path)
        }
    }

    // Status sync loop (uses unlocked StatusWait when idle against live daemon)
    LaunchedEffect(controller) {
        while (isActive) {
            controller.pollStatusTick(useWaitWhenIdle = isLiveEngine)
            val activePlayback = controller.uiState.isPlaying || !controller.uiState.previewingTrackPath.isNullOrBlank()
            delay(if (activePlayback || !isLiveEngine) 250L else 100L)
        }
    }

    // Isolated 22 Hz Cava spectrum poll loop
    LaunchedEffect(controller) {
        while (isActive) {
            val active = controller.pollSpectrumTick()
            delay(if (active) 45L else 200L)
        }
    }

    // Isolated live AudioFeatures poll loop (high FPS when secondary Smart DSP visualizer is active)
    LaunchedEffect(controller) {
        while (isActive) {
            val active = controller.pollAudioFeaturesTick()
            val highRate = active && controller.isSecondaryVisualizerActive()
            delay(if (highRate) 55L else if (active) 250L else 350L)
        }
    }

    Window(
        onCloseRequest = {
            (transport as? DesktopIpcTransport)?.close()
            exitApplication()
        },
        state = windowState,
        title = if (isLiveEngine) "Kanariv Desktop · Live C++23 Engine" else "Kanariv Desktop · Interactive Preview",
        onKeyEvent = { event ->
            if (event.type == KeyEventType.KeyDown) {
                when (event.key) {
                    Key.Spacebar -> { controller.nowPlayingActions.onTogglePlayPause(); true }
                    Key.Escape -> controller.handleBack()
                    Key.DirectionRight -> {
                        if (event.isShiftPressed) controller.nowPlayingActions.onNext()
                        else controller.nowPlayingActions.onSeekBy(10.0)
                        true
                    }
                    Key.DirectionLeft -> {
                        if (event.isShiftPressed) controller.nowPlayingActions.onPrev()
                        else controller.nowPlayingActions.onSeekBy(-10.0)
                        true
                    }
                    Key.DirectionUp -> {
                        controller.nowPlayingActions.onSetVolume(controller.uiState.volumePct + 5f)
                        true
                    }
                    Key.DirectionDown -> {
                        controller.nowPlayingActions.onSetVolume(controller.uiState.volumePct - 5f)
                        true
                    }
                    Key.M -> { controller.nowPlayingActions.onToggleMute(); true }
                    Key.R -> { controller.nowPlayingActions.onRestartTrack(); true }
                    Key.One -> { controller.navigateTo(AppScreen.NOW_PLAYING); true }
                    Key.Two -> { controller.navigateTo(AppScreen.QUEUE); true }
                    Key.Three -> { controller.navigateTo(AppScreen.LIBRARY); true }
                    Key.Four -> { controller.navigateTo(AppScreen.EQ); true }
                    Key.Five -> { controller.navigateTo(AppScreen.SETTINGS); true }
                    else -> false
                }
            } else {
                false
            }
        },
    ) {
        val state = controller.uiState
        KanarivTheme(
            appearance = state.appearance,
            coverBitmap = state.currentTrack?.artwork,
        ) {
            val tokens = LocalKanarivTokens.current
            Column(modifier = Modifier.fillMaxSize().background(tokens.baseBackground)) {
                // Compact desktop toolbar with themed Volume/Mute control + frame toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .background(tokens.elevatedSurface)
                        .padding(horizontal = 10.dp),
                ) {
                    Text(
                        text = if (isLiveEngine) "LIVE ($pipeArg)" else "MOCK (${File(".").canonicalFile.name})",
                        color = if (isLiveEngine) tokens.accent else Color(0xFFF5B553),
                        fontSize = 11.sp,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { controller.nowPlayingActions.onToggleMute() },
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                imageVector = if (state.isMuted || state.volumePct <= 0.5f) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = "Mute toggle",
                                tint = tokens.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        KanarivSlider(
                            value = if (state.isMuted) 0f else state.volumePct,
                            onValueChange = { controller.nowPlayingActions.onSetVolume(it) },
                            valueRange = 0f..100f,
                            modifier = Modifier.width(96.dp).height(24.dp),
                        )
                        Text(
                            text = if (state.isMuted) "Mute" else "${state.volumePct.roundToInt()}%",
                            color = tokens.textMuted,
                            fontSize = 10.sp,
                        )
                        if (showPerfHud) {
                            FpsBadge()
                        }
                        ToolbarPill(if (phoneFrame) "Phone" else "Wide") { phoneFrame = !phoneFrame }
                        ToolbarPill(if (showPerfHud) "FPS" else "HUD") { showPerfHud = !showPerfHud }
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    val frameMod = if (phoneFrame) {
                        Modifier
                            .width(412.dp)
                            .fillMaxSize()
                            .padding(vertical = 8.dp)
                            .clip(RoundedCornerShape(24.dp))
                    } else {
                        Modifier.fillMaxSize()
                    }
                    KanarivApp(controller = controller, modifier = frameMod)
                }
            }
        }
    }
}

@Composable
private fun FpsBadge() {
    var fps by remember { mutableIntStateOf(60) }
    var worstMs by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var frames = 0
        var windowStart = 0L
        var lastNanos = 0L
        var maxDeltaMs = 0f
        while (true) {
            withFrameNanos { nanos ->
                if (windowStart == 0L) windowStart = nanos
                if (lastNanos != 0L) {
                    val dtMs = (nanos - lastNanos) / 1_000_000f
                    if (dtMs > maxDeltaMs) maxDeltaMs = dtMs
                }
                lastNanos = nanos
                frames++
                val elapsed = nanos - windowStart
                if (elapsed >= 1_000_000_000L) {
                    fps = ((frames * 1_000_000_000L) / elapsed).toInt()
                    worstMs = maxDeltaMs
                    frames = 0
                    maxDeltaMs = 0f
                    windowStart = nanos
                }
            }
        }
    }
    Text(
        text = "$fps FPS (${"%.1f".format(worstMs)}ms)",
        color = if (fps >= 55) Color(0xFF7CD4C0) else Color(0xFFF5B553),
        fontSize = 10.sp,
    )
}

private fun desktopPrefsFile(): File =
    File(System.getProperty("user.home"), ".kanariv/desktop_appearance.properties")

private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T =
    if (name.isNullOrBlank()) fallback else runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)

private fun loadDesktopAppearance(): AppearanceSettings {
    val file = desktopPrefsFile()
    if (!file.isFile) return AppearanceSettings()
    val props = Properties()
    runCatching { file.inputStream().use(props::load) }.onFailure { return AppearanceSettings() }
    return AppearanceSettings(
        colorMode = enumOrDefault(props.getProperty("color_mode"), ColorMode.DARK),
        backdropMode = enumOrDefault(props.getProperty("backdrop_mode"), BackdropMode.COVER_BLUR),
        glassStyle = enumOrDefault(props.getProperty("glass_style"), GlassStyle.LIQUID_GLASS),
        shapeStyle = enumOrDefault(props.getProperty("shape_style"), ShapeStyle.CIRCLE),
        accentMode = enumOrDefault(props.getProperty("accent_mode"), AccentMode.KANARIV_TEAL),
        coverLayoutMode = enumOrDefault(props.getProperty("cover_layout"), CoverLayoutMode.CARD),
        visualizerEnabled = props.getProperty("visualizer_enabled")?.toBooleanStrictOrNull() ?: true,
        cavaStyle = enumOrDefault(props.getProperty("cava_style"), CavaStyle.BARS),
        primaryVisualizerMirror = props.getProperty("primary_vis_mirror")?.toBooleanStrictOrNull() ?: true,
        primaryVisualizerPeaks = props.getProperty("primary_vis_peaks")?.toBooleanStrictOrNull() ?: true,
        cavaAlpha = props.getProperty("cava_alpha")?.toFloatOrNull()?.coerceIn(0.2f, 1f) ?: 0.85f,
        secondaryVisualizerStyle = enumOrDefault(props.getProperty("secondary_vis_style"), SecondaryVisualizerStyle.FLUID_MESH),
        secondaryVisualizerMirror = props.getProperty("secondary_vis_mirror")?.toBooleanStrictOrNull() ?: false,
        secondaryVisualizerIntensity = props.getProperty("secondary_vis_intensity")?.toFloatOrNull()?.coerceIn(0.2f, 1f) ?: 0.75f,
        motionMode = enumOrDefault(props.getProperty("motion_mode"), MotionMode.FULL),
        navTransitionStyle = enumOrDefault(props.getProperty("nav_transition_style"), NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE),
        navOpticalVeilAlpha = props.getProperty("nav_optical_veil_alpha")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.55f,
        menuTransitionStyle = enumOrDefault(props.getProperty("menu_transition_style"), MenuTransitionStyle.ISLAND_REFRACTION),
        coverTransitionStyle = enumOrDefault(props.getProperty("cover_transition_style"), CoverTransitionStyle.HERO_MORPH),
        trackTransitionStyle = enumOrDefault(props.getProperty("track_transition_style"), TrackTransitionStyle.CROSS_DISSOLVE),
        autoMinimizeOnPause = props.getProperty("auto_minimize_on_pause")?.toBooleanStrictOrNull() ?: true,
        coverGesturesEnabled = props.getProperty("cover_gestures_enabled")?.toBooleanStrictOrNull() ?: true,
        gestureSwipeLeft = enumOrDefault(props.getProperty("gesture_left"), CoverGestureAction.NEXT_TRACK),
        gestureSwipeRight = enumOrDefault(props.getProperty("gesture_right"), CoverGestureAction.PREV_TRACK),
        gestureSwipeVertical = enumOrDefault(props.getProperty("gesture_vertical"), CoverGestureAction.SYSTEM_VOLUME),
        gestureDoubleTap = enumOrDefault(props.getProperty("gesture_double_tap"), CoverGestureAction.PLAY_PAUSE),
        gestureLongPress = enumOrDefault(props.getProperty("gesture_long_press"), CoverGestureAction.OPEN_INFO),
        holdSeekSeconds = props.getProperty("hold_seek_sec")?.toIntOrNull()?.coerceIn(5, 30) ?: 10,
        blurDp = props.getProperty("blur_dp")?.toFloatOrNull()?.coerceIn(0f, 80f) ?: 44f,
        scrimAlpha = props.getProperty("scrim_alpha")?.toFloatOrNull()?.coerceIn(0f, 0.95f) ?: 0.62f,
        textureIntensity = props.getProperty("texture_intensity")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.55f,
        customImageUri = props.getProperty("custom_image_uri")?.takeIf { it.isNotBlank() },
    )
}

private fun saveDesktopAppearance(settings: AppearanceSettings) {
    val file = desktopPrefsFile()
    val props = Properties().apply {
        setProperty("color_mode", settings.colorMode.name)
        setProperty("backdrop_mode", settings.backdropMode.name)
        setProperty("glass_style", settings.glassStyle.name)
        setProperty("shape_style", settings.shapeStyle.name)
        setProperty("accent_mode", settings.accentMode.name)
        setProperty("cover_layout", settings.coverLayoutMode.name)
        setProperty("visualizer_enabled", settings.visualizerEnabled.toString())
        setProperty("cava_style", settings.cavaStyle.name)
        setProperty("primary_vis_mirror", settings.primaryVisualizerMirror.toString())
        setProperty("primary_vis_peaks", settings.primaryVisualizerPeaks.toString())
        setProperty("cava_alpha", settings.cavaAlpha.toString())
        setProperty("secondary_vis_style", settings.secondaryVisualizerStyle.name)
        setProperty("secondary_vis_mirror", settings.secondaryVisualizerMirror.toString())
        setProperty("secondary_vis_intensity", settings.secondaryVisualizerIntensity.toString())
        setProperty("motion_mode", settings.motionMode.name)
        setProperty("nav_transition_style", settings.navTransitionStyle.name)
        setProperty("nav_optical_veil_alpha", settings.navOpticalVeilAlpha.toString())
        setProperty("menu_transition_style", settings.menuTransitionStyle.name)
        setProperty("cover_transition_style", settings.coverTransitionStyle.name)
        setProperty("track_transition_style", settings.trackTransitionStyle.name)
        setProperty("auto_minimize_on_pause", settings.autoMinimizeOnPause.toString())
        setProperty("cover_gestures_enabled", settings.coverGesturesEnabled.toString())
        setProperty("gesture_left", settings.gestureSwipeLeft.name)
        setProperty("gesture_right", settings.gestureSwipeRight.name)
        setProperty("gesture_vertical", settings.gestureSwipeVertical.name)
        setProperty("gesture_double_tap", settings.gestureDoubleTap.name)
        setProperty("gesture_long_press", settings.gestureLongPress.name)
        setProperty("hold_seek_sec", settings.holdSeekSeconds.toString())
        setProperty("blur_dp", settings.blurDp.toString())
        setProperty("scrim_alpha", settings.scrimAlpha.toString())
        setProperty("texture_intensity", settings.textureIntensity.toString())
        if (!settings.customImageUri.isNullOrBlank()) {
            setProperty("custom_image_uri", settings.customImageUri)
        }
    }
    runCatching {
        file.parentFile?.mkdirs()
        file.outputStream().use { props.store(it, "Kanariv Desktop Appearance") }
    }
}

private fun pickDesktopFile(title: String, mode: Int, defaultFile: String? = null): File? {
    val dialog = FileDialog(null as Frame?, title, mode)
    return try {
        if (!defaultFile.isNullOrBlank()) dialog.file = defaultFile
        dialog.isVisible = true
        val dir = dialog.directory ?: return null
        val name = dialog.file ?: return null
        File(dir, name)
    } finally {
        dialog.dispose()
    }
}

@Composable
private fun ToolbarPill(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = Color(0x22FFFFFF),
    ) {
        Text(
            text = label,
            color = Color(0xFFE8EAED),
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}
