package ru.nedotify.app.ui

import android.app.ActivityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.brandedContourColor
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens
import kotlin.math.abs
import kotlin.math.roundToInt

private val LocalChromeInsets = staticCompositionLocalOf { PaddingValues(0.dp) }
internal val LocalScrollChromeProgress = staticCompositionLocalOf<State<Float>?> { null }
internal val LocalVerticalMiniPlayer = staticCompositionLocalOf { false }
internal val LocalSwapDockBars = staticCompositionLocalOf { false }

/** Clearance after the last scroll item, while the scroll viewport extends behind the panels. */
@Composable
internal fun chromeBottomPadding() = LocalChromeInsets.current.calculateBottomPadding()

/** Status-bar clearance for full-bleed routes that draw behind the top system bar. */
@Composable
internal fun chromeTopPadding() = LocalChromeInsets.current.calculateTopPadding()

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
    onSearch: (() -> Unit)? = null,
    searchActive: Boolean = false,
    searchContentDescription: String = "Поиск по библиотеке",
    compactHeader: Boolean = false,
    header: (@Composable (WindowInsets) -> Unit)? = null,
    collapseOnScroll: Boolean = false,
    scrollCollapseKey: Any? = selectedTab,
    applyTopInset: Boolean = true,
    miniPlayerGap: Dp = 6.dp,
    navigationMotion: Transition<AppNavigationState>? = null,
    topOverlay: @Composable BoxScope.() -> Unit = {},
    dockPlacement: DockPlacement = DockPlacement.BOTTOM,
    swapDockBars: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val keyboardVisible = WindowInsets.isImeVisible
    val ime = WindowInsets.ime
    val chromeWindowInsets = insets.exclude(ime)
    val scaffoldWindowInsets = chromeWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val reduced = LocalReduceMotion.current
    val collapseEnabled = collapseOnScroll && !keyboardVisible
    val glassEnabled = LocalGlass.current && !performanceMode && !keyboardVisible && !LocalPowerSave.current && LocalChromeContentVisible.current
    var collapsed by remember(scrollCollapseKey, collapseEnabled) { mutableStateOf(false) }
    val collapseProgress = animateFloatAsState(
        if (collapsed) 1f else 0f,
        if (reduced) snap() else BrandedMotion.damped(),
        label = "bottom-chrome-collapse",
    )
    val navigationHidden by remember { derivedStateOf { collapseProgress.value >= 1f } }
    val scrollThreshold = with(LocalDensity.current) { 24.dp.toPx() }
    val scroll = remember(scrollCollapseKey, collapseEnabled, scrollThreshold) {
        object : NestedScrollConnection {
            private var travel = 0f

            override suspend fun onPreFling(available: Velocity): Velocity {
                travel = 0f
                return Velocity.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val distance = if (collapsed && consumed.y == 0f) available.y.coerceAtLeast(0f) else consumed.y
                if (distance == 0f) return Offset.Zero
                if ((distance < 0f) == collapsed) {
                    travel = 0f
                } else {
                    travel += abs(distance)
                    if (travel >= scrollThreshold) {
                        collapsed = !collapsed
                        travel = 0f
                    }
                }
                return Offset.Zero
            }
        }
    }
    val context = LocalContext.current
    val lowRam = remember(context) { context.getSystemService<ActivityManager>()?.isLowRamDevice == true }
    val hazeState = remember { HazeState() }
    val backdrop = if (glassEnabled) {
        remember(hazeState, lowRam) { ChromeBackdrop(hazeState, lowRam) }
    } else null
    val swapProgress by animateFloatAsState(
        targetValue = if (swapDockBars) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.84f, stiffness = 360f),
        label = "dock-bars-swap",
    )

    @Composable
    fun MainPane(
        paneModifier: Modifier,
        paneChromeInsets: PaddingValues? = null,
        paneWindowInsets: WindowInsets = chromeWindowInsets,
        paneScaffoldInsets: WindowInsets = scaffoldWindowInsets,
        includeBottomBar: Boolean = true,
    ) {
        val _unused = paneChromeInsets
        Scaffold(
            paneModifier,
            containerColor = Color.Transparent,
            contentColor = palette.onBackground,
            contentWindowInsets = paneScaffoldInsets,
            snackbarHost = snackbar,
            topBar = {
                if (header != null) header(paneWindowInsets)
                else LiquidReveal(showHeader) {
                    LiquidChromeHeader(title, paneWindowInsets, canGoBack, onBack, showProfile, onProfile, profileName,
                        onSearch, searchActive, searchContentDescription, compactHeader)
                }
            },
            bottomBar = {
                if (!includeBottomBar) return@Scaffold
                AnimatedVisibility(
                    visible = !keyboardVisible,
                    enter = if (reduced) EnterTransition.None else
                        expandVertically(tween(CHROME_BAR_ENTER_MILLIS, easing = LiquidEase), expandFrom = Alignment.Bottom) +
                            fadeIn(tween(CHROME_BAR_ENTER_MILLIS, easing = LiquidEase)) +
                            slideInVertically(tween(CHROME_BAR_ENTER_MILLIS, easing = LiquidEase)) { it / 5 },
                    exit = if (reduced) ExitTransition.None else
                        shrinkVertically(tween(CHROME_BAR_EXIT_MILLIS, easing = LiquidEase), shrinkTowards = Alignment.Bottom) +
                            fadeOut(tween(CHROME_BAR_FADE_OUT_MILLIS, easing = LiquidEase)) +
                            slideOutVertically(tween(CHROME_BAR_EXIT_MILLIS, easing = LiquidEase)) { it / 5 },
                ) {
                    val tabStyle = LocalTabStyle.current
                    // «Стандартный» is the regular floating pill (same as the default "floating");
                    // only the legacy "rounded" option docks the bar to the bottom edge.
                    val docked = tabStyle == "rounded"
                    val outerModifier = if (docked) {
                        Modifier.fillMaxWidth()
                            .windowInsetsPadding(paneWindowInsets.only(WindowInsetsSides.Horizontal))
                            .padding(top = 6.dp)
                    } else {
                        Modifier.fillMaxWidth()
                            .windowInsetsPadding(paneWindowInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    }
                    Box(
                        outerModifier
                            .then(if (keyboardVisible) Modifier.semantics { hideFromAccessibility() } else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        val navBottomInset = paneWindowInsets.asPaddingValues().calculateBottomPadding()
                        val bottomEdge = navBottomInset + 6.dp
                        Layout(
                            modifier = if (docked) Modifier.fillMaxWidth() else Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                            content = {
                                CompositionLocalProvider(
                                    LocalChromeBackdrop provides backdrop,
                                    LocalSwapDockBars provides swapDockBars,
                                ) {
                                    Box(if (docked) Modifier.padding(horizontal = 12.dp).widthIn(max = 560.dp) else Modifier) {
                                        CompositionLocalProvider(LocalScrollChromeProgress provides collapseProgress) {
                                            miniPlayer()
                                        }
                                    }
                                    val navigationModifier = if (navigationHidden) Modifier.semantics { hideFromAccessibility() } else Modifier
                                    Box(navigationModifier, contentAlignment = Alignment.Center) {
                                        LiquidBottomNavigation(
                                            selected = selectedTab,
                                            settingsSelected = settingsSelected,
                                            onSelect = onTab,
                                            onSettings = onSettings,
                                            tabStyle = tabStyle,
                                            dockedBottomInset = if (docked) navBottomInset else 0.dp,
                                            navigationMotion = navigationMotion,
                                        )
                                    }
                                }
                            },
                        ) { children, constraints ->
                            val loose = constraints.copy(minHeight = 0)
                            val player = children[0].measure(loose)
                            val navigation = children[1].measure(loose)
                            val gap = if (player.height > 0) miniPlayerGap.roundToPx() else 0
                            val navigationTravel = navigation.height + gap
                            val playerX = ((constraints.maxWidth - player.width) / 2).coerceAtLeast(0)
                            val navX = ((constraints.maxWidth - navigation.width) / 2).coerceAtLeast(0)
                            // Keep the list's bottom clearance stable while both surfaces move.
                            layout(constraints.maxWidth, player.height + navigationTravel) {
                                val progress = collapseProgress.value.coerceIn(0f, 1f)
                                val exit = ((navigationTravel + bottomEdge.roundToPx()) * progress).roundToInt()
                                val playerY0 = (navigationTravel * progress).roundToInt()
                                val navY0 = player.height + gap + exit
                                val playerY1 = navigationTravel
                                val navY1 = exit
                                val playerY = (playerY0 + (playerY1 - playerY0) * swapProgress).roundToInt()
                                val navY = (navY0 + (navY1 - navY0) * swapProgress).roundToInt()
                                player.placeRelative(playerX, playerY, zIndex = 0f)
                                if (progress < 1f) navigation.placeRelativeWithLayer(navX, navY, zIndex = 1f) {
                                    alpha = 1f - progress
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            val layoutDirection = LocalLayoutDirection.current
            val topInset = padding.calculateTopPadding()
            val edges = PaddingValues(
                start = padding.calculateStartPadding(layoutDirection),
                top = if (applyTopInset) topInset else 0.dp,
                end = padding.calculateEndPadding(layoutDirection),
            )
            // The bar animates its measured height, so the scaffold padding (and LocalChromeInsets) follow it to 0.
            val animatedPalette = LocalAnimatedPalette.current
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()
                    .then(if (backdrop != null) Modifier.hazeSource(hazeState) else Modifier)
                    .drawBehind { drawRect(animatedPalette?.background?.value ?: palette.background) }) {
                    Box(Modifier.fillMaxSize().testTag("liquid-content").padding(edges)
                        .windowInsetsPadding(ime.only(WindowInsetsSides.Bottom))
                        .consumeWindowInsets(if (keyboardVisible) edges else padding)
                        .then(if (collapseEnabled) Modifier.nestedScroll(scroll) else Modifier)) {
                        CompositionLocalProvider(
                            LocalChromeInsets provides padding,
                            LocalChromeBackdrop provides backdrop,
                        ) {
                            content()
                        }
                    }
                }
                CompositionLocalProvider(
                    LocalChromeInsets provides padding,
                    LocalChromeBackdrop provides backdrop,
                ) {
                    topOverlay()
                }
            }
        }
    }

    if (dockPlacement == DockPlacement.BOTTOM) {
        MainPane(modifier.fillMaxSize(), includeBottomBar = true)
    } else {
        val isLeft = dockPlacement == DockPlacement.LEFT
        val railInsets = chromeWindowInsets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Bottom +
                if (isLeft) WindowInsetsSides.Start else WindowInsetsSides.End,
        )
        val mainChromeInsets = chromeWindowInsets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Bottom +
                if (isLeft) WindowInsetsSides.End else WindowInsetsSides.Start,
        )
        val mainScaffoldInsets = mainChromeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        BoxWithConstraints(modifier.fillMaxSize()) {
            val railWidth = if (maxWidth >= 600.dp) 74.dp else 68.dp
            val sideRail: @Composable () -> Unit = {
                val railShape = RoundedCornerShape(34.dp)
                CompositionLocalProvider(LocalChromeBackdrop provides null) {
                    Box(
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
                            .testTag("liquid-corner-dock"),
                    ) {
                        ChromeGlass(34.dp, Modifier.fillMaxSize(), shape = railShape) {
                            SwappableVerticalStack(
                                swapped = swapDockBars,
                                spacing = 8.dp,
                                fillAvailableHeight = true,
                                modifier = Modifier.fillMaxSize().padding(6.dp),
                                first = {
                                    Box(
                                        Modifier.fillMaxSize(),
                                        contentAlignment = if (swapDockBars) Alignment.BottomCenter else Alignment.TopCenter,
                                    ) {
                                        CompositionLocalProvider(
                                            LocalVerticalMiniPlayer provides true,
                                            LocalSwapDockBars provides swapDockBars,
                                            LocalChromeBackdrop provides null,
                                        ) {
                                            miniPlayer()
                                        }
                                    }
                                },
                                second = {
                                    LiquidVerticalNavigation(
                                        selected = selectedTab,
                                        settingsSelected = settingsSelected,
                                        onSelect = onTab,
                                        onSettings = onSettings,
                                        navigationMotion = navigationMotion,
                                    )
                                },
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxSize()) {
                if (isLeft) {
                    sideRail()
                    MainPane(
                        Modifier.weight(1f).fillMaxHeight(),
                        paneWindowInsets = mainChromeInsets,
                        paneScaffoldInsets = mainScaffoldInsets,
                        includeBottomBar = false,
                    )
                } else {
                    MainPane(
                        Modifier.weight(1f).fillMaxHeight(),
                        paneWindowInsets = mainChromeInsets,
                        paneScaffoldInsets = mainScaffoldInsets,
                        includeBottomBar = false,
                    )
                    sideRail()
                }
            }
        }
    }
}

/** Keep each destination's header and viewport in the same animation and layout. */
@Composable
internal fun LiquidRouteScene(
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxSize()) {
        header()
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

/** A header for one destination. Its parent supplies the route transition. */
@Composable
internal fun LiquidChromeHeader(
    title: String,
    insets: WindowInsets,
    canGoBack: Boolean,
    onBack: () -> Unit,
    showProfile: Boolean = false,
    onProfile: () -> Unit = {},
    profileName: String = "",
    onSearch: (() -> Unit)? = null,
    searchActive: Boolean = false,
    searchContentDescription: String = "Поиск по библиотеке",
    compactHeader: Boolean = false,
    centerTitle: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    val branded = LocalUiStyle.current == UiStyle.Branded
    val gutter = if (branded) DesignTokens.Spacing.xl.dp else DesignTokens.Spacing.lg.dp
    if (branded) {
        Row(
            Modifier.testTag("liquid-header").fillMaxWidth()
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .heightIn(min = if (compactHeader) 56.dp else 66.dp)
                .padding(horizontal = if (compactHeader) 16.dp else gutter, vertical = if (compactHeader) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canGoBack) {
                BrandedIconButton(onBack, contentDescription = "Назад") {
                    AnimatedIcon(LiquidIcons.Back, null, Modifier.size(22.dp))
                }
                Spacer(Modifier.width(4.dp))
            } else if (title == "NeDotify") {
                AnimatedIcon(LiquidIcons.Wave, null, Modifier.size(24.dp), tint = palette.primary)
            }
            val headingStyle = when {
                title == "NeDotify" || title == "Soneth" -> MaterialTheme.typography.displaySmall
                centerTitle -> MaterialTheme.typography.headlineSmall.copy(
                    fontFamily = MaterialTheme.typography.bodyLarge.fontFamily, fontWeight = FontWeight.Bold)
                compactHeader -> MaterialTheme.typography.headlineSmall
                else -> MaterialTheme.typography.headlineLarge
            }
            Text(
                title,
                modifier = Modifier.weight(1f).padding(start = if (title == "NeDotify") 10.dp else 0.dp),
                style = headingStyle.copy(lineHeight = 1.26.em),
                autoSize = sonethHeadingAutoSize(headingStyle.fontSize, if (centerTitle) 14.sp else 16.sp),
                color = palette.onBackground,
                textAlign = if (centerTitle) TextAlign.Center else TextAlign.Start,
                maxLines = if (title.any(Char::isWhitespace)) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (centerTitle && canGoBack && onSearch == null && !showProfile) {
                Spacer(Modifier.width(if (trailing == null) 52.dp else 4.dp))
            }
            trailing?.invoke()
            if (onSearch != null || showProfile) Spacer(Modifier.width(12.dp))
            if (onSearch != null) {
                BrandedIconButton(onSearch, contentDescription = searchContentDescription) {
                    AnimatedIcon(
                        LiquidIcons.Search,
                        null,
                        Modifier.size(23.dp),
                        tint = if (searchActive) palette.primary else palette.onSurface,
                    )
                }
                if (showProfile) Spacer(Modifier.width(4.dp))
            }
            if (showProfile) {
                val profileContour = brandedContourColor()
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = rememberBrandedIndication(),
                            role = Role.Button,
                            onClick = onProfile,
                        )
                        .semantics { contentDescription = "Профиль" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape)
                            .background(palette.surfaceContainerHigh)
                            .border(1.dp, profileContour, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        val initial = profileName.trim().firstOrNull()?.uppercase()
                        if (initial != null) {
                            Text(
                                initial,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.onSurface,
                            )
                        } else {
                            AnimatedIcon(LiquidIcons.Person, null, Modifier.size(20.dp), tint = palette.onSurface)
                        }
                    }
                }
            }
        }
    } else {
        Row(
            Modifier.testTag("liquid-header").fillMaxWidth()
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .heightIn(min = 56.dp).padding(horizontal = gutter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canGoBack) IconButton(onBack) { AnimatedIcon(AppIcons.Back, "Назад") }
            else if (title == "NeDotify") AnimatedIcon(LiquidIcons.Wave, null, Modifier.size(24.dp), tint = palette.primary)
            Text(title, Modifier.weight(1f).padding(start = if (title == "NeDotify") 8.dp else 0.dp),
                textAlign = if (centerTitle) TextAlign.Center else TextAlign.Start,
                style = if (title == "NeDotify") MaterialTheme.typography.titleLarge
                    else MaterialTheme.typography.headlineMedium, color = palette.onBackground)
            if (centerTitle && canGoBack && !showProfile && trailing == null) Spacer(Modifier.width(48.dp))
            trailing?.invoke()
            if (showProfile) IconButton(onProfile, Modifier.size(48.dp)
                .semantics { contentDescription = "Профиль" }) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).background(palette.surfaceContainerHigh),
                    contentAlignment = Alignment.Center) {
                    val initial = profileName.trim().firstOrNull()?.uppercase()
                    if (initial != null) Text(initial, style = MaterialTheme.typography.titleSmall, color = palette.onSurface)
                    else AnimatedIcon(AppIcons.Person, null, tint = palette.onSurface)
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

internal val brandedTabs = listOf(
    Triple(RootTab.HOME, "Главная", LiquidIcons.Home),
    Triple(RootTab.SEARCH, "Поиск", LiquidIcons.Search),
    Triple(RootTab.LIBRARY, "Медиатека", LiquidIcons.Library),
    Triple(null, "Профиль", LiquidIcons.Person),
)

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
internal fun LiquidVerticalNavigation(
    selected: RootTab,
    settingsSelected: Boolean,
    onSelect: (RootTab) -> Unit,
    onSettings: () -> Unit,
    navigationMotion: Transition<AppNavigationState>? = null,
) {
    val branded = LocalUiStyle.current == UiStyle.Branded
    val tabs = if (branded) brandedTabs else liquidTabs
    val palette = MaterialTheme.colorScheme
    val anim = LocalAnimatedPalette.current
    val dark = palette.background.luminance() < .4f
    val active = if (settingsSelected) null else selected
    val targetIndex = tabs.indexOfFirst { it.first == active }.coerceAtLeast(0)
    val reducedMotion = LocalReduceMotion.current
    val tabHeight = 46.dp
    val barShape = RoundedCornerShape(26.dp)
    val tabShape = RoundedCornerShape(20.dp)
    val activeTint = if (branded && dark) lerp(palette.onSurface, palette.primary, .24f) else palette.primary
    val inactiveTint = if (branded) palette.onSurfaceVariant else palette.onSurface
    val top by animateDpAsState(
        targetValue = tabHeight * targetIndex,
        animationSpec = if (reducedMotion) snap() else spring(dampingRatio = 0.83f, stiffness = 390f),
        label = "vertical-tab-indicator",
    )
    val front = if (navigationMotion != null) {
        navigationMotion.animateFloat(
            transitionSpec = { if (reducedMotion) snap() else tween(DesignTokens.MotionBranded.screen, easing = LiquidEase) },
            label = "vertical-chrome-front",
        ) { it.chromeSectionIndex.toFloat() }
    } else {
        animateFloatAsState(
            targetIndex.toFloat(),
            if (reducedMotion) snap() else BrandedMotion.select(),
            label = "vertical-chrome-front",
        )
    }
    Box(
        Modifier.testTag("liquid-navigation")
            .fillMaxWidth()
            .clip(barShape)
            .background(palette.surfaceContainerLow.copy(alpha = .74f))
            .border(1.dp, palette.outlineVariant.copy(alpha = .28f), barShape)
            .padding(vertical = 4.dp, horizontal = 4.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(tabHeight * tabs.size)) {
            Box(
                Modifier.offset(y = top)
                    .fillMaxWidth()
                    .height(tabHeight)
                    .clip(tabShape)
                    .drawBehind {
                        val primary = anim?.primary?.value ?: palette.primary
                        val fill = primary.copy(alpha = if (dark) .24f else .15f)
                        val strokeColor = primary.copy(alpha = if (dark) .28f else .22f)
                        val strokePx = 1.dp.toPx()
                        val halfStroke = strokePx / 2f
                        val r = 20.dp.toPx().coerceAtMost(size.minDimension / 2f)
                        drawRoundRect(fill, cornerRadius = CornerRadius(r))
                        drawRoundRect(
                            color = strokeColor,
                            topLeft = Offset(halfStroke, halfStroke),
                            size = Size(size.width - strokePx, size.height - strokePx),
                            cornerRadius = CornerRadius((r - halfStroke).coerceAtLeast(0f)),
                            style = Stroke(strokePx),
                        )
                    }
                    .testTag("chrome-selection-indicator"),
            )
            Column(Modifier.fillMaxSize().selectableGroup()) {
                tabs.forEachIndexed { index, (tab, label, icon) ->
                    val isSelected = active == tab
                    val selFraction = (1f - abs(front.value - index)).coerceIn(0f, 1f)
                    val iconTint = androidx.compose.ui.graphics.lerp(inactiveTint, activeTint, selFraction)
                    Box(
                        Modifier.fillMaxWidth()
                            .height(tabHeight)
                            .clip(tabShape)
                            .selectable(
                                selected = isSelected,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                                onClick = { if (tab == null) onSettings() else onSelect(tab) },
                            )
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedIcon(icon, null, Modifier.size(21.dp), tint = iconTint, selected = isSelected)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiquidBottomNavigation(
    selected: RootTab,
    settingsSelected: Boolean,
    onSelect: (RootTab) -> Unit,
    onSettings: () -> Unit,
    tabStyle: String = "floating",
    dockedBottomInset: Dp = 0.dp,
    navigationMotion: Transition<AppNavigationState>? = null,
) {
    val branded = LocalUiStyle.current == UiStyle.Branded
    val tabs = if (branded) brandedTabs else liquidTabs
    val palette = MaterialTheme.colorScheme
    val anim = LocalAnimatedPalette.current
    val dark = palette.background.luminance() < .4f
    val active = if (settingsSelected) null else selected
    val target = tabs.indexOfFirst { it.first == active }.toFloat()
    val reducedMotion = LocalReduceMotion.current
    val showLabels = LocalNavLabels.current
    // The page and dock share a seekable transition, including cancellation.
    // Keep the semantic selection tied to the committed route.
    val front = if (navigationMotion != null) navigationMotion.animateFloat(
        transitionSpec = { if (reducedMotion) snap() else tween(DesignTokens.MotionBranded.screen, easing = LiquidEase) },
        label = "chrome-selection-front",
    ) { it.chromeSectionIndex.toFloat() } else animateFloatAsState(target,
        if (reducedMotion) snap() else BrandedMotion.select(), label = "chrome-selection-front")
    val rear = if (navigationMotion != null) navigationMotion.animateFloat(
        transitionSpec = { if (reducedMotion) snap() else tween(DesignTokens.MotionBranded.screen, easing = PlayerOpenEase) },
        label = "chrome-selection-rear",
    ) { it.chromeSectionIndex.toFloat() } else animateFloatAsState(target,
        if (reducedMotion) snap() else BrandedMotion.runner(), label = "chrome-selection-rear")
    if (branded) {
        val activeTint = if (dark) lerp(palette.onSurface, palette.primary, .24f) else palette.primary
        val inactiveTint = palette.onSurfaceVariant
        val isCompact = tabStyle == "compact"
        val isRounded = tabStyle == "rounded"
        val isDots = tabStyle == "dots"
        val barShape = when {
            isRounded -> RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            isCompact -> RoundedCornerShape(26.dp)
            isDots -> RoundedCornerShape(28.dp)
            else -> RoundedCornerShape(30.dp)
        }
        val barHeight = when {
            isCompact -> 60.dp
            isDots -> 62.dp
            else -> 68.dp
        }
        val iconSize = when {
            isCompact -> 20.dp
            isDots -> 21.dp
            else -> 22.dp
        }
        val labelSize = if (isCompact) 9.5.sp else 10.5.sp
        val pillRadius = if (isCompact) 18.dp else 20.dp
        val pillShape = RoundedCornerShape(pillRadius)
        val barModifier = Modifier
            .testTag("liquid-navigation")
            .then(
                when {
                    isCompact -> Modifier.widthIn(max = 300.dp)
                    isDots -> Modifier.widthIn(max = 360.dp)
                    else -> Modifier
                },
            )
            .fillMaxWidth()
            .height(barHeight + dockedBottomInset)
        ChromeGlass(30.dp, barModifier, shape = barShape) {
            BoxWithConstraints(
                Modifier.fillMaxSize()
                    .padding(bottom = dockedBottomInset)
                    .padding(horizontal = if (isCompact || isDots) 4.dp else 5.dp, vertical = 4.dp),
            ) {
                val slot = maxWidth / tabs.size
                val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
                if (isDots) {
                    Box(
                        Modifier.align(Alignment.BottomStart)
                            .width(slot)
                            .padding(bottom = 5.dp)
                            .graphicsLayer {
                                val first = front.value.coerceIn(0f, tabs.lastIndex.toFloat())
                                val last = rear.value.coerceIn(0f, tabs.lastIndex.toFloat())
                                translationX = slot.toPx() * ((first + last) / 2f) * direction
                            }.testTag("chrome-selection-indicator"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).drawBehind {
                            val primary = anim?.primary?.value ?: palette.primary
                            val dotTint = if (dark) lerp(palette.onSurface, primary, .24f) else primary
                            drawCircle(dotTint)
                        })
                    }
                } else {
                    Box(Modifier.fillMaxHeight().width(slot).padding(horizontal = 2.dp, vertical = 2.dp)
                        .graphicsLayer {
                            val first = front.value.coerceIn(0f, tabs.lastIndex.toFloat())
                            val last = rear.value.coerceIn(0f, tabs.lastIndex.toFloat())
                            val stretch = (abs(first - last) * .8f).coerceAtMost(.4f)
                            translationX = slot.toPx() * ((first + last) / 2f) * direction
                            scaleX = 1f + stretch
                            scaleY = 1f - stretch * .32f
                        }.testTag("chrome-selection-indicator")
                        .drawBehind {
                            val primary = anim?.primary?.value ?: palette.primary
                            val fill = primary.copy(alpha = if (dark) .24f else .15f)
                            val strokeColor = primary.copy(alpha = if (dark) .28f else .22f)
                            val strokePx = 1.dp.toPx()
                            val halfStroke = strokePx / 2f
                            val r = pillRadius.toPx().coerceAtMost(size.minDimension / 2f)
                            drawRoundRect(fill, cornerRadius = CornerRadius(r))
                            drawRoundRect(
                                color = strokeColor,
                                topLeft = Offset(halfStroke, halfStroke),
                                size = Size(size.width - strokePx, size.height - strokePx),
                                cornerRadius = CornerRadius((r - halfStroke).coerceAtLeast(0f)),
                                style = Stroke(strokePx),
                            )
                        })
                }
                Row(Modifier.fillMaxSize().selectableGroup()) {
                    tabs.forEachIndexed { index, (tab, label, icon) ->
                        val isSelected = active == tab
                        val labelWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        Box(Modifier.weight(1f).fillMaxHeight().clip(pillShape)
                            .selectable(
                                selected = isSelected,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                                onClick = { if (tab == null) onSettings() else onSelect(tab) },
                            )
                            .semantics { contentDescription = label }
                            .padding(top = if (isDots) 2.dp else 0.dp, bottom = if (isDots) 8.dp else 0.dp),
                            contentAlignment = Alignment.Center) {
                            Box(contentAlignment = Alignment.Center) {
                                Column(
                                    modifier = Modifier.graphicsLayer {
                                        val selection = (1f - abs(front.value - index)).coerceIn(0f, 1f)
                                        alpha = 1f - selection
                                    },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Icon(icon, null, Modifier.size(iconSize), tint = inactiveTint)
                                    if (showLabels) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = label,
                                            modifier = Modifier.semantics { hideFromAccessibility() },
                                            color = inactiveTint,
                                            fontSize = labelSize,
                                            lineHeight = (labelSize.value + 2f).sp,
                                            fontWeight = labelWeight,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier.graphicsLayer {
                                        alpha = (1f - abs(front.value - index)).coerceIn(0f, 1f)
                                    },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    AnimatedIcon(icon, null, Modifier.size(iconSize), tint = activeTint, selected = isSelected)
                                    if (showLabels) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = label,
                                            modifier = Modifier.semantics { hideFromAccessibility() },
                                            color = activeTint,
                                            fontSize = labelSize,
                                            lineHeight = (labelSize.value + 2f).sp,
                                            fontWeight = labelWeight,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    ChromeGlass(30.dp, Modifier.testTag("liquid-navigation").fillMaxWidth().height(60.dp)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
            val slot = maxWidth / liquidTabs.size
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
            Box(Modifier.fillMaxHeight().width(slot).padding(horizontal = 3.dp, vertical = 2.dp)
                .graphicsLayer {
                    val first = front.value.coerceIn(0f, liquidTabs.lastIndex.toFloat())
                    val last = rear.value.coerceIn(0f, liquidTabs.lastIndex.toFloat())
                    val stretch = (abs(first - last) * .8f).coerceAtMost(.4f)
                    translationX = slot.toPx() * ((first + last) / 2f) * direction
                    scaleX = 1f + stretch
                    scaleY = 1f - stretch * .32f
                }.testTag("chrome-selection-indicator")
                .drawBehind {
                    val primary = anim?.primary?.value ?: palette.primary
                    val strokePx = 1f
                    val halfStroke = strokePx / 2f
                    val r = size.minDimension / 2f
                    drawRoundRect(primary.copy(alpha = .17f), cornerRadius = CornerRadius(r))
                    val rimBrush = Brush.verticalGradient(
                        listOf(primary.copy(alpha = .65f), primary.copy(alpha = .12f)),
                    )
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size(size.width - strokePx, size.height - strokePx),
                        cornerRadius = CornerRadius((r - halfStroke).coerceAtLeast(0f)),
                        style = Stroke(strokePx),
                    )
                })
            Row(Modifier.fillMaxSize().selectableGroup()) {
                liquidTabs.forEachIndexed { index, (tab, label, icon) ->
                    val isSelected = active == tab
                    Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .selectable(selected = isSelected, role = Role.Tab,
                            onClick = { if (tab == null) onSettings() else onSelect(tab) })
                        .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center) {
                        Box(contentAlignment = Alignment.Center) {
                            Column(
                                modifier = Modifier.graphicsLayer {
                                    val selection = (1f - abs(front.value - index)).coerceIn(0f, 1f)
                                    alpha = 1f - selection
                                },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(icon, null, Modifier.size(21.dp), tint = palette.onSurface)
                                if (showLabels) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(label, Modifier.padding(horizontal = 3.dp).semantics { hideFromAccessibility() },
                                        color = palette.onSurface, fontSize = 10.sp, lineHeight = 12.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Column(
                                modifier = Modifier.graphicsLayer {
                                    alpha = (1f - abs(front.value - index)).coerceIn(0f, 1f)
                                },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                AnimatedIcon(icon, null, Modifier.size(21.dp), tint = palette.primary, selected = isSelected)
                                if (showLabels) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(label, Modifier.padding(horizontal = 3.dp).semantics { hideFromAccessibility() },
                                        color = palette.primary, fontSize = 10.sp, lineHeight = 12.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
