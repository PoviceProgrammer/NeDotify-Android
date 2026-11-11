package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.Track

@Composable
fun BrowseChip(text:String,icon:ImageVector,onClick:()->Unit) {
    SuggestionChip(onClick,label={Text(text,fontSize=13.sp)},icon={Icon(icon,null,Modifier.size(19.dp))},
        modifier=Modifier.heightIn(min=48.dp),shape=RoundedCornerShape(22.dp),
        colors=SuggestionChipDefaults.suggestionChipColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.55f)))
}

@Composable
fun BrowseHeading(title:String,action:String?=null,onAction:()->Unit={})=LiquidSectionHeading(title,action,onAction)

@Composable
fun SearchHistoryRow(query:String,onSearch:()->Unit,onRemove:()->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=55.dp),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min=55.dp).clickable(role=Role.Button,onClick=onSearch),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.55f)),contentAlignment=Alignment.Center) {Icon(LiquidIcons.Clock,null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)}
            Text(query,fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).padding(horizontal=12.dp))
        }
        IconButton(onRemove,Modifier.size(48.dp)){Icon(LiquidIcons.Close,"Удалить запрос «$query»",Modifier.size(19.dp))}
    }
}

@Composable
fun BrowseMusicCard(track:Track,onPlay:()->Unit)=LiquidTrackCoverCard(track,onPlay) {url,mod->Cover(url,mod)}

/** Compatibility control uses actual supplied artwork, never an invented album cover. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CollectionHero(track:Track?,onPlay:()->Unit,onSearch:()->Unit,onImport:()->Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min=193.dp).clip(RoundedCornerShape(17.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        if(track!=null)Cover(track.coverUrl,Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(listOf(Color(0xFF090D17).copy(alpha=.88f),Color(0xFF090C13).copy(alpha=.40f),Color.Transparent))))
        Column(Modifier.padding(17.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(if(track==null)"ТВОЯ МУЗЫКА" else "СНОВА В ТВОЁМ РИТМЕ",fontSize=11.sp,letterSpacing=2.sp,fontWeight=FontWeight.Bold,color=Color(0xFFE4DCE2))
            Text(track?.title?:"Музыка для\nтвоего момента",fontSize=23.sp,lineHeight=27.sp,fontWeight=FontWeight.ExtraBold,color=Color.White,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text(track?.artist?:"Найди любимые треки или добавь свои файлы",fontSize=13.sp,color=Color(0xFFD4CAD3))
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(if(track==null)onSearch else onPlay,Modifier.heightIn(min=48.dp),shape=RoundedCornerShape(28.dp)) {Icon(LiquidIcons.Play,null,Modifier.size(18.dp));Spacer(Modifier.width(7.dp));Text(if(track==null)"Найти музыку" else "Слушать снова",fontWeight=FontWeight.Bold)}
                if(track==null)TextButton(onImport,Modifier.heightIn(min=48.dp),colors=ButtonDefaults.textButtonColors(contentColor=Color.White)){Text("Добавить файлы")}
            }
        }
    }
}