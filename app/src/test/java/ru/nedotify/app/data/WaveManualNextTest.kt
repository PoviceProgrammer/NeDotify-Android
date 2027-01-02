package ru.nedotify.app.data

import java.lang.invoke.MethodHandles
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.player.ListeningHistory

class WaveManualNextTest {
    @Test fun pendingAndPersistedManualNextHaveTheSameEffectAfterAnIdenticalCheckpoint() = runBlocking {
        val track = Track("manual-next", "Song", "Artist", durationMs = 180_000, source = "local", favorite = true)
        val link = WaveRecordingLink(track.id, 42, "local", "", "NEW", 1_000)
        val events = mutableMapOf<String, WaveEvent>()
        var stored: ListeningSession? = null
        // Run the DAO's transaction logic and snapshot reader, substituting only Room's SQL operations.
        val type = LibraryDao::class.java
        val dao = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            if (method.isDefault) MethodHandles.lookup().unreflectSpecial(method, type).bindTo(proxy).invokeWithArguments(*args)
            else when (method.name) {
                "track" -> track
                "put", "advanceSession" -> Unit
                "session" -> stored
                "insertSession" -> {
                    if (stored == null) stored = (args[0] as ListeningSession).copy()
                    Unit
                }
                "waveRecordingLink" -> link
                "waveRecording" -> null
                "insertWaveEvent" -> {
                    val event = args[0] as WaveEvent
                    events.putIfAbsent(event.id, event)
                    Unit
                }
                "waveRows" -> listOf(DiscoveryCandidate(track))
                "libraryWaveLinks" -> listOf(link)
                "waveSessions" -> listOfNotNull(stored)
                "waveEventsSince" -> events.values.toList()
                "observeWaveBlocked" -> flowOf(emptyList<WaveRecording>())
                "allPlaylistLinks" -> emptyList<PlaylistTrack>()
                else -> error("Unexpected DAO operation ${method.name}")
            }
        } as LibraryDao
        val config = WaveRankingConfig()
        var elapsed = 0L
        val updates = mutableListOf<ListeningSession>()
        val history = ListeningHistory({ elapsed }, { 1_000L + elapsed }, updates::add)
        history.transition(track.id, false, wave = true)
        history.playing(true)
        elapsed = 15_000
        history.checkpoint()
        dao.rememberSession(track, updates.single())
        val now = 16_000L
        suspend fun profile(pending: List<ListeningSession> = emptyList()) =
            waveTaste(dao.waveLibrary(now, config, pending), emptyList(), now, config)
        val interrupted = profile()
        assertTrue(events.isEmpty())
        history.transition("next", false, userSkippedPrevious = true)
        val pending = profile(listOf(updates.last()))
        assertTrue(pending.recordings.getValue(42L) < interrupted.recordings.getValue(42L))
        repeat(2) { dao.rememberSession(track, updates.last()) }
        assertEquals("MANUAL_NEXT", events.values.single().kind)
        assertEquals(pending, profile(listOf(updates.last())))
        assertEquals(pending, profile())
    }
}
