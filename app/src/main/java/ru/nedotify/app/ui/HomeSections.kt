package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import ru.nedotify.app.data.HomeCollection
import ru.nedotify.app.data.HomeCollectionKind
import ru.nedotify.app.data.HomeDiscoveryItem
import ru.nedotify.app.data.HomeReleaseItem
import ru.nedotify.app.data.ReleaseType
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.brandedContourColor
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.style.rememberBrandedIndication
import kotlin.math.roundToInt

internal val HomeHeaderExpandedHeight = 58.dp
internal val HomeHeaderCollapsedHeight = 42.dp

internal fun homeHeaderExpandedHeight(fontScale: Float): Dp =
    HomeHeaderExpandedHeight + ((fontScale - 1f).coerceAtLeast(0f) * 35f).dp

internal fun homeHeaderCollapsedHeight(fontScale: Float): Dp =
    HomeHeaderCollapsedHeight + ((fontScale - 1f).coerceAtLeast(0f) * 35f).dp

/**
 * Section 1 backdrop: translucent (~76%) blurred surface behind the pinned "Soneth" wordmark
 * that fades in gently on scroll and feathers smoothly at its bottom edge so content shows
 * through subtly without a hard horizontal cutoff.
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun BrandedHomeHeaderBackdrop(
    collapseFraction: () -> Float,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val density = LocalDensity.current
    val glassStyle = LocalGlassStyle.current
    val expandedPx = with(density) { homeHeaderExpandedHeight(density.fontScale).toPx() }
    val collapsedPx = with(density) { homeHeaderCollapsedHeight(density.fontScale).toPx() }
    val softTailPx = with(density) { 16.dp.toPx() }
    val blurRadius = if (glassStyle.tier == "ultra") 22.dp else 16.dp
    val hazeScale = if (glassStyle.tier == "ultra") HazeInputScale.Fixed(0.75f) else HazeInputScale.Fixed(0.45f)
    val fadeMask = remember {
        Brush.verticalGradient(
            0f to Color.Black,
            0.58f to Color.Black,
            0.84f to Color.Black.copy(alpha = 0.45f),
            1f to Color.Transparent,
        )
    }
    val scrimAlpha: () -> Float = {
        val raw = collapseFraction()
        if (reduced) {
            if (raw > 0.05f) 1f else 0f
        } else {
            val t = (raw / 0.35f).coerceIn(0f, 1f)
            t * t * (3f - 2f * t)
        }
    }
    val scrimVisible by remember(collapseFraction, reduced) {
        derivedStateOf { scrimAlpha() > 0.005f }
    }
    val expandedHeight = homeHeaderExpandedHeight(density.fontScale)
    val fixedBackdropHeight = expandedHeight + 16.dp
    val hazeStyle = remember(palette.background, blurRadius) {
        HazeStyle(
            backgroundColor = palette.background,
            tint = HazeTint(palette.background.copy(alpha = 0.76f)),
            blurRadius = blurRadius,
            noiseFactor = 0f,
            fallbackTint = HazeTint(palette.background.copy(alpha = 0.80f)),
        )
    }

    // Keep the blurred backdrop surface at a constant pixel height and slide it upward via
    // graphicsLayer instead of resizing it on every scroll pixel (prevents Skia FBO churn).
    Box(
        modifier
            .fillMaxWidth()
            .height(fixedBackdropHeight)
            .clipToBounds(),
    ) {
        if (scrimVisible) {
            val slideModifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val p = if (reduced) 0f else collapseFraction().coerceIn(0f, 1f)
                    translationY = -(expandedPx - collapsedPx) * p
                    alpha = scrimAlpha()
                }
            if (hazeState != null) {
                Box(
                    slideModifier
                        .hazeEffect(
                            state = hazeState,
                            style = hazeStyle,
                        ) {
                            inputScale = hazeScale
                            mask = fadeMask
                        },
                )
            } else {
                Box(
                    slideModifier
                        .drawWithCache {
                            val scrim = Brush.verticalGradient(
                                0f to palette.background.copy(alpha = 0.80f),
                                0.58f to palette.background.copy(alpha = 0.76f),
                                0.84f to palette.background.copy(alpha = 0.34f),
                                1f to Color.Transparent,
                            )
                            onDrawBehind { drawRect(scrim) }
                        },
                )
            }
        }
    }
}

/**
 * Section 1: Collapsing/shrinking "Soneth" wordmark header. The translucent blurred
 * backdrop is rendered by [BrandedHomeHeaderBackdrop] as a sibling right underneath.
 */
@Composable
internal fun BrandedHomeHeader(
    gutter: Dp,
    collapseFraction: () -> Float,
    modifier: Modifier = Modifier,
    offline: Boolean = false,
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val density = LocalDensity.current
    val expandedHeight = homeHeaderExpandedHeight(density.fontScale)
    val expandedPx = with(density) { expandedHeight.toPx() }
    val collapsedPx = with(density) { homeHeaderCollapsedHeight(density.fontScale).toPx() }

    Box(
        modifier
            .fillMaxWidth()
            .testTag("branded-home-title")
            .layout { measurable, constraints ->
                val maxH = expandedPx.roundToInt().coerceAtLeast(1)
                val placeable = measurable.measure(
                    constraints.copy(minHeight = 0, maxHeight = maxH),
                )
                val p = if (reduced) 0f else collapseFraction().coerceIn(0f, 1f)
                val targetHeight = (expandedPx - (expandedPx - collapsedPx) * p).roundToInt().coerceAtLeast(1)
                layout(placeable.width, targetHeight) {
                    placeable.placeRelative(0, ((targetHeight - placeable.height) / 2f).roundToInt())
                }
            }
            .clipToBounds()
            // Prevent taps on the pinned header from activating cards underneath while preserving scroll.
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = gutter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Soneth",
                color = palette.onBackground,
                style = sonethWordmark(MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)),
                maxLines = 1,
                modifier = Modifier
                    .graphicsLayer {
                        val p = if (reduced) 0f else collapseFraction().coerceIn(0f, 1f)
                        val scale = 1f - 0.18f * p
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .semantics { heading() },
            )
            AnimatedVisibility(
                visible = offline,
                enter = if (reduced) EnterTransition.None else fadeIn(BrandedMotion.dialog(false)) + scaleIn(BrandedMotion.dialog(false), initialScale = 0.88f),
                exit = if (reduced) ExitTransition.None else fadeOut(BrandedMotion.menu(false)) + scaleOut(BrandedMotion.menu(false), targetScale = 0.88f),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.surfaceContainerHigh)
                        .border(1.dp, brandedContourColor(), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                        .testTag("home-offline-badge"),
                ) {
                    Text(
                        "Офлайн",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Section 4: Compact 2x2 (or 1-column on narrow/large-font screens) Quick Access grid
 * replacing the old giant Likes banner and duplicate bottom Flow button.
 */
@Composable
internal fun HomeQuickAccessGrid(
    state: LiquidHomeState,
    actions: LiquidHomeActions,
    columns: Int,
    onShuffleFavorites: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val recentTrack = state.continueTracks.firstOrNull()
    val recentSubtitle = when {
        recentTrack != null && recentTrack.title.isNotBlank() -> recentTrack.title
        state.emptyLibrary -> "Медиатека"
        else -> "История прослушивания"
    }
    val flowSubtitle = if (state.emptyLibrary && state.recommendations.isEmpty()) {
        "Добавьте музыку"
    } else {
        "Поток по вкусу"
    }
    val playlistsSubtitle = playlistCountLabel(state.totalPlaylistCount)

    Column(
        modifier = modifier.fillMaxWidth().testTag("home-quick-access"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HomeSectionHeading("Быстрый доступ")
        if (columns == 1) {
            QuickLikesTile(
                favoritesCount = state.favorites.size,
                hasFavorites = state.favorites.isNotEmpty(),
                onOpen = { actions.openLibrary("favorites") },
                onShuffle = onShuffleFavorites,
                modifier = Modifier.fillMaxWidth(),
            )
            QuickActionTile(
                title = "Недавнее",
                subtitle = recentSubtitle,
                icon = LiquidIcons.Clock,
                artworkUrl = recentTrack?.coverUrl.orEmpty(),
                testTag = "home-quick-recent",
                onClick = {
                    if (recentTrack != null) {
                        actions.playCollection?.invoke(state.continueTracks)
                            ?: actions.play(recentTrack, state.continueTracks)
                    } else actions.openLibrary("all")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            QuickActionTile(
                title = "Мой микс",
                subtitle = flowSubtitle,
                icon = LiquidIcons.Shuffle,
                artworkUrl = "",
                accentTint = true,
                testTag = "home-quick-flow",
                onClick = actions.startFlow,
                modifier = Modifier.fillMaxWidth(),
            )
            QuickActionTile(
                title = "Плейлисты",
                subtitle = playlistsSubtitle,
                icon = LiquidIcons.Queue,
                artworkUrl = state.quickPlaylists.firstOrNull()?.coverUrl.orEmpty(),
                testTag = "home-quick-playlists",
                onClick = { actions.openLibrary("playlists") },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickLikesTile(
                    favoritesCount = state.favorites.size,
                    hasFavorites = state.favorites.isNotEmpty(),
                    onOpen = { actions.openLibrary("favorites") },
                    onShuffle = onShuffleFavorites,
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    title = "Недавнее",
                    subtitle = recentSubtitle,
                    icon = LiquidIcons.Clock,
                    artworkUrl = recentTrack?.coverUrl.orEmpty(),
                    testTag = "home-quick-recent",
                    onClick = {
                        if (recentTrack != null) {
                            actions.playCollection?.invoke(state.continueTracks)
                                ?: actions.play(recentTrack, state.continueTracks)
                        } else actions.openLibrary("all")
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickActionTile(
                    title = "Мой микс",
                    subtitle = flowSubtitle,
                    icon = LiquidIcons.Shuffle,
                    artworkUrl = "",
                    accentTint = true,
                    testTag = "home-quick-flow",
                    onClick = actions.startFlow,
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    title = "Плейлисты",
                    subtitle = playlistsSubtitle,
                    icon = LiquidIcons.Queue,
                    artworkUrl = state.quickPlaylists.firstOrNull()?.coverUrl.orEmpty(),
                    testTag = "home-quick-playlists",
                    onClick = { actions.openLibrary("playlists") },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun QuickLikesTile(
    favoritesCount: Int,
    hasFavorites: Boolean,
    onOpen: () -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val tint = colors.primary.copy(alpha = 0.18f).compositeOver(colors.surface)
    val contour = brandedContourColor()
    Row(
        modifier
            .heightIn(min = 64.dp)
            .brandedSurface(BrandedSurfaceLevel.Matte, 14.dp, contour = true, backgroundColor = tint, borderColor = contour)
            .testTag("home-likes")
            .clickable(
                interactionSource = interaction,
                indication = rememberBrandedIndication(),
                role = Role.Button,
                onClickLabel = "Открыть «Лайки»",
                onClick = onOpen,
            )
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primary.copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedIcon(AppIcons.FavoriteFilled, null, Modifier.size(20.dp), tint = colors.primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = "Лайки",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = contrastInk(tint, colors.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (favoritesCount > 0) trackCountLabel(favoritesCount) else "Нет треков",
                style = MaterialTheme.typography.labelMedium,
                color = contrastInk(tint, colors.onSurfaceVariant),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BrandedIconButton(
            onClick = onShuffle,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape),
            enabled = hasFavorites,
            contentDescription = "Перемешать любимые треки",
        ) {
            AnimatedIcon(LiquidIcons.Shuffle, null, Modifier.size(19.dp))
        }
    }
}

@Composable
private fun QuickActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    artworkUrl: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentTint: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val bg = if (accentTint) {
        colors.secondary.copy(alpha = 0.12f).compositeOver(colors.surface)
    } else {
        colors.surfaceContainerLow
    }
    Row(
        modifier
            .heightIn(min = 64.dp)
            .brandedSurface(BrandedSurfaceLevel.Matte, 14.dp, contour = true, backgroundColor = bg)
            .testTag(testTag)
            .clickable(
                interactionSource = interaction,
                indication = rememberBrandedIndication(),
                role = Role.Button,
                onClickLabel = title,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (artworkUrl.isNotBlank()) {
            Cover(
                url = artworkUrl,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)),
                placeholder = icon,
            )
        } else {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(icon, null, Modifier.size(20.dp), tint = if (accentTint) colors.primary else colors.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Section 5: "Для тебя" — Personalized mixes, favorite-artist mixes, taste & thematic picks
 * with branded rectangular editorial artwork cards (no 2x2 square collages).
 */
@Composable
internal fun HomeForYouHeader(
    title: String,
    loading: Boolean,
    onRefresh: (() -> Unit)?,
    gutter: Dp,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = 14.dp, bottom = 2.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onRefresh != null) {
            val reducedRefresh = LocalReduceMotion.current
            BrandedIconButton(
                onClick = onRefresh,
                enabled = !loading,
                contentDescription = "Обновить «$title»",
            ) {
                AnimatedContent(
                    targetState = loading,
                    label = "for-you-refresh",
                    transitionSpec = {
                        if (reducedRefresh) {
                            (fadeIn(snap()) togetherWith fadeOut(snap())).using(null)
                        } else {
                            (fadeIn(BrandedMotion.state(false)) + scaleIn(BrandedMotion.state(false), initialScale = 0.8f)) togetherWith
                                (fadeOut(BrandedMotion.switch(false)) + scaleOut(BrandedMotion.switch(false), targetScale = 0.8f))
                        }
                    },
                ) { isLoading ->
                    if (isLoading) {
                        BrandedSpinner(
                            size = 18.dp,
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        AnimatedIcon(AppIcons.Refresh, null, Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeForYouRow(
    state: LiquidHomeState,
    actions: LiquidHomeActions,
    gutter: Dp,
    modifier: Modifier = Modifier,
) {
    val collections = remember(
        state.forYouCollections,
        state.recommendations,
        state.dailyMixes,
        state.recommendationTitle,
        state.recommendationDescription,
    ) {
        if (state.forYouCollections.isNotEmpty()) {
            state.forYouCollections
        } else {
            buildList {
                if (state.recommendations.isNotEmpty()) {
                    val cover = state.recommendations.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
                    add(
                        HomeCollection(
                            id = "for-you-wave-fallback",
                            title = state.recommendationTitle,
                            subtitle = state.recommendationDescription,
                            coverUrl = cover,
                            tracks = state.recommendations,
                            kind = HomeCollectionKind.TASTE_PICK,
                        ),
                    )
                }
                state.dailyMixes.forEach { mix ->
                    add(
                        HomeCollection(
                            id = "mix:${mix.id}",
                            title = mix.title,
                            subtitle = mix.subtitle,
                            coverUrl = mix.coverUrls.firstOrNull().orEmpty(),
                            tracks = mix.tracks,
                            kind = HomeCollectionKind.DAILY_MIX,
                            mixId = mix.id,
                        ),
                    )
                }
            }
        }
    }

    LazyRow(
        modifier = modifier.fillMaxWidth().testTag("home-for-you-row"),
        contentPadding = PaddingValues(horizontal = gutter),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(collections, key = { it.id }) { collection ->
            val mix = collection.mixId?.let { id -> state.dailyMixes.firstOrNull { it.id == id } }
            val playableTracks = collection.tracks.takeUnless {
                collection.availability == TrackAvailability.UNAVAILABLE ||
                    collection.availability == TrackAvailability.OFFLINE_UNAVAILABLE
            }.orEmpty()
            val canOpen = (mix != null && actions.openMix != null) ||
                playableTracks.isNotEmpty() ||
                (collection.artistKey != null && actions.openArtist != null)
            EditorialCollectionCard(
                collection = collection,
                enabled = canOpen,
                modifier = liquidItemMotion(),
                onClick = {
                    when {
                        mix != null && actions.openMix != null -> actions.openMix.invoke(mix)
                        playableTracks.isNotEmpty() -> {
                            actions.playCollection?.invoke(playableTracks)
                                ?: actions.play(playableTracks.first(), playableTracks)
                        }
                        collection.artistKey != null -> actions.openArtist?.invoke(collection.artistKey)
                    }
                },
            )
        }
    }
}

@Composable
private fun EditorialCollectionCard(
    collection: HomeCollection,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tag = when (collection.kind) {
        HomeCollectionKind.DAILY_MIX -> "Микс дня"
        HomeCollectionKind.FAVORITE_ARTIST -> "Артист"
        HomeCollectionKind.TASTE_PICK -> "Для вас"
        HomeCollectionKind.THEMATIC -> "Подборка"
    }
    val unavailable = collection.availability == TrackAvailability.UNAVAILABLE ||
        collection.availability == TrackAvailability.OFFLINE_UNAVAILABLE
    val availabilityCaption = when (collection.availability) {
        TrackAvailability.UNAVAILABLE -> "Недоступен"
        TrackAvailability.OFFLINE_UNAVAILABLE -> "Нужен интернет"
        else -> null
    }
    Column(
        modifier
            .width(252.dp)
            .alpha(if (unavailable) 0.56f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = rememberBrandedIndication(),
                        role = Role.Button,
                        onClickLabel = collection.title,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .testTag("home-collection-${collection.id}"),
    ) {
        EditorialRectangularArtwork(
            url = collection.coverUrl,
            aspectRatio = 16f / 10f,
            badgeText = tag,
            fallbackIcon = if (collection.kind == HomeCollectionKind.FAVORITE_ARTIST) LiquidIcons.Person else LiquidIcons.Wave,
            showPlayCue = !unavailable && collection.tracks.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = collection.title,
            style = sonethCardTitle(14.sp, 18.sp),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (availabilityCaption != null) {
            Text(
                text = availabilityCaption,
                style = MaterialTheme.typography.labelSmall,
                color = if (collection.availability == TrackAvailability.UNAVAILABLE) colors.error else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        } else if (collection.subtitle.isNotBlank()) {
            Text(
                text = collection.subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * Section 6: "Открытия" — New artists & unheard tracks close to the user's taste.
 */
@Composable
internal fun HomeDiscoveriesSection(
    discoveries: List<HomeDiscoveryItem>,
    actions: LiquidHomeActions,
    gutter: Dp,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag("home-discoveries-section")) {
        Box(Modifier.fillMaxWidth().padding(horizontal = gutter)) {
            HomeSectionHeading("Открытия")
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("home-discoveries-row"),
            contentPadding = PaddingValues(horizontal = gutter),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(discoveries, key = { it.id }) { item ->
                val unavailable = item.availability == TrackAvailability.UNAVAILABLE ||
                    item.availability == TrackAvailability.OFFLINE_UNAVAILABLE
                val discoveryTracks = remember(item.track, item.tracks) {
                    (listOfNotNull(item.track) + item.tracks).distinctBy { it.id }
                }
                val canOpen = (!unavailable && discoveryTracks.isNotEmpty()) ||
                    (item.artistKey != null && actions.openArtist != null)
                EditorialDiscoveryCard(
                    item = item,
                    enabled = canOpen,
                    modifier = liquidItemMotion(),
                    onClick = {
                        when {
                            !unavailable && discoveryTracks.isNotEmpty() -> {
                                actions.playCollection?.invoke(discoveryTracks)
                                    ?: actions.play(discoveryTracks.first(), discoveryTracks)
                            }
                            item.artistKey != null -> actions.openArtist?.invoke(item.artistKey)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EditorialDiscoveryCard(
    item: HomeDiscoveryItem,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val unavailable = item.availability == TrackAvailability.UNAVAILABLE ||
        item.availability == TrackAvailability.OFFLINE_UNAVAILABLE
    val availabilityCaption = when (item.availability) {
        TrackAvailability.UNAVAILABLE -> "Недоступен"
        TrackAvailability.OFFLINE_UNAVAILABLE -> "Нужен интернет"
        else -> null
    }
    Column(
        modifier
            .width(200.dp)
            .alpha(if (unavailable) 0.56f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = rememberBrandedIndication(),
                        role = Role.Button,
                        onClickLabel = item.title,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .testTag("home-discovery-${item.id}"),
    ) {
        EditorialRectangularArtwork(
            url = item.coverUrl,
            aspectRatio = 5f / 4f,
            badgeText = if (item.isNewArtist) "Новый артист" else null,
            fallbackIcon = if (item.isNewArtist) LiquidIcons.Person else LiquidIcons.Music,
            showPlayCue = !unavailable && (item.track != null || item.tracks.isNotEmpty()),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = item.title,
            style = sonethCardTitle(14.sp, 18.sp),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (availabilityCaption != null) {
            Text(
                text = availabilityCaption,
                style = MaterialTheme.typography.labelSmall,
                color = if (item.availability == TrackAvailability.UNAVAILABLE) colors.error else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        } else if (item.subtitle.isNotBlank()) {
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * Section 7: "Новые релизы" — Actual releases with real release dates.
 */
@Composable
internal fun HomeNewReleasesSection(
    releases: List<HomeReleaseItem>,
    actions: LiquidHomeActions,
    gutter: Dp,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag("home-new-releases-section")) {
        Box(Modifier.fillMaxWidth().padding(horizontal = gutter)) {
            HomeSectionHeading("Новые релизы")
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("home-new-releases-row"),
            contentPadding = PaddingValues(horizontal = gutter),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(releases, key = { it.id }) { release ->
                val unavailable = release.availability == TrackAvailability.UNAVAILABLE ||
                    release.availability == TrackAvailability.OFFLINE_UNAVAILABLE
                val canOpenAlbum = release.albumKey != null && actions.openAlbum != null
                val canOpen = canOpenAlbum || (!unavailable && release.sampleTrack != null)
                EditorialReleaseCard(
                    release = release,
                    enabled = canOpen,
                    showPlayCue = !unavailable && release.sampleTrack != null && !canOpenAlbum,
                    modifier = liquidItemMotion(),
                    onClick = {
                        when {
                            release.albumKey != null && actions.openAlbum != null ->
                                actions.openAlbum.invoke(release.albumKey)
                            !unavailable && release.sampleTrack != null -> {
                                val queue = listOf(release.sampleTrack)
                                actions.playCollection?.invoke(queue)
                                    ?: actions.play(release.sampleTrack, queue)
                            }
                            release.albumKey != null ->
                                actions.openAlbum?.invoke(release.albumKey)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EditorialReleaseCard(
    release: HomeReleaseItem,
    enabled: Boolean,
    showPlayCue: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val unavailable = release.availability == TrackAvailability.UNAVAILABLE ||
        release.availability == TrackAvailability.OFFLINE_UNAVAILABLE
    val availabilityCaption = when (release.availability) {
        TrackAvailability.UNAVAILABLE -> "Недоступен"
        TrackAvailability.OFFLINE_UNAVAILABLE -> "Нужен интернет"
        else -> null
    }
    val typeBadge = when (release.releaseType) {
        ReleaseType.ALBUM -> "Альбом"
        ReleaseType.EP -> "EP"
        ReleaseType.SINGLE -> "Сингл"
        null -> null
    }
    Column(
        modifier
            .width(204.dp)
            .alpha(if (unavailable) 0.56f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = rememberBrandedIndication(),
                        role = Role.Button,
                        onClickLabel = "${release.title} — ${release.artist}",
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .testTag("home-release-${release.id}"),
    ) {
        EditorialRectangularArtwork(
            url = release.coverUrl,
            aspectRatio = 4f / 3f,
            badgeText = typeBadge,
            fallbackIcon = AppIcons.MusicLibrary,
            showPlayCue = showPlayCue,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = release.title,
            style = sonethCardTitle(14.sp, 18.sp),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (release.artist.isNotBlank()) {
            Text(
                text = release.artist,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        val dateText = release.releaseDate.trim()
        if (availabilityCaption != null) {
            Text(
                text = availabilityCaption,
                style = MaterialTheme.typography.labelSmall,
                color = if (release.availability == TrackAvailability.UNAVAILABLE) colors.error else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        } else if (dateText.isNotEmpty()) {
            val dateColor = if (contrastInk(colors.background, colors.primary) == colors.primary) {
                colors.primary
            } else {
                colors.onSurfaceVariant
            }
            Text(
                text = dateText,
                style = sonethReadout(MaterialTheme.typography.labelMedium),
                color = dateColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp).testTag("home-release-date-${release.id}"),
            )
        }
    }
}

/**
 * Branded rectangular editorial artwork surface with real image loading,
 * theme-aware missing-image gradient fallback, subtle bottom depth scrim, and optional tag badge.
 */
@Composable
private fun EditorialRectangularArtwork(
    url: String,
    aspectRatio: Float,
    badgeText: String?,
    fallbackIcon: ImageVector,
    showPlayCue: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val shape = RoundedCornerShape(15.dp)
    val contour = brandedContourColor()
    val fallbackBrush = remember(colors.primary, colors.surfaceContainerHigh, colors.surface, dark) {
        Brush.linearGradient(
            listOf(
                colors.primary.copy(alpha = if (dark) 0.24f else 0.16f).compositeOver(colors.surfaceContainerHigh),
                colors.surfaceContainerHigh,
            ),
        )
    }

    val context = LocalContext.current
    val model = rememberArtworkModel(url, offline = LocalOffline.current)
    val reduced = LocalReduceMotion.current
    val request = remember(model, context, reduced) {
        model?.let {
            ImageRequest.Builder(context)
                .data(it)
                .precision(coil3.size.Precision.INEXACT)
                .crossfade(if (reduced) 0 else BrandedMotion.CoverCrossfade)
                .build()
        }
    }
    var loaded by remember(model) { mutableStateOf(false) }

    Box(
        modifier
            .aspectRatio(aspectRatio)
            .clip(shape)
            .then(if (loaded) Modifier else Modifier.background(fallbackBrush))
            .border(1.dp, contour, shape),
    ) {
        if (!loaded) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AnimatedIcon(fallbackIcon, null, Modifier.size(30.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.72f))
            }
        }
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                error = TransparentPainter,
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
        // Subtle lower scrim so badges/play cues remain crisp on bright covers.
        if (badgeText != null || showPlayCue) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color(0xFF0A0C12).copy(alpha = 0.58f),
                        ),
                    ),
            )
        }
        if (badgeText != null) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0E1016).copy(alpha = 0.72f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }
        if (showPlayCue) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.Play, null, Modifier.size(13.dp), tint = colors.onPrimary)
            }
        }
    }
}

/**
 * Section 8: "Плейлисты" — Moved below recommendations with visually lighter framing,
 * preserving covers, titles, track counts, "Все" navigation, quick play, and context/more menus.
 */
@Composable
internal fun HomePlaylistsSection(
    playlists: List<LiquidPlaylistCard>,
    actions: LiquidHomeActions,
    gutter: Dp,
    modifier: Modifier = Modifier,
) {
    var renamingPlaylist by rememberSaveable { mutableStateOf<String?>(null) }
    var renameDraft by rememberSaveable { mutableStateOf("") }
    var deletingPlaylist by rememberSaveable { mutableStateOf<String?>(null) }

    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = gutter)) {
            HomeSectionHeading(
                title = "Плейлисты",
                action = "Все",
                label = "Все плейлисты",
                onAction = { actions.openLibrary("playlists") },
            )
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("home-playlists"),
            contentPadding = PaddingValues(horizontal = gutter),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(playlists, key = { it.id }) { playlist ->
                HomeLightPlaylistTile(
                    playlist = playlist,
                    onOpen = { actions.openPlaylist(playlist.id) },
                    onPlay = actions.playPlaylist?.let { play -> { play(playlist.id) } },
                    onStartRename = actions.renamePlaylist?.let {
                        {
                            renameDraft = playlist.title
                            renamingPlaylist = playlist.id
                        }
                    },
                    onStartDelete = actions.deletePlaylist?.let {
                        { deletingPlaylist = playlist.id }
                    },
                    modifier = liquidItemMotion(),
                )
            }
        }
    }

    renamingPlaylist?.let { id ->
        val renameAction = actions.renamePlaylist
        if (renameAction != null) {
            LiquidAlertDialog(
                onDismissRequest = { renamingPlaylist = null },
                title = { Text("Переименовать плейлист") },
                text = {
                    BrandedField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it.take(120) },
                        label = { Text("Название") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    WindowAction(
                        onClick = {
                            renameAction(id, renameDraft.trim())
                            renamingPlaylist = null
                        },
                        enabled = renameDraft.isNotBlank(),
                        closeOnClick = true,
                    ) { Text("Сохранить") }
                },
                dismissButton = {
                    WindowAction({ renamingPlaylist = null }) { Text("Отмена") }
                },
            )
        }
    }

    deletingPlaylist?.let { id ->
        val deleteAction = actions.deletePlaylist
        val target = playlists.firstOrNull { it.id == id }
        if (deleteAction != null && target != null) {
            LiquidAlertDialog(
                onDismissRequest = { deletingPlaylist = null },
                title = { Text("Удалить плейлист?") },
                text = { Text("«${target.title}» будет удалён. Сами треки останутся в медиатеке.") },
                confirmButton = {
                    WindowAction(
                        onClick = {
                            deleteAction(id)
                            deletingPlaylist = null
                        },
                        destructive = true,
                        closeOnClick = true,
                    ) { Text("Удалить") }
                },
                dismissButton = {
                    WindowAction({ deletingPlaylist = null }) { Text("Отмена") }
                },
            )
        }
    }
}

@Composable
private fun HomeLightPlaylistTile(
    playlist: LiquidPlaylistCard,
    onOpen: () -> Unit,
    onPlay: (() -> Unit)?,
    onStartRename: (() -> Unit)?,
    onStartDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val contour = brandedContourColor()
    val offline = LocalOffline.current
    val canPlay = playlist.canPlay(offline)
    val subtitle = playlist.availabilitySubtitle(offline)
    var menuOpen by remember(playlist.id) { mutableStateOf(false) }

    Column(
        modifier
            .width(152.dp)
            .testTag("home-playlist-${playlist.id}")
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = rememberBrandedIndication(),
                role = Role.Button,
                onClickLabel = "Открыть плейлист ${playlist.title}",
                onClick = onOpen,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, contour, RoundedCornerShape(14.dp)),
        ) {
            Cover(
                url = playlist.coverUrl,
                modifier = Modifier.fillMaxSize(),
                placeholder = LiquidIcons.Queue,
            )
            if (canPlay) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(48.dp)
                        .semantics { contentDescription = "Воспроизвести плейлист ${playlist.title}" }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = rememberBrandedIndication(),
                            role = Role.Button,
                            onClick = { (onPlay ?: onOpen).invoke() },
                        ),
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    Box(
                        Modifier
                            .padding(8.dp)
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(colors.surface.copy(alpha = 0.92f))
                            .border(1.dp, contour, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedIcon(LiquidIcons.Play, null, Modifier.size(14.dp), tint = colors.onSurface)
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = playlist.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, lineHeight = 18.sp),
                    color = colors.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                BrandedIconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier,
                    contentDescription = "Действия с плейлистом ${playlist.title}",
                ) {
                    AnimatedIcon(LiquidIcons.MoreVertical, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
                LiquidMenu(menuOpen, { menuOpen = false }) {
                    LiquidMenuHeader(
                        playlist.title,
                        subtitle,
                        artwork = playlist.coverUrl.takeIf { it.isNotBlank() },
                        icon = LiquidIcons.Library,
                    )
                    if (onPlay != null) {
                        LiquidMenuAction(
                            "Воспроизвести",
                            { menuOpen = false; onPlay() },
                            LiquidIcons.Play,
                            enabled = canPlay,
                        )
                    }
                    LiquidMenuAction("Открыть", { menuOpen = false; onOpen() }, LiquidIcons.ArrowForward)
                    if (onStartRename != null) {
                        LiquidMenuAction("Переименовать", { menuOpen = false; onStartRename() }, AppIcons.Edit)
                    }
                    if (onStartDelete != null) {
                        LiquidMenuDivider()
                        LiquidMenuAction("Удалить плейлист", { menuOpen = false; onStartDelete() }, AppIcons.Delete, destructive = true)
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeSectionHeading(
    title: String,
    action: String? = null,
    label: String = "",
    onAction: () -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (action != null) {
            BrandedTextButton(
                onClick = onAction,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { if (label.isNotBlank()) contentDescription = label },
            ) {
                Text(action)
                AnimatedIcon(LiquidIcons.Chevron, null, Modifier.size(15.dp))
            }
        }
    }
}

internal fun playlistCountLabel(count: Int): String {
    if (count <= 0) return "Нет плейлистов"
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "плейлистов"
        mod10 == 1 -> "плейлист"
        mod10 in 2..4 -> "плейлиста"
        else -> "плейлистов"
    }
    return "$count $word"
}
