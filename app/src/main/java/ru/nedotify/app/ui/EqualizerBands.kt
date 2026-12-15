package ru.nedotify.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt
import ru.nedotify.app.R
import ru.nedotify.app.data.AudioSettings

internal val equalizerFrequencyLabels = AudioSettings.frequenciesHz.map { equalizerFrequencyLabel(it.roundToInt()) }

internal fun equalizerFrequencyLabel(hz: Int): String = formatEqualizerFrequency(hz)

internal fun formatEqualizerFrequency(hz: Int, locale: Locale = Locale.forLanguageTag("ru-RU")): String =
    if (hz < 1000) "$hz Гц" else {
        val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }
        "${format.format(hz / 1000.0)} кГц"
    }

@Composable
internal fun EqualizerBands(
    gains: List<Float>,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onChange: (Int, Float) -> Unit,
    onFinished: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val span = range.endInclusive - range.start
    val formatter = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 } }
    val dbLabels = gains.map { requested ->
        val gain = requested.coerceIn(range.start, range.endInclusive)
        val signed = (if (gain > 0f) "+" else "") + formatter.format(gain)
        stringResource(R.string.settings_audio_db_unit, signed)
    }
    val freqLabels = AudioSettings.frequenciesHz.map { freq ->
        val hz = freq.roundToInt()
        if (hz < 1000) {
            stringResource(R.string.settings_audio_hz_unit, hz)
        } else {
            val formatted = remember(hz) {
                NumberFormat.getNumberInstance(Locale.forLanguageTag("ru-RU"))
                    .apply { maximumFractionDigits = 2 }
                    .format(hz / 1000.0)
            }
            stringResource(R.string.settings_audio_khz_unit, formatted)
        }
    }
    val bandDescriptions = AudioSettings.frequenciesHz.map { freq ->
        stringResource(R.string.settings_audio_band_cd, freq.roundToInt())
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minimumWidth = 48.dp * freqLabels.size
        val chartWidth = maxOf(minimumWidth, maxWidth)
        val scroll = if (maxWidth < minimumWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        Box(scroll) {
            Column(Modifier.width(chartWidth), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    dbLabels.forEach { label ->
                        Text(
                            label,
                            Modifier.weight(1f).padding(horizontal = 2.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(144.dp)) {
                    if (0f in range && span > 0f) {
                        Canvas(Modifier.matchParentSize()) {
                            val inset = 9.dp.toPx()
                            val y = inset + (range.endInclusive / span) * (size.height - 2 * inset)
                            drawLine(colors.outlineVariant, Offset(0f, y), Offset(size.width, y),
                                strokeWidth = 1.dp.toPx())
                        }
                    }
                    Row(Modifier.matchParentSize(), verticalAlignment = Alignment.CenterVertically) {
                        gains.forEachIndexed { index, requested ->
                            EqualizerBand(
                                requested.coerceIn(range.start, range.endInclusive), range, enabled && span > 0f,
                                bandDescriptions[index], dbLabels[index],
                                Modifier.weight(1f).fillMaxHeight(),
                                { onChange(index, it) }, { onFinished(index) },
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    freqLabels.forEach { frequency ->
                        Text(
                            frequency,
                            Modifier.weight(1f).padding(horizontal = 2.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqualizerBand(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    label: String,
    gainLabel: String,
    modifier: Modifier,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val steps = ((range.endInclusive - range.start).roundToInt() - 1).coerceAtLeast(0)
    val rail = colors.outlineVariant
    val active = if (enabled) colors.primary else colors.onSurfaceVariant.copy(alpha = .50f)
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val pressing by interaction.collectIsPressedAsState()
    val displayed by animateFloatAsState(value,
        if (LocalReduceMotion.current || dragging || pressing) snap() else tween(240, easing = LiquidEase),
        label = "equalizer-band")
    // Compose's public slider supplies touch, keyboard and accessibility actions.
    // The transposed layout rotates its hit area together with its drawing.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Slider(
            value = displayed.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            modifier = modifier.verticalEqualizerSlider().semantics {
                contentDescription = label
                stateDescription = gainLabel
            },
            valueRange = range,
            interactionSource = interaction,
            steps = steps,
            enabled = enabled,
            thumb = {
                Box(Modifier.size(width = 18.dp, height = 48.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(18.dp).background(colors.onSurface.copy(alpha = if (enabled) 1f else .62f), CircleShape))
                }
            },
            track = { slider ->
                Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                    val y = size.height / 2
                    val span = range.endInclusive - range.start
                    val fraction = if (span > 0f) (slider.value - range.start) / span else .5f
                    val atZero = if (0f in range && span > 0f) -range.start / span else 0f
                    drawLine(rail, Offset(0f, y), Offset(size.width, y), size.height, StrokeCap.Round)
                    drawLine(colors.onSurfaceVariant.copy(alpha = .38f), Offset(0f, y), Offset(size.width * atZero, y),
                        size.height, StrokeCap.Round)
                    drawLine(active, Offset(size.width * atZero, y), Offset(size.width * fraction, y),
                        size.height, StrokeCap.Round)
                }
            },
        )
    }
}

internal fun Modifier.verticalEqualizerSlider(): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val slider = measurable.measure(Constraints.fixed(height, width))
    layout(width, height) {
        slider.placeWithLayer((width - height) / 2, (height - width) / 2) { rotationZ = -90f }
    }
}
