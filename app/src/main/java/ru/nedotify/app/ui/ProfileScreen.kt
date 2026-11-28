package ru.nedotify.app.ui

import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.tokens.DesignTokens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.semantics.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import ru.nedotify.app.data.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ProfileScreen(model:ProfileViewModel,library:LibraryViewModel,downloadsModel:DownloadsViewModel,playback:PlaybackConnection,onLibrary:(String)->Unit,onSettings:()->Unit) {
    val profile by model.profile.collectAsStateWithLifecycle()
    val favoriteCount by library.favoriteCount.collectAsStateWithLifecycle()
    val playlists by library.playlists.collectAsStateWithLifecycle()
    val downloads by downloadsModel.downloads.collectAsStateWithLifecycle()
    val period by model.reportPeriod.collectAsStateWithLifecycle()
    val state by model.report.collectAsStateWithLifecycle()
    var editing by rememberSaveable {mutableStateOf(false)}
    var historyLimit by rememberSaveable(period) {mutableIntStateOf(10)}
    val report=state.report
    LazyColumn(Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp + chromeBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(top=4.dp,bottom=6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Box(Modifier.size(132.dp),contentAlignment=Alignment.Center) {
                    Box(Modifier.size(120.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Blue.copy(alpha=.35f),Color(0xFF8951B5).copy(alpha=.38f)))).border(1.5.dp,Blue,CircleShape),contentAlignment=Alignment.Center) {
                        AnimatedIcon(AppIcons.Person,null,Modifier.size(62.dp),tint=MaterialTheme.colorScheme.onSurface)
                        if(profile.avatarUri.isNotBlank())AsyncImage(artworkModel(profile.avatarUri,false),"Фото профиля",Modifier.fillMaxSize(),contentScale=ContentScale.Crop,
                            error=androidx.compose.ui.graphics.painter.ColorPainter(Color.Transparent))
                    }
                    BrandedIconButton(model::selectAvatar,Modifier.align(Alignment.BottomEnd).size(48.dp),contentDescription="Выбрать фото профиля") {AnimatedIcon(AppIcons.Camera,null)}
                }
                if(profile.avatarUri.isNotBlank())BrandedTextButton(model::removeAvatar) {Text("Убрать фото профиля")}
                Text(profile.name,style=MaterialTheme.typography.headlineMedium,modifier=Modifier.padding(top=10.dp),maxLines=3,overflow=TextOverflow.Ellipsis)
                Text(profile.bio,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium,modifier=Modifier.padding(top=4.dp))
                BrandedTextButton({editing=true}) {AnimatedIcon(AppIcons.Edit,null,Modifier.size(16.dp));Spacer(Modifier.width(6.dp));Text("Редактировать профиль")}
            }
        }
        item {
            LiquidSectionHeading("Статистика")
            Row(Modifier.padding(top=10.dp).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                ReportPeriod.entries.forEach {value->BrandedChip(period==value,{model.selectReportPeriod(value)},label={Text(reportPeriodLabel(value))})}
            }
        }
        if(state.busy) item(key="profile-loading") {
            Column(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth().glass().padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                BrandedLinearProgress(null, Modifier.fillMaxWidth());Text("Считаем время прослушивания…",color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if(state.error!=null) item(key="profile-error") {LiquidListItem {EmptyState("Статистика недоступна",state.error.orEmpty(),"Повторить",model::retryReport)}}
        else if(report!=null) {
            item(key="profile-totals") {
                BoxWithConstraints(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth()) {
                    if(maxWidth<330.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale>=1.5f)Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        ProfileStatTile("Минут прослушано",(report.totalMs/60_000).toString(),AppIcons.Headphones,Modifier.fillMaxWidth())
                        ProfileStatTile("Любимых треков",favoriteCount.toString(),AppIcons.Favorite,Modifier.fillMaxWidth()){onLibrary("favorites")}
                        ProfileStatTile("Плейлистов",playlists.size.toString(),AppIcons.Queue,Modifier.fillMaxWidth()){onLibrary("playlists")}
                    } else Row(Modifier.height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        ProfileStatTile("Минут прослушано",(report.totalMs/60_000).toString(),AppIcons.Headphones,Modifier.weight(1f).fillMaxHeight())
                        ProfileStatTile("Любимых треков",favoriteCount.toString(),AppIcons.Favorite,Modifier.weight(1f).fillMaxHeight()){onLibrary("favorites")}
                        ProfileStatTile("Плейлистов",playlists.size.toString(),AppIcons.Queue,Modifier.weight(1f).fillMaxHeight()){onLibrary("playlists")}
                    }
                }
                Text("Любимые и плейлисты — вся коллекция",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=7.dp))
            }
            if(report.sessions==0) item(key="profile-empty") {
                LiquidListItem {EmptyState("Здесь появится ваша музыка","Слушайте треки: статистика считает фактически прослушанное время. Перемотка не добавляет минуты.","Открыть библиотеку",{onLibrary("all")})}
            } else {
                item(key="profile-chart") {
                    Column(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth().glass().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Text("Прослушивания за период",style=MaterialTheme.typography.titleMedium)
                        Text("${report.sessions} прослушиваний · ${report.uniqueTracks} треков · ${report.completedSessions} завершённых",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        ReportComparison(report.previousMs,report.changePercent)
                        ListeningChart(report.daily)
                    }
                }
                if(report.topTracks.isNotEmpty()) {
                    item(key="profile-top-heading") {LiquidListItem {LiquidSectionHeading("Топ треков")}}
                    val topQueue=report.topTracks.map {it.track}
                    items(report.topTracks.take(5),key={"top:${it.track.id}"}) {ranked->
                        SwipeToPlayNext({ playback.playNext(ranked.track) }, Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut)) {
                            Row(Modifier.fillMaxWidth().glass(14.dp).clickable {playback.play(ranked.track,topQueue)}.padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                                Cover(ranked.track.coverUrl,Modifier.size(48.dp))
                                Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                                    Text(ranked.track.title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium)
                                    Text(ranked.track.artist,maxLines=1,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
                                    Text("${listeningTime(ranked.listenedMs)} · ${ranked.sessions} прослушиваний",color=Blue,style=MaterialTheme.typography.labelSmall)
                                }
                                AnimatedIcon(AppIcons.PlayCircle,"Слушать ${ranked.track.title}",tint=Blue)
                            }
                        }
                    }
                }
                if(report.topArtists.isNotEmpty()) item(key="profile-top-artists") {
                    Column(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth().glass().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text("Топ исполнителей",style=MaterialTheme.typography.titleMedium)
                        report.topArtists.take(5).forEachIndexed {index,artist->
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("${index+1}",color=Blue,modifier=Modifier.width(28.dp))
                                Column(Modifier.weight(1f)) {Text(artist.name,maxLines=2,overflow=TextOverflow.Ellipsis);Text("${listeningTime(artist.listenedMs)} · ${artist.sessions} прослушиваний",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                LiquidSectionHeading("Быстрый доступ")
                ProfileShortcut("Любимые треки","$favoriteCount треков",AppIcons.Favorite){onLibrary("favorites")}
                ProfileShortcut("Мои плейлисты","${playlists.size} плейлистов",AppIcons.Queue){onLibrary("playlists")}
                ProfileShortcut("Скачанные треки","${downloads.count {it.download.state=="complete"}} треков на устройстве",AppIcons.Download){onLibrary("downloads")}
                ProfileShortcut("Настройки","Оформление, плеер и хранение",AppIcons.Settings,onSettings)
            }
        }
        if(!state.busy && state.error==null && report?.history?.isNotEmpty()==true) {
            item(key="profile-history-heading") {LiquidListItem {LiquidSectionHeading("История прослушивания")}}
            val queue=report.history.mapNotNull {it.track}.distinctBy {it.id}
            items(report.history.take(historyLimit),key={"history:${it.session.id}"}) {entry->
                val track=entry.track
                val playNext = track?.let { item -> { playback.playNext(item); Unit } }
                SwipeToPlayNext(playNext, Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut)) {
                    Column(Modifier.fillMaxWidth().glass(14.dp).then(if(track!=null)Modifier.clickable {playback.play(track,queue)} else Modifier).padding(13.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        Text(track?.title?:"Трек удалён из библиотеки",maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                        if(track!=null)Text(track.artist,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${historyDate(entry.session.startedAt)} · ${listeningTime(entry.session.listenedMs)} прослушано",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if(report.history.size>historyLimit)item {BrandedOutlinedButton({historyLimit+=20},Modifier.fillMaxWidth()){Text("Показать ещё")}}
        }
    }
    if(editing) {
        var name by rememberSaveable {mutableStateOf(profile.name)}
        var bio by rememberSaveable {mutableStateOf(profile.bio)}
        val saving by model.profileSave.collectAsStateWithLifecycle()
        val startedAt=rememberSaveable {saving.revision}
        val draft=ProfileDraft.of(name,bio)
        LaunchedEffect(saving.revision) {if(saving.revision>startedAt)editing=false}
        LiquidAlertDialog(onDismissRequest={if(!saving.busy)editing=false},title={Text("Мой профиль")},text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                BrandedField(name,{name=ProfileDraft.of(it,bio).name},label={Text("Имя")},enabled=!saving.busy,singleLine=true,modifier=Modifier.fillMaxWidth(),supportingText={Text("${name.length}/40")})
                BrandedField(bio,{bio=ProfileDraft.of(name,it).bio},label={Text("О себе")},enabled=!saving.busy,singleLine=false,minLines=2,maxLines=4,modifier=Modifier.fillMaxWidth(),supportingText={Text("${bio.length}/160")})
                (draft.error?:saving.error)?.let {Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})}
                if(saving.busy)BrandedLinearProgress(null, Modifier.fillMaxWidth())
            }
        },confirmButton={WindowAction({model.updateProfile(draft.name,draft.bio)},enabled=draft.valid && !saving.busy){Text("Сохранить")}},dismissButton={WindowAction({editing=false},enabled=!saving.busy){Text("Отмена")}})
    }
}

private val historyDateFormat=DateTimeFormatter.ofPattern("d MMM, HH:mm",Locale.forLanguageTag("ru"))
private fun historyDate(time:Long):String = historyDateFormat
    .format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
