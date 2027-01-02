package ru.nedotify.app.ui.style

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.LiquidEase
import ru.nedotify.app.ui.LiquidReveal
import ru.nedotify.app.ui.LocalChromeContentVisible
import ru.nedotify.app.ui.LocalPowerSave
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.rememberLifecycleStarted
import ru.nedotify.app.ui.tokens.DesignTokens

/**
 * State-change motion for the Branded voice only: Classic renders the plain conditional so the
 * stock screens stay byte-identical. Safe inside lazy items - the animation reacts to the
 * visible flag, so scrolling a settled row back into view never replays it.
 */
@Composable
internal fun BrandedReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalUiStyle.current != UiStyle.Branded || LocalReduceMotion.current) {
        if (visible) Column(modifier) { content() }
        return
    }
    LiquidReveal(visible, modifier) { content() }
}

/**
 * One-shot entrance for whole blocks (screen-level sections), Branded only. The caller decides
 * whether a block has already entered (a rememberSaveable flag per screen), so scrolling never
 * replays the motion.
 */
@Composable
internal fun Modifier.brandedEntrance(entered: Boolean, origin: TransformOrigin = TransformOrigin.Center): Modifier {
    if (LocalUiStyle.current != UiStyle.Branded || LocalReduceMotion.current || entered) return this
    val entrance = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        entrance.animateTo(1f, tween(DesignTokens.MotionBranded.screen, easing = LiquidEase))
    }
    return graphicsLayer {
        val progress = entrance.value
        alpha = progress
        scaleX = .97f + .03f * progress
        scaleY = scaleX
        translationY = 14.dp.toPx() * (1f - progress)
        transformOrigin = origin
    }
}

/** Soft low-contrast breathing for loading skeletons, Branded only; Classic keeps the static fill. */
@Composable
internal fun Modifier.brandedShimmer(): Modifier {
    if (LocalUiStyle.current != UiStyle.Branded) return this
    val lifecycleStarted = rememberLifecycleStarted()
    val animate = !LocalReduceMotion.current && !LocalPowerSave.current && LocalChromeContentVisible.current && lifecycleStarted
    if (!animate) return this
    val pulse = rememberInfiniteTransition(label = "skeleton-pulse")
    val alpha = pulse.animateFloat(
        initialValue = .55f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(DesignTokens.MotionBranded.palette, easing = LiquidEase), RepeatMode.Reverse),
        label = "skeleton-alpha")
    val overlay = MaterialTheme.colorScheme.onSurface
    return drawWithContent {
        drawContent()
        drawRect(overlay.copy(alpha = .04f * alpha.value))
    }
}
