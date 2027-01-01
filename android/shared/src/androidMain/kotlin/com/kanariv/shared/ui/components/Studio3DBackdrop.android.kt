package com.kanariv.shared.ui.components

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.util.Log
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI

/**
 * Hardware-accelerated OpenGL ES 2.0 3D studio backdrop rendered on a dedicated background
 * GL thread via [TextureView]:
 * - Zero main/UI thread blocking and zero Compose recompositions per frame.
 * - Renders at 0.35x resolution (~378x819 on FHD+, ~8.2x fewer fragments) with free
 *   hardware bilinear upscaling by HWUI/SurfaceFlinger.
 * - Lifecycle-aware & battery-friendly frame pacing:
 *   - `STATIC`: renders 1 frame on demand and sleeps (0% CPU/GPU).
 *   - `ACTIVE`: 30 FPS smooth meditative drift.
 *   - `REACTIVE`: 48 FPS while music is playing, 18 FPS while paused.
 *   - Pauses immediately on `ON_PAUSE` / screen-off.
 */
@Composable
internal actual fun PlatformStudio3DBackdrop(
    isDark: Boolean,
    accent: Color,
    shape: Abstract3DShape,
    motion: Abstract3DMotion,
    modifier: Modifier,
): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewHolder = remember { arrayOfNulls<Studio3DTextureView>(1) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewHolder[0]?.onHostResumed(true)
                Lifecycle.Event.ON_PAUSE -> viewHolder[0]?.onHostResumed(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewHolder[0]?.onHostResumed(false)
        }
    }

    val sceneIdx = when (shape) {
        Abstract3DShape.MONOLITH_CLUSTER -> 0
        Abstract3DShape.LIQUID_CLAY -> 1
        Abstract3DShape.SCULPTED_WAVES -> 2
        Abstract3DShape.ZEN_STONES -> 3
        Abstract3DShape.OBSIDIAN_ARCH -> 4
    }

    AndroidView(
        factory = { ctx ->
            Studio3DTextureView(ctx).also {
                viewHolder[0] = it
                it.updateParams(sceneIdx, motion, isDark, accent.red, accent.green, accent.blue)
            }
        },
        update = { view ->
            viewHolder[0] = view
            view.updateParams(sceneIdx, motion, isDark, accent.red, accent.green, accent.blue)
        },
        modifier = modifier,
    )
    return true
}

private class Studio3DTextureView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private val lock = Object()

    @Volatile private var sceneIdx: Int = 0
    @Volatile private var motionMode: Abstract3DMotion = Abstract3DMotion.REACTIVE
    @Volatile private var lightMode: Float = 0f
    @Volatile private var accentR: Float = 1f
    @Volatile private var accentG: Float = 0.82f
    @Volatile private var accentB: Float = 0.34f
    @Volatile private var lifecycleResumed: Boolean = true
    @Volatile private var dirty: Boolean = true
    @Volatile private var bufW: Int = 360
    @Volatile private var bufH: Int = 640

    private var renderThread: GLRenderThread? = null

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    fun updateParams(
        scene: Int,
        motion: Abstract3DMotion,
        isDark: Boolean,
        r: Float,
        g: Float,
        b: Float,
    ) {
        val nextLight = if (isDark) 0f else 1f
        val changed = scene != sceneIdx ||
            motion != motionMode ||
            nextLight != lightMode ||
            r != accentR || g != accentG || b != accentB
        sceneIdx = scene
        motionMode = motion
        lightMode = nextLight
        accentR = r
        accentG = g
        accentB = b
        if (changed) {
            synchronized(lock) {
                dirty = true
                lock.notifyAll()
            }
        }
    }

    fun onHostResumed(resumed: Boolean) {
        synchronized(lock) {
            lifecycleResumed = resumed
            if (resumed) dirty = true
            lock.notifyAll()
        }
    }

    private fun computeScaledSize(w: Int, h: Int): Pair<Int, Int> {
        val sw = (w * 0.34f).toInt().coerceIn(220, 440)
        val sh = (h * 0.34f).toInt().coerceIn(220, 820)
        return sw to sh
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val (sw, sh) = computeScaledSize(width, height)
        surface.setDefaultBufferSize(sw, sh)
        bufW = sw
        bufH = sh
        dirty = true
        val t = GLRenderThread(surface)
        renderThread = t
        t.start()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val (sw, sh) = computeScaledSize(width, height)
        surface.setDefaultBufferSize(sw, sh)
        synchronized(lock) {
            bufW = sw
            bufH = sh
            dirty = true
            lock.notifyAll()
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val t = renderThread
        renderThread = null
        t?.requestStop()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private inner class GLRenderThread(private val surfaceTexture: SurfaceTexture) : Thread("KanarivStudio3DGL") {
        @Volatile private var running = true

        fun requestStop() {
            running = false
            synchronized(lock) { lock.notifyAll() }
            try {
                join(250L)
            } catch (_: InterruptedException) {
            }
        }

        override fun run() {
            var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
            var context: EGLContext = EGL14.EGL_NO_CONTEXT
            var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
            var program = 0
            try {
                display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                if (display == EGL14.EGL_NO_DISPLAY) return
                val version = IntArray(2)
                if (!EGL14.eglInitialize(display, version, 0, version, 1)) return

                val cfgAttribs = intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 0,
                    EGL14.EGL_DEPTH_SIZE, 0,
                    EGL14.EGL_STENCIL_SIZE, 0,
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numCfg = IntArray(1)
                if (!EGL14.eglChooseConfig(display, cfgAttribs, 0, configs, 0, 1, numCfg, 0) || numCfg[0] <= 0) return
                val config = configs[0] ?: return

                val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
                if (context == EGL14.EGL_NO_CONTEXT) return

                eglSurface = EGL14.eglCreateWindowSurface(display, config, surfaceTexture, intArrayOf(EGL14.EGL_NONE), 0)
                if (eglSurface == EGL14.EGL_NO_SURFACE) return
                if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) return

                program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
                if (program == 0) return
                GLES20.glUseProgram(program)

                val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
                val vbuf = ByteBuffer.allocateDirect(quad.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .put(quad)
                vbuf.position(0)

                val aPos = GLES20.glGetAttribLocation(program, "aPos")
                GLES20.glEnableVertexAttribArray(aPos)
                GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vbuf)

                val uRes = GLES20.glGetUniformLocation(program, "uRes")
                val uTime = GLES20.glGetUniformLocation(program, "uTime")
                val uScene = GLES20.glGetUniformLocation(program, "uScene")
                val uAccent = GLES20.glGetUniformLocation(program, "uAccent")
                val uBass = GLES20.glGetUniformLocation(program, "uBass")
                val uMid = GLES20.glGetUniformLocation(program, "uMid")
                val uLightMode = GLES20.glGetUniformLocation(program, "uLightMode")

                var simTime = 2.4f
                var smoothBass = 0f
                var smoothMid = 0f
                var lastNs = System.nanoTime()
                var lastW = -1
                var lastH = -1

                while (running) {
                    val mode = motionMode
                    synchronized(lock) {
                        while (running && (!lifecycleResumed || (mode == Abstract3DMotion.STATIC && !dirty))) {
                            try {
                                lock.wait(500L)
                            } catch (_: InterruptedException) {
                                break
                            }
                            if (motionMode != Abstract3DMotion.STATIC) break
                        }
                        dirty = false
                    }
                    if (!running) break

                    val frameStartNs = System.nanoTime()
                    val dt = ((frameStartNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNs = frameStartNs

                    val curMode = motionMode
                    val playing = PlaybackTelemetry.isPlaying.value
                    if (curMode == Abstract3DMotion.REACTIVE) {
                        val sig = if (playing) PlaybackTelemetry.visualizerSignals.value else null
                        val bT = sig?.bassPunch?.coerceIn(0f, 1f) ?: 0f
                        val mT = sig?.midPunch?.coerceIn(0f, 1f) ?: 0f
                        smoothBass += (bT - smoothBass) * (dt * if (bT > smoothBass) 18f else 5.5f).coerceIn(0f, 1f)
                        smoothMid += (mT - smoothMid) * (dt * if (mT > smoothMid) 15f else 5.5f).coerceIn(0f, 1f)
                        simTime = (simTime + dt * (if (playing) 0.65f + smoothBass * 1.15f else 0.25f)) % (200f * PI.toFloat())
                    } else if (curMode == Abstract3DMotion.ACTIVE) {
                        smoothBass = 0f
                        smoothMid = 0f
                        simTime = (simTime + dt * 0.72f) % (200f * PI.toFloat())
                    } else {
                        smoothBass = 0f
                        smoothMid = 0f
                    }

                    val w = bufW
                    val h = bufH
                    if (w != lastW || h != lastH) {
                        GLES20.glViewport(0, 0, w, h)
                        lastW = w
                        lastH = h
                    }

                    GLES20.glUniform2f(uRes, w.toFloat(), h.toFloat())
                    GLES20.glUniform1f(uTime, simTime)
                    GLES20.glUniform1f(uScene, sceneIdx.toFloat())
                    GLES20.glUniform3f(uAccent, accentR, accentG, accentB)
                    GLES20.glUniform1f(uBass, smoothBass)
                    GLES20.glUniform1f(uMid, smoothMid)
                    GLES20.glUniform1f(uLightMode, lightMode)

                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    EGL14.eglSwapBuffers(display, eglSurface)

                    // Adaptive battery-conscious frame pacing
                    if (curMode != Abstract3DMotion.STATIC) {
                        val targetMs = when {
                            curMode == Abstract3DMotion.REACTIVE && playing -> 21L // ~48 FPS
                            curMode == Abstract3DMotion.ACTIVE -> 33L // 30 FPS
                            else -> 55L // ~18 FPS when paused in Reactive mode
                        }
                        val elapsedMs = (System.nanoTime() - frameStartNs) / 1_000_000L
                        val sleepMs = targetMs - elapsedMs
                        if (sleepMs > 1L) {
                            synchronized(lock) {
                                if (running && !dirty) {
                                    try {
                                        lock.wait(sleepMs)
                                    } catch (_: InterruptedException) {
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w("Studio3DGL", "GL render loop error", t)
            } finally {
                if (program != 0) GLES20.glDeleteProgram(program)
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                    EGL14.eglTerminate(display)
                }
            }
        }
    }
}

private fun compileShader(type: Int, src: String): Int {
    val shader = GLES20.glCreateShader(type)
    GLES20.glShaderSource(shader, src)
    GLES20.glCompileShader(shader)
    val ok = IntArray(1)
    GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
    if (ok[0] == 0) {
        Log.e("Studio3DGL", "Shader compile failed: " + GLES20.glGetShaderInfoLog(shader))
        GLES20.glDeleteShader(shader)
        return 0
    }
    return shader
}

private fun buildProgram(vs: String, fs: String): Int {
    val v = compileShader(GLES20.GL_VERTEX_SHADER, vs)
    if (v == 0) return 0
    val f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
    if (f == 0) {
        GLES20.glDeleteShader(v)
        return 0
    }
    val p = GLES20.glCreateProgram()
    GLES20.glAttachShader(p, v)
    GLES20.glAttachShader(p, f)
    GLES20.glLinkProgram(p)
    val ok = IntArray(1)
    GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
    GLES20.glDeleteShader(v)
    GLES20.glDeleteShader(f)
    if (ok[0] == 0) {
        Log.e("Studio3DGL", "Program link failed: " + GLES20.glGetProgramInfoLog(p))
        GLES20.glDeleteProgram(p)
        return 0
    }
    return p
}

private const val VERTEX_SHADER = """
attribute vec2 aPos;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

private const val FRAGMENT_SHADER = """
precision mediump float;
uniform vec2 uRes;
uniform float uTime;
uniform float uScene;
uniform vec3 uAccent;
uniform float uBass;
uniform float uMid;
uniform float uLightMode;

mat2 rot(float a) {
    float c = cos(a), s = sin(a);
    return mat2(c, -s, s, c);
}

float sdRoundBox(vec3 p, vec3 b, float r) {
    vec3 q = abs(p) - (b - vec3(r));
    return length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - r;
}

float sdCylinder(vec3 p, float h, float r) {
    vec2 d = abs(vec2(length(p.xz), p.y)) - vec2(r, h);
    return min(max(d.x, d.y), 0.0) + length(max(d, 0.0));
}

float sdTorus(vec3 p, vec2 t) {
    vec2 q = vec2(length(p.xz) - t.x, p.y);
    return length(q) - t.y;
}

float sdEllipsoid(vec3 p, vec3 r) {
    float k0 = length(p / r);
    float k1 = length(p / (r * r));
    return k0 * (k0 - 1.0) / k1;
}

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

vec3 getLight1Pos(float t, float bass) {
    if (uScene > 1.5 && uScene < 2.5) {
        return vec3(sin(t * 0.55) * 1.85, 0.88 + cos(t * 0.7) * 0.22 + bass * 0.22, 0.55 + cos(t * 0.45) * 0.55);
    }
    if (uScene > 2.5 && uScene < 3.5) {
        float r = 1.65 + bass * 0.18;
        return vec3(cos(t * 0.48 + 0.6) * r, 0.58 + sin(t * 0.62) * 0.22, sin(t * 0.48 + 0.6) * r * 0.65 + 0.25);
    }
    if (uScene > 3.5) {
        return vec3(1.18 + cos(t * 0.45) * 0.35, 0.88 + sin(t * 0.6) * 0.20 + bass * 0.14, 0.82 + sin(t * 0.45) * 0.35);
    }
    float r = 1.82 + bass * 0.20;
    return vec3(cos(t * 0.46 + 0.7) * r * 0.78, 0.96 + sin(t * 0.60) * 0.18 + bass * 0.14, 0.88 + sin(t * 0.46 + 0.7) * 0.48);
}

vec3 getLight2Pos(float t, float bass) {
    if (uScene > 1.5 && uScene < 2.5) {
        return vec3(-sin(t * 0.42 + 1.2) * 1.75, 0.72 + sin(t * 0.52) * 0.18 + bass * 0.16, -0.45 + sin(t * 0.38) * 0.45);
    }
    if (uScene > 2.5 && uScene < 3.5) {
        float r = 1.55 + bass * 0.16;
        return vec3(-cos(t * 0.42 + 0.4) * r, -0.22 + cos(t * 0.55) * 0.20, 0.85 + sin(t * 0.42 + 0.4) * 0.42);
    }
    if (uScene > 3.5) {
        return vec3(-1.35 + sin(t * 0.40) * 0.25, 0.35 + cos(t * 0.55) * 0.20, 1.05 + cos(t * 0.40) * 0.28);
    }
    float r = 1.88 + bass * 0.18;
    return vec3(-cos(t * 0.40 + 0.4) * r * 0.76, -0.32 + cos(t * 0.54) * 0.18, 1.02 + sin(t * 0.40 + 0.4) * 0.40);
}

vec2 mapScene(vec3 p) {
    float floorD = p.y + 1.68;
    // Fast bounding-sphere early-out skips complex sculpture SDFs on empty studio void rays
    float boundD = length(p) - 2.65;
    if (boundD > 0.35) {
        return vec2(min(floorD, boundD), 0.0);
    }

    float t = uTime;
    float b = uBass;
    vec2 res = vec2(floorD, 0.0);
    float d = 100.0;
    float matId = 1.0;

    if (uScene < 0.5) {
        vec3 p1 = p - vec3(0.0, 0.14 + sin(t * 0.55) * 0.06 + b * 0.07, 0.0);
        p1.xz = rot(0.62 + t * 0.14) * p1.xz;
        p1.xy = rot(0.30 + sin(t * 0.35) * 0.05) * p1.xy;
        float c1 = sdRoundBox(p1, vec3(0.50 + b * 0.035), 0.022);

        vec3 p2 = p - vec3(-1.12, 1.06 + cos(t * 0.62) * 0.06 + b * 0.05, -0.42);
        p2.xz = rot(-0.45 - t * 0.18) * p2.xz;
        p2.yz = rot(0.36) * p2.yz;
        float c2 = sdRoundBox(p2, vec3(0.35), 0.02);

        vec3 p3 = p - vec3(0.68, -0.96 + sin(t * 0.48 + 1.5) * 0.04, 0.16);
        p3.xy = rot(0.46 + sin(t * 0.3) * 0.04) * p3.xy;
        p3.xz = rot(0.35 + t * 0.10) * p3.xz;
        float c3 = sdRoundBox(p3, vec3(0.34), 0.02);

        vec3 p4 = p - vec3(1.12, 0.54 + cos(t * 0.7) * 0.05, -0.48);
        p4.xy = rot(-0.30) * p4.xy;
        p4.yz = rot(0.24 + t * 0.12) * p4.yz;
        float cy1 = sdCylinder(p4, 0.30, 0.13);

        vec3 p5 = p - vec3(-0.62, -1.04 + sin(t * 0.6 + 2.0) * 0.05, 0.54);
        p5.xy = rot(0.52) * p5.xy;
        p5.xz = rot(-0.22) * p5.xz;
        float cy2 = sdCylinder(p5, 0.28, 0.12);

        float cubes = min(c1, min(c2, c3));
        float cyls = min(cy1, cy2);
        if (cubes < cyls) { d = cubes; matId = 1.0; }
        else { d = cyls; matId = 2.0; }
    } else if (uScene < 1.5) {
        vec3 q = p - vec3(0.0, 0.12, 0.0);
        q.xz = rot(t * 0.22) * q.xz;
        float s1 = length(q - vec3(0.0, sin(t * 0.7) * 0.12, 0.0)) - (0.58 + b * 0.09);
        float s2 = length(q - vec3(cos(t * 0.85) * 0.68, 0.44 + sin(t * 0.6) * 0.18, sin(t * 0.75) * 0.52)) - (0.40 + b * 0.05);
        float s3 = length(q - vec3(-cos(t * 0.65) * 0.64, -0.40 + cos(t * 0.8) * 0.15, -sin(t * 0.6) * 0.46)) - (0.44 + b * 0.06);
        float s4 = length(q - vec3(sin(t * 0.9) * 0.48, -0.08, cos(t * 0.95) * 0.62)) - 0.34;
        d = smin(smin(s1, s2, 0.40), smin(s3, s4, 0.40), 0.36);
        matId = 1.0;
    } else if (uScene < 2.5) {
        vec3 q = p;
        q.yz = rot(0.26) * q.yz;
        float wave = sin(q.x * 1.45 + t * 0.85) * 0.24 * (1.0 + b * 0.55)
                   + cos(q.z * 1.35 - t * 0.65) * 0.20 * (1.0 + b * 0.40)
                   + sin((q.x + q.z) * 2.1 + t * 1.1) * 0.07;
        float sheet = abs(q.y + 0.36 - wave) - 0.13;
        float slab = sdRoundBox(q - vec3(0.0, -0.34, 0.0), vec3(2.25, 0.95, 1.75), 0.26);
        d = max(sheet, slab);
        matId = 1.0;
    } else if (uScene < 3.5) {
        vec3 q = p;
        q.xz = rot(t * 0.16) * q.xz;
        float st1 = sdEllipsoid(q - vec3(0.0, -1.18, 0.0), vec3(0.84, 0.28, 0.70));
        vec3 q2 = q - vec3(0.05 * sin(t * 0.6), -0.52 + b * 0.06, 0.02);
        q2.xy = rot(0.06 * sin(t * 0.5)) * q2.xy;
        float st2 = sdEllipsoid(q2, vec3(0.64, 0.24, 0.54));
        vec3 q3 = q - vec3(-0.06 * cos(t * 0.7), 0.08 + b * 0.12, -0.02);
        q3.xy = rot(-0.07 * cos(t * 0.6)) * q3.xy;
        float st3 = sdEllipsoid(q3, vec3(0.46, 0.21, 0.40));
        vec3 q4 = q - vec3(0.04 * sin(t * 0.8), 0.62 + b * 0.18, 0.03);
        float st4 = sdEllipsoid(q4, vec3(0.28, 0.17, 0.25));
        d = min(min(st1, st2), min(st3, st4));
        matId = (st2 < st1 && st2 < st3) ? 2.0 : 1.0;
    } else {
        vec3 q = p - vec3(0.0, -0.10, 0.0);
        q.xz = rot(0.28 + sin(t * 0.22) * 0.18) * q.xz;
        vec3 qa = q - vec3(0.0, -0.22, 0.0);
        qa.yz = rot(1.5708) * qa.yz;
        float arch = sdTorus(qa, vec2(1.04, 0.20));
        arch = max(arch, -(q.y + 1.02));
        vec3 qb = q - vec3(0.0, 0.06 + sin(t * 0.7) * 0.08 + b * 0.10, 0.0);
        float core = length(qb) - (0.33 + b * 0.04);
        vec3 qc = q - vec3(-1.18, -0.94, 0.76);
        float pillar = sdRoundBox(qc, vec3(0.22, 0.48, 0.22), 0.04);
        float geom = min(arch, pillar);
        if (core < geom) { d = core; matId = 2.0; }
        else { d = geom; matId = 1.0; }
    }

    if (d < res.x) res = vec2(d, matId);
    return res;
}

vec3 calcNormal(vec3 p) {
    vec2 e = vec2(0.004, -0.004);
    return normalize(
        e.xyy * mapScene(p + e.xyy).x +
        e.yyx * mapScene(p + e.yyx).x +
        e.yxy * mapScene(p + e.yxy).x +
        e.xxx * mapScene(p + e.xxx).x
    );
}

float softShadow(vec3 ro, vec3 rd, float maxT) {
    float res = 1.0;
    float t = 0.05;
    for (int i = 0; i < 10; i++) {
        float h = mapScene(ro + rd * t).x;
        res = min(res, 6.5 * h / t);
        t += clamp(h, 0.05, 0.35);
        if (res < 0.02 || t > maxT) break;
    }
    return clamp(res, 0.0, 1.0);
}

float calcAO(vec3 p, vec3 n) {
    float d1 = mapScene(p + n * 0.08).x;
    float d2 = mapScene(p + n * 0.24).x;
    return clamp(1.0 - 1.5 * ((0.08 - d1) + 0.55 * (0.24 - d2)), 0.0, 1.0);
}

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

void main() {
    vec2 uv = (gl_FragCoord.xy - 0.5 * uRes) / min(uRes.x, uRes.y);
    float t = uTime;
    float bass = uBass;
    float mid = uMid;

    vec3 ro = vec3(0.0, 0.10, 4.55);
    vec3 ta = vec3(0.0, -0.06, 0.0);
    vec3 ww = normalize(ta - ro);
    vec3 uu = normalize(cross(ww, vec3(0.0, 1.0, 0.0)));
    vec3 vv = cross(uu, ww);
    vec3 rd = normalize(uv.x * uu + uv.y * vv + 1.55 * ww);

    vec3 l1Pos = getLight1Pos(t, bass);
    vec3 l2Pos = getLight2Pos(t, bass);
    float orb1R = 0.16 + bass * 0.035;
    float orb2R = 0.14 + mid * 0.03;

    vec3 bgDark = mix(vec3(0.055, 0.085, 0.115), vec3(0.09, 0.135, 0.175), clamp(uv.y * 0.5 + 0.65, 0.0, 1.0));
    vec3 bgLight = mix(vec3(0.84, 0.87, 0.91), vec3(0.94, 0.95, 0.97), clamp(uv.y * 0.5 + 0.65, 0.0, 1.0));
    vec3 bg = mix(bgDark, bgLight, uLightMode);

    float dist = 0.0;
    float hitMat = -1.0;
    for (int i = 0; i < 36; i++) {
        vec3 p = ro + rd * dist;
        vec2 sc = mapScene(p);
        float dOrb1 = length(p - l1Pos) - orb1R;
        float dOrb2 = length(p - l2Pos) - orb2R;
        float dMin = min(sc.x, min(dOrb1, dOrb2));
        if (dMin < 0.006) {
            if (dOrb1 <= sc.x && dOrb1 <= dOrb2) hitMat = 10.0;
            else if (dOrb2 <= sc.x) hitMat = 11.0;
            else hitMat = sc.y;
            break;
        }
        dist += dMin;
        if (dist > 12.0) break;
    }

    vec3 col = bg;
    vec3 lightCol1 = mix(uAccent, vec3(1.0, 0.95, 0.72), 0.28);
    vec3 lightCol2 = mix(uAccent, vec3(1.0, 0.86, 0.52), 0.15);
    float lightBoost = 1.0 + bass * 0.65 + mid * 0.25;

    if (hitMat >= 9.5) {
        vec3 coreCol = mix(uAccent, vec3(1.0, 0.98, 0.86), 0.62);
        col = coreCol * (1.25 + bass * 0.35);
    } else if (hitMat >= 0.0) {
        vec3 p = ro + rd * dist;
        vec3 n = calcNormal(p);
        float ao = calcAO(p, n);

        vec3 baseAlbedo;
        float roughness = 0.78;
        if (hitMat < 0.5) {
            baseAlbedo = mix(vec3(0.075, 0.105, 0.135), vec3(0.86, 0.89, 0.93), uLightMode);
            roughness = 0.85;
        } else if (hitMat < 1.5) {
            baseAlbedo = mix(vec3(0.24, 0.27, 0.31), vec3(0.74, 0.77, 0.82), uLightMode);
            roughness = 0.72;
        } else {
            baseAlbedo = mix(vec3(0.09, 0.095, 0.11), vec3(0.32, 0.35, 0.40), uLightMode);
            roughness = 0.55;
        }

        vec3 skyDir = normalize(vec3(-0.55, 0.85, 0.5));
        float skyDiff = max(dot(n, skyDir), 0.0);
        vec3 skyCol = mix(vec3(0.16, 0.24, 0.33), vec3(0.85, 0.90, 0.96), uLightMode);
        col = baseAlbedo * (skyCol * (0.34 + 0.55 * skyDiff)) * ao;

        vec3 toL1 = l1Pos - p;
        float d1 = length(toL1);
        vec3 dir1 = toL1 / max(d1, 0.001);
        float diff1 = max(dot(n, dir1), 0.0);
        if (diff1 > 0.01) {
            float atten1 = (2.1 * lightBoost) / (1.0 + 0.65 * d1 * d1);
            float sh1 = softShadow(p + n * 0.025, dir1, d1 - orb1R - 0.02);
            vec3 h1 = normalize(dir1 - rd);
            float spec1 = pow(max(dot(n, h1), 0.0), mix(14.0, 32.0, 1.0 - roughness)) * 0.32;
            col += (baseAlbedo * diff1 + spec1) * lightCol1 * atten1 * sh1;
        }

        vec3 toL2 = l2Pos - p;
        float d2 = length(toL2);
        vec3 dir2 = toL2 / max(d2, 0.001);
        float diff2 = max(dot(n, dir2), 0.0);
        if (diff2 > 0.01) {
            float atten2 = (1.85 * lightBoost) / (1.0 + 0.72 * d2 * d2);
            float sh2 = softShadow(p + n * 0.025, dir2, d2 - orb2R - 0.02);
            vec3 h2 = normalize(dir2 - rd);
            float spec2 = pow(max(dot(n, h2), 0.0), mix(14.0, 32.0, 1.0 - roughness)) * 0.28;
            col += (baseAlbedo * diff2 + spec2) * lightCol2 * atten2 * sh2;
        }

        float fres = pow(1.0 - max(dot(n, -rd), 0.0), 3.0);
        col += mix(vec3(0.14, 0.22, 0.30), vec3(1.0), uLightMode) * fres * 0.14 * ao;

        float fog = 1.0 - exp(-0.014 * dist * dist);
        col = mix(col, bg, clamp(fog, 0.0, 1.0));
    }

    float t1 = dot(l1Pos - ro, rd);
    if (t1 > 0.0 && (hitMat < 0.0 || t1 < dist + 0.25)) {
        float dLine1 = length(ro + rd * t1 - l1Pos);
        col += lightCol1 * exp(-dLine1 * 5.2) * (0.36 + bass * 0.32);
    }
    float t2 = dot(l2Pos - ro, rd);
    if (t2 > 0.0 && (hitMat < 0.0 || t2 < dist + 0.25)) {
        float dLine2 = length(ro + rd * t2 - l2Pos);
        col += lightCol2 * exp(-dLine2 * 5.2) * (0.32 + mid * 0.28);
    }

    col = col / (col + vec3(0.92));
    col = pow(max(col, 0.0), vec3(0.4545));
    float grain = (hash21(gl_FragCoord.xy) - 0.5) * 0.018;
    col += grain;

    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
