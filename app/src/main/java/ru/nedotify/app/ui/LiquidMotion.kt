package ru.nedotify.app.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

internal val LiquidEase = CubicBezierEasing(.2f, 0f, 0f, 1f)
internal val PlayerOpenEase = CubicBezierEasing(.35f, 0f, .2f, 1f)
internal const val PLAYER_OPEN_MILLIS = BrandedMotion.PlayerOpen
internal const val PLAYER_CLOSE_MILLIS = BrandedMotion.PlayerClose
internal const val PLAYER_ENTER_FADE_MILLIS = BrandedMotion.PlayerEnterFade
internal const val PLAYER_EXIT_FADE_MILLIS = BrandedMotion.PlayerExitFade
internal const val MINI_PLAYER_SHOW_MILLIS = 280
internal const val MINI_PLAYER_SHOW_FADE_MILLIS = 220
internal const val MINI_PLAYER_HIDE_MILLIS = 220
internal const val MINI_PLAYER_HIDE_FADE_MILLIS = 120
internal const val CHROME_BAR_ENTER_MILLIS = 190
internal const val CHROME_BAR_EXIT_MILLIS = 150
internal const val CHROME_BAR_FADE_OUT_MILLIS = 110
internal val LiquidPlacement: SpringSpec<IntOffset> = BrandedMotion.damped()
internal val LiquidItemIn = tween<Float>(DesignTokens.MotionBranded.state, easing = LiquidEase)
internal val LiquidItemOut = tween<Float>(DesignTokens.MotionBranded.menu, easing = LiquidEase)

internal enum class LiquidTransition { Slide, Fade, Page, Tab, Lyrics }

private fun List<AppDestination>.isStrictPrefixOf(other: List<AppDestination>): Boolean =
    size < other.size && other.subList(0, size) == this

private fun isBrandedProfileNestedTransition(from: AppNavigationState, to: AppNavigationState): Boolean {
    if (from.selectedTab != to.selectedTab) return false
    val fromStack = from.stacks[from.selectedTab].orEmpty()
    val toStack = to.stacks[to.selectedTab].orEmpty()
    if (fromStack.none { it.page.isBrandedProfile } || toStack.none { it.page.isBrandedProfile }) return false
    return fromStack.isStrictPrefixOf(toStack) || toStack.isStrictPrefixOf(fromStack)
}

internal fun chromeNavigationMotion(from: AppNavigationState, to: AppNavigationState): LiquidTransition =
    if (from.chromeSectionIndex != to.chromeSectionIndex && !isBrandedProfileNestedTransition(from, to))
        LiquidTransition.Tab
    else LiquidTransition.Page

internal fun chromeNavigationDirection(from: AppNavigationState, to: AppNavigationState): Int =
    if (from.chromeSectionIndex != to.chromeSectionIndex && !isBrandedProfileNestedTransition(from, to))
        to.chromeSectionIndex.compareTo(from.chromeSectionIndex)
    else navigationDirection(from, to)

internal data class PlayerSharedMotion(
    val layout: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
    val opening: Boolean,
) {
    fun boundsAnimation() =
        if (opening) tween<Rect>(PLAYER_OPEN_MILLIS, easing = PlayerOpenEase)
        else tween<Rect>(PLAYER_CLOSE_MILLIS, easing = LiquidEase)
}
internal val LocalPlayerSharedMotion = compositionLocalOf<PlayerSharedMotion?> { null }

@Composable
internal fun Modifier.sharedPlayerArtwork(trackId: String): Modifier {
    val motion = LocalPlayerSharedMotion.current ?: return this
    if (trackId.isBlank() || LocalReduceMotion.current) return this
    return with(motion.layout) {
        this@sharedPlayerArtwork.sharedElement(rememberSharedContentState("player-artwork:$trackId"), motion.visibility,
            boundsTransform = { _, _ -> motion.boundsAnimation() })
    }
}

@Composable
internal fun Modifier.sharedPlayerTitle(trackId: String): Modifier {
    val motion = LocalPlayerSharedMotion.current ?: return this
    if (trackId.isBlank() || LocalReduceMotion.current) return this
    return with(motion.layout) {
        this@sharedPlayerTitle.sharedBounds(rememberSharedContentState("player-title:$trackId"), motion.visibility,
            boundsTransform = { _, _ -> motion.boundsAnimation() })
    }
}

@Composable
internal fun LazyItemScope.LiquidListItem(content: @Composable () -> Unit) {
    Column(liquidItemMotion().fillMaxWidth()) { content() }
}

@Composable
internal fun LazyItemScope.liquidItemMotion(): Modifier {
    return if (LocalReduceMotion.current) Modifier else Modifier.animateItem(LiquidItemIn, LiquidPlacement, LiquidItemOut)
}

/** Small asymmetric moves keep the outgoing view from competing with its replacement. */
@Composable
internal fun <T> LiquidSwap(
    state: T,
    modifier: Modifier = Modifier,
    label: String,
    direction: (T, T) -> Int = { _, _ -> 1 },
    contentKey: (T) -> Any? = { it },
    motion: (T, T) -> LiquidTransition = { _, _ -> LiquidTransition.Slide },
    resize: Boolean = false,
    content: @Composable (T) -> Unit,
) = updateTransition(state, label).LiquidSwap(state, modifier, direction, contentKey, motion, resize, content)

@Composable
internal fun <T> Transition<T>.LiquidSwap(
    activeState: T,
    modifier: Modifier = Modifier,
    direction: (T, T) -> Int = { _, _ -> 1 },
    contentKey: (T) -> Any? = { it },
    motion: (T, T) -> LiquidTransition = { _, _ -> LiquidTransition.Slide },
    resize: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    val density = LocalDensity.current
    val distance = with(density) { 24.dp.roundToPx() }
    val tabDistance = with(density) { 32.dp.roundToPx() }
    val layoutDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val reduced = LocalReduceMotion.current
    AnimatedContent(modifier.clipToBounds(), contentKey = contentKey, transitionSpec = {
        if (reduced) return@AnimatedContent (fadeIn(snap()) togetherWith fadeOut(snap())).using(null)
        val size = if (resize) SizeTransform(clip = false) { _, _ -> tween(DesignTokens.MotionBranded.screen, easing = LiquidEase) } else null
        val kind = motion(initialState, targetState)
        if (kind == LiquidTransition.Fade) return@AnimatedContent (
            fadeIn(BrandedMotion.state(false)) togetherWith fadeOut(BrandedMotion.menu(false))
        ).using(size)
        if (kind == LiquidTransition.Lyrics) {
            val opening = direction(initialState, targetState) > 0
            val enter = fadeIn(BrandedMotion.state(false)) +
                slideInVertically(BrandedMotion.runner()) { if (opening) distance else -distance / 2 }
            val exit = fadeOut(BrandedMotion.menu(false)) +
                slideOutVertically(BrandedMotion.screen(false)) { if (opening) -distance / 2 else distance }
            return@AnimatedContent (enter togetherWith exit).using(null)
        }
        val travelDirection = direction(initialState, targetState) * layoutDirection
        if (kind == LiquidTransition.Tab) {
            val enter = fadeIn(BrandedMotion.screen(false)) +
                slideInHorizontally(BrandedMotion.screen(false)) { tabDistance * travelDirection }
            val exit = fadeOut(BrandedMotion.state(false)) +
                slideOutHorizontally(BrandedMotion.state(false)) { -distance * travelDirection }
            return@AnimatedContent (enter togetherWith exit).using(null)
        }
        val offset = distance * travelDirection
        if (kind == LiquidTransition.Page) return@AnimatedContent (
            (fadeIn(BrandedMotion.state(false)) + slideIn(BrandedMotion.screen(false)) { IntOffset(offset * 2, 0) }) togetherWith
                (fadeOut(BrandedMotion.switch(false)) + slideOut(BrandedMotion.screen(false)) { IntOffset(-offset, 0) })
        ).using(size)
        val enter = fadeIn(tween(DesignTokens.MotionBranded.state, delayMillis = 35, easing = LiquidEase)) +
            slideIn(tween(PLAYER_CLOSE_MILLIS, easing = LiquidEase)) { IntOffset(offset, 0) } +
            scaleIn(tween(PLAYER_CLOSE_MILLIS, easing = LiquidEase), initialScale = .985f)
        val exit = fadeOut(BrandedMotion.menu(false)) + slideOut(BrandedMotion.dialog(false)) { IntOffset(-offset / 2, 0) }
        (enter togetherWith exit).using(size)
    }) { item ->
        val accessibility = if (contentKey(item) == contentKey(activeState)) Modifier else Modifier.semantics { hideFromAccessibility() }
        Box(accessibility) { content(item) }
    }
}

/** Seek the same transition that will finish once navigation is committed. */
internal suspend fun <T> SeekableTransitionState<T>.cancelPreview(
    origin: T,
    destination: T,
    durationMillis: Int,
    stillActive: () -> Boolean,
) {
    val startFraction = fraction
    // Seek back along the original segment. Retargeting to currentState can
    // settle AnimatedContent while leaving independently animated children
    // (such as the dock indicator) at the preview destination.
    if (startFraction > 0f && targetState == destination) {
        val startFrame = withFrameNanos { it }
        do {
            if (!stillActive() || targetState != destination) return
            val now = withFrameNanos { it }
            val time = ((now - startFrame) / (durationMillis * 1_000_000f)).coerceIn(0f, 1f)
            if (!stillActive() || targetState != destination) return
            seekTo(startFraction * (1f - LiquidEase.transform(time)), destination)
        } while (time < 1f)
    }
    if (stillActive()) snapTo(origin)
}

@Composable
internal fun <T> rememberLiquidBackTransition(
    committed: T,
    previous: T,
    enabled: Boolean,
    label: String,
    state: SeekableTransitionState<T> = remember { SeekableTransitionState(committed) },
    settleJob: MutableState<Job?> = remember(state) { mutableStateOf(null) },
    previewing: MutableState<Boolean>? = null,
    onBack: () -> Unit,
): Transition<T> {
    val reduced = LocalReduceMotion.current
    val transition = rememberTransition(state, label)
    val latestCommitted by rememberUpdatedState(committed)
    val scope = rememberCoroutineScope()

    LaunchedEffect(committed, reduced) {
        settleJob.value?.cancel()
        settleJob.value = null
        try {
            if (reduced) state.snapTo(committed) else state.animateTo(committed)
        } finally {
            previewing?.value = false
        }
    }
    PredictiveBackHandler(enabled && committed != previous) { events ->
        settleJob.value?.cancel()
        settleJob.value = null
        var preview = false
        try {
            events.collect { event ->
                if (!reduced && latestCommitted == committed) {
                    if (!preview && state.currentState != committed) state.snapTo(committed)
                    preview = true
                    previewing?.value = true
                    state.seekTo(event.progress.coerceIn(0f, 1f), previous)
                }
            }
            if (latestCommitted == committed) onBack()
        } catch (cancelled: CancellationException) {
            if (preview && latestCommitted == committed) {
                settleJob.value?.cancel()
                settleJob.value = null
                val job = scope.launch {
                    try {
                        if (latestCommitted == committed) {
                            state.cancelPreview(committed, previous, DesignTokens.MotionBranded.switch) {
                                latestCommitted == committed
                            }
                        }
                    } finally {
                        previewing?.value = false
                        if (settleJob.value === coroutineContext[Job]) settleJob.value = null
                    }
                }
                if (!job.isCompleted) settleJob.value = job
            } else {
                previewing?.value = false
            }
            throw cancelled
        }
    }
    return transition
}

@Composable
internal fun LiquidReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (LocalReduceMotion.current) {
        if (visible) Column(modifier, content = content)
        return
    }
    AnimatedVisibility(visible, modifier,
        enter = expandVertically(BrandedMotion.screen(false), expandFrom = Alignment.Top) +
            fadeIn(tween(DesignTokens.MotionBranded.state, delayMillis = 35, easing = LiquidEase)),
        exit = shrinkVertically(BrandedMotion.screen(false), shrinkTowards = Alignment.Top) +
            fadeOut(BrandedMotion.menu(false)),
        content = { Column(content = content) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiquidAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    dismissEnabled: Boolean = true,
) {
    NeDotifyDialog(onDismissRequest, dismissEnabled = dismissEnabled) {
        WindowPanel(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                title?.let { Box(Modifier.semantics { heading() }) { WindowTitle(it) } }
                text?.let {
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium, it)
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (dismissButton != null) {
                    CompositionLocalProvider(LocalDismissWindowAction provides true, content = dismissButton)
                }
                CompositionLocalProvider(LocalPrimaryWindowAction provides (dismissButton != null), content = confirmButton)
            }
        }
    }
}

private object WindowMenuPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
        layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val y = if (anchorBounds.bottom <= maxY) anchorBounds.bottom else anchorBounds.top - popupContentSize.height
        return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)), y.coerceIn(0, maxY))
    }
}

@Composable
internal fun LiquidMenu(expanded:Boolean,onDismissRequest:()->Unit,content:@Composable ColumnScope.()->Unit) {
    var mounted by remember { mutableStateOf(expanded) }
    if (expanded && !mounted) mounted = true
    if (!expanded && !mounted) return
    val animated = LocalUiStyle.current == UiStyle.Branded && !LocalReduceMotion.current
    var closing by remember { mutableStateOf(false) }
    var lastExpanded by remember { mutableStateOf(expanded) }
    if (lastExpanded != expanded) {
        lastExpanded = expanded
        if (expanded) closing = false
    }
    val state = remember(animated) { MutableTransitionState(!animated && expanded) }
    state.targetState = expanded && !closing
    LaunchedEffect(expanded, closing, state.isIdle, state.currentState) {
        if (!expanded && state.isIdle && !state.currentState) {
            closing = false
            mounted = false
        }
    }
    fun close(action: () -> Unit) {
        if (closing) return
        if (!animated) {
            action()
            return
        }
        closing = true
        state.targetState = false
        action()
    }
    if (expanded || animated && (!state.isIdle || state.currentState)) {
        val properties = PopupProperties(focusable = expanded && !closing)
        Popup(WindowMenuPosition, { close(onDismissRequest) }, properties) {
            WindowTheme {
                val duration = DesignTokens.MotionBranded.menu
                val origin = TransformOrigin(.85f, .05f)
                AnimatedVisibility(visibleState = state,
                    enter = if (!animated) EnterTransition.None else fadeIn(tween(duration, easing = LiquidEase)) +
                        scaleIn(tween(duration, easing = LiquidEase), initialScale = .96f, transformOrigin = origin),
                    exit = if (!animated) ExitTransition.None else fadeOut(tween(duration, easing = LiquidEase)) +
                        scaleOut(tween(duration, easing = LiquidEase), targetScale = .96f, transformOrigin = origin)) {
                    CompositionLocalProvider(
                        LocalWindowExit provides ::close,
                        LocalWindowClosing provides (!expanded || closing),
                    ) {
                        WindowPanel(Modifier.width(280.dp)) {
                            Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp), content = content)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LiquidMenuHeader(
    title: String, subtitle: String = "", artwork: String? = null, icon: ImageVector? = null,
    artworkPlaceholder: ImageVector = AppIcons.Music,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (artwork != null) Cover(artwork, Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)), placeholder = artworkPlaceholder)
            else if (icon != null) AnimatedIcon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun LiquidMenuAction(
    label: String, onClick: () -> Unit, icon: ImageVector? = null,
    enabled: Boolean = true, destructive: Boolean = false, selected: Boolean = false,
    closeOnClick: Boolean = false,
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val targetTint = when {
        !enabled -> palette.onSurface.copy(alpha = .38f)
        destructive -> palette.error
        selected -> palette.primary
        else -> palette.onSurface
    }
    val tint by animateColorAsState(targetTint, BrandedMotion.state(reduced), label = "menu-action-tint")
    val background by animateColorAsState(
        if (selected) palette.surfaceContainer else Color.Transparent,
        BrandedMotion.state(reduced),
        label = "menu-action-bg",
    )
    val exit = LocalWindowExit.current
    val click = if (closeOnClick && exit != null) ({ exit(onClick) }) else onClick
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
        .background(background)
        .clickable(enabled = enabled && !LocalWindowClosing.current, role = Role.Button, onClick = click)
        .semantics { if (selected) this.selected = true }
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start) {
        icon?.let {
            AnimatedIcon(it, null, Modifier.size(20.dp), tint = tint)
            Spacer(Modifier.width(12.dp))
        }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = tint)
        androidx.compose.animation.AnimatedVisibility(
            visible = selected,
            enter = if (reduced) EnterTransition.None else
                expandHorizontally(BrandedMotion.state(false)) +
                    fadeIn(BrandedMotion.state(false)) +
                    scaleIn(BrandedMotion.state(false), initialScale = .8f),
            exit = if (reduced) ExitTransition.None else
                shrinkHorizontally(BrandedMotion.switch(false)) +
                    fadeOut(BrandedMotion.switch(false)) +
                    scaleOut(BrandedMotion.switch(false), targetScale = .8f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(12.dp))
                AnimatedIcon(AppIcons.Check, null, Modifier.size(18.dp), tint = tint)
            }
        }
    }
}

@Composable
internal fun LiquidMenuDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
}

@Composable
internal fun animatedProgress(value: Float): State<Float> = animateFloatAsState(
    value.coerceIn(0f, 1f),
    BrandedMotion.screen(LocalReduceMotion.current), label = "progress")

@Composable
internal fun TransportGlyph(
    pause: Boolean, buffering: Boolean, tint: Color, size: Dp, ring: Dp,
    playIcon: ImageVector = AppIcons.Play, pauseIcon: ImageVector = AppIcons.Pause,
) {
    val reduced = LocalReduceMotion.current
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
            AnimatedVisibility(buffering, enter = if (reduced) EnterTransition.None else fadeIn(BrandedMotion.menu(false)),
                exit = if (reduced) ExitTransition.None else fadeOut(BrandedMotion.menu(false))) {
                BrandedSpinner(size = ring, color = tint, strokeWidth = 1.5.dp)
            }
        }
        AnimatedContent(pause, label = "play-pause", transitionSpec = {
            if (reduced) EnterTransition.None togetherWith ExitTransition.None
            else (fadeIn(tween(DesignTokens.MotionBranded.switch, delayMillis = 35, easing = LiquidEase)) +
                scaleIn(BrandedMotion.screen(false), initialScale = .6f)) togetherWith
                (fadeOut(BrandedMotion.press(false)) + scaleOut(BrandedMotion.menu(false), targetScale = .7f))
        }) { paused ->
            AnimatedIcon(if (paused) pauseIcon else playIcon, null, Modifier.size(size), tint = tint)
        }
    }
}

@Composable
internal fun FavoriteButton(
    selected: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    unselectedTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedIcon: ImageVector = AppIcons.Favorite,
    selectedIcon: ImageVector = AppIcons.FavoriteFilled,
    selectedTint: Color = MaterialTheme.colorScheme.primary,
    gentle: Boolean = false,
    trackKey: Any? = Unit,
    unselectedTintState: State<Color>? = null,
    selectedTintState: State<Color>? = null,
) {
    val reduced = LocalReduceMotion.current
    val pulse = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(selected) }
    var previousTrackKey by remember { mutableStateOf(trackKey) }
    val useDynamicTint = unselectedTintState != null || selectedTintState != null
    val selectedFraction = if (useDynamicTint) {
        animateFloatAsState(
            if (selected) 1f else 0f,
            if (reduced) snap() else tween(DesignTokens.MotionBranded.state, easing = LiquidEase),
            label = "favorite-select",
        )
    } else null
    val staticTint = if (!useDynamicTint) {
        animateColorAsState(
            if (selected) selectedTint else unselectedTint,
            BrandedMotion.state(reduced),
            label = "favorite-tint",
        )
    } else null
    LaunchedEffect(selected, trackKey, reduced) {
        if (previousTrackKey != trackKey) {
            previousTrackKey = trackKey
            previous = selected
            pulse.snapTo(1f)
            return@LaunchedEffect
        }
        if (reduced) {
            previous = selected
            pulse.snapTo(1f)
        } else if (previous != selected) {
            previous = selected
            pulse.snapTo(if (gentle) .92f else if (selected) .82f else 1.12f)
            pulse.animateTo(1f, if (gentle) BrandedMotion.state(false)
                else BrandedMotion.expressive())
        }
    }
    if (LocalUiStyle.current == UiStyle.Branded) {
        Box(
            modifier.size(48.dp).clip(CircleShape).toggleable(
                value = selected,
                interactionSource = remember { MutableInteractionSource() },
                indication = rememberBrandedIndication(),
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            ),
            contentAlignment = Alignment.Center,
        ) {
            FavoriteGlyph(
                icon = if (selected) selectedIcon else unselectedIcon,
                description = if (selected) "Убрать из избранного" else "В избранное",
                modifier = Modifier.size(22.dp).graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
                enabled = enabled,
                unselectedTint = unselectedTint,
                selectedTint = selectedTint,
                unselectedTintState = unselectedTintState,
                selectedTintState = selectedTintState,
                selectedFraction = selectedFraction,
                staticTint = staticTint,
            )
        }
    } else {
        IconToggleButton(selected, { onToggle() }, modifier.size(48.dp), enabled = enabled) {
            FavoriteGlyph(
                icon = if (selected) selectedIcon else unselectedIcon,
                description = if (selected) "Убрать из избранного" else "В избранное",
                modifier = Modifier.size(23.dp).graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
                enabled = enabled,
                unselectedTint = unselectedTint,
                selectedTint = selectedTint,
                unselectedTintState = unselectedTintState,
                selectedTintState = selectedTintState,
                selectedFraction = selectedFraction,
                staticTint = staticTint,
            )
        }
    }
}

@Composable
private fun FavoriteGlyph(
    icon: ImageVector,
    description: String,
    modifier: Modifier,
    enabled: Boolean,
    unselectedTint: Color,
    selectedTint: Color,
    unselectedTintState: State<Color>?,
    selectedTintState: State<Color>?,
    selectedFraction: State<Float>?,
    staticTint: State<Color>?,
) {
    val tint = if (selectedFraction != null) {
        lerp(
            unselectedTintState?.value ?: unselectedTint,
            selectedTintState?.value ?: selectedTint,
            selectedFraction.value,
        )
    } else {
        staticTint?.value ?: unselectedTint
    }
    AnimatedIcon(icon, description, modifier, tint = if (enabled) tint else tint.copy(alpha = .38f))
}
