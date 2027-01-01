package com.kanariv.shared.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kanariv.shared.data.AutoEqCatalog
import com.kanariv.shared.ui.components.GlassIconPill
import com.kanariv.shared.ui.components.GlassSurface
import com.kanariv.shared.ui.components.KanarivSlider
import com.kanariv.shared.ui.components.KanarivSliderRow
import com.kanariv.shared.ui.components.KanarivSwitch
import com.kanariv.shared.ui.components.SingleFieldTextDialog
import com.kanariv.shared.ui.components.ThemedDropdownItem
import com.kanariv.shared.ui.components.ThemedDropdownMenu
import com.kanariv.shared.ui.state.DspState
import com.kanariv.shared.ui.state.ParametricBand
import com.kanariv.shared.ui.state.formatDecimal
import com.kanariv.shared.ui.theme.LocalKanarivTokens
import com.kanariv.shared.ui.theme.LocalMotionMode
import com.kanariv.shared.ui.theme.MotionMode
import com.kanariv.shared.ui.theme.MotionTokens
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
    fun onImportAutoEq(name: String, text: String) {}
    fun onResetGraphic()
    fun onSetPreamp(db: Float)
    fun onSetBand(index: Int, db: Float)
    fun onToggleParametric()
    fun onAddParametricBand()
    fun onUpdateParametricBand(index: Int, band: ParametricBand)
    fun onRemoveParametricBand(index: Int)
    fun onSetBalance(value: Float)
    fun onSetSpeed(rate: Float)
    fun onSetPitchSemitones(semitones: Float) {}
    fun onSetMono(mono: Boolean)
    fun onCycleCrossfeed()
    fun onToggleLimiter()
    fun onSetReplayGain(mode: String) {}
}

/**
 * Independent EQ & DSP screen with truly floating top/bottom glass docks, themed popups/dialogs,
 * Graphic EQ Curve & Sliders, Parametric EQ, and Output DSP (WSOLA speed, balance, mono,
 * bs2b crossfeed, soft limiter, and ReplayGain mode).
 */
@Composable
fun EqScreen(
    dsp: DspState,
    engineConfig: Map<String, String> = emptyMap(),
    actions: EqActions,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalKanarivTokens.current
    var activeTab by rememberSaveable { mutableIntStateOf(0) } // 0=Graphic, 1=Parametric, 2=Output
    var presetMenuOpen by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showAutoEqDialog by remember { mutableStateOf(false) }

    if (showSavePresetDialog) {
        SingleFieldTextDialog(
            title = "Save EQ Preset",
            label = "Preset name",
            confirmText = "Save",
            onDismiss = { showSavePresetDialog = false },
            onConfirm = actions::onSavePreset,
        )
    }

    if (showAutoEqDialog) {
        AutoEqImportDialog(
            onDismiss = { showAutoEqDialog = false },
            onImport = { name, text ->
                actions.onImportAutoEq(name, text)
                showAutoEqDialog = false
            },
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding(),
    ) {
        val isLandscape = maxWidth > maxHeight && maxWidth >= 560.dp
        val contentTopPad = if (isLandscape) 108.dp else 168.dp
        // Full-bleed scrollable EQ content with directional tab transitions!
        val motionMode = LocalMotionMode.current
        val reducedMotion = motionMode != MotionMode.FULL
        AnimatedContent(
            targetState = activeTab,
            transitionSpec = {
                val forward = targetState >= initialState
                MotionTokens.tabSlideEnter(forward, reducedMotion, motionMode) togetherWith
                    MotionTokens.tabSlideExit(forward, reducedMotion, motionMode)
            },
            label = "eqTabTransition",
            modifier = Modifier.fillMaxSize(),
        ) { tab ->
            when (tab) {
                0 -> GraphicEqTab(dsp, actions, topPad = contentTopPad)
                1 -> ParametricEqTab(dsp, actions, topPad = contentTopPad)
                else -> OutputDspTab(dsp, engineConfig, actions, topPad = contentTopPad)
            }
        }

        // Truly Floating Top Dock (header + preset bar + segmented tabs)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassSurface(
                shape = tokens.dockShape,
                isDock = true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val presetSelector: @Composable (Modifier) -> Unit = { mod ->
                    Box(modifier = mod) {
                        GlassSurface(
                            shape = tokens.pillShape,
                            onClick = { presetMenuOpen = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isLandscape) 34.dp else 40.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                            ) {
                                Text("Preset: ${dsp.selectedPreset}", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Select preset", tint = tokens.textMuted)
                            }
                        }
                        ThemedDropdownMenu(
                            expanded = presetMenuOpen,
                            onDismissRequest = { presetMenuOpen = false },
                            alignment = Alignment.TopStart,
                        ) {
                            dsp.presets.forEach { preset ->
                                ThemedDropdownItem(
                                    text = preset,
                                    selected = preset == dsp.selectedPreset,
                                    onClick = {
                                        presetMenuOpen = false
                                        actions.onSelectPreset(preset)
                                    },
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = if (isLandscape) 6.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (isLandscape) 6.dp else 8.dp),
                ) {
                    if (isLandscape) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            GlassIconPill(modifier = Modifier.size(34.dp)) {
                                IconButton(onClick = actions::onBack) {
                                    Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Back", tint = tokens.textPrimary, modifier = Modifier.size(16.dp))
                                }
                            }
                            Text("EQ & DSP", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = if (dsp.eqEnabled) tokens.accent else null,
                                onClick = actions::onToggleEqEnabled,
                                modifier = Modifier.height(34.dp),
                            ) {
                                Text(
                                    text = if (dsp.eqEnabled) "ON" else "OFF",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (dsp.eqEnabled) tokens.accent else tokens.textPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                            }
                            presetSelector(Modifier.weight(1f))
                            GlassSurface(
                                shape = tokens.pillShape,
                                onClick = { showAutoEqDialog = true },
                                modifier = Modifier.height(34.dp),
                            ) {
                                Text(
                                    text = "AutoEQ",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.accent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                            GlassIconPill(modifier = Modifier.size(34.dp)) {
                                IconButton(onClick = { showSavePresetDialog = true }) {
                                    Icon(Icons.Rounded.Save, contentDescription = "Save EQ preset", tint = tokens.accent, modifier = Modifier.size(18.dp))
                                }
                            }
                            if (dsp.selectedPreset.isNotBlank() && dsp.selectedPreset in dsp.presets) {
                                GlassIconPill(modifier = Modifier.size(34.dp)) {
                                    IconButton(onClick = { actions.onDeletePreset(dsp.selectedPreset) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete preset", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            GlassIconPill(modifier = Modifier.size(34.dp)) {
                                IconButton(onClick = actions::onOpenMenu) {
                                    Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = tokens.textPrimary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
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

                        // Preset picker + Save / Delete
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            presetSelector(Modifier.weight(1f))
                            GlassSurface(
                                shape = tokens.pillShape,
                                onClick = { showAutoEqDialog = true },
                                modifier = Modifier.height(40.dp),
                            ) {
                                Text(
                                    text = "AutoEQ",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.accent,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                )
                            }
                            GlassIconPill(modifier = Modifier.size(40.dp)) {
                                IconButton(onClick = { showSavePresetDialog = true }) {
                                    Icon(Icons.Rounded.Save, contentDescription = "Save EQ preset", tint = tokens.accent, modifier = Modifier.size(19.dp))
                                }
                            }
                            if (dsp.selectedPreset.isNotBlank() && dsp.selectedPreset in dsp.presets) {
                                GlassIconPill(modifier = Modifier.size(40.dp)) {
                                    IconButton(onClick = { actions.onDeletePreset(dsp.selectedPreset) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete preset", tint = tokens.textMuted, modifier = Modifier.size(19.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Segmented sub-tabs
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("Graphic", "Parametric", "Output").forEachIndexed { i, label ->
                            val selected = activeTab == i
                            GlassSurface(
                                shape = tokens.pillShape,
                                prominentTint = if (selected) tokens.accent else null,
                                onClick = { activeTab = i },
                                modifier = Modifier.weight(1f).height(if (isLandscape) 30.dp else 34.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected) tokens.accent else tokens.textPrimary,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Truly Floating Bottom Dock
        GlassSurface(
            shape = tokens.dockShape,
            isDock = true,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 14.dp),
            ) {
                Text("Real-time DSP", style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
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
private fun GraphicEqTab(dsp: DspState, actions: EqActions, topPad: Dp = 168.dp) {
    val tokens = LocalKanarivTokens.current
    val motionMode = LocalMotionMode.current
    val curvePath = remember { Path() }
    val fillPath = remember { Path() }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 10f)) }
    // Smoothly interpolate band heights so switching presets or tapping Flat glides cleanly,
    // reading `.value` strictly inside Canvas Draw phase.
    val animatedBandStates = List(dsp.graphicBandsDb.size) { i ->
        animateFloatAsState(
            targetValue = dsp.graphicBandsDb[i],
            animationSpec = MotionTokens.enterSpec(MotionTokens.BASE_MS, motionMode),
            label = "eqBand_$i",
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = topPad, bottom = 84.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KanarivSliderRow(
                        label = "Preamp (-15 to +15 dB)",
                        valueText = "${formatDecimal(dsp.preampDb, 1, signed = true)} dB",
                        value = dsp.preampDb,
                        range = -15f..15f,
                        step = 0.5f,
                        defaultValue = 0f,
                        onValueChange = actions::onSetPreamp,
                    )
                }
            }

            AnimatedContent(
                targetState = dsp.curveMode,
                transitionSpec = {
                    MotionTokens.squeezeEnter(initialScale = 0.94f, motionMode = motionMode) togetherWith
                        MotionTokens.squeezeExit(targetScale = 0.96f, motionMode = motionMode)
                },
                label = "eqCurveSliderMorph",
            ) { isCurve ->
                if (isCurve) {
                    GlassSurface(
                        shape = tokens.cardShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(256.dp),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                        ) {
                            val bandCount = animatedBandStates.size.coerceAtLeast(1)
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
                                    color = tokens.textMuted.copy(alpha = 0.30f),
                                    start = Offset(0f, midY),
                                    end = Offset(size.width, midY),
                                    strokeWidth = 2f,
                                    pathEffect = dashEffect,
                                )
                                val stepX = if (bandCount > 1) size.width / (bandCount - 1) else size.width
                                curvePath.reset()
                                fillPath.reset()
                                animatedBandStates.forEachIndexed { i, dbState ->
                                    val db = dbState.value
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
                                        colors = listOf(tokens.accent.copy(alpha = 0.24f), tokens.accent.copy(alpha = 0.04f)),
                                    ),
                                )
                                drawPath(
                                    path = curvePath,
                                    color = tokens.accent,
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                                )
                                animatedBandStates.forEachIndexed { i, dbState ->
                                    val db = dbState.value
                                    val x = i * stepX
                                    val y = midY - (db / 12f) * (size.height * 0.42f)
                                    drawCircle(color = tokens.accent, radius = 5.dp.toPx(), center = Offset(x, y))
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            ) {
                                EQ_LABELS.forEach { label ->
                                    Text(label, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                                }
                            }
                            Text(
                                text = "Drag on the curve to adjust bands",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        dsp.graphicBandsDb.forEachIndexed { index, db ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = EQ_LABELS.getOrElse(index) { "${index + 1}" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tokens.textMuted,
                                    modifier = Modifier.width(32.dp),
                                )
                                GlassSurface(
                                    shape = tokens.buttonShape,
                                    onClick = { actions.onSetBand(index, (db - 0.5f).coerceIn(-12f, 12f)) },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(Icons.Rounded.Remove, contentDescription = "Decrease band", tint = tokens.textPrimary, modifier = Modifier.size(14.dp))
                                }
                                KanarivSlider(
                                    value = db,
                                    onValueChange = { actions.onSetBand(index, it) },
                                    valueRange = -12f..12f,
                                    defaultValue = 0f,
                                    modifier = Modifier.weight(1f),
                                )
                                GlassSurface(
                                    shape = tokens.buttonShape,
                                    onClick = { actions.onSetBand(index, (db + 0.5f).coerceIn(-12f, 12f)) },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = "Increase band", tint = tokens.textPrimary, modifier = Modifier.size(14.dp))
                                }
                                Text(
                                    text = formatDecimal(db, 1, signed = true),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (abs(db) > 0.05f) tokens.accent else tokens.textPrimary,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(40.dp).clickable { actions.onSetBand(index, 0f) },
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !dsp.eqEnabled,
            enter = MotionTokens.cheapFadeEnter(motionMode),
            exit = MotionTokens.cheapFadeExit(motionMode),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.scrimBase.copy(alpha = 0.62f))
                    .pointerInput(Unit) {
                        detectTapGestures {}
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, _ -> change.consume() }
                    }
                    .padding(top = 120.dp, bottom = 48.dp),
            ) {
                GlassSurface(shape = tokens.pillShape, isDock = true) {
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
private fun ParametricEqTab(dsp: DspState, actions: EqActions, topPad: Dp = 168.dp) {
    val tokens = LocalKanarivTokens.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPad, bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "peq_header") {
            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text("Parametric EQ", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary)
                        Text(
                            text = "Fine-tune exact frequencies. Freq sets pitch, Gain sets boost or cut, Q sets width.",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                        )
                    }
                    KanarivSwitch(checked = dsp.parametricEnabled, onCheckedChange = { actions.onToggleParametric() })
                }
            }
        }

        itemsIndexed(dsp.parametricBands, key = { idx, band -> "peq_${idx}_${band.type}" }) { idx, band ->
            val logMin = ln(20.0)
            val logMax = ln(20000.0)
            val freqNorm = ((ln(band.freqHz.coerceIn(20f, 20000f).toDouble()) - logMin) / (logMax - logMin)).toFloat().coerceIn(0f, 1f)

            GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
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
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            KanarivSwitch(
                                checked = band.enabled,
                                onCheckedChange = { actions.onUpdateParametricBand(idx, band.copy(enabled = it)) },
                            )
                            IconButton(onClick = { actions.onRemoveParametricBand(idx) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove band", tint = tokens.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    KanarivSliderRow(
                        label = "Freq",
                        valueText = "${band.freqHz.roundToInt()} Hz",
                        value = freqNorm,
                        range = 0f..1f,
                        step = 0.01f,
                        defaultValue = 0.5f,
                        onValueChange = { norm ->
                            val hz = 20.0 * (20000.0 / 20.0).pow(norm.toDouble())
                            actions.onUpdateParametricBand(idx, band.copy(freqHz = hz.toFloat()))
                        },
                    )

                    KanarivSliderRow(
                        label = "Gain",
                        valueText = "${formatDecimal(band.gainDb, 1, signed = true)} dB",
                        value = band.gainDb,
                        range = -12f..12f,
                        step = 0.5f,
                        defaultValue = 0f,
                        onValueChange = { actions.onUpdateParametricBand(idx, band.copy(gainDb = it)) },
                    )

                    KanarivSliderRow(
                        label = "Q",
                        valueText = formatDecimal(band.q, 2),
                        value = band.q,
                        range = 0.2f..10f,
                        step = 0.1f,
                        defaultValue = 1.0f,
                        onValueChange = { actions.onUpdateParametricBand(idx, band.copy(q = it)) },
                    )
                }
            }
        }

        item(key = "peq_add") {
            GlassSurface(
                shape = tokens.pillShape,
                prominentTint = tokens.accent,
                onClick = actions::onAddParametricBand,
                modifier = Modifier.fillMaxWidth().height(42.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(18.dp))
                    Text("Add Parametric Band", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                }
            }
        }
    }
}

@Composable
private fun OutputDspTab(
    dsp: DspState,
    engineConfig: Map<String, String>,
    actions: EqActions,
    topPad: Dp = 168.dp,
) {
    val tokens = LocalKanarivTokens.current
    val rgMode = engineConfig["replayGain"] ?: "off"
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = topPad, bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ReplayGain Mode (moved from Settings into EQ Output DSP!)
        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ReplayGain Mode", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.textPrimary)
                Text(
                    text = when (rgMode.lowercase()) {
                        "track" -> "Evens out volume between individual songs using loudness tags."
                        "album" -> "Keeps volume consistent across albums while preserving quiet and loud tracks within each album."
                        else -> "Off. Plays tracks at their original mastered volume."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("off" to "Off", "track" to "Track", "album" to "Album").forEach { (key, label) ->
                        val selected = rgMode.equals(key, ignoreCase = true)
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (selected) tokens.accent else null,
                            onClick = { actions.onSetReplayGain(key) },
                            modifier = Modifier.weight(1f).height(36.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (selected) tokens.accent else tokens.textPrimary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }

        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                val balLabel = when {
                    abs(dsp.balance) < 0.02f -> "Center"
                    dsp.balance < 0f -> "L ${(abs(dsp.balance) * 100).roundToInt()}%"
                    else -> "R ${(dsp.balance * 100).roundToInt()}%"
                }
                KanarivSliderRow(
                    label = "Balance",
                    valueText = balLabel,
                    value = dsp.balance,
                    range = -1f..1f,
                    step = 0.05f,
                    defaultValue = 0f,
                    onValueChange = actions::onSetBalance,
                )
            }
        }

        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KanarivSliderRow(
                    label = "Playback Speed",
                    valueText = "${formatDecimal(dsp.speed, 2)}x",
                    value = dsp.speed,
                    range = 0.5f..2.0f,
                    step = 0.05f,
                    defaultValue = 1.0f,
                    onValueChange = actions::onSetSpeed,
                )
                Text(
                    text = "Changes tempo without shifting musical pitch.",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
                Spacer(Modifier.height(8.dp))
                val pitchText = when {
                    kotlin.math.abs(dsp.pitchSemitones) < 0.05f -> "0 st"
                    dsp.pitchSemitones > 0f -> "+${formatDecimal(dsp.pitchSemitones, 1)} st"
                    else -> "${formatDecimal(dsp.pitchSemitones, 1)} st"
                }
                KanarivSliderRow(
                    label = "Pitch Shift",
                    valueText = pitchText,
                    value = dsp.pitchSemitones,
                    range = -12f..12f,
                    step = 0.5f,
                    defaultValue = 0f,
                    onValueChange = actions::onSetPitchSemitones,
                )
                Text(
                    text = "Shifts musical pitch independently of speed (hold to reset).",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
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

        GlassSurface(
            shape = tokens.cardShape,
            onClick = actions::onCycleCrossfeed,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Crossfeed (bs2b)", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
                    Text(dsp.crossfeed.label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tokens.accent)
                }
                Text(
                    text = "Blends left and right channels slightly for more natural headphone listening. ${dsp.crossfeed.description}.",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textMuted,
                )
            }
        }

        GlassSurface(shape = tokens.cardShape, modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("Soft Limiter", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = tokens.textPrimary)
                    Text(
                        text = "Gently rounds off loud peaks to prevent clipping distortion when EQ or preamp is boosted.",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textMuted,
                    )
                }
                KanarivSwitch(checked = dsp.limiterEnabled, onCheckedChange = { actions.onToggleLimiter() })
            }
        }
    }
}

@Composable
private fun AutoEqImportDialog(
    onDismiss: () -> Unit,
    onImport: (name: String, text: String) -> Unit,
) {
    val tokens = LocalKanarivTokens.current
    var tabIndex by remember { mutableIntStateOf(0) } // 0=Catalog, 1=Paste .txt
    var query by remember { mutableStateOf("") }
    var pasteName by remember { mutableStateOf("") }
    var pasteText by remember { mutableStateOf("") }

    val filtered = remember(query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) AutoEqCatalog.entries
        else AutoEqCatalog.entries.filter {
            it.name.lowercase().contains(q) ||
                it.brand.lowercase().contains(q) ||
                it.formFactor.lowercase().contains(q)
        }
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        GlassSurface(
            shape = tokens.cardShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "AutoEQ Profiles",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = tokens.textPrimary,
                    )
                    Text(
                        text = "Close",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textMuted,
                        modifier = Modifier
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("Catalog (${AutoEqCatalog.entries.size})" to 0, "Paste .txt" to 1).forEach { (label, idx) ->
                        val selected = tabIndex == idx
                        GlassSurface(
                            shape = tokens.pillShape,
                            prominentTint = if (selected) tokens.accent else null,
                            onClick = { tabIndex = idx },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) tokens.accent else tokens.textPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                if (tabIndex == 0) {
                    androidx.compose.material3.OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Search headphones or IEMs…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(filtered) { _, entry ->
                            GlassSurface(
                                shape = tokens.cardShape,
                                onClick = { onImport(entry.name, entry.parametricText) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = tokens.textPrimary,
                                        )
                                        Text(
                                            text = "${entry.brand} · ${entry.formFactor}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.textMuted,
                                        )
                                    }
                                    Text(
                                        text = "Apply",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = tokens.accent,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    androidx.compose.material3.OutlinedTextField(
                        value = pasteName,
                        onValueChange = { pasteName = it },
                        label = { Text("Preset name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = pasteText,
                        onValueChange = { pasteText = it },
                        label = { Text("ParametricEQ.txt") },
                        placeholder = { Text("Preamp: -6.0 dB\nFilter 1: ON PK Fc 100 Hz Gain -3.0 dB Q 1.0") },
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    GlassSurface(
                        shape = tokens.pillShape,
                        prominentTint = tokens.accent,
                        onClick = {
                            if (pasteText.isNotBlank()) {
                                val name = pasteName.ifBlank { "AutoEQ" }
                                onImport(name, pasteText)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Import & Apply",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.accent,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}
