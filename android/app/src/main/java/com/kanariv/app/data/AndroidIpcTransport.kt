package com.kanariv.app.data

import android.util.Log
import com.kanariv.app.KanarivBridge
import com.kanariv.shared.data.KanarivTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android in-process JNI transport delegating directly to [KanarivBridge].
 */
object AndroidIpcTransport : KanarivTransport {
    override fun isDaemonRunning(): Boolean = KanarivBridge.isDaemonRunning()

    override suspend fun dispatchJson(commandJson: String): String? = withContext(Dispatchers.IO) {
        if (!KanarivBridge.isDaemonRunning()) return@withContext null
        KanarivBridge.dispatchJson(commandJson)
    }

    override fun play() = KanarivBridge.play()
    override fun pause() = KanarivBridge.pause()
    override fun stop() = KanarivBridge.stop()
    override fun next() = KanarivBridge.next()
    override fun prev() = KanarivBridge.prev()
    override fun togglePlayPause() = KanarivBridge.togglePlayPause()
    override fun seekTo(positionSec: Double) = KanarivBridge.seekTo(positionSec)
    override fun setShuffle(enabled: Boolean) = KanarivBridge.setShuffle(enabled)
    override fun setRepeat(nativeOrdinal: Int) = KanarivBridge.setRepeat(nativeOrdinal)

    override fun logWarning(tag: String, message: String) {
        Log.w(tag, message)
    }
}
