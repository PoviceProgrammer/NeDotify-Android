package ru.nedotify.app.ui.style.controls

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ru.nedotify.app.ui.AnimatedIcon
import ru.nedotify.app.ui.TransferCaption
import ru.nedotify.app.ui.TransferPhase
import ru.nedotify.app.ui.AppIcons
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.style.BrandedMotion

/** Moves the single notification surface to the frontmost NeDotify dialog. */
internal class TopNotificationLayer(val queue: SnackbarHostState) {
    val dialogs = mutableStateListOf<Any>()
}

internal val LocalTopNotifications = staticCompositionLocalOf<TopNotificationLayer?> { null }
internal val LocalTransferNotice = compositionLocalOf<TransferCaption?> { null }

/** Keep the timeout attached to the queue while the visual host moves between windows. */
@Composable
internal fun TopNotificationTimeout(queue: SnackbarHostState) {
    val data = queue.currentSnackbarData
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(data, accessibility) {
        val visuals = data?.visuals ?: return@LaunchedEffect
        if (visuals.duration == SnackbarDuration.Indefinite) return@LaunchedEffect
        val minimum = if (visuals.duration == SnackbarDuration.Long) 10_000L else 4_000L
        delay(accessibility?.calculateRecommendedTimeoutMillis(
            minimum, containsIcons = true, containsText = true, containsControls = true,
        ) ?: minimum)
        data.dismiss()
    }
}

private data class Notice(val text: String, val data: SnackbarData?, val transferPhase: TransferPhase? = null)

@Composable
internal fun TopNotificationHost(modifier: Modifier = Modifier) {
    val queue = LocalTopNotifications.current?.queue ?: return
    val data = queue.currentSnackbarData
    val transfer = LocalTransferNotice.current
    val notice = if (data != null) Notice(data.visuals.message, data) else transfer?.let { Notice(it.text, null, it.phase) }
    val reduced = LocalReduceMotion.current
    val origin = TransformOrigin(.5f, 0f)
    AnimatedContent(
        notice,
        modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.TopCenter,
        contentKey = { item -> item?.let { it.data ?: it.transferPhase } },
        transitionSpec = {
            val enter = if (reduced) EnterTransition.None else
                fadeIn(BrandedMotion.state(false)) + slideInVertically(BrandedMotion.screen(false)) { -it / 2 } +
                    scaleIn(BrandedMotion.screen(false), initialScale = .76f, transformOrigin = origin)
            val exit = if (reduced) ExitTransition.None else
                fadeOut(BrandedMotion.menu(false)) + slideOutVertically(BrandedMotion.state(false)) { -it / 2 } +
                    scaleOut(BrandedMotion.state(false), targetScale = .82f, transformOrigin = origin)
            (enter togetherWith exit).using(SizeTransform(clip = false) { _, _ ->
                if (reduced) snap() else BrandedMotion.screen(false)
            })
        },
        label = "top-notification",
    ) { item -> if (item != null) NotificationDrop(item, enabled = item == notice) }
}

@Composable
private fun NotificationDrop(notice: Notice, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val edge = with(LocalDensity.current) { 14.dp.toPx() }
    val shape = remember(edge) {
        GenericShape { size, _ ->
            val width = size.width
            val height = size.height
            val shoulder = minOf(width * .12f, edge)
            val curve = minOf(width / 2f, shoulder * 1.65f)
            val round = minOf(height / 2f, edge)
            moveTo(0f, 0f)
            lineTo(width, 0f)
            cubicTo(width - shoulder, 0f, width - shoulder, round, width - shoulder, round * 1.5f)
            lineTo(width - shoulder, height - round)
            quadraticTo(width - shoulder, height, width - curve, height)
            lineTo(curve, height)
            quadraticTo(shoulder, height, shoulder, height - round)
            lineTo(shoulder, round * 1.5f)
            cubicTo(shoulder, round, shoulder, 0f, 0f, 0f)
            close()
        }
    }
    Row(
        Modifier.widthIn(max = 440.dp).clip(shape)
            .background(colors.surfaceContainerHigh)
            .testTag("top-notification")
            .semantics { if (enabled && notice.data != null) liveRegion = LiveRegionMode.Polite }
            .padding(start = 26.dp, end = 22.dp, top = 4.dp, bottom = 4.dp)
            .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (notice.data == null) {
            AnimatedIcon(AppIcons.Library, null, Modifier.size(18.dp), tint = colors.primary)
        } else {
            Box(Modifier.size(6.dp).background(colors.primary, CircleShape))
        }
        Text(notice.text, Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        notice.data?.let { data ->
            data.visuals.actionLabel?.let { label ->
                Text(label, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = data::performAction)
                    .padding(vertical = 12.dp), style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = data::dismiss),
                contentAlignment = Alignment.Center) {
                AnimatedIcon(AppIcons.Close, "Закрыть уведомление", Modifier.size(17.dp), tint = colors.onSurfaceVariant)
            }
        }
    }
}
