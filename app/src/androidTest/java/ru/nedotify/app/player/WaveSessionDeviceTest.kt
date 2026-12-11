package ru.nedotify.app.player

import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.QueueSnapshotCodec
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

    @Test fun playsThroughLockDozeNetworkChangesCrossfadeAndRapidSkips(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val rows = seed(app)
        app.repository.audioSettings.update { it.copy(crossfadeSeconds = 2) }
        val wifi = shell("settings get global wifi_on").trim()
        val data = shell("settings get global mobile_data").trim()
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

                shell("input keyevent KEYCODE_SLEEP")
                shell("dumpsys battery unplug")
                shell("dumpsys deviceidle force-idle")
                assertEquals("IDLE", shell("dumpsys deviceidle get deep").trim())
                val locked = main { player.currentMediaItem?.mediaId to player.currentPosition }
                delay(2_000)
                assertTrue(main { player.playingAudio() &&
                    (player.currentMediaItem?.mediaId != locked.first || player.currentPosition >= locked.second + 750) })
                assertTrue(shell("dumpsys activity services ${app.packageName}").contains("isForeground=true"))
                shell("dumpsys deviceidle unforce")
                shell("dumpsys battery reset")
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
                println("wave-device locked screen, forced Doze and media foreground service passed")

                shell("svc wifi disable")
                shell("svc data disable")
                waitForNetwork(app, false)
                val offline = main { player.currentMediaItemIndex }
                waitFor(player) { hasNextMediaItem() }
                main { player.seekToNextMediaItem() }
                waitFor(player) { playingAudio() && currentMediaItemIndex != offline && hasNextMediaItem() }
                restoreNetwork(wifi, data)
                waitForNetwork(app, true)
                val returning = main { player.currentMediaItemIndex }
                waitFor(player, 17_000) { playingAudio() && currentMediaItemIndex != returning && hasNextMediaItem() }
                println("wave-device network loss and return passed")

                val beforeDislike = main { player.currentMediaItem?.mediaId }
                app.repository.dao.dislikeForWave(rows.first { it.id == beforeDislike }, System.currentTimeMillis())
                waitFor(player) { playingAudio() && currentMediaItem?.mediaId != beforeDislike && hasNextMediaItem() }
                assertTrue(app.repository.dao.waveEventsSince(0).any { it.kind == WaveEventKind.SHOW.name })
                println("wave-device live cluster dislike passed")
            } finally {
                main { player.pause(); player.release() }
                restoreNetwork(wifi, data)
                shell("dumpsys deviceidle unforce")
                shell("dumpsys battery reset")
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
            }
        }
    }

    @Test fun brokenAudioImmediatelyUsesCompleteCache(): Unit = runBlocking {
        val app = restartFixture()
        resetRuntimeFixture(app)
        val broken = File(app.filesDir, "broken-wave.wav").apply { writeText("Invalid WAV fixture") }
        val first = Track("wave:broken", "Broken WAV", "First artist", favorite = true, source = "local",
            localUri = Uri.fromFile(broken).toString(), mimeType = "audio/wav")
        val ready = Track("wave:cached", "Cached WAV", "Other artist", source = "soundcloud", mimeType = "audio/wav")
        app.repository.dao.ensureTracks(listOf(first, ready))
        withContext(Dispatchers.IO) {
            val bytes = waveAudio()
            val cache = app.audioCache
            val size = bytes.size.toLong()
            val key = mediaCacheKey(ready.id, "https://example.invalid/audio.wav")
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
                waitFor(player, 4_000) { playingAudio() && currentMediaItem?.mediaId == ready.id && currentPosition >= 500 }
                assertTrue(PlaybackDiagnostics.dump().lineSequence().any { "playerError" in it && first.id in it })
                assertTrue(main { player.currentMediaItem?.mediaMetadata?.extras?.getString(WAVE_TRACE).orEmpty().contains("кеш аудио") })
                println("wave-device broken route to cached audio in ${android.os.SystemClock.elapsedRealtime() - started} ms including 500 ms of audio")
            } finally { main { player.pause(); player.release() } }
        }
    }

    @Test fun seedLegacyV2(): Unit = runBlocking {
        val app = restartFixture()
        seed(app)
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
                withTimeout(8_000) {
                    while (QueueSnapshotCodec.decode(app.repository.preferences.queue())?.wave == null) delay(50)
                }
                val saved = requireNotNull(QueueSnapshotCodec.decode(app.repository.preferences.queue()))
                File(app.filesDir, "wave-expected").writeText(saved.currentId)
            } finally { main { player.release() } }
        }
        println("wave-device restored v3 and wrote wave pid=${Process.myPid()}")
    }

    @Test fun readWaveAfterProcessRestart(): Unit = runBlocking {
        val app = restartFixture()
        ActivityScenario.launch(MainActivity::class.java).use {
            val player = connect(app)
            try {
                val expected = File(app.filesDir, "wave-expected").readText()
                waitFor(player) { currentMediaItem?.mediaId == expected && !playWhenReady && sessionExtras.getBoolean(WAVE_ACTIVE) }
                assertNotNull(main { player.currentMediaItem?.mediaMetadata?.extras?.getString(WAVE_TRACE) })
                main { player.prepare(); player.play() }
                waitFor(player) { playingAudio() && hasNextMediaItem() }
            } finally { main { player.pause(); player.release() } }
        }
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
        ((0 until 10).map { "wave:$it" } + listOf("wave:broken", "wave:cached")).forEach { app.repository.dao.deleteTrack(it) }
    }

    private suspend fun start(player: MediaController) {
        val result = main { player.sendCustomCommand(START_WAVE_COMMAND, Bundle.EMPTY) }.get(20, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
    }

    private suspend fun connect(app: NeDotifyApp): MediaController = main {
        MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    }.get(12, TimeUnit.SECONDS)

    private suspend fun waitFor(player: MediaController, millis: Long = 8_000, verify: MediaController.() -> Boolean) {
        withTimeout(millis) { while (!main { player.verify() }) delay(70) }
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    private fun MediaController.playingAudio() = isPlaying && playbackState == Player.STATE_READY &&
        currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)

    private fun restoreNetwork(wifi: String, data: String) {
        if (wifi == "1") shell("svc wifi enable")
        if (data == "1") shell("svc data enable")
    }

    private suspend fun waitForNetwork(app: NeDotifyApp, connected: Boolean) {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        withTimeout(15_000) {
            while ((manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) != connected) {
                delay(120)
            }
        }
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private suspend fun seed(app: NeDotifyApp): List<Track> = withContext(Dispatchers.IO) {
        val data = waveAudio()
        val tracks = (0 until 10).map { index ->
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
