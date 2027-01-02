package ru.nedotify.app.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.NowPlaying
import ru.nedotify.app.ui.QueueRow
import kotlin.random.Random

class WavePlaybackPolicyTest {
    private val row1 = QueueRow("t1", "Track 1", "Artist 1")
    private val row2 = QueueRow("t2", "Track 2", "Artist 2")
    private val ready = WavePlaybackRoute("soundcloud", Long.MAX_VALUE, ready = true)

    @After
    fun tearDown() {
        WaveMetadataCache.clearForTests()
    }

    @Test
    fun waveTapActionStartsFreshInsteadOfUnpausingSingleTrackOrStaleSettings() {
        val singleTrackPaused = NowPlaying(
            id = "t1",
            title = "Track 1",
            artist = "Artist 1",
            playing = false,
            activeIndex = 0,
            queue = listOf(row1),
            playWhenReady = false,
            canSkipNext = false,
        )
        assertEquals(
            "Single-track paused wave must start fresh instead of merely unpausing",
            WaveTapAction.START_FRESH,
            resolveWaveTapAction(
                waveActive = true,
                nowPlaying = singleTrackPaused,
                activeWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                selectedWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                waveStatus = WaveStatus.PAUSED,
            ),
        )

        val multiTrackPaused = singleTrackPaused.copy(
            queue = listOf(row1, row2),
            canSkipNext = true,
        )
        assertEquals(
            "Paused multi-track wave with same settings should resume smoothly",
            WaveTapAction.RESUME,
            resolveWaveTapAction(
                waveActive = true,
                nowPlaying = multiTrackPaused,
                activeWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                selectedWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                waveStatus = WaveStatus.PAUSED,
            ),
        )
        assertEquals(
            "Paused wave after user changed mode/mood must start fresh for new settings",
            WaveTapAction.START_FRESH,
            resolveWaveTapAction(
                waveActive = true,
                nowPlaying = multiTrackPaused,
                activeWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                selectedWaveSettings = WaveSettings(WaveMode.ENERGY),
                waveStatus = WaveStatus.PAUSED,
            ),
        )
        assertEquals(
            "Paused wave at last index must start fresh",
            WaveTapAction.START_FRESH,
            resolveWaveTapAction(
                waveActive = true,
                nowPlaying = multiTrackPaused.copy(activeIndex = 1, canSkipNext = false),
                activeWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                selectedWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                waveStatus = WaveStatus.PAUSED,
            ),
        )
        assertEquals(
            "Exhausted or temporary-error paused wave must start fresh",
            WaveTapAction.START_FRESH,
            resolveWaveTapAction(
                waveActive = true,
                nowPlaying = multiTrackPaused,
                activeWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                selectedWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                waveStatus = WaveStatus.EXHAUSTED,
            ),
        )
        assertEquals(
            "Active playing wave must pause",
            WaveTapAction.PAUSE,
            resolveWaveTapAction(
                waveActive = true,
                nowPlaying = multiTrackPaused.copy(playing = true, playWhenReady = true),
                activeWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                selectedWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                waveStatus = WaveStatus.PLAYING,
            ),
        )
        assertEquals(
            "Inactive wave must start fresh even if regular playlist is paused",
            WaveTapAction.START_FRESH,
            resolveWaveTapAction(
                waveActive = false,
                nowPlaying = multiTrackPaused,
                activeWaveSettings = null,
                selectedWaveSettings = WaveSettings(WaveMode.FOR_YOU),
                waveStatus = WaveStatus.IDLE,
            ),
        )
    }

    @Test
    fun deriveWaveStatusSeparatesAllSevenOperationalStates() {
        assertEquals(
            WaveStatus.PREPARING,
            deriveWaveStatus(false, starting = true, replenishing = false, playWhenReady = false, 0, 0, false, false, false),
        )
        assertEquals(
            WaveStatus.IDLE,
            deriveWaveStatus(false, starting = false, replenishing = false, playWhenReady = false, 0, 0, false, false, false),
        )
        assertEquals(
            WaveStatus.REPLENISHING,
            deriveWaveStatus(true, starting = false, replenishing = true, playWhenReady = true, aheadCount = 0, 0, false, false, false),
        )
        assertEquals(
            WaveStatus.PLAYING,
            deriveWaveStatus(true, starting = false, replenishing = false, playWhenReady = true, aheadCount = 4, 0, false, true, false),
        )
        assertEquals(
            WaveStatus.PAUSED,
            deriveWaveStatus(true, starting = false, replenishing = false, playWhenReady = false, aheadCount = 4, 0, false, true, false),
        )
        assertEquals(
            WaveStatus.TEMPORARY_ERROR,
            deriveWaveStatus(true, starting = false, replenishing = false, playWhenReady = true, aheadCount = 0, consecutiveFailures = 1, offline = false, hasPoolCandidates = false, hasErrorMessage = true),
        )
        assertEquals(
            WaveStatus.EXHAUSTED,
            deriveWaveStatus(true, starting = false, replenishing = false, playWhenReady = true, aheadCount = 0, consecutiveFailures = WAVE_MAX_FAILURES_EXHAUSTED, offline = false, hasPoolCandidates = false, hasErrorMessage = true),
        )
        assertEquals(
            WaveStatus.EXHAUSTED,
            deriveWaveStatus(true, starting = false, replenishing = false, playWhenReady = true, aheadCount = 0, consecutiveFailures = 0, offline = true, hasPoolCandidates = false, hasErrorMessage = false),
        )
    }

    @Test
    fun refillGuardAndBackoffProtectAgainstDiscardedBatchesAndInfiniteTightLoops() {
        assertTrue(shouldAcceptWaveRefill(sameRun = true, sameDirection = true, sameSettings = true, online = true))
        assertFalse(shouldAcceptWaveRefill(sameRun = false, sameDirection = true, sameSettings = true, online = true))
        assertFalse(shouldAcceptWaveRefill(sameRun = true, sameDirection = false, sameSettings = true, online = true))
        assertFalse(shouldAcceptWaveRefill(sameRun = true, sameDirection = true, sameSettings = false, online = true))
        assertFalse(shouldAcceptWaveRefill(sameRun = true, sameDirection = true, sameSettings = true, online = false))

        assertEquals(4_000L, waveBackoffMs(1))
        assertEquals(8_000L, waveBackoffMs(2))
        assertEquals(15_000L, waveBackoffMs(3))
        assertEquals(30_000L, waveBackoffMs(4))
        assertEquals(30_000L, waveBackoffMs(12))
    }

    @Test
    fun waveTraceMatchesActualModeMoodMetadataAndControlledFallbackReason() {
        val track = Track("sc:1", "Night Drive", "Synth Artist", source = "soundcloud")
        WaveMetadataCache.putTrack(track.id, WaveTrackMetadata(bpm = 128.0, tags = setOf("synthwave", "night")))
        val candidate = WaveCandidate(
            recordingId = 1L,
            artistKey = "synth artist",
            track = track,
            taste = 0.7,
            affinity = 0.8,
            route = ready,
            relatedArtists = setOf("anchor"),
            anchor = "Anchor Band",
            explanation = WaveExplanation(0.3, 0.0, 0.2, 0.1, 0.0, false),
        )

        val moodTrace = candidate.waveTrace(WaveSettings(WaveMode.MOOD, WaveMood.NIGHT))
        assertTrue("Trace must include active mood", moodTrace.contains("Настроение «Ночное»"))
        assertTrue("Trace must include real cached BPM when present", moodTrace.contains("128 BPM"))

        val fallbackCandidate = candidate.copy(
            track = Track("sc:2", "Plain Track", "Artist", source = "soundcloud"),
            explanation = WaveExplanation(
                0.2, 0.0, 0.0, 0.1, 0.0, false,
                reserve = true,
                fallbackReason = "Ослаблен интервал артистов — мало подходящих треков",
            ),
        )
        val fallbackTrace = fallbackCandidate.waveTrace(WaveSettings(WaveMode.ENERGY))
        assertTrue(fallbackTrace.contains("Режим «Энергия»"))
        assertTrue(fallbackTrace.contains("Ослаблен интервал артистов"))
        assertFalse("Trace must never fabricate BPM when absent", fallbackTrace.contains("BPM"))
    }

    @Test
    fun modeChangeTailReplacementWorksPartiallyOnShortQueueWithoutAborting() {
        val now = 1_800_000_000_000L
        val config = WaveRankingConfig(tieJitter = 0.0)
        val local = WavePlaybackRoute("local", Long.MAX_VALUE, ready = true)
        val oldNext = WaveCandidate(1L, "artist-1", Track("local:1", "Old 1", "A1", source = "local"), 0.5, 0.5, local, relatedArtists = setOf("s"))
        val oldThird = WaveCandidate(2L, "artist-2", Track("local:2", "Old 2", "A2", source = "local"), 0.5, 0.5, local, relatedArtists = setOf("s"))
        val calmTrack = WaveCandidate(3L, "artist-3", Track("local:3", "Calm Piano Ambient", "A3", source = "local"), 0.5, 0.6, local, relatedArtists = setOf("s"))
        WaveMetadataCache.putTrack(calmTrack.track.id, WaveTrackMetadata(bpm = 72.0, tags = setOf("calm", "ambient")))

        val slots = listOf(WaveTailSlot(oldNext.exposure(), fixed = false), WaveTailSlot(oldThird.exposure(), fixed = false))
        val selection = WaveSelection(
            history = listOf(WaveExposure(99L, "prev")),
            settings = WaveSettings(WaveMode.CALM),
        )
        val replaced = waveReplacement(
            WaveRanking(config, Random(5)),
            config,
            selection,
            slots,
            listOf(oldNext, calmTrack),
            now,
            modeChanged = true,
        )
        assertNotNull("Mode change must replace available slots even if fewer candidates than tail size", replaced)
        assertEquals(3L, replaced!!.first()?.recordingId)
    }

    @Test
    fun waveRemoteRetryAllowsAnyResolvedRemoteSourceWhileOnlineAndCarriesFailedSource() {
        assertTrue(shouldRetryWaveRemote(isWaveAudio = true, failedSource = "youtube", offline = false))
        assertTrue(shouldRetryWaveRemote(isWaveAudio = true, failedSource = "soundcloud", offline = false))
        assertFalse(shouldRetryWaveRemote(isWaveAudio = true, failedSource = null, offline = false))
        assertFalse(shouldRetryWaveRemote(isWaveAudio = true, failedSource = "", offline = false))
        assertFalse(shouldRetryWaveRemote(isWaveAudio = true, failedSource = "youtube", offline = true))
        assertFalse(shouldRetryWaveRemote(isWaveAudio = false, failedSource = "youtube", offline = false))

        val retryTag = WaveAudio(route = null, failedSource = "youtube")
        assertNull(retryTag.route)
        assertEquals("youtube", retryTag.failedSource)
    }

    @Test
    fun startupRefillDeferralUsesMonotonicDeltaAndRejectsEpochMismatch() {
        assertTrue(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = false,
                ended = false,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 2,
                elapsedMs = 10_500L,
                startedElapsedMs = 10_000L,
            ),
        )
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = false,
                ended = false,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 2,
                elapsedMs = 11_500L,
                startedElapsedMs = 10_000L,
            ),
        )
        // Regression: comparing elapsedRealtime() against epoch startedAt produces a large negative delta.
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = false,
                ended = false,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 2,
                elapsedMs = 10_500L,
                startedElapsedMs = 1_766_000_000_000L,
            ),
        )
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = false,
                ended = false,
                playbackState = Player.STATE_READY,
                aheadCount = 2,
                elapsedMs = 10_500L,
                startedElapsedMs = 10_000L,
            ),
        )
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = false,
                ended = false,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 1,
                elapsedMs = 10_500L,
                startedElapsedMs = 10_000L,
            ),
        )
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = true,
                ended = false,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 2,
                elapsedMs = 10_500L,
                startedElapsedMs = 10_000L,
            ),
        )
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = true,
                skip = false,
                ended = true,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 2,
                elapsedMs = 10_500L,
                startedElapsedMs = 10_000L,
            ),
        )
        assertFalse(
            shouldDeferWaveStartupRefill(
                playingIntent = false,
                skip = false,
                ended = false,
                playbackState = Player.STATE_BUFFERING,
                aheadCount = 2,
                elapsedMs = 10_500L,
                startedElapsedMs = 10_000L,
            ),
        )
    }

    @Test
    fun retryWavePlaybackErrorCoversSourcesNullRetryCountOfflineAndCode() {
        assertTrue(shouldRetryWavePlaybackError(true, "youtube", retryCount = 0, playWhenReady = true, offline = false, retryableCode = true))
        assertTrue(shouldRetryWavePlaybackError(true, "soundcloud", retryCount = 0, playWhenReady = true, offline = false, retryableCode = true))
        assertTrue(shouldRetryWavePlaybackError(true, null, retryCount = 0, playWhenReady = true, offline = false, retryableCode = true))
        assertFalse(shouldRetryWavePlaybackError(true, "local", retryCount = 0, playWhenReady = true, offline = false, retryableCode = true))
        assertFalse(shouldRetryWavePlaybackError(true, "youtube", retryCount = 1, playWhenReady = true, offline = false, retryableCode = true))
        assertFalse(shouldRetryWavePlaybackError(true, "youtube", retryCount = 0, playWhenReady = false, offline = false, retryableCode = true))
        assertFalse(shouldRetryWavePlaybackError(true, "youtube", retryCount = 0, playWhenReady = true, offline = true, retryableCode = true))
        assertFalse(shouldRetryWavePlaybackError(true, "youtube", retryCount = 0, playWhenReady = true, offline = false, retryableCode = false))
        assertFalse(shouldRetryWavePlaybackError(false, "youtube", retryCount = 0, playWhenReady = true, offline = false, retryableCode = true))
    }

    @Test
    fun waveNetworkFallbackRequiresThresholdAndLocalPool() {
        assertFalse(shouldEnterWaveNetworkFallback(0, hasLocalPool = true))
        assertFalse(shouldEnterWaveNetworkFallback(1, hasLocalPool = true))
        assertTrue(shouldEnterWaveNetworkFallback(WAVE_REMOTE_FALLBACK_THRESHOLD, hasLocalPool = true))
        assertTrue(shouldEnterWaveNetworkFallback(WAVE_REMOTE_FALLBACK_THRESHOLD + 1, hasLocalPool = true))
        assertFalse(shouldEnterWaveNetworkFallback(WAVE_REMOTE_FALLBACK_THRESHOLD, hasLocalPool = false))
    }

    @Test
    fun waveTraceAppendsOnlyNonZeroGenreTransitionAndFatigueMetrics() {
        val track = Track("sc:3", "Metrics Track", "Artist 3", source = "soundcloud")
        val base = WaveCandidate(
            recordingId = 3L,
            artistKey = "artist 3",
            track = track,
            taste = 0.5,
            affinity = 0.5,
            route = ready,
            explanation = WaveExplanation(0.2, 0.1, 0.0, 0.1, 0.0, false),
        )
        val plainTrace = base.waveTrace()
        assertFalse(plainTrace.contains("жанр"))
        assertFalse(plainTrace.contains("переход"))
        assertFalse(plainTrace.contains("усталость"))

        val positiveTrace = base.copy(
            explanation = WaveExplanation(
                0.2, 0.1, 0.0, 0.1, 0.0, false,
                genreBonus = 0.25,
                transitionPenalty = 0.30,
                fatiguePenalty = 0.20,
            ),
        ).waveTrace()
        assertTrue(positiveTrace.contains(" · жанр +0.25"))
        assertTrue(positiveTrace.contains(" · переход −0.30"))
        assertTrue(positiveTrace.contains(" · усталость −0.20"))

        val negativeGenreTrace = base.copy(
            explanation = WaveExplanation(
                0.2, 0.1, 0.0, 0.1, 0.0, false,
                genreBonus = -0.15,
            ),
        ).waveTrace()
        assertTrue(negativeGenreTrace.contains(" · жанр −0.15"))
        assertFalse(negativeGenreTrace.contains("переход"))
        assertFalse(negativeGenreTrace.contains("усталость"))
    }

    @Test
    fun waveConsecutivePlaybackFailureLimitStopsInfiniteSkipLoop() {
        assertFalse(shouldStopWaveAfterPlaybackFailures(0))
        assertFalse(shouldStopWaveAfterPlaybackFailures(WAVE_MAX_CONSECUTIVE_PLAYBACK_FAILURES - 1))
        assertTrue(shouldStopWaveAfterPlaybackFailures(WAVE_MAX_CONSECUTIVE_PLAYBACK_FAILURES))
        assertTrue(shouldStopWaveAfterPlaybackFailures(WAVE_MAX_CONSECUTIVE_PLAYBACK_FAILURES + 2))
    }

    @Test
    fun offlinePackageReadFailedCoversUnspecifiedIoAndDecodingFailures() {
        assertTrue(offlinePackageReadFailed(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertTrue(offlinePackageReadFailed(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertTrue(offlinePackageReadFailed(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertTrue(offlinePackageReadFailed(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertFalse(offlinePackageReadFailed(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test
    fun findNextPlayableWindowIndexRespectsShuffleRepeatAllCycleGuardAndRepeatOne() {
        val shuffleOrder = listOf(2, 0, 3, 1)
        val timeline = object : Timeline() {
            override fun getWindowCount(): Int = 4
            override fun getPeriodCount(): Int = 4
            override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window = window
            override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period = period
            override fun getIndexOfPeriod(uid: Any): Int = C.INDEX_UNSET
            override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
            override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
                if (repeatMode == Player.REPEAT_MODE_ONE) return windowIndex
                if (shuffleModeEnabled) {
                    val pos = shuffleOrder.indexOf(windowIndex)
                    if (pos < 0) return C.INDEX_UNSET
                    return if (pos + 1 < shuffleOrder.size) shuffleOrder[pos + 1]
                    else if (repeatMode == Player.REPEAT_MODE_ALL) shuffleOrder.first()
                    else C.INDEX_UNSET
                }
                return if (windowIndex + 1 < windowCount) windowIndex + 1
                else if (repeatMode == Player.REPEAT_MODE_ALL) 0
                else C.INDEX_UNSET
            }
        }

        // Repeat-All wraps from last index (3) -> skips unavailable 0 -> selects 1
        assertEquals(
            1,
            findNextPlayableWindowIndex(timeline, currentIndex = 3, repeatMode = Player.REPEAT_MODE_ALL, shuffleModeEnabled = false) {
                it != 0
            },
        )
        // Repeat-All cycle guard: all unavailable -> returns null instead of looping forever
        assertNull(
            findNextPlayableWindowIndex(timeline, currentIndex = 2, repeatMode = Player.REPEAT_MODE_ALL, shuffleModeEnabled = false) {
                false
            },
        )
        // Shuffle: at numeric last index (3), next in shuffle order [2, 0, 3, 1] is 1!
        assertEquals(
            1,
            findNextPlayableWindowIndex(timeline, currentIndex = 3, repeatMode = Player.REPEAT_MODE_OFF, shuffleModeEnabled = true) {
                true
            },
        )
        // Shuffle: from 2, skips unavailable 0 -> lands on 3
        assertEquals(
            3,
            findNextPlayableWindowIndex(timeline, currentIndex = 2, repeatMode = Player.REPEAT_MODE_OFF, shuffleModeEnabled = true) {
                it != 0
            },
        )
        // Repeat-One does not loop onto broken currentIndex; advances to next playable window
        assertEquals(
            2,
            findNextPlayableWindowIndex(timeline, currentIndex = 1, repeatMode = Player.REPEAT_MODE_ONE, shuffleModeEnabled = false) {
                it == 2
            },
        )
    }
}
