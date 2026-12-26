package com.kanariv.shared.data

/**
 * Platform-neutral IPC + transport contract to the native C++23 `kanariv` engine.
 *
 * - Android implements this via in-process JNI (`KanarivBridge`).
 * - Desktop JVM implements this over Kanariv's native length-prefixed JSON IPC pipe/socket
 *   (or an in-memory mock transport for automated UI testing and offline previews).
 */
interface KanarivTransport {
    fun isDaemonRunning(): Boolean
    suspend fun dispatchJson(commandJson: String): String?
    fun play()
    fun pause()
    fun stop()
    fun next()
    fun prev()
    fun togglePlayPause()
    fun seekTo(positionSec: Double)
    fun setShuffle(enabled: Boolean)
    fun setRepeat(nativeOrdinal: Int)
    fun logWarning(tag: String, message: String) {}
}
