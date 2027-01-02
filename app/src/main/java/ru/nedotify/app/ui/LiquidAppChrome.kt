package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal val LocalVerticalMiniPlayer = staticCompositionLocalOf { false }
internal val LocalSwapDockBars = staticCompositionLocalOf { false }
internal val LocalDockBottomPadding = compositionLocalOf { 0.dp }

/** Actual application chrome, also rendered by isolated native screenshot fixtures. */
@Composable
fun LiquidAppChrome(selectedTab:RootTab,title:String="NeDotify",showHeader:Boolean=true,canGoBack:Boolean=false,
    onBack:()->Unit={},onProfile:()->Unit={},onTab:(RootTab)->Unit,
    showProfile:Boolean=true,onSettings:(()->Unit)?=null,onPlayer:(()->Unit)?=null,
    dockPlacement:DockPlacement=DockPlacement.BOTTOM,
    swapDockBars:Boolean=false,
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
                SwappableVerticalStack(
                    swapped = swapDockBars,
                    spacing = 8.dp,
                    fillAvailableHeight = false,
                    modifier = Modifier.fillMaxWidth()
                        .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .imePadding()
                        .padding(horizontal = 18.dp, vertical = 7.dp),
                    first = miniPlayer,
                    second = { LiquidBottomNavigation(selectedTab, onTab) },
                )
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
                    SwappableVerticalStack(
                        swapped = swapDockBars,
                        spacing = 8.dp,
                        fillAvailableHeight = true,
                        modifier = Modifier.fillMaxSize(),
                        first = {
                            Box(
                                Modifier.fillMaxSize(),
                                contentAlignment = if (swapDockBars) Alignment.BottomCenter else Alignment.TopCenter,
                            ) {
                                CompositionLocalProvider(
                                    LocalVerticalMiniPlayer provides true,
                                    LocalSwapDockBars provides swapDockBars,
                                ) {
                                    miniPlayer()
                                }
                            }
                        },
                        second = { LiquidVerticalNavigation(selectedTab, onTab) },
                    )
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
private fun SwappableVerticalStack(
    swapped: Boolean,
    spacing: Dp,
    fillAvailableHeight: Boolean,
    modifier: Modifier = Modifier,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    val swapProgress by animateFloatAsState(
        targetValue = if (swapped) 1f else 0f,
        animationSpec = if (LocalReduceMotion.current) snap() else spring(dampingRatio = 0.84f, stiffness = 360f),
        label = "dock-bars-swap",
    )
    Layout(
        content = {
            Box(Modifier.fillMaxWidth()) { first() }
            Box(Modifier.fillMaxWidth()) { second() }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val spacingPx = spacing.roundToPx()
        val loose = constraints.copy(minHeight = 0)
        val navPlaceable = measurables[1].measure(loose)
        val navH = navPlaceable.height
        val miniPlaceable = if (fillAvailableHeight) {
            val miniH = (constraints.maxHeight - navH - spacingPx).coerceAtLeast(0)
            measurables[0].measure(constraints.copy(minHeight = miniH, maxHeight = miniH))
        } else {
            measurables[0].measure(loose)
        }
        val miniH = miniPlaceable.height
        val totalH = if (fillAvailableHeight) {
            constraints.maxHeight
        } else {
            val effectiveSpacing = if (miniH > 0 && navH > 0) spacingPx else 0
            miniH + effectiveSpacing + navH
        }
        val effectiveSpacing = if (miniH > 0 && navH > 0) spacingPx else 0
        val miniY0 = 0
        val navY0 = if (fillAvailableHeight) (totalH - navH).coerceAtLeast(0) else miniH + effectiveSpacing
        val navY1 = 0
        val miniY1 = if (fillAvailableHeight) {
            (navH + spacingPx).coerceAtMost((totalH - miniH).coerceAtLeast(0))
        } else {
            navH + effectiveSpacing
        }
        val miniY = (miniY0 + (miniY1 - miniY0) * swapProgress).roundToInt()
        val navY = (navY0 + (navY1 - navY0) * swapProgress).roundToInt()
        layout(constraints.maxWidth, totalH) {
            miniPlaceable.placeRelative(0, miniY, zIndex = 0f)
            navPlaceable.placeRelative(0, navY, zIndex = 1f)
        }
    }
}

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
