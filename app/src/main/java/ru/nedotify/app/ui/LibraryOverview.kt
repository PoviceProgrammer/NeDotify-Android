package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    header: @Composable () -> Unit = {},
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
                            CategoryLink(category, Modifier.weight(1f)) { onSection(category.filter) }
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
                        IconButton(create, Modifier.size(48.dp)) { Icon(AppIcons.Plus, "Создать плейлист") }
                    }
                }
            }
            items(playlists.take(5), key = { "preview:${it.id}" }) { playlist ->
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
                    .clickable(role = Role.Button, onClickLabel = "Открыть плейлист ${playlist.title}") { onOpenPlaylist(playlist.id) }
                    .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    cover(playlist.coverUrl, Modifier.size(44.dp))
                    Column(Modifier.weight(1f)) {
                        Text(playlist.title, style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(trackCountLabel(playlist.trackCount), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (onCreate != null && playlists.isEmpty()) item(key = "no-playlists") {
                Text("Здесь появятся ваши плейлисты", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CategoryLink(category: LibraryCategory, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
        .background(colors.surface).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(category.icon, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Text(category.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        Icon(AppIcons.Chevron, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
    }
}
