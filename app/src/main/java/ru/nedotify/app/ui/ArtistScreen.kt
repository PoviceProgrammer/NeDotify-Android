package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Job
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.text.Collator
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.ArtistPage
import ru.nedotify.app.data.CatalogAlbum
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.ReleaseType
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.data.resolveEffectiveTrackAvailability
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.SearchViewModel
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle

private val artistColors = darkColorScheme(
    background = Color(0xFF0D0D0F),
    surface = Color(0xFF171719),
    surfaceContainer = Color(0xFF1D1D20),
    surfaceContainerHigh = Color(0xFF222225),
    onSurface = Color(0xFFF1EFF5),
    onBackground = Color(0xFFF1EFF5),
    onSurfaceVariant = Color(0xFFBDB9C4),
    primary = Color(0xFFAB98EE),
    outlineVariant = Color(0xFF39363E),
)

private enum class ArtistSection(val title: String) {
    POPULAR("Популярные треки"), ALBUMS("Альбомы"), TRACKS("Все треки"),
}

private enum class ArtistTrackSort(val title: String) {
    POPULAR("По популярности"),
    TITLE("По названию"),
    LONGEST("Сначала длинные"),
    SHORTEST("Сначала короткие"),
}

@Composable
internal fun ArtistScreen(
    key: CatalogKey,
    model: SearchViewModel,
    library: LibraryViewModel,
    downloads: DownloadsViewModel,
    playback: PlaybackConnection,
    active: Boolean,
    onBack: () -> Unit,
    onAlbum: (CatalogKey) -> Unit,
) {
    val profile = rememberCatalogLoad(key) { model.artist(key) }
    val page = profile.data
    val releases = rememberCatalogLoad(key, page != null) { model.artistReleases(key) }
    val recordingsLoad = rememberCatalogLoad(key, page != null && key.source != "local") { model.artistTracksWithAvailability(key) }
    val recordings = remember(recordingsLoad) {
        CatalogLoad(recordingsLoad.data?.first, recordingsLoad.error, recordingsLoad.retry)
    }
    val recordingAvailability = recordingsLoad.data?.second.orEmpty()
    val availabilityStates by library.availabilityStates.collectAsStateWithLifecycle()
    val downloadStates by downloads.downloadStates.collectAsStateWithLifecycle()
    val offline = LocalOffline.current
    val combinedAvailability = remember(page?.trackAvailability, recordingAvailability) {
        LinkedHashMap<String, TrackAvailability>().apply {
            page?.trackAvailability?.let(::putAll)
            putAll(recordingAvailability)
        }
    }
    val allTracks = remember(page?.tracks, recordings.data) {
        (page?.tracks.orEmpty() + recordings.data.orEmpty()).distinctBy(Track::id)
    }
    val allTrackIds = remember(allTracks) { allTracks.map(Track::id) }
    var probeJob by remember(key) { mutableStateOf<Job?>(null) }
    LaunchedEffect(key, allTrackIds, offline) {
        if (allTracks.isNotEmpty()) probeJob = library.probeTrackList("artist:$key", allTracks)
    }
    DisposableEffect(key) {
        onDispose { library.cancelAvailabilityScope("artist:$key", probeJob) }
    }
    val playableCache = remember(offline, downloadStates, availabilityStates, combinedAvailability) {
        java.util.IdentityHashMap<List<Track>, List<Track>>()
    }
    WithTrackRowSources(library, downloads, playback) {
        ArtistProfileContent(profile, releases, recordings, active, onBack, onAlbum) { track, queue, explicit ->
            val playableQueue = playableCache.getOrPut(queue) {
                queue.filter { candidate ->
                    val status = resolveEffectiveTrackAvailability(
                        candidate, offline, downloadStates[candidate.id],
                        availabilityStates[candidate.id], combinedAvailability[candidate.id],
                    ).first
                    status == null || status.isPlayable
                }
            }
            LibraryTrackRow(
                track, library, downloads, playback, playableQueue, playlistLayout = true, coverSize = 48.dp,
                explicit = explicit, verticalMenu = true,
                availabilityOverride = combinedAvailability[track.id],
            )
        }
    }
}

@Composable
internal fun ArtistProfileContent(
    profile: CatalogLoad<ArtistPage>,
    releases: CatalogLoad<List<CatalogAlbum>>,
    recordings: CatalogLoad<List<Track>>,
    active: Boolean,
    onBack: () -> Unit,
    onAlbum: (CatalogKey) -> Unit,
    trackRow: @Composable (Track, List<Track>, Boolean) -> Unit,
) {
    val page = profile.data
    var section by rememberSaveable { mutableStateOf<ArtistSection?>(null) }
    var bioOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(ArtistTrackSort.POPULAR) }
    val overview = rememberLazyListState()
    val loading = rememberLazyListState()
    val photos = remember(page) { (page?.banners.orEmpty() + page?.artist?.artwork.orEmpty()).filter(String::isNotBlank).distinct() }
    var selectedPhoto by rememberSaveable { mutableIntStateOf(0) }
    val reduced = LocalReduceMotion.current
    val offline = LocalOffline.current
    val albums = remember(releases.data) { releases.data.orEmpty().filter {
        it.type != ReleaseType.SINGLE && (it.trackCount == null || it.trackCount > 1)
    } }
    val tracks = remember(page?.tracks, recordings.data) {
        val catalog = recordings.data.orEmpty()
        val byId = catalog.associateBy { it.id }
        (page?.tracks.orEmpty().map { track ->
            byId[track.id]?.takeIf { track.durationMs == 0L && it.durationMs > 0L } ?: track
        } + catalog).distinctBy { it.id }
    }
    val popular = remember(page?.tracks, tracks, query) {
        val ranked = page?.tracks.orEmpty().ifEmpty { tracks }
        filterArtistTracks(ranked, query)
    }
    val all = remember(tracks, query, sort) {
        val filtered = filterArtistTracks(tracks, query)
        when (sort) {
            ArtistTrackSort.POPULAR -> filtered
            ArtistTrackSort.TITLE -> {
                val collator = Collator.getInstance().apply { strength = Collator.PRIMARY }
                filtered.sortedWith { a, b -> collator.compare(a.title, b.title) }
            }
            ArtistTrackSort.LONGEST -> filtered.sortedByDescending { it.durationMs }
            ArtistTrackSort.SHORTEST -> filtered.sortedBy { it.durationMs.takeIf { ms -> ms > 0 } ?: Long.MAX_VALUE }
        }
    }
    val closeSection = { section = null }
    val sectionMotion = rememberLiquidBackTransition(section, null, active && section != null,
        "artist-section", onBack = closeSection)
    MaterialTheme(colorScheme = artistColors) {
        CompositionLocalProvider(LocalContentColor provides artistColors.onSurface) {
            BoxWithConstraints(Modifier.fillMaxSize().background(artistColors.background).testTag("artist-page")) {
                val heroHeight = (maxWidth * .76f).coerceIn(220.dp, 380.dp)
                val albumWidth = (maxWidth * .54f).coerceIn(132.dp, 248.dp)
                val columns = (maxWidth.value / (160 * LocalDensity.current.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 4)
                sectionMotion.LiquidSwap(section, Modifier.fillMaxSize(),
                    direction = { _, destination -> if (destination == null) -1 else 1 },
                    motion = { _, _ -> LiquidTransition.Page }) { selected ->
                    val detailList = rememberLazyListState()
                    // Both pages can be drawn during the transition. Each needs its own
                    // pager and scroll state; only the active scene remembers the photo.
                    val pager = rememberPagerState(initialPage = selectedPhoto.coerceIn(0, (photos.size - 1).coerceAtLeast(0))) { photos.size }
                    val scope = rememberCoroutineScope()
                    LaunchedEffect(pager, section == selected) {
                        if (section == selected) snapshotFlow { pager.settledPage }.collect { selectedPhoto = it }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("artist-scroll"),
                        state = if (page == null) loading else if (selected == null) overview else detailList,
                        contentPadding = PaddingValues(bottom = 24.dp + chromeBottomPadding()),
                    ) {
                        if (page == null) {
                            item("status") {
                                Column(Modifier.padding(12.dp)) {
                                    BrandedIconButton(onBack, contentDescription = "Назад") { AnimatedIcon(AppIcons.Back, null) }
                                    CatalogStatus(profile, "Не удалось открыть исполнителя")
                                }
                            }
                        } else {
                            item("artist-hero") {
                                ArtistProfileHero(page, photos, pager, heroHeight, onBack) { index ->
                                    scope.launch {
                                        if (reduced) pager.scrollToPage(index) else pager.animateScrollToPage(index)
                                    }
                                }
                            }
                            if (selected == null) {
                                item("toolbar") {
                                    Box(liquidItemMotion()) {
                                        ArtistTrackToolbar(searchOpen, query, sort,
                                            onSearch = { searchOpen = !searchOpen; if (!searchOpen) query = "" },
                                            onQuery = { query = it }, onSort = { sort = it })
                                    }
                                }
                                if (offline) {
                                    item("offline-banner") {
                                        Text(
                                            "Офлайн-режим · доступны только скачанные и локальные треки",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = liquidItemMotion().fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                                if (popular.isNotEmpty() && page.artist.key.source != "local") {
                                    item("popular-heading") {
                                        Box(liquidItemMotion()) {
                                            ArtistSectionHeading(ArtistSection.POPULAR.title) { section = ArtistSection.POPULAR }
                                        }
                                    }
                                    artistTrackRows("popular", popular.take(5), popular, page.explicitTracks, trackRow = trackRow)
                                }
                                if (albums.isNotEmpty() || releases.data == null) {
                                    item("albums-heading") {
                                        Box(liquidItemMotion()) {
                                            ArtistSectionHeading(ArtistSection.ALBUMS.title,
                                                if (albums.isEmpty()) null else ({ section = ArtistSection.ALBUMS }))
                                        }
                                    }
                                    item("albums-shelf") {
                                        Box(liquidItemMotion()) {
                                            if (albums.isNotEmpty()) {
                                                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                    items(albums, key = { it.key.toString() }) { album ->
                                                        ArtistAlbumCard(album, page.artist.title, Modifier.width(albumWidth).then(liquidItemMotion())) { onAlbum(album.key) }
                                                    }
                                                }
                                            } else Box(Modifier.padding(horizontal = 20.dp)) {
                                                CatalogStatus(releases, "Не удалось загрузить альбомы")
                                            }
                                        }
                                    }
                                }
                                if (page.description.isNotBlank()) {
                                    item("about") { Box(liquidItemMotion()) { ArtistAboutCard(page.description) { bioOpen = true } } }
                                }
                                item("tracks-heading") {
                                    Box(liquidItemMotion()) {
                                        ArtistSectionHeading(ArtistSection.TRACKS.title) { section = ArtistSection.TRACKS }
                                    }
                                }
                                artistTrackRows("all", all, all, page.explicitTracks, trackRow = trackRow)
                                if (all.isEmpty()) item("tracks-empty") { Box(liquidItemMotion()) { ArtistEmptyTracks(query) } }
                                if (recordings.error != null) item("tracks-error") {
                                    Box(liquidItemMotion().padding(horizontal = 20.dp)) { CatalogStatus(recordings, "Не удалось загрузить все треки") }
                                }
                            } else {
                                val subtitle = when (selected) {
                                    ArtistSection.ALBUMS -> page.artist.title
                                    ArtistSection.POPULAR -> page.artist.title
                                    ArtistSection.TRACKS -> "${trackCountLabel(all.size)} · ${page.artist.title}"
                                }
                                item("detail-heading") { Box(liquidItemMotion()) { ArtistDetailHeading(selected.title, subtitle, closeSection) } }
                                if (selected == ArtistSection.ALBUMS) {
                                    items(albums.chunked(columns), key = { "album-row:${it.first().key}" }) { row ->
                                        Row(liquidItemMotion().fillMaxWidth().padding(horizontal = 24.dp, vertical = 7.dp),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            row.forEach { album ->
                                                ArtistAlbumCard(album, page.artist.title, Modifier.weight(1f)) { onAlbum(album.key) }
                                            }
                                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                } else {
                                    val rows = if (selected == ArtistSection.POPULAR) popular else all
                                    artistTrackRows("detail", rows, rows, page.explicitTracks, 24.dp, trackRow)
                                    if (rows.isEmpty()) item("detail-empty") { Box(liquidItemMotion()) { ArtistEmptyTracks(query) } }
                                    if (selected == ArtistSection.TRACKS && recordings.data == null && page.artist.key.source != "local") {
                                        item("detail-status") {
                                            Box(liquidItemMotion().padding(24.dp)) { CatalogStatus(recordings, "Не удалось загрузить все треки") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (bioOpen && page != null && page.description.isNotBlank()) {
            LiquidAlertDialog(onDismissRequest = { bioOpen = false }, title = { Text("Об исполнителе") },
                text = { Text(page.description) },
                confirmButton = { WindowAction({ bioOpen = false }, closeOnClick = true) { Text("Закрыть") } })
        }
    }
}

private fun filterArtistTracks(tracks: List<Track>, query: String): List<Track> {
    val term = query.trim()
    return if (term.isEmpty()) tracks else tracks.filter {
        it.title.contains(term, true) || it.artist.contains(term, true) || it.album.contains(term, true)
    }
}

@Composable
private fun ArtistProfileHero(
    page: ArtistPage,
    photos: List<String>,
    pager: PagerState,
    height: Dp,
    onBack: () -> Unit,
    onPhoto: (Int) -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val photoHeight = if (photos.isEmpty()) Modifier.heightIn(min = 182.dp) else Modifier.height(height)
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp)
        .then(photoHeight).testTag("artist-hero")) {
        if (photos.isNotEmpty()) {
            HorizontalPager(pager, Modifier.fillMaxSize().testTag("artist-photos")) { index ->
                Cover(photos[index], Modifier.fillMaxSize(), "Фото ${index + 1} из ${photos.size}")
            }
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color.Black.copy(alpha = .30f), .37f to Color.Transparent,
                .77f to palette.background.copy(alpha = .78f), 1f to palette.background,
            )))
        }
        BrandedIconButton(onBack, Modifier.align(Alignment.TopStart).padding(5.dp), contentDescription = "Назад") {
            AnimatedIcon(AppIcons.Back, null, tint = Color.White)
        }
        if (photos.size > 1) {
            val reducedArtist = LocalReduceMotion.current
            Row(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).clip(CircleShape)
                .background(Color.Black.copy(alpha = .58f)).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                photos.indices.forEach { index ->
                    val selected = pager.currentPage == index
                    val progress = animateFloatAsState(
                        if (selected) 1f else 0f,
                        if (reducedArtist) snap() else tween(200, easing = LiquidEase),
                        label = "artist-dot",
                    )
                    Box(
                        Modifier
                            .height(32.dp)
                            .width(20.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Фото ${index + 1}",
                            ) { onPhoto(index) }
                            .drawBehind {
                                val p = progress.value
                                val h = 7.dp.toPx()
                                val w = h + 11.dp.toPx() * p
                                val alpha = 0.45f + 0.55f * p
                                drawRoundRect(
                                    color = Color.White.copy(alpha = alpha),
                                    topLeft = Offset((size.width - w) / 2f, (size.height - h) / 2f),
                                    size = Size(w, h),
                                    cornerRadius = CornerRadius(h / 2f, h / 2f),
                                )
                            },
                    )
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 18.dp, end = 18.dp,
            top = if (photos.isEmpty()) 52.dp else 0.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val branded = LocalUiStyle.current == UiStyle.Branded
                val title = if (branded) MaterialTheme.typography.displayMedium.copy(lineHeight = 1.2.em)
                else MaterialTheme.typography.displaySmall.copy(fontSize = 42.sp, lineHeight = 46.sp, fontWeight = FontWeight.Black)
                Text(page.artist.title, Modifier.weight(1f, fill = false).semantics { heading() },
                    style = title, autoSize = sonethHeadingAutoSize(title.fontSize),
                    textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (page.artist.verified) {
                    Box(Modifier.size(26.dp).background(Color(0xFF228EE2), CircleShape), contentAlignment = Alignment.Center) {
                        AnimatedIcon(AppIcons.Check, "Подтверждённый исполнитель", Modifier.size(16.dp), tint = Color.White)
                    }
                }
            }
            if (page.audience.isNotBlank()) Text(page.audience, color = palette.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ArtistTrackToolbar(
    searchOpen: Boolean,
    query: String,
    sort: ArtistTrackSort,
    onSearch: () -> Unit,
    onQuery: (String) -> Unit,
    onSort: (ArtistTrackSort) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val reducedToolbar = LocalReduceMotion.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(
            visible = searchOpen,
            modifier = Modifier.weight(1f, fill = searchOpen),
            enter = if (reducedToolbar) EnterTransition.None else expandHorizontally(tween(220, easing = LiquidEase)) + fadeIn(tween(180)),
            exit = if (reducedToolbar) ExitTransition.None else shrinkHorizontally(tween(180, easing = LiquidEase)) + fadeOut(tween(130)),
        ) {
            val focus = remember { FocusRequester() }
            OutlinedTextField(query, onQuery, Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true, label = { Text("Поиск по трекам") }, shape = RoundedCornerShape(14.dp))
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
        BrandedIconButton(onSearch, contentDescription = if (searchOpen) "Закрыть поиск по трекам" else "Поиск по трекам артиста") {
            AnimatedIcon(if (searchOpen) AppIcons.Close else AppIcons.Search, null, Modifier.size(23.dp))
        }
        Box {
            BrandedIconButton({ menu = true }, contentDescription = "Сортировка треков артиста") {
                AnimatedIcon(AppIcons.Sort, null, Modifier.size(23.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                ArtistTrackSort.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.title) }, onClick = { menu = false; onSort(option) },
                        trailingIcon = if (option == sort) ({ AnimatedIcon(AppIcons.Check, null, Modifier.size(16.dp)) }) else null)
                }
            }
        }
    }
}

@Composable
private fun ArtistSectionHeading(title: String, onOpen: (() -> Unit)?) {
    val base = MaterialTheme.typography.headlineSmall
    val branded = LocalUiStyle.current == UiStyle.Branded
    val style = if (branded && LocalDensity.current.fontScale >= 1.6f) base.copy(fontSize = 17.sp, lineHeight = 1.25.em)
    else base
    Row(Modifier.fillMaxWidth().padding(horizontal = 34.dp, vertical = 9.dp)
        .heightIn(min = 48.dp).then(if (onOpen == null) Modifier else Modifier.clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = "Открыть раздел", onClick = onOpen)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, Modifier.weight(1f).semantics { heading() },
            style = style, fontWeight = if (branded) FontWeight.Bold else FontWeight.ExtraBold,
            maxLines = if (branded) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            autoSize = sonethHeadingAutoSize(style.fontSize, 14.sp))
        if (onOpen != null) AnimatedIcon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ArtistDetailHeading(title: String, subtitle: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 18.dp)) {
        Row(Modifier.padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BrandedIconButton(onBack, Modifier.background(MaterialTheme.colorScheme.surface, CircleShape),
                contentDescription = "К странице артиста") { AnimatedIcon(AppIcons.Back, null, Modifier.size(20.dp)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = if (LocalUiStyle.current == UiStyle.Branded) FontWeight.Bold else FontWeight.ExtraBold)
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun LazyListScope.artistTrackRows(
    prefix: String,
    rows: List<Track>,
    queue: List<Track>,
    explicit: Set<String>,
    inset: Dp = 10.dp,
    trackRow: @Composable (Track, List<Track>, Boolean) -> Unit,
) {
    itemsIndexed(rows, key = { _, track -> "$prefix:${track.id}" }) { index, track ->
        val top = if (index == 0) 14.dp else 0.dp
        val bottom = if (index == rows.lastIndex) 14.dp else 0.dp
        Box(Modifier.fillMaxWidth().padding(horizontal = inset)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(top, top, bottom, bottom))
            .padding(start = 11.dp, end = 5.dp, top = if (index == 0) 5.dp else 0.dp,
                bottom = if (index == rows.lastIndex) 5.dp else 0.dp)) {
            trackRow(track, queue, track.id in explicit)
        }
    }
}

@Composable
private fun ArtistAlbumCard(album: CatalogAlbum, artist: String, modifier: Modifier, onOpen: () -> Unit) {
    val offline = LocalOffline.current
    val unavailable = album.availability == TrackAvailability.UNAVAILABLE
    val offlineBlocked = offline && album.key.source != "local"
    val note = when {
        unavailable -> "Недоступен"
        offlineBlocked -> "Нужен интернет"
        album.availableTrackCount != null && album.trackCount != null && album.unavailableTrackCount > 0 ->
            "Доступно ${album.availableTrackCount} из ${album.trackCount}"
        else -> null
    }
    Column(modifier.graphicsLayer { alpha = if (unavailable || offlineBlocked) 0.58f else 1f }
        .clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onOpen),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Cover(album.artwork, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)))
        Text(album.title, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(album.artistLabel.ifBlank { artist }, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        note?.let {
            Text(it, style = MaterialTheme.typography.labelSmall,
                color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ArtistAboutCard(description: String, onExpand: () -> Unit) {
    Surface(onClick = onExpand, modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .65f)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Об исполнителе", style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodyMedium, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedIcon(AppIcons.Chevron, null, Modifier.padding(start = 8.dp).size(20.dp))
        }
    }
}

@Composable
private fun ArtistEmptyTracks(query: String) {
    Text(if (query.isBlank()) "Треки недоступны" else "Треки не найдены",
        Modifier.padding(horizontal = 24.dp, vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

