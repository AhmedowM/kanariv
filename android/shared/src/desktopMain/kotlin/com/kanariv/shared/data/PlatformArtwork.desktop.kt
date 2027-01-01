package com.kanariv.shared.data

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

actual fun currentEpochMillis(): Long = System.currentTimeMillis()

actual object PlatformArtwork {
    private const val MAX_THUMBS = 180
    private const val MAX_FULL_COVERS = 6
    private const val MAX_MISSING_PATHS = 512
    private val thumbCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(MAX_THUMBS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
                size > MAX_THUMBS
        },
    )
    private val fullCoverCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(MAX_FULL_COVERS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
                size > MAX_FULL_COVERS
        },
    )
    private val missingPaths: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val inFlightThumbs = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()
    private val inFlightFullCovers = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()

    /** Optional hook populated by Desktop controller so `TagGet(cover=true)` can supply embedded art. */
    @Volatile
    var remoteCoverProvider: (suspend (path: String) -> ByteArray?)? = null

    private val blurCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(6, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
                size > 6
        },
    )

    actual fun peekThumbnail(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return thumbCache[path]
    }

    actual fun peekFullCover(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return fullCoverCache[path]
    }

    actual fun putCachedThumbnail(path: String, bitmap: ImageBitmap) {
        if (path.isNotBlank()) {
            thumbCache[path] = bitmap
            missingPaths.remove(path)
        }
    }

    actual fun evictCachedCover(path: String) {
        if (path.isNotBlank()) {
            thumbCache.remove(path)
            fullCoverCache.remove(path)
            missingPaths.remove(path)
        }
        blurCache.clear()
    }

    actual fun clearMissingCache() {
        missingPaths.clear()
    }

    actual suspend fun loadThumbnail(path: String): ImageBitmap? {
        if (path.isBlank() || path in missingPaths) return null
        thumbCache[path]?.let { return it }
        inFlightThumbs[path]?.let { return it.await() }
        val deferred = CompletableDeferred<ImageBitmap?>()
        val existing = inFlightThumbs.putIfAbsent(path, deferred)
        if (existing != null) return existing.await()
        return try {
            val bmp = withContext(Dispatchers.IO) {
                val bytes = remoteCoverProvider?.invoke(path)
                bytes?.let { decodeEncodedBytesCapped(it, maxDim = 256) }
            }
            if (bmp != null) {
                thumbCache[path] = bmp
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
        fullCoverCache[path]?.let { return it }
        inFlightFullCovers[path]?.let { return it.await() }
        val deferred = CompletableDeferred<ImageBitmap?>()
        val existing = inFlightFullCovers.putIfAbsent(path, deferred)
        if (existing != null) return existing.await()
        return try {
            val bmp = withContext(Dispatchers.IO) {
                val bytes = remoteCoverProvider?.invoke(path)
                bytes?.let { decodeEncodedBytes(it) }
            }
            if (bmp != null) {
                fullCoverCache[path] = bmp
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
        blurCache[cacheKey]?.let { return it }
        return withContext(Dispatchers.Default) {
            val srcW = source.width.coerceAtLeast(1)
            val srcH = source.height.coerceAtLeast(1)
            val srcPixels = IntArray(srcW * srcH)
            source.readPixels(srcPixels)

            val maxDim = 200
            val scale = minOf(1f, maxDim.toFloat() / maxOf(srcW, srcH))
            val w = (srcW * scale).toInt().coerceAtLeast(24)
            val h = (srcH * scale).toInt().coerceAtLeast(24)
            val down = IntArray(w * h)
            for (y in 0 until h) {
                val sy = ((y * srcH) / h).coerceIn(0, srcH - 1)
                for (x in 0 until w) {
                    val sx = ((x * srcW) / w).coerceIn(0, srcW - 1)
                    down[y * w + x] = srcPixels[sy * srcW + sx]
                }
            }
            fastBoxBlurArgb(down, w, h, radius)
            val bytes = ByteArray(w * h * 4)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (argb in down) {
                val a = (argb ushr 24) and 0xFF
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                buf.put(b.toByte())
                buf.put(g.toByte())
                buf.put(r.toByte())
                buf.put(a.toByte())
            }
            val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
            val img = Image.makeRaster(info, bytes, w * 4).toComposeImageBitmap()
            blurCache[cacheKey] = img
            img
        }
    }

    actual suspend fun decodeCustomImage(uriOrPath: String): ImageBitmap? {
        if (uriOrPath.isBlank()) return null
        return withContext(Dispatchers.IO) {
            try {
                val f = File(uriOrPath)
                if (!f.isFile || f.length() > 32L * 1024L * 1024L) null else decodeEncodedBytesCapped(f.readBytes(), maxDim = 1024)
            } catch (_: Exception) {
                null
            }
        }
    }

    actual fun decodeEncodedBytes(bytes: ByteArray): ImageBitmap? = decodeEncodedBytesCapped(bytes, maxDim = 1024)

    private fun decodeEncodedBytesCapped(bytes: ByteArray, maxDim: Int): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val img = Image.makeFromEncoded(bytes)
            val srcMax = maxOf(img.width, img.height)
            if (srcMax <= maxDim || img.width <= 0 || img.height <= 0) {
                img.toComposeImageBitmap()
            } else {
                val scale = maxDim.toFloat() / srcMax.toFloat()
                val tw = (img.width * scale).toInt().coerceAtLeast(1)
                val th = (img.height * scale).toInt().coerceAtLeast(1)
                val bmp = Bitmap().apply { allocN32Pixels(tw, th) }
                Canvas(bmp).drawImageRect(
                    img,
                    Rect.makeWH(img.width.toFloat(), img.height.toFloat()),
                    Rect.makeWH(tw.toFloat(), th.toFloat()),
                    SamplingMode.LINEAR,
                    null,
                    true,
                )
                Image.makeFromBitmap(bmp).toComposeImageBitmap()
            }
        } catch (_: Exception) {
            null
        }
    }
}
