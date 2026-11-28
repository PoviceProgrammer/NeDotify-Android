package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.style.BrandedReveal
import ru.nedotify.app.ui.style.brandedShimmer
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedTextButton

data class LiquidSearchState(
    val query: String = "",
    val section: SearchSection? = null,
    val result: SearchState = SearchState(),
    val history: List<String> = emptyList(),
    val offline: Boolean = false,
    val discoveries: List<Track> = emptyList(),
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
)

@Composable
fun LiquidSearchContent(
    state: LiquidSearchState,
    actions: LiquidSearchActions,
    modifier: Modifier = Modifier,
    cover: @Composable (String, Modifier) -> Unit = { url, mod -> Cover(url, mod) },
    listState: LazyListState = rememberLazyListState(),
    trackRow: (@Composable (Track, List<Track>, Boolean, String?, () -> Unit) -> Unit)? = null,
) {
    val groups = remember(state.result.hits) { state.result.hits.groupBy { it.section } }
    val queue = remember(state.result.hits) {
        state.result.hits.filterIsInstance<MusicSearchHit.Recording>()
            .filterNot { it.externalOnly || it.temporaryUnverified }.map { it.track }
    }
    val row: @Composable (MusicSearchHit, Boolean) -> Unit = { hit, promoted ->
        when (hit) {
            is MusicSearchHit.Recording -> {
                val status = when {
                    hit.lyricsMatch && hit.temporaryUnverified -> "Найдено по тексту песни · аудио не проверено"
                    hit.lyricsMatch -> "Найдено по тексту песни"
                    hit.temporaryUnverified -> "Доступность аудио не подтверждена"
                    else -> null
                }
                if (hit.externalOnly) {
                    ListItem(
                        headlineContent = { Text(hit.track.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            val sourceName = if (hit.track.source == "hitmos") "Hitmos" else "LMusic"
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
                    if (trackRow != null) trackRow(hit.track, queue, promoted, status, play)
                    else Column {
                        LiquidTrackListRow(hit.track, onPlay = play, onMore = null, cover = cover)
                        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            is MusicSearchHit.Catalog -> SearchCatalogRow(hit.entry, promoted, cover) { actions.openCatalog(hit.entry) }
        }
    }

    Column(modifier.fillMaxSize()) {
        SearchField(state.query, actions)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp + chromeBottomPadding()),
        ) {
            if (state.offline) item(key = "offline") {
                Text("Офлайн · музыка на устройстве", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            }
            if (state.query.isBlank() && state.section == null) {
                searchLanding(state, actions, cover)
            } else {
                val hits = if (state.section == null) state.result.hits else groups[state.section].orEmpty()
                // Status blocks stay composed and react to the flag itself, so scrolling a settled
                // list never replays their motion (BrandedReveal is a no-op in Classic).
                item(key = "search-suggestion") {
                    BrandedReveal(state.section == null && state.result.suggestedQuery != null) {
                        state.result.suggestedQuery?.let { suggestion ->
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
                    BrandedReveal(state.result.warning != null) {
                        state.result.warning?.let { warning ->
                            Column(Modifier.fillMaxWidth().glass().padding(horizontal = 12.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }) {
                                Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                BrandedTextButton(actions.retry, Modifier.heightIn(min = 48.dp)) { Text("Повторить поиск") }
                            }
                        }
                    }
                }
                if (state.section == null) {
                    val best = hits.firstOrNull()
                    best?.let {
                        item(key = "best-heading") { LiquidSectionHeading("Лучший результат") }
                        item(key = "best") { row(best, true) }
                    }
                    SearchSection.entries.forEach { section ->
                        val results = groups[section].orEmpty().filterNot { it == best }
                        if (results.isNotEmpty()) {
                            item(key = "heading:${section.name}") {
                                Box(Modifier.padding(top = 8.dp)) {
                                    LiquidSectionHeading(section.label, "Показать больше") { actions.showMore(section) }
                                }
                            }
                            searchRows(results.take(section.previewSize), row)
                        }
                    }
                } else {
                    searchRows(hits, row)
                }
                item(key = "status") {
                    Column {
                        BrandedReveal(state.result.busy) { SearchSkeleton() }
                        BrandedReveal(state.result.error != null) {
                            state.result.error?.let { error -> EmptyState("Поиск не завершён", error, "Повторить", actions.retry) }
                        }
                        BrandedReveal(!state.result.busy && state.result.error == null && hits.isEmpty()) {
                            if (!state.result.busy && state.result.error == null && hits.isEmpty()) {
                                EmptyState("Ничего не найдено", if (state.section == null) "Попробуйте другое название, имя или строку песни."
                                    else "По этому запросу в разделе пока нет результатов.")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.searchRows(hits: List<MusicSearchHit>, row: @Composable (MusicSearchHit, Boolean) -> Unit) {
    items(hits, key = { hit ->
        when (hit) {
            is MusicSearchHit.Recording -> "track:${hit.track.id}"
            is MusicSearchHit.Catalog -> "${hit.section.name}:${hit.entry.key}"
        }
    }) { hit ->
        Box(Modifier.animateItem(LiquidItemIn, LiquidPlacement, LiquidItemOut)) { row(hit, false) }
    }
}

@Composable
private fun SearchField(query: String, actions: LiquidSearchActions) {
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
                    if (query.isBlank()) Text("Что хочешь послушать?", style = MaterialTheme.typography.bodyLarge,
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

private fun LazyListScope.searchLanding(
    state: LiquidSearchState,
    actions: LiquidSearchActions,
    cover: @Composable (String, Modifier) -> Unit,
) {
    if (state.history.isNotEmpty()) item(key = "history-heading") {
        LiquidSectionHeading("Недавно искали", "Очистить", actions.clearHistory)
    }
    items(state.history, key = { "history:$it" }) { query ->
        Row(Modifier.animateItem(LiquidItemIn, LiquidPlacement, LiquidItemOut).fillMaxWidth().heightIn(min = 52.dp),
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
    if (state.discoveries.isNotEmpty()) item(key = "library-heading") { LiquidSectionHeading("Из вашей музыки") }
    if (state.history.isEmpty() && state.discoveries.isEmpty()) item(key = "search-hint") {
        SearchHint("Введите название трека, альбома, имя артиста или строку песни.")
    }
    items(state.discoveries.chunked(2), key = { "discovery:${it.first().id}" }) { pair ->
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            pair.forEach { track ->
                LiquidDiscoveryCard(track.title, track.coverUrl, Modifier.weight(1f), { actions.openDiscovery(track) }, cover)
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun SearchHint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))

@Composable
private fun SearchCatalogRow(hit: CatalogHit, promoted: Boolean, cover: @Composable (String, Modifier) -> Unit, onOpen: () -> Unit) {
    val album = hit as? CatalogAlbum
    val detail = album?.let {
        val metadata = it.metadata()
        if (it.type == ReleaseType.ALBUM && it.trackCount != null) "Альбом · $metadata" else metadata
    }.orEmpty()
    val shape = RoundedCornerShape(10.dp)
    val size = if (promoted) 64.dp else 48.dp
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(if (promoted) MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .72f)
            else androidx.compose.ui.graphics.Color.Transparent)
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
            SearchCaption(if (album == null) "Исполнитель · ${catalogSourceLabel(hit.key.source)}" else if (detail.isNotBlank()) detail else "Релиз")
        }
        AnimatedIcon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun catalogSourceLabel(source: String): String = when (source) {
    "spotify" -> "Spotify"
    "itunes" -> "iTunes"
    "soundcloud" -> "SoundCloud"
    "youtube" -> "YouTube Music"
    "deezer" -> "Deezer"
    else -> source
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
