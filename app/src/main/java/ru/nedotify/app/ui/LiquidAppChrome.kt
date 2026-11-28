package ru.nedotify.app.ui

import android.app.ActivityManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import ru.nedotify.app.ui.tokens.DesignTokens

private val LocalChromeInsets = staticCompositionLocalOf { PaddingValues(0.dp) }

/** Clearance after the last scroll item, while the scroll viewport extends behind the panels. */
@Composable
internal fun chromeBottomPadding() = LocalChromeInsets.current.calculateBottomPadding()

/** Actual application chrome, also rendered by isolated native screenshot fixtures. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiquidAppChrome(
    selectedTab: RootTab,
    modifier: Modifier = Modifier,
    title: String = "NeDotify",
    showHeader: Boolean = true,
    canGoBack: Boolean = false,
    onBack: () -> Unit = {},
    onProfile: () -> Unit = {},
    onTab: (RootTab) -> Unit,
    showProfile: Boolean = true,
    onSettings: () -> Unit = {},
    settingsSelected: Boolean = false,
    miniPlayer: @Composable () -> Unit = {},
    snackbar: @Composable () -> Unit = {},
    insets: WindowInsets = WindowInsets.safeDrawing,
    profileName: String = "",
    performanceMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val gutter = DesignTokens.Spacing.lg.dp
    val keyboardVisible = WindowInsets.isImeVisible
    val context = LocalContext.current
    val lowRam = remember(context) { context.getSystemService<ActivityManager>()?.isLowRamDevice == true }
    val hazeState = remember { HazeState() }
    val backdrop = if (LocalGlass.current && !performanceMode && !keyboardVisible && !LocalPowerSave.current) {
        remember(hazeState, lowRam) { ChromeBackdrop(hazeState, lowRam) }
    } else null
    Scaffold(
        modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentColor = palette.onBackground,
        contentWindowInsets = insets.union(WindowInsets.ime),
        snackbarHost = snackbar,
        topBar = {
            LiquidReveal(showHeader) {
                Row(
                    Modifier.testTag("liquid-header").fillMaxWidth()
                        .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .heightIn(min = 56.dp).padding(horizontal = gutter),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canGoBack) IconButton(onBack) { Icon(AppIcons.Back, "Назад") }
                    else if (title == "NeDotify") Icon(LiquidIcons.Wave, null, Modifier.size(24.dp), tint = palette.primary)
                    LiquidSwap(title, Modifier.weight(1f).padding(start = if (title == "NeDotify") 8.dp else 0.dp),
                        label = "header-title") { label ->
                        Text(label, style = if (label == "NeDotify") MaterialTheme.typography.titleLarge
                            else MaterialTheme.typography.headlineMedium, color = palette.onBackground)
                    }
                    if (showProfile) IconButton(onProfile, Modifier.size(48.dp)
                        .semantics { contentDescription = "Профиль" }) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).background(palette.surfaceContainerHigh),
                            contentAlignment = Alignment.Center) {
                            val initial = profileName.trim().firstOrNull()?.uppercase()
                            if (initial != null) Text(initial, style = MaterialTheme.typography.titleSmall, color = palette.onSurface)
                            else Icon(AppIcons.Person, null, tint = palette.onSurface)
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (!keyboardVisible) Box(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompositionLocalProvider(LocalChromeBackdrop provides backdrop) {
                        miniPlayer()
                        LiquidBottomNavigation(selectedTab, settingsSelected, onTab, onSettings)
                    }
                }
            }
        },
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        val edges = PaddingValues(
            start = padding.calculateStartPadding(layoutDirection),
            top = padding.calculateTopPadding(),
            end = padding.calculateEndPadding(layoutDirection),
            bottom = if (keyboardVisible) padding.calculateBottomPadding() else 0.dp,
        )
        Box(Modifier.fillMaxSize()
            .then(if (backdrop != null) Modifier.hazeSource(hazeState) else Modifier)
            .background(palette.background)) {
            Box(Modifier.fillMaxSize().testTag("liquid-content").padding(edges).consumeWindowInsets(padding)) {
                CompositionLocalProvider(LocalChromeInsets provides if (keyboardVisible) PaddingValues(0.dp) else padding) {
                    content()
                }
            }
        }
    }
}

private val liquidTabs = listOf(
    Triple(RootTab.HOME, "Главная", AppIcons.Home),
    Triple(RootTab.SEARCH, "Поиск", AppIcons.Search),
    Triple(RootTab.LIBRARY, "Библиотека", AppIcons.Library),
    Triple(null, "Настройки", AppIcons.Settings),
)

@Composable
private fun LiquidBottomNavigation(selected: RootTab, settingsSelected: Boolean, onSelect: (RootTab) -> Unit, onSettings: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val active = if (settingsSelected) null else selected
    val selectedSlot = animateFloatAsState(liquidTabs.indexOfFirst { it.first == active }.toFloat(),
        if (LocalReduceMotion.current) snap() else spring(dampingRatio = .86f, stiffness = 440f),
        label = "chrome-selection")
    ChromeGlass(30.dp, Modifier.testTag("liquid-navigation").fillMaxWidth().height(60.dp)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
            val slot = maxWidth / liquidTabs.size
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
            Box(Modifier.fillMaxHeight().width(slot).graphicsLayer {
                translationX = slot.toPx() * selectedSlot.value * direction
            }.background(palette.onSurface.copy(alpha = .13f), CircleShape))
            Row(Modifier.fillMaxSize().selectableGroup()) {
                liquidTabs.forEach { (tab, label, icon) ->
                    Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .selectable(selected = active == tab, role = Role.Tab,
                            onClick = { if (tab == null) onSettings() else onSelect(tab) }),
                        contentAlignment = Alignment.Center) {
                        Icon(icon, label, Modifier.size(24.dp),
                            tint = palette.onSurface.copy(alpha = if (active == tab) 1f else .84f))
                    }
                }
            }
        }
    }
}
