package ru.nedotify.app.ui.style

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.style.LocalUiStyle

/**
 * Press feedback without Material ripple: the control shrinks toward its centre while pressed.
 * Scale-only by design - the colour wash belongs to each control's own background, so it stays
 * clipped to the visual shape even when the click target is larger than the visual (40dp
 * visuals on 48dp targets). Reads state during draw; Compose re-invalidates automatically.
 */
internal class BrandedIndication(private val reduced: Boolean) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatingNode =
        BrandedPressNode(interactionSource, reduced)

    // IndicationNodeFactory equality feeds modifier caching, so compare the config.
    override fun equals(other: Any?) = other is BrandedIndication && other.reduced == reduced
    override fun hashCode() = reduced.hashCode()
}

private class BrandedPressNode(
    private val source: InteractionSource,
    private val reduced: Boolean,
) : DelegatingNode(), DrawModifierNode {
    private val progress = Animatable(0f)
    private var observeJob: Job? = null

    override fun onAttach() {
        if (reduced) return
        observeJob = coroutineScope.launch {
            progress.snapTo(0f)
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> animateTo(1f)
                    is PressInteraction.Release, is PressInteraction.Cancel -> animateTo(0f)
                    else -> {}
                }
            }
        }
    }

    override fun onDetach() {
        observeJob?.cancel()
        observeJob = null
    }

    // animateTo cancels the previous run, so press/release interruptions stay smooth.
    private fun animateTo(target: Float) {
        coroutineScope.launch { progress.animateTo(target, BrandedMotion.press<Float>(reduced)) }
    }

    override fun ContentDrawScope.draw() {
        if (reduced) {
            drawContent()
            return
        }
        val p = progress.value
        if (p <= .001f) {
            drawContent()
            return
        }
        scale(1f - (1f - BrandedMotion.PressScale) * p, pivot = center) { this@draw.drawContent() }
    }
}

@Composable
internal fun rememberBrandedIndication(): Indication {
    val reduced = LocalReduceMotion.current
    return remember(reduced) { BrandedIndication(reduced) }
}

/** Installs the Branded press feedback for everything clickable inside. */
@Composable
internal fun BrandedInteraction(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalIndication provides rememberBrandedIndication(), content = content)
}

/**
 * Page-content-only boundary: the press feedback follows the UI style, but the scope stays off
 * the chrome slots (header, mini-player, player overlay) so their ripple feedback never changes.
 */
@Composable
internal fun BrandedPageInteraction(content: @Composable () -> Unit) {
    if (LocalUiStyle.current == UiStyle.Branded) BrandedInteraction(content) else content()
}

/** The quiet wash a control paints over its own background while pressed. */
@Composable
internal fun brandedPressTint(): Color =
    MaterialTheme.colorScheme.onSurface.copy(alpha = BrandedMotion.PressTintAlpha)
