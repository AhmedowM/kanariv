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
                    val (hue, sat, value) = rgbToHsv(r, g, b)
                    if (sat >= 0.14f && value in 0.14f..0.96f) {
                        val vibrancy = sat * sat * (1f - abs(value - 0.58f))
                        val weight = 0.15f + vibrancy * 4.5f
                        val bucket = ((hue / 20f).toInt()).coerceIn(0, 17)
                        val rad = (hue * kotlin.math.PI / 180.0).toFloat()
                        bucketWeight[bucket] += weight
                        bucketHueSin[bucket] += kotlin.math.sin(rad) * weight
                        bucketHueCos[bucket] += kotlin.math.cos(rad) * weight
                        bucketSat[bucket] += sat * weight
                        bucketVal[bucket] += value * weight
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
            // Bright, luminous, comfortable pastel-vibrant accent on dark glass.
            hsvToColor(
                h = avgHue,
                s = rawSat.coerceIn(0.36f, 0.72f),
                v = max(rawVal, 0.84f).coerceAtMost(0.96f),
            )
        } else {
            // Rich, high-contrast saturated accent on daylight surfaces.
            hsvToColor(
                h = avgHue,
                s = rawSat.coerceIn(0.50f, 0.85f),
                v = rawVal.coerceIn(0.34f, 0.56f),
            )
        }
        val onAccent = if (accent.luminance() > 0.42f) Color(0xFF0E1315) else Color(0xFFFFFFFF)
        return accent to onAccent
    }

    private fun rgbToHsv(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val hue = when {
            delta < 1e-5f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val sat = if (maxC < 1e-5f) 0f else delta / maxC
        return Triple(hue, sat, maxC)
    }

    private fun hsvToColor(h: Float, s: Float, v: Float): Color {
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r, g, b) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (r + m).coerceIn(0f, 1f),
            green = (g + m).coerceIn(0f, 1f),
            blue = (b + m).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }
}
