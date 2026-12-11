package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.AudioWriteFailure
import ru.nedotify.app.player.AudioRuntimeStatus
import ru.nedotify.app.ui.style.controls.*
import kotlin.math.roundToInt

/**
 * The audio controls.
 *
 * The fields show an optimistic value while the write is in flight. When the
 * write fails the optimistic value is rolled back: a value that was never
 * saved must not look like a saved one.
 */
@Composable
fun AudioSettingsControls(
    settings: AudioSettings,
    onChange: ((AudioSettings) -> AudioSettings) -> Unit,
    status: AudioRuntimeStatus = AudioRuntimeStatus(),
    failure: AudioWriteFailure? = null,
) {
    AudioControls(settings, onChange, status, failure)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun AudioControls(
    settings: AudioSettings,
    onChange: ((AudioSettings) -> AudioSettings) -> Unit,
    status: AudioRuntimeStatus,
    failure: AudioWriteFailure?,
    section: ProfileSection? = null,
) {
    val compact = section != null
    val audio = section == null || section == ProfileSection.AUDIO
    val playback = section == null || section == ProfileSection.PLAYBACK
    val storage = section == null || section == ProfileSection.STORAGE
    val value = settings.normalized()
    val canConfigureEq = !status.sessionActive || status.eqSupported
    // The drafts are keyed on the persisted value; the generation is bumped
    // when a write fails, so the drafts fall back to the persisted value.
    var generation by remember { mutableIntStateOf(0) }
    var activeBand by remember {mutableStateOf<Int?>(null)}
    var bands by remember(generation) { mutableStateOf(value.bandGainsDb) }
    LaunchedEffect(value.bandGainsDb,generation) {bands=value.bandGainsDb.mapIndexed {index,gain->if(index==activeBand)bands[index] else gain}}
    var seconds by remember(value.crossfadeSeconds, generation) { mutableFloatStateOf(value.crossfadeSeconds.toFloat()) }
    LaunchedEffect(failure?.id) {
        if (failure != null) {
            activeBand = null
            generation++
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        LiquidReveal(failure != null) {
            Text(failure?.message.orEmpty(), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (playback) SettingsControlGroup(compact) {
            Text("Качество потока", style = MaterialTheme.typography.titleMedium)
            AudioChoices(compact) {
                listOf("high" to "Высокое", "standard" to "Обычное", "dataSaver" to "Экономия трафика").forEach { (id, label) ->
                    BrandedChip(value.quality == id, { onChange { it.copy(quality = id) } }, label = { Text(label) })
                }
            }
            Text(if (compact) "Зависит от источника. Применяется при следующей загрузке потока."
                else "Доступное качество зависит от источника. Изменение применяется при следующей загрузке потока и не прерывает текущий трек.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (audio) SettingsControlGroup(compact, 10.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!compact) AnimatedIcon(AppIcons.Equalizer, null, tint = Blue)
                Text("Эквалайзер", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = if (compact) 0.dp else 10.dp))
                BrandedSwitch(value.eqEnabled, { enabled -> onChange { it.copy(eqEnabled = enabled) } }, enabled = canConfigureEq, modifier = Modifier.semantics { contentDescription = "Эквалайзер" })
            }
            Text(when {
                status.sessionActive -> status.notice
                compact -> "Доступность эффектов проверяется при воспроизведении"
                else -> "Настройки сохраняются. Доступность эффектов определяется при воспроизведении."
            },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val minimum = maxOf(-12f, status.bandMinDb).coerceAtMost(12f)
            val maximum = minOf(12f, status.bandMaxDb).coerceAtLeast(minimum)
            val canAdjust = value.eqEnabled && canConfigureEq && minimum < maximum
            val presets: @Composable () -> Unit = {
                AudioChoices(compact) {
                    equalizerPresets.forEach { (name, gains) ->
                        val effective = gains.map { it.coerceIn(minimum, maximum) }
                        BrandedChip(bands == effective, {
                            activeBand = null
                            bands = effective
                            onChange { it.copy(eqEnabled = true, bandGainsDb = effective) }
                        }, enabled = canConfigureEq && minimum < maximum, label = { Text(name) })
                    }
                }
            }
            if (!compact) presets()
            val changeBand: (Int, Float) -> Unit = { index, gain ->
                activeBand = index
                bands = bands.toMutableList().also { it[index] = gain }
            }
            val finishBand: (Int) -> Unit = { index ->
                val requested = bands[index]
                activeBand = null
                onChange { latest -> latest.copy(bandGainsDb = latest.normalized().bandGainsDb.toMutableList().also { it[index] = requested }) }
            }
            if (compact) {
                EqualizerBands(bands, minimum..maximum, canAdjust, changeBand, finishBand)
                presets()
            } else bands.forEachIndexed { index, requested ->
                val gain=requested.coerceIn(minimum,maximum)
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(equalizerFrequencyLabels[index], style = MaterialTheme.typography.labelMedium)
                        Text("${if (gain > 0) "+" else ""}${gain.roundToInt()} дБ", style = MaterialTheme.typography.labelMedium)
                    }
                    BrandedSlider(gain, { changeBand(index, it) },
                        onValueChangeFinished = { finishBand(index) }, enabled = canAdjust,
                        valueRange = minimum..maximum, steps = ((maximum - minimum).roundToInt() - 1).coerceAtLeast(0),
                        modifier = Modifier.semantics { contentDescription = "Полоса эквалайзера ${AudioSettings.frequenciesHz[index].roundToInt()} герц" })
                }
            }
            Text(if (compact) "Диапазон зависит от аудиовыхода. При усилении сохраняется запас громкости."
                else "Показаны значения с учётом диапазона аудиовыхода; пресеты ограничиваются этим диапазоном. Частоты подстраиваются под полосы устройства. При усилении резервируется запас громкости.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (audio) {
            EffectStrength("Усиление баса", value.bassEnabled, value.bassStrength, !status.sessionActive || status.bassSupported, generation,
                { enabled -> onChange { it.copy(bassEnabled = enabled) } }, { strength -> onChange { it.copy(bassStrength = strength) } }, compact)
            EffectStrength("Пространственный звук", value.virtualizerEnabled, value.virtualizerStrength, !status.sessionActive || status.virtualizerSupported, generation,
                { enabled -> onChange { it.copy(virtualizerEnabled = enabled) } }, { strength -> onChange { it.copy(virtualizerStrength = strength) } }, compact)
        }
        if (playback) SettingsControlGroup(compact) {
            Text("Плавный переход", style = MaterialTheme.typography.titleMedium)
            Text(if (seconds < .5f) "Выключен" else "${seconds.roundToInt()} с", color = if (compact) MaterialTheme.colorScheme.primary else Blue)
            BrandedSlider(seconds, { seconds = it }, onValueChangeFinished = { val requested = seconds.roundToInt(); onChange { it.copy(crossfadeSeconds = requested) } },
                valueRange = 0f..12f, steps = 11, modifier = Modifier.semantics { contentDescription = "Длительность плавного перехода" })
            LiquidSwap(status.crossfadeActive,label="audio-crossfade") { active ->
                Text(if (active) "Сейчас звучит переход между треками" else if (compact) "Если следующий трек готов, он вступает до окончания текущего." else "Следующий трек мягко вступает перед окончанием текущего. Если он не готов, музыка продолжает играть без затухания.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (playback && compact) SettingsControlGroup(true) {
            SettingSwitch("Продолжать музыку", "Добавлять похожие треки в конце очереди", value.autoplay) { enabled ->
                onChange { it.copy(autoplay = enabled) }
            }
        }
        if (playback && !compact) Row(Modifier.fillMaxWidth().glass().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Продолжать музыку", style = MaterialTheme.typography.titleSmall)
                Text("Добавлять похожие треки, когда очередь заканчивается", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            BrandedSwitch(value.autoplay, { enabled -> onChange { it.copy(autoplay = enabled) } }, modifier = Modifier.semantics { contentDescription = "Продолжать музыку" })
        }
        if (storage) SettingsControlGroup(compact) {
            Text("Кэш потоков", style = MaterialTheme.typography.titleMedium)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(64, 128, 256, 512, 1024).forEach { mb ->
                    BrandedChip(
                        selected = value.cacheLimitMb == mb,
                        onClick = { onChange { it.copy(cacheLimitMb = mb) } },
                        label = { Text(if (mb == 1024) "1 ГБ" else "$mb МБ") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            Text("Лимит применяется после сохранения. Скачанная музыка хранится отдельно от кэша потоков.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (storage && compact) SettingsControlGroup(true) {
            SettingSwitch("Скачивать только по Wi-Fi", "Не тратить мобильный трафик на фоновые загрузки", value.wifiOnlyDownloads) { enabled ->
                onChange { it.copy(wifiOnlyDownloads = enabled) }
            }
        }
        if (storage && !compact) Row(Modifier.fillMaxWidth().glass().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Скачивать только по Wi-Fi", style = MaterialTheme.typography.titleSmall)
                Text("Не использовать мобильную сеть для фоновых загрузок", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            BrandedSwitch(value.wifiOnlyDownloads, { enabled -> onChange { it.copy(wifiOnlyDownloads = enabled) } },
                modifier = Modifier.semantics { contentDescription = "Скачивать только по Wi-Fi" })
        }
    }
}

private val equalizerPresets = listOf(
    "Ровно" to List(5) { 0f },
    "Бас" to listOf(5f, 3f, 0f, -1f, 1f),
    "Вокал" to listOf(-2f, 0f, 4f, 3f, 0f),
)

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AudioChoices(compact: Boolean, content: @Composable () -> Unit) {
    if (compact) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun EffectStrength(
    title: String,
    enabled: Boolean,
    strength: Float,
    supported: Boolean,
    generation: Int,
    onEnabled: (Boolean) -> Unit,
    onStrength: (Float) -> Unit,
    compact: Boolean,
) {
    var draft by remember(strength, generation) { mutableFloatStateOf(strength) }
    SettingsControlGroup(compact, 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            BrandedSwitch(enabled, onEnabled, enabled = supported, modifier = Modifier.semantics { contentDescription = title })
        }
        if (!supported) Text("Недоступно на текущем аудиовыходе", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LiquidReveal(!compact || enabled) {
            BrandedSlider(draft, { draft = it }, onValueChangeFinished = { onStrength(draft) }, valueRange = 0f..1f,
                enabled = supported && enabled, modifier = Modifier.semantics { contentDescription = "Интенсивность: $title" })
        }
    }
}
