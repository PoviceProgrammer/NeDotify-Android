package ru.nedotify.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.downloads.InvalidDownloadedAudio
import ru.nedotify.app.downloads.DownloadOriginCooldown
import ru.nedotify.app.downloads.canTryAnotherDownloadCandidate
import ru.nedotify.app.downloads.downloadRetry
import ru.nedotify.app.downloads.mediaResponseStatus
import ru.nedotify.app.downloads.mediaRetryAfter
import java.io.IOException

/**
 * The resolution cascade: one wall-clock budget for the whole cascade, and
 * the identity gate that decides whether a second provider may serve a track.
 */
class ResolutionCascadeTest {
    @Test fun `the first attempt gets the whole budget`()=runTest {
        var now=10_000L
        val cascade=ResolutionCascade(5_000,now={now})
        val seen=mutableListOf<Long>()
        val result=cascade.resolve(listOf({remaining->seen+=remaining;"first"}))
        assertEquals("first",result)
        assertEquals(listOf(5_000L),seen)
    }
    @Test fun `a second attempt only gets what is left of the budget`()=runTest {
        var now=10_000L
        val cascade=ResolutionCascade(5_000,now={now})
        val seen=mutableListOf<Long>()
        val result=cascade.resolve(listOf(
            {remaining->seen+=remaining;now+=4_000;null},
            {remaining->seen+=remaining;"second"}
        ))
        assertEquals("second",result)
        assertEquals(listOf(5_000L,1_000L),seen)
    }
    @Test fun `a failed attempt hands the cascade to the next one`()=runTest {
        val cascade=ResolutionCascade(5_000)
        val failure=runCatching {
            cascade.resolve(listOf(
                {_->throw SourceFailure("первый")},
                {_->throw SourceFailure("второй")}
            ))
        }.exceptionOrNull()
        assertEquals("первый",(failure as SourceFailure).message)
    }
    @Test fun `an exhausted budget stops the cascade`()=runTest {
        var now=10_000L
        val cascade=ResolutionCascade(1_000,now={now})
        var secondCalled=false
        val failure=runCatching {
            cascade.resolve(listOf(
                {remaining->now+=2_000;null},
                {remaining->secondCalled=true;"never"}
            ))
        }.exceptionOrNull()
        assertTrue(failure is SourceFailure)
        assertFalse(secondCalled)
    }
    @Test fun `the identity gate admits a candidate of another provider only when the matcher does`() {
        val track=Track("yandex:123","Song Name",artist="Artist Name",durationMs=200_000,source="yandex",sourceId="123")
        val candidate=Track("youtube:abcdefghijk","Artist Name - Song Name",artist="Artist Name",durationMs=200_000,
            source="youtube",sourceId="abcdefghijk")
        val other=Track("youtube:zzzzzzzzzzz","A Completely Different Song",artist="Someone Else",durationMs=200_000,
            source="youtube",sourceId="zzzzzzzzzzz")
        assertEquals(candidate,ResolutionIdentity.admitted(track,listOf(candidate)))
        assertNull(ResolutionIdentity.admitted(track,listOf(other)))
        assertNull(ResolutionIdentity.admitted(track,emptyList()))
    }
    @Test fun `a candidate of the own source is never a fallback`() {
        val track=Track("soundcloud:1","Song Name",artist="Artist Name",durationMs=200_000,source="soundcloud",sourceId="1")
        val same=Track("soundcloud:1","Artist Name - Song Name",artist="Artist Name",durationMs=200_000,source="soundcloud",sourceId="1")
        assertNull(ResolutionIdentity.admitted(track,listOf(same)))
    }
    @Test fun `the fallback is found by searching the other provider`()=runTest {
        // The cascade must be able to fall back: the relation is created on
        // demand, the way the desktop creates it.
        val track=Track("yandex:123","Song Name",artist="Artist Name",durationMs=200_000,source="yandex",sourceId="123")
        val candidate=Track("youtube:abcdefghijk","Artist Name - Song Name",artist="Artist Name",durationMs=200_000,
            source="youtube",sourceId="abcdefghijk")
        val searched=mutableListOf<String>()
        val found=ResolutionIdentity.findFallback(track,emptyList(),5_000,3_000){source->
            searched+=source
            if(source=="youtube")listOf(candidate) else emptyList()
        }
        assertEquals(candidate,found)
        assertEquals(listOf("youtube"),searched)
    }
    @Test fun `the own source of a track is never searched again`() {
        val soundcloud=Track("soundcloud:1","Song Name",artist="Artist Name",source="soundcloud",sourceId="1")
        val youtube=Track("youtube:abcdefghijk","Song Name",artist="Artist Name",source="youtube",sourceId="abcdefghijk")
        val yandex=Track("yandex:1","Song Name",artist="Artist Name",source="yandex",sourceId="1")
        assertEquals(listOf("youtube"),ResolutionIdentity.fallbackSources(soundcloud))
        assertEquals(listOf("soundcloud", "lmusic"), ResolutionIdentity.fallbackSources(youtube))
        assertEquals(listOf("youtube","soundcloud"),ResolutionIdentity.fallbackSources(yandex))
    }
    @Test fun `a search that fails does not break the resolution`()=runTest {
        val track=Track("yandex:123","Song Name",artist="Artist Name",durationMs=200_000,source="yandex",sourceId="123")
        val found=ResolutionIdentity.findFallback(track,emptyList(),5_000,3_000){throw SourceFailure("сеть недоступна")}
        assertNull(found)
    }
    @Test fun `a supplied candidate is admitted without a search`()=runTest {
        val track=Track("yandex:123","Song Name",artist="Artist Name",durationMs=200_000,source="yandex",sourceId="123")
        val candidate=Track("youtube:abcdefghijk","Artist Name - Song Name",artist="Artist Name",durationMs=200_000,
            source="youtube",sourceId="abcdefghijk")
        var searched=false
        val found=ResolutionIdentity.findFallback(track,listOf(candidate),5_000,3_000){searched=true;emptyList()}
        assertEquals(candidate,found)
        assertFalse(searched)
    }
    @Test fun `the budget of the cascade is measured with a monotonic clock`() {
        // A wall clock can be stepped by an NTP correction: the step may make
        // the remaining budget jump to zero and end the cascade silently.
        val cascade=ResolutionCascade(5_000)
        assertTrue(cascade.remaining() in 1..5_000)
    }

    @Test fun `AUD-001 coordinator falls back to active YouTube search on Spotify download when SoundCloud misses`() = runTest {
        val track = Track("spotify:sp1", "Sky High", "Elektronomia", durationMs = 180_000L, source = "spotify", sourceId = "sp1")
        val ytCandidate = Track("youtube:yt123456789", "Sky High", "Elektronomia", durationMs = 180_000L,
            source = "youtube", sourceId = "yt123456789")
        val searched = mutableListOf<Pair<String, String>>()
        val coordinator = testCoordinator(
            searchTracks = { source, query ->
                searched += source to query
                if (source == "youtube") listOf(ytCandidate) else emptyList()
            },
            resolveDirect = { _, source, _ ->
                assertEquals("youtube", source)
                ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback", "audio/mp4")
            },
        )

        val stream = coordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = false,
            transfer = {},
        )
        assertEquals(listOf("soundcloud" to "Elektronomia Sky High", "soundcloud" to "Sky High",
            "youtube" to "Elektronomia Sky High"), searched)
        assertEquals("https://rr1---sn.googlevideo.com/videoplayback", stream.url)
    }

    @Test fun youtubePlaybackSearchesAlternativesWhileResolvingAndPrefersTheOriginal() = runTest {
        val original = Track("youtube:abcdefghijk", "Paint It, Black", "The Rolling Stones",
            durationMs = 202_000, source = "youtube", sourceId = "abcdefghijk")
        val other = original.copy(id = "soundcloud:42", source = "soundcloud", sourceId = "42")
        val originalStarted = CompletableDeferred<Unit>()
        val searchStarted = CompletableDeferred<Unit>()
        val mappings = mutableListOf<ProviderMapping>()
        val coordinator = testCoordinator(
            searchTracks = { source, _ ->
                if (source == "soundcloud") {
                    searchStarted.complete(Unit)
                    originalStarted.await()
                    listOf(other)
                } else emptyList()
            },
            resolveDirect = { track, source, _ ->
                if (source == "youtube") {
                    assertEquals(original.sourceId, track.sourceId)
                    originalStarted.complete(Unit)
                    searchStarted.await()
                    delay(100)
                    ResolvedStream("https://rr1.googlevideo.com/videoplayback")
                } else ResolvedStream("https://cf-media.sndcdn.com/other.mp3")
            },
            putProviderMapping = { mappings += it },
        )
        val originalStream = coordinator.resolveRemote(original)
        assertTrue(originalStream.url.contains("googlevideo.com"))
        assertTrue(mappings.isEmpty())
        val recovered = coordinator.resolveRemote(original, failedSource = "youtube")
        assertTrue(recovered.url.contains("sndcdn.com"))
        assertEquals(other.sourceId, mappings.single().sourceId)
    }

    @Test fun youtubeDownloadDefersFallbackSearchUntilAfterRefreshingTheOriginal() = runTest {
        val original = Track("youtube:abcdefghijk", "Paint It, Black", "The Rolling Stones",
            durationMs = 202_000, source = "youtube", sourceId = "abcdefghijk")
        val other = original.copy(id = "soundcloud:42", source = "soundcloud", sourceId = "42")
        val searchedBeforeFallback = mutableListOf<String>()
        var youtubeTransferFinished = false
        val transfers = mutableListOf<String>()
        var youtubeResolutions = 0
        val coordinator = testCoordinator(
            searchTracks = { source, _ ->
                if (!youtubeTransferFinished) searchedBeforeFallback += source
                if (source == "soundcloud") listOf(other) else emptyList()
            },
            resolveDirect = { track, source, _ ->
                assertEquals("youtube", source)
                assertEquals(original.sourceId, track.sourceId)
                ResolvedStream("https://rr1.googlevideo.com/videoplayback?sig=${++youtubeResolutions}")
            },
            resolveSoundCloudRenditions = { _, _ ->
                listOf(SoundCloudRendition("endpoint", "audio/mpeg"))
            },
            resolveSoundCloudRendition = { ResolvedStream("https://cf-media.sndcdn.com/other.mp3") },
        )
        val download = coordinator.resolveDownload(original, { false }, false, hasTransferProgress = { true }) {
            transfers += it.url
            if (it.url.contains("googlevideo.com")) {
                if (youtubeResolutions >= 2) youtubeTransferFinished = true
                throw MediaAccessFailure(403)
            }
        }
        assertTrue("Fallback searches must not run eagerly before direct YouTube fails", searchedBeforeFallback.isEmpty())
        assertEquals("https://cf-media.sndcdn.com/other.mp3", download.url)
        assertEquals(2, youtubeResolutions)
        assertEquals(listOf("https://rr1.googlevideo.com/videoplayback?sig=1",
            "https://rr1.googlevideo.com/videoplayback?sig=2", download.url), transfers)
    }

    @Test fun slowYouTubeCanStillFinishWhenNoAlternativeIsAvailable() = runTest {
        val original = Track("youtube:abcdefghijk", "Paint It, Black", "The Rolling Stones",
            durationMs = 202_000, source = "youtube", sourceId = "abcdefghijk")
        val coordinator = testCoordinator(
            searchTracks = { _, _ -> emptyList() },
            resolveDirect = { _, _, _ ->
                delay(9_000)
                ResolvedStream("https://rr1.googlevideo.com/videoplayback")
            },
        )
        assertTrue(coordinator.resolveRemote(original).url.contains("googlevideo.com"))
    }

    @Test fun `AUD-002 and AUD-008 warm YouTube StreamCache is reused before cold SoundCloud and invalidated on 403`() = runTest {
        val track = Track("youtube:yt123456789", "Sky High", "Elektronomia", durationMs = 180_000L,
            source = "youtube", sourceId = "yt123456789")
        val searchedSources = mutableListOf<String>()
        var invalidatedKey: String? = null
        val staleUrl = "https://rr1---sn.googlevideo.com/stale"
        val freshUrl = "https://rr1---sn.googlevideo.com/fresh"
        var cached: ResolvedStream? = ResolvedStream(staleUrl, "audio/mp4")
        val savedMappings = mutableListOf<ProviderMapping>()

        // 1. AUD-008: valid warm cache succeeds without touching SoundCloud search.
        val warmCoordinator = testCoordinator(
            searchTracks = { source, _ -> searchedSources += source; emptyList() },
            freshStream = { cached },
            invalidateStream = { invalidatedKey = it },
        )
        val reused = warmCoordinator.resolveDownload(track, canTryNext = { true }, rememberFallback = true, transfer = {})
        assertEquals(staleUrl, reused.url)
        assertTrue("Warm StreamCache must be checked before cold SoundCloud search", searchedSources.isEmpty())

        // 2. AUD-002 + AUD-001: when cached YouTube transfer fails with 403, StreamCache is invalidated and active YouTube fallback recovers.
        val recoveryCoordinator = testCoordinator(
            searchTracks = { source, _ -> searchedSources += source; emptyList() },
            resolveDirect = { _, _, _ -> ResolvedStream(freshUrl, "audio/mp4") },
            freshStream = { cached },
            invalidateStream = { key -> invalidatedKey = key; cached = null },
            putProviderMapping = { savedMappings += it },
        )
        val recovered = recoveryCoordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = true,
            transfer = { stream ->
                if (stream.url == staleUrl) throw SourceFailure("Forbidden", 403)
            },
        )
        assertNotNull(invalidatedKey)
        assertEquals(freshUrl, recovered.url)
        assertTrue(savedMappings.isEmpty())

        // InvalidDownloadedAudio also invalidates stale YouTube cache.
        var badInvalidated = false
        val badCoordinator = testCoordinator(
            resolveDirect = { _, _, _ -> ResolvedStream(freshUrl, "audio/mp4") },
            freshStream = { ResolvedStream(staleUrl, "audio/mp4") },
            invalidateStream = { badInvalidated = true },
        )
        val afterInvalidAudio = badCoordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = false,
            transfer = { stream ->
                if (stream.url == staleUrl) throw InvalidDownloadedAudio("Truncated audio")
            },
        )
        assertTrue(badInvalidated)
        assertEquals(freshUrl, afterInvalidAudio.url)
    }

    @Test fun `AUD-011 cold SoundCloud scrape receives 18s budget across fallback playback and download`() = runTest {
        val catalog = Track("spotify:sp2", "Ocean", "Mirea", durationMs = 180_000L, source = "spotify", sourceId = "sp2")
        val scHit = Track("soundcloud:42", "Ocean", "Mirea", durationMs = 180_000L, source = "soundcloud", sourceId = "42")
        var clock = 10_000L
        val coordinator = testCoordinator(
            soundCloudNeedsClientId = { true },
            searchTracks = { source, _ ->
                if (source == "soundcloud") {
                    delay(7_000L) // exceeds old 4-5s timeout, succeeds under AUD-011 13s/18s cold budget
                    listOf(scHit)
                } else emptyList()
            },
            resolveSoundCloudRenditions = { _, _ ->
                delay(6_000L) // succeeds under 18s cold rendition budget
                listOf(SoundCloudRendition("https://api-v2.soundcloud.com/media/1", "audio/mpeg"))
            },
            resolveSoundCloudRendition = { ResolvedStream("https://cf-media.sndcdn.com/audio.mp3", "audio/mpeg") },
            resolveDirect = { _, source, _ ->
                assertEquals("soundcloud", source)
                ResolvedStream("https://cf-media.sndcdn.com/audio.mp3", "audio/mpeg")
            },
            cascadeFactory = { budget -> ResolutionCascade(budget, now = { clock }) },
        )

        val playbackStream = coordinator.resolveRemote(catalog, budgetMillis = 20_000L)
        assertEquals("https://cf-media.sndcdn.com/audio.mp3", playbackStream.url)

        val downloadStream = coordinator.resolveDownload(catalog, canTryNext = { true }, rememberFallback = false, transfer = {})
        assertEquals("https://cf-media.sndcdn.com/audio.mp3", downloadStream.url)
    }

    @Test fun `AUD-013 expired SoundCloud signed url after transfer progress refreshes the same rendition once`() = runTest {
        val scTrack = Track("soundcloud:99", "Midnight", "Artist", durationMs = 180_000L, source = "soundcloud", sourceId = "99")
        val rendition = SoundCloudRendition("https://api-v2.soundcloud.com/media/hq", "audio/mpeg")
        val expiredUrl = "https://cf-media.sndcdn.com/expired.mp3"
        val refreshedUrl = "https://cf-media.sndcdn.com/refreshed.mp3"
        var resolveCalls = 0
        val seenUrls = mutableListOf<String>()

        val coordinator = testCoordinator(
            resolveSoundCloudRenditions = { _, _ -> listOf(rendition) },
            resolveSoundCloudRendition = { req ->
                assertEquals(rendition, req)
                resolveCalls++
                if (resolveCalls == 1) ResolvedStream(expiredUrl, "audio/mpeg")
                else ResolvedStream(refreshedUrl, "audio/mpeg")
            },
        )
        val result = coordinator.resolveDownload(
            track = scTrack,
            canTryNext = { true },
            rememberFallback = false,
            hasTransferProgress = { true },
            transfer = { stream ->
                seenUrls += stream.url
                if (stream.url == expiredUrl) throw SourceFailure("Expired", 403)
            },
        )
        assertEquals(2, resolveCalls)
        assertEquals(listOf(expiredUrl, refreshedUrl), seenUrls)
        assertEquals(refreshedUrl, result.url)
    }

    @Test fun `AUD-031 yandex download retries secondary bitrate before leaving Yandex`() = runTest {
        val track = Track("yandex:42", "Ветер", "Кино", durationMs = 180_000L, source = "yandex", sourceId = "42")
        val variant320 = YandexDownloadVariant("https://storage.mds.yandex.net/info320", 320)
        val variant192 = YandexDownloadVariant("https://storage.mds.yandex.net/info192", 192)
        val tried = mutableListOf<Int>()
        var soundCloudCalled = false

        val coordinator = testCoordinator(
            searchTracks = { _, _ -> soundCloudCalled = true; emptyList() },
            resolveYandexPlan = { YandexCatalog.ResolutionPlan(180_000L, listOf(variant320, variant192)) },
            resolveYandexVariant = { variant, _ ->
                tried += variant.bitrate
                ResolvedStream("https://storage.mds.yandex.net/${variant.bitrate}.mp3", "audio/mpeg")
            },
        )
        val result = coordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = false,
            transfer = { stream ->
                if (stream.url.contains("320.mp3")) throw IOException("320 transfer failed")
            },
        )
        assertEquals(listOf(320, 192), tried)
        assertFalse("Secondary Yandex bitrate must succeed before falling back to SoundCloud", soundCloudCalled)
        assertTrue(result.url.contains("192.mp3"))
    }

    @Test fun `AUD-026 recordingQueries prefers clean title without video tags before raw fallback`() {
        val decorated = Track("youtube:yt1", "Sky High (Official Audio) [NCS Release]", "Elektronomia",
            source = "youtube", sourceId = "yt1")
        assertEquals(
            listOf(
                "Elektronomia Sky High",
                "Sky High",
                "Elektronomia Sky High (Official Audio) [NCS Release]",
                "Sky High (Official Audio) [NCS Release]",
            ),
            StreamResolutionCoordinator.recordingQueries(decorated),
        )
    }

    @Test fun waveAdmissionFallsBackWhenTheFirstResolvedUrlCannotBeOpened() = runTest {
        val original = Track("spotify:catalogue", "Song Name", "Artist Name", durationMs = 180_000,
            source = "spotify", sourceId = "catalogue")
        val youtube = original.copy(id = "youtube:abcdefghijk", source = "youtube", sourceId = "abcdefghijk")
        val fallback = original.copy(id = "soundcloud:123", source = "soundcloud", sourceId = "123")
        val fetched = mutableListOf<String>()
        val checked = mutableListOf<String>()
        val coordinator = testCoordinator(
            searchTracks = { source, _ -> if (source == "soundcloud") listOf(fallback) else listOf(youtube) },
            resolveDirect = { _, source, _ ->
                fetched += source
                if (source == "youtube") ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback")
                else ResolvedStream("https://cf-media.sndcdn.com/fallback.mp3")
            },
        )
        val audio = coordinator.resolveRemote(original, allowedAudioSources = setOf("youtube", "soundcloud"),
            rememberFallback = false, acceptStream = { stream ->
                checked += stream.url
                !stream.url.contains("googlevideo.com")
            })
        assertEquals(listOf("youtube", "soundcloud"), fetched)
        assertEquals(2, checked.size)
        assertEquals("https://cf-media.sndcdn.com/fallback.mp3", audio.url)
        fetched.clear()
        coordinator.resolveRemote(original, allowedAudioSources = setOf("soundcloud"))
        assertEquals(listOf("soundcloud"), fetched)
    }

    @Test fun searchAlternativesAreResolvedWithoutAnotherCatalogueRequestAndOnlyAfterIdentityCheck() = runTest {
        val catalogue = Track("deezer:1", "Blue Hour", "Aurora", durationMs = 180_000L, source = "deezer", sourceId = "1")
        val original = Track("soundcloud:2", "Blue Hour", "Aurora", durationMs = 180_000L, source = "soundcloud", sourceId = "2")
        val cover = Track("youtube:3", "Blue Hour (Cover)", "Another Artist", durationMs = 180_000L, source = "youtube", sourceId = "3")
        val attempts = mutableListOf<String>()
        val confirmed = mutableListOf<Track>()
        var mappings = 0
        val coordinator = testCoordinator(
            searchTracks = { _, _ -> error("already supplied by search") },
            resolveDirect = { track, _, _ ->
                attempts += track.id
                ResolvedStream("https://cf-media.sndcdn.com/fallback.mp3")
            },
            putProviderMapping = { mappings++ },
        )
        val stream = coordinator.resolveRemote(
            catalogue,
            rememberFallback = false,
            preferredCandidates = listOf(cover, original),
            allowedAudioSources = setOf("soundcloud"),
            acceptStream = { true },
            onVerifiedFallback = { confirmed += it },
        )
        assertEquals("https://cf-media.sndcdn.com/fallback.mp3", stream.url)
        assertEquals(listOf(original.id), attempts)
        assertEquals(listOf(original), confirmed)
        assertEquals(0, mappings)
    }

    @Test fun `a missing fallback file does not hide a later temporary YouTube error`() = runTest {
        val track = Track("spotify:abc", "Midnight", "Artist", durationMs = 180_000, source = "spotify", sourceId = "abc")
        val soundCloud = track.copy(id = "soundcloud:42", source = "soundcloud", sourceId = "42")
        val youtube = track.copy(id = "youtube:abcdefghijk", source = "youtube", sourceId = "abcdefghijk")
        val coordinator = testCoordinator(
            searchTracks = { source, _ -> if (source == "soundcloud") listOf(soundCloud) else listOf(youtube) },
            resolveSoundCloudRenditions = { _, _ -> listOf(SoundCloudRendition("endpoint", "audio/mpeg")) },
            resolveSoundCloudRendition = { ResolvedStream("https://cf-media.sndcdn.com/gone.mp3") },
            resolveDirect = { _, _, _ -> throw SourceConnectionFailure("Timed out", IOException()) },
        )
        val failure = runCatching {
            coordinator.resolveDownload(track, { canTryAnotherDownloadCandidate(it) }, false) {
                throw SourceFailure("Gone", 404)
            }
        }.exceptionOrNull()!!
        assertTrue(downloadRetry(failure, 0, mediaResponseStatus(failure)))
    }

    @Test fun `wrapped access failure refreshes the same rendition after progress`() = runTest {
        val track = Track("soundcloud:42", "Midnight", "Artist", source = "soundcloud", sourceId = "42")
        var refreshes = 0
        val coordinator = testCoordinator(
            resolveSoundCloudRenditions = { _, _ -> listOf(SoundCloudRendition("endpoint", "audio/mpeg")) },
            resolveSoundCloudRendition = { ResolvedStream("https://cf-media.sndcdn.com/${++refreshes}.mp3") },
        )
        val stream = coordinator.resolveDownload(track, { canTryAnotherDownloadCandidate(it, true) },
            false, hasTransferProgress = { true }) {
            if (refreshes == 1) throw IOException("Media3", java.util.concurrent.ExecutionException(MediaAccessFailure(403)))
        }
        assertEquals(2, refreshes)
        assertTrue(stream.url.endsWith("/2.mp3"))
    }

    @Test fun `cooldowns remain independent across download attempts`() = runTest {
        val track = Track("spotify:abc", "Midnight", "Artist", source = "spotify", sourceId = "abc")
        val youtube = track.copy(id = "youtube:abcdefghijk", source = "youtube", sourceId = "abcdefghijk")
        val cooldown = DownloadOriginCooldown()
        var time = 10_000L
        var soundCloudRequests = 0
        var youtubeRequests = 0
        var youtubeAvailable = false
        fun coordinator() = testCoordinator(
            searchTracks = { source, _ ->
                if (source == "soundcloud") {
                    soundCloudRequests++
                    throw SourceFailure("Limited", 429, "120")
                }
                listOf(youtube)
            },
            resolveDirect = { _, _, _ ->
                youtubeRequests++
                if (!youtubeAvailable) throw SourceFailure("Limited", 429, "10")
                ResolvedStream("https://rr1.googlevideo.com/videoplayback")
            },
            downloadCooldown = cooldown,
            now = { time },
        )
        val first = runCatching { coordinator().resolveDownload(track, { false }, false) {} }.exceptionOrNull()!!
        assertEquals("120", mediaRetryAfter(first, mediaResponseStatus(first)))
        time += 5_000
        val second = runCatching { coordinator().resolveDownload(track, { false }, false) {} }.exceptionOrNull()!!
        assertEquals("115", mediaRetryAfter(second, mediaResponseStatus(second)))
        assertEquals(1, soundCloudRequests)
        assertEquals(1, youtubeRequests)
        time += 6_000
        youtubeAvailable = true
        val result = coordinator().resolveDownload(track, { false }, false) {}
        assertTrue(result.url.contains("googlevideo.com"))
        assertEquals(1, soundCloudRequests)
        assertEquals(2, youtubeRequests)
    }

    @Test fun `locally expired stream triggers refresh via 401 status`() = runTest {
        val time = 100_000L
        val track = Track("soundcloud:42", "Midnight", "Artist", source = "soundcloud", sourceId = "42")
        var calls = 0
        val coordinator = testCoordinator(
            resolveSoundCloudRenditions = { _, _ -> listOf(SoundCloudRendition("endpoint", "audio/mpeg")) },
            resolveSoundCloudRendition = {
                calls++
                if (calls == 1) ResolvedStream("https://cf-media.sndcdn.com/stale.mp3", expiresAt = time + 1_000L)
                else ResolvedStream("https://cf-media.sndcdn.com/fresh.mp3", expiresAt = time + 600_000L)
            },
            now = { time },
        )
        val transferred = mutableListOf<String>()
        val result = coordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = false,
            hasTransferProgress = { true },
            transfer = { transferred += it.url },
        )
        assertEquals(2, calls)
        assertEquals(listOf("https://cf-media.sndcdn.com/fresh.mp3"), transferred)
        assertEquals("https://cf-media.sndcdn.com/fresh.mp3", result.url)
    }

    @Test fun `high20 spotify warm youtube 403 refreshes via mapping or falls through to matched youtube`() = runTest {
        val spotifyTrack = Track("spotify:abc", "Midnight", "Artist", durationMs = 180_000L, source = "spotify", sourceId = "abc")
        val ytCandidate = Track("youtube:abcdefghijk", "Artist - Midnight", "Artist", durationMs = 180_000L, source = "youtube", sourceId = "abcdefghijk")
        val staleUrl = "https://rr1---sn-old.googlevideo.com/videoplayback?id=1"
        val refreshedUrl = "https://rr2---sn-new.googlevideo.com/videoplayback?id=1"

        // Case 1: mapping exists -> refresh() resolves mapped YouTube candidate.
        var directCalls = 0
        val withMapping = testCoordinator(
            freshStream = { ResolvedStream(staleUrl, "audio/mp4") },
            providerMappings = {
                listOf(ProviderMapping("spotify:abc", "youtube", "abcdefghijk", ytCandidate.title, ytCandidate.artist, "", ytCandidate.durationMs))
            },
            resolveDirect = { track, source, _ ->
                directCalls++
                assertEquals("youtube", source)
                assertEquals(ytCandidate.id, track.id)
                ResolvedStream(refreshedUrl, "audio/mp4")
            },
        )
        val result1 = withMapping.resolveDownload(
            track = spotifyTrack,
            canTryNext = { false },
            rememberFallback = false,
            hasTransferProgress = { true },
            transfer = { stream -> if (stream.url == staleUrl) throw MediaAccessFailure(403) },
        )
        assertEquals(refreshedUrl, result1.url)
        assertEquals(1, directCalls)

        // Case 2: mapping absent -> does not abort with 403, falls through to tryMatchedSource("youtube").
        var searchedYoutube = false
        val withoutMapping = testCoordinator(
            freshStream = { ResolvedStream(staleUrl, "audio/mp4") },
            searchTracks = { source, _ ->
                if (source == "youtube") { searchedYoutube = true; listOf(ytCandidate) } else emptyList()
            },
            resolveDirect = { _, source, _ ->
                if (source == "youtube") ResolvedStream(refreshedUrl, "audio/mp4")
                else throw SourceFailure("Unavailable")
            },
        )
        val result2 = withoutMapping.resolveDownload(
            track = spotifyTrack,
            canTryNext = { false },
            rememberFallback = false,
            hasTransferProgress = { true },
            transfer = { stream -> if (stream.url == staleUrl) throw MediaAccessFailure(403) },
        )
        assertTrue(searchedYoutube)
        assertEquals(refreshedUrl, result2.url)
    }

    @Test fun `med09 youtube download does not eagerly search fallbacks when direct youtube succeeds`() = runTest {
        val ytTrack = Track("youtube:abcdefghijk", "Midnight", "Artist", durationMs = 180_000L, source = "youtube", sourceId = "abcdefghijk")
        var fallbackSearches = 0
        val coordinator = testCoordinator(
            searchTracks = { _, _ -> fallbackSearches++; emptyList() },
            resolveDirect = { _, _, _ -> ResolvedStream("https://rr1---sn-ok.googlevideo.com/videoplayback?id=1", "audio/mp4") },
        )
        val result = coordinator.resolveDownload(ytTrack, { true }, rememberFallback = false) {}
        assertTrue(result.url.contains("googlevideo.com"))
        assertEquals(0, fallbackSearches)
    }

    @Test fun `A-03 cascade prefers transient fallback failure and budget exhaustion over primary 404`() = runTest {
        val cascade1 = ResolutionCascade(5_000)
        val transientFailure = runCatching {
            cascade1.resolve(listOf(
                { _ -> throw SourceFailure("Not found", 404) },
                { _ -> throw SourceConnectionFailure("Timed out", IOException("timeout")) },
            ))
        }.exceptionOrNull()!!
        assertTrue(transientFailure is SourceConnectionFailure)
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(transientFailure, offline = false))

        var clock = 1_000L
        val cascade2 = ResolutionCascade(1_000, now = { clock })
        val exhaustedFailure = runCatching {
            cascade2.resolve(listOf(
                { _ -> clock += 1_500L; throw SourceFailure("Gone", 410) },
                { _ -> "fallback-never-reached" },
            ))
        }.exceptionOrNull()!!
        assertTrue(exhaustedFailure is SourceConnectionFailure)
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(exhaustedFailure, offline = false))
    }

    @Test fun `A-03 yandex 403 and youtube parallel transient fallback are never classified unavailable`() = runTest {
        val yandexTrack = Track("yandex:42", "Song", "Artist", durationMs = 180_000L, source = "yandex", sourceId = "42")
        val yandexCatalogItem = CatalogTrack("yandex-public", "42", "Song", listOf("Artist"), "", 180_000L)
        val yandexCoordinator = testCoordinator(
            resolveDirect = { _, _, _ -> throw SourceFailure("Forbidden", 403) },
            searchTracks = { _, _ -> emptyList() },
        )
        val yandexError = runCatching {
            yandexCoordinator.prepareYandexCatalogTrack(yandexCatalogItem, yandexTrack)
        }.exceptionOrNull()!!
        assertEquals(403, (yandexError as SourceFailure).httpCode)
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(yandexError, offline = false))

        val ytTrack = Track("youtube:abcdefghijk", "Song", "Artist", durationMs = 180_000L, source = "youtube", sourceId = "abcdefghijk")
        val ytCoordinator = testCoordinator(
            resolveDirect = { _, source, _ ->
                if (source == "youtube") throw SourceFailure("Removed", 404)
                else throw SourceFailure("Rate limited", 429)
            },
            searchTracks = { source, _ ->
                if (source == "soundcloud") throw SourceConnectionFailure("SC timeout", IOException())
                else emptyList()
            },
        )
        val ytError = runCatching { ytCoordinator.resolveRemote(ytTrack) }.exceptionOrNull()!!
        assertEquals(TrackAvailability.UNKNOWN, classifyAvailabilityFailure(ytError, offline = false))
    }

    @Test fun deezerFallbackReachesLMusicWhenYouTubeUnavailableAndSoundCloudMisses() = runTest {
        val deezer = Track("deezer:4192763552", "Весь этот мир", "NEMIGA", durationMs = 145_000L,
            source = "deezer", sourceId = "4192763552")
        val ytCandidate = Track("youtube:abtIF-KugVo", "Весь этот мир", "NEMIGA, Дорогой Дневник", durationMs = 146_000L,
            source = "youtube", sourceId = "abtIF-KugVo")
        val lmusicCandidate = Track("lmusic:467822", "Весь этот мир", "NEMIGA, Дорогой Дневник", durationMs = 0L,
            source = "lmusic", sourceId = "467822")
        val searched = mutableListOf<String>()
        val coordinator = testCoordinator(
            searchTracks = { source, _ ->
                searched += source
                when (source) {
                    "youtube" -> listOf(ytCandidate)
                    "soundcloud" -> emptyList()
                    "lmusic" -> listOf(lmusicCandidate)
                    else -> emptyList()
                }
            },
            resolveDirect = { _, source, _ ->
                if (source == "youtube") throw YouTubeGuestAudioUnavailable()
                ResolvedStream("https://lmusic.kz/api/stream/467822", "audio/mpeg")
            },
        )

        val resolved = coordinator.resolveRemote(deezer, rememberFallback = false)
        assertEquals("https://lmusic.kz/api/stream/467822", resolved.url)
        assertTrue("Expected lmusic fallback search, saw $searched", "lmusic" in searched)
    }

    @Test fun recordingQueriesIncludesPrimaryArtistForCollaboratorTracks() {
        val collab = Track("youtube:abtIF-KugVo", "Весь этот мир", "NEMIGA, Дорогой Дневник",
            source = "youtube", sourceId = "abtIF-KugVo")
        assertEquals(
            listOf(
                "NEMIGA, Дорогой Дневник Весь этот мир",
                "NEMIGA Весь этот мир",
                "Весь этот мир",
            ),
            StreamResolutionCoordinator.recordingQueries(collab),
        )
    }

    private fun testCoordinator(
        isOffline: suspend () -> Boolean = { false },
        currentQuality: suspend () -> String = { "high" },
        yandexScope: suspend () -> String = { "yandex:guest:0" },
        soundCloudNeedsClientId: suspend () -> Boolean = { false },
        searchTracks: suspend (String, String) -> List<Track> = { _, _ -> emptyList() },
        resolveDirect: suspend (Track, String, String) -> ResolvedStream = { _, _, _ ->
            throw SourceFailure("Unavailable")
        },
        resolveSoundCloudRenditions: suspend (Track, String) -> List<SoundCloudRendition> = { _, _ -> emptyList() },
        resolveSoundCloudRendition: suspend (SoundCloudRendition) -> ResolvedStream = {
            throw SourceFailure("Unavailable")
        },
        providerMappings: suspend (String) -> List<ProviderMapping> = { emptyList() },
        putProviderMapping: suspend (ProviderMapping) -> Unit = {},
        deleteProviderMapping: suspend (String, String, String) -> Unit = { _, _, _ -> },
        freshStream: suspend (String) -> ResolvedStream? = { null },
        invalidateStream: suspend (String) -> Unit = {},
        resolveYandexPlan: (suspend (Track) -> YandexCatalog.ResolutionPlan)? = null,
        resolveYandexVariant: (suspend (YandexDownloadVariant, Long) -> ResolvedStream)? = null,
        cascadeFactory: (Long) -> ResolutionCascade = { ResolutionCascade(it) },
        downloadCooldown: DownloadOriginCooldown = DownloadOriginCooldown(),
        now: () -> Long = System::currentTimeMillis,
    ): StreamResolutionCoordinator = StreamResolutionCoordinator(
        isOffline = isOffline,
        currentQuality = currentQuality,
        yandexScope = yandexScope,
        soundCloudNeedsClientId = soundCloudNeedsClientId,
        searchTracks = searchTracks,
        resolveDirect = resolveDirect,
        resolveSoundCloudRenditions = resolveSoundCloudRenditions,
        resolveSoundCloudRendition = resolveSoundCloudRendition,
        providerMappings = providerMappings,
        putProviderMapping = putProviderMapping,
        deleteProviderMapping = deleteProviderMapping,
        freshStream = freshStream,
        invalidateStream = invalidateStream,
        resolveYandexPlan = resolveYandexPlan,
        resolveYandexVariant = resolveYandexVariant,
        cascadeFactory = cascadeFactory,
        downloadCooldown = downloadCooldown,
        now = now,
    )
}
