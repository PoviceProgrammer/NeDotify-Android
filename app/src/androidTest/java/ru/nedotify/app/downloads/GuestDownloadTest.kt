package ru.nedotify.app.downloads

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.nedotify.app.data.*
import ru.nedotify.app.testing.FixtureStorageContext
import java.nio.file.Files
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class GuestDownloadTest {
    private val skyHigh = Track("youtube:TW9d8vYrVFQ", "Sky High", "Elektronomia",
        durationMs = 236_000, source = "youtube", sourceId = "TW9d8vYrVFQ")
    private val violet = Track("youtube:jioq9wc57fE", "Violet", "Connor Price, Killa",
        durationMs = 122_000, source = "youtube", sourceId = "jioq9wc57fE")
    private val catalogueSkyHigh = skyHigh.copy(id = "spotify:sky-high", source = "spotify", sourceId = "sky-high")
    private val catalogueViolet = violet.copy(id = "spotify:violet", source = "spotify", sourceId = "violet")

    @Test fun guestPlaybackFindsTheSoundCloudRecordingWithTheFeaturedArtistInItsTitle() = runBlocking {
        val network = fakeNetwork("Violet", AtomicInteger(), overrideReply = { request ->
            if (request.url.encodedPath == "/search/tracks") 200 to
                """{"collection":[{"id":42,"streamable":true,"title":"Violet (feat. Killa)","duration":122926,"publisher_metadata":{"artist":"Connor Price, Killa"}}]}"""
            else null
        })
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(catalogueViolet), catalogueViolet.id)
            assertEquals("https://cf-media.sndcdn.com/fixture.mp3", repository.resolve(catalogueViolet).url)
            assertEquals("42", repository.dao.providerMappings(catalogueViolet.id).single().sourceId)
        }
    }

    @Test fun unavailableYouTubeAudioUsesSavedMatchingSoundCloudRecording() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val soundCloudCalls = AtomicInteger()
        val network = fakeNetwork("Elektronomia - Sky High [NCS Release]", youtubeCalls) { request ->
            if (request.url.host.contains("soundcloud")) soundCloudCalls.incrementAndGet()
            null
        }
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(skyHigh), skyHigh.id)
            repository.dao.putProviderMapping(ProviderMapping(skyHigh.id, "soundcloud", "42",
                skyHigh.title, skyHigh.artist, skyHigh.album, skyHigh.durationMs))
            assertTrue(MediaUrlPolicy.accepts("soundcloud", repository.resolve(skyHigh).url))
            assertEquals(1, youtubeCalls.get())
            assertTrue(soundCloudCalls.get() > 0)
        }
    }

    @Test fun anUnresponsiveYouTubePlayerLeavesTimeForPlaybackFromSoundCloud() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val releaseYouTube = CountDownLatch(1)
        val network = fakeNetwork("Sky High", youtubeCalls, releaseYouTube = releaseYouTube)
        try {
            withRepository(network) { repository, _ ->
                repository.preparePlayback(listOf(catalogueSkyHigh), catalogueSkyHigh.id)
                assertEquals("https://cf-media.sndcdn.com/fixture.mp3", repository.resolve(catalogueSkyHigh).url)
                assertTrue(youtubeCalls.get() in 1..2)
            }
        } finally {
            releaseYouTube.countDown()
        }
    }

    @Test fun savedSoundCloudMatchCanPlayHlsWithoutFormatMetadata() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Sky High (Remix)", youtubeCalls, soundCloudProtocol = "hls")
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(catalogueSkyHigh), catalogueSkyHigh.id)
            repository.dao.putProviderMapping(ProviderMapping(catalogueSkyHigh.id, "soundcloud", "42",
                catalogueSkyHigh.title, catalogueSkyHigh.artist, catalogueSkyHigh.album, catalogueSkyHigh.durationMs))
            val stream = repository.resolve(catalogueSkyHigh)
            assertTrue(MediaUrlPolicy.accepts("soundcloud", stream.url))
            assertEquals("application/x-mpegURL", stream.mimeType)
        }
    }

    @Test fun playbackAutomaticallyTriesTheTitleWhenTheFullQueryOnlyFindsARemix() = runBlocking {
        val network = fakeNetwork("Sky High", AtomicInteger(), matchingQuery = "Sky High")
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(catalogueSkyHigh), catalogueSkyHigh.id)
            assertEquals("https://cf-media.sndcdn.com/fixture.mp3", repository.resolve(catalogueSkyHigh).url)
        }
    }

    @Test fun aRemixDoesNotReplaceTheUnavailableYouTubeTrack() = runBlocking {
        val failure = runCatching {
            withRepository(fakeNetwork("Sky High (Remix)", AtomicInteger())) { repository, _ ->
                repository.preparePlayback(listOf(skyHigh), skyHigh.id)
                repository.resolve(skyHigh)
            }
        }.exceptionOrNull()
        assertTrue(failure is YouTubeGuestAudioUnavailable)
        assertEquals("YouTube не предоставил доступное аудио", failure?.message)
    }

    @Test fun liveYouTubeRecordingCanPlayFromYouTubeWithoutAnAccount() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGuestPlayback") == "true")
        verifyGuestPlayback(skyHigh)
    }

    @Test fun liveVioletCanPlayFromYouTubeWithoutAnAccount() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveViolet") == "true")
        verifyGuestPlayback(violet)
    }

    @Test fun livePaintItBlackOnYouTubeMusic() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePaintItBlack") == "true")
        val seekMs = InstrumentationRegistry.getArguments().getString("livePaintItBlackSeekMs")?.toLongOrNull()
        for ((id, duration) in listOf("2zWUlVbtHHc" to 224_000L, "170sceOWWXc" to 202_000L)) {
            verifyGuestPlayback(Track("youtube:$id", "Paint It, Black", "The Rolling Stones",
                durationMs = duration, source = "youtube", sourceId = id), seekMs)
        }
    }

    private suspend fun verifyGuestPlayback(track: Track, seekMs: Long? = null) {
        val network = MusicNetwork()
        withRepository(network) { repository, context ->
            repository.preparePlayback(listOf(track), track.id)
            val stream = repository.resolve(track)
            assertTrue(MediaUrlPolicy.accepts("youtube", stream.url))
            withContext(Dispatchers.Main) {
                val factory = DefaultMediaSourceFactory(OkHttpDataSource.Factory(network.playbackHttp))
                val player = ExoPlayer.Builder(context).setMediaSourceFactory(factory).build()
                try {
                    player.volume = 0f
                    player.setMediaItem(MediaItem.Builder().setUri(stream.url).setMimeType(stream.mimeType).build())
                    player.prepare()
                    player.play()
                    withTimeout(20_000) {
                        while (player.currentPosition < 1_000) {
                            player.playerError?.let { error("Media3 error: ${it.errorCodeName}") }
                            delay(50)
                        }
                    }
                    assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                    println("YouTube playback advanced: ${track.sourceId} ${player.currentPosition} ms")
                    if (seekMs != null) {
                        player.seekTo(seekMs)
                        withTimeout(20_000) {
                            while (player.currentPosition < seekMs + 1_000L) {
                                player.playerError?.let { error("Media3 seek error: ${it.errorCodeName}") }
                                delay(50)
                            }
                        }
                        println("YouTube playback after seek: ${track.sourceId} ${player.currentPosition} ms")
                    }
                } finally {
                    player.release()
                }
            }
        }
    }

    @Test fun equivalentRecordingDownloadsWithoutRequestingTheYouTubePlayer() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val reply = fakeNetwork("Elektronomia - Sky High [NCS Release]", youtubeCalls)
        val stream = withRepository(reply) { repository, _ -> repository.resolveForDownload(catalogueSkyHigh) }
        assertTrue(MediaUrlPolicy.accepts("soundcloud", stream.url))
        assertEquals(0, youtubeCalls.get())
    }

    @Test fun aSecondMatchingRecordingCanBeDownloadedWhenTheTopMatchIsUnavailable() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Sky High", youtubeCalls, firstCandidateUnavailable = true)
        val stream = withRepository(network) { repository, _ -> repository.resolveForDownload(catalogueSkyHigh) }
        assertEquals("https://cf-media.sndcdn.com/second.mp3", stream.url)
        assertEquals(0, youtubeCalls.get())
    }

    @Test fun progressiveResolutionFailureKeepsTheWorkingHlsRendition() = runBlocking {
        val network = fakeNetwork("Sky High", AtomicInteger()) { request ->
            when (request.url.encodedPath) {
                "/tracks/42" -> 200 to twoSoundCloudRenditions
                "/audio" -> 404 to "{}"
                "/hls" -> 200 to hlsUrlResponse
                else -> null
            }
        }
        withRepository(network) { repository, _ ->
            val stream = repository.resolveForDownload(catalogueSkyHigh)
            assertEquals("application/x-mpegURL", stream.mimeType)
            assertEquals("https://cf-media.sndcdn.com/fixture.m3u8", stream.url)
        }
    }

    @Test fun transferFailuresTryOtherRenditionsAndMatchesBeforeRememberingTheValidatedRecording() = runBlocking {
        val network = fakeNetwork("Sky High", AtomicInteger()) { request ->
            when (request.url.encodedPath) {
                "/search/tracks" -> 200 to """{"collection":[${soundCloudMatch("42")},${soundCloudMatch("43")}]}"""
                "/tracks/42" -> 200 to twoSoundCloudRenditions
                "/hls" -> 200 to hlsUrlResponse
                else -> null
            }
        }
        withRepository(network) { repository, _ ->
            repository.prepareDownload(catalogueSkyHigh)
            repository.dao.putProviderMapping(ProviderMapping(catalogueSkyHigh.id, "soundcloud", "42",
                catalogueSkyHigh.title, catalogueSkyHigh.artist, catalogueSkyHigh.album, catalogueSkyHigh.durationMs))
            val attempted = mutableListOf<String>()
            val result = repository.downloadWithCandidates(catalogueSkyHigh, { it is MediaAccessFailure || it is InvalidDownloadedAudio }) {
                attempted += it.url
                when (it.url.substringAfterLast('/')) {
                    "fixture.mp3" -> throw MediaAccessFailure(403)
                    "fixture.m3u8" -> throw InvalidDownloadedAudio("Invalid HLS")
                    "second.mp3" -> assertTrue(repository.dao.providerMappings(catalogueSkyHigh.id).isEmpty())
                    else -> error("Unexpected recording")
                }
            }
            assertEquals(listOf("fixture.m3u8", "fixture.mp3", "second.mp3"),
                attempted.map { it.substringAfterLast('/') })
            assertEquals("https://cf-media.sndcdn.com/second.mp3", result.url)
            assertEquals("43", repository.dao.providerMappings(catalogueSkyHigh.id).single().sourceId)
        }
    }

    @Test fun expiredSoundCloudUrlLeavesTimeForAValidCachedYoutubeUrl() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Sky High", youtubeCalls, publicYouTubeAudio = true) { request ->
            if (request.url.encodedPath == "/audio")
                200 to """{"url":"https://cf-media.sndcdn.com/fixture.mp3?Expires=60"}"""
            else null
        }
        withRepository(network) { repository, _ ->
            repository.prepareDownload(skyHigh)
            val playing = repository.resolve(skyHigh)
            val seen = mutableListOf<ResolvedStream>()
            repository.downloadWithCandidates(skyHigh, { false }) { seen += it }
            assertEquals(listOf(playing), seen)
            assertTrue(repository.dao.providerMappings(skyHigh.id).isEmpty())
            assertEquals(1, youtubeCalls.get())
        }
    }

    @Test fun throttledSoundCloudTransferLeavesTheWarmYoutubeCandidateAvailable() = runBlocking {
        for (code in listOf(429, 503)) {
            val hlsRequests = AtomicInteger()
            val progressiveRequests = AtomicInteger()
            val network = fakeNetwork("Sky High", AtomicInteger(), publicYouTubeAudio = true) { request ->
                when (request.url.encodedPath) {
                    "/tracks/42" -> 200 to twoSoundCloudRenditions
                    "/hls" -> (200 to hlsUrlResponse).also { hlsRequests.incrementAndGet() }
                    "/audio" -> {
                        progressiveRequests.incrementAndGet()
                        null
                    }
                    else -> null
                }
            }
            withRepository(network) { repository, _ ->
                repository.prepareDownload(catalogueSkyHigh)
                val youtube = repository.resolve(catalogueSkyHigh)
                repository.dao.putProviderMapping(ProviderMapping(catalogueSkyHigh.id, "soundcloud", "42",
                    catalogueSkyHigh.title, catalogueSkyHigh.artist, catalogueSkyHigh.album, catalogueSkyHigh.durationMs))
                val origins = mutableListOf<String>()
                val result = repository.downloadWithCandidates(catalogueSkyHigh, { false }) { stream ->
                    val origin = checkNotNull(MediaUrlPolicy.sourceForHost(Uri.parse(stream.url).host.orEmpty()))
                    origins += origin
                    if (origin == "soundcloud") throw SourceFailure("Throttled", code, "120")
                }
                assertEquals(youtube, result)
                assertEquals(listOf("soundcloud", "youtube"), origins)
                assertEquals(1, hlsRequests.get())
                assertEquals(0, progressiveRequests.get())
            }
        }
    }

    @Test fun playbackRecoveryCanUseAnAlreadyMatchedRecording() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Sky High", youtubeCalls, publicYouTubeAudio = true)
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(skyHigh), skyHigh.id)
            assertTrue(MediaUrlPolicy.accepts("youtube", repository.resolve(skyHigh).url))

            val recovered = repository.recoverPlayback(skyHigh, "youtube")

            assertTrue(MediaUrlPolicy.accepts("soundcloud", recovered.url))
            assertEquals("42", repository.dao.providerMappings(skyHigh.id).single().sourceId)
        }
    }

    @Test fun titleQueryRunsAfterMatchedRecordingFromFullQueryFailsAtPlaybackAndDownload() = runBlocking {
        val requests = mutableListOf<String>()
        val network = fakeNetwork("Sky High", AtomicInteger()) { request ->
            when (request.url.encodedPath) {
                "/search/tracks" -> {
                    val query = request.url.queryParameter("q").orEmpty()
                    requests += query
                    val id = if (query == "Sky High") "43" else "42"
                    200 to """{"collection":[${soundCloudMatch(id)}]}"""
                }
                "/tracks/42" -> 404 to "{}"
                else -> null
            }
        }
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(catalogueSkyHigh), catalogueSkyHigh.id)
            assertEquals("https://cf-media.sndcdn.com/second.mp3", repository.resolve(catalogueSkyHigh).url)
            repository.dao.deleteProviderMapping(catalogueSkyHigh.id, "soundcloud", "43")
            assertEquals("https://cf-media.sndcdn.com/second.mp3", repository.resolveForDownload(catalogueSkyHigh).url)
            assertEquals(listOf("Elektronomia Sky High", "Sky High"), requests)
        }
    }

    @Test fun coldDownloadFindsPublisherArtistInAnArraySearchResponse() = runBlocking {
        val network = fakeNetwork("Sky High", AtomicInteger()) { request ->
            when (request.url.encodedPath) {
                "/assets/player.js" -> {
                    Thread.sleep(6_200)
                    200 to """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                }
                "/search/tracks" -> 200 to """[${soundCloudMatch("42", "Label", "Elektronomia")}]"""
                else -> null
            }
        }
        withRepository(network) { repository, _ ->
            assertEquals("https://cf-media.sndcdn.com/fixture.mp3", repository.resolveForDownload(catalogueSkyHigh).url)
        }
    }

    @Test fun downloadEnqueueRefreshesRoomMetadataAndPreservesLibraryState() = runBlocking {
        withRepository(MusicNetwork()) { repository, _ ->
            val stale = skyHigh.copy(title = "Stale", artist = "Old", durationMs = 1, favorite = true, addedAt = 75,
                importedPlayCount = 12)
            repository.dao.put(stale)
            repository.prepareDownload(skyHigh)
            assertEquals(skyHigh.copy(favorite = true, addedAt = 75, importedPlayCount = 12),
                repository.dao.track(skyHigh.id))
        }
    }

    @Test fun staleSearchQueueCannotRestoreAnExplicitlyDeletedTrack() = runBlocking {
        withRepository(MusicNetwork()) { repository, _ ->
            val deleted = Track("document:deleted-search-row", "Deleted", source = "local", localUri = "content://fixture/deleted")
            val current = Track("document:current-search-row", "Current", source = "local", localUri = "content://fixture/current")
            val oldSearch = listOf(deleted, current)
            repository.preparePlayback(oldSearch, current.id)
            repository.deleteTrack(deleted.id)
            assertEquals(listOf(current), repository.preparePlayback(oldSearch, current.id))
            assertNull(repository.track(deleted.id))
            assertTrue(runCatching { repository.preparePlayback(oldSearch, deleted.id) }.exceptionOrNull() is SourceFailure)
        }
    }

    @Test fun safImportReportsAnEmptyFileAsFailedAndDoesNotStoreItsUri() = runBlocking {
        withRepository(MusicNetwork()) { repository, context ->
            val document = File(context.cacheDir, "empty-audio.mp3").also { it.createNewFile() }
            val uri = Uri.fromFile(document)
            assertEquals(LocalImportResult(failed = 1), repository.importUris(listOf(uri)))
            assertNull(repository.dao.localTrack(uri.toString()))
        }
    }

    @Test fun deniedYouTubeDownloadReportsUnavailableWhenOnlyRemixesAreFound() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val failure = runCatching {
            withRepository(fakeNetwork("Elektronomia - Sky High (Remix)", youtubeCalls)) { repository, _ ->
                repository.resolveForDownload(skyHigh)
            }
        }.exceptionOrNull() as? SourceFailure ?: error("Expected an unavailable download")
        assertEquals("Для этой записи нет доступного аудио для скачивания", failureText(failure, failure.httpCode))
        assertEquals(1, youtubeCalls.get())
    }

    @Test fun youtubeTrackDownloadsDirectlyFromYouTubeWhenSoundCloudHasNoMatch() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Elektronomia - Sky High (Remix)", youtubeCalls, publicYouTubeAudio = true)
        val stream = withRepository(network) { repository, _ -> repository.resolveForDownload(skyHigh) }
        assertTrue(MediaUrlPolicy.accepts("youtube", stream.url))
        assertEquals(1, youtubeCalls.get())
    }

    @Test fun warmYouTubeStreamCacheDownloadsWithoutWaitingForColdSoundCloudScrape() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Sky High", youtubeCalls, publicYouTubeAudio = true) { request ->
            if (request.url.host == "soundcloud.com") {
                Thread.sleep(10_000)
                200 to ""
            } else null
        }
        withRepository(network) { repository, _ ->
            repository.prepareDownload(skyHigh)
            withTimeout(5_000) {
                val playing = repository.resolve(skyHigh)
                val stream = repository.resolveForDownload(skyHigh)
                assertEquals(playing, stream)
            }
            assertEquals(1, youtubeCalls.get())
        }
    }

    @Test fun expiredCachedYouTubeUrlIsInvalidatedAndReResolvedFromYouTube() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Elektronomia - Sky High (Remix)", youtubeCalls, publicYouTubeAudio = true) { request ->
            if (request.url.host == "music.youtube.com" && request.url.encodedPath == "/youtubei/v1/player") {
                val n = youtubeCalls.incrementAndGet()
                val url = if (n == 1) "https://rr1---sn-test.googlevideo.com/videoplayback?expire=2000000000&tag=stale"
                else "https://rr2---sn-test.googlevideo.com/videoplayback?expire=2000000000&tag=fresh"
                200 to """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","url":"$url"}]}}"""
            } else null
        }
        withRepository(network) { repository, _ ->
            repository.prepareDownload(skyHigh)
            val stale = repository.resolve(skyHigh)
            assertTrue(stale.url.contains("tag=stale"))
            val attempted = mutableListOf<String>()
            val result = repository.downloadWithCandidates(skyHigh, { it is MediaAccessFailure }) { stream ->
                attempted += stream.url
                if (stream.url.contains("tag=stale")) throw MediaAccessFailure(403)
            }
            assertTrue(attempted.any { it.contains("tag=stale") })
            assertTrue(result.url.contains("tag=fresh"))
            assertEquals(2, youtubeCalls.get())
        }
    }

    @Test fun spotifyCatalogueTrackFallsBackToYouTubeSearchAndResolveWhenSoundCloudMisses() = runBlocking {
        val youtubePlayerCalls = AtomicInteger()
        val spotify = Track("spotify:sp1234567890", "Sky High", "Elektronomia",
            durationMs = 236_000, source = "spotify", sourceId = "sp1234567890")
        val network = fakeNetwork("Sky High (Remix)", youtubePlayerCalls, publicYouTubeAudio = true) { request ->
            if (request.url.host == "music.youtube.com" && request.url.encodedPath == "/youtubei/v1/search") {
                200 to """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                    {"musicShelfRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"TW9d8vYrVFQ"},
                    "flexColumns":[
                        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sky High"}]}}},
                        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Elektronomia"},{"text":" • "},{"text":"3:56"}]}}}
                    ]}}]}}]}}}}]}}}"""
            } else null
        }
        val stream = withRepository(network) { repository, _ -> repository.resolveForDownload(spotify) }
        assertTrue(MediaUrlPolicy.accepts("youtube", stream.url))
        assertEquals(1, youtubePlayerCalls.get())
    }

    @Test fun alreadyResolvedYouTubeAudioCanBeDownloadedWithoutAnotherPlayerRequest() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val network = fakeNetwork("Elektronomia - Sky High (Remix)", youtubeCalls, publicYouTubeAudio = true)
        withRepository(network) { repository, _ ->
            repository.preparePlayback(listOf(skyHigh), skyHigh.id)
            val playing = repository.resolve(skyHigh)
            assertTrue(MediaUrlPolicy.accepts("youtube", playing.url))
            assertEquals(1, youtubeCalls.get())
            assertEquals(playing, repository.resolveForDownload(skyHigh))
            assertEquals(1, youtubeCalls.get())
        }
    }

    @Test fun livePublicReleaseDownloadsAndValidatesWithoutAnAccount() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGuestDownload") == "true")
        val youtubeCalls = AtomicInteger()
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.encodedPath == "/youtubei/v1/player") youtubeCalls.incrementAndGet()
            chain.proceed(chain.request())
        }.build())
        withRepository(network) { repository, context ->
            val stream = repository.resolveForDownload(skyHigh)
            val mime = stream.mimeType.orEmpty()
            val database = StandaloneDatabaseProvider(context)
            val storage = DownloadStorage(context, network, database)
            try {
                val hls = if (mime.equals("application/x-mpegURL", true)) storage.verifyVod(stream.url) else null
                if (hls != null) storage.prepareHls(skyHigh.id, hls)
                val url = hls?.url ?: stream.url
                awaitDownload(storage.downloader(skyHigh.id, url, mime, DownloadStorage.observedKeys()),
                    Downloader.ProgressListener { _, _, _ -> })
                if (hls != null) assertTrue(storage.completeHls(skyHigh.id, hls))
                storage.verifyAudio(skyHigh.id, url, mime, skyHigh.durationMs, hls)
                val bytes = storage.bytes(skyHigh.id)
                assertTrue(bytes > 0)
                assertTrue(youtubeCalls.get() > 0)
                assertTrue(MediaUrlPolicy.accepts("youtube", stream.url))
                println("Guest download verified via YouTube, $bytes bytes.")
            } finally {
                storage.cache.release()
                database.close()
            }
        }
    }

    private fun fakeNetwork(
        candidateTitle: String, youtubeCalls: AtomicInteger, publicYouTubeAudio: Boolean = false,
        firstCandidateUnavailable: Boolean = false, releaseYouTube: CountDownLatch? = null,
        soundCloudProtocol: String = "progressive", matchingQuery: String? = null,
        overrideReply: (Request) -> Pair<Int, String>? = { null },
    ) =
        MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        overrideReply(request)?.let { (code, body) ->
            return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(body.toResponseBody("application/json".toMediaType())).build()
        }
        val unavailable = firstCandidateUnavailable && request.url.host == "api-v2.soundcloud.com" &&
            request.url.encodedPath == "/tracks/42"
        val body = when (request.url.host to request.url.encodedPath) {
            "lmusic.kz" to "/search" -> "<html></html>"
            "music.youtube.com" to "/youtubei/v1/search" ->
                """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                    {"musicShelfRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"TW9d8vYrVFQ"},
                    "flexColumns":[
                        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sky High"}]}}},
                        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Elektronomia"},{"text":" • "},{"text":"3:56"}]}}}
                    ]}}]}}]}}}}]}}}"""
            "music.youtube.com" to "/youtubei/v1/visitor_id" -> """{"responseContext":{"visitorData":"fixtureVisitor"}}"""
            "music.youtube.com" to "/youtubei/v1/player",
            "www.youtube.com" to "/youtubei/v1/player" -> {
                youtubeCalls.incrementAndGet()
                releaseYouTube?.await(20, TimeUnit.SECONDS)
                if (publicYouTubeAudio)
                    """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","url":"https://rr1---sn-test.googlevideo.com/videoplayback?expire=2000000000"}]}}"""
                else """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Выполните вход"}}"""
            }
            "soundcloud.com" to "/" ->
                """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
            "a-v2.sndcdn.com" to "/assets/player.js" -> """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
            "api-v2.soundcloud.com" to "/search/tracks" -> {
                val title = if (matchingQuery == null || request.url.queryParameter("q") == matchingQuery)
                    candidateTitle else "$candidateTitle (Remix)"
                val first = """{"id":42,"streamable":true,"title":"$title","duration":236000,"user":{"username":"Elektronomia"}}"""
                val second = if (firstCandidateUnavailable)
                    """,{"id":43,"streamable":true,"title":"Sky High","duration":235000,"user":{"username":"Elektronomia"}}""" else ""
                """{"collection":[$first$second]}"""
            }
            "api-v2.soundcloud.com" to "/tracks/42" ->
                """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"$soundCloudProtocol"}}]}}"""
            "api-v2.soundcloud.com" to "/tracks/43" ->
                """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/second","format":{"protocol":"progressive"}}]}}"""
            "api.soundcloud.com" to "/audio" -> """{"url":"https://cf-media.sndcdn.com/fixture.mp3"}"""
            "api.soundcloud.com" to "/second" -> """{"url":"https://cf-media.sndcdn.com/second.mp3"}"""
            else -> error("Unexpected host or path")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (unavailable) 404 else 200).message("Fixture")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build())

    private val twoSoundCloudRenditions = """
        {"media":{"transcodings":[
            {"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}},
            {"url":"https://api.soundcloud.com/hls","format":{"protocol":"hls"}}
        ]}}
    """.trimIndent()
    private val hlsUrlResponse = """{"url":"https://cf-media.sndcdn.com/fixture.m3u8"}"""

    private fun soundCloudMatch(id: String, uploader: String = "Elektronomia", artist: String = uploader): String =
        """{"id":$id,"streamable":true,"title":"Sky High","duration":236000,"user":{"username":"$uploader"},"publisher_metadata":{"artist":"$artist"}}"""

    private suspend fun <T> withRepository(network: MusicNetwork, block: suspend (LibraryRepository, Context) -> T): T {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "guest-download-").toFile()
        val context = FixtureStorageContext(base, root)
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        return try {
            block(LibraryRepository(context, database.library(), Preferences(context), network), context)
        } finally {
            database.close()
        }
    }
}
