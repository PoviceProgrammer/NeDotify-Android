package ru.nedotify.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.testing.FixtureStorageContext
import java.nio.file.Files
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SoundCloudPlaylistImportNativeTest {
    @Test fun shareTextOpensShortLinkAndCommitsPublicTracksIncludingUnavailableAudio() = runBlocking {
        val short = "https://on.soundcloud.com/ExampleShare123"
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            val body = when (request.url.host to request.url.encodedPath) {
                "on.soundcloud.com" to "/ExampleShare123" -> {
                    response.code(302).header("Location", "https://soundcloud.com/artist/sets/mix?utm_source=clipboard")
                    ""
                }
                "soundcloud.com" to "/" -> """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                "a-v2.sndcdn.com" to "/assets/player.js" -> """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                "api-v2.soundcloud.com" to "/resolve" -> {
                    assertEquals("https://soundcloud.com/artist/sets/mix", request.url.queryParameter("url"))
                    """{"id":42,"kind":"playlist","title":"Fixture","track_count":2,"tracks":[
                       {"id":1,"streamable":true,"title":"First","duration":180000,"permalink_url":"https://soundcloud.com/artist/first","user":{"username":"Artist"}},
                       {"id":2,"streamable":false,"policy":"BLOCK","sharing":"public","title":"Second","duration":180000,"permalink_url":"https://soundcloud.com/artist/second","user":{"username":"Artist"}}]}"""
                }
                else -> throw java.io.IOException("Unexpected fixture request")
            }
            response.body(body.toResponseBody()).build()
        }.build())
        withRepository(network) { repository ->
            val preview = repository.playlistLinks.preview("Послушай мой плейлист\n<$short>\u200B", PlaylistPlatform.SOUNDCLOUD)
            assertEquals(listOf("1", "2"), preview.tracks.map { it.id })
            assertTrue(preview.warning.orEmpty().contains("1 из 2"))
            assertCommitted(repository, preview)
            val disabled = runCatching {
                repository.playlistLinks.preview("https://music.yandex.ru/users/test/playlists/103", PlaylistPlatform.SOUNDCLOUD)
            }.exceptionOrNull() as SourceFailure
            assertTrue(disabled.message.orEmpty().contains("временно недоступен"))
        }
    }

    @Test fun liveSharedPlaylistImportsEveryReturnedPublicTrack() = runBlocking {
        val raw = InstrumentationRegistry.getArguments().getString("liveSoundCloudPlaylist")
        assumeTrue(!raw.isNullOrBlank())
        withRepository(MusicNetwork()) { repository ->
            val preview = withTimeout(60_000) {
                repository.playlistLinks.preview(checkNotNull(raw), PlaylistPlatform.SOUNDCLOUD)
            }
            assertTrue(preview.tracks.isNotEmpty())
            assertCommitted(repository, preview)
            println("SoundCloud live playlist imported and saved: ${preview.tracks.size} tracks")
        }
    }

    private suspend fun assertCommitted(repository: LibraryRepository, preview: ParsedPlaylistPreview) {
        val id = UUID.randomUUID().toString()
        val request = CatalogImportCheckpoint(id, preview.provider, preview.title, preview.tracks,
            options = PlaylistTransferOptions(skipDuplicates = false))
        val controller = repository.catalogImport
        val job = checkNotNull(controller.startLink(request))
        withTimeout(120_000) { job.join() }
        val result = controller.state.value
        assertNull(result.error)
        assertFalse(result.paused)
        assertEquals(preview.tracks.size, result.completed)
        assertEquals(0, result.unavailable)
        assertEquals(preview.tracks.map { it.key }, repository.dao.playlistTracks(id).map { it.id })
    }

    private suspend fun withRepository(network: MusicNetwork, block: suspend (LibraryRepository) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "sc-playlist-import-").toFile()
        val context = FixtureStorageContext(base, root)
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            block(LibraryRepository(context, database.library(), Preferences(context), network))
        } finally {
            database.close()
            root.deleteRecursively()
        }
    }
}
