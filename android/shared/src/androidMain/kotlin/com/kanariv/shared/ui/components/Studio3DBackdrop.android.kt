package com.kanariv.shared.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import com.kanariv.shared.data.PlaybackTelemetry
import com.kanariv.shared.ui.theme.Abstract3DMotion
import com.kanariv.shared.ui.theme.Abstract3DShape
import kotlin.math.PI

@Composable
internal actual fun PlatformStudio3DBackdrop(
    isDark: Boolean,
    accent: Color,
    shape: Abstract3DShape,
    motion: Abstract3DMotion,
    modifier: Modifier,
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    return AgslStudio3DBackdrop(
        isDark = isDark,
        accent = accent,
        shape = shape,
        motion = motion,
        modifier = modifier,
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslStudio3DBackdrop(
    isDark: Boolean,
    accent: Color,
    shape: Abstract3DShape,
    motion: Abstract3DMotion,
    modifier: Modifier,
): Boolean {
    val shader = remember {
        runCatching { RuntimeShader(AGSL_STUDIO_3D_SHADER) }.getOrNull()
    } ?: return false
    val brush = remember(shader) { ShaderBrush(shader) }

    val timeHolder = remember { FloatArray(1) { 2.4f } }
    val energySmooth = remember { FloatArray(2) } // [0]=bass, [1]=mid
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(motion) {
        if (motion == Abstract3DMotion.STATIC) {
            energySmooth[0] = 0f
            energySmooth[1] = 0f
            frameTick++
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = nanos
                val reactive = motion == Abstract3DMotion.REACTIVE && PlaybackTelemetry.isPlaying.value
                val sig = if (reactive) PlaybackTelemetry.visualizerSignals.value else null
                val bTarget = sig?.bassPunch?.coerceIn(0f, 1f) ?: 0f
                val mTarget = sig?.midPunch?.coerceIn(0f, 1f) ?: 0f

                energySmooth[0] += (bTarget - energySmooth[0]) * (dt * if (bTarget > energySmooth[0]) 18f else 5.5f).coerceIn(0f, 1f)
                energySmooth[1] += (mTarget - energySmooth[1]) * (dt * if (mTarget > energySmooth[1]) 15f else 5.5f).coerceIn(0f, 1f)

                val spinBoost = if (reactive) 0.65f + energySmooth[0] * 1.15f else 0.72f
                timeHolder[0] = (timeHolder[0] + dt * spinBoost) % (200f * PI.toFloat())
                frameTick++
            }
        }
    }

    val sceneIdx = when (shape) {
        Abstract3DShape.MONOLITH_CLUSTER -> 0f
        Abstract3DShape.LIQUID_CLAY -> 1f
        Abstract3DShape.SCULPTED_WAVES -> 2f
        Abstract3DShape.ZEN_STONES -> 3f
        Abstract3DShape.OBSIDIAN_ARCH -> 4f
    }

    Canvas(modifier = modifier.clipToBounds()) {
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        shader.setFloatUniform("uRes", size.width, size.height)
        shader.setFloatUniform("uTime", timeHolder[0])
        shader.setFloatUniform("uScene", sceneIdx)
        shader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue)
        shader.setFloatUniform("uBass", energySmooth[0])
        shader.setFloatUniform("uMid", energySmooth[1])
        shader.setFloatUniform("uLightMode", if (isDark) 0f else 1f)
        drawRect(brush = brush)
    }
    return true
}

private val AGSL_STUDIO_3D_SHADER = """
uniform float2 uRes;
uniform float uTime;
uniform float uScene;
uniform float3 uAccent;
uniform float uBass;
uniform float uMid;
uniform float uLightMode;

float2x2 rot(float a) {
    float c = cos(a);
    float s = sin(a);
    return float2x2(c, -s, s, c);
}

float sdBox(float3 p, float3 b) {
    float3 q = abs(p) - b;
    return length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0);
}

float sdRoundBox(float3 p, float3 b, float r) {
    return sdBox(p, b - float3(r)) - r;
}

float sdCylinder(float3 p, float h, float r) {
    float2 d = abs(float2(length(p.xz), p.y)) - float2(r, h);
    return min(max(d.x, d.y), 0.0) + length(max(d, 0.0));
}

float sdTorus(float3 p, float2 t) {
    float2 q = float2(length(p.xz) - t.x, p.y);
    return length(q) - t.y;
}

float sdEllipsoid(float3 p, float3 r) {
    float k0 = length(p / r);
    float k1 = length(p / (r * r));
    return k0 * (k0 - 1.0) / k1;
}

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

float3 getLight1Pos(float t, float bass) {
    if (uScene > 1.5 && uScene < 2.5) {
        return float3(sin(t * 0.55) * 1.85, 0.88 + cos(t * 0.7) * 0.22 + bass * 0.22, 0.55 + cos(t * 0.45) * 0.55);
    }
    if (uScene > 2.5 && uScene < 3.5) {
        float r = 1.65 + bass * 0.18;
        return float3(cos(t * 0.48 + 0.6) * r, 0.58 + sin(t * 0.62) * 0.22, sin(t * 0.48 + 0.6) * r * 0.65 + 0.25);
    }
    if (uScene > 3.5) {
        return float3(1.18 + cos(t * 0.45) * 0.35, 0.88 + sin(t * 0.6) * 0.20 + bass * 0.14, 0.82 + sin(t * 0.45) * 0.35);
    }
    float r = 1.82 + bass * 0.20;
    return float3(cos(t * 0.46 + 0.7) * r * 0.78, 0.96 + sin(t * 0.60) * 0.18 + bass * 0.14, 0.88 + sin(t * 0.46 + 0.7) * 0.48);
}

float3 getLight2Pos(float t, float bass) {
    if (uScene > 1.5 && uScene < 2.5) {
        return float3(-sin(t * 0.42 + 1.2) * 1.75, 0.72 + sin(t * 0.52) * 0.18 + bass * 0.16, -0.45 + sin(t * 0.38) * 0.45);
    }
    if (uScene > 2.5 && uScene < 3.5) {
        float r = 1.55 + bass * 0.16;
        return float3(-cos(t * 0.42 + 0.4) * r, -0.22 + cos(t * 0.55) * 0.20, 0.85 + sin(t * 0.42 + 0.4) * 0.42);
    }
    if (uScene > 3.5) {
        return float3(-1.35 + sin(t * 0.40) * 0.25, 0.35 + cos(t * 0.55) * 0.20, 1.05 + cos(t * 0.40) * 0.28);
    }
    float r = 1.88 + bass * 0.18;
    return float3(-cos(t * 0.40 + 0.4) * r * 0.76, -0.32 + cos(t * 0.54) * 0.18, 1.02 + sin(t * 0.40 + 0.4) * 0.40);
}

float2 mapScene(float3 p) {
    float t = uTime;
    float b = uBass;
    float floorD = p.y + 1.68;
    float2 res = float2(floorD, 0.0);
    float d = 10000.0;
    float matId = 1.0;

    if (uScene < 0.5) {
        float3 p1 = p - float3(0.0, 0.14 + sin(t * 0.55) * 0.06 + b * 0.07, 0.0);
        p1.xz = rot(0.62 + t * 0.14) * p1.xz;
        p1.xy = rot(0.30 + sin(t * 0.35) * 0.05) * p1.xy;
        float c1 = sdRoundBox(p1, float3(0.50 + b * 0.035), 0.022);

        float3 p2 = p - float3(-1.12, 1.06 + cos(t * 0.62) * 0.06 + b * 0.05, -0.42);
        p2.xz = rot(-0.45 - t * 0.18) * p2.xz;
        p2.yz = rot(0.36) * p2.yz;
        float c2 = sdRoundBox(p2, float3(0.35), 0.02);

        float3 p3 = p - float3(0.68, -0.96 + sin(t * 0.48 + 1.5) * 0.04, 0.16);
        p3.xy = rot(0.46 + sin(t * 0.3) * 0.04) * p3.xy;
        p3.xz = rot(0.35 + t * 0.10) * p3.xz;
        float c3 = sdRoundBox(p3, float3(0.34), 0.02);

        float3 p4 = p - float3(1.12, 0.54 + cos(t * 0.7) * 0.05, -0.48);
        p4.xy = rot(-0.30) * p4.xy;
        p4.yz = rot(0.24 + t * 0.12) * p4.yz;
        float cy1 = sdCylinder(p4, 0.30, 0.13);

        float3 p5 = p - float3(-0.62, -1.04 + sin(t * 0.6 + 2.0) * 0.05, 0.54);
        p5.xy = rot(0.52) * p5.xy;
        p5.xz = rot(-0.22) * p5.xz;
        float cy2 = sdCylinder(p5, 0.28, 0.12);

        float cubes = min(c1, min(c2, c3));
        float cyls = min(cy1, cy2);
        if (cubes < cyls) { d = cubes; matId = 1.0; }
        else { d = cyls; matId = 2.0; }
    } else if (uScene < 1.5) {
        float3 q = p - float3(0.0, 0.12, 0.0);
        q.xz = rot(t * 0.22) * q.xz;
        float s1 = length(q - float3(0.0, sin(t * 0.7) * 0.12, 0.0)) - (0.58 + b * 0.09);
        float s2 = length(q - float3(cos(t * 0.85) * 0.68, 0.44 + sin(t * 0.6) * 0.18, sin(t * 0.75) * 0.52)) - (0.40 + b * 0.05);
        float s3 = length(q - float3(-cos(t * 0.65) * 0.64, -0.40 + cos(t * 0.8) * 0.15, -sin(t * 0.6) * 0.46)) - (0.44 + b * 0.06);
        float s4 = length(q - float3(sin(t * 0.9) * 0.48, -0.08, cos(t * 0.95) * 0.62)) - 0.34;
        d = smin(smin(s1, s2, 0.40), smin(s3, s4, 0.40), 0.36);
        matId = 1.0;
    } else if (uScene < 2.5) {
        float3 q = p;
        q.yz = rot(0.26) * q.yz;
        float wave = sin(q.x * 1.45 + t * 0.85) * 0.24 * (1.0 + b * 0.55)
                   + cos(q.z * 1.35 - t * 0.65) * 0.20 * (1.0 + b * 0.40)
                   + sin((q.x + q.z) * 2.1 + t * 1.1) * 0.07;
        float sheet = abs(q.y + 0.36 - wave) - 0.13;
        float slab = sdRoundBox(q - float3(0.0, -0.34, 0.0), float3(2.25, 0.95, 1.75), 0.26);
        d = max(sheet, slab);
        matId = 1.0;
    } else if (uScene < 3.5) {
        float3 q = p;
        q.xz = rot(t * 0.16) * q.xz;
        float st1 = sdEllipsoid(q - float3(0.0, -1.18, 0.0), float3(0.84, 0.28, 0.70));
        float3 q2 = q - float3(0.05 * sin(t * 0.6), -0.52 + b * 0.06, 0.02);
        q2.xy = rot(0.06 * sin(t * 0.5)) * q2.xy;
        float st2 = sdEllipsoid(q2, float3(0.64, 0.24, 0.54));
        float3 q3 = q - float3(-0.06 * cos(t * 0.7), 0.08 + b * 0.12, -0.02);
        q3.xy = rot(-0.07 * cos(t * 0.6)) * q3.xy;
        float st3 = sdEllipsoid(q3, float3(0.46, 0.21, 0.40));
        float3 q4 = q - float3(0.04 * sin(t * 0.8), 0.62 + b * 0.18, 0.03);
        float st4 = sdEllipsoid(q4, float3(0.28, 0.17, 0.25));
        d = min(min(st1, st2), min(st3, st4));
        matId = (st2 < st1 && st2 < st3) ? 2.0 : 1.0;
    } else {
        float3 q = p - float3(0.0, -0.10, 0.0);
        q.xz = rot(0.28 + sin(t * 0.22) * 0.18) * q.xz;
        float3 qa = q - float3(0.0, -0.22, 0.0);
        qa.yz = rot(1.5708) * qa.yz;
        float arch = sdTorus(qa, float2(1.04, 0.20));
        arch = max(arch, -(q.y + 1.02));
        float3 qb = q - float3(0.0, 0.06 + sin(t * 0.7) * 0.08 + b * 0.10, 0.0);
        float core = length(qb) - (0.33 + b * 0.04);
        float3 qc = q - float3(-1.18, -0.94, 0.76);
        float pillar = sdRoundBox(qc, float3(0.22, 0.48, 0.22), 0.04);
        float geom = min(arch, pillar);
        if (core < geom) { d = core; matId = 2.0; }
        else { d = geom; matId = 1.0; }
    }

    if (d < res.x) res = float2(d, matId);
    return res;
}

float3 calcNormal(float3 p) {
    float2 e = float2(0.0022, -0.0022);
    return normalize(
        e.xyy * mapScene(p + e.xyy).x +
        e.yyx * mapScene(p + e.yyx).x +
        e.yxy * mapScene(p + e.yxy).x +
        e.xxx * mapScene(p + e.xxx).x
    );
}

float softShadow(float3 ro, float3 rd, float maxT, float k) {
    float res = 1.0;
    float t = 0.035;
    for (int i = 0; i < 18; i++) {
        float h = mapScene(ro + rd * t).x;
        res = min(res, k * h / t);
        t += clamp(h, 0.025, 0.25);
        if (res < 0.01 || t > maxT) break;
    }
    return clamp(res, 0.0, 1.0);
}

float calcAO(float3 p, float3 n) {
    float occ = 0.0;
    float sca = 1.0;
    for (int i = 0; i < 4; i++) {
        float h = 0.045 + 0.14 * float(i);
        float d = mapScene(p + h * n).x;
        occ += (h - d) * sca;
        sca *= 0.65;
    }
    return clamp(1.0 - 1.55 * occ, 0.0, 1.0);
}

float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

half4 main(float2 fragCoord) {
    float2 uv = float2(fragCoord.x - 0.5 * uRes.x, 0.5 * uRes.y - fragCoord.y) / min(uRes.x, uRes.y);
    float t = uTime;
    float bass = uBass;
    float mid = uMid;

    float3 ro = float3(0.0, 0.10, 4.55);
    float3 ta = float3(0.0, -0.06, 0.0);
    float3 ww = normalize(ta - ro);
    float3 uu = normalize(cross(ww, float3(0.0, 1.0, 0.0)));
    float3 vv = cross(uu, ww);
    float3 rd = normalize(uv.x * uu + uv.y * vv + 1.55 * ww);

    float3 l1Pos = getLight1Pos(t, bass);
    float3 l2Pos = getLight2Pos(t, bass);
    float orb1R = 0.16 + bass * 0.035;
    float orb2R = 0.14 + mid * 0.03;

    float3 bgDark = mix(float3(0.055, 0.085, 0.115), float3(0.09, 0.135, 0.175), clamp(uv.y * 0.5 + 0.65, 0.0, 1.0));
    float3 bgLight = mix(float3(0.84, 0.87, 0.91), float3(0.94, 0.95, 0.97), clamp(uv.y * 0.5 + 0.65, 0.0, 1.0));
    float3 bg = mix(bgDark, bgLight, uLightMode);

    float dist = 0.0;
    float hitMat = -1.0;
    for (int i = 0; i < 56; i++) {
        float3 p = ro + rd * dist;
        float2 sc = mapScene(p);
        float dOrb1 = length(p - l1Pos) - orb1R;
        float dOrb2 = length(p - l2Pos) - orb2R;
        float dMin = min(sc.x, min(dOrb1, dOrb2));
        if (dMin < 0.003) {
            if (dOrb1 <= sc.x && dOrb1 <= dOrb2) hitMat = 10.0;
            else if (dOrb2 <= sc.x) hitMat = 11.0;
            else hitMat = sc.y;
            break;
        }
        dist += dMin;
        if (dist > 13.5) break;
    }

    float3 col = bg;
    float3 lightCol1 = mix(uAccent, float3(1.0, 0.95, 0.72), 0.28);
    float3 lightCol2 = mix(uAccent, float3(1.0, 0.86, 0.52), 0.15);
    float lightBoost = 1.0 + bass * 0.65 + mid * 0.25;

    if (hitMat >= 9.5) {
        float3 coreCol = mix(uAccent, float3(1.0, 0.98, 0.86), 0.62);
        col = coreCol * (1.25 + bass * 0.35);
    } else if (hitMat >= 0.0) {
        float3 p = ro + rd * dist;
        float3 n = calcNormal(p);
        float ao = calcAO(p, n);

        float3 baseAlbedo;
        float roughness = 0.78;
        if (hitMat < 0.5) {
            baseAlbedo = mix(float3(0.075, 0.105, 0.135), float3(0.86, 0.89, 0.93), uLightMode);
            roughness = 0.85;
        } else if (hitMat < 1.5) {
            baseAlbedo = mix(float3(0.24, 0.27, 0.31), float3(0.74, 0.77, 0.82), uLightMode);
            roughness = 0.72;
        } else {
            baseAlbedo = mix(float3(0.09, 0.095, 0.11), float3(0.32, 0.35, 0.40), uLightMode);
            roughness = 0.55;
        }

        float3 skyDir = normalize(float3(-0.55, 0.85, 0.5));
        float skyDiff = max(dot(n, skyDir), 0.0);
        float3 skyCol = mix(float3(0.16, 0.24, 0.33), float3(0.85, 0.90, 0.96), uLightMode);
        col = baseAlbedo * (skyCol * (0.34 + 0.55 * skyDiff)) * ao;

        float3 toL1 = l1Pos - p;
        float d1 = length(toL1);
        float3 dir1 = toL1 / max(d1, 0.001);
        float atten1 = (2.1 * lightBoost) / (1.0 + 0.65 * d1 * d1);
        float diff1 = max(dot(n, dir1), 0.0);
        float sh1 = softShadow(p + n * 0.018, dir1, d1 - orb1R - 0.02, 7.0);
        float3 h1 = normalize(dir1 - rd);
        float spec1 = pow(max(dot(n, h1), 0.0), mix(14.0, 36.0, 1.0 - roughness)) * 0.32;
        col += (baseAlbedo * diff1 + spec1) * lightCol1 * atten1 * sh1;

        float3 toL2 = l2Pos - p;
        float d2 = length(toL2);
        float3 dir2 = toL2 / max(d2, 0.001);
        float atten2 = (1.85 * lightBoost) / (1.0 + 0.72 * d2 * d2);
        float diff2 = max(dot(n, dir2), 0.0);
        float sh2 = softShadow(p + n * 0.018, dir2, d2 - orb2R - 0.02, 7.0);
        float3 h2 = normalize(dir2 - rd);
        float spec2 = pow(max(dot(n, h2), 0.0), mix(14.0, 36.0, 1.0 - roughness)) * 0.28;
        col += (baseAlbedo * diff2 + spec2) * lightCol2 * atten2 * sh2;

        float fres = pow(1.0 - max(dot(n, -rd), 0.0), 3.2);
        col += mix(float3(0.14, 0.22, 0.30), float3(1.0), uLightMode) * fres * 0.14 * ao;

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

    col = col / (col + float3(0.92));
    col = pow(max(col, 0.0), float3(0.4545));
    float grain = (hash21(fragCoord + fract(uTime) * 17.0) - 0.5) * 0.022;
    col += grain;

    return half4(clamp(col, 0.0, 1.0), 1.0);
}
"""
