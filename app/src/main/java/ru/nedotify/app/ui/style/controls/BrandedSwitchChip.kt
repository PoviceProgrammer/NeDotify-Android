package ru.nedotify.app.ui.style.controls

import ru.nedotify.app.ui.AnimatedIcon

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.AppIcons
import ru.nedotify.app.ui.LocalAnimatedPalette
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.tokens.DesignTokens
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.brandedPressTint
import ru.nedotify.app.ui.style.rememberBrandedIndication

/**
 * 52x32 pill with a 24dp runner; the toggle target is widened to 48dp vertically so the row
 * stays dense. The pill is a functional capsule (same allowance as the progress bar), the
 * rest of the kit keeps DesignTokens.Radius. Colours come straight from the app palette.
 */
@Composable
internal fun BrandedSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = MaterialTheme.colorScheme
    val animated = LocalAnimatedPalette.current
    val reduced = LocalReduceMotion.current
    val checkedProgress = animateFloatAsState(
        if (checked) 1f else 0f,
        BrandedMotion.switch(reduced), label = "switch-checked")
    val trackBorder = animateColorAsState(
        if (checked) Color.Transparent else palette.outline,
        BrandedMotion.switch(reduced), label = "switch-border")
    val thumb = animateColorAsState(
        if (checked) palette.onPrimary else palette.onSurfaceVariant,
        BrandedMotion.switch(reduced), label = "switch-thumb")
    val thumbX = animateDpAsState(
        if (checked) 24.dp else 4.dp,
        if (reduced) snap() else BrandedMotion.runner(), label = "switch-thumb-x")

    val toggleModifier = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ).semantics { stateDescription = if (checked) "Включено" else "Выключено" }
    } else {
        Modifier
    }

    Box(
        modifier.heightIn(min = DesignTokens.Layout.touchTarget.dp).then(toggleModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(52.dp, 32.dp)
                .clip(CircleShape)
                .drawBehind {
                    val primary = animated?.primary?.value ?: palette.primary
                    drawRect(lerp(palette.surfaceContainerHighest, primary, checkedProgress.value))
                    val stroke = 1.dp.toPx()
                    val borderColor = trackBorder.value
                    if (borderColor.alpha > 0f) {
                        val half = stroke / 2f
                        drawRoundRect(
                            borderColor,
                            Offset(half, half),
                            Size(size.width - stroke, size.height - stroke),
                            CornerRadius((size.height - stroke) / 2f),
                            style = Stroke(stroke),
                        )
                    }
                }
                .alpha(if (enabled) 1f else .38f),
        ) {
            Box(
                Modifier.offset { IntOffset(thumbX.value.roundToPx(), 4.dp.roundToPx()) }.size(24.dp)
                    .drawBehind { drawCircle(thumb.value) }
            )
        }
    }
}

/**
 * Matte chip; selected state is a primary wash over the surface with primary ink, never a
 * solid container. Selected chips settle one notch larger, so the choice has a body - the
 * target stays 48dp with the visual drawn inset, as on buttons.
 */
@Composable
internal fun BrandedChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val palette = MaterialTheme.colorScheme
    val animated = LocalAnimatedPalette.current
    val reduced = LocalReduceMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash = animateColorAsState(
        if (pressed) brandedPressTint() else Color.Transparent,
        BrandedMotion.press(reduced), label = "chip-wash")
    val selectedProgress = animateFloatAsState(
        if (selected) 1f else 0f,
        BrandedMotion.switch(reduced), label = "chip-selected")
    val contentColor = animateColorAsState(
        if (selected) palette.primary else palette.onSurfaceVariant,
        BrandedMotion.switch(reduced), label = "chip-fg")
    val visual = DesignTokens.Radius.small.dp

    Box(
        modifier
            .heightIn(min = DesignTokens.Layout.touchTarget.dp)
            .clickable(interaction, rememberBrandedIndication(), enabled = enabled, role = Role.Checkbox, onClick = onClick)
            .semantics { this.selected = selected }
            .drawBehind {
                val h = minOf(40.dp.toPx(), size.height)
                val top = (size.height - h) / 2
                val r = visual.toPx()
                val primary = animated?.primary?.value ?: palette.primary
                val surface = animated?.surface?.value ?: palette.surface
                val selectedBg = primary.copy(alpha = .18f).compositeOver(surface)
                val background = lerp(palette.surfaceContainerLow, selectedBg, selectedProgress.value)
                drawRoundRect(background, Offset(0f, top), Size(size.width, h), CornerRadius(r))
                drawRoundRect(wash.value, Offset(0f, top), Size(size.width, h), CornerRadius(r))
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.alpha(if (enabled) 1f else .38f).padding(horizontal = DesignTokens.Spacing.md.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp),
        ) {
            AnimatedContentColor(contentColor) {
                // The check mark is information (what is picked), not decoration.
                val icon = leadingIcon ?: if (selected) AppIcons.Check else null
                icon?.let { AnimatedIcon(it, null, Modifier.size(16.dp)) }
                label()
                trailingIcon?.let { AnimatedIcon(it, null, Modifier.size(16.dp)) }
            }
        }
    }
}

@Composable
private fun AnimatedContentColor(color: State<Color>, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides color.value, content = content)
}
