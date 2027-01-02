package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.launch
import ru.nedotify.app.data.ArtistTasteFrequency
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.DislikedTrackRow
import ru.nedotify.app.data.ResolvedArtistAvatar
import ru.nedotify.app.data.YourSoundArtist
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.ProfileViewModel
import ru.nedotify.app.ui.state.YourSoundUiState
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.LocalTopNotifications

private val SoundBg = Color(0xFF0D0D0D)
private val SoundCard = Color(0xFF171719)
private val SoundCardBorder = Color(0xFF262629)
private val SoundControl = Color(0xFF232326)
private val SoundHeaderButton = Color(0xFF1C1C1E)
private val SoundHeaderButtonBorder = Color(0xFF2A2A2D)
private val SoundDivider = Color(0xFF2E2E32)
private val SoundTrackBg = Color(0xFF2C2C2E)
private val SoundTextPrimary = Color(0xFFFFFFFF)
private val SoundTextSecondary = Color(0xFF8E8E93)
private val SoundTextMuted = Color(0xFFD1D1D6)

private val YourSoundColors = darkColorScheme(
    background = SoundBg,
    surface = SoundCard,
    surfaceContainer = SoundCard,
    surfaceContainerHigh = SoundControl,
    surfaceContainerHighest = Color(0xFF2C2C2E),
    onBackground = SoundTextPrimary,
    onSurface = SoundTextPrimary,
    onSurfaceVariant = SoundTextSecondary,
    primary = SoundTextPrimary,
    onPrimary = SoundBg,
    outline = SoundDivider,
    outlineVariant = SoundCardBorder,
)

@Composable
internal fun YourSoundScreen(
    model: ProfileViewModel,
    playback: PlaybackConnection,
    onBack: () -> Unit,
    onOpenArtist: (CatalogKey) -> Unit,
) {
    val state by model.yourSound.collectAsStateWithLifecycle()
    val avatars by model.artistAvatars.collectAsStateWithLifecycle()
    val disliked by model.dislikedTracks.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val notifications = LocalTopNotifications.current

    YourSoundContent(
        state = state,
        avatars = avatars,
        dislikedTracks = disliked,
        onBack = onBack,
        onRefresh = model::refreshYourSound,
        onResetPreferences = model::resetTastePreferences,
        onFrequencyChange = model::setArtistFrequency,
        onOpenShade = { artist ->
            scope.launch {
                val key = model.resolveArtistDestination(artist)
                if (key != null) {
                    onOpenArtist(key)
                } else {
                    val tracks = model.artistTracksForFallbackPlayback(artist.artistKey)
                    val first = tracks.firstOrNull()
                    if (first != null) {
                        playback.play(first, tracks)
                    } else {
                        notifications?.queue?.showSnackbar(
                            message = "Страница исполнителя пока недоступна",
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            }
        },
        onRemoveDisliked = { row ->
            model.removeDislikedTrack(row.recordingId)
            scope.launch {
                val queue = notifications?.queue ?: return@launch
                queue.currentSnackbarData?.dismiss()
                val result = queue.showSnackbar(
                    message = "Убрано из «Не нравится»",
                    actionLabel = "Отменить",
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    model.restoreDislikedTrack(row.recordingId)
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YourSoundContent(
    state: YourSoundUiState,
    avatars: Map<String, ResolvedArtistAvatar>,
    dislikedTracks: List<DislikedTrackRow>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onResetPreferences: () -> Unit,
    onFrequencyChange: (String, ArtistTasteFrequency) -> Unit,
    onOpenShade: (YourSoundArtist) -> Unit,
    onRemoveDisliked: (DislikedTrackRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    var howItWorksOpen by rememberSaveable { mutableStateOf(false) }
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var confirmResetOpen by rememberSaveable { mutableStateOf(false) }
    val bottomPadding = chromeBottomPadding()
    val statusTop = maxOf(
        chromeTopPadding(),
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
    )

    MaterialTheme(colorScheme = YourSoundColors, typography = MaterialTheme.typography) {
        Box(modifier.fillMaxSize().background(SoundBg).testTag("your-sound-screen")) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = statusTop + 10.dp,
                    bottom = bottomPadding + 28.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "header") {
                    YourSoundHeader(
                        onBack = onBack,
                        onMenu = { menuOpen = true },
                    )
                }

                when {
                    state.loading -> item(key = "loading") {
                        Box(liquidItemMotion()) {
                            SoundSurfaceCard {
                                Column(
                                    Modifier.fillMaxWidth().padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        "Собираем музыкальный профиль…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = SoundTextMuted,
                                    )
                                    BrandedLinearProgress(null, Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }

                    state.error != null -> item(key = "error") {
                        Box(liquidItemMotion()) {
                            SoundSurfaceCard {
                                Column(
                                    Modifier.fillMaxWidth().padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        state.error,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = SoundTextPrimary,
                                    )
                                    PillOutlineButton(
                                        text = "Повторить",
                                        icon = null,
                                        onClick = onRefresh,
                                    )
                                }
                            }
                        }
                    }

                    state.profile.isEmpty -> item(key = "empty") {
                        Box(liquidItemMotion()) {
                            SoundSurfaceCard {
                                Column(
                                    Modifier.fillMaxWidth().padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "Профиль пока формируется",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = SoundTextPrimary,
                                    )
                                    Text(
                                        "Послушайте несколько треков, добавьте любимые в избранное или сохраните в плейлисты — здесь появятся ваши топ-артисты и оттенки вкуса.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = SoundTextSecondary,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    PillOutlineButton(
                                        text = "Как это считается?",
                                        icon = LiquidIcons.ProfileInfo,
                                        onClick = { howItWorksOpen = true },
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        item(key = "top-artists") {
                            Box(liquidItemMotion()) {
                                TopArtistsCard(
                                    artists = state.profile.topArtists.take(3),
                                    avatars = avatars,
                                    onHowItWorks = { howItWorksOpen = true },
                                )
                            }
                        }

                        item(key = "shades-heading") {
                            Column(liquidItemMotion()) {
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        "Оттенки вкуса",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = SoundTextPrimary,
                                        modifier = Modifier.semantics { heading() },
                                    )
                                    Text(
                                        "Насколько это близко к твоему вкусу",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = SoundTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 10.dp),
                                    )
                                }
                            }
                        }

                        items(state.profile.shades, key = { "shade:${it.artistKey}" }) { shade ->
                            Box(liquidItemMotion()) {
                                TasteShadeCard(
                                    artist = shade,
                                    onOpen = { onOpenShade(shade) },
                                    onFrequencyChange = { freq -> onFrequencyChange(shade.artistKey, freq) },
                                )
                            }
                        }
                    }
                }

                item(key = "disliked-heading") {
                    Column(liquidItemMotion()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Не нравится",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = SoundTextPrimary,
                            modifier = Modifier.padding(horizontal = 2.dp).semantics { heading() },
                        )
                    }
                }

                if (dislikedTracks.isEmpty()) {
                    item(key = "disliked-empty") {
                        Box(liquidItemMotion()) {
                            SoundSurfaceCard(radius = 18.dp) {
                                Text(
                                    "Здесь появятся треки, которым вы поставили дизлайк",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = SoundTextSecondary,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                                )
                            }
                        }
                    }
                } else {
                    items(dislikedTracks, key = { "disliked:${it.recordingId}" }) { row ->
                        Box(liquidItemMotion()) {
                            DislikedTrackCard(
                                track = row,
                                onRemove = { onRemoveDisliked(row) },
                            )
                        }
                    }
                }
            }
        }

        if (howItWorksOpen) {
            HowItWorksBottomSheet(onDismiss = { howItWorksOpen = false })
        }

        if (menuOpen) {
            LiquidAlertDialog(
                onDismissRequest = { menuOpen = false },
                title = { LiquidMenuHeader("Твой звук", "Твой музыкальный профиль", icon = LiquidIcons.Soundwave) },
                text = {
                    Column {
                        LiquidMenuAction("Обновить данные", {
                            menuOpen = false
                            onRefresh()
                        }, closeOnClick = true)
                        LiquidMenuAction("Сбросить настройки вкуса", {
                            menuOpen = false
                            confirmResetOpen = true
                        }, closeOnClick = true)
                    }
                },
                confirmButton = {
                    WindowAction({ menuOpen = false }, closeOnClick = true) { Text("Закрыть") }
                },
            )
        }

        if (confirmResetOpen) {
            LiquidAlertDialog(
                onDismissRequest = { confirmResetOpen = false },
                title = { Text("Сбросить настройки вкуса?") },
                text = {
                    Text("Все выбранные режимы частоты («Чаще», «Реже», «Нет») для оттенков вкуса вернутся к значению «Средне».")
                },
                confirmButton = {
                    WindowAction({
                        confirmResetOpen = false
                        onResetPreferences()
                    }, destructive = true, closeOnClick = true) { Text("Сбросить") }
                },
                dismissButton = {
                    WindowAction({ confirmResetOpen = false }) { Text("Отмена") }
                },
            )
        }
    }
}

@Composable
private fun YourSoundHeader(
    onBack: () -> Unit,
    onMenu: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HeaderCircleButton(
            icon = LiquidIcons.Back,
            contentDescription = "Назад",
            onClick = onBack,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                "Твой звук",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 23.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = SoundTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "Твой музыкальный профиль",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = SoundTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HeaderCircleButton(
            icon = LiquidIcons.More,
            contentDescription = "Дополнительные действия",
            onClick = onMenu,
        )
    }
}

@Composable
private fun HeaderCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(SoundHeaderButton)
            .border(1.dp, SoundHeaderButtonBorder, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedIcon(icon, null, Modifier.size(20.dp), tint = SoundTextPrimary)
    }
}

@Composable
private fun SoundSurfaceCard(
    modifier: Modifier = Modifier,
    radius: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SoundCard)
            .border(1.dp, SoundCardBorder, shape),
        content = content,
    )
}

@Composable
private fun TopArtistsCard(
    artists: List<YourSoundArtist>,
    avatars: Map<String, ResolvedArtistAvatar>,
    onHowItWorks: () -> Unit,
) {
    SoundSurfaceCard(modifier = Modifier.testTag("your-sound-top-artists")) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            artists.forEach { artist ->
                TopArtistRow(
                    artist = artist,
                    avatarUrl = avatars[artist.artistKey]?.avatarUrl.orEmpty(),
                )
            }
            Spacer(Modifier.height(2.dp))
            PillOutlineButton(
                text = "Как это считается?",
                icon = LiquidIcons.ProfileInfo,
                onClick = onHowItWorks,
            )
        }
    }
}

@Composable
private fun TopArtistRow(
    artist: YourSoundArtist,
    avatarUrl: String,
) {
    val reduced = LocalReduceMotion.current
    val targetFraction = (artist.sharePercent / 100f).coerceIn(0.04f, 1f)
    val animatedFraction = animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = if (reduced) snap() else tween(420, easing = LiquidEase),
        label = "top-artist-bar",
    )

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ArtistAvatarThumb(
            avatarUrl = avatarUrl,
            fallbackTrackCovers = artist.trackCovers,
            size = 46.dp,
            radius = 12.dp,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                artist.name,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = SoundTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(SoundTrackBg)
                    .drawBehind {
                        val w = size.width * animatedFraction.value
                        if (w > 0f) {
                            drawRoundRect(
                                color = SoundTextPrimary,
                                size = Size(w, size.height),
                                cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                            )
                        }
                    },
            )
        }
        Text(
            "${artist.sharePercent}%",
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = SoundTextMuted,
        )
    }
}

/**
 * Displays the artist's real avatar resolved from Artist Search.
 * If the avatar URL is empty or fails to load, falls back seamlessly to the
 * most-played track cover (or mini-collage of track covers), and finally to
 * a clean dark placeholder.
 */
@Composable
private fun ArtistAvatarThumb(
    avatarUrl: String,
    fallbackTrackCovers: List<String>,
    size: Dp,
    radius: Dp,
) {
    val shape = RoundedCornerShape(radius)
    var avatarFailed by remember(avatarUrl) { mutableStateOf(false) }
    val showAvatar = avatarUrl.isNotBlank() && !avatarFailed

    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(SoundControl),
        contentAlignment = Alignment.Center,
    ) {
        if (showAvatar) {
            SoundArtworkImage(
                url = avatarUrl,
                modifier = Modifier.fillMaxSize(),
                onError = { avatarFailed = true },
            )
        } else if (fallbackTrackCovers.size >= 2) {
            TasteShadeArtwork(covers = fallbackTrackCovers, size = size, radius = radius)
        } else if (fallbackTrackCovers.size == 1) {
            var trackCoverFailed by remember(fallbackTrackCovers.first()) { mutableStateOf(false) }
            if (!trackCoverFailed) {
                SoundArtworkImage(
                    url = fallbackTrackCovers.first(),
                    modifier = Modifier.fillMaxSize(),
                    onError = { trackCoverFailed = true },
                )
            } else {
                AnimatedIcon(LiquidIcons.Person, null, Modifier.size(22.dp), tint = SoundTextSecondary)
            }
        } else {
            AnimatedIcon(LiquidIcons.Person, null, Modifier.size(22.dp), tint = SoundTextSecondary)
        }
    }
}

@Composable
private fun PillOutlineButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(CircleShape)
            .background(Color(0xFF131315))
            .border(1.dp, SoundTrackBg, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            AnimatedIcon(icon, null, Modifier.size(18.dp), tint = SoundTextPrimary)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = SoundTextPrimary,
        )
    }
}

@Composable
private fun TasteShadeCard(
    artist: YourSoundArtist,
    onOpen: () -> Unit,
    onFrequencyChange: (ArtistTasteFrequency) -> Unit,
) {
    SoundSurfaceCard(modifier = Modifier.testTag("your-sound-shade-${artist.artistKey}")) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                TasteShadeArtwork(
                    covers = artist.trackCovers,
                    size = 72.dp,
                    radius = 12.dp,
                )
                Spacer(Modifier.width(14.dp))
                Box(
                    Modifier
                        .padding(top = 4.dp)
                        .width(1.dp)
                        .height(64.dp)
                        .background(SoundDivider),
                )
                Spacer(Modifier.width(14.dp))
                Column(
                    Modifier.weight(1f).padding(top = 1.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "${artist.sharePercent}%",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 26.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = SoundTextPrimary,
                    )
                    Text(
                        artist.name,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = Color(0xFFE5E5EA),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "в оттенке ${artist.shadePercent}%",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = SoundTextSecondary,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SoundControl)
                        .clickable(role = Role.Button, onClick = onOpen)
                        .semantics { contentDescription = "Открыть исполнителя ${artist.name}" },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(YourSoundIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = SoundTextMuted)
                }
            }

            FrequencyPillBar(
                selected = artist.frequency,
                onSelect = onFrequencyChange,
            )
        }
    }
}

/**
 * Adaptive square cover or 2x2 track-cover collage matching the reference:
 * - 0 covers: music placeholder tile
 * - 1 cover: full square cover
 * - 2 covers: side-by-side 2-cover split
 * - 3 covers: 2x2 grid with 3 covers + dark playlist-icon tile
 * - 4+ covers: full 2x2 grid
 */
@Composable
private fun TasteShadeArtwork(
    covers: List<String>,
    size: Dp,
    radius: Dp,
) {
    val shape = RoundedCornerShape(radius)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(SoundControl),
        contentAlignment = Alignment.Center,
    ) {
        when (covers.size) {
            0 -> AnimatedIcon(LiquidIcons.Music, null, Modifier.size(size * 0.36f), tint = SoundTextSecondary)
            1 -> CoverTile(covers[0], Modifier.fillMaxSize())
            2 -> Row(Modifier.fillMaxSize()) {
                CoverTile(covers[0], Modifier.weight(1f).fillMaxHeight())
                CoverTile(covers[1], Modifier.weight(1f).fillMaxHeight())
            }
            3 -> Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    CoverTile(covers[0], Modifier.weight(1f).fillMaxHeight())
                    CoverTile(covers[1], Modifier.weight(1f).fillMaxHeight())
                }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Box(
                        Modifier.weight(1f).fillMaxHeight().background(Color(0xFF28282B)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedIcon(LiquidIcons.PlaylistPlay, null, Modifier.size(16.dp), tint = SoundTextMuted)
                    }
                    CoverTile(covers[2], Modifier.weight(1f).fillMaxHeight())
                }
            }
            else -> Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    CoverTile(covers[0], Modifier.weight(1f).fillMaxHeight())
                    CoverTile(covers[1], Modifier.weight(1f).fillMaxHeight())
                }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    CoverTile(covers[2], Modifier.weight(1f).fillMaxHeight())
                    CoverTile(covers[3], Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
private fun CoverTile(url: String, modifier: Modifier) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier.background(Color(0xFF252528)), contentAlignment = Alignment.Center) {
        if (!failed && url.isNotBlank()) {
            SoundArtworkImage(url = url, modifier = Modifier.fillMaxSize(), onError = { failed = true })
        } else {
            AnimatedIcon(LiquidIcons.Music, null, Modifier.size(16.dp), tint = SoundTextSecondary)
        }
    }
}

@Composable
private fun FrequencyPillBar(
    selected: ArtistTasteFrequency,
    onSelect: (ArtistTasteFrequency) -> Unit,
) {
    val options = remember {
        listOf(
            Triple(ArtistTasteFrequency.MORE, "Чаще", LiquidIcons.Favorite),
            Triple(ArtistTasteFrequency.MEDIUM, "Средне", YourSoundIcons.MediumBars),
            Triple(ArtistTasteFrequency.LESS, "Реже", YourSoundIcons.MinusCircle),
            Triple(ArtistTasteFrequency.NEVER, "Нет", LiquidIcons.Close),
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (freq, label, icon) ->
            val isActive = selected == freq
            val reduced = LocalReduceMotion.current
            val containerColor by animateColorAsState(
                targetValue = if (isActive) SoundTextPrimary else SoundControl,
                animationSpec = BrandedMotion.switch(reduced),
                label = "freq-bg",
            )
            val contentColor by animateColorAsState(
                targetValue = if (isActive) SoundBg else SoundTextMuted,
                animationSpec = BrandedMotion.switch(reduced),
                label = "freq-fg",
            )
            Row(
                Modifier
                    .weight(if (freq == ArtistTasteFrequency.MEDIUM) 1.15f else 1f)
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(containerColor)
                    .clickable(role = Role.RadioButton) { onSelect(freq) }
                    .semantics { this.selected = isActive }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                AnimatedIcon(icon, null, Modifier.size(13.dp), tint = contentColor)
                Spacer(Modifier.width(4.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DislikedTrackCard(
    track: DislikedTrackRow,
    onRemove: () -> Unit,
) {
    SoundSurfaceCard(radius = 18.dp, modifier = Modifier.testTag("your-sound-disliked-${track.recordingId}")) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(SoundControl),
                contentAlignment = Alignment.Center,
            ) {
                CoverTile(track.coverUrl, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (track.downloaded) {
                        AnimatedIcon(
                            LiquidIcons.Download,
                            "Сохранено в кэш",
                            Modifier.size(14.dp),
                            tint = SoundTextSecondary,
                        )
                    }
                    Text(
                        track.title,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = SoundTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    track.artist.ifBlank { "Неизвестный исполнитель" },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = SoundTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(SoundControl)
                    .clickable(role = Role.Button, onClick = onRemove)
                    .semantics { contentDescription = "Убрать «${track.title}» из «Не нравится»" },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(YourSoundIcons.BrokenHeartFilled, null, Modifier.size(18.dp), tint = SoundTextPrimary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HowItWorksBottomSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SoundCard,
        contentColor = SoundTextPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = SoundDivider) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Как считается «Твой звук»",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = SoundTextPrimary,
            )
            Text(
                "Музыкальный профиль строится локально на основе вашей реальной истории прослушиваний и библиотеки в Soneth:",
                style = MaterialTheme.typography.bodyMedium,
                color = SoundTextSecondary,
            )
            FormulaBullet("Осмысленные прослушивания", "Учитываются треки, которые вы слушали не менее половины длительности или 30 секунд. Свежие прослушивания имеют больший вес.")
            FormulaBullet("Дослушивания и повторы", "Полные дослушивания до конца и повторные запуски вручную усиливают долю исполнителя.")
            FormulaBullet("Лайки и плейлисты", "Треки в «Избранном» и сохранённые в ваших плейлистах формируют устойчивую основу вкуса.")
            FormulaBullet("Исключение пропусков", "Ранние пропуски в первые секунды и треки из «Не нравится» исключаются из расчёта.")
            FormulaBullet("Оттенки вкуса", "Значение «в оттенке» отражает общую близость исполнителя и связанных с ним артистов из ваших сессий и плейлистов. Переключатели частоты напрямую влияют на рекомендации и «Мою волну».")
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(CircleShape)
                    .background(SoundTextPrimary)
                    .clickable(role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Понятно",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = SoundBg,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun FormulaBullet(title: String, detail: String) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 7.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(SoundTextPrimary),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = SoundTextPrimary,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = SoundTextSecondary,
            )
        }
    }
}

@Composable
private fun SoundArtworkImage(
    url: String,
    modifier: Modifier = Modifier,
    onError: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val model = rememberArtworkModel(url, LocalOffline.current)
    val reduced = LocalReduceMotion.current
    val request = remember(model, context, reduced) {
        model?.let {
            ImageRequest.Builder(context)
                .data(it)
                .crossfade(if (reduced) 0 else BrandedMotion.CoverCrossfade)
                .size(384, 384)
                .build()
        }
    }
    if (request != null) {
        AsyncImage(
            model = request,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop,
            onError = { onError() },
        )
    } else {
        LaunchedEffect(url) { onError() }
    }
}

private object YourSoundIcons {
    val ArrowUpRight: ImageVector by lazy {
        ImageVector.Builder("YourSoundArrowUpRight", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("M7 17L17 7M9 7h8v8").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val MediumBars: ImageVector by lazy {
        ImageVector.Builder("YourSoundMediumBars", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("M5 10v4M9.5 6v12M14.5 9v6M19 11v2").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val MinusCircle: ImageVector by lazy {
        ImageVector.Builder("YourSoundMinusCircle", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18ZM8 12h8").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    /** Filled heart split into two halves with a crisp jagged crack, matching the reference. */
    val BrokenHeartFilled: ImageVector by lazy {
        ImageVector.Builder("YourSoundBrokenHeartFilled", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString(
                    "M11.1 5.9C9.8 4.2 7.5 3.6 5.5 4.5 3.4 5.5 2.4 7.9 2.9 10.3 3.7 14.3 8.1 17.8 11.2 20.1L10.3 15.8 12.2 12.6 9.6 9.8Z",
                ).toNodes(),
                fill = SolidColor(Color.Black),
            )
            addPath(
                PathParser().parsePathString(
                    "M12.9 5.9C14.2 4.2 16.5 3.6 18.5 4.5 20.6 5.5 21.6 7.9 21.1 10.3 20.3 14.3 15.9 17.8 12.8 20.1L12.1 16.5 14.4 12.8 11.5 9.7Z",
                ).toNodes(),
                fill = SolidColor(Color.Black),
            )
        }.build()
    }
}
