package ru.nedotify.app.data

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class WaveTasteTest {
    private val config = WaveRankingConfig(tieJitter = 0.0)
    private val day = 86_400_000L
    private val now = 20_000 * day + day / 2

    private fun row(
        recording: Long,
        artist: String = "Artist $recording",
        trackId: String = recording.toString(),
        favorite: Boolean = false,
        saved: Boolean = false,
        duration: Long = 100_000,
        imported: Int = 0,
    ) = recording to DiscoveryCandidate(
        Track(trackId, "Song $recording", artist, durationMs = duration, source = "local",
            favorite = favorite, addedAt = now, importedPlayCount = imported),
        playlistSaved = saved,
    )

    private fun session(
        recording: Long,
        listened: Long,
        at: Long = now,
        id: String = "$recording:$at",
        completed: Boolean = false,
        manual: Boolean = false,
        earlySkip: Boolean = false,
        trackId: String = recording.toString(),
    ) = ListeningSession(id, trackId, at, listened, completed, manual, earlySkip)

    private fun library(
        vararg rows: Pair<Long, DiscoveryCandidate>,
        sessions: List<ListeningSession> = emptyList(),
        events: List<WaveEvent> = emptyList(),
        playlists: List<PlaylistTrack> = emptyList(),
        blocked: Set<Long> = emptySet(),
    ) = WaveLibrary(rows.map { it.second }, rows.associate { it.second.track.id to it.first }, sessions,
        events, blocked, emptySet(), WaveMemory(), playlistLinks = playlists)

    private fun taste(library: WaveLibrary, chosen: List<String> = emptyList()) = waveTaste(library, chosen, now, config)

    private fun normalized(points: Double) = points / (points + config.favoritePoints)

    @Test fun comparesEachPositiveSignalAtTheSameTime() {
        val profile = taste(library(
            row(1, favorite = true), row(2), row(3, saved = true), row(4), row(5), row(6),
            sessions = listOf(session(2, 30_000, now - 60_000), session(2, 90_000, manual = true),
                session(4, 90_000), session(5, 30_000), session(6, 29_999, manual = true)),
        ))
        val scores = profile.recordings
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), scores.keys.sortedByDescending { scores[it] })
        for ((id, points) in mapOf(1L to 10.0, 2L to 8.0, 3L to 6.0, 4L to 4.0, 5L to 2.0)) {
            assertEquals(normalized(points), scores.getValue(id), 1e-12)
            assertFalse(profile.reasons[id].isNullOrBlank())
        }
        assertFalse(6L in scores)
    }

    @Test fun capsFavoriteAndPersonalSavesAcrossCopiesAndUsesCurrentState() {
        val copies = arrayOf(row(1, favorite = true), row(1, trackId = "copy", favorite = true, saved = true))
        val playlist = listOf(PlaylistTrack("first", "1", 0, true), PlaylistTrack("second", "copy", 0, true))
        val profile = taste(library(*copies, playlists = playlist))
        assertEquals(normalized(16.0), profile.recordings.getValue(1L), 1e-12)
        val oldFavorite = WaveEvent("old-like", 1, "1", null, "LIKE", now - day)
        val afterRemoval = taste(library(row(1), row(1, trackId = "copy"), events = listOf(oldFavorite),
            playlists = playlist.map { it.copy(savedByUser = false) }))
        assertTrue(afterRemoval.recordings.isEmpty())
        assertTrue(afterRemoval.favorites.isEmpty())
    }

    @Test fun onlyConfirmedEarlySkipsInsideTheHalfOpenRangeReduceTaste() {
        val rows = (1L..6L).map { row(it, favorite = true) }.toTypedArray()
        val profile = taste(library(*rows, sessions = listOf(
            session(2, 999, earlySkip = true), session(3, 1_000, earlySkip = true),
            session(4, 11_999, earlySkip = true), session(5, 12_000, earlySkip = true),
            session(6, 5_000),
        )))
        for (id in listOf(1L, 2L, 5L, 6L)) assertEquals(normalized(10.0), profile.recordings.getValue(id), 1e-12)
        for (id in listOf(3L, 4L)) assertEquals(normalized(6.0), profile.recordings.getValue(id), 1e-12)
    }

    @Test fun interruptedAndLegacyPlaysWithoutAManualNextDoNotReduceTaste() {
        val sessions = listOf(session(1, 15_000, id = "wave:interrupted"),
            session(2, 20_000, id = "legacy", manual = true))
        val snapshot = library(row(1, favorite = true), row(2, favorite = true), sessions = sessions)
        val profile = taste(snapshot)
        for (id in 1L..2L) assertEquals(normalized(10.0), profile.recordings.getValue(id), 1e-12)
    }

    @Test fun unfinishedPlayAfterTwelveSecondsOnlyWeakensTaste() {
        val sessions = listOf(session(1, 15_000), session(2, 5_000, earlySkip = true),
            session(3, 15_000, completed = true), session(4, 90_000, completed = true),
            session(5, 30_000), session(6, 15_000))
        val snapshot = library(*(1L..6L).map { row(it, favorite = true) }.toTypedArray(), sessions = sessions,
            events = listOf(WaveEvent("next", 1L, "1", sessions.first().id, "MANUAL_NEXT", now),
                WaveEvent("finish", 6L, "6", sessions.last().id, "FINISH", now)))
        val profile = taste(snapshot)
        assertEquals(normalized(8.5), profile.recordings.getValue(1L), 1e-12)
        assertEquals(normalized(6.0), profile.recordings.getValue(2L), 1e-12)
        assertEquals(normalized(10.0), profile.recordings.getValue(3L), 1e-12)
        assertEquals(normalized(14.0), profile.recordings.getValue(4L), 1e-12)
        assertEquals(normalized(12.0), profile.recordings.getValue(5L), 1e-12)
        assertEquals(normalized(10.0), profile.recordings.getValue(6L), 1e-12)
        val memory = waveMemory(sessions, snapshot.events, snapshot.links, emptyMap(), now, config)
        assertTrue(memory.allowed(1L, now))
        assertFalse(memory.allowed(2L, now))
    }

    @Test fun manualNextMustMatchTheExactPlayAndCannotOverrideCompletionOrCooldownRules() {
        val play = session(1, 15_000, now - 20_000, id = "wave:one")
        val next = WaveEvent("next", 1L, "1", play.id, "MANUAL_NEXT", now)
        val snapshot = library(row(1, favorite = true), sessions = listOf(play))
        fun score(vararg events: WaveEvent, current: ListeningSession = play) =
            taste(snapshot.copy(sessions = listOf(current), events = events.toList())).recordings.getValue(1L)
        for (invalid in listOf(next.copy(sessionId = "other"), next.copy(trackId = "other"),
            next.copy(recordingId = 2L), next.copy(occurredAt = play.startedAt - 1), next.copy(occurredAt = now + 1))) {
            assertEquals(normalized(10.0), score(invalid), 1e-12)
        }
        assertEquals(normalized(10.0), score(next, current = play.copy(completed = true)), 1e-12)
        assertEquals(normalized(10.0), score(next, current = play.copy(listenedMs = 12_000)), 1e-12)
        assertEquals(normalized(10.0), score(next, next.copy(id = "end", kind = "FINISH")), 1e-12)
        assertEquals(normalized(12.0), score(next, current = play.copy(startedAt = now, listenedMs = 30_000)), 1e-12)
        assertEquals(score(next), score(next, next), 0.0)
        val memory = waveMemory(listOf(play), listOf(next), snapshot.links, emptyMap(), now, config)
        assertTrue(memory.allowed(1L, now))
        val inbox = WaveInbox(restored = false)
        inbox.update(listOf(WaveFeedbackRow(1, "artist", next.kind, now, 15_000, next.id, play.id)), emptyMap())
        assertTrue(inbox.events.isEmpty())
    }

    @Test fun anActiveCheckpointIsNotASoftSkipAndARealSkipStillCounts() {
        val play = session(1, 15_000)
        val snapshot = library(row(1, favorite = true), sessions = listOf(play),
            events = listOf(WaveEvent("next", 1L, "1", play.id, "MANUAL_NEXT", now)))
        val active = waveTaste(snapshot, emptyList(), now, config, activeSessionId = play.id)
        assertEquals(normalized(10.0), active.recordings.getValue(1L), 1e-12)
        val hard = session(1, 5_000, id = "hard", earlySkip = true)
        val later = play.copy(listenedMs = 30_000)
        val combined = taste(snapshot.copy(sessions = listOf(hard, later)))
        assertEquals(normalized(8.0), combined.recordings.getValue(1L), 1e-12)
        assertThrows(IllegalArgumentException::class.java) { config.copy(softSkipPoints = config.skipPoints) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(softSkipPoints = 0.5) }
    }

    @Test fun usesMeasuredTimeForKnownAndUnknownDurations() {
        val profile = taste(library(
            row(1), row(2), row(3), row(4), row(5, duration = 0), row(6, duration = 0), row(7, duration = 0),
            sessions = listOf(
                session(1, 89_999), session(2, 90_000), session(3, 29_999, completed = true),
                session(4, 30_000, completed = true), session(5, 29_999, completed = true),
                session(6, 30_000), session(7, 30_000, completed = true),
            ),
        ))
        assertEquals(setOf(1L, 2L, 4L, 6L, 7L), profile.recordings.keys)
        assertEquals(profile.recordings[1L], profile.recordings[6L])
        assertEquals(profile.recordings[2L], profile.recordings[4L])
        assertEquals(profile.recordings[4L], profile.recordings[7L])
        assertTrue(profile.recordings.getValue(2L) > profile.recordings.getValue(1L))
    }

    @Test fun firstManualChoiceAndUnheardEarlierCopiesDoNotCountAsReplay() {
        val firstChoice = session(1, 30_000, manual = true)
        val earlier = session(1, 30_000, now - 60_000, trackId = "copy")
        fun profile(earlier: ListeningSession) = taste(library(
            row(1), row(1, trackId = "copy"),
            sessions = listOf(firstChoice, earlier),
        ))
        assertEquals(normalized(2.0), profile(earlier.copy(listenedMs = 29_999)).recordings.getValue(1L), 1e-12)
        assertEquals(normalized(8.0), profile(earlier).recordings.getValue(1L), 1e-12)
    }

    @Test fun oneHundredCheckpointsAndTheirWaveEventsHaveOneSessionContribution() {
        val final = session(1, 90_000, now - 100_000, completed = true)
        val updates = (1..100).map { step ->
            final.copy(listenedMs = step * 900L, completed = step == 100)
        }
        val events = listOf("LISTEN", "FINISH").map { kind ->
            WaveEvent("$kind:${final.id}", 1, "1", final.id, kind, now)
        }
        val expected = taste(library(row(1), sessions = listOf(final)))
        assertEquals(expected, taste(library(row(1), sessions = updates, events = List(100) { events }.flatten())))
        assertEquals(expected, taste(library(row(1), sessions = updates.reversed(), events = events)))
    }

    @Test fun repeatedSongsAreCappedPerDayAndDistinctDaysAndSongsBothCount() {
        val original = session(1, 30_000)
        val sameDay = original.copy(id = "same", startedAt = now - 60_000)
        val previousDay = original.copy(id = "yesterday", startedAt = now - day)
        fun profile(vararg sessions: ListeningSession) = taste(library(row(1, "A"), row(2, "A"),
            sessions = sessions.toList()))
        val single = profile(original)
        assertEquals(single, profile(original, sameDay))
        val extraDay = profile(original, previousDay)
        val otherSong = profile(original, session(2, 30_000))
        assertTrue(extraDay.recordings.getValue(1L) > single.recordings.getValue(1L))
        assertTrue(otherSong.artists.getValue("a") > single.artists.getValue("a"))
        assertTrue(extraDay.artists.getValue("a") > single.artists.getValue("a"))
    }

    @Test fun recentListeningChangesTheLeadingInterestWithoutLosingAnOldFavorite() {
        val rows = arrayOf(row(1, "Björk", favorite = true), row(2, "Massive Attack"), row(3, "Massive Attack"),
            row(4, "Massive Attack"))
        val old = session(1, 30_000, now - 30 * day)
        val oldProfile = taste(library(*rows, sessions = listOf(old)))
        val newer = listOf(session(2, 90_000), session(3, 90_000, now - day), session(4, 90_000, now - 2 * day))
        val newProfile = taste(library(*rows, sessions = newer + old))
        assertEquals(normalized(11.0), oldProfile.recordings.getValue(1L), 1e-12)
        assertEquals(listOf("Björk"), oldProfile.anchors)
        assertEquals(listOf("Massive Attack", "Björk"), newProfile.anchors)
        assertTrue("björk" in newProfile.favorites)
    }

    @Test fun distinctProfilesChangeTheTopCandidateInTheSameCatalog() {
        val rows = arrayOf(row(1, "Björk"), row(2, "Massive Attack"))
        fun top(profile: WaveTaste): Long {
            val candidates = rows.map { (id, row) ->
                val key = HomeRecordingIdentity.artistKey(row.track)
                WaveCandidate(id, key, row.track, profile.artists[key] ?: 0.0, 0.0,
                    WavePlaybackRoute("local", now + day, true))
            }
            return WaveRanking(config, Random(0)).next(candidates, WaveSelection(), now, 1).single().recordingId
        }
        val first = taste(library(*rows, sessions = listOf(session(1, 90_000))))
        val second = taste(library(*rows, sessions = listOf(session(2, 90_000))))
        assertEquals(1L, top(first))
        assertEquals(2L, top(second))
    }

    @Test fun choosesMultipleDistinctArtistNamesAndKeepsColdStartEvidenceWeak() {
        val borrowed = session(1, 5_000)
        val events = listOf(
            WaveEvent("show", 1, "1", null, "SHOW", now),
            WaveEvent("listen", 1, "1", borrowed.id, "LISTEN", now),
            WaveEvent("finish", 1, "1", borrowed.id, "FINISH", now),
        )
        val input = library(row(1, imported = 5_000), sessions = listOf(borrowed), events = events)
        assertEquals(WaveTaste(), taste(input))
        val cold = taste(input, listOf("Björk - Topic", "BJÖRK", "Massive Attack", "Unknown Artist"))
        assertEquals(listOf("Björk", "Massive Attack"), cold.anchors)
        assertEquals(setOf("björk", "massive attack"), cold.favorites)
        assertTrue(cold.artists.values.all { it in 0.0..0.2 })
        assertTrue(cold.recordings.isEmpty())
        val many = (1L..12L).map { row(it, favorite = true) }.toTypedArray()
        assertEquals(config.anchorLimit, taste(library(*many)).anchors.size)
    }

    @Test fun optionalLocalTimeContextUsesOnlyRealListensInTheMatchingPeriod() {
        val enabled = config.copy(timeOfDayWeight = 0.04, timeOfDayZone = java.time.ZoneOffset.ofHours(3))
        fun at(hour: Int) = now - day / 2 + (hour - 3) * 3_600_000L
        val rows = listOf(row(1, "Morning"), row(2, "Day"), row(3, "Evening"), row(4, "Night"),
            row(5, "Skipped"), row(6, "Blocked"), row(7, "Muted"))
        val snapshot = library(*rows.toTypedArray(), blocked = setOf(6L), sessions = listOf(
            session(1, 30_000, at(6) - day), session(2, 30_000, at(12) - day),
            session(3, 30_000, at(18) - day), session(4, 30_000, at(23) - day),
            session(5, 15_000, at(8) - day), session(6, 30_000, at(8) - day),
            session(7, 30_000, at(8) - day), session(2, 30_000, at(8) + day),
        ))
        try {
            WaveMetadataCache.putTrack("1", WaveTrackMetadata(tags = setOf("Minimal Techno")))
            WaveMetadataCache.putTrack("new:tag", WaveTrackMetadata(tags = setOf("minimal techno")))
            assertTrue(taste(snapshot).timePreferences.isEmpty())
            val taste = waveTaste(snapshot, emptyList(), now, enabled, mapOf("muted" to ArtistTasteFrequency.NEVER))
            val state = WaveSelection(timePreferences = taste.timePreferences)
            fun pick(hour: Int, vararg artists: String, cfg: WaveRankingConfig = enabled): String {
                val pool = (listOf("plain") + artists).mapIndexed { i, key ->
                    WaveCandidate(100L + i, key, Track("new:$key", "Untitled", key, source = "local"),
                        0.5, 0.5, WavePlaybackRoute("local", Long.MAX_VALUE, true))
                }
                return WaveRanking(cfg, Random(5)).next(pool, state, at(hour), 1).single().artistKey
            }
            assertEquals("plain", pick(8, "morning", "tag", cfg = enabled.copy(timeOfDayWeight = 0.0)))
            assertEquals("morning", pick(8, "day", "morning"))
            assertEquals("tag", pick(11, "tag"))
            assertEquals("day", pick(12, "tag", "day"))
            assertEquals("evening", pick(22, "evening"))
            assertEquals("night", pick(2, "night"))
            assertEquals("plain", pick(8, "skipped", "blocked", "muted", "unknown"))
            assertThrows(IllegalArgumentException::class.java) { enabled.copy(timeOfDayWeight = -0.1) }
            assertThrows(IllegalArgumentException::class.java) { enabled.copy(dayStartHour = 6) }
        } finally {
            WaveMetadataCache.clearForTests()
        }
    }

    @Test fun linksArtistsThroughActualNearbyHistoryAndPlaylistPositions() {
        val profile = taste(library(
            row(1, "A", favorite = true), row(2, "B"), row(3, "C"), row(4, "D"),
            row(5, "E"), row(6, "F", favorite = true),
            sessions = listOf(session(1, 30_000, now - 60_000), session(2, 30_000), session(4, 30_000, now - day)),
            playlists = listOf(PlaylistTrack("same", "1", 0), PlaylistTrack("same", "3", 5),
                PlaylistTrack("same", "5", 11), PlaylistTrack("same", "6", 1)),
            blocked = setOf(6L),
        ))
        assertEquals(setOf("a"), profile.neighbors["b"])
        assertEquals(setOf("a"), profile.neighbors["c"])
        assertFalse("d" in profile.neighbors)
        assertFalse("e" in profile.neighbors)
        assertFalse("f" in profile.neighbors)
        assertFalse(6L in profile.recordings)
    }
}
