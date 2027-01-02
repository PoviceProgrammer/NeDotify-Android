package ru.nedotify.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.ui.style.BrandedMotion

internal fun isDownloadActionBlocked(
    availability: TrackAvailability?,
    offline: Boolean,
): Boolean = offline ||
    availability == TrackAvailability.UNAVAILABLE ||
    availability == TrackAvailability.OFFLINE_UNAVAILABLE ||
    availability == TrackAvailability.EXTERNAL_ONLY

internal data class TrackActions(
    val favorite: Boolean = false,
    val onFavorite: (() -> Unit)? = null,
    val onAddToPlaylist: (() -> Unit)? = null,
    val onDislike: (() -> Unit)? = null,
    val onArtist: (() -> Unit)? = null,
    val onDownload: (() -> Unit)? = null,
    val onShare: (() -> Unit)? = null,
    val availability: TrackAvailability? = null,
    val onRecheckAvailability: (() -> Unit)? = null,
)

@Composable
internal fun TrackActionSheet(
    visibility: MutableTransitionState<Boolean>,
    now: NowPlaying,
    actions: TrackActions,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onClosePlayer: () -> Unit,
    onQueue: (() -> Unit)? = null,
    onOpenYouTube: (() -> Unit)? = null,
    onRetryLyrics: (() -> Unit)? = null,
    lyricsLoading: Boolean = false,
    onPlayerSettings: (() -> Unit)? = null,
) {
    val reduced = LocalReduceMotion.current
    val offline = LocalOffline.current
    val colors = MaterialTheme.colorScheme
    val surface = colors.background
    val hasTrack = now.id.isNotBlank()
    val context = LocalContext.current
    var timerOpen by remember { mutableStateOf(false) }
    val dismiss = { visibility.targetState = false }
    AnimatedVisibility(visibility, Modifier.fillMaxSize(), enter = EnterTransition.None, exit = ExitTransition.None) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.matchParentSize()
                    .animateEnterExit(
                        enter = if (reduced) EnterTransition.None else fadeIn(BrandedMotion.dialog(false)),
                        exit = if (reduced) ExitTransition.None else fadeOut(BrandedMotion.menu(false)),
                    )
                    .background(Color.Black.copy(alpha = .62f))
                    .clickable(interactionSource = null, indication = null, onClick = dismiss)
                    .semantics { contentDescription = "Закрыть меню" },
            )
            LazyColumn(
                Modifier.widthIn(max = 540.dp).fillMaxWidth().height(maxHeight / 2)
                    .animateEnterExit(
                        enter = if (reduced) EnterTransition.None else slideInVertically(BrandedMotion.runner()) { it },
                        exit = if (reduced) ExitTransition.None else slideOutVertically(BrandedMotion.dialog(false)) { it },
                    )
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(surface)
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                    .testTag("track-action-sheet")
                    .semantics { paneTitle = "Действия с треком" },
            ) {
                item("artwork") {
                    Box(Modifier.fillMaxWidth().heightIn(min = minOf(132.dp, maxHeight / 4)),
                        contentAlignment = Alignment.BottomStart) {
                        if (now.artwork.isNotBlank()) Cover(now.artwork, Modifier.matchParentSize())
                        Box(Modifier.matchParentSize().background(
                            Brush.verticalGradient(0f to surface.copy(alpha = .16f), .45f to surface.copy(alpha = .7f), 1f to surface),
                        ))
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(now.title.ifBlank { "Трек не выбран" }, style = MaterialTheme.typography.titleLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (now.artist.isNotBlank()) Text(now.artist, style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                val enabled = visibility.targetState
                fun afterDismiss(action: () -> Unit): () -> Unit = {
                    if (visibility.targetState) {
                        dismiss()
                        action()
                    }
                }
                if (actions.onFavorite != null || actions.onAddToPlaylist != null || actions.onShare != null) {
                    stickyHeader("quick-actions") {
                        Row(Modifier.fillMaxWidth().background(surface).padding(horizontal = 16.dp, vertical = 6.dp)
                            .background(colors.onSurface.copy(alpha = .08f), CircleShape)) {
                            TrackSheetAction(
                                if (actions.favorite) "Убрать из избранного" else "В избранное",
                                if (actions.favorite) AppIcons.FavoriteFilled else AppIcons.Favorite,
                                afterDismiss { actions.onFavorite?.invoke() }, Modifier.weight(1f),
                                enabled && actions.onFavorite != null, iconOnly = true,
                            )
                            TrackSheetAction("Добавить в плейлист", AppIcons.Plus,
                                afterDismiss { actions.onAddToPlaylist?.invoke() }, Modifier.weight(1f),
                                enabled && actions.onAddToPlaylist != null, iconOnly = true)
                            TrackSheetAction("Поделиться треком", AppIcons.Share,
                                afterDismiss { actions.onShare?.invoke() }, Modifier.weight(1f),
                                enabled && actions.onShare != null, iconOnly = true)
                        }
                    }
                }
                item("actions") {
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        actions.onDislike?.let {
                            TrackSheetAction("Не интересно", LiquidIcons.Dislike, afterDismiss(it), enabled = enabled)
                        }
                        actions.onArtist?.let {
                            TrackSheetAction("Перейти к артисту", AppIcons.Person, afterDismiss(it), enabled = enabled, detail = now.artist)
                        }
                        actions.onDownload?.let {
                            val downloadBlocked = isDownloadActionBlocked(actions.availability, offline)
                            val blockedDetail = when {
                                actions.availability == TrackAvailability.UNAVAILABLE -> "Трек недоступен"
                                actions.availability == TrackAvailability.EXTERNAL_ONLY -> "Только на сайте"
                                actions.availability == TrackAvailability.OFFLINE_UNAVAILABLE || offline -> "Нужен интернет"
                                else -> ""
                            }
                            TrackSheetAction(
                                "Скачать",
                                AppIcons.Download,
                                afterDismiss(it),
                                enabled = enabled && !downloadBlocked,
                                detail = blockedDetail,
                            )
                        }
                        actions.onRecheckAvailability?.let {
                            TrackSheetAction("Проверить доступность", AppIcons.Refresh, afterDismiss(it), enabled = enabled)
                        }
                        TrackSheetAction("Устройства", Icons.Outlined.Tv, afterDismiss {
                            val opened = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                                MediaRouter2.getInstance(context).showSystemOutputSwitcher()
                            if (!opened) {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, "Настройки устройств недоступны", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }, enabled = enabled, showChevron = true)
                        TrackSheetAction("Таймер сна", Icons.Outlined.NightsStay, afterDismiss { timerOpen = true },
                            enabled = enabled, showChevron = true)
                        onOpenYouTube?.let {
                            TrackSheetAction("Открыть в YouTube", AppIcons.ExternalLink, afterDismiss(it), enabled = enabled)
                        }
                        onRetryLyrics?.let {
                            TrackSheetAction("Повторить поиск текста", AppIcons.Refresh, afterDismiss(it),
                                enabled = enabled && hasTrack && !lyricsLoading)
                        }
                        TrackSheetAction("Перемешивание", LiquidIcons.Shuffle, afterDismiss(onShuffle),
                            enabled = enabled && hasTrack, selected = now.shuffle)
                        val repeatLabel = when (now.repeat) {
                            1 -> "Повтор одного трека"
                            2 -> "Повтор всей очереди"
                            else -> "Повтор выключен"
                        }
                        TrackSheetAction(repeatLabel, LiquidIcons.Repeat, afterDismiss(onRepeat),
                            enabled = enabled && hasTrack, selected = now.repeat != 0)
                        onPlayerSettings?.let {
                            TrackSheetAction("Настройки плеера", LiquidIcons.ProfileAppearance, afterDismiss(it), enabled = enabled, showChevron = true)
                        }
                        TrackSheetAction("Свернуть плеер", LiquidIcons.Close, afterDismiss(onClosePlayer), enabled = enabled)
                    }
                }
            }
        }
    }
    if (timerOpen) TrackSheetTimer(hasTrack) { timerOpen = false }
}

@Composable
private fun TrackSheetTimer(hasTrack: Boolean, onClose: () -> Unit) {
    NeDotifyDialog(onDismiss = onClose) {
        WindowPanel(Modifier.widthIn(max = 512.dp).fillMaxWidth()) {
            val exit = LocalWindowExit.current
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Таймер сна", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TrackSheetAction("Закрыть", AppIcons.Close, { if (exit == null) onClose() else exit(onClose) },
                    enabled = true, iconOnly = true)
            }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                AudioSleepTimer(hasTrack)
            }
        }
    }
}

@Composable
private fun TrackSheetAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    selected: Boolean = false,
    iconOnly: Boolean = false,
    detail: String = "",
    showChevron: Boolean = false,
) {
    val reduced = LocalReduceMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 1f else 0f, BrandedMotion.press(reduced), label = "track-action-press")
    val colors = MaterialTheme.colorScheme
    val targetTint = when {
        !enabled -> colors.onSurface.copy(alpha = .38f)
        selected -> colors.primary
        else -> colors.onSurface
    }
    val tint by animateColorAsState(targetTint, BrandedMotion.state(reduced), label = "track-action-tint")
    Row(
        modifier.then(if (iconOnly) Modifier else Modifier.fillMaxWidth()).heightIn(min = 48.dp)
            .clip(if (iconOnly) CircleShape else RoundedCornerShape(12.dp))
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer {
                if (!reduced) {
                    scaleX = 1f - .025f * press.value
                    scaleY = scaleX
                }
            }
            .background(colors.onSurface.copy(alpha = BrandedMotion.PressTintAlpha * press.value))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (iconOnly) Arrangement.Center else Arrangement.spacedBy(12.dp),
    ) {
        AnimatedIcon(icon, if (iconOnly) label else null, Modifier.size(21.dp), tint = tint)
        if (!iconOnly) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = tint)
            if (detail.isNotBlank()) Text(detail, Modifier.weight(.65f, fill = false),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showChevron) AnimatedIcon(AppIcons.Chevron, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
    }
}
