package ru.nedotify.app.downloads

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.work.WorkInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nedotify.app.data.OfflineDownload
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.state.executeRemoveDownload
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
class Wave2DownloadInfrastructureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // Synthetic hidden Android exception names matching platform classes on Android 14-16.
    private open class RemoteServiceException(message: String) : RuntimeException(message)
    private class ForegroundServiceDidNotStartInTimeException(message: String) : RemoteServiceException(message)
    private class SubclassedRemoteServiceException(message: String) : RemoteServiceException(message)

    // -------------------------------------------------------------------------
    // [D-03] FGS Android 14-16, single setForeground per slot & cleanup
    // -------------------------------------------------------------------------

    @Test
    fun `d03 foregroundStartRestricted recognizes SecurityException, ForegroundServiceDidNotStartInTimeException, and RemoteServiceException`() = runTest {
        val security = SecurityException("Missing FOREGROUND_SERVICE_DATA_SYNC")
        val timedOut = ForegroundServiceDidNotStartInTimeException("Context.startForegroundService() did not then call Service.startForeground()")
        val remote = RemoteServiceException("Bad notification for startForeground")
        val remoteSub = SubclassedRemoteServiceException("Cannot post FGS notification")
        val wrapped = RuntimeException("WorkManager wrapper", timedOut)

        assertTrue(foregroundStartRestricted(security))
        assertTrue(foregroundStartRestricted(timedOut))
        assertTrue(foregroundStartRestricted(remote))
        assertTrue(foregroundStartRestricted(remoteSub))
        assertTrue(foregroundStartRestricted(wrapped))

        assertFalse(foregroundStartRestricted(IOException("socket reset")))
        assertFalse(foregroundStartRestricted(IllegalStateException("unrelated")))

        assertFalse(tryDownloadForeground { throw security })
        assertFalse(tryDownloadForeground { throw timedOut })
        assertFalse(tryDownloadForeground { throw remote })
        assertTrue(tryDownloadForeground { Unit })
    }

    @Test
    fun `d03 DownloadForegroundSession calls setForeground once per slot, updates via notifyProgress, and clears on exit`() = runTest {
        val foregroundCalls = mutableListOf<Pair<String, Float>>()
        val notifyCalls = mutableListOf<Pair<String, Float>>()
        var cancelCalls = 0
        val session = DownloadForegroundSession(
            startForeground = { title, percent -> foregroundCalls += title to percent },
            notifyProgress = { title, percent -> notifyCalls += title to percent },
            cancelNotification = { cancelCalls++ },
        )

        // Track 1 enters slot -> single setForeground call.
        assertTrue(session.ensureStarted("Track One"))
        session.updateProgress("Track One", 25f)
        session.updateProgress("Track One", 80f)

        // Track 2 in same slot -> updates via notifyProgress without calling setForeground again.
        assertTrue(session.ensureStarted("Track Two"))
        session.updateProgress("Track Two", 50f)

        assertEquals(listOf("Track One" to -1f), foregroundCalls)
        assertEquals(
            listOf("Track One" to 25f, "Track One" to 80f, "Track Two" to -1f, "Track Two" to 50f),
            notifyCalls,
        )

        session.clear()
        assertFalse(session.active)
        assertEquals(1, cancelCalls)
    }

    @Test
    fun `d03 DownloadForegroundSession degrades cleanly without retrying setForeground when FGS is restricted`() = runTest {
        var startAttempts = 0
        val notifyCalls = mutableListOf<Pair<String, Float>>()
        var cancelCalls = 0
        val session = DownloadForegroundSession(
            startForeground = { _, _ ->
                startAttempts++
                throw ForegroundServiceDidNotStartInTimeException("FGS quota exhausted")
            },
            notifyProgress = { title, percent -> notifyCalls += title to percent },
            cancelNotification = { cancelCalls++ },
        )

        assertFalse(session.ensureStarted("Track One"))
        session.updateProgress("Track One", 40f)
        assertFalse(session.ensureStarted("Track Two"))
        session.clear()

        assertEquals(1, startAttempts)
        assertTrue(notifyCalls.isEmpty())
        assertEquals(1, cancelCalls)
    }

    @Test
    fun `d03 worker sources route progress through NotificationManager and clear progress notifications in finally`() {
        val downloadWorker = readMainSource("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val writerBlock = downloadWorker.substringAfter("val writer=launch {").substringBefore("val watchdog=launch {")
        assertFalse("Periodic progress loop must not call setForeground", writerBlock.contains("setForeground("))
        assertTrue("Periodic progress loop must update via foregroundSession", writerBlock.contains("foregroundSession.updateProgress("))
        assertTrue("Progress notifications must check areNotificationsEnabled()", downloadWorker.contains("manager.areNotificationsEnabled()"))
        assertTrue("Progress notification must be cancelled via manager.cancel", downloadWorker.contains("?.cancel(progressNotificationId)"))
        assertTrue("Slot and standalone workers must clear foregroundSession in finally", downloadWorker.contains("foregroundSession.clear()"))

        val exportWorker = readMainSource("ru/nedotify/app/downloads/ExportAudioWorker.kt")
        assertTrue("ExportAudioWorker must use DownloadForegroundSession", exportWorker.contains("DownloadForegroundSession("))
        assertTrue("ExportAudioWorker must clear progress notification in finally", exportWorker.contains("foregroundSession.clear()"))
    }

    // -------------------------------------------------------------------------
    // [D-04] VBR MP3 verification, truncated audio (incl. expectedMs == 0),
    //        HLS tolerance scaling, and no-onOutputFormat fast completion
    // -------------------------------------------------------------------------

    @Test
    fun `d04 VBR MP3 without Xing or VBRI is not falsely rejected against ConstantBitrateSeeker estimate`() {
        // Synthetic MPEG-1 Layer III stereo frame with no Xing/Info/VBRI tag.
        val vbrNoHeader = ByteArray(128)
        vbrNoHeader[0] = 0xFF.toByte()
        vbrNoHeader[1] = 0xFB.toByte() // MPEG1, Layer III, no CRC
        vbrNoHeader[2] = 0x90.toByte() // 128 kbps, 44.1kHz
        vbrNoHeader[3] = 0x00.toByte() // stereo
        assertFalse(hasMp3ExactSeekHeader(vbrNoHeader))

        // ConstantBitrateSeeker overestimated 260s, while true decoded PCM is 200s (matches catalog 200s).
        validateProgressiveDecodedAudio(
            ProgressiveVerificationInput(
                expectedMs = 200_000L,
                containerDurationMs = 260_000L,
                decodedUs = 200_000_000L,
                reliability = ProgressiveDurationReliability.CBR_ESTIMATE_ONLY,
                cachedBytes = 4_000_000L,
                contentLength = 4_000_000L,
                resourceComplete = true,
                maxBytesRead = 3_999_872L, // trailing 128-byte ID3v1 tag
            ),
        )

        // Even with expectedMs == 0, complete VBR MP3 without Xing/VBRI passes when Content-Length and read bytes match.
        validateProgressiveDecodedAudio(
            ProgressiveVerificationInput(
                expectedMs = 0L,
                containerDurationMs = 310_000L,
                decodedUs = 200_000_000L,
                reliability = ProgressiveDurationReliability.CBR_ESTIMATE_ONLY,
                cachedBytes = 4_000_000L,
                contentLength = 4_000_000L,
                resourceComplete = true,
                maxBytesRead = 4_000_000L,
            ),
        )
    }

    @Test
    fun `d04 Xing, Info, and VBRI headers and ID3v2 offset are accurately detected`() {
        // ID3v2 header with synchsafe size 0x00000200 (256 bytes) + 10-byte header = 266 bytes.
        val id3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 2, 0)
        assertEquals(266L, id3v2AudioStartOffset(id3))

        val xingFrame = ByteArray(128)
        xingFrame[0] = 0xFF.toByte()
        xingFrame[1] = 0xFB.toByte()
        xingFrame[2] = 0x90.toByte()
        xingFrame[3] = 0x00.toByte()
        "Xing".encodeToByteArray().copyInto(xingFrame, destinationOffset = 36)
        xingFrame[43] = 0x01 // frames flag set
        assertTrue(hasMp3ExactSeekHeader(xingFrame))

        val vbriFrame = ByteArray(128)
        vbriFrame[0] = 0xFF.toByte()
        vbriFrame[1] = 0xFB.toByte()
        vbriFrame[2] = 0x90.toByte()
        vbriFrame[3] = 0x00.toByte()
        "VBRI".encodeToByteArray().copyInto(vbriFrame, destinationOffset = 36)
        assertTrue(hasMp3ExactSeekHeader(vbriFrame))
    }

    @Test
    fun `d04 genuinely truncated files are rejected including when expectedMs is zero`() {
        // 1. Truncated relative to Content-Length (expectedMs == 0).
        assertThrows(SourceFailure::class.java) {
            validateProgressiveDecodedAudio(
                ProgressiveVerificationInput(
                    expectedMs = 0L,
                    containerDurationMs = 200_000L,
                    decodedUs = 100_000_000L,
                    reliability = ProgressiveDurationReliability.CBR_ESTIMATE_ONLY,
                    cachedBytes = 2_000_000L,
                    contentLength = 4_000_000L,
                    resourceComplete = false,
                    maxBytesRead = 2_000_000L,
                ),
            )
        }

        // 2. Premature decoder/extractor EOF stopping mid-file when expectedMs == 0 and no Xing header.
        assertThrows(SourceFailure::class.java) {
            validateProgressiveDecodedAudio(
                ProgressiveVerificationInput(
                    expectedMs = 0L,
                    containerDurationMs = 200_000L,
                    decodedUs = 100_000_000L,
                    reliability = ProgressiveDurationReliability.CBR_ESTIMATE_ONLY,
                    cachedBytes = 4_000_000L,
                    contentLength = C.LENGTH_UNSET.toLong(),
                    resourceComplete = true,
                    maxBytesRead = 2_000_000L,
                ),
            )
        }

        // 3. Exact container (MP4/Xing MP3) truncated vs container duration when expectedMs == 0.
        assertThrows(SourceFailure::class.java) {
            validateProgressiveDecodedAudio(
                ProgressiveVerificationInput(
                    expectedMs = 0L,
                    containerDurationMs = 200_000L,
                    decodedUs = 180_000_000L,
                    reliability = ProgressiveDurationReliability.EXACT_CONTAINER,
                    cachedBytes = 3_000_000L,
                    contentLength = 3_000_000L,
                    resourceComplete = true,
                    maxBytesRead = 3_000_000L,
                ),
            )
        }

        // 4. VBR MP3 shorter than catalog expectedMs fails deterministically on real decoded PCM.
        assertThrows(DeterministicAudioDefect::class.java) {
            validateProgressiveDecodedAudio(
                ProgressiveVerificationInput(
                    expectedMs = 200_000L,
                    containerDurationMs = 200_000L,
                    decodedUs = 90_000_000L,
                    reliability = ProgressiveDurationReliability.CBR_ESTIMATE_ONLY,
                    cachedBytes = 2_000_000L,
                    contentLength = 2_000_000L,
                    resourceComplete = true,
                    maxBytesRead = 2_000_000L,
                ),
            )
        }
    }

    @Test
    fun `d04 HLS tolerance scales with segment count and duration for accumulated EXTINF rounding`() {
        val longTolerance = hlsToleranceUs(
            medianSegmentUs = 5_000_000L,
            segmentCount = 80,
            durationUs = 400_000_000L,
        )
        assertTrue("Expected scaled tolerance > 2.5s for 80-segment HLS, got $longTolerance", longTolerance > 2_500_000L)

        // 2.4s accumulated #EXTINF rounding drift on an 80-segment 400s track must be accepted.
        validateHlsDecodedAudio(
            expectedMs = 400_000L,
            manifestDurationUs = 400_000_000L,
            decodedUs = 397_600_000L,
            toleranceUs = longTolerance,
        )

        // Genuinely truncated HLS track is still rejected.
        assertThrows(SourceFailure::class.java) {
            validateHlsDecodedAudio(
                expectedMs = 400_000L,
                manifestDurationUs = 400_000_000L,
                decodedUs = 385_000_000L,
                toleranceUs = longTolerance,
            )
        }
    }

    @Test
    fun `d04 container ending without onOutputFormat completes immediately without hanging`() = runTest {
        // Case 1: onTrackCount(0)
        val noTracks = AudioVerificationState()
        noTracks.onTrackCount(0)
        assertTrue(noTracks.deferred.isCompleted)
        val noTracksErr = runCatching { noTracks.deferred.await() }.exceptionOrNull()
        assertTrue(noTracksErr is DeterministicAudioDefect)

        // Case 2: only non-audio track added
        val nonAudio = AudioVerificationState()
        nonAudio.onTrackCount(1)
        nonAudio.onTrackAdded(isAudio = false)
        assertTrue(nonAudio.deferred.isCompleted)
        val nonAudioErr = runCatching { nonAudio.deferred.await() }.exceptionOrNull()
        assertTrue(nonAudioErr is DeterministicAudioDefect)

        // Case 3: audio track added, decoder reaches EOS without ever emitting output format
        val noOutputFormat = AudioVerificationState()
        noOutputFormat.onTrackCount(1)
        noOutputFormat.onTrackAdded(isAudio = true)
        noOutputFormat.onDecoderCreated()
        noOutputFormat.onDecoderInputEos()
        noOutputFormat.onDecoderEnded()
        assertTrue("processed must complete immediately when decoder ends without onOutputFormat", noOutputFormat.deferred.isCompleted)
        assertEquals(0L, noOutputFormat.deferred.await())

        // Case 4: container finishes without invoking onOutputFormat or creating decoder
        val emptyContainer = AudioVerificationState()
        emptyContainer.onContainerFinishedWithoutOutputFormat()
        assertTrue(emptyContainer.deferred.isCompleted)
        assertEquals(0L, emptyContainer.deferred.await())

        // Case 5: normal audio path returns decoded PCM microseconds
        val normal = AudioVerificationState()
        assertTrue(normal.onOutputFormat(frameSize = 4, sampleRate = 48_000))
        normal.onDecodedEndOfStream(frames = 48_000L * 180L, sampleRate = 48_000)
        assertEquals(180_000_000L, normal.deferred.await())
    }

    // -------------------------------------------------------------------------
    // [D-05] Single clean progressive restart without burning ioAttempts
    // -------------------------------------------------------------------------

    @Test
    fun `d05 runWithSingleProgressiveRestart restarts once cleanly without burning ioAttempts and stops on persistent 200 OK`() = runTest {
        // Case 1: First attempt hits 200 OK/416 restart (even wrapped in IOException) -> cleans & succeeds on byte 0.
        var attempts = 0
        var restarts = 0
        var ioAttemptsBurned = 0
        try {
            runWithSingleProgressiveRestart(
                prepareRestart = { restarts++ },
                attempt = {
                    attempts++
                    if (attempts == 1) {
                        throw IOException("Media3 wrapper", ProgressiveRestartRequiredException())
                    }
                },
            )
        } catch (_: IOException) {
            ioAttemptsBurned++
        }
        assertEquals(2, attempts)
        assertEquals(1, restarts)
        assertEquals(0, ioAttemptsBurned)

        // Case 2: Broken server always triggers restart -> capped at 1 restart (2 attempts), never loops infinitely.
        var brokenAttempts = 0
        var brokenRestarts = 0
        val thrown = runCatching {
            runWithSingleProgressiveRestart(
                prepareRestart = { brokenRestarts++ },
                attempt = {
                    brokenAttempts++
                    throw ProgressiveRestartRequiredException()
                },
            )
        }.exceptionOrNull()
        assertTrue(thrown is ProgressiveRestartRequiredException)
        assertEquals(2, brokenAttempts)
        assertEquals(1, brokenRestarts)
    }

    // -------------------------------------------------------------------------
    // [D-06] Canonical keys, legacy intact packages, Wi-Fi constraint reschedule,
    //        enqueueAll/pauseAll race, and 99% remove race
    // -------------------------------------------------------------------------

    @Test
    fun `d06 canonicalPackageKeys excludes stray observed keys and isCompletePackageIntactInCache preserves valid legacy downloads`() {
        val trackId = "soundcloud:123"
        val base = "https://playback.media-streaming.soundcloud.cloud/track/"
        val manifestUrl = base + "index.m3u8"
        val seg0Url = base + "seg0.aac"
        val seg1Url = base + "seg1.aac"
        val pack = HlsPackage(
            url = manifestUrl,
            manifest = "#EXTM3U\n".toByteArray(),
            revision = "rev1",
            resources = listOf(
                HlsResource(seg0Url, role = HlsResourceRole.MEDIA_SEGMENT),
                HlsResource(seg1Url, role = HlsResourceRole.MEDIA_SEGMENT),
            ),
            durationUs = 10_000_000L,
            shortestSegmentUs = 5_000_000L,
        )

        val hlsKeys = canonicalPackageKeys(trackId, manifestUrl, pack)
        assertEquals(
            setOf(
                downloadCacheKey(trackId, manifestUrl),
                downloadCacheKey(trackId, seg0Url),
                downloadCacheKey(trackId, seg1Url),
            ),
            hlsKeys,
        )
        assertEquals(
            setOf(downloadCacheKey(trackId, "https://cdn.example/song.mp3")),
            canonicalPackageKeys(trackId, "https://cdn.example/song.mp3", null),
        )

        // Build a fake cache with real temp span files for manifest + 2 segments (total 100 + 500 + 500 = 1100 bytes).
        val cache = InMemoryFileCache()
        val manifestKey = downloadCacheKey(trackId, manifestUrl)
        val seg0Key = downloadCacheKey(trackId, seg0Url)
        val seg1Key = downloadCacheKey(trackId, seg1Url)
        cache.putComplete(manifestKey, tempFolder.newFile("manifest.m3u8").apply { writeBytes(ByteArray(100) { 1 }) })
        val seg0File = tempFolder.newFile("seg0.aac").apply { writeBytes(ByteArray(500) { 2 }) }
        cache.putComplete(seg0Key, seg0File)
        cache.putComplete(seg1Key, tempFolder.newFile("seg1.aac").apply { writeBytes(ByteArray(500) { 3 }) })

        val playlist = HlsMediaPlaylist(
            HlsMediaPlaylist.PLAYLIST_TYPE_VOD,
            manifestUrl,
            emptyList(),
            0L,
            false,
            0L,
            false,
            0,
            0L,
            7,
            5_000_000L,
            0L,
            false,
            true,
            false,
            null,
            listOf(
                HlsMediaPlaylist.Segment("seg0.aac", null, "", 5_000_000L, 0, 0L, null, null, null, 0L, C.LENGTH_UNSET.toLong(), false, emptyList()),
                HlsMediaPlaylist.Segment("seg1.aac", null, "", 5_000_000L, 0, 5_000_000L, null, null, null, 0L, C.LENGTH_UNSET.toLong(), false, emptyList()),
            ),
            emptyList(),
            HlsMediaPlaylist.ServerControl(0L, false, 0L, 0L, false),
            emptyMap(),
            emptyList(),
            null,
        )
        val resolveUrl: (String, String) -> String = { b, r -> URI(b).resolve(r).toString() }

        // Pre-Wave-2 record whose record.bytes (1600) was inflated by an extra observed key (> canonical 1100 bytes).
        val legacyHlsRecord = OfflineDownload(
            trackId = trackId,
            generation = "gen1",
            state = "complete",
            bytes = 1_600L,
            total = 1_600L,
            percent = 100f,
            uri = manifestUrl,
            mimeType = "application/x-mpegURL",
        )
        assertTrue(
            "Valid pre-Wave-2 HLS track with inflated record.bytes must remain intact",
            isCompletePackageIntactInCache(
                cache = cache,
                record = legacyHlsRecord,
                readManifestBytes = { ByteArray(it.toInt()) },
                parsePlaylist = { _, _ -> playlist },
                resolveUrl = resolveUrl,
            ),
        )

        // If a canonical segment file is truncated on disk, intact check must fail.
        seg0File.writeBytes(ByteArray(100))
        assertFalse(
            "Truncated backing file must fail intact check",
            isCompletePackageIntactInCache(
                cache = cache,
                record = legacyHlsRecord,
                readManifestBytes = { ByteArray(it.toInt()) },
                parsePlaylist = { _, _ -> playlist },
                resolveUrl = resolveUrl,
            ),
        )
    }

    @Test
    fun `d06 slotConstraintRescheduleAction updates chained ENQUEUED workers even when slot has active worker`() {
        assertEquals(
            SlotConstraintRescheduleAction.UPDATE_QUEUED_WORKERS,
            slotConstraintRescheduleAction(
                hasActiveSlotWorker = true,
                states = listOf(WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED),
            ),
        )
        assertEquals(
            SlotConstraintRescheduleAction.UPDATE_QUEUED_WORKERS,
            slotConstraintRescheduleAction(
                hasActiveSlotWorker = true,
                states = listOf(WorkInfo.State.BLOCKED),
            ),
        )
        assertEquals(
            SlotConstraintRescheduleAction.REPLACE_UNIQUE,
            slotConstraintRescheduleAction(
                hasActiveSlotWorker = false,
                states = listOf(WorkInfo.State.ENQUEUED),
            ),
        )
        assertEquals(
            SlotConstraintRescheduleAction.NONE,
            slotConstraintRescheduleAction(
                hasActiveSlotWorker = true,
                states = listOf(WorkInfo.State.RUNNING),
            ),
        )
    }

    @Test
    fun `d06 enqueueAll racing with offline pauseAll leaves zero tracks queued and preserves untouched retry ledgers`() = runBlocking {
        val tracks = (1..5).map { idx ->
            Track(id = "track:$idx", title = "Song $idx", artist = "Artist", source = "youtube", sourceId = "v$idx")
        }
        val states = mutableMapOf<String, String>()
        val clearedRetryLedger = mutableSetOf<String>()
        val commandLock = Mutex()
        val offline = AtomicBoolean(false)
        val ensureSlotsCalls = AtomicInteger(0)

        // Track 2 is already actively downloading; its retry ledger must not be cleared.
        states["track:2"] = "downloading"

        enqueueTracksBatch(
            candidates = tracks,
            isOffline = { offline.get() },
            withTrackCommandLock = { _, block -> commandLock.withLock { block() } },
            scheduleLockedTrack = { track ->
                if (!canScheduleDownload(states[track.id])) return@enqueueTracksBatch null
                clearedRetryLedger += track.id
                states[track.id] = "queued"
                // Simulate user enabling offline mode + pauseAll right after track 3 is inserted.
                if (track.id == "track:3") {
                    offline.set(true)
                }
                OfflineDownload(trackId = track.id, generation = "gen-${track.id}", state = "queued")
            },
            ensureSlots = { ensureSlotsCalls.incrementAndGet() },
            pauseScheduledTrack = { id ->
                if (states[id] == "queued") states[id] = "paused"
            },
            failScheduledTracks = { _, _ -> },
        )

        assertEquals(0, ensureSlotsCalls.get())
        assertEquals("paused", states["track:1"])
        assertEquals("downloading", states["track:2"])
        assertEquals("paused", states["track:3"])
        assertFalse("Tracks 4 and 5 must not be queued after offline enabled", states.containsKey("track:4"))
        assertFalse("Tracks 4 and 5 must not be queued after offline enabled", states.containsKey("track:5"))
        assertFalse("Active track 2 must not have its retry ledger cleared", "track:2" in clearedRetryLedger)
        assertFalse("Skipped tracks 4/5 must not have retry ledger cleared", "track:4" in clearedRetryLedger)
    }

    @Test
    fun `d06 removeDownload at 99 percent unconditionally prepares offline removal before and after marking removing`() = runTest {
        val events = mutableListOf<String>()
        var trackCompletedDuringRemovalStart = false

        executeRemoveDownload(
            id = "track:99",
            prepareForOfflineRemoval = { id -> events += "prepare:$id" },
            startRemoval = { id ->
                events += "startRemoval:$id"
                // Simulate track finishing at 99% -> 100% right before removal marks state = removing.
                trackCompletedDuringRemovalStart = true
                "gen-remove"
            },
            awaitRemoval = { gen ->
                events += "await:$gen"
                null // Deleted row
            },
            replaceTrackOnline = { id -> events += "replace:$id" },
            onRemoved = { events += "toast" },
        )

        assertTrue(trackCompletedDuringRemovalStart)
        assertEquals(
            listOf(
                "prepare:track:99",
                "startRemoval:track:99",
                "prepare:track:99",
                "await:gen-remove",
                "replace:track:99",
                "toast",
            ),
            events,
        )
    }

    // -------------------------------------------------------------------------
    // [D-29] ExportAudioWorker bounded retry & precondition validation
    // -------------------------------------------------------------------------

    @Test
    fun `d29 shouldRetryAudioExport retries transient IO up to limit and rejects permanent errors`() {
        val transientIo = IOException("Temporary MediaStore write failure")
        assertTrue(shouldRetryAudioExport(transientIo, runAttemptCount = 0))
        assertTrue(shouldRetryAudioExport(transientIo, runAttemptCount = 1))
        assertTrue(shouldRetryAudioExport(transientIo, runAttemptCount = 2))
        assertFalse(shouldRetryAudioExport(transientIo, runAttemptCount = MAX_EXPORT_RETRIES))

        assertFalse(shouldRetryAudioExport(diskFullFailure(), runAttemptCount = 0))
        assertFalse(shouldRetryAudioExport(IOException("ENOSPC (No space left on device)"), runAttemptCount = 0))
        assertFalse(shouldRetryAudioExport(FreeSpaceUnknownException(), runAttemptCount = 0))
        assertFalse(shouldRetryAudioExport(SourceFailure(Downloads.MISSING_OFFLINE_PACKAGE_MESSAGE), runAttemptCount = 0))
        assertFalse(shouldRetryAudioExport(DeterministicAudioDefect("corrupt"), runAttemptCount = 0))
        assertFalse(shouldRetryAudioExport(SecurityException("denied"), runAttemptCount = 0))
        assertFalse(shouldRetryAudioExport(CancellationException("cancelled"), runAttemptCount = 0))
    }

    @Test
    fun `d29 validateAudioExportPreconditions fails before Transformer on corrupted package or low external space`() {
        val record = OfflineDownload(
            trackId = "track:1",
            generation = "gen1",
            state = "complete",
            bytes = 5_000_000L,
            uri = "https://cdn.example/song.mp3",
            mimeType = "audio/mpeg",
        )

        var spaceChecked = false
        val intactFailure = assertThrows(SourceFailure::class.java) {
            validateAudioExportPreconditions(
                saved = record,
                isPackageIntact = { false },
                internalFreeBytes = { spaceChecked = true; 500_000_000L },
                externalFreeBytes = { 500_000_000L },
            )
        }
        assertEquals(Downloads.MISSING_OFFLINE_PACKAGE_MESSAGE, intactFailure.message)
        assertFalse("Corrupted package must fail before checking disk or starting Transformer", spaceChecked)

        // Sufficient internal space, insufficient external primary volume space -> disk full.
        assertThrows(DiskFullException::class.java) {
            validateAudioExportPreconditions(
                saved = record,
                isPackageIntact = { true },
                internalFreeBytes = { 500_000_000L },
                externalFreeBytes = { 10_000_000L },
            )
        }

        // Valid intact package and sufficient space passes.
        validateAudioExportPreconditions(
            saved = record,
            isPackageIntact = { true },
            internalFreeBytes = { 500_000_000L },
            externalFreeBytes = { 500_000_000L },
        )
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private class InMemoryFileCache : Cache {
        private val spansByKey = mutableMapOf<String, TreeSet<CacheSpan>>()
        private val metadataByKey = mutableMapOf<String, DefaultContentMetadata>()

        fun putComplete(key: String, file: File) {
            val len = file.length()
            val span = CacheSpan(key, 0L, len, System.currentTimeMillis(), file)
            spansByKey.getOrPut(key) { TreeSet() }.add(span)
            applyContentMetadataMutations(key, ContentMetadataMutations().apply {
                ContentMetadataMutations.setContentLength(this, len)
            })
        }

        override fun getUid(): Long = 0L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> =
            TreeSet(spansByKey[key].orEmpty())

        override fun getKeys(): MutableSet<String> = spansByKey.keys
        override fun getCacheSpace(): Long = spansByKey.values.flatten().sumOf { it.length }
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = error("unused")
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = error("unused")
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            spansByKey.remove(key)
            metadataByKey.remove(key)
        }

        override fun removeSpan(span: CacheSpan) {
            spansByKey[span.key]?.remove(span)
        }

        override fun isCached(key: String, position: Long, length: Long): Boolean {
            val spans = spansByKey[key] ?: return false
            val neededEnd = position + length
            var covered = position
            for (span in spans) {
                if (span.position > covered) return false
                covered = maxOf(covered, span.position + span.length)
                if (covered >= neededEnd) return true
            }
            return covered >= neededEnd
        }

        override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long =
            spansByKey[key]?.sumOf { it.length } ?: 0L

        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
            val base = metadataByKey[key] ?: DefaultContentMetadata.EMPTY
            metadataByKey[key] = base.copyWithMutationsApplied(mutations)
        }

        override fun getContentMetadata(key: String): ContentMetadata =
            metadataByKey[key] ?: DefaultContentMetadata.EMPTY
    }

    private fun readMainSource(path: String): String {
        var root: File? = File("").absoluteFile
        while (root != null) {
            val file = File(root, "src/main/java/$path")
            if (file.isFile) return file.readText()
            root = root.parentFile
        }
        throw AssertionError("Source file $path not found")
    }
}
