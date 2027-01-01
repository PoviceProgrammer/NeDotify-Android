package ru.nedotify.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.DailyMix
import ru.nedotify.app.data.Track

/** Pure screen inputs. Artwork always belongs to the represented track/playlist. */
data class LiquidPlaylistCard(val id:String,val title:String,val trackCount:Int,val coverUrl:String="")
data class LiquidHomeState(
    val hero:Track?,val continueTracks:List<Track>,val quickPlaylists:List<LiquidPlaylistCard>,
    val favorites:List<Track>,val offlineCount:Int=0,val localCount:Int=0,
    val recommendations:List<Track> = emptyList(),val recommendationLoading:Boolean=false,val recommendationError:String?=null,
    val dailyMixes:List<DailyMix> = emptyList(),val recommendationDescription:String=""
)
data class LiquidHomeActions(
    val play:(Track,List<Track>)->Unit,val openPlaylist:(String)->Unit,val openLibrary:(String)->Unit,
    val onImport:()->Unit,val onSearch:()->Unit,val startFlow:()->Unit,val refreshRecommendations:(()->Unit)?=null,
    val openMix:((DailyMix)->Unit)?=null
)
data class LiquidLibraryState(
    val playlists:List<LiquidPlaylistCard>,val sortLabel:String="Недавно созданные",val grid:Boolean=true
)
data class LiquidLibraryActions(
    val openPlaylist:(String)->Unit,val create:()->Unit,
    val sort:()->Unit,val toggleLayout:()->Unit,val playlistMore:(String)->Unit
)
data class LiquidPlaylistState(
    val name:String,val tracks:List<Track>,val coverUrl:String="",val currentTrackId:String="",
    val smart:Boolean=false,val loading:Boolean=false,val shuffled:Boolean=false
)
data class LiquidPlaylistActions(
    val back:()->Unit,val more:()->Unit,val play:()->Unit,val shuffle:()->Unit,
    val download:(()->Unit)?=null,val sort:()->Unit,val playTrack:(Track)->Unit,val trackMore:((Track)->Unit)?=null
)

@Composable
internal fun LiquidSectionHeading(title:String,action:String?=null,onAction:()->Unit={}) {
    FlowHeading(title,action,onAction)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowHeading(title:String,action:String?,onAction:()->Unit) {
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(0.dp)) {
        Text(title,fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight(760),letterSpacing=(-.55).sp,
            modifier=Modifier.padding(top=10.dp,bottom=10.dp,end=8.dp))
        if(action!=null)TextButton(onAction,Modifier.heightIn(min=48.dp),contentPadding=PaddingValues(start=8.dp,end=0.dp)) {
            Text(action,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(LiquidIcons.Chevron,null,Modifier.size(15.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun LiquidHomeContent(state:LiquidHomeState,actions:LiquidHomeActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)}) {
    LazyColumn(modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp+LocalDockBottomPadding.current),verticalArrangement=Arrangement.spacedBy(0.dp)) {
        item(key="return-label") {Text("Снова к любимому",fontSize=13.sp,fontWeight=FontWeight.SemiBold,
            color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=1.dp,bottom=14.dp))}
        item(key="hero") {LiquidSwap(state.hero,label="home-feature",contentKey={it?.id}) { track -> LiquidHomeHero(track,actions,cover) }}
        item(key="quick-title") {Spacer(Modifier.height(14.dp));LiquidSectionHeading("Быстрый доступ")}
        item(key="quick-grid") {
            val quick=state.quickPlaylists.take(3)
            val titles=quick.map {it.title}.toMutableList()
            val covers=quick.map {it.coverUrl}.toMutableList()
            val clicks=quick.map {{actions.openPlaylist(it.id)}}.toMutableList()
            if(titles.size<3){titles+="Скачанные";covers+="";clicks+={actions.openLibrary("downloads")}}
            if(titles.size<3){titles+="На устройстве";covers+="";clicks+={actions.openLibrary("local")}}
            if(titles.size<3){titles+="Найти музыку";covers+="";clicks+=actions.onSearch}
            titles+="Любимые";covers+=state.favorites.firstOrNull()?.coverUrl.orEmpty();clicks+={actions.openLibrary("favorites")}
            val columns=if(LocalDensity.current.fontScale>=1.3f)1 else 2
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                titles.indices.chunked(columns).forEach {indices->
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        indices.forEach {i->LiquidQuickAccess(titles[i],covers[i],Modifier.weight(1f),clicks[i],cover)}
                        if(indices.size<columns)Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if(state.continueTracks.isNotEmpty()) {
            item(key="continue-title") {LiquidListItem {Spacer(Modifier.height(15.dp));LiquidSectionHeading("Продолжить слушать","Все"){actions.openLibrary("all")}}}
            item(key="continue-cards") {
                LazyRow(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    items(state.continueTracks.take(12),key={it.id}) {track->LiquidListItem {LiquidTrackCoverCard(track,{actions.play(track,state.continueTracks)},cover)}}
                }
            }
        }
        val hasRiffForYou=state.recommendations.isNotEmpty() || state.dailyMixes.isNotEmpty()
        if(hasRiffForYou || state.recommendationLoading || state.recommendationError!=null || state.recommendationDescription.isNotBlank()) {
            item(key="discovery-title") {LiquidListItem {
                Spacer(Modifier.height(15.dp))
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Для тебя",fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight(760),letterSpacing=(-.55).sp,modifier=Modifier.weight(1f).padding(vertical=10.dp))
                    actions.refreshRecommendations?.let {refresh->
                        IconButton(refresh,enabled=!state.recommendationLoading,modifier=Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Refresh,"Обновить «Для тебя»")
                        }
                    }
                }
                if(state.recommendationDescription.isNotBlank()) {
                    Text(state.recommendationDescription,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(bottom=8.dp))
                }
            }}
            if(hasRiffForYou) item(key="discovery-mixes") {
                LazyRow(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    if(state.recommendations.isNotEmpty()) {
                        item(key="for-you-wave") {
                            val waveCovers=state.recommendations.map {it.coverUrl}.filter {it.isNotBlank()}.distinct().take(4)
                            LiquidMixCard("Для тебя","На основе вашего вкуса",waveCovers,{
                                state.recommendations.firstOrNull()?.let {actions.play(it,state.recommendations)}
                            },cover)
                        }
                    }
                    items(state.dailyMixes,key={it.id}) {mix->
                        LiquidMixCard(mix.title,mix.subtitle,mix.coverUrls,{
                            val open=actions.openMix
                            if(open!=null)open(mix) else mix.tracks.firstOrNull()?.let {actions.play(it,mix.tracks)}
                        },cover)
                    }
                }
            }
            if(state.recommendations.isNotEmpty()) {
                item(key="discovery-tracks-title") {LiquidListItem {Spacer(Modifier.height(14.dp));LiquidSectionHeading("Новое для тебя")}}
                item(key="discovery-tracks") {
                    LazyRow(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                        items(state.recommendations.take(12),key={"rec:${it.id}"}) {track->
                            LiquidListItem {LiquidTrackCoverCard(track,{actions.play(track,state.recommendations)},cover)}
                        }
                    }
                }
            }
        } else {
            val personal=state.favorites.take(2)
            if(personal.isNotEmpty()) {
                item(key="discovery-title") {LiquidListItem {Spacer(Modifier.height(15.dp));LiquidSectionHeading("Любимая музыка")}}
                item(key="discovery-cards") {
                    Row(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        personal.forEach {track->LiquidDiscoveryCard(track.title,track.coverUrl,Modifier.weight(1f),{actions.play(track,personal)},cover)}
                    }
                }
            }
        }
        if(state.recommendationLoading)item(key="recommendation-loading") {LiquidListItem {Spacer(Modifier.height(16.dp));LinearProgressIndicator(Modifier.fillMaxWidth())}}
        state.recommendationError?.let {error->item(key="recommendation-error") { LiquidListItem {
            Text(error,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=12.dp))
        }}}
        if(state.hero!=null)item(key="flow") {Spacer(Modifier.height(20.dp));
            OutlinedButton(actions.startFlow,Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoundedCornerShape(16.dp)) {Icon(LiquidIcons.Shuffle,null,Modifier.size(19.dp));Spacer(Modifier.width(8.dp));Text("Мой микс")}}
        if(state.hero==null)item(key="empty") {Spacer(Modifier.height(20.dp));EmptyState("Ваша музыка будет здесь","Добавьте аудиофайлы или найдите любимые треки.","Добавить файлы",actions.onImport)}
    }
}

@Composable
private fun LiquidHomeHero(track:Track?,actions:LiquidHomeActions,cover:@Composable (String,Modifier)->Unit) {
    val large=LocalDensity.current.fontScale>1f
    Box(Modifier.fillMaxWidth().heightIn(min=193.dp)
        .clip(RoundedCornerShape(17.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        if(track!=null)cover(track.coverUrl,Modifier.matchParentSize())
        val scrim=listOf(Color(0xFF090D17).copy(alpha=.88f),Color(0xFF090C13).copy(alpha=.40f),Color.Transparent)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(if(LocalLayoutDirection.current==LayoutDirection.Rtl)scrim.reversed() else scrim)))
        Column(Modifier.fillMaxWidth().heightIn(min=193.dp).padding(start=17.dp,end=12.dp,top=17.dp,bottom=15.dp),verticalArrangement=Arrangement.spacedBy(0.dp)) {
            Text(if(track==null)"ТВОЯ МУЗЫКА" else "ИЗ ВАШЕЙ КОЛЛЕКЦИИ",fontSize=11.sp,lineHeight=13.sp,letterSpacing=2.sp,fontWeight=FontWeight.Bold,color=Color(0xFFE4DCE2))
            Text(track?.title?:"Музыка для\nтвоего момента",fontSize=23.sp,lineHeight=27.sp,fontWeight=FontWeight(800),letterSpacing=(-.8).sp,
                color=Color.White,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=190.dp).padding(top=16.dp,bottom=7.dp))
            Text(track?.artist?:"Найдите любимое",fontSize=13.sp,lineHeight=16.sp,color=Color(0xFFD4CAD3),maxLines=1,overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.height(if(large)12.dp else 7.dp))
            Button(onClick={if(track!=null)actions.play(track,listOf(track)) else actions.onSearch()},
                modifier=Modifier.heightIn(min=48.dp),shape=RoundedCornerShape(28.dp),contentPadding=PaddingValues(horizontal=15.dp,vertical=9.dp)) {
                Icon(LiquidIcons.Play,null,Modifier.size(18.dp));Spacer(Modifier.width(7.dp));Text(if(track==null)"Найти музыку" else "Слушать",fontSize=13.sp,fontWeight=FontWeight.Bold)
            }
        }
    }
}


@Composable
private fun LiquidQuickAccess(title:String,url:String,modifier:Modifier,onClick:()->Unit,cover:@Composable (String,Modifier)->Unit) {
    Row(modifier.heightIn(min=57.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.72f))
        .clickable(role=Role.Button,onClick=onClick),verticalAlignment=Alignment.CenterVertically) {
        if(url.isNotBlank())cover(url,Modifier.size(55.dp))
        else Box(Modifier.size(55.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh),contentAlignment=Alignment.Center) {Icon(if(title=="Любимые")LiquidIcons.Favorite else LiquidIcons.Library,null,tint=MaterialTheme.colorScheme.primary)}
        Text(title,fontSize=13.sp,lineHeight=16.sp,fontWeight=FontWeight.SemiBold,maxLines=3,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).padding(start=10.dp,end=5.dp,top=8.dp,bottom=8.dp))
    }
}

@Composable
internal fun LiquidTrackCoverCard(track:Track,onPlay:()->Unit,cover:@Composable (String,Modifier)->Unit) {
    Column(Modifier.width(129.dp).clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=onPlay)) {
        Box(Modifier.clip(RoundedCornerShape(11.dp))) {cover(track.coverUrl,Modifier.size(width=129.dp,height=121.dp))}
        Text(track.title,fontSize=13.sp,lineHeight=17.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=9.dp))
        Text(track.artist,fontSize=12.sp,lineHeight=16.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp))
    }
}

@Composable
fun LiquidDiscoveryCard(title:String,url:String,modifier:Modifier=Modifier,onClick:()->Unit,cover:@Composable (String,Modifier)->Unit={u,m->Cover(u,m)}) {
    Box(modifier.heightIn(min=108.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(role=Role.Button,onClick=onClick)) {
        cover(url,Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,Color(0xFF080E18).copy(alpha=.78f)))))
        Text(title,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.Bold,color=Color.White,maxLines=3,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.align(Alignment.BottomStart).padding(12.dp))
    }
}

@Composable
internal fun LiquidMixCard(title:String,subtitle:String,coverUrls:List<String>,onClick:()->Unit,
    cover:@Composable (String,Modifier)->Unit={u,m->Cover(u,m)}) {
    Column(Modifier.width(142.dp).clickable(role=Role.Button,onClickLabel=title,onClick=onClick)) {
        Box(Modifier.size(142.dp).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            if(coverUrls.size>=4) {
                Column(Modifier.matchParentSize()) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        cover(coverUrls[0],Modifier.weight(1f).fillMaxHeight())
                        cover(coverUrls[1],Modifier.weight(1f).fillMaxHeight())
                    }
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        cover(coverUrls[2],Modifier.weight(1f).fillMaxHeight())
                        cover(coverUrls[3],Modifier.weight(1f).fillMaxHeight())
                    }
                }
            } else {
                cover(coverUrls.firstOrNull().orEmpty(),Modifier.matchParentSize())
            }
        }
        Text(title,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=9.dp))
        if(subtitle.isNotBlank())Text(subtitle,fontSize=12.sp,lineHeight=16.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=3.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiquidLibraryContent(state:LiquidLibraryState,actions:LiquidLibraryActions,modifier:Modifier=Modifier,
    header:(@Composable ()->Unit)?=null,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)}) {
    val columns=if(!state.grid || LocalDensity.current.fontScale>=1.6f)1 else 2
    LazyVerticalGrid(columns=GridCells.Fixed(columns),modifier=modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp+LocalDockBottomPadding.current),
        horizontalArrangement=Arrangement.spacedBy(16.dp),verticalArrangement=Arrangement.spacedBy(24.dp)) {
        if (header != null) item(key="setup",span={GridItemSpan(maxLineSpan)}) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { header() }
        }
        item(key="tools",span={GridItemSpan(maxLineSpan)}) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                TextButton(actions.sort,contentPadding=PaddingValues(0.dp),modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                    Icon(LiquidIcons.Sort,null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant);Spacer(Modifier.width(7.dp))
                    Text(state.sortLabel,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(actions.toggleLayout,Modifier.size(48.dp)){Icon(LiquidIcons.Grid,if(state.grid)"Показать списком" else "Показать сеткой")}
            }
        }
        if(state.playlists.isEmpty())item(key="empty",span={GridItemSpan(maxLineSpan)}) {EmptyState("Пока нет плейлистов","Соберите любимую музыку в свой первый плейлист.","Создать плейлист",actions.create)}
        items(state.playlists,key={"playlist:${it.id}"}) {card->
            Column(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth().animateContentSize()) {
                Column(Modifier.fillMaxWidth().combinedClickable(role=Role.Button,onClickLabel="Открыть плейлист ${card.title}",onLongClickLabel="Действия с плейлистом ${card.title}",
                    onClick={actions.openPlaylist(card.id)},onLongClick={actions.playlistMore(card.id)})) {
                    Box(Modifier.fillMaxWidth().aspectRatio(if(columns==1 && !state.grid)2.1f else 1f).clip(RoundedCornerShape(12.dp))) {cover(card.coverUrl,Modifier.matchParentSize())}
                    Text(card.title,fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=9.dp))
                    Text("Плейлист · ${trackCountLabel(card.trackCount)}",fontSize=13.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
                }
            }
        }
        item(key="create",span={GridItemSpan(maxLineSpan)}) {Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd) {FilledIconButton(actions.create,Modifier.size(48.dp)){Icon(LiquidIcons.Plus,"Создать плейлист")}}}
    }
}

@Composable
fun LiquidPlaylistContent(state:LiquidPlaylistState,actions:LiquidPlaylistActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)},
    trackRow:(@Composable (Track,Int)->Unit)?=null) {
    LazyColumn(modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp+LocalDockBottomPadding.current)) {
        item(key="top") {Row(Modifier.fillMaxWidth().heightIn(min=54.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton(actions.back,Modifier.size(48.dp)){Icon(LiquidIcons.Back,"Все плейлисты")};Spacer(Modifier.weight(1f))
            Text(if(state.smart)"Умный плейлист" else "Плейлист",fontSize=14.sp,fontWeight=FontWeight.SemiBold);Spacer(Modifier.weight(1f))
            IconButton(actions.more,Modifier.size(48.dp)){Icon(LiquidIcons.More,"Действия с плейлистом")}
        }}
        item(key="hero") {
            val large=LocalDensity.current.fontScale>=1.6f
            val details:@Composable ()->Unit={Column(Modifier.padding(if(large)0.dp else 15.dp)) {
                Text(if(state.smart)"ПО ВАШИМ ПРАВИЛАМ" else "ТВОЙ ПЛЕЙЛИСТ",fontSize=10.sp,letterSpacing=1.8.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,fontWeight=FontWeight.Bold)
                Text(state.name,fontSize=23.sp,lineHeight=26.sp,fontWeight=FontWeight(790),letterSpacing=(-.65).sp,modifier=Modifier.padding(top=9.dp,bottom=8.dp))
                Text(trackCountLabel(state.tracks.size),fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                val duration=state.tracks.sumOf {it.durationMs.coerceAtLeast(0)}
                if(duration>0)Text("${duration/3_600_000} ч ${duration/60_000%60} мин",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }}
            if(large)Column(Modifier.padding(top=14.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {Box(Modifier.size(132.dp).clip(RoundedCornerShape(13.dp))){cover(state.coverUrl,Modifier.matchParentSize())};details()}
            else Row(Modifier.fillMaxWidth().padding(top=14.dp),verticalAlignment=Alignment.CenterVertically) {Box(Modifier.size(132.dp).clip(RoundedCornerShape(13.dp))){cover(state.coverUrl,Modifier.matchParentSize())};Box(Modifier.weight(1f)){details()}}
        }
        item(key="controls") {Row(Modifier.fillMaxWidth().padding(top=21.dp,bottom=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            IconButton({actions.download?.invoke()},Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.5f)),enabled=actions.download!=null) {Icon(LiquidIcons.Download,"Скачать доступные треки плейлиста")}
            IconButton(actions.shuffle,Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.5f)),enabled=state.tracks.isNotEmpty()) {Icon(LiquidIcons.Shuffle,"Слушать вперемешку",tint=if(state.shuffled)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)}
            Spacer(Modifier.weight(1f))
            Button(actions.play,enabled=state.tracks.isNotEmpty(),shape=RoundedCornerShape(30.dp),modifier=Modifier.heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=18.dp)) {Icon(LiquidIcons.Play,null,Modifier.size(17.dp));Spacer(Modifier.width(4.dp));Text("Слушать",fontSize=13.sp,fontWeight=FontWeight.Bold)}
        }}
        item(key="tracks-heading") {LiquidSectionHeading("Треки","Сортировка",actions.sort)}
        if(state.loading)item(key="loading") {LinearProgressIndicator(Modifier.fillMaxWidth());Text(if(state.smart)"Подбираем треки…" else "Загружаем плейлист…",style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=16.dp))}
        else if(state.tracks.isEmpty())item(key="empty") {EmptyState(
            if(state.smart)"Нет подходящих треков" else "Добавьте первые треки",
            if(state.smart)"Измените правила или обновите подборку." else "В меню записи выберите «Добавить в плейлист».")}
        itemsIndexed(state.tracks,key={_,track->"track:${track.id}"}) {index,track->
            LiquidListItem {
            if(trackRow!=null)trackRow(track,index)
            else LiquidTrackListRow(track,state.currentTrackId==track.id,index+1,{actions.playTrack(track)},actions.trackMore?.let {callback->{callback(track)}},cover)
            }
        }
    }
}

@Composable
fun LiquidTrackListRow(track:Track,active:Boolean=false,number:Int?=null,onPlay:()->Unit,onMore:(()->Unit)?,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)}) {
    Row(Modifier.fillMaxWidth().heightIn(min=60.dp).clip(RoundedCornerShape(10.dp)).background(if(active)MaterialTheme.colorScheme.onSurface.copy(alpha=.065f) else Color.Transparent),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min=60.dp).clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=onPlay).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            if(number!=null)Text(number.toString(),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.width(26.dp))
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))) {cover(track.coverUrl,Modifier.matchParentSize())}
            Column(Modifier.weight(1f).padding(start=10.dp,end=2.dp)) {
                Text(track.title,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,color=if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(track.artist,fontSize=13.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp))
            }
        }
        if(onMore!=null)IconButton(onMore,Modifier.size(48.dp)) {Icon(LiquidIcons.More,"Действия с треком",Modifier.size(20.dp))}
    }
}
