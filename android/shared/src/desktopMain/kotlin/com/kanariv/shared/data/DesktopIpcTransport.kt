package com.kanariv.shared.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * Native Windows Named Pipe IPC transport speaking Kanariv's exact 4-byte big-endian
 * length-prefixed JSON envelope (`{"id": <n>, "cmd": {...}}` -> `{"id": <n>, "ok": true, "result": {...}}`)
 * directly to a running `kanariv.exe` C++23 daemon.
 */
class DesktopIpcTransport(
    val pipePath: String,
) : KanarivTransport {

    private val reqId = AtomicInteger(1)
    private val ioMutex = Mutex()
    private val fireScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    private var alive = false

    fun probeAlive(): Boolean {
        val ok = runCatching {
            RandomAccessFile(pipePath, "rw").use { true }
        }.getOrDefault(false)
        alive = ok
        return ok
    }

    override fun isDaemonRunning(): Boolean = alive

    override suspend fun dispatchJson(commandJson: String): String? = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            runCatching {
                val id = reqId.getAndIncrement()
                val envelope = """{"id":$id,"cmd":$commandJson}"""
                val payload = envelope.toByteArray(Charsets.UTF_8)
                val header = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.size).array()

                RandomAccessFile(pipePath, "rw").use { pipe ->
                    pipe.write(header)
                    pipe.write(payload)

                    val respHeader = ByteArray(4)
                    pipe.readFully(respHeader)
                    val rawLen = ByteBuffer.wrap(respHeader).order(ByteOrder.BIG_ENDIAN).int
                    val len = rawLen and 0x7FFFFFFF
                    if (len <= 0 || len > 16 * 1024 * 1024) return@use null
                    val respBytes = ByteArray(len)
                    pipe.readFully(respBytes)
                    val respStr = respBytes.toString(Charsets.UTF_8)
                    val root = json.parseToJsonElement(respStr).jsonObject
                    val ok = root["ok"]?.jsonPrimitive?.booleanOrNull ?: true
                    alive = true
                    if (ok) {
                        (root["result"] as? JsonObject)?.toString() ?: respStr
                    } else {
                        val err = root["error"] as? JsonObject
                        val msg = err?.get("message")?.jsonPrimitive?.content ?: "IPC error"
                        val code = err?.get("code")?.jsonPrimitive?.content ?: "Error"
                        """{"type":"Err$code","message":${Json.encodeToString(kotlinx.serialization.serializer<String>(), msg)}}"""
                    }
                }
            }.onFailure {
                alive = false
            }.getOrNull()
        }
    }

    private fun fire(cmdJson: String) {
        fireScope.launch { dispatchJson(cmdJson) }
    }

    override fun play() = fire("""{"type":"Play"}""")
    override fun pause() = fire("""{"type":"Pause"}""")
    override fun stop() = fire("""{"type":"Stop"}""")
    override fun next() = fire("""{"type":"Next"}""")
    override fun prev() = fire("""{"type":"Prev"}""")

    override fun togglePlayPause() {
        fireScope.launch {
            val st = dispatchJson("""{"type":"StatusReq"}""")
            val playing = st?.contains(""""state_value":2""") == true
            dispatchJson(if (playing) """{"type":"Pause"}""" else """{"type":"Play"}""")
        }
    }

    override fun seekTo(positionSec: Double) = fire("""{"type":"Seek","seconds":$positionSec}""")
    override fun setShuffle(enabled: Boolean) = fire("""{"type":"QueueShuffle","on":$enabled}""")
    override fun setRepeat(nativeOrdinal: Int) {
        val mode = when (nativeOrdinal) {
            1 -> "all"
            2 -> "one"
            else -> "off"
        }
        fire("""{"type":"QueueRepeat","mode":"$mode"}""")
    }

    override fun logWarning(tag: String, message: String) {
        System.err.println("[$tag] $message")
    }
}
