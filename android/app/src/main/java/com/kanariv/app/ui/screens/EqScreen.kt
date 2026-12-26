package com.kanariv.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kanariv.app.ui.components.GlassSurface
import com.kanariv.app.ui.components.KanarivBackdrop
import com.kanariv.app.ui.state.CrossfeedPreset
import com.kanariv.app.ui.state.DspState
import com.kanariv.app.ui.state.PreviewFixtures
import com.kanariv.app.ui.theme.KanarivTheme
import com.kanariv.app.ui.theme.LocalKanarivTokens
import kotlin.math.abs

private val EQ_LABELS = listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

/**
 * Callbacks emitted by [EqScreen].
 */
interface EqActions {
    fun onBack()
    fun onToggleEqEnabled()
    fun onToggleCurveMode()
    fun onSelectPreset(name: String)
    fun onSetPreamp(db: Float)
    fun onSetBand(index: Int, db: Float)
    fun onToggleParametric()
    fun onSetBalance(value: Float)
    fun onSetSpeed(rate: Float)
    fun onSetMono(mono: Boolean)
    fun onCycleCrossfeed()
    fun onToggleLimiter()
}

/**
 * Independent EQ & DSP screen opened from Now Playing's EQ button.
 * Combines Panini 2's curve/sliders toggle + Mist veil when disabled with
 * Kanariv's Parametric EQ, WSOLA speed, balance, mono, crossfeed, and limiter.
 */
@Composable
fun EqScreen(
    dsp: DspState,
    actions: EqActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var activeTab by remember { mutableIntStateOf(0) } // 0=Graphic, 1=Parametric, 2=Output
    var presetMenuOpen by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header
        GlassSurface(shape = RoundedCornerShape(0.dp), isDock = true) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 8.dp),
            ) {
                IconButton(onClick = actions::onBack) {
                    Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back", tint = tokens.textPrimary)
                }
                Text("EQ & DSP", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                Surface(
                    onClick = actions::onToggleEqEnabled,
                    shape = CircleShape,
                    color = if (dsp.eqEnabled) tokens.accent else tokens.pillBackground,
                ) {
                    Text(
                        text = if (dsp.eqEnabled) "ON" else "OFF",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (dsp.eqEnabled) tokens.onAccent else tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = tokens.pillBorder)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Preset picker
            Box {
                GlassSurface(
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clickable { presetMenuOpen = true },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                    ) {
                        Text("Preset: ${dsp.selectedPreset}", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Select preset", tint = tokens.textMuted)
                    }
                }
                DropdownMenu(expanded = presetMenuOpen, onDismissRequest = { presetMenuOpen = false }) {
                    dsp.presets.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(preset) },
                            onClick = {
                                presetMenuOpen = false
                                actions.onSelectPreset(preset)
                            },
                        )
                    }
                }
            }

            // Segmented sub-tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.pillBackground)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf("Graphic", "Parametric", "Output").forEachIndexed { i, label ->
                    val selected = activeTab == i
                    Surface(
                        onClick = { activeTab = i },
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) tokens.accent else androidx.compose.ui.graphics.Color.Transparent,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (selected) tokens.onAccent else tokens.textPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }

        // Scrollable tab content
        Box(modifier = Modifier.weight(1f)) {
            when (activeTab) {
                0 -> GraphicEqTab(dsp, actions)
                1 -> ParametricEqTab(dsp, actions)
                else -> OutputDspTab(dsp, actions)
            }
        }

        // Footer
        GlassSurface(shape = RoundedCornerShape(0.dp), isDock = true) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 16.dp),
            ) {
                Text("Series DSP · Lock-free", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                if (activeTab == 0) {
                    Surface(onClick = actions::onToggleCurveMode, shape = CircleShape, color = tokens.pillBackground) {
                        Text(
                            text = if (dsp.curveMode) "Sliders" else "Curve",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textPrimary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GraphicEqTab(dsp: DspState, actions: EqActions) {
    val tokens = LocalKanarivTokens.current
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("-15 dB", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                Text("Preamp ${"%.1f".format(dsp.preampDb)} dB", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                Text("+15 dB", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
            }
            Slider(
                value = dsp.preampDb,
                onValueChange = actions::onSetPreamp,
                valueRange = -15f..15f,
            )

            if (dsp.curveMode) {
                GlassSurface(
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp),
                ) {
                    Column(
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                    ) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            val midY = size.height / 2f
                            drawLine(
                                color = tokens.textMuted.copy(alpha = 0.25f),
                                start = Offset(0f, midY),
                                end = Offset(size.width, midY),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)),
                            )
                            val count = dsp.graphicBandsDb.size.coerceAtLeast(1)
                            val stepX = if (count > 1) size.width / (count - 1) else size.width
                            val path = Path()
                            dsp.graphicBandsDb.forEachIndexed { i, db ->
                                val x = i * stepX
                                val y = midY - (db / 12f) * (size.height * 0.42f)
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                drawCircle(color = tokens.accent, radius = 6.dp.toPx(), center = Offset(x, y))
                            }
                            drawPath(
                                path = path,
                                color = tokens.accent,
                                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            EQ_LABELS.forEach { freq ->
                                Text(freq, style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                            }
                        }
                    }
                }
            } else {
                dsp.graphicBandsDb.forEachIndexed { index, db ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = EQ_LABELS.getOrElse(index) { "" },
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textMuted,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(32.dp),
                        )
                        Slider(
                            value = db,
                            onValueChange = { actions.onSetBand(index, it) },
                            valueRange = -12f..12f,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${if (db > 0f) "+" else ""}${"%.1f".format(db)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textPrimary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(38.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Panini-style Mist veil when EQ is switched off
        if (!dsp.eqEnabled) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.scrimBase.copy(alpha = 0.68f))
                    .padding(bottom = 48.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = tokens.pillBackground,
                ) {
                    Text(
                        "EQ bypassed",
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ParametricEqTab(dsp: DspState, actions: EqActions) {
    val tokens = LocalKanarivTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Series Parametric EQ", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                Switch(checked = dsp.parametricEnabled, onCheckedChange = { actions.onToggleParametric() })
            }
        }
        dsp.parametricBands.forEach { band ->
            GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Band ${band.index + 1} · ${band.type}", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                        Text("${band.freqHz.toInt()} Hz · ${"%.1f".format(band.gainDb)} dB", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                    }
                    Text("Q: ${"%.2f".format(band.q)}", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                }
            }
        }
    }
}

@Composable
private fun OutputDspTab(dsp: DspState, actions: EqActions) {
    val tokens = LocalKanarivTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                val balLabel = when {
                    abs(dsp.balance) < 0.02f -> "Center"
                    dsp.balance < 0f -> "L ${(abs(dsp.balance) * 100).toInt()}%"
                    else -> "R ${(dsp.balance * 100).toInt()}%"
                }
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Balance", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                    Text(balLabel, style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                }
                Slider(value = dsp.balance, onValueChange = actions::onSetBalance, valueRange = -1f..1f)
            }
        }

        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("WSOLA Speed", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                    Text("${"%.2f".format(dsp.speed)}x", style = MaterialTheme.typography.labelMedium, color = tokens.accent)
                }
                Slider(value = dsp.speed, onValueChange = actions::onSetSpeed, valueRange = 0.5f..2.0f)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(tokens.pillBackground)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("Stereo" to false, "Mono" to true).forEach { (label, mono) ->
                val selected = dsp.mono == mono
                Surface(
                    onClick = { actions.onSetMono(mono) },
                    shape = RoundedCornerShape(9.dp),
                    color = if (selected) tokens.accent else androidx.compose.ui.graphics.Color.Transparent,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) tokens.onAccent else tokens.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                }
            }
        }

        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable(onClick = actions::onCycleCrossfeed)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) {
                Text("Crossfeed (bs2b)", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                Text(dsp.crossfeed.label, style = MaterialTheme.typography.labelMedium, color = tokens.accent)
            }
        }

        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Soft Limiter", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                Switch(checked = dsp.limiterEnabled, onCheckedChange = { actions.onToggleLimiter() })
            }
        }
    }
}

private val NoOpEqActions = object : EqActions {
    override fun onBack() = Unit
    override fun onToggleEqEnabled() = Unit
    override fun onToggleCurveMode() = Unit
    override fun onSelectPreset(name: String) = Unit
    override fun onSetPreamp(db: Float) = Unit
    override fun onSetBand(index: Int, db: Float) = Unit
    override fun onToggleParametric() = Unit
    override fun onSetBalance(value: Float) = Unit
    override fun onSetSpeed(rate: Float) = Unit
    override fun onSetMono(mono: Boolean) = Unit
    override fun onCycleCrossfeed() = Unit
    override fun onToggleLimiter() = Unit
}

@Preview(name = "EQ Screen - Dark", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun EqScreenPreview() {
    KanarivTheme {
        Box {
            KanarivBackdrop(null, "Echoes in Glass")
            EqScreen(PreviewFixtures.sampleState.dsp, NoOpEqActions)
        }
    }
}
