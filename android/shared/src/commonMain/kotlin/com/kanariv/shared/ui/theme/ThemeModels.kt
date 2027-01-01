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
 * Now Playing cover layout mode (also toggleable by tapping the cover).
 */
enum class CoverLayoutMode(val label: String) {
    /** Clean Panini 2 square rounded cover card. */
    CARD("Card"),

    /** Edge-to-edge hero cover with live dual visualizers. */
    FULL_BLEED_CAVA("Full-Bleed"),
}

/**
 * Switchable Now Playing layout skins.
 */
enum class NowPlayingSkin(val label: String) {
    KANARIV_GLASS("Kanariv Glass"),
    CLASSIC_COMPACT("Classic"),
    EXPRESSIVE_FULL("Expressive"),
    MINIMAL_TYPOGRAPHY("Minimal"),
}

/**
 * Global motion accessibility & performance mode.
 */
enum class MotionMode(val label: String, val subtitle: String) {
    /** Full expressive GPU animations, springs, morphs, and sweeps. */
    FULL("Full", "Full animations and transitions"),

    /** Cheap, calm short crossfades only — zero spatial travel or overshoot. */
    REDUCED("Reduced", "Simple fades without slides or bounce"),

    /** Zero animations — instant 0 ms state cuts everywhere for max speed & battery. */
    OFF("No Motion", "Instant changes with no animations"),
}

/**
 * Finalist navigation transitions for `[Now Playing <-> Queue / Library]`.
 */
enum class NavigationTransitionStyle(val label: String) {
    /** Now Playing squeezes into bottom dock through an optical veil while Queue/Library glide in. */
    LIQUID_DOCK_SQUEEZE("Liquid Dock Squeeze"),

    /** Now Playing morphs via GPU capsule into the mini-player dock footprint + optical veil. */
    DYNAMIC_ISLAND_MORPH("Dynamic Island Dock"),

    /** Soft iOS 26 optical dissolve + gentle downward dock lift & side depth zoom. */
    LIQUID_BLUR_LIFT("Liquid Blur Lift"),

    /** Snappy elastic capsule compression with bouncy spring return to Now Playing. */
    ELASTIC_CAPSULE_WARP("Elastic Capsule"),
}

/**
 * Finalist menu/overlay open & close transitions (symmetric enter + exit).
 */
enum class MenuTransitionStyle(val label: String) {
    /** Dynamic Island pill stretch + diagonal caustic glass light sweep. */
    ISLAND_REFRACTION("Island + Refraction"),

    /** Juicier elastic spring overshoot + luminous glass refraction sweep. */
    LIQUID_PILL_BLOOM("Liquid Pill Bloom"),

    /** Crisp anchored directional capsule reveal + swift refraction shimmer. */
    CAUSTIC_IRIS("Caustic Iris"),

    /** Calm float-in with minimal overshoot + delicate caustic surface sheen. */
    SOFT_GLASS_MORPH("Soft Glass Morph"),
}

/**
 * Finalist cover art maximize/minimize transitions (`Card <-> Full-Bleed Hero`).
 */
enum class CoverTransitionStyle(val label: String) {
    /** Continuous GPU bounds, radius & scale morph with subtle spring settle. */
    HERO_MORPH("Hero Morph"),

    /** Material 3 emphasized-decelerate shared-bounds morph with zero bounce. */
    SHARED_BOUNDS("Shared Bounds"),

    /** Continuous GPU morph veiled smoothly through pre-blurred artwork. */
    BLUR_CURTAIN("Blur Curtain"),
}

/**
 * Finalist track-change visual transitions on Now Playing artwork & metadata.
 */
enum class TrackTransitionStyle(val label: String) {
    /** Silky optical crossfade + micro-scale settle + ambient backdrop crossfade. */
    CROSS_DISSOLVE("Cross Dissolve"),

    /** Directional horizontal deck slide with trailing depth scale & staggered text. */
    DECK_SWIPE("Deck Swipe"),

    /** Outgoing sleeve slides aside as a spinning vinyl peeks & new art snaps in. */
    SLEEVE_SLIDE("Sleeve Slide"),

    /** Artwork melts smoothly through pre-blurred texture with soft bloom zoom. */
    BLUR_THROUGH("Blur Through"),
}

/**
 * Live primary audio visualizer style rendered in Full-Bleed mode.
 * Spectrum/wave styles support optional mirrored reflections; ambient shaders
 * ([EDGE_HALO] and [FLUID_MESH]) wrap the full-bleed hero frame smoothly.
 */
enum class CavaStyle(val label: String) {
    /** Full-width rounded vertical spectrum pillars with optional peak caps & reflection. */
    BARS("Bars"),

    /** Dual-layer smooth cubic spline wave with luminous gradient fill. */
    LIQUID_WAVE("Liquid Wave"),

    /** Three phase-shifted translucent glowing harmonic ribbons (fast dual-pass glow). */
    SILK_WAVES("Silk Waves"),

    /** Curved vibrant left/right edge aura reacting smoothly to live spectrum energy. */
    EDGE_HALO("Edge Halo"),

    /** Lush swirling chromatic fluid mesh blobs driven by bass, mids & highs. */
    FLUID_MESH("Fluid Mesh"),

    /** Segmented hardware-style LED equalizer pillars with optional reflection & peak hold. */
    LED_BARS("LED Bars"),

    /** Circular mirrored spectrum ring with bassPunch expansion & midPunch glow flash. */
    RADIAL_RING("Radial Ring"),

    /** 3D perspective scrolling wireframe terrain waterfall driven by spectrum history. */
    TERRAIN_3D("3D Terrain"),

    /** Pooled radial particle burst field accelerated by bassPunch & highEnergy shimmer. */
    PARTICLES("Particles"),
}

/** Whether a [CavaStyle] renders in the cover-bottom horizon strip vs. full-frame hero overlay. */
val CavaStyle.isHorizonStyle: Boolean
    get() = this == CavaStyle.BARS ||
        this == CavaStyle.LED_BARS ||
        this == CavaStyle.LIQUID_WAVE ||
        this == CavaStyle.SILK_WAVES

/**
 * Per-layer DSP analysis backend matching the TUI (`cava`, `fft`, `smart`).
 */
enum class VisualizerBackend(val label: String, val wireName: String) {
    CAVA("Cava", "cava"),
    RAW_FFT("Raw FFT", "fft"),
    SMART_FFT("Smart FFT", "smart"),
}

/**
 * Raw-PCM reactivity curve preset sent to `VisualizerFrameReq`.
 */
enum class VisualizerReactivity(val label: String, val wireName: String) {
    CALM("Calm", "calm"),
    BALANCED("Balanced", "balanced"),
    PUNCHY("Punchy", "punchy"),
}

/** Hard cap on simultaneous visualizer layers for smooth 60 FPS mobile rendering. */
const val MAX_VISUALIZER_LAYERS: Int = 4

/**
 * Independent configurable visualizer layer rendered in list order
 * (first item = backmost layer, last item = frontmost layer).
 */
@Immutable
data class VisualizerLayer(
    val id: String,
    val enabled: Boolean = true,
    val style: CavaStyle = CavaStyle.BARS,
    val backend: VisualizerBackend = VisualizerBackend.CAVA,
    val reactivity: VisualizerReactivity = VisualizerReactivity.BALANCED,
    val alpha: Float = 0.85f,
    val mirrored: Boolean = true,
    val showPeakCaps: Boolean = true,
)

/** Default 2-layer visualizer stack matching the previous Primary + Secondary look. */
fun defaultVisualizerLayers(): List<VisualizerLayer> = listOf(
    VisualizerLayer(
        id = "layer_1",
        enabled = true,
        style = CavaStyle.FLUID_MESH,
        backend = VisualizerBackend.SMART_FFT,
        reactivity = VisualizerReactivity.BALANCED,
        alpha = 0.75f,
        mirrored = false,
        showPeakCaps = false,
    ),
    VisualizerLayer(
        id = "layer_2",
        enabled = true,
        style = CavaStyle.BARS,
        backend = VisualizerBackend.CAVA,
        reactivity = VisualizerReactivity.BALANCED,
        alpha = 0.85f,
        mirrored = true,
        showPeakCaps = true,
    ),
)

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
 * Built-in procedural artwork style shown for tracks without embedded or custom cover art.
 */
enum class FallbackCoverStyle(val label: String) {
    GRADIENT("Gradient"),
    TEXTURE("Vinyl Grain"),
    GEOMETRIC("Geometric"),
    ABSTRACT_3D("Abstract 3D"),
    MINIMAL("Monogram"),
}

/**
 * 3D matte studio sculpture scene rendered when [BackdropMode.ABSTRACT_3D_BLUR] is active.
 */
enum class Abstract3DShape(val label: String) {
    MONOLITH_CLUSTER("Monolith Cluster"),
    LIQUID_CLAY("Liquid Clay"),
    SCULPTED_WAVES("Sculpted Waves"),
    ZEN_STONES("Zen Stones"),
    OBSIDIAN_ARCH("Obsidian Arch"),
}

/**
 * Motion and audio-reactivity mode for [BackdropMode.ABSTRACT_3D_BLUR].
 */
enum class Abstract3DMotion(val label: String) {
    REACTIVE("Reactive"),
    ACTIVE("Active"),
    STATIC("Static"),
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
 * Supports ambient DSP shaders (Edge Halo, Fluid Mesh) OR any primary form driven by HPSS split.
 */
enum class SecondaryVisualizerStyle(val label: String) {
    /** Disable the secondary DSP visualizer layer. */
    OFF("Off"),

    /** Dynamic perimeter glow pulsing to kicks, snares, hats & spectral warmth. */
    EDGE_HALO("Edge Halo"),

    /** Swirling reactive chromatic harmonic color blobs pulsing to bass & centroid. */
    FLUID_MESH("Fluid Mesh"),

    /** Secondary Bars driven by HPSS harmonic/percussive split & spectral color. */
    BARS("Bars (DSP)"),

    /** Secondary Liquid Smooth Wave driven by 6-band HPSS harmonic envelope. */
    LIQUID_WAVE("Liquid Wave (DSP)"),

    /** Secondary Silk Siri Waves driven by HPSS harmonic energy & centroid. */
    SILK_WAVES("Silk Waves (DSP)"),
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
    val abstract3DShape: Abstract3DShape = Abstract3DShape.MONOLITH_CLUSTER,
    val abstract3DMotion: Abstract3DMotion = Abstract3DMotion.REACTIVE,
    val glassStyle: GlassStyle = GlassStyle.LIQUID_GLASS,
    val shapeStyle: ShapeStyle = ShapeStyle.CIRCLE,
    val accentMode: AccentMode = AccentMode.KANARIV_TEAL,
    val fallbackCoverStyle: FallbackCoverStyle = FallbackCoverStyle.GRADIENT,
    val coverLayoutMode: CoverLayoutMode = CoverLayoutMode.CARD,
    val nowPlayingSkin: NowPlayingSkin = NowPlayingSkin.KANARIV_GLASS,
    /** Whether the primary live audio visualizer renders when the cover is maximized. */
    val visualizerEnabled: Boolean = true,
    /** Allow visualizers to render at native high refresh rate (e.g. 120 Hz) instead of 60 FPS. */
    val visualizerHighRefreshRate: Boolean = false,
    val cavaStyle: CavaStyle = CavaStyle.BARS,
    /** Optional mirrored glass reflection for all 3 primary visualizer styles. */
    val primaryVisualizerMirror: Boolean = true,
    /** Optional floating peak-hold caps for primary Bars visualizer. */
    val primaryVisualizerPeaks: Boolean = true,
    /** Raw-PCM reactivity preset sent to `VisualizerFrameReq`. */
    val visualizerReactivity: VisualizerReactivity = VisualizerReactivity.BALANCED,
    /** Ordered stack of independently tuned visualizer layers (max [MAX_VISUALIZER_LAYERS]). */
    val visualizerLayers: List<VisualizerLayer> = defaultVisualizerLayers(),
    /** Primary visualizer opacity in `[0.2f, 1f]`. */
    val cavaAlpha: Float = 0.85f,
    /** Secondary Smart Audio DSP visualizer working alongside primary visualizer. */
    val secondaryVisualizerStyle: SecondaryVisualizerStyle = SecondaryVisualizerStyle.FLUID_MESH,
    /** Optional mirrored reflection when secondary visualizer uses a spectrum/wave form. */
    val secondaryVisualizerMirror: Boolean = false,
    /** Secondary Smart DSP visualizer reactivity/intensity in `[0.2f, 1f]`. */
    val secondaryVisualizerIntensity: Float = 0.75f,
    /** Global motion level: Full, Reduced (cheap fade in/out only), or No Motion (instant 0 ms). */
    val motionMode: MotionMode = MotionMode.FULL,
    /** Screen navigation transition style between Now Playing, Queue, and Library. */
    val navTransitionStyle: NavigationTransitionStyle = NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE,
    /** Pre-blurred optical veil strength during Liquid Blur navigation transitions (`0f..1f`). */
    val navOpticalVeilAlpha: Float = 0.55f,
    /** Symmetric open/close transition style for menus, dropdowns, sheets, and dialogs. */
    val menuTransitionStyle: MenuTransitionStyle = MenuTransitionStyle.ISLAND_REFRACTION,
    /** Cover maximize/minimize transition style (`Card <-> Full-Bleed Hero`). */
    val coverTransitionStyle: CoverTransitionStyle = CoverTransitionStyle.HERO_MORPH,
    /** Track change transition style for cover artwork & metadata. */
    val trackTransitionStyle: TrackTransitionStyle = TrackTransitionStyle.CROSS_DISSOLVE,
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
    /** Pause playback automatically when wired headphones or Bluetooth audio disconnect. */
    val pauseOnHeadsetDisconnect: Boolean = true,
    /** Automatically start/resume playback when headphones or Bluetooth audio connect. */
    val resumeOnHeadsetConnect: Boolean = false,
    /** Blur radius in dp (applied to Cover Blur, Abstract 3D, and Custom Image modes). */
    val blurDp: Float = 44f,
    /** Readability scrim opacity in `[0f, 0.95f]`. */
    val scrimAlpha: Float = 0.62f,
    /** Grain texture intensity in `[0f, 1f]` (Flat Texture and subtle overlay). */
    val textureIntensity: Float = 0.55f,
    /** Optional persisted URI or file path for [BackdropMode.CUSTOM_IMAGE]. */
    val customImageUri: String? = null,
) {
    /** Convenience flag true when [motionMode] is [MotionMode.REDUCED] or [MotionMode.OFF]. */
    val reducedMotion: Boolean
        get() = motionMode != MotionMode.FULL

    /** Convenience flag true when [motionMode] is [MotionMode.OFF] (zero animations). */
    val noMotion: Boolean
        get() = motionMode == MotionMode.OFF
}
