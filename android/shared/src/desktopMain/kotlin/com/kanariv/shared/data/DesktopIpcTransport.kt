package com.kanariv.shared.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.EOFException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cross-platform Desktop JVM IPC transport speaking Kanariv's exact 4-byte big-endian
 * length-prefixed JSON envelope (`{"id": <n>, "cmd": {...}}` -> `{"id": <n>, "ok": true, "result": {...}}`)
 * directly to a running `kanarivd` C++23 daemon over:
 * - Windows Named Pipes (`\\.\pipe\...`)
 * - Linux / macOS Unix Domain Sockets (`/run/user/.../kanariv.sock`, `/tmp/kanariv.sock`, etc.)
 *
 * Each request opens its own short-lived connection (matching Kanariv's per-connection
 * daemon model), so long-polling `StatusWait` calls never block concurrent `Play`/`Pause`/`Seek`
 * commands.
 */
class DesktopIpcTransport(
    val pipePath: String,
) : KanarivTransport, Closeable {

    companion object {
        private const val MAX_FRAME_BYTES = 16 * 1024 * 1024

        /** Resolves the OS-appropriate default IPC endpoint when none is supplied on CLI. */
        fun defaultEndpoint(): String {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            return if (os.contains("win")) {
                """\\.\pipe\kanariv-desktop"""
            } else {
                val xdg = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }
                if (xdg != null) "$xdg/kanariv.sock" else "/tmp/kanariv.sock"
            }
        }
    }

    private val isNamedPipe: Boolean = pipePath.startsWith("""\\.\pipe\""") ||
        System.getProperty("os.name").orEmpty().lowercase().contains("win") && pipePath.startsWith("""\\""")

    private val reqId = AtomicInteger(1)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val fireScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    private var alive = false
    private val consecutiveFailures = AtomicInteger(0)
    @Volatile
    private var lastOfflineAtMs = 0L

    fun probeAlive(): Boolean {
        val ok = runCatching {
            if (isNamedPipe) {
                RandomAccessFile(pipePath, "rw").use { true }
            } else {
                val addr = UnixDomainSocketAddress.of(Path.of(pipePath))
                SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
                    ch.connect(addr)
                    true
                }
            }
        }.getOrDefault(false)
        alive = ok
        if (ok) consecutiveFailures.set(0)
        return ok
    }

    override fun isDaemonRunning(): Boolean {
        if (alive) return true
        // Allow automatic recovery after a short cooldown if a transient error marked us offline.
        val now = System.currentTimeMillis()
        if (lastOfflineAtMs > 0L && now - lastOfflineAtMs >= 2500L) {
            lastOfflineAtMs = now
            return true
        }
        return false
    }

    override suspend fun dispatchJson(commandJson: String): String? = withContext(Dispatchers.IO) {
        try {
            val id = reqId.getAndIncrement()
            val envelope = """{"id":$id,"cmd":$commandJson}"""
            val payload = envelope.toByteArray(Charsets.UTF_8)
            val header = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.size).array()

            val respStr = if (isNamedPipe) {
                exchangeNamedPipe(header, payload)
            } else {
                exchangeUnixSocket(header, payload)
            } ?: return@withContext null

            val root = json.parseToJsonElement(respStr).jsonObject
            val ok = root["ok"]?.jsonPrimitive?.booleanOrNull ?: true
            alive = true
            consecutiveFailures.set(0)
            if (ok) {
                (root["result"] as? JsonObject)?.toString() ?: respStr
            } else {
                val err = root["error"] as? JsonObject
                val msg = err?.get("message")?.jsonPrimitive?.content ?: "IPC error"
                val code = err?.get("code")?.jsonPrimitive?.content ?: "Error"
                buildJsonObject {
                    put("type", "Err$code")
                    put("message", msg)
                }.toString()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (consecutiveFailures.incrementAndGet() >= 3) {
                alive = false
                lastOfflineAtMs = System.currentTimeMillis()
            }
            null
        }
    }

    private fun exchangeNamedPipe(header: ByteArray, payload: ByteArray): String? =
        RandomAccessFile(pipePath, "rw").use { pipe ->
            pipe.write(header)
            pipe.write(payload)

            val respHeader = ByteArray(4)
            pipe.readFully(respHeader)
            val len = ByteBuffer.wrap(respHeader).order(ByteOrder.BIG_ENDIAN).int
            if (len <= 0 || len > MAX_FRAME_BYTES) return@use null
            val respBytes = ByteArray(len)
            pipe.readFully(respBytes)
            respBytes.toString(Charsets.UTF_8)
        }

    private fun exchangeUnixSocket(header: ByteArray, payload: ByteArray): String? {
        val addr = UnixDomainSocketAddress.of(Path.of(pipePath))
        return SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(addr)
            writeFully(ch, ByteBuffer.wrap(header))
            writeFully(ch, ByteBuffer.wrap(payload))

            val respHeader = ByteBuffer.allocate(4)
            readFully(ch, respHeader)
            respHeader.flip()
            val len = respHeader.order(ByteOrder.BIG_ENDIAN).int
            if (len <= 0 || len > MAX_FRAME_BYTES) return@use null
            val respBuf = ByteBuffer.allocate(len)
            readFully(ch, respBuf)
            respBuf.array().toString(Charsets.UTF_8)
        }
    }

    private fun writeFully(ch: SocketChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) {
            if (ch.write(buf) < 0) throw EOFException("IPC socket closed during write")
        }
    }

    private fun readFully(ch: SocketChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) {
            if (ch.read(buf) < 0) throw EOFException("IPC socket closed during read")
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
            val stateVal = st?.let {
                runCatching { json.parseToJsonElement(it).jsonObject["state_value"]?.jsonPrimitive?.intOrNull }.getOrNull()
            }
            val playing = stateVal == 2
            dispatchJson(if (playing) """{"type":"Pause"}""" else """{"type":"Play"}""")
        }
    }

    override fun seekTo(positionSec: Double) {
        if (!positionSec.isFinite()) return
        val cmd = buildJsonObject {
            put("type", "Seek")
            put("seconds", positionSec.coerceAtLeast(0.0))
        }.toString()
        fire(cmd)
    }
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

    override fun close() {
        fireScope.cancel()
    }
}
