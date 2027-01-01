package com.kanariv.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.tooling.preview.Preview
import com.kanariv.shared.controller.KanarivController
import com.kanariv.shared.data.MockKanarivTransport
import com.kanariv.shared.ui.KanarivApp
import com.kanariv.shared.ui.state.AppScreen
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverLayoutMode

@Composable
private fun PreviewHost(
    appearance: AppearanceSettings = AppearanceSettings(),
    screen: AppScreen = AppScreen.NOW_PLAYING,
) {
    val scope = rememberCoroutineScope()
    val controller = remember(appearance, screen) {
        KanarivController(
            transport = MockKanarivTransport(),
            scope = scope,
            initialAppearance = appearance,
        ).apply {
            navigateTo(screen)
        }
    }
    KanarivApp(controller = controller)
}

@Preview(name = "Now Playing - Dark Cover Blur", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingDarkPreview() = PreviewHost(AppearanceSettings(ColorMode.DARK, BackdropMode.COVER_BLUR))

@Preview(name = "Now Playing - Full-Bleed Cava", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingFullBleedPreview() = PreviewHost(
    AppearanceSettings(ColorMode.DARK, BackdropMode.FLAT, coverLayoutMode = CoverLayoutMode.FULL_BLEED_CAVA, cavaStyle = CavaStyle.BARS),
)

@Preview(name = "Now Playing - Light Flat Texture", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun NowPlayingLightPreview() = PreviewHost(AppearanceSettings(ColorMode.LIGHT, BackdropMode.FLAT_TEXTURE))

@Preview(name = "Queue Screen", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun QueuePreview() = PreviewHost(screen = AppScreen.QUEUE)

@Preview(name = "Library Screen", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LibraryPreview() = PreviewHost(screen = AppScreen.LIBRARY)

@Preview(name = "EQ & DSP Screen", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun EqPreview() = PreviewHost(screen = AppScreen.EQ)

@Preview(name = "Settings Screen", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SettingsPreview() = PreviewHost(screen = AppScreen.SETTINGS)
