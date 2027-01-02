package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.SmartPlaylist
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.BrandedReveal
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.brandedContourColor
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

private enum class LibraryCategory(val filter: String, val title: String) {
    PLAYLISTS("playlists", "Плейлисты"),
    FAVORITES("favorites", "Любимое"),
    OFFLINE("downloads", "Загрузки"),
    SMART("smart", "Умные"),
    FILES("local", "Файлы");

    val icon: ImageVector get() = when (this) {
        PLAYLISTS -> AppIcons.Music
        FAVORITES -> AppIcons.Favorite
        OFFLINE -> AppIcons.Download
        SMART -> AppIcons.PlaylistPlay
        FILES -> AppIcons.FolderOpen
    }

    val brandedIcon: ImageVector get() = when (this) {
        PLAYLISTS -> LiquidIcons.Music
        FAVORITES -> LiquidIcons.Favorite
        OFFLINE -> LiquidIcons.Download
        SMART -> LiquidIcons.PlaylistPlay
        FILES -> LiquidIcons.FolderOpen
    }
}

internal fun librarySectionTitle(filter: String): String =
    LibraryCategory.entries.firstOrNull { it.filter == filter }?.title ?: if (filter == "all") "Треки" else "Библиотека"

@Composable
internal fun LibraryOverview(
    onSection: (String) -> Unit,
    playlists: List<LiquidPlaylistCard> = emptyList(),
    onOpenPlaylist: (String) -> Unit = {},
    onCreate: (() -> Unit)? = null,
    cover: @Composable (String, Modifier) -> Unit = { url, modifier -> Cover(url, modifier) },
    onImportPlaylists: (() -> Unit)? = null,
    onPlayPlaylist: ((String) -> Unit)? = null,
    onRenamePlaylist: ((String, String) -> Unit)? = null,
    onDeletePlaylist: ((String) -> Unit)? = null,
    onMorePlaylist: ((String) -> Unit)? = null,
    searchOpen: Boolean = false,
    focusSearch: Boolean = true,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    onCloseSearch: () -> Unit = {},
    libraryTracks: List<Track> = emptyList(),
    smartPlaylists: List<SmartPlaylist> = emptyList(),
    onOpenSmartPlaylist: ((String) -> Unit)? = null,
    onPlayTrack: ((Track, List<Track>) -> Unit)? = null,
    trackRow: (@Composable (Track, List<Track>) -> Unit)? = null,
    header: @Composable () -> Unit = {},
) {
    val branded = LocalUiStyle.current == UiStyle.Branded
    if (branded) {
        BrandedLibraryOverview(
            onSection = onSection,
            playlists = playlists,
            onOpenPlaylist = onOpenPlaylist,
            onCreate = onCreate,
            cover = cover,
            header = header,
            onImportPlaylists = onImportPlaylists,
            onPlayPlaylist = onPlayPlaylist,
            onRenamePlaylist = onRenamePlaylist,
            onDeletePlaylist = onDeletePlaylist,
            onMorePlaylist = onMorePlaylist,
            searchOpen = searchOpen,
            focusSearch = focusSearch,
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            onCloseSearch = onCloseSearch,
            libraryTracks = libraryTracks,
            smartPlaylists = smartPlaylists,
            onOpenSmartPlaylist = onOpenSmartPlaylist,
            onPlayTrack = onPlayTrack,
            trackRow = trackRow,
        )
        return
    }
    ClassicLibraryOverview(onSection, playlists, onOpenPlaylist, onCreate, cover, header)
}

@Composable
private fun ClassicLibraryOverview(
    onSection: (String) -> Unit,
    playlists: List<LiquidPlaylistCard>,
    onOpenPlaylist: (String) -> Unit,
    onCreate: (() -> Unit)?,
    cover: @Composable (String, Modifier) -> Unit,
    header: @Composable () -> Unit,
) {
    val gutter = DesignTokens.Spacing.lg.dp
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val columns = if (maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.6f) 1 else 2
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = gutter, end = gutter, top = 8.dp, bottom = 24.dp + chromeBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "transfer-progress") { header() }
            LibraryCategory.entries.chunked(columns).forEach { categories ->
                item(key = categories.first().filter) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.forEach { category ->
                            ClassicCategoryLink(category, Modifier.weight(1f)) { onSection(category.filter) }
                        }
                        if (categories.size < columns) Spacer(Modifier.weight(1f))
                    }
                }
            }
            item(key = "playlists-heading") {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Ваши плейлисты", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground)
                    onCreate?.let { create ->
                        BrandedIconButton(create, contentDescription = "Создать плейлист", modifier = Modifier.size(48.dp)) {
                            AnimatedIcon(AppIcons.Plus, null)
                        }
                    }
                }
            }
            items(playlists.take(5), key = { "preview:${it.id}" }) { playlist ->
                ClassicPlaylistPreviewRow(playlist, cover, onOpenPlaylist)
            }
            if (onCreate != null && playlists.isEmpty()) item(key = "no-playlists") {
                Text("Здесь появятся ваши плейлисты", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ClassicPlaylistPreviewRow(
    playlist: LiquidPlaylistCard,
    cover: @Composable (String, Modifier) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    val offline = LocalOffline.current
    val subtitle = playlist.availabilitySubtitle(offline)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
        .clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
        .clickable(role = Role.Button, onClickLabel = "Открыть плейлист ${playlist.title}") { onOpenPlaylist(playlist.id) }
        .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        cover(playlist.coverUrl, Modifier.size(44.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.title, style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedIcon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ClassicCategoryLink(category: LibraryCategory, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
        .background(colors.surface).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        AnimatedIcon(category.icon, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Text(category.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        AnimatedIcon(AppIcons.Chevron, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun BrandedLibraryOverview(
    onSection: (String) -> Unit,
    playlists: List<LiquidPlaylistCard>,
    onOpenPlaylist: (String) -> Unit,
    onCreate: (() -> Unit)?,
    cover: @Composable (String, Modifier) -> Unit,
    header: @Composable () -> Unit,
    onImportPlaylists: (() -> Unit)?,
    onPlayPlaylist: ((String) -> Unit)?,
    onRenamePlaylist: ((String, String) -> Unit)?,
    onDeletePlaylist: ((String) -> Unit)?,
    onMorePlaylist: ((String) -> Unit)?,
    searchOpen: Boolean,
    focusSearch: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    libraryTracks: List<Track>,
    smartPlaylists: List<SmartPlaylist>,
    onOpenSmartPlaylist: ((String) -> Unit)?,
    onPlayTrack: ((Track, List<Track>) -> Unit)?,
    trackRow: (@Composable (Track, List<Track>) -> Unit)?,
) {
    val gutter = DesignTokens.Spacing.xl.dp
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameDraft by rememberSaveable { mutableStateOf("") }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }

    val trimmedQuery = searchQuery.trim()
    val searching = searchOpen && trimmedQuery.isNotEmpty()
    val matchingPlaylists = remember(playlists, trimmedQuery, searching) {
        if (!searching) emptyList()
        else playlists.filter { ru.nedotify.app.data.matchesLocalSearch(trimmedQuery, it.title) }
    }
    val matchingSmart = remember(smartPlaylists, trimmedQuery, searching) {
        if (!searching) emptyList()
        else smartPlaylists.filter { ru.nedotify.app.data.matchesLocalSearch(trimmedQuery, it.name) }
    }
    val matchingTracks = remember(libraryTracks, trimmedQuery, searching) {
        if (!searching) emptyList()
        else libraryTracks.filter {
            ru.nedotify.app.data.matchesLocalSearch(trimmedQuery, it.title, it.artist, it.album)
        }
    }
    val shownTracks = matchingTracks
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(searchOpen, focusSearch) {
        if (searchOpen && focusSearch) searchFocusRequester.requestFocus()
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val columns = if (maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.6f) 1 else 2
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().testTag("branded-library-list"),
            contentPadding = PaddingValues(start = gutter, end = gutter, top = 6.dp, bottom = 28.dp + chromeBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "library-search-bar", contentType = "search-bar") {
                BrandedReveal(searchOpen) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                        BrandedField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            modifier = Modifier.fillMaxWidth().focusRequester(searchFocusRequester).testTag("library-search-field"),
                            placeholder = { Text("Поиск по библиотеке") },
                            leadingIcon = {
                                AnimatedIcon(LiquidIcons.Search, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            },
                            trailingIcon = {
                                BrandedIconButton(
                                    onClick = { if (searchQuery.isNotEmpty()) onSearchQueryChange("") else onCloseSearch() },
                                    contentDescription = if (searchQuery.isNotEmpty()) "Очистить запрос" else "Закрыть поиск",
                                ) {
                                    AnimatedIcon(LiquidIcons.Close, null, Modifier.size(19.dp))
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            }),
                        )
                    }
                }
            }
            if (searching) {
                if (matchingPlaylists.isNotEmpty()) {
                    item(key = "search-playlists-heading") {
                        Text("Плейлисты", liquidItemMotion().padding(top = 4.dp), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                    }
                    items(matchingPlaylists, key = { "search-playlist:${it.id}" }, contentType = { "playlist-card" }) { playlist ->
                        Box(liquidItemMotion()) {
                            BrandedPlaylistCard(
                                playlist = playlist,
                                cover = cover,
                                onOpenPlaylist = onOpenPlaylist,
                                onPlayPlaylist = onPlayPlaylist,
                                onStartRename = onRenamePlaylist?.let { { renameDraft = playlist.title; renamingId = playlist.id } },
                                onStartDelete = onDeletePlaylist?.let { { deletingId = playlist.id } },
                                onMorePlaylist = onMorePlaylist,
                            )
                        }
                    }
                }
                if (matchingSmart.isNotEmpty() && onOpenSmartPlaylist != null) {
                    item(key = "search-smart-heading") {
                        Text("Умные плейлисты", liquidItemMotion().padding(top = 6.dp), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                    }
                    items(matchingSmart, key = { "search-smart:${it.id}" }, contentType = { "smart-row" }) { smart ->
                        Box(liquidItemMotion()) {
                            BrandedSearchSmartRow(smart.name) { onOpenSmartPlaylist(smart.id) }
                        }
                    }
                }
                if (shownTracks.isNotEmpty()) {
                    item(key = "search-tracks-heading") {
                        Row(liquidItemMotion().fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Треки", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                            Text(trackCountLabel(matchingTracks.size), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(shownTracks, key = { "search-track:${it.id}" }, contentType = { "track-row" }) { track ->
                        Box(liquidItemMotion()) {
                            if (trackRow != null) trackRow(track, matchingTracks)
                            else LiquidTrackListRow(track, onPlay = { onPlayTrack?.invoke(track, matchingTracks) }, onMore = null, cover = cover)
                        }
                    }
                }
                if (matchingPlaylists.isEmpty() && (matchingSmart.isEmpty() || onOpenSmartPlaylist == null) && shownTracks.isEmpty()) {
                    item(key = "search-empty") {
                        LiquidListItem {
                            BrandedLibraryNoticeCard(
                                title = "Ничего не найдено",
                                subtitle = "В библиотеке нет совпадений для «$trimmedQuery».",
                            )
                        }
                    }
                }
            } else {
                item(key = "transfer-progress") { Box(liquidItemMotion()) { header() } }
                if (onImportPlaylists != null) {
                    item(key = "import-banner") {
                        BrandedImportPlaylistsBanner(onClick = onImportPlaylists, modifier = liquidItemMotion())
                    }
                }
                LibraryCategory.entries.chunked(columns).forEach { categories ->
                    item(key = categories.first().filter) {
                        Row(
                            liquidItemMotion().fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            categories.forEach { category ->
                                BrandedCategoryTile(category, Modifier.weight(1f)) { onSection(category.filter) }
                            }
                            if (categories.size < columns) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                item(key = "playlists-heading") {
                    Row(liquidItemMotion().fillMaxWidth().padding(top = 12.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Ваши плейлисты",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 2,
                            autoSize = sonethHeadingAutoSize(21.sp, 14.sp),
                        )
                        onCreate?.let { create ->
                            BrandedIconButton(create, contentDescription = "Создать плейлист", modifier = Modifier.size(48.dp)) {
                                AnimatedIcon(LiquidIcons.Plus, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onBackground)
                            }
                        }
                    }
                }
                items(playlists.take(5), key = { "preview:${it.id}" }, contentType = { "playlist-card" }) { playlist ->
                    Box(liquidItemMotion()) {
                        BrandedPlaylistCard(
                            playlist = playlist,
                            cover = cover,
                            onOpenPlaylist = onOpenPlaylist,
                            onPlayPlaylist = onPlayPlaylist,
                            onStartRename = onRenamePlaylist?.let { { renameDraft = playlist.title; renamingId = playlist.id } },
                            onStartDelete = onDeletePlaylist?.let { { deletingId = playlist.id } },
                            onMorePlaylist = onMorePlaylist,
                        )
                    }
                }
                if (playlists.size > 5) {
                    item(key = "all-playlists-link") {
                        BrandedTextButton({ onSection("playlists") }, liquidItemMotion().fillMaxWidth()) {
                            Text("Все плейлисты (${playlists.size})")
                        }
                    }
                }
                if (onCreate != null) {
                    item(key = "no-playlists") {
                        BrandedReveal(playlists.isEmpty(), modifier = liquidItemMotion()) {
                            if (playlists.isEmpty()) {
                                BrandedLibraryNoticeCard(
                                    title = "Здесь появятся ваши плейлисты",
                                    subtitle = "Создайте новый плейлист или перенесите подборку из другого сервиса.",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    renamingId?.let { id ->
        LiquidAlertDialog(
            onDismissRequest = { renamingId = null },
            title = { Text("Название плейлиста") },
            text = {
                BrandedField(renameDraft, { renameDraft = it.take(120) }, singleLine = true, label = { Text("Название") })
            },
            confirmButton = {
                WindowAction({
                    onRenamePlaylist?.invoke(id, renameDraft)
                    renamingId = null
                }, enabled = renameDraft.isNotBlank()) { Text("Сохранить") }
            },
            dismissButton = { WindowAction({ renamingId = null }) { Text("Отмена") } },
        )
    }
    deletingId?.let { id ->
        LiquidAlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("Удалить плейлист?") },
            text = { Text("Треки останутся в вашей библиотеке.") },
            confirmButton = {
                WindowAction({
                    onDeletePlaylist?.invoke(id)
                    deletingId = null
                }, destructive = true) { Text("Удалить") }
            },
            dismissButton = { WindowAction({ deletingId = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun BrandedImportPlaylistsBanner(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val reduced = LocalReduceMotion.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val background by animateColorAsState(
        if (pressed) colors.surfaceContainerHigh else colors.surface,
        BrandedMotion.press(reduced),
        label = "import-banner-bg",
    )
    val contour = brandedContourColor()
    val primary = colors.primary
    val vinylBase = if (dark) Color(0xFF0A0B0F) else Color(0xFF20232C).copy(alpha = .15f)
    val grooveInk = if (dark) Color.White else Color(0xFF14151A)

    Box(
        modifier.fillMaxWidth().heightIn(min = 96.dp).testTag("library-import-banner")
            .brandedSurface(BrandedSurfaceLevel.Matte, DesignTokens.Radius.medium.dp, contour = true, backgroundColor = background, borderColor = contour)
            .clickable(
                interactionSource = interactions,
                indication = rememberBrandedIndication(),
                role = Role.Button,
                onClickLabel = "Импорт плейлистов",
                onClick = onClick,
            ),
    ) {
        // Decorative vinyl record tucked into the right side without glow or decorative waves.
        Canvas(Modifier.matchParentSize().clipToBounds()) {
            val radius = maxOf(size.height * .95f, 84.dp.toPx())
            val center = Offset(size.width - 24.dp.toPx(), size.height * .56f)
            drawCircle(vinylBase, radius = radius, center = center)
            // Restrained specular sweep along the upper-left arc catching the vinyl grooves.
            val sheen = Brush.sweepGradient(
                0.00f to Color.Transparent,
                0.50f to Color.Transparent,
                0.58f to primary.copy(alpha = if (dark) .16f else .14f),
                0.63f to Color.White.copy(alpha = if (dark) .07f else .18f),
                0.70f to primary.copy(alpha = if (dark) .10f else .08f),
                0.78f to Color.Transparent,
                1.00f to Color.Transparent,
                center = center,
            )
            drawCircle(sheen, radius = radius, center = center)
            val grooveStroke = .8.dp.toPx()
            val grooveFactors = floatArrayOf(.97f, .90f, .83f, .76f, .69f, .62f, .55f, .48f, .41f)
            grooveFactors.forEachIndexed { index, factor ->
                val alpha = when {
                    index == 0 -> if (dark) .12f else .10f
                    index % 2 == 1 -> if (dark) .075f else .08f
                    else -> if (dark) .04f else .05f
                }
                drawCircle(
                    color = grooveInk.copy(alpha = alpha),
                    radius = radius * factor,
                    center = center,
                    style = Stroke(width = grooveStroke),
                )
            }
            val labelRadius = radius * .33f
            drawCircle(primary.copy(alpha = if (dark) .22f else .18f), radius = labelRadius, center = center)
            drawCircle(primary.copy(alpha = if (dark) .32f else .24f), radius = labelRadius, center = center, style = Stroke(width = grooveStroke))
            drawCircle(background, radius = radius * .07f, center = center)
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, top = 16.dp, bottom = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                AnimatedIcon(LiquidIcons.Soundwave, null, Modifier.size(28.dp), tint = primary)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Импорт плейлистов",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Перенеси свои плейлисты из других сервисов",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(11.dp))
                    .background(colors.surfaceContainerHigh.copy(alpha = if (dark) .92f else .95f))
                    .border(1.dp, contour, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.ArrowForward, null, Modifier.size(18.dp), tint = colors.onSurface)
            }
        }
    }
}

@Composable
private fun BrandedCategoryTile(category: LibraryCategory, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val background = animateColorAsState(
        if (pressed) colors.surfaceContainerHigh else colors.surface,
        BrandedMotion.press(reduced),
        label = "branded-category-tile",
    )
    val scale = animateFloatAsState(
        if (pressed && !reduced) .985f else 1f,
        BrandedMotion.press(reduced),
        label = "branded-category-scale",
    )
    val radius = 16.dp
    Row(
        modifier.graphicsLayer { val s = scale.value; scaleX = s; scaleY = s }
            .heightIn(min = 58.dp)
            .brandedSurface(BrandedSurfaceLevel.Matte, radius, contour = true, backgroundColor = Color.Transparent)
            .drawBehind { drawRect(background.value) }
            .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedIcon(category.brandedIcon, null, Modifier.size(21.dp), tint = colors.onSurface.copy(alpha = .88f))
        Text(
            category.title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
            color = colors.onSurface,
            maxLines = 1,
            autoSize = sonethHeadingAutoSize(15.sp, 12.sp),
            overflow = TextOverflow.Ellipsis,
        )
        AnimatedIcon(LiquidIcons.Chevron, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant.copy(alpha = .75f))
    }
}

@Composable
private fun BrandedPlaylistCard(
    playlist: LiquidPlaylistCard,
    cover: @Composable (String, Modifier) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onPlayPlaylist: ((String) -> Unit)?,
    onStartRename: (() -> Unit)?,
    onStartDelete: (() -> Unit)?,
    onMorePlaylist: ((String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val background by animateColorAsState(
        if (pressed) colors.surfaceContainerHigh else colors.surface,
        BrandedMotion.press(reduced),
        label = "branded-playlist-card",
    )
    val offline = LocalOffline.current
    val subtitle = playlist.availabilitySubtitle(offline)
    var menuOpen by remember(playlist.id) { mutableStateOf(false) }
    val contour = brandedContourColor()
    val canPlay = playlist.canPlay(offline)

    Row(
        Modifier.fillMaxWidth().heightIn(min = 88.dp).testTag("library-playlist-card:${playlist.id}")
            .brandedSurface(BrandedSurfaceLevel.Matte, 16.dp, contour = true, backgroundColor = background, borderColor = contour),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 88.dp)
                .clickable(
                    interactionSource = interactions,
                    indication = rememberBrandedIndication(),
                    role = Role.Button,
                    onClickLabel = "Открыть плейлист ${playlist.title}",
                ) { onOpenPlaylist(playlist.id) }
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(playlist.coverUrl, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    playlist.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val playInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .semantics { contentDescription = "Воспроизвести плейлист ${playlist.title}" }
                    .clickable(
                        interactionSource = playInteraction,
                        indication = rememberBrandedIndication(),
                        enabled = canPlay,
                        role = Role.Button,
                    ) {
                        onPlayPlaylist?.invoke(playlist.id) ?: onOpenPlaylist(playlist.id)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(40.dp).alpha(if (canPlay) 1f else .38f).clip(CircleShape)
                        .background(colors.surfaceContainerHigh)
                        .border(1.dp, contour, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(LiquidIcons.Play, null, Modifier.size(16.dp), tint = colors.onSurface)
                }
            }
            Box {
                BrandedIconButton(
                    onClick = {
                        if (onRenamePlaylistOrDeleteOrMenu(onStartRename, onStartDelete, onPlayPlaylist)) menuOpen = true
                        else onMorePlaylist?.invoke(playlist.id)
                    },
                    contentDescription = "Действия с плейлистом ${playlist.title}",
                ) {
                    AnimatedIcon(LiquidIcons.MoreVertical, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
                LiquidMenu(menuOpen, { menuOpen = false }) {
                    LiquidMenuHeader(
                        playlist.title,
                        trackCountLabel(playlist.trackCount),
                        artwork = playlist.coverUrl.takeIf { it.isNotBlank() },
                        icon = LiquidIcons.Library,
                    )
                    if (onPlayPlaylist != null) {
                        LiquidMenuAction(
                            "Воспроизвести",
                            { menuOpen = false; onPlayPlaylist(playlist.id) },
                            LiquidIcons.Play,
                            enabled = canPlay,
                        )
                    }
                    LiquidMenuAction("Открыть", { menuOpen = false; onOpenPlaylist(playlist.id) }, LiquidIcons.ArrowForward)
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

private fun onRenamePlaylistOrDeleteOrMenu(
    onStartRename: (() -> Unit)?,
    onStartDelete: (() -> Unit)?,
    onPlayPlaylist: ((String) -> Unit)?,
): Boolean = onStartRename != null || onStartDelete != null || onPlayPlaylist != null

@Composable
private fun BrandedSearchSmartRow(name: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp)
            .brandedSurface(BrandedSurfaceLevel.Matte, 16.dp, contour = true)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = rememberBrandedIndication(),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedIcon(LiquidIcons.PlaylistPlay, null, Modifier.size(21.dp), tint = colors.primary)
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        AnimatedIcon(LiquidIcons.Chevron, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun BrandedLibraryNoticeCard(title: String, subtitle: String) {
    Column(
        Modifier.fillMaxWidth().brandedSurface(BrandedSurfaceLevel.Matte, 16.dp, contour = true).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
