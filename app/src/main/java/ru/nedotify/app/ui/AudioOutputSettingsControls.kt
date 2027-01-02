package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.R
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.AudioWriteFailure
import ru.nedotify.app.data.EqualizerPreset
import ru.nedotify.app.player.AudioRuntimeStatus
import ru.nedotify.app.ui.style.controls.BrandedSlider
import ru.nedotify.app.ui.style.controls.BrandedSwitch

internal val equalizerPresetLabels = listOf(
    EqualizerPreset.FLAT to "Ровно", EqualizerPreset.BASS to "Бас", EqualizerPreset.VOCAL to "Вокал",
)

@Composable
internal fun AudioOutputSettingsControls(
    settings: AudioSettings,
    onChange: ((AudioSettings) -> AudioSettings) -> Unit,
    status: AudioRuntimeStatus,
    failure: AudioWriteFailure?,
    onPreviewBand: (Int, Float) -> Unit,
    onSaveBand: (Int, Float) -> Unit,
    onCancelPreview: () -> Unit,
) {
    val minimum = status.bandMinDb.coerceIn(-12f, 0f)
    val maximum = status.bandMaxDb.coerceIn(0f, 12f)
    val canConfigure = (!status.sessionActive || status.eqSupported) && minimum < maximum
    val canAdjust = settings.eqEnabled && canConfigure
    var draft by remember(failure?.id) { mutableStateOf<Pair<Int, Float>?>(null) }
    val cancelPreview by rememberUpdatedState(onCancelPreview)
    DisposableEffect(Unit) { onDispose { cancelPreview() } }
    LaunchedEffect(canAdjust) {
        if (!canAdjust) {
            draft = null
            cancelPreview()
        }
    }
    LaunchedEffect(settings.bandGainsDb, settings.equalizerPreset) {
        draft?.let { (band, gain) ->
            if (settings.equalizerPreset == EqualizerPreset.CUSTOM && settings.bandGainsDb[band] == gain) draft = null
        }
    }
    val editedBand = draft
    val gains = remember(settings.bandGainsDb, editedBand) {
        settings.bandGainsDb.mapIndexed { index, gain -> if (editedBand?.first == index) editedBand.second else gain }
    }
    val preset = if (draft != null) EqualizerPreset.CUSTOM else settings.selectedEqualizerPreset
    val flatLabel = stringResource(R.string.settings_audio_preset_flat)
    val bassLabel = stringResource(R.string.settings_audio_preset_bass)
    val vocalLabel = stringResource(R.string.settings_audio_preset_vocal)
    val presetChoices = remember(flatLabel, bassLabel, vocalLabel) {
        listOf(EqualizerPreset.FLAT to flatLabel, EqualizerPreset.BASS to bassLabel, EqualizerPreset.VOCAL to vocalLabel)
    }
    val eqTitle = stringResource(R.string.settings_audio_equalizer_title)
    val noSession = stringResource(R.string.settings_audio_start_playback_hint)
    val unavailable = stringResource(R.string.settings_audio_effect_unavailable)
    val bassTitle = stringResource(R.string.settings_audio_bass_boost_title)
    val virtualizerTitle = stringResource(R.string.settings_audio_virtualizer_title)
    val hzTemplate = stringResource(R.string.settings_audio_hz_unit, 0)
    val khzTemplate = stringResource(R.string.settings_audio_khz_unit, "")
    val formattedDeviceBands = remember(status.bandCentersHz, hzTemplate, khzTemplate) {
        status.bandCentersHz.joinToString { hz -> formatEqualizerFrequency(hz) }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SoundSettingsError(failure)
        SoundSettingsCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    eqTitle,
                    Modifier.weight(1f).padding(end = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                BrandedSwitch(settings.eqEnabled, { enabled -> onChange { it.copy(eqEnabled = enabled) } },
                    enabled = canConfigure, modifier = Modifier.semantics { contentDescription = eqTitle })
            }
            SoundSettingsNote(if (status.sessionActive) status.notice else noSession)
            EqualizerBands(gains, minimum..maximum, canAdjust, onChange = { index, gain ->
                draft = index to gain
                onPreviewBand(index, gain)
            }, onFinished = { index ->
                draft?.takeIf { it.first == index }?.let { (_, gain) -> onSaveBand(index, gain) }
            })
            SoundSettingsSegments(presetChoices, preset, enabled = canConfigure) { selected ->
                draft = null
                cancelPreview()
                onChange { it.copy(eqEnabled = true, equalizerPreset = selected, bandGainsDb = requireNotNull(selected.gains)) }
            }
            LiquidReveal(preset == EqualizerPreset.CUSTOM) {
                SoundSettingsNote(stringResource(R.string.settings_audio_preset_custom))
            }
            val deviceFrequencies = status.bandCentersHz
            if (status.eqSupported && deviceFrequencies.isNotEmpty() && deviceFrequencies != AudioSettings.frequenciesHz.map(Float::toInt)) {
                SoundSettingsNote(stringResource(R.string.settings_audio_device_bands_note, formattedDeviceBands))
            }
            SoundSettingsNote(stringResource(R.string.settings_audio_headroom_note))
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SoundSettingsCaption(stringResource(R.string.settings_audio_output_effects_title), Modifier.padding(horizontal = 16.dp))
            SoundSettingsCard {
                AudioOutputEffect(
                    bassTitle,
                    settings.bassEnabled,
                    settings.bassStrength,
                    status.sessionActive && status.bassSupported,
                    if (status.sessionActive) unavailable else noSession,
                    failure?.id,
                    { enabled -> onChange { it.copy(bassEnabled = enabled) } },
                    { strength -> onChange { it.copy(bassStrength = strength) } },
                )
                SoundSettingsDivider()
                AudioOutputEffect(
                    virtualizerTitle,
                    settings.virtualizerEnabled,
                    settings.virtualizerStrength,
                    status.sessionActive && status.virtualizerSupported,
                    if (status.sessionActive) unavailable else noSession,
                    failure?.id,
                    { enabled -> onChange { it.copy(virtualizerEnabled = enabled) } },
                    { strength -> onChange { it.copy(virtualizerStrength = strength) } },
                )
            }
        }
    }
}

@Composable
private fun AudioOutputEffect(
    title: String,
    checked: Boolean,
    strength: Float,
    supported: Boolean,
    unavailable: String,
    failureId: Long?,
    onChecked: (Boolean) -> Unit,
    onStrength: (Float) -> Unit,
) {
    var draft by remember(strength, failureId) { mutableFloatStateOf(strength) }
    val strengthCd = stringResource(R.string.settings_audio_effect_strength_cd, title)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                LiquidReveal(!supported) { SoundSettingsNote(unavailable) }
            }
            BrandedSwitch(checked && supported, onChecked, enabled = supported,
                modifier = Modifier.semantics { contentDescription = title })
        }
        LiquidReveal(supported && checked) {
            BrandedSlider(draft, { draft = it }, Modifier.fillMaxWidth().semantics { contentDescription = strengthCd },
                onValueChangeFinished = { onStrength(draft) })
        }
    }
}
