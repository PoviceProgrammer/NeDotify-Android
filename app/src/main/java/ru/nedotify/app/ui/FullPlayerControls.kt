package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.PlayerPlayButtonShape
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.rememberBrandedIndication

@Composable
internal fun FullPlayerTransport(
    now: NowPlaying,
    onShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onRepeat: () -> Unit,
    compact: Boolean = false,
    playButtonShape: PlayerPlayButtonShape = PlayerPlayButtonShape.CLEAN,
) {
    val hasTrack = now.id.isNotBlank()
    val toggleSize = if (compact) 52.dp else 64.dp

    BoxWithConstraints(Modifier.fillMaxWidth().testTag("liquid-full-transport")) {
        val sideWidth = ((maxWidth - toggleSize) / 4).coerceIn(0.dp, 48.dp)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerActionIcon(
                "Перемешивание", LiquidIcons.Shuffle, onShuffle, selected = now.shuffle, enabled = hasTrack,
                width = sideWidth,
            )
            PlayerActionIcon(
                "Предыдущий трек", LiquidIcons.SkipDouble, onPrevious, enabled = hasTrack,
                width = sideWidth, iconSize = 32.dp, iconModifier = Modifier.scale(-1f, 1f),
            )
            PlayerPlayToggle(
                playing = now.playing,
                buffering = now.buffering,
                playWhenReady = now.playWhenReady,
                hasTrack = hasTrack,
                shape = playButtonShape,
                onClick = onToggle,
                size = toggleSize,
                compact = compact,
                modifier = Modifier.testTag("liquid-full-toggle"),
            )
            PlayerActionIcon(
                "Следующий трек", LiquidIcons.SkipDouble, onNext, enabled = now.canSkipNext,
                width = sideWidth, iconSize = 32.dp,
            )
            PlayerActionIcon(
                "Режим повтора",
                if (now.repeat == 1) Icons.Rounded.RepeatOne else LiquidIcons.Repeat,
                onRepeat,
                enabled = hasTrack,
                active = now.repeat != 0,
                iconState = now.repeat,
                width = sideWidth,
                stateLabel = when (now.repeat) {
                    1 -> "Один трек"
                    2 -> "Вся очередь"
                    else -> "Повтор выключен"
                },
            )
        }
    }
}

/**
 * Central play/pause control shared by the full player and the live settings preview.
 * Owns the shape/color/glyph morph animation so every surface reacts identically to
 * [PlayerPlayButtonShape] changes.
 */
@Composable
internal fun PlayerPlayToggle(
    playing: Boolean,
    buffering: Boolean,
    playWhenReady: Boolean,
    hasTrack: Boolean,
    shape: PlayerPlayButtonShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    compact: Boolean = false,
    interactive: Boolean = true,
    hapticOnClick: Boolean = true,
    shapeTestTag: String = "play-button-shape-${shape.storageKey}",
) {
    val frost = LocalPlayerFrost.current
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val ink = frost?.ink ?: palette.onSurface
    val pauseState = playing || (buffering && playWhenReady)

    val targetCorner = when (shape) {
        PlayerPlayButtonShape.CIRCLE -> size / 2f
        PlayerPlayButtonShape.SQUARE -> if (compact || size < 58.dp) 16.dp else 20.dp
        PlayerPlayButtonShape.CLEAN -> size / 2f
    }
    val targetContainerColor = when (shape) {
        PlayerPlayButtonShape.CLEAN -> Color.Transparent
        PlayerPlayButtonShape.CIRCLE, PlayerPlayButtonShape.SQUARE -> if (hasTrack) {
            frost?.ink ?: palette.primary
        } else {
            ink.copy(alpha = 0.14f)
        }
    }
    val targetGlyphTint = when (shape) {
        PlayerPlayButtonShape.CLEAN -> ink.copy(alpha = if (hasTrack) 1f else .38f)
        PlayerPlayButtonShape.CIRCLE, PlayerPlayButtonShape.SQUARE -> if (!hasTrack) {
            ink.copy(alpha = .38f)
        } else if (frost != null) {
            val preferred = if (targetContainerColor.luminance() > 0.5f) Color(0xFF14151A) else Color(0xFFFFFDF7)
            contrastInk(targetContainerColor, preferred)
        } else {
            palette.onPrimary
        }
    }
    val targetGlyphSize = when (shape) {
        PlayerPlayButtonShape.CLEAN -> if (compact || size < 58.dp) 35.dp else 43.dp
        PlayerPlayButtonShape.CIRCLE, PlayerPlayButtonShape.SQUARE -> if (compact || size < 58.dp) 26.dp else 30.dp
    }

    val morphSpringDp = if (reduced) snap<Dp>() else spring(dampingRatio = 0.72f, stiffness = 360f)
    val morphColorSpec = if (reduced) snap<Color>() else tween(260, easing = LiquidEase)

    val cornerRadius by animateDpAsState(targetCorner, morphSpringDp, label = "play-button-corner")
    val containerColor by animateColorAsState(targetContainerColor, morphColorSpec, label = "play-button-bg")
    val glyphTint by animateColorAsState(targetGlyphTint, morphColorSpec, label = "play-button-tint")
    val glyphSize by animateDpAsState(targetGlyphSize, morphSpringDp, label = "play-button-glyph-size")
    val ringSize by animateDpAsState(
        if (shape == PlayerPlayButtonShape.CLEAN) 48.dp else 38.dp,
        morphSpringDp,
        label = "play-button-ring-size",
    )

    val playInteraction = remember { MutableInteractionSource() }
    val animatedShape = RoundedCornerShape(cornerRadius)
    val clickModifier = if (interactive) {
        Modifier.clickable(
            interactionSource = playInteraction,
            indication = rememberBrandedIndication(),
            enabled = hasTrack,
            role = Role.Button,
            onClick = {
                if (hapticOnClick) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        )
    } else {
        Modifier
    }

    Box(
        modifier
            .size(size)
            .clip(animatedShape)
            .background(containerColor)
            .semantics {
                contentDescription = toggleLabel(playing, buffering, playWhenReady)
                if (buffering) stateDescription = "Буферизация"
            }
            .then(clickModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize().testTag(shapeTestTag))
        MorphingPlayPauseGlyph(
            pause = pauseState,
            buffering = buffering,
            tint = glyphTint,
            size = glyphSize,
            ring = ringSize,
        )
    }
}

/**
 * Geometric Canvas morph between Play triangle (0f) and Pause dual vertical bars (1f),
 * driven by a spring animation with pre-allocated reusable Paths.
 */
@Composable
internal fun MorphingPlayPauseGlyph(
    pause: Boolean,
    buffering: Boolean,
    tint: Color,
    size: Dp,
    ring: Dp,
) {
    val reduced = LocalReduceMotion.current
    val morph = animateFloatAsState(
        targetValue = if (pause) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "play-pause-morph",
    )
    val leftPath = remember { Path() }
    val rightPath = remember { Path() }

    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
            AnimatedVisibility(
                visible = buffering,
                enter = if (reduced) EnterTransition.None else fadeIn(tween(160)),
                exit = if (reduced) ExitTransition.None else fadeOut(tween(130)),
            ) {
                CircularProgressIndicator(Modifier.size(ring), color = tint, strokeWidth = 1.6.dp)
            }
        }
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val t = morph.value.coerceIn(0f, 1f)

            fun lerpF(a: Float, b: Float): Float = a + (b - a) * t

            // Left half of Play triangle morphing into left Pause bar.
            leftPath.rewind()
            leftPath.moveTo(w * lerpF(0.24f, 0.22f), h * lerpF(0.16f, 0.16f))
            leftPath.lineTo(w * lerpF(0.545f, 0.42f), h * lerpF(0.333f, 0.16f))
            leftPath.lineTo(w * lerpF(0.545f, 0.42f), h * lerpF(0.667f, 0.84f))
            leftPath.lineTo(w * lerpF(0.24f, 0.22f), h * lerpF(0.84f, 0.84f))
            leftPath.close()

            // Right half of Play triangle morphing into right Pause bar.
            rightPath.rewind()
            rightPath.moveTo(w * lerpF(0.535f, 0.58f), h * lerpF(0.327f, 0.16f))
            rightPath.lineTo(w * lerpF(0.84f, 0.78f), h * lerpF(0.50f, 0.16f))
            rightPath.lineTo(w * lerpF(0.84f, 0.78f), h * lerpF(0.50f, 0.84f))
            rightPath.lineTo(w * lerpF(0.535f, 0.58f), h * lerpF(0.673f, 0.84f))
            rightPath.close()

            drawPath(leftPath, color = tint)
            drawPath(rightPath, color = tint)
        }
    }
}

@Composable
internal fun PlayerActionIcon(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean? = null,
    active: Boolean = selected == true,
    stateLabel: String? = null,
    iconState: Any? = selected,
    width: Dp = 48.dp,
    height: Dp = 48.dp,
    iconSize: Dp = 23.dp,
    iconModifier: Modifier = Modifier,
) {
    val frost = LocalPlayerFrost.current
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val ink = frost?.ink ?: palette.onSurface
    val targetTint = when {
        !enabled -> ink.copy(alpha = .38f)
        active -> frost?.active ?: palette.primary
        else -> ink
    }
    val tint by animateColorAsState(targetTint, BrandedMotion.state(reduced), label = "player-action-tint")
    val interaction = remember { MutableInteractionSource() }
    val clickAction: () -> Unit = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
    }
    val clickMod = if (selected == null) {
        Modifier.clickable(interaction, rememberBrandedIndication(), enabled, role = Role.Button, onClick = clickAction)
    } else {
        Modifier.toggleable(selected, interaction, rememberBrandedIndication(), enabled, Role.Checkbox) { clickAction() }
    }
    Box(
        Modifier
            .size(width, height)
            .clip(CircleShape)
            .semantics {
                contentDescription = label
                stateLabel?.let { stateDescription = it }
            }
            .then(clickMod),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedIcon(icon, null, iconModifier.size(iconSize), tint, stateKey = iconState, enabled = enabled)
    }
}
