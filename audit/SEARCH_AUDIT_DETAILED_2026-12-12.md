# Полный глубокий аудит системы поиска Soneth / NeDotify (Android)

Дата: 2026-12-12
Область: только Android `F:\NeDotify\NeDotify_Android` (Kotlin / Compose / Media3, min API 31).
Windows и Linux не проверялись.
Метод: 4 параллельных независимых субагента (бэкенд/провайдеры, релевантность/fuzzy, UI/UX, производительность/стабильность) + личная перепроверка главных выводов по коду (grep/read).
Код в ходе аудита не изменялся (поисковые файлы в git status чисты).

Префикс путей ниже: `app/src/main/java/ru/nedotify/app/`.

## 0. Резюме

Критических ошибок уровня P0 (краши, потеря данных, зависание навсегда) не найдено.
Система поиска зрелая: настоящий локальный fuzzy (OSA-Damerau), транслит в обе стороны,
ремонт раскладки, инкрементальная выдача по мере ответа провайдеров, образцовая отмена
устаревших запросов, частичные результаты не теряются при падении провайдера.

Главные проблемы:

1. Нет общего дедлайна поиска: ожидание слота провайдера вне таймаута, секции одного
   провайдера (YouTube, 1 permit) идут последовательно — худший случай ~48 с спинера.
2. До ~22 сетевых вызовов страниц на один запрос без общего бюджета.
3. Локальный поиск сканирует всю библиотеку минимум 4 раза на каждый запрос.
4. В ранжирере нет демотирования ремиксов/каверов/sped up/slowed.
5. UX: результаты сбрасываются в skeleton на каждый символ ввода; partial-результаты не кэшируются.
6. Латинская опечатка medkid -> madk1d не проходит alias-путь (только кириллические alias).
7. Подключённый Яндекс не участвует в главном поиске; VK текстового поиска не имеет.
8. Поиск по фрагменту песни в обычном режиме ограничен кэшем <=100 документов устройства.

Оценка общего качества поиска: 6/10 (детали в разделе 10).

## 1. Архитектура поиска (как есть)

```
SearchField (ui/SearchContent.kt:277)
  -> SearchViewModel.setQuery (ui/state/SearchViewModel.kt:31)
  -> SearchRequestController (ui/state/SearchRequestController.kt)
       debounce 350 мс (:21,176-177), key Request(query, offline, originalOnly, lyricsOnly) (:159)
       generation-токен + cancel Job (:148-155), кэш LRU 6 / TTL 120 с (:168)
       [ПРОБЛЕМА P2-5: новая Session публикует пустой busy-state ДО debounce — :175]
  -> LibraryRepository.searchEverywhere (data/LibraryRepository.kt:212-448)
       channelFlow на Dispatchers.IO (:219,448)
       - local: dao.searchPage по 500 (Models.kt:419) + smartLocalSearch (:543-573)
         [ПРОБЛЕМА P1-3: второй полный проход + playableSearchTracks() x2 без LIMIT]
       - remoteRound (:362-396): секции tracks/artists/albums/playlists (:231)
           YouTube searchMusicPage + SoundCloud searchMusicPage (:230)
           extras только треки: Deezer, Spotify|iTunes, Hitmos, LMusic (:385-393)
           [ПРОБЛЕМА P2-1: Yandex отсутствует]
           [ПРОБЛЕМА P1-1: load() = budget.request { withTimeout {...} } — ожидание permit вне таймаута, LibraryRepository.kt:239-240; SearchProviderBudget.kt:33-34 YT=1]
           [ПРОБЛЕМА P1-2: при !strong ещё до 2 раундов альтернатив (:423-444)]
       - пробы аудио <=2 на источник до тапа (:264-291) [P2-7]
       - lyrics: кэш устройства + lrc.red/Unison при >=4 слов и !strong (:403-422) [P2-4]
  -> SearchBatch.Results/Continuation/Unavailable (data/MusicSearch.kt:63-71)
  -> controller.collect -> publishRows: rank() на Dispatchers.Default каждый батч (:251-259)
       [дубль ranker: repo + controller, evaluate считается дважды — P3]
  -> SmartSearchRanker / SmartSearchText / SearchEditDistance
  -> UI ui/SearchContent.kt:193-218: Лучший результат + секции (превью 2/3/3/3)
```

Жизненный цикл: экран поиска активен пока выбрана вкладка SEARCH (`ui/MusicApp.kt:71-75`);
`DisposableEffect -> onActive(false)` при уходе с вкладки отменяет запрос
(`SearchRequestController.kt:96-103`). Подписки контроллера в init живут всё время жизни VM
(`:58-93`) — включая коллект изменений библиотеки без debounce [P3].

## 2. Карта поисковых провайдеров

### 2.1 Главный глобальный поиск

| Провайдер | Файлы | Endpoint / параметры | Параллельность | Таймауты | Ошибки |
|---|---|---|---|---|---|
| YouTube Music (InnerTube) | data/Sources.kt:802-830, data/YouTubeCatalog.kt:29-64 | POST music.youtube.com/youtubei/v1/search, JSON context+query+params по типам; continuation ctoken | 4 секции async, но 1 permit на провайдер -> фактически последовательно | HTTP 12/20/30 с; вызов 12 с initial / 5 с повтор / 8 с пагинация | Нет tabs -> SourceFailure; в главном поиске — Unavailable, остальные живы |
| SoundCloud | data/Sources.kt:434-517,612-622 | GET api-v2.soundcloud.com/search/tracks\|users\|albums\|sets, limit=30, linked_partitioning, client_id скрейпится с веба, кэш 24 ч | 2 permit | 12/20/30 с | 401/403 -> инвалидация client_id + 1 повтор; альбомы 404/405 -> fallback search/sets |
| Deezer | data/ExtraTrackSources.kt:44-65 | GET api.deezer.com/search/track?q&limit=20, без ключа, только треки | бюджет 1 | 12/20/30 с; вызов 12 с | error.code=4/Quota -> SourceFailure(429); нет массива data -> throw |
| Spotify (подключён) | data/ExtraTrackSources.kt:16-21; data/CatalogProviders.kt:100-109 | GET api.spotify.com/v1/search?q(trim200)&type=track&limit=10, Bearer PKCE, refresh single-flight, повтор после 401 один раз | бюджет 1 | 12 с вызов | битый ответ -> молча пусто (P3) |
| iTunes (fallback без Spotify) | data/ExtraTrackSources.kt:131-138 | GET itunes.apple.com/search?term&limit=20&entity=song; маскируется под spotify, id itunes_<id> | ключ бюджета spotify | 12 с | нет results -> throw |
| Hitmos | data/ExtraTrackSources.kt:140-164 | GET rus.hitmos.fm/search?q (HTML/Jsoup), query<3 -> пусто, 12 шт, externalOnly | бюджет 1 | 12 с | строки молча пропускаются |
| LMusic | data/ExtraTrackSources.kt:151-155 | GET lmusic.kz/search?q (HTML .c-card-mp3), 12 шт | бюджет 1 | 12 с | то же |
| Локальная Room | data/LibraryRepository.kt:398-402,450-487; data/Models.kt:419-422 | dao.searchPage(500) + фильтр в памяти | async параллельно сети | 12 с в load() | — |
| Lyrics-подпоиск | data/LibraryRepository.kt:299-331,403-422; data/OnlineLyricsSearch.kt; data/LyricsCascade.kt | кэш лирики устройства + lrc.red/search.json?in=lyrics, Unison lyrics/search limit=4 | параллельные launch | 4/5/9/22 с по веткам | молча пусто, если не lyricsOnly |

Важно: Deezer/Spotify/iTunes/Hitmos/LMusic в главном поиске дают только треки;
секции артисты/альбомы/плейлисты обслуживают только YouTube + SoundCloud + local.

### 2.2 Каталоговый поиск подключённых аккаунтов (НЕ главный поиск)

- Spotify: data/CatalogProviders.kt:105-109, вызов из ConnectionsViewModel.kt:507.
- Яндекс Музыка: data/CatalogProviders.kt:231-236 (GET api.music.yandex.net/search?nocorrect=false, OAuth).
  В главном поиске отсутствует — см. P2-1. Playable напрямую (CatalogProviders.kt:180-184),
  есть guest-режим без токена для download-info (ProviderConnections.kt:420-432).
- VK Музыка: data/VkPlaylistClient.kt:146-180 — текстового поиска НЕТ, только
  loadCollection/playlistPreview по публичной ссылке vk.com.
- Каталоговый artist/album поиск (data/MusicCatalogRepository.kt:31-50) — только local+YouTube+SoundCloud.

### 2.3 Discovery/служебные (не пользовательский поиск)

Last.fm только track.getsimilar (data/RiffDiscovery.kt:200-234); MusicBrainz/ListenBrainz
(data/WaveCatalog.kt:25-78, пауза 1.1 с/хост + Retry-After); Deezer related/radio/chart
(data/HomeCandidates.kt:72-105); iTunes chart RSS; Lyrics: LRCLIB, NetEase, QQ, Genius
параллельно под дедлайном 8 с (data/LyricsCascade.kt:126-165). Bandcamp/Musixmatch не найдены.

### 2.4 Транспорт (общие факты)

Один metadata-клиент OkHttp на всех: connect 12 с / read 20 с / call 30 с (data/Sources.kt:38-40);
медиа-клиент отдельный (data/MediaHttp.kt:44-57). Тела ограничены 2-4 МБ, глубина JSON <=40/32.
Encoding везде через OkHttp addQueryParameter или JSONObject — спецсимволы и кириллица корректны.

## 3. Алгоритмы релевантности (карта)

### 3.1 Нормализация и варианты запроса — data/SmartSearchText.kt

- profile(value) (:77-93): normalized, compact (без пробелов), styled, phonetic (фильтр >=3 букв), words, consonants (в ранжировании не используется — мёртвый сигнал).
- compatible (:151-152): NFKC + lowercase Locale.ROOT + trim, обрезка 360 символов.
- normalizedCompatible (:154-161): NFD -> срез латинских combining marks -> NFC -> ё->е -> не-буквы/не-цифры в один пробел.
- styledText + карты (:48-54,163-176): leet 0->o 1->i 3->e 4->a 5->s 6->b 7->t 8->b 9->g @->a $->s !->i +->t; слово <2 букв не трогается.
- phoneticLatin (:216-229): ph->f, kh->h, ck->k, igh->ay, oy->oi, qu->kv, c->s/k, w->v, x->ks, снятие немого e, схлопывание повторов; второй вариант ai|ay|ei|ey->ay (:34,88).
- Транслит RU->EN (:37-42,178-188): ж->zh х->kh ц->ts ч->ch ш->sh щ->shch ю->yu я->ya, ъ/ь->"", ы->y; альт: й->i х->h ы->i.
- Транслит EN->RU (:43,190-214): shch/sch->щ zh->ж kh->х ts->ц ch->ч sh->ш yo->ё yu->ю ya->я ye->е ph->ф.
- variants(query) (:95-149), кэш 96, макс 6 вариантов, мин. длина normalized 3:
  - Official alias только кириллицей (:57-62,114-127): медкид/мадкид -> madk1d (0.98), плейбой карти -> Playboi Carti, скриптонит -> Scriptonite, зе викенд -> The Weeknd. -> корень P2-3.
  - repairLayout (:231-252): только чисто-скриптовые слова >=3 букв, маппинг по физическим клавишам, gain >=2 (conf 0.96 при gain>=4, иначе 0.85); правдоподобие: доля гласных 0.24-0.7 (+3), кластер согласных >=4 (-2), старт с ъьы (-3), без гласных -4 (:254-264).
  - Транслит: RU основной 0.86 + альт 0.79 (:131-139), EN->RU 0.83 (:140-142). Stylization 0.9, normalized 0.88.

### 3.2 Fuzzy — data/SearchEditDistance.kt:6-33

boundedDamerauDistance — optimal string alignment (транспозиции соседних), банд |i-j|<=limit.
Jaro-Winkler и триграммного поиска в кодовой базе нет.

### 3.3 Скоринг — data/SmartSearchRanker.kt

Пороги: RELEVANT=670, STRONG=900, CORRECTION=825 (:380-382). score() = max(metadata, 860+lyricsConfidence*60/100).

| Сигнал | Балл | Строки |
|---|---|---|
| Exact normalized title == запрос | 1000 | :95 |
| Exact label artist+title (оба порядка) | 990, для очищенного remaster-базиса 986 | :103-121 |
| Exact отдельный кредит исполнителя (split , & ; feat/ft x, до 5) | 968 | :97-99,132 |
| Exact альбом | 964 | :135-136 |
| Compact равенство | 960 | :198 |
| Styled равенство | 938 | :199 |
| Вариант запроса (normalized/compact) | 890+conf*55 (890-945) | :200-205 |
| Phonetic-contains | 920 cross-script / 875 один скрипт | :206-209 |
| Fuzzy compact OSA | 905-edits*27-...; len<=5 ->1 правка, <=11 ->2, иначе 3; edits*3<=len | :228-239 |
| Fuzzy phonetic | тот же -17 | :220-223 |
| Prefix по границе слова | 868 | :211 |
| Prefix без границы | 833 | :212 |
| Фраза по границам слов | 835 | :213 |
| Подстрока | 798 | :214 |
| Multiword-fallback | 760+48*overlap/words -14 при fuzzy-слове | :141-167 |

Штрафы: artist-лейбл -24 (:133), album-лейбл -45 (:137).
Очистка титула: cleanedBaseTitle (:395-402) срезает remastered+год, official audio/video, lyrics, visualizer, NCS, hd/hq/4k (:386-388).
Других version-суффиксов ранжирер не знает -> P1-4.
Пустой normalized (пунктуация) -> compatibleText-путь (:79-91): exact 1000, вхождение 840/760. Поэтому !!! и P!nk работают.

### 3.4 Финальная сортировка и дедупликация — SmartSearchRanker.kt:45-73,285-377

Ключи: не-externalOnly -> score↓ -> verified exact artist↓ (только при 1000, :49-50) -> reliability↓
(local=5, playable=4, catalog=2, unverified=1, externalOnly=0; :367-377) -> popularity↓
(заполняет только SoundCloud playback_count, Sources.kt:509;_track.importedPlayCount — импорт с десктопа)
-> sourceOrder (local 0, soundcloud 1, прочее 2) -> треки раньше секций -> короче титул при score 815-900.
Популярность НЕ может перебить exact — тест SmartSearchRankerTest.kt:10-16.
Дедуп: сначала (section, source:sourceId), затем normalized(title,artist) + sameRecording (:337-352):
длительности ±2000 мс, альбом равен/пуст, локальные не склеиваются; - Topic и префикс Artist - Title срезаются (:404-420).

Подсказка исправления: suggestedQuery при >=825, вторая в пределах 30 баллов подавляет подсказку (:26-43).
Второй раунд провайдеров только при !hasStrongMatch (LibraryRepository.kt:410-444), альтернативы take(2) (:431-434) -> P3.

### 3.5 Поиск по тексту песни — data/LyricsSearch.kt, OnlineLyricsSearch.kt

Порог фрагмента (:85-92): normalized >=12, слов 2..24, различных >=2. Explicit «По тексту»: >=5, 1 слово >=6 букв (:100-102).
Кэш-провайдер: только открывавшиеся тексты — память <=20, диск <=100 файлов; кандидаты take(100) (LyricsClient.kt:33).
Матчинг (:74-193): точная фраза 100, транслит 95; approximate: окно query+max(2,query/2), сильный якорь >=94,
confidence >=56; токены: exact 100, latin 94, stem 86, Damerau 77/66. Топ-5.
Онлайн: lrc.red (первые 24, только валидный ISRC), Unison limit=4 и окна по 3 строки; верификация <=4 кандидатов (LibraryRepository.kt:302-314).
В обычном поиске онлайн только при >=3 пробелов (>=4 слов) и !strong (:419-422) -> P2-4.
Лирик-метаданные с version-маркерами (remix/cover/karaoke/instrumental/acoustic/slowed/nightcore/sped up/live/demo + RU) дропаются полностью (OnlineLyricsSearch.kt:114-124).

### 3.6 Версионная логика вне ранжирера

data/CatalogMatcher.kt:22-31,185-191 — только для разрешения аудио при воспроизведении/импорте:
теги remix/live/acoustic/instrumental/karaoke/cover/sped up/slowed/remaster/nightcore/vip/bootleg/reverb/8d/
bass boosted/mashup/edit/acapella/demo/extended/lofi/unplugged/rework + RU; гейты author>=0.70, name>=0.86,
несоответствие тега -> отказ. В поисковую выдачу НЕ применяется -> P1-4.

## 4. Подтверждённые проблемы P1

### P1-1. Нет общего дедлайна: ожидание permit вне таймаута, секции YouTube последовательно -> ~48 с

1. Название: Отсутствие общего дедлайна главного поиска.
2. Приоритет: P1.
3. Файл:строки: data/LibraryRepository.kt:239-240,369-395,408-447; data/SearchProviderBudget.kt:10-16,33-34.
4. Описание: load() ставит withTimeout ВНУТРИ searchProviderBudget.request{...}. Время ожидания permit не входит в 12 с.
   YouTube permit=1, задач 4 (tracks/artists/albums/playlists) -> худший случай 4x12=48 с последовательного ожидания,
   при этом busy в UI и запись кэша завершаются только в конце всех фаз (SearchRequestController.kt:219-232).
   Альтернативные раунды добавляют ещё время (бюджет 5 с на секцию, но та же сериализация).
5. Причина: порядок обёрток в load(); tasks async(UNDISPATCHED) садятся в очередь permit'ов.
6. Сценарий: медленная сеть / YouTube отвечает >12 с. Треки SoundCloud уже показаны, но skeleton внизу и «возможно, вы имели в виду» приходят через десятки секунд.
7. Влияние: время до busy=false — десятки секунд в патологических случаях; батарея/сеть; повторный запрос в это окно — работа с нуля (кэш пуст).
8. Фикс: withTimeout вокруг budget.request (как в OnlineLyricsSearch.kt:92-94) или общий дедлайн remoteRound 15-20 с с публикацией имеющегося + Unavailable.
9. Сложность: средняя.
10. Риск регрессии: средний (семантика partial results, рост параллелизма -> 429 частично закрыт cooldown SearchProviderBudget.kt:17-28).
11. Статус/доказательства: ПОДТВЕРЖДЕНО. LibraryRepository.kt:240 `else searchProviderBudget.request(provider) { withTimeout(timeout) { request() } }`;
    SearchProviderBudget.kt:33-34 YT=1. Арифметика 48 с — из констант кода, не замер на устройстве. Теста на очередь permit'ов нет
    (SearchProviderBudgetTest.kt:29-41 покрывает только освобождение при отмене).

### P1-2. До ~22 вызовов страниц на запрос, общего бюджета поиска нет

1. Название: Неограниченный веер провайдеров + альтернативные раунды + lyric-верификация + пробы.
2. Приоритет: P1.
3. Файл:строки: data/LibraryRepository.kt:230-231,362-396,399-444,299-331,522-541.
4. Описание: initial 8 primary (4 секции x YT/SC) + до 4 extras = 12; при !strong ещё до 2 раундов (8+2 вызовов) = до 22 page-вызовов.
   Плюс lyric-ветка до 4 кандидатов x (YT+SC) и пробы стримов. Всё на каждый запрос, прошедший debounce.
5. Причина: веер ради полноты; предохранитель только hasStrongMatch/hasExactMatch (:411,415,419,423).
6. Сценарий: нечёткий запрос/опечатка -> сильного совпадения нет -> приложение само делает ещё 1-2 полных раунда по вариантам; пользователь в это время правит запрос.
7. Влияние: сеть/CPU кратно на «плохих» запросах; конкуренция за пермиты/OkHttp с воспроизведением и загрузками; риск 429 -> cooldown 30 с.
8. Фикс: общий лимит вызовов/времени на поиск; альтернативы только если initial пуст; короткий отдельный бюджет альтернатив.
9. Сложность: средняя.
10. Риск регрессии: средний (снижение recall на опечатках).
11. Статус/доказательства: ПОДТВЕРЖДЕНО подсчётом по веткам кода (:369-393, :435-443). Точных HTTP-замеров не было.

### P1-3. Локальный поиск: минимум 4 полных прохода по библиотеке на запрос

1. Название: Многократные полные сканы Room без SQL/FTS.
2. Приоритет: P1.
3. Файл:строки: data/LibraryRepository.kt:450-487,543-573,474-475,575-591; data/MusicCatalogRepository.kt:162-171; data/Models.kt:419-422.
4. Описание: (1) exact-скан страницами по 500 (при редких совпадениях — вся таблица); (2) smartLocalSearch — БЕЗУСЛОВНЫЙ второй полный проход без раннего выхода (:567);
   (3) musicCatalog.search(local,ARTIST) и (ALBUM) — каждый грузит dao.playableSearchTracks() БЕЗ LIMIT, вся таблица в память, Дважды (:166,168);
   (4) playlists()/playlistCovers()/smartPlaylists().first() (:455-460); плюс readableLocalAsset открывает файл на каждый совпавший трек (:575-591).
   Кэш профилей нормализации всего 768 записей (SmartSearchRanker.kt:390) — при большой библиотеке трэшинг.
5. Причина: клиентский фильтр поверх постраничных выборок; нет одного прохода и нет SQL-фильтра/FTS.
6. Сценарий: библиотека в тысячи треков; ввод с паузами >350 мс; каждое изменение библиотеки (включая историю прослушивания) будит localRefresh (SearchRequestController.kt:66-93) — повтор всех сканов.
7. Влияние: CPU на IO (общий диспетчер с загрузками/пробами), RAM-пики двойной материализации списка; растёт с размером библиотеки. ANR нет (всё на IO/Default).
8. Фикс: один проход (одна выборка, exact+smart+artist/album в одном цикле); LIMIT в playableSearchTracks; SQL LIKE/FTS; кэш списка с инвалидацией; проверка файла без открытия.
9. Сложность: средняя-высокая.
10. Риск регрессии: средний (кириллический LIKE не регистронезависим — комментарий LibraryRepository.kt:609; перенос smart в SQL может потерять fuzzy).
11. Статус/доказательства: ПОДТВЕРЖДЕНО по коду (строки выше). Замер на устройстве не делался — влияние оценено по коду, не цифрами профилирования.

### P1-4. Нет демотирования remix/cover/sped up/slowed/live/karaoke в ранжирере

1. Название: Версионные варианты равноправны с оригиналом.
2. Приоритет: P1 (релевантность).
3. Файл:строки: data/SmartSearchRanker.kt целиком (grep remix|sped|cover|version = 0 совпадений, перепроверено лично);
   знание есть только в data/CatalogMatcher.kt:22-31 и data/OnlineLyricsSearch.kt:114-124.
4. Описание: «Song (Sped Up)» при запросе «song» получает word-prefix 868 (:211); кавер с тем же title — exact 1000 (:95) наравне с оригиналом.
   Единственное смягчение — remaster/official с пенальти 4 балла (:103-106,386-402).
5. Причина: скоринг знает только exact/prefix/fuzzy/phonetic; version-теги живут в другом модуле (private списки CatalogMatcher).
6. Сценарий: провайдер не вернул оригинал, вернул sped-up и чужой кавер -> Лучший результат — кавер/sped-up. При равных score тай-брейки popularity/reliability/source (:64-72) могут поставить чужой кавер выше своего оригинала даже при его наличии.
7. Влияние: неверный первый результат и очередь воспроизведения; дедуп версии не склеивает по дизайну (тест SmartSearchRankerTest.kt:53-61 фиксирует remix отдельным хитом).
8. Фикс: в evaluate добавлять version-penalty -80..-150, если титул кандидата содержит remix/cover/sped up/slowed/nightcore/karaoke/live/acoustic/instrumental/reverb, а запрос — нет; пенальти отключается при теге в запросе; списки переиспользовать из CatalogMatcher (сейчас private).
9. Сложность: средняя.
10. Риск регрессии: средний (треки, где (Live) — часть официального названия; RU/EN синонимы ускоренная/замедленная). Нужны regression-тесты на frozen catalog.
11. Статус/доказательства: ПОДТВЕРЖДЕНО (grep 0 совпадений по SmartSearchRanker.kt).

## 5. Подтверждённые проблемы P2

### P2-1. Подключённый Яндекс не участвует в главном поиске

1. Название: Yandex-поиск существует, но не подключён к searchEverywhere.
2. Приоритет: P2.
3. Файл:строки: data/LibraryRepository.kt:230 (primary=youtube,soundcloud), :385-392 + data/ExtraTrackSources.kt:68 (extra=deezer/spotify/hitmos/lmusic);
   Yandex-поиск: data/CatalogProviders.kt:231-236, вызов только ConnectionsViewModel.kt:507 и discovery RiffDiscovery.kt:189.
4. Описание: primary/extras главного поиска Yandex не содержат. Логика воспроизведения Yandex в файле есть (resolve, :174), поиска — нет.
5. Причина: Yandex добавлялся как каталог/playback, не как extra-источник главного поиска.
6. Сценарий: пользователь подключил Яндекс Музыку, ищет трек, которого нет на YT/SC/Deezer -> не находит, хотя провайдер подключён.
7. Влияние: неполное покрытие каталога провайдера в главном сценарии.
8. Фикс: добавить "yandex" в extra при подключении; маппинг CatalogTrack->Track уже есть (CatalogProviders.kt:183 playable).
9. Сложность: низкая-средняя.
10. Риск регрессии: низкий (тот же RELEVANT-фильтр и бюджет).
11. Статус/доказательства: ПОДТВЕРЖДЕНО (лично: grep yandex по LibraryRepository.kt даёт только resolve-пути, не search).

### P2-2. SearchProviderBudget (429-cooldown) обходится большинством путей

1. Название: Общий бюджет пермитов/кулдауна не является единым.
2. Приоритет: P2.
3. Файл:строки: используется только data/LibraryRepository.kt:46,151,240,529 и data/OnlineLyricsSearch.kt:94.
   Обходят: data/MusicCatalogRepository.kt:43-47 (youtube/soundcloud напрямую), data/LibraryRepository.kt:622-626 (aggregateSearch),
   каталог Spotify/Yandex через ProviderConnections.get (CatalogProviders.kt:107,233), discovery (RiffDiscovery.kt:186-192), fallback координатора воспроизведения (LibraryRepository.kt:165-169).
4. Описание: кулдаун по Retry-After, выученный в главном поиске, не защищает импорт/каталог/discovery; и наоборот 429 оттуда не ставит кулдаун.
5. Причина: бюджет прокинут только в главный путь и lyrics; остальные вызовы исторически шли мимо.
6. Сценарий: параллельный импорт плейлиста + поиск -> суммарно превышены лимиты провайдера.
7. Влияние: неожиданные 429; непоследовательный троттлинг.
8. Фикс: прокинуть единый экземпляр бюджета во все поисковые вызовы.
9. Сложность: средняя.
10. Риск регрессии: низкий-средний.
11. Статус/доказательства: ПОДТВЕРЖДЕНО grep'ом всех вызовов searchProviderBudget.request.

### P2-3. medkid (латиница) -> madk1d: 818/1000 вместо ~943, подсказки может не быть

1. Название: Латинские alias-ключи отсутствуют; транслит-кандидат матчится только exact.
2. Приоритет: P2.
3. Файл:строки: data/SmartSearchText.kt:57-62 (ключи только кириллица: медкид/мадкид/мед кид/мад кид -> madk1d);
   data/SmartSearchRanker.kt:200-205 (variant-матч), :132-133 (artist -24), :40 (CORRECTION=825).
4. Описание: запрос medkid не находит official-alias (ключи кириллические). Транслит-вариант медкид создаётся (:140-142),
   но в ранжирере транслит-кандидат матчится только при exact normalized/compact равенстве (:202), а медкид != madk1d.
   Порт OSA: medkid vs madk1d edits=2 -> fuzzy 813; фонетика medkid/madkid edits=1 -> 859, минус phonetic 17 = 842; artist-кредит -24 = 818.
   Итог: >=RELEVANT 670 (хит не отбрасывается), но <CORRECTION 825 и <STRONG 900 — по artist-меткам suggestedQuery не строится;
   подсказка появится только если в пуле есть CatalogArtist (title-метка 842).
5. Причина: alias-таблица только кириллическая; TRANSLITERATION-кандидату не разрешён phonetic-contains (разрешён только KEYBOARD_LAYOUT, :201-204).
6. Сценарий: раунд 1 дословный medkid по всем провайдерам; если провайдер не исправил сам и вернул только треки — strong нет;
   раунд 2 take(2) (LibraryRepository.kt:431-434) может не включать транслит; madk1d финально на 818 и проигрывает точным дистракторам.
   Кириллический ввод «медкид» при этом даёт ~943 и работает отлично.
7. Влияние: среднее x высокое для класса «исполнитель с опечаткой латиницей».
8. Фикс: (а) латинские ключи medkid/madkid -> madk1d; (б) применять official-alias также к транслитерированным формам;
   (в) TRANSLITERATION-кандидату разрешить phonetic-contains в variant-матче.
9. Сложность: низкая.
10. Риск регрессии: низкий.
11. Статус/доказательства: ПОДТВЕРЖДЕНО (лично проверено SmartSearchText.kt:57-62) + PowerShell-порт OSA/формулы fuzzy
    (честно: порт, не приложение; band-оптимизация SearchEditDistance.kt портом не проверяется).

### P2-4. Поиск по фрагменту песни ограничен кэшем <=100; онлайн только при >=4 слов

1. Название: Обычный поиск по 2-3 словам из песни без кэша даёт «ничего».
2. Приоритет: P2.
3. Файл:строки: data/LyricsSearch.kt:85-103; data/LyricsClient.kt:16,33,90 (память <=20, диск <=100 файлов, take(100));
   data/LyricsDiskCache.kt:59-61,83; data/LibraryRepository.kt:403-406,419-422 (онлайн при ' '>=3 и !strong).
4. Описание: индексируются только тексты, которые пользователь уже открывал. Трек из библиотеки, текст которого не открывался, локально не найти.
   Онлайн-добор в обычном поиске требует >=3 пробелов; Unison limit=4, верификация <=4 кандидатов. В режиме «По тексту» онлайн работает и для коротких фрагментов.
5. Причина: бюджет провайдеров + кэш только просмотренных текстов; порог ' '>=3 в LibraryRepository.kt:420.
6. Сценарий: «несколько слов из текста» редкой песни, которую не открывали: метаданный ранжирер не сматчит, кэш пуст, онлайн не запущен.
7. Влияние: среднее; лимит кэша документов нигде не объяснён пользователю (хинт SearchContent.kt:246 generic).
8. Фикс: онлайн-лирик в обычном поиске и для 2-3 слов при !strong (порог >=1 пробела при сохранении fragment-гейта LyricsSearch.kt:85-92); опционально индексация текстов локальных треков при сканировании.
9. Сложность: низкая-средняя.
10. Риск регрессии: низкий (бюджет SearchProviderBudget ограничивает трафик).
11. Статус/доказательства: ПОДТВЕРЖДЕНО по коду.

### P2-5. Skeleton-сброс на каждый символ; partial не кэшируется; busy до конца всех фаз

1. Название: Нет stale-while-revalidate; кэш только при чистом завершении.
2. Приоритет: P2.
3. Файл:строки: ui/state/SearchRequestController.kt:171-177,219-232,266-271; ui/SearchContent.kt:230,239; ui/SearchScreen.kt:56-61.
4. Описание: request() синхронно создаёт Session и публикует SearchState(busy=true) с пустыми hits ДО delay(debounce).
   При уточнении запроса с экрана результатов список мгновенно очищается, виден skeleton, скролл анимируется наверх при каждом изменении запроса (:56-61).
   Дополнительно: (а) busy снимается и кэш пишется только после ВСЕХ фаз (пробы, альтернативы, lyrics join — LibraryRepository.kt:408-447);
   (б) любой warning одного провайдера -> кэш не пишется (266-271) -> повтор того же запроса платит полный веер; (в) подсказка исправления — только в самом конце (:445).
5. Причина: новая сессия = пустой state по умолчанию; критерий кэширования — отсутствие warning/error/unverified.
6. Сценарий: уточнение запроса посимвольно -> мерцание и потеря контекста; один провайдер unavailable, остальные отдали за секунду -> ушёл и вернулся через 10 с -> кэша нет, поиск заново.
7. Влияние: визуальный шум, jump скролла, лишняя сеть/CPU на повторных заходах.
8. Фикс: не сбрасывать hits при debounce/in-flight (предыдущие в новой сессии до первого батча), skeleton только при пустых hits, индикатор вместо skeleton; кэшировать partial с коротким TTL; busy=false после initial+local, обогащение отдельным флагом.
9. Сложность: средняя.
10. Риск регрессии: средний (тап по устаревшему треку допустим — очередь строится из hits SearchContent.kt:79-82; поведение кэширования partial зафиксировано тестами SearchRequestControllerTest.kt:171-191 как намеренное — менять осознанно).
11. Статус/доказательства: ПОДТВЕРЖДЕНО, лично перепроверено SearchRequestController.kt:173-175 (`update(current, SearchState(busy=true))`).

### P2-6. Фоновая работа при свёрнутом приложении; ротация перезапускает поиск с нуля

1. Название: Активность поиска привязана к вкладке, а не к lifecycle Activity.
2. Приоритет: P2.
3. Файл:строки: ui/MusicApp.kt:71-75; ui/state/SearchRequestController.kt:57-93,96-103,148-155; ui/SearchScreen.kt:37-43.
4. Описание: onActive привязан к selectedTab==SEARCH. В фоне (ON_STOP) запрос, пробы и ранжирование на Default продолжают работу —
   collectAsStateWithLifecycle останавливает только UI-коллект. Обратно: диспоуз при пересоздании Activity (ротация) -> onActive(false) отменяет Job ->
   onActive(true) стартует заново с нуля (кэш ещё пуст, см. P2-5).
5. Причина: DisposableEffect по вкладке вместо repeatOnLifecycle/LifecycleEventEffect.
6. Сценарий: свернул приложение на середине медленного поиска -> трафик/батарея в фоне; повернул экран -> запрос сначала.
7. Влияние: фоновая сеть/CPU; дублирование трафика при ротации.
8. Фикс: гейтить через repeatOnLifecycle(STARTED) / ON_STOP (пауза без отмены Job, resume с того же состояния); не отменять при пересоздании, пока жив VM.
9. Сложность: средняя.
10. Риск регрессии: средний (контракт DisposableEffect, на него завязаны тесты контроллера).
11. Статус/доказательства: ПОДТВЕРЖДЕНО по коду. Тестов на ON_STOP/ротацию нет.

### P2-7. Пробы аудио резолвят стрим-URL до нажатия пользователя

1. Название: Проактивный резолв до 2 треков на источник при просмотре выдачи.
2. Приоритет: P2.
3. Файл:строки: data/LibraryRepository.kt:264-291 (лимит 2/источник :273-275, бюджеты 4/5.5 с :284-286), :743-771, :817-818; data/MusicSearch.kt:75-165 (обёртка 7 с, семафор 4, батчинг 80 мс).
4. Описание: хиты с cataloguePlayable=null приложение само резолвит до любого тапа (включая fallback-поиск координатора внутри).
   Остальные — temporaryUnverified с резолвом при выборе.
5. Причина: желание сразу пометить доступные треки playable=true (MusicSearch.kt:150-151).
6. Сценарий: просмотр выдачи по нескольким запросам без воспроизведения -> каждый раз до ~8-10 резолвов, конкурирующих с реальным плеером/загрузками.
7. Влияние: сеть/CPU на просмотровом трафике. ВАЖНО: правило AGENTS.md «не фетчить URL всей очереди» НЕ нарушено —
   пробы максимум 2/источник, при старте воспроизведения prepareVerifiedPlayback резолвит только выбранный трек (PlaybackConnection.kt:201-229, trackMediaItem(it,null) :222).
8. Фикс: проба только у лучшего хита или по интенту выбора; либо оставить с общим бюджетом времени на все пробы.
9. Сложность: низкая.
10. Риск регрессии: низкий (больше треков с плашкой «проверим при воспроизведении» — механизм уже есть, :276-278).
11. Статус/доказательства: ПОДТВЕРЖДЕНО по коду.

### P2-8. Offline-флаг убивает закэшированные обложки; нет автоопределения сети

1. Название: Ручной offline обрабатывается жёстче, чем реальная сеть.
2. Приоритет: P2.
3. Файл:строки: ui/Design.kt:198-215 (:204 rememberArtworkModel offline=...LocalOffline.current); data/ImageHttp.kt:88-107,97 (https->null при offline даже из Coil-кэша);
   ui/MusicApp.kt:187 (флаг из настроек), ui/state/SearchViewModel.kt:27 (offline только из preferences.appearance).
4. Описание: включён «Офлайн-режим» -> все каталоговые обложки становятся placeholder, хотя Coil мог отдать диск/память-кэш.
   Нет автоопределения: в авиарежиме без флага поиск идёт в сеть и получает generic warning/error вместо офлайн-UX.
5. Причина: offline прокинут в resolver как запрет URL, без allowCachedNetwork; ConnectivityManager в поиске не используется (образец есть в player/PlaybackService.kt:1339-1358).
6. Сценарий: офлайн-режим включён -> поиск по локальной библиотеке работает, обложки каталога мертвы; авиарежим без флага -> непонятные предупреждения.
7. Влияние: визуальная деградация; ложные сетевые попытки.
8. Фикс: для обложек allowCachedNetwork=true + NetworkCachePolicy.DISABLED при офлайне; статус сети = флаг ИЛИ ConnectivityManager.
9. Сложность: низкая-средняя.
10. Риск регрессии: низкий.
11. Статус/доказательства: ПОДТВЕРЖДЕНО по коду; поведение Coil на устройстве не проверялось.

## 6. Подтверждённые проблемы P3 (группированно)

### 6.1 Качество выдачи и метаданные

| Проблема | Файл:строки | Описание · Фикс · Сложность/Риск |
|---|---|---|
| Дедуп теряет лучшие метаданные; при равном reliability побеждает первый пришедший (недетерминированно при параллельной публикации) | SmartSearchRanker.kt:354-377 | preferAvailable мержит только lyrics/popularity; durationMs/coverUrl/album берутся у preferred. Две записи одного источника (YouTube duration=0 vs SoundCloud с длительностью) -> карточка без длительности. Фикс: дополнять нулевые поля от дублей. Низкая/низкий |
| Гейты дедупа дают и дубли, и ложные схлопывания | SmartSearchRanker.kt:299-352,337-352,389 | (а) пустой/unknown artist не дедуплицируется между платформами (YT допускает пустого артиста YouTubeCatalog.kt:247-249, SC подставляет "SoundCloud" Sources.kt:451-453); (б) одна запись в разных альбомах (single vs album) — дубли; (в) обратные ложные схлопывания в пределах ±2 с и равном альбоме. Низкая-средняя/средний |
| Нет полей explicit/ISRC в модели и парсерах | Models.kt:10-27; CatalogProviders.kt:10-14,59-68; ExtraTrackSources.kt:123-134 | Deezer explicit_lyrics/isrc, Spotify explicit/external_ids, iTunes trackExplicitness игнорируются (ISRC достаётся только в WaveCatalog.kt:92 для discovery). UI не покажет «E», дедуп не использует ISRC. Фикс: поля + миграция Room. Средняя-высокая/средний |
| SpotifyCatalog.search молча возвращает пусто при битом ответе | CatalogProviders.kt:107-109 | Нет tracks -> emptyList без ошибки; Yandex бросает (:233), Deezer/iTunes бросают (ExtraTrackSources.kt:62-63). Пользователь видит «не найдено» вместо ошибки. Фикс: бросать SourceFailure при отсутствии tracks/items. Тривиально/низкий |
| Короткие запросы 1-2 символа: нет порога у частичных правил | SmartSearchRanker.kt:210-216 (868/835 без мин. длины), :79-91; отключены SmartSearchText.kt:89,106 | «a»/«мы»/«go» — произвольные треки со словом на границе, непредсказуемый Лучший результат; запрос уходит почти всем провайдерам. Фикс: для normalized<3 только exact-пути (1000/968/964). Низкая/низкий |
| Второй раунд take(2) — транслит может не дойти до провайдера | LibraryRepository.kt:431-434 | Порядок: suggested -> keyboard-repair -> composed -> variants. При suggestion+repair транслит-варианты в раунд 2 не попадают. Фикс: take(3..4) с гарантированным местом транслиту. Низкая/низкий |
| Тихая обрезка запроса 200 / метаданных 360 символов | SearchRequestController.kt:105-115 (take 200); SmartSearchText.kt:20,151-152 (360); LibraryRepository.kt:220-222 (формальный throw недостижим через UI) | Длинный запрос (строка из видео с таймкодами) урезается молча; хвост длинного заголовка может исчезнуть из скоринга. Фикс: индикатор/счётчик обрезки или лимит UI 360 с валидацией. Низкая/низкий |
| Плейлисты и устройство без fuzzy/транслита в точном пути | LibraryRepository.kt:455,460 (только matchesLocalSearch); MusicCatalogRepository.kt:165-171; MusicSearch.kt:177-182 | Опечатка в названии своего плейлиста не найдётся; smart-путь плейлисты не покрывает (:543-573). Фикс: ranker.score(title,owner)>=RELEVANT. Низкая/низкий |
| Legacy YouTube search() молча обрезает глубокие ответы | Sources.kt:913-940 (depth>40 или visited>50000 -> тихий стоп, take(30)) | Используется CatalogMatcher/discovery/searchPlaylistReplacement; часть треков на больших ответах может молча не попасть. Фикс: структурированный парсинг как searchMusicPage. Средняя/низкий |
| Нет персонализации: история/лайки не участвуют в поиске | SmartSearchRanker.kt:56,65-72 (только importedPlayCount — импорт с десктопа, Models.kt:24) | При равных score решает SC playback_count, а не вкуc пользователя. Паттерн консервативный и безопасный (тест: популярность не перебивает exact). Фикс осторожный: tie-break внутри равных score-бакетов из истории/лайков. Средняя/средний (риск пузыря) |

### 6.2 UI/UX

| Проблема | Файл:строки | Описание · Фикс · Сложность/Риск |
|---|---|---|
| Нет автоподсказок при вводе, история не фильтруется, нет подсветки совпадения в title/artist | SearchContent.kt:162-163,309-319,340-356 | История только при пустом запросе. Подсветка — только excerpt лирики (:309-319). Фикс: фильтр истории по префиксу на landing, подсветка по state.query. Низкая/низкий |
| Клавиатура не открывается при входе и не прячется при скролле | SearchContent.kt:288 (без FocusRequester); SearchScreen.kt:62-65 (только по действиям) | В библиотечном поиске автофокус есть (LibraryOverview.kt:279-283) — несогласованность. Фикс: FocusRequester+requestFocus, hide-on-scroll nestedScroll. Низкая/низкий |
| Тап по треку не открывает плеер (только discovery-карточки) | SearchScreen.kt:66-70 vs :103-106 onOpenPlayer | Несогласованность UX. Фикс: унифицировать. Низкая/низкий |
| Нет share; у externalOnly-строк нет меню действий | TrackRow.kt:223-255 (нет share); SearchContent.kt:93-108 (externalOnly только тап -> сайт, title maxLines=1 против 2) | Нельзя лайкнуть/добавить/скачать external. Низкая/низкий |
| «Очистить» историю на лендинге — мгновенно без подтверждения | SearchContent.kt:341 vs SettingsScreen.kt:28-33 (там диалог) | Случайный тап необратимо теряет историю (лимит 20). Фикс: LiquidAlertDialog. Тривиально/низкий |
| Touch-target FilterChip ~32dp; skeleton не live-region | SearchContent.kt:145-146,417; нормы 48dp BrandedButtons.kt:170 | Доступность TalkBack. Низкая/низкий |
| Нет voice input, фильтра по провайдеру, сортировки, бесконечного скролла | SearchContent.kt:141-147,221-225 (только «Все/По тексту», кнопка Загрузить ещё) | На странице секции чипы скрыты, хотя lyricsOnly может быть активен — переключить негде. Низкая/средний (продуктовое решение) |
| Запросы авто-поиска по debounce не попадают в историю | SearchScreen.kt:67,78,87,92,98,112 (rememberSearch только submit/play/open) | История беднеет при обычном вводе. Фикс: писать при завершении debounce-поиска. Низкая/низкий |
| EmptyState только текст без иконки; диалог плейлистов без скролла/создания | Design.kt:226-232; TrackRow.kt:262-270 (Column без verticalScroll, нет Создать новый) | Мелочи, но при многих плейлистах пункты могут не помещаться. Низкая/низкий |
| Jump/перестановки при поступлении батчей | SearchRequestController.kt:251-259 (каждый батч переранжирует весь список), ключи стабильные SearchContent.kt:271, animateItem не используется | ПОТЕНЦИАЛЬНО, без устройства не подтверждено визуально. Порядок может меняться под пальцем. conflate 50-100 мс. Средняя/средний |

### 6.3 Производительность и стабильность

| Проблема | Файл:строки | Описание · Фикс · Сложность/Риск |
|---|---|---|
| «Discoveries» сортируются на Main при каждом изменении tracks/downloads | SearchScreen.kt:42-52 (remember(tracks,offline,downloadStates): filter+sortedByDescending+distinctBy+take(4) по всей библиотеке) | Лишние рекомпозиции всего экрана + O(N log N) на Main при активной загрузке. Фикс: в VM StateFlow на Default с distinctUntilChanged, топ-4 без полной сортировки. Низкая-средняя/минимальный |
| Каждая строка трека подписывается на 4 flow; параметры LiquidSearchState/Actions новые на каждую рекомпозицию, List/Set нестабильны | TrackRow.kt:75-81,99 (fallback trackRowSources() на строку), SearchScreen.kt:71-73,119-122 (пропущен WithTrackRowSources), SearchContent.kt:41-67,83 | Skipping фактически отключён; каждая эмиссия hits рекомпозирует видимые строки. Частично компенсируется derivedStateOf (TrackRow.kt:101-112) и key (:271). Фикс: WithTrackRowSources, remember actions/лямбд, @Stable. Средняя/низкий |
| Полное переранжирование на каждый батч + двойной ranker (repo и controller — разные инстансы со своими кэшами) | SearchRequestController.kt:37,251-259; LibraryRepository.kt:225,378,442; SmartSearchRanker.kt:14,390,429-433 | evaluate() считается дважды на хит; нормализации при профилях >768 пересчитываются. Не блокирует Main (Default), но CPU множится. Фикс: coalescing, один ranker на запрос (через SearchBatch), инкрементальное ранжирование. Средняя/средний |
| Кэши провайдеров не используются UI-поиском; нет HTTP-кэша и single-flight | Sources.kt:612-622 (SC search() кэш 300с/300), :913-940 (YT search() кэш), но UI идёт через searchMusicPage (:484-517,826-830) без кэша; MusicNetwork без .cache() (:38-39) | Повтор после 120с/partial/смерти процесса платит весь веер (query восстановится из SavedStateHandle SearchRequestController.kt:28, результаты — нет). Фикс: кэш по (provider,kind,query,cursor) TTL 2-5 мин + single-flight Deferred. Средняя/средний |
| Нет приоритизации: поиск/воспроизведение/загрузки делят IO-пул, OkHttp-диспетчер (mediaHttp наследует dispatcher/pool у http), общий бюджет | MediaHttp.kt:39-40; Sources.kt:38-40; LibraryRepository.kt:44-46; Downloads.kt:169 (2 слота загрузок); SearchProviderBudget.kt:17-28 | Тяжёлый поиск способен замедлить старт трека/загрузки и наоборот; величины без устройства не измерены. Фикс: отдельные очереди с приоритетом для playback/download. Средняя-высокая/средний |
| Кэш контроллера LRU по числу записей (6), хранит мутабельные сессии; пагинация растит сессию без лимита; ключ не нормализует внутренние пробелы | SearchRequestController.kt:35-46,132-141,159,185-232; LibraryRepository.kt:345-359 | «a  b» и «a b» — разные ключи при одинаковой выдаче (репозиторий схлопывает пробелы :220). Фикс: весовой LruCache, зеркальная нормализация ключа. Низкая/минимальный |
| Подписка на изменения библиотеки живёт всё время VM, на каждое изменение — полный локальный перепоиск без debounce | SearchRequestController.kt:66-93 (коллектор в init, без гейта по активности), :77-91 (отмена предыдущего Job, без debounce); LibraryRepository.kt:593-597 | Фоновые пробуждения при воспроизведении (история пишется) + повтор сканов P1-3. Фикс: debounce 300-500 мс, подписка только пока экран активен. Низкая/минимальный |
| Cover без явного size() — декод исходного разрешения в превью 44-64dp | Design.kt:207-215; вызовы SearchContent.kt:104,133,389-395; в плеере size(px) есть (LiquidPlayerContent.kt:298) | ПОТЕНЦИАЛЬНО: если Coil-resolver не ограничит декод target-размером, bitmap в исходном разрешении (лимит 4 МБ сжатого != размер bitmap). Не измерено. Фикс: явный size от measured px. Низкая/низкий |
| Нет HTTP-кэша у Coil-клиента; detached SC scrape живёт до 12 с после отмены | ImageHttp.kt:36-41 (без .cache()); Sources.kt:270,373-394 (свой SupervisorScope) | Осознанный single-flight с кэшем результата; цена — фоновая сеть после отмены. Отменённый поиск не гасит detached-задачу. Информационно |

## 7. Потенциальные проблемы (НЕ подтверждены полностью — отделены от подтверждённых)

1. Недетерминированность равных score: компаратор (SmartSearchRanker.kt:64-72) не содержит исходной позиции провайдера; вход — асинхронные батчи. Два exact-хита при равных reliability/popularity могут менять порядок между запусками. Гипотеза по коду, не воспроизводилась.
2. hl=ru, gl=US захардкожены в YouTube-контексте (Sources.kt:806-807) независимо от языка запроса/устройства — провайдерская релевантность может смещаться для EN-запросов.
3. Phonetic-substring в matchWord (SmartSearchRanker.kt:182) может давать лишние fuzzy-матчи в multiword-fallback; риск низкий (нужны все слова и overlap>0, :162).
4. Featured-исполнители в титуле «Song (feat. X)» не разбираются ранжирером (делится только поле artist :97-99,383); снятие guest-кредита есть только в CatalogMatcher.kt:98-104.
5. Topic-префиксы учитываются только в дедупе (:384-385,407-420), не в скоринге: запрос по имени артиста к «Artist - Title» получит title-contains 835 вместо 968 — асимметрия.
6. Hitmos href: ExtraTrackSources.kt:146 Regex("/song/[0-9]{1,12}") требует относительный путь; абсолютный https://rus.hitmos.fm/song/123 весь не пройдёт. Живая разметка не проверялась; тест-фикстура относительная.
7. Hitmos/LMusic порог query.length<3 по сырому запросу без trim (« a » пройдёт в сеть) — ExtraTrackSources.kt:25. Влияние низкое.
8. SoundCloud без transcodings (fullAudio==null) не отбрасывается, получает HLS-mime, в searchMusicPage будет cataloguePlayable=null и упадёт в probe/temporaryUnverified (Sources.kt:448-510). Частота не замерялась.
9. Обрезка запроса take(200) по UTF-16 — возможна половинка суррогатного пара на границе (SearchRequestController.kt:106); эффект на OkHttp/JSON не воспроизводился.
10. iTunes/Deezer без редиректов (ExtraTrackSources.kt:52 getWithoutRedirects): региональный 3xx станет SourceFailure. Живой ответ не проверялся.
11. MusicBrainz Lucene: экранируются только \ и " (WaveCatalog.kt:29-31); спецсимволы Lucene (*?:()[]^~) могут ломать discovery-запросы.
12. Буферизация ответов целиком в память (Sources.kt:57-72): bytes+String+DOM JSONObject при параллелизме до 4 — теоретический спайк heap на битых 4 МБ ответах; для типичных страниц (десятки КБ) несущественно.
13. OkHttp per-host очередь: диспетчер общий, maxRequestsPerHost не настроен (дефолты OkHttp) — при веере поиска+пробах+загрузках на youtubei/googlevideo возможны очереди. Без устройства не измерено.
14. Необработанные исключения в init-коллекторах контроллера (SearchRequestController.kt:58-93 без try/catch вокруг тел): исключение в offline-коллекторе уйдёт в uncaught-handler viewModelScope (Supervisor не уронит соседей, но может крашнуть процесс). На практике бросать почти нечему — теоретический риск.
15. Если hits пусты, но moreSections непусты — статус null (SearchContent.kt:231-232): показываются только заголовки секций без объяснения.
16. Скачивание unverified-треков доступно до проверки аудио (TrackRow.kt:116,247): воркер может упасть с «Ошибка загрузки» (состояние отрисуется корректно, :198).
17. Дубли ключей: rowKey=track:${id} (SearchContent.kt:265); если ранкер не дедупит remote+local дубли — LazyColumn упадёт. Дедуп ранкера существует, но UI-защиты от дублей нет.
18. consonants профиля (SmartSearchText.kt:91) в ранжировании не используется — мёртвый сигнал/недоиспользованный резерв под короткие запросы.

## 8. Проверка сценариев поиска (детально)

| Сценарий | Ожидаемое поведение по коду | Реальное поведение | Доказательство |
|---|---|---|---|
| Точное название трека | Победа exact 1000 | Работает; популярность не перебивает exact | SmartSearchRanker.kt:95,64-72; SmartSearchRankerTest.kt:10-16 |
| Название с ошибкой (1-2 правки, транспозиция) | Fuzzy/phonetic спасают | Работает при minlen>=4; порт: miygai/miyagi OSA=1 -> 859 | SmartSearchRanker.kt:228-239; SmartSearchRankerTest.kt:18-26 |
| Исполнитель с ошибкой medkid -> madk1d | Хочется alias/variant ~943 | 818, подсказки по artist может не быть (P2-3) | SmartSearchText.kt:57-62; SmartSearchRanker.kt:132,40 |
| Кириллица медкид/мадкид | Official alias 0.98 | ~943, strong, второй раунд не нужен | SmartSearchText.kt:58,114-127; SmartSearchRanker.kt:200-205 |
| madkid (i вместо 1) | Styled равенство | 938, strong (styled-карты SmartSearchText.kt:49,163-176) | SmartSearchRanker.kt:199 |
| Трек + исполнитель, любой порядок | Labels artist title / title artist exact | 990 обе стороны; multiword-fallback 760+48*overlap-14 | SmartSearchRanker.kt:107-121,141-167 |
| Неполное название (портр) | Prefix | 868 word-prefix / 833 prefix работает | SmartSearchRanker.kt:211-212; MusicSearchTest.kt:38-39 |
| Несколько слов из текста песни, >=4 слов | Кэш + онлайн при !strong | Найдёт при наличии текста в кэше/онлайне | LyricsSearch.kt:74-193; LibraryRepository.kt:403-422 |
| 2-3 слова из песни в обычном поиске | — | Онлайн не запускается (нужно >=3 пробелов); только кэш <=100 | LibraryRepository.kt:419-422; LyricsClient.kt:33 |
| RU/EN, транслит (gruppa krovi и т.п.) | Транслит-пары + phonetic 920 cross-script | Работает; fuzzy по кросс-скрипту даёт 0, спасает phonetic | SmartSearchText.kt:37-47,131-142; SmartSearchRanker.kt:206-209; SmartSearchRankerTest.kt:23,108 |
| Неправильная раскладка (ьшнфпш, crhbgnjybn, ghbdtn) | Repair по клавишам при gain>=2 | Работает в обе стороны, тесты есть | SmartSearchText.kt:231-264; SmartSearchTextTest.kt:44-50; SmartSearchRankerTest.kt:28-39 |
| Очень короткий запрос 1-2 символа | — | Fuzzy/variants/phonetic отключены, но prefix 868 и phrase 835 проходят RELEVANT; полный веер провайдеров | SmartSearchRanker.kt:210-216; ExtraTrackSources.kt:25 |
| Очень длинный запрос >200 | — | Тихая обрезка контроллером; profile режет метаданные на 360 | SearchRequestController.kt:105-115; SmartSearchText.kt:20 |
| Спецсимволы (!!!, 10:13, P!nk) | Пустой normalized -> compatibleText | !!! exact работает; 10:13 альбом побеждает (тест); P!nk->pink styled | SmartSearchRanker.kt:79-91; SmartSearchRankerTest.kt:142-149; MusicSearchTest.kt:36 |
| Малоизвестный исполнитель | Локальный fuzzy вытащит из пула провайдера | Работает локально; узкое место — пул (YT/S4 30, Deezer 20, web 12) | SmartSearchRankerTest.kt:18-26; Sources.kt:491; ExtraTrackSources.kt:49,158 |
| Редкий/свежий трек vs популярный хит | Score доминирует | Свежий exact 1000 бьёт популярный partial; при равных score свежий без popularity проигрывает SC playback_count | SmartSearchRanker.kt:65-68; SmartSearchRankerTest.kt:10-16 |
| Явный запрос с remix (tin witness volt remix) | Exact у ремикса | Работает; оригинал без слов отфильтрован (тест frozen catalog) | SmartSearchRanker.kt:95; SmartSearchQualityTest.kt:33,54-55 |
| Запрос song sped up / song slowed | Normalized равен | Работает без спец-логики за счет exact/multiword | SmartSearchRanker.kt:95,141-167 |
| Обычный запрос song; оригинала нет, есть remix/sped/cover | Хочется оригинал выше | Ремикс/sped-up=868 может стать Лучшим результатом; кавер с тем же title=1000 (P1-4) | SmartSearchRanker.kt:95,211,64-72 |
| Альбомы/исполнители/плейлисты | Отдельные секции | Лучший результат общий; секции preview 2/3/3/3 ниже | MusicSearch.kt:18-23; SearchContent.kt:193-218; MusicSearchTest.kt:32-37 |
| ё vs е | Fold везде | Работает (SmartSearchText.kt:158, тест RankerTest:97-100) | — |

Вывод по намерению пользователя: система отлично понимает опечатки, транслит, раскладку, смешанные языки и неполные названия (локальное ядро сильное). Провалы понимания: (1) латинские опечатки официальных написаний с цифрами/leet (medkid), (2) «оригинал, а не версия» без тега в запросе, (3) короткие фрагменты лирики в обычном режиме, (4) 1-символьные запросы.

## 9. Нестандартные ситуации (поведение по коду)

| Ситуация | Поведение | Доказательство |
|---|---|---|
| Быстрый ввод нескольких запросов (<350 мс) | Debounce-gob отменяются до сети; уходит только последний. При паузах >350 мс каждый стартует, при следующем — cancel Job, OkHttp call.cancel() | SearchRequestController.kt:148-183; Sources.kt:44-45 |
| Очистка строки во время загрузки | cancel() (generation++, Job cancel) -> SearchState(); поздние батчи режутся токеном | SearchRequestController.kt:162-165,192 |
| Выход с экрана во время запроса | onActive(false) -> отмена pending+localRefresh, busy=false. Коллекторы init живут до смерти VM | SearchRequestController.kt:96-103; MusicApp.kt:71-75 |
| Сворачивание/повторное открытие | Работа ПРОДОЛЖАЕТСЯ в фоне (см. P2-6) | MusicApp.kt:71-75 |
| Ротация во время поиска | Диспоуз -> отмена -> новый запуск с нуля (кэш пуст, P2-5) | SearchRequestController.kt:96-103 |
| Отсутствие интернета (без флага) | Поиск идёт в сеть, провайдеры -> Unavailable -> generic warning/error (P2-8) | SearchViewModel.kt:27; LibraryRepository.kt:223 |
| Медленное/нестабильное соединение | Таймауты по фазам 12/5/3/8 с; частичные результаты сохраняются. Но ожидание permit без таймаута (P1-1) | LibraryRepository.kt:239-250,350-351 |
| Недоступность одного/нескольких провайдеров | load() ловит -> Unavailable на провайдера; warning при непустой выдаче, error при пустой | LibraryRepository.kt:247-250; SearchRequestController.kt:219-232; тесты :76-118 |
| Частичное получение результатов | Показываются инкрементально; partial НЕ кэшируется (P2-5) | publishHits LibraryRepository.kt:252-256 |
| Ответ старого запроса после нового | Тройная защита: Job-cancel + generation token + rankingVersion/session identity | SearchRequestController.kt:148-155,186-192,251-259; тест NonCancellable :120-150 |
| Многократное повторение одинакового запроса | В пределах 120 с и при чистом завершении — кэш, мгновенный emit. После partial/error или >120 с — полный веер | SearchRequestController.kt:168-169,266-271 |
| Одновременное воспроизведение + скачивание + поиск | Общие IO-пул, общий OkHttp dispatcher/pool, общий бюджет (частично) — без приоритизации (P3). Загрузки ограничены 2 слотами | MediaHttp.kt:39-40; Downloads.kt:169; SearchProviderBudget.kt |
| Большое количество результатов | Remote — лимитами провайдеров; local <=100 exact + <=100 smart; loadMore растёт без лимита по нажатиям; LazyColumn с key — ок | LibraryRepository.kt:472,568,345-359; SearchContent.kt:271 |
| Пустые/повреждённые ответы API | Парсинг внутри load()-лямбды -> catch -> Unavailable; пустое тело/превышение лимита -> SourceFailure; тела <=4 МБ стриминг-подсчетом, глубина JSON ограничена | LibraryRepository.kt:247-250; Sources.kt:57-72; SourceJson.kt:8-27; ProviderPayload.kt:18-50 |
| Пустой запрос | Сетевого вызова нет, session=null, SearchState() | SearchRequestController.kt:162-165 |
| Offline вкл/выкл во время запроса | Коллектор offline.distinctUntilChanged -> request() с новым ключом; отмена remote | SearchRequestController.kt:59-64; тест :211-228 |

## 10. Оценки по 10-балльной шкале

| Критерий | Балл | Обоснование |
|---|---|---|
| Архитектура | 7 | Чёткое разделение controller/repo/ranker/provider budget; минусы — hardcoded списки провайдеров/секций в нескольких местах, двойной ranker, бюджет применён не везде, нет единого дедлайна |
| Скорость поиска | 5 | До первых результатов быстрых провайдеров — быстро (инкрементально, ~7); до полного завершения при медленном YT — до ~48 с (P1-1), локальные сканы (P1-3) |
| Релевантность результатов | 6 | Сильные fuzzy/транслит/раскладка/exact; минусы — нет version-penalty (P1-4), латинский medkid (P2-3), шум коротких запросов |
| Стабильность | 8 | Отмена, generation-токены, partial results, CancellationException не проглатывается — образцов; минусы — фон при свёрнутом приложении, ротация с нуля |
| Оптимизация (ресурсы) | 4 | До 22 вызовов на запрос, 4+ скана локальной БД, пробы до тапа, нет кэша провайдеров в UI-пути, нет HTTP-кэша, переранжирование на батч |
| Качество поисковых алгоритмов | 7 | OSA-Damerau banded, фонетика, транслит двусторонний, стилизация, стемминг лирики, умный multiword; на frozen catalog Top1 24/24 против baseline 12 (выборка мала — 24 запроса x 31 кандидат, медиана 646 мкс). Минусы — нет Jaro/триграмм, нет version-логики в ранжирере, нет персонализации |
| UI/UX | 6 | Все состояния (landing/history/skeleton/error+retry/warning/empty/offline), сохранение query+scroll, did-you-mean с кнопкой исходного запроса; минусы — skeleton-сброс (P2-5), нет автоподсказок/подсветки/автофокуса, jump при батчах (потенциально) |
| Обработка ошибок | 7 | Partial results, изоляция провайдеров, retry, таймауты везде, лимиты тел/глубины JSON, 429-cooldown; минусы — нет общего дедлайна, Spotify молчит при битом ответе, generic offline-UX |
| Масштабируемость | 5 | Новый провайдер = правки в primary/extras/бюджете/секциях; локальный поиск O(N) несколько раз на запрос; YT permit=1 сериализует секции. Плюсы — бюджет/агрегатор/ранжирер отделены и тестируемы |
| Общее качество системы поиска | 6 | Зрелое ядро (алгоритмы+отмена+partial+тесты), слабые края (худший случай по времени, версии, локальные сканы, кэширование) |

## 11. Улучшения: польза, сложность, риск, влияние

| Улучшение | Что даёт | Польза | Сложность | Риск | Влияние на существующее |
|---|---|---|---|---|---|
| Общий дедлайн поиска (withTimeout вокруг budget / дедлайн remoteRound) | Гарантия ~15-20 с макс на поиск вместо 48 с | Высокая | Средняя | Средний (partial-семантика) | Может раньше помечать медленного провайдера Unavailable; результаты остальных не страдают |
| Version-penalty в ранжирере (remix/cover/sped/slowed/live/karaoke/nightcore), отключение при теге в запросе | Оригинал выше версий без тега в запросе | Высокая | Средняя | Средний (офиц. названия с (Live), RU-синонимы) | Меняется порядок при равных score; нужен frozen-тест |
| Латинские alias + translit-phonetic в variant-матче | medkid->madk1d 818->~920+ | Средняя | Низкая | Низкий | Только добавляет матчи |
| Yandex в главный поиск при подключении | Полное покрытие подключённых провайдеров | Средняя | Средняя | Низкий | Больше результатов/вызовов (+1 источник в бюджет extras) |
| Один проход локального поиска + LIMIT + (опц.) FTS | -75% CPU локального поиска, меньше RAM | Высокая (на больших библиотеках) | Средняя-высокая | Средний (кириллица в SQL) | Качество smart-совпадений нужно сверять тестами |
| stale-while-revalidate UI + partial-кэш с TTL | Нет мерцания, нет повторного веера после partial | Высокая (UX+трафик) | Средняя | Средний | Тап по устаревшему треку допустим; partial-семантика меняется осознанно |
| Единый бюджет провайдеров во всех путях | Предсказуемый 429-cooldown везде | Средняя | Средняя | Низкий-средний | Импорт/каталог могут чуть замедлиться при кулдауне |
| Онлайн-лирик для 2-3 слов в обычном поиске при !strong | Фрагменты песни находятся без кэша | Средняя | Низкая-средняя | Низкий (бюджет есть) | +трафик lrc.red только в релевантных случаях |
| Гейт ON_STOP (repeatOnLifecycle) | Нет фоновой работы; ротация не перезапускает | Средняя | Средняя | Средний (контракт onActive/тесты) | При возврате UI продолжит с того же состояния |
| Кэш провайдеров + single-flight в UI-пути (searchMusicPage) | Повторный запрос не платит сеть 2-5 мин | Средняя | Средняя | Средний (протухшие результаты — TTL+инвалидация от libraryChanges уже есть) | Свежесть vs скорость — осознанный трейд-офф |
| Лимит вызовов/времени на поиск + приоритет initial+local | Предсказуемая цена запроса | Средняя | Средняя | Средний (recall на опечатках) | Альтернативы реже/позже |
| Приоритизация playback/download над поиском (очередь/диспетчеры) | Старт трека не ждёт поисковый веер | Средняя | Средняя-высокая | Средний (сложность координации) | Больше сущностей/очередей |
| Автоподсказки из истории + фильтр по вводу + подсветка совпадения | Быстрый повторный поиск, сканируемость | Средняя (UX) | Низкая | Низкий | Только UI-слой |
| Персонализация только как tie-break в пределах score-бакета (история/лайки) | Омографы сортируются по вкусу пользователя | Средняя | Средняя | Средний (пузырь при неверном весе) | Текущий дизайн безопаснее; точный exact не перебивается по построению |
| Индикация обрезки запроса на 200 символов | Понятность при длинных запросах | Низкая | Низкая | Низкий | Только UI |

## 12. Приоритетный план исправлений

Фаза 0 — быстрые победы:
1. P1-1: withTimeout вокруг budget.request или общий дедлайн initial-раунда. Тест: висящий провайдер с permit=1 не блокирует остальные секции дольше дедлайна.
2. P2-3: латинские alias (medkid/madkid->madk1d) + phonetic для TRANSLITERATION в variant-матче. Тест на SmartSearchRanker.
3. P1-4: version-penalty в evaluate (списки из CatalogMatcher, сделать публичными); regression на frozen catalog (оригинал выше sped-up/cover при запросе без тега; явный remix-запрос по-прежнему находит ремикс первым).
4. P2-1: Yandex в extras главного поиска при подключении.
5. P2-5 (первая часть): не сбрасывать hits до первого батча новой сессии; skeleton только при пустых hits.
6. Минимум 2 символа для онлайн-веера (локальный — с 1); guard <3 символов в ранжирере.
7. SpotifyCatalog: бросать SourceFailure вместо молчаливого пустого списка.

Фаза 1 — среднесрочно:
8. P1-3: один проход локального поиска; LIMIT в playableSearchTracks; проверка файла без открытия; затем (опционально) FTS.
9. P1-2: бюджет вызовов/времени на поиск; альтернативы только при пустом initial.
10. P2-5 (вторая часть): кэшировать partial с коротким TTL; busy=false после initial+local.
11. P2-2: единый бюджет во всех путях (каталог, импорт, discovery, fallback воспроизведения).
12. P2-4: онлайн-лирик для 2-3 слов при !strong.
13. P2-6: repeatOnLifecycle(STARTED)/ON_STOP гейт; ротация без перезапуска при живом VM.
14. P2-8: allowCachedNetwork для обложек + автосеть через ConnectivityManager.

Фаза 2 — улучшения и оптимизация:
15. Кэш провайдеров + single-flight для searchMusicPage; HTTP-кэш OkHttp опционально.
16. Coalescing публикаций батчей (50-100 мс), один ranker на запрос, @Stable состояние, WithTrackRowSources в поиске.
17. Debounce libraryChanges; discoveries в VM на Default.
18. Автоподсказки из истории, подсветка совпадения, автофокус+hide-on-scroll, подтверждение очистки истории, share в меню, «Создать плейлист» в диалоге.
19. Персонализация tie-break (осторожно, только внутри равных score).
20. Поля explicit/ISRC в модель+парсеры (миграция Room) — для бейджа «E» и лучшего дедупа.

## 13. Что сделано ХОРОШО (подтверждено кодом)

- Локальный fuzzy настоящий: banded OSA-Damerau (SearchEditDistance.kt:6-33) + формулы с edits*3<=len (SmartSearchRanker.kt:174-178,228-239); транспозиции опечаток находятся локально.
- Транслит двусторонний и смешанные запросы (SmartSearchTextTest.kt:18-25); phonetic cross-script 920 (:206-209).
- Неверная раскладка с эвристикой правдоподобия, не слепым маппингом (SmartSearchText.kt:231-264); compose repair->alias/translit во втором раунде (LibraryRepository.kt:425-432).
- Лейбл-логика artist+title в обоих порядках + очистка remaster/official-хвостов (:101-129,386-402).
- Популярность не перебивает exact (и сортировка, и тест :10-16). Verified-артист выигрывает омографов только при exact 1000 (:49-50, тест AUD-028).
- Дедуп умный: не склеивает запись с ремиксом/переизданием (альбом и длительность ±2 с), провайдерские дубли сводит к playable-копии (тесты :64-94).
- Подсказка исправления с подавлением при неоднозначности + кнопка «Искать исходный запрос» (SmartSearchRanker.kt:33-43; SearchRequestController.kt:124-128; SearchContent.kt:166-177).
- Второй раунд вариантов только без strong-match — экономит провайдеров (LibraryRepository.kt:410-444).
- Лирик-поиск fail-closed: строгий CatalogMatcher для метаданных (OnlineLyricsSearch.kt:145-161), дроп version-хитов (:119-124), стемминг и Damerau-токены (LyricsSearch.kt:105-128).
- Пунктуационно-пустые запросы (!!!) не теряются: compatibleText-путь (SmartSearchRanker.kt:79-91).
- Отмена/гонки: Job-cancel + generation + rankingVersion (SearchRequestController.kt:148-192,251-259), OkHttp call.cancel(), CancellationException не проглатывается ни в контроллере, ни в load() (:241-250), ни в localRefresh (:86-87).
- Partial results: supervisorScope+изоляция (SearchAggregate.kt:24-38), инкрементальная публикация (LibraryRepository.kt:252-256,378-391), пробы изолированы с классификацией ошибок (MusicSearch.kt:127-160).
- Лимиты транспорта: тела <=4 МБ с подсчетом на лету (Sources.kt:57-72), обложки <=4 МБ (ImageHttp.kt:56-85), HTML <=1 МБ (ExtraTrackSources.kt:28,81), глубина JSON ограничена.
- Main поток не блокируется: flowOn IO (LibraryRepository.kt:448), ранжирование на Default (SearchRequestController.kt:254), allowMainThreadQueries нет, runBlocking в поисковом пути не найден.
- Compose: lifecycle-aware коллекты (SearchScreen.kt:37-43), стабильные key в Lazy (SearchContent.kt:271,343,368), derivedStateOf в строках (TrackRow.kt:101-112), stateIn WhileSubscribed(5000) (SearchViewModel.kt:27-29).
- Состояния UI покрыты все: landing с историей+«Из вашей музыки», lyric-hint, skeleton, error+retry, warning при частичных, empty в вариантах, offline-баннер (SearchContent.kt:153-375).
- Воспроизведение из поиска НЕ тянет URL всей очереди (правило AGENTS.md соблюдено): trackMediaItem(it,null), preparePlayback только Room, верифицируется только выбранный трек.
- История: DataStore на устройстве, вне экспортов, лимит 20, дедуп без регистра, санитизация, удаление в настройках с подтверждением.
- Обложки: placeholder под картинкой, прозрачная ошибка, crossfade 220 мс (0 при reduced motion, Design.kt:204-215), валидация URL только https/content/локальные (ImageHttp.kt:88-107).
- Auth-гигиена: Spotify refresh строго один раз/single-flight и повтор после 401 один раз (ProviderConnections.kt:348-386,468-478); Yandex-токен уничтожается только после ревалидации (:487-515).

## 14. Тестовое покрытие

Существующие поисковые сюиты: SearchAggregateTest (6), SearchProviderBudgetTest (2),
ExtraTrackSourcesTest, CatalogProvidersTest, MusicCatalogTest, SmartSearchRankerTest (13),
SmartSearchTextTest (6), SmartSearchQualityTest (1), MusicSearchTest (10),
SearchRequestControllerTest (14), OnlineLyricsSearchTest (4), LyricsSearchTest (7),
LyricsCascadeTest (10), LyricsDataTest (10), LyricsDiskCacheTest (7), SoundCloudClientFixTest, YouTubeMetadataTest.
UI (androidTest): LiquidUiPolishNativeTest.kt (частичные+retry :182-206, did-you-mean :208-228, лирик-подсветка :230-263, клавиатура :265-288),
BrowseControlsTest.kt:44-51 (история), LiquidNativeScreenshotTest.kt:138.

Покрыто хорошо: debounce и поздние ответы (включая NonCancellable), инкрементальная публикация быстрых источников,
исключение-выживаемость хитов, кэш на возврат, partial НЕ кэшируется (зафиксировано как намеренное),
offline-переключение, пагинация курсорами, error vs empty + retry, очистка, submit без дубля, originalOnly,
lyrics-кэш/отмена, 429-cooldown и освобождение слота при отмене, frozen catalog качество (smart Top1 24/24 vs baseline 12).

Пробелы: нет теста на общий дедлайн и очередь permit'ов (P1-1); на дедуп duration/cover мерж; на Yandex в главном поиске;
на большую локальную библиотеку (N треков) — нет бенчмарка поиска (есть только WaveBenchmarkTest); на фон/ротацию (ON_STOP);
на одновременную нагрузку поиск+загрузка+воспроизведение; UI-тестов нет на очистку истории с лендинга, кнопку очистки поля,
empty/error тексты, Показать больше/Загрузить ещё, меню скачивания из поиска, диалог плейлистов, поворот/персист скролла, офлайн-кэш обложек.
LiveProviderProbeTest — opt-in (NEDOTIFY_LIVE_PROBES=1), в обычном гейте пропускается.

## 15. Доказательства, метод и ограничения

- Запускались юнит-тесты whole suite: на диске app/build/test-results/testDebugUnitTest/ — 127 suites / 1006 тестов / 0 failures / 0 errors
  (XML от 2026-12-12). Субагенты №1 и №4 независимо сообщили BUILD SUCCESSFUL (точечно и полным прогоном verify.ps1).
  Честная оговорка: агенты работали параллельно на общем дереве, поэтому XML нельзя приписать только одному запуску — утверждается состояние диска.
  Lint был UP-TO-DATE (свежий анализ в эту сессию не выполнялся).
- Первый запуск без ASCII-окружения TEMP у агента №1 падал на Gradle worker (инфраструктура, не код); после выставления окружения — успех.
- НЕ выполнялось: живые запросы к API (нет ключей Yandex/Spotify/Last.fm; анонимные пробы YT/SC/Deezer/iTunes/Hitmos/lrc.red не делались),
  устройство/эмулятор, профилирование CPU/RAM/сети, скриншоты, Macrobenchmark (в проекте отсутствует).
  Все оценки времени (48 с и т.п.) выведены из констант кода и помечены как не-замеры. Дистанции medkid считались PowerShell-портом OSA.
- Разделение статуса: подтверждённые проблемы — раздел 4-6; потенциальные — раздел 7 (помечены); улучшения — раздел 11.
  Ни один баг не придуман без file:line доказательства.

