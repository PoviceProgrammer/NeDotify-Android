package ru.nedotify.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.detail
import ru.nedotify.app.data.message
import ru.nedotify.app.ui.state.ConnectionsViewModel
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.SearchViewModel
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.state.TransfersViewModel
import ru.nedotify.app.ui.style.controls.BrandedTextButton

@Composable
internal fun ProfileSettingsScreen(
    section: ProfileSection,
    settings: SettingsViewModel,
    connections: ConnectionsViewModel,
    transfers: TransfersViewModel,
    downloads: DownloadsViewModel,
    search: SearchViewModel,
    onImport: () -> Unit,
    onScan: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    backupPickerOpen: Boolean,
    onImportDesktop: (String) -> Unit,
    onReopenWelcome: (() -> Unit)?,
    onLicenses: () -> Unit,
    library: LibraryViewModel,
    onOpenPlaylist: ((String) -> Unit)? = null,
    onBackFromImport: (() -> Unit)? = null,
) {
    if (section == ProfileSection.PLAYLIST_IMPORT) {
        PlaylistLinkImport(connections, onOpenPlaylist = onOpenPlaylist, onBack = onBackFromImport)
        return
    }
    if (section == ProfileSection.WAVE_BLOCKED) {
        val blocked by library.waveBlocked.collectAsStateWithLifecycle()
        ProfilePage {
            if (blocked.isEmpty()) item {
                Text("В Моей волне пока нет заблокированных треков",
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(blocked, key = { it.id }) { recording ->
                ProfilePanel {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(recording.title, style = MaterialTheme.typography.titleMedium)
                        Text(recording.artist, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        BrandedTextButton({ library.undoWaveDislike(recording.id) }) { Text("Снять блокировку") }
                    }
                }
            }
        }
        return
    }
    ProfilePage {
        when (section) {
            ProfileSection.GENERAL -> item {
                val appearance by settings.appearance.collectAsStateWithLifecycle()
                val resets by settings.pendingResets.collectAsStateWithLifecycle()
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ProfilePanel {
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            SettingSwitch("Режим производительности", "Убирает размытие и упрощает анимации",
                                appearance.reduceMotion, settings::reduceMotion)
                        }
                        if (onReopenWelcome != null) {
                            ProfileDivider()
                            ProfileRow("Пройти преднастройку заново", LiquidIcons.Settings, onClick = onReopenWelcome)
                        }
                    }
                    if (resets.isNotEmpty()) ProfileControlPanel {
                        resets.forEach { reset ->
                            Text(reset.message(), color = MaterialTheme.colorScheme.error)
                            ProfileNote(reset.detail())
                        }
                    }
                }
            }
            ProfileSection.AUDIO, ProfileSection.PLAYBACK, ProfileSection.STORAGE -> {
                item {
                    val settingsValue by settings.audioSettings.collectAsStateWithLifecycle()
                    val status by settings.audioStatus.collectAsStateWithLifecycle()
                    val failure by settings.audioFailure.collectAsStateWithLifecycle()
                    AudioControls(settingsValue, settings::updateAudio, status, failure, section)
                }
                if (section == ProfileSection.PLAYBACK) item {
                    val appearance by settings.appearance.collectAsStateWithLifecycle()
                    ProfilePanel {
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            SettingSwitch("Следовать тексту песни", "Прокручивать текст к текущей строке",
                                appearance.lyricsAutoScroll, settings::lyricsAutoScroll)
                        }
                    }
                }
                if (section == ProfileSection.STORAGE) {
                    item {
                        ProfileControlPanel {
                            Text("Кэш текстов песен", style = MaterialTheme.typography.titleMedium)
                            ProfileNote("Текст загружается при открытии вкладки. Сохранённые тексты доступны офлайн, пока Android не очистит кэш.")
                        }
                    }
                    item {
                        ProfileControlPanel {
                            Text("Скачанная музыка", style = MaterialTheme.typography.titleMedium)
                            DownloadsSummary(downloads)
                        }
                    }
                }
            }
            ProfileSection.APPEARANCE -> item {
                val appearance by settings.appearance.collectAsStateWithLifecycle()
                val systemDark = isSystemInDarkTheme()
                ProfileControlPanel {
                    ThemeControls(appearance, settings::mode) { settings.accent(it, systemDark) }
                }
            }
            ProfileSection.GLASS -> item {
                val appearance by settings.appearance.collectAsStateWithLifecycle()
                ProfileControlPanel {
                    GlassControls(appearance, settings::glass, settings::background, compact = true)
                }
            }
            ProfileSection.SERVICES -> {
                item {
                    val status by connections.connections.collectAsStateWithLifecycle()
                    ConnectionsControls(status, connections::configureSpotify, connections::beginSpotifyLogin,
                        connections::saveYandexToken, connections::logoutProvider, connections::openCatalog,
                        connections::configureLastFm, connections.credentialDraft, compact = true)
                }
                item { CatalogImportSummary(connections, compact = true) }
            }
            ProfileSection.LOCAL_MUSIC -> {
                item {
                    val appearance by settings.appearance.collectAsStateWithLifecycle()
                    ProfilePanel {
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            SettingSwitch("Офлайн-режим", "Поиск в библиотеке и воспроизведение файлов и завершённых загрузок",
                                appearance.offline, settings::offline)
                        }
                        ProfileDivider()
                        ProfileRow("Выбрать аудиофайлы", LiquidIcons.FolderOpen, onClick = onImport)
                        ProfileDivider(44.dp)
                        ProfileRow("Найти музыку на устройстве", LiquidIcons.Device, onClick = onScan)
                    }
                }
                item { LocalScanProgress(transfers, compact = true) }
            }
            ProfileSection.TRANSFERS -> {
                item {
                    val busy by transfers.backupBusy.collectAsStateWithLifecycle()
                    val status by transfers.backupStatus.collectAsStateWithLifecycle()
                    val error by transfers.backupError.collectAsStateWithLifecycle()
                    BackupControls(busy, status, error, backupPickerOpen, onExportBackup, onImportBackup, compact = true)
                }
                item {
                    val busy by transfers.backupBusy.collectAsStateWithLifecycle()
                    DesktopImportControls(busy || backupPickerOpen, onImportDesktop, compact = true)
                }
            }
            ProfileSection.PRIVACY -> item { SearchPrivacyControls(search, compact = true) }
            ProfileSection.ABOUT -> item { ProfileAboutContent(onLicenses) }
            ProfileSection.PLAYLIST_IMPORT, ProfileSection.WAVE_BLOCKED -> Unit
        }
    }
}
