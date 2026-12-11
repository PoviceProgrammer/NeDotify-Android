package ru.nedotify.app.player

import android.util.Base64
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.nedotify.app.data.CatalogMatcher
import ru.nedotify.app.data.CatalogTrack
import ru.nedotify.app.data.HomeRecordingIdentity
import ru.nedotify.app.data.HomeRecordingIndex
import ru.nedotify.app.data.LibraryDatabase
import ru.nedotify.app.data.LibraryRepository
import ru.nedotify.app.data.MediaUrlPolicy
import ru.nedotify.app.data.MusicNetwork
import ru.nedotify.app.data.Preferences
import ru.nedotify.app.data.ResolutionIdentity
import ru.nedotify.app.data.ResolvedStream
import ru.nedotify.app.data.Track
import ru.nedotify.app.downloads.mediaResponseStatus
import okhttp3.Request

@UnstableApi
class WaveCandidatePlaybackProbeTest {
    @Test fun publicYouTubeWaveRoute(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("waveYouTube") == "true")
        val network = MusicNetwork()
        val youtube = ru.nedotify.app.data.InnerTubeClient(network)
        val controls = listOf("FGBhQbmPwH8" to "One More Time", "dQw4w9WgXcQ" to "Never Gonna Give You Up")
        for ((id, title) in controls) for (quality in listOf("high", "low")) {
            val track = Track("youtube:$id", title, source = "youtube", sourceId = id)
            var status: Int? = null
            val stream = try {
                withTimeoutOrNull(18_000) { youtube.resolve(track, quality) }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (error: Exception) { status = mediaResponseStatus(error); null }
            val accepted = try {
                stream != null && withTimeoutOrNull(4_000) { network.confirmWaveAudio(stream, "youtube") } == true
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (error: Exception) { status = mediaResponseStatus(error); false }
            val played = accepted && stream != null && decode(stream, network)
            Log.i(TAG, "wave-youtube id=$id quality=$quality resolved=${stream != null} status=$status accepted=$accepted played=$played")
        }
    }

    @Test fun diagnoseYouTubeAudio(): Unit = runBlocking {
        val encoded = InstrumentationRegistry.getArguments().getString("waveProbe")
        assumeTrue(!encoded.isNullOrBlank())
        val rows = JSONObject(Base64.decode(requireNotNull(encoded), Base64.DEFAULT).decodeToString())
            .getJSONArray("candidates")
        val network = MusicNetwork()
        val youtube = ru.nedotify.app.data.InnerTubeClient(network)
        val publicControl = Track("control", "One More Time", "Daft Punk",
            source = "youtube", sourceId = "FGBhQbmPwH8")
        for (index in listOf(11, 15, 23, -1)) {
            val matched = if (index < 0) publicControl else {
                val track = rows.getJSONObject(index).asTrack("deezer", index)
                probe(18_000) { ResolutionIdentity.admitted(track, youtube.search("${track.artist} ${track.title}")) }
            }
            if (matched == null) {
                Log.i(TAG, "youtube-diagnosis $index no-match")
                continue
            }
            val stream = try { withTimeoutOrNull(18_000) { youtube.resolve(matched) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    Log.i(TAG, "youtube-diagnosis $index resolver=${failure.javaClass.simpleName} status=${mediaResponseStatus(failure)}")
                    null
                }
            if (stream == null) continue
            val status = withContext(Dispatchers.IO) {
                listOf(null, "bytes=0-4095", "bytes=0-").map { range ->
                    val request = Request.Builder().url(stream.url).apply { range?.let { header("Range", it) } }.build()
                    try { network.mediaHttp.newCall(request).execute().use { it.code } }
                    catch (failure: Exception) { mediaResponseStatus(failure) }
                }
            }
            val origin = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
            Log.i(TAG, "youtube-diagnosis $index origin=$origin full=${status[0]} bounded=${status[1]} open=${status[2]} played=${decode(stream, network)}")
        }
    }

    @Test fun measurePublicFixture(): Unit = runBlocking {
        val encoded = InstrumentationRegistry.getArguments().getString("waveProbe")
        assumeTrue(!encoded.isNullOrBlank())
        val fixture = JSONObject(Base64.decode(requireNotNull(encoded), Base64.DEFAULT).decodeToString())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val network = MusicNetwork()
        val slots = Semaphore(3)
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val repository = LibraryRepository(context, database.library(), Preferences(context), network)
            val candidates = fixture.getJSONArray("candidates")
            coroutineScope {
                (0 until candidates.length()).map { index -> async {
                    slots.withPermit {
                        val row = candidates.getJSONObject(index)
                        val track = row.asTrack("deezer", index)
                        val query = "${track.artist} ${track.title}"
                        val (youtube, soundCloud) = coroutineScope {
                            val youtube = async { searchMatch(track) { repository.youtube.search(query) } }
                            val soundCloud = async { searchMatch(track) { repository.soundCloud.search(query) } }
                            youtube.await() to soundCloud.await()
                        }
                        repository.remember(track)
                        val stream = probe(24_000) { repository.resolve(track) }
                        val initialSource = stream?.url?.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                        val ok = stream?.let { decode(it, network) } == true
                        val alternate = if (stream != null && !ok) probe(24_000) {
                            repository.recoverPlayback(track, initialSource)
                        } else null
                        val played = ok || alternate?.let { decode(it, network) } == true
                        val source = if (ok) initialSource else alternate?.url?.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                        Log.i(TAG, "candidate $index ${row.getString("provider")} yt=$youtube sc=$soundCloud resolved=${stream != null} played=$played source=${source ?: "none"}")
                    }
                } }.awaitAll()
                val seeds = fixture.getJSONArray("seeds")
                (0 until seeds.length()).map { index -> async {
                    slots.withPermit {
                        val row = seeds.getJSONObject(index)
                        val track = row.asTrack(row.optString("source"), index)
                        val anchor = if (track.source == "youtube") track.sourceId else probe(18_000) {
                            val goal = CatalogTrack("wave-probe", track.id, track.title, listOf(track.artist),
                                durationMs = track.durationMs)
                            CatalogMatcher.match(goal, repository.youtube.search("${track.artist} ${track.title}"))?.track?.sourceId
                        }
                        val related = anchor?.let { id -> probe(18_000) { repository.youtube.related(id) } }
                        val indexOfRecordings = HomeRecordingIndex(listOf(track))
                        val artist = HomeRecordingIdentity.artistKey(track)
                        val count = related.orEmpty().count { candidate ->
                            HomeRecordingIdentity.artistKey(candidate).let { it.isNotBlank() && it != artist } &&
                                indexOfRecordings.add(candidate)
                        }
                        Log.i(TAG, "fallback $index anchor=${anchor != null} response=${related != null} tracks=$count")
                    }
                } }.awaitAll()
            }
        } finally { database.close() }
    }

    private fun JSONObject.asTrack(source: String, index: Int) = Track(
        id = "wave-probe:$index", title = optString("title"), artist = optString("artist"),
        durationMs = optLong("durationMs"), source = source, sourceId = optString("id"),
    )

    private suspend fun searchMatch(track: Track, search: suspend () -> List<Track>): String =
        probe(18_000) { if (ResolutionIdentity.admitted(track, search()) != null) "match" else "miss" } ?: "error"

    private suspend fun decode(stream: ResolvedStream, network: MusicNetwork): Boolean = withContext(Dispatchers.Main) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val upstream = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(network.mediaHttp))
        val player = ExoPlayer.Builder(context).setMediaSourceFactory(
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory(upstream)
        ).build()
        try {
            val item = MediaItem.Builder().setUri(stream.url).apply {
                stream.mimeType?.takeIf(String::isNotBlank)?.let(::setMimeType)
            }.build()
            player.setMediaItem(item)
            player.prepare()
            player.play()
            withTimeoutOrNull(15_000) {
                while (player.playerError == null) {
                    if (player.currentPosition >= 1_000 &&
                        player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return@withTimeoutOrNull true
                    delay(100)
                }
                false
            } == true
        } finally { player.release() }
    }

    private suspend fun <T> probe(timeoutMs: Long, call: suspend () -> T): T? = try {
        withTimeoutOrNull(timeoutMs) { call() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private companion object { const val TAG = "SonethWaveProbe" }
}
