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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

actual fun currentEpochMillis(): Long = System.currentTimeMillis()

actual object PlatformArtwork {
    private const val MAX_CACHE_KB = 16 * 1024
    private const val MAX_FULL_CACHE_KB = 10 * 1024
    private const val MAX_MISSING_PATHS = 512
    private val thumbCache = object : LruCache<String, ImageBitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.asAndroidBitmap().allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val fullCoverCache = object : LruCache<String, ImageBitmap>(MAX_FULL_CACHE_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.asAndroidBitmap().allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val missingPaths: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val inFlightThumbs = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()
    private val inFlightFullCovers = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()

    @Volatile
    private var appContext: Context? = null

    private val blurCache = object : LruCache<String, ImageBitmap>(6) {}

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    actual fun peekThumbnail(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return thumbCache.get(path)
    }

    actual fun peekFullCover(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return fullCoverCache.get(path)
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
            fullCoverCache.remove(path)
            missingPaths.remove(path)
        }
        blurCache.evictAll()
    }

    actual fun clearMissingCache() {
        missingPaths.clear()
    }

    actual suspend fun loadThumbnail(path: String): ImageBitmap? {
        if (path.isBlank() || path in missingPaths) return null
        thumbCache.get(path)?.let { return it }
        inFlightThumbs[path]?.let { return it.await() }
        val deferred = CompletableDeferred<ImageBitmap?>()
        val existing = inFlightThumbs.putIfAbsent(path, deferred)
        if (existing != null) return existing.await()
        return try {
            val bmp = withContext(Dispatchers.IO) {
                decodeScaledEmbeddedArt(path, targetPx = 160)?.asImageBitmap()
            }
            if (bmp != null) {
                thumbCache.put(path, bmp)
            } else {
                if (missingPaths.size >= MAX_MISSING_PATHS) missingPaths.clear()
                missingPaths.add(path)
            }
            deferred.complete(bmp)
            bmp
        } catch (t: Throwable) {
            deferred.complete(null)
            throw t
        } finally {
            inFlightThumbs.remove(path, deferred)
        }
    }

    actual suspend fun loadFullCover(path: String): ImageBitmap? {
        if (path.isBlank() || path in missingPaths) return null
        fullCoverCache.get(path)?.let { return it }
        inFlightFullCovers[path]?.let { return it.await() }
        val deferred = CompletableDeferred<ImageBitmap?>()
        val existing = inFlightFullCovers.putIfAbsent(path, deferred)
        if (existing != null) return existing.await()
        return try {
            val bmp = withContext(Dispatchers.IO) {
                decodeScaledEmbeddedArt(path, targetPx = 720)?.asImageBitmap()
            }
            if (bmp != null) {
                fullCoverCache.put(path, bmp)
            } else {
                if (missingPaths.size >= MAX_MISSING_PATHS) missingPaths.clear()
                missingPaths.add(path)
            }
            deferred.complete(bmp)
            bmp
        } catch (t: Throwable) {
            deferred.complete(null)
            throw t
        } finally {
            inFlightFullCovers.remove(path, deferred)
        }
    }

    actual suspend fun getBlurredBackdrop(key: String, source: ImageBitmap?, radiusDp: Float): ImageBitmap? {
        if (source == null || radiusDp <= 0.5f) return source
        val radius = computeBlurRadius(radiusDp)
        val cacheKey = "$key:$radius"
        blurCache.get(cacheKey)?.let { return it }
        return withContext(Dispatchers.Default) {
            val androidSrc = source.asAndroidBitmap()
            val srcMax = maxOf(androidSrc.width, androidSrc.height).coerceAtLeast(1)
            val maxDim = 200
            val scale = minOf(1f, maxDim.toFloat() / srcMax)
            val w = (androidSrc.width * scale).toInt().coerceAtLeast(24)
            val h = (androidSrc.height * scale).toInt().coerceAtLeast(24)
            val small = Bitmap.createScaledBitmap(androidSrc, w, h, true)
            val argb = if (small.isMutable && small.config == Bitmap.Config.ARGB_8888) {
                small
            } else {
                small.copy(Bitmap.Config.ARGB_8888, true) ?: return@withContext null
            }
            val pix = IntArray(w * h)
            argb.getPixels(pix, 0, w, 0, 0, w, h)
            fastBoxBlurArgb(pix, w, h, radius)
            argb.setPixels(pix, 0, w, 0, 0, w, h)
            if (small !== androidSrc && small !== argb) small.recycle()
            val result = argb.asImageBitmap()
            blurCache.put(cacheKey, result)
            result
        }
    }

    actual suspend fun decodeCustomImage(uriOrPath: String): ImageBitmap? {
        val ctx = appContext ?: return null
        if (uriOrPath.isBlank()) return null
        return withContext(Dispatchers.IO) {
            try {
                val isFilePath = !uriOrPath.startsWith("content://") && !uriOrPath.startsWith("file://")
                if (isFilePath) {
                    val f = File(uriOrPath)
                    if (!f.isFile) return@withContext null
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.absolutePath, bounds)
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                    val sample = (maxDim / 360).coerceAtLeast(1)
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeFile(f.absolutePath, opts)?.asImageBitmap()
                } else {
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
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    actual fun decodeEncodedBytes(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxDim / (sample * 2) >= 1024) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        } catch (_: Exception) {
            null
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
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }
}
