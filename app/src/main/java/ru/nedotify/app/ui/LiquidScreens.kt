package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.SearchResultGroups

/** Pure screen inputs. Artwork always belongs to the represented track/playlist. */
data class LiquidPlaylistCard(val id:String,val title:String,val trackCount:Int,val coverUrl:String="")
data class LiquidHomeState(
    val hero:Track?,val continueTracks:List<Track>,val quickPlaylists:List<LiquidPlaylistCard>,
    val favorites:List<Track>,val offlineCount:Int=0,val localCount:Int=0,
    val recommendations:List<Track> = emptyList(),val recommendationLoading:Boolean=false,val recommendationError:String?=null
)
data class LiquidHomeActions(
    val play:(Track,List<Track>)->Unit,val openPlaylist:(String)->Unit,val openLibrary:(String)->Unit,
    val onImport:()->Unit,val onSearch:()->Unit,val startFlow:()->Unit,val refreshRecommendations:(()->Unit)?=null
)
data class LiquidLibraryState(
    val playlists:List<LiquidPlaylistCard>,val filter:String="playlists",val sortLabel:String="Недавно созданные",
    val grid:Boolean=true,val favoriteCount:Int=0,val offlineCount:Int=0
)
data class LiquidLibraryActions(
    val openPlaylist:(String)->Unit,val filter:(String)->Unit,val create:()->Unit,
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
    LazyColumn(modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp),verticalArrangement=Arrangement.spacedBy(0.dp)) {
        item(key="return-label") {Text("Снова к любимому",fontSize=13.sp,fontWeight=FontWeight.SemiBold,
            color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=1.dp,bottom=14.dp))}
        item(key="hero") {LiquidHomeHero(state.hero,actions,cover)}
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
            item(key="continue-title") {Spacer(Modifier.height(15.dp));LiquidSectionHeading("Продолжить слушать","Все"){actions.openLibrary("all")}}
            item(key="continue-cards") {
                LazyRow(horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    items(state.continueTracks.take(12),key={it.id}) {track->LiquidTrackCoverCard(track,{actions.play(track,state.continueTracks)},cover)}
                }
            }
        }
        val personal=state.recommendations.ifEmpty {state.favorites}.take(2)
        if(personal.isNotEmpty()) {
            item(key="discovery-title") {Spacer(Modifier.height(15.dp));LiquidSectionHeading(if(state.recommendations.isNotEmpty())"Для тебя" else "Любимая музыка")}
            item(key="discovery-cards") {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    personal.forEach {track->LiquidDiscoveryCard(track.title,track.coverUrl,Modifier.weight(1f),{actions.play(track,personal)},cover)}
                }
            }
        }
        if(state.recommendationLoading)item(key="recommendation-loading") {Spacer(Modifier.height(16.dp));LinearProgressIndicator(Modifier.fillMaxWidth())}
        state.recommendationError?.let {error->item(key="recommendation-error") {
            Text(error,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=12.dp))
            actions.refreshRecommendations?.let {refresh->TextButton(refresh,Modifier.heightIn(min=48.dp)){Text("Повторить рекомендации")}}
        }}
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiquidLibraryContent(state:LiquidLibraryState,actions:LiquidLibraryActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)}) {
    val columns=if(!state.grid || LocalDensity.current.fontScale>=1.6f)1 else 2
    LazyVerticalGrid(columns=GridCells.Fixed(columns),modifier=modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp),
        horizontalArrangement=Arrangement.spacedBy(16.dp),verticalArrangement=Arrangement.spacedBy(24.dp)) {
        item(key="filters",span={GridItemSpan(maxLineSpan)}) {LiquidLibraryFilters(state.filter,actions.filter)}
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
            Column(Modifier.fillMaxWidth()) {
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
fun LiquidLibraryFilters(filter:String,onFilter:(String)->Unit) {
    LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        items(listOf("playlists" to "Плейлисты","favorites" to "Любимые","downloads" to "Офлайн","all" to "Треки","smart" to "Умные","local" to "Файлы"),key={it.first}) {(id,label)->
            FilterChip(selected=filter==id,onClick={onFilter(id)},label={Text(label,fontSize=13.sp,fontWeight=FontWeight.SemiBold)},shape=RoundedCornerShape(22.dp),modifier=Modifier.heightIn(min=48.dp))
        }
    }
}

@Composable
fun LiquidPlaylistContent(state:LiquidPlaylistState,actions:LiquidPlaylistActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)},
    trackRow:(@Composable (Track,Int)->Unit)?=null) {
    LazyColumn(modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp)) {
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
        if(state.loading)item(key="loading") {LinearProgressIndicator(Modifier.fillMaxWidth());Text("Загружаем плейлист…",style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=16.dp))}
        else if(state.tracks.isEmpty())item(key="empty") {EmptyState("Добавьте первые треки","В меню записи выберите «Добавить в плейлист».")}
        itemsIndexed(state.tracks,key={_,track->"track:${track.id}"}) {index,track->
            if(trackRow!=null)trackRow(track,index)
            else LiquidTrackListRow(track,state.currentTrackId==track.id,index+1,{actions.playTrack(track)},actions.trackMore?.let {callback->{callback(track)}},cover)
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

data class LiquidSearchState(
    val query:String="",val source:String="all",val category:String="tracks",val selectedGroupKey:String="",
    val result:SearchState=SearchState(),val history:List<String> = emptyList(),val offline:Boolean=false,
    val discoveries:List<Track> = emptyList(),val currentTrackId:String=""
)
data class LiquidSearchActions(
    val query:(String)->Unit,val submit:(String)->Unit,val source:(String)->Unit,val category:(String)->Unit,
    val group:(String)->Unit,val clearHistory:()->Unit,val removeHistory:(String)->Unit,
    val play:(Track,List<Track>)->Unit,val more:((Track)->Unit)?=null
)

@Composable
fun LiquidSearchContent(state:LiquidSearchState,actions:LiquidSearchActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)},
    listState:LazyListState=rememberLazyListState(),trackRow:(@Composable (Track,List<Track>)->Unit)?=null) {
    val groups=when(state.category){"artists"->SearchResultGroups.artists(state.result.tracks);"albums"->SearchResultGroups.albums(state.result.tracks);else->emptyList()}
    val selected=groups.firstOrNull {it.key==state.selectedGroupKey}
    val filesDir=LocalContext.current.filesDir
    val discovery=remember(state.discoveries,state.offline,filesDir) {state.discoveries.filter {it.artist.isNotBlank() && it.artist!="Неизвестный исполнитель" && artworkModel(it.coverUrl,state.offline,filesDir)!=null}.distinctBy {it.artist}.take(4)}
    LazyColumn(modifier.fillMaxSize(),state=listState,contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp),verticalArrangement=Arrangement.spacedBy(0.dp)) {
        item(key="field") {
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.65f)).border(.8.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.5f),RoundedCornerShape(14.dp))
                .padding(start=15.dp,end=2.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(LiquidIcons.Search,null,Modifier.size(22.dp));Spacer(Modifier.width(10.dp))
                BasicTextField(state.query,{actions.query(it.take(200))},modifier=Modifier.weight(1f).padding(vertical=14.dp).semantics {contentDescription="Поиск музыки"},singleLine=true,
                    textStyle=TextStyle(fontSize=14.sp,color=MaterialTheme.colorScheme.onSurface),cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={actions.submit(state.query)}),
                    decorationBox={field->Box {if(state.query.isBlank())Text("Что хочешь послушать?",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant);field()}})
                if(state.query.isNotEmpty())IconButton({actions.query("")},Modifier.size(48.dp)){Icon(LiquidIcons.Close,"Очистить запрос",Modifier.size(20.dp))}
            }
        }
        item(key="categories") {
            LazyRow(Modifier.padding(top=15.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(listOf("tracks" to "Треки","artists" to "Артисты","albums" to "Альбомы"),key={it.first}) {(id,label)->
                    FilterChip(state.category==id,{actions.category(id)},label={Text(label,fontSize=13.sp,fontWeight=FontWeight.SemiBold)},shape=RoundedCornerShape(22.dp),modifier=Modifier.heightIn(min=48.dp))
                }
            }
        }
        item(key="sources") {
            LazyRow(Modifier.padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(listOf("all" to "Все источники","soundcloud" to "SoundCloud","youtube" to "YouTube Music","local" to "Устройство"),key={it.first}) {(id,label)->
                    FilterChip(state.source==id,{actions.source(id)},enabled=!state.offline || id=="local",label={Text(label,fontSize=12.sp)},shape=RoundedCornerShape(22.dp),modifier=Modifier.heightIn(min=48.dp))
                }
            }
        }
        if(state.offline)item(key="offline") {Text("Офлайн: локальные записи и завершённые загрузки",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=12.dp))}
        if(state.source=="youtube")item(key="source-note") {Text("YouTube Music — экспериментальный источник; доступность зависит от сервиса.",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=8.dp))}
        if(state.query.isBlank()) {
            item(key="history-heading") {Spacer(Modifier.height(14.dp));LiquidSectionHeading("Недавно искали",if(state.history.isNotEmpty())"Очистить" else null,actions.clearHistory)}
            items(state.history,key={"history:$it"}) {query->
                Row(Modifier.fillMaxWidth().heightIn(min=55.dp),verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min=55.dp).clickable(role=Role.Button,onClick={actions.submit(query)}),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.55f)),contentAlignment=Alignment.Center) {Icon(LiquidIcons.Clock,null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)}
                        Text(query,fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).padding(horizontal=12.dp))
                    }
                    IconButton({actions.removeHistory(query)},Modifier.size(48.dp)){Icon(LiquidIcons.Close,"Удалить запрос «$query»",Modifier.size(19.dp))}
                }
            }
            if(state.history.isEmpty())item(key="no-history") {Text("Здесь появятся ваши поисковые запросы.",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=20.dp))}
            if(discovery.isNotEmpty()) {
                item(key="discovery-heading") {Spacer(Modifier.height(15.dp));LiquidSectionHeading("Из вашей музыки")}
                items(discovery.chunked(2),key={"discovery:${it.first().id}"}) {pair->
                    Row(Modifier.fillMaxWidth().padding(bottom=10.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        pair.forEach {track->LiquidDiscoveryCard(track.artist.ifBlank {track.title},track.coverUrl,Modifier.weight(1f),{actions.submit(track.artist.ifBlank {track.title})},cover)}
                        if(pair.size==1)Spacer(Modifier.weight(1f))
                    }
                }
            }
        } else {
            item(key="result-heading") {Spacer(Modifier.height(14.dp));LiquidSectionHeading(if(selected==null)"Результаты" else selected.title)}
            if(state.result.busy)item(key="busy") {Row(Modifier.padding(vertical=18.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp);Text("Ищем музыку…",fontSize=14.sp)}}
            state.result.warning?.let {warning->item(key="warning") {Text(warning,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(bottom=12.dp))}}
            state.result.error?.let {error->item(key="error") {EmptyState("Поиск не завершён",error,"Повторить",{actions.submit(state.query)})}}
            if(!state.result.busy && state.result.error==null && state.result.tracks.isEmpty())item(key="empty") {EmptyState("Ничего не найдено","Попробуйте другое название или источник.")}
            if(state.category=="tracks" || selected!=null) {
                val rows=selected?.tracks?:state.result.tracks
                if(selected!=null)item(key="group-back") {TextButton({actions.group("")},Modifier.heightIn(min=48.dp)){Icon(LiquidIcons.Back,null,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text(if(state.category=="artists")"К исполнителям" else "К альбомам")}}
                items(rows,key={"result:${it.id}"}) {track->
                    if(trackRow!=null)trackRow(track,rows)
                    else LiquidTrackListRow(track,track.id==state.currentTrackId,onPlay={actions.play(track,rows)},onMore=actions.more?.let {callback->{callback(track)}},cover=cover)
                }
            } else {
                items(groups,key={"group:${it.key}"}) {group->
                    Row(Modifier.fillMaxWidth().heightIn(min=68.dp),verticalAlignment=Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).clickable(role=Role.Button,onClick={actions.group(group.key)}).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                            Box(Modifier.size(46.dp).clip(RoundedCornerShape(9.dp))){cover(group.tracks.firstOrNull()?.coverUrl.orEmpty(),Modifier.matchParentSize())}
                            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {Text(group.title,fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis);Text("${trackCountLabel(group.tracks.size)} в результатах",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                        }
                        IconButton({group.tracks.firstOrNull()?.let {actions.play(it,group.tracks)}},Modifier.size(48.dp)){Icon(LiquidIcons.Play,"Слушать найденные треки: ${group.title}",Modifier.size(20.dp))}
                    }
                }
                if(groups.isEmpty() && !state.result.busy && state.result.error==null && state.result.tracks.isNotEmpty())item(key="no-groups") {Text("Нет сведений для группировки. Посмотрите вкладку «Треки».",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            }
        }
    }
}
