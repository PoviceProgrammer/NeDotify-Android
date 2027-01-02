# План исправлений и дорожная карта (`NeDotify_Android`)

**Объект:** `NeDotify_Android` (Liquid Music v3.2.1, `ru.nedotify.app`, `HEAD=6aeb1f4`)  
**Общий объём:** **141** уникальная запись каталога, распределённая без дублирования по **5 волнам (Wave 0–4)** с учётом зависимостей, миграций Room и разграничения межмодульных перекрытий.

| Волна | Приоритет | Количество ID | Состав по типам | Главная цель |
|---|---|---:|---|---|
| **Wave 0** | `P0` | **1** | Подтверждённые: 1 | Исключение необратимой потери OAuth-ключей при сбое Android Keystore |
| **Wave 1** | `P1` | **27** | Подтверждённые: 27 | Устранение релиз-блокеров: запуск, бэкапы, гонки БД/плеера, скачивание, поиск, Flow/миксы, `MainLooper` |
| **Wave 2** | `P2` | **69** | Подтверждённые: 63, Вероятные: 6 | Функциональная надёжность UI/state, масштабируемость на 5 000+ треков, импорты, лирика, HTTP/безопасность |
| **Wave 3** | `P3` | **26** | Подтверждённые: 23, Вероятные: 3 | Полировка граничных сценариев, очистка SAF-грантов/обложек, RTL/a11y и троттлинг фоновых пересчётов |
| **Wave 4** | `P4` | **18** | Улучшения: 18 | Архитектурный рефакторинг, Baseline Profile, UX/продуктовые улучшения и расширение тестов |
| **ИТОГО** | **P0–P4** | **141** | **Подтв.: 114, Вероят.: 9, Улучш.: 18** | **Полное закрытие всех 141 пунктов аудита** |

---

## 1. Критические зависимости и разграничение перекрытий (без двойной работы)

### 1.1. Обязательный порядок зависимостей (Ordering Constraints)
1. **`DL-002` -> `DL-010`:** Нельзя переключать `SoundCloudClient.renditions` в режим приоритета `hq` HLS (256 kbps, `DL-010`), пока сломана докачка сегментов из-за подписанных URL в `HLS_REVISION` (`DL-002`).
2. **`DBSEC-004` + `PERF-005` + `NEW-B-002` (Единая миграция Room `6 -> 7`):** Вместо нескольких промежуточных версий БД рекомендуется сгруппировать изменения схемы Room (`ListeningSession` FK на `tracks(id)` из `DBSEC-004`, индекс `Index("state")` в `OfflineDownload` из `PERF-005` и признак видимости в библиотеке для временного FK скачиваемых треков из `NEW-B-002`) в одну согласованную миграцию `MIGRATION_6_7` + экспорт `7.json` и `MigrationTestHelper` (с учётом `DBSEC-013`).
3. **`PERF-001` -> `DL-007`:** Перенос `ExoPlayerAssetLoader` / `Transformer` на выделенный `HandlerThread` (`PERF-001`) выполняется до или вместе с доработкой фиксации прогресса `99%` и отмены ретраев `audioDurationDefect` (`DL-007`).
4. **`DL-005` -> `DL-001`:** Усиление `InnerTubeClient.resolve` (`User-Agent`/клиентский каскад, `DL-005`) повышает надёжность включения YouTube fallback в `resolveDownload` (`DL-001`).
5. **`ARCH-001` (Единый канал событий) -> `DL-009` / UI-обработчики:** Перевод `UiEvents.message` и `Downloads.errors` на `Channel`/`SharedFlow` (`ARCH-001`) гарантирует, что пакетные и одиночные ошибки не будут теряться и перетираться.
6. **`DBSEC-009` + `UI-002` (Spotify OAuth):** Проверка `state` до навигации (`DBSEC-009`) и корректное разрешение маршрута `"services"` -> `ProfileSection.SERVICES` (`UI-002`) правятся совместно в `ConnectionsViewModel.handleSpotifyRedirect` + `MusicApp.kt`.
7. **`ARCH-013` + `NEW-A-001`:** Объединяются одним правкой `withContext(NonCancellable)` внутри `FeatureViewModel.releaseDocumentIfUnused`.

### 1.2. Таблица владения перекрывающимися областями

| Пара / Группа ID | Владелец конкретной правки | Разделение ответственности |
|---|---|---|
| `SRCH-005` (`P1`) ↔ `FEAT-003` (`P1`) | `SRCH-005` → `CatalogProviders.kt:205, 214` (пропуск подкастов/пустых артистов)<br>`FEAT-003` → `PlaylistLinkImporter.kt:237-248` + усечение `>1000` в preview | Нет дублирования правок одного участка |
| `ARCH-002` (`P1`) ↔ `FEAT-005` (`P2`) | `ARCH-002` → `PlaylistLinkImportWorker` (сохранность staged JSON, `setForeground()`)<br>`FEAT-005` → `ConnectionsViewModel.submitPlaylistLink` + `PlaylistLinkControls` | Исключает повторный срыв после перезапуска |
| `PERF-001` (`P1`) ↔ `DL-007` (`P2`) | `PERF-001` → перенос `verifyDecodedAudio`/`Transformer` с `MainLooper`<br>`DL-007` → прогресс `<99%`/`1%` и отмена 4× retry на `audioDurationDefect` | Оба в `TrackDownloadWorker`/`HlsAudioVerification`, но разные аспекты |
| `DBSEC-008` (`P2`) ↔ `FEAT-013` (`P2`) ↔ `PERF-005` (`P2`) | `DBSEC-008` → дедупликация `document:`/`local:` и защита `attachLocal`<br>`FEAT-013` → прогресс `<250`, `application/ogg`, очистка `.img` (в связке с `ARCH-011`)<br>`PERF-005` → пакетный `localTrack`, keyset-пагинация, `Index("state")` | Все касаются `LibraryRepository` / `LocalAudioMetadata` — удобно делать согласованно |
| `DBSEC-007` (`P2`) ↔ `ARCH-010` (`P2`) | `ARCH-010` → делегирование `UncaughtExceptionHandler` + `:crash` процесс<br>`DBSEC-007` → удаление `CrashReportActivity` из release-манифеста + фильтрация буфера | `CrashReport.kt` правится единым патчем |
| `ARCH-009` (`P2`) ↔ `PERF-015` (`P3`) | `ARCH-009` → отключение реакций `DiscoveryController` на 750 мс тики загрузок<br>`PERF-015` → троттлинг `ListeningReports` и тиков `history` (5 с) | Единая стратегия дебаунса/фильтрации триггеров Room |
| `PERF-010` (`P2`) ↔ `SRCH-019` (`P4`) | `PERF-010` → увеличение `SearchRankingCache` и коалесценция в `SearchRequestController`<br>`SRCH-019` → батчинг в `publishAvailableSearchHits` + чистка `BrowseComponents` | Накат без конфликтов в одном модуле поиска |
| `PERF-011` (`P2`) ↔ `DL-014` (`P4`) | `PERF-011` → троттлинг `StatFs`, фильтрация `reconcile()`, очистка `Mutex`-мап<br>`DL-014` → сохранение `percent` при `enqueue`, нотификация ошибки, `originSource` | Раздельные участки `Downloads` / `TrackDownloadWorker` |
| `ARCH-015` (`P4`) ↔ `ARCH-017` (`P3`) ↔ `PERF-013` (`P4`) | `ARCH-017` → фикс кэширования исключения в `NeDotifyApp.bootstrap`<br>`ARCH-015` → общий `DiscoveryController` и скоупы синглтонов<br>`PERF-013` → `onboarding-artists/6.jpg`, `LazyVerticalGrid`, Baseline Profile | Чистое разделение бага инициализации и техдолга |
| `UI-023` (`P4`) ↔ `PERF-004` (`P2`) ↔ `PERF-013` (`P4`) | `PERF-004` → `LyricsView.kt` (`focus.value`)<br>`PERF-013` → `WelcomeArtists` JSON/grid<br>`UI-023` → `LazyRow(userScrollEnabled=false)` и `BrandedProfileScreen` | Ноль пересечений при правке UI |
| `FEAT-015` (`P3`) ↔ `PLAY-015` (`P4`) | `FEAT-015` → достижимость ровно `0 dB` при дробном диапазоне EQ<br>`PLAY-015` → подпись `+0 дБ`, `playNext`, FGS `contentIntent` | Совместимые правки в `AudioSettingsControls.kt` |

---

## 2. Волна 0 (`P0` — Немедленный хотфикс, 1 задача)

### W0.1. Хранилище ключей и Android Keystore (`DBSEC-001`)
- **Включённые ID:** `DBSEC-001`
- **Точки изменений:** `data/SecureProviderStore.kt:124-133` (`ProviderSecretCipher.open`), `data/ProviderConnections.kt:99-165` (`load`, `recover`, `removeCorrupt`).
- **Суть исправления:** Разделить возврат `SecretLoadResult`: удалять запись (`removeCorrupt`) строго при криптографическом повреждении (`AEADBadTagException` / `InvalidKeyException` / невалидный формат); при временных сбоях Keystore (`KeyStoreException`, `ProviderException`, `UserNotAuthenticatedException`) возвращать `Status.TEMPORARILY_UNAVAILABLE` без удаления зашифрованных токенов с диска.
- **Зависимости:** Нет (выполняется первым, до любых релизных и миграционных задач).
- **Риски:** Убедиться, что по-настоящему битые записи (неудачный сдвиг ключей после переустановки) по-прежнему корректно очищаются при `AEADBadTagException`.
- **Регрессионные тесты и проверка:** `SecureProviderStoreTest`, `ProviderConnectionsTest` (`AEADBadTagException` → `CORRUPT`, `ProviderException`/`KeyStoreException` → `UNREADABLE` с сохранением на диске и повторным чтением).

---

## 3. Волна 1 (`P1` — Релиз-блокеры, 27 задач)

### W1.1. Целостность запуска, БД и резервных копий (`DBSEC-005`, `DBSEC-002`, `DBSEC-003`)
- **Включённые ID:** `DBSEC-005`, `DBSEC-002`, `DBSEC-003`
- **Точки изменений:**
  - `DBSEC-005`: `data/Preferences.kt:114-126, 224-236` (`resolveWelcomeGate`), `data/Models.kt:93-94` (`LibraryDao.hasUserData`).
  - `DBSEC-002`: `data/Preferences.kt:350-392` (`libraryId`, `readIdentity`), `data/BackupCodec.kt:109-127, 498-500`, `LibraryBackupStorage.kt:18-26, 97-100`.
  - `DBSEC-003`: `data/Models.kt:130-133, 182-186, 215-232` (`restoreBackup`, `favorite`, `addToPlaylist`, `importPlaylist`), `ui/state/LibraryViewModel.kt:38-46`, `data/LibraryRepository.kt:47-51, 738-749, 837-840`.
- **Суть исправления:** Добавить `catch (IOException)` при чтении `queueStore` и включить `smart_playlists` + `history` в `hasUserData()` (`DBSEC-005`); валидировать/восстанавливать `nedotify_library_id` при повреждении (`DBSEC-002`); очищать `LOCAL_EXCLUSIONS` при восстановлении локальных треков в `restoreBackup` и пропустить `LibraryViewModel.favorite`/`addToPlaylist` через `LibraryWrites` (`DBSEC-003`).
- **Зависимости:** После Wave 0; `DBSEC-003` задаёт строгий контракт для последующей миграции БД в Wave 2.
- **Риски:** Сохранить порядок транзакций `LibraryWrites` без взаимоблокировок.
- **Тесты:** `PreferencesResetTest`, `PreferencesStoreTest`, `BackupCodecTest`, `BackupMergeTest`, `LibraryWriteFenceTest`.

### W1.2. Надёжность событий, фоновых воркеров и потока верификации (`ARCH-001`, `ARCH-002`, `PERF-001`)
- **Включённые ID:** `ARCH-001`, `ARCH-002`, `PERF-001`
- **Точки изменений:**
  - `ARCH-001`: `ui/state/UiEvents.kt:8-26`, `downloads/Downloads.kt:49, 55-58, 75-79`, `ui/state/DownloadsViewModel.kt:33`, `ui/MusicApp.kt:106-111`, `MainActivity.kt` (15 прямых записей + `openYouTubeOriginal` в `LaunchedEffect`), `player/PlaybackService.kt:458-463`.
  - `ARCH-002`: `data/BackgroundSetupWorkers.kt:119-161` (`PlaylistLinkImportWorker.doWork`), `data/CatalogImportController.kt:96-104, 126-168, 229`.
  - `PERF-001`: `downloads/HlsAudioVerification.kt:27-76` (`verifyDecodedAudio`), `downloads/AudioFileExporter.kt:87-111` (`transcode`), `downloads/DownloadStorage.kt:246-279`, `TrackDownloadWorker.kt:153-155`.
- **Суть исправления:** Заменить `MutableStateFlow` в `UiEvents.message` / `openYouTubeOriginal` / `Downloads.errors` на буферизованный `Channel`/`SharedFlow` и единый метод `postMessage()` (`ARCH-001`); в `PlaylistLinkImportWorker` при занятости/офлайне возвращать `Result.retry()` **до** удаления staged JSON и вызывать `setForeground()` с `WorkInfo` (`ARCH-002`); перенести `ExoPlayerAssetLoader` и `Transformer` на выделенный `HandlerThread.looper` (`PERF-001`).
- **Зависимости:** `PERF-001` предшествует доработке ретраев в `DL-007` (Wave 2); `ARCH-001` разблокирует корректный вывод ошибок в `DL-009` и `PLAY-002`.
- **Риски:** Сериализация `start/release/cancel` `Transformer`/`AssetLoader` на одном фоновом `Looper`; проверка утечек `HandlerThread`.
- **Тесты:** `UiEventsTest`, `DownloadWorkerContractTest`, `CatalogImportControllerTest`, `AudioFileExporterTest` + тест `verifyDecodedAudio` с `Looper.myLooper() != Looper.getMainLooper()`.

### W1.3. Критический пайплайн воспроизведения (`PLAY-001`, `PLAY-002`, `PLAY-003`, `PLAY-004`, `PLAY-005`)
- **Включённые ID:** `PLAY-001`, `PLAY-002`, `PLAY-003`, `PLAY-004`, `PLAY-005`
- **Точки изменений:**
  - `PLAY-001`: `player/PlaybackService.kt:333-349, 680-720`, `PendingSelectionGate.kt:26-45, 56-63`, `DualDeckPlayer.kt:429-438`, `PlaybackRefusal.kt:19-20`.
  - `PLAY-002`: `player/PlaybackService.kt:230-233, 398-399, 444-472`, `DualDeckPlayer.kt:61, 418-423`, `ui/state/PlaybackConnection.kt:55-58, 159-163`.
  - `PLAY-003`: `player/PlaybackService.kt:620-637` (`refreshQueueSources`), `DualDeckPlayer.kt:112-115, 260-277, 425-438, 487`.
  - `PLAY-004`: `data/LibraryRepository.kt:276, 393, 398`, `data/VkPlaylistClient.kt:181-202`.
  - `PLAY-005`: `NeDotifyApp.kt:60-72` (`audioCache`), `player/StreamingCacheEvictor.kt:11-26`, `data/AudioSettingsStore.kt:52-59, 95-112`.
- **Суть исправления:** При вытеснении `onSetMediaItems` не вызывать `gate.fail(CancellationException)` / `reportRefusal` (`PLAY-001`); устанавливать подавление ошибки в `DualDeckPlayer` до восстановления или уведомлять `MediaController` только при финальном отказе (`PLAY-002`); в `refreshQueueSources` читать `decks.getState()` / `requestedPlayWhenReady` вместо физического `player.playWhenReady` и не рушить переход на неактивном индексе (`PLAY-003`); пробрасывать `invalidate(id)` в `vkClient.invalidate(id)` (`PLAY-004`); инициализировать `StreamingCacheEvictor` отложенно (после чтения `AudioSettingsStore`) без эвикции на 256 МБ до применения лимита пользователя (`PLAY-005`).
- **Зависимости:** Проверить согласованность с `PLAY-006`, `PLAY-011`, `PERF-014` при планировании Wave 2/3.
- **Риски:** Высокая связанность `DualDeckPlayer` и `PlaybackService` — строгая проверка на `DualDeckRegressionTest` и `SessionGateOrderingTest`.
- **Тесты:** `SessionGateOrderingTest`, `DualDeckRegressionTest`, `PlaybackGateWiringTest`, `StreamingCacheEvictorTest`, `VkPlaylistClientTest`.

### W1.4. Поиск, каталоги и метаданные провайдеров (`SRCH-001`..`SRCH-005`, `FEAT-003`)
- **Включённые ID:** `SRCH-001`, `SRCH-002`, `SRCH-003`, `SRCH-004`, `SRCH-005`, `FEAT-003`
- **Точки изменений:**
  - `SRCH-001`: `ui/MusicApp.kt:159-162, 285, 319-322`, `ui/LibraryOverview.kt:353-363`.
  - `SRCH-002`: `data/LibraryRepository.kt:449-471`, `data/MusicSearch.kt:59-94`.
  - `SRCH-003`: `data/YouTubeCatalog.kt:198-214`, `data/Sources.kt:462-463, 677`.
  - `SRCH-004`: `data/SmartSearchRanker.kt:77-108`.
  - `SRCH-005`: `data/CatalogProviders.kt:59-70, 200-216` (подкасты/пустые артисты в `readPlaylist` и `likedTracks`).
  - `FEAT-003`: `data/CatalogProviders.kt:192-197` (усечение `>1000` в `playlistLinkPreview`), `data/PlaylistLinkImporter.kt:186-197, 237-248` (`parsePublicYandexPlaylist`).
- **Суть исправления:** Сохранить `selectedSmartId` при переходе из поиска библиотеки (`SRCH-001`); публиковать отклонённые `YouTubeGuestAudioUnavailable` топ-2 как `externalOnly`/`temporaryUnverified` (`SRCH-002`); добавить `"композиция"`, `"видео"`, `"video"` и фильтрацию счётчиков просмотров/длительности в `YouTubeCatalog` (`SRCH-003`); генерировать комбинированные `labels` и bounded fuzzy/фонетику в `SmartSearchRanker` (`SRCH-004`); отделить отфильтрованные неподдерживаемые типы от неполного ответа в `YandexCatalog` (`SRCH-005`); обрезать preview до `MAX_ITEMS = 500` и дозагружать голые ID в `parsePublicYandexPlaylist` (`FEAT-003`).
- **Зависимости:** `SRCH-005` и `FEAT-003` правятся совместно с учётом лимита 8 МБ (`DBSEC-010`).
- **Риски:** Контроль ложных срабатываний и производительности fuzzy matching в `SRCH-004`.
- **Тесты:** `MusicSearchTest`, `YouTubeMetadataTest`, `MusicCatalogTest`, `SmartSearchRankerTest`, `CatalogProvidersTest`, `PlaylistLinkImporterTest`.

### W1.5. Источники аудиопотоков и критическая надёжность скачивания (`DL-001`..`DL-006`, `NEW-B-001`)
- **Включённые ID:** `DL-001`, `DL-002`, `DL-003`, `DL-004`, `DL-005`, `DL-006`, `NEW-B-001`
- **Точки изменений:**
  - `DL-005`: `data/Sources.kt:129-134, 460-463, 647-666` (`InnerTubeClient.resolve`), `MediaUrlPolicy.kt:108, 162-167`, `MediaHttp.kt:91`.
  - `DL-001`: `data/LibraryRepository.kt:294-389` (`resolveDownload`), `ExtraTrackSources.kt:57-60`.
  - `NEW-B-001`: `data/DownloadResolution.kt:17, 23-25, 39-45`, `LibraryRepository.kt:331-376`.
  - `DL-002`: `downloads/DownloadStorage.kt:184-199` (`hlsPackage`, `prepareHls`).
  - `DL-003`: `player/PlaybackService.kt:451-457` (`onPlayerError`).
  - `DL-004`: `data/LibraryRepository.kt:384-387` (`streams.invalidate`).
  - `DL-006`: `data/Sources.kt:86-107`, `Mp3StreamDuration.kt:14-45`, `CatalogProviders.kt:150-167`.
- **Суть исправления:** Согласовать `User-Agent`/клиенты + `visitorData` + каскад профилей в `InnerTubeClient.resolve` (`DL-005`); включить управляемый YouTube fallback в `resolveDownload` (`DL-001`); изолировать `delayForOrigin` по конкретному origin-провайдеру вместо блокировки SoundCloud (`NEW-B-001`); исключить ephemeral-токены из `HLS_REVISION` в `hlsPackage` (`DL-002`); в `PlaybackService.onPlayerError` переводить `complete` -> `failed` только при реальном отсутствии/повреждении кэша (`DL-003`); вызывать `streams.invalidate(key)` при 401/403 на кэшированной ссылке (`DL-004`); читать 10-байтный заголовок ID3v2 для пропуска обложки в `probeYandexMp3Duration` и проверить подпись гостевого `/download-info` (`DL-006`).
- **Зависимости:** `DL-005` усиливает `DL-001`; `DL-002` разблокирует `DL-010` в Wave 2; исправление `DL-001` синхронизируется с обновлением ожиданий `GuestDownloadTest`.
- **Риски:** Соблюдение allow-list в `MediaUrlPolicy`; корректная очистка действительно битого кэша HLS.
- **Тесты:** `GuestDownloadTest`, `DownloadStorageTest`, `Mp3StreamDurationTest` (128 КБ ID3v2), `SourceContractTest`, `PlaybackSourcesTest`, новый unit-тест `DownloadResolution` для `429` Яндекса + SoundCloud fallback.

### W1.6. Рекомендации, Flow и кэш текстов песен (`FEAT-001`, `FEAT-002`, `FEAT-004`)
- **Включённые ID:** `FEAT-001`, `FEAT-002`, `FEAT-004`
- **Точки изменений:**
  - `FEAT-001`: `data/DiscoveryEngine.kt:47-75, 144-154`, `ui/state/PlaybackConnection.kt:348-368`, `player/PlaybackService.kt:539-560`.
  - `FEAT-002`: `data/DiscoveryEngine.kt:161-244`, `RiffDiscovery.kt:546-622`, `DiscoveryController.kt:44-77, 151-156`.
  - `FEAT-004`: `data/LyricsClient.kt:40-52, 84-92`, `LyricsDiskCache.kt:89-116`, `ui/state/LyricsViewModel.kt:45-49`.
- **Суть исправления:** Дедупликация по `isDuplicateOrVariant`, jitter при запуске и подключение `riff.recommendVibeTracks` в `selectFlow` (`FEAT-001`); параллельная генерация 5 `DailyMix` через `async` + `Semaphore` и поэтапная публикация `wave` до готовности миксов (`FEAT-002`); запрет записи пустых ответов (404) в дисковый LRU `LyricsDiskCache` (`FEAT-004`).
- **Зависимости:** Укладываться в 30-с таймаут `startFlow` и учитывать общую архитектуру `DiscoveryController` (`ARCH-015`).
- **Риски:** Синхронная дедупликация треков между 5 миксами после `awaitAll()`.
- **Тесты:** `DiscoveryRankingTest`, `RiffDiscoveryAndSmartFixTest`, `RecommendationLoaderTest`, `LyricsDiskCacheTest`.

---

## 4. Волна 2 (`P2` — Стабильность, функциональная надёжность и масштабируемость, 69 задач)

### W2.1. UI: темы, навигация, жесты, состояния диалогов и ключи списков (13 задач)
- **Включённые ID:** `UI-001`, `UI-002`, `UI-003`, `UI-004`, `UI-005`, `UI-006`, `UI-008`, `UI-009`, `UI-010`, `UI-012`, `UI-013`, `UI-014`, `UI-021`
- **Точки изменений:**
  - Темы и атмосферы: `ui/Design.kt:52-64` (`UI-001` — Material You + `UiStyle.Classic`), `ui/WelcomeWizardScreen.kt:166-168` + `WindowDesign.kt:64-74` (`UI-003`), `ui/ArtworkAtmosphere.kt:106-127` (`UI-004` — не сбрасывать в `#DFBCCD`).
  - Навигация, ссылки и переходы: `ui/state/ConnectionsViewModel.kt:202-205` + `ui/MusicApp.kt:75-83` (`UI-002` — маршрут `"services"` -> `ProfileSection.SERVICES`), `ui/MusicApp.kt:65-83, 118-128, 259-283, 335-343` (`UI-005` — атомарное обновление `navigation`), `ui/ProfileAboutScreen.kt:125-135` + `ui/SearchScreen.kt:146-153` (`UI-006` — `tryOpenUri`).
  - Жесты, плеер, карточки и поворот экрана: `ui/SwipeToPlayNext.kt:50, 68-80` (`UI-008`), `ui/PlayerScreen.kt:41, 49, 76, 100-118` + `LiquidMotion.kt:190-202, 263-267` + `MiniPlayer.kt:129-135` + `MusicApp.kt:170, 244, 369, 406-425` (`UI-009`, `UI-012`), `ui/PlaylistLinkControls.kt:230-232` + `ui/DownloadsScreen.kt:32` + `ui/LibraryScreen.kt:70` + `ui/HomeScreen.kt:28` + `ui/TrackRow.kt:95` (`UI-010` — `rememberSaveable`), `ui/CatalogScreens.kt:96, 127-135` (`UI-013` — кэш вкладок артиста), `ui/ConnectionsControls.kt:73, 91, 99, 102-130` (`UI-014` — очистка ошибки диалога).
  - Уникальные ключи `LazyColumn`: `ui/CatalogScreens.kt:257`, `ui/DiscoveryControls.kt:51`, `ui/LiquidScreens.kt:198` (`UI-021`).
- **Зависимости:** `UI-002` выполняется в связке с `DBSEC-009` (проверка OAuth `state` до переключения экрана); `UI-010` координируется с `FEAT-007`.
- **Тесты:** `TrackRowContentTest`, `NavigationTest`, `ProfilePlayerComponentsTest`, `LiquidMiniPlayerNativeTest`, `StateRestorationTester`, Compose-тесты на уникальность ключей и темы.

### W2.2. Безопасность, Room 6->7 и целостность хранилища (8 задач)
- **Включённые ID:** `DBSEC-004`, `DBSEC-006`, `DBSEC-007`, `DBSEC-008`, `DBSEC-009`, `DBSEC-010`, `DBSEC-012`, `NEW-B-002`
- **Точки изменений:**
  - Единая миграция Room `6 -> 7`: `data/Models.kt` (`ListeningSession` FK на `tracks(id)` для `DBSEC-004` + индекс `OfflineDownload(state)` для `PERF-005` + признак принадлежности к библиотеке / очистка временных записей для `NEW-B-002` в связке с `Downloads.kt:175-189` и `LibraryRepository.kt:832-835`), экспорт `schemas/ru.nedotify.app.data.LibraryDatabase/7.json`.
  - Локальные дубли и обложки: `data/LibraryRepository.kt:708-730, 748-763, 790-810, 852-861` + `Models.kt:124-129, 339-352` (`DBSEC-008`).
  - Безопасность и экспорт/бэкап: `downloads/AudioFileExporter.kt:42-60, 122-127` (`DBSEC-006`), `AndroidManifest.xml:32` + `CrashReport.kt:19-95` (`DBSEC-007` совместно с `ARCH-010`), `MainActivity.kt:93-101` + `ProviderConnections.kt:251-259` + `ConnectionsViewModel.kt:202-205` (`DBSEC-009`), `data/ProviderAuth.kt:130-131` (`DBSEC-010` — лимит 8 МБ для `playlists/<uuid>`), `data/BackupCodec.kt:42-52, 110-127, 158-175` + `BackupExport.kt` (`DBSEC-012`).
- **Зависимости:** После `DBSEC-003` (W1.1); объединить схему Room `DBSEC-004` + `PERF-005` + `NEW-B-002` (и сразу закрыть проверку `DBSEC-013`) в одну миграцию `6 -> 7`.
- **Риски:** Тщательно проверить `PRAGMA foreign_key_check` при очистке старых сирот в `history` и не сломать отображение failed-карточек в `DownloadsScreen`.
- **Тесты:** `MigrationTestHelper` (`6 -> 7`), `BackupExportTest`, `BackupCodecTest`, `AudioFileExporterTest`, `ConnectionsControlsTest`, `LibraryDatabaseTest`, integration-тест `Downloads.enqueue(unseenTrack)`.

### W2.3. Архитектура, кэш потоков, состояние ViewModel и отказоустойчивость (8 задач)
- **Включённые ID:** `ARCH-003`, `ARCH-004`, `ARCH-005`, `ARCH-006`, `ARCH-007`, `ARCH-008`, `ARCH-009`, `ARCH-010`
- **Точки изменений:**
  - `data/LibraryRepository.kt:54-82, 461-471, 662-663, 698-703, 795-823` + `StreamCache.kt:44-67` + `MusicSearch.kt:53-94` (`ARCH-003` — сохранение `ProviderMapping`, `ARCH-004` — прогрев `StreamCache` на пробах).
  - `ui/state/WelcomeViewModel.kt:136-138, 272-295` (`ARCH-005` — `_draft.update {}`), `ui/state/ConnectionsViewModel.kt:81-91, 99-129, 149-173` (`ARCH-006` — `_playlistLink.update {}`).
  - `data/AllocationGuard.kt:3-14`, `ProviderHttp.kt:60-72`, `ProviderPayload.kt:26-50`, `SourceJson.kt:8-29`, `Sources.kt:54-69, 169` (`ARCH-007` — `allocationSafe`).
  - `data/LibraryRepository.kt:398`, `SourceDeadline.kt:15-19`, `player/PlaybackService.kt:458-493, 572-594` (`ARCH-008` — гонка `offline(true)`).
  - `data/DiscoveryController.kt:36-41, 130-133, 162-183` + `Models.kt:162-163, 310-311` (`ARCH-009` — изоляция `smartTrackState` от 750 мс тиков прогресса загрузок).
  - `CrashReport.kt:24-49` + `AndroidManifest.xml:32` (`ARCH-010` — делегирование `UncaughtExceptionHandler` и `:crash` процесс).
- **Тесты:** `SearchRequestControllerTest`, `WelcomeAndLyricsStateTest`, `ConnectionsControlsTest`, `ProviderPayload` OOM-тесты, `PlaybackService` offline-тесты.

### W2.4. Поиск, ранжирование, дедупликация и стабильность каталогов (8 задач)
- **Включённые ID:** `SRCH-006`, `SRCH-007`, `SRCH-008`, `SRCH-009`, `SRCH-010`, `SRCH-011`, `SRCH-012`, `SRCH-013`
- **Точки изменений:**
  - `data/LibraryRepository.kt:523-537` (`SRCH-006` — убрать ранний `return@channelFlow` перед `localSmart` и `lyricsTask`).
  - `data/MusicCatalogRepository.kt:54-57, 66-78, 106-164, 179-192` (`SRCH-007` — сортировка треков с `nullsLast()`, ключ `albumArtist`, целевые SQL).
  - `data/YouTubeCatalog.kt:73-85` + `Sources.kt:510-520` (`SRCH-008` — `ReleaseType.SINGLE` и изоляция полок дискографии), `Sources.kt:250-265` (`SRCH-009` — fallback `users/{id}/tracks`).
  - `data/DiscoveryController.kt:136, 162-183` (`SRCH-010` — кэш последнего `SmartTrackState`), `ui/state/SearchRequestController.kt:46-51, 112` + `Models.kt:191-199` (`SRCH-011` — обновление локальных статусов без обнуления выдачи и сетевого перезапуска).
  - `data/SmartSearchRanker.kt:50-65, 199-238, 249-258` (`SRCH-012` — дедупликация `" - Topic"` / `"Artist - Title"`, `SRCH-013` — приоритет верифицированного `CatalogArtist` в «Лучшем результате»).
- **Тесты:** `MusicSearchTest`, `MusicCatalogTest`, `SmartSearchRankerTest`, `SearchRequestControllerTest`, `SourceContractTest`.

### W2.5. Система скачивания и источники аудио (6 задач)
- **Включённые ID:** `DL-007`, `DL-008`, `DL-009`, `DL-010`, `DL-011`, `DL-012`
- **Точки изменений:**
  - `downloads/TrackDownloadWorker.kt:116-121, 153-160` + `DownloadPolicy.kt:181-195` (`DL-007` — `99%` перед `verifyAudio`, запрет 4× retry при `audioDurationDefect`).
  - `downloads/ProgressiveDownloadHttp.kt:51-56, 75-76, 127-130, 206-212` (`DL-008` — разрешение `206` при `start == 0L`, `@Volatile` поля отмены).
  - `downloads/Downloads.kt:45, 80-90` + `ui/LibraryScreen.kt:90, 131, 169` + `HomeScreen.kt:55` (`DL-009` — пакетный `enqueueAll` без 18 простаивающих `Worker` в `JobScheduler`).
  - `data/Sources.kt:155, 165-174, 194-200, 366-387, 409-412` + `DownloadStorage.kt:112-120` (`DL-010` — приоритет `hq` HLS при `"high"`, кэш `clientId`, retry на 401/403).
  - `data/CatalogMatcher.kt:20, 52-53, 104-121` + `Sources.kt:199` (`DL-011` — соавторы `&`/`feat.`/`ft.` и `-t500x500` обложка SoundCloud).
  - `data/VkPlaylistClient.kt:137-139, 177-203, 427-442, 457-476` + `MediaUrlPolicy.kt:159` (`DL-012` — проброс 403/429 `Retry-After` в `reloadAudioStream`, сохранение `access_key`/позиции, allow-list CDN VK).
- **Зависимости:** `DL-010` (`hq` HLS) включается **строго после** `DL-002` (Wave 1); `DL-007` координируется с `PERF-001` (Wave 1); `DL-009` опирается на канал ошибок `ARCH-001`.
- **Тесты:** `DownloadWorkerContractTest`, `ProgressiveDownloadHttpTest`, `DownloadRetryDeferralTest`, `SoundCloudSingleFlightTest`, `CatalogMatcherRegressionTest`, `VkPlaylistClientTest`.

### W2.6. Воспроизведение и кроссфейд `DualDeckPlayer` (6 задач)
- **Включённые ID:** `PLAY-006`, `PLAY-007`, `PLAY-008`, `PLAY-009`, `PLAY-010`, `PLAY-011`
- **Точки изменений:**
  - `player/PlaybackService.kt:429, 469-492, 526-566` + `DualDeckPlayer.kt:61, 117-123, 163-204, 279-313, 419, 435-445` (`PLAY-006` сброс `suppressError` при `retry.skipped`, `PLAY-008` `finishIfEnded()` при исключении `autoplayPolling`, `PLAY-011` стабилизация `standby` при буферизации/ошибке и инвалидация кэша).
  - `ui/state/PlaybackConnection.kt:191-195, 216, 297, 330, 348-368` + `ui/LibraryScreen.kt:98, 130, 163-167` + `ui/HomeScreen.kt:54` (`PLAY-007` — `invalidate` при ручном `prepare()`, `PLAY-009` — быстрый выход `startFlow()` при паузе/пропуске, `PLAY-010` — идемпотентный `playCollection(..., shuffled = true)`).
- **Тесты:** `DualDeckRegressionTest`, `PlaybackGateWiringTest`, `PlaybackSourcesTest`, `NowPlayingQueueTest`.

### W2.7. Производительность: 5 000+ треков, GPU/Compose, БД, изображения и алгоритмы (11 задач)
- **Включённые ID:** `PERF-002`, `PERF-003`, `PERF-004`, `PERF-005`, `PERF-006`, `PERF-007`, `PERF-008`, `PERF-009`, `PERF-010`, `PERF-011`, `PERF-012`
- **Точки изменений:**
  - Масштабирование списков/БД/алгоритмов 5 000+: `LibraryViewModel`/`LibraryScreen`/`LibraryOverview`/`TrackRow` (`PERF-002`), `LibraryRepository.scanMediaStore` + `Models.kt` keyset `searchPage` + `Index("state")` (`PERF-005`), пакетный `LibraryDao.importPlaylist` (`PERF-006`), проверка кэша до `allDiscoveryCandidates` + бакетизация `heardTracks` + подзапрос `recent()` (`PERF-008`), коалесценция батчей и увеличение `SearchRankingCache` (`PERF-010`), троттлинг `StatFs` + фильтрация `reconcile()` + очистка `Mutex`-мап (`PERF-011`), ленивый `machineFingerprint` + быстрый путь без `Jsoup.parse` + $O(W \cdot H)$ blur + `JsonShape.whitespace` (`PERF-012`).
  - Графика, обложки и polling без деградации качества (§ 8): изоляция `NeDotifyTheme`/`animatedPalette`, удаление лишнего `hazeSource` (`MusicApp:204`), объединение blur (`PERF-003`), Draw-фаза в `LyricsView.kt` (`PERF-004`), `queueVersion` + `Dispatchers.Default` encode + событийный `autoplayPolling` + окно `DualDeckPlayer` (`PERF-007`), кэш `canonicalFile` + `LruCache` обложек + `rememberArtworkModel` в `BrandedProfileScreen` (`PERF-009`).
- **Тесты:** `LibraryDatabaseTest`, `SmartPlaylistSqlBugTest`, `BrandedLibraryNativeTest`, `ChromeBackdropNativeTest`, `LyricsNativeValidationTest`, `QueueCheckpointTest`, `ImageHttpTest`, `DesktopLibraryConverterTest`, `DownloadCancellationTest`.

### W2.8. Импорты, тексты песен, локальный скан и история прослушивания (9 задач)
- **Включённые ID:** `FEAT-005`, `FEAT-006`, `FEAT-007`, `FEAT-008`, `FEAT-009`, `FEAT-010`, `FEAT-011`, `FEAT-012`, `FEAT-013`
- **Точки изменений:**
  - `ConnectionsViewModel.kt:49-54, 175-200` + `PlaylistLinkControls.kt:220-246` (`FEAT-005`), `PlaylistTextAndFileParser.kt:177-199` + `PlaylistLinkImporter.kt:107-109` (`FEAT-006` — UTF-16/CP1251 + приватные ссылки SoundCloud `s-...`), `WelcomeViewModel.kt:87-134, 220-270` (`FEAT-007` — `SavedStateHandle`).
  - `DesktopLibraryConverter.kt:79-86, 150-162, 241-258` + `DesktopLibraryImport.kt:76` (`FEAT-008` — источники `deezer`/`spotify`/`lmusic`, `sort="artist"`, граничные `20_000`).
  - `LyricsCascade.kt:47-55, 62-71, 91-115` (`FEAT-009`), `LyricsView.kt:142-164, 210, 255-296, 748-808` + `LyricsData.kt:47-50, 141-155` (`FEAT-010`), `LyricsViewModel.kt:43-44, 58, 63` + `LyricsClient.kt:61` (`FEAT-011`).
  - `ListeningClock.kt:4-16` + `ListeningHistory.kt:14-20` + `PlaybackService.kt:413-423` (`FEAT-012`), `LibraryRepository.kt:708-771` + `LocalAudioMetadata.kt:23-35, 49` (`FEAT-013` — `<250` прогресс, `application/ogg`, уборка осиротевших `.img` совместно с `ARCH-011`).
- **Тесты:** `PlaylistTextAndFileParserTest`, `DesktopLibraryImportTest`, `LyricsCascadeTest`, `LyricsView`/`WordSync` тесты, `ListeningHistoryTest`, `LocalImportBatchTest`.

---

## 5. Волна 3 (`P3` — Граничные кейсы, полировка UX и вторичные утечки, 26 задач)

### W3.1. UI/UX, навигация и визуальные исправления (7 задач)
- **Включённые ID:** `UI-007`, `UI-015`, `UI-016`, `UI-017`, `UI-018`, `UI-019`, `UI-020`
- **Точки изменений:** `BackgroundSetupWorkers.kt:173` (`UI-007` — `ic_notification_soneth`), `MiniPlayer.kt` + `TrackRow.kt` (`UI-015` — вёрстка 296–320dp), `MusicApp.kt` (`UI-016` — сброс микса/умного при клике по текущей вкладке, `UI-019` — `LocalBackdrop`/`AnimatedIcon` pointerInput, `UI-020` — `AppPage.PROFILE_HOME` в `canGoBack`), `BrandedSlider.kt:124-171` (`UI-017` — RTL), `MainActivity.kt` + `DownloadsScreen.kt` + `CatalogScreens.kt` (`UI-018` — splash theme + 48dp touchTarget + кнопки диалога).
- **Тесты:** `NavigationTest`, `LiquidUiPolishNativeTest`, `TrackRowContentTest`.

### W3.2. Инициализация, SAF-гранты, гонка обложек, лирика и кроссфейд (6 задач)
- **Включённые ID:** `ARCH-011`, `ARCH-012`, `ARCH-013`, `ARCH-014`, `ARCH-017`, `NEW-A-001`
- **Точки изменений:**
  - `NeDotifyApp.kt:47-51` (`ARCH-017` — сброс закэшированного сбоя `bootstrap` для кнопки «Повторить»).
  - `FeatureViewModel.kt:25-31` + `LibraryViewModel.kt:39-44` + `ProfileViewModel.kt:54-56` (`ARCH-013` + `NEW-A-001` — единый `withContext(NonCancellable)` в `releaseDocumentIfUnused`).
  - `LibraryRepository.kt:720-728, 774-782, 853-861` + `LocalAudioMetadata.kt` (`ARCH-011` — синхронизация удаления `.img`), `LyricsClient.kt` + `LyricsViewModel.kt` (`ARCH-012` — ключ без жёсткой привязки к `durationMs == 0`), `PlaybackService.kt:626-637` (`ARCH-014` — сохранение кроссфейда и батч-обновление очереди).
- **Тесты:** `MainActivityBootstrapTest`, тесты отмены `LibraryViewModel`/`ProfileViewModel`, `LocalArtworkTest`, `DualDeckRegressionTest`.

### W3.3. Поиск, экспорт M4A, плеер-транспорт и OAuth redirect URI (7 задач)
- **Включённые ID:** `SRCH-014`, `SRCH-015`, `SRCH-016`, `DL-013`, `PLAY-012`, `PLAY-013`, `DBSEC-011`
- **Точки изменений:** `SearchContent.kt:164-177, 326-333` + `SmartSearchText.kt` + `SmartRules.kt` + `BrandedPlaylistPage.kt` (`SRCH-014`, `SRCH-015` — `"local"`, `"!!!"`, `'ё'->'е'`, `SRCH-016` — «Показать больше»), `AudioFileExporter.kt` + `ExportAudioWorker.kt` + `MediaUrlPolicy.kt:158, 193` (`DL-013`), `PlaybackConnection.kt:82-97, 287-328` + `PlaybackService.kt:221-229` (`PLAY-012`, `PLAY-013`), `AndroidManifest.xml:25-30` (`DBSEC-011` — документация/ужесточение обработки redirect без App Links домена).
- **Тесты:** `SmartRulesTest`, `SmartSearchRankerTest`, `AudioFileExporterTest`, `NowPlayingQueueTest`, `AuthPkceTest`.

### W3.4. Кэши/IO и тонкая настройка рекомендаций/EQ/разрешений (6 задач)
- **Включённые ID:** `PERF-014`, `PERF-015`, `FEAT-014`, `FEAT-015`, `FEAT-016`, `FEAT-017`
- **Точки изменений:** `StreamingCacheEvictor.kt:14-20` + `LyricsDiskCache.kt:93, 112-113` + `PreferencesLayer.kt:285-294` + `ImageHttp.kt:36-46` (`PERF-014`), `ListeningReports.kt:146-164` + `DiscoveryController.kt` (`PERF-015` — троттлинг фоновых пересчётов на 5-с тики `history`), `MainActivity.kt` + `WelcomePermissions.kt` (`FEAT-014`), `EqualizerBands.kt` + `AudioSettingsControls.kt` (`FEAT-015`), `DiscoveryEngine.kt:187-205` (`FEAT-016`), `RiffDiscovery.kt:215-225` (`FEAT-017`).
- **Тесты:** `StreamingCacheEvictorTest`, `ListeningReportsTest`, `EqualizerBands` тесты, `DiscoveryEngine` / `RiffDiscovery` тесты.

---

## 6. Волна 4 (`P4` — Технический долг, продуктовые улучшения и тесты, 18 задач)

### W4.1. Архитектурный рефакторинг, сборка и оптимизация старта (4 задачи)
- **Включённые ID:** `ARCH-015`, `ARCH-016`, `PERF-013`, `PERF-016`
- **Точки изменений:** Разделение `LibraryRepository` (901 строка) и `PlaybackService` (905 строк) на сфокусированные компоненты (`ARCH-016`), унификация `DiscoveryController` между `HomeViewModel`/`LibraryViewModel` и общих скоупов/клиентов (`ARCH-015`), замена дубликата `onboarding-artists/6.jpg` + `LazyVerticalGrid` + `Baseline Profile` + отказ от wildcard `material-icons-extended` (`PERF-013`), потоковый скрапинг без 16 МБ `String` + уборка холодного `listFiles()` (`PERF-016`).

### W4.2. Продуктовые улучшения поиска, загрузок и плеера (6 задач)
- **Включённые ID:** `SRCH-017`, `SRCH-018`, `SRCH-019`, `DL-014`, `PLAY-014`, `PLAY-015`
- **Точки изменений:** Кнопка «Скачать альбом» в `AlbumScreen` + опциональная видео-полка YouTube (`SRCH-017`), баланс таймаутов `CatalogMatcher` + cooldown `QuotaException` Deezer (`SRCH-018`), батчинг мелких проб в `publishAvailableSearchHits` с сохранением ветки `"all"` (`SRCH-019`), сохранение `percent` при возобновлении загрузки + `originSource` в `fetchHls` (`DL-014`), дебаунс `refreshQueueSources` + ленивый `OriginIslandExperimentalAdapter` (`PLAY-014`), `prepareVerifiedPlayback` в `playNext` + `contentIntent` + `"0 дБ"` (`PLAY-015`).

### W4.3. Улучшения отчётов, контрактов БД и расширение тестового покрытия (8 задач)
- **Включённые ID:** `UI-022`, `UI-023`, `UI-024`, `DBSEC-013`, `DBSEC-014`, `FEAT-018`, `FEAT-019`, `FEAT-020`
- **Точки изменений:** Защитное выравнивание массивов EQ (`UI-022`), замена избыточных `LazyRow(userScrollEnabled = false)` (`UI-023`), фикс опечатки `schema(5)` в `LibraryMigrationJvmTest.kt:91` и `MigrationTestHelper` для всех миграций (`DBSEC-013`), `h.listenedMs > 0` в `LibraryDao.recent()` (`DBSEC-014`), опциональный календарный режим отчётов (`FEAT-018`), офлайн-фолбэк `DiscoveryEngine` (`FEAT-019`), кэш/backoff Last.fm (`FEAT-020`), новые UI-тесты в `androidTest/ui/` (`UI-024`).

---

## 7. Сквозные команды верификации после каждой волны

```powershell
# 1. Быстрая сборка + JVM unit-тесты (через ASCII junction для обхода кириллицы в пути)
powershell -ExecutionPolicy Bypass -File .\verify.ps1

# 2. Полный прогон unit-тестов и Android Lint
powershell -ExecutionPolicy Bypass -File .\tools\run-unit-tests.ps1 -Tasks ':app:testDebugUnitTest,:app:lintDebug' -RerunTasks -Summarize

# 3. Инструментальные Compose/Room/Media3 тесты (требует онлайн-эмулятор или устройство, сейчас emulator-5554 offline)
./gradlew.bat :app:connectedDebugAndroidTest

# 4. Проверка живых сетевых провайдеров (после правок Sources / YouTube / SoundCloud / Yandex / VK / Deezer)
./gradlew.bat :app:testDebugUnitTest --tests "*.LiveProviderProbeTest" -PliveProviderProbes=true
```
