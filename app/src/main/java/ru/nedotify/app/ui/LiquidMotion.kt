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
import androidx.compose.material3.CircularProgressIndicator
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

internal val LiquidEase = CubicBezierEasing(.2f, 0f, 0f, 1f)
internal val PlayerOpenEase = CubicBezierEasing(.35f, 0f, .2f, 1f)
internal const val PLAYER_OPEN_MILLIS = 550
internal const val PLAYER_CLOSE_MILLIS = 340
internal const val PLAYER_ENTER_FADE_MILLIS = 400
internal const val PLAYER_EXIT_FADE_MILLIS = 260
internal const val MINI_PLAYER_SHOW_MILLIS = 280
internal const val MINI_PLAYER_SHOW_FADE_MILLIS = 220
internal const val MINI_PLAYER_HIDE_MILLIS = 220
internal const val MINI_PLAYER_HIDE_FADE_MILLIS = 120
internal const val CHROME_BAR_ENTER_MILLIS = 190
internal const val CHROME_BAR_EXIT_MILLIS = 150
internal const val CHROME_BAR_FADE_OUT_MILLIS = 110
internal val LiquidPlacement = spring<IntOffset>(dampingRatio = .88f, stiffness = 370f)
internal val LiquidItemIn = tween<Float>(220, easing = LiquidEase)
internal val LiquidItemOut = tween<Float>(130)

internal enum class LiquidTransition { Slide, Fade, Page, Tab, Lyrics }

internal fun chromeNavigationMotion(from: AppNavigationState, to: AppNavigationState): LiquidTransition =
    if (from.chromeSectionIndex != to.chromeSectionIndex) LiquidTransition.Tab else LiquidTransition.Page

internal fun chromeNavigationDirection(from: AppNavigationState, to: AppNavigationState): Int =
    if (from.chromeSectionIndex != to.chromeSectionIndex) to.chromeSectionIndex.compareTo(from.chromeSectionIndex)
    else navigationDirection(from, to)

internal class PlayerSharedMotion(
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
            fadeIn(tween(DesignTokens.MotionBranded.state, easing = LiquidEase)) togetherWith fadeOut(tween(DesignTokens.Motion.fast))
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
            val enter = fadeIn(tween(DesignTokens.MotionBranded.screen, easing = LiquidEase)) +
                slideInHorizontally(tween(DesignTokens.MotionBranded.screen, easing = LiquidEase)) { tabDistance * travelDirection }
            val exit = fadeOut(tween(DesignTokens.MotionBranded.state, easing = LiquidEase)) +
                slideOutHorizontally(tween(DesignTokens.MotionBranded.state, easing = LiquidEase)) { -distance * travelDirection }
            return@AnimatedContent (enter togetherWith exit).using(null)
        }
        val offset = distance * travelDirection
        if (kind == LiquidTransition.Page) return@AnimatedContent (
            (fadeIn(tween(DesignTokens.Motion.normal, easing = LiquidEase)) + slideIn(tween(DesignTokens.Motion.player, easing = LiquidEase)) { IntOffset(offset * 2, 0) }) togetherWith
                (fadeOut(tween(DesignTokens.MotionBranded.switch)) + slideOut(tween(DesignTokens.MotionBranded.screen, easing = LiquidEase)) { IntOffset(-offset, 0) })
        ).using(size)
        val enter = fadeIn(tween(225, 45, LiquidEase)) +
            slideIn(tween(340, easing = LiquidEase)) { IntOffset(offset, 0) } +
            scaleIn(tween(340, easing = LiquidEase), initialScale = .985f)
        val exit = fadeOut(tween(150)) + slideOut(tween(210, easing = LiquidEase)) { IntOffset(-offset / 2, 0) }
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
    onBack: () -> Unit,
): Transition<T> {
    val reduced = LocalReduceMotion.current
    val transition = rememberTransition(state, label)
    val latestCommitted by rememberUpdatedState(committed)
    val scope = rememberCoroutineScope()
    var settle by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(committed, reduced) {
        settle?.cancel()
        if (reduced) state.snapTo(committed) else state.animateTo(committed)
    }
    PredictiveBackHandler(enabled && committed != previous) { events ->
        settle?.cancel()
        var preview = false
        try {
            events.collect { event ->
                if (!reduced && latestCommitted == committed) {
                    if (!preview && state.currentState != committed) state.snapTo(committed)
                    preview = true
                    state.seekTo(event.progress.coerceIn(0f, 1f), previous)
                }
            }
            if (latestCommitted == committed) onBack()
        } catch (cancelled: CancellationException) {
            if (preview) settle = scope.launch {
                if (latestCommitted == committed) state.cancelPreview(committed, previous, DesignTokens.MotionBranded.switch) {
                    latestCommitted == committed
                }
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
        enter = expandVertically(tween(DesignTokens.Motion.player, easing = LiquidEase), expandFrom = Alignment.Top) +
            fadeIn(tween(DesignTokens.Motion.normal, delayMillis = 35, easing = LiquidEase)) +
            slideInVertically(tween(DesignTokens.Motion.player, easing = LiquidEase)) { -it / 5 },
        exit = shrinkVertically(tween(DesignTokens.MotionBranded.screen, easing = LiquidEase), shrinkTowards = Alignment.Top) +
            fadeOut(tween(DesignTokens.Motion.fast)),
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
    val animated = LocalUiStyle.current == UiStyle.Branded && !LocalReduceMotion.current
    var exitAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val state = remember(animated) { MutableTransitionState(!animated && expanded) }
    state.targetState = expanded && exitAction == null
    LaunchedEffect(exitAction, animated) {
        val action = exitAction ?: return@LaunchedEffect
        if (animated) snapshotFlow { state.isIdle && !state.currentState }.first { it }
        action()
        exitAction = null
    }
    fun close(action: () -> Unit) {
        if (!animated) action()
        else if (exitAction == null) exitAction = action
    }
    if (expanded || animated && (!state.isIdle || state.currentState)) {
        val properties = PopupProperties(focusable = expanded && exitAction == null)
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
                        LocalWindowClosing provides (!expanded || exitAction != null),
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
internal fun Modifier.liquidEntrance(origin: TransformOrigin = TransformOrigin.Center): Modifier {
    if (LocalReduceMotion.current) return this
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entrance.animateTo(1f, tween(320, easing = LiquidEase)) }
    return graphicsLayer {
        val progress = entrance.value
        alpha = progress
        scaleX = .92f + .08f * progress
        scaleY = scaleX
        translationY = 18.dp.toPx() * (1f - progress)
        transformOrigin = origin
    }
}

@Composable
internal fun animatedProgress(value: Float): State<Float> = animateFloatAsState(
    value.coerceIn(0f, 1f),
    if (LocalReduceMotion.current) snap() else tween(420, easing = LinearEasing), label = "progress")

@Composable
internal fun TransportGlyph(
    pause: Boolean, buffering: Boolean, tint: Color, size: Dp, ring: Dp,
    playIcon: ImageVector = AppIcons.Play, pauseIcon: ImageVector = AppIcons.Pause,
) {
    val reduced = LocalReduceMotion.current
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
            AnimatedVisibility(buffering, enter = if (reduced) EnterTransition.None else fadeIn(tween(160)),
                exit = if (reduced) ExitTransition.None else fadeOut(tween(130))) {
                CircularProgressIndicator(Modifier.size(ring), color = tint, strokeWidth = 1.5.dp)
            }
        }
        AnimatedContent(pause, label = "play-pause", transitionSpec = {
            if (reduced) EnterTransition.None togetherWith ExitTransition.None
            else (fadeIn(tween(170, 35)) + scaleIn(tween(235, easing = LiquidEase), initialScale = .6f)) togetherWith
                    (fadeOut(tween(110)) + scaleOut(tween(150), targetScale = .7f))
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
) {
    val reduced = LocalReduceMotion.current
    val pulse = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(selected) }
    var previousTrackKey by remember { mutableStateOf(trackKey) }
    val tint by animateColorAsState(
        if (selected) selectedTint else unselectedTint,
        if (reduced) snap() else tween(220, easing = LiquidEase), label = "favorite-tint")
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
            pulse.animateTo(1f, if (gentle) tween(180, easing = LiquidEase)
                else spring(dampingRatio = .42f, stiffness = 440f))
        }
    }
    val iconTint = if (enabled) tint else tint.copy(alpha = .38f)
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
            AnimatedIcon(
                if (selected) selectedIcon else unselectedIcon,
                if (selected) "Убрать из избранного" else "В избранное",
                Modifier.size(22.dp).graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
                tint = iconTint,
            )
        }
    } else {
        IconToggleButton(selected, { onToggle() }, modifier.size(48.dp), enabled = enabled) {
            AnimatedIcon(if (selected) selectedIcon else unselectedIcon,
                if (selected) "Убрать из избранного" else "В избранное",
                Modifier.size(23.dp).graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
                tint = iconTint)
        }
    }
}

/** Smooth regular playback samples. Seeks, track changes and pause update immediately. */
@Composable
internal fun rememberAnimatedPosition(trackId: String, position: Long, playing: Boolean): State<Float> {
    val value = remember(trackId) { Animatable(position.toFloat()) }
    LaunchedEffect(value, position, playing) {
        val delta = position - value.value
        if (playing && delta in 0f..800f) value.animateTo(position.toFloat(), tween(240, easing = LinearEasing))
        else value.snapTo(position.toFloat())
    }
    return value.asState()
}
