package ru.nedotify.app.ui

import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.tokens.DesignTokens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.style.controls.*
import java.util.Locale

@Immutable
private data class ExportRowUiState(
    val waiting: Boolean = false,
    val exportingThis: Boolean = false,
    val anyExportActive: Boolean = false,
)

@Composable
fun DownloadCard(row:DownloadWithTrack,model:DownloadsViewModel,playback:PlaybackConnection,queue:List<Track>,
    number: Int? = null, active: Boolean = false, playing: Boolean = false, onFavorite: (() -> Unit)? = null,
    availability: TrackAvailability? = null) {
    val item=row.download;val track=row.track
    val effectiveAvailability = if (item.state == "complete") TrackAvailability.AVAILABLE else availability
    val exportState by remember(model, track.id) {
        combine(model.exporting, model.activeExportIds, model.waitingForExport) { exporting, activeIds, waitingIds ->
            ExportRowUiState(
                waiting = track.id in waitingIds,
                exportingThis = track.id in activeIds || exporting == track.id,
                anyExportActive = exporting != null || activeIds.isNotEmpty(),
            )
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(ExportRowUiState())
    var confirmRemove by remember {mutableStateOf(false)}
    var now by remember(item.trackId, item.retryNotBefore) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(item.state, item.retryNotBefore) {
        if (item.state == "queued" && item.retryNotBefore > System.currentTimeMillis()) {
            while (true) {
                val remaining = item.retryNotBefore - System.currentTimeMillis()
                now = System.currentTimeMillis()
                if (remaining <= 0L) break
                delay(minOf(remaining, 1_000L))
            }
        }
    }
    val playNext: (() -> Unit)? = if (item.state == "complete") ({ playback.playNext(track) }) else null
    val colors = MaterialTheme.colorScheme
    val surface = when {
        number == null -> Modifier.glass()
        active -> Modifier.clip(RoundedCornerShape(6.dp)).background(colors.onSurface.copy(alpha = .065f))
            .semantics { selected = true }
        else -> Modifier
    }
    val enqueue: (() -> Unit)? = if (item.state == "complete") ({ playback.addToQueue(track) }) else null
    LibraryTrackSwipe(track.id, true, playNext, enqueue, onFavorite) {
        Column(Modifier.fillMaxWidth().then(surface).clickable(enabled=item.state=="complete"){playback.play(track,queue)}
            .padding(
                horizontal = if (number == null) DesignTokens.Spacing.md.dp else 0.dp,
                vertical = if (number == null) DesignTokens.Spacing.md.dp else 6.dp,
            )) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                if (number != null) Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                    if (active) PlaylistPlaybackMark(playing)
                    else Text(number.toString(), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                Cover(track.coverUrl,Modifier.size(if (number == null) 48.dp else 40.dp))
                Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                    Text(track.title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall,
                        color=if (active) colors.primary else colors.onSurface)
                    Text(track.artist,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    LiquidSwap(item.state, label = "download-state", motion = { _, _ -> LiquidTransition.Fade }, resize = true) { phase ->
                    Text(when(phase) {
                        "complete"->"Скачано · ${downloadSize(item.bytes)}"
                        "downloading"->if (item.percent >= 99f) "Проверка аудио… · ${downloadSize(item.bytes)}"
                            else "${if(item.percent>=0)"${item.percent.toInt()}% · " else ""}${downloadSize(item.bytes)}"
                        "preparing"->"Подготовка загрузки…"
                        "queued" -> {
                            val remainingMs = (item.retryNotBefore - now).coerceAtLeast(0L)
                            if (remainingMs > 0L) {
                                val sec = (remainingMs + 999L) / 1000L
                                val wait = if (sec >= 60) "${sec / 60} мин ${sec % 60} с" else "$sec с"
                                "Повтор через $wait" + item.error.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
                            } else {
                                item.error.takeIf { it.isNotBlank() } ?: "В очереди · ожидание сети или свободного места"
                            }
                        }
                        "paused"->"На паузе · ${downloadSize(item.bytes)}"
                        "removing"->"Удаление…"
                        "failed" -> item.error.ifBlank {
                            if (effectiveAvailability == TrackAvailability.UNAVAILABLE) "Трек недоступен в источнике" else "Загрузка прервана"
                        }
                        else->item.error.ifBlank {"Загрузка прервана"}
                    },style=MaterialTheme.typography.labelMedium,
                        color=if (phase == "failed" && effectiveAvailability == TrackAvailability.UNAVAILABLE) colors.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                LiquidSwap(item.state,Modifier.size(48.dp),label="download-action",
                    motion = { _, _ -> LiquidTransition.Fade }) { phase ->
                when(phase) {
                    "queued","preparing","downloading"->BrandedIconButton({model.pauseDownload(track.id)},contentDescription="Приостановить загрузку"){AnimatedIcon(AppIcons.Pause,null)}
                    "paused","failed"->BrandedIconButton({model.resumeDownload(track.id)},contentDescription=if(phase=="failed")"Повторить загрузку" else "Продолжить загрузку"){AnimatedIcon(AppIcons.Play,null,tint=Blue)}
                    "remove_failed"->BrandedIconButton({model.removeDownload(track.id)},contentDescription="Повторить удаление"){AnimatedIcon(AppIcons.Refresh,null,tint=Blue)}
                    "complete"->AnimatedIcon(AppIcons.CheckCircle,"Доступен без сети",tint=Blue,modifier=Modifier.padding(12.dp))
                }
                }
                if(item.state!="removing")BrandedIconButton({confirmRemove=true},contentDescription=if(item.state in setOf("complete","remove_failed"))"Удалить скачанное" else "Отменить загрузку"){AnimatedIcon(AppIcons.Delete,null)}
            }
            LiquidReveal(exportState.waiting || item.state == "complete") {
                when {
                    item.state != "complete" && exportState.waiting ->
                        BrandedTextButton(onClick = { model.cancelExportWait(track.id) }) {
                            Text("Отменить сохранение аудиофайла")
                        }
                    item.state == "complete" && exportState.exportingThis ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Сохраняем M4A…",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            BrandedTextButton(onClick = { model.cancelExportWait(track.id) }) {
                                Text("Отменить")
                            }
                        }
                    else ->
                        BrandedTextButton(
                            onClick = { model.exportDownload(track.id) },
                            enabled = !exportState.anyExportActive && item.state == "complete",
                        ) {
                            AnimatedIcon(AppIcons.Export, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Сохранить аудиофайл (M4A)")
                        }
                }
            }
            LiquidReveal(item.state=="downloading") {
                val modifier=Modifier.fillMaxWidth().padding(top=9.dp).height(3.dp).semantics {contentDescription="Ход загрузки ${track.title}"}
                LiquidSwap(item.percent >= 0, label = "download-progress",
                    motion = { _, _ -> LiquidTransition.Fade }) { known ->
                    if(known)BrandedLinearProgress(item.percent / 100f, modifier)
                    else BrandedLinearProgress(null,modifier)
                }
            }
        }
    }
    if(confirmRemove)LiquidAlertDialog(onDismissRequest={confirmRemove=false},
        title={LiquidMenuHeader(track.title, track.artist, artwork = track.coverUrl)},
        text={Column {
            Text(if(item.state=="complete")"Удалить скачанную музыку?" else "Отменить загрузку?",
                style=MaterialTheme.typography.titleMedium)
            Text("Трек останется в библиотеке и плейлистах.",
                style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,
                modifier=Modifier.padding(top=8.dp,bottom=12.dp))
            LiquidMenuDivider()
            LiquidMenuAction("Оставить", {confirmRemove=false}, AppIcons.Close, closeOnClick = true)
            LiquidMenuAction("Удалить", {model.removeDownload(track.id);confirmRemove=false},
                AppIcons.Delete, destructive=true, closeOnClick = true)
        }}, confirmButton={})
}

fun downloadSize(bytes:Long):String=if(bytes<1024*1024)"${bytes.coerceAtLeast(0)/1024} КБ" else "%.1f МБ".format(Locale.ROOT,bytes/1048576.0)
