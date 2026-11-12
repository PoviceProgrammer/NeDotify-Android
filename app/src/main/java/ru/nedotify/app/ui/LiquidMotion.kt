package ru.nedotify.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

@Composable
internal fun LiquidAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(24.dp)
    AlertDialog(onDismissRequest, confirmButton,
        modifier = Modifier.then(liquidEntrance(TransformOrigin(.5f, .62f)))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        shape = shape, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        dismissButton = dismissButton, title = title, text = text)
}

@Composable
internal fun LiquidMenu(expanded:Boolean,onDismissRequest:()->Unit,content:@Composable ColumnScope.()->Unit) {
    DropdownMenu(
        expanded, onDismissRequest, modifier = Modifier.width(284.dp),
        shape = RoundedCornerShape(18.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp, shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(horizontal = 7.dp), content = content)
    }
}

@Composable
internal fun LiquidMenuHeader(title: String, subtitle: String = "", artwork: String? = null, icon: ImageVector? = null) {
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        shape = RoundedCornerShape(13.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.padding(10.dp).heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (artwork != null) Cover(artwork, Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)))
            else if (icon != null) Icon(icon, null, Modifier.size(25.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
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
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = tint) },
        onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)),
        leadingIcon = icon?.let { glyph -> { Icon(glyph, null, Modifier.size(20.dp), tint = tint) } },
        trailingIcon = if (selected) ({ Icon(LiquidIcons.Check, "Выбрано", Modifier.size(18.dp), tint = tint) }) else null,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
internal fun LiquidMenuDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
}

@Composable
internal fun liquidEntrance(origin: TransformOrigin = TransformOrigin.Center): Modifier {
    if (LocalReduceMotion.current) return Modifier
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entrance.animateTo(1f, tween(320, easing = LiquidEase)) }
    return Modifier.graphicsLayer {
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
internal fun TransportGlyph(pause: Boolean, buffering: Boolean, tint: Color, size: Dp, ring: Dp) {
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
            AnimatedVisibility(buffering, enter = fadeIn(tween(160)), exit = fadeOut(tween(130))) {
                CircularProgressIndicator(Modifier.size(ring), color = tint, strokeWidth = 1.5.dp)
            }
        }
        AnimatedContent(pause, label = "play-pause", transitionSpec = {
            (fadeIn(tween(170, 35)) + scaleIn(tween(235, easing = LiquidEase), initialScale = .6f)) togetherWith
                (fadeOut(tween(110)) + scaleOut(tween(150), targetScale = .7f))
        }) { paused ->
            Icon(if (paused) LiquidIcons.Pause else LiquidIcons.Play, null, Modifier.size(size), tint = tint)
        }
    }
}

@Composable
internal fun FavoriteButton(selected: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val reduced = LocalReduceMotion.current
    val pulse = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(selected) }
    val tint by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
    IconToggleButton(selected, { onToggle() }, modifier.size(48.dp)) {
        Icon(if (selected) Icons.Filled.Favorite else LiquidIcons.Favorite,
            if (selected) "Убрать из избранного" else "В избранное",
            Modifier.size(23.dp).graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }, tint = tint)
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
