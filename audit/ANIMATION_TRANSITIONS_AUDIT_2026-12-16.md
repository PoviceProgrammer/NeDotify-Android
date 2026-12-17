# Аудит анимаций и переходов NeDotify Android

Дата: 2026-12-16
Область: `app/src/main/java/ru/nedotify/app/ui/**` (Compose UI, Liquid Motion, плеер, мини-плеер, настройки, списки).
Методика: **статический разбор кода** (чтение исходников, поиск анимационных примитивов, сверка таймингов и layout-путей). На устройстве/эмуляторе не запускалось, трассировка Compose/GPU не снималась, fps-замеров нет. Выводы о «рваности» — это предсказанные по коду дефекты; для спорных пунктов указано, что нужно подтвердить записью экрана / Layout Inspector.

Связанный контекст: в этой же сессии переименованы 12 подписей акцентных тем (`AppearanceScreen.kt`, функция `appearanceAccentLabel`): Спектр, Туман, Полночь, Лазурь, Эвкалипт, Аметист, Сакура, Дюна, Лагуна, Янтарь, Антрацит, Синхро. Внутренние id не менялись.

---

## 1. Краткое резюме

| # | Что | Где | Симптом |
|---|-----|-----|---------|
| 1 | Рассинхрон shared-element при открытии/закрытии плеера | `MusicApp.kt:431-436, 578-584`, `LiquidMotion.kt:61-63, 82-84, 88-105` | Заголовок/обложка «телепортируются» на 100–200 мс из-за разных длительностей у shared bounds и у fade/visibility |
| 2 | Появление/исчезновение мини-плеера меняет высоту хрома одним кадром | `MusicApp.kt:578-584`, `LiquidAppChrome.kt:226-243, 247-266` | При старте первого трека и при остановке дёргается нижний отступ контента и высота бара; слайд есть только у появления, у исчезновения — нет |
| 3 | Скрытие хрома при открытии клавиатуры «прыгает» | `LiquidAppChrome.kt:176-183, 255-266` | `chromeInsets` переключается мгновенно по `keyboardVisible`, а бар ещё 110–150 мс уезжает |
| 4 | Выбранные элементы в настройках внешности переключаются без анимации | `AppearanceScreen.kt:644-704, 748-769, 804-920, 1129-1208` | Галочки, рамки, фон строки и «шапки» появляются/исчезают скачком; бейдж меняет ширину строки и сдвигает подпись |
| 5 | `animateContentSize` на каждой карточке загрузки + вложенные `LiquidReveal`/`LiquidSwap` | `DownloadsScreen.kt:45-46, 57-58, 72, 93, 103-121` | Несколько независимых анимаций размера в одном элементе `LazyColumn`; смена состояния загрузки пересчитывает размер несколько раз за кадр |
| 6 | `LiquidSwap` для действия загрузки без заданного `motion`/`direction` | `DownloadsScreen.kt:93` (и дефолтный `Slide` в `LiquidMotion.kt:123-125, 173-177`) | Кнопка всегда въезжает «как новая» слева/справа даже при откате состояния (например, `downloading → queued/paused`), направление не отражает семантику |
| 7 | Коллапс мини-плеера меняет `LocalChromeInsets` каждый кадр скролла | `MiniPlayer.kt:146, 176-180, 202-207`, `LiquidAppChrome.kt:123-127, 263` | При прокрутке список получает новый нижний padding каждый кадр пружины — лишние рекомпозиции/релейауты контента под баром |
| 8 | `animatedPalette` анимирует ~20 ролей темы 380 мс и перекрашивает всё поддерево | `Design.kt:162, 183-207`; `MusicApp.kt:441`, `WelcomeWizardScreen.kt:144` | Смена акцента/темы/обложки вызывает 380 мс перекраску всего MaterialTheme, включая оверлей плеера и мастер; на слабых устройствах — просадка |
| 9 | `.glass()` анимирует blur/alpha 290 мс даже при `LocalReduceMotion` | `Design.kt:235-257` | `canBlur` отключает только `hazeEffect`, но `animateDpAsState`/`animateFloatAsState` продолжают идти; при reduced motion и power save переход не мгновенный |
| 10 | Блюр строк лирики через `RenderEffect` на каждую строку | `LyricsView.kt:472-535` (и автоскролл `LyricsView.kt:200-289`) | Несколько строк одновременно анимируют blur/alpha/lead вес; `RenderEffect` на слой каждой строки во время скролла и смены строки |

---

## 2. Сводная таблица находок

| ID | Severity | Категория | Файл:строки | Суть |
|----|----------|-----------|-------------|------|
| A1 | High | Рваный переход | `MusicApp.kt:432-436, 578-584`; `LiquidMotion.kt:63, 83, 88-105` | shared bounds плеера 550/450 мс vs fade и visibility 180–340 мс |
| A2 | High | Джанк/скачок layout | `MusicApp.kt:578-584`; `LiquidAppChrome.kt:230-243, 255-266` | Изменение высоты нижнего бара и `LocalChromeInsets` без анимации высоты/insets |
| A3 | Medium | Рваный переход | `LiquidAppChrome.kt:176-183, 255-261` | Инсеты срабатывают раньше/независимо от exit-анимации бара при IME |
| A4 | Medium | Джанк при скролле | `MiniPlayer.kt:146, 176-180, 202-207`; `LiquidAppChrome.kt:123-127, 263` | `reserveHeight` меняет измеренную высоту на каждом кадре collapse-пружины |
| B1 | Medium | Отсутствующий переход | `AppearanceScreen.kt:644-704, 748-769` | Radio sheet: фон строки, фон/тинт иконки и индикатор переключаются мгновенно |
| B2 | Medium | Отсутствующий переход | `AppearanceScreen.kt:804-920` | `ModePreviewTile`: бейдж и толщина рамки без анимации |
| B3 | Medium | Отсутствующий переход | `AppearanceScreen.kt:1129-1208` | `AccentSwatchTile`: бейдж-галочка появляется через `if (selected)` — скачок + сдвиг подписи |
| B4 | Low/Medium | Отсутствующий переход | `LiquidMotion.kt:344-369` | `LiquidMenuAction`: выбранный фон и галочка без анимации |
| B5 | Low | Отсутствующий переход | `WelcomeWizardSteps.kt:193-201 vs 215-228` | Цвета `badgeBg`/`badgeInk` анимируются, но иконка-плашка рядом использует сырые цвета |
| B6 | Low | Отсутствующий переход | `ArtistScreen.kt:169-267` | Переключение обзора/детализации и тулбара без общего перехода секции |
| C1 | Low/Medium | Несогласованность | `DownloadsScreen.kt:93`, `MiniPlayer.kt:242-256`; `LiquidMotion.kt:145-177` | `Slide` по умолчанию всегда «вперёд», нет Fade для смены того же состояния/метаданных |
| C2 | Medium | Единый источник таймингов | `LiquidMotion.kt:145-177`, `MusicApp.kt:432-436`, `Design.kt`, `TrackRow.kt:149-153, 193-197`, `LiquidPlayerContent.kt:964-998`, `WelcomeWizardScreen.kt:428-487` | Тайминги захардкожены в разных местах и расходятся с `DesignTokens.Motion`/`BrandedMotion` |
| C3 | Medium | Сложные/дорогие анимации | `DownloadsScreen.kt:45-46, 72, 93, 103-121` | `animateContentSize` + вложенные reveal/swap на одной карточке |
| D1 | Medium | Reduced motion | `Design.kt:251-252` | Стекло анимирует blur/tint 290 мс без проверки reduced motion |
| D2 | Low | Reduced motion | `AppearanceScreen.kt:613-616`, `ArtistScreen.kt:385`, `SearchContent.kt:171-172` | Material-компоненты (`ModalBottomSheet`, `DropdownMenu`, `FilterChip`) не используют токены/проверку reduced motion приложения |
| E1 | Medium | Производительность | `LiquidPlayerContent.kt:167-177, 413-505, 582-750, 964-998` | Морфинг плеера читает `largeProgressState`/`vinylProgressState` в композиции; `PlayerMorphingArtwork` пересобирает форму/тень/рамку/фон каждый кадр пружины |
| E2 | Medium | Производительность | `LyricsView.kt:493-535, 200-289, 635-642` | Пер-строчный `RenderEffect` blur + `animateFloatAsState` на alpha/lead/blur + автоскролл |
| E3 | Medium | Производительность | `PlayerBackgroundRenderer.kt:98-108, 187-189, 218-223, 250-255, 314-318` | 2 fullscreen-слоя с blur 22dp и `Crossfade` 500 мс + 8 цветовых анимаций при смене трека/обложки; бесконечный mesh-дрейф |
| E4 | Low | Производительность | `AnimatedIcon.kt:32-109`, `LiquidMotion.kt:410-482`, `LiquidAppChrome.kt:543, 594` | `pointerInput` на каждую иконку; `AnimatedIcon` внутри `AnimatedContent` + tween 280 мс на смену вкладки поверх пружин навигации |
| F1 | Low | Мелкое | `WelcomeWizardScreen.kt:197-206` | `rememberScrollState()` внутри `AnimatedContent` сбрасывает скролл шага при каждом переходе |
| F2 | Low | Мелкое | `TrackRow.kt:321-339` | Бесконечная волна `PlaylistPlaybackMark` пер-строчно в активном списке (gated, но каждый играющий ряд держит infinite transition) |
| G1 | — | Хорошо | `WindowDesign.kt:80-132`; `LiquidMotion.kt:281-320`; `AppearanceScreen.kt:1417-1450` | Диалоги/меню ждут окончания exit перед `exitAction`; сегментированный контрол в `AppearanceScreen` уже анимирует цвета/фон/тень |

---

## 3. Детальный разбор

### A. Рваные переходы и скачки layout

#### A1. Рассинхрон shared-element при открытии/закрытии плеера (High)

**Файлы:** `MusicApp.kt:431-436`, `MusicApp.kt:578-584`, `LiquidMotion.kt:61-63, 82-84, 88-105`.

- Вход плеера: `slideInVertically(tween(550)) + scaleIn(tween(550)) + fadeIn(tween(400))` (`PLAYER_OPEN_MILLIS = 550`, `PlayerOpenEase`).
- Выход плеера: `slideOutVertically(tween(340)) + fadeOut(tween(260))` (`LiquidEase`).
- Shared bounds (`sharedPlayerArtwork`, `sharedPlayerTitle`): `550` мс при открытии, **`450` мс при закрытии** (`LiquidMotion.kt:83`).
- Видимость мини-плеера (`MiniPlayerHost`):
  - при открытии плеера: `playerVisibility.AnimatedVisibility(visible = { !it }, enter = fadeIn(240, delay 120), exit = fadeOut(180))` — мини-плеер исчезает за ~180 мс, тогда как shared bounds летят 550 мс;
  - при закрытии: внешний `AnimatedVisibility` мини-плеера появляется с `fadeIn(tween(220))` и только потом внутренний с `delayMillis = 120`, `fadeIn(240)`; плеер в это время уже уходит за 340/260 мс; shared title идёт 450 мс.

**Сценарий:** свайп вниз/назад из полноэкранного плеера: обложка и заголовок «долетают» до мини-плеера уже после того, как оверлей плеера исчез (340 мс < 450 мс), а при открытии мини-плеер исчезает заметно раньше, чем заканчивается полёт shared bounds (180 мс < 550 мс). Визуально — рывок/прыжок заголовка и обложки в последние 100–200 мс.

**Рекомендация:** один источник таймингов для всей связки: например, `val playerBounds = if (opening) tween(PLAYER_OPEN_MILLIS, easing = PlayerOpenEase) else tween(PLAYER_CLOSE_MILLIS, easing = LiquidEase)` и использовать те же `PLAYER_OPEN_MILLIS`/`PLAYER_CLOSE_MILLIS` для `AnimatedVisibility` плеера, мини-плеера и shared bounds. Скрытие мини-плеера при открытии привязать к `playerVisibility` (например, без 120 мс задержки на входе или с общей длительностью). Проверить на устройстве slow-motion записью.

#### A2. Появление/исчезновение мини-плеера меняет высоту хрома и инсеты одним кадром (High)

**Файлы:** `MusicApp.kt:578-584`, `LiquidAppChrome.kt:226-243, 247-266`.

- Внешний `AnimatedVisibility` мини-плеера: enter `fadeIn(220) + slideInVertically(280) { it / 6 }`, exit только `fadeOut(120)` — без слайда/сжатия высоты.
- Нижний бар (`LiquidAppChrome.kt:226-243`) измеряет `player` и `navigation`; высота layout = `player.height + navigation.height + gap`, где `gap = 6.dp` только если `player.height > 0`. При появлении мини-плеера высота бара скачком увеличивается на высоту плеера + 6dp, при исчезновении — так же скачком уменьшается (поскольку exit не сворачивает высоту, а `AnimatedVisibility` убирает контент после 120 мс).
- `Scaffold` отдаёт этот padding в `LocalChromeInsets` (`LiquidAppChrome.kt:255, 263`). Пока мини-плеер ЕЩЁ прозрачен (fade-in 220 мс) и слайдится (280 мс), список уже получил полный нижний отступ — контент прыгает вверх на кадре старта воспроизведения. При остановке — прыгает вниз через 120 мс.

**Сценарий:** нажать Play на первом треке в пустом состоянии / остановить воспроизведение; при переключении трека на трек высота не меняется, но при старте/стопе — резкий скачок отступа списка и FAB/контента.

**Рекомендация:** анимировать высоту участия мини-плеера (например, `animateContentSize` на хосте или обёртка с `AnimatedVisibility` + `shrinkVertically/slideOutVertically` и общим `SizeTransform`/`animateDpAsState` на `playerHeight`), и/или не менять `LocalChromeInsets` до/после анимации: провайдить целевой padding с `animateDpAsState` (или `lerp` по прогрессу появления). Убрать расхождение: либо `gap` входит в анимируемую высоту, либо всегда присутствует в баре.

#### A3. Клавиатура (IME) скрывает бар, но инсеты переключаются мгновенно (Medium)

**Файлы:** `LiquidAppChrome.kt:176-183, 255-261`.

- Бар скрывается через `AnimatedVisibility(!keyboardVisible)` с exit `fadeOut(110) + slideOutVertically(150)`.
- Но `chromeInsets = if (keyboardVisible) PaddingValues(top = topInset) else padding` и `consumeWindowInsets(...)` меняются в тот же момент, когда `WindowInsets.isImeVisible` переключился, независимо от exit-анимации бара. `LocalChromeInsets` меняется мгновенно → контент, использующий `chromeBottomPadding()`, прыгает.
- Вдобавок `ime` padding на контент-контейнере (`windowInsetsPadding(ime.only(Bottom))`) и собственный exit бара идут с разной длительностью.

**Сценарий:** открыть поиск/поле ввода, когда виден мини-плеер и нижняя навигация: бар красиво уезжает 110–150 мс, но нижний отступ списка меняется рывком в первом кадре появления клавиатуры; при закрытии клавиатуры бар въезжает за 190 мс, а отступ возвращается мгновенно.

**Рекомендация:** вычислять нижний inset для контента из фактического положения бара (например, `animateDpAsState(if (keyboardVisible) 0.dp else barHeight)` с той же длительностью, что и exit/enter, либо провайдить insets внутри `AnimatedVisibility`-контента/по `transition.currentState`/`isRunning`). Согласовать длительности с системной анимацией IME.

#### A4. Коллапс мини-плеера пересчитывает высоту и инсеты каждый кадр скролла (Medium)

**Файлы:** `MiniPlayer.kt:146, 176-180, 202-207`; `LiquidAppChrome.kt:123-127, 263`.

- `collapsibleHeight = (cardHeight - MiniControlSize).coerceAtMost(10.dp)`.
- `reserveHeight` (`Modifier.layout`) возвращает высоту `constraints.minHeight`-max с уменьшением на `collapsibleHeight * compact.value`; внутри строки тот же `compact.value` уменьшает контент.
- `compact` — пружина от scroll-connection (`LiquidAppChrome.kt:123-127`), то есть каждый кадр пружины в течение ~300+ мс меняет измеренную высоту `MiniPlayer` на доли dp (до 10dp), а значит и высоту нижнего бара, и `LocalChromeInsets`.
- Все экраны, читающие `chromeBottomPadding()`/`LocalChromeInsets` (и `padding` из Scaffold), рекомпозируются/релейаутятся каждый кадр анимации коллапса, хотя это чисто визуальный эффект сжатия.

**Сценарий:** прокрутка списка с видимым мини-плеером; при каждом прохождении порога 24dp высота бара и нижний отступ «дышат» на 10dp, контент под баром перемеряется. Визуально может быть незаметно, но это лишняя работа в кадре на слабых устройствах; при быстром реверсе скролла выглядит как дрожание нижней кромки.

**Рекомендация:** не менять фактическую высоту layout от `compact`: резервировать постоянную высоту (например, `cardHeight`), а сжимать/поднимать только визуальный слой (`graphicsLayer` scale/translationY) или уменьшать не более чем на несколько dp с фиксированным округлением. Если уменьшение высоты нужно для «парящего» бара — анимировать итоговый inset отдельным `animateDpAsState`/snap-порогом, а не линейно каждый кадр.

---

### B. Отсутствующие/мгновенные переходы

#### B1. `AppearanceRadioSheet`: выбор строки без анимации (Medium)

**Файл:** `AppearanceScreen.kt:644-704` (внутри `ModalBottomSheet`, `613-616`).

- `.background(if (isSelected) colors.surfaceContainerHigh else Color.Transparent)` (`652`) — фон строки переключается скачком.
- Иконка-контейнер: `.background(if (isSelected) colors.primaryContainer else colors.surfaceContainerHigh)` (`673`) и `tint = if (isSelected) colors.primary else colors.onSurfaceVariant` (`680`) — скачком.
- `RadioCheckIndicator(selected = isSelected)` (`701`, реализация `748-769`): `if (selected)` целиком подменяет индикатор (заливка + галочка vs контур) без анимации.

**Сценарий:** выбор варианта в шторке (например, «Отдельные обложки»/тема акцента): строка мгновенно заливается, галочка появляется рывком.

**Рекомендация:** `animateColorAsState` для фона строки, фона/тинта иконки; для индикатора — `AnimatedContent`/`Crossfade` или общий `animateFloatAsState` с интерполяцией радиуса/альфы галочки; длительности из `BrandedMotion.state/switch` с проверкой `LocalReduceMotion`.

#### B2. `ModePreviewTile`: бейдж и рамка без перехода (Medium)

**Файл:** `AppearanceScreen.kt:804-964`.

- Цвета рамки/фона/текста уже анимируются (`813-823`, tween 120 мс).
- Но толщина рамки: `.border(if (selected) 1.75.dp else 1.dp, ringColor, outerShape)` (`835`) — скачок толщины (меняет внутренние размеры на 0.75dp, контент может дрогнуть).
- Бейдж выбранного режима: `if (selected) { ... }` (`903-920`) — появляется/исчезает без fade/scale.

**Сценарий:** переключение режима плеера (например, «Винил» ↔ «Стандартный»): рамка меняет толщину рывком, бейдж «выбран» выскакивает.

**Рекомендация:** анимировать толщину через `animateDpAsState` (и компенсировать padding, чтобы контент не сдвигался, либо рисовать рамку на `drawWithCache`/`drawBehind`, не влияя на layout), бейдж обернуть в `AnimatedVisibility` с fade+scale из `BrandedMotion`.

#### B3. `AccentSwatchTile`: галочка появляется скачком и сдвигает подпись (Medium)

**Файл:** `AppearanceScreen.kt:1129-1208`.

- Кольцо/фон/цвет текста анимируются 120 мс (`1139-1149`).
- Бейдж-галочка: `if (selected) { Box(...) }` (`1191-1206`) — без `AnimatedVisibility`; он входит в тот же `Row`, что и подпись, поэтому при выборе ширина группы меняется мгновенно, подпись (с `autoSize`) может «прыгнуть»/пережаться.
- Толщина рамки `.border(if (selected) 1.5.dp else 1.dp, ...)` (`1161`) тоже меняется мгновенно.

**Сценарий:** тап по любой из 12 тем (Спектр…Синхро): кружок плавно подсвечивается, но галочка «выстреливает» и текст рядом дёргается.

**Рекомендация:** резервировать место под бейдж всегда (или выносить его в отдельный слой `Box` поверх, не влияя на layout), а видимость анимировать `AnimatedVisibility(fadeIn + scaleIn)`; толщину рамки — `animateDpAsState` или `drawBehind`.

#### B4. `LiquidMenuAction`: выбранный пункт без анимации (Low/Medium)

**Файл:** `LiquidMotion.kt:344-369`.

- `.background(if (selected) palette.surfaceContainer else Color.Transparent)` (`360`), `tint` вычисляется ветвлением (`351-356`), галочка `if (selected) AnimatedIcon(Check...)` (`367`) — всё мгновенно, хотя всплывающее меню (`LiquidMenu`, `281-320`) анимируется.

**Рекомендация:** `animateColorAsState` для фона и `tint`, `AnimatedVisibility` для галочки (с reduced-motion — snap).

#### B5. Мастер настройки: плашка разрешения и иконка рядом живут по-разному (Low)

**Файл:** `WelcomeWizardSteps.kt:193-201 vs 215-228`.

- `badgeBg`/`badgeInk` анимируются (`animateColorAsState`, 193-201) и используются в пилюле `background(badgeBg)` (`240`) и `tint = badgeInk` (`246`).
- Но 40dp-иконка рядом (`215-228`) использует сырые `if (granted) colors.primaryContainer else colors.surfaceContainerHigh` и `if (granted) onPrimaryContainer else onSurfaceVariant`. При смене статуса пилюля плавно перекрашивается, а квадрат иконки — скачком.

**Рекомендация:** использовать `badgeBg`/`badgeInk` и для иконки (или отдельные `animateColorAsState` с тем же спеком).

#### B6. `ArtistScreen`: смена режима «обзор ↔ детали» без перехода (Low)

**Файл:** `ArtistScreen.kt:169-267`.

- Один и тот же `LazyColumn` перестраивается по `state = if (selected == null) overview else list`; на элементах `liquidItemMotion()` (то есть `animateItem`), но смена набора секций и заголовка не обёрнута в общий `AnimatedContent`/`LiquidSwap`. Заголовок детализации (`244`) и секции появляются/исчезают без согласованной анимации; возможно, `animateItem` смягчит часть строк, но текстовый блок «детализация» и обзор просто подменяются.
- `ArtistScreen.kt:364-380`: тулбар поиска анимируется (220/180 мс), `ArtistScreen.kt:317-322`: точки фото-пейджера — 200 мс с reduced snap (нормально).
- `ArtistScreen.kt:385`: `DropdownMenu` сортировки — Material-дефолт, без токенов приложения и без проверки reduced motion.

**Рекомендация:** для смены overview/detail использовать `LiquidSwap` с `Fade`+`resize` или `AnimatedContent` по `selected == null`; `DropdownMenu` оставить Material (осознанно) либо задокументировать исключение.

---

### C. Несогласованность и «сложные» анимации

#### C1. Направление/тип `LiquidSwap` по умолчанию не соответствует сценариям (Low/Medium)

**Файлы:** `DownloadsScreen.kt:93`, `MiniPlayer.kt:242-256`; `LiquidMotion.kt:119-128, 131-139, 160-177`.

- В `DownloadsScreen.kt`:
  - `72`: `motion = { _, _ -> LiquidTransition.Fade }` — статус загрузки меняется фейдом (хорошо);
  - `104`, `116`: тоже `Fade` (хорошо);
  - `93`: `LiquidSwap(item.state, Modifier.size(48.dp), label = "download-action")` — **без** `motion`; используется дефолт `Slide` c `direction = { _, _ -> 1 }`, без `direction`, и без `resize`. При любом изменении состояния (`queued → downloading → paused → failed → complete`) новая кнопка всегда въезжает справа с `scaleIn(0.985)+slide(340 мс)` как «следующий экран», хотя семантически это обновление того же действия. Иконка может «прыгать» между позициями.
- `MiniPlayer.kt:242-256`: `LiquidSwap(now, …, label = "mini-track", direction = ::playerTrackDirection, contentKey = { Triple(id, title, artist) })` — `motion` не задан (дефолтный `Slide`), `resize` не задан. При смене трека, когда `playerTrackDirection` возвращает `0` (например, сменилась очередь/трек при несовпадающих очередях, `activeIndex < 0` или `id` изменился в рамках той же позиции), а `contentKey` изменился, новый заголовок всё равно въезжает `slideIn(tween(340)) + scaleIn` как направленный переход. В `LiquidPlayerContent.kt:1029` для `direction == 0` используется `Fade` — здесь этой ветки нет. Плюс `resize = false` при разной высоте строк (например, у трека без артиста одна строка вместо двух) обрезает контент по `clipToBounds()` на время перехода.

**Рекомендация:** ввести хелпер `liquidStateMotion(previous, next) = if (…same…) Fade else Slide` и использовать в `DownloadsScreen.kt:93`, `MiniPlayer.kt`, `LiquidPlayerContent.kt`; для замены действия в квадратной кнопке использовать `Fade` (или `Crossfade`) без `scaleIn`, чтобы не было ощущения «нового экрана».

#### C2. Разрозненные тайминги (Medium, maintenance/UX-консистентность)

Одинаковые по смыслу переходы имеют разные длительности/кривые в разных файлах:

- `LiquidMotion.kt`:
  - `Fade`: enter 180 / exit 120 (`150-151`);
  - `Lyrics`: `BrandedMotion.state(false)` / `runner()` / `menu(false)` / `screen(false)` (`152-158`);
  - `Tab`: enter 240 (+slide 240) / exit 180 (`161-166`);
  - `Page`: enter fade 220 + slide 300 / exit fade 170 + slide 245 (`169-172`);
  - дефолтный `Slide`: enter fade 225/45 + slide 340 + scale 340 (0.985) / exit fade 150 + slide 210 (`173-177`);
  - `LiquidReveal`: enter 310/220/280, exit 245/110 (`232-236`);
  - `rememberLiquidBackTransition`: cancel-возврат 170 мс (`218`);
  - `LiquidListItem`/`animateItem`: in 220 / placement spring(0.88, 370) / out 130 (`64-66, 113-115`).
- Плеер: open 550 / close 340, fade 400 / 260 (`MusicApp.kt:432-436`), shared bounds 550 / 450 (`LiquidMotion.kt:83`).
- Мини-плеер: появление 220 + slide 280, исчезновение 120; вложенный enter 240 с delay 120, exit 180 (`MusicApp.kt:578-584`).
- Тема: `animatedPalette` 380 (`Design.kt:183-207`), `.glass()` 290 (`Design.kt:251-252`).
- Coil crossfade: 220 (`Design.kt:301`), 160 (`BrandedPlaylistPage.kt:394`), 180 (`MiniPlayerPreview.kt:964`), 220 (`HomeSections.kt:937`), 120/0 (`TrackRow.kt:149-153`? — там `DesignTokens.Motion.fast`), `DesignTokens.Motion`: fast 120 / normal 220 / player 300; `BrandedMotion`: press 100, switch 170, menu 160, dialog 200, state 180, screen 240, palette 380.
- Material-компоненты: `ModalBottomSheet` (`AppearanceScreen.kt:613-616`), `DropdownMenu` (`ArtistScreen.kt:385`), `FilterChip` (`SearchContent.kt:171-172`) — свои спеки Material3, не приложенческие.

Это не обязательно баг, но «голос» приложения плывёт: переходы одного класса ощущаются по-разному, а изменение токена не меняет всё.

**Рекомендация:** свести длительности в `DesignTokens.Motion` / `BrandedMotion` (например, `screenEnter = 300`, `screenExit = 240`, `fadeEnter = 180`, `fadeExit = 120`, `playerBoundsOpen/Close`) и использовать их в `LiquidSwap`, `LiquidReveal`, плеере, мини-плеере, `animatedPalette`, `.glass()`, Coil-crossfade. Отдельно решить, где Material-оверлеи (`ModalBottomSheet`, `DropdownMenu`) остаются Material или оборачиваются своими `NeDotifyDialog`/`LiquidMenu`.

#### C3. `DownloadCard`: несколько конкурирующих анимаций размера/появления (Medium)

**Файл:** `DownloadsScreen.kt:45-46, 57-58, 72, 93, 103-121`.

- Внешний `Column` карточки: `animateContentSize(tween(220, LiquidEase))` (`45-46`, `57-58`) — анимирует ЛЮБОЕ изменение размера карточки.
- Внутри одновременно: два `LiquidReveal` (`103` — кнопка сохранения/ожидания; `114` — прогресс-бар) с собственными expand/shrink+fade+slide, `LiquidSwap` для текста статуса (`72`), для кнопки действия (`93`) и для прогресса (`116`).
- При переходе `downloading → complete` за один кадр меняются: статус-текст (Fade 180/120), кнопка действия (Slide 340), прогресс-бар (LiquidReveal exit 245+110, при этом `resize=false`), кнопка экспорта (LiquidReveal enter 310) → родительский `animateContentSize` пытается анимировать высоту, пока дочерние expand/shrink уже меняют её; возможны вложенные релейауты и «резиновая» высота / дрожание нижних элементов в `LazyColumn`. `LiquidSwap` без `resize` при этом клипуется (`Modifier.clipToBounds()` в `LiquidMotion.kt:145`), так что текст статуса, меняющий высоту (например, «В очереди · повтор через N с» в две строки), может обрезаться на время Fade.

**Сценарий:** загрузка завершается/ставится на паузу в списке загрузок: карточка «дышит» высотой, рядом расположенные элементы дёргаются; при смене длинного статуса на короткий возможен клип.

**Рекомендация:** оставить одну анимацию размера на карточку (родительский `animateContentSize`), а `LiquidReveal` внутри перевести на `Fade`/`AnimatedVisibility` без изменения высоты (или наоборот — убрать `animateContentSize` и дать `LiquidReveal`/`LiquidSwap(resize=true)` управлять высотой). Для статуса включить `resize = true` либо задать фиксированную высоту/`minLines`, чтобы избежать клипа. `motion` у `LiquidSwap` действия (`93`) и прогресса (`116`) задать явно.

---

### D. Reduced motion / power save

#### D1. `.glass()` не уважает reduced motion (Medium)

**Файл:** `Design.kt:235-257`.

- `canBlur = frosted && !LocalPowerSave.current && !LocalReduceMotion.current && style.tier != "none" && style.blurPx > 0` — управляет только тем, применять ли `hazeEffect`.
- `targetBlur`, `targetAlpha` затем анимируются `animateDpAsState(…, tween(290, easing = LiquidEase))` и `animateFloatAsState(…, tween(290, easing = LiquidEase))` (`251-252`) **без** ветки для reduced motion / power save.

**Сценарий:** при включённом «Уменьшении движения» или энергосбережении при переключении glass-эффекта/темы blur и tint всё равно плавно меняются 290 мс (вместо мгновенной смены). Для power save это ещё и лишние кадры с изменением `hazeEffect`-параметров.

**Рекомендация:** `val spec = if (LocalReduceMotion.current || LocalPowerSave.current) snap() else tween(290, easing = LiquidEase)` для обеих анимаций; при reduced motion — сразу целевые значения.

#### D2. Material-оверлеи вне политики reduced motion (Low)

- `AppearanceScreen.kt:613-616`: `ModalBottomSheet` с `rememberModalBottomSheetState(skipPartiallyExpanded = true)` — show/hide идут по спецификациям Material3, не по токенам `BrandedMotion`/`LocalReduceMotion`.
- `ArtistScreen.kt:385`: `DropdownMenu` — аналогично.
- `SearchContent.kt:171-172`: стандартный `FilterChip` (ветка non-branded) — ripple/анимации Material.

Не критично (системные анимации Compose обычно следуют настройке «Убрать анимацию» на уровне Window/Compose? — **требует проверки на устройстве**), но для единообразия стоит заменить на собственные компоненты (`LiquidMenu`/`LiquidAlertDialog`-стиль) или явно задокументировать как исключение.

---

### E. Производительность анимаций (потенциальный джанк)

#### E1. Морфинг плеера: рекомпозиция и пересборка модификаторов каждый кадр пружины (Medium)

**Файл:** `LiquidPlayerContent.kt:167-177, 413-505, 582-750, 964-998`.

- `largeProgressState`/`vinylProgressState` — `animateFloatAsState(spring(dampingRatio = .78f, stiffness = 310f))` (`167-177`).
- `PortraitMorphingPlayerLayout` — кастомный `Layout`, читает `largeProgressState.value` (`485`) → пересчитывает размеры/позиции artwork на каждом кадре пружины (это ожидаемо для layout-морфинга).
- `PlayerMorphingArtwork` (`582-750`) читает `largeProgressState.value` и `vinylProgressState.value` прямо в композиции (`598-599`) и на каждом кадре:
  - создаёт `RoundedCornerShape(cornerDp)` (`606`);
  - `.shadow(shadowElevation)` (`607-610`) — тень с меняющейся высотой;
  - переключает `bottomFadeModifier` при `largeProgress > 0.01f` (`614-628`) — на границе порога возможен скачок модификатора;
  - пересчитывает толщину/цвет рамки (`633-638`) и условие `.then(if (largeProgress < 0.95f) Modifier.border(...))` (`650`) — на пороге 0.95 рамка исчезает скачком (вместо плавного исчезновения);
  - `vinylAngle` / поворот винила (`655+`);
  - вложенные `BoxWithConstraints` (`306-320`).

**Сценарий:** сворачивание/разворачивание полноэкранного плеера (drag или переход из мини-плеера): каждый кадр пружины пересобирает композицию artwork с созданием шейпа, тени и переключением условий; на средних устройствах возможны пропуски кадров в момент морфинга. Пороговые переключения (`> 0.01`, `< 0.95`, `vinylProgress > 0.01f`/`> 0.5f`) могут давать видимые «щёлчки» (тень/рамка/фейд появляются/исчезают не с нуля).

**Рекомендация:** читать прогресс в фазе layout/draw (`graphicsLayer { }`, `drawWithCache`, `derivedStateOf` с порогами), а не в теле композиции; шейп кэшировать (`remember(cornerDp)` — но `cornerDp` меняется каждый кадр, поэтому лучше анимировать через `graphicsLayer { shape = … }` или `RoundedCornerShape(percent)`); заменить жёсткие пороги плавными множителями (например, `alpha = ((largeProgress - 0.01f) / 0.05f).coerceIn(0f, 1f)` для фейда, `(1f - largeProgress) / 0.05f` для рамки, `vinylProgress` для тени/рамки). `shadow(elevation)` на каждом кадре дорог — при возможности заменить на `graphicsLayer { shadowElevation = …; shape = …; clip = true }` или анимировать `shadowElevation` в `graphicsLayer`.

- `PlayerDetails` (`964-998`): `alignSpring`/`paddingSpring` (spring 0.78/340 и 0.80/340) для `alignmentBias`/`titleBias` и др. — эти значения читаются в layout/композиции; проверить, что анимация текста не вызывает рекомпозицию тяжёлых соседей (вынести чтение в `graphicsLayer`/`layout`).
- `AnimatedVisibility` мини-обложки (`1000-1123`) — enter spring/exit tween; ок.

#### E2. Лирика: пер-строчный blur через `RenderEffect` и анимации на каждой строке (Medium)

**Файл:** `LyricsView.kt:421, 444, 493-498, 531-535`; автоскролл `200-289`; прогресс строки `635-642`.

- Для каждой строки:
  - `lineAlpha` (`493`) и `leadWeight` (`494`) — `animateFloatAsState` (в reduced motion — `snap`);
  - `blur` (`498`) — `animateFloatAsState` с пружиной/твином, `renderEffect = blurSteps.getOrNull(blur.value.roundToInt() - 1)` (`534`) — то есть на слой строки вешается `RenderEffect` (блюр) на время анимации;
  - `introAlpha` (`444`) — ещё одна анимация;
  - пер-строчный `Animatable phase` (`635-642`) для прогресса караоке + `LiquidReveal` (`593`).
- Автоскролл: `list.animateScrollBy(delta, tween(scrollDuration, LyricsFollowEase))` (`251`, `270`), `scrollDuration` 840 мс (300 мс в power save) + `jumpOpacity` анимации (`212`, `226`, `281`). При быстром скролле/смене строки десятки строк одновременно могут иметь активные `animateFloatAsState`, а видимые строки в зоне размытия — `RenderEffect`.

**Сценарий:** прокрутка текста песни или переход между строками: на слабом устройстве возможны просадки из-за `RenderEffect` на несколько слоёв и одновременных анимаций; при reduced motion блюр отключается (проверено: `blur` → 0 при reduced), но `lineAlpha`/`leadWeight` остаются snap — ок.

**Рекомендация:** ограничить блюр только 1–2 ближайшими к центру строками (или накладывать один общий blur-слой/градиентную маску вместо `RenderEffect` на строку), анимировать прозрачность через `graphicsLayer { alpha }` (сейчас `Text` перекрашивается/перекомпоновывается), перейти на `derivedStateOf` для выбора активной строки, чтобы не рекомпозировать все строки на каждый кадр скролла; проверить Layout Inspector'ом количество перерисовываемых узлов.

#### E3. Фон плеера: fullscreen blur и множество цветовых переходов при смене трека (Medium)

**Файл:** `PlayerBackgroundRenderer.kt:98-108, 187-189, 218-223, 250-255, 314-318`.

- `rememberInfiniteTransition` `player-mesh-drift` (`98-108`, 22 с) при `BLENDED` и воспроизведении — бесконечная анимация (энергозатратно; проверить, что она останавливается на паузе/в фоне).
- 8 `animateColorAsState` (`187-189` ink/muted/active с 420 мс; `218-223` base/upper/lower/accentSolid/coverFallback/themeBg с `colorAnimSpec` 420/650 мс) — при смене трека/обложки/акцента перекрашиваются одновременно.
- `Crossfade` режимов фона (`250-255`, 500 мс, 0 при reduced) и `Crossfade` обложечного bitmap (`314-318`, 480 мс, 0 при reduced/lightweight) — на время кроссфейда в дереве два полноэкранных слоя; обложка рисуется с `.blur(22.dp + extraBlurPx)` (blur по всему экрану) и `graphicsLayer{ scale 1.16 }`.
- `PlayerFrost.kt:153` — ещё один `Crossfade` обложки 420 мс (0 reduced) в frosted-режиме; `LiquidPlayerContent.kt:757-809` — `PlayerCoverImage` с `produceState` декодированием Coil на IO и `AnimatedContent` (slide 300/245 или 200).

**Сценарий:** быстрое переключение треков (next/prev) или смена обложки: одновременно идут 2 fullscreen-слоя с блюром + 8 цветовых анимаций + crossfade режимов/обложки + морфинг; вероятны просадки и «мыло» на средних GPU. Один только `Crossfade` режимов 500 мс с полным блюром поверх — самая тяжёлая часть.

**Рекомендация:** при смене трека не запускать `Crossfade` тяжёлых blur-слоёв одновременно с цветовыми анимациями: сократить/согласовать тайминги (например, 300–350 мс), объединить `base/upper/lower` в один `Brush`/`drawWithCache`, кэшировать blur-битмап (уже `314-318`), проверить остановку `infiniteTransition` при `!isPlaying`/невидимом плеере; на устройствах с `LocalPowerSave` — отключать blur/уменьшать число слоёв (сейчас `lightweight` только для crossfade 314-318, а 250-255 с `tween(0)`? проверить).

#### E4. `AnimatedIcon` и навигация (Low)

**Файл:** `AnimatedIcon.kt:32-109`; `LiquidMotion.kt:410-482`; `LiquidAppChrome.kt:543, 594`.

- Каждый `AnimatedIcon` вешает `pointerInput(Unit) { awaitEachGesture { … } }` (`86-101`) для press-scale; при `LocalReduceMotion.current || !enabled` возвращается обычный `Icon` (`62-65`) — хорошо. Но в длинных списках (иконки в строках, кнопках действий) на каждую иконку создаётся gesture-детектор и `drawWithContent` с clip/rotation.
- `LiquidBottomNavigation` (`LiquidAppChrome.kt:428-607`): две пружины `front`/`rear` + `stretch` в `graphicsLayer`, `lerp`-тинт, плюс `AnimatedIcon(selected)` с tween 280 мс (`543`, `594`) — при переключении вкладки одновременно идут пружины навигации и 280 мс анимация иконки; частые быстрые переключения могут накапливать незавершённые анимации иконок (не критично).
- `TransportGlyph` (`LiquidMotion.kt:410-416`) — `AnimatedContent` для play/pause c `AnimatedIcon` внутри (вложенность), `Buffering`-индикатор; `FavoriteButton` (`421-482`) — `Animatable` pulse + цвет + `AnimatedIcon`.
- `PlaylistPlaybackMark` (`TrackRow.kt:321-339`) — при `playing && lifecycleStarted && !reduced && !powerSave` держит `rememberInfiniteTransition` 960 мс на строку; в плейлисте с одним играющим треком — один, ок; но если `playing` вычислен неверно для каждого ряда — потенциально много. Проверить условие.

**Рекомендация:** для декоративных иконок в списках отключать `pointerInput` (флаг `interactive = false`), оставляя его только для кликабельных кнопок; в навигации синхронизировать длительность анимации иконки с пружиной или использовать одну общую.

---

### F. Мелкие замечания

- **F1. `WelcomeWizardScreen.kt:197-206`:** `LiquidSwap(state = draft.step, direction = { a, b -> b.compareTo(a) })` с дефолтным `Slide` без `resize`; внутри контента `rememberScrollState()` создаётся заново на каждый шаг → позиция скролла шага сбрасывается при возврате «Назад» (если ожидается сохранение). Плюс `LiquidSwap` по умолчанию `Slide`, хотя шаги мастера — это полноэкранные страницы; направление вычисляется сравнением строк? `draft.step` — вероятно enum/строка; проверить, что `compareTo` даёт осмысленное направление (для enum — ordinal). Секции разрешений (`WelcomeWizardSteps.kt:82-86, 132-136`) уже используют `Fade + resize = true` — хорошо.
- **F2. `WelcomeWizardScreen.kt:428-487`:** точки прогресса — `animateDpAsState`/`animateColorAsState` с `BrandedMotion.state(reduced)` (норм). `WelcomeWizardScreen.kt:315-320` — фоновая «волна» alpha через `tween` с reduced-snap (норм). `WelcomeWizardScreen.kt:197-205, 687` — `LiquidReveal` для ошибки (норм).
- **F3. `TrackRow.kt:149-153`:** цвета highlight/заголовка анимируются 120 мс (`DesignTokens.Motion.fast`), `FavoriteButton`/heart `AnimatedVisibility` 120 мс (с reduced → snap); это согласовано с `Motion.fast`.
- **F4. `HomeSections.kt:111-195`:** коллапсирующий заголовок — кастомный `layout` + `graphicsLayer` scale + `drawWithCache` scrim; при reduced motion возвращает `p = 0` (норм). `HomeSections.kt:475-503` — иконка обновления в `AnimatedContent` 180/130 (норм). Переключение стиля Home (branded/classic, `HomeScreen.kt:149-161`) без перехода — редкое действие, низкий приоритет.
- **F5. `SearchContent.kt:196-218, 231, 269`:** `LiquidSwap` с `Fade` + `resize = true` — хороший пример; `FilterChip` в non-branded стиле — Material.
- **F6. `LibraryScreen.kt:95-313`:** большой `when(filter)` без локального перехода, полагается на внешний `LiquidSwap` страницы в `MusicApp.kt:262-263` — приемлемо, но при смене внутреннего фильтра (не маршрута) возможна мгновенная подмена секций. `LibraryScreen.kt:394-395` — `animateContentSize(tween(245))` в диалоге добавления треков (норм). `LibraryScreen.kt:307-312` — `LiquidSwap(routeSmartId ?: smartId, motion = Page)` (норм).
- **F7. `PlayerScreen.kt`:** вкладки `LiquidSwap` с `Lyrics`/`Slide`, `rememberLiquidBackTransition(tab, 0, …)` (предиктивный back, `207-217`), баннер `AnimatedVisibility`, подсветка очереди 260 мс, строки очереди `liquidItemMotion()`, раскрытие wave trace 200/160, ошибка `LiquidReveal` — выглядят согласованно; предиктивный back и `AppTabSwipe` (`AppTabSwipe.kt:28-100` + `LiquidMotion.kt:186-224`) реализованы аккуратно (guard на `currentState == targetState == origin`, reduced motion отключает превью). *Рекомендуется всё же проверить на устройстве отмену свайпа назад:* `state.animateTo(committed, tween(170))` при отмене и `settle` — по коду корректно.
- **F8. `LiquidAppChrome.kt:123-155`:** `NestedScrollConnection` переключает `collapsed` после 24dp; `remember(scrollCollapseKey, collapseEnabled)` сбрасывает `collapsed=false` при смене вкладки/открытии микса/IME — пружина плавно возвращает бар (не скачок), но при каждом переключении вкладки бар анимированно выезжает обратно — стоит проверить, что это желаемое поведение.
- **G1. Хорошие паттерны:** `NeDotifyDialog` (`WindowDesign.kt:80-132`) и `LiquidMenu` (`LiquidMotion.kt:281-320`) ждут завершения exit-анимации перед `exitAction()`; `TrackActionSheet.kt:98-121, 233-266` использует `animateEnterExit` и reduced-snap; сегментированный контрол в `AppearanceScreen.kt:1417-1450` уже анимирует фон/цвета/тень через `animateColorAsState`/`animateDpAsState`; `AppearanceScreen.kt:1111-1122` — `LiquidReveal` подсказки акцента.

---

## 4. Приоритетный план исправлений (если будет команда «чинить»)

**P0 (заметные рваные переходы):**
1. A1 — синхронизировать тайминги открытия/закрытия плеера, мини-плеера и shared bounds (`MusicApp.kt`, `LiquidMotion.kt`).
2. A2 — анимировать появление/исчезновение мини-плеера по высоте и не менять `LocalChromeInsets` скачком (`MusicApp.kt:578-584`, `LiquidAppChrome.kt:226-266`).
3. A3 — согласовать `chromeInsets` с exit/enter-анимацией бара при IME (`LiquidAppChrome.kt:176-183, 255-266`).

**P1 (заметные «щелчки» в UI и джанк):**
4. B1–B3 — анимировать выбор в `AppearanceRadioSheet`, `ModePreviewTile`, `AccentSwatchTile` (`AppearanceScreen.kt`).
5. A4 — убрать изменение layout-высоты от `compact` или ограничить его (`MiniPlayer.kt:176-207`).
6. C3 — убрать дублирующие анимации размера в `DownloadCard` (`DownloadsScreen.kt`).
7. D1 — reduced motion/power save для `.glass()` (`Design.kt:251-252`).
8. E1 — вынести чтение прогресса морфинга из композиции, убрать жёсткие пороги (`LiquidPlayerContent.kt:582-750`).

**P2 (перф-шлифовка и консистентность):**
9. E2 — ограничить blur в лирике, читать прогресс через `graphicsLayer` (`LyricsView.kt`).
10. E3 — облегчить смену фона плеера (объединить цветовые анимации/слои, проверить остановку mesh-дрейфа) (`PlayerBackgroundRenderer.kt`).
11. C1, C2 — единый хелпер направлений и таймингов для `LiquidSwap`/reveal/плеера (`LiquidMotion.kt`, `DownloadsScreen.kt:93`, `MiniPlayer.kt:242`, `DesignTokens`).
12. B4–B6, E4, F1 — мелкие доработки.

---

## 5. Что осталось непроверенным

- Реальные fps/кадровые пропуски и поведение на устройстве (нужна запись экрана в slow-motion или Perfetto/Compose tracing; в текущей среде не выполнялось).
- Фактическая длительность показа обложки/заголовка при открытии плеера на разных устройствах и при включённом reduced motion.
- Влияние `animateContentSize` на `LazyColumn` в загрузках (нужен Layout Inspector / запись).
- Поведение Material-оверлеев (`ModalBottomSheet`, `DropdownMenu`, `FilterChip`) при системной настройке «Убрать анимации» — проверка на устройстве.
- Точный ключ `now` и семантика `playerTrackDirection` в `MiniPlayer.kt:242` (влияет на C1).

---

*Отчёт составлен по статическому чтению исходников; ссылки `файл:строки` соответствуют состоянию дерева на 2026-12-16 (после переименования подписей акцентных тем).*
