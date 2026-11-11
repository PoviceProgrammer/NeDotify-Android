package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Actual application chrome, also rendered by isolated native screenshot fixtures. */
@Composable
fun LiquidAppChrome(selectedTab:RootTab,title:String="NeDotify",showHeader:Boolean=true,canGoBack:Boolean=false,
    onBack:()->Unit={},onProfile:()->Unit={},onTab:(RootTab)->Unit,
    showProfile:Boolean=true,onSettings:(()->Unit)?=null,onPlayer:(()->Unit)?=null,
    miniPlayer:@Composable ()->Unit={},snackbar:@Composable ()->Unit={},
    insets:WindowInsets=WindowInsets.safeDrawing,modifier:Modifier=Modifier,content:@Composable ()->Unit) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val rail=maxWidth>=600.dp
        Scaffold(containerColor=Color.Transparent,contentWindowInsets=insets,snackbarHost=snackbar,
            topBar={if(showHeader)Row(Modifier.testTag("liquid-header").fillMaxWidth().windowInsetsPadding(insets.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))
                .heightIn(min=61.dp).padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
                if(canGoBack)IconButton(onBack){Icon(LiquidIcons.Back,"Назад")}
                else if(title=="NeDotify")Icon(LiquidIcons.Wave,null,Modifier.size(24.dp))
                Text(title,Modifier.weight(1f).padding(start=if(title=="NeDotify")8.dp else 0.dp),
                    style=if(title=="NeDotify")MaterialTheme.typography.titleLarge.copy(fontSize=21.sp) else MaterialTheme.typography.headlineMedium,
                    fontWeight=FontWeight.Bold)
                onSettings?.let {action->IconButton(action){Icon(Icons.Outlined.Settings,"Настройки")}}
                onPlayer?.let {action->IconButton(action){Icon(LiquidIcons.Music,"Открыть плеер")}}
                if(showProfile)IconButton(onProfile,Modifier.size(48.dp).semantics {contentDescription="Профиль"}.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha=.22f))) {
                    Text("N",style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.onSurface)
                }
            }},
            bottomBar={Column(Modifier.fillMaxWidth().windowInsetsPadding(insets.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))
                .imePadding().padding(horizontal=18.dp,vertical=7.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                miniPlayer()
                if(!rail)LiquidBottomNavigation(selectedTab,onTab)
            }}) {padding->
            Row(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
                if(rail)NavigationRail(containerColor=Color.Transparent) {
                    liquidTabs.forEach {(tab,label,icon)->NavigationRailItem(selectedTab==tab,{onTab(tab)},icon={Icon(icon,null)},label={Text(label)})}
                }
                Box(Modifier.testTag("liquid-content").weight(1f).fillMaxHeight()){content()}
            }
        }
    }
}

private val liquidTabs=listOf(Triple(RootTab.HOME,"Главная",LiquidIcons.Home),Triple(RootTab.SEARCH,"Поиск",LiquidIcons.Search),Triple(RootTab.LIBRARY,"Библиотека",LiquidIcons.Library))

@Composable
internal fun LiquidBottomNavigation(selected:RootTab,onSelect:(RootTab)->Unit) {
    Row(Modifier.testTag("liquid-navigation").fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha=.94f))
        .padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
        liquidTabs.forEach {(tab,label,icon)->
            Column(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(24.dp))
                .background(if(selected==tab)MaterialTheme.colorScheme.onSurface.copy(alpha=.08f) else Color.Transparent)
                .semantics {this.selected=selected==tab}.clickable(role=Role.Tab,onClick={onSelect(tab)}).padding(vertical=5.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Icon(icon,null,Modifier.size(21.dp),tint=if(selected==tab)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(label,fontSize=11.sp,lineHeight=14.sp,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,fontWeight=if(selected==tab)FontWeight.SemiBold else FontWeight.Medium,
                    color=if(selected==tab)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
