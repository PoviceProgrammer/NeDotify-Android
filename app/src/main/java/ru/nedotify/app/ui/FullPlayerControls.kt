package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
import ru.nedotify.app.ui.style.controls.BrandedSpinner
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
    val paletteOnSurface = palette.onSurface
    val palettePrimary = palette.primary
    val paletteOnPrimary = palette.onPrimary
    val pauseState = playing || (buffering && playWhenReady)

    val targetCorner = when (shape) {
        PlayerPlayButtonShape.CIRCLE -> size / 2f
        PlayerPlayButtonShape.SQUARE -> if (compact || size < 58.dp) 16.dp else 20.dp
        PlayerPlayButtonShape.CLEAN -> size / 2f
    }
    val targetGlyphSize = when (shape) {
        PlayerPlayButtonShape.CLEAN -> if (compact || size < 58.dp) 35.dp else 43.dp
        PlayerPlayButtonShape.CIRCLE, PlayerPlayButtonShape.SQUARE -> if (compact || size < 58.dp) 26.dp else 30.dp
    }

    val morphSpringDp = if (reduced) snap<Dp>() else BrandedMotion.damped()
    val morphFractionSpec = BrandedMotion.screen<Float>(reduced)

    val cornerRadius by animateDpAsState(targetCorner, morphSpringDp, label = "play-button-corner")
    val cleanFraction = animateFloatAsState(
        if (shape == PlayerPlayButtonShape.CLEAN) 1f else 0f,
        morphFractionSpec,
        label = "play-button-clean",
    )
    val enabledFraction = animateFloatAsState(
        if (hasTrack) 1f else 0f,
        morphFractionSpec,
        label = "play-button-enabled",
    )
    val glyphSize by animateDpAsState(targetGlyphSize, morphSpringDp, label = "play-button-glyph-size")
    val ringSize by animateDpAsState(
        if (shape == PlayerPlayButtonShape.CLEAN) 48.dp else 38.dp,
        morphSpringDp,
        label = "play-button-ring-size",
    )

    // Read animated frost colors strictly inside draw phase (zero recomposition on track change).
    val containerColorProvider = remember(frost, paletteOnSurface, palettePrimary, cleanFraction, enabledFraction) {
        {
            val ink = frost?.inkState?.value ?: paletteOnSurface
            val activeBg = frost?.inkState?.value ?: palettePrimary
            val solidBg = lerp(ink.copy(alpha = 0.14f), activeBg, enabledFraction.value.coerceIn(0f, 1f))
            solidBg.copy(alpha = solidBg.alpha * (1f - cleanFraction.value.coerceIn(0f, 1f)))
        }
    }
    val glyphTintProvider = remember(frost, paletteOnSurface, paletteOnPrimary, cleanFraction, enabledFraction) {
        {
            val ink = frost?.inkState?.value ?: paletteOnSurface
            val disabledInk = ink.copy(alpha = .38f)
            val enabledT = enabledFraction.value.coerceIn(0f, 1f)
            val cleanT = cleanFraction.value.coerceIn(0f, 1f)
            val cleanTint = lerp(disabledInk, ink, enabledT)
            val activeFilledTint = if (frost != null) {
                val bg = frost.inkState.value
                val preferred = if (bg.luminance() > 0.5f) Color(0xFF14151A) else Color(0xFFFFFDF7)
                contrastInk(bg, preferred)
            } else {
                paletteOnPrimary
            }
            val filledTint = lerp(disabledInk, activeFilledTint, enabledT)
            lerp(filledTint, cleanTint, cleanT)
        }
    }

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
            .drawBehind { drawRect(containerColorProvider()) }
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
            tintProvider = glyphTintProvider,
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
    MorphingPlayPauseGlyph(
        pause = pause,
        buffering = buffering,
        tintProvider = { tint },
        size = size,
        ring = ring,
    )
}

@Composable
internal fun MorphingPlayPauseGlyph(
    pause: Boolean,
    buffering: Boolean,
    tintProvider: () -> Color,
    size: Dp,
    ring: Dp,
) {
    val reduced = LocalReduceMotion.current
    val morph = animateFloatAsState(
        targetValue = if (pause) 1f else 0f,
        animationSpec = if (reduced) snap() else BrandedMotion.runner(),
        label = "play-pause-morph",
    )
    val leftPath = remember { Path() }
    val rightPath = remember { Path() }

    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
            AnimatedVisibility(
                visible = buffering,
                enter = if (reduced) EnterTransition.None else fadeIn(BrandedMotion.menu(false)),
                exit = if (reduced) ExitTransition.None else fadeOut(BrandedMotion.menu(false)),
            ) {
                BufferingRing(ring = ring, tintProvider = tintProvider)
            }
        }
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val t = morph.value.coerceIn(0f, 1f)
            val tint = tintProvider()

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
private fun BufferingRing(ring: Dp, tintProvider: () -> Color) {
    BrandedSpinner(size = ring, color = tintProvider(), strokeWidth = 1.6.dp)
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
    val activeFraction = animateFloatAsState(
        if (enabled && active) 1f else 0f,
        BrandedMotion.state(reduced),
        label = "player-action-active",
    )
    val enabledAlpha = animateFloatAsState(
        if (enabled) 1f else .38f,
        BrandedMotion.state(reduced),
        label = "player-action-alpha",
    )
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
        FrostActionGlyph(
            icon = icon,
            modifier = iconModifier.size(iconSize),
            frost = frost,
            fallbackInk = palette.onSurface,
            fallbackActive = palette.primary,
            activeFraction = activeFraction,
            enabledAlpha = enabledAlpha,
            iconState = iconState,
            enabled = enabled,
        )
    }
}

@Composable
private fun FrostActionGlyph(
    icon: ImageVector,
    modifier: Modifier,
    frost: PlayerFrostColors?,
    fallbackInk: Color,
    fallbackActive: Color,
    activeFraction: State<Float>,
    enabledAlpha: State<Float>,
    iconState: Any?,
    enabled: Boolean,
) {
    val ink = frost?.inkState?.value ?: fallbackInk
    val activeColor = frost?.activeState?.value ?: fallbackActive
    val tint = lerp(ink, activeColor, activeFraction.value.coerceIn(0f, 1f)).let {
        it.copy(alpha = it.alpha * enabledAlpha.value.coerceIn(0f, 1f))
    }
    AnimatedIcon(icon, null, modifier, tint, stateKey = iconState, enabled = enabled)
}
