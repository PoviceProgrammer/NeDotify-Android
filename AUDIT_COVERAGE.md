# Карта покрытия аудита (`NeDotify_Android`)

**Объект:** `NeDotify_Android` (Liquid Music v3.2.1, `ru.nedotify.app`, `minSdk=31`, `compileSdk=37`, `targetSdk=37`, `HEAD=6aeb1f4`)  
**Дата проведения аудита:** 2026-12-02

---

## 1. Периметр аудита и исключённые компоненты

| Область репозитория | Статус в аудите | Прямой подсчёт на диске | Примечание |
|---|---|---|---|
| `NeDotify_Android/app/src/main/java` | **Включено (100% снимка)** | **203** `.kt` файла *(75 в `data/`)* | Аудированный снимок фаз 0–2 (`2026-12-01`–`2026-12-02` до `12:48Z`); 4 пост-аудитных `Home*.kt` — вне снимка |
| `NeDotify_Android/app/src/main/res` + `AndroidManifest.xml` | **Включено (100%)** | **14** res-файлов + 1 манифест | Включая `drawable/`, `values/`, `values-night/`, `xml/` |
| `NeDotify_Android/app/src/main/assets` | **Включено (100%)** | **30** файлов | `licenses/` (9) + `onboarding-artists/` (20 `.jpg` + `sources.json`) |
| `NeDotify_Android/app/schemas` | **Включено (100% снимка)** | **6** файлов | Схемы Room `1.json`..`6.json` для `LibraryDatabase` (внешняя `7.json` от `12:51:44Z` — вне снимка) |
| `NeDotify_Android/app/src/debug` | **Проверено** | **7** файлов (5 `.kt` + manifest + xml) | Debug-галерея и debug OAuth-конфигурация |
| `NeDotify_Android/app/src/test/java` | **Включено (базовый снимок)** | **112** `.kt` файлов *(67 в `data/`)* | Выполнено **110** сьютов (**835** тестов) + 2 файла без XML; пост-аудитные `Home*` от `12:48Z+` — вне снимка |
| `NeDotify_Android/app/src/androidTest/java` | **Скомпилировано, не запущено** | **45** `.kt` файлов | Блокировано: `emulator-5554 offline` |
| `NeDotify_Linux` | **Исключено (§ 1)** | — | Не модифицировалось и не аудировалось |
| `NeDotify_Windows` | **Исключено (§ 1)** | — | Не модифицировалось и не аудировалось |
| `NeDLP` | **Исключено (§ 1)** | — | Замороженный legacy/вспомогательный компонент |

> **Примечание о конкурентных изменениях после `2026-12-02T12:48Z` (вне снимка / не аудировались):** во время финализации отчётов после завершения фаз 0–2 и диагностики внешние конкурентные правки в рабочей копии создали 4 новых файла в `main/data/` (`HomeCandidates.kt`, `HomeShelfCache.kt`, `HomeRanking.kt`, `HomeTaste.kt`), 5 новых тестовых/фикстурных файлов в `test/data/` (`HomeRankingFixture.kt`, `HomeRankingBaselineTest.kt`, `HomeRankingTest.kt`, `HomeTasteTest.kt`, `HomeDiscoveryPipelineTest.kt`) и схему Room `7.json`. Эти файлы **не входят в аудированный и протестированный снимок (`203` main / `112` unit test / `45` androidTest / `5` debug / `6` схем Room) и не аудировались** (см. § 7, п. 5).

---

## 2. Полная инвентаризация основного исходного кода (аудированный снимок: `app/src/main/java` — 203 файла + `debug` — 5 файлов)

### 2.1. Точка входа, приложение и crash-отладка (3 файла)
1. `NeDotifyApp.kt`
2. `MainActivity.kt`
3. `CrashReport.kt`

### 2.2. Слой данных, БД, сеть, источники, рекомендации, тексты, резервное копирование (`data/` — 75 файлов)
4. `data/AllocationGuard.kt`
5. `data/AudioSettings.kt`
6. `data/AudioSettingsStore.kt`
7. `data/AuthPkce.kt`
8. `data/BackgroundSetupWorkers.kt`
9. `data/BackupCodec.kt`
10. `data/BackupExport.kt`
11. `data/BackupMerge.kt`
12. `data/BackupRestore.kt`
13. `data/CatalogImportController.kt`
14. `data/CatalogMatcher.kt`
15. `data/CatalogProviders.kt`
16. `data/DesktopLibraryConverter.kt`
17. `data/DesktopLibraryImport.kt`
18. `data/DesktopRows.kt`
19. `data/DiscoveryController.kt`
20. `data/DiscoveryEngine.kt`
21. `data/DownloadResolution.kt`
22. `data/ExtraTrackSources.kt`
23. `data/FavoriteArtists.kt`
24. `data/ImageHttp.kt`
25. `data/JsonText.kt`
26. `data/LibraryBackupStorage.kt`
27. `data/LibraryRepository.kt`
28. `data/LibraryWrites.kt`
29. `data/ListeningReports.kt`
30. `data/LocalAudioMetadata.kt`
31. `data/LocalImportBatch.kt`
32. `data/LocalImportTitle.kt`
33. `data/LyricsCascade.kt`
34. `data/LyricsClient.kt`
35. `data/LyricsData.kt`
36. `data/LyricsDiskCache.kt`
37. `data/LyricsSearch.kt`
38. `data/MediaHttp.kt`
39. `data/MediaIdentity.kt`
40. `data/MediaStatus.kt`
41. `data/MediaUrlPolicy.kt`
42. `data/Models.kt`
43. `data/Mp3StreamDuration.kt`
44. `data/MusicCatalog.kt`
45. `data/MusicCatalogRepository.kt`
46. `data/MusicSearch.kt`
47. `data/OnlineSource.kt`
48. `data/PlaylistLinkImporter.kt`
49. `data/PlaylistTextAndFileParser.kt`
50. `data/Preferences.kt`
51. `data/PreferencesLayer.kt`
52. `data/ProfileSettings.kt`
53. `data/ProviderAuth.kt`
54. `data/ProviderConnections.kt`
55. `data/ProviderHttp.kt`
56. `data/ProviderPayload.kt`
57. `data/QueueSnapshotCodec.kt`
58. `data/ReportArtists.kt`
59. `data/ResolutionCascade.kt`
60. `data/ResolutionIdentity.kt`
61. `data/RiffDiscovery.kt`
62. `data/SearchAggregate.kt`
63. `data/SearchEditDistance.kt`
64. `data/SearchProviderBudget.kt`
65. `data/SecureProviderStore.kt`
66. `data/SignedUrlExpiry.kt`
67. `data/SmartRules.kt`
68. `data/SmartSearchRanker.kt`
69. `data/SmartSearchText.kt`
70. `data/SoundCloudCatalog.kt`
71. `data/SourceDeadline.kt`
72. `data/SourceJson.kt`
73. `data/Sources.kt`
74. `data/StreamCache.kt`
75. `data/VkGuestAudioUrl.kt`
76. `data/VkPlaylistClient.kt`
77. `data/YandexDownloadInfo.kt`
78. `data/YouTubeCatalog.kt`

### 2.3. Подсистема загрузок и экспорта аудио (`downloads/` — 14 файлов)
79. `downloads/AudioFileExporter.kt`
80. `downloads/AudioFileTags.kt`
81. `downloads/DownloadGate.kt`
82. `downloads/DownloadKeys.kt`
83. `downloads/DownloadPolicy.kt`
84. `downloads/Downloads.kt`
85. `downloads/DownloadStorage.kt`
86. `downloads/ExportAudioWorker.kt`
87. `downloads/HlsAudioVerification.kt`
88. `downloads/MediaResponseStatus.kt`
89. `downloads/OfflineSources.kt`
90. `downloads/ProgressiveAudioVerification.kt`
91. `downloads/ProgressiveDownloadHttp.kt`
92. `downloads/TrackDownloadWorker.kt`

### 2.4. Подсистема воспроизведения и аудиодвижка (`player/` — 31 файл)
93. `player/AsyncAudioEffectsController.kt`
94. `player/AudioRuntime.kt`
95. `player/CoilBitmapLoader.kt`
96. `player/CrossfadePolicy.kt`
97. `player/DualDeckPlayer.kt`
98. `player/ListeningClock.kt`
99. `player/ListeningHistory.kt`
100. `player/MediaButtonPlay.kt`
101. `player/OemIslandCompatibility.kt`
102. `player/OfflinePlaybackCommand.kt`
103. `player/OriginIslandExperimentalAdapter.kt`
104. `player/OutputGain.kt`
105. `player/PendingSelectionGate.kt`
106. `player/PlaybackDataSource.kt`
107. `player/PlaybackDiagnostics.kt`
108. `player/PlaybackFocusState.kt`
109. `player/PlaybackForegroundController.kt`
110. `player/PlaybackMutation.kt`
111. `player/PlaybackRefusal.kt`
112. `player/PlaybackService.kt`
113. `player/PlaybackStartIntent.kt`
114. `player/QueueBoundary.kt`
115. `player/QueueCheckpoint.kt`
116. `player/QueueCheckpointListener.kt`
117. `player/QueueSelection.kt`
118. `player/ResolvingMediaSource.kt`
119. `player/SessionAccessPolicy.kt`
120. `player/SessionPlayerBridge.kt`
121. `player/SonethMediaNotificationProvider.kt`
122. `player/StreamingCacheEvictor.kt`
123. `player/TrackMediaItems.kt`

### 2.5. ViewModel и контроллеры состояния (`ui/state/` — 14 файлов)
124. `ui/state/ConnectionsViewModel.kt`
125. `ui/state/DownloadsViewModel.kt`
126. `ui/state/FeatureViewModel.kt`
127. `ui/state/HomeViewModel.kt`
128. `ui/state/LibraryViewModel.kt`
129. `ui/state/LyricsViewModel.kt`
130. `ui/state/PlaybackConnection.kt`
131. `ui/state/ProfileViewModel.kt`
132. `ui/state/SearchRequestController.kt`
133. `ui/state/SearchViewModel.kt`
134. `ui/state/SettingsViewModel.kt`
135. `ui/state/TransfersViewModel.kt`
136. `ui/state/UiEvents.kt`
137. `ui/state/WelcomeViewModel.kt`

### 2.6. UI, дизайн-система, экраны, компоненты, стили и токены (`ui/`, `ui/style/`, `ui/tokens/` — 66 файлов)
138. `ui/AnimatedIcon.kt`
139. `ui/AppIcons.kt`
140. `ui/AppNavigation.kt`
141. `ui/ArtworkAtmosphere.kt`
142. `ui/AudioSettingsControls.kt`
143. `ui/BackupControls.kt`
144. `ui/BrandedHomeContent.kt`
145. `ui/BrandedPlaylistPage.kt`
146. `ui/BrandedProfileScreen.kt`
147. `ui/BrowseComponents.kt`
148. `ui/CatalogBrowser.kt`
149. `ui/CatalogScreens.kt`
150. `ui/ChromeGlass.kt`
151. `ui/ConnectionsControls.kt`
152. `ui/Design.kt`
153. `ui/DesktopImportControls.kt`
154. `ui/DiscoveryControls.kt`
155. `ui/DownloadsScreen.kt`
156. `ui/EqualizerBands.kt`
157. `ui/FullPlayerControls.kt`
158. `ui/HomeScreen.kt`
159. `ui/LibraryOverview.kt`
160. `ui/LibraryScreen.kt`
161. `ui/LiquidAppChrome.kt`
162. `ui/LiquidIcons.kt`
163. `ui/LiquidMotion.kt`
164. `ui/LiquidPlayerContent.kt`
165. `ui/LiquidScreens.kt`
166. `ui/LyricsPanel.kt`
167. `ui/LyricsView.kt`
168. `ui/MediaControllerConnector.kt`
169. `ui/MiniPlayer.kt`
170. `ui/MusicApp.kt`
171. `ui/NowPlayingQueue.kt`
172. `ui/PlaybackCommands.kt`
173. `ui/PlaybackErrors.kt`
174. `ui/PlaybackPreparation.kt`
175. `ui/PlayerErrorState.kt`
176. `ui/PlayerScreen.kt`
177. `ui/PlaylistLinkControls.kt`
178. `ui/ProfileAboutScreen.kt`
179. `ui/ProfileComponents.kt`
180. `ui/ProfileScreen.kt`
181. `ui/ProfileSettingsScreen.kt`
182. `ui/SearchContent.kt`
183. `ui/SearchScreen.kt`
184. `ui/SettingsScreen.kt`
185. `ui/style/BrandedFx.kt`
186. `ui/style/BrandedIndication.kt`
187. `ui/style/BrandedMotion.kt`
188. `ui/style/BrandedTheme.kt`
189. `ui/style/controls/BrandedButtons.kt`
190. `ui/style/controls/BrandedField.kt`
191. `ui/style/controls/BrandedProgress.kt`
192. `ui/style/controls/BrandedSlider.kt`
193. `ui/style/controls/BrandedSwitchChip.kt`
194. `ui/style/controls/BrandedToast.kt`
195. `ui/style/UiStyle.kt`
196. `ui/SwipeToPlayNext.kt`
197. `ui/tokens/DesignTokens.kt`
198. `ui/TrackRow.kt`
199. `ui/UiModels.kt`
200. `ui/UiPolicies.kt`
201. `ui/WelcomePermissions.kt`
202. `ui/WelcomeWizardScreen.kt`
203. `ui/WindowDesign.kt`

### 2.7. Debug-галерея (`app/src/debug/java` — 5 файлов)
- `gallery/GalleryActivity.kt`, `GalleryApp.kt`, `GalleryControls.kt`, `GalleryScreens.kt`, `GalleryStates.kt`.

---

## 3. Ресурсы, ассеты, манифесты и схемы БД

- **Манифесты:** `app/src/main/AndroidManifest.xml`, `app/src/debug/AndroidManifest.xml` (обнаружены `CrashReportActivity` в main release-манифесте и кастомная схема `nedotify://oauth/spotify`).
- **Схемы Room (`app/schemas/ru.nedotify.app.data.LibraryDatabase/` — 6 аудированных файлов):** `1.json`, `2.json`, `3.json`, `4.json`, `5.json`, `6.json` *(внешняя схема `7.json` от `2026-12-02T12:51:44Z` — вне снимка аудита)*.
- **Ресурсы (`app/src/main/res/` — 14 файлов + `debug/res/values/spotify_callback.xml`):**
  - `drawable/`: `ic_import_soundcloud.xml`, `ic_import_spotify.xml`, `ic_import_vk.xml`, `ic_import_yandex.xml`, `ic_import_youtube.xml`, `ic_nedotify.xml`, `ic_notification_soneth.xml`
  - `values/` и `values-night/`: `colors.xml` (2), `spotify_callback.xml`, `strings.xml`, `styles.xml`
  - `xml/`: `backup_rules.xml`, `data_extraction_rules.xml`
- **Ассеты (`app/src/main/assets/` — 30 файлов):**
  - `licenses/` (9 файлов): `Fluent.txt`, `Heroicons.txt`, `Iconoir.txt`, `Lucide.txt`, `MaterialSymbols.txt`, `Phosphor.txt`, `Remix.txt`, `Soneth.txt`, `Tabler.txt`
  - `onboarding-artists/` (21 файл): `0.jpg`..`19.jpg` и `sources.json` (выявлен дубликат `5.jpg == 6.jpg`, см. `PERF-013`).

---

## 4. Результаты проверок сборки, тестов, статического анализа и эмулятора

### 4.1. Выполненные команды и сводка прогонов (через ASCII junction `C:\Temp\nedotify-875BE1BD0C\project`)

| Проверка | Команда / Инструмент | Результат | Время | Детали |
|---|---|---|---|---|
| **Сборка + catalog lock + fast verify** | `powershell -ExecutionPolicy Bypass -File .\verify.ps1` | **PASS** | `141.7s` | Проверка каталога (40 библиотек) пройдена; Gradle `BUILD SUCCESSFUL` (3 executed, 46 up-to-date) |
| **JVM Unit-тесты (JUnit XML)** | `.\tools\run-unit-tests.ps1 -Tasks ':app:testDebugUnitTest,:app:lintDebug' -RerunTasks -Summarize` | **835 / 835 PASS** *(после — баг Gradle 9.3.1)* | `25.122s` (XML: `22.718s`) | **110** XML-сьютов: `835` тестов, `0` failures, `0` errors, `0` skipped. После прогона Gradle 9.3.1 `--rerun-tasks` упал с воспроизводимой ошибкой `NoSuchFileException` на `binary\in-progress-results-generic*.bin` |
| **Android Lint** | `:app:lintDebug --rerun-tasks` | **PASS** (`0` errors, `9` warnings) | `253.5s` (`BUILD SUCCESSFUL`) | Версия Lint `9.1.1`; 9 предупреждений зафиксированы ниже |
| **Kotlin Compiler Warnings** | `compileDebugKotlin`, `compileReleaseKotlin`, `compileDebugUnitTestKotlin`, `compileDebugAndroidTestKotlin` | **0 errors, 33 warnings** | — | `2` в main/release, `11` в unitTest, `20` в androidTest |
| **Инструментальные тесты (`androidTest`)** | `adb devices -l` + проверка компиляции `compileDebugAndroidTestKotlin` | **НЕ ЗАПУЩЕНО (скомпилировано)** | — | `emulator-5554 offline transport_id:1`; все **45** файлов скомпилированы с 0 ошибок |

### 4.2. Разбивка выполненных JVM Unit-тестов (110 XML-сьютов / 835 тестов)

| Подпакет (`ru.nedotify.app.*`) | Выполнено сьютов (XML) | Тестов пройдено | Ошибок / Пропусков | Суммарное время (XML) |
|---|---:|---:|---:|---:|
| `data` | 65 | 538 | 0 / 0 | `21.218s` |
| `downloads` | 8 | 49 | 0 / 0 | `0.463s` |
| `player` | 22 | 144 | 0 / 0 | `0.376s` |
| `ui` | 15 | 104 | 0 / 0 | `0.661s` |
| **ИТОГО** | **110** | **835** | **0 / 0** | **`22.718s`** |

Не вошли в 110 сгенерированных XML-отчётов из **112** `.kt` файлов протестированного снимка: `data/LiveProviderProbeTest.kt` (3 живых сетевых теста исключены конфигурацией Gradle без `-PliveProviderProbes=true`) и `data/PreferencesDiagnosticsTestHelper.kt` (`0 @Test`, вспомогательный хелпер), что даёт ровно `110 + 2 = 112` файлов (`65 + 2 = 67` в `data/`). Внешние файлы `Home*`, появившиеся в `test/data/` после `12:48Z`, в этот снимок и в прогон `835/835` не входят.

### 4.3. Полный перечень предупреждений `:app:lintDebug` (0 ошибок, 9 предупреждений)
1. `UnusedAttribute`: `AndroidManifest.xml:20:13` (`enableOnBackInvokedCallback`)
2. `DefaultUncaughtExceptionDelegation`: `CrashReport.kt:32:9` *(учтено в `ARCH-010`)*
3. `ConfigurationScreenWidthHeight`: `androidTest/java/ru/nedotify/app/ui/NavigationTest.kt:73:25`
4. `ModifierFactoryExtensionFunction`: `ui/LiquidMotion.kt:91:28`
5. `ModifierParameter`: `ui/style/controls/BrandedProgress.kt:82:47`
6. `ModifierParameter`: `ui/MusicApp.kt:59:5`
7. `UseOfNonLambdaOffsetOverload`: `ui/style/controls/BrandedSwitchChip.kt:99:26`
8. `SetTextI18n`: `CrashReport.kt:61:20`
9. `SetTextI18n`: `CrashReport.kt:61:21`

### 4.4. Предупреждения компилятора Kotlin (33 предупреждения)
- **`main` (`compileDebugKotlin` & `compileReleaseKotlin` — 2 каждого варианта):** `ProgressiveDownloadHttp.kt:184:44` (имя параметра `e`), `AudioRuntime.kt:6:8` (`android.media.audiofx.Virtualizer` deprecated).
- **`unitTest` (`compileDebugUnitTestKotlin` — 11):** 9 предупреждений Java platform nullability (`File?` vs `File` на `tempDir`) в `BackupCodecTest:396`, `BackupMergeTest:372`, `LibraryMigrationJvmTest:156`, `LibraryWriteFenceTest:307`, `MediaWiringTest:52`, `PreferencesStoreTest:532`, `DownloadWorkerContractTest:105`, `HistoryWriteWiringTest:50`, `ConnectionsControlsTest:57`; 2 `@ExperimentalCoroutinesApi` opt-in в `LibraryWriteFenceTest:57, 160`.
- **`androidTest` (`compileDebugAndroidTestKotlin` — 20):** 2 Media3 `Bundle` deprecations в `PlaybackGateWiringTest:67`, 1 `SOFT_INPUT_ADJUST_RESIZE` в `LiquidUiPolishNativeTest:197`, 17 deprecations `createComposeRule`/`createAndroidComposeRule` v2 в `AppearanceControlsTest:32`, `AuditUiRegressionTest:27`, `BackupControlsTest:15`, `BrandedHomeNativeTest:20`, `BrandedLibraryNativeTest:68`, `BrowseControlsTest:24`, `ChromeBackdropNativeTest:28`, `LiquidMiniPlayerNativeTest:22`, `LiquidNativeScreenshotTest:39`, `LiquidUiPolishNativeTest:37`, `LyricsNativeValidationTest:45`, `Media3LiquidMirrorTest:30`, `NavigationTest:26`, `ProfilePlayerComponentsTest:34`, `TopNotificationTest:28`, `TrackRowContentTest:19`, `WindowMotionTest:16`.

---

## 5. Полный список тестовых файлов (аудированный снимок: `test/` — 112 и `androidTest/` — 45)

### 5.1. JVM Unit-тесты (`app/src/test/java/ru/nedotify/app/` — 112 файлов)
- **`data/` (67):** `A6RegressionTest`, `AudioSettingsStoreTest`, `AudioSettingsTest`, `AuthPkceTest`, `BackupCodecTest`, `BackupExportTest`, `BackupMergeTest`, `CatalogImportControllerTest`, `CatalogMatcherRegressionTest`, `CatalogProvidersTest`, `DesktopLibraryConverterTest`, `DesktopRowsTest`, `DiscoveryRankingTest`, `ExtraTrackSourcesTest`, `ImageHttpTest`, `LibraryMigrationJvmTest`, `LibraryWriteFenceTest`, `LibraryWritesTest`, `ListeningReportsTest`, `LiveProviderProbeTest` *(excluded)*, `LocalImportBatchTest`, `LocalImportTitleTest`, `LyricsCascadeTest`, `LyricsDataTest`, `LyricsDiskCacheTest`, `LyricsSearchTest`, `MediaHttpTest`, `MediaIdentityTest`, `MediaStatusTest`, `MediaUrlPolicyTest`, `MediaWiringTest`, `MusicCatalogTest`, `MusicSearchTest`, `NetworkBoundsQualityTest`, `OnlineSourceTest`, `PlaylistLinkImporterTest`, `PlaylistTextAndFileParserTest`, `PreferencesDiagnosticsTestHelper`, `PreferencesResetTest`, `PreferencesStoreTest`, `ProfileSettingsTest`, `ProviderAuthTest`, `ProviderConnectionsTest`, `ProviderMappingTest`, `QueueSnapshotCodecTest`, `RecommendationLoaderTest`, `ResolutionCascadeTest`, `RiffDiscoveryAndSmartFixTest`, `SavedQueueTest`, `SearchAggregateTest`, `SearchProviderBudgetTest`, `SecureProviderStoreTest`, `SignedUrlExpiryTest`, `SmartObservationTest`, `SmartPlaylistSqlBugTest`, `SmartRulesTest`, `SmartSearchQualityTest`, `SmartSearchRankerTest`, `SmartSearchTextTest`, `SoundCloudFormatTest`, `SoundCloudSingleFlightTest`, `SourceContractTest`, `SourceDeadlineTest`, `StreamCacheTest`, `TrackLibraryStateTest`, `VkPlaylistClientTest`, `YouTubeMetadataTest`.
- **Пост-аудитные конкурентные добавления в `test/data/` (вне снимка, не аудировались и не входили в прогон 835/835):** `HomeRankingFixture.kt` (`12:48:02Z`), `HomeRankingBaselineTest.kt` (`12:48:15Z`), `HomeRankingTest.kt` (`12:51:54Z`), `HomeTasteTest.kt` (`12:52:04Z`), `HomeDiscoveryPipelineTest.kt` (`12:56:00Z`).
- **`downloads/` (8):** `DownloadCancellationTest`, `DownloadGateTest`, `DownloadKeysTest`, `DownloadPolicyTest`, `DownloadWorkerContractTest`, `ForegroundFailureTest`, `MediaResponseStatusTest`, `ProgressiveDownloadHttpTest`.
- **`player/` (22):** `AsyncAudioEffectsControllerTest`, `AudioRuntimeTest`, `CoilBitmapLoaderTest`, `CrossfadePolicyTest`, `HistoryWriteWiringTest`, `ListeningClockTest`, `ListeningHistoryTest`, `MediaButtonPlayTest`, `OriginIslandExperimentalAdapterTest`, `PendingSelectionGateTest`, `PlaybackFocusStateTest`, `PlaybackForegroundControllerTest`, `PlaybackMutationTest`, `PlaybackRefusalTest`, `QueueBoundaryTest`, `QueueCheckpointListenerTest`, `QueueCheckpointTest`, `QueueSelectionTest`, `SessionAccessPolicyTest`, `SonethMediaNotificationProviderTest`, `StreamingCacheEvictorTest`, `TrackMediaItemsTest`.
- **`ui/` (15):** `AppNavigationTest`, `ConnectionsControlsTest`, `DesignTokenConsumptionTest`, `MainActivityBootstrapTest`, `MediaControllerConnectorTest`, `NowPlayingQueueTest`, `PlaybackCommandsTest`, `PlaybackErrorsTest`, `PlaybackPreparationTest`, `PlayerErrorStateTest`, `SearchRequestControllerTest`, `UiEventsTest`, `UiOwnershipArchitectureTest`, `UiPoliciesTest`, `WelcomeAndLyricsStateTest`.

### 5.2. Инструментальные тесты (`app/src/androidTest/java/ru/nedotify/app/` — 45 файлов, не запущены из-за `emulator-5554 offline`)
- **`data/` (12):** `BackupTransactionTest`, `DesktopLibraryImportTest`, `DownloadMigrationTest`, `LibraryDatabaseTest`, `LibraryMigrationV4Test`, `ListeningReportsDaoTest`, `LocalArtworkTest`, `PreferencesQueueTest`, `SecureProviderStoreTest`, `SmartPlaylistMigrationTest`, `SmartSearchProviderIntegrationTest`, `YandexAudioDurationTest`.
- **`downloads/` (5):** `AudioFileExporterTest`, `CatalogPlaybackFallbackTest`, `DownloadRetryDeferralTest`, `DownloadStorageTest`, `GuestDownloadTest`.
- **`player/` (6):** `DualDeckRegressionTest`, `PlaybackGateWiringTest`, `PlaybackSourcesTest`, `QueueCheckpointListenerWiringTest`, `SessionGateOrderingTest`, `SessionPlayerBridgeTest`.
- **`testing/` (2):** `IsolatedAndroidTestRunner`, `RunnerIsolationTest`.
- **`ui/` (20):** `AppearanceControlsTest`, `AudioSettingsControlsTest`, `AuditUiRegressionTest`, `BackupControlsTest`, `BrandedHomeNativeTest`, `BrandedLibraryNativeTest`, `BrandedPlaylistPageTest`, `BrowseControlsTest`, `ChromeBackdropNativeTest`, `LiquidMiniPlayerNativeTest`, `LiquidNativeFixtures`, `LiquidNativeScreenshotTest`, `LiquidUiPolishNativeTest`, `LyricsNativeValidationTest`, `Media3LiquidMirrorTest`, `NavigationTest`, `ProfilePlayerComponentsTest`, `TopNotificationTest`, `TrackRowContentTest`, `WindowMotionTest`.

---

## 6. Покрытие пользовательских сценариев (§§ 3–12)

| Раздел ТЗ | Проверенные сценарии (инспекция кода + JVM-тесты + cross-audit) | Статус покрытия |
|---|---|---|
| **§ 3. Стартовый поток** | Онбординг, выбор темы/артистов, разрешения, импорты первого запуска, DataStore welcome gate, повторный bootstrap | **100% инспекция** + JVM unit-тесты |
| **§ 4. UI / UX / Навигация** | `MusicApp`, `AppNavigationState`, Liquid/Classic стили, `MiniPlayer`, `PlayerScreen`, `ArtworkAtmosphere`, свайп-жесты, RTL, a11y, поворот экрана | **100% инспекция** (Compose androidTest не запущены) |
| **§ 5. Поиск и каталоги** | `SearchRequestController`, `SmartSearchRanker`, `SmartSearchText`, все 7 источников (YouTube, SoundCloud, Deezer, Spotify/iTunes, Яндекс, VK, LMusic), артисты/альбомы | **100% инспекция** + JVM-тесты |
| **§ 6. Скачивание и экспорт** | `Downloads`, `TrackDownloadWorker`, `DownloadStorage`, `ProgressiveDownloadHttp`, `HlsAudioVerification`, `AudioFileExporter`, `StreamCache` | **100% инспекция** + JVM-тесты |
| **§ 7. Воспроизведение и аудио** | `PlaybackService`, `DualDeckPlayer`, `PendingSelectionGate`, кроссфейд, эквалайзер/Virtualizer/Gain, уведомления, Bluetooth/MediaButton, Island | **100% инспекция** + JVM-тесты |
| **§ 8. Производительность (5000+)** | Профиль CPU/GPU/RAM/Storage/Network/Battery, рекомпозиции, N+1 Room, polling, масштаб 5 000+ треков / 20 000+ истории | **100% статический анализ кода и алгоритмов** |
| **§ 9. Рекомендации, импорты, лирика** | «Мой Flow», `DiscoveryEngine`/`RiffDiscovery`, `PlaylistLinkImporter`, `PlaylistTextAndFileParser`, `DesktopLibraryConverter`, `LyricsCascade`/`LyricsView`, `ListeningReports`, `MediaStore`/SAF | **100% инспекция** + JVM-тесты |
| **§ 10. Хранение, БД, безопасность** | `LibraryDatabase` (1..6), DataStore, `SecureProviderStore`/Keystore, `BackupCodec`, OAuth PKCE, `MediaUrlPolicy`, manifest, `CrashReport` | **100% инспекция** + JVM-тесты |
| **§ 11–12. Backend и прогоны** | Конкурентность, отмены/FO-бюджеты `WorkManager`, утечки SAF URI, сборка, 835 unit-тестов, Lint | **Полностью выполнено в рамках доступного окружения** |

---

## 7. Пробелы верификации и причины

1. **Инструментальные тесты (`45` файлов `androidTest`) не запущены** — активный эмулятор `emulator-5554` находился в состоянии `offline` (`adb devices -l`). Все 45 файлов успешно скомпилированы, но выполнение UI-сценариев, Room `MigrationTestHelper` и `MediaSession`/`DualDeckPlayer` на живом Android runtime остаётся следующим обязательным шагом после запуска эмулятора/устройства.
2. **Живые сетевые провайдеры (`LiveProviderProbeTest`, 3 теста) не запускались** — намеренно исключены стандартным профилем Gradle без флага `-PliveProviderProbes=true`. Поведение YouTube/VK/Яндекс/Deezer/SoundCloud на реальных ответах за последний день требует ручного прогона `-PliveProviderProbes=true` на устройстве/сети пользователя.
3. **Аппаратное профилирование CPU/GPU/RAM (Perfetto / Macrobenchmark) на реальном устройстве не проводилось** — выводы по FPS, GPU overdraw (`Haze`, `EdgeRefraction`), 5 000+ трекам и ANR основаны на инспекции композиций Compose, алгоритмической сложности и кода потоков (`MainLooper`).
4. **Post-run ошибка Gradle 9.3.1 `--rerun-tasks`** — после успешной генерации всех 110 XML-отчётов (`835/835` pass) `run-unit-tests.ps1` словил `NoSuchFileException` на `binary\in-progress-results-generic*.bin` (известная особенность Gradle worker progress binary при совместном `-Tasks ':app:testDebugUnitTest,:app:lintDebug' -RerunTasks`); сами тесты и повторный `:app:lintDebug -RerunTasks` завершились без ошибок.
5. **Пост-аудитные конкурентные изменения рабочей копии (`2026-12-02T12:48:02Z+`, вне снимка / не аудировались)** — после завершения фаз 0–2 и прогона диагностики (`835/835` на снимке `203` main / `112` unit test / `45` androidTest / `5` debug / `6` схем Room `1.json..6.json`) внешние конкурентные правки в `NeDotify_Android` добавили 4 файла основного кода в `main/data/` (`HomeCandidates.kt`, `HomeShelfCache.kt`, `HomeRanking.kt`, `HomeTaste.kt`), 5 файлов в `test/data/` (`HomeRankingFixture.kt`, `HomeRankingBaselineTest.kt`, `HomeRankingTest.kt`, `HomeTasteTest.kt`, `HomeDiscoveryPipelineTest.kt`) и схему Room `7.json`. Эти добавления не входят в аудированный снимок, не проверялись агентами 1–9 и требуют отдельной ревизии после синхронизации рабочей ветки.
