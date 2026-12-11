# Комплексный технический аудит системы скачивания треков (`NeDotify_Android` / Soneth)

**Целевой проект:** `c:\Users\Артур\NeDotify\NeDotify_Android` (`ru.nedotify.app`, `minSdk = 31`, `targetSdk = 37`, `compileSdk = 37`, `versionName = 3.2.1`)  
**Базовая точка Git:** `HEAD = 6aeb1f4` (`Prepare Android beta v2 release`) + незакоммиченное рабочее дерево (`191` запись в `git status --short`: `133` изменённых отслеживаемых файла, `58` неотслеживаемых файлов; все ссылки на код и выводы аудита проверены по актуальному состоянию файлов на диске).  
**Область:** Исключительно Android-проект `NeDotify_Android` (проекты Linux и Windows не затрагивались).  
**Дата проведения:** `2026-12-06`

---

## 1. Краткое резюме аудита

### 1.1. Ключевые выводы и общий вердикт
Аудит охватил сквозной жизненный цикл скачивания и экспорта музыкальных треков в `NeDotify_Android` — от UI-триггеров и поиска/каталога до `WorkManager`, сетевых клиентов, HTTP Range/HLS-транспорта, кэширования `SimpleCache`, PCM-верификации аудио, Room-машины состояний, экспорта в M4A и взаимодействия с плеером `PlaybackService`.

По сравнению со снимком `HEAD = 6aeb1f4` и предыдущим отчётом `AUDIT_SEARCH_DOWNLOAD.md` в текущем рабочем дереве уже устранены несколько тяжёлых проблем (включая сохранение HLS-сегментов при повторном получении подписанных URL `DL-002`, неверную классификацию ошибок плеера в `PlaybackService` `DL-003`, разделение `delayedOrigins` в `DownloadResolution` `NEW-B-001`, обход >64 КБ ID3v2 в `probeYandexMp3Duration` ч.1 `DL-006`, fallback-ветку `SoundCloudClient.artistPage` `SRCH-009`, сохранение `YouTubeGuestAudioUnavailable` в пробах поиска `SRCH-002` частично, пагинацию и навигацию поиска `SRCH-001`, `SRCH-011`, `SRCH-016`).

Несмотря на эти улучшения, **система скачивания в текущем виде не готова к стабильному массовому релизу**:

1. **YouTube / YouTube Music и каталожные источники (Spotify/iTunes, Deezer) фактически не имеют активного пути прямого скачивания (`AUD-001`, Critical):** в `LibraryRepository.resolveDownload` все `needsMatch`-источники (`youtube`, `vk`, `yandex`, `spotify`, `deezer`) ищутся **только** на SoundCloud (`soundCloud.search` + `trySoundCloud`), а `InnerTubeClient.resolve` (`youtube.resolve`) и `youtube.search` при скачивании не вызываются никогда. Единственный шанс скачать без копии на SoundCloud — пассивное попадание в ещё не истёкший in-RAM `StreamCache` (`streams.fresh`) от недавнего прослушивания, но и при 401/403 на этом URL `StreamCache.invalidate` не вызывается (`AUD-002`, High), а сам `InnerTubeClient` страдает от рассинхронизации заголовков `ANDROID_MUSIC` + Windows Chrome UA, отсутствия `visitorData`/`poToken` и игнорирования `signatureCipher`/live/`audioTrack` (`AUD-004`, `AUD-006`, `AUD-007`).
2. **Массовое скачивание и очереди `WorkManager` перегружают планировщик (`AUD-003`, Critical):** при скачивании плейлиста/подборки UI в цикле `forEach` ставит десятки/сотни независимых `OneTimeWorkRequest`. WorkManager запускает до 20 `TrackDownloadWorker` одновременно, из которых 18 блокируются на `Semaphore(2)` (`downloads.slots`) **до** вызова `setForeground()`, сжигая 10-минутный бюджет `JobScheduler` и рискуя получить `ForegroundServiceStartNotAllowedException` при сворачивании приложения.
3. **Высокая хрупкость SoundCloud HLS/Progressive и сетевых сбоев (`AUD-009`..`AUD-015`, High):**
   - При настройке `"high"` SoundCloud скачивает `sq` progressive (128 kbps MP3) вместо `hq` HLS (256 kbps AAC), а для `"standard"` `verifyVod` выбирает минимальный битрейт (`AUD-009`).
   - `SoundCloudClient.resolve(rendition)` не сбрасывает `clientId` при `401`/`403` и не ретраится (`AUD-010`), а холодный скрап `client_id` (до 12 с) превышает 2с/4с/5.5с бюджеты для сохранённых `ProviderMapping` и поисковых проб (`AUD-011`).
   - `verifyAudio` для HLS жёстко ограничен 180 секундами и декодирует весь поток в PCM на `Looper.getMainLooper()` (`AUD-012`), что срывает скачивание длинных DJ-миксов (>45–60 мин) и тормозит UI, после чего `TrackDownloadWorker` 4 раза подряд заново скачивает и удаляет файл (`AUD-015`).
   - При обрыве сети (`IOException`) на SoundCloud-кандидате воркер вместо `Result.retry()` перебирает альтернативных кандидатов и удаляет валидный `ProviderMapping` в Room (`AUD-014`).
4. **Нарушения интеграции с Android Lint, UI-удалением и платформой:**
   - Сборка `:app:lintDebug` завершается с **ошибкой (`EXIT_CODE=1`)** из-за `UnsafeOptInUsageError` в `DownloadStorage.kt:73` (`AUD-019`, High).
   - Удаление загрузки в `DownloadsViewModel.removeDownload` безусловно требует подключения `MediaController` к `PlaybackService`, блокируя удаление даже `queued`/`paused`/`failed` задач при недоступном сервисе (`AUD-016`, High).
   - Существует критический пробел тестового покрытия: `DownloadWorkerContractTest` проверяет `TrackDownloadWorker.kt` только статическим `String.indexOf(...)`, а ни один тест на JVM или эмуляторе фактически не запускает `TrackDownloadWorker.doWork()` или `RemoveDownloadWorker.doWork()` в рантайме.

### 1.2. Дельта по гипотезам из `AUDIT_SEARCH_DOWNLOAD.md` (35/35)
Из 35 гипотез, извлечённых из `AUDIT_SEARCH_DOWNLOAD.md` (`14` `DL-*`, `19` `SRCH-*`, `2` `NEW-B-*`) и перепроверенных по актуальному коду на диске:
- **7 полностью опровергнуты (уже исправлены в текущем рабочем дереве):** `DL-002`, `DL-003`, `NEW-B-001`, `SRCH-001`, `SRCH-009`, `SRCH-011`, `SRCH-016`.
- **4 частично исправлены (содержат подтверждённые остаточные дефекты):** `DL-006` (ID3v2 >64 КБ исправлено, гостевая подпись Яндекс остаётся), `SRCH-002` (`YouTubeGuestAudioUnavailable` исправлено, прочие `SourceFailure(httpCode = null)` остаются), `SRCH-008` (изоляция полок дискографии исправлена, сброс `ReleaseType.SINGLE` остаётся), `SRCH-015` (сворачивание `'ё'` в локальном поиске списков исправлено, `"!!!"` в `SmartSearchRanker` и `'ё'` в `SmartRules`/`search("local")` остаются).
- **24 полностью подтверждены** по актуальному исходному коду (см. подробную таблицу в § 3.3).

---

## 2. Текущая архитектура системы скачивания

### 2.1. Сквозной жизненный цикл трека
1. **UI-триггеры и ViewModel-уровень:**
   - Одиночное скачивание и экспорт M4A вызываются из меню/строки трека (`TrackRow.kt:85, 88, 187, 193-196`), экранов каталога/поиска/библиотеки (`CatalogScreens.kt`, `SearchContent.kt`, `PlaylistLinkControls.kt`) через `DownloadsViewModel.download(track)` и `DownloadsViewModel.downloadAudioFile(track)` (`DownloadsViewModel.kt:34-51`).
   - Массовое скачивание в `LibraryScreen.kt:97, 138, 176` и `HomeScreen.kt:55` перебирает список `downloadable.forEach { downloadsModel.download(it) }` на `Main`-потоке, запуская отдельную корутину `FeatureViewModel.task` на каждый трек.
   - Управление очередью (`DownloadsScreen.kt:71-112`): `pauseDownload`, `resumeDownload`, `removeDownload`, `exportDownload`, `cancelExportWait`. Разрешение `POST_NOTIFICATIONS` (Android 13+) запрашивается через `events.requestNotifications` -> `MainActivity.kt:234-238`.
2. **Оркестрация и постановка задач (`downloads/Downloads.kt`):**
   - `Downloads.enqueue(track)` (`Downloads.kt:175-190`) захватывает `commandLock(track.id)`, проверяет офлайн-режим, `localUri.isNotBlank()`, `canDownloadTrack(track)` (`ExtraTrackSources.kt:64-66`), вызывает `reconcileTrack(track.id)` и проверяет `canScheduleDownload(old?.state)`.
   - Далее вызывает `repository.prepareDownload(track)` (`LibraryRepository.kt:993-996` -> `LibraryWrites.guarded` -> `dao.remember(track)`), вставляет запись `OfflineDownload(track.id, generation = UUID, state = "queued", bytes = old?.bytes ?: 0)` (`putAndSchedule`, `Downloads.kt:91-106`) и ставит `OneTimeWorkRequestBuilder<TrackDownloadWorker>()` с `ExistingWorkPolicy.REPLACE`, ограничениями `NetworkType.CONNECTED` и `setRequiresStorageNotLow(true)`, политикой повтора `EXPONENTIAL, 30s`.
3. **Исполнение воркера и шлюз конкурентности (`TrackDownloadWorker.kt`, `DownloadGate.kt`):**
   - `TrackDownloadWorker.doWork()` (`TrackDownloadWorker.kt:41-223`) захватывает `downloads.trackLock(trackId)`, проверяет совпадение `generation`, допустимость `state in {"queued","preparing","downloading"}` и отсутствие офлайн-режима.
   - Вызывает `downloadGate(downloads.slots, ...)` (`DownloadGate.kt:16-17`), где `downloads.slots = Semaphore(2)` (`Downloads.kt:45`). Только **после** захвата слота семафора вызывается `tryDownloadForeground { setForeground(notification(track.title)) }` (`FOREGROUND_SERVICE_DATA_SYNC`), статус переводится в `"preparing"`, и управление передаётся в `app.repository.downloadWithCandidates(track, ...)`.
4. **Разрешение потока (`LibraryRepository.resolveDownload`, `LibraryRepository.kt:323-418`):**
   - Создаётся `DownloadResolution(DOWNLOAD_RESOLUTION_BUDGET_MS = 30_000L, ...)` с `delayedOrigins = mutableSetOf<String>()` (`DownloadResolution.kt:20`).
   - Для `track.source in {"vk", "yandex"}` выполняется одна попытка прямого `resolveWith` (`5_000L` / `6_000L` мс).
   - Для `needsMatch` (`"youtube"`, `"vk"`, `"yandex"`, `"spotify"`, `"deezer"`): сначала проверяется сохранённый в Room `ProviderMapping` (`source == "soundcloud"`) с лимитом `4_000L` мс, затем выполняются запросы `recordingQueries(track)` (`["${artist} ${title}", title]`) в `SoundCloudClient.search` (бюджет `18_000L` / `6_000L` мс), отбор до 3 кандидатов через `ResolutionIdentity.admittedInOrder` -> `CatalogMatcher.rankedMatches` и вызов `trySoundCloud`.
   - Для `"soundcloud"` вызывается `trySoundCloud(track, 0, metadataLimit = 18_000L)`. Для прочих (`"lmusic"`) — прямое `resolveWith` без fallback.
   - В конце (`413-416`) для `needsMatch || source == "soundcloud"` проверяется только прогретый в памяти `streams.fresh(streamKey(...))` с YouTube-URL.
5. **Передача байтов, хранение и верификация (`DownloadStorage.kt`, `ProgressiveDownloadHttp.kt`):**
   - `TrackDownloadWorker.transfer()` (`163-196`) проверяет `MediaUrlPolicy.acceptsAnySource(stream.url)`.
   - **Progressive (`mime != "application/x-mpegURL"`):** `DownloadStorage.downloader` (`272-298`) оборачивает `network.mediaHttp` (`MediaRedirectInterceptor` + `MediaPolicyInterceptor`) перехватчиком `ProgressiveDownloadHttp` (`If-Range` по `OFFLINE_VALIDATOR`, склейка коротких `206` в `joinRanges`) и `ProgressiveDownloader` в `SimpleCache(filesDir/offline-media, NoOpCacheEvictor, database)`.
   - **HLS (`mime == "application/x-mpegURL"`):** `storage.verifyVod` (`137-173`, бюджет 45 с) скачивает плейлист (`fetchHls`), выбирает медиавариант, `hlsPackage()` (`192-226`) отвергает live/пустые/DRM/`#EXT-X-GAP`, `canonicalHlsManifest()` (`72-85`) нормализует URL через `mediaIdentity()`, `prepareHls` (`228-243`) сохраняет сегменты при совпадении `HLS_REVISION`, затем работают `HlsDownloader` и `completeHls` (`264-270`).
   - `awaitDownload` (`386-390`) выполняет перенос на `Dispatchers.IO` с параллельными `watchdog` (`STALL_TIMEOUT_MS = 60_000L`) и `writer` (обновление Room >= 750 мс, уведомления > 2000 мс), проверяя `StatFs` (`MIN_FREE_BYTES = 64 MiB`, резерв `32 MiB`) и `MAX_DOWNLOAD_BYTES = 512 MiB`.
   - После `storage.prune(trackId, keep)` запускается `storage.verifyAudio` (`302-349`): `audioDurationDefect`, `MetadataRetriever` (progressive), `verifyAacSamples` (MP4/AAC) и полное декодирование `verifyDecodedAudio` через `ExoPlayerAssetLoader` на `Dispatchers.Main.immediate` / `Looper.getMainLooper()`.
   - При успехе `dao.completeDownload` переводит запись в `"complete"`, и прогревается обложка в Coil (`cacheTrackArtwork`).
6. **Экспорт в M4A и тегирование (`ExportAudioWorker.kt`, `AudioFileExporter.kt`, `AudioFileTags.kt`):**
   - `ExportAudioWorker` ждёт завершения загрузки до 8 мин (`observeDownload`), захватывает `exportSlot` (`Semaphore(1)`), вызывает `downloads.exportAudioFile` (под `trackLock(id)`), проверяет `StatFs >= max(64 MiB, saved.bytes * 2)`, перекодирует поток в AAC через Media3 `Transformer` (`InAppMp4Muxer`), дописывает iTunes-теги (`moov/udta/meta/ilst`, `©nam`, `©ART`, `©alb`, `covr`) и публикует в `MediaStore.Audio.Media` (`Music/NeDotify`).
7. **Взаимодействие с плеером и общим БД-провайдером (`NeDotifyApp.kt`, `PlaybackService.kt`, `OfflineSources.kt`):**
   - `NeDotifyApp.mediaDatabase` (`NeDotifyApp.kt:29`) представляет собой единый `StandaloneDatabaseProvider`, разделяемый между потоковым `audioCache` (`cacheDir/audio`, `StreamingCacheEvictor`) и постоянным `DownloadStorage.cache` (`filesDir/offline-media`, `NoOpCacheEvictor`).
   - `PlaybackService` (`651-676`) наблюдает `dao.downloads()`, воспроизводит `OfflineAsset` через `OfflineSources` (`storage.factory(id, online = false)` + `OfflineReadLeases`), а `Downloads.deleteTrack` и `RemoveDownloadWorker` синхронизируются с активным чтением через `OfflineReadLeases.withRemoval`.

### 2.2. Иерархия блокировок и машина состояний Room
- **Порядок блокировок (`Downloads.kt`, `OfflineSources.kt`, `LibraryWrites.kt`):**
  - `commandLocks.forTrack(id)` (`Downloads.kt:27-30, 38`) -> `packageIndexLock` (`40`) или `trackLocks[id]` (`39, 47`) или `trackLock(id).tryLock()` (`reconcileTrack`).
  - `trackLocks[id]` удерживается на всём протяжении `TrackDownloadWorker.doWork` (включая ожидание `slots = Semaphore(2)`), `RemoveDownloadWorker.doWork`, `Downloads.exportAudioFile` и `Downloads.deleteTrack`. Внутри удаления захватывается `offlineReads.withRemoval(id)` -> `LibraryWrites.lock`.
  - `exportSlot` (`Semaphore(1)`) захватывается до `trackLock(id)` (`ExportAudioWorker` -> `exportAudioFile`). Обратного захвата `trackLock -> exportSlot` нет; взаимных deadlock между мьютексами не выявлено.
- **Машина состояний `OfflineDownload.state` (`Models.kt:94-98, 353-373`):**
  `queued` -> `preparing` -> `downloading` -> `complete` | `paused` | `failed` | `removing` -> (удаление строки) | `remove_failed`. Переходы защищены оптимистичной проверкой `generation` (`UUID` задачи `WorkManager`) в SQL-методах `LibraryDao`.

---

## 3. Статистика обнаруженных проблем

### 3.1. Сводное распределение (всего: **63** проблемы `AUD-001`..`AUD-063`)

| Классификация | Critical | High | Medium | Low | Technical Debt | Итого |
|---|---:|---:|---:|---:|---:|---:|
| **Подтверждённый баг** | 2 | 17 | 23 | 4 | 0 | **46** |
| **Потенциальная проблема** | 0 | 0 | 6 | 5 | 0 | **11** |
| **Архитектурная рекомендация** | 0 | 0 | 0 | 0 | 6 | **6** |
| **Всего по уровням серьёзности** | **2** | **17** | **29** | **9** | **6** | **63** |

- **Разбивка по уровням серьёзности:**
  - `Critical` (**2**): `AUD-001`, `AUD-003`.
  - `High` (**17**): `AUD-002`, `AUD-004`..`AUD-019`.
  - `Medium` (**29**): `AUD-020`..`AUD-048` (23 подтверждённых бага + 6 потенциальных проблем: `AUD-025`, `AUD-029`, `AUD-034`, `AUD-035`, `AUD-043`, `AUD-044`).
  - `Low` (**9**): `AUD-049`..`AUD-057` (4 подтверждённых бага: `AUD-049`, `AUD-053`, `AUD-054`, `AUD-056` + 5 потенциальных проблем: `AUD-050`, `AUD-051`, `AUD-052`, `AUD-055`, `AUD-057`).
  - `Technical Debt` (**6**): `AUD-058`..`AUD-063` (6 архитектурных рекомендаций).

> **Примечание о верификации ложного срабатывания (Phase 2 seam candidate):** при перекрёстной проверке на стыке `Downloads.deferRetry` <-> `LibraryDao` проверялась гипотеза о передаче старого `record.generation` в `catch`-блоке `Downloads.kt:129`. Прямое чтение актуального файла `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt:129-130` показало, что в коде уже передаётся `next.generation` (`dao.downloadState(next.trackId, next.generation, "failed", ...)`), а `record.generation` на строке 120 относится к ветке `dao.deferDownload(...) == 0`, где `generation` в БД не менялся. Кандидат исключён как ложное срабатывание; освободившийся идентификатор `AUD-019` присвоен подтверждённой ошибке Android Lint (`UnsafeOptInUsageError` в `DownloadStorage.kt:73`).

### 3.2. Таблица соответствия идентификаторов Фазы 1 (`YT`/`SC`/`SRC`/`INF`) и `AUD-*`

| Единый ID | Серьёзность | Категория | Исходные ID Фазы 1 / Источник | Ссылка в `AUDIT_SEARCH_DOWNLOAD.md` |
|---|---|---|---|---|
| `AUD-001` | `Critical` | `Подтверждённый баг` | `YT-001`, `SRC-001`, `SC-009` (часть) | `DL-001` |
| `AUD-002` | `High` | `Подтверждённый баг` | `YT-002`, `INF-002`, `SRC-010` (ч.2) | `DL-004` |
| `AUD-003` | `Critical` | `Подтверждённый баг` | `INF-001` | `DL-009` |
| `AUD-004` | `High` | `Подтверждённый баг` | `YT-003` | `DL-005` |
| `AUD-005` | `High` | `Подтверждённый баг` | `YT-004` | `SRCH-003` |
| `AUD-006` | `High` | `Подтверждённый баг` | `YT-005` | `SRCH-002` (остаток) |
| `AUD-007` | `High` | `Подтверждённый баг` | `YT-006` | — |
| `AUD-008` | `High` | `Подтверждённый баг` | `YT-007` | — |
| `AUD-009` | `High` | `Подтверждённый баг` | `SC-001` | `DL-010` (ч.1–2) |
| `AUD-010` | `High` | `Подтверждённый баг` | `SC-002` | `DL-010` (ч.4) |
| `AUD-011` | `High` | `Подтверждённый баг` | `SC-003`, `SRC-016` (бюджеты) | `SRCH-018` (ч.3) |
| `AUD-012` | `High` | `Подтверждённый баг` | `SC-004`, `INF-005` | — |
| `AUD-013` | `High` | `Подтверждённый баг` | `SC-005` | — |
| `AUD-014` | `High` | `Подтверждённый баг` | `INF-003` | — |
| `AUD-015` | `High` | `Подтверждённый баг` | `YT-011`, `SC-006` (повторы), `SRC-003`, `INF-004` | `DL-007` (ч.2) |
| `AUD-016` | `High` | `Подтверждённый баг` | `INF-007` | — |
| `AUD-017` | `High` | `Подтверждённый баг` | `SRC-002` | `SRCH-005` |
| `AUD-018` | `High` | `Подтверждённый баг` | `SRC-004` | `SRCH-004` |
| `AUD-019` | `High` | `Подтверждённый баг` | `:app:lintDebug` (`challenger_runtime_gen2` + код) | — |
| `AUD-020` | `Medium` | `Подтверждённый баг` | `YT-008`, `INF-006`, `INF-017` | `DL-008` |
| `AUD-021` | `Medium` | `Подтверждённый баг` | `YT-009` | — |
| `AUD-022` | `Medium` | `Подтверждённый баг` | `YT-010` | — |
| `AUD-023` | `Medium` | `Подтверждённый баг` | `YT-012`, `SC-009` (`CatalogMatcher`), `SRC-008` | `SRCH-018` (ч.1–2) |
| `AUD-024` | `Medium` | `Подтверждённый баг` | `YT-013` | `SRCH-008` (ч.2) |
| `AUD-025` | `Medium` | `Потенциальная проблема` | `YT-015` | — |
| `AUD-026` | `Medium` | `Подтверждённый баг` | `SC-007`, `SRC-005` (ч.1), `SRC-013` | `DL-011` (ч.1) |
| `AUD-027` | `Medium` | `Подтверждённый баг` | `SC-008`, `SRC-005` (ч.2) | `DL-011` (ч.2) |
| `AUD-028` | `Medium` | `Подтверждённый баг` | `SC-010` | `SRCH-013` |
| `AUD-029` | `Medium` | `Потенциальная проблема` | `SC-011` | — |
| `AUD-030` | `Medium` | `Подтверждённый баг` | `SRC-006`, `SRC-014` | `DL-012` |
| `AUD-031` | `Medium` | `Подтверждённый баг` | `SRC-007` | `DL-006` (ч.2) |
| `AUD-032` | `Medium` | `Подтверждённый баг` | `SRC-010` (ч.1) | — |
| `AUD-033` | `Medium` | `Подтверждённый баг` | `SRC-009` | `SRCH-014` |
| `AUD-034` | `Medium` | `Потенциальная проблема` | `SRC-012` | `SRCH-012` |
| `AUD-035` | `Medium` | `Потенциальная проблема` | `SRC-015` | — |
| `AUD-036` | `Medium` | `Подтверждённый баг` | `INF-008`, `SC-006` (прогресс) | `DL-007` (ч.1) |
| `AUD-037` | `Medium` | `Подтверждённый баг` | `INF-009` | `NEW-B-002` |
| `AUD-038` | `Medium` | `Подтверждённый баг` | `INF-010` | — |
| `AUD-039` | `Medium` | `Подтверждённый баг` | `INF-011`, `SRC-011` (ч.1) | `DL-013` (ч.1) |
| `AUD-040` | `Medium` | `Подтверждённый баг` | `INF-012`, `SRC-011` (ч.2) + лимит `ExportAudioWorker` | `DL-013` (ч.2) |
| `AUD-041` | `Medium` | `Подтверждённый баг` | `INF-013`, `SC-015` (ч.2) | `DL-014` (ч.1) |
| `AUD-042` | `Medium` | `Подтверждённый баг` | `INF-014`, `SC-015` (ч.4b) | — |
| `AUD-043` | `Medium` | `Потенциальная проблема` | `INF-018` | — |
| `AUD-044` | `Medium` | `Потенциальная проблема` | `INF-019` | — |
| `AUD-045` | `Medium` | `Подтверждённый баг` | Верифицировано из `AUDIT_SEARCH_DOWNLOAD.md` | `SRCH-006` |
| `AUD-046` | `Medium` | `Подтверждённый баг` | Верифицировано из `AUDIT_SEARCH_DOWNLOAD.md` | `SRCH-007` |
| `AUD-047` | `Medium` | `Подтверждённый баг` | Верифицировано из `AUDIT_SEARCH_DOWNLOAD.md` | `SRCH-010` |
| `AUD-048` | `Medium` | `Подтверждённый баг` | Верифицировано из `AUDIT_SEARCH_DOWNLOAD.md` | `SRCH-015` (остаток) |
| `AUD-049` | `Low` | `Подтверждённый баг` | `YT-014` | `SRCH-017` |
| `AUD-050` | `Low` | `Потенциальная проблема` | `SC-012` | — |
| `AUD-051` | `Low` | `Потенциальная проблема` | `SC-013`, `INF-020` (ч.2) | — |
| `AUD-052` | `Low` | `Потенциальная проблема` | `INF-020` (ч.1) | — |
| `AUD-053` | `Low` | `Подтверждённый баг` | `INF-015`, `SRC-011` (ч.3), `SC-015` (ч.1) | `DL-013` (ч.3), `DL-014` (ч.3) |
| `AUD-054` | `Low` | `Подтверждённый баг` | `INF-016`, `SC-015` (ч.3) | `DL-014` (ч.2) |
| `AUD-055` | `Low` | `Потенциальная проблема` | Верифицировано из `AUDIT_SEARCH_DOWNLOAD.md` | `SRCH-019` |
| `AUD-056` | `Low` | `Подтверждённый баг` | `SC-015` (ч.4a) | — |
| `AUD-057` | `Low` | `Потенциальная проблема` | Фаза 2 (стыки `quality` TOCTOU и `AudioFileTags`) | — |
| `AUD-058` | `Technical Debt` | `Архитектурная рекомендация` | `YT-016` | — |
| `AUD-059` | `Technical Debt` | `Архитектурная рекомендация` | `SC-014`, `SRC-016` | `DL-010` (ч.3) |
| `AUD-060` | `Technical Debt` | `Архитектурная рекомендация` | `SRC-017` | — |
| `AUD-061` | `Technical Debt` | `Архитектурная рекомендация` | `SRC-018` | — |
| `AUD-062` | `Technical Debt` | `Архитектурная рекомендация` | `SRC-019` | — |
| `AUD-063` | `Technical Debt` | `Архитектурная рекомендация` | `INF-021` | — |

### 3.3. Полная таблица верификации 35/35 гипотез из `AUDIT_SEARCH_DOWNLOAD.md`

| ID гипотезы | Статус проверки | Подтверждённые факты в актуальном коде на диске | Мастер-ID |
|---|---|---|---|
| `DL-001` | **Подтверждена** | `LibraryRepository.kt:367-416` (`needsMatch` опрашивает только SoundCloud; `youtube.resolve`/`search` не вызываются); `GuestDownloadTest.kt:153-159, 346-355`. | `AUD-001` |
| `DL-002` | **Опровергнута (исправлена)** | `DownloadStorage.kt:72-85, 221-259` использует `canonicalHlsManifest()` + `mediaIdentity()` (`MediaIdentity.kt:24-33, 53-68`); `prepareHls` при `sameRevision` удаляет только манифест. Проверено `DownloadStorageTest.kt:147-153, 178-207`. (Остаточный риск неизвестных CDN в `AUD-051`). | — (`AUD-051`) |
| `DL-003` | **Опровергнута (исправлена)** | `PlaybackService.kt:40-45, 519-527` проверяет `offlinePackageReadFailed(error.errorCode)` перед сменой статуса на `"failed"`. Проверено `DownloadStorageTest.kt:250-263`. | — |
| `DL-004` | **Подтверждена** | `LibraryRepository.kt:413-416` не вызывает `streams.invalidate(key)` при отказе `offer("youtube", cached)` с 401/403; ретрай переиспользует протухший URL (`DownloadKeys.kt:42`). | `AUD-002` |
| `DL-005` | **Подтверждена** | `Sources.kt:160, 494-495, 691-710` (контекст `ANDROID_MUSIC` + Windows Chrome UA; без `visitorData`/`poToken`/`signatureTimestamp`; без `signatureCipher`/muxed/резервных клиентов); `MediaUrlPolicy.kt:108, 164`; `MediaHttp.kt:91-93`. | `AUD-004` |
| `DL-006` | **Частично подтверждена** | **Ч.1 (ID3v2 >64 КБ) ИСПРАВЛЕНА:** `Sources.kt:90-123` + `Mp3StreamDuration.kt:17-28` пропускают `leadingId3TagLength`. **Ч.2 ПОДТВЕРЖДЕНА:** `CatalogProviders.kt:151-156` + `ProviderConnections.kt:396-400` не передают `YandexDownloadInfo.parameters` и `X-Yandex-Music-Client` в гостевом режиме. | `AUD-031` |
| `DL-007` | **Подтверждена** | `TrackDownloadWorker.kt:98-120, 151-158` (нет `99%` перед `verifyAudio`, `audioDurationDefect` обёрнут в `InvalidDownloadedAudio`); `DownloadPolicy.kt:75-82, 188` (4 попытки). | `AUD-015`, `AUD-036` |
| `DL-008` | **Подтверждена** | `ProgressiveDownloadHttp.kt:54-55, 75-76, 99-103, 127-130, 169` (отказ короткого `206` при `start==0` без сильного валидатора; нет `@Volatile`/лока на `response`/`followUp`). | `AUD-020` |
| `DL-009` | **Подтверждена** | `LibraryScreen.kt:97, 138, 176`, `HomeScreen.kt:55` циклом зовут `downloads.download(it)`; `TrackDownloadWorker.kt:197` + `DownloadGate.kt:16-17` ждут `Semaphore(2)` до `setForeground()`. | `AUD-003` |
| `DL-010` | **Подтверждена** | `Sources.kt:171, 183, 193-202, 228, 397-420` (`preferHls = false`, `clientId` в RAM, 3×8 МБ JS скрап, `resolve(rendition)` без сброса `clientId` на 401/403); `DownloadStorage.kt:151-154`. | `AUD-009`, `AUD-010`, `AUD-059` |
| `DL-011` | **Подтверждена** | `CatalogMatcher.kt:53-54` делит только по `", "` (игнорируя `embeddedArtistCollaborators` на стр. `20`); `Sources.kt:227` оставляет `-large` вместо `-t500x500` (`SoundCloudCatalog.kt:44-45`). | `AUD-026`, `AUD-027` |
| `DL-012` | **Подтверждена** | `VkPlaylistClient.kt:137-139, 261, 422-426, 431-446, 461-496`; `LibraryRepository.kt:132, 361, 1032`; `MediaUrlPolicy.kt:159`. | `AUD-030` |
| `DL-013` | **Подтверждена** | `AudioFileExporter.kt:64-70, 129-165` + `Downloads.kt:60-73`; `ExportAudioWorker.kt:50-51`; `MediaUrlPolicy.kt:158, 193, 199`. | `AUD-039`, `AUD-040`, `AUD-053` |
| `DL-014` | **Подтверждена** | `Downloads.kt:183` сбрасывает `total = -1, percent = -1f`; `TrackDownloadWorker.kt:209-221` без уведомления при сбое; `DownloadStorage.kt:178` использует `acceptsAnySource`. | `AUD-041`, `AUD-053`, `AUD-054` |
| `SRCH-001` | **Опровергнута (исправлена)** | `MusicApp.kt:148-151, 298` вызывает `openSmartPlaylist` -> `AppPage.LIBRARY_SECTION` напрямую (не зовёт `openLibrary("smart")` на `140-143`); `LibraryScreen.kt:59-64` читает `routeSmartId`. | — |
| `SRCH-002` | **Частично подтверждена** | `MusicSearch.kt:96` сохраняет `YouTubeGuestAudioUnavailable` через `publishUnverified(hit)` (`MusicSearchTest.kt:92-99`). Остаток подтверждён: прочие `SourceFailure(httpCode = null)` (`Sources.kt:697`) удаляют топ-2 при сохранении #3+. | `AUD-006` |
| `SRCH-003` | **Подтверждена** | `Sources.kt:497` (`"hl": "ru"`), `721` vs `YouTubeCatalog.kt:236, 240` (нет `"композиция"`, `"видео"` и фильтрации просмотров/длительности до `fallbackArtist`). | `AUD-005` |
| `SRCH-004` | **Подтверждена** | `SmartSearchRanker.kt:82-84, 99-107` (ограничение `term.length >= title.normalized.length + 3` и строгий `words.all(available::contains)`). | `AUD-018` |
| `SRCH-005` | **Подтверждена** | `CatalogProviders.kt:61, 67, 203-208, 215-218` (`yandexTrack` возвращает `null` для подкастов и безартистных треков, ломая `ids.any { it !in resolved }`). | `AUD-017` |
| `SRCH-006` | **Подтверждена** | `LibraryRepository.kt:625, 637, 665` (`return@channelFlow` на `637` отменяет `lyricsTask` и пропускает `onlineLyricsTask`; `696` отключает `smartLocalSearch` при `hasExactMatch(exact)`). | `AUD-045` |
| `SRCH-007` | **Подтверждена** | `MusicCatalogRepository.kt:109-126, 150-165, 180-192` (`tagged.all`, `localUri.isBlank()`, ключ `DeviceAlbum`, `LIMIT 500 OFFSET`); `Models.kt:217-218`. | `AUD-046` |
| `SRCH-008` | **Частично подтверждена** | **Изоляция сбоев полок дискографии ИСПРАВЛЕНА:** `Sources.kt:544-564`. **ПОДТВЕРЖДЕНО:** `YouTubeCatalog.kt:84` передаёт `kind.takeIf { it == ReleaseType.ALBUM }`, обнуляя `ReleaseType.SINGLE`. | `AUD-024` |
| `SRCH-009` | **Опровергнута (исправлена)** | `Sources.kt:289-292` делает fallback на `collection(apiJson("users/${key.id}/tracks", ...))`. | — |
| `SRCH-010` | **Подтверждена** | `DiscoveryController.kt:149, 178-199` (`WhileSubscribed(5_000)` + `.onStart { emit(SmartTrackState(id, emptyList(), loading = true)) }`) + `LibraryScreen.kt:118`. | `AUD-047` |
| `SRCH-011` | **Опровергнута (исправлена)** | `SearchRequestController.kt:66-93` обновляет только `localRefresh` и `publishRows(current)`, не сбрасывая `current.remote` и не перезапуская онлайн-поиск. | — |
| `SRCH-012` | **Подтверждена (потенц.)** | `SmartSearchRanker.kt:215-254` пропускает `durationMs <= 0`, не снимает `" - Topic"`/`"Artist - "`, запрещает внутриисточниковое слияние для `youtube`/`soundcloud`. | `AUD-034` |
| `SRCH-013` | **Подтверждена** | `SmartSearchRanker.kt:57-64, 75, 269-279` + `Sources.kt:268-270` (`reliability = 4` у SoundCloud `ALLOW` опережает `3` у верифицированного `CatalogArtist`). | `AUD-028` |
| `SRCH-014` | **Подтверждена** | `SearchContent.kt:410-417` (`catalogSourceLabel` без `"local"`, `"vk"`, `"yandex"`); `PlayerScreen.kt:131-140`; `ExtraTrackSources.kt:128`; `RiffDiscovery.kt:181`. | `AUD-033` |
| `SRCH-015` | **Частично подтверждена** | **ПОДТВЕРЖДЕНО:** `SmartSearchRanker.kt:70-71` отсекает `"!!!"`; `SmartRules.kt:121` и `LibraryRepository.kt:827` не сворачивают `'ё'`. **ИСПРАВЛЕНО:** `MusicSearch.kt:120` сворачивает `'ё'` в `BrandedPlaylistPage`, `LibraryOverview` и `searchLocalResults`; `LibraryOverview.kt:278` снял `.take(100)`. | `AUD-048` |
| `SRCH-016` | **Опровергнута (исправлена)** | `SearchContent.kt:210` проверяет `hasMore || results.size > section.previewSize`; `SearchContent.kt:221`, `SearchRequestController.kt:132-141` и `LibraryRepository.kt:567-581` реализуют пагинацию. | — |
| `SRCH-017` | **Подтверждена** | `CatalogScreens.kt:230-273` (`AlbumHeader` / `CatalogPlaybackButtons` без массового скачивания); `Sources.kt:515` фиксирует `Songs` фильтр `EgWKAQIIAWoMEA4QChADEAQQCRAF`. | `AUD-049` |
| `SRCH-018` | **Подтверждена** | `CatalogMatcher.kt:167, 174` обрывается на 401/403/429; `ExtraTrackSources.kt:51-52` + `SearchProviderBudget.kt:23` пропускают Deezer HTTP 200 `QuotaException`; `LibraryRepository.kt:1035-1036` (`4s/5.5s` < `12s`). | `AUD-011`, `AUD-023` |
| `SRCH-019` | **Подтверждена** | `MusicSearch.kt:103, 105, 108` публикует по одному треку, вызывая повторные `ranker.rank(hits)` в `SearchRequestController.kt:201, 244-250`. | `AUD-055` |
| `NEW-B-001` | **Опровергнута (исправлена)** | `DownloadResolution.kt:20, 28, 51` заменил глобальный флаг на `delayedOrigins = mutableSetOf<String>()`, подтверждено `GuestDownloadTest.kt:233-257`. | — |
| `NEW-B-002` | **Подтверждена** | `Downloads.kt:182` зовёт `repository.prepareDownload(track)` -> `dao.remember` (`LibraryRepository.kt:993-996`) до резолва; `RemoveDownloadWorker` (`TrackDownloadWorker.kt:318`) удаляет только `offline_downloads`. | `AUD-037` |

---

## 4. Все критические проблемы

### `AUD-001`
1. **Уникальный идентификатор:** `AUD-001`
2. **Уровень серьёзности:** `Critical`
3. **Затронутая платформа или компонент:** YouTube / YouTube Music, Spotify / iTunes, Deezer, VK Музыка, Яндекс Музыка (`LibraryRepository.resolveDownload`, `ExtraTrackSources`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ExtraTrackSources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/TrackRow.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:323-418` (`resolveDownload`), `367-404` (`needsMatch`), `413-416` (`streams.fresh`); `ExtraTrackSources.kt:59-66` (`catalogueAudioSources`, `canDownloadTrack`); `TrackRow.kt:85, 88`
6. **Подробное описание:** Для всех треков с `needsMatch == true` (`"youtube"`, `"vk"`, `"yandex"`, `"spotify"`, `"deezer"`, строка `367`) метод `resolveDownload` ищет аудио **исключительно** в SoundCloud (`dao.providerMappings` + `soundCloud.search` + `trySoundCloud`, строки `368-404`) и никогда не вызывает `youtube.resolve` (`InnerTubeClient.resolve`) или `youtube.search`, несмотря на то, что `canDownloadTrack` (`ExtraTrackSources.kt:64-66`) включает кнопки скачивания и M4A-экспорта для всех этих 7 источников, а `catalogueAudioSources` (`59-62`) декларирует `listOf("youtube", "soundcloud")` для Spotify и Deezer. Единственный путь скачать поток напрямую с YouTube — пассивное переиспользование уже имеющейся в RAM записи `streams.fresh(...)` (`413-416`), оставшейся от недавнего прослушивания или проактивной пробы.
7. **Первопричина:** Исключение прямых вызовов `youtubei/v1/player` и YouTube-поиска из `resolveDownload` (зафиксированное в контрактных тестах `GuestDownloadTest.kt:153-167, 346-368`) при одновременном предоставлении кнопок скачивания в UI для всех каталожных и потоковых источников.
8. **Условия возникновения:** Попытка скачать любой трек YouTube, Spotify/iTunes, Deezer (а также VK/Яндекс при отказе родного потока), если трек отсутствует на SoundCloud или не прошёл фильтрацию `CatalogMatcher` и не был только что воспроизведён через YouTube в текущей сессии.
9. **Способ воспроизведения:**
   1. Найти в поиске трек YouTube, Spotify/iTunes или Deezer, которого нет на SoundCloud, не запуская его воспроизведение.
   2. Нажать «Скачать для офлайн» или «Сохранить аудиофайл (M4A)».
   3. Загрузка завершается ошибкой `"Для этой записи нет доступного аудио для скачивания"`, даже если воспроизведение онлайн работает через YouTube.
10. **Последствия для пользователя:** Существенная доля треков YouTube, Spotify/iTunes и Deezer принципиально не скачивается и не экспортируется в M4A; при этом неудачная попытка через `prepareDownload` оставляет «фантомный» трек в библиотеке (`AUD-037`).
11. **Предлагаемый способ исправления:** Добавить управляемый fallback на YouTube (`youtube.resolve` для `"youtube"`, а также `youtube.search` + `CatalogMatcher` для каталожных/резервных источников после исчерпания кандидатов SoundCloud в бюджете `DownloadResolution`) после устранения проблем профиля InnerTube (`AUD-004`) и проверок длительности/эфиров (`AUD-006`, `AUD-015`).
12. **Риск регрессии при исправлении:** Средний — потребует пересмотра ожиданий `youtubeCalls == 0` в `GuestDownloadTest.kt:153-167, 346-368` и жёсткого контроля таймаутов/лимитов YouTube.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода + `GuestDownloadTest.kt`)
14. **Уровень уверенности:** `Высокий`

---

### `AUD-003`
1. **Уникальный идентификатор:** `AUD-003`
2. **Уровень серьёзности:** `Critical`
3. **Затронутая платформа или компонент:** Общая инфраструктура скачивания (`LibraryScreen`, `HomeScreen`, `Downloads`, `DownloadGate`, `TrackDownloadWorker`, `WorkManager`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/LibraryScreen.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/HomeScreen.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadGate.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`
5. **Конкретные строки и методы:** `LibraryScreen.kt:97, 138, 176`; `HomeScreen.kt:55`; `Downloads.kt:45, 80-96, 175-190` (`slots`, `request`, `putAndSchedule`, `enqueue`); `DownloadGate.kt:16-17` (`downloadGate`); `TrackDownloadWorker.kt:44, 52-56, 197, 304-306` (`doWork`, `tryDownloadForeground`)
6. **Подробное описание:** При массовом скачивании плейлистов, избранного или миксов UI в цикле `downloadable.forEach { downloadsModel.download(it) }` ставит в `WorkManager` десятки или сотни независимых `OneTimeWorkRequest`. По умолчанию `WorkManager` запускает до 20 `TrackDownloadWorker` одновременно, однако ограничение параллельности реализовано внутри уже стартовавших воркеров через `downloads.slots = Semaphore(2)` (`downloadGate`), причём захват семафора происходит **до** вызова `setForeground()`. До 18 воркеров простаивают в `doWork()` без foreground-статуса, сжигая 10-минутный лимит `JobScheduler`; при уходе приложения в фон освобождение слота вызывает `setForeground()` из фона, провоцируя `ForegroundServiceStartNotAllowedException` на Android 12+ и переводя задачу в фоновый режим `JobScheduler`.
7. **Первопричина:** Отсутствие персистентного диспетчера очереди поверх Room или сериализованной цепочки `WorkManager` — троттлинг через in-memory `Semaphore(2)` размещён внутри уже запущенных воркеров.
8. **Условия возникновения:** Нажатие «Скачать все» в плейлисте/библиотеке/на главном экране (>2 треков, критично при 10–20+ треках), особенно на мобильной сети, при длинных треках или сворачивании приложения.
9. **Способ воспроизведения:** Открыть плейлист из 20+ треков, нажать «Скачать все» и свернуть приложение; в `logcat` и `dumpsys jobscheduler` фиксируются до 20 активных `TrackDownloadWorker`, ожидание 18 воркеров на `Semaphore(2)`, `STOP_REASON_TIMEOUT` и падение `setForeground()` в `ForegroundFailureTest`-сценарии.
10. **Последствия для пользователя:** Массовые таймауты и перезапуски очереди при скачивании плейлистов, преждевременная остановка в фоне, повышенный расход батареи и циклы повторных поставок в очередь.
11. **Предлагаемый способ исправления:** Добавить пакетный метод `Downloads.enqueueAll(tracks)` и заменить запуск N параллельных `TrackDownloadWorker` на диспетчер из 1–2 постоянных воркеров очереди (выбирающих следующую `queued`-задачу из Room `offline_downloads` и входящих в `setForeground` сразу на старте активной пачки).
12. **Риск регрессии при исправлении:** Средний — требует обновления `reconcileTrack`, логики `pause`/`remove` и контрактных тестов (`DownloadGateTest`, `DownloadWorkerContractTest`).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода + `DownloadGateTest`)
14. **Уровень уверенности:** `Высокий`

---

## 5. Проблемы высокой серьёзности

### `AUD-002`
1. **Уникальный идентификатор:** `AUD-002`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** YouTube / `StreamCache` / `LibraryRepository` / `TrackDownloadWorker`
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/StreamCache.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadKeys.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaHttp.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:333-343` (`offer`), `413-416` (`resolveDownload`), `812-813` (`streamKey`); `StreamCache.kt:26-32` (`fresh`, `invalidate`); `TrackDownloadWorker.kt:199, 210-220`; `DownloadKeys.kt:40-44` (`downloadCanRetry`); `MediaHttp.kt:96-101`
6. **Подробное описание:** При обращении к закэшированному URL YouTube в `LibraryRepository.resolveDownload` (`413-416`) через `offer("youtube", cached)`, если `googlevideo.com` возвращает HTTP `401`/`403` (`MediaAccessFailure`), `404`/`410` или `InvalidDownloadedAudio`, запись в `StreamCache` (`streams.invalidate(key)`) нигде не инвалидируется. Поскольку `expire` в URL YouTube составляет ~6 часов, при автоматическом `Result.retry()` (`attempt = 1`) и при ручных повторах в течение часов `resolveDownload` снова извлекает тот же нерабочий URL, пока `downloadCanRetry(1, 403)` не вернёт `false` и не переведёт загрузку в `"failed"`.
7. **Первопричина:** Отсутствие вызова `streams.invalidate(key)` при отклонении кэшированного URL в `resolveDownload` (в отличие от `resolve(..., force = true)`).
8. **Условия возникновения:** Скачивание YouTube-трека с прогретой записью в `StreamCache`, когда CDN возвращает 401/403/404/410 до истечения локального `expiresAt`.
9. **Способ воспроизведения:** Воспроизвести YouTube-трек (прогрев `StreamCache`), затем запустить его скачивание без совпадения на SoundCloud при ответе `403` от `googlevideo.com` — обе попытки (`0` и `1`) обратятся к одному и тому же URL, после чего статус станет `"failed"`.
10. **Последствия для пользователя:** Автоматический ретрай на 401/403 гарантированно не работает, а ручной повтор остаётся заблокирован до перезапуска приложения или истечения 6-часового TTL.
11. **Предлагаемый способ исправления:** Немедленно вызывать `streams.invalidate(key)` при провале `offer("youtube", cached)` (401/403/404/410/`InvalidDownloadedAudio`) и при наличии прямого YouTube-резолва запрашивать свежую ссылку.
12. **Риск регрессии при исправлении:** Минимальный (`StreamCache.invalidate` защищён `Mutex`).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-004`
1. **Уникальный идентификатор:** `AUD-004`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** YouTube (`InnerTubeClient`, `MediaHttp`, `MediaUrlPolicy`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaUrlPolicy.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaHttp.kt`
5. **Конкретные строки и методы:** `Sources.kt:157-162` (`MusicNetwork.post`), `494-497` (`context`, `webContext`), `691-710` (`InnerTubeClient.resolve`); `MediaUrlPolicy.kt:108, 164`; `MediaHttp.kt:91-93`
6. **Подробное описание:** `InnerTubeClient.resolve` отправляет на `/youtubei/v1/player` мобильный контекст `ANDROID_MUSIC` (`7.27.52`, `androidSdkVersion = 30`) с десктопным `User-Agent` Windows Chrome 131 без `X-YouTube-Client-Name`/`Version`, а `MediaPolicyInterceptor` отправляет на `googlevideo.com` тот же Chrome UA и `Referer: https://music.youtube.com/`. Не запрашиваются `visitorData`, `poToken`, `signatureTimestamp`; игнорируются `signatureCipher`/`cipher` и muxed `formats`; отсутствует каскад резервных InnerTube-клиентов (`ANDROID_VR`, `IOS`, embed).
7. **Первопричина:** Упрощённая реализация одного клиента `ANDROID_MUSIC` поверх общего браузерного профиля заголовков `MediaUrlPolicy.USER_AGENT`.
8. **Условия возникновения:** Любой гостевой запрос к `/youtubei/v1/player` и последующая передача с `googlevideo.com`.
9. **Способ воспроизведения:** Запросить через `InnerTubeClient.resolve` видео с анти-бот проверкой или `signatureCipher` — сервер вернёт `LOGIN_REQUIRED`, пустую выборку форматов или `403` на `googlevideo.com`.
10. **Последствия для пользователя:** Повышенная частота ошибок `YouTubeGuestAudioUnavailable` и `403`, срывы воспроизведения, проб и кэшированного скачивания YouTube.
11. **Предлагаемый способ исправления:** Согласовать `User-Agent`, `Referer` и клиентские заголовки под каждый InnerTube-профиль, получать/передавать `visitorData` и добавить каскад резервных клиентов до выброса `YouTubeGuestAudioUnavailable`.
12. **Риск регрессии при исправлении:** Средний — требуется синхронное обновление `MediaHostPolicy` и тестов `MediaUrlPolicyTest.kt:127` / `MediaHttpTest`.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-005`
1. **Уникальный идентификатор:** `AUD-005`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** YouTube Music метаданные (`YouTubeCatalog` -> `CatalogMatcher`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/YouTubeCatalog.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`
5. **Конкретные строки и методы:** `YouTubeCatalog.kt:225-250` (`track`, строки `235-241`), `223` (`searchTrack`); `Sources.kt:496-497` (`webContext`), `713-724` (`youtubeArtist`)
6. **Подробное описание:** При `"hl": "ru"` (`Sources.kt:497`) YouTube Music присылает в `flexColumns[1]` префиксы `"Композиция • ..."` и `"Видео • ..."`. В отличие от `youtubeArtist` (`Sources.kt:721`), основной парсер `YouTubeCatalog.track()` (`236`) отсекает только `setOf("song", "track", "трек", "песня")` и без `browseEndpoint` берёт `takeWhile { it.str("text") != "•" }` без фильтрации длительности и просмотров перед `fallbackArtist`. В результате в `Track.artist` попадают `"Композиция"`, `"Видео"` или счётчик просмотров.
7. **Первопричина:** Рассинхронизация списка локализованных префиксов типа с `youtubeArtist` и отсутствие отсева не-артистских токенов.
8. **Условия возникновения:** Поиск и просмотр релизов YouTube Music с `"hl": "ru"` для карточек без ссылки `browseEndpoint` у исполнителя.
9. **Способ воспроизведения:** Передать в `YouTubeCatalog.searchTrack` элемент с `flexColumns[1].runs = ["Композиция", " • ", "Artist", " • ", "3:45"]` без `browseEndpoint` — `track.artist` станет `"Композиция"`.
10. **Последствия для пользователя:** Искажённый исполнитель в выдаче; при скачивании `recordingQueries` ищет на SoundCloud `"Композиция <Название>"`, а `CatalogMatcher` (`author < 0.70`) отклоняет верные совпадения.
11. **Предлагаемый способ исправления:** Унифицировать предикат префиксов с `youtubeArtist` и отфильтровывать длительность/просмотры до `fallbackArtist`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-006`
1. **Уникальный идентификатор:** `AUD-006`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** YouTube (`InnerTubeClient.resolve`, `MusicSearch.publishAvailableSearchHits`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MusicSearch.kt`
5. **Конкретные строки и методы:** `Sources.kt:693-708` (`InnerTubeClient.resolve`); `MusicSearch.kt:95-109` (`publishAvailableSearchHits`)
6. **Подробное описание:** (1) `InnerTubeClient.resolve` не проверяет `videoDetails.isLive`/`isLiveContent`/`isUpcoming`, `streamingData.hlsManifestUrl` и `playabilityStatus.reason`; прямой эфир с `adaptiveFormats` может скачиваться до потолка 512 МБ. (2) Остаточный дефект `SRCH-002`: для ошибок `SourceFailure(httpCode = null)`, отличных от `YouTubeGuestAudioUnavailable` (например, `"YouTube: запись недоступна"` на стр. `697` при геоблоке/ограничении), `MusicSearch.kt:96-100` по-прежнему удаляет топ-2 результата из поисковой выдачи, оставляя позиции #3+.
7. **Первопричина:** Отсутствие проверки live-полей и детализации `playabilityStatus` в `InnerTubeClient.resolve`, а также фильтрация `SourceFailure(httpCode = null)` в `publishAvailableSearchHits`.
8. **Условия возникновения:** Запрос YouTube live-трансляции/премьеры либо поиск треков YouTube, первые 2 результата которых заблокированы по региону.
9. **Способ воспроизведения:** На ответе `/player` со статусом `"OK"` и `isLive = true` возвращается URL безразмерного потока; при статусе `"UNPLAYABLE"` на топ-2 позициях поиска они исчезают из списка при сохранённых #3+.
10. **Последствия для пользователя:** Попытка скачивания/воспроизведения бесконечных эфиров до 512 МБ и скрытие лучших совпадений поиска при геоблоке YouTube, даже когда трек доступен на SoundCloud.
11. **Предлагаемый способ исправления:** Отклонять live/upcoming-трансляции с `StreamVerdict.Live`, классифицировать `playabilityStatus.reason`, а для геоблокированных YouTube-хитов при наличии fallback публиковать `temporaryUnverified = true`.
12. **Риск регрессии при исправлении:** Низкий — проверить ожидания `MusicSearchTest.kt:52-77, 92-99` для SoundCloud-отказов.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-007`
1. **Уникальный идентификатор:** `AUD-007`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** YouTube (`InnerTubeClient.resolve`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`
5. **Конкретные строки и методы:** `Sources.kt:699-707` (`InnerTubeClient.resolve`)
6. **Подробное описание:** При выборе формата из `adaptiveFormats` учитываются только `mimeType`, `url`, `drmFamilies` и `bitrate`, полностью игнорируется объект `audioTrack` (`audioIsDefault`, `isAutoDubbed`, `displayName`). При наличии AI-автодубляжа с таким же или чуть большим битрейтом может быть выбрана дублированная дорожка.
7. **Первопричина:** Отсутствие фильтрации/приоритизации по метаданным `audioTrack` перед отбором по битрейту.
8. **Условия возникновения:** Видео YouTube с несколькими аудиодорожками (в том числе с автоматическим голосовым переводом).
9. **Способ воспроизведения:** Передать в `InnerTubeClient.resolve` массив `adaptiveFormats` с оригинальной дорожкой (`audioIsDefault = true`, `128000`) и автодубляжем (`isAutoDubbed = true`, `129000`) при `quality = "high"` — будет выбран дубляж.
10. **Последствия для пользователя:** Воспроизведение и кэшированное скачивание ИИ-дубляжа вместо оригинальной музыкальной записи.
11. **Предлагаемый способ исправления:** При наличии `audioTrack` приоритизировать `audioIsDefault == true` и `isAutoDubbed != true` перед сортировкой по битрейту.
12. **Риск регрессии при исправлении:** Минимальный.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-008`
1. **Уникальный идентификатор:** `AUD-008`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** YouTube (`LibraryRepository.resolveDownload`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:367-417` (`resolveDownload`), `1043-1048`
6. **Подробное описание:** Даже если трек YouTube уже воспроизводится и имеет валидный свежий URL в `StreamCache`, `resolveDownload` сперва тратит до 18–30 секунд на холодный скрап `client_id` SoundCloud, два поиска и перебор до 3 кандидатов с `renditions`, и лишь в самом конце (`413-416`) проверяет `streams.fresh(...)`.
7. **Первопричина:** Размещение проверки `streams.fresh(...)` после цикла `needsMatch` в `resolveDownload`.
8. **Условия возникновения:** Скачивание YouTube-трека, воспроизводимого в текущей сессии, при отсутствии копии на SoundCloud или его медленном/холодном старте.
9. **Способ воспроизведения:** Начать воспроизведение YouTube-трека (заполнив `StreamCache`), затем нажать «Скачать» при недоступном SoundCloud — статус «Подготовка загрузки…» зависнет до 18–30 с перед стартом скачивания из уже готового `StreamCache`.
10. **Последствия для пользователя:** Многократная задержка старта скачивания уже проигрываемых треков и ложное впечатление зависания.
11. **Предлагаемый способ исправления:** Для `track.source == "youtube"` без сохранённого SoundCloud `ProviderMapping` проверять `streams.fresh(...)` до холодного поиска SoundCloud (с учётом порядка fallback-политики).
12. **Риск регрессии при исправлении:** Средний — меняет порядок `["soundcloud", "youtube"]` в `GuestDownloadTest.kt:215-257` при наличии обоих источников.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-009`
1. **Уникальный идентификатор:** `AUD-009`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** SoundCloud — выбор качества и протокола (`Sources`, `LibraryRepository`, `DownloadStorage`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`
5. **Конкретные строки и методы:** `Sources.kt:228` (`parseTrack`), `397-409` (`renditions`), `418-421` (`resolve`), `443-446` (`soundCloudFormats`); `LibraryRepository.kt:301, 348`; `DownloadStorage.kt:149-155` (`verifyVod`)
6. **Подробное описание:** При настройке `AudioSettings.quality == "high"` система скачивает и играет `sq` progressive (обычно MP3 128 kbps) вместо `hq` HLS (AAC 256 kbps), потому что `LibraryRepository.kt:301, 348` и `parseTrack` (`mimeType = ""` при наличии любого progressive) фиксируют `preferHls = false`. Вдобавок `DownloadStorage.verifyVod` (`151-154`) для `"standard"` сортирует варианты master-плейлиста по возрастанию битрейта (как для `"dataSaver"`), выбирая минимальный битрейт вместо ~128 kbps.
7. **Первопричина:** Жёсткая приоритизация протокола `progressive` перед `hls` независимо от `quality == "high"` и бинарное ветвление `quality == "high"` в `verifyVod`.
8. **Условия возникновения:** Скачивание или воспроизведение любого трека SoundCloud (или `needsMatch`), имеющего и `sq` progressive, и `hq` HLS.
9. **Способ воспроизведения:** Установить качество `"high"` и скачать трек SoundCloud с обоими транскодингами — `renditions(..., preferHls = false)` первым выберет `progressive` (`sq`).
10. **Последствия для пользователя:** Деградация качества звука (128 kbps вместо 256 kbps AAC) при максимальных настройках качества.
11. **Предлагаемый способ исправления:** При `quality == "high"` ранжировать `hq` транскодинги выше `sq` (используя починенное HLS-возобновление), а в `verifyVod` для `"standard"` выбирать ближайший к `128_000` bps вариант.
12. **Риск регрессии при исправлении:** Средний — повысит долю HLS-загрузок (требует предварительного исправления `AUD-012`, `AUD-013`) и обновления ожиданий в `GuestDownloadTest.kt:169-183`.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-010`
1. **Уникальный идентификатор:** `AUD-010`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** SoundCloud — восстановление `client_id` (`Sources`, `DownloadPolicy`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadPolicy.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `Sources.kt:49, 206-215` (`apiJson`), `411-416` (`resolve(rendition)`); `DownloadPolicy.kt:181-188` (`downloadRetry`); `LibraryRepository.kt:350-356`
6. **Подробное описание:** `SoundCloudClient.resolve(rendition)` вызывает `network.getWithoutRedirects` напрямую без `repeat(2)` и без сброса `clientId` при HTTP 401/403 (в отличие от `apiJson`). Так как выбрасывается обычный `SourceFailure(401/403)` вместо `MediaAccessFailure`, `downloadRetry` (`DownloadPolicy.kt:185-187`) возвращает `false`, сразу срывая загрузку и оставляя протухший `clientId` в RAM.
7. **Первопричина:** Отсутствие цикла `clientId`-refresh в `resolve(rendition)` и нераспознавание `SourceFailure(401/403)` в `downloadRetry`.
8. **Условия возникновения:** Ротация/отзыв `client_id` между метаданными трека и запросом `/media/...` (либо после долгой работы в фоне).
9. **Способ воспроизведения:** Прогреть `clientId`, затем вернуть HTTP `401`/`403` от `api-v2.soundcloud.com/media/...` — загрузка упадёт в `"failed"` без единого повтора и без обновления `clientId`.
10. **Последствия для пользователя:** Постоянные отказы скачивания SoundCloud до перезапуска процесса или случайного `401/403` в `apiJson`.
11. **Предлагаемый способ исправления:** Вынести `withClientIdRetry` из `apiJson` и использовать его также в `resolve(rendition)`, разрешив `attempt == 0` retry при `SourceFailure(401/403)` после неудачного обновления.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-011`
1. **Уникальный идентификатор:** `AUD-011`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** SoundCloud — бюджеты холодного старта (`LibraryRepository`, `Sources`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:192-199, 344-349, 372-375, 506-508, 1035-1048`; `Sources.kt:171, 183, 193-202`
6. **Подробное описание:** На холодном старте `SoundCloudClient.id()` (`scrapeId()`, таймаут до 12 с) запускается внутри `trySoundCloud(remembered)` с дефолтным `SOUNDCLOUD_RENDITION_BUDGET_MS = 4_000L` (`345, 375`), внутри `resolveMatchedRecording` с бюджетом `2_000L` (`196`) и внутри поисковых проб (`4_000L`/`5_500L` на `1035-1036`), вызывая ложные таймауты валидных сохранённых `ProviderMapping` после рестарта процесса.
7. **Первопричина:** Применение «тёплых» коротких лимитов (2–5.5 с) к операциям, запускающим холодный 12-секундный скрапинг `client_id`.
8. **Условия возникновения:** Холодный запуск приложения или воркера после выгрузки процесса на медленной сети (>2–4 с на загрузку JS-бандлов `sndcdn.com`).
9. **Способ воспроизведения:** Сохранить `ProviderMapping` на SoundCloud в Room, перезапустить процесс и замедлить ответ `a-v2.sndcdn.com/assets/*.js` на 4.5 с — `trySoundCloud(remembered)` оборвётся через 4 с.
10. **Последствия для пользователя:** Потеря кэшированных сопоставлений `ProviderMapping`, лишние запросы `search/tracks` и задержки старта скачивания/воспроизведения.
11. **Предлагаемый способ исправления:** Проверять `soundCloud.needsClientId()` и выделять `SOUNDCLOUD_COLD_REQUEST_BUDGET_MS` (`18_000L`) для шага `remembered`, а также персистить `client_id` между запусками (`AUD-059`).
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-012`
1. **Уникальный идентификатор:** `AUD-012`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Верификация HLS и Main Looper (`DownloadStorage`, `HlsAudioVerification`, `TrackDownloadWorker`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/HlsAudioVerification.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`
5. **Конкретные строки и методы:** `DownloadStorage.kt:307-314` vs `334-342` (`verifyAudio`); `HlsAudioVerification.kt:27-77` (`verifyDecodedAudio`); `TrackDownloadWorker.kt:151-158`
6. **Подробное описание:** Для HLS-потоков `DownloadStorage.verifyAudio` (`309`) устанавливает жёсткий фиксированный бюджет декодирования 180 с (в отличие от progressive `(durationMs / 4).coerceIn(180_000L, 600_000L)`), а `verifyDecodedAudio` (`HlsAudioVerification.kt:33, 67`) выполняет полное PCM-декодирование через `ExoPlayerAssetLoader` на `Dispatchers.Main.immediate` / `Looper.getMainLooper()`. На длинных DJ-миксах/подкастах (>45–90 мин) декодирование превышает 180 с, `TrackDownloadWorker` удаляет весь скачанный HLS-пакет (`156`) и перекачивает его 4 раза (`AUD-015`), параллельно нагружая UI-поток.
7. **Первопричина:** Отсутствие масштабирования бюджета HLS-проверки по `hls.durationUs` и запуск `ExoPlayerAssetLoader` на `MainLooper`.
8. **Условия возникновения:** Скачивание длинных HLS-треков/миксов или одновременная верификация 2 загрузок при активном UI.
9. **Способ воспроизведения:** Запустить скачивание 90–180-минутного HLS-микса (или замедлить декодер >180 с) — пакет полностью удаляется после завершения загрузки и уходит в 4-кратный повтор.
10. **Последствия для пользователя:** Невозможность скачать длинные HLS-миксы, потеря сотен мегабайт трафика, фризы UI при завершении скачивания.
11. **Предлагаемый способ исправления:** Масштабировать HLS-таймаут от `hls.durationUs` (аналогично progressive) и перенести `ExoPlayerAssetLoader` на выделенный фоновый `HandlerThread`.
12. **Риск регрессии при исправлении:** Средний — необходимо корректное освобождение `HandlerThread` при отмене корутин.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-013`
1. **Уникальный идентификатор:** `AUD-013`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** SoundCloud — истечение подписанных URL во время передачи (`DownloadKeys`, `LibraryRepository`, `TrackDownloadWorker`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadKeys.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadPolicy.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`
5. **Конкретные строки и методы:** `DownloadKeys.kt:40-45` (`downloadCanRetry`); `DownloadPolicy.kt:181-187`; `LibraryRepository.kt:350-356, 396-403`; `TrackDownloadWorker.kt:137, 163-196, 211-220`
6. **Подробное описание:** Когда подписанная ссылка SoundCloud истекает *во время* передачи (`401`/`403` -> `MediaAccessFailure`), `downloadWithCandidates` не перерезолвливает *тот же* `rendition` для докачки, а переключается на следующий формат/кандидат (при успехе которого `storage.prune` на стр. `137` удаляет все прежние HLS-сегменты). Кроме того, `downloadCanRetry(attempt, 401/403)` (`DownloadKeys.kt:42`) допускает лишь `attempt == 0` (всего 1 повтор на весь жизненный цикл задачи), срывая долгую/медленную загрузку при втором истечении подписи.
7. **Первопричина:** Жёсткий лимит `attempt == 0` для `401/403` независимо от прогресса байтов и отсутствие локального обновления подписи того же `rendition`.
8. **Условия возникновения:** Загрузка длинных HLS-треков или медленная сеть, когда передача занимает дольше 2× TTL подписанных ссылок SoundCloud.
9. **Способ воспроизведения:** Симулировать истечение подписи HLS-сегментов (`403`) на 40% (`attempt = 0`) и повторно на 80% (`attempt = 1`) — на второй раз `downloadCanRetry(1, 403)` вернёт `false` и переведёт задачу в `"failed"`.
10. **Последствия для пользователя:** Срыв долгих/медленных загрузок SoundCloud при истечении временных CDN-подписей.
11. **Предлагаемый способ исправления:** На `MediaAccessFailure(401/403)` после прогресса байтов сначала перерезолвливать текущий `rendition` и вести отдельный счётчик refresh-попыток при росте `cachedBytes`.
12. **Риск регрессии при исправлении:** Низкий — при отсутствии нового прогресса байтов лимит `attempt == 0` должен сохраняться.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-014`
1. **Уникальный идентификатор:** `AUD-014`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Обработка сетевых обрывов на SoundCloud (`TrackDownloadWorker`, `LibraryRepository`, `DownloadResolution`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DownloadResolution.kt`
5. **Конкретные строки и методы:** `TrackDownloadWorker.kt:190, 292-301` (`canTryAnotherDownloadCandidate`); `LibraryRepository.kt:374-384`; `DownloadResolution.kt:55-73`
6. **Подробное описание:** `canTryAnotherDownloadCandidate(error, soundCloudTransfer = true)` возвращает `true` для транспортных `IOException` и `SourceConnectionFailure`. При кратковременном обрыве связи или переключении Wi-Fi <-> Mobile во время передачи SoundCloud-потока воркер вместо немедленного `Result.retry()` в `WorkManager` (`NetworkType.CONNECTED`) перебирает другие форматы/кандидатов SoundCloud (до 6 попыток) и удаляет валидную запись `ProviderMapping` в Room (`LibraryRepository.kt:376-378`).
7. **Первопричина:** Смешение транспортных разрывов клиента (`IOException`) и ошибок конкретного удалённого ресурса (`401/403/404/410`, `5xx`, `InvalidDownloadedAudio`) в `canTryAnotherDownloadCandidate`.
8. **Условия возникновения:** Потеря сети или смена интерфейса (Wi-Fi <-> сотовая связь) в середине загрузки SoundCloud-потока.
9. **Способ воспроизведения:** При 50% загрузки трека SoundCloud отключить сеть на 5 с — `canTryAnotherDownloadCandidate` возвращает `true`, запускается перебор следующих кандидатов и удаление `provider_mappings`.
10. **Последствия для пользователя:** Потеря скачанного прогресса при переключении на другого кандидата, удаление кэшированной связки в БД и нестабильность возобновления.
11. **Предлагаемый способ исправления:** Возвращать `false` в `canTryAnotherDownloadCandidate` при транспортных `IOException`/`SourceConnectionFailure` (передавая управление `WorkManager.Result.retry()`), оставляя смену кандидата только для `401/403/404/410`, `5xx` и `InvalidDownloadedAudio`.
12. **Риск регрессии при исправлении:** Средний — сохранить корректный fallback при недоступности отдельного CDN-хоста (`5xx`/`404`/`403`).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-015`
1. **Уникальный идентификатор:** `AUD-015`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Сопоставление длительности и политика ретраев (`CatalogMatcher`, `DownloadPolicy`, `DownloadStorage`, `TrackDownloadWorker`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadPolicy.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadKeys.kt`
5. **Конкретные строки и методы:** `CatalogMatcher.kt:117-120` (`matches`); `DownloadPolicy.kt:75-82` (`audioDurationDefect`), `173, 188` (`downloadRetry`); `DownloadStorage.kt:308, 319, 330`; `TrackDownloadWorker.kt:144-158, 211-220`; `DownloadKeys.kt:43`
6. **Подробное описание:** (1) `CatalogMatcher.matches` принимает расхождение длительности до `±max(8s, 4%)`, что шире нижнего порога постобработки `DownloadPolicy.audioDurationDefect` (`-max(5s, 5%)` — для 90-секундного трека кандидат 82.5 с принимается матчером и отбраковывается при проверке <85 с). (2) `TrackDownloadWorker` удаляет скачанный файл (`156`) и заворачивает детерминированные дефекты (`audioDurationDefect`, `200 OK` HTML/JSON без аудиопотока) в `InvalidDownloadedAudio`, который `downloadRetry` (`188`) повторяет 4 раза подряд (`attempt < 3`) с полной перезагрузкой и декодированием.
7. **Первопричина:** Несогласованные формулы допуска длительности и объединение детерминированных семантических несоответствий с транзиентными повреждениями потока в `InvalidDownloadedAudio`.
8. **Условия возникновения:** Загрузка трека с разницей длительности 5–8 с (на треках <160 с) или отдача HTML-заглушки с HTTP `200 OK`.
9. **Способ воспроизведения:** Скачать трек с ожидаемой длительностью `90_000` мс и фактическим аудио `82_500` мс — файл скачается, декодируется, удалится и повторится 4 раза перед `failed`.
10. **Последствия для пользователя:** 4-кратный перерасход трафика, батареи, диска и времени ожидания пользователя.
11. **Предлагаемый способ исправления:** Согласовать допуски `CatalogMatcher` и `audioDurationDefect`, а также отделить детерминированный `AudioDurationDefect`/non-audio от транзиентного `InvalidDownloadedAudio` (перебор кандидатов внутри запуска разрешён, `WorkManager` retry отключён).
12. **Риск регрессии при исправлении:** Низкий (потребует обновления контракта `DownloadPolicyTest` / `DownloadWorkerContractTest`).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-016`
1. **Уникальный идентификатор:** `AUD-016`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Удаление загрузок и интеграция с плеером (`DownloadsViewModel`, `PlaybackConnection`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/DownloadsViewModel.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt`
5. **Конкретные строки и методы:** `DownloadsViewModel.kt:55-70` (`removeDownload`); `PlaybackConnection.kt:392-395` (`prepareForOfflineRemoval`), `264-281` (`awaitController`)
6. **Подробное описание:** `DownloadsViewModel.removeDownload` первой строкой безусловно вызывает `prepareForOfflineRemoval(id)` -> `awaitController()`. Если `MediaController` отключён или не может привязаться к `PlaybackService`, удаление бросает `SourceFailure("Не удалось закрыть скачанный файл...")` и полностью блокируется даже для незавершённых, поставленных на паузу или ошибочных загрузок (`queued`/`paused`/`failed`), у которых вообще нет `OfflineAsset` в плеере.
7. **Первопричина:** Жёсткая привязка `prepareForOfflineRemoval` к `awaitController()` (в отличие от `prepareForRemoval` на стр. `377`) без проверки `state == "complete"`.
8. **Условия возникновения:** Сбой привязки `PlaybackService` / состояние `DISCONNECTED` у `PlaybackConnection` при попытке удалить загрузку в разделе «Загрузки».
9. **Способ воспроизведения:** При `controller == null` нажать «Удалить» у любой загрузки (даже `failed`/`paused`) в `DownloadsScreen` — удаление падает до вызова `downloadsManager.remove(id)`.
10. **Последствия для пользователя:** Невозможность отменить или удалить загрузки из очереди при временных проблемах сервиса воспроизведения.
11. **Предлагаемый способ исправления:** Как в `prepareForRemoval`, отправлять `DETACH_OFFLINE_COMMAND` только при `controller != null` (и пропускать при `state != "complete"`), опираясь на `OfflineReadLeases.withRemoval` для безопасности внутри процесса.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-017`
1. **Уникальный идентификатор:** `AUD-017`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Яндекс Музыка (`YandexCatalog`, плейлисты и «Мне нравится»)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogProviders.kt`
5. **Конкретные строки и методы:** `CatalogProviders.kt:60-71` (`yandexTrack`), `195-219` (`readPlaylist`, `likedTracks`), `220-229` (`fetchTracks`)
6. **Подробное описание:** `CatalogParsers.yandexTrack` возвращает `null` для элементов типа `"podcast"` / `"podcast-episode"` (`61`) и треков без исполнителей (`artists.isEmpty()`, `67`). При этом `readPlaylist` (`208`) и `likedTracks` (`217`) проверяют полноту ответа условием `ids.any { it !in resolved }` / `ids.any { it !in byId }` по **всем** исходным ID, роняя весь плейлист или всё «Избранное» с `SourceFailure` при наличии хотя бы одного подкаста или трека без артиста.
7. **Первопричина:** Отсутствие разделения между реально недополученными от API ID и отфильтрованными неподдерживаемыми сущностями.
8. **Условия возникновения:** Открытие в каталоге или импорт плейлиста/избранного Яндекс Музыки, содержащего >= 1 подкаст или безартистный трек.
9. **Способ воспроизведения:** Добавить подкаст-эпизод в плейлист/«Мне нравится» Яндекс Музыки и открыть его в `CatalogBrowser` — весь список падает с ошибкой `"Яндекс Музыка не вернула данные всех треков..."`.
10. **Последствия для пользователя:** Полная неработоспособность просмотра, импорта и последующего скачивания плейлистов и «Избранного» Яндекс Музыки.
11. **Предлагаемый способ исправления:** Проверять полноту ответа сервера в `fetchTracks` по множеству сырых полученных ID до фильтрации подкастов/пустых артистов, пропуская неподдерживаемые элементы без срыва всего списка.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-018`
1. **Уникальный идентификатор:** `AUD-018`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Умный поиск и ранжирование (`SmartSearchRanker`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt`
5. **Конкретные строки и методы:** `SmartSearchRanker.kt:21, 69-108` (`evaluate`, `isRelevant`)
6. **Подробное описание:** В `SmartSearchRanker.evaluate` комбинированные строки `"$artist $title"` / `"$title $artist"` (`labels`) формируются только при условии `term.length >= title.normalized.length + 3` (`82`). При длинных названиях с декорациями вроде `(Remastered 2012)` или неполном названии вместе с артистом `labels` не строятся, а пословный fallback (`102`: `words.all(available::contains)`) не поддерживает нечёткое или фонетическое сравнение. Любая опечатка или транслитерация (например, `"Кино Группа крвои"`) получает `score = 0` и отсекается `isRelevant`.
7. **Первопричина:** Жёсткий порог длины `term.length >= title.normalized.length + 3` и отсутствие fuzzy/фонетического сопоставления в пословном резервном блоке.
8. **Условия возникновения:** Запрос «Исполнитель + Название» с опечаткой, транслитерацией или сокращением на треках с суффиксами.
9. **Способ воспроизведения:** Передать в `SmartSearchRanker("Кино Группа крвои")` трек `"Группа крови (Remastered 2012)"` — `labels` пуст (`17 < 28 + 3`), пословный fallback возвращает `false`, итоговый `score == 0`.
10. **Последствия для пользователя:** Релевантные треки исчезают из выдачи всех источников при малейшей опечатке.
11. **Предлагаемый способ исправления:** Генерировать `labels` для всех многословных запросов (`words.size >= 2`) по очищенному базовому названию и добавить ограниченное расстояние редактирования / фонетику в пословную проверку.
12. **Риск регрессии при исправлении:** Средний (контролировать ложные срабатывания и нагрузку на кэш ранжирования).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-019`
1. **Уникальный идентификатор:** `AUD-019`
2. **Уровень серьёзности:** `High`
3. **Затронутая платформа или компонент:** Сборка и Android Lint / подсистема HLS (`DownloadStorage`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`
5. **Конкретные строки и методы:** `DownloadStorage.kt:72-85` (`canonicalHlsManifest`, конкретно строка `73`: `UriUtil.resolveToUri(base, uri)`)
6. **Подробное описание:** Top-level функция `private fun canonicalHlsManifest(base: String, manifest: String)` расположена выше класса `DownloadStorage` (который помечен `@UnstableApi` на строке `87`) и вызывает Media3 API `UriUtil.resolveToUri(base, uri)`, помеченный `@UnstableApi`, без аннотации `@UnstableApi` или `@OptIn(UnstableApi::class)` на самой функции `canonicalHlsManifest`. При запуске `:app:lintDebug` Android Lint фиксирует ошибку `UnsafeOptInUsageError` (`1 error, 14 warnings`), блокирующую прохождение lint-проверки сборки (`EXIT_CODE=1`).
7. **Первопричина:** Добавление новой вспомогательной функции `canonicalHlsManifest` в незакоммиченном исправлении `DL-002` за пределами области видимости `@UnstableApi` класса `DownloadStorage`.
8. **Условия возникновения:** Любой запуск задачи Gradle `:app:lintDebug` (и CI-проверок с включённым Lint).
9. **Способ воспроизведения:** Выполнить `powershell -ExecutionPolicy Bypass -File "c:\Users\Артур\NeDotify\NeDotify_Android\tools\run-unit-tests.ps1" -Tasks ":app:lintDebug" -RerunTasks` — сборка падает с `EXIT_CODE=1` и отчётом `lint-results-debug.txt`: `UnsafeOptInUsageError` на `DownloadStorage.kt:73`.
10. **Последствия для пользователя:** Блокируется релизная/CI-проверка lint (`lintVitalRelease` / `lintDebug`), что препятствует выпуску стабильного релиза при наличии активного lint-гейта.
11. **Предлагаемый способ исправления:** Пометить функцию `canonicalHlsManifest` аннотацией `@OptIn(UnstableApi::class)` или `@UnstableApi` (либо перенести её внутрь companion/тела `@UnstableApi class DownloadStorage`).
12. **Риск регрессии при исправлении:** Нулевой (чисто аннотация времени компиляции/lint).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение `DownloadStorage.kt:72-85` + фактический прогон `:app:lintDebug`, `EXIT_CODE=1`)
14. **Уровень уверенности:** `Высокий`


---

## 6. Проблемы средней серьёзности

### `AUD-020`
1. **Уникальный идентификатор:** `AUD-020`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** HTTP Range-транспорт (`ProgressiveDownloadHttp`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/ProgressiveDownloadHttp.kt`
5. **Конкретные строки и методы:** `ProgressiveDownloadHttp.kt:40-56` (`intercept`), `74-130` (`joinRanges`, `advance`, `close`), `168-172` (`checkValidator`), `181-199` (`executeRange`), `206-212` (`responseValidator`)
6. **Подробное описание:** (1) В анонимном `Source` внутри `joinRanges` поля `response` (`75`) и `followUp` (`76`) изменяются в потоке чтения `advance()` (`101-103`) и закрываются/отменяются в `close()` (`127-130`) без `@Volatile` и синхронизации; между проверкой `parent.isCanceled()` (`99`) и присвоением `followUp = call` (`102`) есть окно гонки, приводящее к утечке сокета/запроса при отмене. (2) Короткий `206`-ответ при `start == 0L` без сильного `ETag`/`Last-Modified` (>= 60 с) сразу срывает загрузку на строке `55`, а передача `200 OK` без сильного валидатора при обрыве сбрасывается в `0` при возобновлении (`50`, `169`).
7. **Первопричина:** Отсутствие потокобезопасной синхронизации в `joinRanges` и применение межсессионного требования сильного валидатора к склейке чанков внутри одной открытой сессии при `start == 0L`.
8. **Условия возникновения:** Пауза/отмена загрузки в момент переключения диапазона в `advance()`, либо загрузка progressive-потока с CDN (вкл. `googlevideo.com`), отдающего чанки `206` без сильного `ETag`.
9. **Способ воспроизведения:** Вернуть с `MockWebServer` на `Range: bytes=0-` короткий `206` без `ETag` — загрузка падает на строке `55`; при отмене во время `advance()` поток отмены может пропустить активный `followUp`.
10. **Последствия для пользователя:** Отказ или сброс в 0% при загрузке progressive-потоков с CDN без сильного `ETag`, утечки сокетов OkHttp и задержка остановки при отмене.
11. **Предлагаемый способ исправления:** Синхронизировать `response`/`followUp`/`closed` в `joinRanges` под общим `lock` и разрешить склейку в рамках одной сессии при `start == 0L` при согласованном `Content-Range` total (не сохраняя слабый валидатор для межрестартового `If-Range`).
12. **Риск регрессии при исправлении:** Низкий — при `start > 0` требование сильного валидатора сохраняется.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода + `ProgressiveDownloadHttpTest`)
14. **Уровень уверенности:** `Высокий`

### `AUD-021`
1. **Уникальный идентификатор:** `AUD-021`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** YouTube / кэш медиапотоков (`MediaIdentity`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaIdentity.kt`
5. **Конкретные строки и методы:** `MediaIdentity.kt:24-33` (`authQueryKeys`, `signedQueryHosts`), `53-68` (`mediaIdentity`), `76-99` (`mediaCacheKey`, `streamingCacheKey`)
6. **Подробное описание:** Для доменов `googlevideo.com` / `*.googlevideo.com` функция `mediaIdentity(url)` удаляет только токены из `authQueryKeys` (`expires`, `expire`, `policy`, `signature`, `key-pair-id`, `sig`, `lsig`, `spc`, `sparams`, `lsparams`, `extra`, `hash`, `s`), но сохраняет эфемерные сессионные параметры (`ei`, `mt`, `n`, `mh`, `mm`, `mn`, `mv`, `mvi`, `pl`, `initcwndbps`, `fexp`, `ip`, `cver`) и имя балансировщика (`rr1---sn-...` vs `rr3---sn-...`).
7. **Первопричина:** Набор `authQueryKeys` покрывает типовые токены подписи, но не учитывает сессионные параметры и динамические хосты балансировки `googlevideo.com`.
8. **Условия возникновения:** Повторное разрешение ссылки того же YouTube-трека через `/youtubei/v1/player`.
9. **Способ воспроизведения:** Сравнить `mediaIdentity(url1)` и `mediaIdentity(url2)` от двух вызовов `player` для одного `videoId` с разными `ei`/`mt`/`n`/`rrN` — ключи не совпадут.
10. **Последствия для пользователя:** Кэшированные фрагменты в `audioCache` (и в `offline-media` при перерезолве YouTube) не переиспользуются и дублируются.
11. **Предлагаемый способ исправления:** Для `googlevideo.com` канонизировать URL до стабильного хост-маркера и стабильных параметров ресурса (`id`, `itag`, `mime`, `lmt`, `clen`, `source`).
12. **Риск регрессии при исправлении:** Низкий (сохранить `itag`, `id`, `lmt`, `clen` во избежание коллизии форматов).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-022`
1. **Уникальный идентификатор:** `AUD-022`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** YouTube / сопоставление треков без длительности (`InnerTubeClient`, `CatalogMatcher`, `DownloadPolicy`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadPolicy.kt`
5. **Конкретные строки и методы:** `Sources.kt:522-541` (`artistPage`), `674-689` (`singleVideoPlaylist`); `CatalogMatcher.kt:117-120` (`matches`); `DownloadPolicy.kt:75-82` (`audioDurationDefect`)
6. **Подробное описание:** Импорт одиночного видео YouTube через `/oembed` (`singleVideoPlaylist`) и запасной путь `artistPage` при таймауте `topSongs` создают `Track` с `durationMs = 0L`. При `durationMs == 0` отключаются проверки длительности и в `CatalogMatcher.matches` (`duration = 0.5`, итоговый `confidence = 0.95 >= 0.87`), и в `DownloadPolicy.audioDurationDefect` (проверяется только `actualMs <= 0`), позволяя 30-секундному тизеру или 1-часовому лупу пройти все проверки.
7. **Первопричина:** Отсутствие дозагрузки `durationMs` для `/oembed` и отсутствие нижней/верхней защиты при `expectedMs == 0`.
8. **Условия возникновения:** Импорт одиночной ссылки YouTube (`watch?v=` / `youtu.be/`) или выбор трека артиста после таймаута `topSongs`, затем его скачивание.
9. **Способ воспроизведения:** Импортировать одиночное видео YouTube (`durationMs = 0`) и скачать его через SoundCloud-поиск — кандидат на 30 с или 10 мин принимается и отмечается `"complete"`.
10. **Последствия для пользователя:** Скачивание коротких тизеров, склеек или сильно отличающихся по хронометражу версий под видом полного трека.
11. **Предлагаемый способ исправления:** Добирать длительность для одиночных видео YouTube (например, через `/youtubei/v1/next`) и вводить разумные границы отсева аномальных длительностей при `expectedMs == 0`.
12. **Риск регрессии при исправлении:** Низкий (не нарушить тестовые фикстуры с `durationMs = 0`, например `DownloadWorkerContractTest.kt:43`).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-023`
1. **Уникальный идентификатор:** `AUD-023`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Кросс-источниковый каскад каталога и квоты Deezer (`CatalogMatcher`, `ExtraTrackSources`, `SearchProviderBudget`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ExtraTrackSources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SearchProviderBudget.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogImportController.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/ConnectionsViewModel.kt`
5. **Конкретные строки и методы:** `CatalogMatcher.kt:148-176` (`resolve`, строки `167, 174`); `ExtraTrackSources.kt:51-52` (`catalogue`); `SearchProviderBudget.kt:22-28` (`request`); `CatalogImportController.kt:294-298`; `ConnectionsViewModel.kt:563-568`
6. **Подробное описание:** (1) `CatalogMatcher.resolve` при HTTP `401`/`403`/`429` от первого провайдера (`soundCloud`) немедленно выбрасывает исключение, не переходя к оставшимся в списке `youtube`/`lmusic`. (2) `ExtraTrackSources.catalogue` при `QuotaException` от Deezer (HTTP `200 OK` с JSON `error.code == 4` без `"data"`) бросает `SourceFailure(httpCode = null)`, из-за чего `SearchProviderBudget` не включает cooldown для Deezer.
7. **Первопричина:** Досрочный выход из цикла независимых поисковиков в `CatalogMatcher.resolve` и отсутствие маппинга JSON-квоты Deezer на `429`.
8. **Условия возникновения:** Rate-limit (`429`) или отказ `client_id` (`401/403`) от SoundCloud при импорте плейлистов / запуске каталога Spotify/Deezer/VK; срабатывание квоты Deezer API при частых поисках.
9. **Способ воспроизведения:** Вернуть `429` от `soundCloud::search` в `CatalogMatcher.resolve` при рабочем `youtube::search` — YouTube не будет вызван; вернуть HTTP 200 `{"error":{"type":"Exception","code":4}}` от Deezer — cooldown не сработает.
10. **Последствия для пользователя:** Отказ импорта плейлистов и прослушивания каталога при доступном YouTube, а также спам запросами в квотированный Deezer.
11. **Предлагаемый способ исправления:** Продолжать перебор оставшихся `searchers` при `401/403/429` одного провайдера в `CatalogMatcher.resolve` (выбрасывая `CatalogImportBlocked` только при отказе всех), а Deezer `error.code == 4` маппить в `SourceFailure(..., 429)`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-024`
1. **Уникальный идентификатор:** `AUD-024`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Каталог YouTube Music (`YouTubeCatalog.artist`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/YouTubeCatalog.kt`
5. **Конкретные строки и методы:** `YouTubeCatalog.kt:76-85` (`artist`, строка `84`)
6. **Подробное описание:** На странице артиста YTM строка `80` определяет `kind = ReleaseType.SINGLE` для полок `"Singles & EPs"` / `"Синглы и EP"`, однако строка `84` передаёт `kind.takeIf { it == ReleaseType.ALBUM }` в `releaseRow`, затирая `ReleaseType.SINGLE` на `null` во всех карточках, чей подзаголовок не содержит явного слова `"Single"`. *(Изоляция сбоев отдельных полок дискографии в `Sources.kt:544-564` уже исправлена.)*
7. **Первопричина:** Ошибочный фильтр `kind.takeIf { it == ReleaseType.ALBUM }`.
8. **Условия возникновения:** Открытие страницы исполнителя YouTube Music с полкой синглов/EP без слова `"Single"` в подзаголовке карточки.
9. **Способ воспроизведения:** Передать в `YouTubeCatalog.artist` карусель `"Singles & EPs"` без подписи `"Single"` в подзаголовке элемента — `CatalogAlbum.type` станет `null`.
10. **Последствия для пользователя:** Пропажа признака/бейджа «Сингл» в карточках релизов и на экране альбома.
11. **Предлагаемый способ исправления:** Передавать `kind` напрямую в `releaseRow(it, artist, kind)`.
12. **Риск регрессии при исправлении:** Минимальный (`releaseType(...) ?: type` на стр. `209` сохраняет приоритет подзаголовка).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-025`
1. **Уникальный идентификатор:** `AUD-025`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** YouTube / выбор кодеков и длительные загрузки (`InnerTubeClient`, `TrackDownloadWorker`, `AudioFileExporter`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/AudioFileExporter.kt`
5. **Конкретные строки и методы:** `Sources.kt:699-709` (`InnerTubeClient.resolve`); `TrackDownloadWorker.kt:163-203` (`transfer`, `transferAsset`); `AudioFileExporter.kt:74-111` (`export`, `transcode`)
6. **Подробное описание:** `InnerTubeClient.resolve` сравнивает форматы только по числовому битрейту без учёта эффективности кодека (`opus` `audio/webm` vs `mp4a` `audio/mp4`), для `audio/webm` не выполняется `verifyAacSamples`, а длинные прогрессивные загрузки YouTube не имеют внутрисессионного пере-резолва URL с докачкой при истечении подписи `403` в середине передачи.
7. **Первопричина:** Отсутствие весового ранжирования кодеков и механизма пере-резолва YouTube URL при обрыве с сохранением прогресса.
8. **Условия возникновения:** Выбор между близкими по битрейту форматами `itag 140` / `251` или длительная прогрессивная загрузка с YouTube на границе TTL ссылки.
9. **Способ воспроизведения:** Живой ответ `/youtubei/v1/player` с близкими битрейтами `opus` и `mp4a` или обрыв длинной передачи с `403` на `googlevideo.com`.
10. **Последствия для пользователя:** Неоптимальный выбор контейнера/кодека и риск срыва докачки длинных YouTube-записей.
11. **Предлагаемый способ исправления:** Учитывать эффективность кодека при выборе формата в `InnerTubeClient.resolve` и обеспечить обновление URL с возобновлением из `SimpleCache` после исправления `AUD-001`/`AUD-002`/`AUD-021`.
12. **Риск регрессии при исправлении:** Низкий (учесть `NetworkBoundsQualityTest.kt:58-71`).
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода; живые передачи YouTube не запускались)
14. **Уровень уверенности:** `Средний`

### `AUD-026`
1. **Уникальный идентификатор:** `AUD-026`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Кросс-источниковое сопоставление (`CatalogMatcher`, `LibraryRepository`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `CatalogMatcher.kt:20` (`embeddedArtistCollaborators`), `24-29` (`versions`), `53-54` (`artistNames`), `64-71` (`tokens`, `similarity`), `104-147` (`matches`); `LibraryRepository.kt:420-421` (`recordingQueries`)
6. **Подробное описание:** (1) `CatalogMatcher.artistNames` (`53-54`) делит строку исполнителей только по `", "`, игнорируя `&`, `;`, `feat.`, `ft.`, несмотря на наличие `embeddedArtistCollaborators` на стр. `20`. (2) `recordingQueries` (`420-421`) передаёт в поиск SoundCloud неочищенные декорации вроде `(Official Audio)`/`[NCS Release]`. (3) `tokens` (`64`) использует неупорядоченный `Set<String>` (названия из 8+ слов вида `"Part 1"` vs `"Part 2"` дают `confidence = 0.925 >= 0.87`), а список `versions` (`24-29`) не включает `demo`, `extended`, `lofi`, `unplugged`, `rework`.
7. **Первопричина:** Использование `split(", ")` вместо `embeddedArtistCollaborators`, отсутствие очистки суффиксов в `recordingQueries` и сравнение неупорядоченных множеств токенов.
8. **Условия возникновения:** Поиск на SoundCloud для фитов через `&`/`feat.`/`ft.`, YouTube-треков с декорациями или длинных названий с номером части.
9. **Способ воспроизведения:** Передать в `ResolutionIdentity.admitted` трек с артистом `"Alice & Bob"` против `"Alice"` — коэффициент Дайса упадёт до `0.667 < 0.70` и вернёт `null`.
10. **Последствия для пользователя:** Ложные отказы скачивания/воспроизведения совместных треков и риск подмены части произведения на длинных названиях.
11. **Предлагаемый способ исправления:** Использовать `embeddedArtistCollaborators` в `artistNames`, добавлять очищенный заголовок в `recordingQueries`, проверять числовые/концевые токены и расширить `versions`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-027`
1. **Уникальный идентификатор:** `AUD-027`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Обложки треков SoundCloud (`Sources`, `SoundCloudCatalog`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SoundCloudCatalog.kt`
5. **Конкретные строки и методы:** `Sources.kt:227` (`SoundCloudClient.parseTrack`); ср. `SoundCloudCatalog.kt:44-45` (`artwork`)
6. **Подробное описание:** `SoundCloudClient.parseTrack` сохраняет `artwork_url` как есть (`-large.jpg`, 100×100 px) без замены на `-t500x500` и без проверки `https://`, тогда как `SoundCloudCatalog.artwork` выполняет апгрейд до `-t500x500`.
7. **Первопричина:** Пропущен вызов `SoundCloudCatalog.artwork` в `parseTrack`.
8. **Условия возникновения:** Любой трек SoundCloud из поиска, страницы артиста или импорта с заполненным `artwork_url`.
9. **Способ воспроизведения:** Распарсить JSON трека SoundCloud через `parseTrack` — `coverUrl` оканчивается на `-large.jpg`.
10. **Последствия для пользователя:** Размытые обложки 100×100 в плеере, уведомлениях и вшитых тегах при экспорте в M4A.
11. **Предлагаемый способ исправления:** Использовать `SoundCloudCatalog.artwork` в `Sources.kt:227`.
12. **Риск регрессии при исправлении:** Минимальный.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-028`
1. **Уникальный идентификатор:** `AUD-028`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Поисковое ранжирование «Лучший результат» (`SmartSearchRanker`, `Sources`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`
5. **Конкретные строки и методы:** `SmartSearchRanker.kt:57-64, 75, 269-279` (`rank`, `evaluate`, `reliability`); `Sources.kt:268-270` (`searchMusicPage`)
6. **Подробное описание:** При точном совпадении названия (`score == 1000`, `75`) ранжирование переходит к сравнению `reliability` (`59`), где любой SoundCloud-трек с `policy == "ALLOW"` (`cataloguePlayable = true`, `reliability = 4`) и локальный трек (`5`) обгоняют верифицированного артиста `CatalogArtist(verified = true)` (`reliability = 3`).
7. **Первопричина:** Смешение флага доступности аудио трека и верификации карточки артиста в едином поле `reliability`.
8. **Условия возникновения:** Поиск имени артиста, совпадающего с названием трека на SoundCloud или в локальной библиотеке.
9. **Способ воспроизведения:** Передать в `SmartSearchRanker("ArtistName").rank(...)` `CatalogArtist(verified = true)` и SoundCloud `Recording` с тем же названием — трек окажется выше артиста.
10. **Последствия для пользователя:** В блоке «Лучший результат» показывается случайный трек-омоним вместо официального профиля исполнителя.
11. **Предлагаемый способ исправления:** При точном совпадении с именем верифицированного `CatalogArtist` не позволять `reliability` треков (`4`) вытеснять официального артиста.
12. **Риск регрессии при исправлении:** Низкий (проверить `MusicSearchTest.exactTitlesAndCreditsDetermineTheWinnerAcrossTypes`).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-029`
1. **Уникальный идентификатор:** `AUD-029`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** SoundCloud HLS — допуск длительности при верификации (`DownloadStorage`, `HlsAudioVerification`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/HlsAudioVerification.kt`
5. **Конкретные строки и методы:** `DownloadStorage.kt:225, 310-311` (`hlsPackage`, `verifyAudio`); `HlsAudioVerification.kt:71-73` (`verifyDecodedAudio`)
6. **Подробное описание:** `toleranceUs` для HLS вычисляется как `(hls.shortestSegmentUs / 3).coerceIn(50_000L, 750_000L)`. Короткий хвостовой сегмент (`0.15–0.5 с`) сжимает допуск до `50–167 мс`, что сопоставимо с обычной погрешностью округления `#EXTINF` и encoder delay AAC/MP3 и способно вызывать ложное отклонение исправного файла и 4-кратную перекачку.
7. **Первопричина:** Расчёт допуска по абсолютно минимальному сегменту (включая хвостовой) без безопасного минимального порога.
8. **Условия возникновения:** Живые HLS-потоки SoundCloud с коротким финальным сегментом и суммарным сдвигом `#EXTINF` vs PCM более 50 мс.
9. **Способ воспроизведения:** Передать в `verifyAudio` HLS с сегментами `10s, 10s, 0.2s` и разницей `#EXTINF` − PCM в `100 мс` — файл будет отклонён.
10. **Последствия для пользователя:** Ложные сбои и повторные загрузки валидных HLS-треков.
11. **Предлагаемый способ исправления:** Рассчитывать `toleranceUs` по медиане длительностей сегментов (без хвостового) с минимальным порогом не ниже 250–500 мс.
12. **Риск регрессии при исправлении:** Низкий (сохранить тест `DownloadStorageTest.brokenHlsTailCannotBePublished...`).
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ; в тестах `DownloadStorageTest` использованы равные 2-секундные сегменты)
14. **Уровень уверенности:** `Средний`

### `AUD-030`
1. **Уникальный идентификатор:** `AUD-030`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** VK Музыка (`VkPlaylistClient`, `LibraryRepository`, `MediaUrlPolicy`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/VkPlaylistClient.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaUrlPolicy.kt`
5. **Конкретные строки и методы:** `VkPlaylistClient.kt:137-139` (`reloadKeys`), `191-199`, `209-230` (`playableOrNull`), `261` (`fetchPlaylist`), `418-446` (`postLoadSection`, `reloadAudioStream`), `461-496` (`resolveFromPlaylist`, `resolveFromTrackPage`); `LibraryRepository.kt:132, 361, 1032`; `MediaUrlPolicy.kt:159`
6. **Подробное описание:** (1) `reloadKeys` хранятся только в RAM (LRU 500), а `fetchPlaylist` (`261`) перезаписывает `track.pageUrl` ссылкой плейлиста, вынуждая `resolveFromPlaylist` (`461-480`) после рестарта листать страницы от `offset = 0` в жёстком бюджете `VK_PLAYBACK_BUDGET_MS = 5_000L`. (2) `reloadAudioStream` (`441`), `postLoadSection` (`424`), `resolveFromTrackPage` (`491`) и `playableOrNull` (`227`) глотают HTTP `403`/`429` (`Retry-After`), ломая отложенный retry. (3) `playableOrNull` пропускает проверку длительности и HLS; `MediaUrlPolicy` (`159`) ограничивает аудио VK только `*.vkuseraudio.net`.
7. **Первопричина:** Отсутствие персистентности ключей/смещения и слишком широкий `catch` в сетевых методах `VkPlaylistClient`.
8. **Условия возникновения:** Скачивание/воспроизведение трека из дальней части крупного VK-плейлиста после рестарта процесса или при `429`/`403` от `al_audio.php`.
9. **Способ воспроизведения:** Импортировать плейлист VK на 200+ треков, перезапустить приложение и скачать 180-й трек или вернуть `429 Retry-After` в `reloadAudioStream`.
10. **Последствия для пользователя:** Таймауты 5 с на крупных плейлистах VK после рестарта и потеря обработки `429 Retry-After`.
11. **Предлагаемый способ исправления:** Пробрасывать `SourceFailure` (`401`/`403`/`429`/`503`) наружу, сохранять `access_key`/смещение или разрешать `resolveFromTrackPage` и пересматривать бюджет для скачивания.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-031`
1. **Уникальный идентификатор:** `AUD-031`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Яндекс Музыка (`YandexCatalog`, `ProviderConnections`, `LibraryRepository`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogProviders.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ProviderConnections.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `CatalogProviders.kt:151-168` (`YandexCatalog.resolve`); `ProviderConnections.kt:396-400` (`getGuestYandexTrack`); `LibraryRepository.kt:360-366, 1033`
6. **Подробное описание:** *(Ч.1 гипотезы `DL-006` — обход ID3v2 >64 КБ — уже исправлена в `Sources.kt:90-123`.)* Подтверждены два остаточных дефекта: (1) Гостевой `YandexCatalog.resolve` вызывает `getGuestYandexTrack("tracks/$id/download-info")` без параметров подписи `YandexDownloadInfo.parameters` (`can_use_streaming`, `ts`, `sign`) и заголовка `X-Yandex-Music-Client`. (2) `resolveDownload` (`360-366`) делает лишь один вызов `resolveWith` в бюджете `YANDEX_PLAYBACK_BUDGET_MS = 6_000L` и не пробует второй битрейт Яндекса при сбое передачи на старшем битрейте.
7. **Первопричина:** Отсутствие параметров подписи в `getGuestYandexTrack` и одиночный вызов `resolveWith` вместо перебора вариантов в `resolveDownload`.
8. **Условия возникновения:** Гостевой запрос к `YandexCatalog.resolve` или отказ/обрыв на старшем битрейте Яндекс Музыки при скачивании.
9. **Способ воспроизведения:** Вызвать `YandexCatalog.resolve` без токена — запрос к `download-info` уходит без `ts`/`sign`/`X-Yandex-Music-Client`.
10. **Последствия для пользователя:** Пониженная надёжность гостевого доступа и преждевременный уход в SoundCloud при проблеме с 320 kbps вариантом.
11. **Предлагаемый способ исправления:** Передавать `YandexDownloadInfo.parameters` в гостевом запросе (в рамках разрешённого API) и перебирать доступные битрейты Яндекса в `resolveDownload` при сбое трансфера.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-032`
1. **Уникальный идентификатор:** `AUD-032`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Яндекс Музыка / `StreamCache` (`LibraryRepository`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:331` (`resolveDownload`), `504` (`searchEverywhere`), `812-813` (`streamKey`), `848-851` (`resolve`)
6. **Подробное описание:** При проактивной пробе в поиске (`504`) ключ `StreamCache` формируется с `scope = null`, тогда как `resolve` (`848`) и `resolveDownload` (`331`) формируют ключ с `providers.yandexScope(allowGuest = true)`. Из-за несовпадения ключей проверенный при поиске URL Яндекс Музыки никогда не переиспользуется при воспроизведении и скачивании.
7. **Первопричина:** Передача `null` вместо `yandexScope` при вызове `resolveRemote` из `searchEverywhere`.
8. **Условия возникновения:** Поиск треков Яндекс Музыки с последующим запуском воспроизведения или скачивания.
9. **Способ воспроизведения:** Проследить ключи `streamKey` на строках `504` и `331`/`848` для `track.source == "yandex"`.
10. **Последствия для пользователя:** Лишние сетевые запросы и задержки старта при воспроизведении/скачивании найденного трека Яндекса.
11. **Предлагаемый способ исправления:** Передавать актуальный `yandexScope(allowGuest = true)` и при поисковых пробах.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-033`
1. **Уникальный идентификатор:** `AUD-033`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** UI-метки источников и алиасинг iTunes (`SearchContent`, `PlayerScreen`, `ExtraTrackSources`, `RiffDiscovery`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/SearchContent.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/PlayerScreen.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ExtraTrackSources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/RiffDiscovery.kt`
5. **Конкретные строки и методы:** `SearchContent.kt:404, 410-417` (`catalogSourceLabel`); `PlayerScreen.kt:131-140` (`playerSourceLabel`); `ExtraTrackSources.kt:127-129`; `RiffDiscovery.kt:181`
6. **Подробное описание:** `catalogSourceLabel` (`SearchContent.kt:410-417`) не содержит веток `"local"`, `"vk"`, `"yandex"` (отображая `"Исполнитель · local"`), `playerSourceLabel` (`PlayerScreen.kt:131-140`) при `frosted == false` показывает сырые `"vk"` и `"yandex"`, а треки iTunes (`ExtraTrackSources.kt:128`) сохраняются в БД с `source = "spotify"` (`sourceId = "itunes_..."`), смешиваясь со Spotify в умных плейлистах (`SmartRules`).
7. **Первопричина:** Несогласованные UI-маппинги названий источников и перегрузка значения `source = "spotify"` для iTunes.
8. **Условия возникновения:** Поиск локального артиста/альбома, воспроизведение `vk`/`yandex` в обычном режиме, работа с треками iTunes.
9. **Способ воспроизведения:** Найти локального исполнителя в поиске — подпись карточки покажет `· local`.
10. **Последствия для пользователя:** Технические нерусифицированные метки в UI и путаница iTunes со Spotify.
11. **Предлагаемый способ исправления:** Унифицировать маппинг отображаемых имён (добавить `"local"`, `"vk"`, `"yandex"` и распознавание `itunes_` по `sourceId` без ломки ключей БД).
12. **Риск регрессии при исправлении:** Минимальный.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-034`
1. **Уникальный идентификатор:** `AUD-034`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Дедупликация результатов поиска (`SmartSearchRanker`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt`
5. **Конкретные строки и методы:** `SmartSearchRanker.kt:201-254` (`uniqueHits`, `sameRecording`)
6. **Подробное описание:** `uniqueHits` пропускает любые треки с `durationMs <= 0` (`216`), не снимает суффикс `" - Topic"` у артиста и префикс `"Artist - "` у названия (`220-221`), а `sameRecording` (`246-250`) запрещает внутриисточниковое слияние для `youtube` и `soundcloud`.
7. **Первопричина:** Жёсткое требование `durationMs > 0` и запрет слияния дублей внутри `youtube`/`soundcloud`.
8. **Условия возникновения:** Поиск, возвращающий один и тот же трек с разным оформлением (`- Topic`, `Artist - `) или без длительности.
9. **Способ воспроизведения:** Подать в `uniqueHits` карточку YouTube `"Artist - Song"` (`"Artist - Topic"`) и SoundCloud `"Song"` (`"Artist"`) — останутся обе строки.
10. **Последствия для пользователя:** Визуальное дублирование одинаковых треков в поиске.
11. **Предлагаемый способ исправления:** Очищать `- Topic` и `Artist - ` при группировке с сохранением разделения версий (`remix`, `live`, `acoustic`).
12. **Риск регрессии при исправлении:** Средний (не склеивать разные издания — `SmartSearchRankerTest`).
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода)
14. **Уровень уверенности:** `Средний`

### `AUD-035`
1. **Уникальный идентификатор:** `AUD-035`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** LMusic (`ExtraTrackSources`, `DownloadPolicy`, `LibraryRepository`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ExtraTrackSources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadPolicy.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `ExtraTrackSources.kt:33-41` (`resolveLMusic`); `DownloadPolicy.kt:189-193` (`downloadRetry`); `LibraryRepository.kt:122, 367-416`
6. **Подробное описание:** `resolveLMusic` оборачивает `probeMp3Duration` в `withTimeoutOrNull(4_000)` и выбрасывает обычный `SourceFailure(httpCode = null)` вместо `SourceConnectionFailure`, из-за чего `downloadRetry` (`192`) не даёт WorkManager повторить загрузку. При этом для `"lmusic"` нет fallback-источников ни при воспроизведении, ни при скачивании.
7. **Первопричина:** Преобразование таймаута `withTimeoutOrNull` в неклассифицированный `SourceFailure` и отсутствие резервирования для `lmusic`.
8. **Условия возникновения:** Медленный ответ `lmusic.kz` (>4 с) при воспроизведении или скачивании трека `lmusic`.
9. **Способ воспроизведения:** Задержать ответ `/api/stream/{id}` на 4.5 с — `TrackDownloadWorker` переведёт задачу в `failed` без единого retry.
10. **Последствия для пользователя:** Повышенная частота мгновенных отказов для треков LMusic на медленной сети.
11. **Предлагаемый способ исправления:** Использовать `withinBudget` (`SourceConnectionFailure` при таймауте) в `resolveLMusic` и рассмотреть fallback на SoundCloud/YouTube для сохранённых треков `lmusic`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-036`
1. **Уникальный идентификатор:** `AUD-036`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Отображение прогресса скачивания (`TrackDownloadWorker`, `DownloadsScreen`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/DownloadsScreen.kt`
5. **Конкретные строки и методы:** `TrackDownloadWorker.kt:76-85, 98-120, 137-160` (`transferAsset`); `DownloadsScreen.kt:62, 92-99` (`DownloadCard`)
6. **Подробное описание:** Коллбэк прогресса в Room троттлится по интервалу `>= 750` мс (`114`), и после `awaitDownload` финальный прогресс `99%` не отправляется. Быстрые загрузки (<750 мс) замирают в UI на `-1%`/`1%`, а обычные — на `<99%` в течение всего этапа `prune` + `verifyAudio` (полное PCM-декодирование).
7. **Первопричина:** Отсутствие flush-обновления прогресса перед `verifyAudio`.
8. **Условия возникновения:** Любая загрузка, особенно быстрые треки на Wi-Fi (<750 мс) и длинные файлы с долгим `verifyAudio`.
9. **Способ воспроизведения:** Скачать небольшой файл быстрее 750 мс или длинный файл — индикатор застывает на `1%`/`<99%` до окончания декодирования.
10. **Последствия для пользователя:** Ложное впечатление зависания загрузки на самом старте или перед завершением.
11. **Предлагаемый способ исправления:** Отправлять `(size, maxOf(size, declared), 99f)` сразу после `awaitDownload` (или показывать статус «Проверка аудио…»).
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-037`
1. **Уникальный идентификатор:** `AUD-037`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Целостность библиотеки (`Downloads`, `LibraryRepository`, `Models`, `RemoveDownloadWorker`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Models.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`
5. **Конкретные строки и методы:** `Downloads.kt:182` (`enqueue`); `LibraryRepository.kt:993-996` (`prepareDownload`); `Models.kt:93, 383-386`; `TrackDownloadWorker.kt:318` (`RemoveDownloadWorker.doWork`)
6. **Подробное описание:** `Downloads.enqueue` записывает `Track` в Room (`prepareDownload` -> `dao.remember`) **до** разрешения потока и скачивания из-за внешнего ключа `OfflineDownload` на `tracks`. Неудачные или отменённые загрузки из поиска остаются в таблице `tracks` («Все треки») навсегда — даже `RemoveDownloadWorker` удаляет только строку `offline_downloads`.
7. **Первопричина:** Отсутствие разделения временных записей очереди от подтверждённой библиотеки (или очистки неподтверждённых треков при удалении/провале).
8. **Условия возникновения:** Попытка скачать непроверенный трек из поиска (отсутствующий в библиотеке), закончившаяся сбоем или удалением из очереди.
9. **Способ воспроизведения:** Нажать «Скачать для офлайн» на недоступном треке в поиске, затем удалить запись в «Загрузках» — трек остаётся в «Библиотека -> Треки».
10. **Последствия для пользователя:** Засорение библиотеки нерабочими фантомными треками.
11. **Предлагаемый способ исправления:** Помечать транзиентные треки, добавленные через `prepareDownload`, и удалять их при снятии/отмене загрузки, если они не закреплены в избранном, плейлистах или истории.
12. **Риск регрессии при исправлении:** Средний (строго исключить удаление явно добавленных пользователем треков).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-038`
1. **Уникальный идентификатор:** `AUD-038`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Подсчёт попыток повтора (`TrackDownloadWorker`, `Downloads`, `DownloadKeys`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadKeys.kt`
5. **Конкретные строки и методы:** `TrackDownloadWorker.kt:210-220` (`doWork`); `Downloads.kt:108-134` (`deferRetry`); `DownloadKeys.kt:40-45` (`downloadCanRetry`)
6. **Подробное описание:** Счётчик `record.retryAttempts + runAttemptCount` является общим для отсрочек `429`/`503` (`Retry-After`) и лимита `401`/`403` (`attempt == 0`). После любой отсрочки по `429`/`503` (`attempts >= 1`) последующее истечение ссылки `401`/`403` натыкается на `downloadCanRetry(attempts, 401/403) == false` и сразу падает.
7. **Первопричина:** Использование одного сквозного счётчика для rate-limit задержек и обновления истекших подписей.
8. **Условия возникновения:** Получение `429`/`503 Retry-After`, а затем `401`/`403` на отложенной попытке.
9. **Способ воспроизведения:** Симулировать `429 Retry-After: 60` на `attempt = 0` и `403` на следующей попытке — `downloadRetry` вернёт `false`.
10. **Последствия для пользователя:** Сбой загрузки после ожидания `Retry-After` без попытки обновить истёкший URL.
11. **Предлагаемый способ исправления:** Хранить счётчик отсрочек `429`/`503` отдельно от счётчика повторов `401`/`403` при сохранении общего потолка повторов.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-039`
1. **Уникальный идентификатор:** `AUD-039`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Экспорт M4A в MediaStore и обложки (`AudioFileExporter`, `Downloads`, `ImageHttp`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/AudioFileExporter.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ImageHttp.kt`
5. **Конкретные строки и методы:** `AudioFileExporter.kt:42-70, 113-120, 129-165` (`reapPublications`, `export`, `cover`, `publish`); `Downloads.kt:60-73`; `ImageHttp.kt:88-102` (`artworkModel`)
6. **Подробное описание:** (1) `reapPublications` очищает журнал публикаций после завершения, а `journal.getString(track.id, null)` (`65`) никогда не записывается, поэтому повторный экспорт того же трека (или экспорт двух треков с общим 38-символьным префиксом) создаёт новую запись в `MediaStore` и дубликаты `(1).m4a`. (2) При `offline == true` `AudioFileExporter.cover` вызывает `artworkModel(url, offline = true, filesDir)`, который возвращает `null` для `https://`-обложек, оставляя экспортированный M4A без обложки даже при её наличии в дисковом кэше Coil.
7. **Первопричина:** Отсутствие проверки существующих записей приложения в `MediaStore` и блокировка чтения дискового кэша Coil при `offline = true`.
8. **Условия возникновения:** Повторный экспорт трека в M4A; экспорт при включённом офлайн-режиме.
9. **Способ воспроизведения:** Дважды экспортировать один трек — в `Music/NeDotify` появляются `file.m4a` и `file (1).m4a`; экспортировать в офлайне — пропадает тег `covr`.
10. **Последствия для пользователя:** Дубликаты файлов в музыкальной папке и потеря обложек при офлайн-экспорте.
11. **Предлагаемый способ исправления:** Проверять существующие собственные файлы приложения в `MediaStore` перед вставкой и разрешать чтение дискового кэша Coil (`networkCachePolicy(DISABLED)`) при `offline = true`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-040`
1. **Уникальный идентификатор:** `AUD-040`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Экспорт M4A (`ExportAudioWorker`, `FeatureViewModel`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/ExportAudioWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/FeatureViewModel.kt`
5. **Конкретные строки и методы:** `ExportAudioWorker.kt:25-28, 50-51` (`doWork`); `FeatureViewModel.kt:19-23` (`task`)
6. **Подробное описание:** (1) `ExportAudioWorker` (`51`) и `FeatureViewModel.task` (`22`) передают сырое `error.message` (которое у системных `IOException`/`SecurityException` может содержать пути или внутренние детали) прямо в уведомление и UI. (2) `ExportAudioWorker` удерживает рабочий поток в статусе `RUNNING` до 8 минут в ожидании завершения загрузки (`observeDownload`, `25-28`) и возвращает `Result.retry()` с линейным backoff 10 с **без ограничения по `runAttemptCount`**, уходя в бесконечный цикл при очередях или `429 Retry-After` дольше 8 минут.
7. **Первопричина:** Отсутствие санитизации системных исключений и архитектура ожидания через polling в `RUNNING`-воркере без лимита повторов.
8. **Условия возникновения:** Системная ошибка ФС/MediaStore/кодека при экспорте или экспорт трека, застрявшего в очереди/отсрочке более 8 минут.
9. **Способ воспроизведения:** Запустить `downloadAudioFile` для трека с 10-минутной отсрочкой `429` — `ExportAudioWorker` перезапускается каждые 8 мин + 10 с неограниченно.
10. **Последствия для пользователя:** Технические сообщения в интерфейсе и лишнее потребление квоты/батареи воркером экспорта.
11. **Предлагаемый способ исправления:** Маппить не-`SourceFailure` ошибки в безопасный пользовательский текст, ограничить число повторов `ExportAudioWorker` или запускать экспорт по завершении `TrackDownloadWorker`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-041`
1. **Уникальный идентификатор:** `AUD-041`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Согласованность UI и состояния возобновления (`Downloads`, `TrackRow`, `DownloadsScreen`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/TrackRow.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/DownloadsScreen.kt`
5. **Конкретные строки и методы:** `Downloads.kt:183` (`enqueue`); `TrackRow.kt:76, 157, 186-196`; `DownloadsScreen.kt:64`
6. **Подробное описание:** (1) `Downloads.enqueue` (`183`) создаёт `OfflineDownload` с `bytes = old?.bytes ?: 0`, сбрасывая `total = -1` и `percent = -1f` при возобновлении с паузы/ошибки. (2) `TrackRow` показывает только «Скачано» для `"complete"` и скрывает кнопку скачивания для активных статусов, не отображая статусы `queued`/`preparing`/`downloading`/`paused`/`failed`. (3) `DownloadsScreen.kt:64` вычисляет `item.retryNotBefore > System.currentTimeMillis()` только при композиции, из-за чего подпись ожидания `Retry-After` устаревает до следующей записи в БД.
7. **Первопричина:** Сброс метаданных прогресса в конструкторе `OfflineDownload` и отсутствие индикации/таймера обновления в UI.
8. **Условия возникновения:** Пауза/возобновление, ожидание `Retry-After` или просмотр загружаемого трека вне экрана «Загрузки».
9. **Способ воспроизведения:** Поставить скачивание на паузу на 50% и нажать «Продолжить» — прогресс сбрасывается в неопределённый (`-1%`).
10. **Последствия для пользователя:** Потеря визуального прогресса и неинформативность статуса трека в поиске/библиотеке.
11. **Предлагаемый способ исправления:** Сохранять `old?.total`/`old?.percent` в `Downloads.enqueue`, добавить компактный статус в `TrackRow` и обновлять таймер `retryNotBefore`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-042`
1. **Уникальный идентификатор:** `AUD-042`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Производительность горячего пути (`TrackDownloadWorker`, `DownloadStorage`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`
5. **Конкретные строки и методы:** `TrackDownloadWorker.kt:104-111` (`transferAsset`); `DownloadStorage.kt:136` (`freeBytes`)
6. **Подробное описание:** Системный вызов `storage.freeBytes()` (`StatFs.availableBytes`) выполняется синхронно в `ProgressListener` на каждом буфере (каждые 8–32 КБ), находясь вне блока троттлинга `now - lastUpdate >= 750` (`114`).
7. **Первопричина:** Вызов `freeBytes()` размещён до проверки интервала `750` мс.
8. **Условия возникновения:** Любое скачивание файла, особенно на быстром Wi-Fi и длинных треках.
9. **Способ воспроизведения:** Трассировка системных вызовов `statvfs` во время работы `TrackDownloadWorker`.
10. **Последствия для пользователя:** Избыточные системные вызовы и нагрузка на CPU при высокоскоростной передаче.
11. **Предлагаемый способ исправления:** Троттлить `freeBytes()` по времени (500–750 мс) или по дельте байтов (256–512 КБ) и при увеличении `declared`.
12. **Риск регрессии при исправлении:** Низкий (при резерве `32 MiB` / `64 MiB` точность более чем достаточна).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-043`
1. **Уникальный идентификатор:** `AUD-043`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Экспорт в M4A (`AudioFileExporter`, `Downloads`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/AudioFileExporter.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`
5. **Конкретные строки и методы:** `AudioFileExporter.kt:76, 87-111` (`export`, `transcode`); `Downloads.kt:199-208`
6. **Подробное описание:** `AudioFileExporter.transcode` всегда задаёт `setAudioMimeType(MimeTypes.AUDIO_AAC)`, принудительно декодируя и заново кодируя в AAC даже те потоки, которые уже являются AAC/M4A (SoundCloud HLS AAC, YouTube itag 140), что ухудшает качество, расходует CPU/батарею и создаёт риск превышения 10-минутного таймаута `Transformer` на длинных миксах.
7. **Первопричина:** Отсутствие пути прямой перепаковки (remux) для `MimeTypes.AUDIO_AAC`.
8. **Условия возникновения:** Экспорт в M4A любого AAC/M4A-трека, особенно длинных записей.
9. **Способ воспроизведения:** Запустить экспорт часового AAC-микса через `AudioFileExporter` — `Transformer` выполняет полное перекодирование.
10. **Последствия для пользователя:** Долгий экспорт, нагрев/разряд, двойная компрессия AAC->AAC и риск срыва по таймауту.
11. **Предлагаемый способ исправления:** При входном `MimeTypes.AUDIO_AAC` использовать режим remux в `Transformer` без перекодирования, проверив совместимость `writeAudioFileTags`.
12. **Риск регрессии при исправлении:** Средний (убедиться в наличии завершающего `moov` для `RandomAccessFile` в `AudioFileTags`).
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-044`
1. **Уникальный идентификатор:** `AUD-044`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Платформенные ограничения Android 15+/16 (`targetSdk = 37`, `dataSync` FGS)
4. **Путь к файлу:** `NeDotify_Android/app/build.gradle`, `NeDotify_Android/app/src/main/AndroidManifest.xml`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`
5. **Конкретные строки и методы:** `app/build.gradle:11-12` (`targetSdk = 37`); `AndroidManifest.xml:45-46`; `TrackDownloadWorker.kt:197, 250, 304-306`
6. **Подробное описание:** При `targetSdk = 37` и `FOREGROUND_SERVICE_TYPE_DATA_SYNC` на Android 15+ действует жёсткая квота 6 часов суммарной работы FGS за 24 часа. При длительных очередях, медленном соединении и 4-кратных повторах (`AUD-015`) квота `dataSync` может быть исчерпана, после чего все последующие загрузки откатываются на 10-минутные фоновые окна `JobScheduler`.
7. **Первопричина:** Использование `dataSync` FGS для потенциально долгих загрузок в сочетании с избыточным временем удержания FGS (`AUD-003`, `AUD-012`, `AUD-015`).
8. **Условия возникновения:** Массовое/длительное скачивание на устройствах с Android 15/16 на медленной сети.
9. **Способ воспроизведения:** Симуляция исчерпания квоты `dataSync` через системные ограничения `appops`/`jobscheduler` на Android 15+.
10. **Последствия для пользователя:** Обрывы фоновых загрузок каждые 10 минут без объяснения причины.
11. **Предлагаемый способ исправления:** Сократить время работы FGS (устранив `AUD-003`, `AUD-012`, `AUD-015`) и рассмотреть `UserInitiatedDataTransfer` на Android 14+ для крупных пользовательских загрузок.
12. **Риск регрессии при исправлении:** Средний.
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ конфигурации и Android API)
14. **Уровень уверенности:** `Высокий`

### `AUD-045`
1. **Уникальный идентификатор:** `AUD-045`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Поиск и лирика (`LibraryRepository.searchEverywhere`, `searchLocalResults`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:625-638, 665` (`searchEverywhere`), `696-697` (`searchLocalResults`)
6. **Подробное описание:** В `searchEverywhere` досрочный выход `return@channelFlow` на строке `637` при `ranker.hasExactMatch(evidence)` покидает `ProducerScope`, отменяя запущенную в фоне `lyricsTask` (`625`) до `lyricsTask?.join()` (`665`) и полностью пропуская `onlineLyricsTask` (`638`). В `searchLocalResults` (`696`) при `ranker.hasExactMatch(exact)` полностью пропускается `smartLocalSearch`.
7. **Первопричина:** Позиционирование `return@channelFlow` до ожидания `lyricsTask?.join()` и привязка `smartLocalSearch` к отсутствию точного совпадения.
8. **Условия возникновения:** Поисковый запрос, одновременно совпадающий с названием трека и являющийся фрагментом текста песни (`lyricsQueryLooksLikeFragment`).
9. **Способ воспроизведения:** Выполнить поиск по фразе из текста, совпадающей с названием локального/онлайн-трека — результаты поиска по тексту отменяются.
10. **Последствия для пользователя:** Потеря совпадений по тексту песен при наличии одноимённого трека.
11. **Предлагаемый способ исправления:** Дожидаться `lyricsTask?.join()` до выхода при точном совпадении и не отменять `smartLocalSearch` в локальном поиске.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода `LibraryRepository.kt:625-701`)
14. **Уровень уверенности:** `Высокий`

### `AUD-046`
1. **Уникальный идентификатор:** `AUD-046`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Локальный каталог и альбомы (`MusicCatalogRepository`, `Models`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MusicCatalogRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Models.kt`
5. **Конкретные строки и методы:** `MusicCatalogRepository.kt:109-126` (`DeviceAlbum`, `deviceRows`), `150-165` (`deviceAlbum`), `180-192` (`deviceOrder`); `Models.kt:217-218`
6. **Подробное описание:** (1) `deviceAlbum` (`159-161`) требует `tagged.all { it.second?.track != null }`, а `deviceOrder` (`181`) возвращает `null` при `localUri.isBlank()`, поэтому отсутствие тега номера трека хотя бы у одной композиции (или офлайн-альбома) сбрасывает нумерацию всего альбома к порядку `addedAt DESC`. (2) `DeviceAlbum` группирует строго по `(source, artist.trim(), album.trim())`, дробя совместные альбомы. (3) `deviceRows` (`116-126`) сканирует все `tracks` постранично через `LIMIT 500 OFFSET` ($O(N^2)$) с синхронным `MediaMetadataRetriever` на каждый трек.
7. **Первопричина:** Условие `tagged.all`, точная группировка по строке артиста и отсутствие целевых SQL-запросов в DAO.
8. **Условия возникновения:** Локальные/офлайн-альбомы с пропущенным тегом номера или несколькими исполнителями, а также большие локальные библиотеки.
9. **Способ воспроизведения:** Открыть локальный альбом, где 1 из 10 треков не имеет `METADATA_KEY_CD_TRACK_NUMBER`, — порядок всех 10 треков сбивается.
10. **Последствия для пользователя:** Нарушенный порядок треков в альбомах, дублирующиеся альбомы и деградация скорости на крупных локальных библиотеках.
11. **Предлагаемый способ исправления:** Сортировать с `nullsLast()`, нормализовать ключ альбома и заменить `OFFSET`-сканы на индексированные DAO-запросы.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода `MusicCatalogRepository.kt:109-192`)
14. **Уровень уверенности:** `Высокий`

### `AUD-047`
1. **Уникальный идентификатор:** `AUD-047`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Умные плейлисты (`DiscoveryController`, `LibraryScreen`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryController.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/LibraryScreen.kt`
5. **Конкретные строки и методы:** `DiscoveryController.kt:149` (`onStart`), `178-199` (`smartTrackState`); `LibraryScreen.kt:114-121` (`lastShown`)
6. **Подробное описание:** `DiscoveryController.smartTrackState` использует `SharingStarted.WhileSubscribed(5_000)`, а `observeSmartPlaylistState` при каждой подписке начинает с `.onStart { emit(SmartTrackState(id, emptyList(), loading = true)) }` (`149`), в то время как `LibraryScreen` хранит `lastShown` только в локальном `remember` (`118`). При переходе на другую вкладку дольше чем на 5 с открытый умный плейлист полностью очищается и запускает повторный онлайн-пересчёт при возврате.
7. **Первопричина:** Отсутствие сохранения последнего `SmartTrackState` в `DiscoveryController` и сброс `emptyList()` в `.onStart`.
8. **Условия возникновения:** Переключение с открытого умного плейлиста на другую вкладку приложения более чем на 5 секунд.
9. **Способ воспроизведения:** Открыть умный плейлист, перейти в «Поиск» на >5 с, вернуться в «Библиотеку» — список сбрасывается в состояние загрузки.
10. **Последствия для пользователя:** Повторные загрузки и перемаргивание списка треков при навигации.
11. **Предлагаемый способ исправления:** Кэшировать последний `SmartTrackState` по `id` в `DiscoveryController` при переподписке.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода `DiscoveryController.kt:149-199`)
14. **Уровень уверенности:** `Высокий`

### `AUD-048`
1. **Уникальный идентификатор:** `AUD-048`
2. **Уровень серьёзности:** `Medium`
3. **Затронутая платформа или компонент:** Нормализация текста в поиске и умных плейлистах (`SmartSearchRanker`, `SmartRules`, `LibraryRepository`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartRules.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `SmartSearchRanker.kt:70-71` (`evaluate`); `SmartRules.kt:121, 130-131` (`SmartPlaylistEngine.select`); `LibraryRepository.kt:827` (`search`)
6. **Подробное описание:** *(Сворачивание `'ё'` в `BrandedPlaylistPage`/`LibraryOverview`/`searchLocalResults` уже исправлено через `searchText` в `MusicSearch.kt:120`.)* Остаются подтверждёнными: (1) Запрос из одних знаков препинания (например `"!!!"`) даёт пустой `query.normalized`, из-за чего `SmartSearchRanker.evaluate` (`70-71`) возвращает `Match.NONE` (`score = 0`) и `isRelevant` выкидывает все онлайн-результаты. (2) `SmartPlaylistEngine.select` (`SmartRules.kt:121`) и `LibraryRepository.search(..., "local")` (`827`) не сворачивают `'ё' -> 'е'`.
7. **Первопричина:** Отсутствие обхода фильтрации при пустом нормализованном ключе и использование `lowercase(Locale.ROOT)` без замены `'ё'` в `SmartRules` и `search("local")`.
8. **Условия возникновения:** Поиск треков с названиями из символов пунктуации (например `"!!!"`, `"???"`) или фильтрация кириллических треков с `'ё'`/`'е'` в умных плейлистах.
9. **Способ воспроизведения:** Ввести `"!!!"` в `SmartSearchRanker` — все кандидаты получают `score = 0`; создать правило умного плейлиста с `"ежик"` при треке `"Ёжик"` — не совпадает.
10. **Последствия для пользователя:** Пустая поисковая выдача на пунктуационных названиях и пропуски треков с `'ё'` в умных плейлистах.
11. **Предлагаемый способ исправления:** Не отсекать результаты по буквенно-цифровому порогу при `query.normalized.isEmpty()` и использовать общую нормализацию `'ё' -> 'е'` в `SmartRules` и `LibraryRepository.search`.
12. **Риск регрессии при исправлении:** Минимальный.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода `SmartSearchRanker.kt:70-71`, `SmartRules.kt:121`)
14. **Уровень уверенности:** `Высокий`

---

## 7. Незначительные проблемы

### `AUD-049`
1. **Уникальный идентификатор:** `AUD-049`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Поиск YouTube Music и экран альбома (`Sources`, `CatalogScreens`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/CatalogScreens.kt`
5. **Конкретные строки и методы:** `Sources.kt:514-518` (`searchMusicPage`, строка `515`); `CatalogScreens.kt:230-273` (`AlbumHeader`, `CatalogPlaybackButtons`)
6. **Подробное описание:** `InnerTubeClient.searchMusicPage` при `kind == null` жёстко фиксирует фильтр `Songs` (`EgWKAQIIAWoMEA4QChADEAQQCRAF`), скрывая видео-эксклюзивы (лайвы, ремиксы), а `AlbumScreen` не имеет кнопки группового скачивания/сохранения всего альбома.
7. **Первопричина:** Жёстко заданный `params` в поиске YTM и отсутствие пакетной кнопки на `AlbumHeader`.
8. **Условия возникновения:** Поиск live/remix-версий на YouTube или желание скачать альбом целиком.
9. **Способ воспроизведения:** Открыть экран любого альбома в каталоге или искать видео-ремикс в основном поиске.
10. **Последствия для пользователя:** Ограничение охвата редких версий и необходимость скачивать треки альбома по одному.
11. **Предлагаемый способ исправления:** Опционально добирать видео-хиты с пониженным рангом и добавить пакетное скачивание альбома после исправления `AUD-003`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-050`
1. **Уникальный идентификатор:** `AUD-050`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** SoundCloud — диагностика `streamable` и DRM (`Sources`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`
5. **Конкретные строки и методы:** `Sources.kt:398-408` (`renditions`), `450-488` (`soundCloudPolicyFailure`, `soundCloudDrmFormat`, `soundCloudFormatFailure`)
6. **Подробное описание:** В `renditions` не проверяется `streamable == false`, из-за чего треки с отключённым стримингом и пустыми `transcodings` сообщают `"SoundCloud изменил формат записи"` вместо причины недоступности; `soundCloudDrmFormat` проверяет только префиксы `ctr-`/`cbc-`.
7. **Первопричина:** Отсутствие проверки `streamable` в `renditions` и узкий фильтр DRM-протоколов.
8. **Условия возникновения:** Сохранённый SoundCloud-трек, у которого отключили `streamable` или включили нестандартный DRM-протокол.
9. **Способ воспроизведения:** Передать JSON с `"streamable":false` и пустым `transcodings` в `renditions`.
10. **Последствия для пользователя:** Вводящее в заблуждение сообщение об ошибке.
11. **Предлагаемый способ исправления:** Проверять `streamable` до разбора `transcodings` и расширить проверку DRM на `"encrypt"`/`"drm"`.
12. **Риск регрессии при исправлении:** Минимальный.
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода)
14. **Уровень уверенности:** `Средний`

### `AUD-051`
1. **Уникальный идентификатор:** `AUD-051`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Нормализация URL неизвестных CDN (`MediaIdentity`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaIdentity.kt`
5. **Конкретные строки и методы:** `MediaIdentity.kt:24-33, 53-68` (`authQueryKeys`, `signedQueryHosts`, `mediaIdentity`)
6. **Подробное описание:** Списки `authQueryKeys` и `signedQueryHosts` заданы статически; при появлении нового CDN-хоста или новых токенов подписи (`token`, `hdnts`, `hmac`) у SoundCloud/VK значения `HLS_REVISION` и ключи сегментов перестанут совпадать при перерезолве.
7. **Первопричина:** Хардкод перечня доменов и параметров подписи.
8. **Условия возникновения:** Смена CDN-провайдера или формата query-токенов на стороне источников.
9. **Способ воспроизведения:** Подать два HLS-манифеста с меняющимся `?token=...` в `canonicalHlsManifest`.
10. **Последствия для пользователя:** Повторная загрузка сегментов при докачке для затронутого CDN.
11. **Предлагаемый способ исправления:** Периодически проверять живые CDN-ссылки через `LiveProviderProbeTest` и расширять `authQueryKeys`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода)
14. **Уровень уверенности:** `Низкий`

### `AUD-052`
1. **Уникальный идентификатор:** `AUD-052`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Защита деления в декодере верификации (`HlsAudioVerification`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/HlsAudioVerification.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`
5. **Конкретные строки и методы:** `HlsAudioVerification.kt:47, 55, 57` (`verifyDecodedAudio`); `DownloadStorage.kt:345-347`
6. **Подробное описание:** В `verifyDecodedAudio` выполняются деления на `format.sampleRate` (`55`) и `frameSize` (`57`) без проверки `> 0`. При повреждённом `Format` возможен `ArithmeticException`, перехватываемый в `DownloadStorage.kt:345` и провоцирующий 4 перезагрузки через `InvalidDownloadedAudio`.
7. **Первопричина:** Отсутствие явного защитного условия `sampleRate > 0 && frameSize > 0`.
8. **Условия возникновения:** Нестандартный/повреждённый `Format` на выходе декодера.
9. **Способ воспроизведения:** Передать `Format` с `sampleRate = 0` или `channelCount = 0` в `SampleConsumer.onOutputFormat`.
10. **Последствия для пользователя:** Лишние ретраи вместо понятного отказа.
11. **Предлагаемый способ исправления:** Добавить явную проверку `if (frameSize <= 0 || format.sampleRate <= 0) throw SourceFailure(...)`.
12. **Риск регрессии при исправлении:** Нулевой.
13. **Статус подтверждения:** `Потенциальная проблема` (статический анализ кода)
14. **Уровень уверенности:** `Средний`

### `AUD-053`
1. **Уникальный идентификатор:** `AUD-053`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Политика URL в HLS и LMusic (`DownloadStorage`, `TrackDownloadWorker`, `MediaUrlPolicy`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MediaUrlPolicy.kt`
5. **Конкретные строки и методы:** `DownloadStorage.kt:177-179` (`fetchHls`); `TrackDownloadWorker.kt:166`; `MediaUrlPolicy.kt:158, 193, 199` (`sourceFor`)
6. **Подробное описание:** `fetchHls` (`178`) и `transfer` (`166`) проверяют `MediaUrlPolicy.acceptsAnySource(url)` вместо привязки к ожидаемому `originSource`. Отдельно, `MediaUrlPolicy.sourceFor` (`193, 199`) ограничивает `lmusic` строго путём `lmusic.kz/api/stream/[0-9]{1,12}` с `url.query == null`, что заблокирует любые CDN-редиректы или query-токены.
7. **Первопричина:** Отсутствие параметра `originSource` в `verifyVod`/`fetchHls` и жёсткое правило пути для `lmusic`.
8. **Условия возникновения:** Кросс-доменные ссылки внутри HLS-плейлиста или редиректы на CDN у `lmusic.kz`.
9. **Способ воспроизведения:** Инспекция вызовов `acceptsAnySource` в `DownloadStorage.kt:178` и правила `lmusic` в `MediaUrlPolicy.kt:193`.
10. **Последствия для пользователя:** Ослабленная проверка происхождения домена в HLS и хрупкость `lmusic` при изменении CDN.
11. **Предлагаемый способ исправления:** Пробрасывать `originSource` в `verifyVod`/`fetchHls` и уточнить разрешённые CDN-домены `lmusic` при сохранении защиты от open-redirect/SSRF.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-054`
1. **Уникальный идентификатор:** `AUD-054`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Уведомления об ошибках и настройка Wi-Fi (`TrackDownloadWorker`, `Downloads`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`
5. **Конкретные строки и методы:** `TrackDownloadWorker.kt:209-221, 244-251`; `Downloads.kt:51-54, 84`
6. **Подробное описание:** При терминальном `Result.failure()` foreground-уведомление исчезает без показа итогового уведомления об ошибке, а `Downloads.request` (`84`) жёстко задаёт `NetworkType.CONNECTED` без пользовательской опции «Только Wi-Fi».
7. **Первопричина:** Отсутствие публикации уведомления о провале и настройки типа сети.
8. **Условия возникновения:** Фоновый сбой скачивания при свёрнутом приложении; скачивание в сотовой сети.
9. **Способ воспроизведения:** Вызвать `Result.failure()` в `TrackDownloadWorker` в фоне — уведомление исчезает бесследно.
10. **Последствия для пользователя:** Пользователь не узнаёт о сбое до открытия экрана «Загрузки» и не может ограничить фоновые загрузки только Wi-Fi.
11. **Предлагаемый способ исправления:** Показывать компактное non-ongoing уведомление при терминальном сбое и добавить настройку `NetworkType.UNMETERED`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-055`
1. **Уникальный идентификатор:** `AUD-055`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Поисковые пробы и сортировка (`MusicSearch`, `SearchRequestController`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MusicSearch.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/SearchRequestController.kt`
5. **Конкретные строки и методы:** `MusicSearch.kt:103, 105, 108` (`publishAvailableSearchHits`); `SearchRequestController.kt:201, 244-250` (`publishRows`)
6. **Подробное описание:** `publishAvailableSearchHits` отправляет результаты поштучно (`publish(listOf(...))`) при завершении каждой пробы, вызывая повторное выполнение полной сортировки `ranker.rank(hits)` и перекомпозицию списка в UI на каждый отдельный трек.
7. **Первопричина:** Отсутствие буферизации/батчирования публикаций завершённых проб.
8. **Условия возникновения:** Поиск с множеством одновременно проверяемых карточек (YouTube/SoundCloud/LMusic/Deezer).
9. **Способ воспроизведения:** Трассировка числа вызовов `ranker.rank` во время поискового запроса.
10. **Последствия для пользователя:** Лишние затраты CPU на главном/фоновом потоке и лишние перерисовки списка во время поиска.
11. **Предлагаемый способ исправления:** Объединять публикации завершённых проб в коротком окне (80–120 мс) при сохранении мгновенной публикации первого результата.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Потенциальная проблема` (прямое чтение кода `MusicSearch.kt:103-108`)
14. **Уровень уверенности:** `Высокий`

### `AUD-056`
1. **Уникальный идентификатор:** `AUD-056`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Производительность ключевания `SimpleCache` (`DownloadStorage`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`
5. **Конкретные строки и методы:** `DownloadStorage.kt:116-119` (`cacheFactory`), `350` (`keys`)
6. **Подробное описание:** В `DownloadStorage.cacheFactory` на каждый HLS-сегмент заново вычисляется `SHA-256(trackId)` внутри `downloadCacheKey(id, url)`, а метод `DownloadStorage.keys(id)` (`350`) линейно перебирает все ключи `SimpleCache.keys`.
7. **Первопричина:** Отсутствие предвычисления `prefix = downloadPrefix(id)` перед созданием `CacheKeyFactory` и отсутствие индекса ключей по `trackId`.
8. **Условия возникновения:** Загрузка длинных HLS-треков (сотни/тысячи сегментов) и очистка пакетов при большой офлайн-библиотеке.
9. **Способ воспроизведения:** Профилирование `downloadCacheKey` при загрузке или декодировании HLS-микса.
10. **Последствия для пользователя:** Избыточные вычисления SHA-256 и аллокации строк в горячем пути сегментов.
11. **Предлагаемый способ исправления:** Предвычислять `prefix = downloadPrefix(id)` один раз при создании фабрики в `factory()` и кэшировать индекс ключей при росте офлайн-базы.
12. **Риск регрессии при исправлении:** Нулевой (ключ идентичен по значению).
13. **Статус подтверждения:** `Подтверждённый баг` (прямое чтение кода `DownloadStorage.kt:116-119, 350`)
14. **Уровень уверенности:** `Высокий`

### `AUD-057`
1. **Уникальный идентификатор:** `AUD-057`
2. **Уровень серьёзности:** `Low`
3. **Затронутая платформа или компонент:** Стык настроек качества и экспорта (`LibraryRepository`, `TrackDownloadWorker`, `DownloadStorage`, `AudioFileTags`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/AudioFileTags.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:330` (`resolveDownload`); `TrackDownloadWorker.kt:173` (`transfer`); `DownloadStorage.kt:238` (`prepareHls`); `AudioFileTags.kt:12, 65` (`writeAudioFileTags`, `audioExportName`)
6. **Подробное описание:** (1) `LibraryRepository.resolveDownload` (`330`) и `TrackDownloadWorker.transfer` (`173`) независимо читают `audioSettings.settings.first().quality` (TOCTOU): изменение качества между постановкой на паузу и возобновлением HLS выбирает другой вариант в `verifyVod`, меняет `HLS_REVISION` и стирает все ранее скачанные сегменты (`DownloadStorage.kt:238`). (2) `AudioFileTags.kt:12, 65` обрезает строки через `.take(4096)` и `.take(38)` по количеству `Char`, что способно разрезать UTF-16 суррогатную пару (эмодзи) на границе, оставляя некорректный символ в теге или имени файла.
7. **Первопричина:** Повторное чтение `AudioSettings` вместо передачи снимка `quality` и посимвольная обрезка UTF-16 без учёта суррогатных пар.
8. **Условия возникновения:** Смена настройки качества во время паузы HLS-загрузки; названия/артисты с эмодзи на 38-й или 4096-й позиции.
9. **Способ воспроизведения:** Скачать 50% HLS-трека, сменить качество, возобновить — сегменты удаляются; передать в `audioExportName` строку с эмодзи на 38–39 символе.
10. **Последствия для пользователя:** Потеря прогресса HLS при смене настройки качества и редкое появление битого символа замены `` в имени/теге экспорта.
11. **Предлагаемый способ исправления:** Фиксировать выбранное `quality` в потоке/задаче скачивания и выполнять усечение строк в `AudioFileTags` по границам Unicode code points.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Потенциальная проблема` (прямое чтение кода на стыке модулей)
14. **Уровень уверенности:** `Средний`

---

## 8. Технический долг

### `AUD-058`
1. **Уникальный идентификатор:** `AUD-058`
2. **Уровень серьёзности:** `Technical Debt`
3. **Затронутая платформа или компонент:** Модуль YouTube / архитектура сетевых клиентов (`Sources`, `LibraryRepository`, `SearchProviderBudget`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SearchProviderBudget.kt`
5. **Конкретные строки и методы:** `Sources.kt:491-724` (`InnerTubeClient`); `LibraryRepository.kt:114-145, 323-418`; `SearchProviderBudget.kt:9-31`
6. **Подробное описание:** Монолитный файл `Sources.kt` объединяет `MusicNetwork`, `SoundCloudClient` и `InnerTubeClient` поверх общего десктопного `USER_AGENT`, без разделения заголовков по InnerTube-клиентам, без общего cooldown-учёта `SearchProviderBudget` между поиском и `resolve`/`download` и с расходящимися правилами маршрутизации YouTube между воспроизведением и скачиванием.
7. **Первопричина:** Историческое наращивание провайдерной логики в одном файле.
8. **Условия возникновения:** Постоянно присутствует при любом развитии или починке YouTube-интеграции.
9. **Способ воспроизведения:** Статический осмотр `Sources.kt` и `LibraryRepository.kt`.
10. **Последствия для пользователя:** Косвенные: высокая хрупкость при изменениях API YouTube и рассинхрон поведения в приложении.
11. **Предлагаемый способ исправления:** Выделить независимый `YouTubeMediaClient` с набором профилей, заголовками и `visitorData` и синхронизировать бюджеты с `SearchProviderBudget`.
12. **Риск регрессии при исправлении:** Средний (потребуется обновление контрактных тестов провайдеров).
13. **Статус подтверждения:** `Архитектурная рекомендация` (архитектурный анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-059`
1. **Уникальный идентификатор:** `AUD-059`
2. **Уровень серьёзности:** `Technical Debt`
3. **Затронутая платформа или компонент:** SoundCloud `client_id`, аллокации JS и квоты поиска (`Sources`, `SearchProviderBudget`, `LibraryRepository`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SearchProviderBudget.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`
5. **Конкретные строки и методы:** `Sources.kt:56-71, 171, 183, 186, 193-202` (`MusicNetwork.request`, `SoundCloudClient.id`, `scrapeId`); `SearchProviderBudget.kt:11-16`; `LibraryRepository.kt:591-606`
6. **Подробное описание:** (1) `SoundCloudClient.clientId` хранится только в RAM (при каждом холодном запуске качает HTML и до 3×8 МБ JS-бандлов, создавая ~16 МБ пиковых аллокаций в `ByteArrayOutputStream` + `String`). (2) При таймауте `withTimeout(12_000) { scrapeId() }` (`186`) бросает `SourceFailure` вместо `SourceConnectionFailure` (что блокирует retry в `DownloadPolicy`). (3) `SearchProviderBudget` сериализует все 4 секции поиска SoundCloud за `Semaphore(1)`.
7. **Первопричина:** Отсутствие дискового TTL-кэша `client_id`, потокового сканирования JS и параллельных слотов для независимых секций поиска.
8. **Условия возникновения:** Холодный запуск приложения и многосекционный поиск.
9. **Способ воспроизведения:** Статический осмотр `Sources.kt:171-202` и `SearchProviderBudget.kt:15`.
10. **Последствия для пользователя:** Медленный холодный старт, лишний трафик и нагрузка на GC.
11. **Предлагаемый способ исправления:** Кэшировать `client_id` на диск с проверкой через `401/403` refresh, искать `client_id` потоково по скользящему буферу, бросать `SourceConnectionFailure` при таймауте `scrapeId()` и допустить 2 слота в `SearchProviderBudget`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Архитектурная рекомендация` (архитектурный анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-060`
1. **Уникальный идентификатор:** `AUD-060`
2. **Уровень серьёзности:** `Technical Debt`
3. **Затронутая платформа или компонент:** Кросс-источниковая маршрутизация (`LibraryRepository`, `CatalogImportController`, `ConnectionsViewModel`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogImportController.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/ConnectionsViewModel.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:114-145, 147-185, 323-418`; `CatalogImportController.kt:291-299`; `ConnectionsViewModel.kt:558-569`
6. **Подробное описание:** В коде сосуществуют 4 несогласованные матрицы fallback-маршрутизации: `playbackResolutionAttempts`, `resolveDownload`, `CatalogImportController.create` и `ConnectionsViewModel.playableCatalogTrack` (например, инвертированный порядок `youtube`/`soundcloud` для `spotify`/`deezer`, наличие `lmusic` при импорте VK и отсутствие при воспроизведении/скачивании VK из библиотеки).
7. **Первопричина:** Дублирование правил маршрутизации по разным экранам и сценариям вместо единой декларативной политики.
8. **Условия возникновения:** Постоянно при импорте, воспроизведении и скачивании из разных экранов.
9. **Способ воспроизведения:** Сравнение списков источников в 4 указанных методах.
10. **Последствия для пользователя:** Непредсказуемые различия доступности одного и того же трека на разных экранах и высокая стоимость поддержки.
11. **Предлагаемый способ исправления:** Свести маршрутизацию в единую `DownloadAndPlaybackPolicy` с явными профилями для каждого сценария.
12. **Риск регрессии при исправлении:** Средний (потребуется сверка всех бюджетных тестов).
13. **Статус подтверждения:** `Архитектурная рекомендация` (архитектурный анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-061`
1. **Уникальный идентификатор:** `AUD-061`
2. **Уровень серьёзности:** `Technical Debt`
3. **Затронутая платформа или компонент:** Дублирование вспомогательных утилит по всему пакету `data/` и `ui/`
4. **Путь к файлу:** `SearchContent.kt`, `CatalogScreens.kt`, `PlayerScreen.kt`, `SmartRules.kt`, `VkPlaylistClient.kt`, `ExtraTrackSources.kt`, `PlaylistTextAndFileParser.kt`, `RiffDiscovery.kt`, `CatalogProviders.kt`, `LocalImportTitle.kt`, `ProviderPayload.kt`, `SourceJson.kt`
5. **Конкретные строки и методы:** `SearchContent.kt:410-417`, `CatalogScreens.kt:296-304`, `PlayerScreen.kt:131-140`, `SmartRules.kt:6-15`, `VkPlaylistClient.kt:1035-1062, 1100-1107`, `ExtraTrackSources.kt:152-156`, `PlaylistTextAndFileParser.kt:157-163`, `RiffDiscovery.kt:150-155`, `CatalogProviders.kt:32-42`, `LocalImportTitle.kt:8-18`, `ProviderPayload.kt:28-50`, `SourceJson.kt:8-27`
6. **Подробное описание:** В кодовой базе присутствуют 4 независимых маппера отображаемых имён источников, 4 парсера длительности `mm:ss`, 3 ограниченных по глубине JSON-парсера и 2 идентичных фильтра суррогатов и управляющих символов.
7. **Первопричина:** Изолированная разработка новых источников без консолидации общих примитивов.
8. **Условия возникновения:** Любое добавление провайдера или изменение формата отображения/ограничений.
9. **Способ воспроизведения:** Статический осмотр перечисленных файлов.
10. **Последствия для пользователя:** Косвенные: рассинхрон лейблов UI (`AUD-033`) и разные пороги защиты JSON у провайдеров.
11. **Предлагаемый способ исправления:** Консолидировать общие утилиты (маппер источников, парсер `mm:ss`, bounded JSON parser, санитайзер текста) в общий пакет.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Архитектурная рекомендация` (архитектурный анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-062`
1. **Уникальный идентификатор:** `AUD-062`
2. **Уровень серьёзности:** `Technical Debt`
3. **Затронутая платформа или компонент:** Монолитный `LibraryRepository` и лимиты коллекций `SpotifyCatalog` / `YandexCatalog`
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogProviders.kt`
5. **Конкретные строки и методы:** `LibraryRepository.kt:29-1062`; `CatalogProviders.kt:94-128, 176-219`
6. **Подробное описание:** `LibraryRepository` (1062 строки) совмещает роль оркестратора воспроизведения и скачивания, `StreamCache`, полнотекстового и лирического поиска, импорта SAF, сканера MediaStore и фасада бэкапов. Одновременно `SpotifyCatalog.playlistTracks`/`likedTracks` и `YandexCatalog.readPlaylist`/`playlists` падают с фатальной ошибкой при превышении 500–1000 элементов в `CatalogBrowser` вместо загрузки частичного префикса (как это уже сделано в `SpotifyCatalog.playlistPreviewTracks`).
7. **Первопричина:** Накопление ответственности в `LibraryRepository` и отсутствие флага `allowPartial` в методах `CatalogBrowser`.
8. **Условия возникновения:** Просмотр/импорт крупных библиотек Spotify/Яндекс >1000 треков и развитие логики резолва.
9. **Способ воспроизведения:** Открыть в `CatalogBrowser` плейлист Spotify или Яндекса на 1200 треков — выбрасывается `SourceFailure`.
10. **Последствия для пользователя:** Невозможность открыть крупные коллекции и повышенная связность ядра данных.
11. **Предлагаемый способ исправления:** Выделить `StreamResolutionCoordinator` из `LibraryRepository` и поддержать частичную загрузку первых 1000 треков с предупреждением в `CatalogBrowser`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Архитектурная рекомендация` (архитектурный анализ кода)
14. **Уровень уверенности:** `Высокий`

### `AUD-063`
1. **Уникальный идентификатор:** `AUD-063`
2. **Уровень серьёзности:** `Technical Debt`
3. **Затронутая платформа или компонент:** Жизненный цикл блокировок, кэша и БД (`Downloads`, `NeDotifyApp`, `DownloadStorage`)
4. **Путь к файлу:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/NeDotifyApp.kt`, `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt`
5. **Конкретные строки и методы:** `Downloads.kt:27-30, 39, 47, 59, 198, 244-248, 274-281`; `NeDotifyApp.kt:29, 60-62`; `DownloadStorage.kt:91`
6. **Подробное описание:** (1) Карты `commandLocks` и `trackLocks` (`ConcurrentHashMap`) растут бесконечно без очистки после удаления треков. (2) `pauseAll()` (`198`) и `reconcile()` (`244-248`) последовательно обходят все строки таблицы `offline_downloads`, включая `"complete"`, вызывая N запросов к Room/WorkManager (и `pauseAll()` запускается при каждом старте в офлайн-режиме). (3) Частичные файлы для `"failed"` загрузок остаются в `offline-media` на диске до ручного удаления. (4) Единый `StandaloneDatabaseProvider` (`NeDotifyApp.kt:29`) между `audioCache` (`cacheDir/audio`) и `DownloadStorage.cache` (`filesDir/offline-media`) при системной очистке кэша оставляет осиротевшие таблицы `audioCache` в `exoplayer_internal.db`.
7. **Первопричина:** Отсутствие фильтрации по статусам в SQL, отсутствие политики очистки локов/провалившегося кэша и разделения БД-провайдеров кэшей.
8. **Условия возникновения:** Большие библиотеки скачанных треков, регулярная очистка системного кэша Android, массовые ошибки по нехватке места.
9. **Способ воспроизведения:** Статический осмотр `Downloads.kt:27-47, 198, 244` и `NeDotifyApp.kt:29`.
10. **Последствия для пользователя:** Накопление лишних объектов в RAM, замедление запуска при большом числе загрузок, занятое место после фатальных ошибок.
11. **Предлагаемый способ исправления:** Фильтровать `pauseAll()`/`reconcile()` через SQL (`state IN ('queued','preparing','downloading',...)`), очищать кэш при фатальном `DiskFullException`, использовать `WeakReference`/очистку локов и рассмотреть разделение `StandaloneDatabaseProvider` для `audioCache` и `offline-media`.
12. **Риск регрессии при исправлении:** Низкий.
13. **Статус подтверждения:** `Архитектурная рекомендация` (архитектурный анализ кода)
14. **Уровень уверенности:** `Высокий`

---

## 9. Отдельный анализ YouTube (приоритет P0)

### 9.1. Архитектура взаимодействия и фактическая неработоспособность прямого скачивания
Подсистема YouTube и YouTube Music реализована в `InnerTubeClient` (`Sources.kt:491-711`), `YouTubeCatalog.kt`, `StreamCache.kt`, `MediaUrlPolicy.kt`, `MediaHttp.kt` и маршрутизируется через `LibraryRepository`:

1. **Поиск и каталог (`InnerTubeClient`, `YouTubeCatalog`, `MusicSearch`):**
   - Экранный поиск вызывает `InnerTubeClient.searchMusicPage` (`Sources.kt:514-518`) на `music.youtube.com/youtubei/v1/search` с `webContext()` (`WEB_REMIX`, `"hl": "ru"`, `"gl": "US"`) и фильтром `Songs` (`params = "EgWKAQIIAWoMEA4QChADEAQQCRAF"`, `AUD-049`).
   - Внутренний fallback-поиск (`InnerTubeClient.search`, `Sources.kt:601-628`) обходит JSON без `params` с RAM-кэшем на 5 минут.
   - При `"hl": "ru"` парсер `YouTubeCatalog.track()` (`236`) отсекает только `song`/`track`/`трек`/`песня`, забывая `"композиция"` и `"видео"` (уже исправленные в `youtubeArtist` на `Sources.kt:721`), из-за чего треки без `browseEndpoint` получают `"Композиция"` в поле `Track.artist` (`AUD-005`). В `YouTubeCatalog.artist` (`84`) `ReleaseType.SINGLE` обнуляется на полках синглов без слова `"Single"` (`AUD-024`).
   - Проактивная проба первых 2 хитов поиска в `MusicSearch.publishAvailableSearchHits` (`96`) теперь сохраняет `YouTubeGuestAudioUnavailable` как `temporaryUnverified = true`, но при иных `SourceFailure(httpCode = null)` (например, `"YouTube: запись недоступна"` при геоблоке) всё ещё удаляет топ-2 результата, оставляя позиции #3+ (`AUD-006`).
2. **Получение потока (`InnerTubeClient.resolve`, `Sources.kt:691-710`):**
   - Используется **только** на пути воспроизведения / проактивных проб (`LibraryRepository.resolveWith`, `302`).
   - Отправляет `ANDROID_MUSIC` (`7.27.52`) JSON-контекст с Windows Chrome 131 `User-Agent` (`Sources.kt:160`, `MediaUrlPolicy.kt:108`) и `Referer: https://music.youtube.com/` на `googlevideo.com` (`MediaHttp.kt:91-93`), не передаёт `visitorData`/`poToken`/`signatureTimestamp`, игнорирует `signatureCipher`/muxed-форматы и не имеет резервных InnerTube-клиентов (`AUD-004`).
   - Не проверяет `videoDetails.isLive`/`isLiveContent`/`isUpcoming` и `hlsManifestUrl` (`AUD-006`), не учитывает `audioTrack` (`audioIsDefault`/`isAutoDubbed`, `AUD-007`) и сравнивает форматы только по битрейту без веса кодека (`opus` vs `mp4a`, `AUD-025`).
3. **Путь скачивания (`LibraryRepository.resolveDownload`, `367-417`):**
   - `ExtraTrackSources.canDownloadTrack` (`64-66`) разрешает скачивание и M4A-экспорт для всех YouTube-треков, однако в `resolveDownload` источник `"youtube"` попадает в ветку `needsMatch` (`367`), которая **опрашивает только SoundCloud** (`soundCloud.search` + `trySoundCloud`) и **никогда** не вызывает `youtube.resolve` или `youtube.search` (`AUD-001`, контракт закреплён в `GuestDownloadTest.kt:153-167, 346-368`).
   - Единственный шанс скачать YouTube-поток — пассивное переиспользование живой записи `streams.fresh(...)` в `StreamCache` (`413-416`), если пользователь только что воспроизводил этот трек. Причём даже при наличии готового `streams.fresh`, `resolveDownload` сначала тратит 18–30 с на холодный скрап и поиск в SoundCloud (`AUD-008`), а при HTTP `401`/`403` от `googlevideo.com` не вызывает `streams.invalidate(key)` (`AUD-002`), обрекая все повторы на тот же мёртвый URL.
   - Дополнительно мешают обрыв чанков `206` без сильного `ETag` в `ProgressiveDownloadHttp` (`AUD-020`), эфемерные параметры `ei`/`mt`/`n`/`rrN` в `MediaIdentity` (`AUD-021`) и нулевая длительность у `/oembed` видео (`AUD-022`).

### 9.2. Корневые причины нестабильности YouTube
- Разрыв между UI/каталогом (обещающим скачивание и M4A-экспорт для 100% YouTube-карточек) и `resolveDownload` (ограниченным SoundCloud + случайным RAM-кэшем).
- Несогласованный HTTP-профиль `ANDROID_MUSIC` + Chrome UA и отсутствие каскада InnerTube-клиентов.
- Отсутствие обратной связи по ошибкам `401`/`403` между `TrackDownloadWorker` и `StreamCache`.

---

## 10. Отдельный анализ SoundCloud (приоритет P0)

### 10.1. Текущее состояние и исправления относительно `AUDIT_SEARCH_DOWNLOAD.md`
SoundCloud выполняет в приложении двойную роль: он является как самостоятельным источником P0, так и **единственным** активным целевым источником для кросс-матчинга (`needsMatch`) треков из YouTube, Spotify/iTunes, Deezer, VK и Яндекса.

Положительные изменения в текущем рабочем дереве относительно `HEAD = 6aeb1f4`:
- **Исправлен сброс HLS-сегментов (`DL-002`):** `DownloadStorage.kt:72-85, 221-259` теперь канонизирует манифесты в `canonicalHlsManifest()` через `mediaIdentity()`, очищая параметры CloudFront (`Policy`/`Signature`/`Key-Pair-Id`), а `prepareHls` при совпадении `HLS_REVISION` удаляет только ресурс манифеста, сохраняя все скачанные сегменты (подтверждено `DownloadStorageTest`).
- **Исправлен `artistPage` (`SRCH-009`):** `Sources.kt:289-292` делает fallback на `users/{id}/tracks`, когда `toptracks` возвращает пустую коллекцию.
- **Исправлен `delayedOrigins` (`NEW-B-001`):** `DownloadResolution.kt:20, 28, 51` разделяет отсрочки `429`/`503` по конкретному `origin`, не блокируя SoundCloud после задержки VK/Яндекса.

### 10.2. Подтверждённые проблемы SoundCloud
1. **Ошибка компиляции Android Lint (`AUD-019`):** Внедрение `canonicalHlsManifest` (`DownloadStorage.kt:72-85`) внесло вызов `@UnstableApi` метода `UriUtil.resolveToUri` на строке `73` без `@UnstableApi` / `@OptIn(UnstableApi::class)`, из-за чего `:app:lintDebug` завершается с `EXIT_CODE=1`.
2. **Качество аудио (`AUD-009`):** При `AudioSettings.quality == "high"` всегда передаётся `preferHls = false` (`LibraryRepository.kt:301, 348`, `Sources.kt:228`), поэтому скачивается `sq` progressive (128 kbps MP3) вместо `hq` HLS (256 kbps AAC). Для `"standard"` `DownloadStorage.verifyVod` (`151-154`) выбирает минимальный битрейт, как для `"dataSaver"`.
3. **Механизм `client_id` (`AUD-010`, `AUD-011`, `AUD-059`):**
   - `clientId` хранится только в RAM; холодный `scrapeId()` скачивает до 3×8 МБ JS-бандлов (~16 МБ пиковых строковых аллокаций) в таймауте 12 с, что превышает бюджеты 2 с / 4 с / 5.5 с для сохранённых `ProviderMapping` и поисковых проб (`AUD-011`).
   - `SoundCloudClient.resolve(rendition)` (`Sources.kt:411-416`) при `401`/`403` не сбрасывает `clientId` и не повторяет запрос, а `downloadRetry` (`DownloadPolicy.kt:185`) не ретраит `SourceFailure(401/403)` (`AUD-010`).
4. **HLS-передача, истечение ссылок и верификация длинных миксов (`AUD-012`, `AUD-013`, `AUD-014`, `AUD-029`):**
   - `verifyAudio` для HLS жёстко ограничен 180 с и декодирует весь поток в PCM на `Looper.getMainLooper()`, что срывает 1–3-часовые миксы с последующей 4-кратной перезагрузкой (`AUD-012`, `AUD-015`).
   - Короткий финальный сегмент может сжать `toleranceUs` до 50 мс (`AUD-029`).
   - Истечение подписанного URL в середине передачи (`401`/`403`) ограничено 1 попыткой (`attempt == 0`) и переключается на другого кандидата со сбросом сегментов через `storage.prune` вместо перерезолва того же `rendition` (`AUD-013`).
   - При обрыве сети (`IOException`) `canTryAnotherDownloadCandidate` перебирает до 6 других вариантов/кандидатов и удаляет `ProviderMapping` в Room вместо паузы в `WorkManager` (`AUD-014`).
5. **Метаданные и ранжирование (`AUD-026`, `AUD-027`, `AUD-028`):** `parseTrack` оставляет мини-обложки `-large` (100×100) вместо `-t500x500`; `CatalogMatcher.artistNames` не делит фиты по `&`/`feat.`/`ft.`; омоним-трек SoundCloud (`reliability = 4`) обгоняет верифицированного артиста (`3`) в «Лучшем результате».

---

## 11. Анализ остальных платформ и межплатформенного взаимодействия (P1 / P2)

### 11.1. Сводная матрица всех 11 источников в проекте

| Источник | Приоритет | Режим доступа | Скачивание (`canDownloadTrack`) | Формат потока | Ключевые проблемы и статус |
|---|---|---|---|---|---|
| **YouTube / YTM** | P0 | Guest (`ANDROID_MUSIC` / `WEB_REMIX`) | Сломано без SC/кэша (`AUD-001`) | Progressive `webm`/`mp4` | Нет прямого резолва в `resolveDownload`, нет `StreamCache.invalidate`, профильный рассинхрон (`AUD-001`, `002`, `004`–`008`). |
| **SoundCloud** | P0 | Guest (JS-скрап `client_id`) | Работает (основной fallback) | Progressive MP3 (`sq`), HLS AAC (`hq`) | `sq` вместо `hq`, нет refresh в `resolve(rendition)`, 180с HLS `verifyAudio`, бюджеты 2–4с (`AUD-009`–`014`, `027`). |
| **Яндекс Музыка** | P1 | Auth (OAuth) + Guest | Работает + fallback в SC | MP3 (`audio/mpeg`) | Подкасты/безартистные треки валят плейлист/избранное (`AUD-017`); гость без подписи и без 2-го битрейта (`AUD-031`); ключ `StreamCache` (`AUD-032`). *(>64 КБ ID3v2 исправлено).* |
| **VK Музыка** | P1 | Guest (`al_audio.php` + HTML) | Работает + fallback в SC | MP3 и HLS (`*.vkuseraudio.net`) | `reloadKeys` только в RAM + затирание `pageUrl` -> таймаут 5с на больших плейлистах после рестарта; глотание `403`/`429` (`AUD-030`). |
| **LMusic** | P1 | Guest (HTML + `/api/stream/{id}`) | Прямое (без fallback) | MP3 (`audio/mpeg`) | Таймаут 4с не ретраится, нет fallback (`AUD-035`); `MediaUrlPolicy` режет CDN-редиректы и query (`AUD-053`). |
| **Spotify** | P2 (каталог) | Auth (PKCE) + Guest (embed) | Только кросс-матч (`needsMatch`) | Своего аудио нет | При скачивании ищет только SC (без YouTube, `AUD-001`); коллекции >1000 падают (`AUD-062`); теряет фиты (`AUD-026`). |
| **iTunes / Apple** | P2 (метаданные) | Guest (`itunes.apple.com`) | Как `"spotify"` (кросс-матч) | Своего аудио нет (30с preview игнорируется) | Сохраняется под `source = "spotify"` (`sourceId = "itunes_..."`), смешивается со Spotify в `SmartRules` (`AUD-033`). |
| **Deezer** | P2 (каталог) | Guest (`api.deezer.com`) | Только кросс-матч (`needsMatch`) | Своего аудио нет (30с preview игнорируется) | HTTP 200 `QuotaException` не ставит cooldown (`AUD-023`); скачивает только через SC (`AUD-001`); теряет фиты (`AUD-026`). |
| **Hitmos** | P2 (поиск) | Guest (HTML `rus.hitmos.fm`) | Нет (`externalOnly = true`) | Нет (открывает браузер) | Только внешний переход; при `durationMs <= 0` не дедуплицируется (`AUD-034`). |
| **Локальные файлы** | P1/P2 | MediaStore + SAF (`content://`) | Нет (уже на устройстве) | Локальный URI | Метка `local` в поиске (`AUD-033`), сброс порядка альбома и $O(N^2)$ `OFFSET`-скан (`AUD-046`). |
| **Last.fm** | P2 (подсказки) | Guest (`audioscrobbler.com`) | Нет (`DiscoveryHint`) | Своего аудио нет | Используется только в `RiffDiscoveryEngine`. |

### 11.2. Несогласованность 4 матриц fallback и проблемы сопоставления (`CatalogMatcher`, `SmartSearchRanker`)
В проекте действуют 4 разные схемы маршрутизации (`AUD-060`):
1. **Воспроизведение (`LibraryRepository.playbackResolutionAttempts`, `114-145`):** `spotify`/`deezer` -> `["youtube", "soundcloud"]`; `yandex` -> `["yandex", "soundcloud", "youtube", "lmusic"]`; `vk` -> `["vk", "youtube", "soundcloud"]`; `lmusic` -> только `lmusic`.
2. **Скачивание (`LibraryRepository.resolveDownload`, `323-418`):** `vk`/`yandex` (1 попытка) -> только SoundCloud + пассивный RAM-кэш YouTube; `youtube`/`spotify`/`deezer` -> только SoundCloud + пассивный RAM-кэш YouTube; `lmusic` -> только `lmusic`.
3. **Импорт плейлистов и браузер каталога (`CatalogImportController` `291-299`, `ConnectionsViewModel` `558-569`):** `spotify`/`deezer` -> `["soundcloud", "youtube"]` (инвертированный порядок!), `vk` -> `["vk", "soundcloud", "youtube", "lmusic"]`. При `401`/`403`/`429` от SoundCloud `CatalogMatcher.resolve` обрывает цикл, не доходя до YouTube (`AUD-023`).
4. **Сопоставление и поиск:** `CatalogMatcher` не делит соавторов по `&`/`feat.`/`ft.`, пропускает суффиксы в `recordingQueries`, имеет более широкий допуск длительности (±max(8s, 4%)), чем постобработка `audioDurationDefect` (-max(5s, 5%), `AUD-015`), и слеп при `durationMs == 0` (`AUD-022`, `AUD-026`). `SmartSearchRanker` отсекает опечатки в запросах с суффиксами (`AUD-018`), `"!!!"` (`AUD-048`) и не сворачивает `'ё'` в `SmartRules` (`AUD-048`).

---

## 12. Анализ общей инфраструктуры скачивания

### 12.1. Очередь `WorkManager`, блокировки и машина состояний
- **Конкуренция воркеров (`AUD-003`):** Массовый запуск через `forEach { downloads.download(it) }` создаёт до 20 одновременных `TrackDownloadWorker`, 18 из которых стоят на `Semaphore(2)` до `setForeground()`. При `targetSdk = 37` длительное удержание `FOREGROUND_SERVICE_TYPE_DATA_SYNC` (усугублённое 4× повторами `AUD-015`) грозит исчерпанием 6-часовой суточной квоты `dataSync` на Android 15+ (`AUD-044`).
- **Блокировки и очистка:** Иерархия `commandLock -> trackLock -> offlineReads.withRemoval -> LibraryWrites.lock` и `exportSlot -> trackLock` соблюдена без deadlock, но `commandLocks`/`trackLocks` растут без очистки, а `pauseAll()`/`reconcile()` сканируют все строки, включая `"complete"` (`AUD-063`).
- **Удаление загрузок (`AUD-016`) и библиотека (`AUD-037`):** `DownloadsViewModel.removeDownload` блокируется при недоступном `PlaybackService` (`awaitController()`), а неудачные/отменённые загрузки из поиска оставляют осиротевшие строки в `tracks` из-за преждевременного `prepareDownload`.

### 12.2. Сетевая устойчивость, проверка целостности, экспорт и безопасность
- **Сеть и повторы:**
  - `ProgressiveDownloadHttp` допускает гонку отмены в `joinRanges` и жёстко режет короткие `206` при `start == 0` без сильного валидатора (`AUD-020`).
  - При потере сети (`IOException`) на SoundCloud воркер перебирает альтернативных кандидатов и удаляет `ProviderMapping` (`AUD-014`).
  - Общий счётчик `retryAttempts` сжигает единственный шанс `401`/`403` после отсрочки `429`/`503` (`AUD-038`).
  - `STALL_TIMEOUT_MS = 60_000L` сбрасывается при любом 1 байте прогресса (при медленном trickling >1 байт/мин загрузка не ограничена общим таймаутом).
- **Верификация аудио и производительность:**
  - `verifyDecodedAudio` (`HlsAudioVerification.kt:33, 67`) декодирует весь трек на `Looper.getMainLooper()`, что фризит UI и срывает HLS >45–90 мин на лимите 180 с (`AUD-012`).
  - В `TrackDownloadWorker.transferAsset` отсутствует финальный `99%` flush (`AUD-036`), а `StatFs` вызывается без троттлинга (`AUD-042`). При возобновлении с паузы `Downloads.enqueue` сбрасывает `total`/`percent` в `-1` (`AUD-041`).
- **Экспорт в M4A и тегирование (`AudioFileExporter`, `AudioFileTags`, `ExportAudioWorker`):**
  - Повторный экспорт создаёт дубликаты `(1).m4a`, а офлайн-экспорт теряет обложку из кэша Coil (`AUD-039`).
  - `ExportAudioWorker` выводит сырые `error.message` и крутится в `Result.retry()` без ограничения попыток после 8-минутного ожидания (`AUD-040`), принудительно перекодирует AAC->AAC (`AUD-043`) и может резать суррогатные пары UTF-16 (`AUD-057`).
- **Безопасность токенов и изоляция кэшей:**
  - Хранение OAuth-токенов в `SecureProviderStore` (`noBackupFilesDir/provider-secrets/`) защищено шифрованием `AndroidKeyStore` (4/4 теста `SecureProviderStoreTest` пройдены на эмуляторе).
  - `MediaUrlPolicy` и `MediaRedirectInterceptor` защищают от SSRF и утечки заголовков между провайдерами (кроме `acceptsAnySource` на входе `fetchHls`, `AUD-053`).
  - `audioCache` (`cacheDir/audio`) и `DownloadStorage.cache` (`filesDir/offline-media`) используют раздельные `SimpleCache`, но делят один `StandaloneDatabaseProvider` (`NeDotifyApp.kt:29`, `AUD-063`).

---

## 13. Результаты тестирования

### 13.1. Фактические прогоны сборок, unit-тестов, Lint и эмулятора

1. **JVM Unit-тесты (`:app:testDebugUnitTest`):**
   - Выполнен принудительный некэшируемый прогон:
     ```powershell
     powershell -ExecutionPolicy Bypass -File "c:\Users\Артур\NeDotify\NeDotify_Android\tools\run-unit-tests.ps1" -Tasks ":app:testDebugUnitTest" -Summarize -RerunTasks
     ```
   - **Результат:** `EXIT_CODE=0`, `BUILD SUCCESSFUL in 2m 35s` (`155.78s`, `26 actionable tasks: 26 executed`), лог `C:\Temp\nedotify-875BE1BD0C\gradle-16296-180740.log`.
   - **Итоговая сводка (verbatim):** `TEST_SUMMARY files=115 tests=871 failures=0 errors=0 skipped=0`.
   - **Исключение:** `app/build.gradle:112-114` исключает `**/LiveProviderProbeTest*` без флага `-PliveProviderProbes=true` (и `NEDOTIFY_LIVE_PROBES=1`).
   - **Ключевые XML-сводки целевых пакетов (все PASS):**
     - `DownloadWorkerContractTest`: `8` тестов (`0.003s`) — **4 статические проверки `String.indexOf` по исходнику `TrackDownloadWorker.kt`** + 4 unit-проверки чистых функций (`audioDurationDefect`, `canTryAnotherDownloadCandidate`, `canContinueDownload`). **`TrackDownloadWorker.doWork()` не запускается.**
     - `DownloadCancellationTest`: `3/3` (`0.022s`); `DownloadGateTest`: `2/2` (`0.256s`); `DownloadKeysTest`: `5/5` (`0.006s`); `DownloadPolicyTest`: `16/16` (`0.022s`); `ForegroundFailureTest`: `3/3` (`0.003s`); `MediaResponseStatusTest` (`downloads.MediaStatusTest` и `data.MediaStatusTest`): `4/4` + `4/4`; `ProgressiveDownloadHttpTest`: `8/8` (`0.048s`); `SignedUrlExpiryTest`: `4/4`; `SoundCloudFormatTest`: `7/7`; `SoundCloudSingleFlightTest`: `2/2`; `YouTubeMetadataTest`: `4/4`; `CatalogMatcherRegressionTest`: `8/8`; `ResolutionCascadeTest`: `11/11`; `StreamCacheTest`: `11/11`; `MediaUrlPolicyTest`: `14/14`; `MediaHttpTest`: `14/14`; `SourceContractTest`: `4/4`; `ExtraTrackSourcesTest`: `3/3`; `CatalogProvidersTest`: `11/11`; `VkPlaylistClientTest`: `6/6`; `ProviderConnectionsTest`: `47/47`; `SmartSearchRankerTest`: `8/8`; `MusicSearchTest`: `8/8`.

2. **Android Lint (`:app:lintDebug`):**
   - Команда:
     ```powershell
     powershell -ExecutionPolicy Bypass -File "c:\Users\Артур\NeDotify\NeDotify_Android\tools\run-unit-tests.ps1" -Tasks ":app:lintDebug" -RerunTasks
     ```
   - **Результат:** `EXIT_CODE=1`, `BUILD FAILED in 4m 38s` (`278.67s`, `28 actionable tasks: 28 executed`), отчёт `lint-results-debug.txt`: **`1 error, 14 warnings`**.
   - **Ошибка, блокирующая Lint (`AUD-019`):** `app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt:73`: `UnsafeOptInUsageError` (вызов `@UnstableApi UriUtil.resolveToUri` внутри `canonicalHlsManifest` без `@UnstableApi` / `@OptIn(UnstableApi::class)`).

3. **Инструментальные тесты на эмуляторе `emulator-5592` (Android API 36, `x86_64`, `IsolatedAndroidTestRunner`):**
   - **Пакетный прогон 15 классов (с моками / локальными ассетами / SQLite):**
     `adb -s emulator-5592 shell am instrument -w -e class "..." ru.nedotify.app.debug.test/ru.nedotify.app.testing.IsolatedAndroidTestRunner` -> `EXIT_CODE=0`, `Time: 82.135`, **`OK (110 tests)`**, из которых **`106` реально выполнено** + **`4` пропущено через `Assume.assumeTrue(...)`**:
     - `GuestDownloadTest` (17 выполнено с `fakeNetwork` + 3 live пропущено), `DownloadStorageTest` (21 выполнено с реальным `SimpleCache`/`HlsDownloader`/`ProgressiveDownloader`/`ExoPlayerAssetLoader` на `.aac`/`.m4a`/WAV), `CatalogPlaybackFallbackTest` (7), `DownloadRetryDeferralTest` (4 — `Downloads.deferRetry` + `WorkManagerTestInitHelper`, без запуска `TrackDownloadWorker.doWork()`), `AudioFileExporterTest` (1 — реальный `Transformer` + теги + `MediaStore`), `DownloadMigrationTest` (1), `YandexAudioDurationTest` (5), `SecureProviderStoreTest` (4), `SmartSearchProviderIntegrationTest` (6 + 1 skipped), `LibraryDatabaseTest` (7), `LibraryMigrationV4Test` (3), `PlaybackSourcesTest` (6), `DualDeckRegressionTest` (12), `PlaybackGateWiringTest` (6), `RunnerIsolationTest` (3).
   - **Живой сетевой прогон `GuestDownloadTest` (`-r -e liveGuestDownload true -e liveGuestPlayback true -e liveViolet true`):**
     `EXIT_CODE=0`, `Time: 100.987`, **`OK (3 tests)`** (`INSTRUMENTATION_STATUS_CODE: 0` для всех 3 тестов):
     1. `liveYouTubeRecordingCanPlayFromSoundCloudWithoutAnAccount` — PASS
     2. `liveVioletCanPlayFromSoundCloudWithoutAnAccount` — PASS
     3. `livePublicReleaseDownloadsAndValidatesWithoutAnAccount` — PASS
     - **Verbatim logcat:** `12-06 15:09:15.238  5947  5963 I System.out: Guest download verified via SoundCloud, 4794284 bytes.`
     - **Важное ограничение:** этот живой тест вызывает `repository.resolveForDownload` и `DownloadStorage` напрямую (`GuestDownloadTest.kt:378-390`), **обходя `Downloads.enqueue`, `WorkManager`, `TrackDownloadWorker.doWork()` и `Semaphore(2)`**, и все 3 теста разрешились через SoundCloud (`youtubeCalls == 0`).

4. **Критический пробел тестирования:** В проекте полностью отсутствуют рантайм-тесты (через `TestListenableWorkerBuilder` или реальный `WorkManager`), исполняющие `TrackDownloadWorker.doWork()` и `RemoveDownloadWorker.doWork()`.

### 13.2. Матрица проверки 18 обязательных сценариев (`ORIGINAL_REQUEST.md` § R3)

| № | Сценарий | Эмулятор (живая сеть) | Эмулятор (моки / локальные ассеты) | JVM Unit-тесты / фикстуры | Проверка чтением кода и выявленные пробелы |
|---|---|---|---|---|---|
| **1** | Одиночное скачивание трека | **Частично**: `GuestDownloadTest#livePublicRelease...` PASS (`4,794,284` байт через SoundCloud CDN + `verifyAudio`). Обходит `WorkManager`/`TrackDownloadWorker`. | `GuestDownloadTest` (17 тестов), `DownloadStorageTest` (21 тест), `AudioFileExporterTest` (1 тест). | `DownloadWorkerContractTest` (статический `indexOf`), `SoundCloudFormatTest`, `VkPlaylistClientTest`. | Полная цепочка `Downloads.enqueue` -> `TrackDownloadWorker` проверена кодом (`AUD-001` для YouTube, `AUD-009` `sq` вместо `hq`). Живые YouTube/VK/Яндекс/LMusic не гонялись. |
| **2** | Одновременное скачивание 5, 10 и 20 треков | Не проверялось. | Не проверялось. | `DownloadGateTest` (2 теста), `DownloadCancellationTest` (2 теста), `SoundCloudSingleFlightTest` (2 теста). | Кодом выявлен **`AUD-003` (Critical)**: `forEach` запускает до 20 воркеров на `Semaphore(2)` до `setForeground()`. |
| **3** | Скачивание большого плейлиста | Не проверялось. | `LibraryDatabaseTest#batchRefresh...` (1101 строка БД, без загрузки). | `CatalogMatcherRegressionTest`, `ProviderConnectionsTest`. | Кодом: `LibraryScreen.kt:97,138,176` шлёт `forEach`, вызывая `AUD-003`; ВК после рестарта не укладывается в 5 с (`AUD-030`). |
| **4** | Потеря интернета во время загрузки | Не проверялось. | `DownloadStorageTest#hlsResumesAfterSigningUrlAgain...`, `CatalogPlaybackFallbackTest`, `DownloadRetryDeferralTest`. | `DownloadPolicyTest` (`IOException` -> `downloadRetry=true`), `DownloadWorkerContractTest`. | Кодом выявлен **`AUD-014` (High)**: обрыв `IOException` на SoundCloud перебирает кандидатов и удаляет `ProviderMapping` вместо паузы. |
| **5** | Медленное и нестабильное соединение | Не проверялось. | `GuestDownloadTest#coldDownloadFindsPublisher...` (6.2 с sleep), `DownloadStorageTest#progressiveResumeJoinsShortResponses...` (16 КБ чанки). | `ProgressiveDownloadHttpTest`, `MediaHttpTest` (`callTimeout=0`, `readTimeout=20s`). | Кодом: `STALL_TIMEOUT_MS=60s` не ловит медленный trickling >1 байт/мин; `AUD-011` ложно срывает `ProviderMapping` (2–4с < 12с); `AUD-020`. |
| **6** | Отмена скачивания на разных этапах | Не проверялось. | `DownloadRetryDeferralTest#deferRetryHandlesBenignConcurrentChanges...`, `PlaybackSourcesTest#offlineDetachAcknowledgment...`. | `DownloadCancellationTest` (3 теста на `OfflineReadLeases`, `DownloadCommandLocks`, `awaitDownload`). | Кодом выявлены **`AUD-016` (High)** (блокировка удаления при отключённом `PlaybackService`) и гонка `joinRanges.close()` (`AUD-020`). |
| **7** | Повторное скачивание одного трека | Не проверялось. | `DownloadStorageTest` (`hlsResumes...`, `progressiveResumeKeeps...`, `RejectsChangedAudio...`), `GuestDownloadTest`. | `DownloadKeysTest`, `ProgressiveDownloadHttpTest`. | Кодом: `canScheduleDownload` блокирует повторы; выявлены сброс `total`/`percent` в `-1` (`AUD-041`) и дубликаты `(1).m4a` (`AUD-039`). |
| **8** | Истечение ссылки во время загрузки | Не проверялось. | `GuestDownloadTest#expiredSoundCloudUrl...`, `DownloadStorageTest#signedHlsKeyAndInitializationUrls...`, `hlsResumes...`. | `SignedUrlExpiryTest` (4), `MediaStatusTest` (4), `DownloadPolicyTest`, `DownloadKeysTest`. | Кодом выявлены **`AUD-002` (High)** (нет `StreamCache.invalidate`), **`AUD-010`**, **`AUD-013`** (лимит 1 retry на 401/403) и **`AUD-038`**. |
| **9** | Закрытие приложения во время скачивания | Не проверялось. | Не проверялось (`IsolatedAndroidTestRunner` не стартует `NeDotifyApp`). | `ForegroundFailureTest` (3 теста на `ForegroundServiceStartNotAllowedException`). | Кодом: ожидающие воркеры (слоты 3–20) не имеют `setForeground()`, в памяти теряются `StreamCache` (`AUD-001`), `clientId` (`AUD-011`) и `reloadKeys` (`AUD-030`). |
| **10** | Перезапуск приложения | Не проверялось. | `DownloadMigrationTest` (v1->v2), `LibraryMigrationV4Test` (v3->v4->v5), `SecureProviderStoreTest` (4). | `ProviderConnectionsTest` (сохранение OAuth-состояния). | Кодом: `Downloads.reconcile()` + `removeOrphanPackages()` восстанавливают Room/диск, но обходят даже `"complete"` (`AUD-063`). |
| **11** | Недостаток свободного места | Не проверялось. | Не проверялось (нет инъекции `ENOSPC`). | `DownloadPolicyTest` (`isDiskFull`, `freeSpaceSufficient`, `canContinueDownload`), `DownloadWorkerContractTest`. | Кодом: `MIN_FREE_BYTES=64MB`, резерв `32MB`, fail-closed при `null`; выявлен частый `StatFs` (`AUD-042`) и удержание failed-кэша (`AUD-063`). |
| **12** | Повреждённый ответ сервера | Не проверялось. | `DownloadStorageTest` (`IntactContainerAndCorruptAudio`, `brokenHlsTail`, `manifestSizeIsBounded`), `YandexAudioDurationTest`. | `SoundCloudFormatTest`, `ExtraTrackSourcesTest` (`<html>` под видом аудио), `CatalogProvidersTest`, `ProviderConnectionsTest`. | Кодом: HTML `200 OK` / несоответствие длительности оборачиваются в `InvalidDownloadedAudio` и скачиваются **4 раза** (`AUD-015`). |
| **13** | Скачивание треков с одинаковыми названиями | Не проверялось. | `DownloadStorageTest#orphanCleanup...` (ключи по `SHA-256(trackId)`), `AudioFileExporterTest`. | `DownloadKeysTest` (`../CON` + изоляция по `trackId`), `SmartSearchRankerTest`, `MusicSearchTest`. | Кодом: кэш `offline-media` не конфликтует, но при экспорте M4A совпадение `Artist - Title` (или 38 символов) плодит `(1).m4a` (`AUD-039`). |
| **14** | Скачивание длинных аудиозаписей | Не проверялось. | Не проверялось (в ассетах только короткие 1–4с тоны). | `DownloadPolicyTest` (`MAX_DOWNLOAD_BYTES = 512 MiB`), `DownloadWorkerContractTest`. | Кодом выявлен **`AUD-012` (High)**: потолок 180 с для HLS `verifyAudio` + декодирование на `MainLooper`, а также `AUD-013` и `AUD-043`. |
| **15** | Одновременное воспроизведение и скачивание | Не проверялось одновременно (в live-тесте шли раздельно). | `PlaybackSourcesTest` (`offlineDetachAcknowledgment`), `DualDeckRegressionTest`, `LibraryDatabaseTest`. | `DownloadCancellationTest#diskRemovalWaitsForLoaderClose...`. | Кодом: раздельные `SimpleCache` + `OfflineReadLeases` работают корректно, но `verifyDecodedAudio` грузит `MainLooper` (`AUD-012`). |
| **16** | Недоступность основного и резервного источников | Не проверялось (live-тест прошёл через SoundCloud). | `GuestDownloadTest#aRemixDoesNotReplace...`, `onlyRemixes...`, `CatalogPlaybackFallbackTest`, `DownloadRetryDeferralTest`. | `SourceContractTest`, `ResolutionCascadeTest` (11). | Кодом: `AUD-001` отключает YouTube; `AUD-023` стопорит `CatalogMatcher` на 429 SC; `AUD-037` оставляет трек в `tracks`. |
| **17** | Многократное быстрое нажатие кнопки | Не проверялось. | Не проверялось Compose UI-тестом. | `DownloadCancellationTest#waitingForOneTrackCannotBlockCommandsForAnotherTrack`. | Кодом: `commandLock(track.id)` + `canScheduleDownload` дедуплицируют постановку; повторный экспорт после успеха плодит `(1).m4a` (`AUD-039`). |
| **18** | Файл неправильного формата или 0 байт | Не проверялось. | `DownloadStorageTest` (`emptyVod`, `multivariantWithoutMedia`, `CorruptAudio`), `GuestDownloadTest` (пустой SAF-файл). | `DownloadPolicyTest` (`downloadCompletion(null, 0)`), `ExtraTrackSourcesTest` (HTML вместо MP3). | Кодом: 0 байт и не-аудио отклоняются, но попадают под 4-кратную перезагрузку (`AUD-015`); при `sampleRate=0` возможен `ArithmeticException` (`AUD-052`). |

---

## 14. Проблемы производительности

1. **Холостой простой 18–30 секунд перед использованием готового `StreamCache` (`AUD-008`):** При скачивании воспроизводимого YouTube-трека `resolveDownload` сперва тратит время на холодный скрап и поиск в SoundCloud вместо мгновенного чтения `streams.fresh(...)`.
2. **4-кратная перекачка и 4-кратное полное декодирование на детерминированных ошибках (`AUD-015`):** При `audioDurationDefect` или HTML с `200 OK` файл 4 раза полностью скачивается, декодируется в PCM и удаляется.
3. **Полное PCM-декодирование на главном потоке UI (`AUD-012`):** `ExoPlayerAssetLoader` в `verifyDecodedAudio` работает на `Looper.getMainLooper()`, конкурируя с отрисовкой Compose при одновременной проверке 2 треков или длинных миксов.
4. **Двойное перекодирование в `AudioFileExporter` (`AUD-043`):** После полного декодирования в `verifyDecodedAudio` экспорт заново декодирует и перекодирует даже уже готовый AAC/M4A через `Transformer` на `Main.immediate`.
5. **Неограниченный `StatFs` в горячем цикле (`AUD-042`):** Вызов `storage.freeBytes()` (`statvfs`) на каждые 8–32 КБ данных вне 750 мс троттлинга.
6. **Холодный скрап до 24 МБ JS в строках (`AUD-059`):** При каждом рестарте приложения SoundCloud скачивает HTML + до 3×8 МБ бандлов в `ByteArrayOutputStream` -> `String` (~16 МБ пик heap) вместо дискового кэша `client_id` или потокового поиска; секции поиска SoundCloud сериализованы за `Semaphore(1)`.
7. **Повторный `SHA-256(trackId)` на каждый сегмент HLS и линейный перебор `SimpleCache.keys` (`AUD-056`):** Лишние вычисления и аллокации на длинных HLS-треках.
8. **$O(N^2)$ постраничный скан `LIMIT 500 OFFSET` + `MediaMetadataRetriever` в `MusicCatalogRepository` (`AUD-046`):** Замедление локальных альбомов на крупных библиотеках.
9. **Поштучная пересортировка поиска (`AUD-055`):** `publishAvailableSearchHits` вызывает `ranker.rank` и перекомпозицию UI на каждую завершённую пробу отдельно.
10. **Последовательные IPC-обходы в `pauseAll()` и `reconcile()` (`AUD-063`):** Перебор всех записей таблицы, включая `"complete"`, на старте и при переключении офлайн-режима.

---

## 15. Архитектурные рекомендации

1. **Перестроить очередь скачивания поверх Room и устранить шторм из 20 воркеров (`AUD-003`, `AUD-044`):** Заменить цикл `forEach` и `Semaphore(2)` внутри `TrackDownloadWorker` на пакетный `Downloads.enqueueAll` и 1–2 воркера-диспетчера очереди, выбирающих задачи из Room и мгновенно переходящих в `setForeground()` на активную пачку; оценить `UserInitiatedDataTransfer` для Android 14+.
2. **Ввести единую декларативную политику маршрутизации `DownloadAndPlaybackPolicy` (`AUD-001`, `AUD-023`, `AUD-060`):** Согласовать fallback-цепочки для поиска, каталога, воспроизведения и скачивания; добавить контролируемый YouTube-fallback (`youtube.resolve` / `youtube.search`) после обновления `YouTubeMediaClient` (профили `ANDROID_VR`/`IOS`/Chrome, `visitorData`, отсев live/`isAutoDubbed`, `AUD-004`, `AUD-006`, `AUD-007`, `AUD-058`).
3. **Разделить классы ошибок и счётчики повторов (`AUD-002`, `AUD-010`, `AUD-013`, `AUD-014`, `AUD-015`, `AUD-038`):**
   - Инвалидировать `StreamCache` при `401`/`403` на кэшированном YouTube URL.
   - Не переключать SoundCloud-кандидатов и не удалять `ProviderMapping` при сетевом обрыве `IOException` (передавать управление `WorkManager.Result.retry()`).
   - Отделить детерминированные дефекты (`audioDurationDefect`, non-audio `200 OK`) от транзиентных (без 4× retry воркера) и выровнять допуски `CatalogMatcher`.
   - Изолировать лимит перерезолва истёкших подписей `401`/`403` при росте прогресса от счётчика отсрочек `429`/`503`.
4. **Вынести верификацию с Main Looper и масштабировать HLS-бюджет (`AUD-012`, `AUD-029`):** Перенести `ExoPlayerAssetLoader` на фоновый `HandlerThread`, масштабировать таймаут HLS пропорционально `hls.durationUs` и считать `toleranceUs` по медиане сегментов (не <250–500 мс).
5. **Исправить SoundCloud `client_id` и качество `hq` (`AUD-009`, `AUD-010`, `AUD-011`, `AUD-059`):** При `quality == "high"` предпочитать `hq` HLS (после починки `AUD-012`/`013`), перенести логику сброса `client_id` в `resolve(rendition)`, выделить `18_000L` мс для холодных `ProviderMapping` и кэшировать `client_id` на диск с потоковым скрапингом.
6. **Оптимизировать `DownloadStorage`, `ProgressiveDownloadHttp` и `AudioFileExporter` (`AUD-016`, `AUD-019`, `AUD-020`, `AUD-039`, `AUD-040`, `AUD-043`):**
   - Пометить `canonicalHlsManifest` аннотацией `@OptIn(UnstableApi::class)` (`AUD-019`).
   - Синхронизировать `joinRanges` (`AUD-020`) и канонизировать `googlevideo.com` в `MediaIdentity` (`AUD-021`).
   - Отвязать удаление загрузок от обязательного `MediaController` (`AUD-016`).
   - Добавить remux-режим в `AudioFileExporter` для AAC, офлайн-обложки из дискового кэша Coil, дедупликацию `MediaStore` и лимит/маппинг ошибок в `ExportAudioWorker`.
7. **Декомпозировать `LibraryRepository` и общие утилиты (`AUD-061`, `AUD-062`, `AUD-063`):** Вынести `StreamResolutionCoordinator`, объединить 4 парсера/маппера, фильтровать `pauseAll()`/`reconcile()` в SQL и разделить `StandaloneDatabaseProvider` между `audioCache` и `offline-media`.

---

## 16. Приоритетный план исправлений

### Фаза P0 — Блокеры сборки, работоспособности и стабильности (обязательно до любого релиза)
1. **`AUD-019`** (`DownloadStorage.kt:73`): добавить `@OptIn(UnstableApi::class)` на `canonicalHlsManifest` — немедленно разблокирует `:app:lintDebug`.
2. **`AUD-003`** (`Downloads.kt`, `TrackDownloadWorker.kt`, `LibraryScreen.kt`, `HomeScreen.kt`): внедрить `Downloads.enqueueAll` и диспетчер очереди на 1–2 воркера с немедленным `setForeground()` вместо 20 конкурирующих воркеров на `Semaphore(2)`.
3. **`AUD-004` + `AUD-006` + `AUD-007` -> `AUD-001` + `AUD-002` + `AUD-008`**:
   - Согласовать профиль заголовков/клиентов InnerTube (`visitorData`, fallback-клиенты, отсев live и `isAutoDubbed`, нормализация `"Композиция"`/`"Видео"` в `AUD-005`).
   - Добавить `streams.invalidate(key)` при 401/403 на кэшированном YouTube URL (`AUD-002`), проверять свежий кэш до холодного скрапа SC (`AUD-008`) и включить контролируемый YouTube-fallback в `resolveDownload` (`AUD-001`) с обновлением `GuestDownloadTest`.

### Фаза P1 — Критичная надёжность SoundCloud, сетей и инфраструктуры (для стабильной беты/релиза)
4. **`AUD-012` + `AUD-029` + `AUD-052`**: перенести `verifyDecodedAudio` на фоновый `HandlerThread`, масштабировать HLS-таймаут от `hls.durationUs` и исправить `toleranceUs` + проверки `sampleRate`/`frameSize > 0`.
5. **`AUD-010` + `AUD-011` + `AUD-013` + `AUD-009`**: добавить `clientId`-refresh в `resolve(rendition)`, холодные 18с бюджеты для `ProviderMapping`, перерезолв `rendition` при 401/403 с прогрессом и (после стабилизации HLS) включить `hq` HLS при `quality == "high"`.
6. **`AUD-014` + `AUD-015` + `AUD-038`**: отделить сетевые `IOException` от смены кандидатов/удаления `ProviderMapping`, убрать 4× retry при `audioDurationDefect`/non-audio, выровнять допуски `CatalogMatcher` и разделить счётчики `429/503` и `401/403`.
7. **`AUD-016` + `AUD-017` + `AUD-018`**: отвязать удаление загрузок от обязательного `MediaController`, исправить падение плейлистов/избранного Яндекса на подкастах и исправить порог `labels`/fuzzy в `SmartSearchRanker`.

### Фаза P2 — Средняя серьёзность, производительность и UX-согласованность
8. **Транспорт и кэш:** `AUD-020` (блокировка `joinRanges` + `206` при `start==0`), `AUD-021` (`MediaIdentity` для `googlevideo.com`), `AUD-042` (троттлинг `StatFs`), `AUD-056` (предвычисление `downloadPrefix`).
9. **Прочие источники:** `AUD-030` (VK `403`/`429` + `access_key`/бюджет), `AUD-031` + `AUD-032` (Яндекс guest signing/битрейты + `StreamCache` scope), `AUD-023` (каскад `CatalogMatcher` + Deezer `QuotaException`), `AUD-035` + `AUD-053` (LMusic `withinBudget`/CDN), `AUD-026` + `AUD-027` + `AUD-028` + `AUD-022` + `AUD-024`.
10. **Экспорт, библиотека и UI:** `AUD-036` (`99%` перед `verifyAudio`), `AUD-037` (очистка неподтверждённых `tracks`), `AUD-039` + `AUD-040` + `AUD-043` (дубликаты MediaStore, офлайн-обложки, лимит `ExportAudioWorker`, AAC remux), `AUD-041` (сохранение прогресса при паузе и статусы в `TrackRow`), `AUD-045`–`AUD-048`.

### Фаза P3 — Технический долг и тестовое покрытие
11. **Рефакторинг и тесты:** `AUD-058`–`AUD-063` (декомпозиция `LibraryRepository`/`Sources.kt`, персистентный `client_id` с потоковым парсингом, единые утилиты, SQL-фильтрация `pauseAll`/`reconcile`, разделение `StandaloneDatabaseProvider`).
12. **Обязательные регрессионные тесты (устранение пробела из § 13):**
    - Написать реальные интеграционные тесты на `TestListenableWorkerBuilder` / `WorkManagerTestInitHelper`, исполняющие **`TrackDownloadWorker.doWork()`** и **`RemoveDownloadWorker.doWork()`** в рантайме (массовая очередь 20 треков, 401/403 с `StreamCache`, обрыв `IOException`, `audioDurationDefect`, `ENOSPC`, удаление при `controller == null`).
    - Заменить статические проверки `String.indexOf` в `DownloadWorkerContractTest` на поведенческие тесты.

---

## 17. Перечень непроверенных сценариев и ограничений аудита

В соответствии с требованиями `ORIGINAL_REQUEST.md` § R3 и фактическим протоколом верификации (`runtime_verification_report.md`) следующие сценарии и условия **не были воспроизведены в живом рантайме** в текущей среде аудита и требуют отдельного стенда / физического устройства:

1. **Отсутствие рантайм-исполнения `TrackDownloadWorker.doWork()` и `RemoveDownloadWorker.doWork()`:** все 110 инструментальных тестов и 3 живых теста `GuestDownloadTest` вызывают `LibraryRepository` / `DownloadStorage` / `Downloads.deferRetry` напрямую или в изолированных тестах; сквозная связка `Downloads.enqueue -> WorkManager -> TrackDownloadWorker -> Semaphore(2) -> Notification -> StatFs -> Room` в рантайме не запускалась (`DownloadWorkerContractTest` проверяет исходник через `String.indexOf`).
2. **Изоляция `IsolatedAndroidTestRunner`:** тестовый раннер не запускает `NeDotifyApp.onCreate()`, поэтому инициализация `Downloads.init` (`reconcile()`, `removeOrphanPackages()`, `pauseAll()` при старте в офлайне) и фоновая подписка `PlaybackService` на реальной БД приложения не проверялись на эмуляторе.
3. **Непроверенные живые источники скачивания:**
   - **YouTube (`googlevideo.com`):** в живом прогоне `GuestDownloadTest` все 3 теста разрешились через SoundCloud (`youtubeCalls == 0`), а `LiveProviderProbeTest` исключён сборкой по умолчанию (`app/build.gradle:112-114`). Живые ответы `/youtubei/v1/player` (включая `403`, `LOGIN_REQUIRED`, `isLive`, `isAutoDubbed`, `signatureCipher`) не тестировались по сети.
   - **VK Музыка, Яндекс Музыка (Auth и Guest), LMusic, авторизованный Spotify:** живые скачивания с реальными учётными записями, OAuth-токенами и реальными ответами серверов не проводились (только mock HTTP в JVM/`androidTest`).
4. **Сценарии масштаба и длительности (№ 2, 3, 14):** одновременное живое скачивание 5/10/20 треков и 100+ трековых плейлистов под лимитами `JobScheduler` и CDN-квотами, а также загрузка реальных 1–3-часовых HLS DJ-миксов SoundCloud (в ассетах эмулятора только короткие WAV/AAC/M4A 1–4 с).
5. **Сценарии деградации сети и ОС (№ 4, 5, 8, 9, 10, 11, 15, 16, 17):**
   - Живое отключение Wi-Fi / переключение на сотовую сеть, потеря связи в режиме полёта, искусственно задушенный канал 2G/3G с потерей пакетов (в т.ч. trickling <1 байт/с и реальный 429/403 в середине передачи).
   - Инъекция физического переполнения диска (`ENOSPC`) во время записи сегментов `SimpleCache`, Room и экспорта M4A.
   - Поведение при убийстве процесса из «Недавних», ограничениях энергосбережения OEM-оболочек (MIUI, OneUI, ColorOS) и исчерпании 6-часовой суточной квоты `dataSync` FGS на физических устройствах Android 14–16.
   - Стресс-тестирование UI Compose на быстрые многократные нажатия кнопки скачивания, интерактивную отмену на разных этапах и одновременный живой стриминг + скачивание/удаление/экспорт (включая проверку коллизии `(1).m4a` в реальном `MediaStore`).

---

## 18. Итоговая оценка готовности системы к стабильному релизу

### 18.1. Общий вердикт
**Статус готовности к стабильному релизу: НЕ ГОТОВА (требуется устранение дефектов P0 и P1 до выпуска).**  
Несмотря на сильную базовую проработку отдельных низкоуровневых узлов (канонизация HLS-сегментов `DownloadStorage`, защита от SSRF в `MediaUrlPolicy`, безопасное хранение секретов в `SecureProviderStore`, транзакционная целостность через `generation` в Room и `OfflineReadLeases`), система в текущем состоянии имеет **блокирующую ошибку Android Lint (`AUD-019`)**, **сломанный прямой путь скачивания YouTube и каталожных треков без копии на SoundCloud (`AUD-001`, `AUD-002`)**, **архитектурно нерабочую модель массовой очереди WorkManager (`AUD-003`)**, **срывы верификации длинных HLS-треков с декодированием на UI-потоке (`AUD-012`)** и **серию регрессионных циклов, сжигающих трафик и ломающих возобновление (`AUD-009`..`AUD-016`)**.

### 18.2. Оценки по 10-балльной шкале с обоснованием

| № | Критерий | Оценка (из 10) | Обоснование по результатам аудита |
|---|---|---:|---|
| **1** | **Надёжность** | **4 / 10** | Массовые загрузки срываются по таймаутам `JobScheduler` (`AUD-003`), YouTube/Spotify/Deezer не скачиваются без копии на SoundCloud (`AUD-001`), протухший YouTube `StreamCache` не инвалидируется (`AUD-002`), обрыв сети сносит `ProviderMapping` на SoundCloud (`AUD-014`), а длинные HLS-миксы падают по 180с таймауту с 4× перекачкой (`AUD-012`, `AUD-015`). Частично компенсируется рабочей HLS-докачкой (`DL-002` исправлен) и `OfflineReadLeases`. |
| **2** | **Произтельность** | **4 / 10** | Полное PCM-декодирование при проверке выполняется на `Looper.getMainLooper()` (`AUD-012`), `StreamCache` YouTube ждёт 18–30 с холодного скрапа SoundCloud (`AUD-008`), 4× перезагрузки на детерминированных дефектах (`AUD-015`), двойное перекодирование AAC->AAC в экспорте (`AUD-043`), нетроттленный `StatFs` на каждый буфер (`AUD-042`), 24 МБ JS-строк при старте (`AUD-059`) и $O(N^2)$ скан локальных альбомов (`AUD-046`). |
| **3** | **Стабильность** | **5 / 10** | Присутствует оптимистичная защита по `generation` в Room, `DownloadCancellationTest`/`DownloadStorageTest` (21/21) и `GuestDownloadTest` (3/3 live через SoundCloud), однако `:app:lintDebug` падает с ошибкой (`AUD-019`), `removeDownload` блокируется при отвалившемся `PlaybackService` (`AUD-016`), `ExportAudioWorker` может зацикливаться (`AUD-040`), а ключевые `TrackDownloadWorker.doWork()` / `RemoveDownloadWorker.doWork()` вообще не покрыты рантайм-тестами. |
| **4** | **Архитектура** | **4 / 10** | `LibraryRepository` разросся до 1062-строчного god-class (`AUD-062`), 4 расходящиеся таблицы маршрутизации источников (`AUD-060`), дублирование утилит (`AUD-061`), монолитный `Sources.kt` (`AUD-058`), троттлинг `WorkManager` через in-memory `Semaphore(2)` внутри запущенных воркеров (`AUD-003`) и общий `StandaloneDatabaseProvider` для disposables и постоянной медиатеки (`AUD-063`). |
| **5** | **Обработка ошибок** | **4 / 10** | Преждевременная запись в `tracks` оставляет мусор после сбоев (`AUD-037`), `AUD-015` повторяет 4× детерминированные ошибки, `AUD-014` путает сетевые обрывы с отказом кандидата, `AUD-010` не сбрасывает `client_id` и не ретраит 401/403 в `resolve(rendition)`, `AUD-030` и `AUD-035` теряют `429`/`Retry-After` и таймауты, а `AUD-040` показывает сырой `error.message`. Из плюсов — исправлена классификация `PlaybackService` (`DL-003`) и `delayedOrigins` (`NEW-B-001`). |
| **6** | **Масштабируемость** | **3 / 10** | Массовая постановка плейлиста запускает до 20 воркеров на 2 слота (`AUD-003`), в длительных очередях возможен выход за 6-часовую квоту `dataSync` на Android 15+ (`AUD-044`), каталоги Spotify/Яндекс >1000 треков фатально падают (`AUD-062`), `VK` после рестарта не успевает за 5 с на 200+ треках (`AUD-030`), `pauseAll()`/`reconcile()` обходят все строки линейно (`AUD-063`), а `commandLocks`/`trackLocks` растут бесконечно. |
| **7** | **Качество реализации YouTube** | **2 / 10** | Прямое скачивание отключено и держится только на пассивном RAM-кэше (`AUD-001`), протухший кэш не очищается (`AUD-002`), клиент `ANDROID_MUSIC` шлёт Chrome UA/Referer без `visitorData`/`poToken`/fallback-клиентов (`AUD-004`), не фильтрует live и `isAutoDubbed` (`AUD-006`, `AUD-007`), путает `"Композиция"`/`"Видео"` с артистом при `"hl":"ru"` (`AUD-005`) и не канонизирует `googlevideo.com` (`AUD-021`). |
| **8** | **Качество реализации SoundCloud** | **5 / 10** | Единственный реально работающий на эмуляторе путь скачивания (4.79 МБ в живом тесте), с починенным HLS resume (`DL-002`) и `artistPage` (`SRCH-009`). Оценку снижают: выбор `sq` 128k вместо `hq` 256k (`AUD-009`), сбой `401/403` в `resolve(rendition)` (`AUD-010`), ложные таймауты 2–4с при 12с скрапе (`AUD-011`), лимит 180с на длинные миксы на Main-потоке (`AUD-012`), ограничение 1 retry на истечение подписи (`AUD-013`) и мелкие обложки `-large` (`AUD-027`). |
| **9** | **Готовность к массовому использованию** | **3 / 10** | Блокер сборки Lint (`AUD-019`), массовые срывы плейлистов (`AUD-003`), нерабочие загрузки большинства треков YouTube/Spotify/Deezer (`AUD-001`), деградация на длинных аудиозаписях (`AUD-012`) и при потере/переключении сети (`AUD-014`), блокировка удаления при сбое сервиса (`AUD-016`) и отсутствие рантайм-тестов самих `WorkManager`-воркеров делают систему непригодной для массового релиза без исправления блоков P0 и P1. |
