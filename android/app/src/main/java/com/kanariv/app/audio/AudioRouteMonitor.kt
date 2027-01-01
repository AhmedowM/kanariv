package com.kanariv.app.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Monitors active Android audio output routes (`Bluetooth`, `USB DAC`, `Wired Headset`,
 * `Built-in Speaker`) via [AudioManager.registerAudioDeviceCallback] and notifies the caller
 * with a stable `(deviceKey, displayName)` pair so per-device EQ/preamp/crossfeed/volume
 * auto-profiles can be applied automatically.
 */
class AudioRouteMonitor(
    context: Context,
    private val onRouteChanged: (deviceKey: String, displayName: String) -> Unit,
) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var lastKey: String = ""
    private var registered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            emitCurrentRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            emitCurrentRoute()
        }
    }

    fun start() {
        val am = audioManager ?: return
        if (!registered) {
            am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            registered = true
        }
        emitCurrentRoute()
    }

    fun stop() {
        val am = audioManager ?: return
        if (registered) {
            runCatching { am.unregisterAudioDeviceCallback(callback) }
            registered = false
        }
    }

    fun emitCurrentRoute() {
        val am = audioManager ?: return
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val preferred = pickPrimaryOutput(outputs)
        val (key, name) = if (preferred != null) {
            formatDevice(preferred)
        } else {
            "speaker:default" to "Phone Speaker"
        }
        if (key != lastKey) {
            lastKey = key
            onRouteChanged(key, name)
        }
    }

    private fun pickPrimaryOutput(devices: Array<AudioDeviceInfo>): AudioDeviceInfo? {
        // Priority: USB DAC -> Bluetooth A2DP/BLE -> Wired Headphones -> Built-in Speaker
        val priorities = intArrayOf(
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        for (type in priorities) {
            val match = devices.firstOrNull { it.type == type }
            if (match != null) return match
        }
        return devices.firstOrNull()
    }

    private fun formatDevice(info: AudioDeviceInfo): Pair<String, String> {
        val rawName = info.productName?.toString()?.trim().orEmpty()
        val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.address?.trim().orEmpty()
        } else {
            ""
        }
        return when (info.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET -> {
                val label = rawName.ifBlank { "Bluetooth Audio" }
                val idPart = addr.ifBlank { label }
                "bt:$idPart" to label
            }
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> {
                val label = rawName.ifBlank { "USB Audio DAC" }
                "usb:$label" to label
            }
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> {
                "wired:headphones" to "Wired Headphones"
            }
            else -> "speaker:default" to "Phone Speaker"
        }
    }
}
