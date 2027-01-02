package ru.nedotify.app.ui.style.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.tokens.DesignTokens
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle

/**
 * The one control that must survive a Classic<->Branded switch mid-typing: text, selection and
 * focus are hosted here and both renderers read the same state. The outer `value` stays the
 * single source of truth - any divergence re-hosts it with the cursor at the end (clamps,
 * clears, input filters). Focus never changes the field's height; only border and label
 * colours animate, at MotionBranded.state.
 */
@Composable
internal fun BrandedField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val style = LocalUiStyle.current
    val classic = style != UiStyle.Branded
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(value)) }
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    // Composition-time sync (same pattern the stock field uses internally): any divergence
    // re-hosts the outer value with the cursor at the end, atomically with the recomposition -
    // user typing never races a stale closure, and parents that ignore the change revert cleanly.
    if (field.text != value) {
        field = TextFieldValue(value, TextRange(value.length))
    }
    // Re-focus after a style switch so typing never dies; the first style read must not grab focus.
    val initialStyle = remember { style }
    LaunchedEffect(style) {
        if (style != initialStyle && focused) focusRequester.requestFocus()
    }

    fun host(fieldValue: TextFieldValue) {
        field = fieldValue
        onValueChange(fieldValue.text)
    }

    Column(modifier.focusRequester(focusRequester).onFocusChanged { focused = it.hasFocus }) {
        if (classic) {
            // Classic branch forwards the same parameters 1:1 to the stock Material field.
            OutlinedTextField(
                value = field,
                onValueChange = ::host,
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                label = label,
                placeholder = placeholder,
                leadingIcon = leadingIcon,
                trailingIcon = trailingIcon,
                supportingText = supportingText,
                isError = isError,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                minLines = minLines,
                maxLines = maxLines,
            )
        } else {
            BrandedFieldBody(
                field, ::host, focused, enabled, label, placeholder, supportingText,
                isError, leadingIcon, trailingIcon, singleLine, keyboardOptions, keyboardActions,
                visualTransformation, minLines, maxLines,
            )
        }
    }
}

/** Authored render: matte low container, label above in label style, 1dp outline that wakes on focus. */
@Composable
private fun BrandedFieldBody(
    field: TextFieldValue,
    onFieldChange: (TextFieldValue) -> Unit,
    focused: Boolean,
    enabled: Boolean,
    label: (@Composable () -> Unit)?,
    placeholder: (@Composable () -> Unit)?,
    supportingText: (@Composable () -> Unit)?,
    isError: Boolean,
    leadingIcon: (@Composable () -> Unit)?,
    trailingIcon: (@Composable () -> Unit)?,
    singleLine: Boolean,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    visualTransformation: VisualTransformation,
    minLines: Int,
    maxLines: Int,
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val shape = RoundedCornerShape(DesignTokens.Radius.small.dp)
    val borderColor by animateColorAsState(
        when {
            isError -> palette.error
            focused && enabled -> palette.primary
            else -> palette.outline
        },
        BrandedMotion.state(reduced), label = "field-border")
    val labelColor by animateColorAsState(
        when {
            isError -> palette.error
            focused && enabled -> palette.primary
            else -> palette.onSurfaceVariant
        },
        BrandedMotion.state(reduced), label = "field-label")

    Column(Modifier.fillMaxWidth()) {
        label?.let {
            Box(Modifier.padding(bottom = DesignTokens.Spacing.xs.dp)) {
                CompositionLocalProvider(LocalContentColor provides labelColor) {
                    ProvideTextStyle(MaterialTheme.typography.labelMedium, it)
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = DesignTokens.Layout.touchTarget.dp)
                .clip(shape).background(palette.surfaceContainerLow).border(1.dp, borderColor, shape)
                .alpha(if (enabled) 1f else .38f),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = DesignTokens.Spacing.lg.dp),
                verticalAlignment = Alignment.CenterVertically) {
                leadingIcon?.let { icon -> Box(Modifier.padding(end = DesignTokens.Spacing.sm.dp)) { icon() } }
                Box(Modifier.weight(1f)) {
                    BasicTextField(
                        value = field,
                        onValueChange = onFieldChange,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.onSurface),
                        keyboardOptions = keyboardOptions,
                        keyboardActions = keyboardActions,
                        singleLine = singleLine,
                        minLines = minLines,
                        maxLines = maxLines,
                        visualTransformation = visualTransformation,
                        cursorBrush = SolidColor(palette.primary),
                        decorationBox = { inner ->
                            Box {
                                if (field.text.isEmpty() && placeholder != null) {
                                    CompositionLocalProvider(LocalContentColor provides palette.onSurfaceVariant) {
                                        ProvideTextStyle(MaterialTheme.typography.bodyLarge, placeholder)
                                    }
                                }
                                inner()
                            }
                        },
                    )
                }
                trailingIcon?.let { icon -> Box(Modifier.padding(start = DesignTokens.Spacing.sm.dp)) { icon() } }
            }
        }
        supportingText?.let {
            Box(Modifier.padding(top = DesignTokens.Spacing.xs.dp)) {
                CompositionLocalProvider(
                    LocalContentColor provides if (isError) palette.error else palette.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodySmall, it)
                }
            }
        }
    }
}
