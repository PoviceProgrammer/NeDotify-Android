package ru.nedotify.app.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalSearchIndexTest {
    private fun entry(
        id: String,
        title: String,
        artist: String,
        album: String = "",
        source: String = "local",
        uri: String = "content://fixture/$id",
        bytes: Long = 0,
    ) = SearchLibraryEntry(
        SearchTrack(id, title, artist, album, source),
        localUri = uri,
        mimeType = "audio/mpeg",
        durationMs = 180_000,
        downloadedBytes = bytes,
        downloadGeneration = if (bytes > 0) "package-1" else "",
    )

    @Test fun findsExactAndFuzzyRecordingsAndProjectsAlbumsAndArtists() = runBlocking {
        val index = LocalSearchIndex()
        val lights = entry("lights", "Blinding Lights", "The Weeknd", "After Hours")
        val blood = entry("blood", "Группа крови", "Кино", "Группа крови")
        val rare = entry("rare", "Onda Andar", "madk1d")
        index.replace(listOf(lights, blood, rare))

        assertEquals("lights", index.search("The Weeknd Blidning Lights", false, true).recordings.first().track.id)
        assertEquals("blood", index.search("gruppa krovi", false, true).recordings.first().track.id)
        assertEquals("rare", index.search("medkid", false, true).recordings.first().track.id)
        assertEquals("Кино", index.search("rbyj", false, true).artists.first().track.artist)
        assertEquals("After Hours", index.search("After Hours", false, true).albums.first().track.album)
        assertTrue(index.search("medkid", true, true).recordings.isEmpty())
    }

    @Test fun acceptsImportedVkOnlineAndKeepsOnlyActualLocalCandidatesOffline() = runBlocking {
        val index = LocalSearchIndex()
        val vk = entry("vk:1", "Blue Hour", "Aurora", source = "vk", uri = "")
        val downloaded = entry("yandex:1", "Blue Hour", "Aurora", source = "yandex", uri = "", bytes = 4096)
        val remoteYandex = entry("yandex:2", "Blue Hour", "Aurora", source = "yandex", uri = "")
        index.replace(listOf(vk, downloaded, remoteYandex))

        assertEquals(setOf("vk:1", "yandex:1"), index.search("Blue Hour", false, false).recordings.map { it.track.id }.toSet())
        assertEquals(listOf("yandex:1"), index.search("Blue Hour", false, true).recordings.map { it.track.id })
        assertTrue(index.search("Aurora", false, false).artists.all { it.localCandidate })
    }

    @Test fun snapshotUpdatesRemoveDeletedAndRenamedItemsAndInitialLoadCannotOverwrite() = runBlocking {
        val index = LocalSearchIndex()
        val old = entry("one", "Blue Hour", "Aurora")
        val stable = entry("two", "Группа крови", "Кино")
        index.replace(listOf(old, stable))
        val renamed = old.copy(track = old.track.copy(title = "Silver Dusk"))
        index.replace(listOf(renamed))
        index.replaceIfEmpty(listOf(old, stable))
        assertTrue(index.search("Blue Hour", false, true).recordings.isEmpty())
        assertTrue(index.search("Группа крови", false, true).recordings.isEmpty())
        assertEquals(listOf("one"), index.search("Silver Dusk", false, true).recordings.map { it.track.id })
    }

    @Test fun cancelledRebuildLeavesPreviousSnapshotUsable() = runBlocking {
        val index = LocalSearchIndex()
        val saved = entry("one", "Blue Hour", "Aurora")
        index.replace(listOf(saved))
        val many = (1..10_000).map { entry("track-$it", "Nocturne $it", "Studio Orchestra") }
        val update = launch(start = CoroutineStart.UNDISPATCHED) { index.replace(many) }
        update.cancelAndJoin()
        assertEquals(listOf(saved), index.search("Blue Hour", false, true).recordings)
    }

    @Test fun exactResultsAtTheEndOfLargeLibrarySurviveCandidateLimit() = runBlocking {
        val index = LocalSearchIndex()
        val alternatives = (1..800).map { entry("other-$it", "Moonlight Remix $it", "Nadia") }
        val exact = entry("target", "Moonlight", "Nadia")
        index.replace(alternatives + exact)
        val matches = index.search("Moonlight Nadia", false, true)
        assertEquals("target", matches.recordings.first().track.id)
        assertTrue(matches.recordings.size <= 200)
    }

    @Test fun warmedIndexSearchesTenThousandTracksWithBoundedLatency() = runBlocking {
        val index = LocalSearchIndex()
        val names = listOf("Andromeda", "Crescent", "Sapphire", "Lantern", "Whisper", "Avalanche", "Harbor", "Mirror", "Ember", "Cascade")
        val artists = listOf("Tahiti Strings", "Astral Band", "Blue Trio", "Nadia Reed", "Silver Arrows",
            "Quiet Voices", "Northern Assembly", "Desert Piano", "Aurora", "City Orchestra")
        val rows = (0 until 10_000).map { i ->
            entry("track-$i", "${names[i % 10]} Sonata ${i / 10}", artists[(i / 100) % 10], "Night Sessions ${i / 1000}")
        }
        index.replace(rows)

        // Warm the same code paths measured below, using different documents.
        repeat(30) { i -> index.search("${rows[i * 19].track.title} ${rows[i * 19].track.artist}", false, true) }
        val times = mutableListOf<Long>()
        repeat(100) { i ->
            val row = rows[(i * 97 + 3241) % rows.size]
            val query = when {
                i % 10 == 0 -> row.track.artist
                i % 10 == 1 -> row.track.title.replace("Sonata", "Sonta") + " " + row.track.artist
                else -> row.track.title + " " + row.track.artist
            }
            val start = System.nanoTime()
            val matches = index.search(query, false, true)
            times += (System.nanoTime() - start) / 1_000_000
            assertTrue("No recording for $query", matches.recordings.isNotEmpty())
            if (i % 10 != 0) assertEquals(query, row.track.id, matches.recordings.first().track.id)
        }
        val p95 = times.sorted()[94]
        println("LOCAL_SEARCH_INDEX 10000 rows p50=${times.sorted()[49]}ms p95=${p95}ms")
        assertTrue("Warm local candidate search p95=$p95 ms", p95 <= 150)
    }

    @Test fun availabilityCacheReusesChecksButInvalidatesChangedPackagesAndPermissions() = runBlocking {
        var clock = 0L
        var calls = 0
        val cache = LocalAvailabilityCache(now = { clock })
        val first = entry("downloaded", "Blue Hour", "Aurora", uri = "", bytes = 4096)
        suspend fun check(row: SearchLibraryEntry) = cache.check(row) {
            calls++
            LocalAvailability.DOWNLOAD
        }
        assertEquals(LocalAvailability.DOWNLOAD, check(first))
        assertEquals(LocalAvailability.DOWNLOAD, check(first))
        assertEquals(1, calls)
        assertEquals(LocalAvailability.DOWNLOAD, check(first.copy(downloadGeneration = "replacement")))
        assertEquals(2, calls)
        cache.invalidate("downloaded")
        check(first)
        assertEquals(3, calls)
        clock = 30_001
        check(first)
        assertEquals(4, calls)
        assertEquals(LocalAvailability.UNAVAILABLE, cache.check(first.copy(localUri = "content://new")) {
            LocalAvailability.UNAVAILABLE
        })
    }

    @Test fun availabilityCacheSeparatesBasicAndStrictSearchModesAndSupportsForceRecheck() = runBlocking {
        var clock = 0L
        val cache = LocalAvailabilityCache(now = { clock })
        val track = Track("yandex:1", "Song", "Artist", source = "yandex", localUri = "content://yandex/1")
        val row = SearchLibraryEntry(
            SearchTrack(track.id, track.title, track.artist, track.album, track.source, track.coverUrl),
            localUri = track.localUri,
            mimeType = track.mimeType,
            durationMs = track.durationMs,
            downloadedBytes = 0L,
        )
        var basicCalls = 0
        var strictCalls = 0
        assertEquals(LocalAvailability.FILE, cache.checkTrack(track) { basicCalls++; LocalAvailability.FILE })
        // Strict search must NOT reuse BASIC checkTrack result even when downloadedBytes == 0
        assertEquals(LocalAvailability.UNAVAILABLE, cache.check(row) { strictCalls++; LocalAvailability.UNAVAILABLE })
        assertEquals(1, basicCalls)
        assertEquals(1, strictCalls)

        // Cached within TTL without force
        assertEquals(LocalAvailability.FILE, cache.checkTrack(track) { basicCalls++; LocalAvailability.UNAVAILABLE })
        assertEquals(1, basicCalls)

        // force = true bypasses 30s TTL cache
        assertEquals(LocalAvailability.UNAVAILABLE, cache.checkTrack(track, force = true) { basicCalls++; LocalAvailability.UNAVAILABLE })
        assertEquals(2, basicCalls)
    }
}
