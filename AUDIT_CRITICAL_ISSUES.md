# Критические проблемы и блокеры релиза (`P0`–`P1`) — Soneth Android (`NeDotify_Android`)

**Дата отчёта (UTC):** `2026-12-02`  
**Область:** `c:\Users\Артур\NeDotify\NeDotify_Android` (исключены `NeDotify_Linux`, `NeDotify_Windows`, `NeDLP`)  
**Статус готовности к публичному релизу:** **НЕ ГОТОВО (BLOCKED)**. Обнаружено **28 критических и высокоприоритетных подтверждённых багов** (`P0`: 1, `P1`: 27).

---

## 1. Исполнительное резюме готовности к релизу

Все **28 проблем уровня `P0`–`P1`** являются **подтверждёнными багами** (0 вероятных, 0 улучшений). Они сгруппированы вокруг 5 релизных блокеров:

| Блокерная область | Кол-во | ID проблем | Ключевой риск для релиза |
|---|---:|---|---|
| **Хранение данных, токены и старт** | 4 | `DBSEC-001` (`P0`), `DBSEC-002`, `DBSEC-003`*, `DBSEC-005` | Потеря OAuth-токенов/Client ID на временном сбое Keystore, блокировка бэкапов и старта, гонка удаления и лайков мимо `LibraryWrites`. |
| **Источники и скачивание** | 8 | `DL-001`, `DL-002`, `DL-003`, `DL-004`, `DL-005`, `DL-006`, `NEW-B-001`, `PERF-001` | Нескачиваемые треки YouTube/Spotify/Deezer, паралич SoundCloud fallback при 429, потеря прогресса HLS-докачки, ложный сброс офлайн-треков в `failed`, фризы `MainLooper`. |
| **Воспроизведение и аудиодвижок** | 5 | `PLAY-001`, `PLAY-002`, `PLAY-003`, `PLAY-004`, `PLAY-005` | Ложный отказ на быстром переключении, утечка временных ошибок, заморозка при boundary-pause кроссфейда, мёртвый кэш VK при инвалидации, срез кэша потоков до 256 МБ. |
| **Поиск, каталоги и события** | 7 | `ARCH-001`, `ARCH-002`, `SRCH-001`, `SRCH-002`, `SRCH-003`, `SRCH-004`, `SRCH-005` | Потеря UI-событий, удаление staged-импорта, недоступность умных плейлистов из поиска, исчезновение топ-2 YouTube, «Композиция» вместо артиста, провал опечаток «Артист Название», срыв Яндекса на подкастах. |
| **Рекомендации, импорты и тексты** | 4 | `FEAT-001`, `FEAT-002`, `FEAT-003`, `FEAT-004`* | Однообразный Flow без `RiffDiscovery`, загрузка миксов дня по 60–120 с, срыв импорта Яндекса >1000 и гостевых ID, вытеснение кэша текстов пустыми 404-записями. |

---

## 2. Критические межмодульные цепочки отказов

1. **`DL-001` + `NEW-B-002` + `DL-004` («Поиск → Скачивание → Библиотека-призрак»):** Нажатие «Скачать» на YouTube-треке из поиска (`TrackRow.kt:82,85`) сразу записывает трек в Room `tracks` через `Downloads.enqueue` → `prepareDownload` (`NEW-B-002`). Поскольку `resolveDownload` не вызывает `InnerTubeClient` (`DL-001`) или использует неинвалидированный при 403 `StreamCache` (`DL-004`), загрузка проваливается, но неиграбельный фантомный трек навсегда оседает в пользовательской библиотеке.
2. **`DBSEC-001` + `DBSEC-002` + `DBSEC-003` + `DBSEC-005` («Потеря доступа, токенов и целостности»):** Временный сбой Android Keystore при старте необратимо стирает токены Spotify/Яндекса (`DBSEC-001`), повреждённый `nedotify_library_id` блокирует резервное копирование (`DBSEC-002`), незащищённое чтение `queueStore` валит холодный старт (`DBSEC-005`), а прямые записи `LibraryViewModel` в обход `LibraryWrites` и неочищенный `LOCAL_EXCLUSIONS` приводят к потере избранного/плейлистов и исключению восстановленных локальных треков (`DBSEC-003`).
3. **`PLAY-001..005` + `DL-003` («Сбой воспроизведения и ложная порча офлайн-кэша»):** Быстрая смена треков даёт ложный отказ (`PLAY-001`); при любой ошибке декодера/аудиофокуса на `OfflineAsset` запись в `offline_downloads` портится в `failed` (`DL-003`); временные ошибки автовосстановления утекают в UI (`PLAY-002`), а `refreshQueueSources` замораживает звук во время `boundaryPaused` (`PLAY-003`); для VK протухший URL не сбрасывается (`PLAY-004`); при каждом холодном старте обрезается `SimpleCache` > 256 МБ (`PLAY-005`).
4. **`SRCH-001..005` + `NEW-B-001` + `FEAT-003` («Деградация поиска и импорта»):** `YouTubeCatalog` подменяет артиста на `"Композиция"`/`"Видео"` (`SRCH-003`), что дополнительно срывает поиск с опечатками (`SRCH-004`) и `CatalogMatcher`; топ-2 YouTube исчезают при `YouTubeGuestAudioUnavailable` (`SRCH-002`); умный плейлист не открывается из поиска (`SRCH-001`); плейлисты Яндекса падают на подкастах (`SRCH-005`), лимите >1000 и голых ID (`FEAT-003`), а при 429/503 Яндекса/VK глобальный `delayForOrigin` парализует fallback в SoundCloud (`NEW-B-001`).

---

## 3. Проблемы уровня `P0` (1)

### DBSEC-001
- **Уникальный ID:** `DBSEC-001`
- **Название проблемы:** [НЕОБРАТИМАЯ ПОТЕРЯ ДАННЫХ] Временная ошибка Android Keystore при расшифровке классифицируется как повреждение записи и необратимо удаляет OAuth-токены (`ProviderSecretCipher.open` / `ProviderConnections.load`)
- **Категория:** Базы данных и хранение / Безопасность учётных данных / Android Keystore
- **Приоритет:** `P0`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SecureProviderStore.kt:124-133`; `ProviderConnections.kt:99-165` (`108-125, 138, 161-162`)
- **Затронутые классы и функции:** `ProviderSecretCipher.open`, `ProviderConnections.load`, `recover`, `removeCorrupt`
- **Подробное описание:** `ProviderSecretCipher.open` перехватывает **любой** `Exception` (`KeyStoreException`, `ProviderException`, временный сбой StrongBox/TEE/KeyMint при старте или после OTA) в `catch (_: Exception)` и преобразует его в `ProviderCredentialCorruptException`. Получив его, `ProviderConnections.load()` немедленно вызывает `removeCorrupt(key)` → `store.remove(key)`, безвозвратно стирая `spotify_config` (включая пользовательский `Client ID`), `spotify_token`, `spotify_pending`, `yandex_token` и `yandex_user`. Дополнительно, даже при `RecordState.UNREADABLE` выставляется `initialized = true` (`line 162`), блокируя повторную загрузку токенов до перезапуска процесса, а `store.write("spotify_pending", ...)` (`line 138`) не защищён от сбоев Keystore.
- **Первопричина:** Слишком широкий `catch (_: Exception)` в `ProviderSecretCipher.open` и безусловная установка `initialized = true` в `ProviderConnections.load`.
- **Условия возникновения:** Временный сбой Android Keystore / аппаратного TEE при старте приложения, после OTA-обновления или при блокировке ключевого хранилища.
- **Сценарий воспроизведения:**
  1. Авторизоваться в Spotify и/или Яндекс Музыке.
  2. При очередном холодном запуске `Cipher.init` или `doFinal` выбрасывает `ProviderException`/`KeyStoreException`.
  3. `ProviderSecretCipher.open` оборачивает исключение в `ProviderCredentialCorruptException`, и `ProviderConnections.load()` физически удаляет все зашифрованные записи с диска.
- **Последствия для пользователя:** **[НЕОБРАТИМАЯ ПОТЕРЯ ДАННЫХ]** Полная потеря подключений Яндекс Музыки и Spotify (включая `Client ID`), либо неработоспособная авторизация до перезапуска процесса при `UNREADABLE`.
- **Подтверждение проблемы кодом или результатами тестирования:** `SecureProviderStore.kt:124-133` и `ProviderConnections.kt:113, 138, 161-162`.
- **Рекомендуемый способ исправления:** Считать `ProviderCredentialCorruptException` только реальное повреждение шифротекста/AAD (`AEADBadTagException`, `BadPaddingException`, `IllegalBlockSizeException`), а системные ошибки Keystore (`ProviderException`, `KeyStoreException`, `InvalidKeyException`) возвращать как `ProviderCredentialUnavailableException` без удаления; выставлять `initialized = true` только при отсутствии `UNREADABLE` и защитить `store.write("spotify_pending", ...)`.
- **Риски исправления:** При постоянной инвалидации ключа устройством запись останется до явного `logout`/перезаписи пользователем.
- **Необходимые регрессионные тесты:** Юнит-тесты `SecureProviderStoreTest` и `ProviderConnectionsTest`: `AEADBadTagException` → `CORRUPT` (удаляется), `ProviderException`/`KeyStoreException` → `UNREADABLE` (сохраняется на диске и восстанавливается при повторном `load()`).

---

## 4. Проблемы уровня `P1` (27)

### DBSEC-002
- **Уникальный ID:** `DBSEC-002`
- **Название проблемы:** Повреждённый или не-UUID идентификатор в `nedotify_library_id` навсегда выводит из строя экспорт, восстановление резервных копий и импорт библиотеки с ПК
- **Категория:** Базы данных и хранение / Резервное копирование
- **Приоритет:** `P1` *(скорректировано с `P0`: триггер требует внешнего повреждения файла или некорректных legacy-данных)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Preferences.kt:350-392`; `BackupCodec.kt:109-127, 498-500`; `LibraryBackupStorage.kt:18-26, 97-100`
- **Затронутые классы и функции:** `Preferences.libraryId`, `Preferences.readIdentity`, `BackupCodec.portable`, `BackupCodec.requireLibraryId`, `LibraryBackupStorage.export`, `applyRestore`
- **Подробное описание:** `Preferences.readIdentity()` и `adoptLegacyIdentity()` считывают непустую строку без проверки формата UUID, тогда как `BackupCodec.requireLibraryId()` строго требует валидный UUID и падает с `BackupFormatException("неверный идентификатор библиотеки")`, навсегда блокируя экспорт, восстановление бэкапов и импорт библиотеки с ПК.
- **Первопричина:** Отсутствие UUID-валидации при чтении/миграции `nedotify_library_id`.
- **Условия возникновения:** Повреждённый файл `nedotify_library_id` или не-UUID значение в legacy-ключе `library_id`.
- **Сценарий воспроизведения:** Записать `"corrupted"` в `nedotify_library_id` → запустить экспорт/восстановление/импорт ПК → постоянный отказ `BackupFormatException`.
- **Последствия для пользователя:** Полная блокировка резервного копирования и переноса библиотеки.
- **Подтверждение проблемы кодом или результатами тестирования:** `Preferences.kt:350-388` и `BackupCodec.kt:498-500`.
- **Рекомендуемый способ исправления:** Валидировать UUID при чтении и перевыпускать новый UUID с записью в `PreferenceResets` при невалидном формате, сохраняя проброс ошибок ввода-вывода ФС.
- **Риски исправления:** При перегенерации битого ID будущие бэкапы получат новые `portable-local:<sha256>`, что безопасно для `local_track_aliases`.
- **Необходимые регрессионные тесты:** Юнит-тест `PreferencesStoreTest` на восстановление невалидного `nedotify_library_id` и успешные `export()`/`restore()`.

### DBSEC-003
- **Уникальный ID:** `DBSEC-003`
- **Название проблемы:** Несогласованность `LOCAL_EXCLUSIONS` с восстановлением локальных треков и гонка `LibraryViewModel.favorite` / `addToPlaylist` мимо барьера `LibraryWrites`
- **Категория:** Базы данных и хранение / Конкурентность и целостность данных
- **Приоритет:** `P1` *(граничный с `P0`; скорректировано с `P0`: не уничтожает физические аудиофайлы, но вызывает необратимую потерю избранного/плейлиста при гонке)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:47-51, 738-749, 837-840`; `Models.kt:130-133, 182-186, 215-232`; `ui/state/LibraryViewModel.kt:38-46`; `data/LibraryWrites.kt:25-39, 74-94`
- **Затронутые классы и функции:** `LibraryRepository.libraryWrites`, `scanMediaStore`, `LibraryDao.favorite`, `restoreBackup`, `addToPlaylist`, `importPlaylist`, `LibraryViewModel.favorite`, `addToPlaylist`
- **Подробное описание:**
  1. `restoreBackup`, `favorite`, `addToPlaylist` и `importPlaylist` снимают только RAM-метку `DeletedTracks.restore(id)`, но никогда не очищают персистентный `LOCAL_EXCLUSIONS` в DataStore, из-за чего восстановленные локальные треки навечно пропускаются `scanMediaStore()`.
  2. `LibraryViewModel.favorite` (`38`) и `addToPlaylist` (`46`) обращаются к `repository.dao` напрямую, **минуя `LibraryWrites`**. Во время паузы на DataStore IO в `deleteTrack` лайк/добавление успевает записаться в Room, а затем каскадно сносится `dao.deleteTrack` (либо `addLink` падает с `SQLiteConstraintException` при удалении плейлиста).
- **Первопричина:** Разделение исключений на RAM/DataStore без синхронизации при восстановлении + обход `LibraryWrites` в `LibraryViewModel`.
- **Условия возникновения:** Восстановление бэкапа с ранее удалёнными локальными треками; одновременное удаление и лайк/добавление в плейлист.
- **Сценарий воспроизведения:** Запустить `deleteTrack("track-1")` и сразу нажать `favorite(track)` — лайк записывается и тут же стирается завершающимся `dao.deleteTrack`.
- **Последствия для пользователя:** Тихая потеря избранного/плейлиста, падение `SQLiteConstraintException`, вечное исключение восстановленных локальных треков из скана.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:47-51, 748-749` и `LibraryViewModel.kt:38, 46`.
- **Рекомендуемый способ исправления:** Направить `favorite`/`addToPlaylist`/`importPlaylist`/`removeFromPlaylist`/`deletePlaylist` через `LibraryRepository` под `libraryWrites.guarded`; очищать `LOCAL_EXCLUSIONS` строго для восстановленных `local:*` ID; проверять существование плейлиста в транзакции.
- **Риски исправления:** Сохранять строгий порядок блокировок `libraryWrites -> Room transaction` и сбрасывать `LOCAL_EXCLUSIONS` при `restoreBackup` только для ID из бэкапа.
- **Необходимые регрессионные тесты:** `LibraryWriteFenceTest` на гонку `deleteTrack` vs `favorite`/`addToPlaylist` и тест очистки `LOCAL_EXCLUSIONS` при `restoreBackup`.

### DBSEC-005
- **Уникальный ID:** `DBSEC-005`
- **Название проблемы:** [БЛОКИРОВКА ЗАПУСКА ПРИЛОЖЕНИЯ] Незащищённое чтение DataStore в `Preferences.resolveWelcomeGate` и игнорирование `smart_playlists`/`history` в `LibraryDao.hasUserData()`
- **Категория:** Базы данных и хранение / Надёжность запуска
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Preferences.kt:114-126, 224-236`; `Models.kt:93-94`; `ui/state/WelcomeViewModel.kt:40-65`
- **Затронутые классы и функции:** `Preferences.resolveWelcomeGate`, `LibraryDao.hasUserData`
- **Подробное описание:** `resolveWelcomeGate` читает `store.data.first()` (`227`) и `queueStore.data.first()` (`230`) напрямую, минуя `.catch { if (it is IOException) ... }` обёрток `settingsData`/`queueData`. Не-коррупционное `IOException` на файле очереди роняет запуск в экран ошибки `startupError`. Дополнительно `hasUserData()` проверяет только `tracks` и `playlists`, игнорируя `smart_playlists` и `history`.
- **Первопричина:** Обращение к сырому `dataStore.data` и неполный SQL-предикат `hasUserData()`.
- **Условия возникновения:** Сбой `IOException` на `queueStore`/`store` при старте; наличие только умных плейлистов/истории при сбросе настроек.
- **Сценарий воспроизведения:** При `IOException` на `queueStore` во время запуска приложение блокируется экраном ошибки старта.
- **Последствия для пользователя:** Недоступность всей библиотеки из-за сбоя чтения очереди или повторный показ мастера онбординга.
- **Подтверждение проблемы кодом или результатами тестирования:** `Preferences.kt:227-230` и `Models.kt:93-94`.
- **Рекомендуемый способ исправления:** Использовать `settingsData.first()` и `queueData.first()` (с перехватом `IOException`) и дополнить `hasUserData()` таблицами `smart_playlists` и `history`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тесты `PreferencesResetTest`/`PreferencesStoreTest` на `IOException` в `queueStore` и `hasUserData()` при наличии `SmartPlaylist`.

### ARCH-001
- **Уникальный ID:** `ARCH-001` *(объединено с `UI-011`)*
- **Название проблемы:** Потеря одноразовых UI-событий и сообщений об ошибках в `UiEvents.message`, `Downloads.errors` и `UiEvents.openYouTubeOriginal`
- **Категория:** Backend / Распространение состояния / Конкурентность / Жизненный цикл
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/UiEvents.kt:8-26`; `downloads/Downloads.kt:49, 55-58, 75-79`; `ui/state/DownloadsViewModel.kt:33`; `ui/MusicApp.kt:106-111`; `MainActivity.kt:76, 106-118, 133, 149, 172, 178, 190, 200, 220, 225, 230, 234, 252, 254, 262, 266, 275, 281, 287`; `player/PlaybackService.kt:458-463`
- **Затронутые классы и функции:** `UiEvents`, `UiEvents.postMessage`, `UiEvents.openYouTubeOriginal`, `Downloads.errors`, `DownloadsViewModel`, `MusicApp`, `MainActivity`
- **Подробное описание:**
  1. `UiEvents.message` на `MutableStateFlow<String?>(null)` конфлейтит параллельные сообщения и подавляет повторяющиеся; `MainActivity` в 15 точках пишет напрямую `events.message.value = ...` в обход `postMessage()`, а при `ready == false` коллектора в `MusicApp` нет.
  2. `Downloads.errors` (`SharedFlow` с `replay = 0`) эмитит ошибки старта (`reconcile`, `removeOrphanPackages`) до ленивого создания `DownloadsViewModel`.
  3. `UiEvents.openYouTubeOriginal` (`SharedFlow` без `replay`) теряется при `tryEmit` из фона, т.к. `MainActivity` собирает его внутри `repeatOnLifecycle(RESUMED)`.
- **Первопричина:** Использование `StateFlow` и `SharedFlow(replay = 0)` вместо буферизованного `Channel` + 15 прямых присваиваний в `MainActivity.kt`.
- **Условия возникновения:** Одновременные/повторные ошибки, ошибки инициализации `Downloads`, запуск YouTube-трека из фона с `YouTubeGuestAudioUnavailable`.
- **Сценарий воспроизведения:** Нажать Play с гарнитуры на ограниченном YouTube-треке при свёрнутом приложении — `openYouTubeOriginal` молча пропадает; два подряд `events.message.value = ...` теряют первое сообщение.
- **Последствия для пользователя:** Пропущенные сообщения об ошибках и неработающий редирект в YouTube из фона.
- **Подтверждение проблемы кодом или результатами тестирования:** `UiEvents.kt:16, 23`, `Downloads.kt:49`, `MainActivity.kt:107-108` и 15 записей в `MainActivity.kt`, `MusicApp.kt:106-111`.
- **Рекомендуемый способ исправления:** Перевести `UiEvents.message`, `UiEvents.openYouTubeOriginal` и `Downloads.errors` на `BufferedUiRequest<String>` (`Channel(Channel.BUFFERED)`) с единым коллектором и заменой прямых записей в `MainActivity.kt` на `postMessage(...)`.
- **Риски исправления:** Строго один коллектор на `Channel`; обновить тесты, читающие `events.message.value`.
- **Необходимые регрессионные тесты:** Юнит-тесты `UiEventsTest` и `Downloads`: последовательные/одинаковые сообщения, доставка `openYouTubeOriginal` из `STOPPED` в `RESUMED`, ошибки `reconcile()` до подписки `DownloadsViewModel`.

### ARCH-002
- **Уникальный ID:** `ARCH-002`
- **Название проблемы:** `PlaylistLinkImportWorker` удаляет staged-файл `setup-playlist-<id>.json` и возвращает `Result.success()` при блокировке или отказе `CatalogImportController.startLink`, а также работает без `setForeground()` при 45-минутном бюджете
- **Категория:** Backend / Фоновая работа (`WorkManager`) / Потеря состояния импорта *(пересечение с `FEAT-005`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/BackgroundSetupWorkers.kt:119-161`; `CatalogImportController.kt:96-104, 126-168, 229`
- **Затронутые классы и функции:** `PlaylistLinkImportWorker.doWork`, `CatalogImportController.startLink`, `enqueue`
- **Подробное описание:** `PlaylistLinkImportWorker` считает любой не-null `Job` из `startLink()` успешным, возвращает `Result.success()` и удаляет `setup-playlist-$id.json`. Но `CatalogImportController.enqueue` перехватывает все ошибки конфликта (`checkpoint != null`), блокировки (`offline`, 401/429) и таймаута внутри корутины, завершая `Job` нормально. Дополнительно воркер работает без `setForeground()`, рискуя отсечкой через 10 минут `JobScheduler` при 45-минутном бюджете контроллера.
- **Первопричина:** Отсутствие возврата статуса результата от `CatalogImportController` к воркеру и отсутствие `setForeground()`.
- **Условия возникновения:** Импорт по ссылке при приостановленном импорте, офлайн-режиме/ошибке сети или длительности > 10 минут.
- **Сценарий воспроизведения:** Поставить импорт каталога на паузу → отправить ссылку импорта по новой → воркер возвращает `Result.success()` и стирает `setup-playlist-<id>.json`.
- **Последствия для пользователя:** Поставленный импорт плейлиста бесследно исчезает или обрывается по таймауту `JobScheduler`.
- **Подтверждение проблемы кодом или результатами тестирования:** `BackgroundSetupWorkers.kt:129-158` и `CatalogImportController.kt:96-104, 132-165`.
- **Рекомендуемый способ исправления:** Возвращать явный исход выполнения (удалять `staged` только при записи в `catalog-import-v1.json` или успехе; иначе `Result.failure()`/`Result.retry()`) и вызывать `setForeground()` (`DATA_SYNC`).
- **Риски исправления:** Обрабатывать `ForegroundServiceStartNotAllowedException` при старте из фона.
- **Необходимые регрессионные тесты:** Тесты `PlaylistLinkImportWorker` на конфликт `checkpoint`, `offline == true` и таймаут.

### SRCH-001
- **Уникальный ID:** `SRCH-001`
- **Название проблемы:** Нажатие на умный плейлист в поиске по библиотеке не открывает его (сброс `selectedSmartId`)
- **Категория:** Поиск и каталоги / UI / Навигация
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:159-162, 285, 319-322`; `LibraryOverview.kt:353-363`
- **Затронутые классы и функции:** `MusicApp`, `openLibrary`, `BrandedLibraryOverview`, `DiscoveryController.openSmart`, `closeSmart`
- **Подробное описание:** При клике по найденному в поиске библиотеки умному плейлисту вызывается `openSmart(id)`, а затем `openLibrary("smart")`, который на `MusicApp.kt:160` видит `destination.filter != "smart"` и сбрасывает `closeSmart()`, возвращая `selectedSmartId` в `null`.
- **Первопричина:** Безусловный вызов `closeSmart()` в `openLibrary("smart")` при переходе из `LibraryOverview`.
- **Условия возникновения:** Поиск и открытие любого умного плейлиста с корневого экрана библиотеки.
- **Сценарий воспроизведения:** В «Библиотеке» через поиск найти умный плейлист и нажать на него — открывается общий список умных плейлистов вместо треков выбранного.
- **Последствия для пользователя:** Умный плейлист не открывается из поиска по библиотеке.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicApp.kt:159-162, 319-322`.
- **Рекомендуемый способ исправления:** Переходить в `onOpenSmartPlaylist` без `closeSmart()`, оставив сброс только на плитке категории «Умные».
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** UI-тест `androidTest`: клик по умному плейлисту в поиске `BrandedLibraryOverview` открывает `BrandedPlaylistPage` нужного плейлиста.

### SRCH-002
- **Уникальный ID:** `SRCH-002`
- **Название проблемы:** Топ-2 наиболее релевантных YouTube-трека молча исчезают из выдачи при `YouTubeGuestAudioUnavailable`, тогда как треки №3+ остаются доступными
- **Категория:** Поиск музыки / Ранжирование и доступность
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:449-471`; `MusicSearch.kt:59-94`; `ui/state/PlaybackConnection.kt:231-233`
- **Затронутые классы и функции:** `LibraryRepository.searchEverywhere`, `publishAvailableSearchHits`, `YouTubeGuestAudioUnavailable`
- **Подробное описание:** Топ-2 YouTube-результата проходят проактивную пробу; при `YouTubeGuestAudioUnavailable` (`httpCode == null`) в `MusicSearch.kt:77-92` ни одна ветка публикации не срабатывает и лучшие 2 трека бесследно удаляются, в то время как менее релевантные позиции №3+ остаются в списке.
- **Первопричина:** Отсутствие обработки `YouTubeGuestAudioUnavailable` (`httpCode == null`) в `publishAvailableSearchHits`.
- **Условия возникновения:** Поиск на YouTube, где топ-2 трека требуют авторизации/подтверждения возраста и отсутствуют в SoundCloud.
- **Сценарий воспроизведения:** Найти ограниченный YouTube-трек без копии на SoundCloud — позиции №1–2 исчезают, №3 остаётся.
- **Последствия для пользователя:** Пропажа самых точных результатов поиска и невозможность открыть их во внешнем YouTube.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:455-460` и `MusicSearch.kt:77-92`.
- **Рекомендуемый способ исправления:** Публиковать такие результаты как `externalOnly = true` / `temporaryUnverified = true` (с возможностью перехода в YouTube и исключением из автоочереди).
- **Риски исправления:** Сохранить исключение недоступных треков из автоочереди.
- **Необходимые регрессионные тесты:** Юнит-тест `MusicSearchTest` на `publishAvailableSearchHits` при `YouTubeGuestAudioUnavailable`.

### SRCH-003
- **Уникальный ID:** `SRCH-003`
- **Название проблемы:** Ошибочный парсинг исполнителя на YouTube Music: `"Композиция"` / `"Видео"` или счётчик прослушиваний/длительность подменяют имя артиста
- **Категория:** Поиск музыки / Метаданные / Парсинг провайдеров
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/YouTubeCatalog.kt:198-214`; `Sources.kt:462-463, 677`
- **Затронутые классы и функции:** `YouTubeCatalog.track`, `searchTrack`, `InnerTubeClient.webContext`, `youtubeArtist`
- **Подробное описание:** При `"hl": "ru"` YouTube Music возвращает `"Композиция • ..."` и `"Видео • ..."`, которых нет в фильтре `YouTubeCatalog.kt:209`, поэтому `artist` становится `"Композиция"`/`"Видео"`. На странице альбома без артиста `takeWhile { it != "•" }` берёт число просмотров/длительность до `fallbackArtist`.
- **Первопричина:** Неполный набор префиксов в `YouTubeCatalog.kt:209` и отсутствие отсечения длительности/просмотров перед `fallbackArtist`.
- **Условия возникновения:** Поиск или альбом YouTube Music при `"hl": "ru"` без `browseEndpoint` у артиста.
- **Сценарий воспроизведения:** Распарсить ответ YouTube с `"Композиция • Artist • 3:45"` без `browseEndpoint` — `track.artist == "Композиция"`.
- **Последствия для пользователя:** Искажение метаданных, поломка ранжирования `SmartSearchRanker` и промах `CatalogMatcher`.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:463, 677` vs `YouTubeCatalog.kt:209, 212-214`.
- **Рекомендуемый способ исправления:** Добавить `"композиция"`, `"видео"`, `"video"` в `YouTubeCatalog.kt:209` и фильтровать длительность/просмотры перед `fallbackArtist`.
- **Риски исправления:** Сохранять реальные текстовые имена артистов на сборниках.
- **Необходимые регрессионные тесты:** Юнит-тесты `YouTubeMetadataTest`/`MusicCatalogTest` для русской локали InnerTube.

### SRCH-004
- **Уникальный ID:** `SRCH-004`
- **Название проблемы:** Опечатки, частичное название и транслитерация в запросе `"Исполнитель Название"` получают оценку `0` и отсеиваются при наличии суффикса в названии трека
- **Категория:** Поиск музыки / Ранжирование и fuzzy matching
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt:77-108`; `LibraryRepository.kt:490, 552-557`; `ui/state/SearchRequestController.kt:117, 127`
- **Затронутые классы и функции:** `SmartSearchRanker.evaluate`, `isRelevant`, `LibraryRepository.searchEverywhere`, `SearchRequestController.request`
- **Подробное описание:** Комбинированные строки `"$artist $title"` не строятся при `term.length < title.normalized.length + 3` (`SmartSearchRanker.kt:82`), а пословный матчинг (`line 102`) требует точного совпадения слов без нечёткости и фонетики. Запросы с опечаткой или транслитом к трекам с суффиксом `(Remastered 2012)` получают `score = 0` и отсекаются `isRelevant`.
- **Первопричина:** Жёсткий порог длины перед генерацией `labels` и отсутствие нечёткого/фонетического сопоставления отдельных токенов.
- **Условия возникновения:** Запрос «Артист + Название» с опечаткой, неполным названием или транслитерацией.
- **Сценарий воспроизведения:** Ввести `"Кино Группа крвои"` при `"Группа крови (Remastered 2012)"` — `score == 0`, трек отбрасывается.
- **Последствия для пользователя:** Релевантные треки по запросам «артист + трек» с опечаткой пропадают из поиска.
- **Подтверждение проблемы кодом или результатами тестирования:** `SmartSearchRanker.kt:82, 102`, `LibraryRepository.kt:490`.
- **Рекомендуемый способ исправления:** Строить `labels` при любом многословном запросе (`words.size >= 2`) и поддержать фонетическое/нечёткое сравнение слов `>= 4` символов.
- **Риски исправления:** Следить за точностью на коротких словах и производительностью при $O(N \cdot M)$.
- **Необходимые регрессионные тесты:** Тесты `SmartSearchRankerTest` на `"Кино Группа крвои"`, `"Kino Gruppa"`, `"Кино Группа"` против `(Remastered 2012)`.

### SRCH-005
- **Уникальный ID:** `SRCH-005`
- **Название проблемы:** Один подкаст-эпизод или трек без артиста в плейлисте / «Избранном» Яндекс Музыки полностью срывает загрузку списка
- **Категория:** Поиск и каталоги / Интеграция с Яндекс Музыкой *(пересечение с `FEAT-003`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogProviders.kt:59-70, 192-216`
- **Затронутые классы и функции:** `CatalogParsers.yandexTrack`, `YandexCatalog.readPlaylist`, `likedTracks`, `playlistTracks`, `playlistLinkPreview`
- **Подробное описание:** `CatalogParsers.yandexTrack` отфильтровывает подкасты и треки с пустыми `artists`, возвращая `null`, но `readPlaylist` (`205`) и `likedTracks` (`214`) проверяют `ids.any { it !in resolved }` и бросают `SourceFailure`, срывая весь список.
- **Первопричина:** Отсутствие различения неполного ответа API и намеренно отфильтрованных записей (`podcast`/без артиста).
- **Условия возникновения:** Плейлист или «Избранное» Яндекс Музыки содержит >= 1 подкаст или безымянный трек.
- **Сценарий воспроизведения:** Открыть в `CatalogBrowser` или импортировать плейлист/«Избранное» Яндекса с подкастом — сбой `SourceFailure`.
- **Последствия для пользователя:** Полная невозможность открыть/импортировать плейлист или любимые треки Яндекса.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogProviders.kt:60, 66, 200-206, 212-215`.
- **Рекомендуемый способ исправления:** Проверять полноту ответа сервера по сырому `returnedIds`, пропуская отфильтрованные неподдерживаемые типы.
- **Риски исправления:** Учитывать корректное отображение числа доступных треков.
- **Необходимые регрессионные тесты:** Юнит-тест `CatalogProvidersTest` для плейлиста и `likedTracks` Яндекса с подкастом.

### DL-001
- **Уникальный ID:** `DL-001`
- **Название проблемы:** Загрузка треков YouTube, Spotify/iTunes, Deezer, VK и Яндекс Музыки ограничена поиском в SoundCloud и не вызывает `InnerTubeClient`
- **Категория:** Источники и скачивание / Логика резолвинга *(в связке с `NEW-B-002`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:294-389`; `ExtraTrackSources.kt:57-60`
- **Затронутые классы и функции:** `LibraryRepository.resolveDownload`, `downloadWithCandidates`, `resolveForDownload`, `InnerTubeClient.resolve`
- **Подробное описание:** В `resolveDownload` (`331-387`) для всех `needsMatch`-треков поиск выполняется **только** через `soundCloud.search` / `trySoundCloud`, никогда не вызывая `youtube.resolve` или `youtube.search` (если поток случайно не прогрет в `streams.fresh`).
- **Первопричина:** Безусловное отключение YouTube в `resolveDownload` без fallback на `InnerTubeClient` после неудачи SoundCloud.
- **Условия возникновения:** Скачивание трека YouTube, Spotify/iTunes, Deezer, VK или Яндекса, отсутствующего на SoundCloud, без предварительного прослушивания.
- **Сценарий воспроизведения:** Найти эксклюзивный YouTube/Spotify трек и нажать «Скачать» — ошибка «нет доступного аудио для скачивания», хотя онлайн-воспроизведение работает.
- **Последствия для пользователя:** Значительная часть каталога не скачивается и (в связке с `NEW-B-002`) загрязняет библиотеку.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:338-387` и `GuestDownloadTest.kt:128-134, 280-289`.
- **Рекомендуемый способ исправления:** Добавить управляемый fallback на `youtube.resolve` / `youtube.search` + `CatalogMatcher` после провала SoundCloud с бюджетом в `DownloadResolution`.
- **Риски исправления:** Обновление контракта `GuestDownloadTest` и контроль квот YouTube.
- **Необходимые регрессионные тесты:** Тест `resolveForDownload` для YouTube и Deezer/Spotify треков через YouTube fallback при пустом SoundCloud.

### DL-002
- **Уникальный ID:** `DL-002`
- **Название проблемы:** `DownloadStorage.prepareHls` удаляет все скачанные сегменты HLS при каждой повторной резолюции из-за включения подписанного URL/манифеста в `HLS_REVISION`
- **Категория:** Система скачивания / Кэширование и докачка HLS
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt:184-199`; `TrackDownloadWorker.kt:71, 134-139`
- **Затронутые классы и функции:** `DownloadStorage.hlsPackage`, `prepareHls`, `completeHls`, `TrackDownloadWorker.doWork`
- **Подробное описание:** `hlsPackage()` хэширует в `HLS_REVISION` сырые подписанные URL и текст манифеста `.m3u8`. При каждой паузе/ретрае/обрыве сети новые подписи CDN меняют хэш, и `prepareHls` вызывает `remove(id)`, стирая весь уже скачанный кэш сегментов.
- **Первопричина:** Включение ephemeral query-подписей CDN в хэш `HLS_REVISION`.
- **Условия возникновения:** Пауза, обрыв сети или ретрай во время загрузки любого HLS-трека (SoundCloud HQ / VK HLS).
- **Сценарий воспроизведения:** Поставить на паузу HLS-загрузку на 70% и возобновить — `prepareHls` удаляет кэш и качает с 0%.
- **Последствия для пользователя:** Неработающая докачка HLS, перерасход трафика и срывы длинных загрузок.
- **Подтверждение проблемы кодом или результатами тестирования:** `DownloadStorage.kt:185-199`.
- **Рекомендуемый способ исправления:** Вычислять `HLS_REVISION` от нормализованных `mediaIdentity` манифеста и сегментов с длительностью, перезаписывая только манифест при совпадении ревизии.
- **Риски исправления:** Повреждённые сегменты продолжат очищаться при провале `verifyAudio`.
- **Необходимые регрессионные тесты:** Тест `DownloadStorageTest` со сменой `Policy`/`Signature` между попытками без повторного скачивания уже загруженных сегментов.

### DL-003
- **Уникальный ID:** `DL-003`
- **Название проблемы:** `PlaybackService.onPlayerError` перезаписывает статус `complete` на `failed` в `offline_downloads` при любой ошибке воспроизведения `OfflineAsset`
- **Категория:** Система скачивания / Воспроизведение офлайн / Целостность состояния загрузок
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:451-457`; `data/Models.kt:303-304`; `ui/DownloadsScreen.kt:44, 74`
- **Затронутые классы и функции:** `PlaybackService`, `LibraryDao.downloadState`, `DownloadCard`
- **Подробное описание:** При любой `PlaybackException` на `OfflineAsset` (включая временный сбой `AudioTrack` при переключении Bluetooth или ошибку декодера/фокуса) `PlaybackService` безусловно ставит в Room `state = "failed"`, разрушая статус уже скачанного и верифицированного трека.
- **Первопричина:** Отсутствие проверки реального повреждения/отсутствия файла в `SimpleCache`.
- **Условия возникновения:** Любая `PlaybackException` при проигрывании скачанного трека.
- **Сценарий воспроизведения:** Проиграть скачанный трек → спровоцировать временный сбой `AudioSink` → статус в БД сбрасывается в `failed`, офлайн-доступ потерян.
- **Последствия для пользователя:** Ложная потеря скачанных треков и требование повторного скачивания.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:451-457` и `Models.kt:303-304`.
- **Рекомендуемый способ исправления:** Ставить `failed` только при подтверждённом отсутствии/порче данных в `SimpleCache` (`downloads.storage` / `UnrecognizedInputFormatException` / `CacheDataSourceException`).
- **Риски исправления:** Сохранить детекцию реально повреждённых кэшей.
- **Необходимые регрессионные тесты:** Тест `PlaybackService`: сбой `AudioSink` на `OfflineAsset` не меняет `state = "complete"`; отсутствие кэша переводит в `failed`.

### DL-004
- **Уникальный ID:** `DL-004`
- **Название проблемы:** Отсутствие инвалидации `StreamCache` при ошибке 401/403 во время скачивания по ранее сохранённому YouTube URL
- **Категория:** Система скачивания / Обработка истёкших ссылок
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:384-387`; `downloads/TrackDownloadWorker.kt:211-222`; `downloads/DownloadKeys.kt:40-45`
- **Затронутые классы и функции:** `LibraryRepository.resolveDownload`, `StreamCache.invalidate`, `TrackDownloadWorker.doWork`, `downloadCanRetry`
- **Подробное описание:** При 401/403 на потоке из `streams.fresh(...)` в `resolveDownload` `TrackDownloadWorker` запускает ретрай (`downloadCanRetry(0, 403) == true`), но `streams.invalidate` не вызывается. Следующая попытка берёт тот же протухший URL и на `attempt == 1` окончательно падает.
- **Первопричина:** Отсутствие `streams.invalidate(key)` при неуспешном `offer(cached)` в `resolveDownload`.
- **Условия возникновения:** Загрузка через прогретый `StreamCache` URL, отклонённый CDN с 401/403 раньше `expiresAt`.
- **Сценарий воспроизведения:** Воспроизвести YouTube-трек → поставить на скачивание → получить 403 → ретрай снова использует старую ссылку и падает навсегда.
- **Последствия для пользователя:** Повторные попытки загрузки при 401/403 не работают на кэшированных ссылках.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:384-387` и `StreamCache.kt:26-28`.
- **Рекомендуемый способ исправления:** Инвалидировать `streams.invalidate(key)` при ошибке `offer(cached)` с HTTP 401/403/404/410 и при наличии `youtube.resolve` запрашивать новый URL.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `GuestDownloadTest` / `LibraryRepository`: `MediaAccessFailure(403)` очищает `streams.hasFresh(key)`.

### DL-005
- **Уникальный ID:** `DL-005`
- **Название проблемы:** Проблемы получения прямых аудиопотоков YouTube (`InnerTubeClient.resolve`) из-за несогласованного `User-Agent`, устаревшего клиента и отсутствия разбора `signatureCipher`/`poToken`
- **Категория:** Источники музыки / YouTube
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:129-134, 460-463, 647-666`; `MediaUrlPolicy.kt:108, 162-167`; `MediaHttp.kt:91`
- **Затронутые классы и функции:** `InnerTubeClient.resolve`, `context`, `MusicNetwork.post`, `MediaPolicyInterceptor`
- **Подробное описание:** `/youtubei/v1/player` вызывается с профилем `ANDROID_MUSIC`, но с десктопным Chrome `User-Agent` и `Referer: https://music.youtube.com/`, без `visitorData`/`poToken`, без разбора `signatureCipher` и без резервных клиентов (`ANDROID_VR`/`IOS`/embed).
- **Первопричина:** Один неподписанный InnerTube-клиент со смешанным веб-`User-Agent`.
- **Условия возникновения:** Запросы к YouTube `/youtubei/v1/player`.
- **Сценарий воспроизведения:** YouTube отвечает `LOGIN_REQUIRED` или `403` на `googlevideo.com` для гостя.
- **Последствия для пользователя:** Частые отказы `YouTubeGuestAudioUnavailable` и 403 при стриминге/скачивании.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:460-463, 647-666` и `MediaUrlPolicy.kt:108, 164`.
- **Рекомендуемый способ исправления:** Согласовать `User-Agent`/`Referer` с клиентским профилем, получать `visitorData` и добавить каскад резервных InnerTube-клиентов.
- **Риски исправления:** Сохранить политику `MediaUrlPolicy` без утечек; проверять на живых ответах YouTube.
- **Необходимые регрессионные тесты:** Контрактные тесты заголовков и перебора клиентских профилей при `LOGIN_REQUIRED`.

### DL-006
- **Уникальный ID:** `DL-006`
- **Название проблемы:** Проверка длительности MP3 Яндекс Музыки (`probeYandexMp3Duration`) срывается на треках с ID3v2-тегом/обложкой > 64 КБ; гостевой путь `/download-info` не подписывает запрос
- **Категория:** Источники музыки / Яндекс Музыка
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:86-107`; `Mp3StreamDuration.kt:14-45`; `CatalogProviders.kt:150-167`; `ProviderConnections.kt:396-400`
- **Затронутые классы и функции:** `MusicNetwork.probeYandexMp3Duration`, `mp3StreamDurationMs`, `YandexCatalog.resolve`, `ProviderConnections.getGuestYandexTrack`
- **Подробное описание:** `probeYandexMp3Duration` запрашивает `Range: bytes=0-65535` (`64 КБ`). Если ID3v2-тег с обложкой превышает 64 КБ, `Mp3Extractor` не доходит до первого MPEG-фрейма, возвращает `null`, и полный трек отклоняется как неполный. Плюс гостевая ветка `CatalogProviders.kt:154` вызывает `getGuestYandexTrack("tracks/$id/download-info")` без подписи параметров `YandexDownloadInfo.parameters` и без заголовка `X-Yandex-Music-Client`.
- **Первопричина:** Жёсткий 64 КБ буфер пробы без расчёта размера ID3v2 и отсутствие параметров подписи в гостевом пути `YandexCatalog.resolve`.
- **Условия возникновения:** MP3 Яндекс Музыки с обложкой > 64 КБ; гостевой резолв трека Яндекса.
- **Сценарий воспроизведения:** Запустить MP3-трек Яндекса с ID3v2 > 64 КБ — `mp3StreamDurationMs` возвращает `null` и отклоняет оригинальный трек в пользу fallback.
- **Последствия для пользователя:** Валидные 320/192 kbps треки Яндекса отклоняются и подменяются поиском в SoundCloud/YouTube.
- **Подтверждение проблемы кодом или результатами тестирования:** `Mp3StreamDuration.kt:14, 20-25`, `Sources.kt:89`, `CatalogProviders.kt:153-155`.
- **Рекомендуемый способ исправления:** Читать первые 10 байт заголовка ID3v2, вычислять `tagSize` (с потолком 2 МБ), запрашивать `Range: bytes=$offset-${offset + 65535}` (с fallback для ответа `200`) и передавать подписанные параметры в гостевой путь.
- **Риски исправления:** Два маленьких Range-запроса при большом ID3v2 вместо одного.
- **Необходимые регрессионные тесты:** Тест `mp3StreamDurationMs` на MP3-фикстуре с ID3v2-тегом 128 КБ.

### NEW-B-001
- **Уникальный ID:** `NEW-B-001`
- **Название проблемы:** Глобальный флаг `delayForOrigin` в `DownloadResolution` блокирует fallback в SoundCloud при `429`/`503 Retry-After` от Яндекса или VK
- **Категория:** Межмодульные стыки (`Sources` ↔ `Downloads`) / Источники музыки и скачивание
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DownloadResolution.kt:17, 23-25, 39-45`; `LibraryRepository.kt:331-376`; `ResolutionCascade.kt:69`
- **Затронутые классы и функции:** `DownloadResolution.resolve`, `LibraryRepository.resolveDownload`, `SourceFailure.requestsDelay`
- **Подробное описание:** При скачивании `vk`/`yandex`-трека `resolveDownload` использует один `DownloadResolution` и для исходного источника, и для блока fallback `if (needsMatch)` (SoundCloud). Если Яндекс или VK возвращает `429` или `503 Retry-After`, `delayForOrigin = true` ставится на уровне всего объекта `DownloadResolution`, после чего на строке `25` (`if (available <= 0 || delayForOrigin) return null`) все попытки fallback в SoundCloud мгновенно обрываются без сетевого запроса.
- **Первопричина:** Хранение backoff-флага одного origin-провайдера на уровне общего каскада `DownloadResolution`.
- **Условия возникновения:** Скачивание трека `vk`/`yandex`, когда исходный сервис ответил `429` или `503 Retry-After`.
- **Сценарий воспроизведения:** Поставить на загрузку трек Яндекса/VK → получить 429 → `delayForOrigin = true` → блок `if (needsMatch)` пропускает SoundCloud, хотя SoundCloud доступен.
- **Последствия для пользователя:** Паралич резервного скачивания через SoundCloud именно в момент rate-limit/перегрузки основного провайдера.
- **Подтверждение проблемы кодом или результатами тестирования:** `DownloadResolution.kt:17, 25, 41-44`, `ResolutionCascade.kt:69`, `LibraryRepository.kt:331-376`.
- **Рекомендуемый способ исправления:** Изолировать `delayForOrigin` по домену/провайдеру либо не распространять backoff исходного `track.source` на независимые fallback-источники.
- **Риски исправления:** Сохранять строгую проверку длительности и качества в `CatalogMatcher` при переходе на SoundCloud.
- **Необходимые регрессионные тесты:** JVM unit-тест `LibraryRepository`/`DownloadResolution`: `429` от `yandex`/`vk` успешно переключается на доступного кандидата SoundCloud.

### PLAY-001
- **Уникальный ID:** `PLAY-001`
- **Название проблемы:** Ложный отказ воспроизведения и ошибка при быстром переключении треков (вытеснении `onSetMediaItems`)
- **Категория:** Воспроизведение / Конкурентность / `MediaSession`
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:333-349, 680-720`; `PendingSelectionGate.kt:26-45, 56-63`; `DualDeckPlayer.kt:429-438`; `PlaybackRefusal.kt:19-20`
- **Затронутые классы и функции:** `PlaybackService` (`onSetMediaItems`, `resolveFuture`), `PendingSelectionGate`, `DualDeckPlayer.handleSetPlayWhenReady`
- **Подробное описание:** При быстром переключении с трека A на трек B второй `onSetMediaItems` отменяет `future1`, но строки `700, 714` безусловно помечают `selectionGate.fail(future1)` (`failed = true`). Последующий хвостовой `play(A)` в очереди контроллера Media3 видит `failed == true` и вызывает ложный `onPlaybackRefused("Воспроизведение не начато: звук был прерван...")` + `releaseTemporaryForeground()`.
- **Первопричина:** Отсутствие отдельного статуса вытеснения (`superseded`) в `PendingSelectionGate` при отмене `future1` новым `requestVersion`.
- **Условия возникновения:** Быстрый выбор двух треков до завершения подготовки очереди в `onSetMediaItems`.
- **Сценарий воспроизведения:** На холодном старте нажать трек A, затем через 50 мс трек B — появляется Snackbar с ложной ошибкой, хотя трек B запускается.
- **Последствия для пользователя:** Ложные ошибки при нормальном быстром перелистывании треков.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:698-716`, `PendingSelectionGate.kt:32-44, 56-63` и `SessionGateOrderingTest`.
- **Рекомендуемый способ исправления:** Добавить состояние `Selection.superseded` и тихо подавлять хвостовой `play()` вытесненной селекции без `onPlaybackRefused` и `sendError`.
- **Риски исправления:** Сохранить защиту от возобновления старого трека при реальном провале нового (`SessionGateOrderingTest`).
- **Необходимые регрессионные тесты:** `androidTest` в `SessionGateOrderingTest` на вытеснение `setMediaItems(A)+play()` запросом `setMediaItems(B)+play()`.

### PLAY-002
- **Уникальный ID:** `PLAY-002`
- **Название проблемы:** Утечка ошибки самовосстанавливающегося сбоя на UI (`PlaybackConnection`) до вызова `decks.suppressPlaybackError(true)`
- **Категория:** Воспроизведение / Обработка ошибок / `MediaSession`
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:230-233, 398-399, 444-472`; `DualDeckPlayer.kt:61, 418-423`; `ui/state/PlaybackConnection.kt:55-58, 159-163`
- **Затронутые классы и функции:** `PlaybackService.onCreate`, `Player.Listener.onPlayerError`, `DualDeckPlayer`, `PlaybackConnection`
- **Подробное описание:** `MediaSession.Builder` (`line 230`) регистрируется раньше `decks.addListener(...)` (`line 399`). При первой ошибке воспроизведения (`retryCount == 0`) `MediaSession` пересылает `onPlayerError` в `PlaybackConnection` (который сразу показывает ошибку в Snackbar) **до** того, как `PlaybackService.onPlayerError` (`line 470`) успевает выставить `decks.suppressPlaybackError(true)`.
- **Первопричина:** Позднее включение `suppressPlaybackError(true)` во внешнем слушателе после создания `MediaSession`.
- **Условия возникновения:** Любая восстанавливаемая ошибка с `playWhenReady == true` и `retryCount == 0` (протухший URL, обрыв при смене сети).
- **Сценарий воспроизведения:** После паузы дольше TTL ссылки нажать Play — мигает Snackbar ошибки при успешном автовосстановлении.
- **Последствия для пользователя:** Ложные сообщения об ошибке при штатном самовосстановлении потоков.
- **Подтверждение проблемы кодом или результатами тестирования:** Порядок `PlaybackService.kt:230`, `399`, `470` и `PlaybackConnection.kt:56-58`.
- **Рекомендуемый способ исправления:** Подавлять первичную ошибку внутри `DualDeckPlayer` до вызова `invalidateState()` в `MediaSession`.
- **Риски исправления:** Гарантировать снятие подавления при отказе/отмене восстановления.
- **Необходимые регрессионные тесты:** `androidTest` с `MediaSession` + `MediaController`: первая восстанавливаемая ошибка не вызывает `onPlayerError` на контроллере.

### PLAY-003
- **Уникальный ID:** `PLAY-003`
- **Название проблемы:** `refreshQueueSources` читает физический `player.playWhenReady` и замораживает воспроизведение при boundary-pause кроссфейда
- **Категория:** Воспроизведение / Кроссфейд / Офлайн-обновление
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:620-637`; `DualDeckPlayer.kt:112-115, 260-277, 425-438, 487`
- **Затронутые классы и функции:** `PlaybackService.refreshQueueSources`, `DualDeckPlayer.cancelTransition`, `getState`
- **Подробное описание:** При `boundaryPaused == true` кроссфейда физический `player.playWhenReady` равен `false`, хотя логическое намерение `decks.playWhenReady` равно `true`. `refreshQueueSources` сохраняет `intent = player.playWhenReady` (`false`), отменяет кроссфейд (`cancelTransition`), заменяет `MediaItem` и присваивает `player.playWhenReady = false`, замораживая воспроизведение без звука при активной кнопке «Пауза» в UI.
- **Первопричина:** Чтение физического `player.playWhenReady` вместо `decks.playWhenReady`.
- **Условия возникновения:** Обновление источников очереди во время `boundaryPaused == true`.
- **Сценарий воспроизведения:** Включить кроссфейд, дождаться `boundaryPaused` при завершении фоновой загрузки текущего трека — музыка останавливается в UI-статусе Play.
- **Последствия для пользователя:** Внезапная остановка музыки с рассинхронизацией статуса Play/Pause.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:621, 627, 635` vs `DualDeckPlayer.kt:113-114, 275`.
- **Рекомендуемый способ исправления:** Использовать `val intent = decks.playWhenReady` вместо `player.playWhenReady`.
- **Риски исправления:** Низкие (`offline == true` по-прежнему ставит на паузу на строке `640`).
- **Необходимые регрессионные тесты:** `androidTest` в `DualDeckRegressionTest` для замены `MediaItem` активного индекса при `boundaryPaused`.

### PLAY-004
- **Уникальный ID:** `PLAY-004`
- **Название проблемы:** `LibraryRepository.invalidate(id)` не сбрасывает кэш `VkPlaylistClient.streamCache`
- **Категория:** Воспроизведение / Истечение ссылок / Источники аудио
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:276, 393, 398`; `VkPlaylistClient.kt:181-202`; `player/PlaybackService.kt:477`
- **Затронутые классы и функции:** `LibraryRepository.invalidate`, `offline`, `VkPlaylistClient.resolve`, `streamCache`
- **Подробное описание:** `VkPlaylistClient` держит отдельный внутренний `streamCache`, который не очищается ни при `LibraryRepository.invalidate(id)`, ни при `offline(true)`. При 403 или досрочном протухании ссылки VK автовосстановление получает тот же битый URL повторно.
- **Первопричина:** Несвязанный дублирующий кэш потоков в `VkPlaylistClient`.
- **Условия возникновения:** Сбой/истечение ссылки VK раньше `expiresAt` с запуском автовосстановления.
- **Сценарий воспроизведения:** При 403 на VK CDN `PlaybackService` вызывает `invalidate(id)` и `prepare()`, но `VkPlaylistClient` возвращает старую ссылку.
- **Последствия для пользователя:** Неработающее автовосстановление потоков VK.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:393, 398` и `VkPlaylistClient.kt:181-202`.
- **Рекомендуемый способ исправления:** Добавить `invalidate(trackId)` и `clearCache()` в `VkPlaylistClient` (или убрать дубль в пользу `StreamCache`) и вызывать их из `LibraryRepository`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `LibraryRepository` + `VkPlaylistClient` на повторный сетевой `resolve` после `invalidate(id)`.

### PLAY-005
- **Уникальный ID:** `PLAY-005`
- **Название проблемы:** `NeDotifyApp.audioCache` инициализирует `SimpleCache` с лимитом 256 МБ до загрузки `AudioSettingsStore`, преждевременно удаляя кэш сверх 256 МБ
- **Категория:** Воспроизведение / Кэширование потоков / Хранилище
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/NeDotifyApp.kt:60-72`; `player/StreamingCacheEvictor.kt:11-26`; `data/AudioSettingsStore.kt:52-59, 95-112`
- **Затронутые классы и функции:** `NeDotifyApp.audioCache`, `StreamingCacheEvictor`, `AudioSettingsStore`
- **Подробное описание:** При создании `SimpleCache` (`NeDotifyApp.kt:61-68`) передаётся `StreamingCacheEvictor(256 MB)`, который синхронно в конструкторе `SimpleCache` вытесняет весь накопленный кэш сверх 256 МБ до того, как асинхронная корутина прочитает лимит 512 МБ / 1 ГБ из `AudioSettingsStore`.
- **Первопричина:** Жёсткий начальный лимит 256 МБ до подтверждения настройки из DataStore.
- **Условия возникновения:** Лимит кэша 512 МБ / 1 ГБ, накоплено > 256 МБ кэша, холодный перезапуск приложения.
- **Сценарий воспроизведения:** Накопить 500 МБ кэша при лимите 1 ГБ → перезапустить приложение и включить онлайн-трек → ~244 МБ кэша стираются мгновенно.
- **Последствия для пользователя:** Потеря кэша сверх 256 МБ при каждом холодном старте, лишний трафик.
- **Подтверждение проблемы кодом или результатами тестирования:** `NeDotifyApp.kt:61-68` и байткод `SimpleCache`/`LeastRecentlyUsedCacheEvictor`.
- **Рекомендуемый способ исправления:** До первого `setLimit` из `AudioSettingsStore` использовать безопасный верхний предел (`1024 MB`) либо читать лимит до открытия `SimpleCache`.
- **Риски исправления:** Низкие.
- **Необходимые регрессионные тесты:** Юнит-тест `StreamingCacheEvictorTest`: кэш > 256 МБ сохраняется до `setLimit(512 MB)` и урезается при `setLimit(128 MB)`.

### PERF-001
- **Уникальный ID:** `PERF-001`
- **Название проблемы:** Полное PCM-декодирование скачиваемых треков (`ExoPlayerAssetLoader` / `Transformer`) на главном потоке (`Looper.getMainLooper()`) *(забирает `MainLooper` из `DL-007`)*
- **Категория:** Производительность / CPU / Главный поток / Микрофризы и риск ANR
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/HlsAudioVerification.kt:27-76`; `DownloadStorage.kt:246-279`; `TrackDownloadWorker.kt:153-155`; `AudioFileExporter.kt:87-111`
- **Затронутые классы и функции:** `verifyDecodedAudio`, `DownloadStorage.verifyAudio`, `TrackDownloadWorker.doWork`, `AudioFileExporter.transcode`
- **Подробное описание:** `verifyDecodedAudio` и `AudioFileExporter.transcode` принудительно используют `Dispatchers.Main.immediate` и `Looper.getMainLooper()` для `ExoPlayerAssetLoader` / `Transformer`, декодируя 100% треков в PCM прямо на главном потоке UI (до 2 параллельных загрузок, бюджет до 10 мин).
- **Первопричина:** Выбор `Dispatchers.Main.immediate` и `Looper.getMainLooper()` вместо выделенного `HandlerThread`.
- **Условия возникновения:** Завершение любого скачивания или экспорт M4A.
- **Сценарий воспроизведения:** Загрузить 2 длинных трека и прокручивать списки — лаги и риск ANR на этапе верификации.
- **Последствия для пользователя:** Падение FPS, фризы анимаций и риск ANR при массовом скачивании.
- **Подтверждение проблемы кодом или результатами тестирования:** `HlsAudioVerification.kt:33, 53-68` и `AudioFileExporter.kt:88-91`.
- **Рекомендуемый способ исправления:** Использовать выделенный `HandlerThread` (`setLooper(bgLooper)`) и сериализовать жизненный цикл `AssetLoader`/`Transformer` на этом потоке.
- **Риски исправления:** Гарантировать освобождение `HandlerThread` при отмене без утечек.
- **Необходимые регрессионные тесты:** `AudioFileExporterTest` + тест `verifyDecodedAudio` на `Looper.myLooper() != Looper.getMainLooper()`.

### FEAT-001
- **Уникальный ID:** `FEAT-001`
- **Название проблемы:** «Мой Flow» и автовоспроизведение (`DiscoveryEngine.selectFlow`) не используют граф рекомендаций `RiffDiscoveryEngine`, дублируют одинаковые треки из разных источников и формируют полностью детерминированную повторяющуюся очередь
- **Категория:** Рекомендации и Flow (`Recommendations & Discovery`)
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:47-75, 144-154`; `ui/state/PlaybackConnection.kt:348-368`; `player/PlaybackService.kt:539-560`
- **Затронутые классы и функции:** `DiscoveryRanking.select`, `DiscoveryEngine.selectFlow`, `PlaybackConnection.startFlow`, `PlaybackService` (`autoplayPolling`)
- **Подробное описание:** `DiscoveryRanking.select` фильтрует только по `track.id` (пропуская дубликаты одного трека из разных источников) и сортирует строго детерминированно. При исчерпании локальной библиотеки `selectFlow` обращается только к 24 трекам `starterTracks` и никогда не вызывает `riff.recommendVibeTracks`.
- **Первопричина:** Отсутствие семантической дедупликации/jitter в `DiscoveryRanking` и отсутствие вызова `RiffDiscoveryEngine` в `selectFlow`.
- **Условия возникновения:** Повторный запуск Flow, наличие кросс-источниковых дублей в библиотеке, малая библиотека (<= 30 треков).
- **Сценарий воспроизведения:** Запустить Flow на библиотеке из 10 треков с дублями — дубли идут в очередь, повтор даёт тот же порядок, автовоспроизведение останавливается.
- **Последствия для пользователя:** Повтор одинаковых песен, однообразный Flow и преждевременная остановка автовоспроизведения.
- **Подтверждение проблемы кодом или результатами тестирования:** `DiscoveryEngine.kt:54-73, 144-154` и `DiscoveryRankingTest.kt:41-49`.
- **Рекомендуемый способ исправления:** Фильтровать дубликаты по `isDuplicateOrVariant`, добавить jitter при интерактивном запуске и добирать треки через `riff.recommendVibeTracks` (с жёстким бюджетом 5–8 с).
- **Риски исправления:** Уложиться в 30-секундный таймаут `PlaybackConnection.startFlow`.
- **Необходимые регрессионные тесты:** Юнит-тесты `DiscoveryRanking.select` (дубликаты) и `selectFlow` (расширение через `RiffDiscoveryEngine`).

### FEAT-002
- **Уникальный ID:** `FEAT-002`
- **Название проблемы:** `DiscoveryEngine.recommendations()` генерирует до 5 `DailyMix` последовательно и блокирует отображение «Для тебя» на 60–120+ секунд; изменение `favoriteArtists` отменяет и перезапускает расчёт с нуля
- **Категория:** Рекомендации и производительность
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:161-244`; `RiffDiscovery.kt:546-622`; `DiscoveryController.kt:44-77, 151-156`
- **Затронутые классы и функции:** `DiscoveryEngine.recommendations`, `RiffDiscoveryEngine.generateDailyMixes`, `RecommendationLoader`
- **Подробное описание:** `generateDailyMixes` строит до 5 миксов последовательно, делая десятки сетевых вызовов суммарно на 60–120+ секунд и блокируя вывод уже готовой волны «Для тебя» до конца цикла; смена `favoriteArtists` перезапускает процесс с нуля.
- **Первопричина:** Последовательный цикл по бакетам и единый атомарный эмит `DiscoveryState`.
- **Условия возникновения:** Открытие Главной при холодном дневном кэше и непустой истории.
- **Сценарий воспроизведения:** Очистить кэш дня при >= 8 прослушанных треках → открыть Главную → индикатор загрузки висит минуту+.
- **Последствия для пользователя:** Многократное ожидание загрузки Главной и срывы генерации при навигации.
- **Подтверждение проблемы кодом или результатами тестирования:** `RiffDiscovery.kt:589-620` и `DiscoveryEngine.kt:207-243`.
- **Рекомендуемый способ исправления:** Распараллелить генерацию миксов (через `async` + общий `Semaphore` и лимит 12–15 с) и отдавать `wave` сразу до готовности `dailyMixes`.
- **Риски исправления:** Синхронно дедуплицировать треки между миксами после `awaitAll()`.
- **Необходимые регрессионные тесты:** Тест генерации 5 миксов с задержкой шлюза и проверкой отсутствия дублей между миксами.

### FEAT-003
- **Уникальный ID:** `FEAT-003`
- **Название проблемы:** Импорт и предпросмотр плейлистов Яндекс Музыки падает на плейлистах > 1000 треков, а гостевой парсер `parsePublicYandexPlaylist` теряет треки без вложенного объекта `track` *(пересечение с `SRCH-005` и `DBSEC-010`)*
- **Категория:** Внешние интеграции и импорт плейлистов (`External Imports`)
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/PlaylistLinkImporter.kt:186-197, 237-248`; `CatalogProviders.kt:192-197`
- **Затронутые классы и функции:** `PlaylistLinkImporter.yandex`, `parsePublicYandexPlaylist`, `YandexCatalog.readPlaylist`
- **Подробное описание:** Авторизованный `readPlaylist` падает при `> 1000` треках вместо усечения до `MAX_ITEMS = 500` с предупреждением, а гостевой `parsePublicYandexPlaylist` отбрасывает треки после ~100–150 позиции (приходящие без вложенного `track`). *(Обработка подкастов в `CatalogProviders.kt:205, 214` закреплена за `SRCH-005`.)*
- **Первопричина:** Жёсткий лимит 1000 в preview-режиме и отсутствие дозагрузки голых ID в гостевом парсере.
- **Условия возникновения:** Импорт плейлиста Яндекс Музыки > 1000 треков или > 150 треков гостем.
- **Сценарий воспроизведения:** Вставить ссылку на плейлист Яндекса на 1050 треков (с аккаунтом) или 300 треков (гостем) — отказ или потеря треков.
- **Последствия для пользователя:** Срыв или неполный импорт крупных плейлистов Яндекс Музыки.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogProviders.kt:195-197` и `PlaylistLinkImporter.kt:239-247`.
- **Рекомендуемый способ исправления:** Для `playlistLinkPreview` обрезать до `MAX_ITEMS` с warning и дозагружать голые ID в гостевом парсере (с учётом лимита 8 МБ `DBSEC-010`).
- **Риски исправления:** Сохранить проверку полноты для не-preview вызовов при сетевых ошибках.
- **Необходимые регрессионные тесты:** Тесты `YandexCatalog` на 1200 треков и `parsePublicYandexPlaylist` на голые ID.

### FEAT-004
- **Уникальный ID:** `FEAT-004`
- **Название проблемы:** Кэширование пустых промахов (404 / «текст не найден») в `LyricsClient` и `LyricsDiskCache` на 10 минут вытесняет реальные кэшированные тексты с диска и блокирует автоповтор
- **Категория:** Тексты песен (`Lyrics & Cache`)
- **Приоритет:** `P1` *(граничный с `P2`)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LyricsClient.kt:40-52, 84-92`; `LyricsDiskCache.kt:89-116`; `ui/state/LyricsViewModel.kt:45-49`
- **Затронутые классы и функции:** `LyricsClient.lyrics`, `cached`, `LyricsDiskCache.write`, `LyricsViewModel.loadLyricsInternal`
- **Подробное описание:** Пустые ответы (`!content.hasContent()`) сохраняются на 10 минут в общий 100-файловый дисковый LRU-кэш `LyricsDiskCache`, физически удаляя сохранённые тексты других песен, а `LyricsViewModel` трактует пустой `cached(track)` как готовый ответ без повторного запроса.
- **Первопричина:** Запись negative cache на диск в общую LRU-квоту.
- **Условия возникновения:** Открытие текстов для ненайденных песен при заполненном кэше (100 файлов) или повторное открытие в течение 10 минут.
- **Сценарий воспроизведения:** Накопить 100 текстов → открыть неизвестный трек → старый валидный текст удалён с диска, на диске пустой файл.
- **Последствия для пользователя:** Потеря кэшированных офлайн-текстов и ложное «Текст не найден» без автоповтора.
- **Подтверждение проблемы кодом или результатами тестирования:** `LyricsClient.kt:84-91`, `LyricsDiskCache.kt:112-113`, `LyricsViewModel.kt:45-49`.
- **Рекомендуемый способ исправления:** Не писать пустые результаты в `LyricsDiskCache` (оставить короткий negative cache только в RAM с очисткой при retry/смене сети).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `LyricsDiskCache` + `LyricsClient`: 404 не создаёт файл на диске и не вытесняет 100 валидных текстов.
