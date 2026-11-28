package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.LocalTopNotifications
import ru.nedotify.app.ui.style.controls.TopNotificationHost
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.LiquidEase
import ru.nedotify.app.ui.tokens.DesignTokens

private val NightWindow = darkColorScheme(
    background = Color(0xFF16181B), surface = Color(0xFF1C1E22),
    surfaceContainer = Color(0xFF24262B), surfaceContainerLow = Color(0xFF202226),
    surfaceContainerHigh = Color(0xFF292B30), surfaceVariant = Color(0xFF2E3036),
    onBackground = Color(0xFFF4F3EF), onSurface = Color(0xFFF4F3EF),
    onSurfaceVariant = Color(0xFFB8BAC2), primary = Color(0xFFBAC9F6),
    onPrimary = Color(0xFF171E30), secondary = Color(0xFFB8BAC2),
    secondaryContainer = Color(0xFF303846), onSecondaryContainer = Color(0xFFEDF1FF),
    outline = Color(0xFF858892), outlineVariant = Color(0xFF393C43),
    error = Color(0xFFFFB4AF), onError = Color(0xFF400A0B),
)

private val DayWindow = lightColorScheme(
    background = Color(0xFFF4F3F0), surface = Color(0xFFFCFBF8),
    surfaceContainer = Color(0xFFF2F1EE), surfaceContainerLow = Color(0xFFF7F6F3),
    surfaceContainerHigh = Color(0xFFECEBE8), surfaceVariant = Color(0xFFE8E7E4),
    onBackground = Color(0xFF212329), onSurface = Color(0xFF212329),
    onSurfaceVariant = Color(0xFF545761), primary = Color(0xFF344C83),
    onPrimary = Color.White, secondary = Color(0xFF545761),
    secondaryContainer = Color(0xFFE4EAF8), onSecondaryContainer = Color(0xFF21335A),
    outline = Color(0xFF6D707B), outlineVariant = Color(0xFFDAD9D6),
    error = Color(0xFF9F3333), onError = Color.White,
)

@Composable
internal fun WindowTheme(
    dark: Boolean = MaterialTheme.colorScheme.background.luminance() < .5f,
    content: @Composable () -> Unit,
) {
    val colors = if (dark) NightWindow else DayWindow
    val shape = RoundedCornerShape(8.dp)
    MaterialTheme(colorScheme = colors, shapes = Shapes(shape, shape, shape,
        RoundedCornerShape(12.dp), RoundedCornerShape(16.dp))) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

@Composable
internal fun NeDotifyDialog(onDismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    // The Branded voice enters with a calm 0.97->1 panel scale; Classic keeps the instant dialog.
    // Dismissal is deferred behind the exit animation, so Back and scrim taps are always seen through.
    val animated = LocalUiStyle.current == UiStyle.Branded && !LocalReduceMotion.current
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val duration = DesignTokens.MotionBranded.dialog
    val notifications = LocalTopNotifications.current
    val notificationWindow = remember { Any() }
    DisposableEffect(notifications, notificationWindow) {
        notifications?.dialogs?.add(notificationWindow)
        onDispose { notifications?.dialogs?.remove(notificationWindow) }
    }
    fun close() {
        if (!animated) { onDismiss(); return }
        if (leaving) return
        leaving = true
        scope.launch { delay(duration.toLong() + 40); onDismiss() }
    }
    Dialog({ close() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        WindowTheme {
            val state = remember { MutableTransitionState(!animated).apply { targetState = true } }
            if (leaving) state.targetState = false
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.matchParentSize().clickable(
                    interactionSource = null, indication = null, enabled = !leaving, onClick = ::close,
                ).clearAndSetSemantics {})
                AnimatedVisibility(visibleState = state,
                    enter = fadeIn(tween(duration, easing = LiquidEase)) + scaleIn(tween(duration, easing = LiquidEase), initialScale = .97f),
                    exit = fadeOut(tween(duration, easing = LiquidEase)) + scaleOut(tween(duration, easing = LiquidEase), targetScale = .97f)) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp),
                        contentAlignment = Alignment.Center, content = content)
                }
                if (notifications?.dialogs?.lastOrNull() === notificationWindow) {
                    TopNotificationHost(Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }
}

@Composable
internal fun WindowPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }, content = content)
}

@Composable
internal fun WindowTitle(content: @Composable () -> Unit) {
    ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(
        fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
    ), content = content)
}

internal val LocalPrimaryWindowAction = compositionLocalOf { false }

@Composable
internal fun WindowAction(
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = LocalPrimaryWindowAction.current,
    destructive: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    val foreground = when {
        !enabled -> colors.onSurfaceVariant
        destructive && primary -> colors.onError
        primary -> colors.onPrimary
        else -> colors.onSurface
    }
    val background = when {
        !enabled && primary -> colors.surfaceContainer
        destructive && primary -> colors.error
        primary -> colors.primary
        else -> Color.Transparent
    }
    Box(Modifier.heightIn(min = 48.dp).clip(shape).background(background)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides foreground) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), content)
        }
    }
}
