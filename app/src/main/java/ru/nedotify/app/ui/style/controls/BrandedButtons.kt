package ru.nedotify.app.ui.style.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.LocalAnimatedPalette
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.tokens.DesignTokens
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.brandedPressTint
import ru.nedotify.app.ui.style.rememberBrandedIndication

/**
 * The visual pill is drawn inset inside the 48dp click target, so the whole area is clickable
 * while the drawn control keeps its compact 40dp height. The press wash animates on the control's
 * own background (correctly clipped), the indication handles the scale.
 */
@Composable
private fun BrandedShell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    background: Color?,
    border: Color?,
    foreground: Color,
    backgroundState: State<Color>? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduced = LocalReduceMotion.current
    val wash = animateColorAsState(
        if (pressed) brandedPressTint() else Color.Transparent,
        BrandedMotion.press(reduced), label = "branded-press-wash")
    val visual = DesignTokens.Radius.small.dp
    Box(
        modifier.heightIn(min = DesignTokens.Layout.touchTarget.dp)
            .clickable(interaction, rememberBrandedIndication(), enabled = enabled, role = Role.Button, onClick = onClick)
            .drawBehind {
                val h = minOf(40.dp.toPx(), size.height)
                val top = (size.height - h) / 2
                val r = visual.toPx()
                (backgroundState?.value ?: background)?.let {
                    drawRoundRect(it, Offset(0f, top), Size(size.width, h), CornerRadius(r))
                }
                border?.let {
                    drawRoundRect(it, Offset(0f, top), Size(size.width, h), CornerRadius(r), style = Stroke(1.dp.toPx()))
                }
                drawRoundRect(wash.value, Offset(0f, top), Size(size.width, h), CornerRadius(r))
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.alpha(if (enabled) 1f else .38f).padding(horizontal = DesignTokens.Spacing.lg.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CompositionLocalProvider(LocalContentColor provides foreground) {
                ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)) {
                    content()
                }
            }
        }
    }
}

/** Filled: primary surface, onPrimary ink; destructive borrows the error pair. */
@Composable
internal fun BrandedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val animated = LocalAnimatedPalette.current
    BrandedShell(
        onClick, modifier, enabled,
        background = if (destructive) palette.error else palette.primary,
        border = null,
        foreground = if (destructive) palette.onError else palette.onPrimary,
        backgroundState = if (destructive) null else animated?.primary,
        content = content,
    )
}

/** Outlined: 1dp outline, quiet surface, onSurface ink. */
@Composable
internal fun BrandedOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    BrandedShell(
        onClick, modifier, enabled,
        background = Color.Transparent,
        border = if (destructive) palette.error else palette.outline,
        foreground = if (destructive) palette.error else palette.onSurface,
        content = content,
    )
}

/** Text-only: primary ink on nothing; the wash alone acknowledges the press. */
@Composable
internal fun BrandedTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    BrandedShell(
        onClick, modifier, enabled,
        background = Color.Transparent,
        border = null,
        foreground = if (destructive) palette.error else palette.primary,
        content = content,
    )
}

/** 48dp square target; the icon rests at onSurfaceVariant and wakes to onSurface while pressed. */
@Composable
internal fun BrandedIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    content: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var everPressed by remember { mutableStateOf(false) }
    if (pressed && !everPressed) everPressed = true
    val restingTint = if (!enabled) palette.onSurfaceVariant.copy(alpha = .38f) else palette.onSurfaceVariant
    val wash: State<Color>?
    val tint: State<Color>?
    if (everPressed) {
        val reduced = LocalReduceMotion.current
        wash = animateColorAsState(
            if (pressed) brandedPressTint() else Color.Transparent,
            BrandedMotion.press(reduced), label = "branded-icon-wash")
        tint = animateColorAsState(
            when {
                !enabled -> palette.onSurfaceVariant.copy(alpha = .38f)
                pressed -> palette.onSurface
                else -> palette.onSurfaceVariant
            },
            BrandedMotion.press(reduced), label = "branded-icon-tint")
    } else {
        wash = null
        tint = null
    }
    val visual = DesignTokens.Radius.small.dp
    Box(
        modifier.size(DesignTokens.Layout.touchTarget.dp)
            .semantics { contentDescription?.let { this.contentDescription = it } }
            .clickable(interaction, rememberBrandedIndication(), enabled = enabled, role = Role.Button, onClick = onClick)
            .then(
                if (wash != null) {
                    Modifier.drawBehind {
                        val c = wash.value
                        if (c.alpha > 0f) drawRoundRect(c, cornerRadius = CornerRadius(visual.toPx()))
                    }
                } else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (tint != null) AnimatedContentColor(tint, content)
        else CompositionLocalProvider(LocalContentColor provides restingTint, content = content)
    }
}

@Composable
private fun AnimatedContentColor(color: State<Color>, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides color.value, content = content)
}
