package com.kanariv.shared.data

import androidx.compose.ui.graphics.ImageBitmap

/** Returns current Unix epoch time in milliseconds (platform-neutral). */
expect fun currentEpochMillis(): Long

/**
 * Multiplatform artwork decoder, bounded thumbnail cache, and pre-blurred backdrop provider.
 */
expect object PlatformArtwork {
    fun peekThumbnail(path: String): ImageBitmap?
    fun peekFullCover(path: String): ImageBitmap?
    suspend fun loadThumbnail(path: String): ImageBitmap?
    suspend fun loadFullCover(path: String): ImageBitmap?
    suspend fun getBlurredBackdrop(key: String, source: ImageBitmap?, radiusDp: Float): ImageBitmap?
    suspend fun decodeCustomImage(uriOrPath: String): ImageBitmap?
    fun decodeEncodedBytes(bytes: ByteArray): ImageBitmap?
    fun putCachedThumbnail(path: String, bitmap: ImageBitmap)
    fun evictCachedCover(path: String)
    fun clearMissingCache()
}

internal data class BlurCacheEntry(val key: String, val bitmap: ImageBitmap)

internal fun computeBlurRadius(radiusDp: Float): Int = (radiusDp * 0.45f).toInt().coerceIn(2, 24)

/**
 * Two-pass separable box blur on ARGB_8888 pixel arrays (fast O(W*H) independent of radius).
 * Shared across Android and Desktop so `COVER_BLUR` renders at 60 FPS with zero per-frame GPU blur.
 */
internal fun fastBoxBlurArgb(pix: IntArray, w: Int, h: Int, radius: Int) {
    if (w <= 0 || h <= 0 || radius <= 0 || pix.size < w * h) return
    val tmp = IntArray(w * h)
    val win = radius * 2 + 1
    repeat(2) {
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -radius..radius) {
                val p = pix[row + i.coerceIn(0, w - 1)]
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until w) {
                tmp[row + x] = (0xFF shl 24) or ((rSum / win) shl 16) or ((gSum / win) shl 8) or (bSum / win)
                val outX = (x - radius).coerceIn(0, w - 1)
                val inX = (x + radius + 1).coerceIn(0, w - 1)
                val pOut = pix[row + outX]
                val pIn = pix[row + inX]
                rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -radius..radius) {
                val p = tmp[i.coerceIn(0, h - 1) * w + x]
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until h) {
                pix[y * w + x] = (0xFF shl 24) or ((rSum / win) shl 16) or ((gSum / win) shl 8) or (bSum / win)
                val outY = (y - radius).coerceIn(0, h - 1)
                val inY = (y + radius + 1).coerceIn(0, h - 1)
                val pOut = tmp[outY * w + x]
                val pIn = tmp[inY * w + x]
                rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }
}
