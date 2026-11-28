package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.work.WorkManager
import ru.nedotify.app.R
import ru.nedotify.app.data.CatalogImportState
import ru.nedotify.app.data.PlaylistPlatform
import java.util.UUID
import kotlinx.coroutines.delay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.ParsedPlaylistPreview
import ru.nedotify.app.ui.state.ConnectionsViewModel
import ru.nedotify.app.ui.state.TransfersViewModel
import ru.nedotify.app.ui.style.BrandedReveal
import ru.nedotify.app.ui.style.controls.*

@Composable
internal fun PlaylistLinkFields(
    link: String, onLink: (String) -> Unit, onCheck: () -> Unit, checking: Boolean,
    preview: ParsedPlaylistPreview?, error: String?, enabled: Boolean = true,
) {
    val focus = LocalFocusManager.current
    BrandedField(link, onLink, Modifier.fillMaxWidth(), label = { Text("Ссылка на плейлист") },
        singleLine = true, isError = error != null, enabled = enabled)
    BrandedOutlinedButton({ focus.clearFocus(); onCheck() }, enabled = enabled && !checking && link.isNotBlank()) {
        if (checking) {
            BrandedSpinner(16.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (checking) "Проверяем" else "Проверить")
    }
    // Preview and error arrive from a state change, not from scroll - revealed through the Branded voice.
    BrandedReveal(preview != null) {
        preview?.let {
            Column {
                Text(it.title, style = MaterialTheme.typography.titleMedium)
                Text(trackCountLabel(it.tracks.size))
                it.warning?.let { warning -> Text(warning, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
    BrandedReveal(error != null) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if ((error != null || preview?.warning != null) && "spotify" in link.lowercase() &&
        !(error ?: preview?.warning).orEmpty().contains("подключите", ignoreCase = true)) {
        Text("Аккаунт Spotify можно подключить в Настройках.", style = MaterialTheme.typography.bodySmall)
    }
}

private val playlistPlatformArtwork = mapOf(
    PlaylistPlatform.VK to (R.drawable.ic_import_vk to Color(0xFF0077FF)),
    PlaylistPlatform.SPOTIFY to (R.drawable.ic_import_spotify to Color(0xFF1DB954)),
    PlaylistPlatform.YOUTUBE to (R.drawable.ic_import_youtube to Color(0xFFFF3131)),
    PlaylistPlatform.YANDEX to (R.drawable.ic_import_yandex to Color(0xFFFFCC00)),
    PlaylistPlatform.SOUNDCLOUD to (R.drawable.ic_import_soundcloud to Color(0xFFFF6600)),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaylistLinkDialog(model: ConnectionsViewModel, onDismiss: () -> Unit) {
    val state by model.playlistLink.collectAsStateWithLifecycle()
    val transfer by model.catalogImports.state.collectAsStateWithLifecycle()
    val requestId = state.requestId
    val context = LocalContext.current
    val work = if (requestId != null) {
        val info = remember(context, requestId) {
            WorkManager.getInstance(context).getWorkInfoByIdFlow(UUID.fromString(requestId))
        }
        info.collectAsStateWithLifecycle(initialValue = null).value
    } else null
    val locked = state.submitting || state.submitted
    var vkText by remember(state.platform, state.link) { mutableStateOf("") }
    var showVkText by remember(state.platform, state.link) { mutableStateOf(false) }
    var choosingPlatform by remember { mutableStateOf(false) }
    val shownCount = key(state.platform, state.link) {
        animateIntAsState(state.extracted,
            if (LocalReduceMotion.current) snap() else tween((state.extracted * 45).coerceIn(160, 2_000), easing = LinearEasing),
            label = "playlist-extracted-count").value
    }
    val progress = when {
        state.submitted && requestId == transfer.playlistId -> transferCaption(transfer)
        state.submitted && work?.state?.isFinished == true -> "Импорт не запустился"
        state.submitted || state.submitting -> "Плейлист в очереди на перенос"
        state.preview != null || state.extracted > 0 -> "Извлечено · ${trackCountLabel(shownCount.coerceAtLeast(1))}"
        state.checking -> "Читаем плейлист"
        else -> null
    }
    val dismiss = { if (!state.submitting) { model.dismissPlaylistLink(); onDismiss() } }
    NeDotifyDialog(dismiss) {
        WindowPanel(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                WindowTitle { Text("Импорт плейлистов", Modifier.semantics { heading() }) }
                if (!locked) {
                    Text("Откуда перенести", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val current = state.platform
                    val showChoices = choosingPlatform || current == null
                    val platforms = if (showChoices) PlaylistPlatform.entries else listOf(current)
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        platforms.forEach { platform ->
                            val (art, tint) = playlistPlatformArtwork.getValue(platform)
                            val selected = state.platform == platform
                            val colors = MaterialTheme.colorScheme
                            // The selection tone settles smoothly instead of flipping between states.
                            val rowTone by animateColorAsState(
                                if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
                                label = "platform-row")
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                                .background(rowTone)
                                    .selectable(selected, role = if (showChoices) Role.RadioButton else Role.Button) {
                                        if (showChoices && !selected) model.selectPlaylistPlatform(platform)
                                        choosingPlatform = !showChoices
                                    }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                AnimatedIcon(painterResource(art), null, Modifier.size(20.dp), tint,
                                    motion = platform.name, selected = selected)
                                Text(platform.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                if (!showChoices) Text("Изменить", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                                else if (selected) AnimatedIcon(AppIcons.Check, null, Modifier.size(18.dp), tint = colors.primary)
                            }
                        }
                    }
                    if (state.platform != null) {
                        PlaylistLinkFields(state.link, model::editPlaylistLink, model::checkPlaylistLink,
                            state.checking, state.preview, state.error, !state.submitting)
                        if (state.platform == PlaylistPlatform.VK && state.preview == null && (showVkText || state.error != null)) {
                            if (showVkText) {
                                BrandedField(vkText, { vkText = it.take(65_536) }, Modifier.fillMaxWidth(),
                                    label = { Text("Исполнитель — название") }, singleLine = false, minLines = 2, maxLines = 4,
                                    supportingText = { Text("По одному треку на строку") })
                                BrandedTextButton({ model.checkVkTrackList(vkText) }, enabled = vkText.isNotBlank() && !state.checking) {
                                    Text("Прочитать список треков")
                                }
                            } else BrandedTextButton({ showVkText = true }) { Text("Вставить список треков VK") }
                        }
                    }
                } else {
                    state.preview?.let { Text(it.title, style = MaterialTheme.typography.titleMedium) }
                    if (requestId == transfer.playlistId) {
                        transfer.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (transfer.paused && !transfer.importing) {
                            BrandedTextButton(model.catalogImports::resume) { Text("Продолжить перенос") }
                        }
                    }
                }
                progress?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                WindowAction(dismiss, enabled = !state.submitting) { Text("Закрыть") }
                if (!locked) WindowAction(model::submitPlaylistLink, enabled = state.preview != null && !state.checking,
                    primary = true) { Text("Перенести") }
            }
        }
    }
}

@Composable
internal fun playlistTransferNotice(model: ConnectionsViewModel): String? {
    val state by model.catalogImports.state.collectAsStateWithLifecycle()
    var showResult by remember { mutableStateOf(false) }
    LaunchedEffect(state.playlistId, state.importing, state.paused, state.total) {
        showResult = state.total > 0 && !state.importing && !state.paused
        if (showResult) {
            delay(6_000)
            showResult = false
        }
    }
    return if (state.importing || showResult) transferCaption(state) else null
}

private fun transferCaption(state: CatalogImportState): String? = when {
    state.importing -> "Обработано · ${state.processed} из ${state.total}"
    state.paused -> "Перенос приостановлен"
    state.total == 0 -> null
    state.completed == 0 -> "Перенос не завершён · 0 добавлено"
    state.completed < state.total -> "Перенесено · ${state.completed} из ${state.total}"
    else -> "Перенесено · ${trackCountLabel(state.completed)}"
}

@Composable
internal fun LibrarySetupProgress(transfers: TransfersViewModel, connections: ConnectionsViewModel) {
    val scanned by transfers.localScanState.collectAsStateWithLifecycle()
    scanned?.let { count ->
        Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Поиск музыки на устройстве", style = MaterialTheme.typography.titleMedium)
            Text("Обработано треков: $count", style = MaterialTheme.typography.bodySmall)
            BrandedLinearProgress(null, Modifier.fillMaxWidth())
        }
    }
    CatalogImportSummary(connections)
}
