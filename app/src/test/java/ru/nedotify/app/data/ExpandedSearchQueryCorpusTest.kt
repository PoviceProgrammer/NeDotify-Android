package ru.nedotify.app.data

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Judged queries over a synthetic music catalog, with independently known identities. */
class ExpandedSearchQueryCorpusTest {
    private data class Song(val title: String, val artist: String, val album: String)
    private data class Query(val text: String, val winner: String, val heldOut: Boolean = false)

    private fun song(line: String): Song {
        val (title, artist, album) = line.split('|')
        return Song(title, artist, album)
    }

    private val songs = """
        Distant Harbour|Maia Stone|Lighthouse Letters
        Silver Train|North Passage|Night Maps
        Empty Streets|June Wood|Second Avenue
        Paper Moon|Ari Bennett|Ink and Water
        Amber Rain|Violet Chase|Seasonal Hours
        Small Hours|Ella Winter|Quiet Season
        Hidden Rivers|Bram Sterling|Old Country
        Painted Walls|Quinn Bell|Long Weekend
        Forgotten Signs|Marla King|New Compass
        Violet Ashes|Nevin James|After Winter
        Golden Lantern|Rose Tatum|City Lights
        Crooked Bridge|Soren Oaks|Seven Stories
        Another Morning|Indigo Smith|Lost Ground
        Broken Compass|Ellis Park|Ocean Roads
        Glass Horizon|Arden Vale|Bright Shores
        Falling Stars|June Archer|Night Stories
        Velvet Waves|Loren West|Distant Signals
        Echo Chamber|Raven Quinn|Empty City
        Running Home|Caleb Dawn|Northern Lines
        Winter Garden|Alder Cruz|Cold Hours
        Морозное утро|Мария Лес|Белая тишина
        Тёмные реки|Лунный Хор|Старый берег
        Письма вдаль|Анна Берег|Долгая дорога
        Снежный город|Янтарный Свет|Ночные окна
        Последний поезд|Олег Сад|Время дождя
        Мягкий апрель|Вера Роща|Тихие дни
        Песок и море|Ирина Поле|Тёплый круг
        Чёрные крылья|Северный Ветер|Пути птиц
        Синие звёзды|Дальний Шум|Дорога домой
        Звонкий ручей|Лев Камень|Старые ключи
        Облака рядом|Новый Берег|Высокий свет
        Цветные сны|Соня Река|Горный воздух
        Музыка неба|Вечерний Сад|Ранний полёт
        Старые тетради|Рита Май|Бумажные дни
        Над мостами|Утренний Хор|Город надежды
        Иней на стекле|Лада Рябина|Дом у реки
        Глубокое озеро|Саша Дым|Песни леса
        Тонкий лёд|Кирилл Луч|Первый снег
        Дальний причал|Василиса Свет|Чужой город
        Силуэты ветра|Алиса Туман|Время трав
        Sunset Voices|Светлый Дым|Синий след
        Ночной экспресс|Lena Parks|Winter Notes
        Cloud Geometry|Глеб Луч|Night Archive
        Время островов|Milo Finch|Тёплый свет
        Daylight Frequency|Лунная Роща|Blue Archive
        Школьный двор|Orion Sparks|Northern Station
        Ocean Memory|Край Земли|Морские ветра
        Дым от свечи|Nora Reed|Silent Field
        Canvas Roads|Даня Дождь|Пыльный город
        Каменный круг|The Grey Pines|Hidden Summer
        Signal Bloom|Нина Лёд|Far Corners
        Зелёный склон|The Alder Crew|Осенний путь
        Crystal Night|Вольный Лес|River Album
        Дневной поезд|Rowan Frost|Fading Lights
        Lake Reflections|Ранний Свет|Мягкие облака
        Дорога на юг|Echo Fields|Lone Valley
        Quiet Compass|Серая Волна|Coastal Atlas
        Берёзовый лист|Autumn Sparks|Последние дни
        Fractal Shore|Янтарная Ночь|New Moon
        Летняя гроза|Indigo Rivers|Blue Letters
    """.trimIndent().lines().map(::song)

    private val dirtyTitles = """
        Crescent Road|Willow Finch|Day Out
        Dusty Pines|Elena Silva|Forest Days
        Solstice Fire|Ivy Frost|Season Change
        Wild Honey|Robin Vale|Small Wonders
        Bitter Glass|Arlo Dawn|Empty Table
        Crimson Tide|Sienna Park|Open Water
        Neon Bloom|River Kane|Street Lamps
        Midnight Caller|Iris West|Dream Lines
        Static Hearts|Piper Watts|Night Ride
        Copper Sun|Atlas Beam|Summer End
        Pale Shadows|Faye Birch|Hidden Corners
        Ashen Valley|Jude Reed|Old Fields
        Broken Bells|Daria North|Mountain Echo
        Endless Steps|Evan Wells|Stone Road
        Sea of Ink|Hazel Moss|Wave Forms
        Frozen Letters|Noah Haze|Quiet Valley
        Marble Waves|Asha Duke|Cold Shores
        Orbit Drift|Cora Grey|Skyward
        Crimson Birds|Zora Dean|Early Flight
        Autumn Keys|Perry Lane|Woodland Hours
        Лесная тропа|Тихая Рябина|Первые листья
        Хрупкие тени|Лунный Остров|Параллельные дни
        Пыльные окна|Иван Полдень|Голубой рассвет
        Город без сна|Арина Озеро|Речные истории
        Белый мост|Миша Вьюга|Старая зима
        Мелодия песка|Лея Солнце|Степные ветры
        Крыло совы|Серый Сокол|Прозрачные ночи
        Золотая осень|Лиза Иней|Мелкие шаги
        Парус над морем|Андрей Снег|Голубые дали
        Неоновые нити|Пётр Май|Старые улицы
        Тихий вокзал|Maya Flint|River Road
        Night Tapes|Дальний Луч|Белая дорога
        Дымчатый снег|Atlas Grove|Season Lights
        Blue Orchard|Ранняя Роса|Silent Dawn
        Холодный чай|Mira Day|Golden Rain
        Signal Harbor|Тихий Берег|Lost Water
        Новая песня|Orion Field|Letters Home
        Silver Grove|Звёздный Путь|North Winds
        Камень в руке|Linden Roe|Quiet Waters
        City Windows|Тёплая Нить|Long Days
    """.trimIndent().lines().map(::song)

    private fun recording(
        id: String,
        song: Song,
        title: String = song.title,
        artist: String = song.artist,
        source: String = "youtube",
        playable: Boolean? = true,
        duration: Long = 195_000,
        popularity: Int = 0,
    ) = MusicSearchHit.Recording(
        Track("$source:$id", title, artist, song.album, duration, source, id),
        cataloguePlayable = playable, temporaryUnverified = playable == null, popularity = popularity,
    )

    private fun typo(title: String): String {
        // A single transposition in a long word. Remaining words, script and
        // punctuation are preserved.
        val index = (0 until title.lastIndex).first { position ->
            title[position].isLetter() && title[position + 1].isLetter() &&
                title[position] != title[position + 1]
        }
        return title.substring(0, index) + title[index + 1] + title[index] + title.substring(index + 2)
    }

    private fun normalFixture(index: Int, song: Song): List<MusicSearchHit> = listOf(
        recording("ordinary-$index", song),
        recording("ordinary-cover-$index", song, song.title + " (Cover)", "The Cover Ensemble",
            duration = 192_000, popularity = 100_000),
        recording("ordinary-live-$index", song, song.title + " (Live)", duration = 230_000),
        MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("youtube", "album-$index"), song.album,
            artists = listOf(AlbumArtist(song.artist)))),
    )

    @Test fun ordinaryAndDirtyCatalogQueriesMeetQualityThresholds() {
        val ordinary = songs.flatMapIndexed(::normalFixture)
        val ordinaryQueries = songs.flatMapIndexed { index, song ->
            val winner = "youtube:ordinary-$index"
            val heldOut = index >= 45
            listOf(
                song.title,
                song.artist + " " + song.title,
                song.title + " " + song.artist,
                song.title + " " + song.album + " " + song.artist,
                typo(song.title),
            ).map { Query(it, winner, heldOut) }
        }

        val dirty = mutableListOf<MusicSearchHit>()
        val dirtyQueries = dirtyTitles.flatMapIndexed { index, song ->
            val title = when (index % 4) {
                0 -> song.title + " (Official Video) [4K]"
                1 -> song.title + " (Official Music Video 4K)"
                2 -> song.artist + " - " + song.title + " [Official Audio]"
                else -> song.title + " (Lyrics Video)"
            }
            val sourceArtist = when (index % 3) {
                0 -> song.artist + " - Topic"
                1 -> song.artist + "VEVO"
                else -> song.artist
            }
            val playable = recording("dirty-$index", song, title, sourceArtist)
            dirty += playable
            dirty += recording("listing-$index", song, source = "deezer", playable = null, popularity = 99_999)
            val version = recording("extended-$index", song, song.title + " (Extended Mix)", duration = 315_000)
            dirty += version
            listOf(
                Query(song.title, playable.track.id),
                Query(song.artist + " " + song.title, playable.track.id),
                Query(song.title + " " + song.artist, playable.track.id),
                Query(title, playable.track.id),
                Query(song.title + " Extended Mix", version.track.id),
            )
        }
        val queries = ordinaryQueries + dirtyQueries
        assertEquals(300, ordinaryQueries.size)
        assertEquals(200, dirtyQueries.size)
        assertEquals(500, queries.map { it.text }.toSet().size)

        var top1 = 0
        var top3 = 0
        var heldOutTop1 = 0
        var heldOutTop3 = 0
        val failures = mutableListOf<String>()
        queries.forEachIndexed { index, query ->
            // Same catalog for every query within the group, independent of
            // the expected winner and shuffled provider order.
            val catalog = if (index < ordinaryQueries.size) ordinary else dirty
            val ranker = SmartSearchRanker(query.text)
            val relevant = catalog.shuffled(Random(index + 701)).filter(ranker::isRelevant)
            val ids = ranker.rank(relevant).map {
                when (it) {
                    is MusicSearchHit.Recording -> it.track.id
                    is MusicSearchHit.Catalog -> it.entry.key.id
                    is MusicSearchHit.Playlist -> it.id
                }
            }
            if (ids.firstOrNull() == query.winner) {
                top1++
                if (query.heldOut) heldOutTop1++
            } else failures += query.text + ": expected " + query.winner + ", got " + ids.take(3)
            if (query.winner in ids.take(3)) {
                top3++
                if (query.heldOut) heldOutTop3++
            }
            if (!query.winner.contains("extended-")) {
                val wrongEdition = ids.firstOrNull()?.let { "cover-" in it || "live-" in it || "extended-" in it }
                assertTrue(query.text + " promoted wrong version: " + ids.take(3), wrongEdition != true)
            }
        }
        val heldOut = ordinaryQueries.count { it.heldOut }
        println("EXPANDED_CORPUS strict=500 top1=$top1/500 top3=$top3/500 heldOutTop1=$heldOutTop1/$heldOut heldOutTop3=$heldOutTop3/$heldOut")
        failures.forEach { println("EXPANDED_CORPUS_FAIL $it") }
        assertTrue("top1 below 95%: $top1", top1 >= 475)
        assertTrue("top3 below 99%: $top3", top3 >= 495)
        assertTrue("held-out top1 below 95%", heldOutTop1 * 100 >= 95 * heldOut)
        assertTrue("held-out top3 below 99%", heldOutTop3 * 100 >= 99 * heldOut)
    }

    @Test fun ambiguousAndNoiseQueriesDoNotInventRecordingIdentity() {
        val homonyms = listOf(
            "Alone", "Home", "Away", "Stay", "Never", "Forever", "Tonight", "Run", "Fire", "Rain",
            "Travel", "Return", "Believe", "Silence", "Wait", "Remember", "Dream", "Dance", "Light", "Dark",
            "Огонь", "Дождь", "Лёд", "Снег", "Дом", "Ночь", "День", "Вера", "Небо", "Море",
            "Звёзды", "Ветер", "Лето", "Весна", "Осень", "Зима", "Дорога", "Город", "Лес", "Яркость",
            "River", "Road", "Sky", "Cold", "Heat", "Memory", "Память", "Свет", "Грусть", "Сон",
        )
        val noise = listOf("qzxv", "wqzp", "zzqx", "жщъф", "ьщчъ").flatMap { prefix ->
            (10..19).map { "$prefix$it" }
        }
        val fixtures = homonyms.flatMapIndexed { index, title ->
            val song = Song(title, "Eastern Group", "First Release")
            listOf(
                recording("homonym-$index-a", song),
                recording("homonym-$index-b", song, artist = "Western Group", source = "soundcloud"),
            )
        }
        assertEquals(100, (homonyms + noise).toSet().size)
        homonyms.forEachIndexed { index, query ->
            val ranker = SmartSearchRanker(query)
            val ids = ranker.rank(fixtures.filter(ranker::isRelevant))
                .filterIsInstance<MusicSearchHit.Recording>().take(3).map { it.track.id }
            assertTrue("$query homonyms disappeared: $ids",
                "youtube:homonym-$index-a" in ids && "soundcloud:homonym-$index-b" in ids)
        }
        for (query in noise) {
            val ranker = SmartSearchRanker(query)
            assertTrue("$query returned irrelevant candidates", fixtures.none(ranker::isRelevant))
        }
        println("EXPANDED_CORPUS ambiguous=50/50 noise=50/50")
    }
}
