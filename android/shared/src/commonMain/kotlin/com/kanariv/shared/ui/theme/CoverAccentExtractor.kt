package com.kanariv.shared.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fast, pure-Kotlin dominant vibrant accent color extractor for [ImageBitmap].
 *
 * Samples a 16x16 grid via [ImageBitmap.readPixels] (< 0.5 ms), scores pixels by
 * chroma and perceptual balance into 18 hue buckets, and normalizes saturation and
 * value so the resulting accent always has crisp contrast in both dark and light modes.
 */
object CoverAccentExtractor {

    fun extractAccent(bitmap: ImageBitmap?, isDark: Boolean): Pair<Color, Color>? {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return null
        val w = bitmap.width
        val h = bitmap.height
        val sampleCols = min(16, w)
        val sampleRows = min(16, h)
        val stepX = max(1, w / sampleCols)
        val stepY = max(1, h / sampleRows)

        val rowBuf = IntArray(w)
        val bucketWeight = FloatArray(18)
        val bucketHueSin = FloatArray(18)
        val bucketHueCos = FloatArray(18)
        val bucketSat = FloatArray(18)
        val bucketVal = FloatArray(18)

        var totalWeight = 0f
        var y = stepY / 2
        while (y < h) {
            runCatching {
                bitmap.readPixels(buffer = rowBuf, startX = 0, startY = y, width = w, height = 1)
            }.onFailure { return null }

            var x = stepX / 2
            while (x < w) {
                val argb = rowBuf[x]
                val a = (argb ushr 24) and 0xFF
                if (a >= 180) {
                    val r = ((argb ushr 16) and 0xFF) / 255f
                    val g = ((argb ushr 8) and 0xFF) / 255f
                    val b = (argb and 0xFF) / 255f
                    val maxC = max(r, max(g, b))
                    val minC = min(r, min(g, b))
                    val delta = maxC - minC
                    val sat = if (maxC < 1e-5f) 0f else delta / maxC
                    if (sat >= 0.14f && maxC in 0.14f..0.96f) {
                        var hue = when {
                            delta < 1e-5f -> 0f
                            maxC == r -> 60f * (((g - b) / delta) % 6f)
                            maxC == g -> 60f * (((b - r) / delta) + 2f)
                            else -> 60f * (((r - g) / delta) + 4f)
                        }
                        if (hue < 0f) hue += 360f
                        val vibrancy = sat * sat * (1f - abs(maxC - 0.58f))
                        val weight = 0.15f + vibrancy * 4.5f
                        // Shift +10 deg so pure red (355..5 deg) is centered in bucket 0 instead of split.
                        val bucket = (((hue + 10f) % 360f) / 20f).toInt().coerceIn(0, 17)
                        val rad = (hue * kotlin.math.PI / 180.0).toFloat()
                        bucketWeight[bucket] += weight
                        bucketHueSin[bucket] += kotlin.math.sin(rad) * weight
                        bucketHueCos[bucket] += kotlin.math.cos(rad) * weight
                        bucketSat[bucket] += sat * weight
                        bucketVal[bucket] += maxC * weight
                        totalWeight += weight
                    }
                }
                x += stepX
            }
            y += stepY
        }

        if (totalWeight <= 0.01f) return null
        var bestBucket = 0
        for (i in 1 until 18) {
            if (bucketWeight[i] > bucketWeight[bestBucket]) bestBucket = i
        }
        val bw = bucketWeight[bestBucket]
        if (bw <= 0.01f) return null

        var avgHue = (kotlin.math.atan2(bucketHueSin[bestBucket], bucketHueCos[bestBucket]) * 180.0 / kotlin.math.PI).toFloat()
        if (avgHue < 0f) avgHue += 360f
        val rawSat = (bucketSat[bestBucket] / bw).coerceIn(0f, 1f)
        val rawVal = (bucketVal[bestBucket] / bw).coerceIn(0f, 1f)

        val accent = if (isDark) {
            // Bright, luminous, comfortable accent on dark surfaces.
            Color.hsv(
                hue = avgHue,
                saturation = rawSat.coerceIn(0.40f, 0.76f),
                value = max(rawVal, 0.86f).coerceAtMost(0.96f),
            )
        } else {
            // Rich, high-contrast accent on daylight surfaces.
            Color.hsv(
                hue = avgHue,
                saturation = rawSat.coerceIn(0.54f, 0.86f),
                value = rawVal.coerceIn(0.32f, 0.54f),
            )
        }
        val darkInk = Color(0xFF0A1114)
        val lightInk = Color(0xFFFFFFFF)
        val accentLum = accent.luminance()
        val darkContrast = (max(accentLum, darkInk.luminance()) + 0.05f) / (min(accentLum, darkInk.luminance()) + 0.05f)
        val lightContrast = (max(accentLum, lightInk.luminance()) + 0.05f) / (min(accentLum, lightInk.luminance()) + 0.05f)
        val onAccent = if (darkContrast >= lightContrast) darkInk else lightInk
        return accent to onAccent
    }
}
