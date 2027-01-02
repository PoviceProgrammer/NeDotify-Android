package ru.nedotify.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.brandedContourColor
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.controls.BrandedButton
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.tokens.DesignTokens

@Composable
internal fun BrandedHomeContent(
    state: LiquidHomeState,
    actions: LiquidHomeActions,
    libraryLoaded: Boolean,
    playlistOwner: String,
    onShuffleFavorites: () -> Unit,
    homeVisible: Boolean = true,
    trackRow: @Composable (Track) -> Unit,
) {
    val gutter = DesignTokens.Spacing.lg.dp
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val expandedHeaderHeight = homeHeaderExpandedHeight(density.fontScale)
    val collapsedHeaderHeight = homeHeaderCollapsedHeight(density.fontScale)
    val collapseRangePx = with(density) { (expandedHeaderHeight - collapsedHeaderHeight).toPx().coerceAtLeast(1f) }
    val collapseOffsetPx = rememberSaveable { mutableFloatStateOf(0f) }

    // Track scroll delta synchronously via NestedScrollConnection without consuming any delta,
    // preserving smooth LazyColumn physics and LiquidAppChrome bottom-bar auto-collapse.
    val headerScrollConnection = remember(collapseRangePx) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y != 0f) {
                    collapseOffsetPx.floatValue = (collapseOffsetPx.floatValue - consumed.y).coerceIn(0f, collapseRangePx)
                }
                return Offset.Zero
            }
        }
    }

    // Keep header state synchronized with programmatic scrolls and tab/state restorations
    // without duplicating synchronous NestedScrollConnection updates during active scroll.
    LaunchedEffect(listState, collapseRangePx) {
        snapshotFlow {
            Triple(
                listState.isScrollInProgress,
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
            )
        }.collect { (scrolling, index, offset) ->
            val target = when {
                index > 0 -> collapseRangePx
                offset <= 0 -> 0f
                else -> offset.toFloat().coerceIn(0f, collapseRangePx)
            }
            if (!scrolling || kotlin.math.abs(target - collapseOffsetPx.floatValue) > 1.5f) {
                collapseOffsetPx.floatValue = target
            }
        }
    }

    val myWaveVisible by remember(listState) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.any { it.key == "my-wave" }
        }
    }

    val recent = state.continueTracks
    val playlists = state.quickPlaylists
    val hasForYou = state.forYouCollections.isNotEmpty() || state.recommendations.isNotEmpty() || state.dailyMixes.isNotEmpty()
    val forYouTitle = if (state.forYouCollections.isNotEmpty()) "Для тебя" else state.recommendationTitle
    val glassStyle = LocalGlassStyle.current
    val contentVisible = LocalChromeContentVisible.current
    val topBackdropHost = LocalTopBackdropHost.current
    val collapseFractionProvider = remember(collapseRangePx) { { collapseOffsetPx.floatValue / collapseRangePx } }
    if (topBackdropHost != null) {
        SideEffect {
            topBackdropHost.gutter = gutter
            topBackdropHost.offline = state.offline
        }
        DisposableEffect(topBackdropHost, collapseFractionProvider) {
            topBackdropHost.provider = collapseFractionProvider
            onDispose {
                if (topBackdropHost.provider === collapseFractionProvider) {
                    topBackdropHost.provider = null
                }
            }
        }
    }
    val headerBlurEnabled = topBackdropHost == null && LocalGlass.current && glassStyle.enabled &&
        glassStyle.tier != "none" && !LocalPowerSave.current && contentVisible
    val fallbackHaze = remember { HazeState() }

    val revealPhase = LocalStartupRevealPhase.current
    val startupContentAlpha = LocalStartupContentAlpha.current
    val showingStartupSkeleton = LocalStartupShowSkeleton.current && revealPhase != StartupRevealPhase.CONTENT

    BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(headerScrollConnection)) {
        val contentWidth = (maxWidth - gutter * 2).coerceAtLeast(0.dp)
        val columns = if (contentWidth < 272.dp || density.fontScale >= 1.45f) 1 else 2

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (showingStartupSkeleton && startupContentAlpha != null) {
                        Modifier.graphicsLayer { alpha = startupContentAlpha.value }
                    } else Modifier,
                )
                .then(if (headerBlurEnabled) Modifier.hazeSource(fallbackHaze) else Modifier)
                .testTag("branded-home"),
            state = listState,
            contentPadding = PaddingValues(
                top = expandedHeaderHeight,
                bottom = 24.dp + chromeBottomPadding(),
            ),
        ) {
            // Sections 2 & 3: My Wave centerpiece + 6-mode chip bar.
            item(key = "my-wave", contentType = "my-wave") {
                MyWaveHero(
                    state = state,
                    actions = actions,
                    gutter = gutter,
                    isVisible = myWaveVisible && homeVisible,
                )
            }

            // Section 4: 2x2 Quick Access Grid (Likes, Recent, My Mix, Playlists).
            item(key = "quick-access", contentType = "quick-access") {
                HomeQuickAccessGrid(
                    state = state,
                    actions = actions,
                    columns = columns,
                    onShuffleFavorites = onShuffleFavorites,
                    modifier = Modifier.padding(horizontal = gutter, vertical = 4.dp),
                )
            }

            if (!libraryLoaded) {
                item(key = "loading-library") {
                    BrandedLinearProgress(
                        progress = null,
                        modifier = liquidItemMotion().fillMaxWidth().padding(horizontal = gutter, vertical = 14.dp),
                    )
                }
            } else {
                if (recent.isEmpty() && state.emptyLibrary) {
                    item(key = "empty-library") {
                        CompactEmptyLibraryCard(
                            onSearch = actions.onSearch,
                            onImport = actions.onImport,
                            modifier = liquidItemMotion().padding(horizontal = gutter, vertical = 10.dp),
                        )
                    }
                }

                // Section 5: "Для тебя" (personalized mixes, favorite artists, taste picks).
                if (hasForYou || state.recommendationLoading || state.backgroundRefreshing || state.recommendationError != null) {
                    item(key = "discovery-title", contentType = "section-header") {
                        Box(liquidItemMotion()) {
                            HomeForYouHeader(
                                title = forYouTitle,
                                loading = state.recommendationLoading || state.backgroundRefreshing,
                                onRefresh = actions.refreshRecommendations,
                                gutter = gutter,
                            )
                        }
                    }
                    if (hasForYou) {
                        item(key = "discovery-mixes", contentType = "for-you-row") {
                            HomeForYouRow(
                                state = state,
                                actions = actions,
                                gutter = gutter,
                                modifier = liquidItemMotion(),
                            )
                        }
                    } else if (state.recommendationLoading) {
                        item(key = "recommendation-loading") {
                            BrandedLinearProgress(
                                progress = null,
                                modifier = liquidItemMotion().fillMaxWidth().padding(horizontal = gutter, vertical = 10.dp),
                            )
                        }
                    }
                    state.recommendationError?.let { error ->
                        item(key = "recommendation-error") {
                            CompactErrorNotice(
                                message = error,
                                onRetry = actions.refreshRecommendations,
                                modifier = liquidItemMotion().padding(horizontal = gutter, vertical = 8.dp),
                            )
                        }
                    }
                }

                // Section 6: "Открытия" (new artists & unheard tracks close to taste).
                if (state.discoveries.isNotEmpty()) {
                    item(key = "home-discoveries", contentType = "discoveries") {
                        Column(liquidItemMotion()) {
                            Spacer(Modifier.height(6.dp))
                            HomeDiscoveriesSection(
                                discoveries = state.discoveries,
                                actions = actions,
                                gutter = gutter,
                            )
                        }
                    }
                }

                // Section 7: "Новые релизы" (actual releases with real dates).
                if (state.newReleases.isNotEmpty()) {
                    item(key = "home-new-releases", contentType = "new-releases") {
                        Column(liquidItemMotion()) {
                            Spacer(Modifier.height(6.dp))
                            HomeNewReleasesSection(
                                releases = state.newReleases,
                                actions = actions,
                                gutter = gutter,
                            )
                        }
                    }
                }

                if (state.offline && !hasForYou && state.discoveries.isEmpty() && state.newReleases.isEmpty() && !state.emptyLibrary) {
                    item(key = "home-offline-notice") {
                        CompactOfflineNotice(
                            modifier = liquidItemMotion().padding(horizontal = gutter, vertical = 10.dp),
                        )
                    }
                }

                // Section 8: "Плейлисты" (moved below recommendations, lighter framing).
                if (playlists.isNotEmpty()) {
                    item(key = "home-playlists-section", contentType = "playlists") {
                        Column(liquidItemMotion()) {
                            Spacer(Modifier.height(6.dp))
                            HomePlaylistsSection(
                                playlists = playlists,
                                actions = actions,
                                gutter = gutter,
                            )
                        }
                    }
                }

                // Section 9: "Треки" (moved below playlists, lighter pager card).
                if (recent.isNotEmpty()) {
                    item(key = "home-recent-tracks", contentType = "recent-tracks") {
                        HomeTracksCard(
                            tracks = recent,
                            trackRow = trackRow,
                            modifier = liquidItemMotion().padding(start = gutter, end = gutter, top = 6.dp),
                        )
                    }
                } else if (!state.emptyLibrary) {
                    item(key = "no-recent-tracks") {
                        Column(liquidItemMotion().fillMaxWidth().padding(horizontal = gutter)) {
                            HomeSectionHeading("Треки")
                            CompactInfoCard(
                                title = "Здесь будут недавние треки",
                                subtitle = "Откройте медиатеку и включите музыку.",
                                actionLabel = "Открыть медиатеку",
                                onAction = { actions.openLibrary("all") },
                            )
                        }
                    }
                }
            }
        }

        if (showingStartupSkeleton) {
            HomeStartupSkeletonOverlay(
                gutter = gutter,
                columns = columns,
                topPadding = expandedHeaderHeight,
                bottomPadding = 24.dp + chromeBottomPadding(),
                alpha = {
                    val t = startupContentAlpha?.value ?: 0f
                    (1f - t * 1.25f).coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Section 1: Translucent blurred backdrop and wordmark header.
        // Rendered in LiquidAppChrome's sibling topOverlay while resting/scrolling on Home (reusing the single chrome HazeState).
        val renderedInOverlay = topBackdropHost != null && topBackdropHost.active
        if (!renderedInOverlay) {
            if (topBackdropHost == null) {
                BrandedHomeHeaderBackdrop(
                    collapseFraction = collapseFractionProvider,
                    hazeState = if (headerBlurEnabled) fallbackHaze else null,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
            BrandedHomeHeader(
                gutter = gutter,
                collapseFraction = collapseFractionProvider,
                modifier = Modifier.align(Alignment.TopStart),
                offline = state.offline,
            )
        }
    }
}

@Composable
private fun CompactEmptyLibraryCard(
    onSearch: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .brandedSurface(BrandedSurfaceLevel.Matte, 16.dp, contour = true, backgroundColor = palette.surfaceContainerLow)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Ваша музыка", style = MaterialTheme.typography.titleMedium, color = palette.onSurface)
        Text(
            "Найдите треки или добавьте музыку с устройства.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandedButton(onSearch, Modifier.heightIn(min = 48.dp)) {
                Text("Найти музыку")
            }
            BrandedTextButton(onImport, Modifier.heightIn(min = 48.dp)) {
                Text("Импортировать файлы")
            }
        }
    }
}

@Composable
private fun CompactErrorNotice(
    message: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .brandedSurface(BrandedSurfaceLevel.Matte, 14.dp, contour = true, backgroundColor = palette.surfaceContainerLow)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = palette.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (onRetry != null) {
            BrandedTextButton(onRetry, Modifier.heightIn(min = 48.dp)) {
                Text("Повторить")
            }
        }
    }
}

@Composable
private fun CompactOfflineNotice(modifier: Modifier = Modifier) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .border(1.dp, brandedContourColor(), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Офлайн-режим: онлайн-открытия и новые релизы появятся после подключения к сети.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.onSurfaceVariant,
        )
    }
}

@Composable
private fun CompactInfoCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .brandedSurface(BrandedSurfaceLevel.Matte, 16.dp, contour = true, backgroundColor = palette.surfaceContainerLow)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = palette.onSurface)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
        BrandedButton(onAction, Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) {
            Text(actionLabel)
        }
    }
}
