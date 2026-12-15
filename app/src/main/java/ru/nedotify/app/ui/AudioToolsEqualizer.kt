package ru.nedotify.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.AudioToolsSettings
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton

private val bandRange = -20f..20f
private val gridLevels = listOf(20f, 10f, 0f, -10f, -20f)
private val bandThumbHeight = 12.dp
private val audioEqualizerPresets = listOf(
    "Ровный" to List(AudioToolsSettings.frequencies.size) { 0f },
    "Бас" to listOf(6f, 5f, 4f, 2f, 0f, 0f, -1f, -1f, 0f, 0f),
    "Вокал" to listOf(-3f, -2f, -1f, 0f, 1f, 3f, 4f, 3f, 1f, 0f),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioToolsEqualizer(
    tools: AudioToolsSettings,
    failureId: Long?,
    onChange: ((AudioToolsSettings) -> AudioToolsSettings) -> Unit,
) {
    val sliders = AudioToolsSettings.frequencies.mapIndexed { index, _ ->
        val gain = tools.equalizer[index]
        val slider = remember(gain, failureId) { SliderState(gain, steps = 39, valueRange = bandRange) }
        SideEffect {
            slider.onValueChangeFinished = {
                val requested = slider.value
                onChange { latest ->
                    latest.copy(equalizer = latest.equalizer.toMutableList().apply { set(index, requested) })
                }
            }
        }
        slider
    }
    val gains = sliders.map { it.value }
    EqualizerPresetMenu(gains) { preset ->
        sliders.forEachIndexed { index, slider -> slider.value = preset[index] }
        onChange { it.copy(equalizer = preset) }
    }
    AudioEqualizerChart(sliders)
    Text("Усиление полос, дБ", Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall)
    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
    val db = { value: Float -> "${audioSignedValue(value)} дБ" }
    AudioToolSlider("Низкие", tools.low, -12f..12f, 23, failureId, db) { value -> onChange { it.copy(low = value) } }
    AudioToolSlider("Средние", tools.mid, -12f..12f, 23, failureId, db) { value -> onChange { it.copy(mid = value) } }
    AudioToolSlider("Высокие", tools.high, -12f..12f, 23, failureId, db) { value -> onChange { it.copy(high = value) } }
}

@Composable
private fun EqualizerPresetMenu(gains: List<Float>, onSelect: (List<Float>) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val current = audioEqualizerPresets.firstOrNull { (_, preset) -> preset == gains }?.first ?: "Вручную"
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        BrandedOutlinedButton({ expanded = true }, Modifier.fillMaxWidth().semantics {
            contentDescription = "Пресет эквалайзера"
            stateDescription = current
        }) {
            Text(current, Modifier.weight(1f))
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded, { expanded = false }, Modifier.width(maxWidth)) {
            audioEqualizerPresets.forEach { (name, preset) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    expanded = false
                    onSelect(preset)
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioEqualizerChart(sliders: List<SliderState>) {
    val palette = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    val chartHeight = 184.dp
    val axisWidth = 28.dp * scale
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Box(Modifier.width(axisWidth).height(chartHeight)) {
                gridLevels.forEachIndexed { index, level ->
                    Text(audioSignedValue(level),
                        Modifier.align(BiasAlignment(-1f, -1f + index * .5f)),
                        color = palette.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val minimumWidth = 26.dp * scale * sliders.size
                val chartWidth = maxOf(maxWidth, minimumWidth)
                val scroll = if (maxWidth < minimumWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                Column(scroll) {
                    Box(Modifier.width(chartWidth).height(chartHeight)) {
                        Canvas(Modifier.matchParentSize()) {
                            val inset = bandThumbHeight.toPx() / 2
                            val height = size.height - inset * 2
                            fun y(value: Float) = inset +
                                (bandRange.endInclusive - value) / (bandRange.endInclusive - bandRange.start) * height
                            gridLevels.forEach { level ->
                                drawLine(palette.onSurface.copy(alpha = if (level == 0f) .32f else .12f),
                                    Offset(0f, y(level)), Offset(size.width, y(level)), 1.dp.toPx())
                            }
                            val lane = size.width / sliders.size
                            for (index in 1 until sliders.size) {
                                drawLine(palette.primary,
                                    Offset(lane * (index - .5f), y(sliders[index - 1].value)),
                                    Offset(lane * (index + .5f), y(sliders[index].value)), 2.dp.toPx())
                            }
                        }
                        Row(Modifier.matchParentSize()) {
                            sliders.forEachIndexed { index, slider ->
                                val frequency = AudioToolsSettings.frequencies[index]
                                Slider(
                                    state = slider,
                                    modifier = Modifier.weight(1f).fillMaxHeight().verticalEqualizerSlider().semantics {
                                        contentDescription = "$frequency Гц"
                                        stateDescription = "${audioSignedValue(slider.value)} дБ"
                                    },
                                    thumb = {
                                        Box(Modifier.size(bandThumbHeight, 20.dp).background(palette.onSurface, CircleShape))
                                    },
                                    track = {
                                        Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                                            drawLine(palette.onSurface.copy(alpha = .14f), Offset(0f, center.y),
                                                Offset(size.width, center.y), size.height, StrokeCap.Round)
                                        }
                                    },
                                )
                            }
                        }
                    }
                    Row(Modifier.width(chartWidth).padding(top = 6.dp)) {
                        AudioToolsSettings.frequencies.forEachIndexed { index, frequency ->
                            val label = if (frequency < 1000) "$frequency" else "${frequency / 1000}k"
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(label, color = palette.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                                    textAlign = TextAlign.Center)
                                Text(audioSignedValue(sliders[index].value), Modifier.padding(top = 3.dp),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
                            }
                        }
                    }
                }
            }
        }
    }
}

