package com.kanariv.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

/**
 * Bounded in-memory cache for:
 * - Library row embedded artwork thumbnails (`160x160` max, zero main-thread decoding).
 * - Pre-blurred downscaled cover art bitmaps so `COVER_BLUR` renders at 60 FPS with
 *   no per-frame GPU `Modifier.blur` pass.
 */
object ArtworkCache {

    private const val MAX_THUMBS = 160
    private val thumbCache = object : LruCache<String, Bitmap>(MAX_THUMBS) {}
    private val missingPaths: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private var lastBlurKey: String = ""
    private var lastBlurredBitmap: Bitmap? = null

    fun peekThumbnail(path: String): Bitmap? {
        if (path.isBlank()) return null
        return thumbCache.get(path)
    }

    suspend fun loadThumbnail(path: String): Bitmap? {
        if (path.isBlank() || path in missingPaths) return null
        thumbCache.get(path)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bmp = decodeScaledEmbeddedArt(path, targetPx = 160)
            if (bmp != null) {
                thumbCache.put(path, bmp)
            } else {
                missingPaths.add(path)
            }
            bmp
        }
    }

    suspend fun loadFullCover(path: String): Bitmap? {
        if (path.isBlank()) return null
        return withContext(Dispatchers.IO) {
            decodeScaledEmbeddedArt(path, targetPx = 720)
        }
    }

    /**
     * Returns a cached stack-blurred downscaled copy of [source] keyed by [key] + [radiusDp].
     * Runs once per track/blur change on `Dispatchers.IO` instead of blurring every frame.
     */
    suspend fun getBlurredBackdrop(key: String, source: Bitmap?, radiusDp: Float): Bitmap? {
        if (source == null || radiusDp <= 0.5f) return source
        val radius = (radiusDp * 0.45f).toInt().coerceIn(2, 24)
        val cacheKey = "$key:$radius"
        if (cacheKey == lastBlurKey && lastBlurredBitmap != null) {
            return lastBlurredBitmap
        }
        return withContext(Dispatchers.IO) {
            val maxDim = 200
            val scale = maxDim.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1)
            val w = (source.width * scale).toInt().coerceAtLeast(24)
            val h = (source.height * scale).toInt().coerceAtLeast(24)
            val small = Bitmap.createScaledBitmap(source, w, h, true)
            val blurred = fastBoxBlur(small, radius)
            if (small !== source && small !== blurred) small.recycle()
            lastBlurKey = cacheKey
            lastBlurredBitmap = blurred
            blurred
        }
    }

    private fun decodeScaledEmbeddedArt(path: String, targetPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val bytes = retriever.embeddedPicture ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxDim / (sample * 2) >= targetPx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Two-pass separable box blur on ARGB_8888 pixels (very fast on 200px bitmaps).
     */
    private fun fastBoxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val argb = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
        val pix = IntArray(w * h)
        val tmp = IntArray(w * h)
        argb.getPixels(pix, 0, w, 0, 0, w, h)

        repeat(2) {
            // Horizontal pass
            for (y in 0 until h) {
                val row = y * w
                var rSum = 0
                var gSum = 0
                var bSum = 0
                val win = radius * 2 + 1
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
                val win = radius * 2 + 1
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
        argb.setPixels(pix, 0, w, 0, 0, w, h)
        return argb
    }
}
