package com.kanariv.shared.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

actual fun currentEpochMillis(): Long = System.currentTimeMillis()

actual object PlatformArtwork {
    private const val MAX_THUMBS = 180
    private val thumbCache = object : LruCache<String, ImageBitmap>(MAX_THUMBS) {}
    private val missingPaths: MutableSet<String> = Collections.synchronizedSet(HashSet())

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastBlurKey: String = ""

    @Volatile
    private var lastBlurredBitmap: ImageBitmap? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    actual fun peekThumbnail(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return thumbCache.get(path)
    }

    actual fun putCachedThumbnail(path: String, bitmap: ImageBitmap) {
        if (path.isNotBlank()) {
            thumbCache.put(path, bitmap)
            missingPaths.remove(path)
        }
    }

    actual fun evictCachedCover(path: String) {
        if (path.isNotBlank()) {
            thumbCache.remove(path)
            missingPaths.remove(path)
        }
        lastBlurKey = ""
        lastBlurredBitmap = null
    }

    actual suspend fun loadThumbnail(path: String): ImageBitmap? {
        if (path.isBlank() || path in missingPaths) return null
        thumbCache.get(path)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bmp = decodeScaledEmbeddedArt(path, targetPx = 160)?.asImageBitmap()
            if (bmp != null) {
                thumbCache.put(path, bmp)
            } else {
                missingPaths.add(path)
            }
            bmp
        }
    }

    actual suspend fun loadFullCover(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return withContext(Dispatchers.IO) {
            decodeScaledEmbeddedArt(path, targetPx = 720)?.asImageBitmap()
        }
    }

    actual suspend fun getBlurredBackdrop(key: String, source: ImageBitmap?, radiusDp: Float): ImageBitmap? {
        if (source == null || radiusDp <= 0.5f) return source
        val radius = (radiusDp * 0.45f).toInt().coerceIn(2, 24)
        val cacheKey = "$key:$radius"
        if (cacheKey == lastBlurKey && lastBlurredBitmap != null) {
            return lastBlurredBitmap
        }
        return withContext(Dispatchers.IO) {
            val androidSrc = source.asAndroidBitmap()
            val maxDim = 200
            val scale = maxDim.toFloat() / maxOf(androidSrc.width, androidSrc.height).coerceAtLeast(1)
            val w = (androidSrc.width * scale).toInt().coerceAtLeast(24)
            val h = (androidSrc.height * scale).toInt().coerceAtLeast(24)
            val small = Bitmap.createScaledBitmap(androidSrc, w, h, true)
            val argb = small.copy(Bitmap.Config.ARGB_8888, true) ?: small
            val pix = IntArray(w * h)
            argb.getPixels(pix, 0, w, 0, 0, w, h)
            fastBoxBlurArgb(pix, w, h, radius)
            argb.setPixels(pix, 0, w, 0, 0, w, h)
            if (small !== androidSrc && small !== argb) small.recycle()
            val result = argb.asImageBitmap()
            lastBlurKey = cacheKey
            lastBlurredBitmap = result
            result
        }
    }

    actual suspend fun decodeCustomImage(uriOrPath: String): ImageBitmap? {
        val ctx = appContext ?: return null
        if (uriOrPath.isBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(uriOrPath)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                val sample = (maxDim / 360).coerceAtLeast(1)
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                ctx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    actual fun decodeEncodedBytes(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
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
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }
}
