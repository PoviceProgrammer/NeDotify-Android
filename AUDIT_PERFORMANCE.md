# Аудит производительности и потребления ресурсов (`NeDotify_Android`)

**Объект:** `NeDotify_Android` (Liquid Music v3.2.1, `ru.nedotify.app`, `HEAD=6aeb1f4`)  
**Охват проблем:** `PERF-001`..`PERF-016` (**16** уникальных проблем каталога: `P1`: 1, `P2`: 11, `P3`: 2, `P4`: 2; Подтверждённые баги: **13**, Вероятные дефекты: **1** [`PERF-015`], Предложения по улучшению: **2** [`PERF-013`, `PERF-016`]) + смежные узлы из других доменов (`ARCH-009`, `DL-009`, `SRCH-007`, `SRCH-011`, `SRCH-019`, `FEAT-002`, `UI-023`, `PLAY-014`).

---

## 1. Принципы оптимизации без деградации качества (§ 8)

1. **Визуальный паритет интерфейса Liquid Glass / Artwork:**
   - Эффекты `Haze`, `EdgeRefraction` (`RuntimeShader`), размытие обложек `CoverAtmospheres`, плавная смена акцентов `animatedPalette` и свечение активной строки `LyricsView` должны сохранять идентичный внешний вид и плавность анимации 60–120 FPS.
   - Оптимизация достигается переносом чтения анимационных `State<T>` в фазу `Draw` (`graphicsLayer` / `drawWithContent`), исключением дублирующих проходов размытия (`PERF-003`) и кэшированием предрасчётов (`PERF-009`, `PERF-012`), а не отключением визуальных эффектов.
2. **Сохранность функциональности:**
   - Декодирование и верификация PCM при скачивании (`PERF-001`), периодические чекпоинты очереди (`PERF-007`), предзагрузка кроссфейда `DualDeckPlayer`, умные плейлисты, локальное сканирование и текстовый поиск должны оставаться полностью работоспособными при сокращении накладных расходов.

---

## 2. Системный профиль ресурсов: CPU, GPU, RAM, Storage, Network, Battery

| Ресурс | Основные горячие точки | Источник проблемы | Целевой эффект после исправления |
|---|---|---|---|
| **CPU (Main Thread)** | 1) Полное PCM-декодирование/транскодинг на `Looper.getMainLooper()` (`PERF-001`)<br>2) `associateBy`, сортировка, фильтрация 5 000+ треков на `Main.immediate` (`PERF-002`)<br>3) Проверка `QueueSnapshotCodec.identity()` (2× `JSONArray`) каждые 5 с и polling на `Main` (`PERF-007`)<br>4) Синхронный разбор `sources.json` в онбординге (`PERF-013`) | `PERF-001`, `PERF-002`, `PERF-007`, `PERF-013` | Разгрузка `Main` от тяжелых декодеров и O(N) операций; исключение рисков ANR и пропусков кадров |
| **GPU / Compose** | 1) Корневые рекомпозиции `NeDotifyTheme` через 13 `animateColor` на смену трека (`PERF-003`)<br>2) Лишний `hazeSource` (`MusicApp.kt:204`), двойной CPU+GPU blur (`CoverAtmospheres` + `Modifier.blur(28.dp)`) и двойной `RuntimeShader` (`PERF-003`)<br>3) Рекомпозиция `LyricsContent` на 60–120 FPS от `focus.value` + до 8 `BlurEffect` (`PERF-004`)<br>4) Двойная рекомпозиция `Cover` и overdraw фонового вектора (`PERF-009`) | `PERF-003`, `PERF-004`, `PERF-009`, `UI-023` | Изоляция анимаций цвета и свечения в Draw-фазу, единый кэшированный blur, рост стабильности FPS |
| **RAM и GC** | 1) До 16 МБ UTF-16 `String` при скрапинге `SoundCloudClient.scrapeId()` на холодном старте (`PERF-016`)<br>2) Дублированный `OkHttpClient` + дефолтный размер кэша Coil (`PERF-014`)<br>3) Неограниченный рост `commandLocks`/`trackLocks` и аллокации `JsonShape.whitespace()` (`PERF-011`, `PERF-012`)<br>4) `List<Track>` (5 000+ элементов) в замыканиях каждой строки UI (`PERF-002`) | `PERF-002`, `PERF-011`, `PERF-012`, `PERF-014`, `PERF-016` | Снижение пиков heap и частоты сборок мусора на холодном старте и при прокрутке списков |
| **Storage / SQLite / I/O** | 1) N+1 SQL при `scanMediaStore` (`PERF-005`) и `importPlaylist` (до 3 000 запросов) (`PERF-006`)<br>2) `OFFSET`-пагинация и отсутствие индекса `OfflineDownload(state)` (`PERF-005`)<br>3) `StatFs` на каждом чанке загрузки + N+1 `reconcile()` (`PERF-011`)<br>4) `File.canonicalFile` ×2 на строку в `artworkModel` (`PERF-009`), $O(S^2/K)$ под `synchronized(cache)` (`PERF-014`) | `PERF-005`, `PERF-006`, `PERF-009`, `PERF-011`, `PERF-014` | Замена N+1 на пакетный `chunked(900)`, keyset-пагинация, троттлинг системных вызовов |
| **Network** | 1) Последовательные 5 `DailyMix` на 60–120+ с (`FEAT-002`) и последовательные 25 страниц VK-плейлиста (`PERF-016`)<br>2) Медленные повторные загрузки `scrapeId()` при отсутствии кэша `clientId` (`PERF-016`, `DL-010`)<br>3) Массовые параллельные запросы без ограничений при импорте/скачивании/поиске (`DL-009`, `SRCH-007`, `SRCH-011`) | `PERF-016`, `FEAT-002`, `DL-009`, `DL-010`, `SRCH-007`, `SRCH-011` | Пакетное/ограниченно-параллельное сетевое взаимодействие и кэширование токенов/промежуточных ответов |
| **Battery / Wakeups** | 1) Пробуждения `Main`: каждые 200 мс (`DualDeckPlayer`), 2 с (`autoplayPolling`), 5 с (`checkpointPolling`) (`PERF-007`)<br>2) Реактивные пересчёты отчётов `reportSnapshot` и `allDiscoveryCandidates` на 5-секундные тики таблицы `history` (`PERF-015`, `ARCH-009`)<br>3) Фоновые `offline_downloads` 750 мс тики (`ARCH-009`) | `PERF-007`, `PERF-015`, `ARCH-009` | Событийное пробуждение вместо polling-циклов и троттлинг фоновых пересчётов БД |

---

## 3. Анализ масштабируемости на больших библиотеках (5 000+ треков / 20 000+ записей истории / очереди 5 000+)

| Сценарий (5 000+ треков) | Текущее поведение и сложность | Критический порог | Решение |
|---|---|---|---|
| **Отображение, поиск и сортировка «Библиотека»** | `observeTracks()` -> `associateBy` + `LibraryScreen` пересортировка/фильтрация + зависимость от `downloadStates` (`@Relation`) на `Main` (`PERF-002`) | ~1 500–5 000 треков; ощутимые задержки при каждом лайке, чекпоинте или 750 мс тике загрузки | Вынести индексацию/поиск/сортировку на `Dispatchers.Default`/SQL; отделить прогресс загрузки от `observeTracks` |
| **Рекомендации и умные плейлисты** | Полный `allDiscoveryCandidates()` + `Normalizer` до проверки `cachedHomeKey` (`PERF-008`); $O(N \cdot M)$ `heardTracks.any { isDuplicateOrVariant(...) }` (~250 000 нормализаций); $O(K \cdot N)$ выбор (`PERF-008`) | ~2 000–5 000 треков; до 20 000+ строк `history` (`recent()`) | Проверка кэша до загрузки БД; индекс по нормализованному первичному артисту; `PriorityQueue`; подзапрос `LIMIT 20` в `recent()` |
| **Локальный скан `MediaStore` и локальный поиск** | 5 000 отдельных `SELECT localTrack` (`PERF-005`); `OFFSET` $O(N^2/500)$ в `searchPage`; до 100 последовательных IPC `openAssetFileDescriptor` | ~2 000+ локальных файлов | Предзагрузка `localUri -> Track` одним запросом; keyset-пагинация; `Index("state")` в `OfflineDownload` |
| **Большие очереди воспроизведения (5 000 треков)** | Каждые 5 с перебор очереди + 2× `JSONArray(5000)` (`PERF-007`); копирование всех 5 000 `MediaItem` в `standby` `ExoPlayer` (`DualDeckPlayer`) | > 1 000 треков в очереди | `queueVersion` для O(1) проверки неизменности; `encode` на `Dispatchers.Default`; окно подгрузки на `standby` |
| **Холодный старт `Downloads.reconcile()` и импорт плейлистов** | `reconcile()` делает $N+1$ `SELECT` + $2N$ `Mutex` даже на 5 000 завершённых (`"complete"`) треках (`PERF-011`); `importPlaylist(1000)` делает до 3 000 SQL-запросов (`PERF-006`) | > 500–1 000 скачанных/импортируемых треков | Фильтрация активных загрузок в SQL до цикла `reconcile`; пакетные `putAll` + `addLinks` в `importPlaylist` |

---

## 4. Каталог `PERF-001`..`PERF-016` и матрица смежных узлов

### 4.1. Сводная матрица смежных производительностных узлов других доменов

| Смежный ID | Домен / Приоритет | Ключевое влияние на производительность | Подробное описание |
|---|---|---|---|
| `ARCH-009` | `ARCH` / `P2` | Каждые 750 мс прогресса загрузки перестраивается `smartTrackState` и перезагружается UI Загрузок | `AUDIT_FULL_REPORT.md` (§ 6.2) |
| `DL-009` | `DL` / `P2` | Массовая загрузка создаёт $N$ корутин `forEach { launch }` и до $N$ `WorkRequest` одновременно | `AUDIT_SEARCH_DOWNLOAD.md` |
| `SRCH-007` | `SRCH` / `P2` | Последовательный HTTP-резолвинг 3–5 обложек в Yandex/Deezer удлиняет TTFB поиска | `AUDIT_SEARCH_DOWNLOAD.md` |
| `SRCH-011` | `SRCH` / `P2` | Неограниченный fan-out 10–14 параллельных корутин в `MusicCatalogRepository.search` | `AUDIT_SEARCH_DOWNLOAD.md` |
| `SRCH-019` | `SRCH` / `P4` | Поштучная публикация пробы и смешивание этапов загрузки в UX поиска (связано с `PERF-010`) | `AUDIT_SEARCH_DOWNLOAD.md` |
| `FEAT-002` | `FEAT` / `P1` | Последовательная генерация до 5 `DailyMix` блокирует Главную на 60–120+ секунд | `AUDIT_CRITICAL_ISSUES.md` |
| `UI-023` | `UI` / `P4` | Лишний `LazyRow(userScrollEnabled = false)` и мелкие проходы UI (пп. 1 и 4 перенесены в `PERF-013` и `PERF-004`) | `AUDIT_FULL_REPORT.md` (§ 6.1) |
| `PLAY-014` | `PLAY` / `P4` | Крупные `MediaItem` бандлы и мелкие избыточные аллокации в `PlaybackService` | `AUDIT_FULL_REPORT.md` (§ 6.5) |

---

### 4.2. Подтверждённые баги (`PERF`: 13 — 1 `P1`, 11 `P2`, 1 `P3`)

#### PERF-001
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

#### PERF-002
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

#### PERF-003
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

#### PERF-004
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

#### PERF-005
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

#### PERF-006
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

#### PERF-007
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

#### PERF-008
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

#### PERF-009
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

#### PERF-010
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

#### PERF-011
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

#### PERF-012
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

#### PERF-014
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

---

### 4.3. Вероятные дефекты (`PERF`: 1 — `P3`)

#### PERF-015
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

---

### 4.4. Предложения по улучшению (`PERF`: 2 — `P4`)

#### PERF-013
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

#### PERF-016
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
