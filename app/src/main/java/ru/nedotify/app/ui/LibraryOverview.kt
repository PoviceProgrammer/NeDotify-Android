package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private enum class LibraryCategory(val filter: String, val title: String, val description: String, val accent: Color) {
    PLAYLISTS("playlists", "Плейлисты", "Ваши плейлисты", Color(0xFF7FAEFF)),
    FAVORITES("favorites", "Любимое", "Понравившаяся музыка", Color(0xFFE79AC5)),
    OFFLINE("downloads", "Офлайн", "Доступно без интернета", Color(0xFF6ECFC7)),
    SMART("smart", "Умные", "Автоматические плейлисты", Color(0xFFAB91F9)),
    FILES("local", "Файлы", "Ваша музыка на устройстве", Color(0xFF95B4E6));

    val icon: ImageVector get() = when (this) {
        PLAYLISTS -> LiquidIcons.Music
        FAVORITES -> LiquidIcons.Favorite
        OFFLINE -> LiquidIcons.Download
        SMART -> Icons.Outlined.AutoAwesome
        FILES -> Icons.Outlined.FolderOpen
    }
}

internal fun librarySectionTitle(filter: String): String =
    LibraryCategory.entries.firstOrNull { it.filter == filter }?.title ?: if (filter == "all") "Треки" else "Библиотека"

@Composable
internal fun LibraryOverview(onSection: (String) -> Unit, header: @Composable () -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val columns = if (maxWidth < 290.dp || LocalDensity.current.fontScale >= 1.6f) 1 else 2
        Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 34.dp, bottom = 24.dp + LocalDockBottomPadding.current),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            header()
            LibraryCategory.entries.dropLast(1).chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    row.forEach { category ->
                        CategoryCard(category, Modifier.weight(1f).fillMaxHeight()) { onSection(category.filter) }
                    }
                }
            }
            CategoryCard(LibraryCategory.FILES, Modifier.fillMaxWidth()) { onSection(LibraryCategory.FILES.filter) }
        }
    }
}

@Composable
private fun CategoryCard(category: LibraryCategory, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(22.dp)
    val surface = Brush.linearGradient(listOf(
        lerp(colors.surfaceContainerHigh, category.accent, .14f).copy(alpha = .91f),
        colors.surface.copy(alpha = .77f), colors.surfaceContainer.copy(alpha = .9f)))
    Column(modifier.heightIn(min = 154.dp).clip(shape).background(surface)
        .liquidRibbon(category.accent, .63f).border(1.dp, lerp(colors.outlineVariant, category.accent, .27f), shape)
        .clickable(role = Role.Button, onClick = onClick).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(49.dp).clip(RoundedCornerShape(15.dp))
            .background(lerp(colors.surfaceContainerHighest, category.accent, .12f)), contentAlignment = Alignment.Center) {
            Icon(category.icon, null, Modifier.size(27.dp), tint = colors.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(category.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text(category.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(LiquidIcons.Chevron, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
        }
    }
}
