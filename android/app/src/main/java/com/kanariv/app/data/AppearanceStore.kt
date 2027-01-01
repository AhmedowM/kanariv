package com.kanariv.app.data

import android.content.Context
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.NowPlayingSkin
import com.kanariv.shared.ui.theme.CoverTransitionStyle
import com.kanariv.shared.ui.theme.FallbackCoverStyle
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.MenuTransitionStyle
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.NavigationTransitionStyle
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.ShapeStyle
import com.kanariv.shared.ui.theme.TrackTransitionStyle
import com.kanariv.shared.ui.theme.VisualizerBackend
import com.kanariv.shared.ui.theme.VisualizerLayer
import com.kanariv.shared.ui.theme.VisualizerReactivity
import com.kanariv.shared.ui.theme.isHorizonStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Lightweight SharedPreferences persistence for [AppearanceSettings] with
 * automatic backward-compatible migration for legacy enum names and boolean reducedMotion.
 */
class AppearanceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppearanceSettings {
        val rawCava = prefs.getString(KEY_CAVA_STYLE, null)
        val cavaStyle = when (rawCava) {
            "SMOOTH" -> CavaStyle.LIQUID_WAVE
            "ROUND_BARS" -> CavaStyle.BARS
            "ROUND_SMOOTH" -> CavaStyle.SILK_WAVES
            else -> enumOrDefault(rawCava, CavaStyle.BARS)
        }
        val rawSec = prefs.getString(KEY_SECONDARY_VIS_STYLE, null)
        val secondaryStyle = when (rawSec) {
            "AURORA_PULSE", "BOTH" -> SecondaryVisualizerStyle.FLUID_MESH
            "RIBBON_SPARKS" -> SecondaryVisualizerStyle.LIQUID_WAVE
            else -> enumOrDefault(rawSec, SecondaryVisualizerStyle.FLUID_MESH)
        }
        val rawMotion = prefs.getString(KEY_MOTION_MODE, null)
        val motionMode = if (rawMotion != null) {
            enumOrDefault(rawMotion, MotionMode.FULL)
        } else if (prefs.getBoolean(KEY_REDUCED_MOTION, false)) {
            MotionMode.REDUCED
        } else {
            MotionMode.FULL
        }

        return AppearanceSettings(
            colorMode = enumOrDefault(prefs.getString(KEY_COLOR_MODE, null), ColorMode.DARK),
            backdropMode = enumOrDefault(prefs.getString(KEY_BACKDROP_MODE, null), BackdropMode.COVER_BLUR),
            abstract3DShape = enumOrDefault(prefs.getString(KEY_ABSTRACT_3D_SHAPE, null), Abstract3DShape.MONOLITH_CLUSTER),
            abstract3DMotion = enumOrDefault(prefs.getString(KEY_ABSTRACT_3D_MOTION, null), Abstract3DMotion.REACTIVE),
            glassStyle = enumOrDefault(prefs.getString(KEY_GLASS_STYLE, null), GlassStyle.LIQUID_GLASS),
            shapeStyle = enumOrDefault(prefs.getString(KEY_SHAPE_STYLE, null), ShapeStyle.CIRCLE),
            accentMode = enumOrDefault(prefs.getString(KEY_ACCENT_MODE, null), AccentMode.KANARIV_TEAL),
            fallbackCoverStyle = enumOrDefault(prefs.getString(KEY_FALLBACK_COVER, null), FallbackCoverStyle.GRADIENT),
            coverLayoutMode = enumOrDefault(prefs.getString(KEY_COVER_LAYOUT, null), CoverLayoutMode.CARD),
            nowPlayingSkin = enumOrDefault(prefs.getString(KEY_NOW_PLAYING_SKIN, null), NowPlayingSkin.KANARIV_GLASS),
            visualizerEnabled = prefs.getBoolean(KEY_VISUALIZER_ENABLED, true),
            visualizerHighRefreshRate = prefs.getBoolean(KEY_VISUALIZER_HIGH_REFRESH, false),
            cavaStyle = cavaStyle,
            primaryVisualizerMirror = prefs.getBoolean(KEY_PRIMARY_VIS_MIRROR, true),
            primaryVisualizerPeaks = prefs.getBoolean(KEY_PRIMARY_VIS_PEAKS, true),
            visualizerReactivity = enumOrDefault(
                prefs.getString(KEY_VIS_REACTIVITY, null),
                VisualizerReactivity.BALANCED,
            ),
            visualizerLayers = loadLayers(
                rawJson = prefs.getString(KEY_VISUALIZER_LAYERS, null),
                legacyPrimaryStyle = cavaStyle,
                legacyPrimaryMirror = prefs.getBoolean(KEY_PRIMARY_VIS_MIRROR, true),
                legacyPrimaryPeaks = prefs.getBoolean(KEY_PRIMARY_VIS_PEAKS, true),
                legacyPrimaryAlpha = prefs.getFloat(KEY_CAVA_ALPHA, 0.85f).coerceIn(0.2f, 1f),
                legacyReactivity = enumOrDefault(
                    prefs.getString(KEY_VIS_REACTIVITY, null),
                    VisualizerReactivity.BALANCED,
                ),
                legacySecondaryStyle = secondaryStyle,
                legacySecondaryMirror = prefs.getBoolean(KEY_SECONDARY_VIS_MIRROR, false),
                legacySecondaryIntensity = prefs.getFloat(KEY_SECONDARY_VIS_INTENSITY, 0.75f).coerceIn(0.2f, 1f),
            ),
            cavaAlpha = prefs.getFloat(KEY_CAVA_ALPHA, 0.85f).coerceIn(0.2f, 1f),
            secondaryVisualizerStyle = secondaryStyle,
            secondaryVisualizerMirror = prefs.getBoolean(KEY_SECONDARY_VIS_MIRROR, false),
            secondaryVisualizerIntensity = prefs.getFloat(KEY_SECONDARY_VIS_INTENSITY, 0.75f).coerceIn(0.2f, 1f),
            motionMode = motionMode,
            navTransitionStyle = enumOrDefault(
                prefs.getString(KEY_NAV_TRANSITION, null),
                NavigationTransitionStyle.LIQUID_DOCK_SQUEEZE,
            ),
            navOpticalVeilAlpha = prefs.getFloat(KEY_NAV_VEIL_ALPHA, 0.55f).coerceIn(0f, 1f),
            menuTransitionStyle = enumOrDefault(
                prefs.getString(KEY_MENU_TRANSITION, null),
                MenuTransitionStyle.ISLAND_REFRACTION,
            ),
            coverTransitionStyle = enumOrDefault(
                prefs.getString(KEY_COVER_TRANSITION, null),
                CoverTransitionStyle.HERO_MORPH,
            ),
            trackTransitionStyle = enumOrDefault(
                prefs.getString(KEY_TRACK_TRANSITION, null),
                TrackTransitionStyle.CROSS_DISSOLVE,
            ),
            autoMinimizeOnPause = prefs.getBoolean(KEY_AUTO_MINIMIZE_ON_PAUSE, true),
            coverGesturesEnabled = prefs.getBoolean(KEY_COVER_GESTURES_ENABLED, true),
            gestureSwipeLeft = enumOrDefault(prefs.getString(KEY_GESTURE_LEFT, null), CoverGestureAction.NEXT_TRACK),
            gestureSwipeRight = enumOrDefault(prefs.getString(KEY_GESTURE_RIGHT, null), CoverGestureAction.PREV_TRACK),
            gestureSwipeVertical = enumOrDefault(prefs.getString(KEY_GESTURE_VERTICAL, null), CoverGestureAction.SYSTEM_VOLUME),
            gestureDoubleTap = enumOrDefault(prefs.getString(KEY_GESTURE_DOUBLE_TAP, null), CoverGestureAction.PLAY_PAUSE),
            gestureLongPress = enumOrDefault(prefs.getString(KEY_GESTURE_LONG_PRESS, null), CoverGestureAction.OPEN_INFO),
            holdSeekSeconds = prefs.getInt(KEY_HOLD_SEEK_SEC, 10).coerceIn(5, 30),
            pauseOnHeadsetDisconnect = prefs.getBoolean(KEY_PAUSE_HEADSET_DISCONNECT, true),
            resumeOnHeadsetConnect = prefs.getBoolean(KEY_RESUME_HEADSET_CONNECT, false),
            blurDp = prefs.getFloat(KEY_BLUR_DP, 44f).coerceIn(0f, 80f),
            scrimAlpha = prefs.getFloat(KEY_SCRIM_ALPHA, 0.62f).coerceIn(0f, 0.95f),
            textureIntensity = prefs.getFloat(KEY_TEXTURE, 0.55f).coerceIn(0f, 1f),
            customImageUri = prefs.getString(KEY_CUSTOM_URI, null),
        )
    }

    fun save(settings: AppearanceSettings) {
        prefs.edit()
            .putString(KEY_COLOR_MODE, settings.colorMode.name)
            .putString(KEY_BACKDROP_MODE, settings.backdropMode.name)
            .putString(KEY_ABSTRACT_3D_SHAPE, settings.abstract3DShape.name)
            .putString(KEY_ABSTRACT_3D_MOTION, settings.abstract3DMotion.name)
            .putString(KEY_GLASS_STYLE, settings.glassStyle.name)
            .putString(KEY_SHAPE_STYLE, settings.shapeStyle.name)
            .putString(KEY_ACCENT_MODE, settings.accentMode.name)
            .putString(KEY_FALLBACK_COVER, settings.fallbackCoverStyle.name)
            .putString(KEY_COVER_LAYOUT, settings.coverLayoutMode.name)
            .putString(KEY_NOW_PLAYING_SKIN, settings.nowPlayingSkin.name)
            .putBoolean(KEY_VISUALIZER_ENABLED, settings.visualizerEnabled)
            .putBoolean(KEY_VISUALIZER_HIGH_REFRESH, settings.visualizerHighRefreshRate)
            .putString(KEY_CAVA_STYLE, settings.cavaStyle.name)
            .putBoolean(KEY_PRIMARY_VIS_MIRROR, settings.primaryVisualizerMirror)
            .putBoolean(KEY_PRIMARY_VIS_PEAKS, settings.primaryVisualizerPeaks)
            .putString(KEY_VIS_REACTIVITY, settings.visualizerReactivity.name)
            .putString(KEY_VISUALIZER_LAYERS, encodeLayers(settings.visualizerLayers))
            .putFloat(KEY_CAVA_ALPHA, settings.cavaAlpha)
            .putString(KEY_SECONDARY_VIS_STYLE, settings.secondaryVisualizerStyle.name)
            .putBoolean(KEY_SECONDARY_VIS_MIRROR, settings.secondaryVisualizerMirror)
            .putFloat(KEY_SECONDARY_VIS_INTENSITY, settings.secondaryVisualizerIntensity)
            .putString(KEY_MOTION_MODE, settings.motionMode.name)
            .putBoolean(KEY_REDUCED_MOTION, settings.reducedMotion)
            .putString(KEY_NAV_TRANSITION, settings.navTransitionStyle.name)
            .putFloat(KEY_NAV_VEIL_ALPHA, settings.navOpticalVeilAlpha)
            .putString(KEY_MENU_TRANSITION, settings.menuTransitionStyle.name)
            .putString(KEY_COVER_TRANSITION, settings.coverTransitionStyle.name)
            .putString(KEY_TRACK_TRANSITION, settings.trackTransitionStyle.name)
            .putBoolean(KEY_AUTO_MINIMIZE_ON_PAUSE, settings.autoMinimizeOnPause)
            .putBoolean(KEY_COVER_GESTURES_ENABLED, settings.coverGesturesEnabled)
            .putString(KEY_GESTURE_LEFT, settings.gestureSwipeLeft.name)
            .putString(KEY_GESTURE_RIGHT, settings.gestureSwipeRight.name)
            .putString(KEY_GESTURE_VERTICAL, settings.gestureSwipeVertical.name)
            .putString(KEY_GESTURE_DOUBLE_TAP, settings.gestureDoubleTap.name)
            .putString(KEY_GESTURE_LONG_PRESS, settings.gestureLongPress.name)
            .putInt(KEY_HOLD_SEEK_SEC, settings.holdSeekSeconds)
            .putBoolean(KEY_PAUSE_HEADSET_DISCONNECT, settings.pauseOnHeadsetDisconnect)
            .putBoolean(KEY_RESUME_HEADSET_CONNECT, settings.resumeOnHeadsetConnect)
            .putFloat(KEY_BLUR_DP, settings.blurDp)
            .putFloat(KEY_SCRIM_ALPHA, settings.scrimAlpha)
            .putFloat(KEY_TEXTURE, settings.textureIntensity)
            .putString(KEY_CUSTOM_URI, settings.customImageUri)
            .apply()
    }

    private fun encodeLayers(layers: List<VisualizerLayer>): String = buildJsonArray {
        layers.forEach { layer ->
            add(
                buildJsonObject {
                    put("id", JsonPrimitive(layer.id))
                    put("enabled", JsonPrimitive(layer.enabled))
                    put("style", JsonPrimitive(layer.style.name))
                    put("backend", JsonPrimitive(layer.backend.name))
                    put("reactivity", JsonPrimitive(layer.reactivity.name))
                    put("alpha", JsonPrimitive(layer.alpha))
                    put("mirrored", JsonPrimitive(layer.mirrored))
                    put("peaks", JsonPrimitive(layer.showPeakCaps))
                },
            )
        }
    }.toString()

    private fun loadLayers(
        rawJson: String?,
        legacyPrimaryStyle: CavaStyle,
        legacyPrimaryMirror: Boolean,
        legacyPrimaryPeaks: Boolean,
        legacyPrimaryAlpha: Float,
        legacyReactivity: VisualizerReactivity,
        legacySecondaryStyle: SecondaryVisualizerStyle,
        legacySecondaryMirror: Boolean,
        legacySecondaryIntensity: Float,
    ): List<VisualizerLayer> {
        if (!rawJson.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = Json.parseToJsonElement(rawJson).jsonArray
                arr.mapIndexedNotNull { idx, elem ->
                    val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                    val style = enumOrDefault(obj["style"]?.jsonPrimitive?.contentOrNull, CavaStyle.BARS)
                    VisualizerLayer(
                        id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "layer_${idx + 1}",
                        enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                        style = style,
                        backend = enumOrDefault(obj["backend"]?.jsonPrimitive?.contentOrNull, VisualizerBackend.CAVA),
                        reactivity = enumOrDefault(obj["reactivity"]?.jsonPrimitive?.contentOrNull, VisualizerReactivity.BALANCED),
                        alpha = (obj["alpha"]?.jsonPrimitive?.floatOrNull ?: 0.85f).coerceIn(0.2f, 1f),
                        mirrored = obj["mirrored"]?.jsonPrimitive?.booleanOrNull ?: style.isHorizonStyle,
                        showPeakCaps = obj["peaks"]?.jsonPrimitive?.booleanOrNull ?: true,
                    )
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        // Auto-migrate legacy Primary + Secondary slots into ordered layers (back -> front).
        val migrated = mutableListOf<VisualizerLayer>()
        val mappedSecondary: CavaStyle? = when (legacySecondaryStyle) {
            SecondaryVisualizerStyle.OFF -> null
            SecondaryVisualizerStyle.EDGE_HALO -> CavaStyle.EDGE_HALO
            SecondaryVisualizerStyle.FLUID_MESH -> CavaStyle.FLUID_MESH
            SecondaryVisualizerStyle.BARS -> CavaStyle.BARS
            SecondaryVisualizerStyle.LIQUID_WAVE -> CavaStyle.LIQUID_WAVE
            SecondaryVisualizerStyle.SILK_WAVES -> CavaStyle.SILK_WAVES
        }
        if (mappedSecondary != null) {
            migrated.add(
                VisualizerLayer(
                    id = "layer_1",
                    enabled = true,
                    style = mappedSecondary,
                    backend = VisualizerBackend.SMART_FFT,
                    reactivity = legacyReactivity,
                    alpha = legacySecondaryIntensity,
                    mirrored = legacySecondaryMirror,
                    showPeakCaps = false,
                ),
            )
        }
        migrated.add(
            VisualizerLayer(
                id = "layer_2",
                enabled = true,
                style = legacyPrimaryStyle,
                backend = VisualizerBackend.CAVA,
                reactivity = legacyReactivity,
                alpha = legacyPrimaryAlpha,
                mirrored = legacyPrimaryMirror,
                showPeakCaps = legacyPrimaryPeaks,
            ),
        )
        return migrated
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T =
        if (name == null) fallback else runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)

    companion object {
        private const val PREFS_NAME = "kanariv_appearance"
        private const val KEY_COLOR_MODE = "color_mode"
        private const val KEY_BACKDROP_MODE = "backdrop_mode"
        private const val KEY_ABSTRACT_3D_SHAPE = "abstract_3d_shape"
        private const val KEY_ABSTRACT_3D_MOTION = "abstract_3d_motion"
        private const val KEY_GLASS_STYLE = "glass_style"
        private const val KEY_SHAPE_STYLE = "shape_style"
        private const val KEY_ACCENT_MODE = "accent_mode"
        private const val KEY_FALLBACK_COVER = "fallback_cover_style"
        private const val KEY_COVER_LAYOUT = "cover_layout"
        private const val KEY_NOW_PLAYING_SKIN = "now_playing_skin"
        private const val KEY_VISUALIZER_ENABLED = "visualizer_enabled"
        private const val KEY_VISUALIZER_HIGH_REFRESH = "visualizer_high_refresh"
        private const val KEY_CAVA_STYLE = "cava_style"
        private const val KEY_PRIMARY_VIS_MIRROR = "primary_vis_mirror"
        private const val KEY_PRIMARY_VIS_PEAKS = "primary_vis_peaks"
        private const val KEY_VIS_REACTIVITY = "visualizer_reactivity"
        private const val KEY_VISUALIZER_LAYERS = "visualizer_layers_json"
        private const val KEY_CAVA_ALPHA = "cava_alpha"
        private const val KEY_SECONDARY_VIS_STYLE = "secondary_vis_style"
        private const val KEY_SECONDARY_VIS_MIRROR = "secondary_vis_mirror"
        private const val KEY_SECONDARY_VIS_INTENSITY = "secondary_vis_intensity"
        private const val KEY_MOTION_MODE = "motion_mode"
        private const val KEY_REDUCED_MOTION = "reduced_motion"
        private const val KEY_NAV_TRANSITION = "nav_transition_style"
        private const val KEY_NAV_VEIL_ALPHA = "nav_optical_veil_alpha"
        private const val KEY_MENU_TRANSITION = "menu_transition_style"
        private const val KEY_COVER_TRANSITION = "cover_transition_style"
        private const val KEY_TRACK_TRANSITION = "track_transition_style"
        private const val KEY_AUTO_MINIMIZE_ON_PAUSE = "auto_minimize_on_pause"
        private const val KEY_COVER_GESTURES_ENABLED = "cover_gestures_enabled"
        private const val KEY_GESTURE_LEFT = "gesture_left"
        private const val KEY_GESTURE_RIGHT = "gesture_right"
        private const val KEY_GESTURE_VERTICAL = "gesture_vertical"
        private const val KEY_GESTURE_DOUBLE_TAP = "gesture_double_tap"
        private const val KEY_GESTURE_LONG_PRESS = "gesture_long_press"
        private const val KEY_HOLD_SEEK_SEC = "hold_seek_sec"
        private const val KEY_PAUSE_HEADSET_DISCONNECT = "pause_headset_disconnect"
        private const val KEY_RESUME_HEADSET_CONNECT = "resume_headset_connect"
        private const val KEY_BLUR_DP = "blur_dp"
        private const val KEY_SCRIM_ALPHA = "scrim_alpha"
        private const val KEY_TEXTURE = "texture_intensity"
        private const val KEY_CUSTOM_URI = "custom_image_uri"
    }
}
