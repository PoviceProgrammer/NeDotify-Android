package ru.nedotify.app.data

import org.junit.Assert.*
import org.junit.Test

class HomeTasteTest {
    private val now = 100 * 86_400_000L

    @Test fun deeperInterestsGetRadioRequestsAcrossEditions() {
        val seeds = (1..10).map { RiffTasteSeed("$it", "Song", "Artist $it", "youtube", "$it", 1.0, false) }
        val first = homeAnchors(seeds, emptyList(), 0)
        val second = homeAnchors(seeds, emptyList(), 1)
        assertEquals(first.take(2), second.take(2))
        assertEquals(seeds.toSet(), (first + second).toSet())
        assertEquals(second, homeAnchors(seeds, emptyList(), 1))
    }

    @Test fun `recent interest gets a seed alongside steady interests with predictable ordering`() {
        val established = (1..5).map { index ->
            row("rap-$index", "Rap").copy(meaningfulPlays = 5, listeningDays = 4)
        }
        val saved = row("jazz", "Jazz").copy(playlistSaved = true, playlistLinked = true)
        val recent = (1..2).map { index ->
            row("electronic-$index", "Electronic").copy(
                meaningfulPlays = 1, listeningDays = 1, recentMeaningfulPlays = 1, lastMeaningfulPlay = now - index,
            )
        }
        val rows = established + saved + recent
        val profile = homeTaste(rows, now)
        assertEquals(listOf("Rap", "Electronic", "Jazz"), profile.seeds.take(3).map { it.artist })
        assertEquals(profile, homeTaste(rows.reversed(), now))
        assertTrue(profile.seeds.drop(3).any { it.artist == "Rap" })
    }

    @Test fun `import supplies an initial hint until measured activity appears`() {
        val imports = (1..100).map { index -> row("import-$index", "Import $index").copy(playlistLinked = true) }
        val accidental = row("seconds", "Preview").copy(listenedMs = 3_000, playCount = 1, recentEarlySkips = 1)
        assertTrue(homeTaste(listOf(accidental), now).seeds.isEmpty())
        val imported = homeTaste(imports + accidental, now)
        assertTrue(imported.seeds.isNotEmpty())
        assertTrue(imported.seeds.all { it.weight < 1.0 })
        val played = row("played", "Chosen").copy(meaningfulPlays = 1, listeningDays = 1)
        assertEquals(listOf("Chosen"), homeTaste(imports + played, now).topArtists)
    }

    @Test fun `different listening days and deliberate replays outweigh automatic loops`() {
        val loop = row("loop", "Loop").copy(meaningfulPlays = 25, listeningDays = 1)
        val replay = row("replay", "Replay").copy(meaningfulPlays = 2, listeningDays = 1, manualReplays = 1)
        val days = row("days", "Days").copy(meaningfulPlays = 3, listeningDays = 3)
        assertEquals(listOf("Days", "Replay", "Loop"), homeTaste(listOf(loop, replay, days), now).topArtists)
    }

    @Test fun `repeated skips reduce a seed more than a single early skip`() {
        val saved = row("saved", "Artist", favorite = true)
        val weight = homeTaste(listOf(saved), now).seeds.single().weight
        val oneSkip = homeTaste(listOf(saved.copy(recentEarlySkips = 1)), now).seeds.single().weight
        val manySkips = homeTaste(listOf(saved.copy(recentEarlySkips = 3)), now).seeds.single().weight
        assertTrue(oneSkip > weight * 0.9)
        assertTrue(manySkips < oneSkip)
    }

    private fun row(id: String, artist: String, favorite: Boolean = false) =
        DiscoveryCandidate(Track("soundcloud:$id", id, artist, source = "soundcloud", sourceId = id, favorite = favorite))
}
