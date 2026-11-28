# Комплексный технический аудит Android-приложения Soneth (`NeDotify_Android`)

**Дата аудита:** 26 ноября 2026 г.  
**Целевой репозиторий:** `c:\Users\Артур\NeDotify\NeDotify_Android` (версия приложения `3.2.1`, `versionCode = 30201`, `namespace = ru.nedotify.app`, `minSdk = 31`, `compileSdk = 37`, `targetSdk = 37`, базовый коммит `906edce` + 142 незафиксированные правки рабочего дерева)  
**Контур проверки:** изолированный эмулятор `Audit` (`emulator-5580`, Android 16 / API 36, `1080×2400`, `420 dpi`, `x86_64`), JVM-тесты, Gradle Lint, instrumentation-тесты `IsolatedAndroidTestRunner`, живые публичные запросы к провайдерам (за исключением Яндекс Музыки).  
**Язык отчёта:** русский (UTF-8 без BOM).

---

## 1. Резюме аудита и вердикт о готовности к релизу

### Итоговый вердикт: **НЕ ГОТОВ К СТАБИЛЬНОМУ ПУБЛИЧНОМУ РЕЛИЗУ (NO-GO до закрытия 7 P1-блокеров)**

Приложение Soneth (`NeDotify_Android` v3.2.1) демонстрирует **зрелую и прочную инженерную базу**: все **735 штатных JVM unit-тестов** (97 сьютов) и **199 уникальных запусков Android instrumentation-тестов** (`200` запусков по доменным логам с `1` пересечением `DownloadMigrationTest` между `downloads` и `data`: `ui`: 106, `downloads`: 38 + 2 live guest, `player`: 17, `data`: 34, `RunnerIsolationTest`: 3; дополнительно `40` контрольных повторных прогонов в 13 сьютах у `#4r2`) выполняются со 100% успехом; миграции Room `v1 → v5`, потоковый парсер бэкапа (`BackupCodec`), импорт БД ПК (`DesktopLibraryImport`), PKCE/Keystore AES-256-GCM (`AuthPkce`/`SecureProviderStore`), URL-валидация с проверкой редиректов (`MediaUrlPolicy`), а также отказоустойчивость под нагрузкой **1 003 треков**, при `force-stop`, отзыве разрешений и `send-trim-memory COMPLETE` работают **без единого падения (`0 FATAL EXCEPTION`, `0 ANR`, `0 OOM`)**.

Кроме того, по сравнению с предыдущим аудитом скачивания от 26.11.2026 (`C:/Temp/nedotify-download-audit-20261126/report.md`), **17 из 20 прошлых проблем полностью исправлены** (включая декодирующую проверку HLS, `EXT-X-BYTERANGE`, `If-Range`/HTTP 206, перенос экспорта M4A в WorkManager, обновление метаданных через `@Upsert` и предикат `canScheduleDownload`).

Тем не менее, выпуск в стабильный публичный релиз **заблокирован 7 проблемами приоритета `P1`** (всего выявлено **44 уникальные проблемы**: `0 P0`, `7 P1`, `23 P2`, `13 P3`, `1 P4`):

1. **`AR-10` [P1] — Сломанный релизный gate `:app:lintDebug` (`verify.ps1`)**: `MediaResponseStatus.kt:27` обращается к `@UnstableApi` (`HttpDataSource.InvalidResponseCodeException.headerFields`) без `@OptIn`, из-за чего `verify.ps1` при `abortOnError = true` падает с ошибкой компиляции Lint (плюс 11 предупреждений).
2. **`PL-01` [P1] — Перескок на следующий трек в `DualDeckPlayer.detachOfflineSource`**: при удалении офлайн-файла, отсутствующего в таблице `tracks` (`replacement == null`), удаление элемента очереди перед текущим индексом не корректирует `index` перед `seekTo(index, position)`, сдвигая проигрывание на следующий трек.
3. **`PL-02` [P1] — Зависание декодера `DualDeckPlayer` в crossfade boundary-pause**: любая команда транспорта/очереди/перемотки (`seekTo`, `repeatMode`, `shuffle`) во время boundary-pause в конце трека при включённом кроссфейде вызывает `cancelTransition(false)`, оставляя `playWhenReady == true` в UI при замолчавшем `ExoPlayer` (`active.playWhenReady == false`).
4. **`CM-01` [P1] — 100% отказ потокового воспроизведения карточек Spotify/iTunes в гостевом режиме**: `ExtraTrackSources.catalogueAudioSources("spotify")` ограничен `listOf("youtube")`, хотя `resolveDownload`, `CatalogBrowser` и импорт плейлистов успешно берут эти же треки через SoundCloud. Нажатие «Слушать» на карточке из поиска всегда падает в гостевом режиме (YouTube блокирует гостевое аудио) и вдобавок записывает мёртвую строку в таблицу `tracks`.
5. **`DL-01` [P1] — Потеря `Retry-After` при `429`/`503` в состоянии `queued`**: сетевые запросы поиска/метаданных SoundCloud выполняются до перехода строки Room из `queued` в `preparing`, а SQL-условие `LibraryDao.deferDownload` обновляет только `('preparing','downloading')` (`0` строк обновлено), из-за чего отложенный повтор WorkManager молча теряется.
6. **`DL-02` [P1] — Ложный отказ сопоставления `CatalogMatcher.stripArtist`**: обрезка префикса `"$artist "` без разделителя превращает трек `"Alice in Wonderland"` (`Alice`) в `"in wonderland"`, отклоняя точное совпадение и ломая воспроизведение/скачивание/импорт.
7. **`DL-03` [P1] — Ложные совпадения `1.0` из-за удаления односимвольных токенов в `CatalogMatcher.tokens`**: фильтр `it.length > 1` удаляет цифры и однобуквенные слова, принимая `"Symphony Part 2"` (`DJ B`) за `"Symphony Part 1"` (`DJ A`) с уверенностью `1.0`.

На уровне `P2` (23 проблемы) критичными для публичного UX и надёжности также являются: отсутствие PCM-декодирующей проверки для progressive-загрузок (`DL-05`), проникновение 30-секундных превью SoundCloud Go+ в `ArtistScreen`/`AlbumScreen`/`PlaylistLinkImporter`/`RiffDiscovery` с вводящей в заблуждение ошибкой (`CM-02`), отказ перебора кандидатов SoundCloud при CDN 5xx (`DL-07`), потеря `ExportAudioWorker` при `deleteTrack`/`remove` и потеря статусов экспорта в `SharedFlow` (`DL-10`, `CM-03`), перекидывание на «Главную» при повторном тапе на активную вкладку (`UI-01`), обрезание кнопок `Очередь`/`Текст` до `2px` и потеря полноэкранного плеера на широких landscape-экранах (`UI-02`), 60–120 FPS рекомпозиции `PlayerTimelineContent` (`AR-04`), `O(N²)` скан `MediaStore` без индекса `(source, localUri)` (`AR-05`), `File.canonicalFile` на главном потоке в `Cover()` (`AR-03`) и смерть потребителя `queueWrites` при не-`IOException` (`AR-07`).

---

## 2. Методология, среда верификации и честные ограничения

### 2.1. Топология аудита и исполнение
- **Разведка базового среза (`explorer_baseline`)**: зафиксировано исходное состояние `git` (`142` записи `git status`), карта 295 Kotlin-файлов одного Gradle-модуля `:app`, проверена готовность SDK и AVD `Audit`, извлечены все 20 прошлых находок из `C:/Temp/nedotify-download-audit-20261126/report.md`.
- **4 параллельных доменных субагента** (запущены параллельно на модели `pro`, с выделением исключительного сериализованного слота для обращений к единому эмулятору `Audit` и скрипту `verify.ps1`, который создаёт ASCII-junction в `C:\Temp\nedotify-*` и временно подменяет `local.properties` для обхода кириллического пути `C:\Users\Артур`):
  - Субагент №1 (`challenger_ui_ux`): UI/UX и визуальный слой (`R2 + R5`).
  - Субагент №2 (`challenger_downloads`): скачивание музыки, провайдеры и перепроверка 20 прошлых проблем (`R3 + R5`).
  - Субагент №3 (`challenger_playback_library` → замена `challenger_playback_library_r2`): воспроизведение и музыкальная библиотека (`R4 + R5`).
  - Субагент №4 (`challenger_arch_perf` → замена `challenger_arch_perf_r2`): архитектура, производительность, стабильность и безопасность (`R4 + R5`).
- **Квота `429 RESOURCE_EXHAUSTED` и замены (прозрачная фиксация)**: в 17:09 UTC первичные субагенты №3 и №4 (а также №2 сразу после сохранения всех итоговых файлов) столкнулись с ограничением квоты `RESOURCE_EXHAUSTED (429)`. После восстановления квоты в 18:44 UTC были запущены свежие замены `#3r2` и `#4r2`, которые с нуля перепровели все JVM-, Android instrumentation-, E2E- и профилировочные проверки на `Audit` с сохранением артефактов.
- **Межмодульная верификация и дедупликация (`challenger_cross_module`)**: проверка пропущенного в live-прогоне экрана `AlbumScreen` на `Audit`, аудит границ между модулями (`CM-01..CM-04`), выборочная прямая сверка всех путей и номеров строк кода по отчётам 4 субагентов (100% подтверждено), дедупликация и итоговая проверка чистоты дерева.
- **Независимая проверка итогового отчёта**: исходный запрос предусматривал независимую проверку на модели `GPT‑6.2 Sol` с высоким уровнем рассуждения. В используемой среде делегирования `invoke_subagent` параметр модели ограничен списком `inherit | flash_lite | flash | pro` (селектор `GPT‑6.2 Sol` технически недоступен), о чём прямо сообщается без подмены фактов; независимая верификация итогового отчёта выполнена на максимально доступной модели `pro`.

### 2.2. Параметры проверенного окружения (`Audit` AVD и хост)
- **Эмулятор**: `Audit` (`emulator-5580`), AVD в `C:\Temp\NeDotifyAudit-20261125-7328\Audit.avd` (`ANDROID_AVD_HOME=C:\Temp\NeDotifyAudit-20261125-7328`).
- **Android**: `ro.build.version.sdk = 36`, `ro.build.version.release = 16` (`system-images/android-36/default/x86_64`), ускорение WHPX (`10.0.26300`), GPU SwiftShader, `PlayStore.enabled = no`.
- **Параметры экрана и ресурсов**: `1080×2400` (`420 dpi`, ~`411×914 dp`), `2 vCPU`, `hw.ramSize = 1536 MB` (по данным `meminfo` ~`2.5 GB` guest RAM), `vm.heapSize = 256 MB`, `hw.audioOutput = yes`.
- **Инструментарий хоста**: Windows 11 (`amd64`), OpenJDK `21.0.12.1` LTS, Gradle `9.3.1`, AGP `9.1.1`, Kotlin `2.2.21` / Compose Compiler `2.2.10`, KSP `2.3.12`, ADB `37.0.1-15733141`.
- **Замечание по бинарным скриншотам субагента №1**: у `challenger_ui_ux` команды `exec-out screencap -p > ...` в PowerShell 5.1 записали PNG в UTF-16LE (`FF FE`), поэтому геометрические и текстовые утверждения по UI-01..UI-10 опираются на корректно извлечённые через `adb pull` UTF-8 XML-дампы `uiautomator` (`dumps/*.xml`), выводы `adb`/`logcat` и прямой анализ кода. Недостающий экран `AlbumScreen` был дополнительно проверен `challenger_cross_module` с бинарно корректными скриншотами и XML-дампами (`05_album_sc.xml`, `10_album_from_zero.xml`, `23_album_sexyswag.xml`, `24_album_sexyswag_land.xml`).

---

## 3. Доказательство неизменяемости кода, соседних проектов и исключения Яндекс Музыки

1. **`NeDotify_Android` (рабочее дерево до и после аудита)**:
   - До старта аудита (`explorer_baseline`): `git -C c:\Users\Артур\NeDotify\NeDotify_Android status --porcelain=v1` = **142 записи** (`123` modified/deleted + `19` untracked), `git diff --shortstat` = `123 files changed, 4428 insertions(+), 2345 deletions(-)`, `HEAD` = `906edce Link installation navigation to GitHub Releases`.
   - После завершения всех тестов, удаления временных диагностических тестов и очистки эмулятора (`challenger_cross_module` и перед сборкой отчёта): `git status --porcelain=v1` = **142 записи**, `git diff --shortstat` = `123 files changed, 4428 insertions(+), 2345 deletions(-)`.
   - Файл `NeDotify_Android/local.properties` проверен: `sdk.dir=C\:/Users/\u0410\u0440\u0442\u0443\u0440/AppData/Local/Android/Sdk` (не повреждён после многократных прогонов `verify.ps1`).
   - Временные диагностические тесты (`AuditDownloadsJvmProbeTest`, `AuditDownloadsAndroidProbeTest`, `AuditLmusicProbeTest`, `DiagnosticPlaybackLibraryProbeTest`, `DiagnosticAndroidPlaybackProbeTest`, `DiagnosticArchPerfTest`, `AuditCrossModuleProbeTest`) перенесены в изолированные папки `evidence/` субагентов и удалены из `NeDotify_Android`.
   - После записи настоящего файла в `NeDotify_Android/audit/soneth-android-audit-2026-11-26.md` единственное добавление в `git status` — `?? audit/`.
2. **Соседние проекты `NeDotify_Windows` и `NeDotify_Linux`**:
   - Количество файлов в `NeDotify_Windows` с `LastWriteTimeUtc >= 2026-11-26T16:00:00Z`: **`0`**.
   - Количество файлов в `NeDotify_Linux` с `LastWriteTimeUtc >= 2026-11-26T16:00:00Z`: **`0`**.
3. **Исключение Яндекс Музыки**:
   - По прямому указанию пользователя код логики и токенов Яндекс Музыки (`YandexDownloadInfo.kt`, ветка `YandexCatalog` и ключ Яндекса в `SecureProviderStore`) не модифицировался, не запускался и не анализировался; прошлая находка **#11** отмечена как исключённая из повторной проверки.

---

## 4. Полная перепроверка всех 20 прошлых проблем (`C:/Temp/nedotify-download-audit-20261126/report.md`)

**Сводка по 20 прошлым проблемам:**
- **Исправлена**: **17** (`#1`–`#4`, `#6`–`#10`, `#12`–`#17`, `#19`, `#20`)
- **Частично исправлена**: **2** (`#5` → остаток `DL-06`, `#18` → остаток `DL-01`)
- **Исключена из повторной проверки по указанию пользователя**: **1** (`#11`, Яндекс Музыка)
- **Не исправлена / Появилась регрессия / Недостаточно данных для проверки**: **0**

| № | Прошлый приоритет | Проблема из отчёта 26.11.2026 | Актуальный статус | Основание (код и фактические проверки) |
|---|---|---|---|---|
| **1** | P1 | Подбор допускает скачивание ремикса другого автора | **Исправлена** | `CatalogMatcher.kt:35-36, 79-80` добавляет `remixCredit()` и `differentRemix`. В `AuditDownloadsJvmProbeTest.past1_differentRemixAuthorIsRejected` (JVM) пара `(DJ Alice Remix)` vs `(DJ Bruno Remix)` отклонена (`null`), а совпадение `DJ Alice Remix` принято. Ограничение: при втором суффиксе после ремикса `versionSuffix` проверяет только последний блок; новые дефекты матчера зафиксированы отдельно (`DL-02`, `DL-03`, `DL-04`). |
| **2** | P1 | Ошибка выбранного формата SoundCloud пропускает рабочий HLS | **Исправлена** | `Sources.kt:348-371` (`renditions()` возвращает progressive и HLS), `ResolutionCascade.kt:72-89` (`resolveProviderVariants`) и `LibraryRepository.kt:226-235` (`trySoundCloud`) перебирают все форматы. Подтверждено `GuestDownloadTest.progressiveResolutionFailureKeepsTheWorkingHlsRendition` на `Audit` (progressive 404 → переход к HLS). |
| **3** | P1 | Отказ CDN исключает весь SoundCloud из попытки | **Исправлена** | `TrackDownloadWorker.kt:193, 240-241` и `LibraryRepository.kt:240-276`: `canTryAnotherDownloadCandidate` допускает переход к следующему формату/кандидату при `401/403/404/410` и `InvalidDownloadedAudio`; `rememberRecording` сохраняет `ProviderMapping` только после успешного `transfer` (`LibraryRepository.kt:272`), а устаревшее сопоставление удаляется. Подтверждено `GuestDownloadTest.transferFailuresTryOtherRenditionsAndMatchesBeforeRememberingTheValidatedRecording` на `Audit`. (Остаточный пробел для CDN `5xx`/сетевых обрывов оформлен как `DL-07`.) |
| **4** | P1 | Поиск может скрыть доступные для скачивания записи Spotify и iTunes | **Исправлена** | `MusicSearch.kt:82-85` публикует треки с `catalogueAudioSources(source).isNotEmpty() && canDownloadTrack(track)` с флагом `temporaryUnverified = true` даже при отказе YouTube-пробы; `SearchContent.kt:69, 92` рендерит их через `LibraryTrackRow` с меню скачивания. Подтверждено `MusicSearchTest.failedPlaybackProbeRetainsDownloadableCatalogResults` (JVM). (Побочный конфликт с гостевым воспроизведением той же карточки оформлен как `CM-01`.) |
| **5** | P2 | Холодный поиск SoundCloud упирается в 6 секунд | **Частично исправлена** | В `LibraryRepository.resolveDownload` (`LibraryRepository.kt:263, 278, 607`) холодный поиск получил `SOUNDCLOUD_COLD_REQUEST_BUDGET_MS = 18_000L` (подтверждено `GuestDownloadTest.coldDownloadFindsPublisherArtistInAnArraySearchResponse` при задержке 6,2 с на `Audit`). Однако в резервном маршруте воспроизведения `resolveMatchedRecording` (`LibraryRepository.kt:129, 622`) бюджет остался `FALLBACK_SEARCH_BUDGET_MS / 2 = 3_000 мс` на запрос (6 с суммарно), что воспроизведено падением в `AuditDownloadsAndroidProbeTest.dl06_coldPlaybackFallback6200msTimeout` (**DL-06**); также `REMEMBERED_DOWNLOAD_BUDGET_MS` = 4,5 с (`LibraryRepository.kt:247, 610`). |
| **6** | P2 | Скачивание использует только запрос по исполнителю и названию | **Исправлена** | `LibraryRepository.kt:258-276, 292-293`: `recordingQueries(track)` формирует `["$artist $title", title]`, а `resolveDownload` перебирает оба запроса при отказе всех кандидатов первого. Подтверждено `GuestDownloadTest.titleQueryRunsAfterMatchedRecordingFromFullQueryFailsAtPlaybackAndDownload` на `Audit`. |
| **7** | P2 | Различия в метаданных скрывают правильное совпадение | **Исправлена** | `CatalogMatcher.kt:26-38, 56-76` удаляет декорации (`(Official Video)` и др.) и разбивает артистов по `", "`; `Sources.kt:166-168` использует `publisher_metadata.artist` с откатом на `user.username`. Подтверждено `AuditDownloadsJvmProbeTest.past7_decorationAndMultiArtistAndPublisherMetadata` (JVM) и `GuestDownloadTest.coldDownloadFindsPublisherArtistInAnArraySearchResponse` (Android). |
| **8** | P2 | Почти истёкшая ссылка завершает каскад слишком рано | **Исправлена** | `LibraryRepository.kt:212-216, 248-256, 272`: `offer()` проверяет `expiresAt <= now + EXPIRY_MARGIN_MS` до `transfer` и возвращает `false`, не прерывая перебор следующих вариантов, кандидатов и кэша YouTube. Подтверждено `GuestDownloadTest.expiredSoundCloudUrlLeavesTimeForAValidCachedYoutubeUrl` на `Audit`. |
| **9** | P2 | Резервный поиск SoundCloud использует другой контракт | **Исправлена** | `Sources.kt:318-328` переводит `SoundCloudClient.search()` на единый разбор `collection(apiJson(...))`, принимая `JSONArray` и `JSONObject` с `collection`, а `{}` без `collection` отклоняет с `SourceFailure` без кэширования. Подтверждено `SoundCloudFormatTest.malformedSearchIsNotCachedAndValidArraysAreDeduplicated` (JVM). |
| **10** | P2 | Worker может взять устаревшие метаданные вместо выбранной карточки | **Исправлена** | `Downloads.kt:130` → `LibraryRepository.prepareDownload` (`LibraryRepository.kt:560-563`) → `dao.remember(track)` (`Models.kt:103, 315-334`) использует `@Upsert` через `preservingLibraryState`, обновляя `title`/`artist`/`durationMs` с сохранением `favorite`/`addedAt`. Подтверждено `GuestDownloadTest.downloadEnqueueRefreshesRoomMetadataAndPreservesLibraryState` на `Audit`. |
| **11** | P2 | Яндекс Музыка теряет рабочий MP3 при сбое лучшего варианта | **Исключена из повторной проверки по указанию пользователя** | Строго исключено по требованию пользователя: файлы логики и токенов Яндекс Музыки (`YandexDownloadInfo.kt`, `CatalogProviders.kt` ветка Яндекса, запись в `SecureProviderStore`) не открывались, не анализировались и не запускались. |
| **12** | P1 | Повреждённый хвост HLS проходит проверку | **Исправлена** | `DownloadStorage.kt:243-248` и `HlsAudioVerification.kt:27-79`: `verifyHlsAudio` декодирует весь HLS-поток в PCM через `ExoPlayerAssetLoader` и сверяет декодированную длительность с `durationUs`. Подтверждено `DownloadStorageTest.brokenHlsTailCannotBePublishedAndFreshRevisionFetchesItAgain` на `Audit`. (Для progressive-файлов аналогичная проверка отсутствует — см. **DL-05**.) |
| **13** | P2 | Обновлённая HLS-ссылка сохраняет испорченный сегмент | **Исправлена** | `DownloadStorage.kt:184-198` вычисляет SHA-256 `HLS_REVISION` и при смене ревизии вызывает `remove(id)`, удаляя старые сегменты; `TrackDownloadWorker.kt:154` также очищает пакет при провале `verifyAudio`. Подтверждено `DownloadStorageTest.brokenHlsTailCannotBePublishedAndFreshRevisionFetchesItAgain` на `Audit`. |
| **14** | P2 | Один негодный вариант HLS блокирует рабочий | **Исправлена** | `DownloadStorage.kt:107-135` перебирает варианты в `verifyVod`, пропускает негодные (live/broken) и возвращает `HlsPackage` с URL конкретного рабочего медиа-плейлиста (`pack.url`), передаваемым в `HlsDownloader`; `TrackDownloadWorker.kt:172-190` повторяет выбор при ошибке. Подтверждено `DownloadStorageTest.healthyAudioVariantIsSelectedEvenIfFirstVariantIsLive` на `Audit`. |
| **15** | P2 | Проверка HLS теряет диапазоны `EXT-X-BYTERANGE` | **Исправлена** | `DownloadStorage.kt:46, 88-92, 163-175, 200-206` хранит `offset` и `length` в `HlsResource` (включая `initializationSegment` и `key`) и проверяет `cache.isCached(key, offset, required)` для каждого диапазона. Подтверждено `DownloadStorageTest.hlsWithMissingByteRangeIsIncompleteEvenWhenAnotherRangeOfSameUrlIsCached` на `Audit`. |
| **16** | P2 | Корректный HTTP 206 сбрасывает докачку | **Исправлена** | `ProgressiveDownloadHttp.kt:49-166` принимает короткие ответы HTTP 206 и `Content-Range: .../*` и дочитывает фрагменты в `joinRanges` до `total` или `416 */N`. Подтверждено `ProgressiveDownloadHttpTest` (JVM) и `DownloadStorageTest.progressiveResumeJoinsShortResponsesWithUnknownTotal` (Android). |
| **17** | P3 | Некорректный валидатор `If-Range` | **Исправлена** | `ProgressiveDownloadHttp.kt:206-212` отбрасывает слабые `W/"..."` ETag без отката к `Last-Modified` и разрешает `Last-Modified` только при `modified <= Date - 60_000 ms`. Подтверждено `ProgressiveDownloadHttpTest` (JVM). |
| **18** | P2 | Повтор загрузки не учитывает `Retry-After` | **Частично исправлена** | Добавлены `MediaResponseStatus.downloadRetryNotBefore` (`MediaResponseStatus.kt:22-48`), поля `retryNotBefore`/`retryAttempts` в `Models.kt:85-86, 340-345` и `Downloads.deferRetry` (`Downloads.kt:89-105`). При 429/503 в `downloading`/`preparing` повтор с задержкой работает (`AuditDownloadsAndroidProbeTest.past18_deferRetryWorksWhenStateIsDownloading`, `DownloadPolicyTest`). Но при `429`/`503` на этапе поиска/получения ссылки до `transfer` (в состоянии `queued`) `dao.deferDownload` обновляет 0 строк и повтор теряется (**DL-01**, воспроизведено на `Audit`). |
| **19** | P2 | Запрос на M4A теряется при завершении процесса | **Исправлена** | Экспорт перенесён из `viewModelScope` в WorkManager (`ExportAudioWorker.kt:15-48`, `Downloads.kt:107-121`) с журналом публикации в `AudioFileExporter.kt:38-47, 118`. Подтверждено анализом WorkManager + `AudioFileExporterTest` + `AuditDownloadsAndroidProbeTest.hlsDownloadToOfflineReadAndM4aExportSucceeds` (Android). (Остаточные проблемы отмены/ожидания описаны в **DL-10** и **CM-03**.) |
| **20** | P3 | Интерфейс предлагает операции, которые отклоняет менеджер | **Исправлена** | `Downloads.kt:19-23` ввёл `canScheduleDownload(track, state)` с проверкой `canDownloadTrack(track)` и исключением `removing`/`remove_failed`; `TrackRow.kt:141, 148`, `HomeScreen.kt:44`, `LibraryScreen.kt:77, 91` используют единый предикат. Подтверждено анализом кода, 201 UI-тестом (`95` JVM + `106` Android) и `ExtraTrackSourcesTest.webSearchValidatesPageOriginAndKeepsHitmosExternal`. |

---

## 5. Подробное описание всех 44 уникальных находок

### Карта дедупликации (44 сырые находки → 41 + 3 межмодульные = 44 уникальные)
Сырые находки 4 доменных субагентов: `14 (UI) + 11 (DL) + 8 (PL) + 11 (AR) = 44`.
- **Объединённый дубликат №1 (`3 → 1`)**: `UI-13` (P3) + `DL-09` (P2) + `AR-10` (P1) → канонический ID **`AR-10`** (`P1`), фиксирующий сломанный gate `:app:lintDebug` (`MediaResponseStatus.kt:27`, `UnsafeOptInUsageError`) и все 11 предупреждений Lint (включая 7 из UI/Manifest, выявленных в `UI-13`).
- **Объединённый дубликат №2 (`2 → 1`)**: `PL-06` (P3) + `AR-01` (P2) → канонический ID **`AR-01`** (`P2`), воспроизведённый в `DiagnosticArchPerfTest` (`TimeoutCancellationException` в `PlaybackConnection.startFlow()`).
- **Частичное пересечение (остаются двумя отдельными находками без двойного учёта)**: `PL-07` (`P3`) и `AR-05` (`P2`) — `AR-05` забирает `O(N²)` отсутствие индекса `(source, localUri)`, `allTracks()` и лишнее JPEG-пережатие обложек; `PL-07` остаётся для сохранения буквальной строки `"<unknown>"` артиста при сканировании MediaStore.
- **Смежное расширение**: `DL-10` (`P2`, `deleteTrack` и линейный backoff `ExportAudioWorker`) и `CM-03` (`P2`, `Downloads.remove` и потеря `Downloads.errors` при `extraBufferCapacity = 1`).
- **Межмодульные находки (`challenger_cross_module`)**: `+3` уникальных ID (`CM-01`, `CM-02`, `CM-03`). Блок **`CM-04`** документирует радиус поражения `DL-02..DL-04` по смежным подсистемам и не добавляет отдельный счётчик.

---

### 5.1. UI/UX и визуальный слой (`UI-01`..`UI-12`, `UI-14`)

> Примечание: находка `UI-13` (ошибка `:app:lintDebug` и 11 предупреждений, из них 7 в UI/Manifest) объединена с `DL-09` в каноническую запись **`AR-10` [P1]**.

#### `UI-01` — Повторное нажатие на активную вкладку нижней навигации уводит с «Поиска»/«Библиотеки» на «Главную»
- **Уникальный ID:** `UI-01`
- **Приоритет:** `P2`
- **Название:** Повторное нажатие на активную вкладку нижней навигации уводит с «Поиска»/«Библиотеки» на «Главную»
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/AppNavigation.kt:27, 57-62`; `app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:161-164`
- **Подробное описание:** При нахождении на корневом экране вкладки «Поиск» или «Библиотека» повторный тап по уже активной вкладке в нижней навигационной панели (`LiquidBottomNav`) закрывает текущую вкладку и перекидывает пользователя на «Главную» (`RootTab.HOME`), вместо того чтобы остаться на корне вкладки. При наличии подэкрана в стеке вкладки тап по активной вкладке выталкивает подэкран, однако на корне вкладки `canGoBack` остаётся `true`.
- **Первопричина:** `MusicApp.kt:161-164` вызывает `if(it==navigation.selectedTab && navigation.canGoBack) goBack() else navigate(navigation.selectTab(it))`. При этом `AppNavigation.kt:27` определяет `canGoBack` как `playerOpen || stacks[selectedTab].orEmpty().size>1 || selectedTab!=RootTab.HOME`, а `AppNavigation.kt:57-62` (`back()`) в ветке `selectedTab!=RootTab.HOME` переключает `selectedTab=RootTab.HOME`.
- **Шаги воспроизведения:**
  1. Перейти на вкладку «Библиотека» (`13_library_tab.xml`) или «Поиск» (`15_search_root.xml`).
  2. Повторно нажать на ту же активную вкладку в нижней навигации.
- **Ожидаемое поведение:** На корне активной вкладки повторное нажатие не должно переключать пользователя на «Главную» (no-op или прокрутка вверх).
- **Фактическое поведение:** Пользователь мгновенно перебрасывается на «Главную» (`Ваша музыка`).
- **Последствия:** Случайное повторное нажатие на активный таб выбрасывает пользователя из поиска или медиатеки на Главную.
- **Рекомендуемый способ исправления:** В `MusicApp.kt:161-164` при `it == navigation.selectedTab` сбрасывать стек вкладки только при `stacks[it].orEmpty().size > 1`, не вызывая переключение `selectedTab != RootTab.HOME -> HOME`.
- **Риск регрессий:** Средний — необходимо перепроверить `AppNavigationTest` и `NavigationTest` для сохранения поведения системной кнопки «Назад».
- **Результаты тестов и логи:** Живой дамп эмулятора `Audit`: `dumps/13_library_tab.xml` → `dumps/14_library_retap_bug.xml`; `dumps/15_search_root.xml` → `dumps/16_search_retap_bug.xml`.

---

#### `UI-02` — Поворот в альбомный широкий режим (≥680dp) закрывает полноэкранный плеер, а боковая панель плеера (340dp) обрезает кнопки «Очередь» и «Текст»
- **Уникальный ID:** `UI-02`
- **Приоритет:** `P2`
- **Название:** Поворот в альбомный широкий режим (≥680dp) закрывает полноэкранный плеер, а боковая панель плеера (340dp) обрезает кнопки «Очередь» и «Текст»
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:127-140, 222-236`; `app/src/main/java/ru/nedotify/app/ui/LiquidPlayerContent.kt:56-64`
- **Подробное описание:** На широких экранах в альбомной ориентации (проверено при `wm density 300`, `2400×1080` = `1280×576 dp`): 1) `LaunchedEffect(playerPane, navigation.playerOpen)` необратимо закрывает `playerOpen = false` при появлении боковой панели плеера, поэтому после обратного поворота в портрет полноэкранный плеер теряется; 2) в самой правой боковой панели шириной `340.dp` нижние кнопки «Очередь» и «Текст» упираются в нижнюю границу экрана `y=1080` и обрезаются по высоте до `2px`.
- **Первопричина:** `MusicApp.kt:134-136` мутирует `navigation.showPlayer(false)` вместо условного скрытия оверлея при `playerPane`. В `LiquidPlayerContent.kt:56-57` при высоте ~550dp расчёт `controlsSpace = 260.dp + ...` и `artSize = minOf(336.dp, ...)` с отступами оставляет нижний ряд кнопок за нижней границей видимой области без прокрутки.
- **Шаги воспроизведения:**
  1. Установить `wm density 300`, открыть трек в полноэкранном плеере.
  2. Повернуть в landscape (`user_rotation 1`) и снять дамп (`35_tablet_landscape_player_pane.xml`).
  3. Повернуть обратно в portrait (`user_rotation 0`) и снять дамп (`36_portrait_after_tablet_rotation.xml`).
- **Ожидаемое поведение:** Кнопки «Очередь» и «Текст» полностью видны, а после возврата в portrait полноэкранный плеер остаётся открытым.
- **Фактическое поведение:** В `35_tablet_landscape_player_pane.xml` кнопка «Очередь» `[1755,1036][1997,1080]`, текст `'Очередь'` `[1847,1062][1952,1064]` (`h=2px`), `'Текст'` `[2112,1062][2182,1064]` (`h=2px`). В `36_portrait_after_tablet_rotation.xml` открыт `Профиль` вместо плеера.
- **Последствия:** На планшетах и складных экранах нижние действия плеера обрезаны, а смена ориентации сбрасывает полноэкранный плеер.
- **Рекомендуемый способ исправления:** Показывать полноэкранный плеер по условию `navigation.playerOpen && !playerPane` без мутации `navigation`; в `LiquidPlayerContent.kt:56-57` скорректировать `controlsSpace` и нижний inset либо добавить вертикальную прокрутку в боковую панель.
- **Риск регрессий:** Низкий–средний — перепроверить `AuditUiRegressionTest`.
- **Результаты тестов и логи:** `dumps/35_tablet_landscape_player_pane.xml`, `dumps/36_portrait_after_tablet_rotation.xml`.

---

#### `UI-03` — Подпись «Библиотека» в нижней навигации переносится на две строки на узких экранах (~308dp) с `font_scale = 1.3`
- **Уникальный ID:** `UI-03`
- **Приоритет:** `P2`
- **Название:** Подпись «Библиотека» в нижней навигации переносится на две строки на узких экранах (~308dp) с `font_scale = 1.3`
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/LiquidAppChrome.kt:148-149` (дополнительно `67-70` без `maxLines`/`overflow` на заголовке)
- **Подробное описание:** При `wm density 560` (~`308.5 dp` ширины) и `font_scale = 1.3` подпись третьей вкладки «Библиотека» переносится на две строки (`h=137px`), поднимаясь на `37px` выше верхнего края соседних однострочных подписей «Главная» и «Поиск» (`y=2067` против `y=2104`) и заезжая в зону иконки.
- **Первопричина:** В `LiquidAppChrome.kt:148-149` у `Text(label, style = MaterialTheme.typography.labelSmall, ...)` отсутствуют `maxLines = 1`, `softWrap = false` и `overflow = TextOverflow.Ellipsis` (аналогично у `Text(label, ...)` в шапке `LiquidAppChrome.kt:69-70`).
- **Шаги воспроизведения:** Установить `wm density 560` и `font_scale 1.3`, открыть Настройки/Библиотеку, снять `uiautomator dump`.
- **Ожидаемое поведение:** Однострочные выровненные подписи на всех вкладках без наползания на иконки.
- **Фактическое поведение:** `'Главная'` `[125,2104][330,2168]` (`h=64px`), `'Поиск'` `[462,2104][620,2168]` (`h=64px`), `'Библиотека'` `[704,2067][1003,2204]` (`h=137px`).
- **Последствия:** Нарушение выравнивания нижней навигации и наползание текста на иконку на компактных устройствах с крупным системным шрифтом.
- **Рекомендуемый способ исправления:** Добавить `maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis` в `LiquidAppChrome.kt:148-149` и ограничить перенос заголовка в `LiquidAppChrome.kt:69-70`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/38_narrow_font13_settings.xml`.

---

#### `UI-04` — Поиск выводит повторяющиеся строки одинаковых исполнителей без источника и отключает редактирование запроса в `SEARCH_RESULTS`
- **Уникальный ID:** `UI-04`
- **Приоритет:** `P2`
- **Название:** Поиск выводит повторяющиеся строки одинаковых исполнителей без источника и отключает редактирование запроса в `SEARCH_RESULTS`
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/SearchContent.kt:128-146, 201, 246-272`; `app/src/main/java/ru/nedotify/app/ui/CatalogScreens.kt:269-278`
- **Подробное описание:** 1) При наличии нескольких записей одного артиста из разных источников в выдаче выводятся подряд визуально неотличимые строки `<Имя> / Исполнитель` без указания источника. 2) На экране «Показать больше» (`SEARCH_RESULTS`, `editable = false`) строка поиска становится статическим текстом без возможности редактировать или очистить запрос.
- **Первопричина:** `SearchContent.kt:134` исключает лишь точный объект `best` (`filterNot { it == best }`), а `SearchCatalogRow` (`SearchContent.kt:268`) показывает для `CatalogArtist` только строку `"Исполнитель"`, не выводя `SourceLabel(hit.source)`. `SearchContent.kt:201` при `!editable` рендерит нередактируемый `Text(query, ...)`.
- **Шаги воспроизведения:** Ввести в поиске `madk1d` (`47_light_search_results.xml`), затем нажать «Показать больше» для секции «Исполнители» (`48_search_results_expanded.xml`).
- **Ожидаемое поведение:** Различимые метаданные источника в строках результатов и доступное редактирование поискового запроса.
- **Фактическое поведение:** В `47_light_search_results.xml` — 3 одинаковые строки `'madk1d' / 'Исполнитель'`; в `48_search_results_expanded.xml` — 10 подряд одинаковых строк `'madk1d' / 'Исполнитель'` и статический заголовок `'madk1d'`.
- **Последствия:** Невозможно отличить YouTube Music от SoundCloud или перезаливов в выдаче, а уточнение запроса требует лишнего перехода назад.
- **Рекомендуемый способ исправления:** Отображать `SourceLabel(hit.source)` в `SearchCatalogRow` и сделать строку поиска в `SEARCH_RESULTS` кликабельной/редактируемой.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/47_light_search_results.xml`, `dumps/48_search_results_expanded.xml`.

---

#### `UI-05` — Диалог создания плейлиста сохраняет отменённый черновик при повторном открытии
- **Уникальный ID:** `UI-05`
- **Приоритет:** `P3`
- **Название:** Диалог создания плейлиста сохраняет отменённый черновик при повторном открытии
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:265-268`
- **Подробное описание:** При вводе текста в диалоге «Новый плейлист» и закрытии через «Отмена» или `onDismissRequest` введённый текст остаётся в поле ввода при следующем открытии диалога.
- **Первопричина:** Переменная `name` хранится в `MusicApp` и сбрасывается только внутри `confirmButton` (`name=""`), но не в `onDismissRequest={newPlaylist=false}` и `dismissButton={TextButton({newPlaylist=false})...}`.
- **Шаги воспроизведения:** Открыть «Библиотека» → «Плейлисты» → «Создать», ввести `DraftTest`, нажать «Отмена», открыть «Создать» повторно.
- **Ожидаемое поведение:** Пустое поле ввода при новом открытии диалога после отмены.
- **Фактическое поведение:** В поле сохраняется `'DraftTest'`.
- **Последствия:** При следующем создании плейлиста пользователю приходится вручную стирать отменённую строку.
- **Рекомендуемый способ исправления:** Очищать `name = ""` при `onDismissRequest` и в `dismissButton`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/26_create_playlist_reopened_after_cancel.xml` (`[183,1043][897,1216] text='DraftTest'`).

---

#### `UI-06` — Двойной наложенный заголовок со стрелками «Назад» в «Умных плейлистах» (и в «Daily Mix» на Главной)
- **Уникальный ID:** `UI-06`
- **Приоритет:** `P3`
- **Название:** Двойной наложенный заголовок со стрелками «Назад» в «Умных плейлистах» (и в «Daily Mix» на Главной)
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:159`; `app/src/main/java/ru/nedotify/app/ui/LibraryScreen.kt:89-100`; `app/src/main/java/ru/nedotify/app/ui/HomeScreen.kt:35-57`
- **Подробное описание:** При открытии «Умного плейлиста» (и аналогично по коду при открытии Daily Mix на «Главной») внешняя шапка `LiquidAppChrome` (кнопка «Назад» + заголовок «Умные») остаётся видимой над внутренней шапкой `LiquidPlaylistContent` (кнопка «Все плейлисты» + заголовок «Умный плейлист»), формируя два верхних заголовка подряд.
- **Первопричина:** `MusicApp.kt:159` задаёт `showHeader = destination.page != AppPage.COLLECTION`. Для `SMART_PLAYLISTS` (`smartId != null`) и `HOME` (`openedMix != null`) экран не переключается в `COLLECTION`, поэтому оба контейнера рисуют свой top bar одновременно.
- **Шаги воспроизведения:**
  1. Открыть «Библиотека» → «Умные».
  2. Создать умный плейлист «Новые по вкусу» и открыть его.
- **Ожидаемое поведение:** Одна верхняя панель навигации без дублирования кнопки возврата.
- **Фактическое поведение:** В `25_smart_playlist_opened.xml`: внешний `[43,75][169,201]` (`Назад`) + `[168,94][406,180]` (`Умные`) и сразу под ним `[42,210][168,336]` (`Все плейлисты`) + `[168,252][912,295]` (`Умный плейлист`).
- **Последствия:** Визуальный шум, противоречивые кнопки возврата и потеря ~64dp вертикального пространства.
- **Рекомендуемый способ исправления:** Скрывать внешний header (`showHeader = false`) при открытом `smartId` или `openedMix` (либо переводить их на `AppPage.COLLECTION`).
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/25_smart_playlist_opened.xml` (случай Daily Mix подтверждён анализом `HomeScreen.kt:35-57`).

---

#### `UI-07` — Несогласованное именование раздела офлайн-загрузок: «Офлайн» против «Загрузки»
- **Уникальный ID:** `UI-07`
- **Приоритет:** `P3`
- **Название:** Несогласованное именование раздела офлайн-загрузок: «Офлайн» против «Загрузки»
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`, `ui/state`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:151`; `app/src/main/java/ru/nedotify/app/ui/LibraryOverview.kt:27`; `app/src/main/java/ru/nedotify/app/ui/LibraryScreen.kt:110`; `app/src/main/java/ru/nedotify/app/ui/state/DownloadsViewModel.kt:46`
- **Подробное описание:** Один и тот же раздел называется «Офлайн» на плитке библиотеки и в верхней шапке (`AppPage.DOWNLOADS -> "Офлайн"`), но «Загрузки» в заголовке контента и в снэкбарах (`"в разделе «Загрузки»"`).
- **Первопричина:** Несогласованные строковые литералы в `LibraryOverview.kt:27` / `MusicApp.kt:151` (`"Офлайн"`) и `LibraryScreen.kt:110` / `DownloadsViewModel.kt:46` (`"Загрузки"`).
- **Шаги воспроизведения:** Открыть «Библиотека» → «Офлайн».
- **Ожидаемое поведение:** Единый термин в точке входа, шапке, заголовке экрана и снэкбарах.
- **Фактическое поведение:** В `22_library_downloads.xml` в шапке `'Офлайн'` (`[168,94][433,180]`), ниже заголовок `'Загрузки'` (`[47,231][270,293]`).
- **Последствия:** Путаница в названиях разделов между снэкбарами и навигацией.
- **Рекомендуемый способ исправления:** Привести все 4 места к единому названию («Загрузки» или «Офлайн»).
- **Риск регрессий:** Низкий — при смене текста обновить строковые проверки в UI-тестах.
- **Результаты тестов и логи:** `dumps/22_library_downloads.xml`.

---

#### `UI-08` — Плитки статистики в одном ряду на экране «Профиль» имеют разную высоту (319px vs 277px)
- **Уникальный ID:** `UI-08`
- **Приоритет:** `P3`
- **Название:** Плитки статистики в одном ряду на экране «Профиль» имеют разную высоту (319px vs 277px)
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/ProfileScreen.kt:79-83`
- **Подробное описание:** Три плитки статистики в горизонтальном ряду на экране Профиля имеют разную высоту из-за переноса 2-строчных подписей («Любимых треков») по сравнению с 1-строчной («Плейлистов»).
- **Первопричина:** `Row(horizontalArrangement = Arrangement.spacedBy(8.dp))` в `ProfileScreen.kt:79` не использует `Modifier.height(IntrinsicSize.Min)` и `.fillMaxHeight()` на `ProfileStatTile`.
- **Шаги воспроизведения:** Открыть экран «Профиль», дождаться статистики и снять дамп (`32_profile.xml`).
- **Ожидаемое поведение:** Одинаковая высота всех 3 плиток в одном ряду.
- **Фактическое поведение:** В `32_profile.xml` плитка «Любимых треков» `[384,1264][695,1583]` (`h=319px`), плитка «Плейлистов» `[716,1264][1027,1541]` (`h=277px`, короче на `42px`).
- **Последствия:** Асимметрия карточного ряда на экране профиля.
- **Рекомендуемый способ исправления:** Добавить `.height(IntrinsicSize.Min)` к `Row` и `.fillMaxHeight()` к `ProfileStatTile` в `ProfileScreen.kt:79-83`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/32_profile.xml`.

---

#### `UI-09` — Кнопка профиля в верхней шапке всегда отображает букву «N» независимо от имени пользователя
- **Уникальный ID:** `UI-09`
- **Приоритет:** `P3`
- **Название:** Кнопка профиля в верхней шапке всегда отображает букву «N» независимо от имени пользователя
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/LiquidAppChrome.kt:74-80`
- **Подробное описание:** Даже после задания имени профиля (`AuditUser`) кнопка профиля в правом верхнем углу шапки продолжает отображать фиксированную букву `"N"`.
- **Первопричина:** `LiquidAppChrome.kt:78` жёстко задаёт `Text("N", ...)` без учёта текущего имени профиля.
- **Шаги воспроизведения:** Задать имя `'AuditUser'` в мастере приветствия или Профиле, перейти на вкладки Главная/Поиск/Библиотека.
- **Ожидаемое поведение:** Отображается инициал текущего профиля (или fallback `'N'` при пустом имени).
- **Фактическое поведение:** В `39_narrow_font13_profile.xml` имя `'AuditUser'`, а в шапке `42_search_ime_open.xml` (`[963,116][988,159]`) отображается `'N'`.
- **Последствия:** Отсутствует визуальная привязка значка к профилю пользователя.
- **Рекомендуемый способ исправления:** Передавать вычисленный инициал из состояния профиля в `LiquidAppChrome`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/39_narrow_font13_profile.xml`, `dumps/42_search_ime_open.xml`.

---

#### `UI-10` — Четвёртый чип темы («Светлая») обрезан правым краем контейнера на ширине 411dp
- **Уникальный ID:** `UI-10`
- **Приоритет:** `P3`
- **Название:** Четвёртый чип темы («Светлая») обрезан правым краем контейнера на ширине 411dp
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/SettingsScreen.kt:156-163, 170-176`
- **Подробное описание:** На экране «Настройки» → «Оформление» лента чипов «Тема приложения» в `HorizontalScrollView` (`[95,985]`) обрезает четвёртый чип «Светлая» на границе `x=985`: контейнер чипа имеет `[892,863][1018,989]`, а текст `'Светлая'` ограничен `[934,905][985,948]` (аналогично правые чипы в ленте акцентов `SettingsScreen.kt:170`).
- **Первопричина:** Использование `Row(Modifier.horizontalScroll(...))` внутри карточки с `padding(16.dp)` вместо `FlowRow`/сетки для коротких вариантов.
- **Шаги воспроизведения:** Открыть «Настройки» при 420dpi (`1080×2400`) и выбрать тему «Светлая».
- **Ожидаемое поведение:** Все 4 чипа темы полностью видны без обрезки (как в `WelcomeWizardScreen`).
- **Фактическое поведение:** Правый край чипа «Светлая» отсечён границей `x=985` в `dumps/53_light_settings_top.xml`.
- **Последствия:** Визуально обрезанный выбранный чип темы.
- **Рекомендуемый способ исправления:** Заменить `Row(horizontalScroll)` на `FlowRow` для чипов тем/акцентов в `SettingsScreen.kt:156, 170`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `dumps/53_light_settings_top.xml`.

---

#### `UI-11` — Состояние проверки и импорта ссылки в `PlaylistLinkDialog` теряется при повороте экрана
- **Уникальный ID:** `UI-11`
- **Приоритет:** `P3`
- **Название:** Состояние проверки и импорта ссылки в `PlaylistLinkDialog` теряется при повороте экрана
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `app` (`ui`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/PlaylistLinkControls.kt:46-54`
- **Подробное описание:** В `PlaylistLinkDialog` через `rememberSaveable` сохраняется только текст `link`, тогда как `preview`, `error`, `checking`, `submitting`, `check: Job?` и `scope = rememberCoroutineScope()` живут в обычном `remember`. При перевороте экрана во время запроса проверка отменяется, а во время импорта сбрасывается флаг `submitting`, позволяя закрыть диалог или отправить повторный импорт.
- **Первопричина:** Использование локальных `remember`-переменных и `rememberCoroutineScope()` вместо хранения состояния и корутины в `ConnectionsViewModel`.
- **Шаги воспроизведения:** Открыть «Импорт по ссылке», запустить проверку или импорт ссылки и повернуть экран во время сетевой операции.
- **Ожидаемое поведение:** Прогресс и результат проверки/импорта переживают смену конфигурации.
- **Фактическое поведение:** Локальное состояние и корутина сбрасываются при пересоздании `Activity`.
- **Последствия:** Повторные запуски импорта или потеря превью плейлиста при смене ориентации.
- **Рекомендуемый способ исправления:** Перенести состояние превью/импорта по ссылке и запуск корутины в `ConnectionsViewModel`.
- **Риск регрессий:** Средний — затронет `ConnectionsControlsTest`.
- **Результаты тестов и логи:** В рантайме с сетевым поворотом не воспроизводилось; подтверждено прямым анализом кода `PlaylistLinkControls.kt:46-54` (штатный `ConnectionsControlsTest` покрывает лишь базовые контролы без поворота во время `Job`).

---

#### `UI-12` — Исключение в `SearchRequestController` полностью стирает уже показанные частичные результаты поиска
- **Уникальный ID:** `UI-12`
- **Приоритет:** `P2`
- **Название:** Исключение в `SearchRequestController` полностью стирает уже показанные частичные результаты поиска
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `app` (`ui/state`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/state/SearchRequestController.kt:110-126`
- **Подробное описание:** При частичном сбое через `SearchBatch.Unavailable` (`SearchRequestController.kt:112-116`) уже собранные `hits` сохраняются вместе с `warning`. Однако если последующий источник выбрасывает `Exception`, блок `catch (error: Exception)` (строки `123-125`) перезаписывает `output.value` новым `SearchState(error = ...)`, обнуляя `hits`.
- **Первопричина:** `SearchRequestController.kt:125` не проверяет `output.value.hits` перед установкой состояния ошибки.
- **Шаги воспроизведения:** Выполнить поиск, в котором первый поток эмита уже обновил `output.value.hits`, а следующий источник выбросил `Exception`.
- **Ожидаемое поведение:** Частичные результаты остаются на экране с предупреждением о сбое дополнительного источника.
- **Фактическое поведение:** Все уже отображённые результаты пропадают, заменяясь экраном ошибки.
- **Последствия:** Потеря видимых результатов поиска при сбое одного из дополнительных источников.
- **Рекомендуемый способ исправления:** При `output.value.hits.isNotEmpty()` в блоке `catch` сохранять `hits = rows` и показывать `warning`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** В рантайме с инжектированным `Exception` второго пакета не воспроизводилось; подтверждено прямым анализом кода `SearchRequestController.kt:110-126` (в `SearchRequestControllerTest` проверяются 8 базовых сценариев без `Exception` поверх непустого `hits`).

---

#### `UI-14` — Фиксированный тёмный цвет `launch_background` (`#0A0E17`) в дневной теме ресурсов
- **Уникальный ID:** `UI-14`
- **Приоритет:** `P4`
- **Название:** Фиксированный тёмный цвет `launch_background` (`#0A0E17`) в дневной теме ресурсов
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `app` (`res`, `MainActivity`)
- **Файл и конкретные строки кода:** `app/src/main/res/values/colors.xml:2`; `app/src/main/res/values-night/colors.xml:2`; `app/src/main/res/values/styles.xml:1-8`
- **Подробное описание:** В дневной теме ресурсов `values/colors.xml` задан тёмный цвет `#0A0E17` (идентичный `values-night/colors.xml`), из-за чего при светлой системной теме холодный запуск даёт короткую тёмную вспышку окна до отрисовки первого кадра Compose.
- **Первопричина:** Отсутствует отдельный светлый `launch_background` в `res/values/colors.xml`.
- **Шаги воспроизведения:** Включить системную светлую тему и выполнить холодный старт приложения.
- **Ожидаемое поведение:** Светлый стартовый фон окна в дневной теме.
- **Фактическое поведение:** Окно запускается на фоне `#0A0E17`.
- **Последствия:** Кратковременная тёмная вспышка при холодном старте в светлой теме.
- **Рекомендуемый способ исправления:** Задать светлый фон в `res/values/colors.xml`, оставив `#0A0E17` в `res/values-night/colors.xml`.
- **Риск регрессий:** Очень низкий.
- **Результаты тестов и логи:** Визуальная вспышка на первом кадре отдельным высокоскоростным захватом не фиксировалась; подтверждено инспекцией `res/values/colors.xml:1-3`, `res/values-night/colors.xml:1-3`, `res/values/styles.xml:1-8`.

---

### 5.2. Скачивание музыки и провайдеры (`DL-01`..`DL-08`, `DL-10`, `DL-11`)

> Примечание: находка `DL-09` (падение `:app:lintDebug` в `MediaResponseStatus.kt:27`) объединена с `UI-13` в каноническую запись **`AR-10` [P1]**.

#### `DL-01` — `deferRetry` молча теряет отложенный повтор по `429`/`503` с `Retry-After`, если ограничение получено в состоянии `queued`
- **Уникальный ID:** `DL-01`
- **Приоритет:** `P1`
- **Название:** `deferRetry` молча теряет отложенный повтор по `429`/`503` с `Retry-After`, если ограничение получено в состоянии `queued`
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `downloads` / `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/Models.kt:287-291` (`LibraryDao.deferDownload`); `app/src/main/java/ru/nedotify/app/downloads/Downloads.kt:89-105` (`Downloads.deferRetry`); `app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:192-196, 202-213`
- **Подробное описание:** `Downloads.enqueue(track)` создаёт запись в `offline_downloads` с `state = "queued"`. В `TrackDownloadWorker.doWork()` переход в `"preparing"` выполняется **внутри** лямбды передачи (`TrackDownloadWorker.kt:194`) — уже после того, как `LibraryRepository.downloadWithCandidates` выполнит сетевые вызовы поиска SoundCloud, получения `renditions` и разрешения URL потока. Если любой из этих запросов API возвращает HTTP `429` или `503` с заголовком `Retry-After`, `TrackDownloadWorker` попадает в `catch` при `state == "queued"` и вызывает `downloads.deferRetry(...)`. SQL-запрос `LibraryDao.deferDownload` ограничивает обновление условием `AND state IN ('preparing','downloading')`, обновляет 0 строк, `deferRetry` воспринимает `0` как конкурентную паузу/отмену, не планирует отложенную задачу WorkManager и возвращает `true`, после чего Worker завершается с `Result.success()`.
- **Первопричина:** Несогласованность допустимых состояний: `deferDownload` допускает только `('preparing','downloading')`, тогда как разрешение URL потока (`downloadWithCandidates`) выполняется до перехода из `'queued'` в `'preparing'`; одновременно `deferRetry` трактует `0` обновлённых строк как безопасную отмену и возвращает `true`.
- **Шаги воспроизведения:**
  1. Поставить трек `youtube:TW9d8vYrVFQ` в очередь через `Downloads.enqueue(track)` (состояние в Room: `"queued"`).
  2. Выполнить разрешение кандидатов через `LibraryRepository.downloadWithCandidates` при ответе SoundCloud API `HTTP 429` с `Retry-After: 120`.
  3. Вызвать `downloads.deferRetry(record, notBefore, 1, message)` (как в `TrackDownloadWorker.kt:209`).
- **Ожидаемое поведение:** `generation` обновляется, `retryNotBefore` и `retryAttempts = 1` сохраняются в Room, WorkManager планирует новую задачу с задержкой `120` с.
- **Фактическое поведение:** `dao.deferDownload` обновляет `0` строк, `deferRetry` возвращает `true`, но `retryNotBefore = 0`, `retryAttempts = 0`, `generation` не изменена, отложенная задача WorkManager не создана; после `Result.success()` загрузка навсегда зависает в `"queued"` (до перезапуска, когда `reconcileTrack` переводит её в `"failed"` «Загрузка прервана»).
- **Последствия:** При реальном Rate Limit (429/503) на API поиска или метаданных провайдера (наиболее частый источник 429) механизм `Retry-After` полностью отказывает и загрузка молча теряется.
- **Рекомендуемый способ исправления:**
  1. В `LibraryDao.deferDownload` (`Models.kt:289`) разрешить `state IN ('queued','preparing','downloading')`.
  2. Переводить запись в `"preparing"` до начала `downloadWithCandidates` в `TrackDownloadWorker.kt:192`.
  3. В `Downloads.deferRetry` при `0` затронутых строк проверять текущее состояние в Room перед возвратом `true`.
- **Риск регрессий:** Низкий: условие `WHERE trackId=:id AND generation=:generation` продолжает защищать от перезаписи конкурентной паузы/удаления (которые меняют `generation`).
- **Результаты тестов и логи:** `AuditDownloadsAndroidProbeTest.dl01_deferRetryDrops429WhenStateIsStillQueued` на эмуляторе `Audit` (`emulator-5580`, API 36, лог `android_probe_logcat.log`):  
  `11-26 17:05:00.739 7908 7925 I AuditProbe: DL-01 deferred=true state=queued genSame=true retryNotBefore=0 retryAttempts=0`.

---

#### `DL-02` — `CatalogMatcher.stripArtist` искажает названия треков, начинающиеся с имени исполнителя, отклоняя точное совпадение
- **Уникальный ID:** `DL-02`
- **Приоритет:** `P1`
- **Название:** `CatalogMatcher.stripArtist` искажает названия треков, начинающиеся с имени исполнителя, отклоняя точное совпадение
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt:59-69`
- **Подробное описание:** При сопоставлении метаданных `CatalogMatcher.matches` применяет `stripArtist(rawCandidate)` к названию кандидата, безусловно отрезая префикс `"$artist "` от `normalize(track.title)` без проверки разделителя (`-`, `–`, `—`) и без симметричного применения к `metadata.title`. Если название самой композиции начинается с имени исполнителя (например, трек `"Alice in Wonderland"` исполнителя `"Alice"`), кандидат превращается в `"in wonderland"`, тогда как исходное название остаётся `"alice in wonderland"` (Dice-сходство `0.80 < 0.86`), и точное совпадение отклоняется.
- **Первопричина:** Эвристика `stripArtist` удаляет имя исполнителя из любого начала строки, а не только перед явным разделителем или при отсутствии такого же префикса в `metadata.title`.
- **Шаги воспроизведения:**
  1. Вызвать `CatalogMatcher.match` с `metadata = CatalogTrack("spotify", "s3", "Alice in Wonderland", listOf("Alice"), durationMs = 200_000)`.
  2. Передать кандидата `Track("soundcloud:10", "Alice in Wonderland", "Alice", durationMs = 200_000, source = "soundcloud", sourceId = "10")`.
- **Ожидаемое поведение:** Кандидат с идентичными названием, исполнителем и длительностью принимается с уверенностью `1.0`.
- **Фактическое поведение:** `CatalogMatcher.match` возвращает `null` (отказ подбора и ошибка «Для этой записи нет доступного аудио для скачивания»).
- **Последствия:** Систематический отказ воспроизведения, импорта плейлистов (`CM-04`) и скачивания для треков, чьё название начинается с имени исполнителя + пробел.
- **Рекомендуемый способ исправления:** Не удалять префикс артиста из `track.title`, если `fullTitle` исходно уже совпадает с `normalize(rawCandidate)` или начинается с того же префикса, и требовать явный разделитель (`-`, `–`, `—`, `:`) после имени артиста (либо оценивать максимум по вариантам со снятым префиксом и без снятия).
- **Риск регрессий:** Низкий при прогоне `YouTubeMetadataTest`, `CatalogProvidersTest` и `A6RegressionTest`.
- **Результаты тестов и логи:** `AuditDownloadsJvmProbeTest.newBug_stripArtistCorruptsTitlesStartingWithArtistName` (JVM, `AuditDownloadsJvmProbeTest.xml`):  
  `PROBE_NEW2_STRIP_ARTIST: match=null`.

---

#### `DL-03` — `CatalogMatcher.tokens` отбрасывает односимвольные токены, принимая другие части треков и разных артистов с уверенностью `1.0`
- **Уникальный ID:** `DL-03`
- **Приоритет:** `P1`
- **Название:** `CatalogMatcher.tokens` отбрасывает односимвольные токены, принимая другие части треков и разных артистов с уверенностью `1.0`
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt:40-47`
- **Подробное описание:** Функция `tokens(value)` фильтрует слова условием `it.length > 1`. В результате все однозначные цифры (`1`..`9`), римская цифра `I` и однобуквенные слова/имена (`A`, `B`, `X`, `Я`) удаляются из сравнения. Сходство между `"Symphony Part 1"` и `"Symphony Part 2"`, а также между исполнителями `"DJ A"` и `"DJ B"` вычисляется по множествам `{"symphony", "part"}` и `{"dj"}` и даёт `1.0`.
- **Первопричина:** Отбрасывание токенов длиной 1 символ в `CatalogMatcher.tokens` без сохранения цифр и однобуквенных идентификаторов.
- **Шаги воспроизведения:**
  1. Вызвать `CatalogMatcher.match` для `CatalogTrack("spotify", "s4", "Symphony Part 1", listOf("DJ A"), durationMs = 200_000)`.
  2. Передать кандидата `Track("soundcloud:11", "Symphony Part 2", "DJ B", durationMs = 200_000, source = "soundcloud", sourceId = "11")`.
- **Ожидаемое поведение:** Разные части/номера трека и разные артисты отклоняются (`null`).
- **Фактическое поведение:** Матчер возвращает `Symphony Part 2` от `DJ B` с `confidence = 0.9999999999999999` (`1.0`).
- **Последствия:** Подмена и скачивание неправильной части/номера трека или композиции другого артиста с однобуквенным псевдонимом (в том числе с сохранением неверного трека при импорте плейлиста — см. `CM-04`).
- **Рекомендуемый способ исправления:** Не отфильтровывать токены длиной 1 в `tokens()` (сохранять все цифровые и буквенные токены длиной `>= 1`).
- **Риск регрессий:** Минимальный; при нормализации неалфанумерические разделители уже удалены, поэтому `tokens` длиной 1 — это только реальные буквы и цифры.
- **Результаты тестов и логи:** `AuditDownloadsJvmProbeTest.newBug_singleCharTokensDroppedMatchesWrongPart` (JVM, `AuditDownloadsJvmProbeTest.xml`):  
  `PROBE_NEW3_SINGLE_CHAR_TOKENS: match=Symphony Part 2 artist=DJ B confidence=0.9999999999999999`.

---

#### `DL-04` — `CatalogMatcher` пропускает производные версии (`Nightcore`, `VIP`, `8D`, `Reverb`, `Минус`, `Ускоренный`) и подменяет ими оригинал
- **Уникальный ID:** `DL-04`
- **Приоритет:** `P2`
- **Название:** `CatalogMatcher` пропускает производные версии (`Nightcore`, `VIP`, `8D`, `Reverb`, `Минус`, `Ускоренный`) и подменяет ими оригинал
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt:21-23, 34, 78-81`
- **Подробное описание:** Список `versions` покрывает лишь ограниченный набор тегов и только в одной грамматической форме на русском (`ускоренная`, `замедленная`, `акустическая`). Распространённые на SoundCloud/YouTube производные модификаторы (`nightcore`, `vip`, `bootleg`, `reverb`, `8d`, `bass boosted`, `mashup`, `edit`, `acapella`, `минус`, `минусовка`, `ускоренный`, `замедленный`, `инструментальная`) отсутствуют. На названиях от 5–6 слов добавление одного тега в скобках даёт Dice-сходство `12/13 = 0.923 >= 0.86` и итоговую уверенность `>= 0.95`, поэтому оригинал подменяется модифицированной версией.
- **Первопричина:** Неполный словарь версий и отсутствие префиксного/основного сопоставления русских словоформ в `CatalogMatcher.versions`.
- **Шаги воспроизведения:**
  1. Задать оригинал `"Keep Dancing Through The Night Forever"` (`Artist`, `200_000 ms`).
  2. Прогнать `CatalogMatcher.match` против кандидатов с суффиксами `(Nightcore)`, `(VIP)`, `(8D)`, `(Reverb)`, `(Минус)`, `(Ускоренный)`.
- **Ожидаемое поведение:** Все перечисленные производные/инструментальные/ускоренные версии отклоняются при поиске оригинала.
- **Фактическое поведение:** Все 6 версий приняты матчером.
- **Последствия:** При скачивании треков из Spotify/Deezer/YouTube через SoundCloud (и при импорте плейлистов — см. `CM-04`) пользователь получает Nightcore, минусовку или VIP-переработку вместо оригинала.
- **Рекомендуемый способ исправления:** Расширить `versions` (`nightcore`, `vip`, `bootleg`, `reverb`, `8d`, `mashup`, `bass boosted`, `acapella`, `минус`/`минусовка` и др.) и использовать сопоставление по основам для русских прилагательных (`ускоренн*`, `замедленн*`, `инструментальн*`, `акустическ*`, `концертн*`).
- **Риск регрессий:** Низкий; главное не блокировать валидные оригинальные названия с обычными словами.
- **Результаты тестов и логи:** `AuditDownloadsJvmProbeTest.newBug_missingDerivativeVersionTagsReplaceOriginal` (JVM, `AuditDownloadsJvmProbeTest.xml`):  
  `PROBE_NEW4_DERIVATIVE_VERSIONS: accepted=[Nightcore, VIP, 8D, Reverb, Минус, Ускоренный]`.

---

#### `DL-05` — Проверка progressive-загрузок (`verifyAudio`) не декодирует аудиокадры — файл с валидным заголовком и повреждённым/нулевым телом помечается как «Скачано»
- **Уникальный ID:** `DL-05`
- **Приоритет:** `P2`
- **Название:** Проверка progressive-загрузок (`verifyAudio`) не декодирует аудиокадры — файл с валидным заголовком и повреждённым/нулевым телом помечается как «Скачано»
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `downloads`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt:250-259`; `app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:149-156`
- **Подробное описание:** После исправления прошлой проблемы №12 для HLS было добавлено полное PCM-декодирование через `ExoPlayerAssetLoader` (`verifyHlsAudio`). Однако ветка progressive-загрузок в `DownloadStorage.verifyAudio` (строки `250-259`) по-прежнему вызывает только `MetadataRetriever.retrieveTrackGroups()` и `retrieveTimeline()`. `MetadataRetriever` читает лишь заголовок контейнера (`moov`/`mvhd` в M4A/MP4 или заголовок RIFF) и не декодирует полезную нагрузку. Progressive-файл с корректным `Content-Length` и валидным заголовком, у которого вторая половина `mdat` заполнена нулями или мусором, успешно проходит `downloadCompletion` и `verifyAudio` и публикуется со статусом `complete` («Скачано»).
- **Первопричина:** Полная декодирующая проверка `verifyHlsAudio` подключена только к `if (hls != null)`, а progressive-путь ограничен чтением метаданных контейнера.
- **Шаги воспроизведения:**
  1. Сформировать валидный M4A (`audio/mp4`) длительностью 2 с и обнулить вторую половину полезной нагрузки бокса `mdat`, оставив `ftyp`, заголовок `mdat` и хвостовой `moov` нетронутыми.
  2. Загрузить этот файл через `DownloadStorage.downloader` (progressive HTTP 200 с точным `Content-Length`).
  3. Вызвать `downloadCompletion(...)` и `storage.verifyAudio(id, url, "audio/mp4", 2_000L)`.
- **Ожидаемое поведение:** Повреждённый аудиопоток внутри `mdat` отклоняется ошибкой валидации и не помечается как `complete`.
- **Фактическое поведение:** `downloadCompletion` возвращает `Complete`, `verifyAudio` завершается без ошибок.
- **Последствия:** Битые progressive-файлы (например, MP4/WebM/MP3 от CDN/прокси с повреждённой серединой или хвостом при совпавшем `Content-Length`) получают бейдж «Скачано» и обрываются при офлайн-воспроизведении или экспорте в M4A.
- **Рекомендуемый способ исправления:** Для progressive-аудио также выполнять проверку декодируемой длительности через общий декодер на базе `ExoPlayerAssetLoader` с контролем ошибок декодера и длительности `decodedUs`.
- **Риск регрессий:** Средний: полное декодирование длинных progressive-файлов увеличит время и CPU при завершении загрузки, поэтому для очень длинных треков стоит масштабировать бюджет.
- **Результаты тестов и логи:** `AuditDownloadsAndroidProbeTest.dl05_progressiveM4aWithCorruptZeroedPayloadPassesVerifyAudio` на эмуляторе `Audit` (`emulator-5580`, API 36, `android_probe_logcat.log`):  
  `11-26 17:05:06.879 7908 7925 I AuditProbe: DL-05 progressive M4A with 50% zeroed mdat (18143 bytes) PASSED verifyAudio!`.

---

#### `DL-06` — Холодный резервный поиск SoundCloud при воспроизведении ограничен бюджетом 3 с на запрос (6 с суммарно) при 12-секундном таймауте `scrapeId()`
- **Уникальный ID:** `DL-06`
- **Приоритет:** `P2`
- **Название:** Холодный резервный поиск SoundCloud при воспроизведении ограничен бюджетом 3 с на запрос (6 с суммарно) при 12-секундном таймауте `scrapeId()`
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:129, 622` (`FALLBACK_SEARCH_BUDGET_MS = 6_000L`); `app/src/main/java/ru/nedotify/app/data/Sources.kt:130` (`withTimeout(12_000) { scrapeId() }`)
- **Подробное описание:** Для скачивания холодный поиск SoundCloud получил бюджет `18_000 мс` (`SOUNDCLOUD_COLD_REQUEST_BUDGET_MS`), однако в `LibraryRepository.resolveMatchedRecording` (используется для резервного воспроизведения треков YouTube/Deezer и в проверке поиска `searchEverywhere`) оба запроса `recordingQueries` делят `FALLBACK_SEARCH_BUDGET_MS = 6_000L` (по `3_000 мс` на запрос). Пока `SoundCloudClient.clientId` не получен, получение главной страницы soundcloud.com + загрузка ~3 МБ JS-бандла + `search/tracks` при задержке 6,2 с не успевает за 6 с и откатывается к ошибке `YouTubeGuestAudioUnavailable`.
- **Первопричина:** При исправлении прошлой проблемы №5 бюджет 18 с был добавлен только в `resolveDownload`, но не применён к `resolveMatchedRecording` и `FALLBACK_SEARCH_BUDGET_MS`.
- **Шаги воспроизведения:**
  1. На холодном `LibraryRepository` (без кэшированного `client_id` SoundCloud) настроить ответ `/assets/player.js` с задержкой `6_200 мс` (как в штатном тесте `GuestDownloadTest:235`) и `LOGIN_REQUIRED` от YouTube.
  2. Вызвать `repository.resolve(youtubeTrack)`.
- **Ожидаемое поведение:** Резервный поиск SoundCloud дожидается получения `client_id` и возвращает рабочий поток SoundCloud.
- **Фактическое поведение:** Оба поисковых слайса в `resolveMatchedRecording` срываются по `withinBudget(3_000)`, и воспроизведение падает с `YouTubeGuestAudioUnavailable`.
- **Последствия:** Первое в сеансе воспроизведение YouTube/Deezer-треков с холодным SoundCloud на медленной мобильной сети обрывается ошибкой, даже когда запись доступна на SoundCloud.
- **Рекомендуемый способ исправления:** При отсутствии `clientId` динамически учитывать время холодной инициализации (выделяя на первый холодный запрос достаточную долю бюджета либо прогревая `clientId` фоново).
- **Риск регрессий:** Низкий; общий бюджет `ResolutionCascade` (15 с) по-прежнему ограничивает суммарное время ожидания.
- **Результаты тестов и логи:** `AuditDownloadsAndroidProbeTest.dl06_coldPlaybackFallback6200msTimeout` на эмуляторе `Audit` (`emulator-5580`, API 36, `android_probe_logcat.log`):  
  `11-26 17:05:06.774 7908 7925 I AuditProbe: DL-06 cold playback fallback with 6.2s SC player.js delay: err=YouTubeGuestAudioUnavailable:YouTube не предоставил доступное аудио`.

---

#### `DL-07` — Ошибка CDN 5xx (500/502/504) или сетевой обрыв при передаче прекращают перебор остальных форматов и кандидатов SoundCloud
- **Уникальный ID:** `DL-07`
- **Приоритет:** `P2`
- **Название:** Ошибка CDN 5xx (500/502/504) или сетевой обрыв при передаче прекращают перебор остальных форматов и кандидатов SoundCloud
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `downloads` / `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:240-241` (`canTryAnotherDownloadCandidate`); `app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:229-235, 268-275`
- **Подробное описание:** Функция `canTryAnotherDownloadCandidate(error)` разрешает переход к следующему формату/кандидату только при `mediaResponseStatus(error) in setOf(401, 403, 404, 410) || error is InvalidDownloadedAudio`. Если первый вариант или первый кандидат SoundCloud падает на этапе передачи с HTTP `500`, `502`, `504` или `IOException` (сброс TCP/таймаут CDN), `DownloadResolution.transfer` немедленно выбрасывает исключение, не проверяя HLS-формат того же трека и не проверяя кандидатов №2 и №3.
- **Первопричина:** Слишком узкий белый список условий перебора в `canTryAnotherDownloadCandidate` — серверные ошибки CDN `5xx` и транзиентные ошибки чтения исключены из резервного каскада.
- **Шаги воспроизведения:**
  1. Настроить SoundCloud с двумя подходящими кандидатами (`id=42` и `id=43`).
  2. При передаче файла кандидата `42` вернуть `SourceFailure("Bad Gateway", 502)`.
  3. Вызвать `repository.downloadWithCandidates` с предикатом из `TrackDownloadWorker.kt:240`.
- **Ожидаемое поведение:** Каскад пробует следующий формат/следующего кандидата (`id=43`), у которого CDN отвечает `200 OK`.
- **Фактическое поведение:** `downloadWithCandidates` останавливается на первом кандидате (`attempted=[https://cf-media.sndcdn.com/bad502.mp3]`) и выбрасывает HTTP 502.
- **Последствия:** Отказ одного CDN-узла с 500/502 на стороне первого кандидата блокирует скачивание, даже если второй вариант или второй кандидат полностью исправны.
- **Рекомендуемый способ исправления:** Разрешить `canTryAnotherDownloadCandidate` переходить к следующему варианту/кандидату также при `status in 500..599` (кроме случаев `requestsDelay()`, т. е. 503 с `Retry-After`) и при транзиентном сетевом `IOException`.
- **Риск регрессий:** Низкий: при полном отсутствии интернета остальные кандидаты ограничатся общим `DOWNLOAD_RESOLUTION_BUDGET_MS` (30 с).
- **Результаты тестов и логи:** `AuditDownloadsAndroidProbeTest.dl07_cdn502AbortsAndDl11_deleteTrackOrphansExportWorker` на эмуляторе `Audit` (`android_probe_logcat.log`):  
  `11-26 17:04:59.910 7908 7925 I AuditProbe: DL-07 CDN 502 attempted=[https://cf-media.sndcdn.com/bad502.mp3] err=502`.

---

#### `DL-08` — `SoundCloudClient.search` не фильтрует `policy = BLOCK/SNIP` и `snipped`-потоки, тратя слоты `take(3)` на превью-треки Go+
- **Уникальный ID:** `DL-08`
- **Приоритет:** `P2`
- **Название:** `SoundCloudClient.search` не фильтрует `policy = BLOCK/SNIP` и `snipped`-потоки, тратя слоты `take(3)` на превью-треки Go+
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/Sources.kt:163-173, 324-334` (против `Sources.kt:209-227`); `app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:138, 267` (`.take(3)`)
- **Подробное описание:** В `searchMusicPage` (UI-поиск) SoundCloud отсекает `policy in setOf("BLOCK", "SNIP")` и `snipped`-форматы. Однако метод `SoundCloudClient.search(query)`, используемый в каскадах скачивания и воспроизведения (`LibraryRepository.kt:265, 173`), вызывает `parseTrack` напрямую и пропускает проверку `policy` и `transcodings`. Поскольку `resolveDownload` и `resolveMatchedRecording` берут лишь первые `.take(3)` совпадения (`LibraryRepository.kt:267`), наличие 3 совпадений с `SNIP`/`BLOCK` перед 4-м бесплатным треком исчерпывает все 3 слота на бесполезные запросы `/tracks/{id}` и завершает скачивание отказом, не доходя до 4-го рабочего кандидата.
- **Первопричина:** Отсутствие фильтрации Go+/snipped/blocked записей в `SoundCloudClient.search` при жёстком ограничении `take(3)` у вызывающих каскадов.
- **Шаги воспроизведения:**
  1. Вернуть от `/search/tracks` 4 трека с одинаковыми метаданными: первые 3 с `policy: "SNIP"`/`"BLOCK"` (и только `snipped: true`), 4-й с `policy: "ALLOW"`.
  2. Вызвать `SoundCloudClient.search(...)` и передать первые 3 результата в `renditions(...)`.
- **Ожидаемое поведение:** `SNIP`/`BLOCK` и полностью `snipped`-записи не попадают в топ-3 кандидатов каскада, позволяя дойти до 4-й доступной записи.
- **Фактическое поведение:** `search` возвращает все 4 записи (`[1, 2, 3, 4]`), первые 3 занимают `take(3)` и падают с `SoundCloudFormatUnavailable`, 4-я отбрасывается.
- **Последствия:** Отказы скачивания и резервного воспроизведения при наличии бесплатных загрузок/репостов в результатах поиска ниже Go+-оригиналов.
- **Рекомендуемый способ исправления:** Перенести проверку `policy !in setOf("BLOCK", "SNIP")` и наличия хотя бы одного полного не-DRM перекодирования (как в `searchMusicPage`) в общую фильтрацию треков `SoundCloudClient.search`.
- **Риск регрессий:** Низкий: если в ответе `/search/tracks` поле `media` отсутствует, проверять `policy` только когда оно явно равно `BLOCK`/`SNIP`.
- **Результаты тестов и логи:** `AuditDownloadsJvmProbeTest.newBug_soundCloudSearchIgnoresSnipPolicyWastingTop3Slots` (JVM, `AuditDownloadsJvmProbeTest.xml`):  
  `PROBE_NEW8_SC_SEARCH_SNIP: parsedIds=[1, 2, 3, 4]` / `PROBE_NEW8_TOP3_FAILURES: count=3`.

---

#### `DL-10` — `Downloads.deleteTrack` не отменяет ожидающий `ExportAudioWorker`; линейный backoff экспорта накапливает многоминутные задержки в очереди
- **Уникальный ID:** `DL-10`
- **Приоритет:** `P2`
- **Название:** `Downloads.deleteTrack` не отменяет ожидающий `ExportAudioWorker`; линейный backoff экспорта накапливает многоминутные задержки в очереди
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `downloads`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/downloads/Downloads.kt:114-116, 167-188`; `app/src/main/java/ru/nedotify/app/downloads/ExportAudioWorker.kt:20-27, 41-45`
- **Подробное описание:** 1) При нажатии «Сохранить аудиофайл (M4A)» на ещё скачиваемом треке ставится `ExportAudioWorker`, который ждёт завершения скачивания циклами по 30 с (`withTimeoutOrNull(30_000)`) и при таймауте возвращает `Result.retry()` с `BackoffPolicy.LINEAR, 10s`. При массовой загрузке плейлиста (`Semaphore(2)`) ожидание в очереди может занять несколько минут, за которые задержка backoff вырастает до десятков/сотен секунд — и даже после завершения скачивания экспорт M4A простаивает до истечения backoff. 2) При удалении трека через `Downloads.deleteTrack(id)` (`Downloads.kt:173`) отменяется только `name(id)` (`TrackDownloadWorker`), но не вызывается `cancelAudioExport(id)` (`work.cancelUniqueWork(exportName(id))`). В результате `ExportAudioWorker` просыпается после каскадного удаления строки `offline_downloads`, видит `download == null`, отправляет в `errors` ложное сообщение «Загрузка не завершена. Продолжите скачивание в разделе загрузок» и завершается с `Result.failure()`.
- **Первопричина:** Отсутствие `cancelAudioExport(id)` в `Downloads.deleteTrack(id)` (и в `Downloads.remove(id)` — см. `CM-03`) и выбор polling-стратегии 30s + `Result.retry()` с растущим линейным backoff.
- **Шаги воспроизведения:**
  1. Поставить трек в загрузку, затем сразу выбрать «Сохранить аудиофайл (M4A)».
  2. Пока загрузка не завершена, удалить трек из библиотеки (`LibraryViewModel.deleteTrack` → `Downloads.deleteTrack`).
- **Ожидаемое поведение:** Связанная задача `ExportAudioWorker` тихо отменяется без показа ошибки пользователю; при ожидании завершения очереди экспорт запускается без многоминутного простоя.
- **Фактическое поведение:** `deleteTrack` отменяет только `download-*`, но не `export-download-*`; `ExportAudioWorker` просыпается на `observeDownload` и эмитит `errors.tryEmit("Загрузка не завершена...")`.
- **Последствия:** Ложные сообщения об ошибке после удаления трека и затянутый старт экспорта M4A при пакетных загрузках.
- **Рекомендуемый способ исправления:** Вызывать `work.cancelUniqueWork(exportName(id))` внутри `Downloads.deleteTrack(id)` (и `remove(id)`), а в `ExportAudioWorker` избегать нарастающего backoff при ожидании очереди (например, использовать `Result.retry()` с фиксированным/ограниченным ожиданием или подписку/chain в WorkManager).
- **Риск регрессий:** Низкий при сохранении тестов `AudioFileExporterTest`.
- **Результаты тестов и логи:** Подтверждено анализом кода `Downloads.kt:167-188` и `ExportAudioWorker.kt:20-45` (в `AuditDownloadsAndroidProbeTest` прямой запуск `ExportAudioWorker` в изолированном `Application` тестового раннера невыполним из-за приведения `applicationContext as NeDotifyApp`).

---

#### `DL-11` — Контроль свободного места во время передачи не оставляет резерв и при неизвестном `declared` (HLS/chunked) допускает заполнение диска до 0 байт
- **Уникальный ID:** `DL-11`
- **Приоритет:** `P2`
- **Название:** Контроль свободного места во время передачи не оставляет резерв и при неизвестном `declared` (HLS/chunked) допускает заполнение диска до 0 байт
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `downloads`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:59-61, 103-108`; `app/src/main/java/ru/nedotify/app/downloads/DownloadPolicy.kt:48` (`MIN_FREE_BYTES = 64L * 1024 * 1024`)
- **Подробное описание:** Перед стартом скачивания `TrackDownloadWorker` требует не менее `MIN_FREE_BYTES` (64 МБ) свободного места. Однако во время самой передачи проверка `freeNow < maxOf(0L, declared - bytes)` (строки `103-107`): 1) не вычитает защитный буфер из `freeNow` — файл размером 63 МБ при 64 МБ свободного места доведёт свободное пространство устройства до ~1 МБ; 2) когда `declared <= 0` (HLS без известных длин всех сегментов или progressive без `Content-Length`), `maxOf(0L, declared - bytes)` равно `0L`, поэтому проверка срабатывает лишь при `freeNow < 0` — то есть **после** исчерпания места и вероятного `ENOSPC` в SQLite/Room/WorkManager.
- **Первопричина:** Отсутствие резервного порога (safety headroom) в формуле `freeNow` во время прогресса передачи.
- **Шаги воспроизведения:** Начать скачивание при свободном месте ровно `64 МБ` файла размером `65 МБ` с `Content-Length = -1` (chunked) или HLS без длин сегментов.
- **Ожидаемое поведение:** Загрузка останавливается с `DiskFullException` до критического исчерпания дискового пространства приложения (сохраняя резерв для Room/WorkManager/SimpleCache).
- **Фактическое поведение:** Условие `freeNow < 0` остаётся ложным до полного заполнения раздела (0 байт), рискуя отказом записи в БД Room/WorkManager.
- **Последствия:** Риск сбоя записи базы данных Room/WorkManager и каскадных отказов при малой свободной памяти устройства.
- **Рекомендуемый способ исправления:** Проверять `freeNow < reserveBytes + maxOf(0L, declared - bytes)` (например, с резервом `16–32 МБ`).
- **Риск регрессий:** Минимальный; на устройствах с достаточным местом порог не срабатывает.
- **Результаты тестов и логи:** Физическое заполнение раздела данных эмулятора `Audit` до `<64 МБ` не запускалось во избежание нарушения стабильности среды тестирования; подтверждено анализом кода `TrackDownloadWorker.kt:59-61, 103-108` и `DownloadPolicy.kt:48`.

---

### 5.3. Воспроизведение и музыкальная библиотека (`PL-01`..`PL-05`, `PL-07`, `PL-08`)

> Примечание: находка `PL-06` (проглатывание `TimeoutCancellationException` в `PlaybackConnection.startFlow()`) объединена с канонической записью **`AR-01` [P2]**.  
> Также экспериментально **опровергнуты** 2 исходные гипотезы:
> 1. `PlaybackService.applyQueueModes` (`setShuffleOrder` до `shuffleModeEnabled = true`): проверка `DiagnosticAndroidPlaybackProbeTest.pl03_applyQueueModesOrderCheck_setShuffleOrderBeforeShuffleModeEnabled` на реальном `ExoPlayer` Media3 `1.11.1` показала `DIAG_PL03: actualOrder=4,1,5,0,3,2` — порядок перемешивания сохраняется, дефект отсутствует.
> 2. Потенциальный `TransactionTooLargeException` Binder IPC на очередях 2 000–5 000 треков: проверка `DiagnosticAndroidPlaybackProbeTest.pl05_largeQueue2000And5000TracksOverMedia3ControllerBinder` через реальный `MediaSession` + `MediaController` показала `n=2000 ok=true elapsedMs=39 count=2000 index=1000 err=null` и `n=5000 ok=true elapsedMs=108 count=5000 index=2500 err=null` (`BundleListRetriever` Media3 доставляет до 5 000 треков без ошибок; `QueueSnapshotCodec` сериализует/десериализует 2 000 треков за `4.73 мс`, `53 028` байт).

#### `PL-01` — Сдвиг активного трека в `DualDeckPlayer.detachOfflineSource` при `replacement == null`
- **Уникальный ID:** `PL-01`
- **Приоритет:** `P1`
- **Название:** Сдвиг активного трека в `DualDeckPlayer.detachOfflineSource` при `replacement == null`
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `player`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/player/DualDeckPlayer.kt:169-195` (конкретно строки `180, 188-191`)
- **Подробное описание:** Когда из кэша/загрузок удаляется офлайн-трек, отсутствующий в таблице `tracks` (`replacement == null`, см. `PlaybackService.kt:235`), `DualDeckPlayer.detachOfflineSource` удаляет все вхождения этого `id` из активного `ExoPlayer`, но переносит старый `index = active.currentMediaItemIndex` в `active.seekTo(index, position)` без пересчёта сдвига.
- **Первопричина:** В строке `180` сохраняется `index = active.currentMediaItemIndex`. Далее в строке `189` вызывается `affected.asReversed().forEach(active::removeMediaItem)`. Если хотя бы один удалённый индекс был `< index` (например, удалён трек `a` на индексе `0` во время проигрывания трека `b` на индексе `1`), реальный индекс трека `b` уменьшается на количество удалённых перед ним элементов. Строка `191` всё равно вызывает `active.seekTo(index, position)` со старым индексом `1`, где теперь находится трек `c`.
- **Шаги воспроизведения:**
  1. Сформировать очередь `[a (OfflineAsset), b, c]`.
  2. Начать воспроизведение `b` (индекс `1`) на позиции `3000 ms`.
  3. Вызвать `detachOfflineSource("a", null)` (аналог `DETACH_OFFLINE_COMMAND` при отсутствии строки в `tracks`).
- **Ожидаемое поведение:** Воспроизведение продолжается на треке `b` (новый индекс `0`) на позиции `3000 ms`.
- **Фактическое поведение:** Воспроизведение мгновенно перескакивает на трек `c` (индекс `1`) на позиции `3000 ms`.
- **Последствия:** Неожиданный перескок на следующий трек при удалении/очистке офлайн-копии трека, стоящего раньше в очереди (или переход за пределы очереди при проигрывании последнего элемента).
- **Рекомендуемый способ исправления:** Вычислять новый индекс текущего трека: `val removedBefore = affected.count { it < index }`, `val targetIndex = (index - removedBefore).coerceAtLeast(0)`, а при `removingCurrent` переходить на ближайший выживший элемент с позицией `0L` (либо останавливать, если очередь опустела).
- **Риск регрессий:** Низкий; затрагивает только отключение офлайн-источника с `replacement == null`.
- **Результаты тестов и логи:** `DiagnosticAndroidPlaybackProbeTest.pl01_detachOfflineSourceNullReplacementShiftsPlayingIndexAndLeavesShuffleUnadjusted` на `Audit` (`diag_android_logcat.log`):  
  `DIAG_PL01: beforeId=b afterId=c afterIndex=1 afterPos=3000 shuffleBefore=[2,0,1] shuffleAfter=[1,0]`.

---

#### `PL-02` — Зависание воспроизведения при команде очереди, смене режимов или перемотке во время crossfade boundary-pause
- **Уникальный ID:** `PL-02`
- **Приоритет:** `P1`
- **Название:** Зависание воспроизведения при команде очереди, смене режимов или перемотке во время crossfade boundary-pause
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `player`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/player/DualDeckPlayer.kt:112-115, 206-220, 289, 420, 435-474`; `app/src/main/java/ru/nedotify/app/player/CrossfadePolicy.kt:10-20`
- **Подробное описание:** Во время активного crossfade, если исходящий трек уже дошёл до своего конца и встал на внутреннюю паузу `pauseAtEndOfMediaItems`, любая команда, проходящая через `DualDeckPlayer.command()` (переключение Repeat/Shuffle, перемотка `seekTo`, перемещение/удаление элемента очереди, смена параметров воспроизведения), навсегда оставляет активный декодер на паузе при `DualDeckPlayer.playWhenReady == true`.
- **Первопричина:** В строке `289` выставляется `current.pauseAtEndOfMediaItems = true`. При достижении конца трека `ExoPlayer` устанавливает `playWhenReady = false` с причиной `PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM`, что переводит `transitionRecovery.boundaryPaused = true` (строка `114`). Метод `command()` (строка `420`) вызывает `cancelTransition(false)`, передавая `resumeBoundary = false`. Внутри `cancelTransition` строка `208` (`transitionRecovery.cancel(focusState.canPlay && resumeBoundary)`) сбрасывает `boundaryPaused = false` и возвращает `resume = false`, поэтому `active.play()` (строка `218`) не вызывается. При этом `focusState.requested` остаётся `true`, и при `seekTo` или `repeatMode = REPEAT_MODE_ALL` аудио остаётся остановленным.
- **Шаги воспроизведения:**
  1. Включить crossfade (`crossfadeSeconds = 3`), запустить очередь `[track-1 (5s), track-2 (5s)]` с позиции `3500 ms`.
  2. Дождаться срабатывания boundary-pause на `track-1` (`PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM`).
  3. До завершения `handover()` изменить `repeatMode` (или вызвать `seekTo(1000L)` / `shuffleModeEnabled` / `moveMediaItem`).
- **Ожидаемое поведение:** Crossfade отменяется, а воспроизведение возобновляется согласно `focusState.canPlay` (`active.playWhenReady == true`).
- **Фактическое поведение:** `deck.playWhenReady == true` (UI показывает кнопку Паузы / состояние «играет»), однако `deck.active.playWhenReady == false` и `deck.active.isPlaying == false` — звук пропадает до ручной паузы-запуска пользователем.
- **Последствия:** Тишина при работающем индикаторе воспроизведения при любой попытке перемотать назад или переключить Repeat/Shuffle в последние секунды трека с включённым кроссфейдом.
- **Рекомендуемый способ исправления:** В `command()` передавать `cancelTransition(true)` для команд, не меняющих трек и не останавливающих плеер (`handleSeek` в пределах текущего трека, `handleSetRepeatMode`, `handleSetShuffleModeEnabled`, `handleMoveMediaItems`, `handleRemoveMediaItems`, `handleAddMediaItems`, `handleSetPlaybackParameters`), либо при `transitionRecovery.boundaryPaused` в случае `seekTo` внутри текущего трека явно восстанавливать `active.play()`.
- **Риск регрессий:** Средний — необходимо убедиться, что `handleSetMediaItems` и `handleStop` по-прежнему передают `resumeBoundary = false`, чтобы не запустить старый декодер перед сменой очереди.
- **Результаты тестов и логи:**
  - `DiagnosticAndroidPlaybackProbeTest.pl02_commandDuringCrossfadeBoundaryPauseStrandsPlayback`: `DIAG_PL02: reachedBoundary=true deckPlayWhenReady=true activePlayWhenReady=false activeIsPlaying=false activePos=5017`.
  - `DiagnosticAndroidPlaybackProbeTest.pl02b_seekDuringCrossfadeBoundaryPauseAlsoStrandsPlayback`: `DIAG_PL02B_SEEK: reachedBoundary=true deckPlayWhenReady=true activePlayWhenReady=false activePos=1000`.

---

#### `PL-03` — Кратковременная вспышка «Текст не найден» при смене трека на экране текста песни
- **Уникальный ID:** `PL-03`
- **Приоритет:** `P2`
- **Название:** Кратковременная вспышка «Текст не найден» при смене трека на экране текста песни
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `ui` / `ui.state`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/state/LyricsViewModel.kt:18-23, 33-39`; `app/src/main/java/ru/nedotify/app/ui/LyricsView.kt:332-340, 467-472`; `app/src/main/java/ru/nedotify/app/ui/PlayerScreen.kt:48`
- **Подробное описание:** При переключении с трека A на трек B, когда у пользователя открыта вкладка текста песни (`tab == 2`), экран сначала кратковременно отображает пустое состояние ошибки/отсутствия текста («Текст не найден» + «Повторить поиск»), и только затем переключается на индикатор загрузки («Ищем текст…»).
- **Первопричина:** `LyricsViewModel.init` наблюдает `playback.map { it.id }.distinctUntilChanged()` и при смене трека сбрасывает `_lyricsState.value = LyricsState(trackId = id)` (строка `21`), где по умолчанию `loading = false`, `lines = emptyList()`, `plain = ""`. Загрузка (`loadLyrics()`) инициируется асинхронно со стороны Compose через `LaunchedEffect(now.id, tab)` (`PlayerScreen.kt:48`) уже после коммита кадра. В окне между сбросом `trackId` и запуском `loadLyrics()` выражение `current = state.takeIf { it.trackId == trackId }` в `LyricsView.kt:332` возвращает объект с `loading = false`, и `when` (строки `334-340`) попадает в ветку `LyricsPage.PLAIN` с пустым `plain` (строка `470`: «Текст не найден»).
- **Шаги воспроизведения:**
  1. Открыть полноэкранный плеер → вкладка «Текст».
  2. Нажать «Следующий трек» (переход с трека A на трек B).
- **Ожидаемое поведение:** На время перехода и запуска загрузки отображается `LyricsPage.LOADING` («Ищем текст…»).
- **Фактическое поведение:** Пока `LyricsState(trackId = "B", loading = false)`, `LyricsContent` отображает «Текст не найден» и кнопку «Повторить поиск».
- **Последствия:** Визуальное мерцание текста-заглушки при каждом переключении трека на экране текста.
- **Рекомендуемый способ исправления:** Добавить явный признак завершения загрузки `loaded: Boolean` в `LyricsState` (или запускать `loadLyrics()` непосредственно из `LyricsViewModel` / показывать `LOADING` пока `!current.loaded && current.loading`), чтобы не смешивать начальное состояние до запуска загрузки с завершённым пустым результатом `LyricsResult()`.
- **Риск регрессий:** Низкий; важно проверить кейс, когда загрузка текста действительно завершилась пустым ответом, чтобы UI не застрял в `LOADING`.
- **Результаты тестов и логи:**
  - JVM: `DiagnosticPlaybackLibraryProbeTest.pl04_lyricsStateResetBeforeLoadLeavesLoadingFalseAndContentEmpty` (PASSED).
  - Android Compose: `DiagnosticAndroidPlaybackProbeTest.pl04_lyricsContentFlashesNotFoundWhenStateResetWithoutLoading` (`onNodeWithText("Текст не найден").assertIsDisplayed()` — PASSED).

---

#### `PL-04` — Умные плейлисты задерживают обновление до 30 секунд после изменений библиотеки Room
- **Уникальный ID:** `PL-04`
- **Приоритет:** `P2`
- **Название:** Умные плейлисты задерживают обновление до 30 секунд после изменений библиотеки Room
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/DiscoveryController.kt:36-41, 129-133, 170`
- **Подробное описание:** Открытый умный плейлист (`DiscoveryController.smartTrackState`) использует `limitedDiscoveryRefresh(changes())` с интервалом `30_000 мс`. После первого вычисления списка любые последующие изменения таблиц `Track`, `ListeningSession` и `OfflineDownload` игнорируются в течение 30 секунд.
- **Первопричина:** В `DiscoveryController.kt:36-41` после первой эмиссии `emit(fetch())` выполняется `delay(intervalMs)` (`30_000L`) прямо внутри блока `collect` потока `changes.conflate()`, блокируя обработку следующего события из Room (лайк трека, удаление трека, завершение офлайн-загрузки).
- **Шаги воспроизведения:**
  1. Открыть умный плейлист (например, «Избранное» или «Скачанные»).
  2. Через 100 мс добавить/убрать лайк у трека или удалить трек из библиотеки.
  3. Посмотреть содержимое умного плейлиста в течение следующих 29 секунд.
- **Ожидаемое поведение:** Изменения пользователя (избранное, удаление, завершение загрузки) отражаются в умном плейлисте с коротким debounce (~300–1000 мс).
- **Фактическое поведение:** Список остаётся устаревшим ровно 30 секунд до окончания `delay(30_000)`.
- **Последствия:** Пользователь видит удалённый или разлайкнутый трек в умном плейлисте до 30 секунд и не понимает, сработало ли действие.
- **Рекомендуемый способ исправления:** Разделить быстрое локальное пересчитывание Room-состояния (debounce ~250–500 мс; онлайн-расширение уже кэшируется в `DiscoveryEngine.smartOnlineCache`) и редкий троттлинг сетевого расширения (если кэш пуст).
- **Риск регрессий:** Низкий; при наличии `smartOnlineCache` частая локальная перефильтрация не создаёт лишнего сетевого трафика (при условии не дёргать сеть повторно при пустом результате).
- **Результаты тестов и логи:** `DiagnosticPlaybackLibraryProbeTest.pl06_limitedDiscoveryRefreshDelaysSubsequentLibraryUpdateBy30Seconds` (`TEST-DiagnosticPlaybackLibraryProbeTest.xml` — PASSED).

---

#### `PL-05` — Онлайн-расширение умных плейлистов отбрасывает все рекомендации при `source` = `deezer`, `spotify` или `lmusic` без текстового фильтра
- **Уникальный ID:** `PL-05`
- **Приоритет:** `P2`
- **Название:** Онлайн-расширение умных плейлистов отбрасывает все рекомендации при `source` = `deezer`, `spotify` или `lmusic` без текстового фильтра
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/SmartRules.kt:40-49`; `app/src/main/java/ru/nedotify/app/data/RiffDiscovery.kt:401-434, 651-652, 678-687, 730-747`
- **Подробное описание:** Если пользователь создаёт умный плейлист с фильтром по источнику `deezer`, `spotify` или `lmusic` (без указания `artist` или `query`), метод `SmartRules.supportsOnlineDiscovery()` возвращает `true`, однако онлайн-расширение в `RiffDiscoveryEngine` не может вернуть ни одной рекомендации.
- **Первопричина:** `expandSmartCandidates` (строка `652`) задаёт `allowedSources = setOf(rules.source)` (т. е. `{"deezer"}`, `{"spotify"}` или `{"lmusic"}`). В ветке без текста (`hasExplicitText == false`, строки `678-687`) при наличии истории вкуса вызывается `recommendVibeTracks(..., allowedSources = allowedSources)`. Внутри `recommendVibeTracks` ветки `relatedYouTube` и `relatedSoundCloud` пропускаются, а при резолве всех `DiscoveryHint` (от Last.fm и Deezer) метод `resolveHint` (строка `740`) выполняет `listOf("soundcloud", "youtube").filter { it in allowedSources }`, получая **пустой список**.
- **Шаги воспроизведения:**
  1. Иметь в истории хотя бы один прослушанный/избранный трек (seed).
  2. Создать умный плейлист с правилом `SmartRules(source = "deezer")` (без `artist` и `query`).
  3. Открыть его в онлайн-режиме.
- **Ожидаемое поведение:** Либо `supportsOnlineDiscovery()` возвращает `false` для источников без графа рекомендаций/резолва подсказок, либо `resolveHint` умеет искать в `deezer`/`spotify`/`lmusic` при наличии их в `allowedSources`.
- **Фактическое поведение:** Выполняются сетевые запросы к Last.fm и Deezer API за подсказками, после чего все 100% подсказок молча отбрасываются в `resolveHint`, и возвращаются только случайные совпадения из `artist_search` (или 0 новых треков).
- **Последствия:** Лишние сетевые запросы к Last.fm/Deezer и пустая онлайн-подборка для правил по источнику `deezer`/`spotify`/`lmusic`.
- **Рекомендуемый способ исправления:** Расширить `resolveHint` поддержкой `allowedSources` для `deezer`/`spotify`/`lmusic` либо ограничить `supportsOnlineDiscovery()` случаями с `youtube`/`soundcloud`/`null` или явным текстовым запросом.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `DiagnosticPlaybackLibraryProbeTest.pl08_smartDiscoveryDropsHintsAndYieldsZeroTracksForDeezerSourceWithoutTextFilter` (JVM): `DIAG_SMART_DEEZER: expandedSize=1 localSize=1` — PASSED.

---

#### `PL-07` — Локальное сканирование MediaStore сохраняет `"<unknown>"` как имя исполнителя
- **Уникальный ID:** `PL-07`
- **Приоритет:** `P3`
- **Название:** Локальное сканирование MediaStore сохраняет `"<unknown>"` как имя исполнителя
- **Статус подтверждения:** `Подтверждено живым тестированием`
- **Затронутый модуль:** `data` / `ui`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:513-529`; `app/src/main/java/ru/nedotify/app/data/LocalAudioMetadata.kt`
- **Подробное описание:** При сканировании локальных аудиофайлов без заполненного ID3-тега артиста (например, WAV-файлы) треки отображаются в списке «Файлы», мини-плеере, полноэкранном плеере, очереди, уведомлении Media3 и `MediaSession` с текстом `<unknown>` вместо «Неизвестный исполнитель». *(Смежная проблема N+1 запросов `dao.localTrack()` и JPEG-пережатия обложек в этом же цикле учтена без дублирования в **`AR-05`**.)*
- **Первопричина:** Android MediaStore возвращает системную строку-заглушку `"<unknown>"` для `MediaStore.Audio.Media.ARTIST` при отсутствии тега. `LibraryRepository.kt:519` проверяет только `.ifBlank { "Неизвестный исполнитель" }`, не фильтруя `"<unknown>"` (при том, что `SmartRules`, `BackupMerge.matchable` и `MusicCatalogRepository.knownArtist` уже знают про sentinel `"<unknown>"`).
- **Шаги воспроизведения:**
  1. Поместить WAV-файл без тегов (например, `AuditTrack1.wav`) в `/sdcard/Music/`.
  2. Выполнить сканирование в Настройках («Найти музыку на устройстве»).
  3. Открыть «Библиотека» → «Файлы» и запустить трек.
- **Ожидаемое поведение:** Исполнитель отображается как «Неизвестный исполнитель».
- **Фактическое поведение:** В UI и `MediaSession` отображается строка `<unknown>`.
- **Последствия:** Технический маркер `<unknown>` попадает в пользовательский интерфейс, системные уведомления и историю прослушиваний.
- **Рекомендуемый способ исправления:** В `localMetadataText` / `scanMediaStore` преобразовывать значения `equals("<unknown>", ignoreCase = true)` в пустую строку перед `.ifBlank { "Неизвестный исполнитель" }`.
- **Риск регрессий:** Минимальный; старые записи при необходимости можно нормализовать при повторном сканировании или миграции.
- **Результаты тестов и логи:** Живой прогон на `Audit`: `ui_files_scanned.xml`, `ui_full_player.xml`, `ui_queue.xml`, `dumpsys_media_session_1.txt` (`metadata: size=5, description=AuditTrack2, <unknown>, Music`).

---

#### `PL-08` — Лимит `LIMIT 5000` в `LibraryDao.discoveryCandidates` и асинхронное удаление из контроллера без ожидания закрытия декодера
- **Уникальный ID:** `PL-08`
- **Приоритет:** `P3`
- **Название:** Лимит `LIMIT 5000` в `LibraryDao.discoveryCandidates` и асинхронное удаление из контроллера без ожидания закрытия декодера
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `data` / `ui/state`
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/Models.kt:155-156`; `app/src/main/java/ru/nedotify/app/ui/state/LibraryViewModel.kt:39-44`; `app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt:349-352`; `app/src/main/java/ru/nedotify/app/player/DualDeckPlayer.kt:465-467`
- **Подробное описание:** 1) `LibraryDao.discoveryCandidates` (используется при построении Flow в `DiscoveryEngine`) ограничивает выборку `LIMIT 5000`, хотя `DISCOVERY_CANDIDATES_SQL` сортирует по `favorite DESC, addedAt DESC`. На библиотеках > 5 000 треков старые не-избранные треки никогда не попадают в Flow. 2) `LibraryViewModel.deleteTrack` вызывает `playbackConnection.prepareForRemoval(track.id)`, который вызывает `controller.removeMediaItem(index)` и возвращает управление сразу после отправки команды на главный поток, не дожидаясь `awaitPendingDecoderCommands()` (в отличие от `prepareForOfflineRemoval`); при этом `DualDeckPlayer.handleRemoveMediaItems` вызывает `command()` (останавливающий `standby`), но не очищает список элементов `standby` явно. Для офлайн-файлов физическое удаление на диске дополнительно защищено барьером `offlineReads.withRemoval(id)`.
- **Первопричина:** Жёстко зашитый `LIMIT 5000` в `DISCOVERY_CANDIDATES_SQL` и fire-and-forget удаление через `MediaController.removeMediaItem` без барьера подтверждения декодера.
- **Шаги воспроизведения:** 1) Иметь в Room более 5 000 не-избранных треков и запустить Flow. 2) Удалить трек из библиотеки во время активного кроссфейда/асинхронного чтения декодера.
- **Ожидаемое поведение:** Либо равномерный отбор кандидатов Flow по всей библиотеке, либо документированный предел; синхронизированное снятие элементов очереди до освобождения связанных ресурсов.
- **Фактическое поведение:** Треки за пределами топ-5000 по `favorite DESC, addedAt DESC` отсекаются в SQL; `prepareForRemoval` возвращает управление до фактического завершения команды на декодере.
- **Последствия:** Ограничение разнообразия Flow на сверхбольших коллекциях (>5 000 треков) и узкое окно асинхронности удаления элемента очереди (физическое удаление офлайн-кеша при этом остаётся защищённым `offlineReads.withRemoval`).
- **Рекомендуемый способ исправления:** Для Flow на больших базах (>5 000) использовать стратифицированную или случайную довыборку; в `prepareForRemoval` при удалении офлайн/локального трека дожидаться синхронизации декодера по аналогии с `prepareForOfflineRemoval`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** Живая база >5 000 треков и искусственная гонка декодера в `deleteTrack` в рантайме не запускались; подтверждено прямым анализом кода `Models.kt:155-156`, `LibraryViewModel.kt:39-44`, `PlaybackConnection.kt:349-352`, `DualDeckPlayer.kt:465-467`.

---

### 5.4. Архитектура, производительность, стабильность и безопасность (`AR-01`..`AR-11`)

#### `AR-01` — Тихий провал запуска «Flow» при таймауте (`TimeoutCancellationException` глотается в `PlaybackConnection.task`) *(включает дубль `PL-06`)*
- **Уникальный ID:** `AR-01` *(объединён с `PL-06`)*
- **Приоритет:** `P2`
- **Название:** Тихий провал запуска «Flow» при таймауте (`TimeoutCancellationException` глотается в `PlaybackConnection.task`)
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `ui/state` (`PlaybackConnection`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt:317-337, 377-380`
- **Подробное описание:** В `startFlow()` ожидание начала воспроизведения обёрнуто в `withTimeout(30_000) { playback.first { ... } }` (строка `329`) внутри `task { ... }`. Хелпер `task()` (строки `377-380`) перехватывает `CancellationException` и пробрасывает его выше до `catch (error: Exception)`. Поскольку `TimeoutCancellationException` наследует `CancellationException`, срабатывание таймаута тихо завершает корутину в `SupervisorJob`, оставляя `message.value == null` и автовоспроизведение выключенным.
- **Первопричина:** `withTimeout` выбрасывает `TimeoutCancellationException` (подкласс `CancellationException`), неотличимый в `catch (CancellationException)` от внешней отмены задачи (в отличие от `LyricsViewModel.kt:61`, где `TimeoutCancellationException` обрабатывается отдельно).
- **Шаги воспроизведения:** Нажать «Flow» при зависании подготовки плеера (>30 с) либо выполнить `DiagnosticArchPerfTest.ar01_timeoutCancellationExceptionBypassesTaskErrorHandler`.
- **Ожидаемое поведение:** Через 30 с пользователь видит сообщение об ошибке таймаута («Не удалось запустить Flow вовремя. Повторите попытку»).
- **Фактическое поведение:** Корутина тихо завершается, `message.value` остаётся `null`.
- **Последствия:** Безмолвный отказ кнопки «Flow» через 30 секунд без какого-либо отклика в интерфейсе.
- **Рекомендуемый способ исправления:** Заменить `withTimeout(30_000)` на `withTimeoutOrNull(30_000) { ... } ?: throw SourceFailure("Не удалось запустить Flow вовремя. Повторите попытку")`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `DiagnosticArchPerfTest.ar01_timeoutCancellationExceptionBypassesTaskErrorHandler` (`evidence/TEST-ru.nedotify.app.DiagnosticArchPerfTest.xml` — PASS); подтверждено также анализом кода `PlaybackConnection.kt:317-337, 377-380`.

---

#### `AR-02` — Ошибочное сообщение об очереди при таймауте закрытия офлайн-файла в `PlaybackService`
- **Уникальный ID:** `AR-02`
- **Приоритет:** `P2`
- **Название:** Ошибочное сообщение об очереди при таймауте закрытия офлайн-файла в `PlaybackService`
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `player` (`PlaybackService`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:224-248, 550-580`
- **Подробное описание:** В обработчике `DETACH_OFFLINE_ACTION` (`PlaybackService.kt:236`) вызов `withTimeout(10_000) { decks.awaitPendingDecoderCommands(); app.downloads.offlineReads.awaitClosed(id) }` выполняется внутри `resolveFuture(controller, false) { ... }`. При истечении 10 секунд `TimeoutCancellationException` перехватывается `resolveFuture` как `CancellationException` (строка `564`); поскольку `requestVersion == selectionVersion`, сервис отправляет `SessionError(ERROR_INVALID_STATE, "Не удалось подготовить очередь. Повторите выбор трека")` (строка `569`).
- **Первопричина:** Использование `withTimeout` вместо `withTimeoutOrNull` внутри `resolveFuture`.
- **Шаги воспроизведения:** Удалить офлайн-трек при зависшем чтении >10 с или запустить `DiagnosticArchPerfTest.ar02_timeoutInResolveFutureTriggersQueuePrepErrorMessage`.
- **Ожидаемое поведение:** Сообщение `"Не удалось закрыть скачанный файл. Повторите удаление"` без ложного `SessionError` о подготовке очереди.
- **Фактическое поведение:** Отправляется `"Не удалось подготовить очередь. Повторите выбор трека"`.
- **Последствия:** Дезинформирующее сообщение в снэкбаре и на экране плеера при сбое удаления офлайн-трека.
- **Рекомендуемый способ исправления:** Использовать `withTimeoutOrNull(10_000) { ... } ?: throw SourceFailure("Не удалось закрыть скачанный файл. Повторите удаление")`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** `DiagnosticArchPerfTest.ar02_timeoutInResolveFutureTriggersQueuePrepErrorMessage` (`evidence/TEST-ru.nedotify.app.DiagnosticArchPerfTest.xml` — PASS); подтверждено также анализом кода `PlaybackService.kt:224-248, 550-580`.

---

#### `AR-03` — Системные вызовы `File.canonicalFile` на главном потоке при каждой рекомпозиции `Cover()`
- **Уникальный ID:** `AR-03`
- **Приоритет:** `P2`
- **Название:** Системные вызовы `File.canonicalFile` на главном потоке при каждой рекомпозиции `Cover()`
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `ui` (`Design.kt`), `data` (`ImageHttp.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/Design.kt:183-193`; `app/src/main/java/ru/nedotify/app/data/ImageHttp.kt:88-102`
- **Подробное описание:** `Cover()` (`Design.kt:188`) вызывает `artworkModel(url, LocalOffline.current, context.filesDir)` вне `remember`. Для локальных обложек вида `file:///.../artwork/<sha256>.img` функция дважды вызывает `File.canonicalFile` (`realpath`/`lstat` сисколл к ФС) на Main thread при каждой рекомпозиции строки.
- **Первопричина:** Вызов дисковой проверки `artworkModel` в теле `@Composable` до `remember(...)`.
- **Шаги воспроизведения:** Прокрутка списка локальных треков с обложками или запуск `DiagnosticArchPerfTest.ar03_artworkModelCanonicalFileSyscallOverhead`.
- **Ожидаемое поведение:** Результат `artworkModel(...)` кэшируется через `remember(url, offline, context)`.
- **Фактическое поведение:** Системные вызовы выполняются на каждой рекомпозиции; 5 000 вызовов на JVM заняли `872.35 ms` (`0.174 ms/вызов`).
- **Последствия:** Лишняя I/O-нагрузка на главный поток при скроллинге и анимациях.
- **Рекомендуемый способ исправления:** Перенести `artworkModel(...)` внутрь `remember(url, offline, context)` в `Design.kt:188-189`.
- **Риск регрессий:** Минимальный.
- **Результаты тестов и логи:** `DiagnosticArchPerfTest.ar03_artworkModelCanonicalFileSyscallOverhead` (`evidence/TEST-ru.nedotify.app.DiagnosticArchPerfTest.xml`: `872.35 ms` на 5 000 вызовов); подтверждено также анализом кода `Design.kt:183-193`, `ImageHttp.kt:88-102`.

---

#### `AR-04` — Перекомпозиция `PlayerTimelineContent` на каждом кадре (60–120 FPS) во время воспроизведения
- **Уникальный ID:** `AR-04`
- **Приоритет:** `P2`
- **Название:** Перекомпозиция `PlayerTimelineContent` на каждом кадре (60–120 FPS) во время воспроизведения
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `ui` (`PlayerScreen`, `LyricsPanel`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/PlayerScreen.kt:181-219`; `app/src/main/java/ru/nedotify/app/ui/LyricsPanel.kt:232-237`; `app/src/main/java/ru/nedotify/app/ui/LiquidMotion.kt:252-261`
- **Подробное описание:** В отличие от `MiniProgressBar` (`MiniPlayer.kt:119`), `PlayerTimelineContent` читает `animated?.value?.toLong()` прямо в теле композиции (`PlayerScreen.kt:197`) и передаёт `shown` в `Slider`, `Canvas` и `Text(clock(shown))`. Аниматор `rememberAnimatedPosition` обновляется на каждом кадре, вызывая 60–120 рекомпозиций всего таймлайна в секунду.
- **Первопричина:** Чтение `State<Float>.value` в фазе композиции вместо отложенного чтения в фазе отрисовки (`Canvas`) и `derivedStateOf` для посекундного текста.
- **Шаги воспроизведения:** Открыть полноэкранный плеер или вкладку текста во время воспроизведения трека.
- **Ожидаемое поведение:** Перерисовывается только `Canvas` в draw phase; текст `clock(...)` обновляется 1 раз в секунду.
- **Фактическое поведение:** Полная рекомпозиция `PlayerTimelineContent` происходит на каждом VSync.
- **Последствия:** Лишняя нагрузка на UI thread и расход батареи при открытом полноэкранном плеере.
- **Рекомендуемый способ исправления:** Читать `animated.value` внутри `Canvas` и использовать `derivedStateOf` для секундной текстовой метки времени.
- **Риск регрессий:** Средний — необходимо сохранить корректность перетаскивания (скраббинга) `Slider`.
- **Результаты тестов и логи:** Счётчик рекомпозиций Layout Inspector отдельно не снимался (профилирование на `Audit` сфокусировалось на 1 003-трековом списке и `MiniPlayer`); подтверждено прямым анализом кода `PlayerScreen.kt:181-219`, `LyricsPanel.kt:232-237`, `LiquidMotion.kt:252-261` (в контрасте с `MiniPlayer.kt:119`).

---

#### `AR-05` — Полные выгрузки `allTracks()` в кучу и квадратичный `O(N²)` скан `localTrack()` без индекса в Room
- **Уникальный ID:** `AR-05`
- **Приоритет:** `P2`
- **Название:** Полные выгрузки `allTracks()` в кучу и квадратичный `O(N²)` скан `localTrack()` без индекса в Room
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data` (`Models.kt`, `LibraryRepository.kt`, `LocalAudioMetadata.kt`), `ui/state` (`FeatureViewModel.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/Models.kt:8, 99, 126`; `app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:518-522, 538-540`; `app/src/main/java/ru/nedotify/app/ui/state/FeatureViewModel.kt:28`; `app/src/main/java/ru/nedotify/app/data/LocalAudioMetadata.kt:14-27`
- **Подробное описание:** Таблица `tracks` не имеет индекса на `localUri`. `scanMediaStore()` для каждого файла вызывает `dao.localTrack(uri)` (`O(N²)` перебор) и синхронно пережимает 512px JPEG-обложку (`LocalAudioMetadata.thumbnail`) даже у неизменённых треков, оставляя осиротевшие `.img`-файлы при смене обложки. Дополнительно `FeatureViewModel.releaseDocumentIfUnused` и `LibraryRepository.deleteTrack` загружают всю таблицу через `dao.allTracks()` ради проверки существования одной записи.
- **Первопричина:** Отсутствие составного индекса `(source, localUri)`, DAO-запросов `SELECT EXISTS(...)` и кэш-пропуска уже извлечённых обложек.
- **Шаги воспроизведения:** Запустить сканирование коллекции 1 000+ локальных файлов или выполнить `DiagnosticArchPerfTest.ar05_sqliteLocalTrackScanWithoutIndexIsQuadratic`.
- **Ожидаемое поведение:** Индексированный поиск `O(log N)` (или предзагрузка карты `localUri -> id`) и SQL `EXISTS`.
- **Фактическое поведение:** На 2 000 строках 2 000 запросов `localTrack()` заняли **`282.21 ms`** (`SEARCH tracks USING INDEX index_tracks_source (source=?); USE TEMP B-TREE FOR ORDER BY`) против **`15.03 ms`** с индексом `(source, localUri)` (**18.8× замедление**).
- **Последствия:** Медленное сканирование больших локальных коллекций, лишние аллокации `List<Track>` в куче и накопление осиротевших `.img` на диске.
- **Рекомендуемый способ исправления:** Добавить `Index(value = ["source", "localUri"])` + `MIGRATION_5_6`, SQL-методы `EXISTS(...)` и пропуск перегенерации обложек для неизменённых треков.
- **Риск регрессий:** Средний (потребуется новая миграция Room `v5 → v6` с обновлением `schemas/` и тестов миграции).
- **Результаты тестов и логи:** `DiagnosticArchPerfTest.ar05_sqliteLocalTrackScanWithoutIndexIsQuadratic` (реальный SQLite на JVM, `evidence/TEST-ru.nedotify.app.DiagnosticArchPerfTest.xml`): `282.21 ms` без индекса против `15.03 ms` с индексом (`18.8×`); подтверждено также анализом кода `Models.kt:8, 99, 126`, `LibraryRepository.kt:518-522, 538-540`, `FeatureViewModel.kt:28`, `LocalAudioMetadata.kt:14-27`.

---

#### `AR-06` — Избыточные подписки Flow, дублирующиеся `ContentObserver` и просадки FPS при скролле и переключении вкладок
- **Уникальный ID:** `AR-06`
- **Приоритет:** `P3`
- **Название:** Избыточные подписки Flow, дублирующиеся `ContentObserver` и просадки FPS при скролле и переключении вкладок
- **Статус подтверждения:** `Подтверждено живым тестированием`
- **Затронутый модуль:** `ui` (`TrackRow.kt`, `PlayerScreen.kt`, `MiniPlayer.kt`, `LyricsPanel.kt`, `SettingsScreen.kt`, `MusicApp.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/ui/TrackRow.kt:60-65`; `app/src/main/java/ru/nedotify/app/ui/PlayerScreen.kt:40, 44-45`; `app/src/main/java/ru/nedotify/app/ui/MiniPlayer.kt:83`; `app/src/main/java/ru/nedotify/app/ui/LyricsPanel.kt:76`; `app/src/main/java/ru/nedotify/app/ui/SettingsScreen.kt:175`; `app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:290-291`
- **Подробное описание:** `LibraryTrackRow` открывает 4 `collectAsStateWithLifecycle()` на каждую видимую строку (включая `library.playlists`, что рекомпозирует строки при изменении счётчика любого плейлиста); `PlayerScreen` и `MiniPlayerHost` собирают `library.tracks` и строят индекс заново вместо использования `library.trackIndex`; `LiquidPlayPause` и `LyricsPanel` регистрируют лишние `rememberReducedMotion()` `ContentObserver` при уже доступном `LocalReduceMotion.current`; `SettingsScreen.kt:175` вызывает `themeAccentColors("system", ...)` без `remember`.
- **Первопричина:** Локальное дублирование подписок без подъёма состояния на уровень экрана и переиспользования уже готовых кэшированных потоков/CompositionLocal.
- **Шаги воспроизведения:** Заполнить библиотеку 1 003 треками и выполнить быструю прокрутку `LazyColumn`, воспроизведение с `MiniPlayer` и 20 переключений вкладок на эмуляторе `Audit`.
- **Ожидаемое поведение:** Минимум `Slow UI thread` кадров (<16.6 мс).
- **Фактическое поведение:** На `emulator-5580`: скролл 1 003 треков — **`26.83%` janky frames** (`66/246`, `Slow UI thread: 62`, `p95=65ms`); воспроизведение + MiniPlayer — **`53.74%` janky frames** (`p99=300ms`, `CPU 100%` 1 vCPU); 20 переключений вкладок — **`44.96%` janky frames** (`p99=950ms`, `Slow UI thread: 119`); `18` записей `Choreographer: Skipped 30..92 frames`. *(Часть общей задержки обусловлена программным GPU SwiftShader и debug-сборкой, но высокие значения `Slow UI thread` напрямую отражают нагрузку Compose на Main thread.)*
- **Последствия:** Микрофризы при скроллинге, открытии плеера и навигации на больших библиотеках.
- **Рекомендуемый способ исправления:** Передавать `playlists`/`downloadStates` сверху или читать по открытию меню; использовать `library.trackIndex` и `LocalReduceMotion.current`; закэшировать `themeAccentColors`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** Замеры `gfxinfo` на `emulator-5580` (`evidence/runtime_1000tracks_scroll.txt`, `evidence/runtime_player_1003queue.txt`, `evidence/runtime_stress_tests.txt`, `evidence/logcat_full.txt`); подтверждено также анализом кода `TrackRow.kt:60-65`, `PlayerScreen.kt:40, 44-45`, `MiniPlayer.kt:83`, `LyricsPanel.kt:76`, `SettingsScreen.kt:175`, `MusicApp.kt:290-291`.

---

#### `AR-07` — Необработанные не-`IOException` убивают потребителя `NeDotifyApp.queueWrites` и крашат `WelcomeViewModel.warm()`
- **Уникальный ID:** `AR-07`
- **Приоритет:** `P2`
- **Название:** Необработанные не-`IOException` убивают потребителя `NeDotifyApp.queueWrites` и крашат `WelcomeViewModel.warm()`
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `app` (`NeDotifyApp.kt`), `ui/state` (`WelcomeViewModel.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/NeDotifyApp.kt:69-76`; `app/src/main/java/ru/nedotify/app/ui/state/WelcomeViewModel.kt:152-159`
- **Подробное описание:** Цикл `for (snapshot in queueWrites)` в `NeDotifyApp` ловит только `IOException`: любое другое `Exception` (например, `IllegalStateException`/`ClassCastException` из DataStore) выводит исключение наружу (краш процесса в отсутствие `CoroutineExceptionHandler` либо вечная смерть consumer-корутины с потерей всех последующих `saveQueue()`). В `WelcomeViewModel.warm()` корутина `viewModelScope.launch { delay(350); repository.discoveryEngine.warmStarterRecommendations(artists) }` вообще не обёрнута в `try/catch` и падает при ошибке `isOffline()`.
- **Первопричина:** Узкий `catch (IOException)` в consumer-цикле канала и отсутствие `try/catch` в фоновой задаче `warm()`.
- **Шаги воспроизведения:** Выполнить `DiagnosticArchPerfTest.ar07_queueWritesConsumerDiesOnNonIoExceptionAndWarmThrowsUncaught`.
- **Ожидаемое поведение:** Исключения логируются без падения потребителя очереди и без неперехваченного краша `WelcomeViewModel`.
- **Фактическое поведение:** Потребитель `queueWrites` умирает (`snap2-after-death` потерян); `warmStarterRecommendations` выбрасывает неперехваченный `IllegalStateException`.
- **Последствия:** Полная остановка сохранения очереди воспроизведения или падение приложения при сбое DataStore.
- **Рекомендуемый способ исправления:** Ловить `CancellationException` (rethrow) + `Exception` (логирование/игнор) в обоих местах.
- **Риск регрессий:** Минимальный.
- **Результаты тестов и логи:** `DiagnosticArchPerfTest.ar07_queueWritesConsumerDiesOnNonIoExceptionAndWarmThrowsUncaught` (`evidence/TEST-ru.nedotify.app.DiagnosticArchPerfTest.xml` — PASS); подтверждено также анализом кода `NeDotifyApp.kt:69-76` и `WelcomeViewModel.kt:152-159`.

---

#### `AR-08` — Отмена текущего запроса рекомендаций при возврате на «Главную» (`force = true`)
- **Уникальный ID:** `AR-08`
- **Приоритет:** `P3`
- **Название:** Отмена текущего запроса рекомендаций при возврате на «Главную» (`force = true`)
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data` (`DiscoveryController.kt`), `ui` (`HomeScreen.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/DiscoveryController.kt:188`; `app/src/main/java/ru/nedotify/app/ui/HomeScreen.kt:33`
- **Подробное описание:** `HomeScreen` при каждом входе в композицию вызывает `loadRecommendations()`, который вызывает `recommendationsLoader.request(force = true)` вместо `force = false`. Если загрузка ещё не завершилась, возврат на вкладку отменяет активный сетевой запрос и перезапускает его с нуля.
- **Первопричина:** Ошибочный параметр `force = true` в методе пассивной инициализации экрана.
- **Шаги воспроизведения:** Перейти на «Главную» во время загрузки рекомендаций, переключиться на другую вкладку и вернуться обратно (или запустить `DiagnosticArchPerfTest.ar08_recommendationLoaderForceTrueCancelsInFlightRequest`).
- **Ожидаемое поведение:** Повторный визит на вкладку не отменяет выполняющийся запрос.
- **Фактическое поведение:** Первый запрос отменяется (`started=2, cancelled=1, completed=1`).
- **Последствия:** Лишний сетевой трафик и мигание индикатора загрузки.
- **Рекомендуемый способ исправления:** Изменить `force = true` на `force = false` в `DiscoveryController.kt:188`.
- **Риск регрессий:** Минимальный.
- **Результаты тестов и логи:** `DiagnosticArchPerfTest.ar08_recommendationLoaderForceTrueCancelsInFlightRequest` (`evidence/TEST-ru.nedotify.app.DiagnosticArchPerfTest.xml` — PASS); подтверждено также анализом кода `DiscoveryController.kt:188` и `HomeScreen.kt:33`.

---

#### `AR-09` — Осиротевшие временные файлы/записи (`PlaylistLinkImportWorker`, `AudioFileExporter`) и отсутствие таймаута в `DownloadsViewModel.removeDownload`
- **Уникальный ID:** `AR-09`
- **Приоритет:** `P3`
- **Название:** Осиротевшие временные файлы/записи (`PlaylistLinkImportWorker`, `AudioFileExporter`) и отсутствие таймаута в `DownloadsViewModel.removeDownload`
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `data` (`BackgroundSetupWorkers.kt`), `ui/state` (`DownloadsViewModel.kt`), `downloads` (`AudioFileExporter.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/BackgroundSetupWorkers.kt:73, 111-145`; `app/src/main/java/ru/nedotify/app/ui/state/DownloadsViewModel.kt:51-62`; `app/src/main/java/ru/nedotify/app/downloads/AudioFileExporter.kt:118-139`
- **Подробное описание:** 1) `PlaylistLinkImportWorker` очищает `setup-playlist-<uuid>.json` только до `catch`/`finally` (строка `135`), оставляя временный файл при сбое/отмене уже после `acknowledgeWelcomeWork` (строка `73`); 2) `DownloadsViewModel.removeDownload()` ждёт `observeDownload(id).first { ... }` без таймаута; 3) `AudioFileExporter.publish()` не удаляет использованные записи `audio-export-publications` из `SharedPreferences`.
- **Первопричина:** Неполная очистка в `finally` и отсутствие `withTimeoutOrNull` в UI-ожидании удаления.
- **Шаги воспроизведения:** Сбой/отмена `PlaylistLinkImportWorker` до строки `135`; зависание `RemoveDownloadWorker`; многократный экспорт аудио в M4A.
- **Ожидаемое поведение:** Cleanup временных файлов и журнала выполняется при терминальном исходе; UI-ожидание ограничено таймаутом.
- **Фактическое поведение:** Мелкие staging-файлы и записи SharedPreferences накапливаются; при зависании воркера корутина `removeDownload` ждёт бесконечно.
- **Последствия:** Незначительный остаточный мусор на диске и возможное зависание корутины удаления в UI.
- **Рекомендуемый способ исправления:** Удалять staging/journal при терминальном завершении в `finally` и добавить `withTimeoutOrNull` в `removeDownload`.
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** В рантайме с искусственным зависанием `RemoveDownloadWorker` или отменой `PlaylistLinkImportWorker` не воспроизводилось; подтверждено прямым анализом кода `BackgroundSetupWorkers.kt:73, 111-145`, `DownloadsViewModel.kt:51-62`, `AudioFileExporter.kt:118-139`.

---

#### `AR-10` — Сломанный lint-гейт релиза (`UnsafeOptInUsageError` в `MediaResponseStatus.kt`) и 11 предупреждений Lint *(объединяет `UI-13` и `DL-09`)*
- **Уникальный ID:** `AR-10` *(объединяет `UI-13` и `DL-09`)*
- **Приоритет:** `P1`
- **Название:** Сломанный lint-гейт релиза (`UnsafeOptInUsageError` в `MediaResponseStatus.kt`) и 11 предупреждений Lint
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `downloads` (`MediaResponseStatus.kt`), `app` (`app/build.gradle`, `AndroidManifest.xml`, `ui`, `data`)
- **Файл и конкретные строки кода:**
  - **Ошибка (Error):** `app/src/main/java/ru/nedotify/app/downloads/MediaResponseStatus.kt:27-29`; `app/build.gradle:44` (`lint { abortOnError = true }`)
  - **11 предупреждений (Warnings):**
    - `InlinedApi` (1): `app/src/main/java/ru/nedotify/app/ui/WelcomePermissions.kt:39` (`POST_NOTIFICATIONS` при `minSdk = 31`)
    - `ModifierFactoryExtensionFunction` (1): `app/src/main/java/ru/nedotify/app/ui/LiquidMotion.kt:191` (`liquidEntrance`)
    - `ModifierParameter` (1): `app/src/main/java/ru/nedotify/app/ui/LiquidAppChrome.kt:44`
    - `ExportedService` (1): `app/src/main/AndroidManifest.xml:29` (см. также `AR-11`)
    - `ObsoleteSdkInt` (4): `Design.kt:119, 139`; `SettingsScreen.kt:179`; `TrackDownloadWorker.kt:223` (`SDK_INT >= 29/31` при `minSdk = 31`)
    - `UseKtx` (3): `ArtworkAtmosphere.kt:59`; `AudioFileExporter.kt:118`; `LibraryRepository.kt:414`
- **Подробное описание:** Метод `downloadRetryNotBefore()` в `MediaResponseStatus.kt` обращается к `cause.headerFields` у `HttpDataSource.InvalidResponseCodeException`, помеченного `@UnstableApi` в Media3, без аннотации `@OptIn(UnstableApi::class)` или `@UnstableApi`. Так как в `app/build.gradle:44` задано `lint { abortOnError = true }`, задача `:app:lintDebug` (и штатный скрипт `verify.ps1`) завершается с кодом выхода `1`. Дополнительно отчёт фиксирует 11 предупреждений в UI, Manifest, Downloads и Data.
- **Первопричина:** При добавлении чтения `Retry-After` из `InvalidResponseCodeException.headerFields` в незафиксированной правке `MediaResponseStatus.kt` забыта аннотация `@OptIn(androidx.media3.common.util.UnstableApi::class)`; сопутствующие предупреждения накопились при переносе UI/сервиса и повышении `minSdk` до `31`.
- **Шаги воспроизведения:** Запустить `powershell -NoProfile -ExecutionPolicy Bypass -File verify.ps1 -Tasks ":app:lintDebug"` (или `verify.ps1` целиком).
- **Ожидаемое поведение:** `:app:lintDebug` и `verify.ps1` завершаются успешно (`BUILD SUCCESSFUL`).
- **Фактическое поведение:** Сборка падает с кодом `1`: `MediaResponseStatus.kt:27: Error: This declaration is opt-in and its usage should be marked with @androidx.media3.common.util.UnstableApi or @OptIn(...) [UnsafeOptInUsageError]` (`1 error, 11 warnings`).
- **Последствия:** Штатный gate-скрипт `verify.ps1` не проходит; автоматическая релизная проверка заблокирована.
- **Рекомендуемый способ исправления:** Добавить `@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)` на `downloadRetryNotBefore` в `MediaResponseStatus.kt:22`; устранить `InlinedApi` в `WelcomePermissions.kt:39`, `Modifier`-замечания в `LiquidMotion.kt`/`LiquidAppChrome.kt`, избыточные `SDK_INT`-проверки и `UseKtx`-предупреждения.
- **Риск регрессий:** Нулевой/минимальный для добавления `@OptIn`.
- **Результаты тестов и логи:** `verify.ps1 -Tasks ":app:lintDebug"` и полный прогон `verify.ps1` (`evidence/lint-results-debug.txt`: `1 error, 11 warnings`, `BUILD FAILED in 10s` при изолированном `:app:lintDebug` и `BUILD FAILED in 2m 25s` в полном `verify.ps1`).

---

#### `AR-11` — Незащищённый `ACTION_MEDIA_BUTTON` на экспортированном `PlaybackService` (предупреждение Lint `ExportedService`)
- **Уникальный ID:** `AR-11`
- **Приоритет:** `P3`
- **Название:** Незащищённый `ACTION_MEDIA_BUTTON` на экспортированном `PlaybackService` (предупреждение Lint `ExportedService`)
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `player` (`AndroidManifest.xml`, `PlaybackService.kt`)
- **Файл и конкретные строки кода:** `app/src/main/AndroidManifest.xml:29-32`; `app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:662-689`
- **Подробное описание:** `PlaybackService` экспортирован (`android:exported="true"`) без `android:permission`. Хотя `onConnect()` проверяет `controller.packageName == packageName || controller.isTrusted`, метод `onStartCommand()` (строки `662-676`) вызывает `startTemporaryForeground()` при любом явном `Intent` с `ACTION_MEDIA_BUTTON` и `KeyEvent` от стороннего приложения, запуская сервис, Room/`DualDeckPlayer` и уведомление `"playback-start"` на 10 секунд.
- **Первопричина:** Отсутствие фильтрации отправителя в `onStartCommand()` для прямого запуска `PlaybackService`.
- **Шаги воспроизведения:** Отправка сторонним приложением `startForegroundService` на `PlaybackService` с `Intent(ACTION_MEDIA_BUTTON)` и `EXTRA_KEY_EVENT`.
- **Ожидаемое поведение:** Сторонние недоверенные приложения не могут вызывать foreground-уведомление обходным путём.
- **Фактическое поведение:** `startTemporaryForeground()` срабатывает до проверки доверия сессии.
- **Последствия:** Локальный DoS (холодный старт аудиодвижка и 10-секундное уведомление от постороннего приложения).
- **Рекомендуемый способ исправления:** Принимать прямые `ACTION_MEDIA_BUTTON` только через системный `MediaButtonReceiver` / доверенную `MediaSession` или проверять источник запуска.
- **Риск регрессий:** Средний (необходимо проверить пробуждение воспроизведения с Bluetooth-гарнитуры).
- **Результаты тестов и логи:** Атака от стороннего APK в рантайме не запускалась; подтверждено анализом кода `PlaybackService.kt:662-689` и отчётом Gradle Lint `ExportedService` (`evidence/lint-results-debug.txt`, warning на `AndroidManifest.xml:29`).

---

### 5.5. Межмодульные взаимодействия (`CM-01`..`CM-03` + `CM-04`)

#### `CM-01` — Карточки Spotify/iTunes с `temporaryUnverified = true` в Поиске 100% отказывают при воспроизведении в гостевом режиме, хотя Скачивание и `CatalogBrowser` воспроизводят/скачивают их через SoundCloud
- **Уникальный ID:** `CM-01`
- **Приоритет:** `P1`
- **Название:** Карточки Spotify/iTunes с `temporaryUnverified = true` в Поиске 100% отказывают при воспроизведении в гостевом режиме, хотя Скачивание и `CatalogBrowser` воспроизводят/скачивают их через SoundCloud
- **Статус подтверждения:** `Воспроизведено на JVM`
- **Затронутый модуль:** `data` (`ExtraTrackSources.kt`, `MusicSearch.kt`, `LibraryRepository.kt`) ↔ `ui` (`SearchContent.kt`, `SearchScreen.kt`, `TrackRow.kt`, `PlaybackConnection.kt`)
- **Файл и конкретные строки кода:**
  - `app/src/main/java/ru/nedotify/app/data/ExtraTrackSources.kt:78-82` (`catalogueAudioSources`)
  - `app/src/main/java/ru/nedotify/app/data/MusicSearch.kt:57-85` (`publishAvailableSearchHits`)
  - `app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:84-101` (`playbackResolutionAttempts`), `239-276` (`resolveDownload`), `546-550` (`preparePlayback`)
  - `app/src/main/java/ru/nedotify/app/ui/state/ConnectionsViewModel.kt:102-106` (`playableCatalogTrack`)
  - `app/src/main/java/ru/nedotify/app/ui/SearchContent.kt:67-93`
- **Подробное описание:** После исправления прошлой проблемы №4 поиск оставляет карточки Spotify/iTunes с флагом `temporaryUnverified = true` («Доступность аудио не подтверждена»), если проба воспроизведения провалилась (в гостевом режиме YouTube возвращает `YouTubeGuestAudioUnavailable`). Однако поведение трёх смежных модулей для одного и того же `source = "spotify"` (включая `spotify:itunes_*`) противоречит друг другу:
  1. **Скачивание** (`LibraryRepository.resolveDownload`, строки `239-276`): при `catalogueAudioSources(track.source).isNotEmpty()` ищет и скачивает трек через **SoundCloud**.
  2. **`CatalogBrowser` и импорт плейлистов Spotify** (`ConnectionsViewModel.playableCatalogTrack`, строка `105`; `CatalogImportController.kt:236`): вызывают `CatalogMatcher.resolve(item, listOf(soundCloud::search, youtube::search))` и **успешно воспроизводят/импортируют через SoundCloud**.
  3. **Потоковое воспроизведение из Поиска/Библиотеки** (`LibraryRepository.playbackResolutionAttempts`, строки `84-100`): опирается на `catalogueAudioSources("spotify")`, который в `ExtraTrackSources.kt:79` возвращает **только `listOf("youtube")`** (в отличие от `"deezer"` → `listOf("youtube", "soundcloud")`).
  В итоге нажатие на карточку `temporaryUnverified` (`SearchContent.kt:92` → `TrackRow.kt:68` → `PlaybackConnection.play`) **никогда не обращается к SoundCloud** и всегда падает. Более того, `PlaybackConnection.playSelected` → `LibraryRepository.preparePlayback` (`LibraryRepository.kt:549`) вызывает `dao.ensureTracks(playable)` **до** проверки доступности аудио в `ResolvingMediaSource`, из-за чего невоспроизводимая карточка навсегда оседает в таблице `tracks` (и всплывает в секции «Из вашей музыки» на экране Поиска, `SearchScreen.kt:48`).
- **Первопричина:** `ExtraTrackSources.catalogueAudioSources("spotify")` ограничен `listOf("youtube")` (закреплено в `ExtraTrackSourcesTest.kt:28`), что не согласуется с маршрутом SoundCloud в `resolveDownload`, `CatalogImportController` и `ConnectionsViewModel`.
- **Шаги воспроизведения:**
  1. В гостевом режиме (YouTube блокирует аудиопоток) найти трек через поиск (например, карточку iTunes `spotify:itunes_52`).
  2. Карточка появляется с подписью «Доступность аудио не подтверждена» (`temporaryUnverified = true`).
  3. Нажать «Скачать для офлайн» → скачивается через SoundCloud. Нажать на саму карточку для воспроизведения → отказ.
- **Ожидаемое поведение:** Если приложение разрешает скачивать и проигрывать треки Spotify/iTunes через SoundCloud, потоковое воспроизведение карточки из Поиска также использует резервный маршрут SoundCloud (либо честно блокируется на уровне карточки без записи мёртвой строки в Room).
- **Фактическое поведение:** На одной и той же карточке меню «Скачать» работает и `CatalogBrowser` играет через SoundCloud, но тап «Слушать» 100% падает с `"Подходящая версия трека не найдена в аудиоисточниках"`, предварительно сохраняя трек в таблицу `tracks`.
- **Последствия:** Массовый отказ воспроизведения карточек Spotify/iTunes из поиска при гостевом использовании и засорение таблицы `tracks` мёртвыми записями.
- **Рекомендуемый способ исправления:**
  1. В `ExtraTrackSources.catalogueAudioSources("spotify")` рассмотреть добавление `"soundcloud"` после `"youtube"` (синхронизировав `ExtraTrackSourcesTest.kt:28` с `resolveDownload` и `ConnectionsViewModel`).
  2. Не фиксировать в `tracks` временные непроверенные треки до успешного старта воспроизведения (либо очищать их при провале единственной попытки).
- **Риск регрессий:** Низкий–средний: потребуется обновить тест `ExtraTrackSourcesTest.catalogueTracksKeepIdentityWithoutUsingPreviewUrls` и проверить бюджет `RESOLUTION_BUDGET_MS` (15 с) на последовательность YouTube (5 с) + SoundCloud.
- **Результаты тестов и логи:** `AuditCrossModuleProbeTest.cm01_spotifyItunesCardBlockedFromSoundCloudPlaybackYetResolvedInCatalogAndDownload` (`evidence/TEST-ru.nedotify.app.data.AuditCrossModuleProbeTest.xml`):  
  `CM-01 PROBE: catalogueAudioSources(spotify)=[youtube] hit.temporaryUnverified=true catalogResolved=soundcloud:999`; подтверждено также анализом кода `ExtraTrackSources.kt:78-82`, `MusicSearch.kt:57-85`, `LibraryRepository.kt:84-101, 239-276, 546-550`, `ConnectionsViewModel.kt:102-106`, `SearchContent.kt:67-93`.

---

#### `CM-02` — Превью SoundCloud Go+ (`policy = "SNIP"` / `snipped: true`, `0:30`) проникают в `ArtistScreen`, `AlbumScreen`, `PlaylistLinkImporter` и `RiffDiscovery`, после чего падают с вводящим в заблуждение сообщением «SoundCloud изменил формат записи»
- **Уникальный ID:** `CM-02`
- **Приоритет:** `P2`
- **Название:** Превью SoundCloud Go+ (`policy = "SNIP"` / `snipped: true`, `0:30`) проникают в `ArtistScreen`, `AlbumScreen`, `PlaylistLinkImporter` и `RiffDiscovery`, после чего падают с вводящим в заблуждение сообщением «SoundCloud изменил формат записи»
- **Статус подтверждения:** `Воспроизведено на Android`
- **Затронутый модуль:** `data` (`Sources.kt`, `CatalogImportController.kt`, `RiffDiscovery.kt`) ↔ `ui` (`CatalogScreens.kt`) ↔ `downloads` (`TrackDownloadWorker.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/data/Sources.kt:163-173` (`parseTrack`), `209-227` (`searchMusicPage`), `243, 245` (`artistPage`), `286, 296, 311` (`albumPage`/`playlist`/`playlistTracks`), `341` (`related`); `app/src/main/java/ru/nedotify/app/ui/CatalogScreens.kt:140, 165, 254`; `app/src/main/java/ru/nedotify/app/data/CatalogImportController.kt:235`
- **Подробное описание:** В поиске треков `SoundCloudClient.searchMusicPage` (`Sources.kt:209-227`) проверяет `policy in setOf("BLOCK", "SNIP")` и фильтрует перекодирования через `!it.optBoolean("snipped") && "snip" !in preset`, помечая Go+-превью как `cataloguePlayable = false`. Однако все остальные точки входа `SoundCloudClient` — `artistPage` (`243, 245`), `albumPage` (`286` → `playlistTracks:311`), `playlist` (`296` → `playlistTracks:311`, используется в `PlaylistLinkImporter`) и `related` (`341`, используется в `RiffDiscovery`) — вызывают `::parseTrack` напрямую без фильтрации `policy` и `snipped`-форматов (`streamable` у превью равен `true`). В результате: 1) на `ArtistScreen` и `AlbumScreen` отображаются 30-секундные Go+-превью с активными кнопками «Слушать», «Слушать альбом» и «Скачать для офлайн»; 2) при попытке воспроизведения или скачивания `SoundCloudClient.renditions` отклоняет `snipped`-потоки с ложным текстом `"SoundCloud изменил формат записи. Найдите трек в поиске заново"`, уже сохранив нерабочий трек в Room (`Из вашей музыки`); 3) импорт плейлиста SoundCloud сохраняет эти превью-заглушки напрямую через `directPlaylistTrack()`.
- **Первопричина:** Проверка доступности полного аудиопотока (`policy` и не-`snipped` transcodings) реализована локально только внутри `searchMusicPage`, а не в общем разборе/фильтре треков `SoundCloudClient`.
- **Шаги воспроизведения:**
  1. На эмуляторе `Audit` открыть Поиск → найти `Linkin Park` → открыть исполнителя `LINKIN PARK` → вкладка «Альбомы» → `From Zero (Deluxe Edition)`.
  2. Наблюдать треки длительностью `0:30` (`The Emptiness Machine`, `Cut the Bridge`, `Heavy Is the Crown`).
  3. Открыть меню трека → «Скачать для офлайн» и перейти в «Библиотека» → «Офлайн».
- **Ожидаемое поведение:** Go+ `SNIP`/`BLOCK` превью-треки отфильтровываются или помечаются как недоступные превью, не засоряют `tracks` и не падают с ложной ошибкой «SoundCloud изменил формат записи».
- **Фактическое поведение:** В `15_downloads.xml` загрузка падает с `"SoundCloud изменил формат записи. Найдите трек в поиске заново"`, в `07_album_track2_tap.xml` воспроизведение срывается, а `The Emptiness Machine` оказывается в `Из вашей музыки` (`19_back.xml`).
- **Последствия:** Массовые отказы воспроизведения и скачивания в альбомах и профилях артистов SoundCloud и вводящая в заблуждение диагностика ошибки.
- **Рекомендуемый способ исправления:** Выделить общий фильтр полного аудио из `searchMusicPage` (`Sources.kt:210-226`) и применять его в `artistPage`, `playlistTracks` (`albumPage`/`playlist`) и `related`.
- **Риск регрессий:** Низкий: на альбомах с бесплатными треками (проверено вживую на `madk1d / sexyswag`) все треки с `policy = "ALLOW"` сохранятся полностью.
- **Результаты тестов и логи:**
  - Live `Audit`: `evidence/05_album_sc.xml`, `evidence/07_album_track2_tap.xml`, `evidence/08_artist.xml`, `evidence/10_album_from_zero.xml`, `evidence/15_downloads.xml`, `evidence/19_back.xml`.
  - JVM: `AuditCrossModuleProbeTest.cm02_soundCloudSnipTracksLeakThroughArtistAlbumPlaylistAndRelatedPages` (`evidence/TEST-ru.nedotify.app.data.AuditCrossModuleProbeTest.xml`):  
    `CM-02 PROBE: searchPlayable=false artist=1 album=1 playlist=1 related=1 renditionErr='SoundCloud изменил формат записи. Найдите трек в поиске заново'`.

---

#### `CM-03` — `Downloads.remove(id)` не отменяет ожидающий `ExportAudioWorker` (расширение `DL-10`), а `Downloads.errors` (`extraBufferCapacity = 1`) теряет уведомления об экспорте M4A вне активного `DownloadsViewModel`
- **Уникальный ID:** `CM-03`
- **Приоритет:** `P2`
- **Название:** `Downloads.remove(id)` не отменяет ожидающий `ExportAudioWorker` (расширение `DL-10`), а `Downloads.errors` (`extraBufferCapacity = 1`) теряет уведомления об экспорте M4A вне активного `DownloadsViewModel`
- **Статус подтверждения:** `Подтверждено анализом кода`
- **Затронутый модуль:** `downloads` (`Downloads.kt`, `ExportAudioWorker.kt`) ↔ `ui/state` (`DownloadsViewModel.kt`)
- **Файл и конкретные строки кода:** `app/src/main/java/ru/nedotify/app/downloads/Downloads.kt:46, 119-121, 139-145, 158-165, 167-188`; `app/src/main/java/ru/nedotify/app/downloads/ExportAudioWorker.kt:20-45`; `app/src/main/java/ru/nedotify/app/ui/state/DownloadsViewModel.kt:32, 51-62`
- **Подробное описание:** В дополнение к `DL-10` (где `Downloads.deleteTrack` не вызывает `cancelAudioExport(id)`): 1) `Downloads.remove(id)` (`Downloads.kt:158-165`), вызываемый при удалении/отмене загрузки на экране «Загрузки» (`DownloadsViewModel.removeDownload`), также **не вызывает `cancelAudioExport(id)`**. Если пользователь поставил трек в загрузку, сразу нажал «Сохранить аудиофайл (M4A)», а затем удалил/отменил загрузку, `ExportAudioWorker` пробуждается от перехода Room-строки в `"removing"` (`ExportAudioWorker.kt:21`), попадает в ветку `else` (`41-45`) и отправляет ложное сообщение `"Загрузка не завершена. Продолжите скачивание в разделе загрузок"`. 2) Канал `Downloads.errors` (`Downloads.kt:46`) объявлен как `MutableSharedFlow<String>(extraBufferCapacity = 1)` без `replay` и без системного уведомления, а собирается только внутри `DownloadsViewModel.init` (`DownloadsViewModel.kt:32`). Если `ExportAudioWorker` завершается в фоне до создания `DownloadsViewModel` или два экспорта/ошибки происходят одновременно, `errors.tryEmit(...)` молча теряет статус `"Аудиофайл сохранён в Music/NeDotify"` или ошибку.
- **Первопричина:** Отсутствие вызова `cancelAudioExport(id)` в `Downloads.remove(id)` и использование `MutableSharedFlow(extraBufferCapacity = 1)` для доставки результатов фонового `WorkManager`-экспорта.
- **Шаги воспроизведения:**
  1. Запустить загрузку трека, затем в меню выбрать «Сохранить аудиофайл (M4A)».
  2. На экране «Загрузки» нажать «Отменить загрузку» / «Удалить» (`DownloadsViewModel.removeDownload`).
  3. Либо закрыть процесс во время экспорта M4A и дождаться завершения `ExportAudioWorker` в фоне.
- **Ожидаемое поведение:** Удаление загрузки тихо отменяет ожидающий `ExportAudioWorker` без ложной ошибки; завершение фонового экспорта M4A надёжно доставляет статус пользователю.
- **Фактическое поведение:** `ExportAudioWorker` пробуждается на `state = "removing"` и шлёт ложную ошибку; фоновые сообщения при отсутствии активного подписчика `DownloadsViewModel` или переполнении буфера `1` теряются.
- **Последствия:** Ложные ошибки при отмене загрузки с ожидающим экспортом и потеря уведомления о сохранении M4A после фонового выполнения `ExportAudioWorker`.
- **Рекомендуемый способ исправления:** Вызывать `work.cancelUniqueWork(exportName(id))` в `Downloads.remove(id)` и `Downloads.deleteTrack(id)`; для статуса завершения `ExportAudioWorker` использовать устойчивую доставку (системное уведомление или достаточный буфер / наблюдение `WorkInfo`).
- **Риск регрессий:** Низкий.
- **Результаты тестов и логи:** В изолированном `Application` тестового раннера `ExportAudioWorker` не запускался; подтверждено прямым анализом кода `Downloads.kt:46, 119-121, 158-188`, `ExportAudioWorker.kt:20-45`, `DownloadsViewModel.kt:32, 51-62`.

---

#### Радиус поражения `CM-04` *(документация связей `DL-02` / `DL-03` / `DL-04`, без добавления отдельного ID в счётчик)*
Помимо `LibraryRepository.resolveDownload` и `resolveMatchedRecording`, дефекты `CatalogMatcher` (`DL-02` `stripArtist`, `DL-03` односимвольные токены, `DL-04` неполный словарь производных версий) **напрямую поражают 4 смежные подсистемы**:
1. **`PlaylistLinkImporter` → `CatalogImportController.kt:236`** (импорт ссылок и каталогов Spotify): подменяет `Symphony Part 1 (DJ A)` на `Symphony Part 2 (DJ B)` и оригинал на `(Nightcore)`/`(VIP)`/`(8D)`, навсегда сохраняя подменённый `soundcloud:*` трек в импортированном плейлисте библиотеки; для `"Alice in Wonderland"` (`Alice`) полностью отказывает в импорте.
2. **`ConnectionsViewModel.playableCatalogTrack` (`105`)** (воспроизведение из `CatalogBrowser` Spotify).
3. **`RiffDiscovery.resolveHint` (`743`)** (рекомендации «Для тебя» / Flow / умные плейлисты по подсказкам Last.fm и Deezer).
4. **`LibraryRepository.findLyricTracks` (`397`)** (поиск треков по строке текста песни через Genius → YouTube).  
*Доказательство:* `AuditCrossModuleProbeTest.cm04_catalogMatcherDefectsPropagateToPlaylistImportAndDiscovery` (`evidence/TEST-ru.nedotify.app.data.AuditCrossModuleProbeTest.xml`): `CM-04 PROBE: part1->soundcloud:2 original->soundcloud:3`.

---

## 6. Обязательные сводные и итоговые разделы

### 6.1. Общее количество уникальных проблем (до и после дедупликации)
- **Сырые находки 4 доменных субагентов**: `14 (UI) + 11 (DL) + 8 (PL) + 11 (AR) = 44`.
- **Удалённые полные дубликаты**: `-3` (`UI-13` и `DL-09` объединены в `AR-10`; `PL-06` объединена в `AR-01`).
- **Уникальных находок от 4 субагентов**: `41`.
- **Новых уникальных межмодульных находок (`challenger_cross_module`)**: `+3` (`CM-01`, `CM-02`, `CM-03`; `CM-04` — анализ радиуса поражения без отдельного счётчика).
- **ИТОГО УНИКАЛЬНЫХ ПРОБЛЕМ**: **`44`**.

### 6.2. Распределение по приоритетам (сумма = 44)
| Приоритет | Значение | Кол-во | Идентификаторы |
|---|---|---|---|
| **P0** | Критический блокер / краш / потеря данных | **0** | — |
| **P1** | Высокий — блокер релиза / сломанный основной сценарий или gate | **7** | `DL-01`, `DL-02`, `DL-03`, `PL-01`, `PL-02`, `AR-10` *(+ `UI-13`/`DL-09`)*, `CM-01` |
| **P2** | Существенный функциональный / UX / производительный дефект | **23** | `UI-01`, `UI-02`, `UI-03`, `UI-04`, `UI-12`, `DL-04`, `DL-05`, `DL-06`, `DL-07`, `DL-08`, `DL-10`, `DL-11`, `PL-03`, `PL-04`, `PL-05`, `AR-01` *(+ `PL-06`)*, `AR-02`, `AR-03`, `AR-04`, `AR-05`, `AR-07`, `CM-02`, `CM-03` |
| **P3** | Умеренный / краевой дефект / технический долг | **13** | `UI-05`, `UI-06`, `UI-07`, `UI-08`, `UI-09`, `UI-10`, `UI-11`, `PL-07`, `PL-08`, `AR-06`, `AR-08`, `AR-09`, `AR-11` |
| **P4** | Косметический | **1** | `UI-14` |
| **ИТОГО** | | **44** | |

### 6.3. Распределение по модулям и подсистемам внутри `:app` (сумма = 44)
| Подсистема / пакет | Кол-во | Идентификаторы |
|---|---|---|
| **`ui` / `ui.state` / `res`** | **18** | `UI-01`..`UI-12`, `UI-14`, `PL-03`, `AR-01` *(+ `PL-06`)*, `AR-03`, `AR-04`, `AR-06` |
| **`data`** | **14** | `DL-02`, `DL-03`, `DL-04`, `DL-06`, `DL-08`, `PL-04`, `PL-05`, `PL-07`, `PL-08`, `AR-05`, `AR-08`, `AR-09`, `CM-01`, `CM-02` |
| **`downloads`** *(+ lint/сборка)* | **7** | `AR-10` *(+ `UI-13`/`DL-09`)*, `DL-01`, `DL-05`, `DL-07`, `DL-10`, `DL-11`, `CM-03` |
| **`player`** *(+ сервис в Manifest)* | **4** | `PL-01`, `PL-02`, `AR-02`, `AR-11` |
| **`app`** (`NeDotifyApp`) | **1** | `AR-07` |
| **ИТОГО** | **44** | |

### 6.4. Отдельный сводный список проблем UI/UX (включая кросс-ссылки)
1. **Собственные UI/UX дефекты (`UI-01`..`UI-12`, `UI-14`) — 13 находок:**
   - `UI-01` [P2]: повторный тап на активную вкладку Поиска/Библиотеки возвращает на «Главную».
   - `UI-02` [P2]: на широких landscape-экранах (`≥680dp`) обрезаются кнопки `Очередь`/`Текст` до `2px`, а поворот сбрасывает `playerOpen`.
   - `UI-03` [P2]: подпись `Библиотека` в нижней навигации переносится на 2 строки при `~308dp` + `font_scale = 1.3`.
   - `UI-04` [P2]: повторяющиеся строки одинаковых исполнителей без источника и нередактируемый поиск в `SEARCH_RESULTS`.
   - `UI-12` [P2]: `Exception` в `SearchRequestController` стирает уже показанные частичные результаты поиска.
   - `UI-05` [P3]: отменённый черновик в диалоге «Новый плейлист» не сбрасывается.
   - `UI-06` [P3]: двойной заголовок со стрелками возврата в «Умных плейлистах» и «Daily Mix».
   - `UI-07` [P3]: несогласованные названия «Офлайн» и «Загрузки».
   - `UI-08` [P3]: разная высота карточек статистики на экране «Профиль» (`319px` vs `277px`).
   - `UI-09` [P3]: кнопка профиля в шапке жёстко показывает `'N'` вместо инициала пользователя.
   - `UI-10` [P3]: четвёртый чип темы («Светлая») обрезан справа на ширине `411dp`.
   - `UI-11` [P3]: `PlaylistLinkDialog` теряет состояние проверки/импорта при повороте экрана.
   - `UI-14` [P4]: тёмный `launch_background` `#0A0E17` в дневной теме ресурсов.
2. **UI-затрагивающие находки из смежных потоков (кросс-ссылки) — 10 находок:**
   - `AR-10` [P1] *(incl. `UI-13`)*: 7 Lint-предупреждений в UI/Manifest (`InlinedApi`, `ModifierFactoryExtensionFunction`, `ModifierParameter`, `ExportedService`, `ObsoleteSdkInt`, `UseKtx`).
   - `CM-01` [P1]: карточки `temporaryUnverified` в поиске Spotify/iTunes 100% отказывают при тапе «Слушать» в гостевом режиме.
   - `CM-02` [P2]: 30-секундные Go+-превью попадают в UI `ArtistScreen` и `AlbumScreen` с ложным текстом ошибки.
   - `CM-03` [P2]: `Downloads.errors` (`extraBufferCapacity = 1`) теряет снэкбары результата экспорта M4A вне активного `DownloadsViewModel`.
   - `PL-03` [P2]: вспышка «Текст не найден» при переключении трека на экране текста.
   - `AR-01` [P2] *(incl. `PL-06`)*: кнопка «Flow» молча отказывает без сообщения через 30 с таймаута.
   - `AR-03` [P2]: сисколлы `File.canonicalFile` на главном потоке в `Cover()`.
   - `AR-04` [P2]: перекомпозиции `PlayerTimelineContent` на каждом кадре (60–120 FPS).
   - `PL-07` [P3]: отображение `"<unknown>"` вместо «Неизвестный исполнитель» в UI и `MediaSession`.
   - `AR-06` [P3]: избыточные подписки Flow в `TrackRow`/`PlayerScreen`/`MiniPlayer` и `26.8–53.7%` jank на 1 003 треках.

### 6.5. Отдельный сводный список проблем скачивания и провайдеров + таблица живой проверки провайдеров
1. **Проблемы скачивания, матчинга и провайдеров (`DL-01..08`, `DL-10..11`, плюс кросс-ссылки `AR-10`, `AR-09`, `CM-01`, `CM-02`, `CM-03`)**:
   - `DL-01` [P1]: `deferRetry` теряет `429`/`503` с `Retry-After` в состоянии `queued`.
   - `DL-02` [P1]: `CatalogMatcher.stripArtist` портит названия, начинающиеся с имени артиста.
   - `DL-03` [P1]: `CatalogMatcher.tokens` отбрасывает односимвольные токены (подмена `Part 1` на `Part 2` / `DJ A` на `DJ B`).
   - `CM-01` [P1]: расхождение маршрута Spotify/iTunes (скачивается через SoundCloud, но не играет по тапу в Поиске в гостевом режиме).
   - `AR-10` [P1] *(incl. `DL-09`)*: падение `:app:lintDebug` в `MediaResponseStatus.kt:27` (`UnsafeOptInUsageError`).
   - `DL-04` [P2]: `CatalogMatcher` пропускает производные версии (`Nightcore`, `VIP`, `8D`, `Reverb`, `Минус`, `Ускоренный`).
   - `DL-05` [P2]: progressive `verifyAudio` не декодирует кадры — битый M4A с нулями в `mdat` помечается «Скачано».
   - `DL-06` [P2]: холодный резервный поиск SoundCloud в `resolveMatchedRecording` ограничен 3 с на запрос (6 с суммарно).
   - `DL-07` [P2]: ошибка CDN `5xx` или `IOException` обрывает перебор остальных форматов/кандидатов SoundCloud.
   - `DL-08` [P2]: `SoundCloudClient.search` не отсекает `SNIP`/`BLOCK`, тратя слоты `take(3)`.
   - `DL-10` [P2]: `Downloads.deleteTrack` не отменяет `ExportAudioWorker`, а линейный backoff задерживает экспорт.
   - `DL-11` [P2]: контроль свободного места в `TrackDownloadWorker` не оставляет резерв при `declared <= 0`.
   - `CM-02` [P2]: утечка Go+ `SNIP`/`BLOCK` в `ArtistScreen`/`AlbumScreen`/`PlaylistLinkImporter`/`RiffDiscovery`.
   - `CM-03` [P2]: `Downloads.remove` не отменяет `ExportAudioWorker`, а `Downloads.errors` теряет сообщения.
   - `AR-09` [P3]: остаточные файлы `PlaylistLinkImportWorker`, журнал `AudioFileExporter`, отсутствие таймаута в `removeDownload`.

2. **Сводная таблица живой проверки доступных провайдеров (26.11.2026, без Яндекс Музыки)**:

| Провайдер | Поиск / Каталог (живой тест) | Разрешение потока / Скачивание | Фактический итог |
|---|---|---|---|
| **SoundCloud** | ✅ 25 треков (`LiveProviderProbeTest` + `AuditDownloadsJvmProbeTest`) | ✅ HLS `aac_160k` (`fMP4 .m4s`), гостевое скачивание `4 794 284` Б на эмуляторе `Audit` и воспроизведение | Работает полностью в гостевом режиме (бесплатные треки); Go+ `SNIP` проникает в альбомы/артистов (`CM-02`). |
| **YouTube / YTM** | ✅ Поиск треков (`20`/`11`), артистов, альбомов (`20` треков) | ❌ `youtubei/v1/player` (`ANDROID_MUSIC 7.27.52`) вернул `YouTubeGuestAudioUnavailable` | В гостевом режиме аудио YouTube недоступно; скачивание автоматически идёт через совпадение на SoundCloud. |
| **Spotify (гость / iTunes)** | ✅ iTunes `20` треков; публичный embed-плейлист Spotify `50` треков | ⚠️ Потоковое воспроизведение из Поиска ограничено YouTube (на госте падает — `CM-01`), скачивание и `CatalogBrowser` идут через SoundCloud | Карточки остаются в Поиске как `temporaryUnverified` и успешно скачиваются через SoundCloud. |
| **Deezer** | ✅ `20` треков | ⚠️ Метаданные; аудио через YouTube/SoundCloud | Работает сопоставление с SoundCloud (кроме задержки холодного старта в `DL-06`). |
| **LMusic** | ✅ `12` треков | ⚠️ 4 из 5 треков отдали валидный MP3 `audio/mpeg` на `/api/stream/{id}`; трек `38649` вернул HTTP 404/410 (удалён на сайте) | Работает для живых записей; удалённые записи в поисковой выдаче сайта возвращают 404. |
| **Hitmos** | ✅ `12` треков | ℹ️ `externalOnly` (внешняя ссылка на `rus.hitmos.fm`) | По контракту не скачивается и корректно исключён из меню загрузок. |
| **Яндекс Музыка** | **Исключена** | **Исключена** | **Строго исключена из проверки по прямому указанию пользователя.** |

### 6.6. Реальные замеры производительности и стресс-тестов на `Audit` API 36
Окружение: `emulator-5580` (`Android SDK built for x86_64`, Android 16 / API 36, `1080×2400 @ 420 dpi`, `2 vCPU`, `2.5 GB RAM`, debug-сборка `ru.nedotify.app.debug`, SwiftShader GPU).

| Сценарий / Метрика | Измеренное значение | Примечания и источник |
|---|---|---|
| Холодный запуск #1 (после `pm clear`) | `TotalTime: 1692 ms`, `WaitTime: 1695 ms` | Мастер приветствия; `evidence/runtime_baseline_profile.txt` |
| Холодный запуск #2 (после `force-stop`, тёплый кэш) | `TotalTime: 1630 ms`, `WaitTime: 1635 ms` | Пустая библиотека; `evidence/runtime_baseline_profile.txt` |
| Холодный запуск с **1 003 треками**, 5 плейлистами, 500 сессиями | `TotalTime: 1666 ms`, `WaitTime: 1668 ms` | Асинхронный старт Room держит запуск стабильным, но после 1-го кадра `Choreographer` пропустил `38` и `61` кадров (`runtime_cold_1000.txt`) |
| Тёплый запуск (background → foreground) | `TotalTime: 136 ms`, `WaitTime: 138 ms` | `evidence/runtime_baseline_profile.txt` |
| Память в покое (пустая библиотека) | `TOTAL PSS: 127,302 KB` (~124.3 МБ), `TOTAL RSS: 257,420 KB` | `evidence/runtime_baseline_profile.txt` |
| Память после прокрутки 1 003 треков | `TOTAL PSS: 160,089 KB` (~156.3 МБ), `Native: 25,072 KB`, `Dalvik: 17,172 KB` | `evidence/runtime_1000tracks_scroll.txt` |
| Память после холодного старта с 1 003 треками | `TOTAL PSS: 170,119 KB` (~166.1 МБ), `TOTAL RSS: 307,688 KB` | `evidence/runtime_cold_1000.txt` |
| Память при активном воспроизведении + очередь 1 003 трека | `TOTAL PSS: 166,313 KB` (~162.4 МБ), `TOTAL RSS: 312,520 KB` | Пик CPU **100%** (1 vCPU) при автопереключении трека + размытии Haze MiniPlayer (`runtime_player_1003queue.txt`) |
| Память после 4 смен ориентации (1 003 трека) | `TOTAL PSS: 220,875 KB` (~215.7 МБ), `TOTAL RSS: 370,836 KB` | +54 МБ PSS до GC/trim (`evidence/runtime_stress_tests.txt`) |
| Память после фонового `am send-trim-memory COMPLETE` | `TOTAL PSS: 149,075 KB` (~145.6 МБ), `TOTAL RSS: 286,600 KB` | Освобождено ~61.6 МБ PSS чисто, без краша (`runtime_bg_trim.txt`) |
| Место на диске (пусто vs 1 003 трека + 500 сессий) | Пусто: `files 40K, cache 56K, databases 188K, no_backup 192K, shared_prefs 8K` → 1 003 трека: `databases 2.5M, cache 64K` | Кэши ограничены: `SimpleCache` 256 МБ LRU, `LyricsDiskCache` 100 файлов (≤1.2 МБ), `CoverAtmospheres` LruCache(16), `backup-previews` ≤3 файла / 24 ч |
| **FPS / Jank:** прокрутка `LazyColumn` 1 003 треков (8 флингов) | `246` кадров, **`66 janky (26.83%)`**, `p50=38ms, p90=53ms, p95=65ms, p99=81ms`, `Slow UI thread: 62` | `evidence/runtime_1000tracks_scroll.txt` |
| **FPS / Jank:** воспроизведение + MiniPlayer поверх 1 003 треков | `214` кадров, **`115 janky (53.74%)`**, `p50=48ms, p90=85ms, p95=105ms, p99=300ms`, `Slow UI thread: 94` | `evidence/runtime_player_1003queue.txt` |
| **FPS / Jank:** 20 быстрых переключений вкладок | `536` кадров, **`241 janky (44.96%)`**, `p50=32ms, p90=48ms, p95=85ms, p99=950ms`, `Slow UI thread: 119` | `evidence/runtime_stress_tests.txt` |
| **Стабильность `logcat` за весь стресс-прогон** | **`0 FATAL EXCEPTION`, `0 ANR`, `0 OutOfMemoryError`**; `18` предупреждений `Choreographer` (пропуск 30–92 кадров) | `evidence/logcat_full.txt` |

### 6.7. Наиболее проблемные компоненты
1. **`CatalogMatcher` (`data/CatalogMatcher.kt`)** — **3 уникальные находки (`DL-02` [P1], `DL-03` [P1], `DL-04` [P2]) + радиус поражения `CM-04`** по скачиванию, импорту плейлистов, `CatalogBrowser`, `RiffDiscovery` и поиску по тексту.
2. **`DualDeckPlayer` (`player/DualDeckPlayer.kt`)** — **2 критических `P1`-дефекта (`PL-01`, `PL-02`)**, приводящих к перескоку трека или немой паузе при UI-состоянии «Играет».
3. **`Downloads` + `TrackDownloadWorker` + `ExportAudioWorker` + `MediaResponseStatus`** — **`AR-10` [P1]**, **`DL-01` [P1]**, **`DL-05` [P2]**, **`DL-07` [P2]**, **`DL-10` [P2]**, **`DL-11` [P2]**, **`CM-03` [P2]**: потеря `Retry-After` в `queued`, отсутствие декодирования progressive-файлов, обрыв перебора при `5xx`, несогласованная отмена/доставка экспорта M4A и сломанный `lintDebug`.
4. **`ExtraTrackSources` ↔ `LibraryRepository` ↔ `Sources`** — **`CM-01` [P1]**, **`CM-02` [P2]**, **`DL-06` [P2]**, **`DL-08` [P2]**: несогласованность маршрута SoundCloud для Spotify/iTunes, проникновение Go+ `SNIP` в каталоги, тайм-аут холодного резервного воспроизведения.
5. **UI-навигация и адаптивная вёрстка (`MusicApp`, `LiquidAppChrome`, `LiquidPlayerContent`, `SearchContent`, `PlayerScreen`)** — **`UI-01..UI-04` [P2]**, **`UI-12` [P2]**, **`AR-03` [P2]**, **`AR-04` [P2]**, **`AR-06` [P3]**.

### 6.8. Результаты работы каждого субагента
- **Baseline Scout (`explorer_baseline`)**: зафиксировал 142-строчный baseline `git status`, построил карту 295 файлов `:app`, обнаружил `Audit` AVD в `C:\Temp\NeDotifyAudit-20261125-7328` и обязательность ASCII-junction `verify.ps1`, извлёк все 20 прошлых проблем.
- **Субагент №1 (`challenger_ui_ux`, UI/UX)**: провёл живую проверку на `Audit` API 36 (64 XML-дампа: все экраны, светлая/тёмная/Material You темы, `300dpi` landscape, `560dpi + font_scale 1.3`, IME, `kill -9` process death), прогнал `95/95` UI JVM-тестов + `106/106` UI instrumentation-тестов + `3/3` `RunnerIsolationTest`, выявил **14 находок** (`UI-01..UI-14`, из них `UI-13` объединена с `AR-10`), подтвердил фикс #20 в UI.
- **Субагент №2 (`challenger_downloads`, Скачивание и провайдеры)**: перепроверил все **20 прошлых проблем** (17 исправлены, 2 частично, 1 исключена — Яндекс Музыка), провёл живые пробы 6 доступных провайдеров (SoundCloud, YouTube/YTM, Spotify гость/iTunes, Deezer, LMusic, Hitmos), прогнал `735/735` JVM + `38/38` Android download + `2/2` live guest + `4/4` live JVM + `7/7` JVM-проб + `5/6` Android-проб, обнаружил **11 находок** (`DL-01..DL-11`, из них `DL-09` объединена с `AR-10`). Столкнулся с квотой 429 после сохранения всех артефактов.
- **Субагент №3 (`challenger_playback_library` → замена `challenger_playback_library_r2`, Воспроизведение и библиотека)**: первичный агент попал в квоту 429 до завершения runtime-слота; замена `#3r2` провела `735/735` JVM + `17/17` `player` + `34/34` `data` Android-тестов, `4/4` JVM-пробы и `7/7` Android-проб (воспроизведены `PL-01`, `PL-02`, `PL-03`, опровергнуты 2 гипотезы, проверена конкуренция `AudioFocus`), провела E2E-прогон на `Audit` (MediaStore, MediaSession, media keyevents, `force-stop`, отзыв разрешений, переключение сети), оформила **8 находок** (`PL-01..PL-08`, из них `PL-06` объединена с `AR-01`).
- **Субагент №4 (`challenger_arch_perf` → замена `challenger_arch_perf_r2`, Архитектура, производительность, стабильность и безопасность)**: первичный агент завершил Фазу 1 и попал в квоту 429; замена `#4r2` прогнала `735/735` JVM + `:app:lintDebug` + **13 instrumentation-сьютов / 40 тестов** (`28/28` в `instrumentation_8_suites.txt` + `12/12` в `instrumentation_extra_suites.txt`: `ListeningReportsDaoTest` 4, `LocalArtworkTest` 2, `QueueCheckpointListenerWiringTest` 2, `AudioFileExporterTest` 1, `RunnerIsolationTest` 3; при этом `DownloadStorageTest` (17) и 4 сьюта `player` (`15` тестов) задокументированы в сырых логах субагентов №2 и №3r2) + `7/7` `DiagnosticArchPerfTest` (включая SQLite-бенчмарк 2 000 строк и `CanonicalFile`-бенчмарк) + полное профилирование на `Audit` с базой **1 003 треков** (`startup`, `meminfo`, `top`, `gfxinfo framestats`, `du`, `logcat`), оформила **11 находок** (`AR-01..AR-11`) и подтвердила чистоту границ безопасности.
- **Межмодульный проверяющий (`challenger_cross_module`)**: проверил вживую пропущенный экран `AlbumScreen` (как Go+, так и `madk1d / sexyswag` в portrait/landscape), выполнил `AuditCrossModuleProbeTest` (`3/3` + `735/735`), проверил `BackupMerge`/`@Upsert` FK и OAuth deep-link, подтвердил 100% цитат кода субагентов, составил карту дедупликации и выявил **3 новые межмодульные находки (`CM-01..CM-03`)** + радиус поражения **`CM-04`**.

### 6.9. Полный перечень проведённых тестов

| № | Набор / Команда запуска | Платформа | Итог |
|---|---|---|---|
| 1 | `powershell -NoProfile -ExecutionPolicy Bypass -File verify.ps1 -Tasks ':app:testDebugUnitTest'` | JVM | **PASSED**: 97 файлов, **735/735** тестов (`0` fail/error/skip) |
| 2 | `powershell -NoProfile -ExecutionPolicy Bypass -File verify.ps1 -Tasks ':app:lintDebug'` (и полный `verify.ps1`) | JVM / AGP Lint | **FAILED** (код `1`): `1 error` (`MediaResponseStatus.kt:27` `UnsafeOptInUsageError`), `11 warnings` (`AR-10`); при этом `:app:compileDebugKotlin`, `:app:compileReleaseKotlin`, `:app:compileDebugAndroidTestKotlin` — **PASSED** |
| 3 | `gradlew.bat -Pandroid.overridePathCheck=true :app:testDebugUnitTest --tests 'ru.nedotify.app.ui.*' --rerun-tasks :app:assembleDebug :app:assembleDebugAndroidTest` (через ASCII-junction) | JVM + APK | **PASSED**: 15 сьютов UI, **95/95** тестов |
| 4 | `am instrument -w -r -e package ru.nedotify.app.ui ru.nedotify.app.debug.test/ru.nedotify.app.testing.IsolatedAndroidTestRunner` | `Audit` API 36 | **PASSED**: 13 UI-сьютов, **106/106** тестов (`298.248s`) |
| 5 | `am instrument ... -e class ru.nedotify.app.testing.RunnerIsolationTest` | `Audit` API 36 | **PASSED**: **3/3** тестов (`0.049s`) |
| 6 | `am instrument ... -e class ...DownloadStorageTest,...GuestDownloadTest,...AudioFileExporterTest,...DownloadMigrationTest` | `Audit` API 36 | **PASSED**: **38/38** тестов (`13.759s`) |
| 7 | `am instrument ... -e liveGuestPlayback true -e liveGuestDownload true -e class ...GuestDownloadTest` | `Audit` API 36 (живая сеть) | **PASSED**: **2/2** живых гостевых сценария (`28.872s`) |
| 8 | `LiveProviderProbeTest` (`-PliveProviderProbes=true`, `NEDOTIFY_LIVE_PROBES=1`) + `AuditLmusicProbeTest` | JVM (живая сеть, без Яндекса) | **PASSED**: **4/4** (`LiveProviderProbeTest` 3/3 + `AuditLmusicProbeTest` 1/1) |
| 9 | `am instrument ... -e package ru.nedotify.app.player` и `-e package ru.nedotify.app.data` | `Audit` API 36 | **PASSED**: `player` **17/17** (5 сьютов), `data` **34/34** (10 сьютов) |
| 10 | Повторные контрольные наборы у `#4r2` (`instrumentation_8_suites.txt` + `instrumentation_extra_suites.txt`, **13 сьютов**) | `Audit` API 36 | **PASSED**: **40/40** тестов (**28/28** в 8 сьютах DB/Migration/Security/Import + **12/12** в 5 сьютах: `ListeningReportsDaoTest` 4, `LocalArtworkTest` 2, `QueueCheckpointListenerWiringTest` 2, `AudioFileExporterTest` 1, `RunnerIsolationTest` 3; при этом `DownloadStorageTest` (17) и 4 сьюта `player` (`15` тестов) задокументированы в сырых логах субагентов №2 и №3r2 в строках 6 и 9) |
| 11 | Диагностические пробы (временно запускались и удалены, артефакты сохранены): `AuditDownloadsJvmProbeTest` (`7/7`), `AuditDownloadsAndroidProbeTest` (`5/6`, отказ запуска `ExportAudioWorker` на тестовом `Application`), `DiagnosticPlaybackLibraryProbeTest` (`4/4`), `DiagnosticAndroidPlaybackProbeTest` (`7/7`), `DiagnosticArchPerfTest` (`7/7`), `AuditCrossModuleProbeTest` (`3/3`) | JVM / `Audit` API 36 | **33/34 пройдены**; эмпирически доказали `DL-01..08`, `PL-01..05`, `AR-01..03`, `AR-05`, `AR-07`, `AR-08`, `CM-01`, `CM-02`, `CM-04` и опровергли 2 гипотезы по `PL` |
| 12 | Живые E2E и стресс-прогоны на `Audit`: обход всех экранов (`64` XML-дампа + `AlbumScreen`), WAV-сканирование, MediaSession/Notification, media keyevents, `kill -9` и `am force-stop`, отзыв разрешений, переключение сети, база 1 003 трека (`meminfo`, `gfxinfo`, `top`, `logcat`), 4 поворота, `send-trim-memory COMPLETE` | `Audit` API 36 | **0 падений / 0 ANR / 0 OOM**; зафиксированы `UI-01..10`, `PL-07`, `CM-02`, `AR-06` |

> **Итог instrumentation-прогонов по сырым логам (без перекрытий):** в строках 4–7 и 9 зафиксировано `106 + 3 + 38 + 2 + 17 + 34 = 200` запусков, что с учётом 1 пересечения (`DownloadMigrationTest` в `downloads` и `data`) даёт **199 уникальных запусков Android instrumentation-тестов**; дополнительно в строке 10 (`#4r2`) выполнены **40 повторных контрольных запусков** в 13 сьютах (итого **240** зафиксированных instrumentation-запусков по всем сырым логам).

### 6.10. Перечень непроверенных сценариев
Следующие конфигурации, устройства и сценарии **не проверялись** в рамках настоящего аудита и не могут считаться подтверждёнными:
1. **Физические устройства** (различные SoC, аппаратный GPU, реальный thermal throttling, реальный аппаратный аудиовыход и модемы).
2. **Фирменные OEM-оболочки Android**: **OriginOS, HyperOS, One UI, ColorOS** (ограничения фоновой работы, агрессивное убийство foreground-сервисов, кастомные панели уведомлений и экраны блокировки).
3. **Версии Android 12, 13, 14 и 15** (совместимость вживую проверена **только** на эмуляторе `Audit` с Android 16 / API 36).
4. **Сценарии с входом в аккаунты провайдеров** (полный живой OAuth-вход в Spotify через внешний браузер и авторизованные потоки YouTube / SoundCloud — дополнительные аккаунты не предоставлялись).
5. **Яндекс Музыка и её токен** — **полностью исключены из аудита по прямому указанию пользователя**.
6. **Физические Bluetooth-гарнитуры (A2DP/AVRCP)** и **физическое отключение проводных наушников** (`ACTION_AUDIO_BECOMING_NOISY` от реального разъёма; программно проверена регистрация ресивера в `DualDeckPlayer.kt:91-96, 132-133` и ADB-команды `KEYCODE_MEDIA_*`/`KEYCODE_HEADSETHOOK`; также зафиксировано, что на эмуляторе с выключенным экраном после `KEYCODE_POWER` событие `KEYCODE_MEDIA_PLAY_PAUSE` не доставилось до `MediaSessionService`).
7. **Реальные входящие GSM/VoIP-звонки** (в рантайме моделировалась только системная конкуренция `AudioManager.AUDIOFOCUS_GAIN` через `AudioManager`).
8. **Release-сборка с R8/ProGuard (`minifyEnabled = true`) в рантайме на устройстве** (проверялась только компиляция `:app:compileReleaseKotlin` и debug APK в рантайме).
9. **Физическое заполнение раздела данных ниже 64 МБ (`ENOSPC`)** (на общем эмуляторе `Audit` не запускалось — `DL-11` подтверждена анализом кода).
10. **Живые коллекции >5 000 треков в UI/Flow и сетевые сбои с удержанием `RemoveDownloadWorker`/`ExportAudioWorker` в реальном `NeDotifyApp`** (`PL-08`, `DL-10`, `CM-03`, `AR-09`, `AR-11` подтверждены анализом кода).

### 6.11. Карта покрытия проекта аудитом
- **Структура модуля `:app` (295 Kotlin-файлов: `162` main, `99` test, `34` androidTest)**:
  - **UI и ресурсы (`MainActivity.kt`, `ui/**`, `ui/state/**`, `res/**`)**: проверены все 16 UI-файлов экранов/компонентов, 13 ViewModel/state-классов, ресурсы тем (`values`, `values-night`). Живым обходом на `Audit` покрыты: Welcome Wizard (6 шагов), Home, Search & `SEARCH_RESULTS`, ArtistScreen, AlbumScreen (`madk1d` + `LINKIN PARK`), Library (Обзор, Файлы, Офлайн, Умные, Плейлисты), Track Menu, MiniPlayer, Fullscreen Player (портрет/альбом/`340dp` боковая панель), Queue, Lyrics, Profile, Settings.
  - **Скачивание и провайдеры (`downloads/**`, `data/Sources.kt`, `Catalog*`, `ExtraTrackSources.kt`, `Resolution*`, `PlaylistLinkImporter.kt`)**: 100% файлов и все 20 прошлых проблем перепроверены (кроме исключённого `YandexDownloadInfo.kt` и ветки Яндекса в `CatalogProviders.kt`).
  - **Воспроизведение и библиотека (`player/**`, `data/LibraryRepository.kt`, `Models.kt`, `Discovery*`, `RiffDiscovery.kt`, `Lyrics*`, `Backup*`, `DesktopLibrary*`, `LocalAudioMetadata.kt`)**: 100% файлов проинспектированы, ключевые сценарии покрыты тестами и живыми пробами.
  - **Архитектура, настройки и границы безопасности (без дефектов)**:
    - `AndroidManifest.xml`, `backup_rules.xml`, `data_extraction_rules.xml`: `usesCleartextTraffic="false"`, `allowBackup="false"`, облачные/девайс-переносы отключены; OAuth deep-link защищён от replay (`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`, `intent.data = null`, `OAuthDeliveryViewModel`).
    - `AuthPkce.kt` и `SecureProviderStore.kt` *(ключ Яндекса не инспектировался)*: PKCE (`SecureRandom`, `MessageDigest.isEqual`), AES-256-GCM с AAD в `noBackupFilesDir/provider-secrets` (Android Keystore), атомарная запись `.new`/`.bak`.
    - `MediaUrlPolicy.kt` и `MediaHttp.kt`: per-source host allowlist, HTTPS:443, проверка каждого редиректа (до 5 hops) со сбросом `Authorization` при смене origin.
    - `BackupCodec.kt` и `DesktopLibraryImport.kt`: потоковый JSON без DOM (лимит 16 МБ, `allocationSafe`), проверка дублей ключей, глубины ≤ 32, UTF-8 и суррогатов; `OPEN_READONLY`, `PRAGMA quick_check(1)`, allowlist столбцов и параметризованные запросы; `@Upsert` в `LibraryDao_Impl` сохраняет `FOREIGN KEY ... ON DELETE CASCADE` на `offline_downloads` и `provider_mappings`.

### 6.12. Приоритетный поэтапный план исправлений

#### Волна 1 — Блокеры релиза (`P1`, 7 находок — обязательны до публикации)
1. **`AR-10`**: добавить `@OptIn(androidx.media3.common.util.UnstableApi::class)` в `MediaResponseStatus.kt:22` и разблокировать `verify.ps1` / `:app:lintDebug`.
2. **`PL-01`**: в `DualDeckPlayer.detachOfflineSource` (`DualDeckPlayer.kt:180-191`) пересчитывать индекс текущего трека `index - affected.count { it < index }` при `replacement == null` (и обрабатывать удаление текущего элемента).
3. **`PL-02`**: в `DualDeckPlayer.command()` (`DualDeckPlayer.kt:420`) сохранять возобновление после boundary-pause (`cancelTransition(true)`) для команд транспорта/очереди/перемотки, не меняющих активный поток воспроизведения.
4. **`CM-01`**: согласовать `ExtraTrackSources.catalogueAudioSources("spotify")` с `resolveDownload` и `CatalogBrowser` (добавить `"soundcloud"` после `"youtube"` либо запретить запись невоспроизводимых карточек в `tracks` до старта воспроизведения).
5. **`DL-01`**: в `LibraryDao.deferDownload` (`Models.kt:289`) разрешить `state IN ('queued','preparing','downloading')`, переводить запись в `preparing` до `downloadWithCandidates` и проверять Room-состояние в `Downloads.deferRetry`.
6. **`DL-02` и `DL-03`**: исправить `CatalogMatcher.stripArtist` (не срезать префикс без разделителя, когда оригинал тоже начинается с имени артиста) и убрать отбрасывание односимвольных токенов в `CatalogMatcher.tokens()`.

#### Волна 2 — Критичные дефекты UX, скачивания и производительности (`P2`, 23 находки)
1. **Загрузки и провайдеры**: добавить декодирующую проверку для progressive-файлов (`DL-05`), отфильтровать `SNIP`/`BLOCK` во всех методах `SoundCloudClient` (`CM-02`, `DL-08`), добавить перебор при CDN `5xx`/`IOException` (`DL-07`), увеличить бюджет холодного резервного поиска воспроизведения (`DL-06`), расширить словарь производных версий `CatalogMatcher` (`DL-04`), отменять `ExportAudioWorker` в `deleteTrack`/`remove` и гарантировать доставку его результата (`DL-10`, `CM-03`), добавить резерв свободного места при передаче (`DL-11`).
2. **Плеер, корутины и БД**: заменить `withTimeout` на `withTimeoutOrNull` в `PlaybackConnection.startFlow` (`AR-01`) и `PlaybackService.DETACH_OFFLINE_ACTION` (`AR-02`), защитить `NeDotifyApp.queueWrites` и `WelcomeViewModel.warm()` от не-`IOException` (`AR-07`), добавить индекс `(source, localUri)` + `MIGRATION_5_6` + `EXISTS()` (`AR-05`), ускорить локальное обновление умных плейлистов (`PL-04`) и починить `resolveHint` для `deezer`/`spotify`/`lmusic` (`PL-05`).
3. **UI и производительность Compose**: починить повторный тап на активной вкладке (`UI-01`), сохранить `playerOpen` и скролл боковой панели `340dp` в широком landscape (`UI-02`), ограничить 1 строку в `LiquidBottomNav` (`UI-03`), добавить источник и редактируемую строку поиска в `SEARCH_RESULTS` (`UI-04`), сохранять частичные результаты поиска при `Exception` (`UI-12`), убрать вспышку «Текст не найден» при смене трека (`PL-03`), закэшировать `artworkModel` в `remember` (`AR-03`) и вынести анимацию `PlayerTimelineContent` в draw phase (`AR-04`).

#### Волна 3 — Стабилизация, полировка и техдолг (`P3` и `P4`, 14 находок)
- Устранить `11` предупреждений Lint (включая `InlinedApi`, `Modifier`-правила и защиту `PlaybackService.onStartCommand` в `AR-11`).
- Оптимизировать подписки Flow / `ContentObserver` в `TrackRow`/`PlayerScreen`/`MiniPlayer` (`AR-06`), поменять `force = false` в `DiscoveryController.loadRecommendations` (`AR-08`), закрыть мелкие утечки staging/SharedPreferences и добавить таймаут `removeDownload` (`AR-09`).
- Нормализовать `"<unknown>"` в `scanMediaStore` (`PL-07`), пересмотреть `LIMIT 5000` / синхронизацию `prepareForRemoval` (`PL-08`), дочистить UI-полировку (`UI-05..UI-11`, `UI-14`).

### 6.13. Итоговая оценка готовности к стабильному публичному релизу
С учётом текущего состояния кодовой базы оценка готовности составляет **~75% (условный NO-GO до устранения Волны 1)**: фундамент безопасности, хранилище Room, транзакции бэкапов, потоковая медиа-инфраструктура Media3 и тестовое покрытие (`735` JVM + `199` уникальных запусков Android instrumentation-тестов, плюс `40` контрольных повторных запусков у `#4r2`) находятся на высоком уровне, но **7 подтверждённых `P1`-дефектов** (сломанный релизный lint-гейт, сбой гостевого воспроизведения Spotify/iTunes, баги `DualDeckPlayer`, потеря `Retry-After` в `queued` и поломки `CatalogMatcher`) напрямую затрагивают базовые пользовательские сценарии. После исправления Волны 1 и ключевых `P2`-пунктов Волны 2 (прежде всего `CM-02`, `DL-05`, `DL-07`, `UI-01`, `UI-02`, `AR-05`, `AR-07`) приложение будет готово к релиз-кандидату с обязательной контрольной проверкой R8 release-сборки, физических устройств, OEM-оболочек и авторизованных сценариев.
