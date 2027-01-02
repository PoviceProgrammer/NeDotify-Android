# Полный технический отчёт по аудиту Soneth Android (`NeDotify_Android`)

**Дата отчёта (UTC):** `2026-12-02`  
**Объект аудита:** `c:\Users\Артур\NeDotify\NeDotify_Android` (приложение **Soneth / Liquid Music v3.2.1**, `applicationId = ru.nedotify.app`, `minSdk = 31`, `compileSdk = 37`, `targetSdk = 37`, `HEAD = 6aeb1f4`)  
**Исключённые области:** `NeDotify_Linux`, `NeDotify_Windows` (вне области по требованиям пользователя) и замороженный `NeDLP` (`.NO_AI/`, нулевые ссылки и зависимости из `NeDotify_Android`).  
**Режим:** Комплексный read-only аудит перед масштабным публичным релизом (без модификации исходного кода, с независимой верификацией всех находок, прогоном сборки, 835 JVM unit-тестов и `lintDebug`).

---

## 1. Общая оценка технического состояния проекта

Кодовая база `NeDotify_Android` (аудированный снимок: 203 `.kt` файла основного кода, 112 файлов JVM unit-тестов, 45 файлов `androidTest`, 5 файлов `debug` и 6 схем Room `1.json..6.json`; внешние конкурентные добавления в рабочей копии после `2026-12-02T12:48Z` в ходе финализации отчёта — `HomeCandidates.kt`, `HomeRanking.kt`, `HomeShelfCache.kt`, `HomeTaste.kt`, пост-аудитные `Home*Test.kt` / `HomeRankingFixture.kt` и схема `7.json` — находятся вне снимка и не аудировались) демонстрирует высокую инженерную культуру в базовых инвариантах безопасности и хранения:
- **Сильные стороны:** настроена строгая политика URL (`MediaUrlPolicy`, `usesCleartextTraffic="false"`, запрет XXE при разборе XML Яндекса, PKCE S256 с constant-time проверкой `state`, AES-256-GCM с AAD через Android Keystore); присутствует барьер записи `LibraryWrites` / `DeletedTracks`, `ReplaceFileCorruptionHandler` для DataStore, потоковый `BackupCodec` с защитой от OOM (`allocationSafe`) и `dependencyLocking` + `verification-metadata.xml`. Все 4 Kotlin-набора (`debug`, `release`, `debugUnitTest`, `debugAndroidTest`) компилируются с 0 ошибок, а все 835 офлайн-unit-тестов проходят.
- **Ключевые риски публичного релиза:** **приложение НЕ готово к масштабному публичному релизу без устранения 28 критических/высоких дефектов (`P0` = 1, `P1` = 27).** Главные блокеры сосредоточены на стыках подсистем:
  1. **Необратимая потеря учётных данных и целостности состояния (`DBSEC-001` P0; `DBSEC-002`, `DBSEC-003`, `DBSEC-005` P1):** временные сбои Android Keystore классифицируются как порча записи и стирают OAuth-токены; повреждённый `nedotify_library_id` блокирует экспорт/восстановление; гонки `LibraryViewModel` в обход `LibraryWrites` и неочищенный `LOCAL_EXCLUSIONS` приводят к потере избранного/плейлистов и исключению локальных треков; прямое чтение DataStore на старте блокирует запуск.
  2. **Система скачивания и источники (`DL-001`..`DL-006`, `NEW-B-001`, `PERF-001` P1):** скачивание не использует YouTube fallback при промахе SoundCloud (а при сочетании с `NEW-B-002` засоряет библиотеку мёртвыми треками); глобальный `delayForOrigin` парализует fallback в SoundCloud при 429/503 от Яндекса/VK; HLS-докачка SoundCloud уничтожается при каждом ретрае; любая ошибка `ExoPlayer` на офлайн-треке сбрасывает статус в `failed`; `InnerTubeClient` использует несогласованные заголовки без `poToken`/`signatureCipher`; 64 КБ проба MP3 Яндекса отбрасывает треки с большими обложками; PCM-декодирование при верификации идёт на `MainLooper`.
  3. **Воспроизведение и аудиодвижок (`PLAY-001`..`PLAY-005` P1):** быстрая смена треков вызывает ложный отказ воспроизведения; ошибки самовосстановления утекают в UI; `refreshQueueSources` замораживает воспроизведение при boundary-pause кроссфейда; `VkPlaylistClient.streamCache` не сбрасывается при инвалидации; `audioCache` обрезает кэш до 256 МБ до загрузки пользовательской настройки 512 МБ / 1 ГБ.
  4. **Поиск, рекомендации, импорты и события (`SRCH-001`..`SRCH-005`, `FEAT-001`..`FEAT-004`, `ARCH-001`, `ARCH-002` P1):** потеря одноразовых UI-событий и удаление staged-файла импорта при конфликте; невозможность открыть умный плейлист из поиска по библиотеке; исчезновение топ-2 YouTube-результатов при `YouTubeGuestAudioUnavailable`; подмена имени артиста на «Композиция»/«Видео»; провал опечаток в запросах «Артист + Название»; срыв плейлистов Яндекс Музыки на подкастах и >1000 треках; однообразный Flow без `RiffDiscovery`; минутные последовательные загрузки миксов дня; вытеснение полезных текстов песен пустым 404-кэшем.

---

## 2. Сводная статистика аудита (141 верифицированная запись)

Все расчёты сверены по результатам независимой верификации (`Agent 9A` и `Agent 9B`) и `MASTER_SYNTHESIS_RULES.md`. Дубликат `UI-011` объединён в `ARCH-001`; из `ARCH-015`#3 выделен самостоятельный баг `ARCH-017`; добавлены 3 новых межмодульных находки (`NEW-A-001`, `NEW-B-001`, `NEW-B-002`).

### 2.1. Распределение по категориям (доменам), приоритетам и статусам подтверждения

| Домен / Префикс | Всего | P0 | P1 | P2 | P3 | P4 | Подтверждённый баг | Вероятный дефект | Предложение по улучшению |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **UI, UX и навигация (`UI-*`)** | **23** | 0 | 0 | 13 | 7 | 3 | 19 | 1 | 3 |
| **Backend, архитектура и конкурентность (`ARCH-*`)** | **17** | 0 | 2 | 8 | 5 | 2 | 15 | 0 | 2 |
| **Поиск и каталоги (`SRCH-*`)** | **19** | 0 | 5 | 8 | 3 | 3 | 14 | 2 | 3 |
| **Источники и скачивание (`DL-*`)** | **14** | 0 | 6 | 6 | 1 | 1 | 12 | 1 | 1 |
| **Воспроизведение и аудиодвижок (`PLAY-*`)** | **15** | 0 | 5 | 6 | 2 | 2 | 12 | 1 | 2 |
| **Производительность и ресурсы (`PERF-*`)** | **16** | 0 | 1 | 11 | 2 | 2 | 13 | 1 | 2 |
| **БД, хранение и безопасность (`DBSEC-*`)** | **14** | 1 | 3 | 7 | 1 | 2 | 10 | 2 | 2 |
| **Рекомендации, импорты, тексты и функции (`FEAT-*`)** | **20** | 0 | 4 | 9 | 4 | 3 | 16 | 1 | 3 |
| **Межмодульные стыки (новые `NEW-*`)** | **3** | 0 | 1 | 1 | 1 | 0 | 3 | 0 | 0 |
| **ИТОГО** | **141** | **1** | **27** | **69** | **26** | **18** | **114** | **9** | **18** |

### 2.2. Матрица «Статус подтверждения × Приоритет»

| Статус подтверждения | P0 | P1 | P2 | P3 | P4 | Итого |
|---|---:|---:|---:|---:|---:|---:|
| **Подтверждённый баг** | 1 | 27 | 63 | 23 | 0 | **114** |
| **Вероятный дефект** | 0 | 0 | 6 | 3 | 0 | **9** |
| **Предложение по улучшению** | 0 | 0 | 0 | 0 | 18 | **18** |
| **ИТОГО** | **1** | **27** | **69** | **26** | **18** | **141** |

- **Вероятные дефекты (9):** `UI-021` (P2), `SRCH-012` (P2), `SRCH-013` (P2), `DL-011` (P2), `PLAY-011` (P2), `DBSEC-012` (P2*), `PERF-015` (P3), `DBSEC-011` (P3), `FEAT-017` (P3).
- **Предложения по улучшению (18, все P4):** `UI-022`, `UI-023`, `UI-024`, `ARCH-015`, `ARCH-016`, `SRCH-017`, `SRCH-018`, `SRCH-019`, `DL-014`, `PLAY-014`, `PLAY-015`, `PERF-013`, `PERF-016`, `DBSEC-013`, `DBSEC-014`, `FEAT-018`, `FEAT-019`, `FEAT-020`.

---

## 3. Результаты сборки, тестирования и статического анализа

Диагностика выполнена через ASCII-junction обёртки (`verify.ps1`, `tools/run-unit-tests.ps1`, `C:\Temp\nedotify-875BE1BD0C\project`, `JDK 21.0.12.101`, `Gradle 9.3.1`, `AGP 9.1.1`, `Kotlin 2.2.10`):

| Проверка | Команда / Инструмент | Результат | Примечания |
|---|---|---|---|
| **Lock-файл и каталог зависимостей** | `tools/check-catalog-lock.ps1` | **PASS (exit 0)** | 40 библиотек в каталоге согласованы с lockfile (`sqlite-jdbc` имеет 2 версии в разных конфигурациях). |
| **Компиляция (Debug, Release, UnitTest, AndroidTest)** | `verify.ps1` / `run-unit-tests.ps1` | **PASS (0 ошибок)** | 33 предупреждения компилятора Kotlin (`2` main/release, `11` unitTest, `20` androidTest). |
| **JVM Unit-тесты** | `:app:testDebugUnitTest` | **835 / 835 PASS** (110 сьютов, `0` failed, `0` skipped, `25.122s`) | Исключён `LiveProviderProbeTest` (требует `-PliveProviderProbes=true`); `PreferencesDiagnosticsTestHelper` без `@Test`. Под `--rerun-tasks` Gradle 9.3.1 падает после генерации отчёта на `NoSuchFileException` (`in-progress-results-generic*.bin`). |
| **Android Lint** | `:app:lintDebug` (`lint 9.1.1`) | **0 ошибок, 9 предупреждений** | Ключевые: `DefaultUncaughtExceptionDelegation` и `SetTextI18n` в `CrashReport.kt`, `UseOfNonLambdaOffsetOverload` в `BrandedSwitchChip.kt`, `UnusedAttribute` в `AndroidManifest.xml:20`, `ModifierParameter`/`ModifierFactoryExtensionFunction`. |
| **Instrumentation-тесты (`androidTest`)** | `:app:compileDebugAndroidTestKotlin` / `adb devices -l` | **Скомпилированы (45 файлов), НЕ ЗАПУСКАЛИСЬ** | Устройство `emulator-5554` в состоянии `offline`; `connectedDebugAndroidTest` не выполнялся. |

---

## 4. Журнал сверки, дедупликации и верификации (`Agent 9A` & `Agent 9B`)

1. **Объединение дубликата:** `UI-011` (`UiEvents.message` на `MutableStateFlow`) полностью объединён с **`ARCH-001`** (`P1`) с включением 15 прямых присваиваний `events.message.value = ...` в `MainActivity.kt` и анализа `MusicApp.kt:106-111`.
2. **Разделение дефекта:** Из `ARCH-015` (подпункт 3) выделен самостоятельный подтверждённый баг **`ARCH-017`** (`P3`: `NeDotifyApp.bootstrap by lazy` навсегда кэширует исключение инициализации и ломает кнопку «Повторить»); остальные пункты `ARCH-015` сохранены как `P4`.
3. **Повышение до подтверждённых (`UPGRADED_TO_CONFIRMED`):** `ARCH-011`, `ARCH-012`, `ARCH-014`.
4. **Понижение до вероятных (`DOWNGRADED_TO_PROBABLE`):** `UI-021`, `PLAY-011`, `PERF-015`, `SRCH-012`, `SRCH-013`, `DL-011` (часть сопоставления; замена `-large` -> `-t500x500` в `Sources.kt:199` подтверждена), `DBSEC-011`, `DBSEC-012`, `FEAT-017`.
5. **Реклассификация в `Предложение по улучшению` (`P4`):** `UI-022` (`P3->P4`), `UI-023`, `UI-024`, `ARCH-015`, `ARCH-016`, `PLAY-014`, `PLAY-015`, `PERF-013` (`P3->P4`), `PERF-016`, `SRCH-017` (`P3->P4`), `SRCH-018`, `SRCH-019`, `DL-014`, `DBSEC-013` (`P3->P4`), `DBSEC-014`, `FEAT-018` (`P3->P4`), `FEAT-019`, `FEAT-020`.
6. **Прочие корректировки приоритетов:** `UI-001` (`P1->P2`), `UI-007` (`P2->P3`), `UI-015` (`P2->P3`), `UI-016` (`P2->P3`), `DBSEC-002` (`P0->P1`), `DBSEC-003` (`P0->P1`, граничный с P0), `DBSEC-004` (`P1->P2`).
7. **Исправленные фактические неточности исходных черновиков:**
   - `DBSEC-013`: `LibraryMigrationJvmTest.kt:53-56` реально прогоняет `MIGRATION_5_6` и сравнивает с `6.json` (опечатка `schema(5)` только на строке `91`; в `androidTest` отсутствует `MigrationTestHelper` для `5->6`).
   - `SRCH-010`: `LibraryScreen.kt:163-167` также использует гонку `playback.shuffle()` (передано в `PLAY-010`), массовая загрузка `forEach` передана в `DL-009`, а за `SRCH-010` закреплён сброс `DiscoveryController`.
   - `SRCH-019`: ветка `"all"` в `MusicCatalogRepository.search` не является мёртвым кодом — она вызывается из `WelcomeViewModel.kt:183`.
   - `UI-020`: заголовок уточнён строго по `AppPage.PROFILE_HOME` в `canGoBack` (`MusicApp.kt:232-233`) без ошибочного упоминания дубликата `BackHandler`/`COLLECTION`.
   - `UI-010`: уточнено, что `LibraryOverview.kt:655` использует `remember(playlist.id)`, а `vkTitle`/`fileName` в `WelcomeViewModel` переживают поворот в RAM, но теряются при смерти процесса (`FEAT-007`).
   - `UI-021`: уточнено, что 4 из 5 мест защищены (`GROUP BY` / PK / `usedIds`), уязвимость остаётся в `CatalogScreens.kt:257`, `DiscoveryControls.kt:51`, `LiquidScreens.kt:198`.
   - `PERF-007`: уточнено, что `QueueCheckpoint.shouldWrite()` вызывается каждые 5с и строит 2x `JSONArray` через `QueueSnapshotCodec.identity()` на `Main`, а полная `encode()` пишется при изменении или раз в 30с.
   - `PERF-014`: уточнено, что `SettingsViewModel.kt:19` оборачивает `acknowledgeReset` в `Dispatchers.IO`, но сам метод `Preferences.acknowledgeReset` синхронен с `fd.sync()`.
8. **Новые находки на межмодульных стыках:** `NEW-A-001` (`P3`), `NEW-B-001` (`P1`), `NEW-B-002` (`P2`).
9. **Матрица частичных пересечений (разделение ответственности без двойного учёта в плане исправлений):**
   - `SRCH-005` (`CatalogProviders.kt:205,214`) ↔ `FEAT-003` (`PlaylistLinkImporter.kt:237-248`)
   - `ARCH-002` (`PlaylistLinkImportWorker` + `setForeground()`) ↔ `FEAT-005` (`ConnectionsViewModel` + `PlaylistLinkControls`)
   - `DBSEC-008` (дедупликация `document:`/`local:` + `attachLocal`) ↔ `FEAT-013` (прогресс `<250`, `application/ogg`, сироты `artwork/*.img`) ↔ `PERF-005` (N+1 SQL / `OFFSET`)
   - `PERF-001` (`MainLooper` в `verifyDecodedAudio` & `AudioFileExporter.transcode`) ↔ `DL-007` (прогресс `<99%`/`1%` и 4x ретраи при `audioDurationDefect`)
   - `DBSEC-009` (проверка `state` + `viewModelScope`) ↔ `UI-002` (маршрут `"settings"` -> `PROFILE_HOME`)
   - `ARCH-010` (`UncaughtExceptionHandler` + однопроцессная UI-обработка) ↔ `DBSEC-007` (`CrashReportActivity` в release + clipboard leak)
   - `ARCH-009` (пересчёт `smartTrackState` от 750ms тиков `offline_downloads`) ↔ `PERF-015` (5с чекпоинт `history` -> `reportSnapshot` / `smartTrackState`)
   - `PERF-010` (`SearchRequestController` + кэш 384) ↔ `SRCH-019` (UI-батчинг проб)
   - `PERF-011` (`StatFs` + `reconcile` N+1 + `Mutex`-мапы) ↔ `DL-014`
   - `FEAT-015` (недостижимый `0 dB` шаг) ↔ `PLAY-015` (`+0 дБ`, `playNext`, FGS `contentIntent`)
   - `UI-023` (`LazyRow` вложенность, `BrandedProfileScreen` `artworkModel`) ↔ `PERF-004` (`LyricsView` `focus.value`), `PERF-013` (`WelcomeArtists`)

---

## 5. Ключевые межмодульные цепочки отказов

1. **«Поиск → Скачивание → Библиотека-призрак» (`DL-001` + `NEW-B-002` + `DL-004`):** попытка скачать YouTube-трек из поиска (`TrackRow`) сразу записывает его в Room `tracks` через `Downloads.enqueue` -> `prepareDownload` (`NEW-B-002`), после чего `resolveDownload` не обращается к YouTube (`DL-001`) или получает 403 по старому `StreamCache` без инвалидации (`DL-004`). Загрузка падает, а неиграбельный трек остаётся в «Моей библиотеке».
2. **«Rate-Limit → Паралич Fallback» (`NEW-B-001` + `DL-012`):** `429`/`503 Retry-After` от Яндекса или VK выставляет глобальный `delayForOrigin` в `DownloadResolution`, мгновенно блокируя резервный поиск в SoundCloud (`NEW-B-001`), тогда как `VkPlaylistClient.reloadAudioStream` вовсе глотает 429 (`DL-012`).
3. **«Верификация аудио → Фризы UI и зависание прогресса» (`PERF-001` + `DL-007` + `DL-009`):** массовое скачивание ставит 20 воркеров (`DL-009`), 2 активных воркера декодируют PCM на `MainLooper` (`PERF-001`), пока UI висит на `1%`/`99%` и гоняет 4 круга ретраев при расхождении длительности (`DL-007`), а 18 ожидающих воркеров сжигают лимит `JobScheduler`.
4. **«Кроссфейд / Офлайн / Повтор → Потеря звука и статуса» (`PLAY-002` + `PLAY-003` + `DL-003` + `PLAY-004`):** временный сбой `AudioTrack`/кодека на скачанном треке переводит его в `failed` в Room (`DL-003`), при автовосстановлении ошибка утекает в UI (`PLAY-002`), для VK протухшая ссылка не чистится (`PLAY-004`), а фоновое обновление `refreshQueueSources` замораживает boundary-pause кроссфейда (`PLAY-003`).
5. **«Удаление / Бэкап / Восстановление → Рассинхронизация библиотеки» (`DBSEC-001` + `DBSEC-002` + `DBSEC-003` + `DBSEC-008` + `FEAT-013`):** временный сбой Keystore удаляет токены (`DBSEC-001`); гонка `LibraryViewModel` мимо `LibraryWrites` с `deleteTrack` теряет лайки/плейлисты (`DBSEC-003`), а `LOCAL_EXCLUSIONS` блокирует сканирование восстановленных треков, пока `scanMediaStore` и `importUris` плодят дубли `local:`/`document:` (`DBSEC-008`, `FEAT-013`).

---

## 6. Полный каталог проблем (141 запись)

### 6.1. UI, UX и навигация (`UI-001`..`UI-010`, `UI-012`..`UI-024` — 23 проблемы; `UI-011` объединён в `ARCH-001`)

> **Примечание по дедупликации:** Исходная запись `UI-011` (`UiEvents.message` на `MutableStateFlow<String?>`) объединена с **`ARCH-001`** (`P1`, Подтверждённый баг) и не учитывается повторно в статистике `UI`.

#### Подтверждённые баги (`UI`: 19)

##### UI-001
- **Уникальный ID:** `UI-001`
- **Название проблемы:** Выбор темы «Material You» не применяет динамическую палитру Material You и стиль `UiStyle.Classic`
- **Категория:** UI / Темы, дизайн-система, переключение Material You / Branded
- **Приоритет:** `P2` *(скорректировано с `P1`: функциональный дефект настроек темы, не блокирует воспроизведение, поиск или скачивание)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/Design.kt:52-64`; `SettingsScreen.kt:83-104`; `WelcomeWizardScreen.kt:166-168, 189-210`
- **Затронутые классы и функции:** `NeDotifyTheme(appearance, dark, artworkColor, content)`, `ThemeControls`, `WelcomeAppearance`, `UiStyle`
- **Подробное описание:** В настройках внешнего вида (`ThemeControls`) и в мастере преднастройки (`WelcomeAppearance`) пользователю предлагается тема `"material" to "Material You"`. Однако рабочая перегрузка `NeDotifyTheme(appearance, ...)` жёстко передаёт `dynamicColors = false, uiStyle = UiStyle.Branded` (`Design.kt:62`). В режиме `"material"`/`"system"` из обоев берётся только один цвет `wallpaperColorScheme(dark).primary` как акцент, а все поверхности, фоны и контролы остаются жёстко привязанными к `brandedColorScheme` и `UiStyle.Branded`. Вся ветка `UiStyle.Classic` в реальном приложении недостижима.
- **Первопричина:** В 3-параметровой обёртке `NeDotifyTheme` (`Design.kt:62`) захардкожены `dynamicColors = false` и `uiStyle = UiStyle.Branded` вместо маппинга `appearance.mode == "material" || appearance.mode == "system"`.
- **Условия возникновения:** Выбор режима оформления `"Material You"` в настройках внешнего вида или на шаге 1 мастера преднастройки.
- **Сценарий воспроизведения:**
  1. Открыть Профиль → «Внешний вид» (или шаг 1 мастера преднастройки).
  2. Выбрать «Material You».
  3. Фактический результат: меняются только акцентные элементы (`primary`), фон остаётся фиксированным `#0F1014` / `#F3F4F6`, стиль `UiStyle.Classic` не включается.
- **Последствия для пользователя:** Заявленная опция «Material You» работает лишь как выбор акцентного цвета для фирменной графитовой темы.
- **Подтверждение проблемы кодом или результатами тестирования:** `Design.kt:58-63`: `NeDotifyTheme(dark, appearance.accent, artworkColor = ..., dynamicColors = false, uiStyle = UiStyle.Branded, content = content)`.
- **Рекомендуемый способ исправления:** При `systemTheme == true` (`"material"`/`"system"`) передавать `dynamicColors = true` и, при наличии переключателя дизайна, `uiStyle = UiStyle.Classic` (либо явно переименовать опцию в «Акцент из обоев» и удалить мёртвую ветку `UiStyle.Classic`).
- **Риски исправления:** Включение `dynamicColors = true` и `UiStyle.Classic` потребует обновления скриншотных тестов (`AppearanceControlsTest`, `BrandedLibraryNativeTest.wallpaperAccentKeepsBrandedLibrary`).
- **Необходимые регрессионные тесты:** Compose UI-тест в `androidTest/ui/` для 3-параметровой `NeDotifyTheme(Appearance(mode = "material"), ...)` с проверкой `ColorScheme` и `LocalUiStyle.current`.

##### UI-002
- **Уникальный ID:** `UI-002`
- **Название проблемы:** После OAuth-авторизации Spotify пользователь попадает на корень профиля вместо раздела «Музыкальные сервисы»
- **Категория:** UI / Навигация, глубокие ссылки, OAuth *(см. также `DBSEC-009`)*
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/ConnectionsViewModel.kt:202-205`; `MusicApp.kt:75-83`
- **Затронутые классы и функции:** `ConnectionsViewModel.handleSpotifyRedirect`, `MusicApp`
- **Подробное описание:** При возврате из браузера по redirect URI `ConnectionsViewModel.handleSpotifyRedirect()` выставляет `events.requestedRoute.value = "settings"`. В `MusicApp.kt:78` маршрут `"settings"` сопоставлен с `navigation.openProfile()`, что открывает корневой экран профиля `AppPage.PROFILE_HOME` вместо раздела `ProfileSection.SERVICES` (`AppPage.PROFILE_SECTION`, `filter = "SERVICES"`).
- **Первопричина:** После миграции старых экранов на `ProfileSection` обработчик `events.requestedRoute` в `MusicApp.kt:78` остался привязанным к `openProfile()`.
- **Условия возникновения:** Возврат в `MainActivity` по OAuth callback Spotify.
- **Сценарий воспроизведения:**
  1. Перейти в Профиль → «Музыкальные сервисы» → «Войти» (Spotify).
  2. Завершить авторизацию в браузере и вернуться в приложение.
  3. Приложение открывает корень Профиля вместо «Музыкальных сервисов».
- **Последствия для пользователя:** Дезориентация после входа в Spotify: статус подключения и кнопка «Коллекция» не видны сразу.
- **Подтверждение проблемы кодом или результатами тестирования:** `ConnectionsViewModel.kt:203` (`events.requestedRoute.value="settings"`) и `MusicApp.kt:78` (`"settings", "profile" -> navigate(navigation.openProfile())`).
- **Рекомендуемый способ исправления:** Выделить маршрут `"services"` / `"connections"` (либо вести `"settings"` к `ProfileSection.SERVICES.destination()`), исправляя совместно с `DBSEC-009` (проверка `state` до навигации).
- **Риски исправления:** Низкие; проверить случай, когда пользователь уже на экране `ProfileSection.SERVICES`.
- **Необходимые регрессионные тесты:** Unit-тест навигации на `requestedRoute = "services"` с проверкой `AppDestination(AppPage.PROFILE_SECTION, filter = "SERVICES")`.

##### UI-003
- **Уникальный ID:** `UI-003`
- **Название проблемы:** Повторно открытый мастер преднастройки (`reopened = true`) перезаписывает выбранную тему фиксированной палитрой `WindowTheme`
- **Категория:** UI / Темы, мастер преднастройки (`WelcomeWizardScreen`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/WelcomeWizardScreen.kt:166-168`; `WindowDesign.kt:64-74`; `MainActivity.kt:305-308`
- **Затронутые классы и функции:** `WelcomeWizardScreen`, `WindowTheme`, `MainActivity`
- **Подробное описание:** При повторном запуске мастера из настроек (`reopened = true`) `WelcomeWizardScreen.kt:166-168` поверх `NeDotifyTheme(draft.appearance, dark, null)` вкладывает `WindowTheme(dark, content = wizard)`. `WindowTheme` подменяет `MaterialTheme.colorScheme` фиксированной схемой `NightWindow`/`DayWindow`, игнорируя выбранный пользователем акцент.
- **Первопричина:** Применение диалоговой обёртки `WindowTheme` к полноэкранному мастеру при `reopened = true`.
- **Условия возникновения:** Повторное открытие мастера преднастройки из Профиль → Основные → «Пройти преднастройку заново».
- **Сценарий воспроизведения:**
  1. Открыть «Основные» → «Пройти преднастройку заново».
  2. На шаге «Внешний вид» выбрать акцент «Мятный» или «Фиолетовый».
  3. Кнопки и поля ввода мастера остаются сине-серыми (`NightWindow`/`DayWindow`).
- **Последствия для пользователя:** Пользователь не видит реальный внешний вид выбранного акцента в UI мастера до его завершения.
- **Подтверждение проблемы кодом или результатами тестирования:** `WelcomeWizardScreen.kt:166-168`: `if (reopened) WindowTheme(dark, content = wizard) else wizard()`.
- **Рекомендуемый способ исправления:** Убрать обёртку `WindowTheme(dark, ...)` при `reopened = true` и всегда рендерить `wizard()` внутри `NeDotifyTheme`.
- **Риски исправления:** Минимальные (`wizard` уже рендерит полноэкранный `Surface`).
- **Необходимые регрессионные тесты:** Compose UI-тест `WelcomeWizardScreen(..., reopened = true)` с проверкой совпадения `MaterialTheme.colorScheme.primary` с акцентом из `draft.appearance`.

##### UI-004
- **Уникальный ID:** `UI-004`
- **Название проблемы:** Мерцание и сброс акцентного цвета темы на розовый (`#DFBCCD`) при каждой смене трека в режиме «Обложка»
- **Категория:** UI / Динамическое оформление, визуальные скачки
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/ArtworkAtmosphere.kt:106-127`; `Design.kt:61` *(эталон в `BrandedPlaylistPage.kt:286-288`)*
- **Затронутые классы и функции:** `rememberCoverAtmosphere`, `rememberArtworkModel`, `NeDotifyTheme`, `CoverAtmospheres`
- **Подробное описание:** В `rememberCoverAtmosphere` состояние `atmosphere` создаётся с ключом `(context, model)` и начальным значением `null`. При смене трека `model` меняется, `atmosphere.value` мгновенно сбрасывается в `null` до завершения асинхронной декодировки (даже при наличии в LRU-кэше `CoverAtmospheres`), а `Design.kt:61` подставляет розовый фолбэк `Color(0xFFDFBCCD)`. Аналогично `rememberArtworkModel` для `file:` обложек стартует с `null`.
- **Первопричина:** Использование `remember(context, model) { mutableStateOf(null) }` вместо удержания предыдущей атмосферы и синхронного чтения in-memory кэша `CoverAtmospheres`.
- **Условия возникновения:** Тема «Обложка» (`appearance.mode == "artwork"`) или атмосферный фон плеера при переключении треков.
- **Сценарий воспроизведения:**
  1. Включить тему «Обложка».
  2. Переключить трек с синей обложкой на трек с зелёной обложкой.
  3. На 1–10 кадров акцентный цвет интерфейса дёргается в розовый `#DFBCCD`.
- **Последствия для пользователя:** Заметное цветовое мерцание всего интерфейса при каждом переключении трека.
- **Подтверждение проблемы кодом или результатами тестирования:** `ArtworkAtmosphere.kt:122-126` (`val atmosphere = remember(context, model) { mutableStateOf<CoverAtmosphere?>(null) }`), `Design.kt:61` (`artworkColor ?: Color(0xFFDFBCCD)`).
- **Рекомендуемый способ исправления:** Хранить предыдущую атмосферу (`remember(context, offline)`) до загрузки новой при `model != null`, читать кэш `CoverAtmospheres` синхронно, обнуляя только при `model == null`.
- **Риски исправления:** При переключении на трек без обложки (`model == null`) нужно явно сбрасывать состояние, чтобы не остался цвет предыдущего трека.
- **Необходимые регрессионные тесты:** UI-тест смены двух обложек с проверкой отсутствия промежуточного `Color(0xFFDFBCCD)`.

##### UI-005
- **Уникальный ID:** `UI-005`
- **Название проблемы:** Захват снимка `navigation` по значению в `MusicApp` и `LaunchedEffect(requestedRoute)` теряет переходы при быстрых нажатиях и гонках
- **Категория:** UI / Навигация, гонки состояний
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:65-83, 118-128, 259-283, 335-343`
- **Затронутые классы и функции:** `MusicApp`
- **Подробное описание:** В `MusicApp` обработчики переходов вызывают `navigate(navigation.open(...))`, захватывая локальный снимок `navigation` времени композиции. `LaunchedEffect(requestedRoute)` (`MusicApp.kt:76`) не содержит `navigation` в ключе эффекта, а `navigate(next)` перезаписывает `encodedNavigation` целиком вместо применения функции трансформации к актуальному значению.
- **Первопричина:** Отсутствие атомарного обновления `updateNavigation((AppNavigationState) -> AppNavigationState)`, читающего текущее `encodedNavigation`.
- **Условия возникновения:** Два быстрых нажатия в одном кадре (например, тап по вкладке и мини-плееру) или одновременный OAuth-redirect и действие пользователя.
- **Сценарий воспроизведения:**
  1. Быстро нажать в один кадр смену вкладки и кнопку мини-плеера.
  2. Второй вызов `navigate(navigation.showPlayer())` со старым снимком `navigation.selectedTab` перезаписывает первый переход.
- **Последствия для пользователя:** Потеря навигационных переходов и откат вкладок.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicApp.kt:67` (`fun navigate(next:AppNavigationState) {encodedNavigation=encodeNavigation(next)}`), `MusicApp.kt:76-83` (`LaunchedEffect(requestedRoute)`).
- **Рекомендуемый способ исправления:** Заменить `navigate(next)` на `updateNavigation(transform: (AppNavigationState) -> AppNavigationState)`, читающую актуальный `decodeNavigation(encodedNavigation)` (как уже сделано в `goBack()`).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Compose-тест двух последовательных вызовов `updateNavigation` в рамках одного кадра.

##### UI-006
- **Уникальный ID:** `UI-006`
- **Название проблемы:** Возможный краш `ActivityNotFoundException` при открытии ссылок на экране «О приложении» и неполный перехват в поиске
- **Категория:** UI / Обработка ошибок, внешние ссылки, стабильность
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/ProfileAboutScreen.kt:125-135`; `SearchScreen.kt:146-153`
- **Затронутые классы и функции:** `ProfileExternalRow`, `UriHandler.tryOpenTrackPage`
- **Подробное описание:** `ProfileAboutScreen.kt:129-134` оборачивает `LocalUriHandler.current.openUri(url)` только в `catch (_: IllegalArgumentException)`. На устройстве без браузера или под Work Profile/MDM вызов бросает `ActivityNotFoundException` или `SecurityException`, роняя приложение. В `SearchScreen.kt:146-153` перехвачены `IllegalArgumentException` и `SecurityException`, но пропущен `ActivityNotFoundException`.
- **Первопричина:** Неполный набор перехватываемых исключений `Context.startActivity` при вызове `AndroidUriHandler.openUri()`.
- **Условия возникновения:** Отсутствие установленного/доступного браузера или политики MDM при нажатии внешней ссылки в разделе «О приложении»/«Лицензии»/«Поиск».
- **Сценарий воспроизведения:**
  1. На устройстве без браузера открыть Профиль → «О приложении».
  2. Нажать «Исходный код» или «Сообщество Telegram».
  3. Приложение падает с неперехваченным `ActivityNotFoundException`.
- **Последствия для пользователя:** Аварийное закрытие приложения при открытии любой внешней ссылки.
- **Подтверждение проблемы кодом или результатами тестирования:** `ProfileAboutScreen.kt:129-134` (`catch (_: IllegalArgumentException)`) и `SearchScreen.kt:146-153` (без `ActivityNotFoundException`, в отличие от `MainActivity.kt:111`).
- **Рекомендуемый способ исправления:** Перехватывать `ActivityNotFoundException`, `SecurityException` и `IllegalArgumentException` в обоих местах с отображением понятного сообщения.
- **Риски исправления:** Отсутствуют.
- **Необходимые регрессионные тесты:** Compose UI-тест с подставным `UriHandler`, бросающим `ActivityNotFoundException` и `SecurityException`.

##### UI-007
- **Уникальный ID:** `UI-007`
- **Название проблемы:** Уведомление импорта плейлистов использует непрозрачную иконку `ic_nedotify` вместо монохромной `ic_notification_soneth`
- **Категория:** UI / Ресурсы, системные уведомления
- **Приоритет:** `P3` *(скорректировано с `P2`: чисто визуальный дефект статус-бара, работа воркера не нарушается)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/BackgroundSetupWorkers.kt:173`; `res/drawable/ic_nedotify.xml:1-4`; `res/drawable/ic_notification_soneth.xml:1-14`
- **Затронутые классы и функции:** `PlaylistLinkImportWorker.notifyProgress`
- **Подробное описание:** `PlaylistLinkImportWorker` задаёт `.setSmallIcon(R.drawable.ic_nedotify)`, вектор которой содержит сплошной непрозрачный фон `M0,0h48v48h-48z`, тогда как в ресурсах есть специальная монохромная иконка `ic_notification_soneth`. На Android 12+ альфа-маска превращает `ic_nedotify` в сплошной квадрат в статус-баре.
- **Первопричина:** Выбран цветной launcher/app-вектор вместо монохромного глифа уведомлений.
- **Условия возникновения:** Показ системного уведомления импорта плейлиста по ссылке при наличии `POST_NOTIFICATIONS`.
- **Сценарий воспроизведения:** Запустить импорт любого плейлиста по ссылке и посмотреть на значок в статус-баре — отображается сплошной белый/серый квадрат.
- **Последствия для пользователя:** Некорректный вид иконки уведомления в статус-баре.
- **Подтверждение проблемы кодом или результатами тестирования:** `BackgroundSetupWorkers.kt:173`: `.setSmallIcon(R.drawable.ic_nedotify)`.
- **Рекомендуемый способ исправления:** Заменить на `R.drawable.ic_notification_soneth`.
- **Риски исправления:** Отсутствуют.
- **Необходимые регрессионные тесты:** Проверка конфигурации уведомления `PlaylistLinkImportWorker` на использование `ic_notification_soneth`.

##### UI-008
- **Уникальный ID:** `UI-008`
- **Название проблемы:** `SwipeToPlayNext` перехватывает горизонтальные свайпы влево и хранит `offset` без ключа трека
- **Категория:** UI / Жесты, конфликты взаимодействия
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/SwipeToPlayNext.kt:50, 68-80`
- **Затронутые классы и функции:** `SwipeToPlayNext`
- **Подробное описание:** `detectHorizontalDragGestures` в `SwipeToPlayNext` вызывает `change.consume()` при любом горизонтальном сдвиге, включая свайп влево при `offset == 0f` (где действие «Играть следующим» не работает), блокируя родительские скроллеры и системные жесты. Кроме того, `remember { mutableFloatStateOf(0f) }` не привязан к идентификатору трека/ключа, что при реиспользовании слота во время анимации возврата может оставлять смещение.
- **Первопричина:** Отсутствие фильтра направления жеста (`overSlop > 0f`) на уровне touch slop и отсутствие ключа в `remember`.
- **Условия возникновения:** Свайп влево по строке трека или перестройка списка в ходе анимации возврата свайпа.
- **Сценарий воспроизведения:** Потянуть строку трека влево — жест поглощается строкой (`change.consume()`), хотя визуально строка остаётся на `0f`.
- **Последствия для пользователя:** Конфликты с горизонтальными жестами и потенциальное залипание смещения при обновлении списка.
- **Подтверждение проблемы кодом или результатами тестирования:** `SwipeToPlayNext.kt:50, 73-75`: `onHorizontalDrag = { change, delta -> change.consume(); offset = (offset + delta).coerceIn(...) }`.
- **Рекомендуемый способ исправления:** Использовать `awaitEachGesture` + `awaitHorizontalTouchSlopOrCancellation` с проверкой направления (`overSlop > 0f` с учётом RTL) и сбросом `offset` при смене ключа/`onDispose`.
- **Риски исправления:** Перепроверить `TrackRowContentTest.onlyAnIntentionalRightSwipeQueuesTheTrackAndTheRowReturns`.
- **Необходимые регрессионные тесты:** Тест в `TrackRowContentTest`: свайп влево не потребляет события у родительского горизонтального скроллера.

##### UI-009
- **Уникальный ID:** `UI-009`
- **Название проблемы:** Очередь плеера: гонка индексов при отложенном закрытии `LiquidMenu` и сохранение старой вкладки `playerTab` после закрытия плеера
- **Категория:** UI / Плеер, очередь воспроизведения, меню
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/PlayerScreen.kt:76, 100-118`; `LiquidMotion.kt:190-202, 263-267`; `MusicApp.kt:170, 244, 369`
- **Затронутые классы и функции:** `PlayerScreen`, `LiquidMenu`, `LiquidMenuAction`, `MusicApp`
- **Подробное описание:**
  1. В меню элемента очереди (`PlayerScreen.kt:104-118`) указан `closeOnClick = true`, откладывающий выполнение `onClick` на 160 мс анимации закрытия меню. Если за это время очередь сдвинулась, `currentQueueIndex()` может вернуть `-1` или смещённый индекс.
  2. `playerTab` (`MusicApp.kt:170`) не сбрасывается в `0` при закрытии полноэкранного плеера (`onClose` в `MusicApp.kt:369`), из-за чего при повторном открытии плеера через мини-плеер пользователь сразу попадает на вкладку «Текст» или «Очередь».
- **Первопричина:** Отложенное исполнение мутации очереди до конца анимации меню и отсутствие сброса `playerTab = 0` в `onClose`.
- **Условия возникновения:** Работа с меню очереди при смене трека; сворачивание плеера с открытой вкладки «Текст»/«Очередь».
- **Сценарий воспроизведения:**
  1. Открыть плеер → перейти во вкладку «Текст».
  2. Закрыть плеер и снова открыть его нажатием на мини-плеер.
  3. Открывается вкладка «Текст» вместо главного экрана плеера.
- **Последствия для пользователя:** Неожиданная стартовая вкладка плеера и редкие промахи команд перемещения/удаления в очереди.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlayerScreen.kt:104-118`, `LiquidMotion.kt:193-197`, `MusicApp.kt:170, 369`.
- **Рекомендуемый способ исправления:** Сбрасывать `playerTab = 0` в `onClose` (сохраняя `playerTab` при смене конфигурации через `rememberSaveable`); для меню очереди выполнять мутацию синхронно или по стабильному occurrence ID.
- **Риски исправления:** Низкие.
- **Необходимые регрессионные тесты:** Compose UI-тест: открыть вкладку «Текст» → закрыть плеер → открыть через мини-плеер → активна вкладка `0`.

##### UI-010
- **Уникальный ID:** `UI-010`
- **Название проблемы:** Потеря состояния открытых диалогов, меню и черновиков импорта при повороте экрана / смене конфигурации
- **Категория:** UI / Жизненный цикл, сохранение состояния (`SavedState`) *(см. также `FEAT-007`)*
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/PlaylistLinkControls.kt:230-232`; `WelcomeWizardScreen.kt:85-86`; `WindowDesign.kt:80-131`; `LiquidMotion.kt:190`; `DownloadsScreen.kt:32`; `LibraryScreen.kt:70`; `HomeScreen.kt:28`; `TrackRow.kt:95`; `LibraryOverview.kt:655`; `ui/state/WelcomeViewModel.kt:87-134`
- **Затронутые классы и функции:** `PlaylistLinkImport`, `WelcomeWizardScreen`, `NeDotifyDialog`, `DownloadCard`, `LibraryScreen`, `HomeScreen`, `TrackRowContent`, `BrandedPlaylistCard`, `WelcomeViewModel`
- **Подробное описание:** Диалоги, выпадающие меню и локальные поля ввода текста VK используют `remember` вместо `rememberSaveable` (`DownloadsScreen.kt:32`, `LibraryScreen.kt:70`, `HomeScreen.kt:28`, `TrackRow.kt:95`, `PlaylistLinkControls.kt:230-232`, `WelcomeWizardScreen.kt:85-86`, `WindowDesign.kt:86`). В `LibraryOverview.kt:655` используется `remember(playlist.id) { mutableStateOf(false) }` — состояние сохраняется при перестройке списка, но также сбрасывается при пересоздании Activity. В `WelcomeViewModel` поля `vkTitle`/`fileName` хранятся в памяти VM (переживают поворот экрана, но теряются при смерти процесса — см. `FEAT-007`). В `NeDotifyDialog` `exitAction` в `remember` теряется при повороте во время 200 мс анимации закрытия.
- **Первопричина:** Использование `remember` вместо `rememberSaveable` для модальных флагов и пользовательского текста, а также хранение отложенного `exitAction` в локальном состоянии диалога.
- **Условия возникновения:** Поворот экрана или пересоздание Activity при открытом диалоге, меню или вводе текста треков VK.
- **Сценарий воспроизведения:**
  1. Открыть Импорт плейлистов → VK → вставить список треков.
  2. Повернуть экран.
  3. Поле ввода закрывается и набранный текст пропадает.
- **Последствия для пользователя:** Потеря набранного текста импорта, исчезновение открытых меню/диалогов, редкая потеря подтверждённого действия при повороте во время анимации закрытия.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaylistLinkControls.kt:230-232`, `WelcomeWizardScreen.kt:85-86`, `DownloadsScreen.kt:32`, `LibraryOverview.kt:655`.
- **Рекомендуемый способ исправления:** Перевести флаги диалогов/меню и текстовые черновики на `rememberSaveable` (с ключом элемента где необходимо), поля `WelcomeViewModel` вынести в `SavedStateHandle` (`FEAT-007`), а подтверждающие действия в `NeDotifyDialog` выполнять без риска отмены при `onDispose`.
- **Риски исправления:** При `rememberSaveable` для строк списка задавать ключ по стабильному ID; учитывать лимит размера `Bundle` для длинного `vkText`.
- **Необходимые регрессионные тесты:** `StateRestorationTester` для `PlaylistLinkImport`, `DownloadCard` и `LibraryScreen`.

##### UI-012
- **Уникальный ID:** `UI-012`
- **Название проблемы:** Кнопка «В избранное» отключена/скрыта в мини-плеере и полноэкранном плеере для треков вне `library.trackIndex`
- **Категория:** UI / Плеер, синхронизация UI и библиотеки
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:406-425`; `PlayerScreen.kt:41, 49`; `MiniPlayer.kt:129-135`; `data/Models.kt:130-133`
- **Затронутые классы и функции:** `MiniPlayerHost`, `PlayerScreen`, `MiniPlayerLayout`, `PlayerDetails`
- **Подробное описание:** `MiniPlayerHost` (`MusicApp.kt:417-422`) и `PlayerScreen` (`PlayerScreen.kt:41, 49`) ищут текущий трек в `library.trackIndex[now.id]`. Для треков, воспроизводимых до сохранения в Room или отсутствующих в `tracks`, `onLike` становится `null`, блокируя сердце в мини-плеере и полностью скрывая его в полноэкранном плеере, хотя `LibraryDao.favorite(track)` умеет восстанавливать/создавать запись через `ensureTracks`.
- **Первопричина:** Жёсткая зависимость `onLike` от `library.trackIndex[now.id]` без фолбэка через репозиторий/очередь.
- **Условия возникновения:** Воспроизведение неподтверждённого трека из поиска или трека, отсутствующего в таблице `tracks`.
- **Сценарий воспроизведения:** Запустить неподтверждённый трек из поиска — кнопка «В избранное» в мини-плеере неактивна, в полноэкранном плеере отсутствует.
- **Последствия для пользователя:** Невозможно добавить играющую композицию в «Любимое» из плеера.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlayerScreen.kt:41, 49` и `MusicApp.kt:417-422` (`current?.let { ... }`).
- **Рекомендуемый способ исправления:** Передавать `toggleFavoriteByPlaybackState(now)` с резолвом `Track` из репозитория или кэша очереди при валидном `now.id`.
- **Риски исправления:** Не сохранять в библиотеку пустые/служебные записи без валидного `source`/`id`.
- **Необходимые регрессионные тесты:** Тест `PlayerScreen` / `MiniPlayerHost` при `now.id` вне `trackIndex`.

##### UI-013
- **Уникальный ID:** `UI-013`
- **Название проблемы:** Вкладка «Альбомы» на экране исполнителя теряет загруженные релизы при переключении на «Треки»
- **Категория:** UI / Каталог, потеря состояния, лишние сетевые запросы
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/CatalogScreens.kt:96, 127-135`
- **Затронутые классы и функции:** `ArtistScreen`, `rememberCatalogLoad`
- **Подробное описание:** В `ArtistScreen` вызов `if (showAlbums && page != null) rememberCatalogLoad(key) { model.artistReleases(key) }` помещён внутрь условной ветки. При переключении обратно на «Треки» (`showAlbums = false`) `rememberCatalogLoad` удаляется из композиции и сбрасывает загруженный список альбомов.
- **Первопричина:** Условное размещение `rememberCatalogLoad` под `if (showAlbums)`.
- **Условия возникновения:** Переход на экране исполнителя: «Альбомы» → «Треки» → «Альбомы».
- **Сценарий воспроизведения:** Открыть артиста → выбрать «Альбомы» (дождаться загрузки) → выбрать «Треки» → снова «Альбомы» — список грузится с нуля по сети.
- **Последствия для пользователя:** Лишнее ожидание, потеря позиции прокрутки и повторный сетевой трафик.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogScreens.kt:96`: `val releases = if (showAlbums && page != null) rememberCatalogLoad(key) { model.artistReleases(key) } else null`.
- **Рекомендуемый способ исправления:** Хранить `albumsRequested` в `rememberSaveable(key)` и вызывать `rememberCatalogLoad` при `(showAlbums || albumsRequested) && page != null` (или кэшировать в `SearchViewModel`).
- **Риски исправления:** Отсутствуют.
- **Необходимые регрессионные тесты:** Compose-тест `ArtistScreen`: переключение Треки → Альбомы → Треки → Альбомы вызывает `artistReleases` 1 раз.

##### UI-014
- **Уникальный ID:** `UI-014`
- **Название проблемы:** Устаревшая ошибка сервиса сохраняется в диалоге настройки другого сервиса (`ConnectionsControls`)
- **Категория:** UI / Настройки, диалоговые окна, состояния ошибок
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/ConnectionsControls.kt:73, 91, 99, 102-130`
- **Затронутые классы и функции:** `ConnectionsControls`
- **Подробное описание:** Диалоги настройки Spotify и Яндекс Музыки рендерят общее поле `status.error` из `ConnectionsViewModel`. При закрытии диалога Яндекса с ошибкой и открытии диалога Spotify ошибка Яндекса сразу отображается в диалоге Spotify.
- **Первопричина:** Отсутствие привязки `status.error` к провайдеру или сброса при открытии/закрытии редактора.
- **Условия возникновения:** Неудачная попытка входа/сохранения для одного сервиса с последующим открытием диалога другого сервиса.
- **Сценарий воспроизведения:** Ввести неверный токен Яндекса → увидеть ошибку → нажать «Отмена» → открыть «Client ID» у Spotify → видна старая ошибка Яндекса.
- **Последствия для пользователя:** Вводящие в заблуждение сообщения об ошибке в диалоге другого провайдера.
- **Подтверждение проблемы кодом или результатами тестирования:** `ConnectionsControls.kt:99, 120` (`LiquidReveal(status.error != null)` без фильтра по провайдеру).
- **Рекомендуемый способ исправления:** Хранить `errorProvider` в состоянии или очищать ошибку при открытии/закрытии диалога.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Compose-тест `ConnectionsControls`: ошибка одного диалога не отображается при открытии второго.

##### UI-015
- **Уникальный ID:** `UI-015`
- **Название проблемы:** Дефицит ширины метаданных в `MiniPlayer` на узких экранах (320dp) и в `TrackRowContent` (`playlistLayout`)
- **Категория:** UI / Адаптивность, обрезание текста
- **Приоритет:** `P3` *(скорректировано с `P2`: проявляется на экстремально узких экранах ~280–320dp и в узком split-screen)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MiniPlayer.kt:101-138`; `LiquidAppChrome.kt:218, 221`; `TrackRow.kt:116-163`; `LiquidMotion.kt:351`
- **Затронутые классы и функции:** `MiniPlayerLayout`, `LiquidAppChrome`, `TrackRowContent`
- **Подробное описание:** На экране шириной 320dp (296dp внутри отступов `LiquidAppChrome`) фиксированные элементы мини-плеера (`10 + 44 + 10 + 4 + 48 + 48 + 48 + 4 = 216dp`) оставляют под текст трека и артиста всего 80dp (40dp на складном 280dp экране), обрезая заголовки после нескольких букв. Аналогично в `TrackRowContent` при `playlistLayout = true` под заголовок остаётся ~112dp.
- **Первопричина:** Отсутствие адаптивного скрытия дублирующейся кнопки `FavoriteButton` (действие уже есть в `MiniTrackMenu`) на узких ширинах.
- **Условия возникновения:** Устройства или окна шириной `<= 340dp`, либо узкий режим split-screen.
- **Сценарий воспроизведения:** Открыть приложение на эмуляторе 320dp, запустить трек — в мини-плеере видны только первые 3–6 символов названия.
- **Последствия для пользователя:** Плохая читаемость названия и исполнителя на компактных экранах.
- **Подтверждение проблемы кодом или результатами тестирования:** `MiniPlayer.kt:101-138` без `BoxWithConstraints`.
- **Рекомендуемый способ исправления:** Использовать `BoxWithConstraints` в `MiniPlayerLayout`: при `maxWidth < 340.dp` скрывать `FavoriteButton` (остаётся в `MiniTrackMenu`).
- **Риски исправления:** Проверить `LiquidMiniPlayerNativeTest.largeFontAndLongMetadataKeepTheTransportReachable`.
- **Необходимые регрессионные тесты:** UI-тест `MiniPlayerBar` на `requiredWidth(296.dp)` с проверкой ширины области текста >= 120dp.

##### UI-016
- **Уникальный ID:** `UI-016`
- **Название проблемы:** Нажатие на текущую вкладку «Главная»/«Библиотека» в нижней навигации не закрывает открытый микс или умный плейлист
- **Категория:** UI / Навигация, согласованность вкладок *(см. также `SRCH-001`, `SRCH-010`)*
- **Приоритет:** `P3` *(скорректировано с `P2`: мелкое UX-неудобство, системная кнопка Back работает)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:114-117, 234, 262`; `LibraryScreen.kt:107-134`; `AppNavigation.kt:56-60`
- **Затронутые классы и функции:** `MusicApp`, `AppNavigationState.selectChromeTab`, `HomeScreen`, `LibraryScreen`
- **Подробное описание:** Флаги открытого микса (`openedMixId`) и умного плейлиста (`selectedSmartId`) хранятся вне `AppNavigationState`. Повторный тап по активной вкладке «Главная» или «Библиотека» вызывает `selectChromeTab(it)`, не меняя `AppNavigationState` и не сбрасывая эти локальные состояния.
- **Первопричина:** Вложенные экраны микса и умного плейлиста не включены в стек `AppNavigationState` и не сбрасываются при повторном тапе по вкладке.
- **Условия возникновения:** Открыт дейли-микс на Главной или умный плейлист в Библиотеке; пользователь нажимает на активную вкладку в нижней панели.
- **Сценарий воспроизведения:** Открыть дейли-микс на Главной → нажать иконку «Главная» в нижней навигации → экран остаётся внутри микса.
- **Последствия для пользователя:** Нарушается ожидаемый паттерн возврата к корню вкладки по тапу в нижней навигации.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicApp.kt:234`: `onTab = { navigate(navigation.selectChromeTab(it)) }` не сбрасывает `openedMixId` и `selectedSmartId`.
- **Рекомендуемый способ исправления:** При повторном нажатии на активную вкладку сбрасывать `openedMixId = null` (для `HOME`) и `library.discovery.closeSmart()` (для `LIBRARY`), либо перенести их в `AppDestination`.
- **Риски исправления:** Низкие; сбрасывать только при тапе по текущей вкладке, чтобы не сбивать состояние при переключении между вкладками.
- **Необходимые регрессионные тесты:** Тест навигации на повторный клик по активной вкладке с открытым миксом/умным плейлистом.

##### UI-017
- **Уникальный ID:** `UI-017`
- **Название проблемы:** Некорректное направление заполнения `BrandedSlider` в RTL-локали (`android:supportsRtl="true"`)
- **Категория:** UI / Адаптивность, RTL, кастомные контролы
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/style/controls/BrandedSlider.kt:124-171`; `AndroidManifest.xml:18`
- **Затронутые классы и функции:** `BrandedSlider`
- **Подробное описание:** В манифесте включён `supportsRtl="true"`. В `BrandedSlider` ползунок выровнен `Alignment.CenterStart` + `Modifier.offset` (зеркалится в RTL), но `Canvas` рисует заполнение слева направо (`Offset(x0, top)`), а `detectTapGestures`/`draggable` считают `pos.x` и `delta` строго как LTR.
- **Первопричина:** Отсутствие проверки `LocalLayoutDirection.current == LayoutDirection.Rtl` в отрисовке `Canvas` и обработке жестов.
- **Условия возникновения:** Устройство с RTL-языком (арабский, иврит и т.д.), открытие настроек аудио (`BrandedSlider`).
- **Сценарий воспроизведения:** Включить RTL в настройках разработчика → открыть настройки «Воспроизведение» → сдвинуть слайдер кроссфейда — ползунок и полоса заполнения расходятся в противоположные стороны.
- **Последствия для пользователя:** Визуально и интерактивно сломанный слайдер в RTL-локали.
- **Подтверждение проблемы кодом или результатами тестирования:** `BrandedSlider.kt:154` vs `165-167`.
- **Рекомендуемый способ исправления:** Инвертировать `Canvas`, `pos.x` и `delta` при `LayoutDirection.Rtl` либо явно фиксировать `LayoutDirection.Ltr` для аудио-шкал.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Compose-тест `BrandedSlider` с `LocalLayoutDirection provides LayoutDirection.Rtl`.

##### UI-018
- **Уникальный ID:** `UI-018`
- **Название проблемы:** Вспышка дефолтной темы при холодном запуске и мелкие дефекты UI в `DownloadsScreen` и `CatalogScreens`
- **Категория:** UI / Визуальные скачки, диалоги, доступность (`touchTarget`)
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/MainActivity.kt:135-141, 291`; `DownloadsScreen.kt:64, 102-115`; `CatalogScreens.kt:222-224`
- **Затронутые классы и функции:** `MainActivity`, `DownloadCard`, `AlbumHeader`
- **Подробное описание:**
  1. До перехода `ready == true` `MainActivity.kt:135` использует `Appearance()` по умолчанию, вызывая кратковременную вспышку тёмной/дефолтной темы при несовпадении с настройкой пользователя.
  2. `DownloadsScreen.kt:64` проверяет `item.retryNotBefore > System.currentTimeMillis()` без таймера обновления по истечении задержки.
  3. `DownloadsScreen.kt:102-115` передаёт `confirmButton = {}` в диалог удаления, оставляя пустую панель кнопок.
  4. `CatalogScreens.kt:222-224` задаёт кликабельному имени артиста `padding(vertical = 5.dp)` (~34dp < 48dp).
- **Первопричина:** Отсутствие кэшированной темы до bootstrap, отсутствие тика истечения `retryNotBefore`, неверная разметка диалога и малый отступ touch-target.
- **Условия возникновения:** Холодный запуск при светлой теме; ожидание rate-limit в загрузках; тап по артисту в заголовке альбома.
- **Сценарий воспроизведения:** Запустить приложение со светлой темой при тёмной теме ОС — видна вспышка тёмного загрузочного экрана.
- **Последствия для пользователя:** Визуальное мигание при старте, устаревшая надпись ожидания в загрузках, мелкая зона нажатия.
- **Подтверждение проблемы кодом или результатами тестирования:** Указанные строки в `MainActivity.kt`, `DownloadsScreen.kt`, `CatalogScreens.kt`.
- **Рекомендуемый способ исправления:** Подписываться на актуальные настройки темы без блокировки `awaitUiBootstrap()`, перенести кнопки диалога `DownloadCard` в `confirmButton`/`dismissButton`, добавить `heightIn(min = 48.dp)` в `AlbumHeader` и обновление по таймеру `retryNotBefore`.
- **Риски исправления:** Низкие (не блокировать `awaitUiBootstrap()` в `MainActivity.kt:135`).
- **Необходимые регрессионные тесты:** UI-тест на `touchTarget >= 48.dp` в `AlbumHeader` и структура кнопок диалога `DownloadCard`.

##### UI-019
- **Уникальный ID:** `UI-019`
- **Название проблемы:** Неработающий слой `LocalBackdrop` для `.glass(frosted = true)` и лишние `pointerInput` на каждой `AnimatedIcon`
- **Категория:** UI / Архитектура визуальных эффектов, избыточные обработчики
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:158, 184, 204`; `LiquidAppChrome.kt:238-246`; `WelcomeWizardScreen.kt:57-61`; `Design.kt:155-168`; `AnimatedIcon.kt:78-88`
- **Затронутые классы и функции:** `MusicApp`, `LiquidAppChrome`, `WelcomeWizardScreen`, `Modifier.glass`, `AnimatedIcon`
- **Подробное описание:**
  1. `MusicApp.kt:204` вешает `.hazeSource(haze)` (`LocalBackdrop`) на пустой фоновый `Box` под непрозрачным `LiquidAppChrome` со своим `hazeState` (`LocalChromeBackdrop`), поэтому любой `.glass(frosted = true)` размывал бы пустой цвет, а не контент.
  2. `AnimatedIcon.kt:78-83` вешает `pointerInput(Unit)` на каждую иконку (включая пассивные плейсхолдеры `Cover` в `LazyColumn`), запуская анимацию при случайном касании во время скролла.
- **Первопричина:** Разделение `LocalBackdrop` и `LocalChromeBackdrop` и неразличение интерактивных/пассивных `AnimatedIcon`.
- **Условия возникновения:** Любая прокрутка списков с иконками или использование `BrandedSurfaceLevel.Glass`.
- **Сценарий воспроизведения:** Прокрутить список библиотеки, касаясь области обложки/иконки — запускаются паразитные анимации `AnimatedIcon`.
- **Последствия для пользователя:** Паразитные анимации и лишние корутины `pointerInput` при скролле, нерабочий `LocalBackdrop`.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicApp.kt:204` vs `LiquidAppChrome.kt:240`; `AnimatedIcon.kt:78-82`.
- **Рекомендуемый способ исправления:** Сделать `AnimatedIcon` пассивной без явного `animateOnPress = true` и удалить мёртвый `LocalBackdrop` (либо подключить к реальному контентному слою).
- **Риски исправления:** Сохранить анимацию нажатия на интерактивных кнопках навигации и плеера.
- **Необходимые регрессионные тесты:** UI-тест на отсутствие триггера анимации `AnimatedIcon` при вертикальном скролле `LazyColumn`.

##### UI-020
- **Уникальный ID:** `UI-020`
- **Название проблемы:** Отсутствие `AppPage.PROFILE_HOME` в `canGoBack` скрывает кнопку «Назад» в шапке профиля при переходе из других вкладок *(скорректированный заголовок)*
- **Категория:** UI / Навигация, кнопка «Назад»
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:228-234`; `AppNavigation.kt:51, 62-63`
- **Затронутые классы и функции:** `MusicApp`, `LiquidAppChrome`, `AppNavigationState`
- **Подробное описание:** *(Уточнено при верификации 9A: дублирующегося `BackHandler` и проблем с `COLLECTION` в этом узле нет.)* В `MusicApp.kt:232-233` условие `canGoBack` для стрелки «Назад» в шапке `LiquidAppChrome` проверяет `librarySection || destination.page in setOf(ARTIST, ALBUM, SEARCH_RESULTS, PROFILE_SECTION, PROFILE_STATS, PROFILE_LICENSES)`, но не включает `AppPage.PROFILE_HOME`. Хотя при переходе в Профиль поверх стека другой вкладки системный жест Back корректно возвращает назад, стрелка «Назад» в шапке Профиля отсутствует.
- **Первопричина:** Пропуск `AppPage.PROFILE_HOME` в условии `canGoBack` при наличии стека > 1 на текущей вкладке.
- **Условия возникновения:** Открытие Профиля поверх стека Главной, Поиска или Библиотеки.
- **Сценарий воспроизведения:** Перейти в Поиск → открыть альбом → нажать «Профиль» в нижней панели — в шапке «Профиль» нет стрелки «Назад», хотя системный Back возвращает на экран альбома.
- **Последствия для пользователя:** Неочевидный возврат назад с экрана Профиля без использования системного жеста или нижней панели.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicApp.kt:232-233` (`canGoBack` без `PROFILE_HOME`).
- **Рекомендуемый способ исправления:** Показывать стрелку «Назад» для `AppPage.PROFILE_HOME`, если размер стека текущей вкладки `> 1`.
- **Риски исправления:** Проверить `AuditUiRegressionTest.kt:61-70` (проверяет отсутствие лишней кнопки профиля, но не стрелку Назад) и скриншотные тесты профиля.
- **Необходимые регрессионные тесты:** UI-тест возврата из `PROFILE_HOME` по кнопке «Назад» в шапке при наличии предыдущего экрана в стеке.

#### Вероятные дефекты (`UI`: 1)

##### UI-021
- **Уникальный ID:** `UI-021`
- **Название проблемы:** Риск краша `LazyColumn` (`IllegalArgumentException: Key "..." was already used`) при дублирующихся `track.id` в списках каталога и миксов
- **Категория:** UI / Стабильность, `LazyColumn` / `LazyRow`
- **Приоритет:** `P2`
- **Статус подтверждения:** Вероятный дефект *(понижено при верификации 9A: 4 из 5 изначально указанных мест уже защищены, но уязвимость сохраняется на 3 незащищённых списках)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/CatalogScreens.kt:257`; `DiscoveryControls.kt:51`; `LiquidScreens.kt:198` *(защищённые места: `BrandedHomeContent.kt:134`/`LiquidScreens.kt:141` — `recent` с SQL `GROUP BY t.id`; `BrandedPlaylistPage.kt:167` — составной PK; `LiquidScreens.kt:444` — `usedIds` в `RiffDiscovery.kt:602`)*
- **Затронутые классы и функции:** `catalogTrackRows`, `RecommendationSection`, `LiquidPlaylistContent`
- **Подробное описание:** В `CatalogScreens.kt:257` (`key = { _, track -> "track:${track.id}" }`), `DiscoveryControls.kt:51` и `LiquidScreens.kt:198` `LazyColumn` использует `track.id` как ключ без индекса вхождения и без дедупликации. В частности, `YouTubeCatalog.albumTracks` (`140-141`) не делает `distinctBy { it.id }`. Если внешний API вернёт дважды один и тот же `track.id` в альбоме/рекомендациях, `LazyColumn` упадёт с `IllegalArgumentException`.
- **Первопричина:** Отсутствие ключа вхождения (`"${track.id}:$occurrence"`) или `.distinctBy { it.id }` на входе `LazyColumn` для внешних списков.
- **Условия возникновения:** Внешний провайдер (YouTube Music / SoundCloud / рекомендации) возвращает повторяющийся `track.id` внутри одного списка.
- **Сценарий воспроизведения:** Открыть альбом YouTube/SoundCloud с двумя записями одинакового `track.id` → падение при композиции `LazyColumn`.
- **Последствия для пользователя:** Аварийное закрытие приложения при просмотре такого альбома или подборки.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogScreens.kt:257` (`itemsIndexed(visible, key = { _, track -> "track:${track.id}" })`), `DiscoveryControls.kt:51`, `LiquidScreens.kt:198`.
- **Рекомендуемый способ исправления:** Использовать уникальный ключ вхождения `"${track.id}:$occurrence"` (как в `queueItemKeys`) во всех списках каталога/рекомендаций.
- **Риски исправления:** Ключ вхождения сохраняет плавные анимации и полностью исключает падение.
- **Необходимые регрессионные тесты:** Compose-тест `AlbumScreen`/`ArtistScreen` и `RecommendationSection` со списком, содержащим дубликат `track.id`.

#### Предложения по улучшению (`UI`: 3)

##### UI-022
- **Уникальный ID:** `UI-022`
- **Название проблемы:** Индексация массивов `frequenciesHz` и `equalizerFrequencyLabels` в `EqualizerBands` / `AudioSettingsControls` без защиты от расхождения длины
- **Категория:** UI / Защитное программирование, настройки аудио
- **Приоритет:** `P4` *(реклассифицировано с `P3`: единственный продакшн-вызов защищён `settings.normalized()`)*
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/EqualizerBands.kt:64-97`; `AudioSettingsControls.kt:51, 120-134`; `data/AudioSettings.kt:18-19`
- **Затронутые классы и функции:** `EqualizerBands`, `AudioControls`
- **Подробное описание:** `EqualizerBands` (`EqualizerBands.kt:84`) и `AudioSettingsControls.kt:126, 132` индексируют статические списки из 5 элементов напрямую по индексу `gains`. В текущем продакшене `EqualizerBands` имеет модификатор `internal` и вызывается только из `AudioSettingsControls.kt:120` после `val value = settings.normalized()`, гарантирующего `List(5)`, поэтому runtime-краш невозможен; однако защитная индексация улучшит безопасность при будущем расширении числа полос или вызовах из тестов.
- **Первопричина:** Прямая индексация `AudioSettings.frequenciesHz[index]` вместо `take(...)` / `getOrNull(index)`.
- **Условия возникновения:** Прямой вызов из тестов с нестандартной длиной списка или изменение константного количества полос в будущем.
- **Сценарий воспроизведения:** Статический вызов `EqualizerBands(List(6) { 0f }, ...)` в тесте приведёт к `IndexOutOfBoundsException`.
- **Последствия для пользователя:** В текущей конфигурации отсутствуют; защита на будущее.
- **Подтверждение проблемы кодом или результатами тестирования:** `EqualizerBands.kt:81-84` и `AudioSettingsControls.kt:51, 120`.
- **Рекомендуемый способ исправления:** Использовать `gains.take(AudioSettings.frequenciesHz.size)` и `getOrNull`.
- **Риски исправления:** Отсутствуют.
- **Необходимые регрессионные тесты:** Unit/Compose-тест `EqualizerBands` на список нестандартной длины.

##### UI-023
- **Уникальный ID:** `UI-023`
- **Название проблемы:** Избыточная вложенность `LazyRow(userScrollEnabled = false)` для 1–2 карточек и синхронный `artworkModel` в `BrandedProfileScreen` *(см. также `PERF-004`, `PERF-013`)*
- **Категория:** UI / Производительность и архитектура Compose
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/BrandedHomeContent.kt:89-101`; `SearchContent.kt:283`; `BrandedProfileScreen.kt:85` *(пункты по `WelcomeArtists` и `LyricsView` отнесены к `PERF-013` и `PERF-004`)*
- **Затронутые классы и функции:** `BrandedHomeContent`, `searchLanding`, `BrandedProfileScreen`
- **Подробное описание:** `BrandedHomeContent.kt:90` и `SearchContent.kt:283` используют `LazyRow(..., userScrollEnabled = false)` для рендера ровно 1–2 карточек в строке внутри `LazyColumn`, создавая лишние `LazyListState` и subcomposition-объекты вместо простого `Row`. Дополнительно `BrandedProfileScreen.kt:85` вызывает `artworkModel(avatar, false)` синхронно в теле композиции вместо `rememberArtworkModel` (пересечение с `PERF-009`).
- **Первопричина:** Применение ленивого контейнера для фиксированного малого числа элементов в строке и прямой вызов `artworkModel`.
- **Условия возникновения:** Отображение главной страницы, стартовой страницы поиска и экрана профиля.
- **Сценарий воспроизведения:** Статический анализ композиции `BrandedHomeContent`, `SearchContent`, `BrandedProfileScreen`.
- **Последствия для пользователя:** Минимальные накладные расходы памяти/композиции и избыточный вызов `canonicalFile` на композицию профиля.
- **Подтверждение проблемы кодом или результатами тестирования:** `BrandedHomeContent.kt:90`, `SearchContent.kt:283`, `BrandedProfileScreen.kt:85`.
- **Рекомендуемый способ исправления:** Заменить `LazyRow(userScrollEnabled = false)` на `Row` с `Modifier.weight(1f)` и использовать `rememberArtworkModel` в `BrandedProfileScreen`.
- **Риски исправления:** Низкие; сверить отступы и поведение скриншотных тестов `BrandedHomeNativeTest`.
- **Необходимые регрессионные тесты:** `BrandedHomeNativeTest`, `ProfilePlayerComponentsTest`.

##### UI-024
- **Уникальный ID:** `UI-024`
- **Название проблемы:** Пробелы в покрытии UI-тестами (`test/ui/` и `androidTest/ui/`)
- **Категория:** UI / Тестовое покрытие
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/test/java/ru/nedotify/app/ui/` (15 файлов); `NeDotify_Android/app/src/androidTest/java/ru/nedotify/app/ui/` (20 файлов)
- **Затронутые классы и функции:** `MusicApp`, `WelcomeWizardScreen`, `ArtistScreen`, `AlbumScreen`, `CatalogBrowser`, `PlaylistLinkImport`, `ListeningStatsScreen`, `BrandedProfileScreen`, `ProfileSettingsScreen`, `ProfileAboutContent`, `ConnectionsControls`, `DownloadCard`
- **Подробное описание:** Ряд ключевых интерактивных экранов (`WelcomeWizardScreen`, `CatalogBrowser`, `PlaylistLinkImport`, `ArtistScreen`/`AlbumScreen`, `ListeningStatsScreen`, `BrandedProfileScreen`, `ProfileSettingsScreen`, `ProfileAboutScreen`) не покрыт Compose UI-тестами и проверками `StateRestorationTester` / RTL. Именно на этих экранах и стыках сосредоточена основная доля обнаруженных UI-дефектов (`UI-002`..`UI-018`).
- **Первопричина:** Отсутствие интеграционных UI-тестов для вторичных и многошаговых экранов.
- **Условия возникновения:** Постоянно в тестовом наборе.
- **Сценарий воспроизведения:** Инвентаризация тестовых наборов `test/ui/` и `androidTest/ui/`.
- **Последствия для пользователя:** Косвенные — повышенный риск пропуска UI-регрессий перед релизом.
- **Подтверждение проблемы кодом или результатами тестирования:** Инвентаризация всех 35 UI тест-файлов.
- **Рекомендуемый способ исправления:** Последовательно добавить Compose UI-тесты на критические сценарии (поворот экрана, внешние ссылки, вкладки исполнителя, RTL).
- **Риски исправления:** Увеличение времени прогона `androidTest`.
- **Необходимые регрессионные тесты:** Новые тестовые классы в `androidTest/ui/`.

### 6.2. Backend, архитектура и конкурентность (`ARCH-001`..`ARCH-017` — 17 проблем)

#### Подтверждённые баги (`ARCH`: 15)

##### ARCH-001
- **Уникальный ID:** `ARCH-001` *(объединено с `UI-011`)*
- **Название проблемы:** Потеря одноразовых UI-событий и сообщений об ошибках в `UiEvents.message`, `Downloads.errors` и `UiEvents.openYouTubeOriginal`
- **Категория:** Backend / Распространение состояния / Конкурентность / Жизненный цикл
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/UiEvents.kt:8-26`; `downloads/Downloads.kt:49, 55-58, 75-79`; `ui/state/DownloadsViewModel.kt:33`; `ui/MusicApp.kt:106-111`; `MainActivity.kt:76, 106-118, 133, 149, 172, 178, 190, 200, 220, 225, 230, 234, 252, 254, 262, 266, 275, 281, 287`; `player/PlaybackService.kt:458-463`
- **Затронутые классы и функции:** `UiEvents`, `UiEvents.postMessage`, `UiEvents.acknowledgeMessage`, `UiEvents.openYouTubeOriginal`, `Downloads`, `Downloads.guard`, `Downloads.errors`, `DownloadsViewModel`, `MusicApp`, `MainActivity`
- **Подробное описание:**
  1. `UiEvents.message` объявлен как `MutableStateFlow<String?>(null)`. `StateFlow` конфлейтит (перезаписывает непрочитанное значение) и подавляет повторные равные строки. При быстрой серии ошибок из разных корутин первое сообщение теряется; кроме того, `MainActivity` в 15 местах напрямую присваивает `events.message.value = ...` в обход `postMessage()`, а при `ready == false` (`WelcomeWizardScreen`) `MusicApp` ещё не смонтирован и коллектор `MusicApp.kt:106-111` отсутствует.
  2. `Downloads.errors` (`Downloads.kt:49`) — `MutableSharedFlow<String>(extraBufferCapacity = 1)` с `replay = 0`. Инициализация `Downloads` при старте (`NeDotifyApp.bootstrap`) сразу запускает `guard { reconcile() }` и `guard { removeOrphanPackages() }`, тогда как `DownloadsViewModel` создаётся лениво через `by viewModels()` только после композиции `MusicApp`. Любая ошибка старта теряется при нуле подписчиков.
  3. `UiEvents.openYouTubeOriginal` (`UiEvents.kt:23`) — `MutableSharedFlow<String>(extraBufferCapacity = 1)` без `replay`, но `MainActivity.kt:106-118` собирает его внутри `repeatOnLifecycle(Lifecycle.State.RESUMED)`. При ошибке `YouTubeGuestAudioUnavailable` в фоне (уведомление/Bluetooth) событие теряется.
- **Первопричина:** Выбор конфлейтящего `StateFlow` и `SharedFlow(replay = 0)` вместо буферизованного `Channel` для одноразовых событий и прямая запись в `events.message.value` в 15 точках `MainActivity.kt`.
- **Условия возникновения:** Параллельные или повторяющиеся ошибки, сбой `Downloads.reconcile()` при холодном старте, ошибка воспроизведения YouTube в фоне.
- **Сценарий воспроизведения:**
  1. Запустить YouTube-трек, требующий входа, свернуть приложение или нажать Play с гарнитуры.
  2. `PlaybackService.onPlayerError` вызывает `openYouTubeOriginal.tryEmit(url)` при не-`RESUMED` `MainActivity` — переход на YouTube бесследно теряется.
  3. Аналогично два быстрых `events.message.value = ...` в `MainActivity.kt` затирают первое сообщение до срабатывания `MusicApp.kt:106-111`.
- **Последствия для пользователя:** Пропущенные уведомления об ошибках скачивания/импорта/запуска и неработающее перенаправление на YouTube из фона.
- **Подтверждение проблемы кодом или результатами тестирования:** `UiEvents.kt:16, 23`, `Downloads.kt:49`, `MainActivity.kt:107-108` и 15 прямых записей `events.message.value = ...` в `MainActivity.kt`; `MusicApp.kt:106-111`.
- **Рекомендуемый способ исправления:** Перевести `UiEvents.message`, `UiEvents.openYouTubeOriginal` и `Downloads.errors` на `BufferedUiRequest<String>` (`Channel(Channel.BUFFERED)`) с единым последовательным коллектором сообщений и заменой всех прямых присваиваний в `MainActivity.kt` на `events.postMessage(...)`.
- **Риски исправления:** Обеспечить строго один активный коллектор `Channel` на уровне `MainActivity` / `MusicApp` и адаптировать тесты `UiEventsTest`/`PlaybackConnection`.
- **Необходимые регрессионные тесты:** Юнит-тесты `UiEventsTest` и `Downloads`: два быстрых/одинаковых `postMessage`, доставка `openYouTubeOriginal` после выхода из `STOPPED` в `RESUMED`, доставка ошибки `Downloads.reconcile()` до подписки `DownloadsViewModel`.

##### ARCH-002
- **Уникальный ID:** `ARCH-002`
- **Название проблемы:** `PlaylistLinkImportWorker` удаляет staged-файл `setup-playlist-<id>.json` и возвращает `Result.success()` при блокировке или отказе `CatalogImportController.startLink`, а также работает без `setForeground()` при 45-минутном бюджете
- **Категория:** Backend / Фоновая работа (`WorkManager`) / Потеря состояния импорта *(пересечение с `FEAT-005`: воркер закреплён за `ARCH-002`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/BackgroundSetupWorkers.kt:119-161`; `CatalogImportController.kt:96-104, 126-168, 229`
- **Затронутые классы и функции:** `PlaylistLinkImportWorker.doWork`, `CatalogImportController.startLink`, `CatalogImportController.enqueue`
- **Подробное описание:** `PlaylistLinkImportWorker.doWork()` запускает `val job = controller.startLink(request)`, ждёт `job.join()`, возвращает `Result.success()` для любого не-null `job` и в `finally` вызывает `clearStagedPlaylist(staged)`. Однако `CatalogImportController.enqueue` перехватывает исключения `select()` (например, конфликт с приостановленным `catalog-import-v1.json`), `blockedReason` (офлайн, 401/429) и `TimeoutCancellationException` внутри корутины, завершая `job` нормально. В результате воркер считает импорт успешным и безвозвратно удаляет `setup-playlist-$id.json`. Дополнительно воркер не вызывает `setForeground()`, из-за чего на Android 12+ прерывается по 10-минутному лимиту `JobScheduler` при 45-минутном бюджете контроллера.
- **Первопричина:** Отсутствие передачи статуса/исхода выполнения от `CatalogImportController.enqueue` к `PlaylistLinkImportWorker` и отсутствие `setForeground()`.
- **Условия возникновения:** Запуск импорта плейлиста по ссылке при наличии приостановленного импорта, офлайн-режима/ошибки провайдера или при длительности импорта > 10 минут.
- **Сценарий воспроизведения:**
  1. Начать импорт каталога и поставить на паузу (`catalog-import-v1.json` сохранён).
  2. Отправить ссылку импорта через `ConnectionsViewModel.submitPlaylistLink()`.
  3. `PlaylistLinkImportWorker` получает нормальный `job.join()`, возвращает `Result.success()` и удаляет `setup-playlist-<id>.json`.
- **Последствия для пользователя:** Импорт плейлиста молча исчезает или прерывается каждые 10 минут без статуса foreground-задачи.
- **Подтверждение проблемы кодом или результатами тестирования:** `BackgroundSetupWorkers.kt:129-158` и `CatalogImportController.kt:96-104, 132-165`.
- **Рекомендуемый способ исправления:** Возвращать из `CatalogImportController` явный результат запуска/выполнения (не удалять `staged`, пока импорт не принят в `catalog-import-v1.json` или не завершён без ошибки; возвращать `Result.failure()`/`Result.retry()`), и перевести воркер в `setForeground()` с `FOREGROUND_SERVICE_TYPE_DATA_SYNC`.
- **Риски исправления:** Обрабатывать `ForegroundServiceStartNotAllowedException` при старте из фона (как в `TrackDownloadWorker`).
- **Необходимые регрессионные тесты:** Тест `PlaylistLinkImportWorker` при конфликте с активным `checkpoint`, при `offline == true` и при таймауте.

##### ARCH-003
- **Уникальный ID:** `ARCH-003`
- **Название проблемы:** `LibraryRepository.prepareVerifiedPlayback` теряет запись `ProviderMapping` в Room при попадании в кэш `StreamCache`
- **Категория:** Backend / Конкурентность / Кэширование / Потеря сопоставлений
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:54-82, 795-823`; `StreamCache.kt:44-67`
- **Затронутые классы и функции:** `LibraryRepository.prepareVerifiedPlayback`, `LibraryRepository.streams`, `LibraryRepository.rememberRecording`, `StreamCache.get`
- **Подробное описание:** При первом запуске каталожного трека (`spotify:...` / `deezer:...`) `prepareVerifiedPlayback` регистрирует `pending` и вызывает `resolve(requested)` → `streams.get(key)`, где `onVerifiedFallback` выставляет `pending?.fallback = candidate` только внутри лямбды загрузки при cache miss. Если первый вызов отменяется после записи результата в `StreamCache.values[key]`, но до сохранения `Track` и `ProviderMapping` в Room (`lines 816-817`), повторный вызов получает hit из `StreamCache`, не запускает лямбду загрузчика и сохраняет `Track` в Room без `ProviderMapping`.
- **Первопричина:** Передача `verifiedFallback` как побочного эффекта только при cache miss внутри `StreamCache` вместо хранения его рядом с кэшированным результатом.
- **Условия возникновения:** Отмена или повторный выбор каталожного трека между окончанием `StreamCache.loader` и транзакцией `libraryWrites.guarded`.
- **Сценарий воспроизведения:** Нажать Play на треке Spotify/Deezer вне библиотеки → мгновенно переключиться и снова нажать на тот же трек в момент коммита в Room → `provider_mappings` остаётся пустой.
- **Последствия для пользователя:** В следующих сессиях трек снова тратит до 15 секунд на поиск совпадений по провайдерам.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:56-68, 812-818` и `StreamCache.kt:46`.
- **Рекомендуемый способ исправления:** Хранить опциональный `verifiedFallback: Track?` вместе с кэшированным потоком в `StreamCache` и записывать `ProviderMapping` при любом cache hit, если `saved == null`.
- **Риски исправления:** Минимальные (проверять `DeletedTracks` внутри `libraryWrites.guarded`).
- **Необходимые регрессионные тесты:** Unit-тест `prepareVerifiedPlayback`: отмена первого вызова после `StreamCache.loader` и повторный вызов сохраняют `ProviderMapping`.

##### ARCH-004
- **Уникальный ID:** `ARCH-004`
- **Название проблемы:** Фоновая проверка доступности треков в `LibraryRepository.searchEverywhere` не прогревает `StreamCache`, вызывая дублирующиеся сетевые запросы при выборе трека
- **Категория:** Backend / Избыточные сетевые запросы / Кэширование
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:461-471, 662-663, 698-703`; `MusicSearch.kt:53-94`
- **Затронутые классы и функции:** `LibraryRepository.searchEverywhere`, `LibraryRepository.resolveRemote`, `LibraryRepository.streamKey`, `publishAvailableSearchHits`
- **Подробное описание:** В `searchEverywhere` фоновая проба `publishAvailableSearchHits` вызывает `resolveRemote(...)` напрямую в обход `streams.get(key)`, мгновенно выбрасывая полученный `ResolvedStream`. Кроме того, `streamKey(track, quality, null)` передаёт `scope = null` вместо `providers.yandexScope(allowGuest = true)`, не совпадая с ключом `resolve(track)`. При нажатии на трек все сетевые запросы выполняются повторно.
- **Первопричина:** Прямой вызов `resolveRemote` вместо прогрева `StreamCache` и передача `scope = null` в `streamKey`.
- **Условия возникновения:** Любой онлайн-поиск с проактивной проверкой первых 2 результатов каждого провайдера.
- **Сценарий воспроизведения:** Выполнить поиск онлайн → дождаться проверки топ-2 результатов → нажать на проверенный трек — запросы к InnerTube/SoundCloud/LMusic уходят второй раз.
- **Последствия для пользователя:** Двойная задержка старта воспроизведения, лишний трафик и повышенный риск HTTP 429.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:462-468, 698-703`.
- **Рекомендуемый способ исправления:** Прогревать поток через `streams` (например, `streams.warm(key)`) с корректным `scope` для Яндекса и `rememberFallback = false`.
- **Риски исправления:** Сохранить корректную отмену прогрева при новом поиске и отсутствие записи в Room до явного выбора пользователя.
- **Необходимые регрессионные тесты:** Тест `searchEverywhere` → `resolve(track)`: ровно 1 сетевой вызов `resolve` для уже проверенного трека.

##### ARCH-005
- **Уникальный ID:** `ARCH-005`
- **Название проблемы:** Потоковая гонка неатомарного read-modify-write `MutableStateFlow` (`_draft.value`) в `WelcomeViewModel` между `Dispatchers.IO` и `Main`
- **Категория:** Backend / Race condition / Конкурентный доступ к данным
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/WelcomeViewModel.kt:136-138, 272-295`
- **Затронутые классы и функции:** `WelcomeViewModel.checkLink`, `WelcomeViewModel.edit`, `WelcomeViewModel.store`
- **Подробное описание:** Коллбэк `onExtracted` внутри `checkLink()` исполняется на `Dispatchers.IO` и делает неатомарное чтение-модификацию-запись `_draft.value = live.copy(extracted = count)`, в то время как `Main` через `edit()` также перезаписывает `_draft.value`. Возможна потеря обновлений (lost update) и рассинхронизация `savedState`.
- **Первопричина:** Отсутствие CAS-обновления `_draft.update { ... }` при мутациях с разных диспетчеров.
- **Условия возникновения:** Редактирование полей мастера приветствия во время фоновой проверки ссылки `onExtracted`.
- **Сценарий воспроизведения:** Вставить длинную ссылку на шаге импорта и во время обновления счётчика `onExtracted` ввести `vkTitle` или сменить шаг — запись с IO затирает правки Main.
- **Последствия для пользователя:** Потеря введённых полей формы и рассинхронизация черновика в `SavedStateHandle`.
- **Подтверждение проблемы кодом или результатами тестирования:** `WelcomeViewModel.kt:279-283` (`_draft.value = live.copy(...)`) vs `ConnectionsViewModel.kt:159` (`_playlistLink.update { ... }`).
- **Рекомендуемый способ исправления:** Использовать `_draft.update { ... }` и диспетчеризовать обновления UI-черновика/сохранение `savedState` атомарно.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `WelcomeViewModel` с конкурентными `onExtracted` и `vkTitle`.

##### ARCH-006
- **Уникальный ID:** `ARCH-006`
- **Название проблемы:** Перезапись состояния `PlaylistLinkState` устаревшим снимком `current` в `ConnectionsViewModel.importPlaylistFile` и `checkPlaylistLink`
- **Категория:** Backend / Некорректное распространение состояния / Гонка UI-состояний
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/ConnectionsViewModel.kt:81-91, 99-129, 149-173`
- **Затронутые классы и функции:** `ConnectionsViewModel.importPlaylistFile`, `ConnectionsViewModel.checkPlaylistLink`, `ConnectionsViewModel.editVkPlaylistTitle`
- **Подробное описание:** `importPlaylistFile` и `checkPlaylistLink` захватывают `val current = _playlistLink.value` до `withContext(Dispatchers.IO)` / `withTimeoutOrNull`, а после завершения перезаписывают `_playlistLink.value = current.copy(...)`. Все правки `editVkPlaylistTitle`, сделанные во время IO/сети, затираются.
- **Первопричина:** Захват локального снимка `current` до suspend-точки вместо `_playlistLink.update { live -> ... }`.
- **Условия возникновения:** Редактирование названия VK-плейлиста во время чтения файла или проверки ссылки.
- **Сценарий воспроизведения:** Нажать проверку ссылки/выбрать файл → пока идёт `checking`, ввести название в `editVkPlaylistTitle` → после окончания проверки название откатывается к старому.
- **Последствия для пользователя:** Потеря введённого пользователем названия плейлиста.
- **Подтверждение проблемы кодом или результатами тестирования:** `ConnectionsViewModel.kt:100, 111, 123, 150, 165, 170`.
- **Рекомендуемый способ исправления:** Заменить присваивания на `_playlistLink.update { live -> ... }` с сохранением актуального `live.playlistTitle` и проверкой токена актуальности операции.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `ConnectionsViewModel`: вызов `editVkPlaylistTitle` во время `importPlaylistFile`/`checkPlaylistLink` сохраняет новое название.

##### ARCH-007
- **Уникальный ID:** `ARCH-007`
- **Название проблемы:** Отсутствие `allocationSafe` на сетевых границах `ProviderHttp`, `ProviderPayload`, `SourceJson` и `MusicNetwork` приводит к падению процесса с `OutOfMemoryError` при больших ответах
- **Категория:** Backend / Необработанные исключения / Управление памятью
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/AllocationGuard.kt:3-14`; `ProviderHttp.kt:60-72`; `ProviderPayload.kt:26-50`; `SourceJson.kt:8-29`; `Sources.kt:54-69, 169`
- **Затронутые классы и функции:** `allocationSafe`, `ProviderHttp.textResponse`, `ProviderPayload.json`, `ProviderPayload.parse`, `sourceJson`, `MusicNetwork.request`
- **Подробное описание:** Вспомогательный защитный механизм `allocationSafe` (`AllocationGuard.kt`) используется только в `BackupCodec` и `LibraryBackupStorage`, но полностью отсутствует в сетевом слое (`ProviderHttp`, `ProviderPayload`, `SourceJson`, `MusicNetwork`). При чтении и DOM-парсинге ответов 4–8 МБ (`JSONTokener` может занимать 40–80 МБ heap) на ограниченной куче возникает `OutOfMemoryError` (`Error`), проходящий мимо всех `catch (_: Exception)` и убивающий приложение.
- **Первопричина:** Отсутствие обёртки `allocationSafe` на границах сетевой буферизации и JSON-парсинга большого объёма.
- **Условия возникновения:** Большой JSON-ответ плейлиста (4–8 МБ) или JS-бандла SoundCloud (до 8 МБ) при нехватке свободного heap.
- **Сценарий воспроизведения:** Вызвать `ProviderPayload.parse` / `sourceJson` на крупном документе при низкой доступной памяти — процесс падает с `OutOfMemoryError` вместо контролируемого `SourceFailure`.
- **Последствия для пользователя:** Аварийное завершение приложения вместо сообщения о слишком большом ответе/нехватке памяти.
- **Подтверждение проблемы кодом или результатами тестирования:** Поиск по `app/src/main/java`: 4 вызова `allocationSafe` в бэкапе и 0 в `ProviderHttp.kt`, `ProviderPayload.kt`, `SourceJson.kt`, `Sources.kt`.
- **Рекомендуемый способ исправления:** Обернуть чтение тела ответа и DOM-парсинг в указанных классах в `allocationSafe(...)`, освобождая буферы до выхода из блока.
- **Риски исправления:** После перехвата `OOM` аллокация `SourceFailure` должна оставаться минимальной по памяти.
- **Необходимые регрессионные тесты:** Юнит-тесты для `ProviderPayload.parse` и `sourceJson`, имитирующие `OutOfMemoryError`.

##### ARCH-008
- **Уникальный ID:** `ARCH-008`
- **Название проблемы:** Гонка при переключении в офлайн-режим между `LibraryRepository.offline(true)` и `PlaybackService` вызывает ложную ошибку плеера и лишнюю попытку ре-резолва
- **Категория:** Backend / Race condition / Взаимодействие подсистем (`Repository` ↔ `PlaybackService`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:398`; `SourceDeadline.kt:15-19`; `player/PlaybackService.kt:458-493, 572-594`
- **Затронутые классы и функции:** `LibraryRepository.offline`, `streamResolution`, `PlaybackService.onPlayerError`
- **Подробное описание:** `LibraryRepository.offline(true)` сразу вызывает `streams.cancelAll()`, отменяя активное разрешение потока до того, как коллектор DataStore в `PlaybackService` успеет остановить декодеры (`decks.pause(); decks.stop()`). `streamResolution` преобразует отмену `Flight` в `SourceFailure("Источник изменился...")`, вызывая `onPlayerError` и цикл `recovery` с ложным показом ошибки воспроизведения.
- **Первопричина:** Несинхронизированная отмена `StreamCache` до остановки `PlaybackService` при включении офлайн-режима.
- **Условия возникновения:** Включение «Офлайн-режим» во время буферизации/разрешения URL онлайн-трека.
- **Сценарий воспроизведения:** Нажать на онлайн-трек → пока идёт `ResolvingMediaSource`, включить офлайн-режим → `onPlayerError` получает `SourceFailure` и запускает recovery.
- **Последствия для пользователя:** Ложное уведомление об ошибке источника при штатном включении офлайн-режима.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:398`, `SourceDeadline.kt:15-19`, `PlaybackService.kt:469-492, 572-585`.
- **Рекомендуемый способ исправления:** В `PlaybackService.onPlayerError` и `ResolvingMediaSource` проверять актуальный `offlineMode.value` — если включён офлайн и текущий элемент не локальный/не `OfflineAsset`, останавливать без retry и без `SessionError`.
- **Риски исправления:** Сохранить сообщение об ошибке при явной попытке запустить онлайн-трек в уже включённом офлайн-режиме.
- **Необходимые регрессионные тесты:** Тест `PlaybackService`: переключение `offline = true` во время `ResolvingMediaSource` не вызывает `recovery` и `SessionError`.

##### ARCH-009
- **Уникальный ID:** `ARCH-009`
- **Название проблемы:** Открытый умный плейлист (`DiscoveryController.smartTrackState`) вызывает полный перерасчёт `allDiscoveryCandidates` каждые ~750 мс во время любого активного скачивания
- **Категория:** Backend / Производительность / Избыточные запросы к БД *(пересечение с `PERF-015` по триггеру `history`)*
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryController.kt:36-41, 130-133, 162-183`; `Models.kt:162-163, 310-311`; `downloads/TrackDownloadWorker.kt:82, 116-120`
- **Затронутые классы и функции:** `DiscoveryController.smartTrackState`, `observeSmartPlaylistState`, `limitedDiscoveryRefresh`, `LibraryDao.observeDiscoveryChanges`, `TrackDownloadWorker`
- **Подробное описание:** `LibraryDao.observeDiscoveryChanges` наблюдает за всей сущностью `OfflineDownload::class`. Во время скачивания `TrackDownloadWorker` обновляет `bytes`/`percent` каждые 750 мс, что превышает `intervalMs = 350` в `limitedDiscoveryRefresh`. Каждый тик прогресса запускает полный SQL `allDiscoveryCandidates` (LEFT JOIN `tracks` + `history` по всей библиотеке) и перерасчёт `SmartPlaylistEngine.select`.
- **Первопричина:** Подписка на все мутации таблицы `offline_downloads` с коротким интервалом 350 мс без фильтрации по завершению скачивания (`state = 'complete'`).
- **Условия возникновения:** Открытый умный плейлист при активном скачивании любого трека.
- **Сценарий воспроизведения:** Запустить загрузку плейлиста → открыть умный плейлист → каждые 750 мс выполняется полный перерасчёт `allDiscoveryCandidates`.
- **Последствия для пользователя:** Повышенная нагрузка на SQLite/CPU/батарею и микрофризы на больших библиотеках.
- **Подтверждение проблемы кодом или результатами тестирования:** `Models.kt:162-163`, `TrackDownloadWorker.kt:82, 116`, `DiscoveryController.kt:130`.
- **Рекомендуемый способ исправления:** Наблюдать только за изменением множества завершённых загрузок (`SELECT trackId, state FROM offline_downloads WHERE state='complete'` с `distinctUntilChanged()`) и увеличить дебаунс.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест Room/Controller: `dao.downloadProgress` не вызывает `allDiscoveryCandidates`, а `completeDownload` обновляет умный плейлист.

##### ARCH-010
- **Уникальный ID:** `ARCH-010`
- **Название проблемы:** `CrashReport` перехватывает `UncaughtExceptionHandler` без делегирования и запускает `CrashReportActivity` в том же процессе с мёртвым главным потоком
- **Категория:** Backend / Обработка исключений / Жизненный цикл процесса *(взаимодополняет `DBSEC-007`)*
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/CrashReport.kt:24-49`; `AndroidManifest.xml:32`
- **Затронутые классы и функции:** `CrashReport.install`, `CrashReportActivity`
- **Подробное описание:** `CrashReport.install` устанавливает `Thread.setDefaultUncaughtExceptionHandler` без сохранения/вызова предыдущего обработчика (отмечено также `DefaultUncaughtExceptionDelegation` в `lintDebug`), не завершает упавший процесс и запускает `CrashReportActivity` в **том же процессе**. При краше на главном потоке `Looper.loop()` уже завершён, `CrashReportActivity.onCreate` не выполняется и приложение зависает/ANR. Второй краш при `trace != null` молча игнорируется.
- **Первопричина:** Однопроцессная архитектура `CrashReportActivity` с передачей trace через статическое поле и без завершения упавшего процесса.
- **Условия возникновения:** Любое неперехваченное исключение на `Main` в debug-сборке.
- **Сценарий воспроизведения:** Вызвать неперехваченный краш на `Main` в debug — `CrashReportActivity` не открывается, процесс зависает.
- **Последствия для пользователя:** В debug не работает диагностика крашей UI/старта; нарушена стандартная обработка падений (вместе с `DBSEC-007`).
- **Подтверждение проблемы кодом или результатами тестирования:** `CrashReport.kt:32-47`, `AndroidManifest.xml:32` и результат `:app:lintDebug` (`DefaultUncaughtExceptionDelegation`).
- **Рекомендуемый способ исправления:** Удалить временный репортер перед релизом (`DBSEC-007`), либо вынести `CrashReportActivity` в отдельный процесс `android:process=":crash"` с передачей усечённого текста через `Intent` и вызовом `Process.killProcess(Process.myPid())`.
- **Риски исправления:** Учитывать лимит размера `Binder` transaction при передаче стектрейса в `Intent`.
- **Необходимые регрессионные тесты:** Проверка падения на главном потоке в debug-сборке с открытием `CrashReportActivity`.

##### ARCH-011
- **Уникальный ID:** `ARCH-011`
- **Название проблемы:** Гонка удаления content-addressed обложки (`.img`) между `importUris` / `attachLocal` и `deleteTrack`
- **Категория:** Backend / Race condition / Конкурентный доступ к файлам
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг *(повышен при верификации 9A из «вероятных»)*
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:720-728, 774-782, 853-861`; `LocalAudioMetadata.kt:23-35, 54-62`
- **Затронутые классы и функции:** `LibraryRepository.importUris`, `LibraryRepository.attachLocal`, `LibraryRepository.deleteTrack`, `LocalAudioMetadata.storeArtwork`, `LocalAudioMetadata.removeArtwork`
- **Подробное описание:** `storeArtwork` записывает обложку `<sha256>.img` **до** входа в `libraryWrites.guarded`. Если параллельно между записью файла и вставкой трека B в Room выполнится `deleteTrack(A)` для последнего трека с той же обложкой, `!dao.usesArtwork(cover)` вернёт `true` и `removeArtwork` удалит только что сохранённый `<sha256>.img` до коммита трека B.
- **Первопричина:** Запись `.img` на диск вне секции `libraryWrites.guarded`, тогда как подсчёт ссылок ведётся только по Room внутри неё.
- **Условия возникновения:** Одновременное удаление последнего трека альбома и импорт/привязка нового трека с идентичной обложкой.
- **Сценарий воспроизведения:** Запустить `importUris(B)` с той же обложкой X и параллельно `deleteTrack(A)` между строками `720` и `727` — трек B сохраняется со ссылкой на удалённый `<hash>.img`.
- **Последствия для пользователя:** Потеря обложки у только что импортированного локального трека.
- **Подтверждение проблемы кодом или результатами тестирования:** Однозначно видно в `LibraryRepository.kt:720-727, 779-781`.
- **Рекомендуемый способ исправления:** Перепроверять/дозаписывать уже сжатые байты обложки внутри `libraryWrites.guarded` (или синхронизироваться по хэшу обложки), не держа `libraryWrites` lock во время декодирования/сжатия.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест конкурентного `importUris` и `deleteTrack` для треков с общей обложкой.

##### ARCH-012
- **Уникальный ID:** `ARCH-012`
- **Название проблемы:** Дрейф ключа кэша текстов песен `lyricsCacheKey` при загрузке текста во время буферизации трека без `durationMs`
- **Категория:** Backend / Кэширование / Несинхронизированные данные
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг *(повышен при верификации 9A из «вероятных»)*
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/LyricsViewModel.kt:44-49`; `data/LyricsClient.kt:86-88, 98-100`
- **Затронутые классы и функции:** `LyricsViewModel.loadLyricsInternal`, `lyricsCacheKey`
- **Подробное описание:** `LyricsViewModel.kt:44` берёт `stored.durationMs.takeIf { it > 0 } ?: playback.value.duration`, а `lyricsCacheKey` включает `(track.durationMs / 1000).toString()`. Для трека с `stored.durationMs == 0` при открытии текста во время буферизации (до `STATE_READY`) текст кэшируется под ключом `...|0`. После `STATE_READY` (`duration > 0`) ключ меняется на `...|<sec>`, вызывая детерминированный cache miss, повторный запрос и дубликат в `LyricsDiskCache`.
- **Первопричина:** Зависимость первичного ключа кэша от динамически уточняемой длительности при `stored.durationMs == 0`.
- **Условия возникновения:** Открытие текста для трека с `stored.durationMs == 0` в момент буферизации до `STATE_READY`.
- **Сценарий воспроизведения:** Запустить трек без длительности → сразу открыть текст (`duration == 0`) → после начала воспроизведения переоткрыть текст — происходит повторный запрос к API и дубль на диске.
- **Последствия для пользователя:** Лишний сетевой запрос и занятие квоты `LyricsDiskCache` (100 файлов).
- **Подтверждение проблемы кодом или результатами тестирования:** Детерминированно следует из `LyricsViewModel.kt:44` и `LyricsClient.kt:98-100`.
- **Рекомендуемый способ исправления:** Выполнять fallback-чтение по ключу с `0` (или индексировать дисковый кэш по стабильному ID при наличии) и обновлять ключ после уточнения длительности.
- **Риски исправления:** Сохранить передачу реальной длительности в `LyricsIdentity.accept` при первичном поиске.
- **Необходимые регрессионные тесты:** Юнит-тест `LyricsClient`/`LyricsViewModel`: текст, закэшированный с `durationMs = 0`, находится при последующем уточнении длительности.

##### ARCH-013
- **Уникальный ID:** `ARCH-013`
- **Название проблемы:** `LibraryViewModel.deleteTrack` не защищает `releaseDocumentIfUnused` блоком `NonCancellable`
- **Категория:** Backend / Утечка ресурсов (SAF URI permission grants) / Жизненный цикл *(см. также `NEW-A-001`)*
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/LibraryViewModel.kt:39-44`; `FeatureViewModel.kt:25-31`; `TransfersViewModel.kt:30, 47-49`
- **Затронутые классы и функции:** `LibraryViewModel.deleteTrack`, `FeatureViewModel.releaseDocumentIfUnused`
- **Подробное описание:** В отличие от `TransfersViewModel`, `LibraryViewModel.deleteTrack` вызывает `releaseDocumentIfUnused(track.localUri)` без `withContext(NonCancellable)`. Если `viewModelScope` отменяется пока `Downloads.deleteTrack` (использующий `NonCancellable`) завершает удаление, `releaseDocumentIfUnused` сразу бросает `CancellationException` и не освобождает persistable SAF URI grant.
- **Первопричина:** Отсутствие `withContext(NonCancellable)` вокруг `releaseDocumentIfUnused` (либо внутри самой `FeatureViewModel.releaseDocumentIfUnused`).
- **Условия возникновения:** Уничтожение `Activity`/`ViewModel` во время удаления локального `content://` трека.
- **Сценарий воспроизведения:** Импортировать файл через SAF → нажать «Удалить» и немедленно закрыть Activity → трек удалён из БД, грант SAF утек.
- **Последствия для пользователя:** Постепенное исчерпание системного лимита постоянных SAF-разрешений.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryViewModel.kt:41-42` vs `TransfersViewModel.kt:30, 47-49`.
- **Рекомендуемый способ исправления:** Поместить `withContext(NonCancellable)` непосредственно внутрь `FeatureViewModel.releaseDocumentIfUnused` (исправляет и `ARCH-013`, и `NEW-A-001` одновременно).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `LibraryViewModel`: отмена корутины во время `deleteTrack` всё равно освобождает `content://` грант.

##### ARCH-014
- **Уникальный ID:** `ARCH-014`
- **Название проблемы:** Избыточная отмена кроссфейда и множественные поочерёдные `replaceMediaItem` в `PlaybackService.refreshQueueSources`
- **Категория:** Backend / Производительность / Взаимодействие подсистем (`PlaybackService` ↔ `DualDeckPlayer` ↔ UI) *(пересечение с `PLAY-003`)*
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг *(повышен при верификации 9A из «вероятных»)*
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:626-637`
- **Затронутые классы и функции:** `PlaybackService.refreshQueueSources`
- **Подробное описание:** В `refreshQueueSources` строка `627` безусловно вызывает `decks.cancelTransition()` при любом `replacements.isNotEmpty()`, даже если заменяются дальние неактивные треки (например, в фоне скачался 15-й трек очереди). Далее строка `630` вызывает `player.replaceMediaItem` по одному в цикле, порождая серию `EVENT_TIMELINE_CHANGED` и пересборок очереди в UI.
- **Первопричина:** Отсутствие проверки пересечения `replacements` с текущим/`target` индексом перед `cancelTransition()` и поэлементный вызов `replaceMediaItem`.
- **Условия возникновения:** Фоновое завершение загрузок или смена источника для неактивных элементов очереди во время активного кроссфейда.
- **Сценарий воспроизведения:** Включить кроссфейд, запустить очередь из 50 треков с фоновой загрузкой дальних треков — завершение дальнего трека срывает текущий кроссфейд.
- **Последствия для пользователя:** Внезапный обрыв подготавливаемого/идущего кроссфейда и лишняя нагрузка на `Main` от пересборок очереди.
- **Подтверждение проблемы кодом или результатами тестирования:** Детерминированно видно в `PlaybackService.kt:627, 630`.
- **Рекомендуемый способ исправления:** Вызывать `cancelTransition()` только при попадании активного или `target` индекса кроссфейда в `replacements` и группировать смежные замены в `replaceMediaItems(...)`.
- **Риски исправления:** Сохранить порядок `planQueueSourceRefresh` и `ShuffleOrder`.
- **Необходимые регрессионные тесты:** Тест `PlaybackService`/`DualDeckPlayer`: обновление неактивного индекса не прерывает активный кроссфейд.

##### ARCH-017
- **Уникальный ID:** `ARCH-017` *(выделено из подпункта 3 `ARCH-015` по решению верификации 9A)*
- **Название проблемы:** `NeDotifyApp.bootstrap by lazy` навсегда кэширует первое исключение инициализации и делает бесполезной кнопку «Повторить»
- **Категория:** Backend / Инициализация приложения / Восстановление после сбоев
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/NeDotifyApp.kt:47-51`; `MainActivity.kt:291-304`; `ui/state/WelcomeViewModel.kt:40-75`
- **Затронутые классы и функции:** `NeDotifyApp.bootstrap`, `NeDotifyApp.awaitUiBootstrap`, `WelcomeViewModel.load`
- **Подробное описание:** Свойство `NeDotifyApp.bootstrap` объявлено как `private val bootstrap by lazy { ioScope.async { repository; downloads; Unit } }`. В Kotlin `Deferred` внутри `by lazy` кэшируется навсегда: если при холодном старте произошёл транзиентный сбой (например, блокировка ФС или сбой инициализации `repository`/`downloads`), `awaitUiBootstrap()` при первом вызове бросит исключение в `WelcomeViewModel.load()`. Когда пользователь нажимает в UI кнопку «Повторить», `WelcomeViewModel.load()` снова вызывает `awaitUiBootstrap()`, который ждёт **тот же самый завершённый с ошибкой `Deferred`**, мгновенно падая снова до перезапуска процесса.
- **Первопричина:** Кэширование `Deferred` ошибки инициализации через `by lazy` без механизма повторного создания задачи при сбое.
- **Условия возникновения:** Любой транзиентный сбой во время первого выполнения `NeDotifyApp.bootstrap` на холодном старте.
- **Сценарий воспроизведения:**
  1. Смоделировать исключение в `bootstrap` на первом вызове `awaitUiBootstrap()`.
  2. На экране ошибки старта нажать кнопку «Повторить» (`WelcomeViewModel.load()`).
  3. `bootstrap` мгновенно возвращает то же исключение без повторной попытки инициализации.
- **Последствия для пользователя:** Кнопка «Повторить» при сбое старта приложения не работает до принудительного закрытия процесса.
- **Подтверждение проблемы кодом или результатами тестирования:** `NeDotifyApp.kt:47`: `private val bootstrap by lazy { ioScope.async { repository; downloads; Unit } }`.
- **Рекомендуемый способ исправления:** Заменить `by lazy` на синхронизированный холдер (`Mutex` / `synchronized`): при провале/отмене сбрасывать закэшированный `Deferred`, чтобы следующий вызов `awaitUiBootstrap()` запускал новую попытку.
- **Риски исправления:** Минимальные (сохранить single-flight для одновременных успешных вызовов).
- **Необходимые регрессионные тесты:** Юнит-тест `MainActivityBootstrapTest`: после транзиентной ошибки первого `awaitUiBootstrap()` повторный вызов успешно завершает инициализацию.

#### Предложения по улучшению (`ARCH`: 2)

##### ARCH-015
- **Уникальный ID:** `ARCH-015` *(подпункт 3 выделен в `ARCH-017`)*
- **Название проблемы:** Дублирование `DiscoveryController` в `HomeViewModel` и `LibraryViewModel`, множественные независимые `CoroutineScope` синглтонов и некэшируемый `ProviderHttp` при HLS-загрузках
- **Категория:** Backend / Архитектура / Управление зависимостями и скоупами
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/HomeViewModel.kt:13`; `LibraryViewModel.kt:27`; `data/DiscoveryController.kt:142-156`; `NeDotifyApp.kt:17, 31-33`; `data/LibraryRepository.kt:42`; `data/Sources.kt:140`; `data/ProviderConnections.kt:49`; `data/CatalogImportController.kt:232`; `data/PreferencesLayer.kt:332`; `downloads/DownloadStorage.kt:144`
- **Затронутые классы и функции:** `HomeViewModel`, `LibraryViewModel`, `DiscoveryController`, `DownloadStorage.fetchHls`
- **Подробное описание:**
  1. `HomeViewModel` и `LibraryViewModel` оба создают собственный `DiscoveryController(repository, viewModelScope)`, дублируя подписки `RecommendationLoader` и mutex-ы (пересечение с `PERF-013`).
  2. Шесть несвязанных `CoroutineScope(SupervisorJob() + Dispatchers.IO)` создаются независимо в разных синглтонах, усложняя тестирование и централизованный shutdown.
  3. `DownloadStorage.fetchHls` (`DownloadStorage.kt:144`) на каждый запрос HLS-манифеста создаёт новый `ProviderHttp(network.mediaHttp)` вместо переиспользования поля.
- **Первопричина:** Ручной DI и поэтапная эволюция компонентов без общего графа скоупов.
- **Условия возникновения:** Постоянно в архитектуре приложения.
- **Сценарий воспроизведения:** Статический инспект перечисленных файлов.
- **Последствия для пользователя:** Незначительный перерасход памяти/аллокаций и сложность изоляции скоупов в тестах.
- **Подтверждение проблемы кодом или результатами тестирования:** Указанные строки в `HomeViewModel.kt`, `LibraryViewModel.kt`, `DownloadStorage.kt` и 6 `data/`-классах.
- **Рекомендуемый способ исправления:** Разделить контроллер рекомендаций и умных плейлистов (или шарить общий `DiscoveryController`), передавать `ioScope` в конструкторы, кэшировать `ProviderHttp` в `DownloadStorage`.
- **Риски исправления:** Обновление сигнатур конструкторов в тестах.
- **Необходимые регрессионные тесты:** `UiOwnershipArchitectureTest`, `MainActivityBootstrapTest`, тесты `Discovery`/`Downloads`.

##### ARCH-016
- **Уникальный ID:** `ARCH-016`
- **Название проблемы:** Перегруженность `LibraryRepository` (901 строка) и `PlaybackService` (905 строк) — смешение оркестрации, кэширования, IO и жизненного цикла
- **Категория:** Backend / Архитектура / Поддерживаемость
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:1-901`; `player/PlaybackService.kt:1-905`
- **Затронутые классы и функции:** `LibraryRepository`, `PlaybackService`
- **Подробное описание:** `LibraryRepository` смешивает 6 подсистем (поиск, резолв потоков и загрузок, сканирование MediaStore/SAF, барьер записи `libraryWrites`, каталоги, тексты/бэкапы). `PlaybackService` смешивает `MediaSessionService`, источники ExoPlayer, FGS-контроль, восстановление очереди, polling-таймеры, автодополнение и адаптеры OEM. Высокая связность уже породила дефекты уровня `ARCH-003`, `ARCH-004`, `PLAY-002`, `PLAY-003`.
- **Первопричина:** Эволюционное накопление логики в двух центральных классах без выделения доменных координаторов.
- **Условия возникновения:** Постоянно в структуре кода.
- **Сценарий воспроизведения:** Статический инспект `LibraryRepository.kt` и `PlaybackService.kt`.
- **Последствия для пользователя:** Косвенные — повышенный риск регрессий при изменениях поиска, загрузок и воспроизведения.
- **Подтверждение проблемы кодом или результатами тестирования:** Размеры и перечень зависимостей в `LibraryRepository.kt` (901 строка) и `PlaybackService.kt` (905 строк).
- **Рекомендуемый способ исправления:** Поэтапная декомпозиция на `StreamResolver`, `LocalLibraryScanner`, `SearchOrchestrator`, `QueueSourceSynchronizer` и `AutoplayCoordinator` с опорой на контрактные тесты.
- **Риски исправления:** Большая площадь рефакторинга — выполнять пошагово после закрытия `P0`–`P2` багов.
- **Необходимые регрессионные тесты:** Полный прогон `:app:testDebugUnitTest` и `androidTest` для `player/` и `data/`.

### 6.3. Поиск и каталоги (`SRCH-001`..`SRCH-019` — 19 проблем)

#### Подтверждённые баги (`SRCH`: 14)

##### SRCH-001
- **Уникальный ID:** `SRCH-001`
- **Название проблемы:** Нажатие на умный плейлист в поиске по библиотеке не открывает его (сброс `selectedSmartId`)
- **Категория:** Поиск и каталоги / UI / Навигация / Умные плейлисты *(см. также `UI-016`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:159-162, 285, 319-322`; `LibraryOverview.kt:353-363`
- **Затронутые классы и функции:** `MusicApp`, `openLibrary`, `BrandedLibraryOverview`, `DiscoveryController.openSmart`, `DiscoveryController.closeSmart`
- **Подробное описание:** При поиске внутри библиотеки (`BrandedLibraryOverview`) нажатие на найденный умный плейлист вызывает `library.discovery.openSmart(id)`, а затем `openLibrary("smart")`. Но `openLibrary("smart")` в `MusicApp.kt:160` проверяет `if (filter == "smart" && destination.filter != "smart")` и принудительно вызывает `library.discovery.closeSmart()`, мгновенно сбрасывая `selectedSmartId` в `null`.
- **Первопричина:** Безусловный сброс `closeSmart()` внутри общего `openLibrary("smart")` при переходе с корневого экрана библиотеки (`destination.filter == ""`).
- **Условия возникновения:** Открытие любого умного плейлиста из поиска по библиотеке на `BrandedLibraryOverview`.
- **Сценарий воспроизведения:**
  1. Открыть «Библиотека» → поиск по библиотеке → ввести имя умного плейлиста.
  2. Нажать на умный плейлист в результатах.
  3. Открывается общий каталог умных плейлистов (`selectedSmartId == null`) вместо треклиста выбранного плейлиста.
- **Последствия для пользователя:** Умный плейлист невозможно открыть из поиска по библиотеке.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicApp.kt:159-162, 319-322` (`library.discovery.openSmart(id); openLibrary("smart")`).
- **Рекомендуемый способ исправления:** Не сбрасывать `closeSmart()` в `onOpenSmartPlaylist` (вызывать `navigate(navigation.openLibrarySection("smart"))` напрямую или передавать флаг), оставив сброс только на кнопке категории «Умные».
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** UI-тест `androidTest`: поиск умного плейлиста в `BrandedLibraryOverview` → клик → открывается `BrandedPlaylistPage` с выбранным плейлистом.

##### SRCH-002
- **Уникальный ID:** `SRCH-002`
- **Название проблемы:** Топ-2 наиболее релевантных YouTube-трека молча исчезают из выдачи при `YouTubeGuestAudioUnavailable`, тогда как треки №3+ остаются доступными
- **Категория:** Поиск музыки / Ранжирование и доступность
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:449-471`; `MusicSearch.kt:59-94`; `ui/state/PlaybackConnection.kt:231-233`
- **Затронутые классы и функции:** `LibraryRepository.searchEverywhere`, `publishAvailableSearchHits`, `YouTubeGuestAudioUnavailable`, `PlaybackConnection.playSelected`
- **Подробное описание:** В `searchEverywhere` топ-2 трека каждого источника отправляются на проактивную пробу (`probe`), а позиции №3+ сразу публикуются с `temporaryUnverified = true`. При провале пробы YouTube с `YouTubeGuestAudioUnavailable` (`SourceFailure` с `httpCode == null`) в `MusicSearch.kt:77-92` ветка `publishUnverified` пропускается, ветки `lmusic` и `catalogueAudioSources` не подходят для `"youtube"`, и **оба лучших результата бесследно удаляются**, тогда как позиции №3+ с той же блокировкой остаются в списке.
- **Первопричина:** Исключение `YouTubeGuestAudioUnavailable` (`httpCode == null`) не обработано в `publishAvailableSearchHits`.
- **Условия возникновения:** Поиск трека на YouTube, у которого 1–2 верхних результата требуют входа (`LOGIN_REQUIRED`/`AGE_CHECK_REQUIRED`) и отсутствуют на SoundCloud.
- **Сценарий воспроизведения:** Найти возрастной/ограниченный YouTube-трек без копии на SoundCloud — позиции №1 и №2 исчезают из выдачи, а менее релевантная позиция №3 показывается.
- **Последствия для пользователя:** Самые точные результаты поиска пропадают без возможности даже открыть их на YouTube через `openYouTubeOriginal`.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:455-460`, `MusicSearch.kt:77-92`.
- **Рекомендуемый способ исправления:** Публиковать отклонённые гостевые YouTube-треки как `externalOnly = true` / `temporaryUnverified = true` (с кнопкой «Открыть в YouTube» и исключением из автоочереди) вместо удаления лучших совпадений.
- **Риски исправления:** Сохранить исключение недоступных треков из автоочереди (`SearchContent.kt:75-76`).
- **Необходимые регрессионные тесты:** Юнит-тест `MusicSearchTest` на `publishAvailableSearchHits` при `YouTubeGuestAudioUnavailable`.

##### SRCH-003
- **Уникальный ID:** `SRCH-003`
- **Название проблемы:** Ошибочный парсинг исполнителя на YouTube Music: `"Композиция"` / `"Видео"` или счётчик прослушиваний/длительность подменяют имя артиста
- **Категория:** Поиск музыки / Метаданные / Парсинг провайдеров
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/YouTubeCatalog.kt:198-214`; `Sources.kt:462-463, 677`
- **Затронутые классы и функции:** `YouTubeCatalog.track`, `YouTubeCatalog.searchTrack`, `InnerTubeClient.webContext`, `youtubeArtist`
- **Подробное описание:** `InnerTubeClient` отправляет `"hl": "ru"`, из-за чего YouTube Music возвращает `"Композиция • ..."` и `"Видео • ..."`. Однако `YouTubeCatalog.kt:209` фильтрует только `setOf("song", "track", "трек", "песня")` (забыв `"композиция"` и `"видео"`, имеющиеся в `Sources.kt:677`). Дополнительно на странице альбома при отсутствии ссылки на артиста `metadata.takeWhile { it.str("text") != "•" }` возвращает просмотры/длительность, не доходя до `fallbackArtist`.
- **Первопричина:** Неполный список локализованных префиксов типов контента в `YouTubeCatalog.kt:209` и отсутствие отсечения длительности/просмотров перед `fallbackArtist`.
- **Условия возникновения:** Поиск или открытие альбомов YouTube Music при `"hl": "ru"` без `browseEndpoint` у артиста.
- **Сценарий воспроизведения:** Получить ответ YouTube Music с `runs = ["Композиция", " • ", "Artist", " • ", "3:45"]` без `browseEndpoint` — поле `artist` трека становится `"Композиция"`.
- **Последствия для пользователя:** Искажение имени исполнителя («Композиция»/«Видео»/«3:45»), поломка ранжирования `SmartSearchRanker`, промах `CatalogMatcher` при скачивании и мусорные ID3-теги.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:463, 677` vs `YouTubeCatalog.kt:209, 212-214`.
- **Рекомендуемый способ исправления:** Добавить `"композиция"`, `"видео"`, `"video"` в `YouTubeCatalog.kt:209` (единый предикат с `Sources.kt:677`) и отфильтровывать длительности/просмотры в fallback на `fallbackArtist`.
- **Риски исправления:** Сохранить текстовые имена артистов без `browseEndpoint` на сборниках `Various Artists`.
- **Необходимые регрессионные тесты:** Юнит-тесты `YouTubeMetadataTest`/`MusicCatalogTest` для русской локали InnerTube JSON (`"Композиция • ..."` и `"12 млн прослушиваний • 3:45"`).

##### SRCH-004
- **Уникальный ID:** `SRCH-004`
- **Название проблемы:** Опечатки, частичное название и транслитерация в запросе `"Исполнитель Название"` получают оценку `0` и отсеиваются при наличии суффикса в названии трека
- **Категория:** Поиск музыки / Ранжирование и fuzzy matching
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt:77-108`; `LibraryRepository.kt:490, 552-557`; `ui/state/SearchRequestController.kt:117, 127`
- **Затронутые классы и функции:** `SmartSearchRanker.evaluate`, `SmartSearchRanker.isRelevant`, `LibraryRepository.searchEverywhere`, `SearchRequestController.request`
- **Подробное описание:** В `SmartSearchRanker.evaluate` (`line 82`) комбинированные строки `"$artist $title"` / `"$title $artist"` строятся только при `term.length >= title.normalized.length + 3`. Если в названии есть суффикс `(Remastered 2012)` / `(feat. ...)` или запрос содержит неполное название, `labels` пуст, а пословная проверка (`line 102`: `words.all(available::contains)`) требует строгого равенства токенов без fuzzy/фонетики. В итоге `"Кино Группа крвои"` или `"Kino Gruppa"` для `"Группа крови (Remastered 2012)"` получает `score = 0` и выбрасывается `isRelevant`.
- **Первопричина:** Жёсткий порог длины перед генерацией комбинированных `labels` и отсутствие пословного нечёткого/фонетического сравнения токенов.
- **Условия возникновения:** Запрос вида «Исполнитель + Название» с опечаткой, неполным названием или транслитом при длинном/декорированном названии трека.
- **Сценарий воспроизведения:** Ввести `"Кино Группа крвои"` при треке `"Группа крови (Remastered 2012)"` (`term.length = 17 < 28 + 3`) — `score == 0`, трек отброшен.
- **Последствия для пользователя:** Релевантные треки при запросах с опечаткой или неполным названием не находятся.
- **Подтверждение проблемы кодом или результатами тестирования:** `SmartSearchRanker.kt:82, 102`, `LibraryRepository.kt:490`.
- **Рекомендуемый способ исправления:** Строить `labels` при любом многословном запросе (`query.words.size >= 2`) или по базовому названию без декораций, а в пословном матчинге (`lines 99-106`) учитывать фонетику и bounded edit distance для слов >= 4 символов.
- **Риски исправления:** Контролировать рост ложных срабатываний на коротких словах и O(N*M) нагрузку при нечётком сравнении.
- **Необходимые регрессионные тесты:** Юнит-тесты `SmartSearchRankerTest` для `"Кино Группа крвои"`, `"Kino Gruppa"`, `"Кино Группа"` против треков с `(Remastered 2012)`.

##### SRCH-005
- **Уникальный ID:** `SRCH-005`
- **Название проблемы:** Один подкаст-эпизод или трек без артиста в плейлисте / «Избранном» Яндекс Музыки полностью срывает загрузку списка
- **Категория:** Поиск и каталоги / Интеграция с Яндекс Музыкой *(пересечение с `FEAT-003`: `CatalogProviders.kt:205, 214` закреплено за `SRCH-005`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogProviders.kt:59-70, 192-216`
- **Затронутые классы и функции:** `CatalogParsers.yandexTrack`, `YandexCatalog.readPlaylist`, `YandexCatalog.likedTracks`, `YandexCatalog.playlistTracks`, `YandexCatalog.playlistLinkPreview`
- **Подробное описание:** `CatalogParsers.yandexTrack` возвращает `null` для `podcast-episode`/`podcast` и треков с `artists.isEmpty()`. При этом `YandexCatalog.readPlaylist` (`line 205`) и `YandexCatalog.likedTracks` (`line 214`) сохраняют все ID в исходный список и бросают `SourceFailure` при `ids.any { it !in resolved }`. Наличие хотя бы одного подкаста или трека без артиста срывает весь плейлист и весь раздел «Избранное».
- **Первопричина:** Отсутствие разделения между неполным ответом сервера и намеренно отфильтрованными записями (`podcast` / пустые `artists`).
- **Условия возникновения:** Плейлист или «Избранное» Яндекс Музыки с >= 1 подкастом или треком без артистов.
- **Сценарий воспроизведения:** Открыть в `CatalogBrowser` или импортировать плейлист/«Избранное» Яндекса с 1 подкастом — загрузка падает с `SourceFailure`.
- **Последствия для пользователя:** Полный отказ просмотра и импорта плейлистов и избранного Яндекс Музыки.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogProviders.kt:60, 66, 200-206, 212-215`.
- **Рекомендуемый способ исправления:** Проверять полноту ответа сервера по множеству сырых `returnedIds`, а отфильтрованные неподдерживаемые типы (`podcast`, удалённые без артиста) пропускать как в `SpotifyCatalog` (либо подставлять fallback-автора для треков без исполнителя).
- **Риски исправления:** Проверить валидацию `Track` в `Models.kt` и отображение счётчика доступных треков.
- **Необходимые регрессионные тесты:** Юнит-тест `CatalogProvidersTest`: плейлист и `likedTracks` Яндекса с подкастом + треком возвращают трек без ошибки.

##### SRCH-006
- **Уникальный ID:** `SRCH-006`
- **Название проблемы:** Ранний выход при `hasExactMatch(raw)` отменяет поиск по текстам песен и умный локальный поиск
- **Категория:** Поиск музыки / Логика пайплайна
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:523-537`
- **Затронутые классы и функции:** `LibraryRepository.searchEverywhere`, `SmartSearchRanker.hasExactMatch`, `findLyricTracks`, `smartLocalSearch`
- **Подробное описание:** В `searchEverywhere` на строке `524` выполняется ранний `return@channelFlow`, если `ranker.hasExactMatch(raw)`. Если строка из текста песни случайно совпала с названием/альбомом любого трека в `raw` (или есть точный хит в другом скрипте), `smartLocalSearch` (`line 526`) и `lyricsTask` (`line 531`) вообще не запускаются.
- **Первопричина:** Использование `hasExactMatch(raw)` для выхода из всей функции вместо пропуска только сетевого расширения `alternatives`.
- **Условия возникновения:** Поисковый запрос >= 12 символов из >= 2 слов, совпадающий с названием какого-либо трека, либо локальные дубли в разных алфавитах.
- **Сценарий воспроизведения:** Закэшировать текст песни с фразой `"time of my life"` → поискать её онлайн → SoundCloud возвращает трек с таким названием → `lyricsTask` не запускается.
- **Последствия для пользователя:** Не работает поиск по фрагменту текста песни при совпадении с любым названием трека.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:524` до `526` и `531`.
- **Рекомендуемый способ исправления:** Убрать ранний `return@channelFlow` до запуска `localSmart` и `lyricsTask`, оставив `hasExactMatch` только для отключения `alternatives`.
- **Риски исправления:** Низкие; при `hasExactMatch` не делать лишних сетевых вызовов `resolveLyricsMetadata`.
- **Необходимые регрессионные тесты:** Тест `searchEverywhere`: при точном онлайн-совпадении названия `lyricsMatch = true` из локального кэша всё равно возвращается.

##### SRCH-007
- **Уникальный ID:** `SRCH-007`
- **Название проблемы:** Нарушение порядка треков, дробление мульти-артист альбомов и квадратичное сканирование БД на локальных страницах каталога
- **Категория:** Поиск и каталоги / Альбомы и исполнители / Локальная библиотека / Производительность
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/MusicCatalogRepository.kt:54-57, 66-78, 106-164, 179-192`; `Models.kt:189-190`
- **Затронутые классы и функции:** `MusicCatalogRepository.deviceAlbum`, `deviceArtist`, `deviceRows`, `deviceOrder`, `LibraryDao.searchPage`
- **Подробное описание:**
  1. Сортировка по номеру трека в `deviceAlbum` работает только если **все** треки альбома имеют тег номера (`tagged.all`), а для офлайн-скачанных треков (`localUri == ""`) `deviceOrder` всегда возвращает `null`, сбрасывая порядок на обратный (`addedAt DESC`).
  2. `DeviceAlbum` группируется по точному `(source, artist.trim(), album.trim())`, дробя альбомы с коллаборациями `feat.` или разным регистром.
  3. `deviceArtist`/`deviceAlbum` не кэшируются и каждый раз читают всю таблицу `tracks` через `LIMIT 500 OFFSET :offset` ($O(N^2)$) + последовательно открывают `MediaMetadataRetriever`.
- **Первопричина:** Условие `tagged.all`, строгий строковый ключ `DeviceAlbum` без `albumArtist`, отсутствие индексного DAO-запроса по альбому/артисту.
- **Условия возникновения:** Локальные/скачанные альбомы с пропуском хотя бы одного тега трека, `feat.`-коллаборации, большая локальная библиотека.
- **Сценарий воспроизведения:** Открыть локальный/скачанный альбом, где у 1 из 10 треков нет номера — треки идут задом наперёд; треки с `feat.` отрываются в отдельный альбом.
- **Последствия для пользователя:** Неверный порядок треков в альбоме, раздробленные альбомы и тормоза на больших библиотеках.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicCatalogRepository.kt:109-114, 158-160, 180` и `Models.kt:189-190`.
- **Рекомендуемый способ исправления:** Сортировать размеченные треки по `(disc ?: 1, track)` с `nullsLast()`, использовать нормализованный ключ `albumArtist`/`artist`, добавить целевые SQL-запросы вместо полного `searchPage`.
- **Риски исправления:** Проверить совместимость `CatalogKey` в пределах сессии.
- **Необходимые регрессионные тесты:** Юнит-тест `deviceAlbum` со смешанными размеченными/неразмеченными треками и `feat.`-артистами.

##### SRCH-008
- **Уникальный ID:** `SRCH-008`
- **Название проблемы:** На странице исполнителя YouTube Music ошибка одной полки дискографии срывает загрузку всех альбомов, а синглы теряют `ReleaseType.SINGLE`
- **Категория:** Поиск и каталоги / Исполнители и альбомы / YouTube Music
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/YouTubeCatalog.kt:73-85`; `Sources.kt:510-520`
- **Затронутые классы и функции:** `YouTubeCatalog.artist`, `InnerTubeClient.artistReleases`
- **Подробное описание:** `YouTubeCatalog.kt:81` передаёт `kind.takeIf { it == ReleaseType.ALBUM }`, обнуляя `ReleaseType.SINGLE` на полке синглов. В `Sources.kt:510-520` цикл по `artist.discography` не изолирует сбой отдельной полки: ошибка второй полки отменяет и уже загруженные альбомы.
- **Первопричина:** Ошибочный фильтр `kind.takeIf { it == ReleaseType.ALBUM }` и отсутствие частичного возврата успешных полок в `artistReleases`.
- **Условия возникновения:** Открытие вкладки «Альбомы» на странице артиста YouTube Music.
- **Сценарий воспроизведения:** Открыть артиста YouTube Music с несколькими полками дискографии при сбое одной из полок — экран альбомов пуст; синглы без слова `"Single"` в подзаголовке теряют тип `SINGLE`.
- **Последствия для пользователя:** Потеря всей дискографии артиста при частичном сбое и исчезновение бейджа «Сингл».
- **Подтверждение проблемы кодом или результатами тестирования:** `YouTubeCatalog.kt:81` и `Sources.kt:512-518`.
- **Рекомендуемый способ исправления:** Передавать `kind` напрямую в `releaseRow`; в `artistReleases` сохранять успешно полученные полки при сбое одной (пробрасывать ошибку только если не получено ничего, кроме `CancellationException`).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `MusicCatalogTest` для полки `"Singles & EPs"` и частичного сбоя `discography` в `InnerTubeClient.artistReleases`.

##### SRCH-009
- **Уникальный ID:** `SRCH-009`
- **Название проблемы:** `SoundCloudClient.artistPage` не делает fallback на `users/{id}/tracks`, когда `toptracks` возвращает пустую коллекцию
- **Категория:** Поиск и каталоги / Исполнители / SoundCloud
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:250-265`
- **Затронутые классы и функции:** `SoundCloudClient.artistPage`
- **Подробное описание:** Fallback на `users/${key.id}/tracks` выполняется только внутри `catch` для HTTP 404/405. Если `toptracks` отвечает `200 OK` с `{"collection": []}` (или все элементы отфильтровываются `parseTrack`), страница артиста оказывается без треков.
- **Первопричина:** Отсутствие проверки `.ifEmpty { ... }` после парсинга `toptracks`.
- **Условия возникновения:** Профиль SoundCloud-исполнителя с пустым ответом `toptracks` (`200 OK`).
- **Сценарий воспроизведения:** Открыть страницу инди-артиста SoundCloud с пустым `toptracks` — вкладка «Треки» пуста, хотя `users/{id}/tracks` содержит композиции.
- **Последствия для пользователя:** Пустая страница артиста на SoundCloud.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:252-260`.
- **Рекомендуемый способ исправления:** Вызывать fallback на `users/${key.id}/tracks` также при пустом списке треков из `toptracks`.
- **Риски исправления:** 1 дополнительный HTTP-запрос только при пустом `toptracks`.
- **Необходимые регрессионные тесты:** Юнит-тест `SoundCloudClient.artistPage` с моком `toptracks = []` и непустым `tracks`.

##### SRCH-010
- **Уникальный ID:** `SRCH-010`
- **Название проблемы:** Потеря списка открытого умного плейлиста при переключении вкладок в `DiscoveryController.smartTrackState` *(скорректировано при верификации 9B: массовая загрузка `forEach` отнесена к `DL-009`, а гонка `playback.shuffle()` включая `LibraryScreen.kt:163-167` — к `PLAY-010`)*
- **Категория:** Поиск и каталоги / Умные плейлисты / Управление состоянием *(см. также `DL-009`, `PLAY-010`)*
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryController.kt:136, 162-183`; `ui/LibraryScreen.kt:107-134` *(связанные `forEach` и `shuffle()` в `LibraryScreen.kt:90, 98, 130-131, 163-169` и `HomeScreen.kt:54-55` учтены в `DL-009` и `PLAY-010`)*
- **Затронутые классы и функции:** `DiscoveryController.smartTrackState`, `observeSmartPlaylistState`, `LibraryScreen`
- **Подробное описание:** `DiscoveryController.smartTrackState` использует `SharingStarted.WhileSubscribed(5_000)`. При переходе с вкладки «Библиотека» в Поиск или Плеер более чем на 5 секунд подписка останавливается; при возврате `LibraryScreen` монтируется заново, локальный `lastShown` (`remember`) обнуляется, а `observeSmartPlaylistState` начинает поток заново с `.onStart { emit(SmartTrackState(id, emptyList(), loading = true)) }`, стирая треки с экрана и заново запуская оценку и онлайн-поиск. *(Поправка верификации 9B: утверждение о том, что `LibraryScreen.kt:163` уже использовал `playCollection(..., shuffled = true)`, ложно — в `LibraryScreen.kt:163-167` также используется гонка `playback.shuffle()`, отнесённая к `PLAY-010`.)*
- **Первопричина:** Таймаут `WhileSubscribed(5_000)` поверх `flatMapLatest` с `loading = true` и пустым списком в `onStart` без сохранения последнего кэша для текущего `id`.
- **Условия возникновения:** Переключение из открытого умного плейлиста на другую вкладку дольше 5 секунд.
- **Сценарий воспроизведения:** Открыть умный плейлист → перейти в «Поиск» на 6 секунд → вернуться в «Библиотеку» → список треков сбрасывается в индикатор загрузки и пересчитывается с нуля.
- **Последствия для пользователя:** Мерцание интерфейса, сброс позиции списка и повторный сетевой/БД-расчёт умного плейлиста.
- **Подтверждение проблемы кодом или результатами тестирования:** `DiscoveryController.kt:136, 183`.
- **Рекомендуемый способ исправления:** Кэшировать последний успешный `SmartTrackState` по `id` в `DiscoveryController`, не сбрасывая `tracks` в `emptyList()` при повторной подписке на тот же `id`.
- **Риски исправления:** Минимальные (инвалидировать кэш при изменении правил/удалении плейлиста).
- **Необходимые регрессионные тесты:** Юнит-тест `DiscoveryController`: повторная подписка на `smartTrackState` после паузы > 5 с сохраняет треки без сброса в `emptyList()`.

##### SRCH-011
- **Уникальный ID:** `SRCH-011`
- **Название проблемы:** Фоновые изменения локальной библиотеки или загрузок сбрасывают видимую выдачу поиска и заново запускают все онлайн-запросы
- **Категория:** Поиск музыки / Производительность и стабильность
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/SearchRequestController.kt:46-51, 112`; `data/LibraryRepository.kt:657-660, 763-768`; `Models.kt:191-199`
- **Затронутые классы и функции:** `SearchRequestController`, `LibraryRepository.observeSearchLibrary`, `LibraryRepository.scanMediaStore`
- **Подробное описание:** `SearchRequestController` подписан на `libraryChanges` (`observeSearchLibrary()`), срабатывающий при каждом завершении загрузки (`offline_downloads.state = 'complete'`) и на каждом батче 250 треков при `scanMediaStore`. При сигнале контроллер очищает `completed.evictAll()` и вызывает `request(retry = true)`, который на строке `112` устанавливает `output.value = SearchState(busy = true)`, стирая текущую выдачу в скелетон и через 350 мс заново запуская полный сетевой поиск по всем провайдерам.
- **Первопричина:** Отсутствие разделения локального обновления статусов и повторного сетевого поиска + сброс `hits` в `emptyList()` на старте фонового обновления.
- **Условия возникновения:** Завершение любой загрузки или фоновый скан `MediaStore`, пока открыта вкладка «Поиск» с результатами.
- **Сценарий воспроизведения:** Найти треки в поиске → скачать один из них через меню → в момент завершения загрузки весь список поиска исчезает, сбрасывается скролл и снова уходят все сетевые запросы.
- **Последствия для пользователя:** Внезапный сброс результатов и позиции скролла, лишний трафик и риск HTTP 429.
- **Подтверждение проблемы кодом или результатами тестирования:** `SearchRequestController.kt:46-51, 112` и `Models.kt:191-199`.
- **Рекомендуемый способ исправления:** Не обнулять текущие `hits` при фоновом обновлении и обновлять локальные статусы/удаления без повторного сетевого поиска по внешним API.
- **Риски исправления:** Учесть контракт `SearchRequestControllerTest.kt:174-198` (обновление активных результатов и удаление исчезнувших локальных записей).
- **Необходимые регрессионные тесты:** Тест `SearchRequestController`: завершение загрузки не стирает экран в скелетон и не повторяет сетевые запросы.

##### SRCH-014
- **Уникальный ID:** `SRCH-014`
- **Название проблемы:** Сырой идентификатор `"local"` в UI поиска для локальных исполнителей и маскировка iTunes под источник `"spotify"`
- **Категория:** Поиск и каталоги / UI / Метаданные
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/SearchContent.kt:326-333`; `data/ExtraTrackSources.kt:120-124`; `ui/CatalogScreens.kt:279`
- **Затронутые классы и функции:** `SearchCatalogRow`, `catalogSourceLabel`, `ExtraTrackSources.itunesTrack`
- **Подробное описание:** `catalogSourceLabel` в `SearchContent.kt:326-333` переводит `"spotify"`, `"itunes"`, `"soundcloud"`, `"youtube"`, `"deezer"`, но пропускает `"local"`, выводя пользователю `"Исполнитель · local"` вместо `"Устройство"`. В `ExtraTrackSources.itunesTrack` треки iTunes сохраняются с `source = "spotify"` и `sourceId = "itunes_<id>"`, смешивая метрики и источники.
- **Первопричина:** Отсутствие ветки `"local"` в `catalogSourceLabel` и использование `"spotify"` в качестве контейнера для iTunes.
- **Условия возникновения:** Поиск локального исполнителя в `SearchScreen`.
- **Сценарий воспроизведения:** Найти локального артиста в поиске — в подписи отображается `"Исполнитель · local"`.
- **Последствия для пользователя:** Нерусифицированный технический идентификатор в UI.
- **Подтверждение проблемы кодом или результатами тестирования:** `SearchContent.kt:326-333` vs `CatalogScreens.kt:279`.
- **Рекомендуемый способ исправления:** Добавить `"local" -> "Устройство"` в `catalogSourceLabel` (и при рефакторинге отделить отображаемый ярлык iTunes, не ломая существующий префикс `itunes_`).
- **Риски исправления:** Изменение `source` в `ExtraTrackSources` может затронуть сохранённые ID, поэтому для UX достаточно корректно отображать источник без поломки ID.
- **Необходимые регрессионные тесты:** UI-тест `LiquidSearchContent` с `CatalogArtist(CatalogKey("local", ...))`.

##### SRCH-015
- **Уникальный ID:** `SRCH-015`
- **Название проблемы:** Запросы из знаков препинания (например, `"!!!"`) отбрасывают все онлайн-результаты; буква `'ё'` не сворачивается в поиске по библиотеке, плейлистам и умным плейлистам
- **Категория:** Поиск музыки / Обработка текста и спецсимволов
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchText.kt:105, 158-160`; `SmartSearchRanker.kt:70-71`; `SmartRules.kt:121, 130-131`; `ui/BrandedPlaylistPage.kt:67-68`; `ui/LibraryOverview.kt:275-289, 369`; `LibraryRepository.kt:677`
- **Затронутые классы и функции:** `SmartSearchText`, `SmartSearchRanker`, `SmartPlaylistEngine.select`, `playlistTrackMatches`, `BrandedLibraryOverview`, `LibraryRepository.search`
- **Подробное описание:**
  1. Для запросов из пунктуации (`"!!!"`) `SmartSearchText` возвращает пустой `normalized`, `SmartSearchRanker.evaluate` даёт `score = 0`, и `isRelevant` удаляет всю выдачу.
  2. Локальная фильтрация (`SmartRules.kt:121`, `BrandedPlaylistPage.kt:67-68`, `LibraryOverview.kt`, `LibraryRepository.kt:677`) не сворачивает `'ё' -> 'е'`, поэтому `"елка"` не находит `"Ёлка"`.
  3. В `BrandedLibraryOverview` счётчик показывает общее `matchingTracks.size`, хотя рендерится `take(100)`.
- **Первопричина:** Отсутствие fallback на `compatible` при пустой буквенно-цифровой нормализации и разнобой локальных фильтров с `'ё'`.
- **Условия возникновения:** Поиск спецсимвольных названий; локальная фильтрация слов с `'ё'`.
- **Сценарий воспроизведения:** Ввести `"!!!"` в поиск → пустой экран; ввести `"елка"` в фильтре плейлиста с треком `"Ёлка"` → 0 совпадений.
- **Последствия для пользователя:** Потеря результатов при спецсимвольных запросах и пропусках буквы `'ё'`.
- **Подтверждение проблемы кодом или результатами тестирования:** `SmartSearchRanker.kt:70-71`, `SmartRules.kt:121`, `BrandedPlaylistPage.kt:67-68`.
- **Рекомендуемый способ исправления:** Отключать/обходить `isRelevant`-сброс при `normalized.isEmpty()` (опираясь на очищенный `compatible`) и унифицировать `.replace('ё', 'е')` во всех локальных фильтрах.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тесты `SmartSearchRankerTest` на `"!!!"` и `SmartRulesTest` на `"ёлка"`/`"Елка"`.

##### SRCH-016
- **Уникальный ID:** `SRCH-016`
- **Название проблемы:** Кнопка «Показать больше» отображается для разделов из 1–2 элементов, а экран полного раздела поиска не поддерживает пагинацию
- **Категория:** Поиск музыки / UI и пагинация
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/SearchContent.kt:164-177`; `data/LibraryRepository.kt:485`; `ui/state/SearchRequestController.kt:13-163`
- **Затронутые классы и функции:** `LiquidSearchContent`, `LibraryRepository.searchEverywhere`, `SearchRequestController`
- **Подробное описание:** `SearchContent.kt:169` рисует `"Показать больше"` всегда при `results.isNotEmpty()`, даже если число элементов не превышает `section.previewSize`. При этом `LibraryRepository.kt:485` загружает только 1 страницу результатов, отбрасывая курсор `SearchPage.next`, и экран `SEARCH_RESULTS` не умеет догружать следующие страницы.
- **Первопричина:** Отсутствие условия `results.size > section.previewSize` и пагинации по `SearchPage.next`.
- **Условия возникновения:** Поиск с 1–3 результатами в разделе; желание пролистать глубже первой страницы.
- **Сценарий воспроизведения:** Найти редкого артиста (1 элемент в секции) → нажать «Показать больше» → открывается экран с тем же единственным элементом.
- **Последствия для пользователя:** Вводящая в заблуждение кнопка «Показать больше» и ограничение выдачи 1-й страницей.
- **Подтверждение проблемы кодом или результатами тестирования:** `SearchContent.kt:166-172` и `LibraryRepository.kt:485`.
- **Рекомендуемый способ исправления:** Показывать «Показать больше» только при `results.size > section.previewSize` (или наличии `next`); опционально добавить дозагрузку по `SearchPage.next` в `SEARCH_RESULTS`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** UI-тест `SearchContent`: при `results.size <= previewSize` кнопка «Показать больше» не отображается.

#### Вероятные дефекты (`SRCH`: 2)

##### SRCH-012
- **Уникальный ID:** `SRCH-012`
- **Название проблемы:** Пропуски кросс-источниковой и внутри-источниковой дедупликации треков в поиске
- **Категория:** Поиск музыки / Дедупликация
- **Приоритет:** `P2`
- **Статус подтверждения:** Вероятный дефект *(уточнено при верификации 9B: эвристики видны в коде, фактическая частота дублей зависит от живой выдачи провайдеров)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt:199-238`
- **Затронутые классы и функции:** `SmartSearchRanker.uniqueHits`
- **Подробное описание:** `uniqueHits` объединяет треки только при точном равенстве `profile(title).normalized` и `profile(artist).normalized`, `durationMs > 0` (разница `<= 2000` мс) и `candidate.source != track.source`. На практике YouTube-треки с `" - Topic"` или `"Artist - Title (Official Audio)"`, перезаливы внутри одного источника и треки без `durationMs` (часть LMusic/Hitmos) не склеиваются.
- **Первопричина:** Жёсткое сравнение сырых нормализованных строк вместо нормализации уровня `RiffTrackIdentity`/`CatalogMatcher` и запрет внутри-источникового слияния.
- **Условия возникновения:** Поиск популярного трека, присутствующего у нескольких провайдеров с разными декоративными суффиксами.
- **Сценарий воспроизведения:** Найти `"Aurora - Runaway"` при наличии `"Aurora - Topic"` на YouTube и `"Aurora"` на SoundCloud — отображаются дублирующиеся карточки.
- **Последствия для пользователя:** Замусоренная выдача поиска повторяющимися карточками.
- **Подтверждение проблемы кодом или результатами тестирования:** `SmartSearchRanker.kt:213, 217-227`.
- **Рекомендуемый способ исправления:** Нормализовать `" - Topic"` и встроенный префикс `"Artist - Title"` в `uniqueHits`, сохраняя разделение версий (`remix`, `acoustic`, `live`).
- **Риски исправления:** Нельзя склеивать разные издания (проверяется тестом `matchingRecordingsCarryLyricEvidenceWithoutMergingDifferentEditions`).
- **Необходимые регрессионные тесты:** Тест `SmartSearchRankerTest`: `"Artist - Song (Official Audio)"` (`"Artist - Topic"`) и `"Song"` (`"Artist"`) сливаются, а `"Song (Acoustic)"` остаётся отдельным.

##### SRCH-013
- **Уникальный ID:** `SRCH-013`
- **Название проблемы:** При поиске исполнителя или альбома трек с совпадающим названием может вытеснить официального артиста/альбом из «Лучшего результата»
- **Категория:** Поиск музыки / Ранжирование
- **Приоритет:** `P2`
- **Статус подтверждения:** Вероятный дефект *(уточнено при верификации 9B: зависит от наличия трека-омонима у провайдеров)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SmartSearchRanker.kt:50-65, 249-258`
- **Затронутые классы и функции:** `SmartSearchRanker.rank`, `SmartSearchRanker.reliability`
- **Подробное описание:** При точном совпадении (`score == 1000`) следующим ключом сортировки выступает `reliability`: для `CatalogArtist(verified = true)` он равен `3`, для `CatalogAlbum` — `2`, а для SoundCloud-трека с `policy = ALLOW` — `4` (для локального трека — `5`). Трек-омоним вытесняет подтверждённого артиста из блока «Лучший результат».
- **Первопричина:** Смешение шкалы аудиодоступности треков со шкалой верификации сущностей каталога поверх равенства `score == 1000`.
- **Условия возникновения:** Поиск исполнителя или альбома при наличии трека с точно таким же названием.
- **Сценарий воспроизведения:** Найти артиста, в честь которого существует SoundCloud-трек с `policy = ALLOW` — трек (`reliability = 4`) обгоняет `CatalogArtist` (`reliability = 3`).
- **Последствия для пользователя:** В блоке «Лучший результат» показывается посторонний трек вместо страницы артиста.
- **Подтверждение проблемы кодом или результатами тестирования:** `SmartSearchRanker.kt:58-63, 249-258`.
- **Рекомендуемый способ исправления:** Не давать аудио-надёжности треков обгонять верифицированного `CatalogArtist` при точном совпадении имени исполнителя.
- **Риски исправления:** Сохранить контракт `MusicSearchTest.kt:30-37` для запросов названий песен.
- **Необходимые регрессионные тесты:** Тест `SmartSearchRankerTest` на запрос `"Miyagi"` с `CatalogArtist(verified = true)` против `Recording(policy = ALLOW)`.

#### Предложения по улучшению (`SRCH`: 3)

##### SRCH-017
- **Уникальный ID:** `SRCH-017`
- **Название проблемы:** Отсутствует скачивание альбома целиком и сохранение альбома в библиотеку на `AlbumScreen`; поиск YouTube Music игнорирует видеоверсии/лайвы/ремиксы
- **Категория:** Поиск и каталоги / Продуктовая полнота
- **Приоритет:** `P4` *(реклассифицировано при верификации 9B с `P3`: отсутствующая функциональность / продуктовый выбор)*
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/CatalogScreens.kt:238-252`; `data/Sources.kt:481`
- **Затронутые классы и функции:** `AlbumScreen`, `CatalogPlaybackButtons`, `InnerTubeClient.searchMusicPage`
- **Подробное описание:** На `AlbumScreen` отсутствуют групповые действия «Скачать альбом» и «Сохранить альбом в библиотеку», а `InnerTubeClient.searchMusicPage` для треков всегда передаёт фильтр `Songs`, отсекая лайв-версии, каверы и неофициальные ремиксы, существующие на YouTube только как видео.
- **Первопричина:** Отсутствие групповых кнопок на экране альбома и жёсткий `params` фильтр в `searchMusicPage`.
- **Условия возникновения:** Просмотр альбома в `AlbumScreen`; поиск редких live/remix/sped-up версий на YouTube.
- **Сценарий воспроизведения:** Открыть альбом — нет кнопки «Скачать всё»; поискать неофициальный ремикс с YouTube — не попадает в выдачу `Songs`.
- **Последствия для пользователя:** Приходится скачивать треки альбома поштучно; не находятся видео-эксклюзивные версии треков.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogScreens.kt:238-252` и `Sources.kt:481`.
- **Рекомендуемый способ исправления:** Добавить кнопку скачивания/сохранения альбома (через `Downloads.enqueueAll` из `DL-009`) и опциональный добор видео-полки YouTube с пониженным приоритетом относительно студийных `Songs`.
- **Риски исправления:** Следить, чтобы видеоклипы не вытесняли официальные студийные треки в выдаче.
- **Необходимые регрессионные тесты:** UI-тест `AlbumScreen` на кнопку группового скачивания и тест ранжирования видео vs `Songs`.

##### SRCH-018
- **Уникальный ID:** `SRCH-018`
- **Название проблемы:** Дисбаланс таймаутов и бюджетов при резолве каталога (`CatalogMatcher`), пропущенный cooldown для Deezer и ложное предупреждение о недоступности при холодном старте SoundCloud
- **Категория:** Поиск и каталоги / Таймауты, квоты и отказоустойчивость
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt:132-166`; `ui/state/ConnectionsViewModel.kt:344-365`; `data/SearchProviderBudget.kt:22-27`; `ExtraTrackSources.kt:49-50`; `LibraryRepository.kt:465-467`; `CatalogProviders.kt:93-127, 195`
- **Затронутые классы и функции:** `CatalogMatcher.resolve`, `ConnectionsViewModel.playCatalogTrack`, `SearchProviderBudget.request`, `SpotifyCatalog.pages`, `YandexCatalog.readPlaylist`
- **Подробное описание:**
  1. `CatalogMatcher.resolve` при `429` от SoundCloud прерывает цикл на `line 158`, не доходя до YouTube, и не делит бюджет 20с между провайдерами.
  2. `SearchProviderBudget` ставит cooldown только по HTTP `429/503`, игнорируя `QuotaException` Deezer с HTTP 200.
  3. Бюджет поисковой пробы `4_000` мс меньше 12-секундного холодного скрапинга `client_id` SoundCloud.
  4. Открытие коллекции > 1000 треков в `CatalogBrowser` падает вместо показа первых 500–1000 треков.
- **Первопричина:** Жёсткие таймауты и обработка квот только по HTTP-статусам.
- **Условия возникновения:** 429 на SoundCloud в `CatalogBrowser`, квота Deezer, холодный старт на поиске, коллекции > 1000 треков.
- **Сценарий воспроизведения:** Запустить трек из `CatalogBrowser` при 429 на SoundCloud — не пробует YouTube и сразу падает.
- **Последствия для пользователя:** Лишние отказы запуска и предупреждения о недоступности источников.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogMatcher.kt:134, 158`, `SearchProviderBudget.kt:23`, `CatalogProviders.kt:126, 195`.
- **Рекомендуемый способ исправления:** Продолжать перебор к YouTube при 429 SoundCloud, распознавать JSON `QuotaException` Deezer и разрешить частичное чтение крупных коллекций в `CatalogBrowser`.
- **Риски исправления:** Обновление тестов `CatalogImportControllerTest` / `CatalogMatcherRegressionTest`.
- **Необходимые регрессионные тесты:** Тест `CatalogMatcher.resolve` с 429 на SoundCloud и успешным fallback на YouTube.

##### SRCH-019
- **Уникальный ID:** `SRCH-019`
- **Название проблемы:** Избыточные поштучные публикации результатов проб (`publishAvailableSearchHits`) и повторные пересортировки `ranker.rank(hits)` *(скорректировано: ветка `"all"` в `MusicCatalogRepository.search` активно используется из `WelcomeViewModel.kt:183`)*
- **Категория:** Поиск музыки / Архитектура и оптимизация *(пересечение с `PERF-010`)*
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/SearchRequestController.kt:125-132`; `data/MusicSearch.kt:84-91`; `ui/BrowseComponents.kt` *(Примечание верификации 9B: `MusicCatalogRepository.search` с `"all"` вызывается в `WelcomeViewModel.kt:183` и НЕ является мёртвым кодом)*
- **Затронутые классы и функции:** `SearchRequestController.request`, `publishAvailableSearchHits`
- **Подробное описание:** `publishAvailableSearchHits` отправляет каждый проверенный трек отдельным вызовом `publish(listOf(...))`, провоцируя серию переранжирований и рекомпозиций экрана поиска на каждую пробу. Дополнительно в `BrowseComponents.kt` `SearchHistoryRow` дублирует аналогичный компонент из `SearchContent.kt`. *(Детальный анализ `SearchRankingCache(384)` и $O(N \log N)$ переранжирований вынесен в `PERF-010`.)*
- **Первопричина:** Отсутствие группировки результатов фазы `probe` перед отправкой в `SearchRequestController`.
- **Условия возникновения:** Любой онлайн-поиск с несколькими источниками.
- **Сценарий воспроизведения:** Выполнить поиск — до 8 мелких батчей проб вызывают последовательные перестроения выдачи.
- **Последствия для пользователя:** Незначительные лишние перестроения списка во время загрузки проб.
- **Подтверждение проблемы кодом или результатами тестирования:** `MusicSearch.kt:85, 87, 90`, `SearchRequestController.kt:127`.
- **Рекомендуемый способ исправления:** Батчить мелкие результаты проб в окне 80–120 мс (сохраняя мгновенный первый отклик) и не удалять ветки `"all"` в `MusicCatalogRepository.search` (используются в `WelcomeViewModel.kt:183`).
- **Риски исправления:** Сохранить прохождение `SearchRequestControllerTest.fastSourcesPublishBeforeSlowSourcesAndTheirResultsSurviveFailure`.
- **Необходимые регрессионные тесты:** `SearchRequestControllerTest`, `MusicSearchTest`.

### 6.4. Источники музыки и система скачивания (`DL-001`..`DL-014` — 14 проблем)

#### Подтверждённые баги (`DL`: 12)

##### DL-001
- **Уникальный ID:** `DL-001`
- **Название проблемы:** Скачивание треков YouTube, Spotify/iTunes, Deezer, VK и Яндекс Музыки ограничено поиском в SoundCloud и не вызывает `InnerTubeClient`
- **Категория:** Источники и скачивание / Логика резолвинга скачивания *(в связке с `NEW-B-002`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:294-389` (`resolveDownload`); `ExtraTrackSources.kt:57-60` (`catalogueAudioSources`)
- **Затронутые классы и функции:** `LibraryRepository.resolveDownload`, `downloadWithCandidates`, `resolveForDownload`, `InnerTubeClient.resolve`, `catalogueAudioSources`
- **Подробное описание:** При воспроизведении каталожных треков и fallback метод `playbackResolutionAttempts` ищет аудио через YouTube и SoundCloud. Но при скачивании (`resolveDownload`, строки `331-387`) для всех `needsMatch`-треков выполняется поиск **исключительно** через `soundCloud.search(query)` и `trySoundCloud(...)`. `youtube.resolve` и `youtube.search` не вызываются никогда (YouTube-поток используется только при случайном попадании в `streams.fresh(...)` после недавнего воспроизведения).
- **Первопричина:** Безусловное отключение `youtubei/v1/player` и YouTube-поиска в `resolveDownload` (зафиксированное в `GuestDownloadTest`) без fallback на YouTube при промахе SoundCloud.
- **Условия возникновения:** Попытка скачать любой трек YouTube (отсутствующий на SoundCloud) или каталожный трек Spotify/iTunes/Deezer/VK/Яндекс без предварительного воспроизведения при отсутствии копии на SoundCloud.
- **Сценарий воспроизведения:**
  1. Найти в поиске YouTube/Spotify/Deezer композицию, которой нет на SoundCloud, не воспроизводя её.
  2. Нажать «Скачать для офлайн» или «Сохранить аудиофайл (M4A)».
  3. Загрузка падает с «Для этой записи нет доступного аудио для скачивания», хотя онлайн-воспроизведение работает через YouTube.
- **Последствия для пользователя:** Значительная часть каталога YouTube, Spotify/iTunes и Deezer не скачивается вообще; в связке с `NEW-B-002` проваленные треки загрязняют «Мою библиотеку».
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:338-387` и `GuestDownloadTest.kt:128-134, 280-289`.
- **Рекомендуемый способ исправления:** Добавить управляемый YouTube fallback (`youtube.resolve` для `youtube` и `youtube.search` + `CatalogMatcher` для каталожных источников) после неуспешного SoundCloud в рамках выделенного бюджета `DownloadResolution`.
- **Риски исправления:** Потребует обновления контракта `GuestDownloadTest` и контроля квот YouTube/длительности трека.
- **Необходимые регрессионные тесты:** Тест `resolveForDownload` для YouTube-трека и Deezer/Spotify-трека с пустым SoundCloud и успешным fallback на `InnerTubeClient.resolve`.

##### DL-002
- **Уникальный ID:** `DL-002`
- **Название проблемы:** `DownloadStorage.prepareHls` удаляет все скачанные сегменты HLS при каждой повторной резолюции из-за включения подписанного URL/манифеста в `HLS_REVISION`
- **Категория:** Система скачивания / Кэширование и докачка HLS
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/DownloadStorage.kt:184-199`; `TrackDownloadWorker.kt:71, 134-139`
- **Затронутые классы и функции:** `DownloadStorage.hlsPackage`, `DownloadStorage.prepareHls`, `DownloadStorage.completeHls`, `TrackDownloadWorker.doWork`
- **Подробное описание:** `hlsPackage()` вычисляет `HLS_REVISION` как `SHA-256(rootUrl + "\n" + manifest.url + "\n" + resolvedText)`. Поскольку подписанные URL SoundCloud/VK и строки сегментов `.m3u8` содержат свежие токены (`Policy`/`Signature`/`Key-Pair-Id`) при каждом `resolve()`, любая пауза/ретрай/потеря сети меняет `revision`. `prepareHls` видит несовпадение и вызывает `remove(id)`, стирая все уже загруженные сегменты из `SimpleCache`.
- **Первопричина:** Хэширование сырых подписанных URL и текста манифеста вместо нормализованного состава сегментов (`mediaIdentity` + смещения/длины).
- **Условия возникновения:** Пауза, потеря сети, смена сети или ретрай во время загрузки любого HLS-трека (SoundCloud HQ, VK HLS).
- **Сценарий воспроизведения:** Начать загрузку HLS-трека SoundCloud → прервать сеть на 70% → возобновить — `prepareHls` вызывает `remove(id)` и скачивает трек с 0%.
- **Последствия для пользователя:** Неработающая докачка HLS-треков, перерасход трафика и срыв длинных загрузок за лимит попыток.
- **Подтверждение проблемы кодом или результатами тестирования:** `DownloadStorage.kt:185-199` (и `DownloadStorageTest.kt:162, 200`, где в тесте передавался фиктивный одинаковый `?Signature=old`).
- **Рекомендуемый способ исправления:** Вычислять `HLS_REVISION` на основе `mediaIdentity(manifest.url)` + нормализованных сегментов и `durationUs` без ephemeral query-подписей, обновляя при совпадении только байты манифеста в кэше.
- **Риски исправления:** Повреждённые сегменты продолжат очищаться при провале `verifyAudio` (`TrackDownloadWorker.kt:155-159`).
- **Необходимые регрессионные тесты:** Тест `DownloadStorageTest`: повторная резолюция HLS с новыми `Policy`/`Signature` сохраняет ранее скачанные сегменты.

##### DL-003
- **Уникальный ID:** `DL-003`
- **Название проблемы:** `PlaybackService.onPlayerError` перезаписывает статус `complete` на `failed` в `offline_downloads` при любой ошибке воспроизведения `OfflineAsset`
- **Категория:** Система скачивания / Воспроизведение офлайн / Целостность состояния загрузок
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:451-457`; `data/Models.kt:303-304`; `ui/DownloadsScreen.kt:44, 74`
- **Затронутые классы и функции:** `PlaybackService`, `LibraryDao.downloadState`, `DownloadCard`
- **Подробное описание:** При любой `PlaybackException` на элементе с `OfflineAsset` `PlaybackService.kt:451-457` безусловно переводит запись в `offline_downloads` в `state = "failed"` (даже при временном сбое `AudioTrack` при переключении Bluetooth, занятости `MediaCodec`, сбое `AudioFocus` или crossfade), хотя файл в `SimpleCache` полностью цел.
- **Первопричина:** Отсутствие различения повреждения/отсутствия файла в `SimpleCache` и временных аппаратных/системных ошибок `ExoPlayer`.
- **Условия возникновения:** Любая `PlaybackException` во время воспроизведения скачанного трека (`OfflineAsset`).
- **Сценарий воспроизведения:** Воспроизводить скачанный трек → спровоцировать сбой `AudioSink`/`AudioTrack` → статус в БД меняется с `complete` на `failed`, карточка в `DownloadsScreen` блокируется.
- **Последствия для пользователя:** Ложная потеря офлайн-доступа к уже скачанным и проверенным трекам.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:451-457` и `Models.kt:303-304`.
- **Рекомендуемый способ исправления:** Переводить `offline_downloads` в `failed` только после подтверждения отсутствия или повреждения данных в `SimpleCache` (`downloads.storage` / `UnrecognizedInputFormatException` / `CacheDataSourceException`), а при аппаратных ошибках только сообщать ошибку плеера.
- **Риски исправления:** Сохранить корректную детекцию реально повреждённого кэша по цепочке `cause`.
- **Необходимые регрессионные тесты:** Тест `PlaybackService`: ошибка `AudioSink` на `OfflineAsset` не меняет `state = "complete"` в Room; отсутствие кэш-файла переводит в `failed`.

##### DL-004
- **Уникальный ID:** `DL-004`
- **Название проблемы:** Отсутствие инвалидации `StreamCache` при ошибке 401/403 во время скачивания по ранее сохранённому YouTube URL
- **Категория:** Система скачивания / Обработка истёкших ссылок
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:384-387`; `downloads/TrackDownloadWorker.kt:211-222`; `downloads/DownloadKeys.kt:40-45`
- **Затронутые классы и функции:** `LibraryRepository.resolveDownload`, `StreamCache.invalidate`, `TrackDownloadWorker.doWork`, `downloadCanRetry`
- **Подробное описание:** При промахе SoundCloud `resolveDownload` берёт URL из `streams.fresh(...)`. Если CDN (`googlevideo.com`) отвечает 401/403 (`MediaAccessFailure`), `TrackDownloadWorker` планирует `Result.retry()` (`downloadCanRetry(0, 403) == true`), но `streams.invalidate(key)` не вызывается. Через 30 секунд ретрай снова берёт тот же протухший URL из `streams.fresh(...)` (у YouTube `expire` ~6 часов), получает 403 повторно и на `attempt == 1` окончательно падает.
- **Первопричина:** Отсутствие вызова `streams.invalidate(key)` при неуспешном `offer(cached)` в `resolveDownload`.
- **Условия возникновения:** Загрузка через закэшированный в `StreamCache` поток, когда CDN возвращает 401/403 до истечения локального `expiresAt`.
- **Сценарий воспроизведения:** Воспроизвести YouTube-трек → поставить на скачивание → получить 403 от CDN → ретрай использует ту же ссылку и окончательно проваливается.
- **Последствия для пользователя:** Автоматический retry на 401/403 из `DownloadKeys.kt:42` не работает с `StreamCache`.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:384-387` и `StreamCache.kt:26-28`.
- **Рекомендуемый способ исправления:** Вызывать `streams.invalidate(key)` при провале `offer(cached)` с HTTP 401/403/404/410 и при наличии `youtube.resolve` запрашивать свежую ссылку.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест в `GuestDownloadTest`: при `MediaAccessFailure(403)` на `offer(cached)` запись в `StreamCache` инвалидируется.

##### DL-005
- **Уникальный ID:** `DL-005`
- **Название проблемы:** Проблемы получения прямых аудиопотоков YouTube (`InnerTubeClient.resolve`) из-за несогласованного `User-Agent`, устаревшего клиента и отсутствия разбора `signatureCipher`/`poToken`
- **Категория:** Источники музыки / YouTube
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:129-134, 460-463, 647-666`; `MediaUrlPolicy.kt:108, 162-167`; `MediaHttp.kt:91`
- **Затронутые классы и функции:** `InnerTubeClient.resolve`, `InnerTubeClient.context`, `MusicNetwork.post`, `MediaPolicyInterceptor`
- **Подробное описание:**
  1. `InnerTubeClient.resolve` запрашивает `/youtubei/v1/player` как `ANDROID_MUSIC` (`7.27.52`, SDK 30), но `MusicNetwork.post` и `MediaPolicyInterceptor` отправляют десктопный `User-Agent` `Windows NT 10.0; Chrome/131` и `Referer: https://music.youtube.com/` на `googlevideo.com`.
  2. Отсутствуют `visitorData`, `poToken` и `signatureTimestamp`.
  3. Фильтрация форматов принимает только готовые `url` в `adaptiveFormats`, игнорируя `signatureCipher`/`cipher`, muxed `formats` и резервные клиенты (`ANDROID_VR`, `IOS`, `TVHTML5_SIMPLY_EMBEDDED_PLAYER`).
- **Первопричина:** Упрощённый одиночный клиент InnerTube с общим веб-профилем заголовков `MediaUrlPolicy.USER_AGENT`.
- **Условия возникновения:** Обращение к YouTube `/youtubei/v1/player` при воспроизведении или скачивании.
- **Сценарий воспроизведения:** Запрос к YouTube-треку возвращает `LOGIN_REQUIRED` ("Sign in to confirm you're not a bot") или 403/троттлинг на `googlevideo.com`.
- **Последствия для пользователя:** Высокая частота отказов `YouTubeGuestAudioUnavailable` и 403 на аудиопотоках YouTube.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:460-463, 647-666` и `MediaUrlPolicy.kt:108, 164`.
- **Рекомендуемый способ исправления:** Согласовать `User-Agent`/`Referer` с конкретным InnerTube-клиентом, получать `visitorData`, добавить каскад резервных клиентских профилей (`ANDROID_VR` / `IOS` / embed) до отказа `YouTubeGuestAudioUnavailable`.
- **Риски исправления:** Сохранить соответствие `MediaUrlPolicy` и защиту от утечек токенов; требует интеграционной проверки на живом YouTube.
- **Необходимые регрессионные тесты:** Контрактные тесты выбора `User-Agent`/`Referer` и каскада клиентов в `InnerTubeClient.resolve`.

##### DL-006
- **Уникальный ID:** `DL-006`
- **Название проблемы:** Проверка длительности MP3 Яндекс Музыки (`probeYandexMp3Duration`) срывается на треках с ID3v2-тегом/обложкой > 64 КБ; гостевой путь `/download-info` не подписывает запрос
- **Категория:** Источники музыки / Яндекс Музыка
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:86-107`; `Mp3StreamDuration.kt:14-45`; `CatalogProviders.kt:150-167`; `ProviderConnections.kt:396-400`
- **Затронутые классы и функции:** `MusicNetwork.probeYandexMp3Duration`, `mp3StreamDurationMs`, `YandexCatalog.resolve`, `ProviderConnections.getGuestYandexTrack`
- **Подробное описание:**
  1. `probeYandexMp3Duration` запрашивает `Range: bytes=0-65535` (`MP3_DURATION_PROBE_BYTES = 64 KB`). Для любого MP3 с встроенной ID3v2-обложкой > 64 КБ `Mp3Extractor` упирается в EOF до первого MPEG-фрейма, возвращает `null`, и полный трек Яндекса отклоняется как «неполный».
  2. Гостевая ветка `YandexCatalog.resolve` (`CatalogProviders.kt:154`) вызывает `getGuestYandexTrack("tracks/$id/download-info")` без параметров подписи `YandexDownloadInfo.parameters` и без заголовка `X-Yandex-Music-Client`.
- **Первопричина:** Фиксированное чтение первых 64 КБ вместо пропуска заголовка ID3v2 и пропуск параметров подписи в гостевом пути `YandexCatalog.resolve`.
- **Условия возникновения:** MP3-трек Яндекс Музыки с ID3v2-тегом > 64 КБ; гостевой резолв трека Яндекса.
- **Сценарий воспроизведения:** Запустить MP3-трек Яндекса с обложкой ~100 КБ — `mp3StreamDurationMs` возвращает `null`, вызывая ложный fallback на SoundCloud.
- **Последствия для пользователя:** Легитимные 320/192 kbps треки Яндекса отклоняются и подменяются поиском в SoundCloud/YouTube.
- **Подтверждение проблемы кодом или результатами тестирования:** `Mp3StreamDuration.kt:14, 20-25`, `Sources.kt:89`, `CatalogProviders.kt:153-155`.
- **Рекомендуемый способ исправления:** Читать первые 10 байт ID3v2 для расчёта точного `tagSize` (с безопасным потолком до 2 МБ) и делать `Range` со смещением `10 + tagSize`; передавать `YandexDownloadInfo.parameters` в гостевой путь (если применимо к гостевому эндпоинту).
- **Риски исправления:** Предусмотреть fallback на поточное чтение с лимитом 2 МБ при ответе `200` без поддержки `Range`.
- **Необходимые регрессионные тесты:** Тест `mp3StreamDurationMs` на MP3-фикстуре с ID3v2-тегом 128 КБ.

##### DL-007
- **Уникальный ID:** `DL-007`
- **Название проблемы:** Верификация `TrackDownloadWorker` замораживает прогресс на `<99%`/`1%` и провоцирует 4-кратную перезагрузку при расхождении метаданных длительности *(пересечение с `PERF-001` по `MainLooper`)*
- **Категория:** Система скачивания / Верификация аудио *(декодирование на `MainLooper` закреплено за `PERF-001`)*
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:116-121, 153-160`; `DownloadPolicy.kt:181-195`; `DownloadStorage.kt:239-286`
- **Затронутые классы и функции:** `TrackDownloadWorker.doWork`, `DownloadStorage.verifyAudio`, `downloadRetry`
- **Подробное описание:**
  1. Перед длительной верификацией `verifyAudio` `TrackDownloadWorker` не отправляет финальный прогресс в Room: если файл скачался по быстрому Wi-Fi быстрее 750 мс, UI замирает на **`1%`** (или на последнем `<99%` тике) на всё время проверки.
  2. При детерминированном несовпадении длительности (`audioDurationDefect`) `TrackDownloadWorker` (`155-159`) удаляет файл и оборачивает ошибку в `InvalidDownloadedAudio`, для которого `downloadRetry` (`DownloadPolicy.kt:188`) возвращает `true` — воркер **4 раза подряд** скачивает и удаляет один и тот же файл. *(Декодирование PCM на `MainLooper` отнесено к `PERF-001`.)*
- **Первопричина:** Отсутствие обновления `percent = 99f` перед `verifyAudio` и смешивание детерминированного дефекта длительности с транзиентным сбоем в `InvalidDownloadedAudio`.
- **Условия возникновения:** Быстрая загрузка `<750ms` или загрузка трека с расхождением длительности > 5%.
- **Сценарий воспроизведения:** Скачать трек за 300 мс → прогресс висит на `1%` всю проверку; скачать трек с расхождением длительности → скачивается и удаляется 4 раза.
- **Последствия для пользователя:** Зависание отображения прогресса на 1%/99%, перерасход трафика и батареи.
- **Подтверждение проблемы кодом или результатами тестирования:** `TrackDownloadWorker.kt:116-121, 153-160`, `DownloadPolicy.kt:188`.
- **Рекомендуемый способ исправления:** Записывать финальные `bytes` / `99%` перед `verifyAudio`; не ретраить тот же URL при `audioDurationDefect` (пробовать следующего кандидата или завершать с ошибкой).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `TrackDownloadWorker`: отсутствие повторных ретраев одного URL при `audioDurationDefect` и фиксация прогресса перед `verifyAudio`.

##### DL-008
- **Уникальный ID:** `DL-008`
- **Название проблемы:** `ProgressiveDownloadHttp` отклоняет `206 Partial Content` при начальной загрузке с `bytes=0-` без сильного валидатора и имеет гонку при отмене `followUp`
- **Категория:** Система скачивания / HTTP Range
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/ProgressiveDownloadHttp.kt:51-56, 75-76, 127-130, 206-212`
- **Затронутые классы и функции:** `ProgressiveDownloadHttp.intercept`, `joinRanges`, `responseValidator`
- **Подробное описание:** При `start == 0L`, если CDN отдаёт на `Range: bytes=0-` чанковый `206` ответ без сильного `ETag` (или `Last-Modified` < 60с от `Date`), `responseValidator` возвращает `null` и строка `55` обрывает загрузку исключением. Дополнительно поля `followUp` и `response` не `@Volatile` и читаются из потока отмены `close()` без синхронизации.
- **Первопричина:** Требование сильного валидатора для начального запроса `start == 0L` и несинхронизированные поля отмены.
- **Условия возникновения:** Чанковая отдача `206` с CDN (`googlevideo.com` и др.) без сильного `ETag` или отмена во время `advance()`.
- **Сценарий воспроизведения:** Получить `206 Content-Range: bytes 0-524287/3000000` без `ETag` — загрузка падает на первом чанке.
- **Последствия для пользователя:** Отказ скачивания с CDN, отдающих чанки без сильного `ETag`.
- **Подтверждение проблемы кодом или результатами тестирования:** `ProgressiveDownloadHttp.kt:55, 75-76, 127-130`.
- **Рекомендуемый способ исправления:** Разрешать продолжение единой сессии при `start == 0L` (запрещая без валидатора только resume `start > 0L`) и сделать `followUp`/`response` `@Volatile` (или под lock).
- **Риски исправления:** Склееные файлы при `start == 0L` всё равно проверяются в `verifyAudio`.
- **Необходимые регрессионные тесты:** Тест `ProgressiveDownloadHttpTest` на чанковый `206` с `bytes=0-` без `ETag`/`Last-Modified`.

##### DL-009
- **Уникальный ID:** `DL-009`
- **Название проблемы:** Массовое скачивание запускает до 20 параллельных `TrackDownloadWorker`, 18 из которых простаивают на `Semaphore(2)` и расходуют лимит времени выполнения `JobScheduler` *(включает `forEach`-очереди из `SRCH-010`)*
- **Категория:** Система скачивания / Конкурентность и массовые загрузки
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt:45, 80-90`; `TrackDownloadWorker.kt:44, 199-206`; `DownloadGate.kt:16-17`; `ui/LibraryScreen.kt:90, 131, 169`; `ui/HomeScreen.kt:55`
- **Затронутые классы и функции:** `Downloads.slots`, `TrackDownloadWorker.doWork`, `downloadGate`, `DownloadsViewModel.download`, `LibraryScreen`, `HomeScreen`
- **Подробное описание:** Нажатие «Скачать все» в плейлисте/любимых/миксе делает `downloadable.forEach { downloadsModel.download(it) }`, порождая до сотен корутин и `OneTimeWorkRequest`. `WorkManager` одновременно запускает до 20 воркеров, но `slots = Semaphore(2)` пускает только 2. Остальные 18 запущенных воркеров `RUNNING` впустую сжигают 10-минутный лимит `JobScheduler` (`STOP_REASON_TIMEOUT`) до получения слота, а при офлайне UI получает до N дублирующих сообщений об ошибке.
- **Первопричина:** Ограничение параллелизма семафором внутри уже запущенных `Worker`-ов вместо координации очереди до запуска воркеров и отсутствие `enqueueAll(tracks)`.
- **Условия возникновения:** Массовое скачивание плейлиста/библиотеки от 10–20 и более треков.
- **Сценарий воспроизведения:** Скачать плейлист из 50 длинных треков — 18 ожидающих воркеров принудительно отменяются по таймауту 10 минут.
- **Последствия для пользователя:** Прерывания массовых скачиваний, перерасход ресурсов `WorkManager` и спам ошибками в UI.
- **Подтверждение проблемы кодом или результатами тестирования:** `Downloads.kt:45`, `TrackDownloadWorker.kt:44, 199`, `LibraryScreen.kt:90, 131, 169`, `HomeScreen.kt:55`.
- **Рекомендуемый способ исправления:** Добавить пакетный метод `Downloads.enqueueAll(tracks)` (единая проверка офлайна/разрешений) и планировать `WorkManager` очередью/ограниченным пулом без простоя 18 ожидающих `Worker` в `JobScheduler`.
- **Риски исправления:** Провал одного трека в очереди не должен блокировать следующие.
- **Необходимые регрессионные тесты:** Тест массовой постановки 50 треков с проверкой лимита активных воркеров и отсутствия спама ошибок при офлайне.

##### DL-010
- **Уникальный ID:** `DL-010`
- **Название проблемы:** Ошибки выбора качества (`hq` HLS vs `sq` progressive), таймаут холодного получения `client_id` и отсутствие ретрая `client_id` в `SoundCloudClient`
- **Категория:** Источники музыки / SoundCloud
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:155, 165-174, 366-387, 409-412`; `downloads/DownloadStorage.kt:112-120`
- **Затронутые классы и функции:** `SoundCloudClient.scrapeId`, `renditions`, `resolve`, `DownloadStorage.verifyVod`
- **Подробное описание:**
  1. `renditions` при `preferHls = false` ставит `progressive` (128 kbps MP3 `sq`) выше `hls` (256 kbps AAC `hq`), игнорируя настройку `"high"`.
  2. `DownloadStorage.verifyVod` для `"standard"` и `"dataSaver"` сортирует по возрастанию битрейта, отдавая минимальный поток для `"standard"`.
  3. `scrapeId()` качает HTML + до 3 JS-бандлов по 8 МБ в общем `withTimeout(12_000)` на каждый холодный старт без кэширования `clientId`.
  4. `resolve(rendition)` минует `apiJson()` и не сбрасывает/не повторяет `clientId` при `401/403`.
- **Первопричина:** Приоритет протокола над качеством, отсутствие дискового кэша `client_id` и прямой вызов `getWithoutRedirects` в `resolve(rendition)`.
- **Условия возникновения:** Качество `"high"`/`"standard"` на SoundCloud; холодный старт на медленной сети; отзыв `client_id`.
- **Сценарий воспроизведения:** Выбрать качество `"high"` и скачать SoundCloud-трек с `hq` HLS и `sq` progressive — скачивается `sq` 128 kbps.
- **Последствия для пользователя:** Пониженное качество аудио и таймауты холодного старта SoundCloud.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:155, 165-174, 367-382` и `DownloadStorage.kt:116-119`.
- **Рекомендуемый способ исправления:** При `quality == "high"` приоритизировать `hq` перед `sq` (после фикса докачки HLS `DL-002`), кэшировать `clientId` между запусками с retry при `401/403` в `resolve(rendition)`.
- **Риски исправления:** Включать приоритет `hq` HLS строго после исправления `DL-002`.
- **Необходимые регрессионные тесты:** Тесты выбора `hq` HLS при `quality = "high"` и сброса `clientId` при 403 в `resolve(rendition)`.

##### DL-012
- **Уникальный ID:** `DL-012`
- **Название проблемы:** Загрузка и воспроизведение VK-треков после перезапуска теряет `reloadKeys`, не укладывается в 5-секундный лимит пагинации плейлиста и скрывает HTTP 403/429
- **Категория:** Источники музыки / VK Музыка
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/VkPlaylistClient.kt:137-139, 177-203, 427-442, 457-476`; `LibraryRepository.kt:871`; `MediaUrlPolicy.kt:159`
- **Затронутые классы и функции:** `VkPlaylistClient.resolve`, `reloadAudioStream`, `resolveFromPlaylist`, `MediaUrlPolicy`
- **Подробное описание:**
  1. `reloadKeys` живёт только в RAM: после перезапуска `resolveFromPlaylist` перебирает до 25 страниц `al_audio.php` с `offset = 0` под бюджетом `VK_PLAYBACK_BUDGET_MS = 5_000L`, не успевая для треков из конца крупных плейлистов.
  2. `reloadAudioStream` (`434-439`) ловит все `Exception` (включая HTTP 403/429 с `Retry-After`) и возвращает `null`, ломая отложенный retry в `TrackDownloadWorker`.
  3. `MediaUrlPolicy` разрешает только `*.vkuseraudio.net`, отрезая возможные редиректы на другие CDN-домены VK.
- **Первопричина:** Отсутствие сохранения `reloadKeys`/`accessKey`, проглатывание `SourceFailure` в `reloadAudioStream` и узкий allow-list CDN.
- **Условия возникновения:** Запуск/скачивание VK-трека из конца крупного плейлиста после рестарта приложения или при `403/429` от VK.
- **Сценарий воспроизведения:** Импортировать плейлист VK на 200+ треков → перезапустить приложение → скачать 180-й трек — таймаут 5с или потеря `Retry-After`.
- **Последствия для пользователя:** Отказы загрузки/воспроизведения VK после рестарта и игнорирование `Retry-After`.
- **Подтверждение проблемы кодом или результатами тестирования:** `VkPlaylistClient.kt:137-139, 434-439, 457-476` и `LibraryRepository.kt:871`.
- **Рекомендуемый способ исправления:** Пробрасывать `401/403/429` из `reloadAudioStream`, сохранять позицию/`access_key` и уточнить allow-list CDN VK без ослабления SSRF-защиты.
- **Риски исправления:** При кэшировании `reloadKeys` откатываться к `resolveFromPlaylist` при протухании `hash`.
- **Необходимые регрессионные тесты:** Тест `VkPlaylistClient.reloadAudioStream` на проброс 429 с `Retry-After`.

##### DL-013
- **Уникальный ID:** `DL-013`
- **Название проблемы:** Повторный экспорт создаёт дубликаты M4A, `ExportAudioWorker` показывает пользователю сырые `error.message`, а `MediaUrlPolicy` блокирует возможные CDN-редиректы `LMusic`
- **Категория:** Система скачивания / Экспорт аудио / Источники (`LMusic`)
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/AudioFileExporter.kt:62-85, 129-166`; `ExportAudioWorker.kt:50-51`; `Downloads.kt:60-73`; `data/MediaUrlPolicy.kt:158, 193`
- **Затронутые классы и функции:** `AudioFileExporter.export`, `publish`, `ExportAudioWorker.doWork`, `MediaUrlPolicy.sourceFor`
- **Подробное описание:**
  1. После экспорта `reapPublications` удаляет запись из журнала, и повторный экспорт того же трека создаёт дубликат `Artist - Title (1).m4a` в `Music/NeDotify`.
  2. `ExportAudioWorker.kt:51` передаёт сырой `error.message` (например `IOException`) напрямую в уведомление и snackbar.
  3. `MediaUrlPolicy` для `lmusic` допускает только `lmusic.kz/api/stream/[0-9]{1,12}`, блокируя `302` на CDN.
- **Первопричина:** Отсутствие проверки существующего файла в `MediaStore`, отсутствие локализации ошибок экспорта и жёсткий фильтр редиректов `lmusic`.
- **Условия возникновения:** Повторный экспорт M4A; `IOException` при экспорте; CDN-редирект `lmusic.kz`.
- **Сценарий воспроизведения:** Дважды нажать «Сохранить аудиофайл (M4A)» на одном треке — появляются оба файла `.m4a` и `(1).m4a`.
- **Последствия для пользователя:** Дубликаты в папке музыки, английские технические ошибки и хрупкость `LMusic`.
- **Подтверждение проблемы кодом или результатами тестирования:** `AudioFileExporter.kt:64-70, 129-162`, `ExportAudioWorker.kt:50-51`, `MediaUrlPolicy.kt:158, 193`.
- **Рекомендуемый способ исправления:** Проверять наличие файла в `MediaStore` (`OWNER_PACKAGE_NAME`) перед повторным экспортом, маппить ошибки через локализованный helper, уточнить allow-list редиректов `LMusic`.
- **Риски исправления:** Учитывать `SecurityException` в scoped storage при запросе чужих файлов в `MediaStore`.
- **Необходимые регрессионные тесты:** Тест `ExportAudioWorker` на локализацию ошибок и тест повторного экспорта.

#### Вероятные дефекты (`DL`: 1)

##### DL-011
- **Уникальный ID:** `DL-011`
- **Название проблемы:** `CatalogMatcher.artistNames` не разделяет соавторов по `&`/`feat.`/`ft.`, а порог сходства `0.86` отсеивает валидные треки при переносе `feat.`; `SoundCloudClient.parseTrack` сохраняет обложку `-large` (100x100)
- **Категория:** Источники и скачивание / Сопоставление треков (`CatalogMatcher`) / Обложки SoundCloud
- **Приоритет:** `P2`
- **Статус подтверждения:** Вероятный дефект *(часть сопоставления зависит от живых каталогов; отсутствие апгрейда `-large` -> `-t500x500` в `Sources.kt:199` подтверждено кодом)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/CatalogMatcher.kt:20, 52-53, 104-121`; `Sources.kt:194-200` vs `SoundCloudCatalog.kt:34`
- **Затронутые классы и функции:** `CatalogMatcher.artistNames`, `CatalogMatcher.matches`, `SoundCloudClient.parseTrack`
- **Подробное описание:**
  1. `CatalogMatcher.artistNames` (`52-53`) делит исполнителей только по `", "`, игнорируя `&`, `feat.`, `ft.`, из-за чего коэффициент Дайса падает ниже `0.70`, а перенос `(feat. Guest)` из названия в поле `artist` роняет сходство названия ниже `0.86`.
  2. `SoundCloudClient.parseTrack` (`Sources.kt:199`) сохраняет обложку `-large` (100x100) без замены на `-t500x500` (подтверждено кодом в сравнении с `SoundCloudCatalog.kt:34`).
- **Первопричина:** Узкий разделитель `", "` в `artistNames` и пропуск вызова апгрейда URL обложки SoundCloud.
- **Условия возникновения:** Поиск и скачивание коллабораций через SoundCloud fallback; загрузка обложек треков из поиска SoundCloud.
- **Сценарий воспроизведения:** Скачать трек `"Artist" - "Song (feat. Guest)"` при наличии на SoundCloud `"Artist, Guest" - "Song"` — `CatalogMatcher` отклоняет совпадение.
- **Последствия для пользователя:** Ложные отказы скачивания на фитах и мыльные обложки 100x100 у треков SoundCloud.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogMatcher.kt:52-53, 115-121` и `Sources.kt:199`.
- **Рекомендуемый способ исправления:** Использовать `embeddedArtistCollaborators` в `artistNames` с учётом `feat.`-токенов (не ослабляя фильтр `versions`/`remixCredit`) и вызывать `SoundCloudCatalog.artwork` в `Sources.kt:199`.
- **Риски исправления:** Сохранить жёсткую отсечку каверов и ремиксов.
- **Необходимые регрессионные тесты:** Тесты `CatalogMatcherRegressionTest` на `"Song (feat. Guest)"` vs `"Artist, Guest"` + проверка `-t500x500` в `SoundCloudClient`.

#### Предложения по улучшению (`DL`: 1)

##### DL-014
- **Уникальный ID:** `DL-014`
- **Название проблемы:** Неоптимальные детали менеджмента загрузок (частый `StatFs`, сброс `total`/`percent` при `enqueue`, отсутствие уведомления об ошибке, `acceptsAnySource` в `fetchHls`) *(пересечение с `PERF-011` по `StatFs`)*
- **Категория:** Система скачивания / UX и производительность
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:106, 211-223`; `Downloads.kt:183`; `DownloadStorage.kt:142`
- **Затронутые классы и функции:** `TrackDownloadWorker.doWork`, `Downloads.enqueue`, `DownloadStorage.fetchHls`
- **Подробное описание:** `Downloads.enqueue` (`183`) при перезапуске загрузки сбрасывает `total = -1, percent = -1f` до первого чанка; при провале фоновой загрузки уведомление исчезает без оповещения о провале; `DownloadStorage.fetchHls` (`142`) проверяет `acceptsAnySource(url)` вместо привязки к `originSource`. *(Частый `StatFs` детально описан и закреплён в `PERF-011`.)*
- **Первопричина:** Отсутствие сохранения предыдущих метрик прогресса и итоговой нотификации об ошибке.
- **Условия возникновения:** Возобновление паузы/ошибки загрузки; провал фоновой загрузки.
- **Сценарий воспроизведения:** Возобновить загрузку с 50% — прогресс сбрасывается в неопределённый индикатор.
- **Последствия для пользователя:** Мелкие шероховатости UX загрузок.
- **Подтверждение проблемы кодом или результатами тестирования:** `Downloads.kt:183`, `DownloadStorage.kt:142`.
- **Рекомендуемый способ исправления:** Сохранять `old?.total`/`percent` при неизменном источнике, показывать сводное уведомление о провале и передавать `originSource` в `fetchHls`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест на сохранение `percent` при возобновлении и проверку `originSource` в `verifyVod`.

### 6.5. Воспроизведение и аудиодвижок (`PLAY-001`..`PLAY-015` — 15 проблем)

#### Подтверждённые баги (`PLAY`: 12)

##### PLAY-001
- **Уникальный ID:** `PLAY-001`
- **Название проблемы:** Ложный отказ воспроизведения и ошибка при быстром переключении треков (вытеснении `onSetMediaItems`)
- **Категория:** Воспроизведение / Конкурентность / `MediaSession`
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:333-349, 680-720`; `PendingSelectionGate.kt:26-45, 56-63`; `DualDeckPlayer.kt:429-438`; `PlaybackRefusal.kt:19-20`
- **Затронутые классы и функции:** `PlaybackService` (`onSetMediaItems`, `resolveFuture`, `reportRefusal`), `PendingSelectionGate` (`begin`, `fail`, `evaluatePlay`), `DualDeckPlayer.handleSetPlayWhenReady`
- **Подробное описание:** При быстром нажатии на трек B до завершения асинхронной подготовки трека A (`readQueue`/`awaitUiBootstrap`) второй `onSetMediaItems` отменяет `future1`. Однако `resolveFuture` (строки `700` и `714`) безусловно вызывает `selectionGate.fail(future1)`, выставляя `S_A.failed = true`. Когда Media3 следом исполняет оставшийся в очереди контроллера хвостовой `play(A)`, `evaluatePlay` видит `failed == true` и вызывает `onPlaybackRefused("Воспроизведение не начато: звук был прерван...")` + `releaseTemporaryForeground()`.
- **Первопричина:** Отсутствие различия между вытеснением (`requestVersion != selectionVersion`) и реальным сбоем в `selectionGate.fail(future1)` и отсутствие тихого подавления устаревшего `play()`.
- **Условия возникновения:** Быстрый последовательный выбор двух треков/плейлистов до завершения подготовки очереди (на холодном старте или при большой очереди).
- **Сценарий воспроизведения:**
  1. На холодном запуске быстро нажать на трек A, затем через 20–100 мс на трек B.
  2. `future1` отменяется; хвостовой `play(A)` вызывает ложный отказ воспроизведения и Snackbar ошибки, хотя трек B затем играет.
- **Последствия для пользователя:** Ложные сообщения об ошибке при быстром переключении треков и сброс временного foreground на холодном старте.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:698-716`, `PendingSelectionGate.kt:32-44, 56-63` и `SessionGateOrderingTest.failedSetCannotRunItsTrailingPlayOnTheOldPausedItem`.
- **Рекомендуемый способ исправления:** Ввести в `PendingSelectionGate` состояние `Selection.superseded` (отдельно от `failed`) при вытеснении новым `requestVersion`: подавлять устаревший `play()` тихо, без `onPlaybackRefused` и `sendError`.
- **Риски исправления:** Сохранить защиту от возобновления старого трека при реальном провале новой селекции (`SessionGateOrderingTest`).
- **Необходимые регрессионные тесты:** `androidTest` в `SessionGateOrderingTest`: последовательные `setMediaItems(A)+play()` и `setMediaItems(B)+play()` с отменой `A` не вызывают `onPlaybackRefused`.

##### PLAY-002
- **Уникальный ID:** `PLAY-002`
- **Название проблемы:** Утечка ошибки самовосстанавливающегося сбоя на UI (`PlaybackConnection`) до вызова `decks.suppressPlaybackError(true)`
- **Категория:** Воспроизведение / Обработка ошибок / `MediaSession`
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:230-233, 398-399, 444-472`; `DualDeckPlayer.kt:61, 418-423`; `ui/state/PlaybackConnection.kt:55-58, 159-163`
- **Затронутые классы и функции:** `PlaybackService.onCreate`, `Player.Listener.onPlayerError`, `DualDeckPlayer.suppressPlaybackError`, `PlaybackConnection.listener.onPlayerError`
- **Подробное описание:** `MediaSession.Builder(this, sessionPlayer).build()` (`PlaybackService.kt:230`) подписывает внутренний слушатель `MediaSession` **раньше**, чем `PlaybackService` регистрирует свой `Player.Listener` (`line 399`), где вызывается `decks.suppressPlaybackError(true)` (`line 470`). При первой ошибке (`retryCount == 0`) `MediaSession` получает `onPlayerError` до выставления `suppressError = true`, и `PlaybackConnection` показывает пользователю ошибку в Snackbar, хотя трек сразу успешно самовосстанавливается.
- **Первопричина:** Установка `suppressPlaybackError(true)` постфактум во внешнем слушателе, зарегистрированном после `MediaSession`.
- **Условия возникновения:** Любая перехватываемая ошибка с `playWhenReady == true` и `retryCount == 0` (истёкшая ссылка после долгой паузы, обрыв при смене сети).
- **Сценарий воспроизведения:** Поставить онлайн-трек на паузу дольше TTL ссылки → нажать Play → появляется Snackbar «Не удалось воспроизвести трек...», и одновременно трек начинает играть после автовосстановления.
- **Последствия для пользователя:** Ложные сообщения об ошибке при нормальном автоматическом переразрешении ссылок.
- **Подтверждение проблемы кодом или результатами тестирования:** Порядок строк `PlaybackService.kt:230` и `399, 470`, а также `PlaybackConnection.kt:56-58`.
- **Рекомендуемый способ исправления:** Подавлять первичную ошибку внутри `DualDeckPlayer` (до `invalidateState()` для `MediaSession`) через предикат/колбэк до публикации в `MediaSession`.
- **Риски исправления:** Низкие (гарантировать снятие подавления при отказе/отмене retry).
- **Необходимые регрессионные тесты:** `androidTest` с `MediaSession` + `MediaController`: одиночная восстанавливаемая ошибка не триггерит `MediaController.Listener.onPlayerError`, вторая (невосстановимая) — триггерит.

##### PLAY-003
- **Уникальный ID:** `PLAY-003`
- **Название проблемы:** `refreshQueueSources` читает физический `player.playWhenReady` и замораживает воспроизведение при boundary-pause кроссфейда
- **Категория:** Воспроизведение / Кроссфейд / Офлайн-обновление *(пересечение с `ARCH-014`)*
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:620-637`; `DualDeckPlayer.kt:112-115, 260-277, 425-438, 487`
- **Затронутые классы и функции:** `PlaybackService.refreshQueueSources`, `DualDeckPlayer.cancelTransition`, `DualDeckPlayer.getState`
- **Подробное описание:** Во время boundary-pause кроссфейда физический `active` ExoPlayer имеет `player.playWhenReady == false` (`boundaryPaused = true`), тогда как логическое намерение `decks.playWhenReady` (`focusState.requested`) остаётся `true`. Если в это окно запускается `refreshQueueSources` с заменой текущего индекса, строка `621` читает `intent = player.playWhenReady` (`false`), строка `627` вызывает `cancelTransition()` (который возобновляет `active`), а строка `635` ставит `player.playWhenReady = intent` (`false`), замораживая воспроизведение при `decks.playWhenReady == true` в UI.
- **Первопричина:** Чтение физического `player.playWhenReady` вместо логического `decks.playWhenReady` перед `cancelTransition()`.
- **Условия возникновения:** Обновление источников очереди (`refreshQueueSources`) во время `boundaryPaused == true` в конце кроссфейда.
- **Сценарий воспроизведения:** Включить кроссфейд, запустить онлайн-трек с параллельной загрузкой → в момент `boundaryPaused` завершается загрузка текущего трека → музыка замораживается без звука при кнопке «Пауза» в UI.
- **Последствия для пользователя:** Внезапная остановка музыки с рассинхронизацией статуса Play/Pause.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:621, 627, 635` vs `DualDeckPlayer.kt:113-114, 275`.
- **Рекомендуемый способ исправления:** Читать `val intent = decks.playWhenReady` до `cancelTransition()` или вынести обновление источников в метод `DualDeckPlayer`.
- **Риски исправления:** Низкие (`line 640` по-прежнему ставит на паузу при `offline == true`).
- **Необходимые регрессионные тесты:** `androidTest` в `DualDeckRegressionTest`: замена `MediaItem` на активном индексе во время `boundaryPaused` сохраняет воспроизведение.

##### PLAY-004
- **Уникальный ID:** `PLAY-004`
- **Название проблемы:** `LibraryRepository.invalidate(id)` не сбрасывает кэш `VkPlaylistClient.streamCache`
- **Категория:** Воспроизведение / Истечение ссылок / Источники аудио
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:276, 393, 398`; `VkPlaylistClient.kt:181-202`; `player/PlaybackService.kt:477`
- **Затронутые классы и функции:** `LibraryRepository.invalidate`, `LibraryRepository.offline`, `VkPlaylistClient.resolve`, `VkPlaylistClient.streamCache`
- **Подробное описание:** При ошибке воспроизведения `PlaybackService` вызывает `repository.invalidate(id)`, а при переходе в офлайн — `streams.cancelAll()`. Однако `VkPlaylistClient` содержит собственный кэш `streamCache`, который не очищается ни в `invalidate(id)`, ни в `offline(true)`. При 403/протухании VK-ссылки повторный `resolve` возвращает тот же битый URL из `VkPlaylistClient.streamCache`.
- **Первопричина:** Дублирующий кэш потоков внутри `VkPlaylistClient` без методов инвалидации из `LibraryRepository`.
- **Условия возникновения:** Сбой/истечение ссылки VK раньше `expiresAt` (смена IP/сети, отзыв CDN), запускающие самовосстановление плеера.
- **Сценарий воспроизведения:** Запустить VK-трек → спровоцировать 403 на CDN → `PlaybackService` вызывает `invalidate(id)` и `prepare()`, но `VkPlaylistClient` отдаёт ту же битую ссылку.
- **Последствия для пользователя:** Автоматическое восстановление протухших ссылок для VK не работает.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:393, 398` и `VkPlaylistClient.kt:181-202`.
- **Рекомендуемый способ исправления:** Добавить `invalidate(trackId)` и `clearCache()` в `VkPlaylistClient` (или убрать дублирующий кэш в пользу `StreamCache`) и вызывать их из `LibraryRepository.invalidate`/`offline`.
- **Риски исправления:** Проверить `VkPlaylistClientTest` при удалении внутреннего кэша.
- **Необходимые регрессионные тесты:** Unit-тест `LibraryRepository` + `VkPlaylistClient`: после `invalidate(id)` следующий `resolve` делает новый сетевой запрос.

##### PLAY-005
- **Уникальный ID:** `PLAY-005`
- **Название проблемы:** `NeDotifyApp.audioCache` инициализирует `SimpleCache` с лимитом 256 МБ до загрузки `AudioSettingsStore`, преждевременно удаляя кэш сверх 256 МБ
- **Категория:** Воспроизведение / Кэширование потоков / Хранилище
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/NeDotifyApp.kt:60-72`; `player/StreamingCacheEvictor.kt:11-26`; `data/AudioSettingsStore.kt:52-59, 95-112`
- **Затронутые классы и функции:** `NeDotifyApp.audioCache`, `StreamingCacheEvictor`, `AudioSettingsStore`
- **Подробное описание:** `NeDotifyApp.audioCache` передаёт `StreamingCacheEvictor(256L * 1024 * 1024)` в конструктор `SimpleCache`. В конструкторе `SimpleCache` синхронно индексирует файлы на диске и вызывает `onSpanAdded` → `LeastRecentlyUsedCacheEvictor.evictCache`, сразу вытесняя весь кэш сверх 256 МБ **до** того, как асинхронная корутина прочитает из `AudioSettingsStore` выбранный пользователем лимит 512 МБ или 1 ГБ.
- **Первопричина:** Жёсткий стартовый лимит `256 MB` при создании `LeastRecentlyUsedCacheEvictor` до загрузки реальной настройки из DataStore.
- **Условия возникновения:** Лимит кэша потоков 512 МБ / 1 ГБ, накопленный кэш > 256 МБ, холодный перезапуск приложения и старт онлайн-воспроизведения.
- **Сценарий воспроизведения:** Выставить «Кэш потоков = 1 ГБ» → накопить 500 МБ кэша → перезапустить приложение и включить онлайн-трек → ~244 МБ кэша удаляются мгновенно в конструкторе `SimpleCache`.
- **Последствия для пользователя:** Потеря кэша сверх 256 МБ на каждом холодном старте, перерасход трафика и медленный повторный запуск треков.
- **Подтверждение проблемы кодом или результатами тестирования:** `NeDotifyApp.kt:61-68` и анализ байткода `SimpleCache` / `LeastRecentlyUsedCacheEvictor` (`media3-datasource-1.11.1.jar`).
- **Рекомендуемый способ исправления:** До первого `setLimit` из `AudioSettingsStore` использовать безопасный верхний потолок (например, максимальный допустимый лимит `1024 MB`) либо инициализировать `SimpleCache` после получения `cacheLimit` на IO-потоке.
- **Риски исправления:** Низкие: при лимите 64 МБ очистка выполнится сразу при получении `setLimit(64 MB)`.
- **Необходимые регрессионные тесты:** Unit-тест `StreamingCacheEvictorTest`: кэш > 256 МБ не выселяется до `setLimit(512 MB)` и корректно урезается после `setLimit(128 MB)`.

##### PLAY-006
- **Уникальный ID:** `PLAY-006`
- **Название проблемы:** `decks.suppressPlaybackError(true)` не сбрасывается при пропуске автовосстановления (`retry.skipped`)
- **Категория:** Воспроизведение / Обработка ошибок / Аудиофокус
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:429, 469-492`; `DualDeckPlayer.kt:61, 419`
- **Затронутые классы и функции:** `PlaybackService` (`onPlayerError`, `onPlayWhenReadyChanged`), `DualDeckPlayer.suppressPlaybackError`
- **Подробное описание:** Если во время `repository.invalidate(id)` внутри корутины `recovery` приходит `AUDIOFOCUS_LOSS` или `BECOMING_NOISY`, `player.playWhenReady` становится `false`. Корутина `recovery` попадает в ветку `else` (`retry.skipped`, `483-485`) и завершается, не вызывая `decks.suppressPlaybackError(false)`. После этого `DualDeckPlayer.getState()` продолжает скрывать `playerError` от UI.
- **Первопричина:** Отсутствие сброса `decks.suppressPlaybackError(false)` в ветке `retry.skipped` и при прерывании фокуса.
- **Условия возникновения:** Потеря аудиофокуса или отключение гарнитуры в узком окне во время `repository.invalidate(id)` в `recovery`.
- **Сценарий воспроизведения:** Сбой декодера → `suppressPlaybackError(true)` → потеря фокуса до конца `invalidate` → `retry.skipped` не сбрасывает флаг, плеер останавливается без ошибки в UI.
- **Последствия для пользователя:** Плеер замолкает без сообщения об ошибке.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:470-485` и `DualDeckPlayer.kt:419`.
- **Рекомендуемый способ исправления:** Сбрасывать `decks.suppressPlaybackError(false)` в ветке `retry.skipped` и в `finally` `recovery`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест сброса `suppressError` при прерывании `recovery` потерей аудиофокуса.

##### PLAY-007
- **Уникальный ID:** `PLAY-007`
- **Название проблемы:** Ручной повтор (`PlaybackConnection.toggle()` при `playerError != null`) не инвалидирует `StreamCache`
- **Категория:** Воспроизведение / Истечение ссылок / Повтор
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt:297`; `player/PlaybackService.kt:133-141, 395, 466-477`; `data/StreamCache.kt:26-28, 46`
- **Затронутые классы и функции:** `PlaybackConnection.toggle`, `PlaybackService`, `ResolvingMediaSource`, `StreamCache.get`
- **Подробное описание:** При нажатии Play после ошибки плеера (`playerError != null`) `PlaybackConnection.toggle()` вызывает `prepare(); play()` без сброса `StreamCache`. Если в кэше осталась запись с неистёкшим `expiresAt` (например, IP-привязанная ссылка после смены Wi-Fi/VPN или TTL по умолчанию 15 мин), первая попытка ручного повтора снова использует битый URL и падает ещё раз.
- **Первопричина:** Отсутствие инвалидации `StreamCache` при повторном `prepare()` после `playerError != null`.
- **Условия возникновения:** Ручной повтор воспроизведения после сбоя CDN/смены сети, пока `StreamCache` считает запись свежей.
- **Сценарий воспроизведения:** Трек упал с ошибкой CDN → пользователь нажимает Play → первая попытка снова обращается к старому URL, падает и только на втором круге обновляет ссылку.
- **Последствия для пользователя:** Лишняя задержка при повторе и повторное мигание ошибки.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackConnection.kt:297`, `PlaybackService.kt:135, 395, 477`.
- **Рекомендуемый способ исправления:** При вызове `handlePrepare()` в `DualDeckPlayer`/`PlaybackService`, когда `active.playerError != null`, принудительно вызывать `repository.invalidate(currentMediaItem.mediaId)`.
- **Риски исправления:** Низкие.
- **Необходимые регрессионные тесты:** Тест ручного `prepare()` при `playerError != null` с проверкой очистки `StreamCache`.

##### PLAY-008
- **Уникальный ID:** `PLAY-008`
- **Название проблемы:** Исключение в `autoplayPolling` при `STATE_ENDED` оставляет `playWhenReady = true` («залипшая» кнопка паузы)
- **Категория:** Воспроизведение / Autoplay (Flow)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:526-566`; `DualDeckPlayer.kt:117-118, 279-285`
- **Затронутые классы и функции:** `PlaybackService` (`autoplayPolling`), `DualDeckPlayer.finishIfEnded`
- **Подробное описание:** При `autoplay == true` `DualDeckPlayer` в `STATE_ENDED` удерживает `playWhenReady = true` до догрузки Flow. При пустом `flowCandidates` строка `554` вызывает `decks.finishIfEnded()`, но при исключении в `flowCandidates` (`line 565`) вызывается только `autoplayRetryAt = ... + 30_000`, без `finishIfEnded()`. Кнопка в плеере навсегда залипает в состоянии «Пауза» на молчащей завершённой очереди.
- **Первопричина:** Несимметричная обработка пустого списка и исключения в `autoplayPolling`.
- **Условия возникновения:** Включённый `autoplay`, окончание очереди (`STATE_ENDED`), ошибка сети/БД в `flowCandidates`.
- **Сценарий воспроизведения:** Доиграть очередь до конца без сети с `autoplay == true` — музыка остановилась, но UI показывает кнопку «Пауза».
- **Последствия для пользователя:** Несогласованный статус Play/Pause и лишние фоновые попытки каждые 30 секунд.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:552-555` vs `565`.
- **Рекомендуемый способ исправления:** Вызывать `decks.finishIfEnded()` в `catch (_: Exception)` при `player.playbackState == Player.STATE_ENDED`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `autoplayPolling`: исключение при `STATE_ENDED` вызывает `finishIfEnded()` и сбрасывает `playWhenReady = false`.

##### PLAY-009
- **Уникальный ID:** `PLAY-009`
- **Название проблемы:** `PlaybackConnection.startFlow()` зависает на 30 с с ложным таймаутом при паузе или пропуске трека
- **Категория:** Воспроизведение / Flow / Управление состояниями
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt:348-368`; `ui/PlaybackCommands.kt:25`
- **Затронутые классы и функции:** `PlaybackConnection.startFlow`
- **Подробное описание:** В `startFlow()` корутина `flowJob` ждёт до 30 с точного совпадения `state.queue.map { it.id } == prepared.items.map { it.id } && (state.playing || state.error != null)`. Если пользователь поставит на паузу или переключит трек во время буферизации первого трека, условие не выполняется все 30 с (блокируя повторный запуск `startFlow()`), `autoplay` не включается, а затем выводится ложная ошибка `"Flow не запустился вовремя"`.
- **Первопричина:** Жёсткое 30-секундное ожидание `state.playing` без отслеживания прерывания/паузы/смены трека.
- **Условия возникновения:** Пауза или пропуск первого трека Flow до завершения буферизации.
- **Сценарий воспроизведения:** Запустить «Мой поток» → сразу нажать Паузу или «Следующий» → через 30с появляется ложное сообщение об ошибке таймаута Flow.
- **Последствия для пользователя:** 30-секундная блокировка запуска Flow, ложная ошибка и невключение `autoplay`.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackConnection.kt:348-368`.
- **Рекомендуемый способ исправления:** Завершать ожидание при подтверждённой установке очереди Flow или прерывании (`!playbackStartIntent.permits(startGeneration)` / `!state.playWhenReady`), не дожидаясь 30 с таймаута.
- **Риски исправления:** Низкие; не включать `autoplay` при ошибке старта.
- **Необходимые регрессионные тесты:** Юнит-тест `PlaybackConnection.startFlow` при паузе и при пропуске первого трека.

##### PLAY-010
- **Уникальный ID:** `PLAY-010`
- **Название проблемы:** Двойное нажатие «Перемешать» в списках может отключить Shuffle из-за неидемпотентного `playback.shuffle()` *(включает `LibraryScreen.kt:163-167` из `SRCH-010`)*
- **Категория:** Воспроизведение / Очередь / Shuffle / UI-синхронизация
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/LibraryScreen.kt:98, 130, 163-167`; `ui/HomeScreen.kt:54`; `ui/state/PlaybackConnection.kt:191-195, 216, 330`
- **Затронутые классы и функции:** `PlaybackConnection.shuffle`, `PlaybackConnection.playCollection`, `LibraryScreen`, `HomeScreen`
- **Подробное описание:** На экранах плейлистов, умных плейлистов, коллекций библиотеки/загрузок (`LibraryScreen.kt:98, 130, 163-167`) и миксов (`HomeScreen.kt:54`) кнопка «Перемешать» вызывает `if (!now.shuffle) playback.shuffle(); playback.play(...)`. Из-за асинхронности IPC `MediaController` при двух быстрых кликах подряд до обновления `now.shuffle` отправляются два toggle-запроса `!it.shuffleModeEnabled`, выключая Shuffle обратно. Кроме того, на других экранах (`CatalogScreens.kt:246`, `BrandedHomeContent.kt:87`) используется `playCollection(tracks, shuffled = true)`, который выключает `shuffleModeEnabled`.
- **Первопричина:** Отсутствие идемпотентной команды `setShuffle(enabled)` и несогласованность двух стратегий перемешивания.
- **Условия возникновения:** Быстрое двойное нажатие кнопки «Перемешать» в списках библиотеки/миксов при выключенном Shuffle.
- **Сценарий воспроизведения:** При `now.shuffle == false` дважды быстро нажать «Перемешать» в плейлисте/коллекции — очередь играет без перемешивания.
- **Последствия для пользователя:** Случайное отключение Shuffle и разное поведение кнопки перемешивания на разных экранах.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryScreen.kt:98, 130, 163-167`, `HomeScreen.kt:54`, `PlaybackConnection.kt:330`.
- **Рекомендуемый способ исправления:** Добавить идемпотентный `setShuffle(true)` или унифицированно перевести все указанные экраны на `playCollection(visible, shuffled = true)`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Unit/UI-тест: повторные быстрые нажатия «Перемешать» оставляют перемешивание включённым.

##### PLAY-012
- **Уникальный ID:** `PLAY-012`
- **Название проблемы:** `PlaybackConnection.toggle()` отбрасывает нажатие Play/Pause при временном отключении `controller`
- **Категория:** Воспроизведение / `MediaController` / UX
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt:82-97, 287-292, 302-304`
- **Затронутые классы и функции:** `PlaybackConnection.toggle`, `transport`, `onDisconnected`
- **Подробное описание:** В отличие от остальных транспортных команд (`next`, `previous`, `seek`, `shuffle`, `repeat`), которые ждут `awaitController()` через `transport { ... }`, `toggle()` (`287-292`) при `controller == null` просто вызывает `retryConnection()`, показывает тост «Плеер подключается» и выбрасывает клик.
- **Первопричина:** Ранняя проверка `if (controller == null) return` вместо `transport { ... }` с триггером переподключения.
- **Условия возникновения:** Нажатие Play/Pause в первые миллисекунды холодного запуска или во время переподключения после обрыва сервиса.
- **Сценарий воспроизведения:** При `controller == null` нажать Play/Pause — воспроизведение не начинается даже после подключения контроллера.
- **Последствия для пользователя:** Приходится нажимать Play/Pause повторно.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackConnection.kt:287-292` vs `302-331`.
- **Рекомендуемый способ исправления:** Перевести `toggle()` на `transport { ... }` (запуская `retryConnection()` при `DISCONNECTED`).
- **Риски исправления:** Низкие; предусмотреть защиту от двойного toggle при повторном нажатии в процессе подключения.
- **Необходимые регрессионные тесты:** Unit-тест `PlaybackConnection.toggle()` в состоянии `CONNECTING`.

##### PLAY-013
- **Уникальный ID:** `PLAY-013`
- **Название проблемы:** Кнопка «Предыдущий трек» активна при невозможности шага назад, а `sessionPlayer.seekToPrevious()` стирает различие с `previousTrack()`
- **Категория:** Воспроизведение / Навигация плеера / UI-состояние
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:221-229`; `ui/state/PlaybackConnection.kt:318-328`; `ui/PlayerScreen.kt:50, 54, 146`; `ui/FullPlayerControls.kt:53`; `ui/LyricsPanel.kt:151, 205`
- **Затронутые классы и функции:** `PlaybackService` (`sessionPlayer.seekToPrevious`), `PlaybackConnection.previous`, `previousTrack`, `PlayerTransport`, `FullPlayerTransport`, `LyricsPanel`
- **Подробное описание:** Кнопка «Предыдущий трек» во всех трёх UI-компонентах активна при `hasTrack` (даже на 1-м треке в начале `pos == 0` без `REPEAT_MODE_ALL`, где клик ничего не делает). При этом `PlaybackService.kt:221-229` переопределяет `seekToPrevious()` так, что при `hasPreviousMediaItem()` оно всегда перепрыгивает на предыдущий трек (даже при `position > 3 с`), стирая отличие от `previousTrack()`.
- **Первопричина:** Отсутствие `canSkipPrevious` в `NowPlaying` и переопределение `seekToPrevious()` в `sessionPlayer` без учёта порога позиции.
- **Условия возникновения:** Нажатие «Предыдущий трек» на 1-м треке в позиции 0, либо на 2+ треке после 3 секунд воспроизведения.
- **Сценарий воспроизведения:** Проиграть 2-й трек 1 минуту → нажать «Предыдущий трек» (в плеере или на Bluetooth) → перепрыгивает на 1-й трек вместо перемотки на `0:00`.
- **Последствия для пользователя:** Активная кнопка без реакции на 1-м треке и невозможность стандартного возврата в начало трека.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:221-229`, `PlaybackConnection.kt:318-328`, `PlayerScreen.kt:146`, `FullPlayerControls.kt:53`, `LyricsPanel.kt:151, 205`.
- **Рекомендуемый способ исправления:** Убрать переопределение `seekToPrevious()` (для стандартного порога 3с с кнопки при сохранении `previousTrack()` на свайпе) либо добавить `canSkipPrevious` в `NowPlaying`.
- **Риски исправления:** Низкие.
- **Необходимые регрессионные тесты:** Юнит-тест `NowPlayingQueueTest` на `canSkipPrevious` и `androidTest` на `seekToPrevious` при `pos > 3_000 мс`.

#### Вероятные дефекты (`PLAY`: 1)

##### PLAY-011
- **Уникальный ID:** `PLAY-011`
- **Название проблемы:** Кратковременная буферизация `standby` обрывает кроссфейд со скачком громкости и не инвалидирует кэш `standby` при ошибке
- **Категория:** Воспроизведение / Кроссфейд / Буферизация / Истечение ссылок
- **Приоритет:** `P2`
- **Статус подтверждения:** Вероятный дефект *(вероятность обрыва при буферизации зависит от сетевых и аппаратных таймингов ExoPlayer; отсутствие инвалидации кэша `standby` при ошибке подтверждено кодом)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/DualDeckPlayer.kt:120-123, 163-204, 291-313, 435-445`
- **Затронутые классы и функции:** `DualDeckPlayer` (`advanceTransition`, `onPlayerError`)
- **Подробное описание:** На каждом 40 мс тике `advanceTransition` при `!standby.isPlaying || standby.playbackState != Player.STATE_READY` кроссфейд жёстко обрывается с `cancelTransition()` и резким скачком громкости исходящего трека обратно к `1f`. Кроме того, ошибка `standby` в `onPlayerError` (`120-123`) не передаётся в `PlaybackService` для `repository.invalidate(standbyId)`, поэтому следующий трек споткнётся о ту же протухшую ссылку ещё раз.
- **Первопричина:** Отсутствие короткого grace-окна буферизации `standby` и отсутствие колбэка инвалидации `StreamCache` при ошибке `standby`.
- **Условия возникновения:** Кроссфейд на онлайн-треках при нестабильной сети или протухшей ссылке следующего трека в `StreamCache`.
- **Сценарий воспроизведения:** Включить кроссфейд 5–8 с на медленном канале — при кратковременной подбуферизации входящего трека переход мгновенно срывается со скачком громкости.
- **Последствия для пользователя:** Скачки громкости в конце треков и задержка при переходе на следующий трек с битой ссылкой в кэше.
- **Подтверждение проблемы кодом или результатами тестирования:** `DualDeckPlayer.kt:120-123, 293-298`.
- **Рекомендуемый способ исправления:** Добавить колбэк `onStandbyError: (String) -> Unit` для `repository.invalidate(id)` и короткое окно буферизации (200–300 мс) в начале кроссфейда с опорой на `boundaryPaused`.
- **Риски исправления:** Средние: следить, чтобы исходящий трек не доиграл до тишины без `handover()`.
- **Необходимые регрессионные тесты:** `androidTest` в `DualDeckRegressionTest`: ошибка `standby` вызывает инвалидацию, краткая буферизация `standby` не срывает кроссфейд.

#### Предложения по улучшению (`PLAY`: 2)

##### PLAY-014
- **Уникальный ID:** `PLAY-014`
- **Название проблемы:** Избыточные запросы к Room при каждой паузе/буферизации/перемотке и ранняя ленивая инициализация `OriginIslandExperimentalAdapter` при отключённом флаге
- **Категория:** Воспроизведение / Производительность / Изоляция экспериментального кода
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:80-85, 423, 450, 572-594, 610-644, 872-884`; `OriginIslandExperimentalAdapter.kt:176-205`
- **Затронутые классы и функции:** `PlaybackService` (`onIsPlayingChanged`, `refreshQueueSources`, `syncOriginIsland`, `originIsland`), `OriginIslandExperimentalAdapter`
- **Подробное описание:**
  1. При любом `isPlaying == false` (включая каждую перемотку и буферизацию) `PlaybackService.kt:423` инкрементирует `sourceRefreshVersion`, заново вычитывая из Room все треки очереди и завершённые загрузки.
  2. Обращение к `originIsland` (`lines 450, 873`) триггерит `by lazy` и рефлексию `OemIslandCompatibility.detect()` даже при `DEFAULT_ENABLED == false`.
- **Первопричина:** Безусловный инкремент `sourceRefreshVersion` на `onIsPlayingChanged(false)` и обращение к `lazy` до проверки `DEFAULT_ENABLED`.
- **Условия возникновения:** Перемотка/буферизация на большой очереди; первый переход трека.
- **Сценарий воспроизведения:** Перемотать трек в очереди на 500+ элементов — при каждой перемотке опрашивается Room по всем 500 ID.
- **Последствия для пользователя:** Небольшие лишние расходы CPU/SQLite на больших очередях.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:80-85, 423, 450, 873`.
- **Рекомендуемый способ исправления:** Инкрементировать `sourceRefreshVersion` на паузе только при отложенном обновлении текущего трека и проверять `OriginIslandExperimentalAdapter.DEFAULT_ENABLED` до чтения `originIsland`.
- **Риски исправления:** Сохранить переключение текущего трека на `OfflineAsset` на паузе после завершения его загрузки.
- **Необходимые регрессионные тесты:** Тест `PlaybackService`: обычная перемотка без новых загрузок не запускает лишнего `refreshQueueSources`.

##### PLAY-015
- **Уникальный ID:** `PLAY-015`
- **Название проблемы:** Мелкие несогласованности: `playNext` без `prepareVerifiedPlayback`, временное FGS-уведомление без `contentIntent` и отображение `+0 дБ` *(см. также `FEAT-015`)*
- **Категория:** Воспроизведение / UX / Консистентность
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/PlaybackConnection.kt:332-337`; `player/SonethMediaNotificationProvider.kt:116-135`; `ui/AudioSettingsControls.kt:127`
- **Затронутые классы и функции:** `PlaybackConnection.playNext`, `SonethMediaNotificationProvider.buildTemporaryForegroundNotification`, `AudioControls`
- **Подробное описание:**
  1. `playNext(track)` вызывает `preparePlayback` без `verifyBeforeSave`, записывая непроверенный результат поиска в Room.
  2. `buildTemporaryForegroundNotification` не задаёт `.setContentIntent(...)` на `MainActivity`.
  3. `AudioSettingsControls.kt:127` проверяет `if (gain > 0)` до `.roundToInt()`, выводя `"+0 дБ"` при `0f < gain < 0.5f`.
- **Первопричина:** Локальные несогласованности контрактов.
- **Условия возникновения:** Свайп «Играть следующим» на непроверенном треке; тап по временному уведомлению при холодном старте; дробное усиление `(0f, 0.5f)`.
- **Сценарий воспроизведения:** Выставить усиление `0.3f` в не-compact форме — подпись показывает `"+0 дБ"`.
- **Последствия для пользователя:** Незначительные UX-шероховатости.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackConnection.kt:332-337`, `SonethMediaNotificationProvider.kt:116-135`, `AudioSettingsControls.kt:127`.
- **Рекомендуемый способ исправления:** Передавать `verifyBeforeSave` в `playNext`, добавить `PendingIntent` на `MainActivity` во временное уведомление и вычислять `val rounded = gain.roundToInt()` до добавления знака `"+"`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `SonethMediaNotificationProvider` (`contentIntent != null`) и UI-тест форматирования `0 дБ`.

### 6.6. Производительность и потребление ресурсов (`PERF-001`..`PERF-016` — 16 проблем)

#### Подтверждённые баги (`PERF`: 13)

##### PERF-001
- **Уникальный ID:** `PERF-001`
- **Название проблемы:** Полное PCM-декодирование скачиваемых треков (`ExoPlayerAssetLoader` / `Transformer`) на главном потоке (`Looper.getMainLooper()`) *(пересечение с `DL-007`: перенос декодирования с `MainLooper` закреплён за `PERF-001`)*
- **Категория:** Производительность / CPU / Главный поток / Микрофризы и риск ANR
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/HlsAudioVerification.kt:27-76`; `DownloadStorage.kt:246-279`; `TrackDownloadWorker.kt:153-155`; `AudioFileExporter.kt:87-111`
- **Затронутые классы и функции:** `verifyDecodedAudio`, `DownloadStorage.verifyAudio`, `TrackDownloadWorker.doWork`, `AudioFileExporter.transcode`
- **Подробное описание:** После скачивания трека `verifyDecodedAudio` принудительно переключается на `Dispatchers.Main.immediate` и передаёт `Looper.getMainLooper()` в `factory.createAssetLoader(...)` для полного PCM-декодирования (до 2 параллельных слотов загрузки, `decodeBudget = 600_000L` мс). Аналогично `AudioFileExporter.transcode` запускает Media3 `Transformer` на `Dispatchers.Main.immediate` без собственного фонового `Looper`. Тысячи вызовов `SampleConsumer.queueInputBuffer()` выполняются на главном UI-потоке.
- **Первопричина:** Выбор `Dispatchers.Main.immediate` и `Looper.getMainLooper()` вместо выделенного `HandlerThread` / фонового `Looper`.
- **Условия возникновения:** Завершение любого скачивания через `TrackDownloadWorker` (progressive/HLS) и экспорт M4A через `AudioFileExporter`.
- **Сценарий воспроизведения:** Поставить на загрузку 2 длинных трека и одновременно прокручивать UI — `verifyDecodedAudio` загружает главный поток декодированием PCM-буферов.
- **Последствия для пользователя:** Резкое падение FPS, фризы анимаций и высокий риск ANR при массовом скачивании или проверке длинных миксов.
- **Подтверждение проблемы кодом или результатами тестирования:** `HlsAudioVerification.kt:33, 53-68` и `AudioFileExporter.kt:88-91`.
- **Рекомендуемый способ исправления:** Использовать выделенный `HandlerThread` с передачей его `Looper` в `createAssetLoader(..., bgLooper, ...)` и `Transformer.Builder(context).setLooper(bgLooper)`, убрав `Dispatchers.Main.immediate`.
- **Риски исправления:** Сериализовать `start()`, `release()`, `cancel()` на одном `bgLooper` и корректно завершать поток без утечек.
- **Необходимые регрессионные тесты:** `AudioFileExporterTest` и тест `verifyDecodedAudio` с проверкой `Looper.myLooper() != Looper.getMainLooper()` и отсутствием утечек потоков при отмене.

##### PERF-002
- **Уникальный ID:** `PERF-002`
- **Название проблемы:** Перестройка полной таблицы `tracks` на главном потоке (`observeTracks()` → `associateBy`, сортировка/фильтрация в UI и реакция на `downloadStates`) при библиотеке 5 000+ треков
- **Категория:** Производительность / CPU / RAM / База данных / UI-рекомпозиции
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Models.kt:96`; `ui/state/LibraryViewModel.kt:15-16`; `ui/state/DownloadsViewModel.kt:17-19`; `ui/LibraryScreen.kt:35, 80-83, 89, 149-151, 271, 363`; `ui/LibraryOverview.kt:281-289`; `ui/TrackRow.kt:69-78`
- **Затронутые классы и функции:** `LibraryDao.observeTracks`, `LibraryViewModel.tracks`, `trackIndex`, `DownloadsViewModel.downloadStates`, `LibraryScreen`, `BrandedLibraryOverview`, `LibraryTrackRow`
- **Подробное описание:**
  1. При любой записи в `tracks` (включая чекпоинт истории или лайк) `observeTracks()` выгружает все 5 000+ строк, а `viewModelScope` (`Main.immediate`) строит `LinkedHashMap` `trackIndex`.
  2. `LibraryScreen` безусловно собирает `tracks` и `downloadStates` (зависящий от `@Relation` к `offline_downloads`) и перефильтровывает/сортирует 5 000+ треков на `Main` при каждом обновлении загрузки.
  3. Поиск в `LibraryOverview.kt:281-289` фильтрует все 5 000 треков синхронно на `Main` на каждый символ, а `LibraryTrackRow` принимает полный 5 000-элементный `List<Track>` `queue`.
- **Первопричина:** Выполнение `associateBy`/фильтрации/сортировки на `Main.immediate`, связка `downloadStates` с потоком прогресса байтов и передача `List<Track>` в каждую строку.
- **Условия возникновения:** Библиотека 2 000–5 000+ треков при воспроизведении, загрузках, лайках или поиске по библиотеке.
- **Сценарий воспроизведения:** Импортировать 5 000 треков, включить сортировку в библиотеке и запустить фоновую загрузку — на каждом тике загрузки главный поток пересортировывает и перепроверяет 5 000 треков.
- **Последствия для пользователя:** Подтормаживания скролла, ввода текста и высокий расход RAM/GC.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryViewModel.kt:15-16`, `LibraryScreen.kt:80-83, 149-151`, `LibraryOverview.kt:281-289`.
- **Рекомендуемый способ исправления:** Перенести `trackIndex`, сортировку и поиск по библиотеке на `Dispatchers.Default` (или SQL), отделить SQL-проекцию `trackId -> state` от тиков прогресса `offline_downloads`, передавать стабильный держатель очереди в `LibraryTrackRow`.
- **Риски исправления:** Сохранить мгновенное отображение начального снимка и реактивность на `state = "complete"`.
- **Необходимые регрессионные тесты:** Бенчмарк/тест на 5 000–10 000 треков в `LibraryDatabaseTest`, `BrandedLibraryNativeTest`, `TrackRowContentTest`.

##### PERF-003
- **Уникальный ID:** `PERF-003`
- **Название проблемы:** Перекомпозиция всего дерева `MusicApp` через корневой `NeDotifyTheme` (`13 animateColor`) и двойной GPU-проход `Haze` + `RuntimeShader` + `Modifier.blur`
- **Категория:** Производительность / GPU / Overdraw / Энергопотребление / FPS
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/MusicApp.kt:171-189, 204, 357-363, 392-403`; `Design.kt:52-64, 88, 108-132`; `LiquidAppChrome.kt:92-95, 223-226, 239`; `ChromeGlass.kt:83-93, 101-115`; `ArtworkAtmosphere.kt:154-168`
- **Затронутые классы и функции:** `MusicApp`, `NeDotifyTheme`, `animatedPalette`, `LiquidAppChrome`, `ChromeGlass`, `Modifier.edgeRefraction`, `PlayerAtmosphere`, `LiquidBackdrop`
- **Подробное описание:**
  1. `animatedPalette` на корневом `NeDotifyTheme` создаёт новый `ColorScheme` через 13 `transition.animateColor` на каждом кадре 380 мс при смене обложки, вызывая 60–120 Гц рекомпозицию всего `MusicApp`.
  2. При скролле под `MiniPlayer` и `LiquidBottomNavigation` выполняются два независимых `hazeEffect` и два `RuntimeShader` (`EdgeRefraction`), а `MusicApp.kt:204` вешает лишний `hazeSource` на пустой фон.
  3. `LiquidBackdrop(..., prominentArtwork = true)` накладывает GPU `Modifier.blur(28.dp)` поверх уже размытого на CPU битмапа `CoverAtmospheres` и повторно оборачивает в `hazeSource`.
- **Первопричина:** Анимация корневого `MaterialTheme.colorScheme` вместо фазы Draw/`CompositionLocal` и избыточные многопроходные эффекты blur/shader.
- **Условия возникновения:** Обычное использование в режиме по умолчанию (`mode = "artwork"`, `glass = true`), скролл списков и переключение треков.
- **Сценарий воспроизведения:** Прокручивать список при переключении треков и открытии полноэкранного плеера — серия корневых рекомпозиций + постоянная нагрузка GPU.
- **Последствия для пользователя:** Нагрев устройства, ускоренный разряд батареи и просадки FPS на среднем железе.
- **Подтверждение проблемы кодом или результатами тестирования:** `Design.kt:108-132`, `ChromeGlass.kt:83-93`, `MusicApp.kt:204`, `ArtworkAtmosphere.kt:164`.
- **Рекомендуемый способ исправления:** Убрать лишний `hazeSource` в `MusicApp:204`, объединить CPU+GPU размытие фона плеера в один кэшируемый проход без потери визуального качества (§ 8), локализовать чтение анимированного акцента ближе к фазе отрисовки.
- **Риски исправления:** Сохранить точный визуальный паритет в `LiquidNativeScreenshotTest`, `ChromeBackdropNativeTest`, `LiquidUiPolishNativeTest`.
- **Необходимые регрессионные тесты:** `ChromeBackdropNativeTest`, `LiquidMiniPlayerNativeTest`, `LiquidNativeScreenshotTest`, `LiquidUiPolishNativeTest`.

##### PERF-004
- **Уникальный ID:** `PERF-004`
- **Название проблемы:** Чтение `focus.value` на этапе композиции в `LyricsView.kt` вызывает покадровую рекомпозицию всех видимых строк текста песни *(забирает п.4 из `UI-023`)*
- **Категория:** Производительность / Compose UI / CPU и GPU
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/LyricsView.kt:586-661` (`598, 630-632, 651-658`)
- **Затронутые классы и функции:** `LyricsContent`
- **Подробное описание:** Для каждой видимой строки создаются 3 `animateFloatAsState` (`lineAlpha`, `focus`, `past`). На строке `651` для обычных строк читается `focus.value` прямо в композиции (`baseTextStyle.copy(shadow = Shadow(...))`), что заставляет Compose перекомпозировать и переразмечать `Text` всех видимых строк на каждом кадре в течение 550 мс при смене строки (в сочетании с до 8 одновременных `BlurEffect`).
- **Первопричина:** Чтение анимированного `State<Float>` в теле `@Composable` вместо фазы Draw/`graphicsLayer`.
- **Условия возникновения:** Открыта вкладка текста песни с синхронизированным LRC (`line.words.isEmpty()`).
- **Сценарий воспроизведения:** Открыть текст песни — при каждом переходе строки все видимые строки перекомпонуются на 60–120 FPS в течение 550 мс.
- **Последствия для пользователя:** Нагрузка на CPU/GPU и микродропы при автопрокрутке текста песни.
- **Подтверждение проблемы кодом или результатами тестирования:** `LyricsView.kt:651-658`.
- **Рекомендуемый способ исправления:** Перенести свечение/альфу в `graphicsLayer`/`drawWithContent`, передавая статичный `baseTextStyle` в `Text(...)` (без ухудшения визуального эффекта § 8).
- **Риски исправления:** Сохранить идентичный визуальный эффект мягкого свечения.
- **Необходимые регрессионные тесты:** `LyricsNativeValidationTest`, `WelcomeAndLyricsStateTest`.

##### PERF-005
- **Уникальный ID:** `PERF-005`
- **Название проблемы:** N+1 SQL-запросы при сканировании `MediaStore`, `OFFSET`-пагинация в локальном поиске и последовательный IPC `openAssetFileDescriptor` *(см. также `DBSEC-008`, `FEAT-013`)*
- **Категория:** Производительность / База данных / I/O / Масштабируемость (5 000+ треков)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:608-655, 671-683, 738-771`; `Models.kt:81, 189-190`
- **Затронутые классы и функции:** `LibraryRepository.scanMediaStore`, `smartLocalSearch`, `availableLocalTracks`, `search`, `LibraryDao.searchPage`
- **Подробное описание:**
  1. `scanMediaStore()` (`746-751`) в цикле по курсору вызывает `dao.localTrack(uri.toString())` — 5 000 отдельных `SELECT` на 5 000 файлов.
  2. `smartLocalSearch` и `search("local")` используют `LIMIT 500 OFFSET :offset` ($O(N^2/500)$ сканов в SQLite) и подзапрос `offline_downloads WHERE state='complete'` без индекса по `state`.
  3. `availableLocalTracks()` последовательно открывает до 100 IPC `openAssetFileDescriptor` к `MediaProvider` на поисковый запрос.
- **Первопричина:** Отсутствие пакетной предзагрузки URI перед циклом, `OFFSET` вместо keyset-пагинации, отсутствие `Index("state")` и последовательный IPC.
- **Условия возникновения:** Локальная библиотека 5 000+ файлов при сканировании и локальном поиске.
- **Сценарий воспроизведения:** Добавить 5 000 локальных аудиофайлов → запустить скан и поиск — многосекундные задержки SQLite и IPC.
- **Последствия для пользователя:** Медленное сканирование локальной музыки и задержка локального поиска.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:645-647, 746-751` и `Models.kt:189-190`.
- **Рекомендуемый способ исправления:** Предзагрузить карту `localUri -> Track` одним запросом (или чанками по 900) до цикла `scanMediaStore`; заменить `OFFSET` в `searchPage` на keyset-курсор + `Index("state")` в `OfflineDownload`; распараллелить/ограничить проверки `openAssetFileDescriptor`.
- **Риски исправления:** Соблюдать лимит 999 bind-параметров SQLite и корректно обрабатывать равные `addedAt` в keyset-курсоре.
- **Необходимые регрессионные тесты:** `LocalImportBatchTest`, `SmartSearchQualityTest`, `LibraryDatabaseTest`, тест `scanMediaStore` на 2 000+ записях.

##### PERF-006
- **Уникальный ID:** `PERF-006`
- **Название проблемы:** N+1 SQL-запросы в `LibraryDao.importPlaylist()` (до 3 000 отдельных запросов на импорт 1 000-трекового плейлиста)
- **Категория:** Производительность / База данных / I/O
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Models.kt:221-232, 333-336`
- **Затронутые классы и функции:** `LibraryDao.importPlaylist`, `LibraryDao.putTrack`
- **Подробное описание:** Внутри транзакции `importPlaylist` для каждого трека вызываются поштучные `putTrack` (`SELECT` + `@Upsert`) и `addLink`. Для плейлиста из 1 000 треков выполняется до 3 000 отдельных SQL-запросов (в отличие от пакетного `restoreBackup` в `Models.kt:172-181`).
- **Первопричина:** Отсутствие пакетного чтения существующих треков (`chunked(900)`) и пакетных `putAll` + `addLinks`.
- **Условия возникновения:** Импорт любого крупного плейлиста через `CatalogImportController`.
- **Сценарий воспроизведения:** Импортировать плейлист из 500–1 000 треков — транзакция БД выполняет 1 500–3 000 одиночных SQL-операций, удерживая write-lock SQLite.
- **Последствия для пользователя:** Длительная блокировка записи в БД (задержки истории, лайков и загрузок во время импорта).
- **Подтверждение проблемы кодом или результатами тестирования:** `Models.kt:227-235`.
- **Рекомендуемый способ исправления:** Предзагрузить существующие треки чанками по 900 (`tracks(it)`), объединить в памяти с `preservingLibraryState` и выполнить пакетные `putAll` + `addLinks`.
- **Риски исправления:** Сохранить вызовы `DeletedTracks.restore(track.id)` и порядок позиций.
- **Необходимые регрессионные тесты:** `CatalogImportControllerTest`, `PlaylistLinkImporterTest`, `LibraryDatabaseTest`.

##### PERF-007
- **Уникальный ID:** `PERF-007`
- **Название проблемы:** Фоновые polling-циклы на главном потоке (`PlaybackService`, `DualDeckPlayer`) и $O(Q)$ сериализация идентификаторов очереди каждые 5 секунд *(уточнено при верификации 9A)*
- **Категория:** Производительность / CPU / Батарея / Главный поток / Масштабируемость очередей
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:516-566, 747-760`; `QueueCheckpoint.kt:15-30`; `data/QueueSnapshotCodec.kt:35-47`; `player/DualDeckPlayer.kt:99-100, 134-142, 289-379`
- **Затронутые классы и функции:** `PlaybackService` (`checkpointPolling`, `autoplayPolling`, `checkpointQueue`, `currentQueueSnapshot`), `QueueCheckpoint.shouldWrite`, `QueueSnapshotCodec.identity`, `DualDeckPlayer` (`polling`, `advanceTransition`)
- **Подробное описание:**
  1. *(Уточнение 9A:)* `checkpointPolling` на `Main.immediate` каждые 5 с вызывает `checkpointQueue()` → `currentQueueSnapshot()` (перебор всех `player.mediaItemCount` и `shuffleOrder`) и `QueueCheckpoint.shouldWrite()`, которая **каждые 5 секунд** вызывает `QueueSnapshotCodec.identity()`, строя две строки `JSONArray(snapshot.ids)` на главном потоке просто для проверки неизменности очереди (а полная `encode()` выполняется при изменении `identity` или каждые 30 с).
  2. `autoplayPolling` пробуждает `Main` каждые 2 секунды на всём протяжении воспроизведения.
  3. `DualDeckPlayer.polling` при включённом кроссфейде пробуждает `Main` каждые 200 мс в течение всего трека и копирует всю очередь (до 5 000 `MediaItem`) во второй `ExoPlayer` (`standby`).
- **Первопричина:** Фиксированный polling вместо событийной реакции и полная материализация `JSONArray` для проверки равенства очереди каждые 5 с.
- **Условия возникновения:** Фоновое воспроизведение, особенно при больших очередях (1 000–5 000+ треков) и включённых autoplay/crossfade.
- **Сценарий воспроизведения:** Оставить воспроизведение очереди из 5 000 треков на 1 час — тысячи лишних пробуждений `Main` и 720 сборок `JSONArray` по 5 000 ID.
- **Последствия для пользователя:** Повышенные wakeups CPU, расход батареи и периодические микрофризы на больших очередях.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:516-535`, `QueueCheckpoint.kt:25-30`, `QueueSnapshotCodec.kt:43-47`, `DualDeckPlayer.kt:137, 324`.
- **Рекомендуемый способ исправления:** Завести монотонный счётчик `queueVersion` (для O(1) проверки в `shouldWrite` без вызова `QueueSnapshotCodec.identity()` каждые 5 с, а `encode` вынести на `Dispatchers.Default`); перевести `autoplayPolling` на события `Player.Listener`; в `DualDeckPlayer` спать до точки подготовки кроссфейда и загружать на `standby` минимально необходимый контекст (сохраняя бесшовный handover).
- **Риски исправления:** Сохранить контракты `QueueCheckpointTest`, `DualDeckRegressionTest`, `QueueCheckpointListenerWiringTest`.
- **Необходимые регрессионные тесты:** `QueueCheckpointTest`, `QueueCheckpointListenerWiringTest`, `DualDeckRegressionTest`, `HistoryWriteWiringTest`, `PlaybackSourcesTest`.

##### PERF-008
- **Уникальный ID:** `PERF-008`
- **Название проблемы:** Полные сканы БД до проверки кэша в `DiscoveryEngine`, $O(N \cdot M)$ дедупликация с `Normalizer` в `RiffDiscovery` и $O(K \cdot N)$ выбор в `DiscoveryRanking`
- **Категория:** Производительность / База данных / Алгоритмы / Масштабируемость (5 000+ треков)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:20-37, 48-75, 161-195, 252-270`; `RiffDiscovery.kt:713-714`; `Models.kt:160-165, 292`
- **Затронутые классы и функции:** `DiscoveryEngine.recommendations`, `smartCandidates`, `RiffDiscoveryEngine.expandSmartCandidates`, `DiscoveryRanking.select`, `LibraryDao.allDiscoveryCandidates`, `LibraryDao.recent`
- **Подробное описание:**
  1. `DiscoveryEngine.recommendations()` сначала загружает всю таблицу через `allDiscoveryCandidates`, строит `KnownRecordings` (`Normalizer.normalize` + 6 regex на трек) и `computeTasteProfile`, и **только потом** проверяет `cachedHomeKey == cacheKey` (`line 190`).
  2. `expandSmartCandidates` и cache-hit ветка `smartCandidates` проверяют `heardTracks.any { isDuplicateOrVariant(...) }` — линейный перебор $O(N \cdot M)$ с пересчётом `Normalizer` и 4 regex на каждой паре (до 250 000 нормализаций на 5 000 треков).
  3. `DiscoveryRanking.select` делает `pool.maxWithOrNull` 50 раз по всему `pool`.
  4. `LibraryDao.recent()` соединяет и сортирует всю историю до `LIMIT 20`.
- **Первопричина:** Проверка кэша после тяжёлой загрузки БД, отсутствие бакетизации по артисту в умных плейлистах и отсутствие подзапроса `LIMIT 20` в `recent()`.
- **Условия возникновения:** Библиотека 5 000+ треков / 20 000+ записей истории на главной странице и в умных плейлистах.
- **Сценарий воспроизведения:** На 5 000 прослушанных треках открыть умный плейлист с `supportsOnlineDiscovery() == true` — всплеск CPU и долгая загрузка.
- **Последствия для пользователя:** Медленная загрузка «Для тебя» и умных плейлистов, высокий расход CPU и батареи.
- **Подтверждение проблемы кодом или результатами тестирования:** `DiscoveryEngine.kt:67-70, 164-194, 267`, `RiffDiscovery.kt:713`, `Models.kt:292`.
- **Рекомендуемый способ исправления:** Проверять валидность кэша по лёгкому токену до `allDiscoveryCandidates`; индексировать `heardTracks` по `normalizedPrimaryArtist`; группировать/использовать `PriorityQueue` в `DiscoveryRanking.select`; переписать `recent()` через подзапрос `LIMIT 20` по `history`.
- **Риски исправления:** Сохранить детерминированный tie-breaker `thenByDescending { it.track.id }` (`DiscoveryRankingTest`).
- **Необходимые регрессионные тесты:** `DiscoveryRankingTest`, `RiffDiscoveryAndSmartFixTest`, `RecommendationLoaderTest`, `SmartPlaylistSqlBugTest`.

##### PERF-009
- **Уникальный ID:** `PERF-009`
- **Название проблемы:** Двойная рекомпозиция, IO-корутина, `Regex` и системный вызов `canonicalFile` для каждой строки с локальной `file://` обложкой *(включая `BrandedProfileScreen.kt:85`)*
- **Категория:** Производительность / Изображения / Compose UI / I/O
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/ArtworkAtmosphere.kt:105-116`; `data/ImageHttp.kt:88-102`; `ui/Design.kt:200-211`; `ui/BrandedProfileScreen.kt:85`
- **Затронутые классы и функции:** `rememberArtworkModel`, `artworkModel`, `Cover`, `BrandedProfileScreen`
- **Подробное описание:** Для каждой видимой строки с локальной обложкой `file://.../artwork/*.img` `rememberArtworkModel` стартует с `null`, запускает `LaunchedEffect` на IO, где `artworkModel` дважды вызывает `File(...).canonicalFile` (`lstat`/`realpath`) и заново компилирует `Regex("[0-9a-f]{64}\\.img")`, затем рекомпозирует `Cover` повторно. Фоновый вектор плейсхолдера в `Design.kt:203` остаётся под непрозрачной обложкой (overdraw), а `BrandedProfileScreen.kt:85` зовёт `artworkModel` синхронно в композиции.
- **Первопричина:** Отсутствие кэширования `canonicalFile` каталога `artwork`, перекомпиляция `Regex` и отсутствие in-memory кэша проверенных путей.
- **Условия возникновения:** Прокрутка списка сотен/тысяч локальных треков с обложками или открытие экрана профиля.
- **Сценарий воспроизведения:** Быстро прокручивать «Библиотека -> Файлы» с 1 000 локальных треков — заметно мерцание плейсхолдеров и нагрузка на IO.
- **Последствия для пользователя:** Мигание обложек при скролле, лишние syscalls и расход CPU/IO.
- **Подтверждение проблемы кодом или результатами тестирования:** `ArtworkAtmosphere.kt:111-115`, `ImageHttp.kt:94-99`, `Design.kt:203`, `BrandedProfileScreen.kt:85`.
- **Рекомендуемый способ исправления:** Вынести `Regex` в синглтон, кэшировать `canonicalFile` для `filesDir/artwork` и результаты валидации в `LruCache`, скрывать векторный плейсхолдер при `AsyncImagePainter.State.Success` и использовать `rememberArtworkModel` в `BrandedProfileScreen`.
- **Риски исправления:** Не ослаблять защиту от path traversal (`ImageHttpTest`).
- **Необходимые регрессионные тесты:** `ImageHttpTest`, `LocalArtworkTest`, `TrackRowContentTest`.

##### PERF-010
- **Уникальный ID:** `PERF-010`
- **Название проблемы:** Полное переранжирование всех накопленных результатов на каждый батч поиска и вытеснение LRU-кэша `SearchRankingCache(384)` *(пересечение с `SRCH-019`)*
- **Категория:** Производительность / Поиск / CPU и UI-рекомпозиции
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/SearchRequestController.kt:120-136`; `data/SmartSearchRanker.kt:11, 42-65, 266`; `ui/SearchContent.kt:73`
- **Затронутые классы и функции:** `SearchRequestController.request`, `SmartSearchRanker.rank`, `SmartSearchRanker.matches`
- **Подробное описание:** На каждый мелкий `SearchBatch.Results` (от каждого провайдера и каждой отдельной пробы) `SearchRequestController` запускает `ranker.rank(hits)` по всему накопленному списку `hits` и пересчитывает `groupBy` в UI. При суммарном объёме сырых хитов > 384 LRU-кэш `SearchRankingCache(384)` вытесняет старые записи, заставляя `evaluate()` пересчитывать их повторно.
- **Первопричина:** Отсутствие окна коалесценции/инкрементального кэша оценок и малая ёмкость `SearchRankingCache(384)`.
- **Условия возникновения:** Популярный онлайн-поиск с ответами от всех источников и проб.
- **Сценарий воспроизведения:** Ввести запрос популярного исполнителя — серия полных пересортировок и перерисовок списка.
- **Последствия для пользователя:** Лишняя нагрузка на `Dispatchers.Default` и частые прыжки карточек в UI во время загрузки поиска.
- **Подтверждение проблемы кодом или результатами тестирования:** `SearchRequestController.kt:125-132` и `SmartSearchRanker.kt:11`.
- **Рекомендуемый способ исправления:** Увеличить ёмкость `SearchRankingCache` (например, до 1024–2048) и коалесцировать последующие батчи после мгновенной публикации первого.
- **Риски исправления:** Сохранить быстрый вывод первого батча (`SearchRequestControllerTest`).
- **Необходимые регрессионные тесты:** `SearchRequestControllerTest`, `SmartSearchRankerTest`, `SmartSearchQualityTest`.

##### PERF-011
- **Уникальный ID:** `PERF-011`
- **Название проблемы:** Системный вызов `StatFs` на каждый чанк прогресса в `TrackDownloadWorker`, N+1 запросы при холодном `Downloads.reconcile()` и неограниченный рост `Mutex`-мап *(забирает `StatFs` из `DL-014`)*
- **Категория:** Производительность / Загрузки / I/O и Память
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt:102-116`; `DownloadStorage.kt:101`; `Downloads.kt:37-47, 244-272`
- **Затронутые классы и функции:** `TrackDownloadWorker.doWork`, `DownloadStorage.freeBytes`, `Downloads.reconcile`, `reconcileTrack`, `commandLocks`, `trackLocks`
- **Подробное описание:**
  1. `ProgressListener` в `TrackDownloadWorker` вызывает `StatFs(...).availableBytes` на **каждом** блоке данных до проверки 750 мс таймера (сотни syscalls/с).
  2. На холодном старте `Downloads.reconcile()` читает `allDownloads()` и для **каждой** записи (включая тысячи `"complete"`) захватывает оба `Mutex` и делает отдельный `SELECT dao.download(id)`.
  3. `ConcurrentHashMap<String, Mutex>` `commandLocks` и `trackLocks` никогда не очищаются.
- **Первопричина:** Отсутствие троттлинга `StatFs`, отсутствие фильтрации нетерминальных записей до цикла `reconcile()` и сильные ссылки в мапах локов.
- **Условия возникновения:** Любая активная загрузка; холодный старт при 500–5 000+ скачанных треков.
- **Сценарий воспроизведения:** Скачать 1 000 треков и перезапустить приложение — `reconcile()` делает 1 001 SQL-запрос и создаёт 2 000 `Mutex`.
- **Последствия для пользователя:** Замедление фонового старта и лишние системные вызовы/блокировки SQLite.
- **Подтверждение проблемы кодом или результатами тестирования:** `TrackDownloadWorker.kt:102-106` и `Downloads.kt:244-256`.
- **Рекомендуемый способ исправления:** Троттлить `StatFs` (раз в 500–1000 мс / 512 КБ), фильтровать активные состояния до `commandLock` в `reconcile()`, очищать/переиспользовать незанятые `Mutex` с сохранением независимости треков.
- **Риски исправления:** Сохранить независимость блокировок разных треков для `DownloadCancellationTest` (не использовать узкий striped pool, а очищать по счётчику ссылок или weak-ссылкам).
- **Необходимые регрессионные тесты:** `DownloadCancellationTest`, `DownloadWorkerContractTest`, `DownloadRetryDeferralTest`.

##### PERF-012
- **Уникальный ID:** `PERF-012`
- **Название проблемы:** Избыточные вычисления и аллокации в `DesktopLibraryConverter.machineFingerprint`, парсинге треков VK (`Jsoup.parse` 3 раза на трек), наивном $O(W \cdot H \cdot R)$ размытии `CoverAtmospheres.blur` и `BackupCodec.JsonShape.whitespace()`
- **Категория:** Производительность / CPU / RAM / Импорт и графика
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DesktopLibraryConverter.kt:68-70, 219-232`; `VkPlaylistClient.kt:918-921, 953-956`; `ui/ArtworkAtmosphere.kt:86-102`; `data/BackupCodec.kt:609`
- **Затронутые классы и функции:** `DesktopLibraryConverter.convert`, `machineFingerprint`, `ParsedVkPageBuilder.parseArrayTrack`, `parseObjectTrack`, `CoverAtmospheres.blur`, `BackupCodec.JsonShape.whitespace`
- **Подробное описание:**
  1. `DesktopLibraryConverter.convert` считает дорогостоящий `machineFingerprint` по всем 222 000 строкам даже когда есть `stableIdentity != null` и результат отпечатка вообще не используется.
  2. `VkPlaylistClient` вызывает полный `Jsoup.parse(...).text()` трижды на каждый трек (3 000 DOM на плейлист из 1 000 треков), даже для обычных строк без `<` и `&`.
  3. `CoverAtmospheres.blur` делает 4 прохода вложенным циклом `-radius..radius` (~1.45 млн итераций на `112x112` с `r=14`).
  4. `JsonShape.whitespace()` аллоцирует новый `listOf(...)` на каждый пробельный символ.
- **Первопричина:** Неленивое вычисление `fingerprint`, избыточный вызов `Jsoup.parse`, наивный алгоритм blur и аллокация списка в горячем цикле.
- **Условия возникновения:** Импорт большой БД с ПК с `portable_library_id`, парсинг крупных плейлистов VK, открытие Branded-плейлистов, разбор JSON-кэшей.
- **Сценарий воспроизведения:** Импортировать БД ПК с 15 000 треков и плейлист VK на 1 000 треков — пики heap и CPU.
- **Последствия для пользователя:** Лишние задержки импорта и всплески нагрузки на GC/CPU.
- **Подтверждение проблемы кодом или результатами тестирования:** `DesktopLibraryConverter.kt:68-70`, `VkPlaylistClient.kt:918-921`, `ArtworkAtmosphere.kt:92`, `BackupCodec.kt:609`.
- **Рекомендуемый способ исправления:** Вычислять `machineFingerprint` только при `stableIdentity == null`, добавить быстрый путь без `Jsoup.parse` при отсутствии `'<'`/`'&'`, заменить `blur` на $O(W \cdot H)$ running-sum, проверять символы пробелов без `listOf(...)`.
- **Риски исправления:** Сверить нормализацию пробелов в `VkPlaylistClientTest`.
- **Необходимые регрессионные тесты:** `DesktopLibraryConverterTest`, `DesktopLibraryImportTest`, `VkPlaylistClientTest`, `BackupCodecTest`, `BrandedPlaylistPageTest`.

##### PERF-014
- **Уникальный ID:** `PERF-014`
- **Название проблемы:** Блокировка `SimpleCache` на весь перебор спанов в `StreamingCacheEvictor.setLimit`, повторные `listFiles()`/`Regex` в `LyricsDiskCache`, синхронный `fsync` в `PreferenceResets.acknowledge` и отдельный `OkHttpClient` + дефолтные лимиты кэша Coil в `ImageHttp`
- **Категория:** Производительность / Кэширование / Хранилище / RAM и сеть
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/StreamingCacheEvictor.kt:14-20`; `data/LyricsDiskCache.kt:93, 112-113`; `data/PreferencesLayer.kt:285-294` *(ср. `ui/state/SettingsViewModel.kt:19`)*; `data/ImageHttp.kt:36-46`
- **Затронутые классы и функции:** `StreamingCacheEvictor.setLimit`, `LyricsDiskCache.write`, `PreferenceResets.acknowledge`, `ImageHttp.client`, `ImageHttp.loader`
- **Подробное описание:**
  1. `StreamingCacheEvictor.setLimit` под монитором `synchronized(cache)` перебирает все спаны с повторным `cache.getCachedSpans(span.key).contains(span)` ($O(S^2/K)$), блокируя `SimpleCache` для `ExoPlayer`.
  2. `LyricsDiskCache.write` дважды вызывает `listFiles()` и дважды заново компилирует `Regex`, хотя константы уже есть в `companion object`.
  3. *(Уточнение 9A:)* `SettingsViewModel.kt:19` оборачивает вызов в `Dispatchers.IO`, однако сам метод `PreferenceResets.acknowledge` в `PreferencesLayer.kt:285-294` выполняет синхронный `fd.sync()` на потоке вызывающего (риск для любых других прямых вызовов).
  4. `ImageHttp` создаёт отдельный `OkHttpClient` со своим пулом потоков/соединений и полагается на дефолтные квоты Coil 3 без явного лимита.
- **Первопричина:** Неоптимальные операции обслуживания кэшей, отсутствие `suspend`/IO-гарантии в `acknowledge` и раздельные HTTP/Coil квоты.
- **Условия возникновения:** Смена квоты стриминг-кэша при сотнях HLS-спанов, запись текстов, загрузка множества обложек.
- **Сценарий воспроизведения:** Накопить HLS-спаны в `cacheDir/audio` и уменьшить лимит кэша во время воспроизведения — возможна пауза буферизации под `synchronized(cache)`.
- **Последствия для пользователя:** Кратковременные паузы при смене квоты, лишние потоки OkHttp и дисковые листинги.
- **Подтверждение проблемы кодом или результатами тестирования:** `StreamingCacheEvictor.kt:14-20`, `LyricsDiskCache.kt:93, 112`, `ImageHttp.kt:36-46`, `PreferencesLayer.kt:285-294`.
- **Рекомендуемый способ исправления:** Убрать $O(S^2/K)$ в `setLimit` и пропускать при неизменном лимите; переиспользовать `companion` `Regex` и 1 `listFiles()` в `LyricsDiskCache.write`; сделать `acknowledge` `suspend` на `Dispatchers.IO`; шарить `ConnectionPool`/`Dispatcher` и задать явные лимиты Coil `DiskCache`/`MemoryCache`.
- **Риски исправления:** Проверить `StreamingCacheEvictorTest` на рекурсивном удалении спанов.
- **Необходимые регрессионные тесты:** `StreamingCacheEvictorTest`, `LyricsDiskCacheTest`, `ImageHttpTest`, `PreferencesStoreTest`.

#### Вероятные дефекты (`PERF`: 1)

##### PERF-015
- **Уникальный ID:** `PERF-015`
- **Название проблемы:** Каждые 5 секунд запись чекпоинта истории во время воспроизведения триггерит тяжёлые пересчёты статистики (`reportSnapshot`) и умных плейлистов (`allDiscoveryCandidates`) *(пересечение с `ARCH-009` по `DiscoveryController`)*
- **Категория:** Производительность / База данных / Батарея и CPU
- **Приоритет:** `P3`
- **Статус подтверждения:** Вероятный дефект *(влияние зависит от открытого экрана статистики/профиля/умного плейлиста и размера БД)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/PlaybackService.kt:516-519`; `data/ListeningReports.kt:146-164`; `Models.kt:250-291`; `DiscoveryController.kt:162-183`
- **Затронутые классы и функции:** `PlaybackService` (`checkpointPolling`), `ListeningReports.observe`, `observeSummary`, `LibraryDao.reportSnapshot`, `DiscoveryController.smartTrackState`
- **Подробное описание:** Во время проигрывания `PlaybackService` каждые 5 с обновляет `history` (`putSession`). Если открыт экран статистики, профиля или умного плейлиста, каждая 5-секундная инвалидация таблицы `history` перезапускает 5 агрегаций `reportSnapshot` (до 365 веток `CASE WHEN`), полный проход `observeSummary` и через 350 мс `allDiscoveryCandidates` по всей базе.
- **Первопричина:** Отсутствие троттлинга фоновых пересчётов отчётов/умных плейлистов на 5-секундные тики таблицы `history`.
- **Условия возникновения:** Активное воспроизведение при открытом экране статистики, профиля или умного плейлиста на большой БД.
- **Сценарий воспроизведения:** Открыть «Статистика прослушивания» («Всё время») при включённой музыке на большой истории — регулярные 5-секундные спайки SQLite.
- **Последствия для пользователя:** Периодическая нагрузка на CPU/SQLite и расход батареи.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaybackService.kt:517-518`, `Models.kt:250-251`, `DiscoveryController.kt:130`.
- **Рекомендуемый способ исправления:** Троттлить фоновое автообновление `ListeningReports` (раз в 15–30 с) и увеличить дебаунс `limitedDiscoveryRefresh` для тиков истории.
- **Риски исправления:** Проверить ожидания тестов статистики на скорость обновления счётчика `listenedMs`.
- **Необходимые регрессионные тесты:** `ListeningReportsDaoTest`, `ListeningReportsTest`, `SmartPlaylistMigrationTest`, `ProfilePlayerComponentsTest`.

#### Предложения по улучшению (`PERF`: 2)

##### PERF-013
- **Уникальный ID:** `PERF-013`
- **Название проблемы:** Дубликат JPEG в `onboarding-artists` (`5.jpg` == `6.jpg`), синхронное чтение JSON и не-ленивая сетка в `WelcomeWizardScreen`, отсутствие Baseline Profile и двойной `DiscoveryController` *(забирает п.1 из `UI-023`)*
- **Категория:** Производительность / Сборка и ассеты / Холодный старт / Онбординг
- **Приоритет:** `P4` *(реклассифицировано при верификации 9A с `P3` в предложения по улучшению)*
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/assets/onboarding-artists/{5.jpg, 6.jpg, sources.json:33-43}`; `ui/WelcomeWizardScreen.kt:280-285, 304-314`; `MainActivity.kt:73-82, 262`; `ui/state/LibraryViewModel.kt:27`; `ui/state/HomeViewModel.kt:13`; `app/build.gradle:53`; `gradle.properties:8`
- **Затронутые классы и функции:** `WelcomeArtists`, `MainActivity`, `HomeViewModel`, `LibraryViewModel`
- **Подробное описание:**
  1. `5.jpg` и `6.jpg` (`KAI ANGEL` и `9mice`) побайтово идентичны (15 901 байт, общий `source_url` в `sources.json`).
  2. `WelcomeArtists` синхронно читает и парсит `sources.json` на UI-потоке и рендерит карточки в не-ленивом `Column`.
  3. `MainActivity` сразу инициализирует все 10 ViewModels (с двумя независимыми `DiscoveryController` — см. также `ARCH-015`).
  4. Отсутствует `androidx.profileinstaller` / Baseline Profile, а wildcard-импорты `material-icons-extended` замедляют debug-компиляцию.
- **Первопричина:** Огрехи подготовки ассетов онбординга, отсутствие асинхронной загрузки JSON, ранний доступ ко всем VM и отсутствие Baseline Profile.
- **Условия возникновения:** Первый запуск (онбординг) и холодный старт Compose.
- **Сценарий воспроизведения:** Дойти до шага 4 мастера настройки — синхронное чтение `sources.json` на `Main` и одинаковое фото у двух карточек.
- **Последствия для пользователя:** Одинаковая картинка у 2 артистов, микрозадержка шага онбординга и более медленный прогрев JIT при холодном старте.
- **Подтверждение проблемы кодом или результатами тестирования:** Проверка SHA-256 `5.jpg` == `6.jpg`, `WelcomeWizardScreen.kt:280-285`, `app/build.gradle:53`.
- **Рекомендуемый способ исправления:** Загружать `sources.json` на `Dispatchers.IO`, использовать `LazyVerticalGrid`, заменить `6.jpg` на актуальное фото, добавить Baseline Profile и убрать wildcard-импорты иконок.
- **Риски исправления:** Аккуратно согласовать скролл шапки при переходе на `LazyVerticalGrid` на шаге 4.
- **Необходимые регрессионные тесты:** `WelcomeAndLyricsStateTest`, `MainActivityBootstrapTest`, `AuditUiRegressionTest`.

##### PERF-016
- **Уникальный ID:** `PERF-016`
- **Название проблемы:** Холодно-стартовая загрузка до 8 МБ JS-бандлов в `String` при поиске `SoundCloudClient.scrapeId()`, последовательная пагинация в `VkPlaylistClient.resolveFromPlaylist()` и лишний `listFiles()` в `enqueueWelcomeWork` *(пересечение с `DL-010`, `DL-012`)*
- **Категория:** Производительность / Сеть / RAM и трафик
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Sources.kt:165-174`; `VkPlaylistClient.kt:457-476`; `BackgroundSetupWorkers.kt:77-87`
- **Затронутые классы и функции:** `SoundCloudClient.scrapeId`, `VkPlaylistClient.resolveFromPlaylist`, `enqueueWelcomeWork`
- **Подробное описание:** `scrapeId()` при каждом холодном старте грузит до 3 JS-бандлов до 8 МБ целиком в UTF-16 `String` (до 16 МБ в heap); `resolveFromPlaylist` листает до 25 страниц последовательно; `enqueueWelcomeWork` сканирует `filesDir.listFiles()` на каждом запуске приложения даже после завершения онбординга.
- **Первопричина:** Отсутствие потокового поиска `client_id` + кэширования (`DL-010`), отсутствие флага наличия staging-файлов.
- **Условия возникновения:** Холодный старт приложения и первое обращение к SoundCloud/VK.
- **Сценарий воспроизведения:** Перезапустить приложение и сделать поиск в SoundCloud — скачиваются мегабайты JS-бандлов.
- **Последствия для пользователя:** Лишний мобильный трафик и временные аллокации памяти.
- **Подтверждение проблемы кодом или результатами тестирования:** `Sources.kt:168-171`, `VkPlaylistClient.kt:461-474`, `BackgroundSetupWorkers.kt:77-87`.
- **Рекомендуемый способ исправления:** Кэшировать `clientId` на диск (`DL-010`), искать `client_id` потоково по чанкам без 16 МБ `String` и пропускать `listFiles()` при отсутствии setup-флага.
- **Риски исправления:** Сохранить перескрапинг при 401/403 (включая `resolve(rendition)`).
- **Необходимые регрессионные тесты:** `SoundCloudSingleFlightTest`, `SourceContractTest`, `VkPlaylistClientTest`.

### 6.7. Базы данных, хранение и безопасность (`DBSEC-001`..`DBSEC-014` — 14 проблем)

#### Подтверждённые баги (`DBSEC`: 10)

##### DBSEC-001
- **Уникальный ID:** `DBSEC-001`
- **Название проблемы:** [НЕОБРАТИМАЯ ПОТЕРЯ ДАННЫХ] Временная ошибка Android Keystore при расшифровке классифицируется как повреждение записи и необратимо удаляет OAuth-токены (`ProviderSecretCipher.open` / `ProviderConnections.load`)
- **Категория:** Базы данных и хранение / Безопасность учётных данных / Android Keystore
- **Приоритет:** `P0`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/SecureProviderStore.kt:124-133`; `ProviderConnections.kt:99-165` (`108-125, 138, 161-162`)
- **Затронутые классы и функции:** `ProviderSecretCipher.open`, `ProviderConnections.load`, `recover`, `removeCorrupt`
- **Подробное описание:**
  1. `ProviderSecretCipher.open` перехватывает **любой** `Exception` от `Cipher.getInstance` / `cipher.init` / `cipher.doFinal` (`KeyStoreException`, `ProviderException`, временный сбой StrongBox/TEE/KeyMint) в `catch (_: Exception)` и преобразует его в `ProviderCredentialCorruptException`.
  2. `ProviderConnections.load()` при получении `ProviderCredentialCorruptException` немедленно вызывает `removeCorrupt(key)` → `store.remove(key)`, безвозвратно стирая `spotify_config` (включая пользовательский `Client ID`), `spotify_token`, `spotify_pending`, `yandex_token` и `yandex_user`.
  3. Кроме того, даже при `RecordState.UNREADABLE` `load()` всё равно выставляет `initialized = true` (`line 162`), блокируя повторное чтение токенов до перезапуска процесса, а `store.write("spotify_pending", ...)` (`line 138`) не защищён от сбоя Keystore.
- **Первопричина:** Слишком широкий `catch (_: Exception)` в `ProviderSecretCipher.open` и безусловная установка `initialized = true` в `ProviderConnections.load`.
- **Условия возникновения:** Временный сбой Android Keystore / аппаратного TEE при старте приложения, после OTA-обновления или блокировки хранилища ключей.
- **Сценарий воспроизведения:**
  1. Авторизоваться в Spotify и/или Яндекс Музыке.
  2. При холодном старте Keystore возвращает `ProviderException` / `KeyStoreException` внутри `Cipher.init` / `doFinal`.
  3. `ProviderSecretCipher.open` бросает `ProviderCredentialCorruptException`, `ProviderConnections.load()` удаляет зашифрованные записи с диска.
- **Последствия для пользователя:** **[НЕОБРАТИМАЯ ПОТЕРЯ ДАННЫХ]** Пользователь теряет сохранённые токены Яндекс Музыки и Spotify (включая `Client ID`), либо до перезапуска приложения остаётся без авторизации при `UNREADABLE`.
- **Подтверждение проблемы кодом или результатами тестирования:** `SecureProviderStore.kt:124-133` и `ProviderConnections.kt:113, 138, 161-162`.
- **Рекомендуемый способ исправления:** Классифицировать как `ProviderCredentialCorruptException` только реальное повреждение шифротекста/тега (`AEADBadTagException`, `BadPaddingException`, `IllegalBlockSizeException`), а системные ошибки Keystore (`ProviderException`, `KeyStoreException`, `InvalidKeyException`) переводить в `ProviderCredentialUnavailableException` без удаления; выставлять `initialized = true` только при отсутствии `RecordState.UNREADABLE` и обернуть `store.write("spotify_pending", ...)` в `try/catch`.
- **Риски исправления:** При постоянной инвалидации ключа устройством запись останется на диске до явного `logout`/перезаписи пользователем.
- **Необходимые регрессионные тесты:** Юнит-тесты `SecureProviderStoreTest` и `ProviderConnectionsTest`: `AEADBadTagException` → `CORRUPT` (удаляется), `ProviderException`/`KeyStoreException` → `UNREADABLE` (сохраняется на диске и читается при повторном `load()`).

##### DBSEC-002
- **Уникальный ID:** `DBSEC-002`
- **Название проблемы:** Повреждённый или не-UUID идентификатор в `nedotify_library_id` навсегда выводит из строя экспорт, восстановление резервных копий и импорт библиотеки с ПК
- **Категория:** Базы данных и хранение / Резервное копирование
- **Приоритет:** `P1` *(скорректировано при верификации 9B с `P0`: в штатном режиме записывается валидный UUID, триггер требует внешнего повреждения файла или устаревших данных)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Preferences.kt:350-392`; `BackupCodec.kt:109-127, 498-500`; `LibraryBackupStorage.kt:18-26, 97-100`
- **Затронутые классы и функции:** `Preferences.libraryId`, `Preferences.readIdentity`, `BackupCodec.portable`, `BackupCodec.requireLibraryId`, `LibraryBackupStorage.export`, `applyRestore`
- **Подробное описание:** `Preferences.readIdentity()` возвращает любую непустую строку из `filesDir/nedotify_library_id` (и legacy-ключа `LEGACY_LIBRARY_ID`) без проверки формата UUID. При этом `BackupCodec.requireLibraryId()` строго требует валидный UUID и выбрасывает `BackupFormatException("неверный идентификатор библиотеки")`, намертво блокируя и экспорт, и восстановление любых резервных копий, и импорт библиотеки с ПК без механизма самовосстановления.
- **Первопричина:** Отсутствие UUID-валидации в `Preferences.readIdentity()` и `adoptLegacyIdentity()`.
- **Условия возникновения:** Файл `nedotify_library_id` (или legacy `library_id`) повреждён / содержит не-UUID строку.
- **Сценарий воспроизведения:** Записать `"corrupted"` в `nedotify_library_id` → любая попытка экспорта/импорта бэкапа или импорта ПК-базы падает с `BackupFormatException`.
- **Последствия для пользователя:** Полная блокировка резервного копирования, восстановления и переноса библиотеки.
- **Подтверждение проблемы кодом или результатами тестирования:** `Preferences.kt:350-388` и `BackupCodec.kt:498-500`.
- **Рекомендуемый способ исправления:** Проверять формат UUID в `readIdentity()` и `adoptLegacyIdentity()`, перевыпуская новый UUID (с записью в `PreferenceResets`) при невалидном содержимом и сохраняя проброс ошибок ввода-вывода ФС.
- **Риски исправления:** При смене битого ID локальные треки получат новые `portable-local:<sha256>` в будущих бэкапах, что безопасно для `local_track_aliases`.
- **Необходимые регрессионные тесты:** Юнит-тест `PreferencesStoreTest`: повреждённый `nedotify_library_id` / legacy `library_id` восстанавливается в валидный UUID, после чего `export()` и `restore()` проходят.

##### DBSEC-003
- **Уникальный ID:** `DBSEC-003`
- **Название проблемы:** Несогласованность `LOCAL_EXCLUSIONS` с восстановлением локальных треков и гонка `LibraryViewModel.favorite` / `addToPlaylist` мимо барьера `LibraryWrites`
- **Категория:** Базы данных и хранение / Конкурентность и целостность данных
- **Приоритет:** `P1` *(граничный с `P0`; скорректировано при верификации 9B: не уничтожает физические аудиофайлы, но вызывает необратимую потерю избранного/плейлиста при гонке и исключение локальных треков после restore)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:47-51, 738-749, 837-840`; `Models.kt:130-133, 182-186, 215-232`; `ui/state/LibraryViewModel.kt:38-46`; `data/LibraryWrites.kt:25-39, 74-94`
- **Затронутые классы и функции:** `LibraryRepository.libraryWrites`, `scanMediaStore`, `LibraryDao.favorite`, `restoreBackup`, `addToPlaylist`, `importPlaylist`, `LibraryViewModel.favorite`, `addToPlaylist`
- **Подробное описание:**
  1. При удалении локального трека `local:<id>` попадает в персистентный DataStore `LOCAL_EXCLUSIONS`. При возврате этого трека через `restoreBackup`, `favorite`, `addToPlaylist` или `importPlaylist` снимается только RAM-метка `DeletedTracks`, но `LOCAL_EXCLUSIONS` никогда не очищается — `scanMediaStore()` продолжает навечно пропускать этот трек.
  2. `LibraryViewModel.favorite` (`line 38`) и `addToPlaylist` (`line 46`) вызывают `repository.dao.*` **напрямую в обход `LibraryWrites`**. Пока `deleteTrack` внутри `libraryWrites.delete` ждёт записи в DataStore (`preferences.excludeLocalTrack`), `favorite`/`addToPlaylist` снимает `DeletedTracks.restore` и пишет строку в Room, которую завершающийся `dao.deleteTrack` немедленно сносит каскадом (либо `addLink` падает с `SQLiteConstraintException` при одновременном удалении плейлиста).
- **Первопричина:** Рассогласованное хранение исключений в `DeletedTracks` и `LOCAL_EXCLUSIONS` + прямой доступ `LibraryViewModel` к `LibraryDao` мимо `LibraryWrites`.
- **Условия возникновения:** Восстановление бэкапа / возврат удалённого локального трека; конкурентные действия удаления и добавления в избранное/плейлист.
- **Сценарий воспроизведения:** Запустить `deleteTrack("track-1")` и сразу нажать `favorite(track)` пока `excludeLocalTrack` на DataStore IO — лайк записывается в Room и тут же стирается `dao.deleteTrack`.
- **Последствия для пользователя:** Тихая потеря избранного/плейлиста при гонке, падение с `SQLiteConstraintException` и вечный пропуск восстановленных локальных треков при сканировании `MediaStore`.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:47-51, 748-749` и `LibraryViewModel.kt:38, 46`.
- **Рекомендуемый способ исправления:** Пропустить `favorite`, `addToPlaylist`, `importPlaylist`, `removeFromPlaylist`, `deletePlaylist` через `LibraryRepository` под `libraryWrites.guarded`, очищать `LOCAL_EXCLUSIONS` для восстановленных в `restoreBackup` / `favorite` / `addToPlaylist` / `importPlaylist` ID (`local:*`), проверять наличие плейлиста в `addToPlaylist` до вставки.
- **Риски исправления:** Сбрасывать `LOCAL_EXCLUSIONS` в `restoreBackup` именно для ID, присутствующих в восстановленном бэкапе (чтобы не вернуть намеренно удалённые до бэкапа треки), сохраняя порядок локов `libraryWrites -> Room transaction`.
- **Необходимые регрессионные тесты:** `LibraryWriteFenceTest` на гонку `deleteTrack` vs `favorite`/`addToPlaylist` и тест очистки `LOCAL_EXCLUSIONS` при `restoreBackup`.

##### DBSEC-004
- **Уникальный ID:** `DBSEC-004`
- **Название проблемы:** Таблица `history` (`ListeningSession`) не имеет `FOREIGN KEY` на `tracks(id)` — любая «осиротевшая» запись навсегда ломает экспорт резервной копии
- **Категория:** Базы данных и хранение / Целостность схемы Room
- **Приоритет:** `P2` *(скорректировано при верификации 9B с `P1`: `LibraryDao.deleteTrack` удаляет `history` внутри `@Transaction`, поэтому при штатной работе сироты не возникают — риск касается старых/повреждённых БД)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Models.kt:59-61, 142-144, 168-170, 292`; `BackupCodec.kt:110-125`; `LibraryBackupStorage.kt:20-25`; `app/schemas/ru.nedotify.app.data.LibraryDatabase/6.json`
- **Затронутые классы и функции:** `ListeningSession`, `LibraryDao.exportSnapshot`, `LibraryDao.deleteTrack`, `BackupCodec.portable`
- **Подробное описание:** В отличие от других зависимых таблиц Room, `history` не объявляет `ForeignKey(onDelete = CASCADE)` на `tracks(id)`. Если в `history` есть хотя бы одна строка без родительского `track` (от старых версий v1–v5 или сбоя), `BackupCodec.portable` (`123-124`) бросает `BackupFormatException("история ссылается на отсутствующий трек")` и полностью срывает экспорт бэкапа.
- **Первопричина:** Отсутствие декларативного `ForeignKey` на `history(trackId)` с версии схемы `1.json`–`6.json`.
- **Условия возникновения:** Наличие строки в `history` со ссылкой на отсутствующий `trackId` при экспорте резервной копии.
- **Сценарий воспроизведения:** При наличии висячей записи в `history` нажать «Создать резервную копию» — экспорт падает с `BackupFormatException`.
- **Последствия для пользователя:** Блокировка экспорта библиотеки при наличии остаточной висячей записи истории.
- **Подтверждение проблемы кодом или результатами тестирования:** `Models.kt:59-61` и `BackupCodec.kt:123-124`.
- **Рекомендуемый способ исправления:** Добавить `MIGRATION_6_7` с очисткой сирот (`INNER JOIN tracks`) и пересозданием таблицы `history` с `FOREIGN KEY(trackId) REFERENCES tracks(id) ON DELETE CASCADE`, а также фильтровать `exportSessions()` по существующим `tracks`.
- **Риски исправления:** Транзакция пересоздания таблицы при 100k записей займёт сотни миллисекунд — обязательно выполнять строго `INSERT INTO history_new SELECT h.* FROM history h INNER JOIN tracks t ON t.id = h.trackId`.
- **Необходимые регрессионные тесты:** `MigrationTestHelper` для `6 -> 7` с проверкой `PRAGMA foreign_key_check` и JVM-тест `BackupExportTest` на БД с висячей записью.

##### DBSEC-005
- **Уникальный ID:** `DBSEC-005`
- **Название проблемы:** [БЛОКИРОВКА ЗАПУСКА ПРИЛОЖЕНИЯ] Незащищённое чтение DataStore в `Preferences.resolveWelcomeGate` и игнорирование `smart_playlists`/`history` в `LibraryDao.hasUserData()`
- **Категория:** Базы данных и хранение / Надёжность запуска
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Preferences.kt:114-126, 224-236`; `Models.kt:93-94`; `ui/state/WelcomeViewModel.kt:40-65`
- **Затронутые классы и функции:** `Preferences.resolveWelcomeGate`, `LibraryDao.hasUserData`
- **Подробное описание:**
  1. `resolveWelcomeGate` (`Preferences.kt:227, 230`) вызывает `store.data.first()` и `queueStore.data.first()` напрямую, минуя `.catch { if (it is IOException) emit(emptyPreferences()) ... }` из `settingsData`/`queueData`. Не-коррупционное `IOException` при чтении файла очереди срывает запуск всего приложения в `startupError`.
  2. `LibraryDao.hasUserData()` (`Models.kt:93-94`) проверяет только `tracks` и `playlists`, игнорируя `smart_playlists` и `history` — при наличии только умных плейлистов/истории пользователю заново показывается мастер первого запуска.
- **Первопричина:** Обращение к сырому `dataStore.data` вместо защищённых потоков и неполный SQL в `hasUserData()`.
- **Условия возникновения:** Ошибка `IOException` на файле настроек/очереди при старте или наличие пользовательских данных только в `smart_playlists`/`history`.
- **Сценарий воспроизведения:** При `IOException` на `queueStore` в `resolveWelcomeGate` приложение не запускает медиатеку и уходит в экран ошибки запуска.
- **Последствия для пользователя:** Блокировка входа в приложение при сбое чтения очереди или повторный показ онбординга существующему пользователю.
- **Подтверждение проблемы кодом или результатами тестирования:** `Preferences.kt:227-230` и `Models.kt:93-94`.
- **Рекомендуемый способ исправления:** Использовать `settingsData.first()` и `queueData.first()` (с перехватом `IOException`) в `resolveWelcomeGate` и дополнить `hasUserData()` таблицами `smart_playlists` и `history`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тесты `PreferencesResetTest` / `PreferencesStoreTest` на `IOException` в `queueStore` и `hasUserData()` при наличии только `SmartPlaylist`.

##### DBSEC-006
- **Уникальный ID:** `DBSEC-006`
- **Название проблемы:** `AudioFileExporter.reapPublications` падает на отозванном/удалённом `MediaStore` URI и блокирует очистку временных `.m4a` файлов и журнала экспорта
- **Категория:** Хранение файлов / Очистка кэша и целостность
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/AudioFileExporter.kt:42-60, 122-127`
- **Затронутые классы и функции:** `AudioFileExporter.reapPublications`, `AudioFileExporter.pending`
- **Подробное описание:** `reapPublications` перебирает журнал экспорта и вызывает `ContentResolver.query` (`pending(uri)`) и `delete(uri)` без `try/catch`. Если один из экспортированных файлов был удалён или права на URI отозваны, `SecurityException`/`IllegalArgumentException` прерывает цикл, навсегда блокируя очистку оставшихся записей журнала и временных `cacheDir/audio-export-*.m4a`.
- **Первопричина:** Отсутствие изоляции исключений на уровне отдельного элемента цикла в `reapPublications`.
- **Условия возникновения:** Удалённый внешним способом файл или отозванный `MediaStore` URI из журнала незавершённых публикаций.
- **Сценарий воспроизведения:** Поместить в `audio-export-publications` недоступный URI → `reapPublications` падает на первой записи, не доходя до `cacheDir/audio-export-*.m4a`.
- **Последствия для пользователя:** Постоянная утечка места во внутреннем кэше (десятки мегабайт на трек) и «зависший» журнал.
- **Подтверждение проблемы кодом или результатами тестирования:** `AudioFileExporter.kt:42-52, 122-127`.
- **Рекомендуемый способ исправления:** Обернуть обработку каждой записи `journal` в `try/catch (e: Exception)` (пробрасывая `CancellationException`), с обязательным удалением локального `.m4a` и записи журнала.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `AudioFileExporterTest` с `ContentResolver`, бросающим `SecurityException`/`IllegalArgumentException`.

##### DBSEC-007
- **Уникальный ID:** `DBSEC-007`
- **Название проблемы:** Временная отладочная `CrashReportActivity` включена в release-манифест; `CrashReport` копирует полные стеки/причины исключений в буфер обмена и ломает стандартную цепочку обработки падений *(взаимодополняет `ARCH-010`)*
- **Категория:** Безопасность / Утечка диагностических данных и конфигурация релиза
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/AndroidManifest.xml:32`; `CrashReport.kt:19-95`; `NeDotifyApp.kt:36-39`
- **Затронутые классы и функции:** `CrashReport.install`, `CrashReportActivity`
- **Подробное описание:** Временная `CrashReportActivity` объявлена в основном `src/main/AndroidManifest.xml:32`, попадая в release-манифест (в отличие от `GalleryActivity` в `src/debug/`). В debug-сборке нажатие «Скопировать текст» копирует в системный `ClipboardManager` полный `Log.getStackTraceString(error)` + `error.cause` без санитизации URL/параметров, а процесс не завершается после падения.
- **Первопричина:** Размещение отладочной Activity в `src/main` и отсутствие фильтрации чувствительных строк перед копированием в буфер обмена.
- **Условия возникновения:** Постоянно в release-манифесте; при падении в debug-сборке.
- **Сценарий воспроизведения:** Release-манифест содержит `<activity android:name=".CrashReportActivity" ... />`; в debug при копировании стека URL с параметрами из исключения попадает в буфер обмена.
- **Последствия для пользователя:** Лишний отладочный компонент в release APK; утечка диагностических данных в clipboard и повреждённое состояние процесса в debug.
- **Подтверждение проблемы кодом или результатами тестирования:** `AndroidManifest.xml:32` и `CrashReport.kt:32-47, 75-78`.
- **Рекомендуемый способ исправления:** Удалить временный `CrashReport` / `CrashReportActivity` перед релизом (согласно комментарию в коде) либо перенести в `app/src/debug/` с выделенным процессом (`ARCH-010`) и санитизацией URL/секретов.
- **Риски исправления:** Отсутствуют для release.
- **Необходимые регрессионные тесты:** Проверка merged release manifest на отсутствие `CrashReportActivity`.

##### DBSEC-008
- **Уникальный ID:** `DBSEC-008`
- **Название проблемы:** Создание дубликатов локальных треков (`document:` vs `local:`) при совместном использовании `MediaStore` и SAF (`importUris`/`attachLocal`) и перезапись пользовательской привязки при повторном сканировании *(забирает дедупликацию `document:`/`local:` из `FEAT-013`; см. также `PERF-005`)*
- **Категория:** Базы данных и хранение / Локальная библиотека
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:708-730, 748-763, 790-810, 852-861`; `Models.kt:124-129, 339-352`
- **Затронутые классы и функции:** `LibraryRepository.scanMediaStore`, `importUris`, `attachLocal`, `LibraryDao.localTrack`, `Track.preservingLibraryState`
- **Подробное описание:**
  1. `importUris` создаёт записи `"document:<uuid>"` с SAF URI, а `scanMediaStore` — `"local:<mediaStoreId>"` с MediaStore URI. Поиск дубликатов `dao.localTrack(uri.toString())` сравнивает строки URI, поэтому один и тот же файл попадает в библиотеку дважды.
  2. Если к записи `local:42` пользователь привязал другой файл через `attachLocal("local:42", anotherUri)`, следующее `scanMediaStore()` не находит совпадения по `dao.localTrack(...)`, формирует `Track("local:42", ...)` с метаданными файла №42, и `preservingLibraryState(old, refreshLocalMetadata = true)` оставляет `anotherUri`, но перезаписывает `title`, `artist`, `album`, `durationMs` и обложку данными от файла №42.
- **Первопричина:** Идентификация файлов по строковому равенству разнотипных `Uri` и перезапись метаданных по `id = "local:<mediaId>"` без проверки смены `localUri`.
- **Условия возникновения:** Одновременное использование `scanMediaStore` и `importUris` / `attachLocal` на одном устройстве.
- **Сценарий воспроизведения:** Импортировать файл через SAF и просканировать MediaStore → появляется дубликат; перепривязать `local:42` через `attachLocal` и снова просканировать → метаданные перезаписываются старыми.
- **Последствия для пользователя:** Дубликаты локальных треков и рассинхронизация названия/обложки с реальным аудиофайлом.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:712-713, 748-762, 852-861` и `Models.kt:344-351`.
- **Рекомендуемый способ исправления:** Не перезаписывать метаданные существующей записи `local:<id>` при несовпадающем непустом `localUri`; сопоставлять SAF и MediaStore через `DocumentsContract` / `MediaStore.getDocumentUri` и контент-отпечаток файла.
- **Риски исправления:** Учитывать права доступа к `Uri` и случай реального редактирования тегов того же файла.
- **Необходимые регрессионные тесты:** Тесты `attachLocal("local:42", docUri)` + `scanMediaStore` и дедупликации `importUris` + `scanMediaStore`.

##### DBSEC-009
- **Уникальный ID:** `DBSEC-009`
- **Название проблемы:** UI Spotify OAuth обходит надёжную точку входа `ProviderConnections.exchangeSpotifyRedirect` и переключает экран до проверки `state` *(комплементарен к `UI-002`)*
- **Категория:** Безопасность / Авторизация и жизненный цикл OAuth
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/MainActivity.kt:93-101`; `ui/state/ConnectionsViewModel.kt:202-205`; `data/ProviderConnections.kt:251-259`
- **Затронутые классы и функции:** `MainActivity.readOAuth`, `ConnectionsViewModel.handleSpotifyRedirect`, `ProviderConnections.exchangeSpotifyRedirect`
- **Подробное описание:** `ConnectionsViewModel.handleSpotifyRedirect` сразу выставляет `events.requestedRoute.value = "settings"` **до** проверки валидности `state` / `clientId` / сети, позволяя любому поддельному `nedotify://oauth/spotify` intent вызывать навигацию, и запускает обмен `code -> token` внутри `viewModelScope` `task { ... }` вместо устойчивого `exchangeSpotifyRedirect` на `applicationScope`.
- **Первопричина:** Немедленная навигация до валидации `state` и привязка `handleSpotifyRedirect` к `viewModelScope`.
- **Условия возникновения:** Возврат из OAuth или внешний deep-link с невалидным `state`; закрытие/пересоздание Activity во время обмена токена.
- **Сценарий воспроизведения:** Отправить intent `nedotify://oauth/spotify?state=invalid&code=fake` — приложение сразу переключает экран до проверки `state`.
- **Последствия для пользователя:** Реакция навигации на невалидные deep-link и риск потери UI-подтверждения входа при пересоздании `ViewModel`.
- **Подтверждение проблемы кодом или результатами тестирования:** `ConnectionsViewModel.kt:202-205` vs `ProviderConnections.kt:251-259`.
- **Рекомендуемый способ исправления:** Проверять наличие совпадающего `pending` (`state`) до навигации (`UI-002`) и выполнять обмен токена через `exchangeSpotifyRedirect` на `applicationScope`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `ConnectionsViewModel.handleSpotifyRedirect`: поддельный `state` не меняет `events.requestedRoute`.

##### DBSEC-010
- **Уникальный ID:** `DBSEC-010`
- **Название проблемы:** Аутентифицированный запрос публичного плейлиста Яндекс Музыки нового формата `playlists/<uuid>` ограничен 2 МБ вместо 8 МБ (`providerPayloadLimit`)
- **Категория:** Безопасность и сеть / Ограничения payload
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ProviderAuth.kt:130-131`; `PlaylistLinkImporter.kt:90-94, 186-190`; `CatalogProviders.kt:187-194`
- **Затронутые классы и функции:** `providerPayloadLimit`, `PlaylistLink.parse`, `PlaylistLinkImporter.yandex`, `YandexCatalog.playlistLinkPreview`
- **Подробное описание:** Для гостя `PlaylistLinkImporter` запрашивает `playlist/<uuid>` с лимитом 8 МБ, а для авторизованного пользователя `providerPayloadLimit("yandex", path)` даёт `ACCOUNT_MAX_BYTES` (8 МБ) только для `path.startsWith("users/")`, оставляя для `playlist/<uuid>` лимит 2 МБ (`DEFAULT_MAX_BYTES`). Крупные плейлисты падают именно у авторизованных пользователей.
- **Первопричина:** Условие `path.startsWith("users/")` в `providerPayloadLimit` не обновлено под `playlist/<uuid>`.
- **Условия возникновения:** Авторизованный пользователь Яндекс Музыки импортирует крупный плейлист по ссылке `music.yandex.ru/playlists/<uuid>` с JSON-ответом 2–8 МБ.
- **Сценарий воспроизведения:** Импортировать плейлист ~800–1000 треков по UUID-ссылке при подключённом Яндексе → ошибка превышения 2 МБ.
- **Последствия для пользователя:** Отказ импорта крупных плейлистов Яндекса у авторизованных пользователей.
- **Подтверждение проблемы кодом или результатами тестирования:** `ProviderAuth.kt:130-131` и `PlaylistLinkImporter.kt:93, 188-190`.
- **Рекомендуемый способ исправления:** Разрешать `ProviderPayload.ACCOUNT_MAX_BYTES` в `providerPayloadLimit` также для `path.startsWith("playlist/")`.
- **Риски исправления:** Минимальные (`ProviderPayload.parse` уже ограничивает глубину JSON до `MAX_DEPTH = 32`).
- **Необходимые регрессионные тесты:** Юнит-тест `providerPayloadLimit("yandex", "playlist/<uuid>") == ACCOUNT_MAX_BYTES`.

#### Вероятные дефекты (`DBSEC`: 2)

##### DBSEC-011
- **Уникальный ID:** `DBSEC-011`
- **Название проблемы:** Использование незащищённой кастомной URI-схемы OAuth (`nedotify://oauth/spotify`) теоретически допускает перехват редиректа сторонним приложением (DoS / перехват `code` и `state`)
- **Категория:** Безопасность / OAuth & Deep Links
- **Приоритет:** `P3` *(скорректировано при верификации 9B с `P2`: PKCE защищает обмен `code` без `code_verifier`, а у клиента с пользовательским `Client ID` нет собственного домена для App Links)*
- **Статус подтверждения:** Вероятный дефект
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/AndroidManifest.xml:25-30`; `res/values/spotify_callback.xml:3`; `debug/res/values/spotify_callback.xml:3`; `data/AuthPkce.kt:109-111`; `MainActivity.kt:93-101`
- **Затронутые классы и функции:** Intent-filter `MainActivity`, `AuthPkce.redirectUri`, `MainActivity.readOAuth`
- **Подробное описание:** Для OAuth Spotify в release используется простая схема `nedotify://oauth/spotify` вместо verified HTTPS App Links (`autoVerify="true"`) или reverse-DNS схемы `ru.nedotify.app://oauth/spotify`. Хотя PKCE S256 (48 байт `SecureRandom`) и constant-time проверка `state` не дают обменять перехваченный `code` на токен, стороннее приложение с тем же intent-filter может вызвать chooser или перехватить редирект (DoS входа).
- **Первопричина:** Отсутствие собственного домена с `assetlinks.json` и использование короткого имени схемы `nedotify` в release.
- **Условия возникновения:** Наличие на устройстве вредоносного или конфликтующего приложения с такой же URI-схемой.
- **Сценарий воспроизведения:** Второе приложение регистрирует `nedotify://oauth/spotify` и перехватывает возврат из браузера.
- **Последствия для пользователя:** Конфликт выбора приложения / срыв входа Spotify при атаке на устройстве.
- **Подтверждение проблемы кодом или результатами тестирования:** `AndroidManifest.xml:25-30` и `spotify_callback.xml:3` (при этом debug-сборка корректно отделена в `ru.nedotify.app.debug`).
- **Рекомендуемый способ исправления:** При появлении домена перейти на HTTPS App Links, либо задокументировать риск и планировать миграцию на reverse-DNS `ru.nedotify.app://oauth/spotify` (RFC 8252).
- **Риски исправления:** Смена Redirect URI в release потребует от пользователей обновить настройки в их Spotify Developer Dashboard.
- **Необходимые регрессионные тесты:** `AuthPkceTest.buildVariantsAcceptOnlyTheirOwnCallback`.

##### DBSEC-012
- **Уникальный ID:** `DBSEC-012`
- **Название проблемы:** Жёсткие верхние лимиты экспорта `BackupCodec` (`MAX_TRACKS = 20_000`, `MAX_PLAYLISTS = 2_000`, `MAX_BYTES = 16 MB`) при отсутствии ограничений на рост таблиц Room
- **Категория:** Базы данных и хранение / Резервное копирование и масштабирование
- **Приоритет:** `P2` *(граничный с `P3`; проявляется только на экстремально крупных библиотеках)*
- **Статус подтверждения:** Вероятный дефект
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/BackupCodec.kt:42-52, 110-127, 158-175`; `BackupExport.kt:1-32`; `LibraryBackupStorage.kt:18-38`
- **Затронутые классы и функции:** `BackupCodec`, `BackupExport.prepare`, `LibraryBackupStorage.export`
- **Подробное описание:** Для `history` реализована автоматическая обрезка до 100 000 записей (`droppedSessions`), но `tracks` (20 000), `playlists` (2 000), `links` (100 000) и итоговый несжатый JSON (16 МБ) при превышении приводят к полному отказу экспорта, хотя локальная БД в Room не ограничена.
- **Первопричина:** Лимит монолитного несжатого JSON-файла в `BackupCodec`.
- **Условия возникновения:** Библиотека > 20 000 треков или > 16 МБ несжатого JSON.
- **Сценарий воспроизведения:** Накопить > 20 000 треков и попытаться экспортировать резервную копию — отказ в `BackupCodec.validate()`.
- **Последствия для пользователя:** Невозможность экспорта очень крупной фонотеки.
- **Подтверждение проблемы кодом или результатами тестирования:** `BackupCodec.kt:43-51`.
- **Рекомендуемый способ исправления:** Рассмотреть сжатие gzip (формат v4 со счётчиком распакованных байт против zip-бомб) или экспорт без истории / с предупреждением при приближении к лимиту.
- **Риски исправления:** Сохранить обратную совместимость чтения v1–v3 и строгий лимит декомпрессии.
- **Необходимые регрессионные тесты:** Тесты `BackupCodecTest`/`BackupExportTest` на архив > 16 МБ несжатого JSON и лимит распаковки.

#### Предложения по улучшению (`DBSEC`: 2)

##### DBSEC-013
- **Уникальный ID:** `DBSEC-013`
- **Название проблемы:** Тесты схемы Room отстают от версии 6: опечатка `schema(5)` в `LibraryMigrationJvmTest.kt:91` и отсутствие `MigrationTestHelper` для `MIGRATION_5_6` в `androidTest` *(исправлено по верификации 9B)*
- **Категория:** Базы данных / Тестирование миграций
- **Приоритет:** `P4` *(реклассифицировано при верификации 9B с `P3`: пробел в тестовом покрытии, сама `MIGRATION_5_6` корректна)*
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/test/java/ru/nedotify/app/data/LibraryMigrationJvmTest.kt:53-57, 90-91`; `app/src/main/java/ru/nedotify/app/data/Models.kt:354-362`; `app/src/androidTest/java/ru/nedotify/app/data/`
- **Затронутые классы и функции:** `LibraryMigrationJvmTest.theExportedSchemaDescribesTheEntitiesOfTheModule`, `LibraryDatabase.MIGRATION_5_6`
- **Подробное описание:** *(Исправление фактической неточности 9B:)* Строки `53-56` в `LibraryMigrationJvmTest.kt` **реально** прогоняют `LibraryDatabase.MIGRATION_5_6.migrate(adapter)` и проверяют `signature(db)` против `6.json` (включая индексы). Однако в отдельном тесте `export_targets_room_v6_schema` / проверке колонок на строке `91` захардкожено `schema(5)` вместо `schema(6)`, а среди 12 файлов `androidTest/data/` отсутствует `MigrationTestHelper`-тест конкретно для `MIGRATION_5_6`.
- **Первопричина:** Забытая строка `schema(5)` на `line 91` и недописанный инструментальный тест при поднятии БД до v6.
- **Условия возникновения:** Обновление схемы Room до v6/v7+.
- **Сценарий воспроизведения:** Инспекция `LibraryMigrationJvmTest.kt:91` и `androidTest/java/ru/nedotify/app/data/`.
- **Последствия для пользователя:** Снижение гарантий раннего обнаружения дрейфа схемы (актуальная `MIGRATION_5_6` проверена статически и через JVM-тест на строках 53–56).
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryMigrationJvmTest.kt:53-56, 91`.
- **Рекомендуемый способ исправления:** Исправить `schema(5)` на `schema(6)` (или извлекать `@Database(..., version = N)` динамически) и добавить `MigrationTestHelper` для `5->6` и `1->6` в `androidTest`.
- **Риски исправления:** Отсутствуют.
- **Необходимые регрессионные тесты:** `LibraryMigrationJvmTest` и `LibraryDatabaseTest` (`5->6`).

##### DBSEC-014
- **Уникальный ID:** `DBSEC-014`
- **Название проблемы:** `LibraryDao.recent()` не фильтрует нулевые сессии (`h.listenedMs > 0`), в отличие от `reportHistory` и `DISCOVERY_CANDIDATES_SQL`
- **Категория:** Базы данных и хранение / Консистентность запросов
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/Models.kt:282-284, 292-293`
- **Затронутые классы и функции:** `LibraryDao.recent`
- **Подробное описание:** Запросы статистики и рекомендаций фильтруют `listenedMs > 0`, но `LibraryDao.recent()` (`Models.kt:292`) не содержит `WHERE h.listenedMs > 0`, из-за чего импортированные из старого бэкапа нулевые сессии (`listenedMs == 0`) попадают в блок «Недавно прослушанные».
- **Первопричина:** Несогласованность SQL-предикатов по таблице `history`.
- **Условия возникновения:** Наличие в `history` строк с `listenedMs = 0` из резервной копии.
- **Сценарий воспроизведения:** Восстановить бэкап с сессией `listenedMs = 0` — трек виден в `recent()`, но игнорируется статистикой.
- **Последствия для пользователя:** Незначительная несогласованность «Недавних» и отчётов.
- **Подтверждение проблемы кодом или результатами тестирования:** `Models.kt:282-284, 292`.
- **Рекомендуемый способ исправления:** Добавить `WHERE h.listenedMs > 0` в `LibraryDao.recent()`, предварительно убедившись, что UI/тесты не ожидают показа треков с `0 ms` сразу при старте воспроизведения.
- **Риски исправления:** Проверить ожидания тестов на `recent()` при старте сессии.
- **Необходимые регрессионные тесты:** DAO-тест `LibraryDao.recent()` на игнорирование записей с `listenedMs = 0`.

### 6.8. Рекомендации, импорты, тексты песен и прочие функции (`FEAT-001`..`FEAT-020` — 20 проблем)

#### Подтверждённые баги (`FEAT`: 16)

##### FEAT-001
- **Уникальный ID:** `FEAT-001`
- **Название проблемы:** «Мой Flow» и автовоспроизведение (`DiscoveryEngine.selectFlow`) не используют граф рекомендаций `RiffDiscoveryEngine`, дублируют одинаковые треки из разных источников и формируют полностью детерминированную повторяющуюся очередь
- **Категория:** Рекомендации и Flow (`Recommendations & Discovery`)
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:47-75, 144-154`; `ui/state/PlaybackConnection.kt:348-368`; `player/PlaybackService.kt:539-560`
- **Затронутые классы и функции:** `DiscoveryRanking.select`, `DiscoveryEngine.selectFlow`, `PlaybackConnection.startFlow`, `PlaybackService` (`autoplayPolling`)
- **Подробное описание:**
  1. `DiscoveryRanking.select` фильтрует кандидатов только по `row.track.id !in excluding`, не отсеивая кросс-источниковые дубликаты и варианты одного трека (`KnownRecordings` / `isDuplicateOrVariant`).
  2. Ранжирование в `DiscoveryRanking.select` (`68-69`) строго детерминировано (`compareBy ... thenByDescending { it.track.id }`) без фактора случайности.
  3. При исчерпании локальных треков `selectFlow` (`149-154`) обращается только к `starterTracks(artists)` (максимум 24 трека в сутки и пусто без выбора артистов в мастере), но никогда не вызывает `riff.recommendVibeTracks`.
- **Первопричина:** Отсутствие семантической дедупликации и рандомизации в `DiscoveryRanking.select` и отсутствие онлайн-расширения через `RiffDiscoveryEngine` в `selectFlow`.
- **Условия возникновения:** Повторный запуск «Мой Flow» при неизменной базе, наличие одного трека из нескольких источников, автовоспроизведение при небольшой библиотеке (<= 30 треков).
- **Сценарий воспроизведения:** Добавить 10 треков (включая дубль YouTube + SoundCloud) без артистов онбординга → запустить «Мой Flow» — дубли идут вместе, повторный запуск даёт идентичный порядок, после 10 треков автовоспроизведение глохнет.
- **Последствия для пользователя:** Повтор одинаковых песен, неразнообразный детерминированный Flow и остановка автовоспроизведения.
- **Подтверждение проблемы кодом или результатами тестирования:** `DiscoveryEngine.kt:54-73, 144-154` и `DiscoveryRankingTest.kt:41-49`.
- **Рекомендуемый способ исправления:** Отсеивать варианты треков через `RiffTrackIdentity.isDuplicateOrVariant`, добавить контролируемый jitter при интерактивном запуске и подключать `riff.recommendVibeTracks` в `selectFlow` при пустом `local` в онлайне (в пределах бюджета 5–8 с).
- **Риски исправления:** Соблюдать бюджет времени, чтобы не срабатывал 30-секундный таймаут `PlaybackConnection.startFlow`.
- **Необходимые регрессионные тесты:** Юнит-тесты `DiscoveryRanking.select` на отсев кросс-провайдерных дубликатов и `selectFlow` на онлайн-добор через `RiffDiscoveryEngine`.

##### FEAT-002
- **Уникальный ID:** `FEAT-002`
- **Название проблемы:** `DiscoveryEngine.recommendations()` генерирует до 5 `DailyMix` последовательно и блокирует отображение «Для тебя» на 60–120+ секунд; изменение `favoriteArtists` отменяет и перезапускает расчёт с нуля
- **Категория:** Рекомендации и производительность (`Recommendations / Performance`)
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:161-244`; `RiffDiscovery.kt:546-622`; `DiscoveryController.kt:44-77, 151-156`
- **Затронутые классы и функции:** `DiscoveryEngine.recommendations`, `RiffDiscoveryEngine.generateDailyMixes`, `RecommendationLoader`
- **Подробное описание:** `recommendations()` сначала вычисляет `recommendVibeTracks`, а затем вызывает `generateDailyMixes`, который в цикле `for (i in 0 until bucketCount)` запускает до 5 `recommendVibeTracks` **строго последовательно** (до 4 seed-запросов по 4.5–5 с + до 14 `resolveHint` до 2×5 с + поиск по артистам до 6 с каждый). Итог — 60–120+ секунд ожидания на холодном кэше без отображения готовой волны `wave`. Плюс `RecommendationLoader` сбрасывает весь прогресс при изменении `favoriteArtists`.
- **Первопричина:** Отсутствие параллелизма по бакетам в `generateDailyMixes` и отсутствие двухэтапного прогрессивного вывода `wave` → `dailyMixes`.
- **Условия возникновения:** Загрузка Главной при непустой истории и холодном дневном кэше.
- **Сценарий воспроизведения:** Очистить суточный кэш при >= 8 прослушанных треках разных артистов и открыть Главную — индикатор `loading = true` висит минуту и более.
- **Последствия для пользователя:** Долгий бесконечный спиннер на Главной и частая отмена загрузки до завершения.
- **Подтверждение проблемы кодом или результатами тестирования:** `RiffDiscovery.kt:589-620` и `DiscoveryEngine.kt:207-243`.
- **Рекомендуемый способ исправления:** Распараллелить бакеты `DailyMix` через `async` + общий `Semaphore` с жёстким общим дедлайном (12–15 с) и публиковать готовую `wave` до завершения `dailyMixes`.
- **Риски исправления:** Дедуплицировать `usedIds`/`usedKeys` после `awaitAll()` без гонок на общем `HashSet`.
- **Необходимые регрессионные тесты:** Тест генерации 5 `DailyMix` с искусственной задержкой 1.5 с на вызов и проверкой отсутствия дублей между миксами.

##### FEAT-003
- **Уникальный ID:** `FEAT-003`
- **Название проблемы:** Импорт и предпросмотр плейлистов Яндекс Музыки падает на плейлистах > 1000 треков, а гостевой парсер `parsePublicYandexPlaylist` теряет треки без вложенного объекта `track` *(пересечение с `SRCH-005` и `DBSEC-010`: фильтрация подкастов в `CatalogProviders.kt:205, 214` закреплена за `SRCH-005`; `PlaylistLinkImporter.kt` и лимит >1000 закреплены за `FEAT-003`)*
- **Категория:** Внешние интеграции и импорт плейлистов (`External Imports`)
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/PlaylistLinkImporter.kt:186-197, 237-248`; `CatalogProviders.kt:192-197`
- **Затронутые классы и функции:** `PlaylistLinkImporter.yandex`, `parsePublicYandexPlaylist`, `YandexCatalog.readPlaylist`
- **Подробное описание:**
  1. `YandexCatalog.readPlaylist` (`CatalogProviders.kt:195-197`) жёстко падает при `trackCount > 1000` / `rows.size > 1000` вместо усечения до `CatalogImportController.MAX_ITEMS = 500` с предупреждением (как делают Spotify/YouTube/M3U).
  2. В гостевом режиме `parsePublicYandexPlaylist` (`PlaylistLinkImporter.kt:237-248`) для плейлистов > 100–150 треков получает записи вида `{"id": "...", "albumId": "..."}` без вложенного `"track"` и молча отбрасывает их без дозагрузки метаданных, обрезая плейлист или падая с `"В плейлисте нет доступных треков"`. *(Проблема подкастов в `CatalogProviders.kt:205, 214` зафиксирована в `SRCH-005`.)*
- **Первопричина:** Жёсткий отказ при `> 1000` вместо усечения до `MAX_ITEMS` в режиме preview и отсутствие дозагрузки «голых» ID треков в гостевом парсере.
- **Условия возникновения:** Импорт плейлиста Яндекс Музыки > 1000 треков (с аккаунтом) или > 150 треков (гостем).
- **Сценарий воспроизведения:** Вставить ссылку на крупный плейлист Яндекс Музыки (1050 треков с аккаунтом или 300 треков в гостевом режиме) — ошибка импорта или потеря хвоста плейлиста.
- **Последствия для пользователя:** Невозможность импортировать крупные плейлисты Яндекс Музыки.
- **Подтверждение проблемы кодом или результатами тестирования:** `CatalogProviders.kt:195-197` и `PlaylistLinkImporter.kt:239-247` (`PlaylistLinkImporterTest.kt:47-53`).
- **Рекомендуемый способ исправления:** Для `playlistLinkPreview` усекать до `MAX_ITEMS` с `warning` («Доступно X из Y»), а в гостевом режиме догружать «голые» ID (в пределах `MAX_ITEMS`) через гостевой API Яндекса (с учётом лимита 8 МБ из `DBSEC-010`).
- **Риски исправления:** Не ослаблять проверку полноты для не-preview сценариев при сбоях сети.
- **Необходимые регрессионные тесты:** Тесты `YandexCatalog` на 1200 треков (усечение до 500 с warning) и `parsePublicYandexPlaylist` на дозагрузку голых ID.

##### FEAT-004
- **Уникальный ID:** `FEAT-004`
- **Название проблемы:** Кэширование пустых промахов (404 / «текст не найден») в `LyricsClient` и `LyricsDiskCache` на 10 минут вытесняет реальные кэшированные тексты с диска и блокирует автоповтор
- **Категория:** Тексты песен (`Lyrics & Cache`)
- **Приоритет:** `P1` *(граничный с `P2`)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LyricsClient.kt:40-52, 84-92`; `LyricsDiskCache.kt:89-116`; `ui/state/LyricsViewModel.kt:45-49`
- **Затронутые классы и функции:** `LyricsClient.lyrics`, `LyricsClient.cached`, `LyricsDiskCache.write`, `LyricsViewModel.loadLyricsInternal`
- **Подробное описание:** При отсутствии текста (`!content.hasContent()`) `LyricsClient` пишет пустой `LyricsResult()` на 10 минут не только в RAM, но и в дисковый `LyricsDiskCache` (`LyricsDiskCache.kt:112-113`), имеющий лимит 100 файлов. Запись пустого промаха физически удаляет с диска самый старый сохранённый текст другой песни, а `LyricsViewModel` воспринимает пустой hit из `cached(track)` как окончательный ответ и 10 минут не делает повторный запрос даже после появления сети.
- **Первопричина:** Запись negative cache в общий ограниченный дисковый LRU-кэш наравне с полезными текстами.
- **Условия возникновения:** Открытие текстов для нераспознанных треков при заполненном кэше (100 файлов) или повторное открытие вкладки в течение 10 минут.
- **Сценарий воспроизведения:** Накопить 100 текстов → открыть текст неизвестного трека → самый старый валидный текст удаляется с диска, на диске лежит пустой `.json`.
- **Последствия для пользователя:** Потеря сохранённых офлайн-текстов и ложное «Текст не найден» при временном отсутствии ответа провайдеров.
- **Подтверждение проблемы кодом или результатами тестирования:** `LyricsClient.kt:84-91`, `LyricsDiskCache.kt:112-113`, `LyricsViewModel.kt:45-49`.
- **Рекомендуемый способ исправления:** Не сохранять пустые результаты (`!content.hasContent()`) в `LyricsDiskCache` (хранить короткий negative cache только в RAM `LyricsClient.cache`, сбрасывая при явном retry / смене сети).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `LyricsDiskCache` + `LyricsClient`: пустой ответ не создаёт файл на диске и не вытесняет существующие 100 текстов.

##### FEAT-005
- **Уникальный ID:** `FEAT-005`
- **Название проблемы:** Отсутствие проверки приостановленного `CatalogImportController` в `ConnectionsViewModel.submitPlaylistLink` и ложный статус «Импорт не запустился» в `PlaylistLinkControls` после перезапуска процесса *(удаление `staged` в воркере закреплено за `ARCH-002`)*
- **Категория:** Импорт плейлистов и управление состоянием (`Playlist Import / State`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/ConnectionsViewModel.kt:49-54, 175-200`; `ui/PlaylistLinkControls.kt:220-246`
- **Затронутые классы и функции:** `ConnectionsViewModel.submitPlaylistLink`, `PlaylistLinkImport`
- **Подробное описание:**
  1. `ConnectionsViewModel.submitPlaylistLink()` (`175-193`) не проверяет `catalogImports.state.value.let { it.importing || it.paused }` (в отличие от `importCatalog()` на `line 369`), ставя конфликтующий воркер (который падает в `ARCH-002`).
  2. В `PlaylistLinkControls.kt:240` условие `state.submitted && work?.state?.isFinished == true && requestId != transfer.playlistId` показывает ложное сообщение **«Импорт не запустился»** даже после **успешного** завершения импорта, если процесс был перезапущен (т.к. `transfer.playlistId` в новом процессе сбрасывается в `""`, а `savedState["playlist_request"]` остаётся).
- **Первопричина:** Отсутствие pre-flight проверки паузы импорта в `submitPlaylistLink` и некорректное условие определения неудачи в `PlaylistLinkControls`.
- **Условия возникновения:** Запуск импорта по ссылке при приостановленном каталожном импорте; смерть/перезапуск процесса после успешного импорта по ссылке.
- **Сценарий воспроизведения:** Начать и поставить на паузу импорт из Spotify → запустить импорт ссылки → конфликт; либо завершить импорт, перезапустить процесс на экране импорта → отображается «Импорт не запустился».
- **Последствия для пользователя:** Вводящее в заблуждение сообщение об ошибке и конфликтная постановка задач (в связке с `ARCH-002`).
- **Подтверждение проблемы кодом или результатами тестирования:** `ConnectionsViewModel.kt:52-53, 175-199` и `PlaylistLinkControls.kt:238-246`.
- **Рекомендуемый способ исправления:** Проверять `importing || paused` в `submitPlaylistLink()` до `stagePlaylist` и определять статус результата в `PlaylistLinkControls` по `work?.state == WorkInfo.State.SUCCEEDED` (совместно с `ARCH-002`).
- **Риски исправления:** Сохранить своевременную зачистку отменённых staged-файлов.
- **Необходимые регрессионные тесты:** Тесты `ConnectionsViewModel` (отказ `submitPlaylistLink` при `paused == true`) и UI-логики `PlaylistLinkControls` при `WorkInfo.State.SUCCEEDED` после перезапуска.

##### FEAT-006
- **Уникальный ID:** `FEAT-006`
- **Название проблемы:** `PlaylistTextAndFileParser.readDocument` отклоняет валидные UTF-16 файлы и искажает кириллицу в файлах Windows-1251 (`CP1251`); `PlaylistLink.parse` отклоняет приватные ссылки SoundCloud (`/sets/.../s-...`)
- **Категория:** Парсинг и импорт плейлистов (`Imports & Parsing`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/PlaylistTextAndFileParser.kt:177-199`; `PlaylistLinkImporter.kt:107-109`
- **Затронутые классы и функции:** `PlaylistTextAndFileParser.readDocument`, `PlaylistLink.Companion.parse`
- **Подробное описание:**
  1. `readDocument` (`190-192`) отклоняет любой файл с нулевым байтом `0x00` — все валидные UTF-16 LE/BE файлы бракуются как бинарные.
  2. Строка `196` всегда декодирует байты как `UTF-8`, превращая русские `.m3u`/`.txt` файлы в кодировке `Windows-1251` в `\uFFFD`.
  3. `PlaylistLink.parse` (`107-109`) разрешает только `parts.size == 3`, отклоняя приватные SoundCloud-плейлисты по ссылке-токену `<user>/sets/<slug>/s-<token>` (`parts.size == 4`).
- **Первопричина:** Отсутствие проверки BOM/определения `CP1251` и слишком жёсткий разбор сегментов пути SoundCloud.
- **Условия возникновения:** Импорт `.m3u`/`.txt` из Windows в CP1251/UTF-16 или приватной ссылки SoundCloud.
- **Сценарий воспроизведения:** Открыть M3U в CP1251 или UTF-16 LE → кракозябры или ошибка формата; вставить `soundcloud.com/user/sets/mix/s-xyz` → ссылка отклонена.
- **Последствия для пользователя:** Сломанный импорт локальных плейлистов с Windows и приватных сетов SoundCloud.
- **Подтверждение проблемы кодом или результатами тестирования:** `PlaylistTextAndFileParser.kt:190-196` и `PlaylistLinkImporter.kt:107-109`.
- **Рекомендуемый способ исправления:** Проверять BOM (`UTF-16 LE/BE`, `UTF-8`) до проверки нулевых байтов, при ошибке декодирования UTF-8 (`CodingErrorAction.REPORT`) пробовать `windows-1251`; разрешить `parts.size == 4 && parts[3].startsWith("s-")` в `PlaylistLink.parse`.
- **Риски исправления:** Следить, чтобы секретный `s-<token>` не попадал в логи/сообщения об ошибках.
- **Необходимые регрессионные тесты:** Тесты `PlaylistTextAndFileParser` на UTF-16 LE/BE и CP1251 + `PlaylistLink.parse` на `.../sets/mix/s-xyz123`.

##### FEAT-007
- **Уникальный ID:** `FEAT-007`
- **Название проблемы:** `WelcomeViewModel` не сохраняет `fileName`, `vkTitle` и `preview` в `SavedStateHandle`, теряя импортированный файл/список плейлиста при пересоздании процесса и блокируя шаг завершения *(см. также `UI-010`)*
- **Категория:** Онбординг и жизненный цикл (`Onboarding / State Restoration`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/WelcomeViewModel.kt:87-134, 220-270`
- **Затронутые классы и функции:** `WelcomeViewModel.openDraft`, `WelcomeViewModel.store`, `WelcomeDraft`
- **Подробное описание:** `WelcomeViewModel.store()` сохраняет в `SavedStateHandle` `step`, `name`, `appearance`, `artists`, `scan`, `link`, `recheck_link`, но пропускает `fileName`, `vkTitle` и текстовый/файловый `preview`. После смерти процесса Android `openDraft()` восстанавливает `fileName = null`, `vkTitle = ""`, `preview = null`, а `checkLink()` сразу выходит при пустом `link`.
- **Первопричина:** Неполная персистенция `WelcomeDraft` в `SavedStateHandle`.
- **Условия возникновения:** Убийство процесса системой на последнем шаге мастера после выбора файла или вставки текста VK.
- **Сценарий воспроизведения:** На шаге 6 выбрать `.m3u` файл → смоделировать process death → вернуться в приложение — предпросмотр и имя файла исчезли.
- **Последствия для пользователя:** Потеря подготовленного импорта при первичной настройке.
- **Подтверждение проблемы кодом или результатами тестирования:** `WelcomeViewModel.kt:95-133, 273`.
- **Рекомендуемый способ исправления:** Сохранять `vkTitle` и `fileName` в `SavedStateHandle`, а данные предпросмотра (до 500 треков) сбрасывать в небольшой файл в `cacheDir`, храня путь к нему в `SavedStateHandle` (во избежание `TransactionTooLargeException`).
- **Риски исправления:** Очищать временный файл предпросмотра после завершения/сброса онбординга.
- **Необходимые регрессионные тесты:** Юнит-тест `WelcomeViewModel` на восстановление из `SavedStateHandle` после `importPlaylistFile`/`checkVkTrackList`.

##### FEAT-008
- **Уникальный ID:** `FEAT-008`
- **Название проблемы:** `DesktopLibraryConverter` переводит треки из `deezer`, `spotify`, `lmusic` в `local` со сбросом `sourceId`/`coverUrl`, `desktopRules` отклоняет сортировку `"artist"` и пропускает пустые фильтры, а `DesktopLibraryImport` имеет off-by-one лимит 20 000 записей
- **Категория:** Импорт библиотеки ПК (`Desktop Import`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DesktopLibraryConverter.kt:79-86, 150-162, 241-258`; `DesktopLibraryImport.kt:76`
- **Затронутые классы и функции:** `DesktopLibraryConverter.convert`, `desktopRules`, `DesktopLibraryImport.readSnapshot`
- **Подробное описание:**
  1. `DesktopLibraryConverter.convert` переносит только `youtube`, `soundcloud`, `yandex`, `vk`; источники `deezer`, `spotify`, `lmusic` сбрасываются в `local` с потерей `sourceId`/`coverUrl`.
  2. `desktopRules` не знает сортировку `"artist"` (`SmartOrder.ARTIST`) и поля `min_listened_ms`/`source`/`query`/`limit`, а также возвращает `SmartRules` без вызова `requireFilter()`.
  3. `DesktopLibraryImport.readSnapshot` проверяет `size >= maximum` (отбрасывая БД с ровно 20 000 треками при лимите `<= 20_000`).
- **Первопричина:** Рассогласованность таблиц маппинга и граничного сравнения `>=` vs `>` между десктопным конвертером и Android-моделью.
- **Условия возникновения:** Импорт ПК-базы с треками Spotify/Deezer/LMusic, умным плейлистом с `sort = "artist"` или ровно 20 000 треков.
- **Сценарий воспроизведения:** Передать `{"favorite":true,"sort":"artist"}` в `desktopRules` → `SourceFailure("Неизвестная сортировка...")`; передать ровно 20 000 треков → отказ по лимиту.
- **Последствия для пользователя:** Потеря онлайн-связок/обложек и пропуск умных плейлистов при переносе с ПК.
- **Подтверждение проблемы кодом или результатами тестирования:** `DesktopLibraryConverter.kt:79-85, 251-255` и `DesktopLibraryImport.kt:76`.
- **Рекомендуемый способ исправления:** Добавить поддержку `deezer`/`spotify`/`lmusic`, `"artist" -> SmartOrder.ARTIST`, вызов `requireFilter()` и поправить `size > maximum` в `readSnapshot` (проверять `>=` только на строке сверх лимита).
- **Риски исправления:** Проверить совместимость `sourceId` с валидацией `BackupCodec.portable`.
- **Необходимые регрессионные тесты:** Тесты `DesktopLibraryConverterTest` для `sort = "artist"`, граничных 20 000 строк и источников `spotify`/`deezer`/`lmusic`.

##### FEAT-009
- **Уникальный ID:** `FEAT-009`
- **Название проблемы:** `LyricsIdentity` полностью отбрасывает синхронизацию LRC при расхождении длительности > 1% / 2 с, не очищает префикс `"Artist - "` при бесскобочном `Remix`/`Live` и запрещает `instrumental = true` для ремастеров/акустики
- **Категория:** Тексты песен и сопоставление (`Lyrics Matching`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LyricsCascade.kt:47-55, 62-71, 91-115`
- **Затронутые классы и функции:** `LyricsIdentity.accept`, `lookupTrack`, `title`
- **Подробное описание:**
  1. `LyricsIdentity.accept` требует `abs(track.durationMs - durationMs) <= max(2_000L, track.durationMs / 100)`: любое отличие YouTube/SoundCloud версии от студийной записи > 2–3 с удаляет все таймкоды (`lines = emptyList()`).
  2. `lookupTrack` (`64-65`) оставляет `"Artist - "` внутри названия для бесскобочных версий вроде `"Daft Punk - Harder Better Remix"`.
  3. Строка `104` отклоняет `instrumental = true` при наличии `(Remastered)` или `(Acoustic)`.
- **Первопричина:** Жёсткий 2с/1% допуск длительности для LRC, отсутствие удаления `versionWord` без скобок в `title().base` и строгий фильтр `wanted.version` для инструментала.
- **Условия возникновения:** Расхождение длительности на 2.5–8 с; YouTube-заголовки вида `"Artist - Song Remix"`; инструментальные ремастеры.
- **Сценарий воспроизведения:** Включить YouTube-трек длительностью 184с при LRC-записи 180с — экран показывает несинхронизированный текст без караоке.
- **Последствия для пользователя:** Потеря синхронизации LRC на многих онлайн-треках и промахи поиска текстов для ремиксов.
- **Подтверждение проблемы кодом или результатами тестирования:** `LyricsCascade.kt:64-65, 100-113` и `LyricsCascadeTest.kt:40-41`.
- **Рекомендуемый способ исправления:** Расширить допуск LRC при точном совпадении артиста и названия (например до ±5–6 с), очищать `versionWord` в проверке `lookupTrack` и разрешать `instrumental = true` для `remaster`/`acoustic`.
- **Риски исправления:** Не расширять допуск сверх ~6 с, чтобы не сопоставить радио-версию на расширенный микс.
- **Необходимые регрессионные тесты:** Тесты `LyricsCascadeTest` на 3с расхождение длительности, `"Artist - Song Remix"` и инструментальный ремастер.

##### FEAT-010
- **Уникальный ID:** `FEAT-010`
- **Название проблемы:** Рассинхронизация и сбои пословного отображения в `LyricsView` / `LyricsData`: заморозка позиции при обратном сдвиге <= 350 мс, инверсия заливки для RTL-строк и отбрасывание word-sync в `parseYrc`/`parseLrc`
- **Категория:** Тексты песен и синхронизация (`Lyrics Sync & UI`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/LyricsView.kt:142-164, 210, 255-296, 748-808`; `data/LyricsData.kt:47-50, 141-155`
- **Затронутые классы и функции:** `rememberLyricsDisplayPosition`, `WordSyncedLyricText`, `alignWordsToLine`, `parseYrc`, `parseLrc`
- **Подробное описание:**
  1. При обратном сдвиге позиции `<= 350 мс` `displayPos.longValue` не уменьшается, а цикл анимации (`293`) ждёт `bounded > displayPos.longValue`, замораживая караоке.
  2. `WordSyncedLyricText` сортирует сегменты слева направо (`sortBy { it.left }`), но красит межсловные пробелы и хвост в предположении LTR, инвертируя заливку на RTL-языках.
  3. В `parseYrc` пробельный токен в конце строки обрезается у `fullText.trim()`, из-за чего `alignWordsToLine` не находит токен в `line.text` и отключает word-sync.
- **Первопричина:** Монотонная блокировка `displayPos`, LTR-допущение в `WordSyncedLyricText` и несогласованная обрезка пробелов в `parseYrc`.
- **Условия возникновения:** Небольшой джиттер/перемотка назад <= 350 мс; RTL-тексты; YRC с пробелом в конце строки.
- **Сценарий воспроизведения:** Загрузить YRC с завершающим пробельным токеном — пословная анимация пропадает; перемотать на 300 мс назад — текст замирает.
- **Последствия для пользователя:** Подвисание и поломка пословной караоке-подсветки.
- **Подтверждение проблемы кодом или результатами тестирования:** `LyricsView.kt:267-271, 293, 758-805` и `LyricsData.kt:48, 141-151`.
- **Рекомендуемый способ исправления:** Корректировать `displayPos` при устойчивом отставании/перемотке, учитывать `isRtl` при заливке пробелов в `WordSyncedLyricText`, обрезать крайние пробелы токенов в `parseYrc` по аналогии с `parseEnhancedWords`.
- **Риски исправления:** Избегать микро-джиттера на 1–2 px при синхронизации `displayPos`.
- **Необходимые регрессионные тесты:** Юнит-тесты `parseYrc` + `alignWordsToLine` с завершающим пробелом и `rememberLyricsDisplayPosition` при обратном сдвиге <= 350 мс.

##### FEAT-011
- **Уникальный ID:** `FEAT-011`
- **Название проблемы:** `LyricsViewModel` падает с ошибкой при отсутствии трека в Room `tracks` (вместо использования метаданных из `NowPlaying`), а суммарный таймаут `LyricsClient` + `LyricsCascade` (11.5 с) почти равен лимиту 12 с в `LyricsViewModel`
- **Категория:** Тексты песен и жизненный цикл (`Lyrics & Coroutines`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/LyricsViewModel.kt:43-44, 58, 63`; `data/LyricsClient.kt:61`; `LyricsCascade.kt:125, 132`
- **Затронутые классы и функции:** `LyricsViewModel.loadLyricsInternal`, `LyricsClient.lyrics`, `LyricsCascade.lookup`
- **Подробное описание:**
  1. `LyricsViewModel` (`line 43`) требует `repository.track(id) ?: throw SourceFailure(...)`, падая, если играющий трек отсутствует в Room, хотя `playback.value` (`NowPlaying`) содержит `id`, `title`, `artist`, `duration`.
  2. Сумма таймаутов `3_500 мс` (`/api/get`) + `8_000 мс` (`LyricsCascade`) = `11_500 мс` оставляет всего 500 мс до внешнего `withTimeout(12_000)` (`LyricsViewModel.kt:58`), из-за чего найденный plain-текст теряется при малейшей задержке сети.
- **Первопричина:** Отсутствие fallback на `NowPlaying` и несогласованные бюджеты таймаутов.
- **Условия возникновения:** Открытие текста для трека вне таблицы `tracks` или при медленном ответе LRCLIB + зависании одного провайдера каскада.
- **Сценарий воспроизведения:** Удалить играющий трек из библиотеки и открыть «Текст» → ошибка загрузки; либо при 3.5 с таймауте `/api/get` и висящем NetEase внешний таймаут 12 с срывает возврат текста из Genius.
- **Последствия для пользователя:** Отказы загрузки текста песни.
- **Подтверждение проблемы кодом или результатами тестирования:** `LyricsViewModel.kt:43, 58, 63`, `LyricsClient.kt:61`, `LyricsCascade.kt:125`.
- **Рекомендуемый способ исправления:** Использовать `NowPlaying` как fallback метаданных (без индексации удалённых треков в поиске по текстам) и согласовать бюджеты (`LyricsViewModel` 14 с vs `LyricsCascade` 7 с).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тесты `LyricsViewModel` при `repository.track(id) == null` и при медленном `/api/get` + одном висящем провайдере.

##### FEAT-012
- **Уникальный ID:** `FEAT-012`
- **Название проблемы:** `ListeningClock.reset()` при переходе к следующему треку не сбрасывает состояние `active`, из-за чего время буферизации нового трека может попадать в статистику прослушивания
- **Категория:** Статистика прослушиваний (`Listening Statistics`)
- **Приоритет:** `P2` *(граничный с `P3`)*
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/player/ListeningClock.kt:4-16`; `ListeningHistory.kt:14-20`; `PlaybackService.kt:413-423`
- **Затронутые классы и функции:** `ListeningClock.reset`, `ListeningHistory.transition`, `PlaybackService`
- **Подробное описание:** `ListeningClock.reset()` обнуляет `elapsedMs` и `last`, но оставляет `active = true`, если предыдущий трек играл. При переходе на новый онлайн-трек с медленной резолюцией/буферизацией интервал ожидания до фактического звука (или при паузе до старта) может засчитываться в `listenedMs` нового трека.
- **Первопричина:** Отсутствие синхронизации `clock.active` с фактическим `isPlaying` при `reset()`.
- **Условия возникновения:** Ручной или автоматический переход на онлайн-трек с задержкой резолюции/буферизации.
- **Сценарий воспроизведения:** При `isPlaying == true` переключиться на медленный онлайн-трек и сразу пропустить его в буферизации — фиксируются ложные миллисекунды прослушивания.
- **Последствия для пользователя:** Завышение времени прослушивания и ложные микро-сессии в статистике.
- **Подтверждение проблемы кодом или результатами тестирования:** `ListeningClock.kt:15` и `ListeningHistory.kt:19`.
- **Рекомендуемый способ исправления:** Сбрасывать `active = false` в `reset()` с явным `history.playing(player.isPlaying)` сразу после `transition(...)` (передавая `isPlaying = true` при `onHandover` кроссфейда).
- **Риски исправления:** Сохранить учёт секунд при активном `onHandover` кроссфейда.
- **Необходимые регрессионные тесты:** Юнит-тест `ListeningHistoryTest` на смену трека в буферизации и handover.

##### FEAT-013
- **Уникальный ID:** `FEAT-013`
- **Название проблемы:** Сканер локального аудио (`scanMediaStore`) не обновляет прогресс для коллекций < 250 треков, отбрасывает `application/ogg` в `LocalAudioMetadata` и оставляет осиротевшие файлы обложек в `filesDir/artwork/` *(дедупликация `document:`/`local:` объединена с `DBSEC-008`; см. также `PERF-005`)*
- **Категория:** Локальное сканирование аудио (`Local Audio Scanner`)
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/LibraryRepository.kt:708-771`; `LocalAudioMetadata.kt:23-35, 49`
- **Затронутые классы и функции:** `LibraryRepository.scanMediaStore`, `LocalAudioMetadata.read`, `storeArtwork`
- **Подробное описание:**
  1. `scanMediaStore` обновляет `localScanProgress.value` только при `batch.size >= 250` и не обновляет на финальном неполном батче — при библиотеке `< 250` файлов прогресс всегда показывает `0`.
  2. `LocalAudioMetadata.read` (`line 49`) принимает только `mime.startsWith("audio/")`, отклоняя `"application/ogg"` (хотя `attachLocal:848` его разрешает).
  3. При обновлении обложки локального файла старый файл `<hash>.img` не удаляется, накапливая мусор в `filesDir/artwork/`. *(Проблема дубликатов `document:`/`local:` зафиксирована в `DBSEC-008`.)*
- **Первопричина:** Обновление `localScanProgress` только на кратных 250, пропуск `application/ogg` и отсутствие зачистки неиспользуемых `.img` после обновления метаданных.
- **Условия возникновения:** Локальная библиотека < 250 треков; импорт `.ogg` с `MIME = application/ogg`; обновление обложек локальных файлов.
- **Сценарий воспроизведения:** Просканировать 80 треков — прогресс висит на `0` до закрытия; импортировать `.ogg` (`application/ogg`) — отклоняется.
- **Последствия для пользователя:** Зависший на 0 индикатор скана, отказ импорта части `.ogg` и утечка места в `filesDir/artwork/`.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:763-769` и `LocalAudioMetadata.kt:23-35, 49`.
- **Рекомендуемый способ исправления:** Обновлять `localScanProgress` каждые 25 треков и перед выходом, разрешить `"application/ogg"` в `LocalAudioMetadata.read`, периодически очищать неиспользуемые `.img` в `filesDir/artwork/` (под синхронизацией с `ARCH-011`).
- **Риски исправления:** Очистку `.img` выполнять строго без гонки с текущим `importUris`/`attachLocal` (`ARCH-011`).
- **Необходимые регрессионные тесты:** Тесты на обновление `localScanProgress` при `< 250` треках, чтение `application/ogg` и очистку сиротевших `.img`.

##### FEAT-014
- **Уникальный ID:** `FEAT-014`
- **Название проблемы:** Флаг `music_permission_asked` в `MainActivity` не сохраняется после запроса разрешения в мастере `WelcomePermissions`, из-за чего при последующем отказе основной экран показывает неверную кнопку действия
- **Категория:** Онбординг и разрешения Android (`Onboarding & Permissions`)
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/MainActivity.kt:127-128, 224-231, 241-258`; `ui/WelcomePermissions.kt:40-47, 63-64`
- **Затронутые классы и функции:** `MainActivity.onCreate`, `rememberWelcomePermissions`
- **Подробное описание:** `WelcomePermissions` хранит факт запроса `audioAsked` только в локальном `rememberSaveable`, не записывая `music_permission_asked = true` в `SharedPreferences`. Если пользователь дважды отклонил разрешение в онбординге, диалог сканирования на основном экране ошибочно считает `canRequest = true` и рисует кнопку «Разрешить» (которая ничего не делает) вместо «Настройки Android».
- **Первопричина:** Два несинхронизированных флага учёта запроса разрешения между `WelcomePermissions` и `MainActivity`.
- **Условия возникновения:** Двукратный отказ в аудио-разрешении в `WelcomeWizardScreen` с последующим запуском сканирования на главном экране.
- **Сценарий воспроизведения:** Дважды отклонить разрешение на шаге 4 мастера → завершить мастер → нажать «Найти музыку» → кнопка «Разрешить» не работает с первого раза.
- **Последствия для пользователя:** Кнопка «Разрешить» в диалоге не открывает системный диалог и не переводит в настройки при первом нажатии.
- **Подтверждение проблемы кодом или результатами тестирования:** `MainActivity.kt:127-128, 225-231, 242` и `WelcomePermissions.kt:40-47`.
- **Рекомендуемый способ исправления:** Передавать колбэк сохранения `music_permission_asked = true` в `rememberWelcomePermissions`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит/UI-тест состояния `canRequest` после запроса из `WelcomePermissions`.

##### FEAT-015
- **Уникальный ID:** `FEAT-015`
- **Название проблемы:** При дробном аппаратном диапазоне эквалайзера (например ±10.5 дБ) `EqualizerBands` и `AudioSettingsControls` не позволяют выбрать ровно `0 дБ` из-за округлённого `steps` *(см. также `PLAY-015`)*
- **Категория:** Настройки аудио и эквалайзер (`Audio Settings & Equalizer`)
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/EqualizerBands.kt:115, 142-145`; `ui/AudioSettingsControls.kt:94-95, 131`
- **Затронутые классы и функции:** `EqualizerBand`, `AudioControls`
- **Подробное описание:** При дробных аппаратных границах (`-10.5f..10.5f`) длина равна `21`, `steps = 20`, и Compose `Slider` ставит дискретные шаги `..., -0.5, +0.5, ...`, делая `0.0 дБ` недостижимым с ползунка.
- **Первопричина:** Передача нецелых границ напрямую в `valueRange` дискретного `Slider` с шагом `roundToInt() - 1`.
- **Условия возникновения:** Аудиоустройство с дробными границами `Equalizer.getBandLevelRange()`.
- **Сценарий воспроизведения:** При `bandMinDb = -10.5f, bandMaxDb = 10.5f` перетащить ползунок к центру — доступны только `-0.5` и `+0.5 дБ`.
- **Последствия для пользователя:** Невозможно выставить `0 дБ` вручную без сброса пресетом.
- **Подтверждение проблемы кодом или результатами тестирования:** `EqualizerBands.kt:115, 142-144` и `AudioSettingsControls.kt:94-95, 131`.
- **Рекомендуемый способ исправления:** Сужать границы UI до целых (`ceil(minimum)..floor(maximum)` при наличии `0f` внутри) или привязывать непрерывный слайдер к 0.5/1 дБ с обязательной точкой `0f`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест допустимых позиций слайдера для `-10.5f..10.5f`.

##### FEAT-016
- **Уникальный ID:** `FEAT-016`
- **Название проблемы:** В `DiscoveryEngine.recommendations()` ключ кэша `cacheKey` не учитывает изменение `favorite` или истории не-топ-1 треков и не кэширует состояние при пустом `profile.seeds`
- **Категория:** Рекомендации и кэширование (`Recommendations`)
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:187-205`
- **Затронутые классы и функции:** `DiscoveryEngine.recommendations`
- **Подробное описание:** `cacheKey` (`187`) включает только `dayKey`, `candidates.size`, `profile.seeds.firstOrNull()?.trackId` и `artists`. Лайк или прослушивание не-первого трека (при неизменном общем числе треков и #1 seed) не меняет `cacheKey`, возвращая устаревший кэш до конца суток. Плюс ветка `profile.seeds.isEmpty()` не пишет в `cachedHomeState`.
- **Первопричина:** Чрезмерно грубый ключ кэширования рекомендаций.
- **Условия возникновения:** Изменение лайков/истории не-топ-1 треков без добавления новых записей в `tracks`.
- **Сценарий воспроизведения:** Загрузить рекомендации → лайкнуть трек №3 библиотеки → переинициализировать рекомендации без `forceRefresh` — возвращается старый кэш.
- **Последствия для пользователя:** Рекомендации не учитывают новые лайки/прослушивания в течение суток без ручного «Обновить».
- **Подтверждение проблемы кодом или результатами тестирования:** `DiscoveryEngine.kt:187-205`.
- **Рекомендуемый способ исправления:** Включить в `cacheKey` отпечаток топ-N `profile.seeds` (дискретизированных, чтобы 5-секундные чекпоинты не вызывали шторм пересчётов) и кэшировать состояние для `profile.seeds.isEmpty()`.
- **Риски исправления:** Предотвращать лишние пересчёты на каждые 5 с воспроизведения (квантование весов).
- **Необходимые регрессионные тесты:** Тест `DiscoveryEngine` на инвалидацию `cachedHomeState` после лайка нового трека вне `cached.tracks`.

#### Вероятные дефекты (`FEAT`: 1)

##### FEAT-017
- **Уникальный ID:** `FEAT-017`
- **Название проблемы:** `RiffDiscovery.deezerRelatedAndRadio` берёт первого артиста из ответа Deezer Search без проверки совпадения имени, что способно подмешивать рекомендации случайного исполнителя
- **Категория:** Рекомендации (`Recommendations`)
- **Приоритет:** `P3`
- **Статус подтверждения:** Вероятный дефект *(зависит от живой выдачи Deezer API)*
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/RiffDiscovery.kt:215-225`
- **Затронутые классы и функции:** `RepositoryDiscoveryGateway.deezerRelatedAndRadio`
- **Подробное описание:** При поиске артиста в Deezer (`search/artist?q=...&limit=3`) берётся `.firstOrNull()?.optText("id")` без сверки поля `name` с `cleanArtist`. Если нишевый/локальный артист отсутствует на Deezer, могут подтягиваться похожие исполнители случайного тёзки/созвучного имени.
- **Первопричина:** Отсутствие фильтрации `data` по совпадению нормализованного `name`.
- **Условия возникновения:** Seed-трек малоизвестного исполнителя, отсутствующего на Deezer.
- **Сценарий воспроизведения:** Прослушать редкого локального артиста с созвучным словом в названии → `deezerRelatedAndRadio` берёт первого случайного кандидата Deezer.
- **Последствия для пользователя:** Нерелевантные треки в «Для тебя» и «Миксах дня» для редких исполнителей.
- **Подтверждение проблемы кодом или результатами тестирования:** `RiffDiscovery.kt:218-225`.
- **Рекомендуемый способ исправления:** Перебирать `data` и выбирать артиста с совпадающим `RiffTrackIdentity.normalizedPrimaryArtist(name)`.
- **Риски исправления:** При строгой проверке на альтернативных написаниях (кириллица/латиница) нужно допускать транслитерацию.
- **Необходимые регрессионные тесты:** Юнит-тест `RepositoryDiscoveryGateway.deezerRelatedAndRadio` с MockWebServer.

#### Предложения по улучшению (`FEAT`: 3)

##### FEAT-018
- **Уникальный ID:** `FEAT-018`
- **Название проблемы:** В `ReportCalendar.window` сравнение с предыдущим периодом сдвинуто по времени суток относительно текущего дня
- **Категория:** Статистика прослушиваний (`Listening Statistics`)
- **Приоритет:** `P4` *(реклассифицировано при верификации 9B с `P3`: намеренное равное по длительности сравнение, зафиксированное тестом `ListeningReportsTest.kt:132-139`)*
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/ListeningReports.kt:107-113`; `test/.../ListeningReportsTest.kt:132-139`
- **Затронутые классы и функции:** `ReportCalendar.window`
- **Подробное описание:** Для расчёта `previousStartInclusive` берётся `previousEnd = start - 1` и вычитается `elapsed = now - start`. Из-за этого утром текущего дня сравниваются интервалы равной продолжительности (фиксировано контрактом `comparisonExposureIsEqualAtMidnightNoonAndAcrossDst`), но со смещением по часам суток относительно предыдущей недели/месяца.
- **Первопричина:** Сознательный выбор равной длительности без разрыва (`previousEnd = start - 1`).
- **Условия возникновения:** Просмотр статистики `WEEK`/`MONTH` в первой половине дня.
- **Сценарий воспроизведения:** Слушать музыку вечером прошлого воскресенья и открыть статистику утром следующего воскресенья.
- **Последствия для пользователя:** Колебания процента сравнения в течение дня (пояснение в UI снимет вопросы).
- **Подтверждение проблемы кодом или результатами тестирования:** `ListeningReports.kt:109-113` и `ListeningReportsTest.kt:132-139`.
- **Рекомендуемый способ исправления:** Уточнить подпись в UI («к предыдущему равному интервалу») либо при осознанном продуктовом решении перейти на календарный сдвиг с обновлением теста.
- **Риски исправления:** Изменение формулы сломает контракт `ListeningReportsTest.kt:132-139`.
- **Необходимые регрессионные тесты:** `ListeningReportsTest`.

##### FEAT-019
- **Уникальный ID:** `FEAT-019`
- **Название проблемы:** При сбое онлайн-рекомендаций (`discovered.isEmpty()`) `DiscoveryEngine.recommendations()` показывает пустой экран с ошибкой, если все треки библиотеки уже прослушаны или в избранном
- **Категория:** Рекомендации и отказоустойчивость (`Recommendations / Fallback`)
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DiscoveryEngine.kt:166-176, 215-223`
- **Затронутые классы и функции:** `DiscoveryEngine.recommendations`
- **Подробное описание:** При сбое сети `localDiscoveries()` по-прежнему исключает все треки из `KnownRecordings` (все прослушанные или лайкнутые), оставляя «Для тебя» пустым.
- **Первопричина:** Жёсткое исключение `KnownRecordings` в аварийном локальном фолбэке при сетевом сбое.
- **Условия возникновения:** Сетевой сбой, когда все треки библиотеки хотя бы раз прослушаны или в избранном.
- **Сценарий воспроизведения:** Прослушать все скачанные треки → отключить интернет/провайдеров → на Главной пустой блок «Для тебя».
- **Последствия для пользователя:** Пустой блок рекомендаций при наличии доступной локальной коллекции.
- **Подтверждение проблемы кодом или результатами тестирования:** `DiscoveryEngine.kt:166-176, 215-223` и `RiffDiscoveryAndSmartFixTest.kt:287-294`.
- **Рекомендуемый способ исправления:** При сбое сети в онлайн-режиме (`offline == false`) и пустом `localDiscoveries()` предлагать давно не слушавшиеся треки из коллекции (не нарушая контракт `offline == true` в `RiffDiscoveryAndSmartFixTest`).
- **Риски исправления:** Сохранить прохождение `RiffDiscoveryAndSmartFixTest` для `offline == true`.
- **Необходимые регрессионные тесты:** Тест `DiscoveryEngine` на аварийный фолбэк при сбое сети.

##### FEAT-020
- **Уникальный ID:** `FEAT-020`
- **Название проблемы:** Единый захардкоженный публичный ключ Last.fm (`LASTFM_PUBLIC_API_KEY`) в `RiffDiscovery` без кэширования/rate-limit backoff
- **Категория:** Интеграции и стабильность API (`Integrations`)
- **Приоритет:** `P4`
- **Статус подтверждения:** Предложение по улучшению
- **Уровень уверенности:** Средний
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/RiffDiscovery.kt:180-213, 268`
- **Затронутые классы и функции:** `RepositoryDiscoveryGateway.lastFmSimilar`
- **Подробное описание:** Общий публичный ключ используется всеми установками приложения (до 24 вызовов на открытие рекомендаций) без сессионного кэша и без circuit breaker на HTTP 429 / Last.fm JSON `{"error": 29}`.
- **Первопричина:** Отсутствие кэширования `lastFmSimilar` и обработки JSON-кода rate-limit Last.fm.
- **Условия возникновения:** Массовая нагрузка на общий ключ Last.fm или частые `recommendations(forceRefresh = true)`.
- **Сценарий воспроизведения:** Многократные обновления рекомендаций при росте базы пользователей вызывают шторм запросов к Last.fm.
- **Последствия для пользователя:** Постепенная деградация рекомендаций при лимитировании Last.fm.
- **Подтверждение проблемы кодом или результатами тестирования:** `RiffDiscovery.kt:180-213, 268`.
- **Рекомендуемый способ исправления:** Добавить короткоживущий кэш `lastFmSimilar`/`deezerRelatedAndRadio` и временный cooldown при HTTP 429 / `error == 29`.
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Тест `RepositoryDiscoveryGateway` на circuit breaker при `{"error": 29}` / 429.

### 6.9. Новые находки на межмодульных стыках (`NEW-A-001`, `NEW-B-001`, `NEW-B-002` — 3 проблемы)

#### Подтверждённые баги (`NEW`: 3)

##### NEW-A-001
- **Уникальный ID:** `NEW-A-001`
- **Название проблемы:** `ProfileViewModel.removeAvatar` не защищает `releaseDocumentIfUnused` блоком `NonCancellable` *(см. также `ARCH-013`)*
- **Категория:** Межмодульные стыки / Утечка ресурсов (SAF URI permission grants) / Жизненный цикл
- **Приоритет:** `P3`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/ui/state/ProfileViewModel.kt:54-56` *(ср. `ProfileViewModel.kt:58-67`)*; `FeatureViewModel.kt:25-31`
- **Затронутые классы и функции:** `ProfileViewModel.removeAvatar`, `FeatureViewModel.releaseDocumentIfUnused`
- **Подробное описание:** В `ProfileViewModel.removeAvatar()` (`54-56`) после `repository.preferences.removeAvatar()` вызывается `releaseDocumentIfUnused(previous)` без `withContext(NonCancellable)`. Соседний `ProfileViewModel.attachAvatar()` (`line 66`), а также `TransfersViewModel` (`lines 30, 47-49`) защищены `NonCancellable`. При закрытии `MainActivity` в момент удаления аватара `CancellationException` срывает освобождение persistable SAF URI grant.
- **Первопричина:** Отсутствие `withContext(NonCancellable)` в `ProfileViewModel.removeAvatar` (и внутри самой `FeatureViewModel.releaseDocumentIfUnused`).
- **Условия возникновения:** Закрытие `MainActivity` / завершение `viewModelScope` сразу после удаления аватара профиля, выбранного через SAF `content://`.
- **Сценарий воспроизведения:**
  1. Установить аватар профиля через системный пикер (`content://` с persistable URI permission).
  2. Нажать «Удалить аватар» и немедленно закрыть приложение / уничтожить `MainActivity`.
  3. `removeAvatar()` удаляет URI из DataStore, но при отмене `viewModelScope` `releaseDocumentIfUnused` бросает `CancellationException` и не вызывает `releasePersistableUriPermission`.
- **Последствия для пользователя:** Постепенное исчерпание системной квоты постоянных SAF URI-разрешений приложения.
- **Подтверждение проблемы кодом или результатами тестирования:** `ProfileViewModel.kt:54-56` в сравнении с `ProfileViewModel.kt:66`.
- **Рекомендуемый способ исправления:** Перенести `withContext(NonCancellable)` внутрь `FeatureViewModel.releaseDocumentIfUnused` (единый фикс с `ARCH-013`).
- **Риски исправления:** Минимальные.
- **Необходимые регрессионные тесты:** Юнит-тест `ProfileViewModel`: отмена корутины во время `removeAvatar()` всё равно освобождает `content://` грант.

##### NEW-B-001
- **Уникальный ID:** `NEW-B-001`
- **Название проблемы:** Глобальный флаг `delayForOrigin` в `DownloadResolution` блокирует fallback в SoundCloud при `429`/`503 Retry-After` от Яндекса или VK
- **Категория:** Межмодульные стыки (`Sources` ↔ `Downloads`) / Источники музыки и скачивание
- **Приоритет:** `P1`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/data/DownloadResolution.kt:17, 23-25, 39-45`; `LibraryRepository.kt:331-376`; `ResolutionCascade.kt:69`
- **Затронутые классы и функции:** `DownloadResolution.resolve`, `LibraryRepository.resolveDownload`, `SourceFailure.requestsDelay`
- **Подробное описание:** При скачивании `vk`/`yandex`-трека `LibraryRepository.resolveDownload` создаёт один экземпляр `DownloadResolution` и сначала вызывает `resolution.resolve(limit) { resolveWith(track, track.source, ...) }`. Если Яндекс или VK отвечает `429` или `503` с `Retry-After`, выставляется флаг `delayForOrigin = true` (`DownloadResolution.kt:41-44`). Далее на строке `339` (`if (needsMatch)`) для каждого SoundCloud-кандидата вызывается **тот же самый** `resolution.resolve(...)`, который на первой же строке `25` (`if (available <= 0 || delayForOrigin) return null`) мгновенно возвращает `null`, даже не делая запрос в SoundCloud.
- **Первопричина:** Хранение backoff-флага конкретного origin-провайдера (`delayForOrigin`) на уровне всего объекта `DownloadResolution`, применяемого и к независимому резервному источнику SoundCloud.
- **Условия возникновения:** Скачивание трека `vk` или `yandex`, когда исходный сервис вернул HTTP `429` или `503` с `Retry-After`.
- **Сценарий воспроизведения:**
  1. Запустить скачивание трека с `source = "yandex"` или `"vk"`.
  2. Яндекс Музыка или VK возвращает `429 Too Many Requests` (или `503` с `Retry-After`).
  3. `DownloadResolution.resolve` выставляет `delayForOrigin = true` и возвращает `null`.
  4. В блоке `if (needsMatch)` все вызовы `resolution.resolve(...)` для SoundCloud-совпадений мгновенно возвращают `null` на `DownloadResolution.kt:25`.
  5. Скачивание проваливается с `retryableFailure` исходного сервиса, хотя SoundCloud полностью доступен.
- **Последствия для пользователя:** Резервный механизм скачивания (`needsMatch` → SoundCloud) полностью парализуется именно в момент rate-limit/перегрузки основного сервиса.
- **Подтверждение проблемы кодом или результатами тестирования:** `DownloadResolution.kt:17, 25, 41-44`, `ResolutionCascade.kt:69`, `LibraryRepository.kt:331-376`.
- **Рекомендуемый способ исправления:** Изолировать `delayForOrigin` по конкретному origin-домену/провайдеру либо не распространять `delayForOrigin` исходного `track.source` на независимые fallback-провайдеры (`SoundCloud` / будущий `YouTube`).
- **Риски исправления:** Fallback на SoundCloud скачает сопоставленный трек вместо ожидания разблокировки оригинального `vk`/`yandex` — необходимо строго проверять длительность и качество совпадения в `CatalogMatcher`.
- **Необходимые регрессионные тесты:** JVM unit-тест в `LibraryRepository`/`DownloadResolution`: HTTP `429` от `yandex`/`vk` при доступном SoundCloud-кандидате успешно возвращает `ResolvedStream` из SoundCloud, а `429` без fallback пробрасывает `retryableFailure`.

##### NEW-B-002
- **Уникальный ID:** `NEW-B-002`
- **Название проблемы:** `Downloads.enqueue` сохраняет неверифицированный трек из поиска в Room `tracks` (`prepareDownload`) до успешного разрешения скачивания
- **Категория:** Межмодульные стыки (`Search` ↔ `Downloads` ↔ `Library`) / База данных
- **Приоритет:** `P2`
- **Статус подтверждения:** Подтверждённый баг
- **Уровень уверенности:** Высокий
- **Путь к файлу и номера строк:** `NeDotify_Android/app/src/main/java/ru/nedotify/app/downloads/Downloads.kt:175-189` (`182-184`); `data/LibraryRepository.kt:832-835`; `ui/TrackRow.kt:82, 85`
- **Затронутые классы и функции:** `Downloads.enqueue`, `LibraryRepository.prepareDownload`, `LibraryDao.remember`, `TrackRow`
- **Подробное описание:** Нажатие «Скачать» в строке трека (`TrackRow.kt:82, 85`) на экране поиска вызывает `Downloads.enqueue(track)`, который в самом начале (`Downloads.kt:182`) вызывает `repository.prepareDownload(track)` → `dao.remember(track)`, безусловно записывая неверифицированный трек в основную таблицу Room `tracks` **до** разрешения аудиопотока. В связке с `DL-001` (YouTube-треки из поиска в оффлайн не резолвятся без SoundCloud) или при ошибке `TrackDownloadWorker` «мёртвый» нескачавшийся трек остаётся в пользовательской библиотеке («Все треки») навсегда.
- **Первопричина:** Запись трека в основную таблицу библиотеки `tracks` до подтверждения скачивания (ради FK `offline_downloads.trackId -> tracks.id`) без отдельного признака видимости в библиотеке или отката при неуспехе.
- **Условия возникновения:** Запуск скачивания любого трека из поиска, отсутствующего в библиотеке, с последующим провалом `TrackDownloadWorker` (особенно для YouTube из-за `DL-001`).
- **Сценарий воспроизведения:**
  1. Открыть Поиск, найти новый трек `youtube` (отсутствующий на SoundCloud) или недоступный трек.
  2. Нажать кнопку скачивания в `TrackRow`.
  3. Дождаться ошибки скачивания на экране Загрузок.
  4. Открыть «Библиотека» → «Все треки»: нескачавшийся трек присутствует в библиотеке пользователя.
- **Последствия для пользователя:** Засорение библиотеки пользователя фантомными/неиграбельными треками после неудачной попытки оффлайн-загрузки из поиска.
- **Подтверждение проблемы кодом или результатами тестирования:** `LibraryRepository.kt:832-835` и `Downloads.kt:182-184`.
- **Рекомендуемый способ исправления:** Отделить видимость трека в «Моей библиотеке» от временного технического присутствия ради FK (добавить флаг в `tracks` / отдельное условие выборки), либо откатывать временную запись после отмены/удаления неудачной загрузки, если у трека нет `favorite`/плейлистов/истории.
- **Риски исправления:** При откате из `tracks` нельзя нарушить `ForeignKey` для отображаемого в UI «Загрузок» неудачного `OfflineDownload` — безопаснее отдельный признак принадлежности к библиотеке (с миграцией Room) или очистка при удалении/закрытии failed-карточки.
- **Необходимые регрессионные тесты:** Integration/Room тест: `downloads.enqueue(unseenTrack)` с провалом/отменой `TrackDownloadWorker` не загрязняет выборку пользовательской библиотеки при сохранении целостности экрана «Загрузки».

---

## 7. Навигация по специализированным отчётам

- **`AUDIT_CRITICAL_ISSUES.md`** — детальный разбор всех 28 релиз-блокеров (`P0`: 1, `P1`: 27) и критических межмодульных цепочек.
- **`AUDIT_PERFORMANCE.md`** — системный анализ CPU/GPU/RAM/Storage/Network/Battery/5 000+ треков и полный каталог `PERF-001..016` + смежные узлы.
- **`AUDIT_SEARCH_DOWNLOAD.md`** — глубокий анализ по источникам (YouTube, SoundCloud, Deezer, Spotify/iTunes, Яндекс, VK, LMusic/Hitmos), сквозной пайплайн `запрос -> поток -> воспроизведение/скачивание`, матрица устойчивости загрузок и все `SRCH-001..019`, `DL-001..014`, `NEW-B-001`, `NEW-B-002`.
- **`AUDIT_FIX_PLAN.md`** — поэтапная дорожная карта исправлений (Wave 0–4) с зависимостями, без дублирования перекрытий, точками изменений, рисками и регрессионными тестами.
- **`AUDIT_COVERAGE.md`** — полная инвентаризация всех 203 `.kt` файлов `main` аудированного снимка, 5 `debug`, ресурсов/ассетов/6 схем Room (`1.json..6.json`)/манифестов, 112 unit-тест-файлов, 45 `androidTest`, результатов диагностики (`835/835`, `9 lint`, `33 compiler warnings`), сценариев, пробелов покрытия и явный перечень пост-аудитных (`12:48Z+`) конкурентных добавлений (`HomeCandidates.kt`, `HomeRanking.kt`, `HomeShelfCache.kt`, `HomeTaste.kt`, `Home*Test.kt` / `HomeRankingFixture.kt`, `7.json`) со статусом «вне снимка / не аудировалось».
