package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class YourSoundProfileTest {
    private val now = 1_700_000_000_000L

    private fun track(id: String, artist: String, title: String, cover: String = "", favorite: Boolean = false) = Track(
        id = id,
        title = title,
        artist = artist,
        coverUrl = cover,
        durationMs = 180_000L,
        source = "youtube",
        sourceId = id,
        favorite = favorite,
    )

    @Test
    fun calculatorRanksStrictlyTop3AndExcludesSkipsAndBlocked() {
        val t1 = track("t1", "madk1d", "Track 1", "https://example.com/a1.jpg", favorite = true)
        val t2 = track("t2", "madk1d", "Track 2", "https://example.com/a2.jpg")
        val t3 = track("t3", "Pharaoh", "Track 3", "https://example.com/b1.jpg", favorite = true)
        val t4 = track("t4", "FRIENDLY THUG 52 NGG", "Track 4", "https://example.com/c1.jpg")
        val t5 = track("t5", "Fourth Artist", "Track 5", "https://example.com/d1.jpg")
        val skipped = track("t6", "Skipped Artist", "Skipped", "https://example.com/s1.jpg")
        val blocked = track("t7", "Blocked Artist", "Blocked", "https://example.com/x1.jpg", favorite = true)

        val rows = listOf(t1, t2, t3, t4, t5, skipped, blocked).map { DiscoveryCandidate(it) }
        val links = rows.mapIndexed { index, row -> row.track.id to (index + 1L) }.toMap()
        val sessions = listOf(
            ListeningSession("s1", t1.id, now - 60_000, 175_000, completed = true, selectedByUser = true),
            ListeningSession("s2", t2.id, now - 120_000, 170_000, completed = true, selectedByUser = true),
            ListeningSession("s3", t3.id, now - 180_000, 170_000, completed = true, selectedByUser = true),
            ListeningSession("s4", t4.id, now - 240_000, 170_000, completed = true, selectedByUser = false),
            ListeningSession("s5", t5.id, now - 300_000, 60_000, completed = false, selectedByUser = false),
            ListeningSession("s6", skipped.id, now - 360_000, 4_000, completed = false, selectedByUser = false, earlySkip = true),
            ListeningSession("s7", blocked.id, now - 420_000, 170_000, completed = true, selectedByUser = true),
        )
        val library = WaveLibrary(
            rows = rows,
            links = links,
            sessions = sessions,
            events = emptyList(),
            blocked = setOf(links.getValue(blocked.id)),
            known = links.values.toSet(),
            memory = WaveMemory(),
        )
        val frequencies = mapOf(HomeRecordingIdentity.artistKey("Pharaoh") to ArtistTasteFrequency.MORE)
        val profile = YourSoundCalculator.compute(library, rows, frequencies, now)

        assertEquals(3, profile.topArtists.size)
        assertEquals("madk1d", profile.topArtists[0].name)
        assertEquals("Pharaoh", profile.topArtists[1].name)
        assertEquals(ArtistTasteFrequency.MORE, profile.topArtists[1].frequency)
        assertTrue(profile.topArtists.none { it.name == "Skipped Artist" || it.name == "Blocked Artist" })
        assertTrue(profile.topArtists[0].shadePercent >= profile.topArtists[0].sharePercent)
        assertEquals(listOf("https://example.com/a1.jpg", "https://example.com/a2.jpg"), profile.topArtists[0].trackCovers)
    }

    @Test
    fun frequencyCodecRoundTripsNonDefaultEntriesOnly() {
        val raw = encodeArtistTasteFrequencies(
            mapOf(
                "madk1d" to ArtistTasteFrequency.MORE,
                "pharaoh" to ArtistTasteFrequency.MEDIUM,
                "thug" to ArtistTasteFrequency.LESS,
                "muted" to ArtistTasteFrequency.NEVER,
            ),
        )
        val decoded = decodeArtistTasteFrequencies(raw)
        assertEquals(
            mapOf(
                "madk1d" to ArtistTasteFrequency.MORE,
                "thug" to ArtistTasteFrequency.LESS,
                "muted" to ArtistTasteFrequency.NEVER,
            ),
            decoded,
        )
    }

    @Test
    fun waveRankingExcludesNeverArtistsAndFavorsMoreArtists() {
        val config = WaveRankingConfig(tieJitter = 0.0)
        val ranking = WaveRanking(config, Random(42))
        val route = WavePlaybackRoute("local", Long.MAX_VALUE, true)
        val mutedCandidate = WaveCandidate(
            recordingId = 1L,
            artistKey = "muted",
            track = track("m1", "Muted", "Song M"),
            taste = 0.95,
            affinity = 0.95,
            route = route,
            favoriteArtist = true,
        )
        val boostedCandidate = WaveCandidate(
            recordingId = 2L,
            artistKey = "boosted",
            track = track("b1", "Boosted", "Song B"),
            taste = 0.50,
            affinity = 0.50,
            route = route,
            favoriteArtist = true,
        )
        val reducedCandidate = WaveCandidate(
            recordingId = 3L,
            artistKey = "reduced",
            track = track("r1", "Reduced", "Song R"),
            taste = 0.60,
            affinity = 0.60,
            route = route,
            favoriteArtist = true,
        )
        val selection = WaveSelection(
            artistFrequencies = mapOf(
                "muted" to ArtistTasteFrequency.NEVER,
                "boosted" to ArtistTasteFrequency.MORE,
                "reduced" to ArtistTasteFrequency.LESS,
            ),
        )
        val chosen = ranking.next(listOf(mutedCandidate, reducedCandidate, boostedCandidate), selection, now, limit = 3)
        assertFalse(chosen.any { it.artistKey == "muted" })
        assertEquals("boosted", chosen.first().artistKey)

        // Emergency fallback must also strictly exclude artists marked NEVER.
        val emergencyOnlyMuted = ru.nedotify.app.player.waveEmergency(
            pool = listOf(mutedCandidate),
            selection = selection,
            failed = emptySet(),
            config = config,
            now = now,
        )
        assertEquals(null, emergencyOnlyMuted)
    }
}
