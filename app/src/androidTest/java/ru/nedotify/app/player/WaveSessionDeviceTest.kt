package ru.nedotify.app.player

import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Rule
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.QueueSnapshotCodec
import ru.nedotify.app.data.Playlist
import ru.nedotify.app.data.QueueSnapshot
import ru.nedotify.app.data.WaveQueueCheckpoint
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.WaveEventKind
import ru.nedotify.app.data.mediaCacheKey
import ru.nedotify.app.testing.WaveRestartTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.sin

@UnstableApi
class WaveSessionDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @get:Rule val compose = createEmptyComposeRule()

    @Test fun queueGestureCommandsAppendRejectStaleRowsAndUndoTheExactOccurrence(): Unit = runBlocking {
        val app = restartFixture()
        val (a, b, c, d) = seed(app, 4)
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            fun MediaController.ids() = List(mediaItemCount) { getMediaItemAt(it).mediaId }
            suspend fun expectQueue(label: String, expected: List<String>) {
                val arrived = withTimeoutOrNull(8_000) {
                    while (!main { player.ids() == expected && player.currentMediaItem?.mediaId == b.id && !player.playWhenReady }) delay(70)
                    true
                }
                if (arrived != true) fail(main { "$label expected $expected at ${b.id}, got ${player.ids()} at ${player.currentMediaItem?.mediaId}" })
            }
            try {
                val initial = listOf(a, b, a, c)
                main { player.setMediaItems(initial.map { trackMediaItem(it) }, 1, 0) }
                expectQueue("Initial queue", initial.map(Track::id))

                val appended = main { player.sendCustomCommand(ADD_TO_QUEUE_COMMAND, Bundle().apply { putString(OFFLINE_TRACK_ID, d.id) }) }
                    .get(10, TimeUnit.SECONDS)
                assertEquals(SessionResult.RESULT_SUCCESS, appended.resultCode)
                val withTail = initial.map(Track::id) + d.id
                expectQueue("Append", withTail)

                suspend fun remove(stamp: Int) = main { player.sendCustomCommand(REMOVE_QUEUE_ROW_COMMAND, Bundle().apply {
                    putString(OFFLINE_TRACK_ID, a.id)
                    putInt(QUEUE_ROW_INDEX, 2)
                    putInt(QUEUE_STAMP, stamp)
                }) }.get(10, TimeUnit.SECONDS)

                assertNotEquals(SessionResult.RESULT_SUCCESS, remove(initial.map(Track::id).hashCode()).resultCode)
                val removal = remove(withTail.hashCode())
                assertEquals(SessionResult.RESULT_SUCCESS, removal.resultCode)
                expectQueue("Remove duplicate", listOf(a.id, b.id, c.id, d.id))
                val args = Bundle().apply { putLong(QUEUE_UNDO_TOKEN, removal.extras.getLong(QUEUE_UNDO_TOKEN)) }
                val restored = main { player.sendCustomCommand(UNDO_QUEUE_ROW_COMMAND, args) }.get(10, TimeUnit.SECONDS)
                assertEquals(SessionResult.RESULT_SUCCESS, restored.resultCode)
                expectQueue("Undo duplicate removal", withTail)
                val repeated = main { player.sendCustomCommand(UNDO_QUEUE_ROW_COMMAND, args) }.get(10, TimeUnit.SECONDS)
                assertNotEquals(SessionResult.RESULT_SUCCESS, repeated.resultCode)
            } finally { main { player.clearMediaItems(); player.release() } }
        }
    }

    @Test fun pressingWaveButtonStartsPlaybackWithinFiveSecondsWithLocalAudio(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        seed(app)
        app.repository.preferences.markWelcomeSkipped()
        app.repository.preferences.offline(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val player = connect(app)
                try {
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithText("Моя волна").fetchSemanticsNodes().isNotEmpty()
                    }
                    val started = android.os.SystemClock.elapsedRealtime()
                    compose.onNodeWithText("Моя волна").performClick()
                    waitFor(player, 5_000) { playingAudio() && currentPosition > 0 && hasNextMediaItem() }
                    val audio = android.os.SystemClock.elapsedRealtime() - started
                    android.util.Log.i("WaveBench", "button playingMs=$audio")
                    assertTrue("Wave button to audio took ${audio}ms", audio < 5_000)
                } finally { main { player.pause(); player.release() } }
            }
        } finally { app.repository.preferences.offline(false) }
    }

    @Test fun measureLocalStart(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        seed(app)
        app.repository.preferences.offline(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val player = connect(app)
                try {
                    repeat(10) { trial ->
                        val before = main { player.currentMediaItem?.mediaId }
                        val began = android.os.SystemClock.elapsedRealtime()
                        start(player)
                        var pair = 0L
                        withTimeout(12_000) {
                            while (!main {
                                val changed = currentChanged(player, before)
                                if (changed && pair == 0L && player.hasNextMediaItem()) {
                                    pair = android.os.SystemClock.elapsedRealtime() - began
                                }
                                changed && pair > 0 && player.playingAudio() && player.currentPosition > 0
                            }) delay(5)
                        }
                        val audio = android.os.SystemClock.elapsedRealtime() - began
                        android.util.Log.i("WaveBench", "trial=$trial pair=$pair audio=$audio")
                        main { player.pause() }
                        waitFor(player) { !isPlaying && !playWhenReady }
                    }
                } finally { main { player.pause(); player.release() } }
            }
        } finally { app.repository.preferences.offline(false) }
    }

    private fun currentChanged(player: MediaController, before: String?) =
        player.currentMediaItem?.mediaId?.let { it != before } == true

    @Test fun queueShowsMoreThanEightTracksAndBalancesFamiliarOnes(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val tracks = seed(app)
        val familiar = tracks.take(2).mapTo(mutableSetOf(), Track::id)
        val dao = app.repository.dao
        dao.putPlaylist(Playlist("wave-queue-test", "Saved fixture"))
        tracks.take(2).forEach { dao.addToPlaylist("wave-queue-test", it) }
        app.repository.preferences.offline(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val player = connect(app)
                try {
                    start(player)
                    waitFor(player, 16_000) { playingAudio() && mediaItemCount >= 10 }
                    val firstTen = main { (0 until 10).map { player.getMediaItemAt(it).mediaId } }
                    assertFalse(firstTen.first() in familiar)
                    assertEquals(tracks.map(Track::id).toSet(), firstTen.toSet())
                    assertTrue(firstTen.take(6).any { it in familiar })
                } finally { main { player.pause(); player.release() } }
            }
        } finally { app.repository.preferences.offline(false) }
    }

    @Test fun threeAudibleManualSkipsChangeTheFirstUnprotectedSlot(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        seed(app, 18)
        app.repository.preferences.offline(true)
        app.repository.audioSettings.update { it.copy(crossfadeSeconds = 0) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val player = connect(app)
                try {
                    start(player)
                    waitFor(player, 20_000) { playingAudio() && mediaItemCount >= 13 }
                    val skipped = mutableSetOf<String>()
                    repeat(3) { step ->
                        waitFor(player, 12_000) { playingAudio() && currentPosition >= 1_500 && currentMediaItemIndex == step }
                        val before = main { (0..3).map { player.getMediaItemAt(step + it).mediaId } }
                        skipped += before.first()
                        val began = android.os.SystemClock.elapsedRealtime()
                        main { player.seekToNextMediaItem() }
                        waitFor(player) { playingAudio() && currentMediaItem?.mediaId == before[1] }
                        if (step == 2) {
                            waitFor(player, 7_000) { currentMediaItemIndex == 3 && getMediaItemAt(5).mediaId != before[3] }
                            val visible = android.os.SystemClock.elapsedRealtime() - began
                            val target = main { player.getMediaItemAt(5).mediaId }
                            assertEquals(before[2], main { player.getMediaItemAt(4).mediaId })
                            assertTrue(main { (4 until player.mediaItemCount).none { player.getMediaItemAt(it).mediaId in skipped } })
                            waitFor(player, 25_000) { playingAudio() && currentMediaItem?.mediaId == target && currentPosition > 0 }
                            val heard = android.os.SystemClock.elapsedRealtime() - began
                            android.util.Log.i("WaveBench", "thirdSkip listMs=$visible playingMs=$heard distance=2")
                        }
                    }
                    assertEquals(3, app.repository.dao.waveEventsSince(0).filter {
                        it.kind == WaveEventKind.EARLY_SKIP.name && it.trackId in skipped
                    }.distinctBy { it.sessionId }.size)
                } finally { main { player.pause(); player.release() } }
            }
        } finally { app.repository.preferences.offline(false) }
    }

    @Test fun likeReplacesSecondSuccessorOnFullQueueWhilePreservingManualMove(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val tracks = seed(app, 18)
        val dao = app.repository.dao
        app.repository.preferences.offline(true)
        app.repository.audioSettings.update { it.copy(crossfadeSeconds = 0) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val player = connect(app)
                try {
                    start(player)
                    waitFor(player, 20_000) { playingAudio() && mediaItemCount >= 13 }
                    val original = main { (0..12).map { player.getMediaItemAt(it).mediaId } }
                    val current = tracks.first { it.id == original[0] }
                    val alternate = tracks.first { it.id !in original }
                    main { player.moveMediaItem(8, 4) }
                    waitFor(player) { getMediaItemAt(4).mediaId == original[8] }
                    dao.putPlaylist(Playlist("wave-related", "Synthetic neighbors"))
                    dao.addToPlaylist("wave-related", current)
                    dao.addToPlaylist("wave-related", alternate)
                    val began = android.os.SystemClock.elapsedRealtime()
                    dao.favorite(current)
                    waitFor(player, 12_000) { getMediaItemAt(2).mediaId == alternate.id }
                    val visible = android.os.SystemClock.elapsedRealtime() - began
                    assertEquals(original[0], main { player.currentMediaItem?.mediaId })
                    assertEquals(original[1], main { player.getMediaItemAt(1).mediaId })
                    assertEquals(original[8], main { player.getMediaItemAt(4).mediaId })
                    assertEquals(13, main { player.mediaItemCount })
                    waitFor(player, 24_000) { playingAudio() && currentMediaItem?.mediaId == alternate.id && currentPosition > 0 }
                    val heard = android.os.SystemClock.elapsedRealtime() - began
                    android.util.Log.i("WaveBench", "like listMs=$visible playingMs=$heard distance=2")
                    main { player.pause() }
                    waitFor(player) { !isPlaying && !playWhenReady }
                    dao.favorite(current)
                    delay(1_000)
                    assertFalse(main { player.playWhenReady })
                } finally { main { player.pause(); player.release() } }
            }
        } finally {
            app.repository.preferences.offline(false)
            dao.deletePlaylist("wave-related")
        }
    }

    @Test fun restartingASingleTrackWaveNeverUnpausesTheSeed(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val tracks = seed(app)
        val original = tracks.first()
        tracks.drop(1).forEach { app.repository.dao.deleteTrack(it.id) }
        app.repository.preferences.offline(true)
        val old = QueueSnapshot(listOf(original.id), 0, original.id, Player.REPEAT_MODE_OFF, false, listOf(0), 900,
            WaveQueueCheckpoint(System.currentTimeMillis()))
        app.repository.preferences.saveQueue(QueueSnapshotCodec.encode(old))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val player = connect(app)
                try {
                    waitFor(player, 16_000) { sessionExtras.getBoolean(WAVE_ACTIVE) && currentMediaItem?.mediaId == original.id }
                    val command = main { player.sendCustomCommand(START_WAVE_COMMAND, Bundle.EMPTY) }
                    val failed = command.get(25, TimeUnit.SECONDS)
                    assertEquals(androidx.media3.session.SessionError.ERROR_BAD_VALUE, failed.resultCode)
                    assertNotNull(failed.extras.getString(WAVE_START_ERROR))
                    assertTrue(main { !player.playWhenReady && player.mediaItemCount == 1 && player.currentMediaItem?.mediaId == original.id })
                    app.repository.dao.ensureTracks(listOf(tracks[1]))
                    val oneCandidate = main { player.sendCustomCommand(START_WAVE_COMMAND, Bundle.EMPTY) }.get(25, TimeUnit.SECONDS)
                    assertEquals(androidx.media3.session.SessionError.ERROR_BAD_VALUE, oneCandidate.resultCode)
                    assertTrue(main { !player.playWhenReady && player.mediaItemCount == 1 })
                    app.repository.dao.ensureTracks(listOf(tracks[2]))
                    start(player)
                    waitFor(player, 16_000) { playingAudio() && currentMediaItem?.mediaId != original.id && hasNextMediaItem() }
                    assertNotEquals(original.id, main { player.getMediaItemAt(0).mediaId })
                } finally { main { player.pause(); player.release() } }
            }
        } finally { app.repository.preferences.offline(false) }
    }

    @Test fun appendingAtTheTailDoesNotInterruptAnActiveCrossfade(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val tracks = seed(app)
        ActivityScenario.launch(MainActivity::class.java).use {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val (decks, incoming) = main {
                fun player() = ExoPlayer.Builder(app).build().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
                }
                val second = player()
                DualDeckPlayer(app, player(), second, scope).apply {
                    configure(AudioSettings(crossfadeSeconds = 4, autoplay = true))
                    setMediaItems(tracks.take(2).map { trackMediaItem(it) })
                    prepare()
                    play()
                } to second
            }
            try {
                val next = tracks[1].id
                withTimeout(25_000) {
                    while (!main {
                        if (!incoming.isPlaying || decks.active.currentMediaItem?.mediaId != tracks[0].id) false
                        else {
                            val tail = listOf(trackMediaItem(tracks[2]))
                            decks.appendMediaItems(tail)
                            assertTrue(decks.replaceUpcoming(2, tail, listOf(trackMediaItem(tracks[3]))))
                            assertEquals(tracks[3].id, incoming.getMediaItemAt(2).mediaId)
                            assertTrue(incoming.isPlaying)
                            assertEquals(next, incoming.currentMediaItem?.mediaId)
                            true
                        }
                    }) delay(50)
                }
                withTimeout(15_000) {
                    while (!main { decks.active.currentMediaItem?.mediaId == next && decks.isPlaying && decks.mediaItemCount == 3 }) delay(70)
                }
                println("wave-device appended during active crossfade")
            } finally { main { decks.release(); scope.cancel() } }
        }
    }

    @Test fun playsThroughLockDozeCrossfadeAndRapidSkips(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val rows = seed(app)
        app.repository.audioSettings.update { it.copy(crossfadeSeconds = 2) }
        val deepIdleEnabled = shell("dumpsys deviceidle enabled deep").trim() == "1"
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            try {
                start(player)
                waitFor(player) { playingAudio() && currentPosition >= 500 && hasNextMediaItem() }
                assertTrue(main { player.sessionExtras.getBoolean(WAVE_ACTIVE) })
                assertNotNull(main { player.currentMediaItem?.mediaMetadata?.extras?.getString(WAVE_TRACE) })
                val initial = main { player.currentMediaItem?.mediaId }
                waitFor(player, 18_000) { playingAudio() && currentMediaItem?.mediaId != initial && hasNextMediaItem() }
                assertTrue(PlaybackDiagnostics.dump().contains("wave.handover"))
                println("wave-device crossfade and refill passed")

                repeat(12) {
                    waitFor(player) { hasNextMediaItem() }
                    val cursor = main { player.currentMediaItemIndex }
                    main { player.seekToNextMediaItem() }
                    waitFor(player) { currentMediaItemIndex != cursor }
                }
                waitFor(player) { playingAudio() && hasNextMediaItem() }
                println("wave-device 12 skips passed")

                main { player.pause() }
                waitFor(player) { !isPlaying && !playWhenReady }
                val position = main { player.currentPosition }
                delay(1_750)
                assertFalse(main { player.playWhenReady })
                assertTrue(main { player.currentPosition - position in 0..200 })
                main { player.play() }
                waitFor(player) { playingAudio() }
                println("wave-device manual pause passed")

                shell("dumpsys battery unplug")
                if (!deepIdleEnabled) shell("dumpsys deviceidle enable deep")
                shell("input keyevent KEYCODE_SLEEP")
                val power = app.getSystemService(PowerManager::class.java)
                withTimeout(12_000) { while (power.isInteractive) delay(100) }
                var force = ""
                repeat(6) {
                    if (!power.isDeviceIdleMode) {
                        force = shell("dumpsys deviceidle force-idle deep").trim()
                        delay(450)
                    }
                }
                assertEquals(force, "IDLE", shell("dumpsys deviceidle get deep").trim())
                val locked = main { player.currentMediaItem?.mediaId to player.currentPosition }
                delay(2_000)
                assertTrue(main { player.playingAudio() &&
                    (player.currentMediaItem?.mediaId != locked.first || player.currentPosition >= locked.second + 750) })
                assertTrue(shell("dumpsys activity services ${app.packageName}").contains("isForeground=true"))
                shell("dumpsys deviceidle unforce")
                if (!deepIdleEnabled) shell("dumpsys deviceidle disable deep")
                shell("dumpsys battery reset")
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
                println("wave-device locked screen, forced Doze and media foreground service passed")

                val beforeDislike = main { player.currentMediaItem?.mediaId }
                app.repository.dao.dislikeForWave(rows.first { it.id == beforeDislike }, System.currentTimeMillis())
                waitFor(player) { playingAudio() && currentMediaItem?.mediaId != beforeDislike && hasNextMediaItem() }
                assertTrue(app.repository.dao.waveEventsSince(0).any { it.kind == WaveEventKind.SHOW.name })
                println("wave-device live cluster dislike passed")
            } finally {
                main { player.pause(); player.release() }
                shell("dumpsys deviceidle unforce")
                if (!deepIdleEnabled) shell("dumpsys deviceidle disable deep")
                shell("dumpsys battery reset")
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
            }
        }
    }

    @Test fun continuesAcrossNetworkLossAndRecovery(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        seed(app)
        val wifi = shell("settings get global wifi_on").trim()
        val data = shell("settings get global mobile_data").trim()
        val airplane = shell("cmd connectivity airplane-mode").trim()
        assumeTrue(airplane == "disabled")
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            try {
                waitForNetwork(app, true)
                start(player)
                waitFor(player, 16_000) { playingAudio() && hasNextMediaItem() }
                shell("cmd connectivity airplane-mode enable")
                shell("svc wifi disable")
                waitForNetwork(app, false)
                println("wave-device verified loss of the validated network")
                val offline = main { player.currentMediaItemIndex }
                waitFor(player) { hasNextMediaItem() }
                main { player.seekToNextMediaItem() }
                waitFor(player, 16_000) { playingAudio() && currentMediaItemIndex != offline && hasNextMediaItem() }
                restoreNetwork(wifi, data)
                waitForNetwork(app, true)
                println("wave-device verified return of the validated network")
                val returning = main { player.currentMediaItemIndex }
                waitFor(player, 20_000) { playingAudio() && currentMediaItemIndex != returning && hasNextMediaItem() }
                println("wave-device network loss and return passed")
            } finally {
                restoreNetwork(wifi, data)
                main { player.pause(); player.release() }
            }
        }
    }

    @Test fun brokenAudioImmediatelyUsesCompleteCache(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val broken = File(app.filesDir, "broken-wave.wav").apply { writeText("Invalid WAV fixture") }
        val first = Track("wave:broken", "Broken WAV", "First artist", favorite = false, source = "local",
            localUri = Uri.fromFile(broken).toString(), mimeType = "audio/wav")
        val ready = Track("wave:cached", "Cached WAV", "Other artist", favorite = true, source = "soundcloud", mimeType = "audio/wav")
        app.repository.dao.ensureTracks(listOf(first, ready))
        withContext(Dispatchers.IO) {
            val bytes = waveAudio()
            val cache = app.audioCache
            val size = bytes.size.toLong()
            val key = mediaCacheKey(ready.id, "https://example.invalid/audio.wav")
            if (cache.isCached(key, 0, size)) return@withContext
            val hole = cache.startReadWrite(key, 0, size)
            try {
                val file = cache.startFile(key, 0, size)
                file.writeBytes(bytes)
                cache.commitFile(file, size)
                val metadata = ContentMetadataMutations()
                ContentMetadataMutations.setContentLength(metadata, size)
                cache.applyContentMetadataMutations(key, metadata)
            } finally { cache.releaseHoleSpan(hole) }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                start(player)
                waitFor(player, 12_000) { playingAudio() && currentMediaItem?.mediaId == ready.id && currentPosition >= 500 }
                assertTrue(PlaybackDiagnostics.dump().lineSequence().any { "playerError" in it && first.id in it })
                assertTrue(main { player.currentMediaItem?.mediaMetadata?.extras?.getString(WAVE_TRACE).orEmpty().contains("кеш аудио") })
                println("wave-device broken route to cached audio in ${android.os.SystemClock.elapsedRealtime() - started} ms including 500 ms of audio")
            } finally { main { player.pause(); player.release() } }
        }
    }

    @Test fun seedLegacyV2(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        seed(app)
        app.repository.preferences.offline(true)
        app.repository.preferences.saveQueue("""{"version":2,"ids":["wave:0","wave:1"],"index":1,"currentId":"wave:1","position":2300,"shuffleOrder":[0,1]}""")
        println("wave-device seeded v2 pid=${Process.myPid()}")
    }

    @Test fun readLegacyV2AndSeedV3(): Unit = runBlocking {
        val app = restartFixture()
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            waitFor(player) { currentMediaItem?.mediaId == "wave:1" && currentPosition == 2300L && !playWhenReady }
            main { player.release() }
        }
        app.repository.preferences.saveQueue("""{"version":3,"queue":{"ids":["wave:0","wave:1"],"index":0,"currentId":"wave:0","shuffleOrder":[0,1]},"position":1700}""")
        println("wave-device restored v2 and seeded v3 pid=${Process.myPid()}")
    }

    @Test fun readLegacyV3AndSeedWave(): Unit = runBlocking {
        val app = restartFixture()
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            try {
                waitFor(player) { currentMediaItem?.mediaId == "wave:0" && currentPosition == 1700L && !playWhenReady }
                start(player)
                waitFor(player) { playingAudio() && sessionExtras.getBoolean(WAVE_ACTIVE) && hasNextMediaItem() }
                main { player.pause() }
                waitFor(player) { !isPlaying && !playWhenReady }
                val resumePosition = 2_300L
                main { player.seekTo(resumePosition) }
                withTimeout(8_000) {
                    while (QueueSnapshotCodec.decode(app.repository.preferences.queue())?.let {
                        it.wave != null && it.positionMs == resumePosition
                    } != true) delay(50)
                }
                val saved = requireNotNull(QueueSnapshotCodec.decode(app.repository.preferences.queue()))
                assertTrue("Legacy restart fixture should have local audio", saved.currentId.startsWith("wave:"))
                File(app.filesDir, "wave-expected").writeText("${saved.currentId}\n${saved.positionMs}")
            } finally { main { player.release() } }
        }
        println("wave-device restored v3 and wrote wave pid=${Process.myPid()}")
    }

    @Test fun readWaveAfterProcessRestart(): Unit = runBlocking {
        val app = restartFixture()
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            try {
                val (expected, position) = File(app.filesDir, "wave-expected").readLines()
                waitFor(player, 16_000) {
                    currentMediaItem?.mediaId == expected && !playWhenReady && sessionExtras.getBoolean(WAVE_ACTIVE)
                }
                assertEquals(position.toLong(), main { player.currentPosition })
                assertNotNull(main { player.currentMediaItem?.mediaMetadata?.extras?.getString(WAVE_TRACE) })
                main { player.prepare(); player.play() }
                waitFor(player, 16_000) { playingAudio() && hasNextMediaItem() && currentMediaItem?.mediaId == expected }
            } finally { main { player.pause(); player.release() } }
        }
        app.repository.preferences.offline(false)
        println("wave-device restored wave pid=${Process.myPid()}")
    }

    private suspend fun restartFixture(): NeDotifyApp {
        assumeTrue(instrumentation is WaveRestartTestRunner)
        return fixture()
    }

    private suspend fun fixture(): NeDotifyApp = (instrumentation.targetContext.applicationContext as NeDotifyApp)
        .also { it.awaitUiBootstrap() }

    private suspend fun resetRuntimeFixture(app: NeDotifyApp) {
        app.repository.preferences.saveQueue("")
        val dao = app.repository.dao
        val ids = (0 until 18).map { "wave:$it" } + listOf("wave:broken", "wave:cached")
        val fixtureRecordings = ids.mapNotNull { dao.waveRecordingLink(it)?.recordingId }.toSet()
        dao.observeWaveBlocked().first().filter { it.id in fixtureRecordings }.forEach {
            dao.undoWaveDislike(it.id, System.currentTimeMillis())
        }
        dao.deletePlaylist("wave-queue-test")
        dao.deletePlaylist("wave-related")
        ids.forEach { dao.deleteTrack(it) }
    }

    private suspend fun start(player: MediaController) {
        val result = main { player.sendCustomCommand(START_WAVE_COMMAND, Bundle.EMPTY) }.get(20, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
    }

    private suspend fun connect(app: NeDotifyApp): MediaController = main {
        MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    }.get(45, TimeUnit.SECONDS)

    private suspend fun waitFor(player: MediaController, millis: Long = 8_000, verify: MediaController.() -> Boolean) {
        withTimeout(millis) { while (!main { player.verify() }) delay(70) }
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    private fun MediaController.playingAudio() = isPlaying && playbackState == Player.STATE_READY &&
        currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)

    private fun restoreNetwork(wifi: String, data: String) {
        shell("cmd connectivity airplane-mode disable")
        if (wifi == "1") shell("svc wifi enable")
        if (data == "1") shell("svc data enable")
    }

    private suspend fun waitForNetwork(app: NeDotifyApp, connected: Boolean) {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        withTimeout(50_000) {
            while ((manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) != connected) {
                delay(120)
            }
        }
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private suspend fun seed(app: NeDotifyApp, size: Int = 10): List<Track> = withContext(Dispatchers.IO) {
        val data = waveAudio()
        val tracks = (0 until size).map { index ->
            val file = File(app.filesDir, "wave-fixture-$index.wav").apply { writeBytes(data) }
            Track("wave:$index", "Wave test $index", "Synthetic performer $index", durationMs = 8_500,
                source = "local", localUri = Uri.fromFile(file).toString(), mimeType = "audio/wav")
        }
        app.repository.dao.ensureTracks(tracks)
        tracks
    }

    private fun waveAudio(): ByteArray {
        val sampleRate = 16_000
        val count = sampleRate * 17 / 2
        val result = ByteBuffer.allocate(44 + count * 2).order(ByteOrder.LITTLE_ENDIAN)
        fun text(value: String) { result.put(value.toByteArray(Charsets.US_ASCII)) }
        text("RIFF"); result.putInt(result.capacity() - 8); text("WAVEfmt "); result.putInt(16)
        result.putShort(1); result.putShort(1); result.putInt(sampleRate); result.putInt(sampleRate * 2)
        result.putShort(2); result.putShort(16); text("data"); result.putInt(count * 2)
        repeat(count) { result.putShort((sin(it * 0.1728) * 1_000).toInt().toShort()) }
        return result.array()
    }
}
