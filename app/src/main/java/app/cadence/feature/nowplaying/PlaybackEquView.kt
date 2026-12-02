package app.cadence.feature.nowplaying

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalSlider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cadence.LocalContainer
import app.cadence.R
import app.cadence.core.design.colors
import app.cadence.core.design.rememberCoverPalette
import app.cadence.playback.dsp.Biquad
import app.cadence.state.settings.EchoConfig
import app.cadence.state.settings.EqBandSetting
import app.cadence.state.settings.EqConfig
import app.cadence.state.settings.EqFilterType
import app.cadence.state.settings.FadeConfig
import app.cadence.state.settings.FilterConfig
import app.cadence.state.settings.FilterMode
import app.cadence.state.settings.PlaybackEffectsConfig
import app.cadence.state.settings.PlaybackEqPreset
import app.cadence.state.settings.PlaybackEqPresets
import app.cadence.state.settings.PlaybackSpeedConfig
import app.cadence.state.settings.ReverbConfig
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private const val EQ_RANGE_DB = 12f
private const val MAX_PARAMETRIC_BANDS = 8
private val SPEED_CHIPS = listOf(0.75f, 0.85f, 1.0f, 1.25f, 1.5f)
private const val CURVE_SAMPLE_RATE = 48_000

/**
 * In-player Playback EQ and Audio FX pane (`PlayerMode.Equ`), kept separate from Settings EQ
 * so real-time adjustments and resets never overwrite headphone/AutoEQ calibration.
 */
@Composable
fun PlaybackEquView(
    coverUrl: String? = null,
    modifier: Modifier = Modifier,
) {
    val c = LocalContainer.current
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val eq = settings.dspEq
    val fx = settings.playbackEffects
    val cs = MaterialTheme.colorScheme
    val text = remember(cs.onSurface, cs.onSurfaceVariant, cs.surfaceContainerLowest, cs.primaryContainer, cs.tertiaryContainer, cs.secondaryContainer) {
        playerTextColors(cs)
    }
    val coverPalette = rememberCoverPalette(coverUrl)
    val curveColors = remember(coverPalette, cs.primary, cs.tertiary) {
        coverPalette?.colors()?.takeIf { it.size >= 2 } ?: listOf(cs.primary, cs.tertiary)
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    fun updateEq(block: (EqConfig) -> EqConfig) {
        c.settings.update { it.copy(dspEq = block(it.dspEq)) }
    }

    fun updateFx(block: (PlaybackEffectsConfig) -> PlaybackEffectsConfig) {
        c.settings.update { it.copy(playbackEffects = block(it.playbackEffects)) }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.peq_title),
                style = MaterialTheme.typography.titleMedium,
                color = text.title,
                modifier = Modifier.weight(1f),
            )
            if (eq.enabled || fx.isActive) {
                TextButton(onClick = {
                    c.settings.update {
                        it.copy(
                            dspEq = it.dspEq.copy(
                                enabled = false,
                                preampDb = 0f,
                                bands = EqConfig.defaultBands,
                                parametricBands = EqConfig.defaultParametricBands,
                                presetId = "flat",
                            ),
                            playbackEffects = PlaybackEffectsConfig(),
                        )
                    }
                }) {
                    Text(stringResource(R.string.peq_reset_all))
                }
            }
        }

        if (settings.bitPerfectUsb) {
            Surface(
                color = cs.surfaceContainerHigh.copy(alpha = 0.65f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Text(
                    stringResource(R.string.peq_bitperfect_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = text.artist,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        ) {
            if (selectedTab == 0) {
                PlaybackEqTab(eq, curveColors, text, ::updateEq)
            } else {
                PlaybackFxTab(fx, text, ::updateFx)
            }
            Spacer(Modifier.height(12.dp))
        }

        BottomTabBar(
            selectedTab = selectedTab,
            onSelect = { selectedTab = it },
            text = text,
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BottomTabBar(
    selectedTab: Int,
    onSelect: (Int) -> Unit,
    text: PlayerTextColors,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cs.surfaceContainerHigh.copy(alpha = 0.55f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(R.string.peq_tab_eq, R.string.peq_tab_fx).forEachIndexed { idx, labelRes ->
            val selected = selectedTab == idx
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) cs.primary.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable { onSelect(idx) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(labelRes),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) text.title else text.artist,
                )
            }
        }
    }
}

@Composable
private fun PlaybackEqTab(
    eq: EqConfig,
    curveColors: List<Color>,
    text: PlayerTextColors,
    updateEq: ((EqConfig) -> EqConfig) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val bands = remember(eq.bands) {
        if (eq.bands.size == 24) eq.bands else PlaybackEqPresets.resizeGraphicBands(eq.bands, 24)
    }
    val visibleIndices = remember(eq.bandCount) { EqConfig.visibleIndicesFor(eq.bandCount) }
    val pBands = eq.parametricBands.ifEmpty { EqConfig.defaultParametricBands }
    var selectedParamIdx by rememberSaveable { mutableIntStateOf(-1) }
    var presetSheetOpen by remember { mutableStateOf(false) }

    // Preamp + Graphic EQ sliders side-by-side (synced with Settings -> Equalizer)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        // Preamp column on the left
        Surface(
            color = cs.surfaceContainerHigh.copy(alpha = 0.40f),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.width(56.dp),
        ) {
            val preampState = remember { SliderState(eq.preampDb, 0, -EQ_RANGE_DB..EQ_RANGE_DB) }
            LaunchedEffect(eq.preampDb) { if (!preampState.isDragging) preampState.value = eq.preampDb }
            Column(
                Modifier.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "%+.1f".format(Locale.ROOT, eq.preampDb),
                    style = MaterialTheme.typography.labelSmall,
                    color = text.title,
                )
                VerticalSlider(
                    state = preampState,
                    onValueChange = { v ->
                        val snapped = (v * 10f).roundToInt() / 10f
                        preampState.value = snapped
                        updateEq { it.copy(enabled = true, preampDb = snapped, presetId = null) }
                    },
                    modifier = Modifier.height(172.dp).padding(vertical = 4.dp),
                    enabled = eq.enabled,
                )
                Text(
                    stringResource(R.string.peq_preamp_short),
                    style = MaterialTheme.typography.labelSmall,
                    color = text.artist,
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        // Graphic EQ horizontal strip (shows visibleIndices view into the 24-band curve)
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            visibleIndices.forEach { bandIdx ->
                val band = bands[bandIdx]
                val state = remember(bandIdx) { SliderState(band.gainDb, 0, -EQ_RANGE_DB..EQ_RANGE_DB) }
                LaunchedEffect(band.gainDb) { if (!state.isDragging) state.value = band.gainDb }
                Column(Modifier.width(46.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "%+.1f".format(Locale.ROOT, band.gainDb),
                        style = MaterialTheme.typography.labelSmall,
                        color = text.title,
                    )
                    VerticalSlider(
                        state = state,
                        onValueChange = { v ->
                            val snapped = (v * 10f).roundToInt() / 10f
                            state.value = snapped
                            updateEq { cur ->
                                val next = (if (cur.bands.size == 24) cur.bands else PlaybackEqPresets.resizeGraphicBands(cur.bands, 24)).toMutableList()
                                next[bandIdx] = next[bandIdx].copy(gainDb = snapped)
                                cur.copy(enabled = true, presetId = null, bands = next)
                            }
                        },
                        modifier = Modifier.height(172.dp).padding(vertical = 4.dp),
                        enabled = eq.enabled,
                    )
                    Text(
                        formatBandFreq(band.freq),
                        style = MaterialTheme.typography.labelSmall,
                        color = text.artist,
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(10.dp))

    // Live Frequency Response Curve:
    // - Bright album-cover gradient line = Graphic / combined EQ response
    // - Grayed-out translucent curves in back = Parametric bands (layered gray when overlapping)
    EqResponseCurve(
        parametricBands = pBands,
        graphicBands = bands,
        enabled = eq.enabled,
        curveColors = curveColors,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surfaceContainerHigh.copy(alpha = 0.42f)),
    )

    Spacer(Modifier.height(10.dp))

    // Clean Poweramp-style controls row: EQ Switch + Preset Picker Pill + Band Count selector
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = eq.enabled,
            onClick = { updateEq { it.copy(enabled = !it.enabled) } },
            label = { Text(stringResource(R.string.peq_tab_eq)) },
        )
        val presetName = PlaybackEqPresets.byId(eq.presetId)?.name ?: stringResource(R.string.peq_custom_preset)
        Surface(
            color = cs.surfaceContainerHigh.copy(alpha = 0.65f),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.weight(1f).clickable { presetSheetOpen = true },
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    presetName,
                    style = MaterialTheme.typography.labelLarge,
                    color = text.title,
                    maxLines = 1,
                )
                Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = text.artist, modifier = Modifier.padding(start = 4.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            EqConfig.SUPPORTED_BAND_COUNTS.forEach { count ->
                val sel = eq.bandCount == count
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (sel) cs.primary.copy(alpha = 0.25f) else cs.surfaceContainerHigh.copy(alpha = 0.40f))
                        .clickable {
                            // Only changes visible slider granularity; leaves the 24-band curve intact
                            updateEq { cur -> cur.copy(bandCount = count) }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text("$count", style = MaterialTheme.typography.labelSmall, color = if (sel) text.title else text.artist)
                }
            }
        }
    }

    Spacer(Modifier.height(10.dp))

    // Compact Parametric Band Chip Strip (no stacked cards!)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, contentDescription = null, tint = text.artist, modifier = Modifier.padding(end = 2.dp))
        pBands.forEachIndexed { idx, band ->
            val shortType = when (band.type) {
                EqFilterType.LowShelf -> "LS"
                EqFilterType.Peaking -> "PK"
                EqFilterType.HighShelf -> "HS"
            }
            FilterChip(
                selected = selectedParamIdx == idx,
                onClick = { selectedParamIdx = if (selectedParamIdx == idx) -1 else idx },
                label = {
                    Text(
                        "$shortType ${formatBandFreq(band.freq)} %+.1f".format(Locale.ROOT, band.gainDb),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
        }
        if (pBands.size < MAX_PARAMETRIC_BANDS) {
            FilterChip(
                selected = false,
                onClick = {
                    val newIdx = pBands.size
                    updateEq {
                        val base = it.parametricBands.ifEmpty { EqConfig.defaultParametricBands }
                        it.copy(
                            enabled = true,
                            presetId = null,
                            parametricBands = base + EqBandSetting(1000, 0f, 1.0f, EqFilterType.Peaking),
                        )
                    }
                    selectedParamIdx = newIdx
                },
                label = { Text("+") },
            )
        }
    }

    // Single inline editor for whichever Parametric chip is selected
    val activeBand = pBands.getOrNull(selectedParamIdx)
    AnimatedVisibility(activeBand != null) {
        if (activeBand != null) {
            ParametricInlineEditor(
                band = activeBand,
                enabled = eq.enabled,
                canRemove = pBands.size > 1,
                text = text,
                onChange = { updated ->
                    updateEq { cur ->
                        val next = cur.parametricBands.ifEmpty { EqConfig.defaultParametricBands }.toMutableList()
                        if (selectedParamIdx in next.indices) next[selectedParamIdx] = updated
                        cur.copy(enabled = true, presetId = null, parametricBands = next)
                    }
                },
                onRemove = {
                    val removeAt = selectedParamIdx
                    selectedParamIdx = -1
                    updateEq { cur ->
                        val base = cur.parametricBands.ifEmpty { EqConfig.defaultParametricBands }
                        cur.copy(presetId = null, parametricBands = base.filterIndexed { i, _ -> i != removeAt })
                    }
                },
            )
        }
    }

    if (presetSheetOpen) {
        PresetPickerSheet(
            currentPresetId = eq.presetId,
            curveColors = curveColors,
            onSelect = { preset ->
                updateEq { PlaybackEqPresets.apply(it, preset) }
                presetSheetOpen = false
            },
            onDismiss = { presetSheetOpen = false },
        )
    }
}

/**
 * Draws the live EQ frequency response:
 * - Individual parametric bands as grayed-out translucent curves in the back (layering softly when overlapping).
 * - The graphic/combined EQ response as a bright gradient curve using the album cover's [curveColors] in front.
 */
@Composable
private fun EqResponseCurve(
    parametricBands: List<EqBandSetting>,
    graphicBands: List<EqBandSetting>,
    enabled: Boolean,
    curveColors: List<Color>,
    modifier: Modifier = Modifier,
) {
    val paramBiquads = remember(parametricBands) { parametricBands.map(::toBiquad) }
    val graphicBiquads = remember(graphicBands) { graphicBands.map(::toBiquad) }

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val midY = h * 0.5f
        val maxDb = 14f
        val steps = 72

        // Subtle 0 dB center line
        drawLine(
            color = Color.White.copy(alpha = 0.12f),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1f,
        )

        fun dbToY(db: Double): Float = (midY - (db.toFloat() / maxDb) * (h * 0.44f)).coerceIn(2f, h - 2f)

        // 1. Grayed-out parametric bands in background (translucent fills overlap cleanly)
        val grayFillColor = Color.Gray.copy(alpha = if (enabled) 0.22f else 0.10f)
        val grayStrokeColor = Color.LightGray.copy(alpha = if (enabled) 0.45f else 0.20f)
        for (bq in paramBiquads) {
            val fillPath = Path()
            val strokePath = Path()
            fillPath.moveTo(0f, midY)
            for (s in 0..steps) {
                val norm = s.toFloat() / steps
                val freq = normToFreq(norm, 20f, 20_000f).toDouble()
                val db = bq.magnitudeDb(freq, CURVE_SAMPLE_RATE)
                val x = norm * w
                val y = dbToY(db)
                if (s == 0) strokePath.moveTo(x, y) else strokePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            fillPath.lineTo(w, midY)
            fillPath.close()
            drawPath(fillPath, color = grayFillColor)
            drawPath(strokePath, color = grayStrokeColor, style = Stroke(width = 2f, cap = StrokeCap.Round))
        }

        // 2. Bright foreground curve (Graphic + Parametric combined) in album cover colors
        val mainPath = Path()
        for (s in 0..steps) {
            val norm = s.toFloat() / steps
            val freq = normToFreq(norm, 20f, 20_000f).toDouble()
            var totalDb = 0.0
            for (bq in graphicBiquads) totalDb += bq.magnitudeDb(freq, CURVE_SAMPLE_RATE)
            for (bq in paramBiquads) totalDb += bq.magnitudeDb(freq, CURVE_SAMPLE_RATE)
            val x = norm * w
            val y = dbToY(totalDb)
            if (s == 0) mainPath.moveTo(x, y) else mainPath.lineTo(x, y)
        }
        val activeColors = if (curveColors.size >= 2) curveColors else listOf(Color.White, Color.LightGray)
        val brush = Brush.horizontalGradient(
            colors = if (enabled) activeColors else listOf(Color.Gray.copy(alpha = 0.5f), Color.Gray.copy(alpha = 0.5f)),
        )
        drawPath(mainPath, brush = brush, style = Stroke(width = 4f, cap = StrokeCap.Round))
    }
}

@Composable
private fun ParametricInlineEditor(
    band: EqBandSetting,
    enabled: Boolean,
    canRemove: Boolean,
    text: PlayerTextColors,
    onChange: (EqBandSetting) -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerHigh.copy(alpha = 0.45f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    EqFilterType.LowShelf to R.string.peq_type_low_shelf,
                    EqFilterType.Peaking to R.string.peq_type_peak,
                    EqFilterType.HighShelf to R.string.peq_type_high_shelf,
                ).forEach { (type, labelRes) ->
                    FilterChip(
                        selected = band.type == type,
                        onClick = { onChange(band.copy(type = type)) },
                        label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall) },
                        enabled = enabled,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (canRemove) {
                    IconButton(onClick = onRemove, modifier = Modifier.width(32.dp).height(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = null, tint = text.artist)
                    }
                }
            }
            Text(stringResource(R.string.peq_freq_label, band.freq), style = MaterialTheme.typography.labelSmall, color = text.artist)
            Slider(
                value = freqToNorm(band.freq.toFloat(), 20f, 20000f),
                onValueChange = { norm -> onChange(band.copy(freq = normToFreq(norm, 20f, 20000f).roundToInt())) },
                enabled = enabled,
            )
            Text(stringResource(R.string.peq_gain_label, band.gainDb), style = MaterialTheme.typography.labelSmall, color = text.artist)
            Slider(
                value = band.gainDb.coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB),
                onValueChange = { v -> onChange(band.copy(gainDb = (v * 10f).roundToInt() / 10f)) },
                valueRange = -EQ_RANGE_DB..EQ_RANGE_DB,
                enabled = enabled,
            )
            Text(stringResource(R.string.peq_q_label, band.q), style = MaterialTheme.typography.labelSmall, color = text.artist)
            Slider(
                value = band.q.coerceIn(0.3f, 8.0f),
                onValueChange = { v -> onChange(band.copy(q = (v * 20f).roundToInt() / 20f)) },
                valueRange = 0.3f..8.0f,
                enabled = enabled,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetPickerSheet(
    currentPresetId: String?,
    curveColors: List<Color>,
    onSelect: (PlaybackEqPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) PlaybackEqPresets.all
        else PlaybackEqPresets.all.filter { it.name.lowercase(Locale.ROOT).contains(q) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.peq_preset_search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, contentDescription = null) }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
            LazyColumn(
                Modifier.fillMaxWidth().height(360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.id }) { preset ->
                    val selected = preset.id == currentPresetId
                    val graphic = remember(preset.id) {
                        PlaybackEqPresets.apply(EqConfig(), preset).bands
                    }
                    Surface(
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.40f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(preset) },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            EqResponseCurve(
                                parametricBands = preset.parametric,
                                graphicBands = graphic,
                                enabled = true,
                                curveColors = curveColors,
                                modifier = Modifier.width(86.dp).height(34.dp).clip(RoundedCornerShape(8.dp)),
                            )
                            Text(
                                preset.name,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlaybackFxTab(
    fx: PlaybackEffectsConfig,
    text: PlayerTextColors,
    updateFx: ((PlaybackEffectsConfig) -> PlaybackEffectsConfig) -> Unit,
) {
    var expandedCard by rememberSaveable { mutableStateOf("speed") }

    // Category 1: Time & Pitch
    CategoryLabel(stringResource(R.string.peq_cat_time), text)
    FxCard(
        title = stringResource(R.string.peq_speed_title),
        summary = "%.2fx · %.2fx".format(Locale.ROOT, fx.speed.clampedSpeed, fx.speed.effectivePitch),
        enabled = fx.speed.enabled,
        expanded = expandedCard == "speed",
        onToggleExpand = { expandedCard = if (expandedCard == "speed") "" else "speed" },
        onToggleEnabled = { on ->
            updateFx { it.copy(speed = it.speed.copy(enabled = on)) }
            if (on) expandedCard = "speed"
        },
        text = text,
    ) {
        SpeedSection(fx.speed, text) { block -> updateFx { it.copy(speed = block(it.speed)) } }
    }

    Spacer(Modifier.height(10.dp))

    // Category 2: Tone & Dynamics (Filter, Fade)
    CategoryLabel(stringResource(R.string.peq_cat_tone), text)
    FxCard(
        title = stringResource(R.string.peq_filter_title),
        summary = "${fx.filter.mode.name} · ${formatBandFreq(fx.filter.cutoffHz.roundToInt())}Hz",
        enabled = fx.filter.enabled,
        expanded = expandedCard == "filter",
        onToggleExpand = { expandedCard = if (expandedCard == "filter") "" else "filter" },
        onToggleEnabled = { on -> updateFx { it.copy(filter = it.filter.copy(enabled = on)) } },
        text = text,
    ) {
        FilterSection(fx.filter, text) { block -> updateFx { it.copy(filter = block(it.filter)) } }
    }

    Spacer(Modifier.height(8.dp))

    FxCard(
        title = stringResource(R.string.peq_fade_title),
        summary = "%.1fs / %.1fs".format(Locale.ROOT, fx.fade.fadeInSec, fx.fade.fadeOutSec),
        enabled = fx.fade.enabled,
        expanded = expandedCard == "fade",
        onToggleExpand = { expandedCard = if (expandedCard == "fade") "" else "fade" },
        onToggleEnabled = { on -> updateFx { it.copy(fade = it.fade.copy(enabled = on)) } },
        text = text,
    ) {
        FadeSection(fx.fade, text) { block -> updateFx { it.copy(fade = block(it.fade)) } }
    }

    Spacer(Modifier.height(10.dp))

    // Category 3: Space & Delay (Reverb with Size/Damp/Pre-Delay, Echo)
    CategoryLabel(stringResource(R.string.peq_cat_space), text)
    FxCard(
        title = stringResource(R.string.peq_reverb_title),
        summary = "${(fx.reverb.mix * 100).roundToInt()}% · ${fx.reverb.preDelayMs.roundToInt()}ms",
        enabled = fx.reverb.enabled,
        expanded = expandedCard == "reverb",
        onToggleExpand = { expandedCard = if (expandedCard == "reverb") "" else "reverb" },
        onToggleEnabled = { on -> updateFx { it.copy(reverb = it.reverb.copy(enabled = on)) } },
        text = text,
    ) {
        ReverbSection(fx.reverb, text) { block -> updateFx { it.copy(reverb = block(it.reverb)) } }
    }

    Spacer(Modifier.height(8.dp))

    FxCard(
        title = stringResource(R.string.peq_echo_title),
        summary = "%.0fms · %d%%".format(Locale.ROOT, fx.echo.delayMs, (fx.echo.mix * 100).roundToInt()),
        enabled = fx.echo.enabled,
        expanded = expandedCard == "echo",
        onToggleExpand = { expandedCard = if (expandedCard == "echo") "" else "echo" },
        onToggleEnabled = { on -> updateFx { it.copy(echo = it.echo.copy(enabled = on)) } },
        text = text,
    ) {
        EchoSection(fx.echo, text) { block -> updateFx { it.copy(echo = block(it.echo)) } }
    }
}

@Composable
private fun CategoryLabel(label: String, text: PlayerTextColors) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = text.artist,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun FxCard(
    title: String,
    summary: String,
    enabled: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    text: PlayerTextColors,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerHigh.copy(alpha = if (enabled) 0.55f else 0.35f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { onToggleExpand() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = text.title)
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = text.artist)
                }
                Switch(enabled, onToggleEnabled)
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = text.artist,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            AnimatedVisibility(expanded) {
                Column(Modifier.padding(top = 8.dp), content = content)
            }
        }
    }
}

@Composable
private fun SpeedSection(
    spd: PlaybackSpeedConfig,
    text: PlayerTextColors,
    edit: ((PlaybackSpeedConfig) -> PlaybackSpeedConfig) -> Unit,
) {
    Slider(
        value = spd.clampedSpeed,
        onValueChange = { v -> edit { it.copy(enabled = true, speed = (v * 100f).roundToInt() / 100f) } },
        valueRange = PlaybackSpeedConfig.MIN_RATE..PlaybackSpeedConfig.MAX_RATE,
    )
    FineStepRow(spd.clampedSpeed, { next -> edit { it.copy(enabled = true, speed = next) } }, text)
    RateChipsRow(spd.clampedSpeed) { rate -> edit { it.copy(enabled = true, speed = rate) } }

    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.peq_link_pitch), style = MaterialTheme.typography.bodyMedium, color = text.title)
            Text(stringResource(R.string.peq_link_pitch_sub), style = MaterialTheme.typography.bodySmall, color = text.artist)
        }
        Switch(spd.linkPitchToSpeed, { link -> edit { it.copy(linkPitchToSpeed = link) } })
    }

    if (!spd.linkPitchToSpeed) {
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.peq_pitch_label, spd.effectivePitch),
            style = MaterialTheme.typography.labelMedium,
            color = text.artist,
        )
        Slider(
            value = spd.effectivePitch,
            onValueChange = { v -> edit { it.copy(enabled = true, pitch = (v * 100f).roundToInt() / 100f) } },
            valueRange = PlaybackSpeedConfig.MIN_RATE..PlaybackSpeedConfig.MAX_RATE,
        )
        FineStepRow(spd.effectivePitch, { next -> edit { it.copy(enabled = true, pitch = next) } }, text)
        RateChipsRow(spd.effectivePitch) { rate -> edit { it.copy(enabled = true, pitch = rate) } }
    }
}

@Composable
private fun FilterSection(
    filter: FilterConfig,
    text: PlayerTextColors,
    edit: ((FilterConfig) -> FilterConfig) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            FilterMode.LowPass to R.string.peq_filter_lp,
            FilterMode.HighPass to R.string.peq_filter_hp,
            FilterMode.BandPass to R.string.peq_filter_bp,
        ).forEach { (mode, labelRes) ->
            FilterChip(
                selected = filter.mode == mode,
                onClick = { edit { it.copy(enabled = true, mode = mode) } },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }
    Text(
        stringResource(R.string.peq_filter_cutoff, filter.cutoffHz),
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = freqToNorm(filter.cutoffHz, 40f, 18000f),
        onValueChange = { norm -> edit { it.copy(cutoffHz = normToFreq(norm, 40f, 18000f)) } },
        enabled = filter.enabled,
    )
    Text(
        stringResource(R.string.peq_q_label, filter.resonanceQ),
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = filter.resonanceQ.coerceIn(0.5f, 6.0f),
        onValueChange = { v -> edit { it.copy(resonanceQ = (v * 20f).roundToInt() / 20f) } },
        valueRange = 0.5f..6.0f,
        enabled = filter.enabled,
    )
}

@Composable
private fun FadeSection(
    fade: FadeConfig,
    text: PlayerTextColors,
    edit: ((FadeConfig) -> FadeConfig) -> Unit,
) {
    Text(
        stringResource(R.string.peq_fade_in, fade.fadeInSec),
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = fade.fadeInSec.coerceIn(0f, 5f),
        onValueChange = { v -> edit { it.copy(fadeInSec = (v * 10f).roundToInt() / 10f) } },
        valueRange = 0f..5f,
        enabled = fade.enabled,
    )
    Text(
        stringResource(R.string.peq_fade_out, fade.fadeOutSec),
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = fade.fadeOutSec.coerceIn(0f, 8f),
        onValueChange = { v -> edit { it.copy(fadeOutSec = (v * 10f).roundToInt() / 10f) } },
        valueRange = 0f..8f,
        enabled = fade.enabled,
    )
}

@Composable
private fun ReverbSection(
    rev: ReverbConfig,
    text: PlayerTextColors,
    edit: ((ReverbConfig) -> ReverbConfig) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = rev.enabled && rev.roomSize in 0.30f..0.42f && rev.mix in 0.15f..0.25f,
            onClick = { edit { it.copy(enabled = true, mix = 0.20f, roomSize = 0.36f, damping = 0.55f, preDelayMs = 10f) } },
            label = { Text(stringResource(R.string.peq_reverb_room)) },
        )
        FilterChip(
            selected = rev.enabled && rev.roomSize in 0.58f..0.72f && rev.mix in 0.28f..0.38f,
            onClick = { edit { it.copy(enabled = true, mix = 0.32f, roomSize = 0.65f, damping = 0.40f, preDelayMs = 22f) } },
            label = { Text(stringResource(R.string.peq_reverb_hall)) },
        )
        FilterChip(
            selected = rev.enabled && rev.roomSize >= 0.80f,
            onClick = { edit { it.copy(enabled = true, mix = 0.45f, roomSize = 0.88f, damping = 0.25f, preDelayMs = 45f) } },
            label = { Text(stringResource(R.string.peq_reverb_cathedral)) },
        )
    }

    LabeledPercentSlider(stringResource(R.string.peq_mix), rev.mix, rev.enabled, text) { v -> edit { it.copy(mix = v) } }
    LabeledPercentSlider(stringResource(R.string.peq_reverb_room_size), rev.roomSize, rev.enabled, text) { v -> edit { it.copy(roomSize = v) } }
    LabeledPercentSlider(stringResource(R.string.peq_reverb_damping), rev.damping, rev.enabled, text) { v -> edit { it.copy(damping = v) } }

    Text(
        stringResource(R.string.peq_reverb_predelay, rev.preDelayMs),
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = rev.preDelayMs.coerceIn(0f, 150f),
        onValueChange = { v -> edit { it.copy(preDelayMs = (v * 2f).roundToInt() / 2f) } },
        valueRange = 0f..150f,
        enabled = rev.enabled,
    )
}

@Composable
private fun EchoSection(
    echo: EchoConfig,
    text: PlayerTextColors,
    edit: ((EchoConfig) -> EchoConfig) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.peq_echo_pingpong),
            style = MaterialTheme.typography.bodyMedium,
            color = text.title,
            modifier = Modifier.weight(1f),
        )
        Switch(echo.pingPong, { pp -> edit { it.copy(pingPong = pp) } }, enabled = echo.enabled)
    }
    Text(
        stringResource(R.string.peq_echo_delay, echo.delayMs),
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = echo.delayMs.coerceIn(20f, 800f),
        onValueChange = { v -> edit { it.copy(delayMs = (v * 2f).roundToInt() / 2f) } },
        valueRange = 20f..800f,
        enabled = echo.enabled,
    )
    LabeledPercentSlider(stringResource(R.string.peq_echo_feedback), echo.feedback, echo.enabled, text, max = 0.85f) { v ->
        edit { it.copy(feedback = v) }
    }
    LabeledPercentSlider(stringResource(R.string.peq_mix), echo.mix, echo.enabled, text) { v ->
        edit { it.copy(mix = v) }
    }
}

@Composable
private fun FineStepRow(value: Float, onStep: (Float) -> Unit, text: PlayerTextColors) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                val next = ((value - 0.01f) * 100f).roundToInt() / 100f
                onStep(next.coerceIn(PlaybackSpeedConfig.MIN_RATE, PlaybackSpeedConfig.MAX_RATE))
            },
            enabled = value > PlaybackSpeedConfig.MIN_RATE,
        ) {
            Icon(Icons.Rounded.Remove, contentDescription = "-0.01x", tint = text.title)
        }
        Text("%.2fx".format(Locale.ROOT, value), style = MaterialTheme.typography.labelLarge, color = text.title)
        IconButton(
            onClick = {
                val next = ((value + 0.01f) * 100f).roundToInt() / 100f
                onStep(next.coerceIn(PlaybackSpeedConfig.MIN_RATE, PlaybackSpeedConfig.MAX_RATE))
            },
            enabled = value < PlaybackSpeedConfig.MAX_RATE,
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "+0.01x", tint = text.title)
        }
    }
}

@Composable
private fun RateChipsRow(current: Float, onSelect: (Float) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SPEED_CHIPS.forEach { rate ->
            FilterChip(
                selected = kotlin.math.abs(current - rate) < 0.01f,
                onClick = { onSelect(rate) },
                label = { Text("%.2fx".format(Locale.ROOT, rate).replace(".00x", ".0x")) },
            )
        }
    }
}

@Composable
private fun LabeledPercentSlider(
    label: String,
    value: Float,
    enabled: Boolean,
    text: PlayerTextColors,
    max: Float = 1f,
    onChange: (Float) -> Unit,
) {
    Text(
        "$label  ${(value * 100f).roundToInt()}%",
        style = MaterialTheme.typography.labelMedium,
        color = text.artist,
    )
    Slider(
        value = value.coerceIn(0f, max),
        onValueChange = onChange,
        valueRange = 0f..max,
        enabled = enabled,
    )
}

private fun toBiquad(b: EqBandSetting): Biquad = when (b.type) {
    EqFilterType.Peaking -> Biquad.peaking(CURVE_SAMPLE_RATE, b.freq.toDouble(), b.gainDb.toDouble(), b.q.toDouble())
    EqFilterType.LowShelf -> Biquad.lowShelf(CURVE_SAMPLE_RATE, b.freq.toDouble(), b.gainDb.toDouble(), b.q.toDouble())
    EqFilterType.HighShelf -> Biquad.highShelf(CURVE_SAMPLE_RATE, b.freq.toDouble(), b.gainDb.toDouble(), b.q.toDouble())
}

private fun freqToNorm(freq: Float, minHz: Float, maxHz: Float): Float {
    val lo = ln(minHz.toDouble())
    val hi = ln(maxHz.toDouble())
    return ((ln(freq.coerceIn(minHz, maxHz).toDouble()) - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)
}

private fun normToFreq(norm: Float, minHz: Float, maxHz: Float): Float {
    val lo = ln(minHz.toDouble())
    val hi = ln(maxHz.toDouble())
    return exp(lo + norm.coerceIn(0f, 1f) * (hi - lo)).toFloat()
}

private fun formatBandFreq(freq: Int): String =
    if (freq >= 1000) {
        val khz = freq / 1000.0
        if (khz % 1.0 == 0.0) "${khz.toInt()}k" else "%.1fk".format(Locale.ROOT, khz)
    } else {
        "$freq"
    }
