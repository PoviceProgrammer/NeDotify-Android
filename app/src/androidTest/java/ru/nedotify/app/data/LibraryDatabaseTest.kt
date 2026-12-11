package ru.nedotify.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryDatabaseTest {
    private lateinit var database:LibraryDatabase
    @Before fun create() {database=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,LibraryDatabase::class.java).build()}
    @After fun close(){database.close()}
    @Test fun playlistTransferAppendsInOrderAndFavoriteImportIsIdempotent() = runBlocking {
        val dao = database.library()
        val original = Track("local:original", "Original", source = "local")
        val first = Track("soundcloud:first", "First", "An artist", durationMs = 180_000, source = "soundcloud")
        val second = Track("youtube:second", "Second", source = "youtube")
        val equivalent = first.copy(id = "youtube:equivalent", source = "youtube")
        dao.putPlaylist(Playlist("existing", "Personal name"))
        dao.addToPlaylist("existing", original)
        val request = CatalogImportCheckpoint("operation", "spotify", "External name", emptyList(),
            options = PlaylistTransferOptions(PlaylistTransferTarget.ExistingPlaylist, "existing"))
        dao.commitTransferredTrack(request, first)
        assertTrue(dao.isTransferDuplicate(request, first))
        assertTrue(dao.isTransferDuplicate(request, equivalent))
        assertFalse(dao.isTransferDuplicate(request.copy(options = request.options?.copy(skipDuplicates = false)), equivalent))
        dao.commitTransferredTrack(request, second)
        assertEquals(listOf(original.id, first.id, second.id), dao.playlistTracks("existing").map { it.id })
        assertEquals("Personal name", dao.allPlaylists().single().name)
        val favorites = request.copy(options = PlaylistTransferOptions(PlaylistTransferTarget.Favorites))
        dao.commitTransferredTrack(favorites, first)
        dao.commitTransferredTrack(favorites, first)
        assertTrue(dao.track(first.id)?.favorite == true)
        assertFalse(dao.hasPlaylist("operation"))
    }

    @Test fun explicitReaddWorksWhileLateCheckpointFromBeforeDeletionIsRejected()=runBlocking {
        val dao=database.library()
        val track=Track("soundcloud:readd-test","Again",source="soundcloud")
        dao.put(track);DeletedTracks.mark(track.id);dao.deleteTrack(track.id)
        dao.refresh(listOf(track));assertNull(dao.track(track.id))
        dao.favorite(track);assertTrue(dao.track(track.id)!!.favorite)
        dao.rememberSession(track,ListeningSession("stale-readd",track.id,1,5000,false))
        assertTrue(dao.allSessions().isEmpty())
        dao.putPlaylist(Playlist("readd-p","Again"));dao.addToPlaylist("readd-p",track)
        assertEquals(listOf(track.id),dao.playlistTracks("readd-p").map {it.id})
        dao.rememberSession(track,ListeningSession("fresh-readd",track.id,System.currentTimeMillis()+1,1000,false))
        assertEquals(listOf("fresh-readd"),dao.allSessions().map {it.id})
    }
    @Test fun favoritePlaylistOrderAndMeasuredHistory()=runBlocking {
        val dao=database.library()
        val a=Track("local:a","Длинное название трека",source="local",localUri="content://media/1")
        val b=Track("local:b","Второй",source="local",localUri="content://media/2")
        dao.putAll(listOf(a,b));dao.toggleFavorite(a.id)
        assertTrue(dao.track(a.id)!!.favorite)
        dao.putPlaylist(Playlist("p","Мой плейлист"));dao.addToPlaylist("p",b);dao.addToPlaylist("p",a);dao.addToPlaylist("p",b)
        assertEquals(listOf(b.id,a.id),dao.playlistTracks("p").map {it.id})
        assertTrue(dao.track(a.id)!!.favorite)
        dao.putSession(ListeningSession("session",a.id,1,1500,false));dao.putSession(ListeningSession("session",a.id,1,3000,false))
        assertEquals(3000L,dao.listenedMs().first())
        dao.deletePlaylist("p");assertEquals(2,dao.allTracks().size)
    }
    @Test fun importIsWeakUntilAnExplicitSaveAndOlderCheckpointsCannotClearFeedback() = runBlocking {
        val dao = database.library()
        val track = Track("soundcloud:taste", "Track", "Artist", source = "soundcloud")
        val playlist = Playlist("taste-p", "Taste")
        assertFalse(dao.observeHomeTasteAvailable().first())
        dao.importPlaylist(playlist, listOf(track))
        assertTrue(dao.observeHomeTasteAvailable().first())
        assertFalse(dao.allDiscoveryCandidates(1000L).single().playlistSaved)
        dao.addToPlaylist(playlist.id, track)
        assertTrue(dao.allDiscoveryCandidates(1000L).single().playlistSaved)
        assertEquals(1, dao.allPlaylistLinks().size)
        val checkpoint = ListeningSession("taste-listen", track.id, 1000L, 5000L, false)
        dao.putSession(checkpoint.copy(selectedByUser = true, earlySkip = true))
        dao.putSession(checkpoint.copy(listenedMs = 1000L))
        assertEquals(checkpoint.copy(selectedByUser = true, earlySkip = true), dao.session(checkpoint.id))
        dao.removeFromPlaylist(playlist.id, track.id)
        assertFalse(dao.allDiscoveryCandidates(1000L).single().playlistLinked)
    }
    @Test fun staleFavoriteCannotOverwriteUpdatedMetadataAndReimportPreservesUserData()=runBlocking {
        val dao=database.library()
        val stale=Track("document:a","Старое имя",source="local",localUri="content://audio/1",addedAt=123)
        dao.put(stale)
        dao.refresh(listOf(stale.copy(title="Новое имя",addedAt=999)))
        dao.favorite(stale)
        assertEquals("Новое имя",dao.track(stale.id)!!.title)
        dao.refresh(listOf(stale.copy(title="После импорта",addedAt=999)))
        val refreshed=dao.track(stale.id)!!
        assertEquals("После импорта",refreshed.title);assertTrue(refreshed.favorite);assertEquals(123L,refreshed.addedAt)
        dao.ensureTracks(listOf(stale));assertEquals(refreshed,dao.track(stale.id))
    }
    @Test fun batchRefreshPreservesFavoritesBeyondSqliteParameterLimitAndPlaylistRemainsLive()=runBlocking {
        val dao=database.library()
        val tracks=(0..1100).map {Track("local:$it","Трек $it",source="local",favorite=it==1000)}
        dao.putAll(tracks);dao.refresh(tracks.map {it.copy(title="Обновлён",favorite=false)})
        assertEquals(1101,dao.allTracks().size);assertTrue(dao.track("local:1000")!!.favorite)
        dao.putPlaylist(Playlist("p","До"));dao.addToPlaylist("p",dao.track("local:1000")!!)
        assertEquals(1,dao.observePlaylist("p").first().size)
        dao.renamePlaylist("p","После");assertEquals("После",dao.playlists().first().single().playlist.name)
        dao.deletePlaylist("p");assertTrue(dao.observePlaylist("p").first().isEmpty());assertEquals(1101,dao.allTracks().size)
    }
    @Test fun pausedOrReplacedGenerationCannotBeCompletedByAnOldWorker()=runBlocking {
        val dao=database.library();val track=Track("soundcloud:one","Трек",source="soundcloud")
        dao.put(track);dao.putDownload(OfflineDownload(track.id,"old","downloading"))
        dao.downloadProgress(track.id,"old",100,1000,10f)
        assertEquals(1,dao.pauseDownload(track.id,"old","paused-generation"))
        assertEquals(0,dao.completeDownload(track.id,"old",1000,1000))
        assertEquals(0,dao.completeDownload(track.id,"paused-generation",1000,1000))
        dao.downloadProgress(track.id,"old",1000,1000,100f)
        dao.downloadInterrupted(track.id,"old")
        assertEquals("paused",dao.download(track.id)!!.state);assertEquals(100L,dao.download(track.id)!!.bytes)
        assertTrue(dao.completedDownloads(listOf(track.id)).isEmpty())
        dao.putDownload(OfflineDownload(track.id,"new","downloading"))
        assertEquals(1,dao.completeDownload(track.id,"new",1000,1000))
        assertEquals(0,dao.pauseDownload(track.id,"new","late-pause"))
        val completed=dao.completedDownloads(listOf(track.id)).single()
        assertEquals(1000L,completed.bytes)
        assertEquals(1000L,completed.total)
        assertEquals(100f,completed.percent)
        dao.deleteDownload(track.id,"old");assertNotNull(dao.download(track.id))
        dao.deleteDownload(track.id,"new");assertNotNull(dao.track(track.id))
    }
}
