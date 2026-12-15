package ru.nedotify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import ru.nedotify.app.R
import ru.nedotify.app.data.CatalogImportState
import ru.nedotify.app.data.PlaylistPlatform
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
import ru.nedotify.app.ui.style.controls.*

@Composable
internal fun PlaylistLinkFields(
    link: String, onLink: (String) -> Unit, onCheck: () -> Unit, checking: Boolean,
    preview: ParsedPlaylistPreview?, error: String?, enabled: Boolean = true,
) {
    val focus = LocalFocusManager.current
    BrandedField(
        link,
        onLink,
        Modifier.fillMaxWidth(),
        label = { Text("Ссылка на плейлист") },
        singleLine = true,
        isError = error != null,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            if (enabled && !checking && link.isNotBlank()) {
                focus.clearFocus()
                onCheck()
            }
        }),
    )
    BrandedOutlinedButton({ focus.clearFocus(); onCheck() }, enabled = enabled && !checking && link.isNotBlank()) {
        if (checking) {
            BrandedSpinner(16.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (checking) "Проверяем" else "Проверить")
    }
    LiquidSwap(preview, label = "playlist-preview",
        motion = { _, _ -> LiquidTransition.Fade }, resize = true) { shown ->
        shown?.let {
            val previewCover = it.coverUrl.ifBlank { it.tracks.firstOrNull { track -> track.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (previewCover.isNotBlank()) {
                        Cover(previewCover, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)), "Обложка ${it.title}")
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(it.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(trackCountLabel(it.tracks.size), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                it.warning?.let { warning ->
                    Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (it.tracks.isNotEmpty()) {
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        LazyColumn(
                            Modifier.fillMaxWidth().heightIn(max = 220.dp),
                            contentPadding = PaddingValues(vertical = 4.dp),
                        ) {
                            itemsIndexed(it.tracks, key = { index, track -> "$index:${track.key}" }) { index, track ->
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "${index + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.widthIn(min = 22.dp),
                                    )
                                    Cover(track.coverUrl, Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)))
                                    Column(Modifier.weight(1f)) {
                                        Text(track.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(track.artist, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (track.durationMs > 0) {
                                        Text(clock(track.durationMs), style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    LiquidSwap(error, label = "playlist-check-error",
        motion = { _, _ -> LiquidTransition.Fade }, resize = true) { shown ->
        shown?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    LiquidReveal((error != null || preview?.warning != null) && "spotify" in link.lowercase() &&
        !(error ?: preview?.warning).orEmpty().contains("подключите", ignoreCase = true)) {
        Text("Подключите Spotify в разделе «Музыкальные сервисы».", style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VkFallbackImportBlock(
    title: String,
    onTitle: (String) -> Unit,
    text: String,
    onText: (String) -> Unit,
    fileName: String?,
    onReadText: () -> Unit,
    onPickFile: () -> Unit,
    checking: Boolean,
    enabled: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BrandedField(
            title,
            onTitle,
            Modifier.fillMaxWidth(),
            label = { Text("Название плейлиста (необязательно)") },
            singleLine = true,
            enabled = enabled,
        )
        BrandedField(
            text,
            onText,
            Modifier.fillMaxWidth(),
            label = { Text("Список треков: Исполнитель — Название") },
            singleLine = false,
            minLines = 2,
            maxLines = 5,
            supportingText = { Text("По одному на строку (поддерживается копипаст из VK с длительностью)") },
            enabled = enabled,
        )
        fileName?.let {
            Text("Выбран файл: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BrandedTextButton(onReadText, enabled = enabled && text.isNotBlank() && !checking) {
                Text("Прочитать список треков")
            }
            BrandedOutlinedButton(onPickFile, enabled = enabled && !checking) {
                Text("Выбрать файл (M3U / TXT)")
            }
        }
    }
}

internal val playlistPlatformArtwork = mapOf(
    PlaylistPlatform.VK to (R.drawable.ic_import_vk to Color(0xFF0077FF)),
    PlaylistPlatform.SPOTIFY to (R.drawable.ic_import_spotify to Color(0xFF1DB954)),
    PlaylistPlatform.YOUTUBE to (R.drawable.ic_import_youtube to Color(0xFFFF3131)),
    PlaylistPlatform.YANDEX to (R.drawable.ic_import_yandex to Color(0xFFFFCC00)),
    PlaylistPlatform.SOUNDCLOUD to (R.drawable.ic_import_soundcloud to Color(0xFFFF6600)),
    PlaylistPlatform.DEEZER to (R.drawable.ic_import_deezer to Color(0xFFA238FF)),
)

@Composable
internal fun playlistTransferNotice(model: ConnectionsViewModel): TransferCaption? {
    val state by model.catalogImports.state.collectAsStateWithLifecycle()
    val finished = state.total > 0 && !state.importing && !state.paused
    var resultExpired by remember(state.playlistId, finished) { mutableStateOf(false) }
    LaunchedEffect(state.playlistId, finished) {
        if (finished) {
            delay(6_000)
            resultExpired = true
        }
    }
    return if (state.importing || finished && !resultExpired) transferCaption(state) else null
}

internal enum class TransferPhase { Reading, Extracted, Queued, Processing, Paused, Finished, Failed }

internal data class TransferCaption(val phase: TransferPhase, val text: String)

private fun transferCaption(state: CatalogImportState): TransferCaption? = when {
    state.importing -> TransferCaption(TransferPhase.Processing, "Обработано · ${state.processed} из ${state.total}")
    state.paused -> TransferCaption(TransferPhase.Paused, "Перенос приостановлен")
    state.total == 0 -> null
    state.cancelled -> TransferCaption(TransferPhase.Finished, "Перенос отменён · добавлено ${state.completed}")
    state.completed == 0 && state.duplicates > 0 && state.unavailable == 0 ->
        TransferCaption(TransferPhase.Finished, "Все треки уже были в списке")
    state.completed == 0 -> TransferCaption(
        TransferPhase.Failed,
        if (state.unavailable > 0) "Не удалось найти треки · 0 из ${state.total}" else "Перенос не завершён · 0 добавлено",
    )
    state.unavailable > 0 -> TransferCaption(
        TransferPhase.Finished,
        "Добавлено ${state.completed} из ${state.total} · ${state.unavailable} не удалось найти",
    )
    state.completed < state.total -> TransferCaption(TransferPhase.Finished, "Добавлено ${state.completed} из ${state.total}")
    else -> TransferCaption(TransferPhase.Finished, "Добавлено · ${trackCountLabel(state.completed)}")
}

@Composable
internal fun LibrarySetupProgress(transfers: TransfersViewModel, connections: ConnectionsViewModel) {
    LocalScanProgress(transfers)
    CatalogImportSummary(connections)
}

@Composable
internal fun LocalScanProgress(transfers: TransfersViewModel, compact: Boolean = false) {
    val scanned by transfers.localScanState.collectAsStateWithLifecycle()
    LiquidSwap(scanned, Modifier.fillMaxWidth(), label = "local-scan",
        contentKey = { it != null }, motion = { _, _ -> LiquidTransition.Fade }, resize = true) { count ->
        if (count != null) SettingsControlGroup(compact) {
            Text("Поиск музыки на устройстве", style = MaterialTheme.typography.titleMedium)
            Text("Обработано треков: $count", style = MaterialTheme.typography.bodySmall)
            BrandedLinearProgress(null, Modifier.fillMaxWidth())
        }
    }
}
