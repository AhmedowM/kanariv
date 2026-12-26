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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.kanariv.shared.ui.theme.AppearanceSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File

private const val DEFAULT_DESKTOP_PIPE = """\\.\pipe\kanariv-desktop"""

fun main(args: Array<String>) = application {
    val pipeArg = args.firstOrNull { it.startsWith("--pipe=") }?.removePrefix("--pipe=")
        ?: System.getProperty("kanariv.pipe")
        ?: DEFAULT_DESKTOP_PIPE
    val forceMock = args.contains("--mock") || System.getProperty("kanariv.mock") == "true"

    val transport: KanarivTransport = remember {
        if (!forceMock) {
            val ipc = DesktopIpcTransport(pipeArg)
            if (ipc.probeAlive()) ipc else MockKanarivTransport()
        } else {
            MockKanarivTransport()
        }
    }
    val isLiveEngine = transport is DesktopIpcTransport

    var phoneFrame by remember { mutableStateOf(true) }
    var showPerfHud by remember { mutableStateOf(true) }
    val windowState = rememberWindowState(size = DpSize(448.dp, 960.dp))

    val scope = rememberCoroutineScope()
    val controller = remember(transport) {
        KanarivController(
            transport = transport,
            scope = scope,
            hooks = object : KanarivPlatformHooks {
                override fun persistAppearance(settings: AppearanceSettings) = Unit
            },
            initialAppearance = AppearanceSettings(),
        )
    }

    LaunchedEffect(controller) {
        PlatformArtwork.remoteCoverProvider = { path ->
            controller.repository.getTrackCoverBytes(path = path)
        }
    }

    // Status poll loop (zero parent recompositions during playback)
    LaunchedEffect(controller) {
        while (isActive) {
            controller.pollStatusTick()
            delay(250L)
        }
    }

    // Isolated 22 Hz Cava spectrum poll loop
    LaunchedEffect(controller) {
        while (isActive) {
            val active = controller.pollSpectrumTick()
            delay(if (active) 45L else 200L)
        }
    }

    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = if (isLiveEngine) "Kanariv Desktop · Live C++23 Engine" else "Kanariv Desktop · Interactive Preview",
        onPreviewKeyEvent = { event ->
            if (event.type == KeyEventType.KeyDown) {
                when (event.key) {
                    Key.Spacebar -> { controller.nowPlayingActions.onTogglePlayPause(); true }
                    Key.Escape -> controller.handleBack()
                    else -> false
                }
            } else {
                false
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxSize().background(Color(0xFF101216))) {
            // Compact desktop harness toolbar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .background(Color(0xFF161920))
                    .padding(horizontal = 10.dp),
            ) {
                Text(
                    text = if (isLiveEngine) "ENGINE: LIVE C++23 ($pipeArg)" else "ENGINE: MOCK (${File(".").name})",
                    color = if (isLiveEngine) Color(0xFF7CD4C0) else Color(0xFFF5B553),
                    fontSize = 11.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showPerfHud) {
                        FpsBadge()
                    }
                    ToolbarPill(if (phoneFrame) "Phone 412dp" else "Full Width") { phoneFrame = !phoneFrame }
                    ToolbarPill(if (showPerfHud) "FPS On" else "FPS Off") { showPerfHud = !showPerfHud }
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
        text = "$fps FPS (max ${"%.1f".format(worstMs)}ms)",
        color = if (fps >= 55) Color(0xFF7CD4C0) else Color(0xFFF5B553),
        fontSize = 11.sp,
    )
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
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
