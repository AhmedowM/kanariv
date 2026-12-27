package com.kanariv.shared.data

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

actual fun currentEpochMillis(): Long = System.currentTimeMillis()

actual object PlatformArtwork {
    private const val MAX_THUMBS = 180
    private val thumbCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(MAX_THUMBS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
                size > MAX_THUMBS
        },
    )
    private val missingPaths: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Optional hook populated by Desktop controller so `TagGet(cover=true)` can supply embedded art. */
    @Volatile
    var remoteCoverProvider: (suspend (path: String) -> ByteArray?)? = null

    @Volatile
    private var lastBlurKey: String = ""

    @Volatile
    private var lastBlurredBitmap: ImageBitmap? = null

    actual fun peekThumbnail(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return thumbCache[path]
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
            missingPaths.remove(path)
        }
        lastBlurKey = ""
        lastBlurredBitmap = null
    }

    actual suspend fun loadThumbnail(path: String): ImageBitmap? {
        if (path.isBlank() || path in missingPaths) return null
        thumbCache[path]?.let { return it }
        return withContext(Dispatchers.IO) {
            val bytes = remoteCoverProvider?.invoke(path)
            val bmp = bytes?.let { decodeEncodedBytes(it) }
            if (bmp != null) {
                thumbCache[path] = bmp
            } else {
                missingPaths.add(path)
            }
            bmp
        }
    }

    actual suspend fun loadFullCover(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        return withContext(Dispatchers.IO) {
            val bytes = remoteCoverProvider?.invoke(path)
            bytes?.let { decodeEncodedBytes(it) }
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
            val srcW = source.width.coerceAtLeast(1)
            val srcH = source.height.coerceAtLeast(1)
            val srcPixels = IntArray(srcW * srcH)
            source.readPixels(srcPixels)

            val maxDim = 200
            val scale = maxDim.toFloat() / maxOf(srcW, srcH)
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
                // Skia N32 on little-endian is BGRA; convert ARGB -> BGRA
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
            lastBlurKey = cacheKey
            lastBlurredBitmap = img
            img
        }
    }

    actual suspend fun decodeCustomImage(uriOrPath: String): ImageBitmap? {
        if (uriOrPath.isBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val f = File(uriOrPath)
                if (!f.isFile) null else decodeEncodedBytes(f.readBytes())
            }.getOrNull()
        }
    }

    actual fun decodeEncodedBytes(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return runCatching {
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()
    }
}
