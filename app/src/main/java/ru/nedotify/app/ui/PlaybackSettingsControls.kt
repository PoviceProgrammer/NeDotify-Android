package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.R
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.AudioWriteFailure
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedSlider
import kotlin.math.roundToInt

@Composable
internal fun PlaybackSettingsControls(
    settings: AudioSettings,
    onChange: ((AudioSettings) -> AudioSettings) -> Unit,
    lyricsFollow: Boolean,
    onLyricsFollow: (Boolean) -> Unit,
    failure: AudioWriteFailure?,
) {
    var seconds by remember(settings.crossfadeSeconds, failure?.id) { mutableFloatStateOf(settings.crossfadeSeconds.toFloat()) }
    val roundedSeconds = seconds.roundToInt()
    val reduced = LocalReduceMotion.current
    val palette = MaterialTheme.colorScheme
    val highLabel = stringResource(R.string.settings_playback_quality_high)
    val standardLabel = stringResource(R.string.settings_playback_quality_standard)
    val dataSaverLabel = stringResource(R.string.settings_playback_quality_data_saver)
    val streamQualityChoices = remember(highLabel, standardLabel, dataSaverLabel) {
        listOf("high" to highLabel, "standard" to standardLabel, "dataSaver" to dataSaverLabel)
    }
    val crossfadeActive = roundedSeconds > 0
    val badgeBg by animateColorAsState(
        if (crossfadeActive) palette.primaryContainer else palette.surfaceContainerHigh,
        BrandedMotion.switch(reduced),
        label = "crossfade-badge-bg",
    )
    val badgeInk by animateColorAsState(
        if (crossfadeActive) palette.onPrimaryContainer else palette.onSurfaceVariant,
        BrandedMotion.switch(reduced),
        label = "crossfade-badge-ink",
    )
    val crossfadeSliderLabel = stringResource(R.string.settings_playback_crossfade_slider_cd)

    Column(Modifier.fillMaxWidth().testTag("playback-settings"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SoundSettingsError(failure)
        SoundSettingsCard {
            SoundSettingsCaption(stringResource(R.string.settings_playback_quality_title))
            SoundSettingsSegments(streamQualityChoices, settings.quality) { quality -> onChange { it.copy(quality = quality) } }
            SoundSettingsNote(stringResource(R.string.settings_playback_quality_note))
        }
        SoundSettingsCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoundSettingsCaption(stringResource(R.string.settings_playback_crossfade_title), Modifier.weight(1f))
                Box(Modifier.clip(CircleShape).background(badgeBg).padding(horizontal = 10.dp, vertical = 4.dp)) {
                    AnimatedContent(
                        targetState = roundedSeconds,
                        transitionSpec = {
                            if (reduced) EnterTransition.None togetherWith ExitTransition.None
                            else fadeIn(BrandedMotion.switch(false)) togetherWith fadeOut(BrandedMotion.press(false))
                        },
                        label = "crossfade-seconds-label",
                    ) { value ->
                        Text(
                            stringResource(R.string.settings_playback_crossfade_seconds, value),
                            Modifier.testTag("crossfade-seconds"),
                            style = MaterialTheme.typography.labelLarge,
                            color = badgeInk,
                            maxLines = 1,
                        )
                    }
                }
            }
            Column {
                BrandedSlider(seconds, { seconds = it }, Modifier.fillMaxWidth().semantics {
                    contentDescription = crossfadeSliderLabel
                }, valueRange = 0f..12f, steps = 11, showSteps = false, onValueChangeFinished = {
                    val requested = seconds.roundToInt()
                    onChange { it.copy(crossfadeSeconds = requested) }
                })
                CrossfadeScale()
            }
            SoundSettingsNote(stringResource(R.string.settings_playback_crossfade_note))
        }
        SoundSettingsCard {
            SoundSettingsCaption(stringResource(R.string.settings_playback_section_playback_lyrics))
            Column {
                SettingSwitch(
                    stringResource(R.string.settings_playback_autoplay_title),
                    stringResource(R.string.settings_playback_autoplay_subtitle),
                    settings.autoplay,
                ) { enabled ->
                    onChange { it.copy(autoplay = enabled) }
                }
                SoundSettingsDivider()
                SettingSwitch(
                    stringResource(R.string.settings_playback_lyrics_follow_title),
                    stringResource(R.string.settings_playback_lyrics_follow_subtitle),
                    lyricsFollow,
                    onLyricsFollow,
                )
            }
        }
    }
}

@Composable
private fun CrossfadeScale() {
    val palette = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Canvas(Modifier.fillMaxWidth().height(6.dp)) {
            repeat(13) { index ->
                val major = index % 6 == 0
                val x = size.width * index / 12
                drawLine(palette.onSurfaceVariant.copy(alpha = if (major) .60f else .34f),
                    Offset(x, 0f), Offset(x, if (major) size.height else size.height * .55f), 1.dp.toPx())
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(0, 6, 12).forEach { mark ->
                Text(
                    stringResource(R.string.settings_playback_crossfade_scale_mark, mark),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun SoundSettingsCard(verticalPadding: androidx.compose.ui.unit.Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val palette = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(shape).background(palette.surfaceContainer)
        .border(1.dp, palette.outlineVariant.copy(alpha = .65f), shape).padding(horizontal = 16.dp, vertical = verticalPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
internal fun SoundSettingsDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
}

@Composable
internal fun SoundSettingsCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun SoundSettingsNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SoundSettingsError(failure: AudioWriteFailure?) {
    if (failure != null) Text(failure.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun <T> SoundSettingsSegments(
    options: List<Pair<T, String>>,
    selected: T?,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val motion = BrandedMotion.switch<Color>(LocalReduceMotion.current)
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(palette.surfaceContainerLow)
        .border(1.dp, palette.outlineVariant, CircleShape).padding(3.dp).selectableGroup()) {
        options.forEach { (value, label) ->
            val chosen = value == selected
            val background by animateColorAsState(if (chosen) palette.primary else Color.Transparent, motion, label = "setting-selection")
            val ink by animateColorAsState(if (chosen) palette.onPrimary else palette.onSurfaceVariant, motion, label = "setting-label")
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                .background(background.copy(alpha = if (enabled) background.alpha else background.alpha * .45f))
                .selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(value) })
                .padding(horizontal = 4.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    color = if (enabled) ink else ink.copy(alpha = .60f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
