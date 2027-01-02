package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRankingTest {
    @Test fun currentRankingOnTheSameFixedCandidates() {
        for (profile in HomeRankingFixture.profiles) {
            val candidates = profile.heard.map { heard ->
                heard.oldRow.copy(
                    meaningfulPlays = heard.meaningful,
                    listeningDays = heard.days,
                    recentMeaningfulPlays = heard.recent,
                    lastMeaningfulPlay = heard.oldRow.lastPlayed,
                )
            } + profile.shortPlays.map { it.copy(recentEarlySkips = 3) }
            val taste = homeTaste(candidates, HomeRankingFixture.now)
            val pool = if (taste.seeds.isEmpty()) {
                val origin = RiffTasteSeed("chart", "", "", "", "", 1.0, false)
                profile.popular.mapIndexed { rank, offered -> HomeCandidate(offered.track, origin, rank, HomeRelation.RADIO) }
            } else {
                taste.seeds.filterNot { it.source == profile.unavailable }.flatMap { seed ->
                    profile.radio.getValue(seed.sourceId).mapIndexed { rank, offered ->
                        HomeCandidate(offered.track, seed, rank, HomeRelation.RADIO)
                    }
                }
            }
            val blocked = candidates.filter { it.meaningfulPlays > 0 }.map { it.track }
            val shown = profile.shown.map { it.track }
            val skipped = candidates.filter { it.recentEarlySkips >= 2 }.map { it.track }
            val tracks = HomeRanking.select(pool, blocked, shown, skipped)
            val metrics = profile.metrics(tracks)
            assertEquals(profile.name, tracks, HomeRanking.select(pool.reversed(), blocked, shown, skipped))
            assertEquals(profile.name, 20, metrics.length)
            assertEquals(profile.name, 0, metrics.duplicates)
            assertTrue(profile.name, metrics.artists >= 14)
            if (profile.name in setOf("two-interests", "recent-shift", "repeated-skips")) {
                assertTrue(profile.name, metrics.rap >= 5 && metrics.electronic >= 5)
                assertEquals(profile.name, 0, metrics.shown)
                assertTrue(profile.name, tracks.take(4).any { it.source == "soundcloud" })
            }
            assertFalse(profile.name, tracks.any { it.id == "youtube:old-upload" })
            assertFalse(profile.name, tracks.any(HomeRecordingIndex(skipped)::contains))
            println("new\t${profile.name}\t$metrics\t${tracks.joinToString { it.id }}")
        }
    }

    @Test fun matchesUploadsAndExactIdsWhilePreservingDifferentRecordings() {
        val original = track("original", "Harbor Light", "Port City - Topic")
        val index = HomeRecordingIndex(listOf(original))
        assertTrue(index.contains(track("yt", "Port City – Harbor Light (Official Video)", "Vault Channel", duration = 193_000)))
        assertTrue(index.contains(track("sc", "Port City - Harbor Light [Official Audio]", "Upl0ads", source = "soundcloud")))
        assertTrue(index.contains(track("sc-plain", "Port City - Harbor Light", "Upl0ads", source = "soundcloud")))
        assertTrue(index.contains(track("remastered", "Harbor Light (Remastered)", "Port City", duration = 0)))
        assertTrue(index.contains(original.copy(id = "alias", title = "New metadata", artist = "Other")))
        assertFalse(index.contains(track("remix", "Harbor Light [Pulse Remix]", "Port City")))
        assertFalse(index.contains(track("live", "Harbor Light (Live at Harbor Hall)", "Port City")))
        assertFalse(index.contains(track("homonym", "Harbor Light (Official Audio)", "Coastline")))
        assertFalse(index.contains(track("homonym-length", "Harbor Light", "Port City", duration = 250_000)))
        assertFalse(index.contains(track("related-title", "Bright Harbor Light", "Port City")))
        assertFalse(index.contains(track("inferred-unknown-length", "Port City - Harbor Light", "Channel", duration = 0)))
    }

    @Test fun comparesAFullDashedTitleAndKeepsDistinctRemixCredits() {
        val titled = track("full", "Harbor Light - Ashore", "Port City")
        val pulse = track("pulse", "Harbor Light [Pulse Remix]", "Port City")
        val index = HomeRecordingIndex(listOf(titled, pulse))
        assertTrue(index.contains(track("full-upload", "Harbor Light - Ashore (Official Video)", "Port City", source = "soundcloud")))
        assertTrue(index.contains(track("pulse-upload", "Port City - Harbor Light (Pulse Remix) [Official Audio]", "Channel")))
        assertFalse(index.contains(track("volt", "Harbor Light (Volt Remix)", "Port City")))
    }

    @Test fun smallPoolRelaxesArtistLimitBeforeReusingShownAndSkippedTracks() {
        val sameArtist = (1..5).map { track("id-$it", "Track $it", "City Echo") }
        val new = track("discover", "A New Door", "Open Space")
        val seed = RiffTasteSeed("seed", "Ground Signs", "City Echo", "youtube", "seed", 3.0, true)
        val all = (sameArtist + new).mapIndexed { rank, track -> HomeCandidate(track, seed, rank, HomeRelation.RADIO) }
        val ranked = HomeRanking.select(all, blocked = listOf(sameArtist[3]), recentlyShown = listOf(sameArtist[0]),
            repeatedlySkipped = listOf(sameArtist[1]))
        assertEquals(5, ranked.size)
        assertEquals(sameArtist[1], ranked.last())
        assertTrue(ranked.indexOf(sameArtist[4]) < ranked.indexOf(sameArtist[0]))
        assertFalse(sameArtist[3] in ranked)
    }

    @Test fun olderExposureLowersRankWithoutExcludingTheRecording() {
        val old = track("old", "Repeat Visit", "City Echo")
        val fresh = track("fresh", "A New Door", "Open Space")
        val seed = RiffTasteSeed("seed", "Ground Signs", "Recorded Noise", "youtube", "seed", 3.0, true)
        val pool = listOf(HomeCandidate(old, seed, 0, HomeRelation.RADIO), HomeCandidate(fresh, seed, 1, HomeRelation.RADIO))
        assertEquals(listOf(old, fresh), HomeRanking.select(pool, emptyList()))
        assertEquals(listOf(fresh, old), HomeRanking.select(pool, emptyList(), earlierShown = listOf(old)))
    }

    private fun track(id: String, title: String, artist: String, source: String = "youtube", duration: Long = 190_000) =
        Track("$source:$id", title, artist, durationMs = duration, source = source, sourceId = id)
}
