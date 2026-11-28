package ru.nedotify.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.tokens.DesignTokens

internal val LiquidEase = CubicBezierEasing(.2f, 0f, 0f, 1f)
internal val LiquidPlacement = spring<IntOffset>(dampingRatio = .88f, stiffness = 370f)
internal val LiquidItemIn = tween<Float>(220, easing = LiquidEase)
internal val LiquidItemOut = tween<Float>(130)

internal class PlayerSharedMotion(val layout: SharedTransitionScope, val visibility: AnimatedVisibilityScope)
internal val LocalPlayerSharedMotion = compositionLocalOf<PlayerSharedMotion?> { null }

@Composable
internal fun Modifier.sharedPlayerArtwork(trackId: String): Modifier {
    val motion = LocalPlayerSharedMotion.current ?: return this
    if (trackId.isBlank()) return this
    return with(motion.layout) {
        this@sharedPlayerArtwork.sharedElement(rememberSharedContentState("player-artwork:$trackId"), motion.visibility,
            boundsTransform = { _, _ -> tween(450, easing = LiquidEase) })
    }
}

@Composable
internal fun Modifier.sharedPlayerTitle(trackId: String): Modifier {
    val motion = LocalPlayerSharedMotion.current ?: return this
    if (trackId.isBlank()) return this
    return with(motion.layout) {
        this@sharedPlayerTitle.sharedBounds(rememberSharedContentState("player-title:$trackId"), motion.visibility,
            boundsTransform = { _, _ -> tween(450, easing = LiquidEase) })
    }
}

@Composable
internal fun LazyItemScope.LiquidListItem(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut)) { content() }
}

/** Small asymmetric moves keep the outgoing view from competing with its replacement. */
@Composable
internal fun <T> LiquidSwap(
    state: T,
    modifier: Modifier = Modifier,
    label: String,
    direction: (T, T) -> Int = { _, _ -> 1 },
    contentKey: (T) -> Any? = { it },
    content: @Composable (T) -> Unit,
) {
    val distance = with(LocalDensity.current) { 24.dp.roundToPx() }
    val reduced = LocalReduceMotion.current
    AnimatedContent(state, modifier.clipToBounds(), label = label, contentKey = contentKey, transitionSpec = {
        if (reduced) return@AnimatedContent (fadeIn(snap()) togetherWith fadeOut(snap())).using(null)
        val offset = distance * direction(initialState, targetState)
        val enter = fadeIn(tween(225, 45, LiquidEase)) +
            slideIn(tween(340, easing = LiquidEase)) { IntOffset(offset, 0) } +
            scaleIn(tween(340, easing = LiquidEase), initialScale = .985f)
        val exit = fadeOut(tween(150)) + slideOut(tween(210, easing = LiquidEase)) { IntOffset(-offset / 2, 0) }
        (enter togetherWith exit).using(null)
    }) { item ->
        val accessibility = if (contentKey(item) == contentKey(state)) Modifier else Modifier.semantics { hideFromAccessibility() }
        Box(accessibility) { content(item) }
    }
}

@Composable
internal fun LiquidReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (LocalReduceMotion.current) {
        if (visible) Column(modifier, content = content)
        return
    }
    AnimatedVisibility(visible, modifier,
        enter = expandVertically(tween(310, easing = LiquidEase), expandFrom = Alignment.Top) +
            fadeIn(tween(220, 35, LiquidEase)) + slideInVertically(tween(280, easing = LiquidEase)) { -it / 5 },
        exit = shrinkVertically(tween(245, easing = LiquidEase), shrinkTowards = Alignment.Top) + fadeOut(tween(110)),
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
) {
    NeDotifyDialog(onDismissRequest) {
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
                dismissButton?.invoke()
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
    // The Branded voice scales the sheet out of its anchor corner; Classic keeps the instant popup.
    // The popup stays composed through the exit animation, then reports back to the caller.
    val animated = LocalUiStyle.current == UiStyle.Branded && !LocalReduceMotion.current
    var leaving by remember { mutableStateOf(false) }
    fun close() {
        if (!animated) { onDismissRequest(); return }
        if (leaving) return
        leaving = true
    }
    LaunchedEffect(leaving) {
        if (leaving) {
            kotlinx.coroutines.delay(DesignTokens.MotionBranded.menu.toLong() + 30)
            onDismissRequest()
        }
    }
    if (expanded) Popup(WindowMenuPosition, { close() }, PopupProperties(focusable = true)) {
        WindowTheme {
            val state = remember { MutableTransitionState(!animated).apply { targetState = true } }
            if (leaving) state.targetState = false
            AnimatedVisibility(visibleState = state,
                enter = fadeIn(tween(DesignTokens.MotionBranded.menu, easing = LiquidEase)) +
                    scaleIn(tween(DesignTokens.MotionBranded.menu, easing = LiquidEase), initialScale = .96f,
                        transformOrigin = TransformOrigin(.85f, .05f)),
                exit = fadeOut(tween(DesignTokens.MotionBranded.menu, easing = LiquidEase)) +
                    scaleOut(tween(DesignTokens.MotionBranded.menu, easing = LiquidEase), targetScale = .96f,
                        transformOrigin = TransformOrigin(.85f, .05f))) {
                WindowPanel(Modifier.width(280.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp), content = content)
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
) {
    val palette = MaterialTheme.colorScheme
    val tint = when {
        !enabled -> palette.onSurface.copy(alpha = .38f)
        destructive -> palette.error
        selected -> palette.primary
        else -> palette.onSurface
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
        .background(if (selected) palette.surfaceContainer else Color.Transparent)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { if (selected) this.selected = true }
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        icon?.let { AnimatedIcon(it, null, Modifier.size(20.dp), tint = tint) }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = tint)
        if (selected) AnimatedIcon(AppIcons.Check, null, Modifier.size(18.dp), tint = tint)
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
    value.coerceIn(0f, 1f), tween(420, easing = LinearEasing), label = "progress")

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
) {
    val reduced = LocalReduceMotion.current
    val pulse = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(selected) }
    val tint by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else unselectedTint,
        if (reduced) snap() else tween(220, easing = LiquidEase), label = "favorite-tint")
    LaunchedEffect(selected, reduced) {
        if (reduced) {
            previous = selected
            pulse.snapTo(1f)
        } else if (previous != selected) {
            previous = selected
            pulse.snapTo(if (selected) .82f else 1.12f)
            pulse.animateTo(1f, spring(dampingRatio = .42f, stiffness = 440f))
        }
    }
    IconToggleButton(selected, { onToggle() }, modifier.size(48.dp), enabled = enabled) {
        AnimatedIcon(if (selected) selectedIcon else unselectedIcon,
            if (selected) "Убрать из избранного" else "В избранное",
            Modifier.size(23.dp).graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
            tint = if (enabled) tint else tint.copy(alpha = .38f))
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
