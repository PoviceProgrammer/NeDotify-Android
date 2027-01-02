package ru.nedotify.app.player

import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.*

class WaveContinuityTest {
    @Test fun exhaustedCatalogueUsesOldestPlayableAndKeepsDislikesAndFailuresExcluded() {
        val local = WavePlaybackRoute("local", Long.MAX_VALUE, true)
        fun candidate(id: Long, artist: String, lastPlayed: Long) = WaveCandidate(id, artist,
            Track("test:$id", "Track $id", artist, source = "local"), 0.0, 0.0, local, lastPlayed = lastPlayed)
        val rows = listOf(candidate(1, "artist-a", 50), candidate(2, "artist-b", 30),
            candidate(3, "artist-c", 20), candidate(4, "artist-d", 10))
        val state = WaveSelection(history = rows.map(WaveCandidate::exposure), blocked = setOf(4))
        assertEquals(2L, waveEmergency(rows, state, setOf("test:1"), WaveRankingConfig())?.recordingId)
        assertEquals(3L, waveEmergency(rows, state.copy(queued = listOf(rows[1].exposure())),
            setOf("test:1"), WaveRankingConfig())?.recordingId)
        assertNull(waveEmergency(rows, state, setOf("test:1", "test:2", "test:3"), WaveRankingConfig()))
    }

    @Test fun waveCheckpointKeepsPositionAndDebugMetadataWithoutChangingPlainV2OrV3() {
        val original = QueueSnapshot(listOf("one", "two"), 1, "two", 0, false, listOf(0, 1), 1234)
        val wave = original.copy(wave = WaveQueueCheckpoint(1200, mapOf("two" to "Резерв")))
        assertEquals(wave, QueueSnapshotCodec.decode(QueueSnapshotCodec.encode(wave)))
        assertEquals(original, QueueSnapshotCodec.decode(QueueSnapshotCodec.encode(original)))
        val legacy = """{"version":2,"ids":["one","two"],"index":1,"currentId":"two","position":1234,"shuffleOrder":[0,1]}"""
        assertEquals(original, QueueSnapshotCodec.decode(legacy))
    }
}
