package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.brandedShimmer
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedTextButton

data class LiquidSearchState(
    val query: String = "",
    val section: SearchSection? = null,
    val result: SearchState = SearchState(),
    val history: List<String> = emptyList(),
    /**
     * The typed history (queries and opened entities), newest first. When
     * non-empty the landing renders these rows instead of the legacy
     * [history] strings, which previews and older callers still construct.
     */
    val historyEntries: List<SearchHistoryEntry> = emptyList(),
    val offline: Boolean = false,
    val discoveries: List<Track> = emptyList(),
    val lyricsOnly: Boolean = false,
    val unavailableTrackIds: Set<String> = emptySet(),
    val offlineReadyTrackIds: Set<String> = emptySet(),
)

data class LiquidSearchActions(
    val query: (String) -> Unit,
    val submit: (String) -> Unit,
    val clearHistory: () -> Unit,
    val removeHistory: (String) -> Unit,
    val play: (Track, List<Track>) -> Unit,
    val openCatalog: (CatalogHit) -> Unit = {},
    val showMore: (SearchSection) -> Unit = {},
    val openDiscovery: (Track) -> Unit = {},
    val retry: () -> Unit = {},
    val openSource: (Track) -> Unit = {},
    val playUnverified: (Track, List<Track>) -> Unit = play,
    val searchOriginal: () -> Unit = {},
    val openPlaylist: (MusicSearchHit.Playlist) -> Unit = {},
    val loadMore: (SearchSection) -> Unit = {},
    val selectLyrics: (Boolean) -> Unit = {},
    /** A typed history row was tapped; the owner records it first, then reopens it. */
    val onHistoryEntry: (SearchHistoryEntry) -> Unit = {},
    val removeHistoryEntry: (SearchHistoryEntry) -> Unit = {},
)

@Composable
fun LiquidSearchContent(
    state: LiquidSearchState,
    actions: LiquidSearchActions,
    modifier: Modifier = Modifier,
    cover: @Composable (String, Modifier) -> Unit = { url, mod -> Cover(url, mod) },
    listState: LazyListState = rememberLazyListState(),
    trackRow: (@Composable (Track, List<Track>, Boolean, String?, () -> Unit) -> Unit)? = null,
    trackRowWithAvailability: (@Composable (Track, List<Track>, Boolean, String?, TrackAvailability?, () -> Unit) -> Unit)? = null,
) {
    var confirmClearHistory by remember { mutableStateOf(false) }
    if (confirmClearHistory) LiquidAlertDialog(onDismissRequest = { confirmClearHistory = false },
        title = { Text("Очистить историю поиска?") },
        text = { Text("Сохранённые поисковые запросы будут удалены с этого устройства.") },
        confirmButton = { WindowAction({ confirmClearHistory = false; actions.clearHistory() }, closeOnClick = true) { Text("Очистить") } },
        dismissButton = { WindowAction({ confirmClearHistory = false }) { Text("Отмена") } })

    val groups = remember(state.result.hits) { state.result.hits.groupBy { it.section } }
    val queue = remember(state.result.hits) {
        state.result.hits.filterIsInstance<MusicSearchHit.Recording>()
            .filterNot {
                it.externalOnly || it.temporaryUnverified || it.availability == SearchAvailability.UNAVAILABLE
            }.map { it.track }
    }
    val row: @Composable (MusicSearchHit, Boolean) -> Unit = { hit, promoted ->
        when (hit) {
            is MusicSearchHit.Recording -> {
                val mappedAvailability = when {
                    hit.externalOnly -> TrackAvailability.EXTERNAL_ONLY
                    hit.availability == SearchAvailability.UNAVAILABLE -> TrackAvailability.UNAVAILABLE
                    hit.availability == SearchAvailability.TEMPORARY_FAILURE -> TrackAvailability.UNKNOWN
                    hit.availability == SearchAvailability.LOCAL_VERIFIED -> TrackAvailability.AVAILABLE
                    hit.availability == SearchAvailability.STREAM_VERIFIED -> TrackAvailability.AVAILABLE
                    else -> null
                }
                val status = when {
                    hit.lyricsMatch && hit.temporaryUnverified -> "Найдено по тексту песни · аудио не проверено"
                    hit.lyricsMatch -> "Найдено по тексту песни"
                    hit.availability == SearchAvailability.UNAVAILABLE -> "Недоступен"
                    hit.availability == SearchAvailability.TEMPORARY_FAILURE -> "Не удалось проверить"
                    hit.availability == SearchAvailability.LOCAL_VERIFIED && state.offline -> "Доступен офлайн"
                    hit.temporaryUnverified && !hit.externalOnly -> "Аудио проверим при воспроизведении"
                    hit.temporaryUnverified -> "Доступность аудио не подтверждена"
                    else -> null
                }
                if (hit.externalOnly) {
                    ListItem(
                        headlineContent = { Text(hit.track.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            val sourceName = CommonSourceUtils.sourceLabel(hit.track.source, hit.track.sourceId)
                            val label = listOf(hit.track.artist, sourceName).filter(String::isNotBlank).joinToString(" · ")
                            Column {
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        },
                        leadingContent = { cover(hit.track.coverUrl, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))) },
                        trailingContent = { Text("Открыть сайт", style = MaterialTheme.typography.labelMedium) },
                        modifier = Modifier.clickable(role = Role.Button) { actions.openSource(hit.track) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    )
                } else {
                    val play = { if (hit.temporaryUnverified) actions.playUnverified(hit.track, queue) else actions.play(hit.track, queue) }
                    Column {
                        if (trackRowWithAvailability != null) {
                            trackRowWithAvailability(hit.track, queue, promoted, status, mappedAvailability, play)
                        } else if (trackRow != null) {
                            trackRow(hit.track, queue, promoted, status, play)
                        } else {
                            LiquidTrackListRow(hit.track, onPlay = play, onMore = null, cover = cover,
                                availability = mappedAvailability)
                            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        hit.lyricEvidence?.let { LyricMatchExcerpt(it) }
                    }
                }
            }
            is MusicSearchHit.Catalog -> SearchCatalogRow(
                hit.entry, promoted, cover,
                offline = state.offline,
                artistVerdict = state.result.artistVerdicts[hit.entry.key],
            ) { actions.openCatalog(hit.entry) }
            is MusicSearchHit.Playlist -> {
                val playlistOfflineBlocked = state.offline && hit.source != "local"
                ListItem(
                    headlineContent = { Text(hit.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val source = when {
                            hit.smart -> "Умный плейлист"
                            hit.url == null -> "Мой плейлист"
                            else -> CommonSourceUtils.sourceLabel(hit.source)
                        }
                        val note = if (playlistOfflineBlocked) "Нужен интернет" else null
                        Text(listOfNotNull(source, hit.owner.takeIf(String::isNotBlank), hit.trackCount?.let(::trackCountLabel), note)
                            .joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    leadingContent = { cover(hit.artwork, Modifier.size(if (promoted) 64.dp else 48.dp)) },
                    modifier = Modifier.graphicsLayer { alpha = if (playlistOfflineBlocked) 0.56f else 1f }
                        .clickable(role = Role.Button, onClickLabel = "Открыть плейлист") { actions.openPlaylist(hit) },
                )
            }
        }
    }

    Column(modifier.fillMaxSize()) {
        SearchField(state.query, actions, state.lyricsOnly)
        if (state.section == null) Row(
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (LocalUiStyle.current == UiStyle.Branded) {
                BrandedChip(!state.lyricsOnly, { actions.selectLyrics(false) }, label = { Text("Все") })
                BrandedChip(state.lyricsOnly, { actions.selectLyrics(true) }, label = { Text("По тексту") })
            } else {
                FilterChip(!state.lyricsOnly, { actions.selectLyrics(false) }, label = { Text("Все") })
                FilterChip(state.lyricsOnly, { actions.selectLyrics(true) }, label = { Text("По тексту") })
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp + chromeBottomPadding()),
        ) {
            if (state.offline) item(key = "offline") {
                LiquidListItem {
                    Text("Офлайн · музыка на устройстве", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                }
            }
            if (state.query.isBlank() && state.lyricsOnly) item(key = "lyric-search-hint") {
                Box(liquidItemMotion()) {
                    SearchHint(if (state.offline) "Введите слова песни. Офлайн доступны тексты из кэша."
                        else "Введите несколько слов, которые помните из песни.")
                }
            } else if (state.query.isBlank() && state.section == null) {
                searchLanding(state, actions, cover) { confirmClearHistory = true }
            } else {
                val hits = if (state.section == null) state.result.hits else groups[state.section].orEmpty()
                item(key = "search-suggestion") {
                    LiquidSwap(state.result.suggestedQuery.takeIf { state.section == null },
                        label = "search-suggestion", motion = { _, _ -> LiquidTransition.Fade }, resize = true) { shown ->
                        shown?.let { suggestion ->
                            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp)) {
                                Text("Возможно, вы имели в виду: $suggestion", style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                BrandedTextButton(actions.searchOriginal, Modifier.heightIn(min = 48.dp)) { Text("Искать исходный запрос") }
                            }
                        }
                    }
                }
                item(key = "warning") {
                    LiquidSwap(state.result.warning, label = "search-warning",
                        motion = { _, _ -> LiquidTransition.Fade }, resize = true) { shown ->
                        shown?.let { warning ->
                            Column(Modifier.fillMaxWidth().glass().padding(horizontal = 12.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }) {
                                Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                BrandedTextButton(actions.retry, Modifier.heightIn(min = 48.dp)) { Text("Повторить поиск") }
                            }
                        }
                    }
                }
                if (state.lyricsOnly) {
                    searchRows(hits, row)
                } else if (state.section == null) {
                    val best = hits.firstOrNull()?.takeUnless { hit ->
                        val artist = (hit as? MusicSearchHit.Catalog)?.entry as? CatalogArtist
                        artist != null && artist.key in state.result.excludedBestArtistKeys
                    }
                    best?.let {
                        item(key = "best-heading") { LiquidListItem { LiquidSectionHeading("Лучший результат") } }
                    }
                    item(key = "best") {
                        LiquidSwap(best, Modifier.fillMaxWidth(), label = "search-best",
                            contentKey = { it?.rowKey() }, motion = { _, _ -> LiquidTransition.Fade }, resize = true) {
                            it?.let { hit -> row(hit, true) }
                        }
                    }
                    SearchSection.entries.forEach { section ->
                        val results = groups[section].orEmpty().filterNot { it == best }
                        val hasMore = section in state.result.moreSections
                        if (results.isNotEmpty() || hasMore) {
                            item(key = "heading:${section.name}") {
                                Box(liquidItemMotion().padding(top = 8.dp)) {
                                    val showMore = hasMore || results.size > section.previewSize
                                    LiquidSectionHeading(section.label, "Показать больше".takeIf { showMore }) {
                                        actions.showMore(section)
                                    }
                                }
                            }
                            searchRows(results.take(section.previewSize), row)
                        }
                    }
                } else {
                    searchRows(hits, row)
                    if (state.section in state.result.moreSections) item(key = "load-next-page") {
                        BrandedTextButton({ actions.loadMore(state.section) }, liquidItemMotion(), enabled = !state.result.busy) {
                            Text("Загрузить ещё")
                        }
                    }
                }
                item(key = "status") {
                    val status = when {
                        state.result.error != null -> SearchStatus.Error(state.result.error)
                        // Skeleton only when there is nothing to show yet; while refining
                        // a query the previous rows stay visible during the search.
                        state.result.busy && hits.isEmpty() -> SearchStatus.Loading
                        hits.isEmpty() && (if (state.section == null) state.result.moreSections.isEmpty()
                            else state.section !in state.result.moreSections) -> SearchStatus.Empty(state.section == null)
                        else -> null
                    }
                    LiquidSwap(status, Modifier.fillMaxWidth(), label = "search-status",
                        motion = { _, _ -> LiquidTransition.Fade }, resize = true) { shown ->
                        when (shown) {
                            is SearchStatus.Error -> EmptyState("Поиск не завершён", shown.message, "Повторить", actions.retry)
                            SearchStatus.Loading -> SearchSkeleton()
                            is SearchStatus.Empty -> EmptyState("Ничего не найдено",
                                when {
                                    state.lyricsOnly && !lyricsQueryIsSearchable(state.query.trim()) ->
                                        "Введите ещё несколько слов из песни."
                                    state.lyricsOnly && state.offline -> "В сохранённых текстах нет совпадений."
                                    state.lyricsOnly -> "Попробуйте другой фрагмент песни."
                                    shown.allSections -> "Попробуйте другое название, имя или строку песни."
                                    else -> "По этому запросу в разделе пока нет результатов."
                                })
                            null -> Unit
                        }
                    }
                }
            }
        }
    }
}

private sealed interface SearchStatus {
    data class Error(val message: String) : SearchStatus
    data object Loading : SearchStatus
    data class Empty(val allSections: Boolean) : SearchStatus
}

private fun MusicSearchHit.rowKey(): String = when (this) {
    is MusicSearchHit.Recording -> "track:${track.id}"
    is MusicSearchHit.Catalog -> "${section.name}:${entry.key}"
    is MusicSearchHit.Playlist -> "playlist:$source:$smart:$id"
}

private fun LazyListScope.searchRows(hits: List<MusicSearchHit>, row: @Composable (MusicSearchHit, Boolean) -> Unit) {
    items(
        hits,
        key = { it.rowKey() },
        contentType = { hit ->
            when (hit) {
                is MusicSearchHit.Recording -> if (hit.externalOnly) "recording-external" else "recording"
                is MusicSearchHit.Catalog -> "catalog"
                is MusicSearchHit.Playlist -> "playlist"
            }
        },
    ) { hit ->
        LiquidListItem { row(hit, false) }
    }
}

@Composable
private fun SearchField(query: String, actions: LiquidSearchActions, lyricsOnly: Boolean) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 52.dp)
            .clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .65f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f), shape)
            .padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AnimatedIcon(AppIcons.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(query, actions.query, modifier = Modifier.weight(1f).padding(vertical = 12.dp)
            .semantics { contentDescription = "Поиск музыки" }, maxLines = 3,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { actions.submit(query) }),
            decorationBox = { field ->
                Box {
                    if (query.isBlank()) Text(if (lyricsOnly) "Введите строку песни" else "Что хочешь послушать?", style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    field()
                }
            },
        )
        if (query.isNotEmpty()) BrandedIconButton({ actions.query("") }, contentDescription = "Очистить запрос") {
            AnimatedIcon(AppIcons.Close, null, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun LyricMatchExcerpt(evidence: LyricSearchEvidence) {
    val open = rememberExternalTrackPageOpener()
    val highlight = MaterialTheme.colorScheme.primary
    val fragment = remember(evidence, highlight) {
        buildAnnotatedString {
            append(evidence.fragment)
            for (range in evidence.highlights) {
                addStyle(SpanStyle(color = highlight, fontWeight = FontWeight.Bold), range.first, range.last + 1)
            }
        }
    }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        Text(fragment, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandedTextButton({ open(evidence.sourceUrl) }) { Text("Текст · ${evidence.source}") }
            val contributor = evidence.contributor
            if (contributor != null) {
                val url = evidence.contributorUrl
                if (url != null) BrandedTextButton({ open(url) }, Modifier.weight(1f, fill = false)) {
                    Text(contributor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else Text(contributor, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun LazyListScope.searchLanding(
    state: LiquidSearchState,
    actions: LiquidSearchActions,
    cover: @Composable (String, Modifier) -> Unit,
    onClearHistoryRequest: () -> Unit,
) {
    if (state.historyEntries.isNotEmpty() || state.history.isNotEmpty()) item(key = "history-heading", contentType = "heading") {
        LiquidSectionHeading("Недавно искали", "Очистить", onClearHistoryRequest)
    }
    if (state.historyEntries.isNotEmpty()) {
        items(state.historyEntries, key = { "history-entry:${it.dedupKey()}" }, contentType = { "history-entry" }) { entry ->
            HistoryEntryRow(
                entry, actions, cover, liquidItemMotion(),
                offline = state.offline,
                unavailableTrackIds = state.unavailableTrackIds,
                offlineReadyTrackIds = state.offlineReadyTrackIds,
            )
        }
    } else {
        items(state.history, key = { "history:$it" }, contentType = { "history-query" }) { query ->
            Row(liquidItemMotion().fillMaxWidth().heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 52.dp).clickable(role = Role.Button) { actions.submit(query) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AnimatedIcon(AppIcons.Clock, null, Modifier.padding(start = 6.dp).size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(query, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                BrandedIconButton({ actions.removeHistory(query) }, contentDescription = "Удалить запрос «$query»") {
                    AnimatedIcon(AppIcons.Close, null, Modifier.size(19.dp))
                }
            }
        }
    }
    if (state.discoveries.isNotEmpty()) item(key = "library-heading") {
        LiquidListItem { LiquidSectionHeading("Из вашей музыки") }
    }
    if (state.history.isEmpty() && state.historyEntries.isEmpty() && state.discoveries.isEmpty()) item(key = "search-hint") {
        SearchHint("Введите название трека, альбома, имя артиста или строку песни.")
    }
    val discoveries = state.discoveries.chunked(2)
    items(discoveries.size, key = { "discovery-row:$it" }, contentType = { "discovery-row" }) { index ->
        BoxWithConstraints(liquidItemMotion().fillMaxWidth().padding(bottom = 10.dp)) {
            val cardWidth = (maxWidth - 10.dp).coerceAtLeast(0.dp) / 2
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                discoveries[index].forEach { track ->
                    key(track.id) {
                        LiquidDiscoveryCard(track.title, track.coverUrl, liquidItemMotion().width(cardWidth),
                            { actions.openDiscovery(track) }, cover)
                    }
                }
            }
        }
    }
}

/**
 * One typed history row: queries keep the clock look, entities show their
 * cover, title and an artist · type · source subtitle. Tapping forwards the
 * whole entry to [LiquidSearchActions.onHistoryEntry] (which records it and
 * reopens it); removal forwards it to [LiquidSearchActions.removeHistoryEntry].
 */
@Composable
private fun HistoryEntryRow(
    entry: SearchHistoryEntry,
    actions: LiquidSearchActions,
    cover: @Composable (String, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    offline: Boolean = false,
    unavailableTrackIds: Set<String> = emptySet(),
    offlineReadyTrackIds: Set<String> = emptySet(),
) {
    val trackId = if (entry.kind == SearchHistoryKind.TRACK) entry.toTrack()?.id else null
    val unavailable = trackId != null && trackId in unavailableTrackIds
    val offlineBlocked = offline && entry.kind != SearchHistoryKind.QUERY &&
        entry.source.isNotBlank() && entry.source != "local" &&
        (entry.kind != SearchHistoryKind.TRACK || trackId !in offlineReadyTrackIds)
    val blocked = unavailable || offlineBlocked
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 52.dp)
            .graphicsLayer { alpha = if (blocked) 0.56f else 1f }
            .clickable(enabled = !blocked, role = Role.Button) { actions.onHistoryEntry(entry) }
            .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (entry.kind == SearchHistoryKind.QUERY) {
                AnimatedIcon(AppIcons.Clock, null, Modifier.padding(start = 6.dp).size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(entry.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            } else {
                cover(entry.artwork, Modifier.size(44.dp)
                    .clip(if (entry.kind == SearchHistoryKind.ARTIST) CircleShape else RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(entry.title, Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (entry.kind == SearchHistoryKind.ARTIST && entry.verified) VerifiedArtist(16.dp)
                    }
                    val typeLabel = when (entry.kind) {
                        SearchHistoryKind.TRACK -> "Трек"
                        SearchHistoryKind.ARTIST -> "Исполнитель"
                        SearchHistoryKind.ALBUM -> "Альбом"
                        SearchHistoryKind.PLAYLIST -> "Плейлист"
                        SearchHistoryKind.QUERY -> ""
                    }
                    val sourceLabel = when {
                        entry.kind == SearchHistoryKind.PLAYLIST && entry.smart -> "Умный плейлист"
                        entry.source.isNotBlank() -> CommonSourceUtils.sourceLabel(entry.source, entry.sourceId)
                        else -> ""
                    }
                    val statusNote = when {
                        unavailable -> "Недоступен"
                        offlineBlocked -> "Нужен интернет"
                        else -> null
                    }
                    val subtitle = listOfNotNull(entry.artist, typeLabel, sourceLabel, statusNote)
                        .filter(String::isNotBlank).joinToString(" · ")
                    if (subtitle.isNotBlank()) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        BrandedIconButton({ actions.removeHistoryEntry(entry) },
            contentDescription = "Удалить «${entry.title}»") {
            AnimatedIcon(AppIcons.Close, null, Modifier.size(19.dp))
        }
    }
}

@Composable
private fun SearchHint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))

@Composable
private fun SearchCatalogRow(
    hit: CatalogHit,
    promoted: Boolean,
    cover: @Composable (String, Modifier) -> Unit,
    offline: Boolean = false,
    artistVerdict: ArtistCatalogVerdict? = null,
    onOpen: () -> Unit,
) {
    val album = hit as? CatalogAlbum
    val detail = album?.let {
        val metadata = it.metadata()
        if (it.type == ReleaseType.ALBUM && it.trackCount != null) "Альбом · $metadata" else metadata
    }.orEmpty()
    val unavailable = (album?.availability == TrackAvailability.UNAVAILABLE) ||
        (hit is CatalogArtist && artistVerdict in setOf(ArtistCatalogVerdict.CONFIRMED_EMPTY, ArtistCatalogVerdict.INVALID_PAGE))
    val offlineBlocked = offline && hit.key.source != "local"
    val availabilityNote = when {
        hit is CatalogArtist && artistVerdict == ArtistCatalogVerdict.CONFIRMED_EMPTY -> "Нет доступных треков"
        unavailable -> "Недоступен"
        offlineBlocked -> "Нужен интернет"
        album?.availableTrackCount != null && album.trackCount != null && album.unavailableTrackCount > 0 ->
            "Доступно ${album.availableTrackCount} из ${album.trackCount}"
        else -> null
    }
    val shape = RoundedCornerShape(10.dp)
    val size = if (promoted) 64.dp else 48.dp
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(if (promoted) MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .72f)
            else androidx.compose.ui.graphics.Color.Transparent)
        .graphicsLayer { alpha = if (unavailable || offlineBlocked) 0.56f else 1f }
        .clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        cover(hit.artwork, Modifier.size(size).clip(if (hit is CatalogArtist) CircleShape else shape))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(hit.title, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Bold,
                    style = if (promoted) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (hit is CatalogArtist && hit.verified) VerifiedArtist(16.dp)
            }
            if (album != null && album.artistLabel.isNotBlank()) SearchCaption(album.artistLabel)
            SearchCaption(if (album == null) "Исполнитель · ${CommonSourceUtils.sourceLabel(hit.key.source)}" else if (detail.isNotBlank()) detail else "Релиз")
            availabilityNote?.let { note ->
                Text(note, style = MaterialTheme.typography.labelSmall,
                    color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AnimatedIcon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SearchCaption(text: String) = Text(text, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
private fun SearchSkeleton() {
    val shade = MaterialTheme.colorScheme.onSurface.copy(alpha = .09f)
    Column(Modifier.brandedShimmer().fillMaxWidth().semantics { contentDescription = "Ищем музыку" }.padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(3) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(46.dp).background(shade, RoundedCornerShape(9.dp)))
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.fillMaxWidth(.65f).height(12.dp).background(shade, CircleShape))
                    Box(Modifier.fillMaxWidth(.4f).height(9.dp).background(shade, CircleShape))
                }
            }
        }
    }
}
