package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import java.text.NumberFormat
import ru.nedotify.app.data.ListeningSummary
import ru.nedotify.app.data.artworkModel
import ru.nedotify.app.ui.state.ProfileViewModel
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedTextButton

private val profileGroups = listOf(
    "Приложение" to listOf(ProfileSection.GENERAL, ProfileSection.AUDIO, ProfileSection.PLAYBACK, ProfileSection.STORAGE),
    "Интерфейс" to listOf(ProfileSection.APPEARANCE, ProfileSection.PLAYER, ProfileSection.MINI_PLAYER, ProfileSection.GESTURES),
    "Музыка и библиотека" to listOf(ProfileSection.YOUR_SOUND, ProfileSection.SERVICES, ProfileSection.PLAYLIST_IMPORT,
        ProfileSection.LOCAL_MUSIC, ProfileSection.TRANSFERS, ProfileSection.WAVE_BLOCKED),
    "Прочее" to listOf(ProfileSection.PRIVACY, ProfileSection.ABOUT),
)

private val ProfileSection.icon: ImageVector
    get() = when (this) {
        ProfileSection.GENERAL -> LiquidIcons.Settings
        ProfileSection.AUDIO -> LiquidIcons.Soundwave
        ProfileSection.PLAYBACK -> LiquidIcons.Play
        ProfileSection.STORAGE -> LiquidIcons.ProfileStorage
        ProfileSection.APPEARANCE -> LiquidIcons.ProfileAppearance
        ProfileSection.PLAYER -> LiquidIcons.ProfilePanels
        ProfileSection.MINI_PLAYER -> LiquidIcons.ProfilePanels
        ProfileSection.GESTURES -> LiquidIcons.Settings
        ProfileSection.GLASS -> LiquidIcons.ProfilePanels
        ProfileSection.YOUR_SOUND -> LiquidIcons.Wave
        ProfileSection.SERVICES -> LiquidIcons.Music
        ProfileSection.PLAYLIST_IMPORT -> LiquidIcons.PlaylistPlay
        ProfileSection.LOCAL_MUSIC -> LiquidIcons.FolderOpen
        ProfileSection.TRANSFERS -> LiquidIcons.ProfileTransfers
        ProfileSection.WAVE_BLOCKED -> AppIcons.Hide
        ProfileSection.PRIVACY -> LiquidIcons.ProfilePrivacy
        ProfileSection.ABOUT -> LiquidIcons.ProfileInfo
    }

@Composable
internal fun BrandedProfileScreen(
    model: ProfileViewModel,
    onSection: (ProfileSection) -> Unit,
    onStats: () -> Unit,
    onMonthly: () -> Unit,
) {
    val profile by model.profile.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    ProfilePage {
        item(key = "identity") {
            ProfilePanel {
                val colors = MaterialTheme.colorScheme
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .clickable(role = Role.Button, onClickLabel = "Редактировать профиль") { editing = true }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(colors.surfaceContainerHighest),
                        contentAlignment = Alignment.Center) {
                        LiquidSwap(profile.avatarUri, Modifier.fillMaxSize(), label = "profile-avatar",
                            motion = { _, _ -> LiquidTransition.Fade }) { avatar ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                AnimatedIcon(LiquidIcons.Person, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant)
                                if (avatar.isNotBlank()) {
                                    AsyncImage(artworkModel(avatar, false), "Фото профиля",
                                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(profile.bio.ifBlank { "Локальный профиль" }, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    AnimatedIcon(AppIcons.Edit, "Редактировать профиль", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
                ProfileDivider()
                ProfileListeningSummary(model)
                ProfileDivider()
                ProfileRow("Итоги месяца", LiquidIcons.Music, onClick = onMonthly)
                ProfileDivider()
                ProfileRow("Подробная статистика", LiquidIcons.ProfileChart, onClick = onStats)
            }
        }
        profileSettingsItems(onSection)
    }
    if (editing) EditProfileDialog(model, profile, showPhotoActions = true) { editing = false }
}

internal fun LazyListScope.profileSettingsItems(onSection: (ProfileSection) -> Unit) {
    profileGroups.forEach { (label, sections) ->
        item(key = label) {
            val colors = MaterialTheme.colorScheme
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, Modifier.padding(horizontal = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                        .background(lerp(colors.background, colors.onBackground, .065f)),
                ) {
                    sections.forEach { section ->
                        ProfileRow(section.title, section.icon, hint = section.subtitle, modifier = Modifier.heightIn(min = 56.dp)) {
                            onSection(section)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileListeningSummary(model: ProfileViewModel) {
    val summary by model.listeningSummary.collectAsStateWithLifecycle()
    val result = summary
    LiquidSwap(result, Modifier.fillMaxWidth(), label = "profile-summary",
        motion = { _, _ -> LiquidTransition.Fade }) { result ->
    when {
        result == null -> Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileNote("Загружаем статистику")
            BrandedLinearProgress(null, Modifier.fillMaxWidth())
        }
        result.isFailure -> Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            ProfileNote("Статистика недоступна")
            BrandedTextButton(model::retryListeningSummary) { Text("Повторить") }
        }
        else -> ProfileListeningNumbers(result.getOrThrow())
    }
    }
}

@Composable
private fun ProfileListeningNumbers(summary: ListeningSummary) {
    val format = remember { NumberFormat.getIntegerInstance() }
    val time = if (summary.totalMs in 1..59_999) "< 1 мин" else listeningTime(summary.totalMs)
    val numbers = listOf("Прослушано" to time, "Треков" to format.format(summary.uniqueTracks),
        "Исполнителей" to format.format(summary.uniqueArtists))
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileNote("За всё время")
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 252.dp || LocalDensity.current.fontScale >= 1.5f) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    numbers.forEach { (label, value) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    numbers.forEach { (label, value) ->
                        Column(Modifier.weight(1f)) {
                            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold)
                            ProfileNote(label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProfilePage(
    modifier: Modifier = Modifier,
    keepAboveChrome: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val bottomPadding = chromeBottomPadding()
    Box(modifier.fillMaxSize().padding(bottom = if (keepAboveChrome) bottomPadding else 0.dp),
        contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp,
                bottom = if (keepAboveChrome) 24.dp else 24.dp + bottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
internal fun ProfilePanel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer), content = content)
}

@Composable
internal fun ProfileControlPanel(content: @Composable ColumnScope.() -> Unit) {
    ProfilePanel {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun ProfileDivider(inset: androidx.compose.ui.unit.Dp = 12.dp) {
    HorizontalDivider(Modifier.padding(start = inset, end = 12.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
}

@Composable
internal fun ProfileRow(
    title: String,
    icon: ImageVector,
    hint: String? = null,
    endIcon: ImageVector = LiquidIcons.Chevron,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AnimatedIcon(icon, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            val label = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
            if (LocalDensity.current.fontScale >= 1.6f && title.none(Char::isWhitespace)) {
                Text(title, style = label, maxLines = 1, autoSize = sonethHeadingAutoSize(label.fontSize, 11.sp),
                    overflow = TextOverflow.Ellipsis)
            } else Text(title, style = label)
            if (hint != null) ProfileNote(hint)
        }
        AnimatedIcon(endIcon, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
internal fun ProfileNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
