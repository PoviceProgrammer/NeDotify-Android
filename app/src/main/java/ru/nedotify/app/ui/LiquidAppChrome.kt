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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalVerticalMiniPlayer = staticCompositionLocalOf { false }
internal val LocalDockBottomPadding = compositionLocalOf { 0.dp }

/** Actual application chrome, also rendered by isolated native screenshot fixtures. */
@Composable
fun LiquidAppChrome(selectedTab:RootTab,title:String="NeDotify",showHeader:Boolean=true,canGoBack:Boolean=false,
    onBack:()->Unit={},onProfile:()->Unit={},onTab:(RootTab)->Unit,
    showProfile:Boolean=true,onSettings:(()->Unit)?=null,onPlayer:(()->Unit)?=null,
    dockPlacement:DockPlacement=DockPlacement.BOTTOM,
    miniPlayer:@Composable ()->Unit={},snackbar:@Composable ()->Unit={},
    insets:WindowInsets=WindowInsets.safeDrawing,modifier:Modifier=Modifier,content:@Composable ()->Unit) {
    @Composable
    fun Header(headerInsets: WindowInsets) {
        LiquidReveal(showHeader) {
            Row(
                Modifier.testTag("liquid-header")
                    .fillMaxWidth()
                    .windowInsetsPadding(headerInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .heightIn(min = 61.dp)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canGoBack) IconButton(onBack) { Icon(LiquidIcons.Back, "Назад") }
                else if (title == "NeDotify") Icon(LiquidIcons.Wave, null, Modifier.size(24.dp))
                LiquidSwap(
                    title,
                    Modifier.weight(1f).padding(start = if (title == "NeDotify") 8.dp else 0.dp),
                    label = "header-title",
                ) { label ->
                    Text(
                        label,
                        style = if (label == "NeDotify") MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp)
                        else MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                onSettings?.let { action -> IconButton(action) { Icon(Icons.Outlined.Settings, "Настройки") } }
                onPlayer?.let { action -> IconButton(action) { Icon(LiquidIcons.Music, "Открыть плеер") } }
                if (showProfile) {
                    IconButton(
                        onProfile,
                        Modifier.size(48.dp)
                            .semantics { contentDescription = "Профиль" }
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = .22f)),
                    ) {
                        Text("N", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }

    if (dockPlacement == DockPlacement.BOTTOM) {
        Scaffold(
            modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = insets,
            snackbarHost = snackbar,
            topBar = { Header(insets) },
            bottomBar = {
                Column(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .imePadding()
                        .padding(horizontal = 18.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    miniPlayer()
                    LiquidBottomNavigation(selectedTab, onTab)
                }
            },
        ) { padding ->
            Box(Modifier.testTag("liquid-content").padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
                content()
            }
        }
    } else {
        val isLeft = dockPlacement == DockPlacement.LEFT
        val railInsets = insets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Bottom +
                if (isLeft) WindowInsetsSides.Start else WindowInsetsSides.End
        )
        val contentInsets = insets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Bottom +
                if (isLeft) WindowInsetsSides.End else WindowInsetsSides.Start
        )
        BoxWithConstraints(modifier.fillMaxSize()) {
            val railWidth = if (maxWidth >= 600.dp) 74.dp else 68.dp
            val sideRail: @Composable () -> Unit = {
                val railShape = RoundedCornerShape(34.dp)
                Column(
                    Modifier.fillMaxHeight()
                        .windowInsetsPadding(railInsets)
                        .imePadding()
                        .padding(
                            start = if (isLeft) 8.dp else 4.dp,
                            end = if (isLeft) 4.dp else 8.dp,
                            top = 8.dp,
                            bottom = 10.dp,
                        )
                        .width(railWidth)
                        .testTag("liquid-corner-dock")
                        .shadow(
                            10.dp,
                            railShape,
                            ambientColor = Color.Black.copy(alpha = .20f),
                            spotColor = Color.Black.copy(alpha = .24f),
                        )
                        .glass(34.dp, frosted = true)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .38f), railShape)
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        CompositionLocalProvider(LocalVerticalMiniPlayer provides true) {
                            miniPlayer()
                        }
                    }
                    LiquidVerticalNavigation(selectedTab, onTab)
                }
            }
            val mainPane: @Composable RowScope.() -> Unit = {
                Scaffold(
                    Modifier.weight(1f).fillMaxHeight(),
                    containerColor = Color.Transparent,
                    contentWindowInsets = contentInsets,
                    snackbarHost = snackbar,
                    topBar = { Header(contentInsets) },
                    bottomBar = {},
                ) { padding ->
                    Box(Modifier.testTag("liquid-content").padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
                        content()
                    }
                }
            }
            Row(Modifier.fillMaxSize()) {
                if (isLeft) {
                    sideRail()
                    mainPane()
                } else {
                    mainPane()
                    sideRail()
                }
            }
        }
    }
}

private val liquidTabs=listOf(Triple(RootTab.HOME,"Главная",LiquidIcons.Home),Triple(RootTab.SEARCH,"Поиск",LiquidIcons.Search),Triple(RootTab.LIBRARY,"Библиотека",LiquidIcons.Library))

@Composable
internal fun LiquidVerticalNavigation(selected: RootTab, onSelect: (RootTab) -> Unit) {
    val barShape = RoundedCornerShape(28.dp)
    val tabShape = RoundedCornerShape(22.dp)
    val palette = MaterialTheme.colorScheme
    val tabHeight = 52.dp
    val totalHeight = tabHeight * liquidTabs.size
    val top by animateDpAsState(
        tabHeight * selected.ordinal,
        spring(dampingRatio = .83f, stiffness = 390f),
        label = "vertical-tab-indicator",
    )
    Box(
        Modifier.testTag("liquid-navigation")
            .fillMaxWidth()
            .clip(barShape)
            .background(palette.surfaceContainerLow.copy(alpha = .74f))
            .border(1.dp, palette.outlineVariant.copy(alpha = .28f), barShape)
            .padding(vertical = 5.dp, horizontal = 4.dp)
    ) {
        Box(Modifier.fillMaxWidth().height(totalHeight)) {
            Box(
                Modifier.offset(y = top)
                    .fillMaxWidth()
                    .height(tabHeight)
                    .clip(tabShape)
                    .background(palette.primaryContainer)
            )
            Column(Modifier.fillMaxSize()) {
                liquidTabs.forEach { (tab, label, icon) ->
                    val active = selected == tab
                    val ink by animateColorAsState(
                        if (active) palette.primary else palette.onSurfaceVariant,
                        tween(210, easing = LiquidEase),
                        label = "vertical-tab-icon-color",
                    )
                    Box(
                        Modifier.fillMaxWidth()
                            .height(tabHeight)
                            .clip(tabShape)
                            .semantics {
                                this.selected = active
                                this.contentDescription = label
                            }
                            .clickable(role = Role.Tab, onClick = { onSelect(tab) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icon, null, Modifier.size(22.dp), tint = ink)
                    }
                }
            }
        }
    }
}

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
