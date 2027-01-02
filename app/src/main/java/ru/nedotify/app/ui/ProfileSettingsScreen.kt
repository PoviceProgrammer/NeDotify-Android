package ru.nedotify.app.ui

import android.content.ClipData
import android.content.Context
import android.os.Build
import android.os.Process
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nedotify.app.CrashReport
import ru.nedotify.app.R
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.LyricsLanguage
import ru.nedotify.app.data.LyricsTranslationSettings
import ru.nedotify.app.data.detail
import ru.nedotify.app.data.message
import ru.nedotify.app.player.PlaybackDiagnostics
import ru.nedotify.app.ui.state.ConnectionsViewModel
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.ProfileViewModel
import ru.nedotify.app.ui.state.SearchViewModel
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.state.TransfersViewModel
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.style.controls.LocalTopNotifications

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
    profile: ProfileViewModel? = null,
    playback: PlaybackConnection? = null,
    onBack: (() -> Unit)? = null,
    onOpenArtist: ((CatalogKey) -> Unit)? = null,
    showDockSetting: Boolean = false,
    showInnerScreenToggle: Boolean = false,
    screenRole: DisplayScreenRole = DisplayScreenRole.SINGLE,
    wideScreenNow: Boolean = false,
) {
    if (section == ProfileSection.YOUR_SOUND && profile != null && playback != null) {
        YourSoundScreen(
            model = profile,
            playback = playback,
            onBack = onBack ?: {},
            onOpenArtist = onOpenArtist ?: {},
        )
        return
    }
    if (section == ProfileSection.APPEARANCE) {
        val appearance by settings.appearance.collectAsStateWithLifecycle()
        val systemDark = isSystemInDarkTheme()
        AppearanceScreen(
            appearance = appearance,
            onMode = settings::mode,
            onAccent = { settings.accent(it, systemDark) },
            onTabStyle = settings::tabStyle,
            onShowPlatforms = settings::showPlatforms,
            onShowNavLabels = settings::navLabels,
            onFontFamily = settings::fontFamily,
            onFontSizeSp = settings::fontSizeSp,
            onGlass = settings::glass,
            onGlassTier = settings::glassTier,
            onGlassOpacity = settings::glassOpacity,
            onGlassBlurPx = settings::glassBlurPx,
            onBackgroundBlurPx = settings::backgroundBlurPx,
            onBackground = settings::background,
            onReduceMotion = settings::reduceMotion,
            onBack = onBack ?: {},
            onReset = settings::resetAppearance,
            showDockSetting = showDockSetting,
            showInnerScreenToggle = showInnerScreenToggle,
            screenRole = screenRole,
            wideScreenNow = wideScreenNow,
            onDockPlacement = settings::dockPlacement,
            onDockOnInnerScreen = settings::dockOnInnerScreen,
            onSwapDockBars = settings::swapDockBars,
        )
        return
    }
    if (section == ProfileSection.PLAYER) {
        PlayerSettingsScreen(
            settings = settings,
            playback = playback,
            onBack = onBack ?: {},
        )
        return
    }
    if (section == ProfileSection.MINI_PLAYER) {
        MiniPlayerSettingsScreen(
            settings = settings,
            playback = playback,
            onBack = onBack ?: {},
        )
        return
    }
    if (section == ProfileSection.GESTURES) {
        val gestures by settings.gestureSettings.collectAsStateWithLifecycle()
        val appearance by settings.appearance.collectAsStateWithLifecycle()
        GestureSettingsContent(
            settings = gestures,
            onSelect = settings::setGesture,
            miniPlayerScrub = appearance.miniPlayerScrub,
            onMiniPlayerScrub = settings::miniPlayerScrub,
        )
        return
    }
    if (section == ProfileSection.STORAGE) {
        CacheStorageScreen(
            settings = settings,
            downloads = downloads,
            onBack = onBack ?: {},
        )
        return
    }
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
    ProfilePage(keepAboveChrome = section == ProfileSection.PLAYBACK || section == ProfileSection.AUDIO) {
        when (section) {
            ProfileSection.GENERAL -> item {
                val appearance by settings.appearance.collectAsStateWithLifecycle()
                val resets by settings.pendingResets.collectAsStateWithLifecycle()
                val translation by settings.lyricsTranslationSettings.collectAsStateWithLifecycle()
                val context = LocalContext.current
                val clipboard = LocalClipboard.current
                val notifications = LocalTopNotifications.current
                val scope = rememberCoroutineScope()
                var copyingLogs by remember { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    ProfilePanel {
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            SettingSwitch("Режим производительности", "Убирает размытие и упрощает анимации",
                                appearance.reduceMotion, settings::reduceMotion)
                        }
                        if (onReopenWelcome != null) {
                            ProfileDivider()
                            ProfileRow("Пройти преднастройку заново", LiquidIcons.Settings, onClick = onReopenWelcome)
                        }
                        ProfileDivider()
                        ProfileRow(
                            title = if (copyingLogs) "Сбор логов…" else "Скопировать логи",
                            icon = AppIcons.Description,
                            hint = "Диагностика, последний сбой и журнал процесса",
                            endIcon = AppIcons.ContentCopy,
                            modifier = Modifier.testTag("copy-logs-row"),
                            onClick = {
                                if (!copyingLogs) {
                                    copyingLogs = true
                                    val appContext = context.applicationContext
                                    scope.launch {
                                        try {
                                            val text = withContext(Dispatchers.IO) { collectAppLogs(appContext) }
                                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("NeDotify logs", text)))
                                            if (notifications != null) {
                                                notifications.queue.showSnackbar("Логи скопированы")
                                            } else {
                                                Toast.makeText(appContext, "Логи скопированы", Toast.LENGTH_SHORT).show()
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            if (notifications != null) {
                                                notifications.queue.showSnackbar("Не удалось скопировать логи")
                                            } else {
                                                Toast.makeText(appContext, "Не удалось скопировать логи", Toast.LENGTH_SHORT).show()
                                            }
                                        } finally {
                                            copyingLogs = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                    LyricsTranslationSettingsSection(
                        settings = translation,
                        onAutoDetect = settings::setLyricsAutoDetectSource,
                        onSourceLanguage = settings::setLyricsSourceLanguage,
                        onTargetLanguage = settings::setLyricsTargetLanguage,
                    )
                    if (resets.isNotEmpty()) ProfileControlPanel {
                        resets.forEach { reset ->
                            Text(reset.message(), color = MaterialTheme.colorScheme.error)
                            ProfileNote(reset.detail())
                        }
                    }
                }
            }
            ProfileSection.PLAYBACK -> item {
                val value by settings.audioSettings.collectAsStateWithLifecycle()
                val appearance by settings.appearance.collectAsStateWithLifecycle()
                val failure by settings.audioFailure.collectAsStateWithLifecycle()
                PlaybackSettingsControls(value, settings::updateAudio, appearance.lyricsAutoScroll, settings::lyricsAutoScroll, failure)
            }
            ProfileSection.AUDIO -> item {
                val value by settings.audioSettings.collectAsStateWithLifecycle()
                val status by settings.audioStatus.collectAsStateWithLifecycle()
                val failure by settings.audioFailure.collectAsStateWithLifecycle()
                AudioOutputSettingsControls(value, settings::updateAudio, status, failure,
                    settings::previewEqualizerBand, settings::saveEqualizerBand, settings::cancelEqualizerPreview)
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
            ProfileSection.APPEARANCE, ProfileSection.PLAYER, ProfileSection.MINI_PLAYER, ProfileSection.GESTURES, ProfileSection.STORAGE, ProfileSection.YOUR_SOUND, ProfileSection.PLAYLIST_IMPORT, ProfileSection.WAVE_BLOCKED -> Unit
        }
    }
}

@Composable
internal fun LyricsTranslationSettingsSection(
    settings: LyricsTranslationSettings,
    onAutoDetect: (Boolean) -> Unit,
    onSourceLanguage: (LyricsLanguage) -> Unit,
    onTargetLanguage: (LyricsLanguage) -> Unit,
) {
    Column(Modifier.testTag("lyrics-translation-settings"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SoundSettingsCaption(stringResource(R.string.lyrics_translation_section_title), Modifier.padding(horizontal = 16.dp))
        SoundSettingsCard(verticalPadding = 4.dp) {
            SettingSwitch(
                stringResource(R.string.lyrics_translation_auto_detect_title),
                stringResource(R.string.lyrics_translation_auto_detect_subtitle),
                settings.autoDetectSource,
                onAutoDetect,
            )
            SoundSettingsDivider()
            LyricsLanguagePickerRow(
                title = stringResource(R.string.lyrics_translation_source_title),
                subtitle = stringResource(
                    if (settings.autoDetectSource) R.string.lyrics_translation_source_subtitle_auto
                    else R.string.lyrics_translation_source_subtitle_manual,
                ),
                selected = settings.sourceLanguage,
                enabled = !settings.autoDetectSource,
                tag = "lyrics-source-language",
                onSelect = onSourceLanguage,
            )
            SoundSettingsDivider()
            LyricsLanguagePickerRow(
                title = stringResource(R.string.lyrics_translation_target_title),
                subtitle = stringResource(R.string.lyrics_translation_target_subtitle),
                selected = settings.targetLanguage,
                enabled = true,
                tag = "lyrics-target-language",
                onSelect = onTargetLanguage,
            )
        }
    }
}

@Composable
private fun LyricsLanguagePickerRow(
    title: String,
    subtitle: String,
    selected: LyricsLanguage,
    enabled: Boolean,
    tag: String,
    onSelect: (LyricsLanguage) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).alpha(if (enabled) 1f else .52f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box {
            Row(
                Modifier.heightIn(min = 48.dp).widthIn(max = 176.dp).clip(CircleShape).testTag(tag)
                    .clickable(enabled = enabled, role = Role.Button, onClick = { expanded = true })
                    .padding(vertical = 6.dp)
                    .background(colors.surfaceContainerHigh, CircleShape)
                    .border(1.dp, colors.outlineVariant.copy(alpha = .60f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    selected.label,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AnimatedIcon(AppIcons.KeyboardArrowDown, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
            LiquidMenu(expanded, { expanded = false }) {
                LyricsLanguage.entries.forEach { language ->
                    LiquidMenuAction(
                        language.label,
                        {
                            expanded = false
                            if (language != selected) onSelect(language)
                        },
                        if (language == selected) AppIcons.Check else null,
                        closeOnClick = true,
                    )
                }
            }
        }
    }
}

private fun collectAppLogs(context: Context): String {
    val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val version = pkgInfo?.let { "${it.versionName} (${it.longVersionCode})" } ?: "unknown"
    val crashTrace = CrashReport.trace ?: CrashReport.readPersisted(context)
    val playbackDump = PlaybackDiagnostics.dump()
    val logcat = runCatching {
        val process = ProcessBuilder(
            "logcat", "-d", "-t", "300", "-v", "threadtime", "--pid=${Process.myPid()}",
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        output.trim()
    }.getOrDefault("")

    return buildString {
        appendLine("=== NeDotify Logs ===")
        appendLine("Package: ${context.packageName}")
        appendLine("Version: $version")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("PID: ${Process.myPid()}")
        appendLine()
        appendLine("=== Last Crash ===")
        appendLine(crashTrace?.takeIf { it.isNotBlank() } ?: "(none)")
        appendLine()
        appendLine("=== Playback Diagnostics ===")
        appendLine(playbackDump.takeIf { it.isNotBlank() } ?: "(empty or disabled)")
        appendLine()
        appendLine("=== Process Logcat (last 300 lines) ===")
        appendLine(logcat.takeIf { it.isNotBlank() } ?: "(unavailable)")
    }
}
