package com.kanariv.shared.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.kanariv.shared.ui.components.GlassIconPill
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.state.DspState
import com.kanariv.shared.ui.state.ParametricBand
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private val EQ_LABELS = listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
private val PARAMETRIC_TYPES = listOf("peaking", "low_shelf", "high_shelf", "low_pass", "high_pass")

/**
 * Callbacks emitted by [EqScreen].
 */
interface EqActions {
    fun onBack()
    fun onOpenMenu() {}
    fun onToggleEqEnabled()
    fun onToggleCurveMode()
    fun onSelectPreset(name: String)
    fun onSavePreset(name: String)
    fun onDeletePreset(name: String)
    fun onResetGraphic()
    fun onSetPreamp(db: Float)
    fun onSetBand(index: Int, db: Float)
    fun onToggleParametric()
    fun onAddParametricBand()
    fun onUpdateParametricBand(index: Int, band: ParametricBand)
    fun onRemoveParametricBand(index: Int)
    fun onSetBalance(value: Float)
    fun onSetSpeed(rate: Float)
    fun onSetMono(mono: Boolean)
    fun onCycleCrossfeed()
    fun onToggleLimiter()
}

/**
 * Independent EQ & DSP screen opened from Now Playing's EQ button.
 * Supports Preset CRUD (Load/Save/Delete), directly interactive Graphic EQ Curve & Sliders,
 * full Parametric EQ band editing, and Output DSP (WSOLA speed, balance, mono, bs2b, limiter).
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
    var showSavePresetDialog by remember { mutableStateOf(false) }

    if (showSavePresetDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text("Save EQ Preset") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) actions.onSavePreset(trimmed)
                    showSavePresetDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSavePresetDialog = false }) { Text("Cancel") } },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Floating Glass Header (consistent with Settings / Queue / Library)
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(horizontal = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassIconPill(modifier = Modifier.size(38.dp)) {
                        IconButton(onClick = actions::onBack) {
                            Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                        }
                    }
                    Text("EQ & DSP", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = if (dsp.eqEnabled) tokens.accent else null,
                        onClick = actions::onToggleEqEnabled,
                        modifier = Modifier.height(36.dp),
                    ) {
                        Text(
                            text = if (dsp.eqEnabled) "ON" else "OFF",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                    }
                    GlassIconPill(modifier = Modifier.size(38.dp)) {
                        IconButton(onClick = actions::onOpenMenu) {
                            Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = tokens.textPrimary, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Preset picker + Save / Delete controls
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    GlassSurface(
                        shape = tokens.pillShape,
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
                GlassIconPill(modifier = Modifier.size(44.dp)) {
                    IconButton(onClick = { showSavePresetDialog = true }) {
                        Icon(Icons.Rounded.Save, contentDescription = "Save EQ preset", tint = tokens.accent, modifier = Modifier.size(20.dp))
                    }
                }
                if (dsp.selectedPreset.isNotBlank() && dsp.selectedPreset in dsp.presets) {
                    GlassIconPill(modifier = Modifier.size(44.dp)) {
                        IconButton(onClick = { actions.onDeletePreset(dsp.selectedPreset) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete preset", tint = tokens.textMuted, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            // Glass segmented sub-tabs
            GlassSurface(
                shape = tokens.pillShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("Graphic", "Parametric", "Output").forEachIndexed { i, label ->
                        val selected = activeTab == i
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (selected) tokens.accent else null,
                            onClick = { activeTab = i },
                            modifier = Modifier.weight(1f).height(34.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (selected) tokens.accent else tokens.textPrimary,
                                textAlign = TextAlign.Center,
                            )
                        }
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

        // Floating Glass Footer
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 14.dp),
            ) {
                Text("Series DSP · Lock-free", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                if (activeTab == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassSurface(
                            shape = tokens.pillShape,
                            onClick = actions::onResetGraphic,
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text(
                                text = "Flat",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textMuted,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = tokens.accent,
                            onClick = actions::onToggleCurveMode,
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text(
                                text = if (dsp.curveMode) "Sliders" else "Curve",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.accent,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GraphicEqTab(dsp: DspState, actions: EqActions) {
    val tokens = LocalKanarivTokens.current
    val curvePath = remember { Path() }
    val fillPath = remember { Path() }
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
                Text(
                    text = "Preamp ${formatDecimal(dsp.preampDb, 1, signed = true)} dB",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textPrimary,
                    modifier = Modifier.clickable { actions.onSetPreamp(0f) },
                )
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
                        .height(250.dp),
                ) {
                    Column(
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                    ) {
                        val bandCount = dsp.graphicBandsDb.size.coerceAtLeast(1)
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .pointerInput(bandCount, actions) {
                                    detectTapGestures { offset ->
                                        if (size.width > 0 && size.height > 0) {
                                            val idx = ((offset.x / size.width) * (bandCount - 1)).roundToInt().coerceIn(0, bandCount - 1)
                                            val norm = 0.5f - (offset.y / size.height)
                                            val db = (norm / 0.42f * 12f).coerceIn(-12f, 12f)
                                            actions.onSetBand(idx, db)
                                        }
                                    }
                                }
                                .pointerInput(bandCount, actions) {
                                    detectDragGestures { change, _ ->
                                        change.consume()
                                        if (size.width > 0 && size.height > 0) {
                                            val idx = ((change.position.x / size.width) * (bandCount - 1)).roundToInt().coerceIn(0, bandCount - 1)
                                            val norm = 0.5f - (change.position.y / size.height)
                                            val db = (norm / 0.42f * 12f).coerceIn(-12f, 12f)
                                            actions.onSetBand(idx, db)
                                        }
                                    }
                                },
                        ) {
                            val midY = size.height / 2f
                            drawLine(
                                color = tokens.textMuted.copy(alpha = 0.25f),
                                start = Offset(0f, midY),
                                end = Offset(size.width, midY),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)),
                            )
                            val stepX = if (bandCount > 1) size.width / (bandCount - 1) else size.width
                            curvePath.reset()
                            fillPath.reset()
                            dsp.graphicBandsDb.forEachIndexed { i, db ->
                                val x = i * stepX
                                val y = midY - (db / 12f) * (size.height * 0.42f)
                                if (i == 0) {
                                    curvePath.moveTo(x, y)
                                    fillPath.moveTo(x, midY)
                                    fillPath.lineTo(x, y)
                                } else {
                                    curvePath.lineTo(x, y)
                                    fillPath.lineTo(x, y)
                                }
                            }
                            fillPath.lineTo((bandCount - 1) * stepX, midY)
                            fillPath.close()
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(tokens.accent.copy(alpha = 0.22f), tokens.accent.copy(alpha = 0.04f)),
                                ),
                            )
                            drawPath(
                                path = curvePath,
                                color = tokens.accent,
                                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                            )
                            dsp.graphicBandsDb.forEachIndexed { i, db ->
                                val x = i * stepX
                                val y = midY - (db / 12f) * (size.height * 0.42f)
                                drawCircle(color = tokens.accent, radius = 6.dp.toPx(), center = Offset(x, y))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            EQ_LABELS.forEach { freq ->
                                Text(freq, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                            }
                        }
                        Text(
                            text = "Drag directly on curve to sculpt bands",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted.copy(alpha = 0.7f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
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
                            text = formatDecimal(db, 1, signed = true),
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textPrimary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(42.dp).clickable { actions.onSetBand(index, 0f) },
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
                GlassSurface(
                    shape = tokens.pillShape,
                    isDock = true,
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

        dsp.parametricBands.forEachIndexed { idx, band ->
            // Logarithmic frequency slider: [20 Hz .. 20000 Hz] mapped onto [0f .. 1f]
            val logMin = ln(20.0)
            val logMax = ln(20000.0)
            val freqNorm = ((ln(band.freqHz.coerceIn(20f, 20000f).toDouble()) - logMin) / (logMax - logMin)).toFloat().coerceIn(0f, 1f)

            GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Band ${idx + 1}", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary)
                            GlassSurface(
                                shape = tokens.pillShape,
                                onClick = {
                                    val nextIdx = (PARAMETRIC_TYPES.indexOf(band.type.lowercase()) + 1) % PARAMETRIC_TYPES.size
                                    actions.onUpdateParametricBand(idx, band.copy(type = PARAMETRIC_TYPES[nextIdx]))
                                },
                            ) {
                                Text(
                                    text = band.type.replace('_', ' '),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.accent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = band.enabled,
                                onCheckedChange = { actions.onUpdateParametricBand(idx, band.copy(enabled = it)) },
                            )
                            IconButton(onClick = { actions.onRemoveParametricBand(idx) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove band", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Freq", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                        Text("${band.freqHz.roundToInt()} Hz", style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                    }
                    Slider(
                        value = freqNorm,
                        onValueChange = { norm ->
                            val hz = 20.0 * (20000.0 / 20.0).pow(norm.toDouble())
                            actions.onUpdateParametricBand(idx, band.copy(freqHz = hz.toFloat()))
                        },
                        valueRange = 0f..1f,
                    )

                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Gain", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                        Text("${formatDecimal(band.gainDb, 1, signed = true)} dB", style = MaterialTheme.typography.labelSmall, color = tokens.accent)
                    }
                    Slider(
                        value = band.gainDb,
                        onValueChange = { actions.onUpdateParametricBand(idx, band.copy(gainDb = it)) },
                        valueRange = -12f..12f,
                    )

                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Q", style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                        Text(formatDecimal(band.q, 2), style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                    }
                    Slider(
                        value = band.q,
                        onValueChange = { actions.onUpdateParametricBand(idx, band.copy(q = it)) },
                        valueRange = 0.2f..10f,
                    )
                }
            }
        }

        OutlinedButton(
            onClick = actions::onAddParametricBand,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add Parametric Band")
        }
        Spacer(Modifier.height(12.dp))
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
                    Text(
                        balLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.accent,
                        modifier = Modifier.clickable { actions.onSetBalance(0f) },
                    )
                }
                Slider(value = dsp.balance, onValueChange = actions::onSetBalance, valueRange = -1f..1f)
            }
        }

        GlassSurface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("WSOLA Speed", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                    Text(
                        "${formatDecimal(dsp.speed, 2)}x",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.accent,
                        modifier = Modifier.clickable { actions.onSetSpeed(1.0f) },
                    )
                }
                Slider(value = dsp.speed, onValueChange = actions::onSetSpeed, valueRange = 0.5f..2.0f)
            }
        }

        GlassSurface(
            shape = tokens.pillShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf("Stereo" to false, "Mono" to true).forEach { (label, mono) ->
                    val selected = dsp.mono == mono
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = if (selected) tokens.accent else null,
                        onClick = { actions.onSetMono(mono) },
                        modifier = Modifier.weight(1f).height(36.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (selected) tokens.accent else tokens.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }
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
