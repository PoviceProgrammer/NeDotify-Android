package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    Scaffold(modifier.fillMaxSize(),containerColor=Color.Transparent,contentWindowInsets=insets,snackbarHost=snackbar,
        topBar={LiquidReveal(showHeader) {Row(Modifier.testTag("liquid-header").fillMaxWidth().windowInsetsPadding(insets.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))
            .heightIn(min=61.dp).padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
            if(canGoBack)IconButton(onBack){Icon(LiquidIcons.Back,"Назад")}
            else if(title=="NeDotify")Icon(LiquidIcons.Wave,null,Modifier.size(24.dp))
            LiquidSwap(title,Modifier.weight(1f).padding(start=if(title=="NeDotify")8.dp else 0.dp),label="header-title") { label ->
                Text(label,style=if(label=="NeDotify")MaterialTheme.typography.titleLarge.copy(fontSize=21.sp) else MaterialTheme.typography.headlineMedium,
                    fontWeight=FontWeight.Bold)
            }
            onSettings?.let {action->IconButton(action){Icon(Icons.Outlined.Settings,"Настройки")}}
            onPlayer?.let {action->IconButton(action){Icon(LiquidIcons.Music,"Открыть плеер")}}
            if(showProfile)IconButton(onProfile,Modifier.size(48.dp).semantics {contentDescription="Профиль"}.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha=.22f))) {
                Text("N",style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.onSurface)
            }
        }}},
        bottomBar={Column(Modifier.fillMaxWidth().windowInsetsPadding(insets.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))
            .imePadding().padding(horizontal=18.dp,vertical=7.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            miniPlayer()
            LiquidBottomNavigation(selectedTab,onTab)
        }}) {padding->
        Box(Modifier.testTag("liquid-content").padding(padding).consumeWindowInsets(padding).fillMaxSize()){content()}
    }
}

private val liquidTabs=listOf(Triple(RootTab.HOME,"Главная",LiquidIcons.Home),Triple(RootTab.SEARCH,"Поиск",LiquidIcons.Search),Triple(RootTab.LIBRARY,"Библиотека",LiquidIcons.Library))

@Composable
internal fun LiquidBottomNavigation(selected:RootTab,onSelect:(RootTab)->Unit) {
    val barShape = RoundedCornerShape(32.dp)
    val tabShape = RoundedCornerShape(26.dp)
    val palette = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.testTag("liquid-navigation").fillMaxWidth()
        .clip(barShape).background(palette.surface.copy(alpha=.94f))
        .border(1.dp,palette.outline.copy(alpha=.34f),barShape)
        .padding(horizontal=8.dp,vertical=5.dp)) {
        val tabWidth=maxWidth/liquidTabs.size
        val left by animateDpAsState(tabWidth*selected.ordinal,spring(dampingRatio=.83f,stiffness=390f),label="tab-indicator")
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset(x=left).width(tabWidth).fillMaxHeight().clip(tabShape)
                .background(palette.primaryContainer))
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
        liquidTabs.forEach {(tab,label,icon)->
            val active=selected==tab
            val ink by animateColorAsState(if(active)palette.primary else palette.onSurfaceVariant,
                tween(210,easing=LiquidEase),label="tab-icon-color")
            val lift by animateDpAsState(if(active)(-1).dp else 0.dp,tween(235,easing=LiquidEase),label="tab-icon-lift")
            Column(Modifier.weight(1f).heightIn(min=48.dp).clip(tabShape)
                .semantics {this.selected=selected==tab}.clickable(role=Role.Tab,onClick={onSelect(tab)}).padding(vertical=5.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Icon(icon,null,Modifier.offset(y=lift).size(21.dp),tint=ink)
                Text(label,fontSize=11.sp,lineHeight=14.sp,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,fontWeight=if(selected==tab)FontWeight.SemiBold else FontWeight.Medium,
                    color=if(selected==tab)palette.onSurface else palette.onSurfaceVariant)
            }
        }
        }
    }
}
