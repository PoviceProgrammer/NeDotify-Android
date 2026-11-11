package ru.nedotify.app.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.*

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag

@Composable
fun PlayerScreen(playback:PlaybackConnection,library:LibraryViewModel,lyricsModel:LyricsViewModel,settings:SettingsViewModel,onClose:()->Unit={},handleBack:Boolean=true) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val lyrics by lyricsModel.lyricsState.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    var tab by rememberSaveable {mutableIntStateOf(0)}
    val trackIndex=remember(tracks){tracks.associateBy {it.id}}
    val current=trackIndex[now.id]
    val queueKeys=remember(now.queue){queueItemKeys(now.queue)}
    LaunchedEffect(now.id,tab){if(tab==2 && now.id.isNotBlank())lyricsModel.loadLyrics()}
    BackHandler(handleBack && tab!=0){tab=0}
    if(tab==0) {
        LiquidPlayerContent(now,current?.favorite,current?.let {track->{library.favorite(track)}},
            playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat,
            onQueue={tab=1},onLyrics={tab=2},onClose=onClose,
            timeline={PlayerTimeline(playback,now.id,now.duration)},sourceLabel=current?.source?.let {source->
                when(source){"local"->"На устройстве";"soundcloud"->"SoundCloud";"youtube"->"YouTube Music · экспериментально";else->source}
            })
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton({tab=0},Modifier.size(48.dp)){Icon(LiquidIcons.Back,"К плееру")}
            Text(if(tab==1)"Очередь" else "Текст песни",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            IconButton({tab=if(tab==1)2 else 1},Modifier.size(48.dp)) {
                Icon(if(tab==1)LiquidIcons.Lyrics else LiquidIcons.Queue,if(tab==1)"Открыть текст" else "Открыть очередь")
            }
            IconButton(onClose,Modifier.size(48.dp)){Icon(LiquidIcons.Close,"Свернуть плеер")}
        }
        if(tab==2) LyricsHost(playback,lyricsModel,lyrics,now.id,now.duration,appearance.lyricsAutoScroll,Modifier.weight(1f).fillMaxWidth())
        else LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            if(now.queue.isEmpty())item {EmptyState("Очередь пуста","Выберите трек в библиотеке или поиске")}
            if(now.queue.size>1)item(key="clear-queue") {TextButton(playback::clearQueue){Text("Очистить очередь, оставив текущий трек")}}
            itemsIndexed(now.queue,key={index,_->queueKeys[index]}) {index,item->
                val active=index==now.activeIndex
                var menu by remember {mutableStateOf(false)}
                Row(Modifier.fillMaxWidth().heightIn(min=76.dp).semantics {selected=active}
                    .background(if(active)MaterialTheme.colorScheme.primary.copy(alpha=.09f) else androidx.compose.ui.graphics.Color.Transparent,
                        androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(start=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(onClickLabel="Слушать "+item.title){playback.queueIndex(index)}.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.width(26.dp),contentAlignment=Alignment.Center) {
                            if(active)Icon(LiquidIcons.Wave,"Текущий трек",tint=Blue,modifier=Modifier.size(18.dp))
                            else Text((index+1).toString(),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Cover(item.artwork,Modifier.size(44.dp))
                        Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                            Text(item.title.ifBlank {"Без названия"},maxLines=2,overflow=TextOverflow.Ellipsis,
                                color=if(active)Blue else MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.bodyMedium)
                            Text(item.artist,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            (item.durationMs.takeIf {it>0}?:trackIndex[item.id]?.durationMs)?.takeIf {it>0}?.let {
                                Text(clock(it),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Box {
                        IconButton({menu=true},Modifier.size(48.dp)){Icon(LiquidIcons.More,"Действия в очереди: "+item.title)}
                        DropdownMenu(menu,{menu=false}) {
                            DropdownMenuItem(text={Text("Выше")},enabled=index>0,onClick={menu=false;playback.moveQueueItem(index,index-1)})
                            DropdownMenuItem(text={Text("Ниже")},enabled=index<now.queue.lastIndex,onClick={menu=false;playback.moveQueueItem(index,index+1)})
                            DropdownMenuItem(text={Text("Убрать из очереди")},onClick={menu=false;playback.removeQueueItem(index)})
                        }
                    }
                }
            }
        }
        now.error?.let {Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
            modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(vertical=6.dp))}
        PlayerTransport(now,playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat)
    }
}

@Composable
internal fun PlayerTransport(now:NowPlaying,onShuffle:()->Unit,onPrevious:()->Unit,onToggle:()->Unit,onNext:()->Unit,onRepeat:()->Unit) {
    val hasTrack=now.id.isNotBlank()
    val pause=now.playing || now.buffering && now.playWhenReady
    val palette=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top=17.dp,bottom=8.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
        IconToggleButton(now.shuffle,{onShuffle()},Modifier.size(48.dp),enabled=hasTrack) {
            Icon(LiquidIcons.Shuffle,"Перемешивание",Modifier.size(23.dp),tint=if(now.shuffle)palette.primary else palette.onSurfaceVariant)
        }
        IconButton(onPrevious,Modifier.size(48.dp),enabled=hasTrack){Icon(LiquidIcons.Previous,"Предыдущий трек",Modifier.size(26.dp))}
        Box(Modifier.size(66.dp).testTag("liquid-full-toggle").clip(CircleShape)
            .background(if(hasTrack)palette.primary else palette.onSurface.copy(alpha=.12f))
            .semantics {
                contentDescription=toggleLabel(now.playing,now.buffering,now.playWhenReady)
                if(now.buffering)stateDescription="Буферизация"
            }.clickable(enabled=hasTrack,role=Role.Button,onClick=onToggle),contentAlignment=Alignment.Center) {
            if(now.buffering)CircularProgressIndicator(Modifier.size(48.dp),color=palette.onPrimary,strokeWidth=2.dp)
            Icon(if(pause)LiquidIcons.Pause else LiquidIcons.Play,null,Modifier.size(29.dp),
                tint=if(hasTrack)palette.onPrimary else palette.onSurfaceVariant)
        }
        IconButton(onNext,Modifier.size(48.dp),enabled=hasTrack){Icon(LiquidIcons.Next,"Следующий трек",Modifier.size(26.dp))}
        IconButton(onRepeat,Modifier.size(48.dp).semantics {
            stateDescription=when(now.repeat){1->"Один трек";2->"Вся очередь";else->"Повтор выключен"}
        },enabled=hasTrack) {
            Box(contentAlignment=Alignment.Center) {
                Icon(LiquidIcons.Repeat,"Режим повтора",Modifier.size(23.dp),tint=if(now.repeat!=0)palette.primary else palette.onSurfaceVariant)
                if(now.repeat==1)Text("1",fontSize=9.sp,fontWeight=FontWeight.Bold,color=palette.primary)
            }
        }
    }
}

@Composable
internal fun LyricsContent(state:LyricsState,trackId:String,position:Long,duration:Long,autoScroll:Boolean,modifier:Modifier=Modifier,onSeek:(Long)->Unit,onRetry:()->Unit) {
    val list=rememberLazyListState()
    var follow by rememberSaveable(trackId) {mutableStateOf(true)}
    val manualScroll=remember(trackId) {object:NestedScrollConnection {
        override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
            if(source==NestedScrollSource.UserInput && available.y!=0f)follow=false
            return Offset.Zero
        }
    }}
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val current=state.takeIf {it.trackId==trackId}
    val lines=current?.lines.orEmpty()
    val active=activeLyricLine(lines,position)
    val reducedMotion=rememberReducedMotion()
    LaunchedEffect(dragging) {if(dragging)follow=false}
    LaunchedEffect(trackId) {list.scrollToItem(0)}
    LaunchedEffect(active,trackId,follow,autoScroll) {
        if(autoScroll && follow && active>=0) {
            val offset=-list.layoutInfo.viewportSize.height/3
            if(reducedMotion)list.scrollToItem(active,offset) else list.animateScrollToItem(active,offset)
        }
    }
    Column(modifier) {
        if(current?.source?.isNotBlank()==true)Text("Текст: ${current.source}",style=MaterialTheme.typography.labelSmall,
            color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=6.dp))
        if(current?.loading==true || current==null) {
            Column(Modifier.fillMaxSize().padding(vertical=28.dp),verticalArrangement=Arrangement.spacedBy(14.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                CircularProgressIndicator();Text("Ищем текст…",color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if(current.error!=null) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top=14.dp)) {EmptyState("Текст недоступен",current.error,"Повторить",onRetry)}
        } else if(current.instrumental) {
            Column(Modifier.padding(top=14.dp)) {EmptyState("Без слов","У этого трека инструментальная версия")}
        } else if(lines.isEmpty()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical=20.dp)) {
                if(current.plain.isBlank())EmptyState("Текст не найден","Для этого трека пока нет текста","Повторить поиск",onRetry)
                else {Text("Текст без синхронизации",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant);Text(current.plain,lineHeight=30.sp,modifier=Modifier.padding(top=12.dp))}
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().nestedScroll(manualScroll),state=list,verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(vertical=26.dp)) {
                itemsIndexed(lines,key={index,line->"$index:${line.timeMs}"}) {index,line->
                    val selected=index==active
                    Text(line.text.ifBlank {"♪"},style=MaterialTheme.typography.titleLarge,fontWeight=if(selected)FontWeight.Bold else FontWeight.Medium,
                        color=if(selected)Blue else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier=Modifier.fillMaxWidth().clickable(enabled=duration>0 && line.timeMs<=duration){onSeek(line.timeMs.coerceIn(0,duration))}
                            .semantics {this.selected=selected;stateDescription=if(selected)"Текущая строка" else ""}.padding(vertical=10.dp))
                }
            }
            if(autoScroll && !follow)OutlinedButton({follow=true},Modifier.align(Alignment.CenterHorizontally)) {
                Icon(LiquidIcons.Lyrics,null,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text("К текущей строке")
            } else if(!autoScroll)Text("Автопрокрутка выключена в настройках",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=6.dp))
        }
    }
}

/** Observe Android's animation preference without starting another player or polling it. */
@Composable
internal fun rememberReducedMotion():Boolean {
    val resolver=LocalContext.current.contentResolver
    fun read()=runCatching {Settings.Global.getFloat(resolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)==0f}.getOrDefault(false)
    var disabled by remember(resolver) {mutableStateOf(read())}
    DisposableEffect(resolver) {
        val observer=object:ContentObserver(Handler(Looper.getMainLooper())) {override fun onChange(selfChange:Boolean) {disabled=read()}}
        val registered=runCatching {resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,observer)}.isSuccess
        onDispose {if(registered)resolver.unregisterContentObserver(observer)}
    }
    return disabled
}

/** Only the timeline subscribes to the position poll, so a tick never rebuilds artwork/queue. */
@Composable
private fun PlayerTimeline(model:PlaybackConnection,trackId:String,durationMs:Long) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    PlayerTimelineContent(trackId,position,durationMs,model::seek)
}

/** Thin visible track, broad native Slider hit target, and acknowledgement-safe scrub state. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PlayerTimelineContent(trackId:String,position:Long,durationMs:Long,onSeek:(Long)->Unit) {
    val duration=durationMs.coerceAtLeast(0)
    var scrub by rememberSaveable(trackId) {mutableStateOf<Float?>(null)}
    var pending by rememberSaveable(trackId) {mutableStateOf<Long?>(null)}
    var committedAt by rememberSaveable(trackId) {mutableLongStateOf(0)}
    LaunchedEffect(position,pending) {pending=pendingSeekPosition(pending,position,android.os.SystemClock.elapsedRealtime()-committedAt)}
    LaunchedEffect(pending) {if(pending!=null){kotlinx.coroutines.delay(2_000);pending=null}}
    val shown=(scrub?.toLong()?:pending?:position).coerceIn(0,duration.coerceAtLeast(1))
    val palette=MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Slider(value=shown.toFloat(),onValueChange={scrub=it},onValueChangeFinished={
            scrub?.toLong()?.coerceIn(0,duration)?.let {target->
                if(duration>0){pending=target;committedAt=android.os.SystemClock.elapsedRealtime();onSeek(target)}
            };scrub=null
        },valueRange=0f..duration.toFloat().coerceAtLeast(1f),enabled=duration>0,
            modifier=Modifier.fillMaxWidth().height(48.dp).semantics {contentDescription="Позиция воспроизведения"},
            thumb={Box(Modifier.size(12.dp).clip(CircleShape).background(palette.primary))},
            track={
                val fraction=if(duration>0)(shown.toDouble()/duration).toFloat().coerceIn(0f,1f) else 0f
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val radius=androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(),2.dp.toPx())
                    drawRoundRect(palette.onSurface.copy(alpha=.24f),cornerRadius=radius)
                    drawRoundRect(palette.primary,size=androidx.compose.ui.geometry.Size(size.width*fraction,size.height),cornerRadius=radius)
                }
            })
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(clock(shown),style=MaterialTheme.typography.labelMedium,color=palette.onSurfaceVariant)
            Text(if(duration>0)clock(duration) else "—:—",style=MaterialTheme.typography.labelMedium,color=palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun LyricsHost(model:PlaybackConnection,lyricsModel:LyricsViewModel,lyrics:LyricsState,id:String,duration:Long,follow:Boolean,modifier:Modifier) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    LyricsContent(lyrics,id,position,duration,follow,modifier,model::seek,lyricsModel::retryLyrics)
}
