package ru.nedotify.app.data

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.FileNotFoundException
import java.lang.reflect.Proxy
import java.sql.DriverManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.LiquidPlaylistCard
import ru.nedotify.app.ui.state.PlaylistSelection

class TrackAvailabilityTest {

    @Test fun fromWireRoundTripsPersistedStatusesAndRejectsUnknownStrings() {
        for (status in listOf(
            TrackAvailability.AVAILABLE,
            TrackAvailability.UNAVAILABLE,
            TrackAvailability.PENDING,
            TrackAvailability.UNKNOWN,
        )) {
            assertTrue(status.isPersisted)
            assertEquals(status, TrackAvailability.fromWire(status.wire))
            assertEquals(status, TrackAvailability.fromWire(" ${status.wire.uppercase()} "))
        }
        assertFalse(TrackAvailability.OFFLINE_UNAVAILABLE.isPersisted)
        assertFalse(TrackAvailability.EXTERNAL_ONLY.isPersisted)
        assertNull(TrackAvailability.fromWire("offline_unavailable"))
        assertNull(TrackAvailability.fromWire("other"))
        assertNull(TrackAvailability.fromWire(null))
    }

    @Test fun classifyAvailabilityFailureSeparatesPermanentFromTransientErrors() {
        assertEquals(TrackAvailability.UNAVAILABLE, classifyAvailabilityFailure(SourceFailure("Gone", 404), offline = false))
        assertEquals(TrackAvailability.UNAVAILABLE, classifyAvailabilityFailure(SourceFailure("Gone", 410), offline = false))
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(SourceFailure("Подходящая версия трека не найдена"), offline = false),
        )
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(RuntimeException("Файл не найден на устройстве"), offline = false),
        )

        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Gone", 404), offline = true))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Rate limit", 429), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Server", 503), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Timeout", 408), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Forbidden", 403), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Unauthorized", 401), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Полная запись Яндекс Музыки недоступна", 403), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure("Локальная копия трека недоступна"), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceFailure(DOWNLOAD_AUDIO_UNAVAILABLE), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceInfrastructureFailure("JS bundle 404", 404), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(SourceConnectionFailure("offline", RuntimeException("no net")), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(YouTubeGuestAudioUnavailable(), offline = false))

        // [A-08]: HttpDataSource.InvalidResponseCodeException 404/410 -> UNAVAILABLE; 403/429/503 -> UNKNOWN
        fun httpError(code: Int): HttpDataSource.InvalidResponseCodeException {
            val ctor = HttpDataSource.InvalidResponseCodeException::class.java.getDeclaredConstructor(
                Int::class.javaPrimitiveType,
                String::class.java,
                java.io.IOException::class.java,
                Map::class.java,
                DataSpec::class.java,
                ByteArray::class.java,
            )
            return ctor.newInstance(code, "HTTP $code", null, emptyMap<String, List<String>>(), null, ByteArray(0))
        }
        assertEquals(TrackAvailability.UNAVAILABLE, classifyAvailabilityFailure(httpError(404), offline = false))
        assertEquals(TrackAvailability.UNAVAILABLE, classifyAvailabilityFailure(httpError(410), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(httpError(403), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(httpError(429), offline = false))
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(httpError(503), offline = false))

        // [A-10]: local FileNotFoundException / SecurityException -> UNAVAILABLE even when offline
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(RuntimeException("open failed", FileNotFoundException("missing")), offline = true),
        )
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(RuntimeException("perm denied", SecurityException("revoked")), offline = true),
        )
    }

    @Test fun resolveEffectiveTrackAvailabilityPrioritizesFreshStoredOverOverrideAndIgnoresStalePending() {
        val now = 10_000_000_000L
        val remote = Track("youtube:abcdefghijk", "Song", "Artist", source = "youtube", sourceId = "abcdefghijk")
        val local = Track("local:1", "Local", "Artist", source = "local", localUri = "content://audio/1")
        val hitmos = Track("hitmos:9", "Hit", "Artist", source = "hitmos", sourceId = "9")
        val freshAvailable = TrackAvailabilityRecord(TrackAvailability.AVAILABLE, "", checkedAt = now - 1_000L)
        val freshPending = TrackAvailabilityRecord(TrackAvailability.PENDING, "", checkedAt = now - 1_000L)
        val stalePending = TrackAvailabilityRecord(TrackAvailability.PENDING, "", checkedAt = now - AVAILABILITY_PENDING_TTL_MS - 1L)

        // [A-01]: Fresh stored AVAILABLE and PENDING win over static UNAVAILABLE override (e.g. album/artist recheck)
        assertEquals(
            TrackAvailability.AVAILABLE to null,
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = freshAvailable, override = TrackAvailability.UNAVAILABLE, now = now),
        )
        assertEquals(
            TrackAvailability.PENDING to null,
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = freshPending, override = TrackAvailability.UNAVAILABLE, now = now),
        )
        // [A-02]: Expired PENDING is no longer fresh
        assertFalse(isAvailabilityRecordFresh(stalePending, now))
        assertEquals(
            null to null,
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = stalePending, override = null, now = now),
        )
        // [A-01]: Stale PENDING / UNKNOWN overrides are ignored
        assertEquals(
            null to null,
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = null, override = TrackAvailability.PENDING, now = now),
        )
        assertEquals(
            null to null,
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = null, override = TrackAvailability.UNKNOWN, now = now),
        )
        // Local stored AVAILABLE overrides stale override UNAVAILABLE
        assertEquals(
            TrackAvailability.AVAILABLE to null,
            resolveEffectiveTrackAvailability(local, offline = false, downloadState = null, stored = freshAvailable.copy(isLocal = true), override = TrackAvailability.UNAVAILABLE, now = now),
        )
        // [A-07]: hitmos always EXTERNAL_ONLY even if stored/override had UNAVAILABLE
        assertEquals(
            TrackAvailability.EXTERNAL_ONLY to null,
            resolveEffectiveTrackAvailability(hitmos, offline = false, downloadState = null, stored = TrackAvailabilityRecord(TrackAvailability.UNAVAILABLE, "bad", now), override = TrackAvailability.UNAVAILABLE, now = now),
        )
    }

    @Test fun resolveEffectiveTrackAvailabilityHonorsDownloadLocalOfflineAndTtl() {
        val now = 10_000_000_000L
        val remote = Track("youtube:abcdefghijk", "Song", "Artist", source = "youtube", sourceId = "abcdefghijk")
        val blankLocal = Track("local:1", "Local", "Artist", source = "local", localUri = "")
        val staleUnavailable = TrackAvailabilityRecord(
            TrackAvailability.UNAVAILABLE,
            "Недоступен в источнике",
            checkedAt = now - AVAILABILITY_UNAVAILABLE_TTL_MS - 1L,
        )
        val freshUnavailable = TrackAvailabilityRecord(
            TrackAvailability.UNAVAILABLE,
            "Трек удалён",
            checkedAt = now - 1_000L,
        )

        assertEquals(
            TrackAvailability.AVAILABLE to null,
            resolveEffectiveTrackAvailability(remote, offline = true, downloadState = "complete", stored = freshUnavailable, now = now),
        )
        assertEquals(
            TrackAvailability.UNAVAILABLE to "Нужно выбрать аудиофайл",
            resolveEffectiveTrackAvailability(blankLocal, offline = false, downloadState = null, stored = null, now = now),
        )
        assertEquals(
            TrackAvailability.OFFLINE_UNAVAILABLE to "Нет офлайн-копии",
            resolveEffectiveTrackAvailability(remote, offline = true, downloadState = null, stored = null, now = now),
        )
        assertEquals(
            TrackAvailability.UNAVAILABLE to "Трек удалён",
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = freshUnavailable, now = now),
        )
        assertEquals(
            null to null,
            resolveEffectiveTrackAvailability(remote, offline = false, downloadState = null, stored = staleUnavailable, now = now),
        )
    }

    @Test fun collectionAvailabilitySummaryLabelsCoverOnlineOfflinePartialAndAllUnavailable() {
        val a = Track("a", "A", "Artist", source = "youtube", sourceId = "aaaaaaaaaaa")
        val b = Track("b", "B", "Artist", source = "youtube", sourceId = "bbbbbbbbbbb")
        val tracks = listOf(a, b)

        assertEquals(
            "Нет доступных офлайн-треков",
            summarizeAvailability(tracks, { TrackAvailability.OFFLINE_UNAVAILABLE }, { false }).label(offline = true),
        )
        assertEquals(
            "Доступно офлайн: 1 из 2",
            summarizeAvailability(tracks, { TrackAvailability.AVAILABLE }, { it.id == "a" }).label(offline = true),
        )
        assertEquals(
            "Альбом недоступен",
            summarizeAvailability(tracks, { TrackAvailability.UNAVAILABLE }, { false }).label(offline = false, entityKind = "альбом"),
        )
        assertEquals(
            "Доступно 1 из 2 · 1 недоступно",
            summarizeAvailability(
                tracks,
                { if (it.id == "a") TrackAvailability.AVAILABLE else TrackAvailability.UNAVAILABLE },
                { false },
            ).label(offline = false),
        )
        assertEquals(
            "Проверяем доступность (1 из 2)…",
            summarizeAvailability(
                tracks,
                { if (it.id == "a") TrackAvailability.AVAILABLE else TrackAvailability.PENDING },
                { false },
            ).label(offline = false),
        )
    }

    @Test fun storeSkipsFreshTracksProbesPendingClearsOnResetAndCancelsScope(): Unit = runBlocking {
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val playlistWrites = CopyOnWriteArrayList<Pair<String, String?>>()
        var nonLocalPlaylistClears = 0
        val dao = fakeAvailabilityDao(persisted, playlistWrites) { nonLocalPlaylistClears++ }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val probeCalls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val nowMs = 1_000_000_000L
        val okTrack = Track("youtube:aaaaaaaaaaa", "OK", "A", source = "youtube", sourceId = "aaaaaaaaaaa")
        val badTrack = Track("youtube:bbbbbbbbbbb", "Bad", "A", source = "youtube", sourceId = "bbbbbbbbbbb")
        val cachedTrack = Track("youtube:ccccccccccc", "Cached", "A", source = "youtube", sourceId = "ccccccccccc")
        val slowTrack = Track("youtube:ddddddddddd", "Slow", "A", source = "youtube", sourceId = "ddddddddddd")
        val localMissing = Track("local:missing", "Missing Local", "A", source = "local", localUri = "content://gone")
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { false },
                hasCompletedDownload = { false },
                isLocalReadable = { false },
                hasFreshStream = { it.id == cachedTrack.id },
                probeRemoteStream = { track ->
                    probeCalls.incrementAndGet()
                    when (track.id) {
                        okTrack.id -> ResolvedStream("https://example.com/ok.m4a", "audio/mp4")
                        badTrack.id -> throw SourceFailure("Gone", 404)
                        slowTrack.id -> {
                            gate.await()
                            ResolvedStream("https://example.com/slow.m4a", "audio/mp4")
                        }
                        else -> ResolvedStream("https://example.com/x.m4a", "audio/mp4")
                    }
                },
                now = { nowMs },
                concurrency = 2,
                autoProbeLimit = 10,
                probeTimeoutMs = 5_000L,
            )

            store.probeTracks("pl:1", listOf(cachedTrack, okTrack, badTrack, localMissing), playlistId = "pl1")
            awaitUntil {
                store.statuses.value[okTrack.id]?.status == TrackAvailability.AVAILABLE &&
                    store.statuses.value[badTrack.id]?.status == TrackAvailability.UNAVAILABLE &&
                    store.statuses.value[cachedTrack.id]?.status == TrackAvailability.AVAILABLE &&
                    store.statuses.value[localMissing.id]?.status == TrackAvailability.UNAVAILABLE
            }
            assertEquals(2, probeCalls.get())
            assertTrue(store.isKnownUnavailable(badTrack.id))
            assertFalse(store.isKnownUnavailable(okTrack.id))

            // [A-06]: onNetworkOrAccountChanged clears BOTH AVAILABLE & UNAVAILABLE remote tracks and playlists,
            // while preserving source == "local" tracks!
            store.onNetworkOrAccountChanged()
            awaitUntil {
                !store.isKnownUnavailable(badTrack.id) &&
                    store.statuses.value[okTrack.id] == null &&
                    nonLocalPlaylistClears == 1
            }
            assertEquals(TrackAvailability.UNAVAILABLE, store.statuses.value[localMissing.id]?.status)

            store.probeTracks("slow", listOf(slowTrack))
            awaitUntil { store.statuses.value[slowTrack.id]?.status == TrackAvailability.PENDING }
            store.cancelScope("slow")
            awaitUntil { store.statuses.value[slowTrack.id]?.status != TrackAvailability.PENDING }
            gate.complete(Unit)
        } finally {
            scope.cancel()
        }
    }

    @Test fun cancellingProbeTracksClearsAllSemaphoreWaitingPendingAndRespectsJobToken(): Unit = runBlocking {
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val dao = fakeAvailabilityDao(persisted)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val firstStarted = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val tracks = (1..10).map { i ->
            val vid = "vid${i.toString().padStart(8, '0')}"
            Track("youtube:$vid", "Track $i", "Artist", source = "youtube", sourceId = vid)
        }
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { false },
                hasCompletedDownload = { false },
                isLocalReadable = { true },
                hasFreshStream = { false },
                probeRemoteStream = {
                    firstStarted.complete(Unit)
                    gate.await()
                    ResolvedStream("https://example.com/ok.m4a", "audio/mp4")
                },
                now = { 5_000_000L },
                concurrency = 2,
                autoProbeLimit = 40,
                probeTimeoutMs = 5_000L,
            )

            // [A-02]: 10 tracks set PENDING, only 2 acquire semaphore, 8 wait on semaphore.
            val job1 = store.probeTracks("playlist:A", tracks)
            assertNotNull(job1)
            firstStarted.await()
            awaitUntil { tracks.all { store.statuses.value[it.id]?.status == TrackAvailability.PENDING } }

            // Cancel scope: ALL 10 (including 8 waiting on Semaphore) must leave PENDING cleanly!
            store.cancelScope("playlist:A", job1)
            awaitUntil { tracks.none { store.statuses.value[it.id]?.status == TrackAvailability.PENDING } }

            // [A-02]: Token-scoped cancelScope from an older LiquidSwap screen must NOT cancel a newer job.
            val job2 = store.probeTracks("playlist:A", listOf(tracks.first()))
            awaitUntil { store.statuses.value[tracks.first().id]?.status == TrackAvailability.PENDING }
            store.cancelScope("playlist:A", job1) // stale job token!
            assertEquals(TrackAvailability.PENDING, store.statuses.value[tracks.first().id]?.status)
            assertTrue(job2!!.isActive)

            store.cancelScope("playlist:A", job2)
            awaitUntil { store.statuses.value[tracks.first().id]?.status != TrackAvailability.PENDING }
            gate.complete(Unit)
        } finally {
            scope.cancel()
        }
    }

    @Test fun lazyScopeJobsDoNotCrashOnRapidOfflineAndLocalVerificationCycles(): Unit = runBlocking {
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val playlistWrites = CopyOnWriteArrayList<Pair<String, String?>>()
        val dao = fakeAvailabilityDao(persisted, playlistWrites)
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> uncaught += e },
        )
        val remoteTracks = listOf(
            Track("youtube:aaaaaaaaaaa", "R1", "A", source = "youtube", sourceId = "aaaaaaaaaaa"),
            Track("youtube:bbbbbbbbbbb", "R2", "A", source = "youtube", sourceId = "bbbbbbbbbbb"),
        )
        val localTracks = listOf(
            Track("local:1", "L1", "A", source = "local", localUri = "content://ok"),
            Track("local:2", "L2", "A", source = "local", localUri = "content://gone"),
        )
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { true },
                hasCompletedDownload = { false },
                isLocalReadable = { it.localUri == "content://ok" },
                hasFreshStream = { false },
                probeRemoteStream = { error("offline") },
                now = { 10_000L },
            )
            // [A-09]: Rapid early-exit launches on Dispatchers.IO must never throw UninitializedPropertyAccessException.
            repeat(100) { idx ->
                store.probeTracks("rapid:$idx", remoteTracks)
                store.verifyLocalTracks("local-rapid", localTracks)
            }
            val finalLocal = store.verifyLocalTracks("local-rapid", localTracks)
            finalLocal?.join()
            assertTrue("Expected zero uncaught exceptions, got: $uncaught", uncaught.isEmpty())
            awaitUntil {
                store.statuses.value["local:1"]?.status == TrackAvailability.AVAILABLE &&
                    store.statuses.value["local:2"]?.status == TrackAvailability.UNAVAILABLE
            }
            // [A-10]: verifyLocalTracks updates playlist_tracks.availability as well
            assertTrue(playlistWrites.any { it == ("local:1" to "available") })
            assertTrue(playlistWrites.any { it == ("local:2" to "unavailable") })
        } finally {
            scope.cancel()
        }
    }

    @Test fun seedProviderStatusesSkipsFallbackRoutesHitmosAndCompletedDownloadsAndRecheckInvalidatesLocalCache(): Unit = runBlocking {
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val playlistWrites = CopyOnWriteArrayList<Pair<String, String?>>()
        val dao = fakeAvailabilityDao(persisted, playlistWrites)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val invalidatedLocal = CopyOnWriteArrayList<String>()
        var localNowReadable = false
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { false },
                hasCompletedDownload = { id -> id == "custom:downloaded" },
                isLocalReadable = { localNowReadable },
                hasFreshStream = { false },
                probeRemoteStream = { ResolvedStream("https://example.com/ok.m4a", "audio/mp4") },
                onInvalidateLocalCache = { invalidatedLocal += it },
                now = { 10_000L },
            )
            // [A-07]: youtube/soundcloud have fallback routes, hitmos is EXTERNAL_ONLY, custom:downloaded has completed download
            store.seedProviderStatuses(
                mapOf(
                    "youtube:aaaaaaaaaaa" to TrackAvailability.UNAVAILABLE,
                    "soundcloud:123" to TrackAvailability.UNAVAILABLE,
                    "hitmos:5" to TrackAvailability.UNAVAILABLE,
                    "custom:downloaded" to TrackAvailability.UNAVAILABLE,
                    "custom:dead" to TrackAvailability.UNAVAILABLE,
                ),
                reason = "Недоступен в источнике",
            )
            awaitUntil { store.statuses.value["custom:dead"]?.status == TrackAvailability.UNAVAILABLE }
            assertFalse(store.isKnownUnavailable("youtube:aaaaaaaaaaa"))
            assertFalse(store.isKnownUnavailable("soundcloud:123"))
            assertFalse(store.isKnownUnavailable("hitmos:5"))
            assertFalse(store.isKnownUnavailable("custom:downloaded"))

            // [A-07]: recordPlaybackOutcome ignores hitmos UNAVAILABLE and preserves completed download
            store.recordPlaybackOutcome("hitmos:5", TrackAvailability.UNAVAILABLE, "blocked")
            assertFalse(store.isKnownUnavailable("hitmos:5"))
            store.recordPlaybackOutcome("custom:downloaded", TrackAvailability.UNAVAILABLE, "gone")
            awaitUntil { store.statuses.value["custom:downloaded"]?.status == TrackAvailability.AVAILABLE }

            // [A-10]: recheckTrack invalidates LocalAvailabilityCache and clears playlist availability across all playlists
            val localTrack = Track("local:9", "L", "A", source = "local", localUri = "content://audio/9")
            localNowReadable = true
            store.recheckTrack(localTrack, playlistId = "pl1")
            awaitUntil { store.statuses.value["local:9"]?.status == TrackAvailability.AVAILABLE }
            assertTrue("local:9" in invalidatedLocal)
            assertTrue(playlistWrites.any { it == ("local:9" to null) })
            assertTrue(playlistWrites.any { it == ("local:9" to "available") })

            // [A-10]: clearTrackAvailability wipes status and playlist availability
            store.clearTrackAvailability("custom:dead")
            awaitUntil { store.statuses.value["custom:dead"] == null }
            assertTrue(playlistWrites.any { it == ("custom:dead" to null) })
        } finally {
            scope.cancel()
        }
    }

    @Test fun playlistSelectionAndCardAndSummarySqlHonorTtlDownloadsLocalAndHitmos() {
        // [A-18]: PlaylistSelection couples playlist id with its availability map
        val selection = PlaylistSelection("p1", emptyList(), mapOf("t1" to TrackAvailability.UNAVAILABLE))
        assertEquals(TrackAvailability.UNAVAILABLE, selection.availability["t1"])

        // [A-18]: LiquidPlaylistCard disables Play when 0 playable online or offline
        val allUnavail = LiquidPlaylistCard("p1", "Dead", trackCount = 3, unavailableCount = 3, offlineCount = 0)
        assertFalse(allUnavail.canPlay(offline = false))
        assertFalse(allUnavail.canPlay(offline = true))
        assertEquals("3 трека · 3 недоступно", allUnavail.availabilitySubtitle(offline = false))
        assertEquals("Офлайн: 0 из 3", allUnavail.availabilitySubtitle(offline = true))

        val partialOffline = LiquidPlaylistCard("p2", "Mix", trackCount = 3, unavailableCount = 1, offlineCount = 2)
        assertTrue(partialOffline.canPlay(offline = false))
        assertTrue(partialOffline.canPlay(offline = true))

        // [A-18]: Verify the exact Room observePlaylistAvailabilitySummaries SQL against SQLite
        val now = System.currentTimeMillis()
        val expired = now - AVAILABILITY_UNAVAILABLE_TTL_MS - 60_000L
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute("CREATE TABLE tracks (id TEXT PRIMARY KEY, source TEXT NOT NULL, localUri TEXT NOT NULL)")
                st.execute("CREATE TABLE playlist_tracks (playlistId TEXT NOT NULL, trackId TEXT NOT NULL, availability TEXT)")
                st.execute("CREATE TABLE offline_downloads (trackId TEXT PRIMARY KEY, state TEXT NOT NULL)")
                st.execute("CREATE TABLE track_availability (trackId TEXT PRIMARY KEY, status TEXT NOT NULL, checkedAt INTEGER NOT NULL)")

                // 1. Downloaded track marked unavailable in ta & pt -> MUST count playable & offline
                st.execute("INSERT INTO tracks VALUES ('yt:dl', 'youtube', '')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'yt:dl', 'unavailable')")
                st.execute("INSERT INTO offline_downloads VALUES ('yt:dl', 'complete')")
                st.execute("INSERT INTO track_availability VALUES ('yt:dl', 'unavailable', $now)")

                // 2. Fresh unavailable remote track -> unavailable=1, offline=0
                st.execute("INSERT INTO tracks VALUES ('yt:freshBad', 'youtube', '')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'yt:freshBad', NULL)")
                st.execute("INSERT INTO track_availability VALUES ('yt:freshBad', 'unavailable', $now)")

                // 3. Expired unavailable remote track (even with legacy pt.availability='unavailable') -> unavailable=0
                st.execute("INSERT INTO tracks VALUES ('yt:expiredBad', 'youtube', '')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'yt:expiredBad', 'unavailable')")
                st.execute("INSERT INTO track_availability VALUES ('yt:expiredBad', 'unavailable', $expired)")

                // 4. Local track with empty localUri -> unavailable=1, offline=0
                st.execute("INSERT INTO tracks VALUES ('local:empty', 'local', '')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'local:empty', NULL)")

                // 5. Local track with missing file (ta=unavailable) -> unavailable=1, offline=0
                st.execute("INSERT INTO tracks VALUES ('local:broken', 'local', 'content://broken')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'local:broken', NULL)")
                st.execute("INSERT INTO track_availability VALUES ('local:broken', 'unavailable', $now)")

                // 6. Local track readable -> unavailable=0, offline=1
                st.execute("INSERT INTO tracks VALUES ('local:ok', 'local', 'content://ok')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'local:ok', NULL)")
                st.execute("INSERT INTO track_availability VALUES ('local:ok', 'available', $now)")

                // 7. Hitmos track -> unavailable=1, offline=0
                st.execute("INSERT INTO tracks VALUES ('hitmos:1', 'hitmos', '')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'hitmos:1', NULL)")

                // 8. Backup imported unavailable (no ta row, pt='unavailable') -> unavailable=1, offline=0
                st.execute("INSERT INTO tracks VALUES ('sc:backupBad', 'soundcloud', '')")
                st.execute("INSERT INTO playlist_tracks VALUES ('pl', 'sc:backupBad', 'unavailable')")

                val query = """
                    SELECT pt.playlistId AS playlistId, COUNT(*) AS total,
                        SUM(CASE
                            WHEN d.trackId IS NOT NULL THEN 0
                            WHEN t.source='local' THEN CASE
                                WHEN t.localUri='' THEN 1
                                WHEN ta.status='unavailable' THEN 1
                                WHEN ta.trackId IS NULL AND pt.availability='unavailable' THEN 1
                                ELSE 0
                            END
                            WHEN t.source='hitmos' THEN 1
                            WHEN ta.status='available' AND ta.checkedAt > 0
                                 AND ta.checkedAt >= (CAST(strftime('%s','now') AS INTEGER) * 1000 - 1800000) THEN 0
                            WHEN ta.status='unavailable' AND ta.checkedAt > 0
                                 AND ta.checkedAt >= (CAST(strftime('%s','now') AS INTEGER) * 1000 - 21600000) THEN 1
                            WHEN ta.trackId IS NULL AND pt.availability='unavailable' THEN 1
                            ELSE 0
                        END) AS unavailableCount,
                        SUM(CASE
                            WHEN d.trackId IS NOT NULL THEN 1
                            WHEN t.localUri!='' AND NOT (
                                ta.status='unavailable' OR (ta.trackId IS NULL AND pt.availability='unavailable')
                            ) THEN 1
                            ELSE 0
                        END) AS offlineCount
                    FROM playlist_tracks pt JOIN tracks t ON t.id=pt.trackId
                    LEFT JOIN offline_downloads d ON d.trackId=t.id AND d.state='complete'
                    LEFT JOIN track_availability ta ON ta.trackId=t.id
                    GROUP BY pt.playlistId
                """.trimIndent()
                st.executeQuery(query).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("pl", rs.getString("playlistId"))
                    assertEquals(8, rs.getInt("total"))
                    assertEquals(5, rs.getInt("unavailableCount")) // freshBad, local:empty, local:broken, hitmos:1, backupBad
                    assertEquals(2, rs.getInt("offlineCount")) // yt:dl, local:ok
                }
            }
        }
    }

    @Test fun youtubeAlbumKeepsPlayableRowsAndRetainsUnavailableEntriesInAllRows() {
        val artistId = "UCnAcxgRZ065f_eXK1o85c1w"
        fun run(text: String, browseId: String? = null, pageType: String? = null): JSONObject = JSONObject().put("text", text).apply {
            if (browseId != null) put("navigationEndpoint", JSONObject().put("browseEndpoint", JSONObject().put("browseId", browseId).apply {
                if (pageType != null) put("browseEndpointContextSupportedConfigs", JSONObject()
                    .put("browseEndpointContextMusicConfig", JSONObject().put("pageType", "MUSIC_PAGE_TYPE_$pageType")))
            }))
        }
        fun text(vararg runs: JSONObject) = JSONObject().put("runs", JSONArray(runs))
        fun track(id: String, title: String, length: String, disabled: Boolean = false) = JSONObject().put(
            "musicResponsiveListItemRenderer",
            JSONObject().put("flexColumns", JSONArray(listOf(
                JSONObject().put("musicResponsiveListItemFlexColumnRenderer", JSONObject().put("text", text(run(title)))),
                JSONObject().put("musicResponsiveListItemFlexColumnRenderer", JSONObject().put("text", text(run("Artist A", artistId, "ARTIST")))),
            ))).put("fixedColumns", JSONArray(listOf(
                JSONObject().put("musicResponsiveListItemFixedColumnRenderer", JSONObject().put("text", text(run(length)))),
            ))).put("playlistItemData", JSONObject().put("videoId", id)).apply {
                if (disabled) put("musicItemRendererDisplayPolicy", "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT")
            },
        )
        val header = JSONObject().put("title", text(run("Ocean")))
            .put("subtitle", text(run("Album"), run(" • "), run("2025")))
            .put("straplineTextOne", text(run("Artist A", artistId, "ARTIST")))
        val shelf = JSONObject().put("contents", JSONArray(listOf(
            track("aaaaaaaaaaa", "Playable", "2:30"),
            track("bbbbbbbbbbb", "Disabled", "3:00", disabled = true),
        )))
        val response = JSONObject().put("contents", JSONObject().put("twoColumnBrowseResultsRenderer",
            JSONObject().put("tabs", JSONArray(listOf(
                JSONObject().put("tabRenderer", JSONObject().put("content", JSONObject().put("sectionListRenderer",
                    JSONObject().put("contents", JSONArray(listOf(JSONObject().put("musicResponsiveHeaderRenderer", header))))))),
            ))).put("secondaryContents", JSONObject().put("sectionListRenderer",
                JSONObject().put("contents", JSONArray(listOf(JSONObject().put("musicShelfRenderer", shelf))))))))

        val (_, page) = YouTubeCatalog.album(response, CatalogKey("youtube", "MPREb_test"))
        assertEquals(listOf("youtube:aaaaaaaaaaa"), page.rows.map { it.id })
        assertEquals(listOf("youtube:aaaaaaaaaaa", "youtube:bbbbbbbbbbb"), page.allRows.map { it.id })
        assertEquals(TrackAvailability.UNAVAILABLE, page.availability["youtube:bbbbbbbbbbb"])
    }

    @Test fun desktopLibraryConverterAndBackupMergeTransferOptionalAvailability() {
        val library = "2f958e2c-f8c1-4c88-bb50-f0b945e24acb"
        val tracks = listOf(
            mapOf<String, Any?>(
                "id" to 1L, "title" to "A", "artist" to "Artist", "source" to "soundcloud",
                "source_id" to "100", "source_url" to "https://soundcloud.com/a/100",
                "duration" to 120.0, "is_favorite" to 0L, "added_at" to "2026-10-01 12:00:00",
            ),
            mapOf<String, Any?>(
                "id" to 2L, "title" to "B", "artist" to "Artist", "source" to "soundcloud",
                "source_id" to "200", "source_url" to "https://soundcloud.com/a/200",
                "duration" to 180.0, "is_favorite" to 0L, "added_at" to "2026-10-01 12:05:00",
            ),
        )
        val playlists = listOf(mapOf<String, Any?>("id" to 7L, "name" to "Mix", "created_at" to "2026-10-01 12:00:00"))
        val links = listOf(
            mapOf<String, Any?>("playlist_id" to 7L, "track_id" to 1L, "position" to 0, "availability" to "unavailable"),
            mapOf<String, Any?>("playlist_id" to 7L, "track_id" to 2L, "position" to 1, "availability" to "available"),
        )
        val converted = DesktopLibraryConverter.convert("ПК", tracks, playlists, links, emptyList(), 1L, sourceIdentity = library)
        val backupPlaylist = converted.backup.playlists.single()
        assertEquals("unavailable", backupPlaylist.trackAvailability["soundcloud:100"])
        assertEquals("available", backupPlaylist.trackAvailability["soundcloud:200"])

        val empty = BackupSnapshot(emptyList(), emptyList(), emptyList(), emptyList())
        val plan = BackupMerge.plan(empty, converted.backup, library)
        val byTrack = plan.links.associateBy { it.trackId }
        assertEquals("unavailable", byTrack["soundcloud:100"]?.availability)
        assertEquals("available", byTrack["soundcloud:200"]?.availability)
    }

    @Test fun smartRulesAvailableOnlyRoundTripsAndFiltersUnavailableTracks() {
        val rules = SmartRules(availableOnly = true)
        assertEquals(rules, SmartRules.decode(rules.encode()))
        val legacy = SmartRules()
        assertFalse(JSONObject(legacy.encode()).has("availableOnly"))

        val day = 86_400_000L
        val now = 10 * day
        val ok = DiscoveryCandidate(Track("youtube:aaaaaaaaaaa", "OK", "A", source = "youtube", sourceId = "aaaaaaaaaaa", addedAt = now - day))
        val bad = DiscoveryCandidate(Track("youtube:bbbbbbbbbbb", "Bad", "A", source = "youtube", sourceId = "bbbbbbbbbbb", addedAt = now - day))
        val blankLocal = DiscoveryCandidate(Track("local:1", "Missing", "A", source = "local", localUri = "", addedAt = now - day))
        val availability = mapOf(
            ok.track.id to TrackAvailability.AVAILABLE,
            bad.track.id to TrackAvailability.UNAVAILABLE,
        )
        val selected = SmartPlaylistEngine.select(listOf(ok, bad, blankLocal), rules, now, availability = availability, offline = false)
        assertEquals(listOf(ok.track.id), selected.map { it.id })

        val offlineSelected = SmartPlaylistEngine.select(listOf(ok, bad, blankLocal), rules, now, availability = availability, offline = true)
        assertTrue(offlineSelected.isEmpty())
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) kotlinx.coroutines.delay(15L)
        }
    }

    private fun fakeAvailabilityDao(
        persisted: MutableStateFlow<List<TrackAvailabilityEntry>>,
        playlistWrites: CopyOnWriteArrayList<Pair<String, String?>> = CopyOnWriteArrayList(),
        onClearNonLocalPlaylists: () -> Unit = {},
    ): LibraryDao {
        val rows = CopyOnWriteArrayList<TrackAvailabilityEntry>()
        fun sync() { persisted.value = rows.toList() }
        return Proxy.newProxyInstance(
            LibraryDao::class.java.classLoader,
            arrayOf(LibraryDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "observeTrackAvailability" -> persisted as Flow<*>
                "putTrackAvailability" -> {
                    val entry = args!![0] as TrackAvailabilityEntry
                    rows.removeAll { it.trackId == entry.trackId }
                    rows.add(entry)
                    sync()
                    Unit
                }
                "putTrackAvailabilityBatch" -> {
                    @Suppress("UNCHECKED_CAST")
                    val batch = args!![0] as List<TrackAvailabilityEntry>
                    val ids = batch.mapTo(HashSet()) { it.trackId }
                    rows.removeAll { it.trackId in ids }
                    rows.addAll(batch)
                    sync()
                    Unit
                }
                "deleteTrackAvailability" -> {
                    val id = args!![0] as String
                    rows.removeAll { it.trackId == id }
                    sync()
                    Unit
                }
                "pruneExpiredTrackAvailability" -> {
                    val availableCutoff = args!![0] as Long
                    val unavailableCutoff = args[1] as Long
                    val otherCutoff = args[2] as Long
                    rows.removeAll { row ->
                        !row.trackId.startsWith("local:") && !row.trackId.startsWith("document:") && when (row.status) {
                            TrackAvailability.AVAILABLE.wire -> row.checkedAt < availableCutoff
                            TrackAvailability.UNAVAILABLE.wire -> row.checkedAt < unavailableCutoff
                            else -> row.checkedAt < otherCutoff
                        }
                    }
                    sync()
                    Unit
                }
                "clearNonLocalTrackAvailability" -> {
                    rows.removeAll { !it.trackId.startsWith("local:") && !it.trackId.startsWith("document:") }
                    sync()
                    Unit
                }
                "clearNonLocalPlaylistTrackAvailability" -> {
                    onClearNonLocalPlaylists()
                    Unit
                }
                "updatePlaylistAvailabilityForTrack" -> {
                    playlistWrites += (args!![0] as String) to (args[1] as String?)
                    Unit
                }
                "setPlaylistTrackAvailability" -> {
                    playlistWrites += (args!![1] as String) to (args[2] as String?)
                    Unit
                }
                else -> error("Unexpected LibraryDao call in TrackAvailabilityTest: ${method.name}")
            }
        } as LibraryDao
    }
}
