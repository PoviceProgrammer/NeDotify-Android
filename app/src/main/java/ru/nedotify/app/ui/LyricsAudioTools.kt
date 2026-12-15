package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import ru.nedotify.app.R
import ru.nedotify.app.data.AudioEnhancer
import ru.nedotify.app.data.AudioToolsSettings
import ru.nedotify.app.data.AudioWriteFailure
import ru.nedotify.app.data.LyricsSyncStatus
import ru.nedotify.app.data.LyricsTranslationSettings
import ru.nedotify.app.data.ManualLyricsCandidate
import ru.nedotify.app.ui.state.LyricsViewModel
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.style.controls.BrandedButton
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.style.controls.BrandedSwitch
import ru.nedotify.app.ui.style.controls.BrandedTextButton

private enum class AudioPane(val label: String) {
    SPEED("Скорость"), EFFECTS("Эффекты"), ENHANCER("Усилитель"), EQ("Эквалайзер");

    fun reset(tools: AudioToolsSettings): AudioToolsSettings {
        val defaults = AudioToolsSettings()
        return when (this) {
            SPEED -> tools.copy(speed = defaults.speed, linkedSpeed = defaults.linkedSpeed,
                semitones = defaults.semitones, gain = defaults.gain)
            EFFECTS -> tools.copy(reverb = defaults.reverb, echo = defaults.echo, distortion = defaults.distortion)
            ENHANCER -> tools.copy(enhancerEnabled = defaults.enhancerEnabled, enhancer = defaults.enhancer,
                vocal = defaults.vocal, air = defaults.air, depth = defaults.depth, normalizeLoudness = defaults.normalizeLoudness)
            EQ -> tools.copy(low = defaults.low, mid = defaults.mid, high = defaults.high, equalizer = defaults.equalizer)
        }
    }
}

internal data class LyricsToolActions(
    val lyricsState: LyricsState,
    val translationSettings: LyricsTranslationSettings,
    val manualSearchState: ManualLyricsSearchState,
    val onToggleTranslation: (Boolean) -> Unit,
    val onOpenManualSearch: () -> Unit,
    val onUpdateManualQuery: (String) -> Unit,
    val onSearchManual: (String) -> Unit,
    val onPreviewCandidate: (ManualLyricsCandidate) -> Unit,
    val onClosePreview: () -> Unit,
    val onApplyCandidate: (ManualLyricsCandidate, () -> Unit) -> Unit,
    val onResetToAuto: () -> Unit,
)

@Composable
internal fun LyricsAudioTools(
    settings: SettingsViewModel,
    autoScroll: Boolean,
    hasTrack: Boolean,
    modifier: Modifier,
    onClose: () -> Unit,
    lyricsModel: LyricsViewModel? = null,
) {
    val audio by settings.audioSettings.collectAsStateWithLifecycle()
    val failure by settings.audioFailure.collectAsStateWithLifecycle()
    val translationSettings by settings.lyricsTranslationSettings.collectAsStateWithLifecycle()
    val lyricsActions = lyricsModel?.let { model ->
        val lState by model.lyricsState.collectAsStateWithLifecycle()
        val mState by model.manualSearchState.collectAsStateWithLifecycle()
        LyricsToolActions(
            lyricsState = lState,
            translationSettings = translationSettings,
            manualSearchState = mState,
            onToggleTranslation = model::toggleTranslation,
            onOpenManualSearch = model::openManualSearch,
            onUpdateManualQuery = model::updateManualSearchQuery,
            onSearchManual = model::searchManualLyrics,
            onPreviewCandidate = model::previewManualCandidate,
            onClosePreview = model::closeManualPreview,
            onApplyCandidate = model::applyManualCandidate,
            onResetToAuto = model::resetToAutoLyrics,
        )
    }
    LyricsAudioToolsContent(audio.tools, failure, autoScroll, hasTrack, settings::lyricsAutoScroll,
        onChange = { transform -> settings.updateAudio { latest -> latest.copy(tools = transform(latest.tools)) } },
        modifier = modifier, onClose = onClose, lyricsActions = lyricsActions)
}

@Composable
internal fun LyricsAudioToolsContent(
    tools: AudioToolsSettings,
    failure: AudioWriteFailure?,
    autoScroll: Boolean,
    hasTrack: Boolean,
    onAutoScroll: (Boolean) -> Unit,
    onChange: ((AudioToolsSettings) -> AudioToolsSettings) -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    lyricsActions: LyricsToolActions? = null,
) {
    var pane by rememberSaveable { mutableStateOf(AudioPane.SPEED) }
    var sleepOpen by rememberSaveable { mutableStateOf(false) }
    var manualSearchOpen by rememberSaveable { mutableStateOf(false) }
    val palette = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val subPaneOpen = sleepOpen || manualSearchOpen
    val title = when {
        sleepOpen -> "Таймер сна"
        manualSearchOpen -> if (lyricsActions?.manualSearchState?.previewCandidate != null) {
            stringResource(R.string.lyrics_manual_preview_title)
        } else {
            stringResource(R.string.lyrics_manual_search_title)
        }
        else -> "Звук"
    }
    BackHandler(enabled = subPaneOpen) {
        if (manualSearchOpen) {
            if (lyricsActions?.manualSearchState?.previewCandidate != null) {
                lyricsActions.onClosePreview()
            } else {
                manualSearchOpen = false
            }
        } else {
            sleepOpen = false
        }
    }
    Column(
        modifier.testTag("lyrics-audio-tools").clip(shape).background(palette.surfaceContainer)
            .border(1.dp, palette.outlineVariant, shape)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(horizontal = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (subPaneOpen) {
                BrandedIconButton(
                    {
                        if (manualSearchOpen && lyricsActions?.manualSearchState?.previewCandidate != null) {
                            lyricsActions.onClosePreview()
                        } else {
                            sleepOpen = false
                            manualSearchOpen = false
                        }
                    },
                    contentDescription = "Назад",
                ) {
                    Icon(AppIcons.Back, null, Modifier.size(20.dp))
                }
            }
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subPaneOpen) {
                BrandedTextButton({
                    val selected = pane
                    onChange(selected::reset)
                }) { Text("Сбросить") }
                BrandedIconButton({ sleepOpen = true }, contentDescription = "Таймер сна") {
                    Icon(Icons.Outlined.NightsStay, null, Modifier.size(20.dp))
                }
            }
            if (onClose != null) {
                BrandedIconButton(onClose, contentDescription = "Закрыть") {
                    Icon(AppIcons.Close, null, Modifier.size(18.dp))
                }
            }
        }
        when {
            sleepOpen -> {
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                    AudioSleepTimer(hasTrack)
                }
            }
            manualSearchOpen && lyricsActions != null -> {
                ManualLyricsSearchPane(
                    actions = lyricsActions,
                    onDone = { manualSearchOpen = false },
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth().padding(bottom = 12.dp),
                )
            }
            else -> {
                AudioPaneTabs(pane, onSelect = { pane = it })
                LiquidSwap(pane, Modifier.weight(1f, fill = false).fillMaxWidth(), label = "lyrics-audio-pane",
                    motion = { _, _ -> LiquidTransition.Fade }, resize = true) { section ->
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 12.dp)) {
                        if (failure != null) {
                            Text(failure.message, Modifier.padding(bottom = 8.dp), color = palette.error,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        when (section) {
                            AudioPane.SPEED -> AudioSpeedPane(
                                tools, failure?.id, autoScroll, onAutoScroll, onChange,
                                hasTrack = hasTrack,
                                lyricsActions = lyricsActions,
                                onOpenManualSearch = {
                                    lyricsActions?.onOpenManualSearch?.invoke()
                                    manualSearchOpen = true
                                },
                            )
                            AudioPane.EFFECTS -> AudioEffectsPane(tools, failure?.id, onChange)
                            AudioPane.ENHANCER -> AudioEnhancerPane(tools, failure?.id, onChange)
                            AudioPane.EQ -> AudioToolsEqualizer(tools, failure?.id, onChange)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioPaneTabs(selected: AudioPane, onSelect: (AudioPane) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup().testTag("lyrics-audio-tabs")) {
        val scroll = maxWidth < 300.dp * LocalDensity.current.fontScale
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier)) {
            AudioPane.entries.forEach { pane ->
                val width = if (scroll) Modifier else Modifier.weight(1f)
                AudioTabLabel(pane.label, pane == selected, { onSelect(pane) }, width)
            }
        }
    }
}

@Composable
private fun AudioTabLabel(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    Box(
        modifier.heightIn(min = 48.dp).selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            color = if (selected) palette.onSurface else palette.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            style = MaterialTheme.typography.labelMedium)
        if (selected) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(palette.onSurface))
        }
    }
}

private val playbackSpeeds = listOf(.5f to "0.5×", .75f to "0.75×", 1f to "1×", 1.25f to "1.25×", 1.5f to "1.5×", 2f to "2×")
private fun formatRate(value: Float) = String.format(Locale.ROOT, "%.2f×", value)
private fun formatPercent(value: Float) = "${(value * 100).roundToInt()}%"

@Composable
private fun AudioSpeedPane(
    tools: AudioToolsSettings,
    failureId: Long?,
    autoScroll: Boolean,
    onAutoScroll: (Boolean) -> Unit,
    onChange: ((AudioToolsSettings) -> AudioToolsSettings) -> Unit,
    hasTrack: Boolean = true,
    lyricsActions: LyricsToolActions? = null,
    onOpenManualSearch: () -> Unit = {},
) {
    var speed by remember(tools.speed, failureId) { mutableFloatStateOf(tools.speed) }
    val setSpeed: (Float) -> Unit = { value ->
        speed = value
        onChange { it.withSpeed(value) }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(formatRate(speed), style = sonethReadout(MaterialTheme.typography.headlineSmall.copy(
            fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")))
        Text("Скорость воспроизведения", color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
        AudioHorizontalSlider(speed, { speed = it }, { setSpeed(speed) }, .5f..2f, 29,
            "Скорость без изменения тона", formatRate(speed), prominent = true)
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            playbackSpeeds.forEach { (value, label) ->
                val selected = abs(speed - value) < .001f && tools.linkedSpeed == 1f && tools.semitones == 0
                Box(Modifier.weight(1f).heightIn(min = 48.dp)
                    .selectable(selected, role = Role.RadioButton, onClick = { setSpeed(value) }),
                    contentAlignment = Alignment.Center) {
                    Text(label, Modifier.clip(RoundedCornerShape(6.dp))
                        .background(if (selected) MaterialTheme.colorScheme.surfaceContainerHighest
                            else MaterialTheme.colorScheme.surfaceContainer)
                        .padding(vertical = 3.dp, horizontal = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
    HorizontalDivider(Modifier.padding(bottom = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
    AudioToolSlider("Скорость вместе с тоном", tools.linkedSpeed, .5f..2f, 29, failureId, ::formatRate) { speed ->
        onChange { it.withLinkedSpeed(speed) }
    }
    AudioToolSlider("Высота тона", tools.semitones.toFloat(), -12f..12f, 23, failureId,
        { "${audioSignedValue(it)} пт." }) { pitch -> onChange { it.withSemitones(pitch.roundToInt()) } }
    AudioToolSlider("Усиление громкости", tools.gain, 0f..2f, 199, failureId, ::formatPercent) { gain ->
        onChange { it.copy(gain = gain) }
    }
    AudioToolSwitch("Следовать за текстом", autoScroll, onChange = onAutoScroll)
    if (lyricsActions != null) {
        val lState = lyricsActions.lyricsState
        val trSettings = lyricsActions.translationSettings
        val pairLabel = if (trSettings.autoDetectSource) {
            stringResource(R.string.lyrics_translation_pair_auto, trSettings.targetLanguage.label)
        } else {
            stringResource(
                R.string.lyrics_translation_pair_explicit,
                trSettings.sourceLanguage.label,
                trSettings.targetLanguage.label,
            )
        }
        val translationSubtitle = when {
            lState.translationLoading -> stringResource(R.string.lyrics_translation_loading)
            !lState.translationError.isNullOrBlank() -> lState.translationError
            !lState.translationNotice.isNullOrBlank() -> lState.translationNotice
            lState.translationEnabled && lState.detectedLanguage.isNotBlank() ->
                stringResource(
                    R.string.lyrics_translation_pair_explicit,
                    lState.detectedLanguage,
                    trSettings.targetLanguage.label,
                )
            else -> pairLabel
        }
        val canTranslate = hasTrack && lState.hasTranslatableText && !lState.translationLoading
        val translationTitle = stringResource(R.string.lyrics_translation_toggle_title)
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        AudioToolRow(
            label = translationTitle,
            icon = Icons.Outlined.Translate,
            description = translationSubtitle,
            modifier = Modifier
                .heightIn(min = 56.dp)
                .alpha(if (canTranslate || lState.translationEnabled || lState.translationLoading) 1f else .52f),
        ) {
            if (lState.translationLoading) {
                BrandedSpinner(20.dp)
            } else {
                BrandedSwitch(
                    checked = lState.translationEnabled,
                    onCheckedChange = lyricsActions.onToggleTranslation,
                    enabled = canTranslate || lState.translationEnabled,
                    modifier = Modifier.testTag("lyrics-translate-switch").semantics {
                        contentDescription = translationTitle
                    },
                )
            }
        }
        val manualSubtitle = if (lState.isManual) {
            lState.source.takeIf { it.isNotBlank() }?.let {
                stringResource(R.string.lyrics_manual_row_subtitle_selected_source, it)
            } ?: stringResource(R.string.lyrics_manual_row_subtitle_selected)
        } else {
            stringResource(R.string.lyrics_manual_row_subtitle_default)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .alpha(if (hasTrack) 1f else .52f)
                .clip(RoundedCornerShape(12.dp))
                .testTag("lyrics-manual-search-row")
                .clickable(enabled = hasTrack, role = Role.Button, onClick = onOpenManualSearch)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(AppIcons.Search, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.lyrics_manual_row_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(manualSubtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (lState.isManual) {
            BrandedTextButton(
                onClick = lyricsActions.onResetToAuto,
                modifier = Modifier.testTag("lyrics-reset-auto"),
            ) {
                Icon(AppIcons.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.lyrics_manual_reset_short))
            }
        }
    }
}

@Composable
private fun ManualLyricsSearchPane(
    actions: LyricsToolActions,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = actions.manualSearchState
    val palette = MaterialTheme.colorScheme
    val previewCandidate = state.previewCandidate
    if (previewCandidate != null) {
        Column(modifier.testTag("manual-lyrics-preview"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                previewCandidate.title.ifBlank { stringResource(R.string.lyrics_manual_untitled) },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(
                previewCandidate.artist.takeIf { it.isNotBlank() },
                previewCandidate.source.takeIf { it.isNotBlank() },
                previewCandidate.durationMs.takeIf { it > 0L }?.let(::clock),
            ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
            }
            ManualSyncBadge(previewCandidate.syncStatus)
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 56.dp, max = 260.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceContainerLow)
                    .padding(12.dp),
            ) {
                when {
                    state.previewLoading -> Row(
                        Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BrandedSpinner(18.dp)
                        Text(
                            stringResource(R.string.lyrics_manual_preview_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.onSurfaceVariant,
                        )
                    }
                    !state.previewError.isNullOrBlank() -> Text(
                        state.previewError,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.error,
                    )
                    state.previewResult != null -> {
                        val previewText = when {
                            state.previewResult.instrumental -> stringResource(R.string.lyrics_manual_preview_instrumental)
                            state.previewResult.lines.isNotEmpty() -> state.previewResult.lines.joinToString("\n") { it.text }.trim()
                            else -> state.previewResult.plain.trim()
                        }
                        Text(
                            previewText.ifBlank { stringResource(R.string.lyrics_manual_preview_missing) },
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.onSurface,
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrandedOutlinedButton(actions.onClosePreview, Modifier.weight(1f)) {
                    Text(stringResource(R.string.lyrics_manual_back_to_list), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BrandedButton(
                    onClick = { actions.onApplyCandidate(previewCandidate, onDone) },
                    modifier = Modifier.weight(1f).testTag("manual-lyrics-confirm"),
                    enabled = !state.previewLoading && !state.applying && state.previewError == null,
                ) {
                    Text(
                        stringResource(
                            if (state.applying) R.string.lyrics_manual_saving else R.string.lyrics_manual_select_button,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        return
    }

    Column(modifier.testTag("manual-lyrics-search"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandedField(
                value = state.query,
                onValueChange = actions.onUpdateManualQuery,
                modifier = Modifier.weight(1f).testTag("manual-lyrics-query"),
                placeholder = { Text(stringResource(R.string.lyrics_manual_query_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { actions.onSearchManual(state.query) }),
            )
            BrandedButton(
                onClick = { actions.onSearchManual(state.query) },
                enabled = !state.loading && state.query.isNotBlank(),
                modifier = Modifier.testTag("manual-lyrics-submit"),
            ) {
                Text(stringResource(R.string.lyrics_manual_find), maxLines = 1)
            }
        }
        if (actions.lyricsState.isManual) {
            BrandedTextButton(
                onClick = {
                    actions.onResetToAuto()
                    onDone()
                },
                modifier = Modifier.testTag("manual-lyrics-reset"),
            ) {
                Icon(AppIcons.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.lyrics_manual_reset_full))
            }
        }
        if (!state.error.isNullOrBlank()) {
            Text(state.error, style = MaterialTheme.typography.bodySmall, color = palette.error)
        }
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                state.loading -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrandedSpinner(20.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.lyrics_manual_searching),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.onSurfaceVariant,
                    )
                }
                state.candidates.isEmpty() && state.error.isNullOrBlank() -> Text(
                    stringResource(R.string.lyrics_manual_empty),
                    Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.onSurfaceVariant,
                )
                else -> state.candidates.forEach { candidate ->
                    ManualLyricsCandidateCard(
                        candidate = candidate,
                        applying = state.applying,
                        onPreview = { actions.onPreviewCandidate(candidate) },
                        onSelect = { actions.onApplyCandidate(candidate, onDone) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualLyricsCandidateCard(
    candidate: ManualLyricsCandidate,
    applying: Boolean,
    onPreview: () -> Unit,
    onSelect: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.surfaceContainerLow)
            .border(1.dp, palette.outlineVariant.copy(alpha = .55f), shape)
            .padding(12.dp)
            .testTag("manual-candidate-${candidate.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            candidate.title.ifBlank { stringResource(R.string.lyrics_manual_untitled) },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val details = listOfNotNull(
            candidate.artist.takeIf { it.isNotBlank() },
            candidate.album.takeIf { it.isNotBlank() },
            candidate.durationMs.takeIf { it > 0L }?.let(::clock),
        ).joinToString(" · ")
        if (details.isNotBlank()) {
            Text(details, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                candidate.source,
                Modifier
                    .clip(CircleShape)
                    .background(palette.surfaceContainerHigh)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                color = palette.onSurface,
                maxLines = 1,
            )
            ManualSyncBadge(candidate.syncStatus)
        }
        if (candidate.preview.isNotBlank()) {
            Text(
                candidate.preview,
                style = MaterialTheme.typography.bodySmall,
                color = palette.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandedOutlinedButton(onPreview, Modifier.weight(1f), enabled = !applying) {
                Text(stringResource(R.string.lyrics_manual_preview_button), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BrandedButton(onSelect, Modifier.weight(1f), enabled = !applying) {
                Text(stringResource(R.string.lyrics_manual_select_button), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ManualSyncBadge(status: LyricsSyncStatus) {
    val palette = MaterialTheme.colorScheme
    val (label, bg, ink) = when (status) {
        LyricsSyncStatus.SYNCED -> Triple(stringResource(R.string.lyrics_sync_synced), palette.primaryContainer, palette.onPrimaryContainer)
        LyricsSyncStatus.PLAIN -> Triple(stringResource(R.string.lyrics_sync_plain), palette.surfaceContainerHigh, palette.onSurfaceVariant)
        LyricsSyncStatus.INSTRUMENTAL -> Triple(stringResource(R.string.lyrics_sync_instrumental), palette.surfaceContainerHigh, palette.onSurfaceVariant)
        LyricsSyncStatus.UNKNOWN -> Triple(stringResource(R.string.lyrics_sync_unknown), palette.surfaceContainerHigh, palette.onSurfaceVariant)
    }
    Text(
        label,
        Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
        color = ink,
        maxLines = 1,
    )
}

@Composable
private fun AudioEffectsPane(
    tools: AudioToolsSettings,
    failureId: Long?,
    onChange: ((AudioToolsSettings) -> AudioToolsSettings) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AudioToolSlider("Реверберация", tools.reverb, 0f..1f, 99, failureId, ::formatPercent,
            icon = Icons.Outlined.GraphicEq, description = "Пространственное звучание") { v -> onChange { it.copy(reverb = v) } }
        AudioToolSlider("Эхо", tools.echo, 0f..1f, 99, failureId, ::formatPercent,
            icon = Icons.Outlined.Waves, description = "Повторение звука") { v -> onChange { it.copy(echo = v) } }
        AudioToolSlider("Искажение", tools.distortion, 0f..1f, 99, failureId, ::formatPercent,
            icon = Icons.AutoMirrored.Outlined.ShowChart, description = "Изменение характера звучания") { v -> onChange { it.copy(distortion = v) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioEnhancerPane(
    tools: AudioToolsSettings,
    failureId: Long?,
    onChange: ((AudioToolsSettings) -> AudioToolsSettings) -> Unit,
) {
    AudioToolSwitch("Улучшение звука", tools.enhancerEnabled, Icons.Outlined.GraphicEq, "Дополнительная обработка аудио") { enabled ->
        onChange { it.copy(enhancerEnabled = enabled) }
    }
    if (tools.enhancerEnabled) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AudioEnhancer.entries.forEach { enhancer ->
                BrandedChip(tools.enhancer == enhancer, { onChange { it.copy(enhancer = enhancer) } },
                    label = { Text(enhancer.label) })
            }
        }
        val percent = { value: Float -> "${audioSignedValue(value)}%" }
        AudioToolSlider("Чёткость вокала", tools.vocal, -50f..50f, 99, failureId, percent) { v -> onChange { it.copy(vocal = v) } }
        AudioToolSlider("Высокие частоты", tools.air, -50f..50f, 99, failureId, percent) { v -> onChange { it.copy(air = v) } }
        AudioToolSlider("Глубина баса", tools.depth, -50f..50f, 99, failureId, percent) { v -> onChange { it.copy(depth = v) } }
    }
    AudioToolSwitch("Нормализация громкости", tools.normalizeLoudness, Icons.AutoMirrored.Outlined.VolumeUp,
        "Выравнивание громкости по LUFS или ReplayGain") { enabled ->
        onChange { it.copy(normalizeLoudness = enabled) }
    }
}

@Composable
internal fun AudioToolSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    failureId: Long?,
    format: (Float) -> String,
    icon: ImageVector? = null,
    description: String? = null,
    onChange: (Float) -> Unit,
) {
    var draft by remember(value, failureId) { mutableFloatStateOf(value) }
    val formatted = format(draft)
    Column {
        AudioToolRow(label, icon, description) {
            Text(formatted, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
        }
        AudioHorizontalSlider(draft, { draft = it }, { onChange(draft) }, range, steps, label, formatted)
    }
}

@Composable
private fun AudioToolSwitch(
    label: String,
    checked: Boolean,
    icon: ImageVector? = null,
    description: String? = null,
    onChange: (Boolean) -> Unit,
) {
    AudioToolRow(label, icon, description, Modifier.heightIn(min = 56.dp)) {
        BrandedSwitch(checked, onChange, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun AudioToolRow(
    label: String,
    icon: ImageVector?,
    description: String?,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = palette.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (description != null) Text(description, color = palette.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        trailing()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioHorizontalSlider(
    value: Float,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    label: String,
    formatted: String,
    prominent: Boolean = false,
) {
    val palette = MaterialTheme.colorScheme
    Slider(value, onChange,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
            contentDescription = label
            stateDescription = formatted
        },
        valueRange = range, steps = steps, onValueChangeFinished = onFinished,
        thumb = {
            Box(Modifier.size(if (prominent) 16.dp else 14.dp, if (prominent) 32.dp else 27.dp)
                .background(palette.onSurface, CircleShape))
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(if (prominent) 10.dp else 6.dp)) {
                val rtl = layoutDirection == LayoutDirection.Rtl
                fun point(fraction: Float) = Offset(size.width * (if (rtl) 1f - fraction else fraction), center.y)
                drawLine(palette.onSurface.copy(alpha = .14f), point(0f), point(1f), size.height, StrokeCap.Round)
                val origin = if (range.start < 0f && range.endInclusive > 0f) {
                    -range.start / (range.endInclusive - range.start)
                } else 0f
                val current = state.coercedValueAsFraction
                if (abs(current - origin) > .001f) drawLine(palette.onSurface.copy(alpha = .70f),
                    point(origin), point(current), size.height, StrokeCap.Round)
            }
        },
    )
}

internal fun audioSignedValue(value: Float): String = value.roundToInt().let { if (it > 0) "+$it" else it.toString() }

