package ru.nedotify.app.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WaveDataTest {
    @get:Rule val migration = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), LibraryDatabase::class.java,
    )

    @Test fun roomValidatesMigrationFromPopulatedVersionSeven() {
        val name = "wave-migration-7-8-test"
        migration.createDatabase(name, 7).use { db ->
            db.execSQL("""INSERT INTO tracks (id,title,artist,album,durationMs,source,sourceId,sourceUrl,localUri,
                coverUrl,favorite,addedAt,mimeType) VALUES
                ('old','Glass','Lumen','',180000,'local','','','content://fixture/old','',1,11,'audio/mpeg')""")
            db.execSQL("INSERT INTO playlists VALUES ('p','Сохранённый',11)")
            db.execSQL("INSERT INTO playlist_tracks VALUES ('p','old',0,1)")
            db.execSQL("INSERT INTO history VALUES ('old-listen','old',12,5000,0,1,1)")
        }
        migration.runMigrationsAndValidate(name, 8, true, LibraryDatabase.MIGRATION_7_8).use { db ->
            db.query("SELECT favorite, localUri FROM tracks WHERE id='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
                assertEquals("content://fixture/old", it.getString(1))
            }
            db.query("SELECT earlySkip, listenedMs FROM history WHERE id='old-listen'").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
                assertEquals(5_000L, it.getLong(1))
            }
            db.query("SELECT savedByUser FROM playlist_tracks WHERE trackId='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM wave_events").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }

    @Test fun blockAppliesToVerifiedReuploadsAndCanBeUndoneAfterDeletingTheOriginal(): Unit = runBlocking {
        withLibrary { dao ->
            val original = Track("wave-original", "Glass", "Lumen", durationMs = 180_000, source = "soundcloud", sourceId = "1")
            val repost = Track("wave-repost", "Lumen - Glass (Official Video)", "Uploader",
                durationMs = 182_000, source = "youtube", sourceId = "Z1234567890")
            dao.remember(original)
            dao.dislikeForWave(original, 10)
            dao.dislikeForWave(repost, 11)
            val blocked = dao.observeWaveBlocked().first().single()

            val link = requireNotNull(dao.waveRecordingLink(repost.id))
            assertEquals(blocked.id, link.recordingId)
            assertEquals("METADATA", link.reason)
            assertEquals(11L, link.linkedAt)
            assertEquals(10L, blocked.blockedAt)
            assertNotEquals(blocked.id, dao.registerWaveRecording(repost.copy(
                id = "wave-live", sourceId = "Z1234567891", title = "Lumen - Glass (Live)",
            ), 12))

            dao.deleteTrack(original.id)
            assertEquals(blocked.id, dao.observeWaveBlocked().first().single().id)
            dao.undoWaveDislike(blocked.id, 13)
            dao.undoWaveDislike(blocked.id, 14)
            assertTrue(dao.observeWaveBlocked().first().isEmpty())
            assertEquals(listOf("DISLIKE", "UNBLOCK"), dao.waveEventsSince(0).map { it.kind })
        }
    }

    @Test fun knownConflictsAndAmbiguousMetadataStaySeparate(): Unit = runBlocking {
        withLibrary { dao ->
            val base = Track("wave-conflict-a", "Shield", "Trior", durationMs = 210_000,
                source = "soundcloud", sourceId = "2")
            val a = dao.registerWaveRecording(base, 1, isrc = "GB-ABC-26-12345")
            val b = dao.registerWaveRecording(base.copy(id = "wave-conflict-b", sourceId = "3"), 2, isrc = "GBABC2612346")
            val c = dao.registerWaveRecording(base.copy(id = "wave-conflict-c", sourceId = "4"), 3)
            val alias = dao.registerWaveRecording(base.copy(id = "wave-conflict-reupload", source = "youtube",
                sourceId = "Z1234567892", durationMs = 0), 4, isrc = "GBABC2612345")
            assertEquals(3, setOf(a, b, c).size)
            assertEquals(a, alias)
            assertEquals("ISRC", dao.waveRecordingLink("wave-conflict-reupload")?.reason)
        }
    }

    @Test fun playlistReuploadsAreFamiliarButQueuedDiscoveriesAreNot(): Unit = runBlocking {
        withLibrary { dao ->
            val saved = Track("saved", "Glass", "Lumen", durationMs = 180_000, source = "soundcloud", sourceId = "1")
            val alias = saved.copy(id = "alias", source = "youtube", sourceId = "Z1234567890", title = "Glass (Official Video)")
            val newTrack = saved.copy(id = "discovery", title = "Second Song", sourceId = "2")
            dao.putPlaylist(Playlist("mix", "Saved mix"))
            dao.addToPlaylist("mix", saved)
            dao.ensureTracks(listOf(newTrack))
            val savedRecording = dao.registerWaveRecording(saved, 1)
            val aliasRecording = dao.registerWaveRecording(alias, 2)
            val newRecording = dao.registerWaveRecording(newTrack, 3)
            assertEquals(savedRecording, aliasRecording)
            assertEquals(setOf(savedRecording), dao.familiarWaveRecordings().toSet())
            assertFalse(HomeRecordingIndex(dao.familiarWaveTracks()).contains(newTrack))
            dao.rememberSession(newTrack, ListeningSession("new-listen", newTrack.id, 4, 1500, false))
            assertEquals(setOf(savedRecording, newRecording), dao.familiarWaveRecordings().toSet())
        }
    }

    @Test fun measuredEventsAreTimestampedAndCheckpointsAreIdempotent(): Unit = runBlocking {
        withLibrary { dao ->
            val track = Track("wave-events", "Events", "Lumen", durationMs = 180_000, source = "soundcloud")
            dao.favorite(track)
            dao.recordWaveEvent(track, WaveEventKind.SHOW, 1, "wave-session", "test-show")
            dao.recordWaveEvent(track, WaveEventKind.SHOW, 2, "wave-session", "test-show")
            dao.rememberSession(track, ListeningSession("empty-seek", track.id, 2, 0, true))
            val finished = ListeningSession("finished", track.id, 3, 60_000, true)
            dao.rememberSession(track, finished)
            dao.rememberSession(track, finished)
            dao.rememberSession(track, ListeningSession("skip", track.id, 4, 2_500, false, earlySkip = true))
            val events = dao.waveEventsSince(0)
            assertEquals(mapOf("SHOW" to 1, "FINISH" to 1, "EARLY_SKIP" to 1, "LIKE" to 1),
                events.groupingBy { it.kind }.eachCount())
            assertEquals(1L, events.single { it.kind == "SHOW" }.occurredAt)
            assertEquals("finished", events.single { it.kind == "FINISH" }.sessionId)
            assertEquals(1, events.map { it.recordingId }.distinct().size)
        }
    }

    @Test fun memoryReopensAndForgetsRemovedHistoryWithoutUnblockingCopies(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "wave-memory-${java.util.UUID.randomUUID()}"
        suspend fun withReopenedDatabase(action: suspend (LibraryDatabase) -> Unit) {
            val database = Room.databaseBuilder(context, LibraryDatabase::class.java, name).build()
            try { action(database) } finally { database.close() }
        }
        val now = System.currentTimeMillis()
        val track = Track("memory:a", "Glass", "Lumen", durationMs = 180_000, source = "local")
        val copy = track.copy(id = "memory:b", source = "youtube", sourceId = "Z1234567890")
        val session = ListeningSession("wave:one", track.id, now - 86_400_000, 45_000, false)
        val config = WaveRankingConfig()
        withReopenedDatabase { db ->
            val dao = db.library()
            dao.ensureTracks((1..12).map { track.copy(id = "prepared:$it", title = "Song $it") } + track + copy)
            assertTrue(dao.waveLibrary(now, config).memory.records.isEmpty())
            dao.rememberSession(track, session)
            dao.dislikeForWave(track, now)
        }
        withReopenedDatabase { db ->
            val dao = db.library()
            val id = dao.registerWaveRecording(copy, now)
            val snapshot = dao.waveLibrary(now, config, listOf(session))
            assertEquals(1, snapshot.sessions.size)
            assertFalse(snapshot.memory.allowed(id, now))
            assertTrue(id in snapshot.blocked)
            dao.deleteTrackHistory(track.id)
            assertTrue(dao.waveLibrary(now, config).memory.allowed(id, now))
            assertTrue(id in dao.waveLibrary(now, config).blocked)
            dao.undoWaveDislike(id, now)
            assertFalse(id in dao.waveLibrary(now, config).blocked)
        }
    }

    private suspend fun withLibrary(action: suspend (LibraryDao) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try { action(db.library()) } finally { db.close() }
    }
}
