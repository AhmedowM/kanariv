package com.kanariv.app.data

import android.content.Context
import com.kanariv.shared.ui.theme.AccentMode
import com.kanariv.shared.ui.theme.AppearanceSettings
import com.kanariv.shared.ui.theme.BackdropMode
import com.kanariv.shared.ui.theme.CavaStyle
import com.kanariv.shared.ui.theme.ColorMode
import com.kanariv.shared.ui.theme.CoverGestureAction
import com.kanariv.shared.ui.theme.CoverLayoutMode
import com.kanariv.shared.ui.theme.GlassStyle
import com.kanariv.shared.ui.theme.SecondaryVisualizerStyle
import com.kanariv.shared.ui.theme.ShapeStyle

/**
 * Lightweight SharedPreferences persistence for [AppearanceSettings].
 */
class AppearanceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppearanceSettings = AppearanceSettings(
        colorMode = enumOrDefault(prefs.getString(KEY_COLOR_MODE, null), ColorMode.DARK),
        backdropMode = enumOrDefault(prefs.getString(KEY_BACKDROP_MODE, null), BackdropMode.COVER_BLUR),
        glassStyle = enumOrDefault(prefs.getString(KEY_GLASS_STYLE, null), GlassStyle.LIQUID_GLASS),
        shapeStyle = enumOrDefault(prefs.getString(KEY_SHAPE_STYLE, null), ShapeStyle.CIRCLE),
        accentMode = enumOrDefault(prefs.getString(KEY_ACCENT_MODE, null), AccentMode.KANARIV_TEAL),
        coverLayoutMode = enumOrDefault(prefs.getString(KEY_COVER_LAYOUT, null), CoverLayoutMode.CARD),
        visualizerEnabled = prefs.getBoolean(KEY_VISUALIZER_ENABLED, true),
        cavaStyle = enumOrDefault(prefs.getString(KEY_CAVA_STYLE, null), CavaStyle.BARS),
        cavaAlpha = prefs.getFloat(KEY_CAVA_ALPHA, 0.80f).coerceIn(0.2f, 1f),
        secondaryVisualizerStyle = enumOrDefault(
            prefs.getString(KEY_SECONDARY_VIS_STYLE, null),
            SecondaryVisualizerStyle.AURORA_PULSE,
        ),
        secondaryVisualizerIntensity = prefs.getFloat(KEY_SECONDARY_VIS_INTENSITY, 0.75f).coerceIn(0.2f, 1f),
        autoMinimizeOnPause = prefs.getBoolean(KEY_AUTO_MINIMIZE_ON_PAUSE, true),
        coverGesturesEnabled = prefs.getBoolean(KEY_COVER_GESTURES_ENABLED, true),
        gestureSwipeLeft = enumOrDefault(prefs.getString(KEY_GESTURE_LEFT, null), CoverGestureAction.NEXT_TRACK),
        gestureSwipeRight = enumOrDefault(prefs.getString(KEY_GESTURE_RIGHT, null), CoverGestureAction.PREV_TRACK),
        gestureSwipeVertical = enumOrDefault(prefs.getString(KEY_GESTURE_VERTICAL, null), CoverGestureAction.SYSTEM_VOLUME),
        gestureDoubleTap = enumOrDefault(prefs.getString(KEY_GESTURE_DOUBLE_TAP, null), CoverGestureAction.PLAY_PAUSE),
        gestureLongPress = enumOrDefault(prefs.getString(KEY_GESTURE_LONG_PRESS, null), CoverGestureAction.OPEN_INFO),
        holdSeekSeconds = prefs.getInt(KEY_HOLD_SEEK_SEC, 10).coerceIn(5, 30),
        blurDp = prefs.getFloat(KEY_BLUR_DP, 44f).coerceIn(0f, 80f),
        scrimAlpha = prefs.getFloat(KEY_SCRIM_ALPHA, 0.62f).coerceIn(0f, 0.95f),
        textureIntensity = prefs.getFloat(KEY_TEXTURE, 0.55f).coerceIn(0f, 1f),
        customImageUri = prefs.getString(KEY_CUSTOM_URI, null),
        reducedMotion = prefs.getBoolean(KEY_REDUCED_MOTION, false),
    )

    fun save(settings: AppearanceSettings) {
        prefs.edit()
            .putString(KEY_COLOR_MODE, settings.colorMode.name)
            .putString(KEY_BACKDROP_MODE, settings.backdropMode.name)
            .putString(KEY_GLASS_STYLE, settings.glassStyle.name)
            .putString(KEY_SHAPE_STYLE, settings.shapeStyle.name)
            .putString(KEY_ACCENT_MODE, settings.accentMode.name)
            .putString(KEY_COVER_LAYOUT, settings.coverLayoutMode.name)
            .putBoolean(KEY_VISUALIZER_ENABLED, settings.visualizerEnabled)
            .putString(KEY_CAVA_STYLE, settings.cavaStyle.name)
            .putFloat(KEY_CAVA_ALPHA, settings.cavaAlpha)
            .putString(KEY_SECONDARY_VIS_STYLE, settings.secondaryVisualizerStyle.name)
            .putFloat(KEY_SECONDARY_VIS_INTENSITY, settings.secondaryVisualizerIntensity)
            .putBoolean(KEY_AUTO_MINIMIZE_ON_PAUSE, settings.autoMinimizeOnPause)
            .putBoolean(KEY_COVER_GESTURES_ENABLED, settings.coverGesturesEnabled)
            .putString(KEY_GESTURE_LEFT, settings.gestureSwipeLeft.name)
            .putString(KEY_GESTURE_RIGHT, settings.gestureSwipeRight.name)
            .putString(KEY_GESTURE_VERTICAL, settings.gestureSwipeVertical.name)
            .putString(KEY_GESTURE_DOUBLE_TAP, settings.gestureDoubleTap.name)
            .putString(KEY_GESTURE_LONG_PRESS, settings.gestureLongPress.name)
            .putInt(KEY_HOLD_SEEK_SEC, settings.holdSeekSeconds)
            .putFloat(KEY_BLUR_DP, settings.blurDp)
            .putFloat(KEY_SCRIM_ALPHA, settings.scrimAlpha)
            .putFloat(KEY_TEXTURE, settings.textureIntensity)
            .putString(KEY_CUSTOM_URI, settings.customImageUri)
            .putBoolean(KEY_REDUCED_MOTION, settings.reducedMotion)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T =
        if (name == null) fallback else runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)

    companion object {
        private const val PREFS_NAME = "kanariv_appearance"
        private const val KEY_COLOR_MODE = "color_mode"
        private const val KEY_BACKDROP_MODE = "backdrop_mode"
        private const val KEY_GLASS_STYLE = "glass_style"
        private const val KEY_SHAPE_STYLE = "shape_style"
        private const val KEY_ACCENT_MODE = "accent_mode"
        private const val KEY_COVER_LAYOUT = "cover_layout"
        private const val KEY_VISUALIZER_ENABLED = "visualizer_enabled"
        private const val KEY_CAVA_STYLE = "cava_style"
        private const val KEY_CAVA_ALPHA = "cava_alpha"
        private const val KEY_SECONDARY_VIS_STYLE = "secondary_vis_style"
        private const val KEY_SECONDARY_VIS_INTENSITY = "secondary_vis_intensity"
        private const val KEY_AUTO_MINIMIZE_ON_PAUSE = "auto_minimize_on_pause"
        private const val KEY_COVER_GESTURES_ENABLED = "cover_gestures_enabled"
        private const val KEY_GESTURE_LEFT = "gesture_left"
        private const val KEY_GESTURE_RIGHT = "gesture_right"
        private const val KEY_GESTURE_VERTICAL = "gesture_vertical"
        private const val KEY_GESTURE_DOUBLE_TAP = "gesture_double_tap"
        private const val KEY_GESTURE_LONG_PRESS = "gesture_long_press"
        private const val KEY_HOLD_SEEK_SEC = "hold_seek_sec"
        private const val KEY_BLUR_DP = "blur_dp"
        private const val KEY_SCRIM_ALPHA = "scrim_alpha"
        private const val KEY_TEXTURE = "texture_intensity"
        private const val KEY_CUSTOM_URI = "custom_image_uri"
        private const val KEY_REDUCED_MOTION = "reduced_motion"
    }
}
