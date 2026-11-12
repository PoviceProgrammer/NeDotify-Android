package ru.nedotify.app.ui

import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.tokens.DesignTokens

import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import ru.nedotify.app.data.*
import java.util.Locale

@Composable
fun DownloadCard(row:DownloadWithTrack,model:DownloadsViewModel,playback:PlaybackConnection,queue:List<Track>) {
    val item=row.download;val track=row.track
    var confirmRemove by remember {mutableStateOf(false)}
    Column(Modifier.fillMaxWidth().glass(14.dp).clickable(enabled=item.state=="complete"){playback.play(track,queue)}
        .animateContentSize(tween(300,easing=LiquidEase)).padding(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Cover(track.coverUrl,Modifier.size(48.dp))
            Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                Text(track.title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelLarge)
                Text(track.artist,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                LiquidSwap(item.state,label="download-state") { phase ->
                Text(when(phase) {
                    "complete"->"Скачано · ${downloadSize(item.bytes)}"
                    "downloading"->"${if(item.percent>=0)"${item.percent.toInt()}% · " else ""}${downloadSize(item.bytes)}"
                    "preparing"->"Подготовка загрузки…"
                    "queued"->"В очереди · ожидание сети или свободного места"
                    "paused"->"На паузе · ${downloadSize(item.bytes)}"
                    "removing"->"Удаление…"
                    else->item.error.ifBlank {"Загрузка прервана"}
                },style=MaterialTheme.typography.labelMedium,color=if(phase=="complete")Blue else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            LiquidSwap(item.state,Modifier.size(48.dp),label="download-action") { phase ->
            when(phase) {
                "queued","preparing","downloading"->IconButton({model.pauseDownload(track.id)}){Icon(Icons.Filled.Pause,"Приостановить загрузку")}
                "paused","failed"->IconButton({model.resumeDownload(track.id)}){Icon(Icons.Filled.PlayArrow,if(phase=="failed")"Повторить загрузку" else "Продолжить загрузку",tint=Blue)}
                "remove_failed"->IconButton({model.removeDownload(track.id)}){Icon(Icons.Outlined.Refresh,"Повторить удаление",tint=Blue)}
                "complete"->Icon(Icons.Outlined.CheckCircle,"Доступен без сети",tint=Blue,modifier=Modifier.padding(12.dp))
            }
            }
            if(item.state!="removing")IconButton({confirmRemove=true}){Icon(Icons.Outlined.DeleteOutline,if(item.state in setOf("complete","remove_failed"))"Удалить скачанное" else "Отменить загрузку")}
        }
        LiquidReveal(item.state=="downloading") {
            val modifier=Modifier.fillMaxWidth().padding(top=9.dp).height(3.dp).semantics {contentDescription="Ход загрузки ${track.title}"}
            val progress=animatedProgress(item.percent/100f)
            LiquidSwap(item.percent>=0,label="download-progress") { known ->
                if(known)LinearProgressIndicator(progress={progress.value},modifier=modifier,color=Blue)
                else LinearProgressIndicator(modifier=modifier,color=Blue)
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
            LiquidMenuAction("Оставить", {confirmRemove=false}, Icons.Outlined.Close)
            LiquidMenuAction("Удалить", {model.removeDownload(track.id);confirmRemove=false},
                Icons.Outlined.DeleteOutline, destructive=true)
        }}, confirmButton={})
}

fun downloadSize(bytes:Long):String=if(bytes<1024*1024)"${bytes.coerceAtLeast(0)/1024} КБ" else "%.1f МБ".format(Locale.ROOT,bytes/1048576.0)
