package com.kanariv.app.data

import android.util.Log
import com.kanariv.app.KanarivBridge
import com.kanariv.shared.data.KanarivTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android in-process JNI transport delegating directly to [KanarivBridge].
 *
 * All native transport calls run on a serialized background IO dispatcher so
 * button taps never block the Android UI thread even if the audio engine mutex
 * is briefly busy during track open or AAudio recovery.
 */
object AndroidIpcTransport : KanarivTransport {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val transportScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
    )

    override fun isDaemonRunning(): Boolean = KanarivBridge.isDaemonRunning()

    override suspend fun dispatchJson(commandJson: String): String? = withContext(Dispatchers.IO) {
        if (!KanarivBridge.isDaemonRunning()) return@withContext null
        KanarivBridge.dispatchJson(commandJson)
    }

    override fun play() { transportScope.launch { KanarivBridge.play() } }
    override fun pause() { transportScope.launch { KanarivBridge.pause() } }
    override fun stop() { transportScope.launch { KanarivBridge.stop() } }
    override fun next() { transportScope.launch { KanarivBridge.next() } }
    override fun prev() { transportScope.launch { KanarivBridge.prev() } }
    override fun togglePlayPause() { transportScope.launch { KanarivBridge.togglePlayPause() } }
    override fun seekTo(positionSec: Double) { transportScope.launch { KanarivBridge.seekTo(positionSec) } }
    override fun setShuffle(enabled: Boolean) { transportScope.launch { KanarivBridge.setShuffle(enabled) } }
    override fun setRepeat(nativeOrdinal: Int) { transportScope.launch { KanarivBridge.setRepeat(nativeOrdinal) } }

    override fun logWarning(tag: String, message: String) {
        Log.w(tag, message)
    }
}
