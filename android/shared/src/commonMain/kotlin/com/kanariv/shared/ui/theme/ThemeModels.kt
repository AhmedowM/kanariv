package com.kanariv.shared.ui.theme

import androidx.compose.runtime.Immutable

/**
 * Top-level surface color mode for Kanariv.
 */
enum class ColorMode(val label: String) {
    /** Neutral Panini-inspired dark slate (`#202124`). */
    DARK("Dark"),

    /** True low-power black (`#121212`) tuned for OLED panels. */
    AMOLED("AMOLED"),

    /** Crisp daylight neutral surface (`#F4F5F7`). */
    LIGHT("Light"),

    /** Follow the device's dark/light setting. */
    SYSTEM("System"),
}

/**
 * Background rendering mode behind Now Playing, Queue, and Library surfaces.
 */
enum class BackdropMode(val label: String) {
    /** Solid neutral surface with zero visual noise or blur cost. */
    FLAT("Flat"),

    /** Subtle ambient tint with lightweight procedural grain texture. */
    FLAT_TEXTURE("Flat Texture"),

    /** Pre-blurred current album artwork (or deterministic seeded texture when missing). */
    COVER_BLUR("Cover Blur"),

    /** Purely procedural Compose Canvas luminous 3D-style orbs/mesh (no bundled assets). */
    ABSTRACT_3D_BLUR("Abstract 3D"),

    /** User-selected image URI/path with configurable blur and scrim. */
    CUSTOM_IMAGE("Custom Image"),
}

/**
 * Now Playing cover layout mode (also toggleable via swipe up/down on Now Playing).
 */
enum class CoverLayoutMode(val label: String) {
    /** Clean Panini 2 square rounded cover card. */
    CARD("Card"),

    /** Edge-to-edge YT Music-style hero cover with live Cava visualizer. */
    FULL_BLEED_CAVA("Full-Bleed + Cava"),
}

/**
 * Live Cava audio visualizer style rendered in Full-Bleed mode.
 */
enum class CavaStyle(val label: String) {
    /** Clean rounded vertical frequency bars along the lower cover edge. */
    BARS("Bars"),

    /** Smooth filled curve across the lower cover edge. */
    SMOOTH("Smooth"),

    /** Radial bars arranged around a circular ring. */
    ROUND_BARS("Round Bars"),

    /** Smooth closed radial wave ring. */
    ROUND_SMOOTH("Round Smooth"),
}

/**
 * Surface material theme applied consistently across buttons, pills, docks, menus,
 * floating sheets, and dialogs.
 */
enum class GlassStyle(val label: String) {
    /** Etched matte translucent frost with diffused edge and calm contrast. */
    FROSTED_GLASS("Frosted Glass"),

    /** Real optical Liquid Glass: ultra-clear water-drop translucency & caustic lens rims. */
    LIQUID_GLASS("Liquid Glass"),

    /** Sleek liquid-metal chrome with brushed specular sheen & metallic rim catch. */
    LIQUID_METAL("Liquid Metal"),

    /** Clean opaque Material 3 tonal surfaces for crisp zero-transparency contrast. */
    MATERIAL("Material"),
}

/**
 * Corner geometry preset applied cohesively to buttons, pills, chips, and cards.
 */
enum class ShapeStyle(val label: String) {
    /** Classic circular icon buttons, capsule pills, and soft rounded cards. */
    CIRCLE("Circles"),

    /** Continuous superellipse squircles for modern tactile hardware feel. */
    SQUIRCLE("Squircles"),

    /** Crisp architectural rounded rectangles. */
    ROUNDED("Rounded"),
}

/**
 * Accent color strategy for active controls, waveform fill, and hero Play button.
 */
enum class AccentMode(val label: String) {
    /** Calm signature Kanariv teal (`#7CD4C0` dark / `#0F766E` light). */
    KANARIV_TEAL("Kanariv Teal"),

    /** Warm amber rim-light accent (`#F5B553` dark / `#B45309` light). */
    AMBER_RIM("Amber Rim"),

    /** Dynamic Material You palette on Android 12+, falling back to Kanariv Teal. */
    MATERIAL_YOU("Material You"),

    /** Dynamically extracts a high-contrast accent from the current track's cover art. */
    ADAPTIVE_COVER("Cover Art"),
}

/**
 * Secondary Smart Audio DSP visualizer style running alongside primary Cava.
 */
enum class SecondaryVisualizerStyle(val label: String) {
    /** Disable the secondary DSP visualizer layer. */
    OFF("Off"),

    /** Ambient beat/kick-reactive harmonic aurora and percussive pulse halo behind/around the cover. */
    AURORA_PULSE("Aurora + Pulse"),

    /** Dual-layer bottom harmonic ribbon wave and percussive onset sparks alongside Cava. */
    RIBBON_SPARKS("Ribbon + Sparks"),

    /** Combines ambient harmonic aurora with the bottom harmonic/percussive ribbon layer. */
    BOTH("Both Layers"),
}

/**
 * Configurable AIMP-style actions assignable to Now Playing cover art gestures.
 */
enum class CoverGestureAction(val label: String) {
    NONE("Disabled"),
    NEXT_TRACK("Next Track"),
    PREV_TRACK("Previous Track"),
    PLAY_PAUSE("Play / Pause"),
    SYSTEM_VOLUME("System Volume"),
    TOGGLE_FULL_BLEED("Expand / Minimize Cover"),
    TOGGLE_LYRICS("Toggle Lyrics"),
    TOGGLE_FAVORITE("Toggle Favorite"),
    SEEK_FORWARD("Seek Forward"),
    SEEK_BACKWARD("Seek Backward"),
    OPEN_INFO("Audio Info & Tags"),
}

/**
 * Persisted visual appearance configuration editable in Settings.
 */
@Immutable
data class AppearanceSettings(
    val colorMode: ColorMode = ColorMode.DARK,
    val backdropMode: BackdropMode = BackdropMode.COVER_BLUR,
    val glassStyle: GlassStyle = GlassStyle.LIQUID_GLASS,
    val shapeStyle: ShapeStyle = ShapeStyle.CIRCLE,
    val accentMode: AccentMode = AccentMode.KANARIV_TEAL,
    val coverLayoutMode: CoverLayoutMode = CoverLayoutMode.CARD,
    /** Whether the live Cava audio visualizer renders when the cover is maximized. */
    val visualizerEnabled: Boolean = true,
    val cavaStyle: CavaStyle = CavaStyle.BARS,
    /** Cava visualizer opacity in `[0.2f, 1f]`. */
    val cavaAlpha: Float = 0.80f,
    /** Secondary Smart Audio DSP visualizer working alongside primary Cava. */
    val secondaryVisualizerStyle: SecondaryVisualizerStyle = SecondaryVisualizerStyle.AURORA_PULSE,
    /** Secondary Smart DSP visualizer reactivity/intensity in `[0.2f, 1f]`. */
    val secondaryVisualizerIntensity: Float = 0.75f,
    /** Automatically minimize Full-Bleed hero cover back to Card when paused or stopped. */
    val autoMinimizeOnPause: Boolean = true,
    /** Master toggle for AIMP-style cover gestures on Now Playing. */
    val coverGesturesEnabled: Boolean = true,
    val gestureSwipeLeft: CoverGestureAction = CoverGestureAction.NEXT_TRACK,
    val gestureSwipeRight: CoverGestureAction = CoverGestureAction.PREV_TRACK,
    val gestureSwipeVertical: CoverGestureAction = CoverGestureAction.SYSTEM_VOLUME,
    val gestureDoubleTap: CoverGestureAction = CoverGestureAction.PLAY_PAUSE,
    val gestureLongPress: CoverGestureAction = CoverGestureAction.OPEN_INFO,
    /** Hold-to-seek and gesture seek interval in seconds (5, 10, 15, or 30). */
    val holdSeekSeconds: Int = 10,
    /** Blur radius in dp (applied to Cover Blur, Abstract 3D, and Custom Image modes). */
    val blurDp: Float = 44f,
    /** Readability scrim opacity in `[0f, 0.95f]`. */
    val scrimAlpha: Float = 0.62f,
    /** Grain texture intensity in `[0f, 1f]` (Flat Texture and subtle overlay). */
    val textureIntensity: Float = 0.55f,
    /** Optional persisted URI or file path for [BackdropMode.CUSTOM_IMAGE]. */
    val customImageUri: String? = null,
    /** Honor reduced motion by replacing large translations and ambient orb motion with fades. */
    val reducedMotion: Boolean = false,
)
