package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URI

/** Opt-in diagnostic, not part of the deterministic regression gate. */
class LiveProviderProbeTest {
    @Test fun liveSoundCloudPlaylistPreview() = runBlocking {
        assumeTrue(System.getProperty("nedotify.live.probes") == "true" && System.getenv("NEDOTIFY_LIVE_PROBES") == "1")
        val raw = System.getenv("NEDOTIFY_LIVE_SOUNDCLOUD_PLAYLIST")
        assumeTrue(!raw.isNullOrBlank())
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            fun path(url: okhttp3.HttpUrl): String =
                if (url.host == "on.soundcloud.com") "/<short-link>"
                else url.encodedPath.replace(Regex("/s-[A-Za-z0-9_-]+"), "/<secret>")
            println("SC playlist ${request.url.host}${path(request.url)} -> ${response.code} ${path(response.request.url)}")
            if (request.url.encodedPath == "/resolve" && response.isSuccessful) {
                runCatching { JSONObject(response.peekBody(2L * 1024 * 1024).string()) }.getOrNull()?.let { data ->
                    println("SC playlist resolve kind=${data.optText("kind")} total=${data.optInt("track_count")} embedded=${data.optJSONArray("tracks")?.length()}")
                }
            }
            response
        }.build())
        var link = PlaylistLink.parse(raw!!) as PlaylistLink.SoundCloud
        repeat(4) {
            if (link.url.host != "soundcloud.com") {
                val location = checkNotNull(network.redirectLocation(link.url))
                link = PlaylistLink.parse(checkNotNull(link.url.resolve(location)).toString()) as PlaylistLink.SoundCloud
            }
        }
        val result = SoundCloudClient(network).playlist(link.url.toString())
        println("SC playlist preview tracks=${result.tracks.size}")
        check(result.tracks.isNotEmpty())
    }

    @Test fun liveWaveYouTubeAudioRequestShapes(): Unit = runBlocking {
        assumeTrue(System.getProperty("nedotify.live.probes")=="true" && System.getenv("NEDOTIFY_LIVE_PROBES")=="1")
        val network = MusicNetwork()
        val probeId = System.getenv("NEDOTIFY_LIVE_YOUTUBE_ID") ?: "FGBhQbmPwH8"
        val track = Track("control", "Public audio probe", "", source = "youtube", sourceId = probeId)
        val stream = try { InnerTubeClient(network).resolve(track) } catch (failure: Exception) {
            println("wave-youtube-host resolver=${failure.javaClass.simpleName} status=${ru.nedotify.app.downloads.mediaResponseStatus(failure)}")
            return@runBlocking
        }
        val ranges = listOf(null, "bytes=0-4095", "bytes=0-", "bytes=0-16383", "bytes=0-65535",
            "bytes=0-262143", "bytes=0-1048575", "bytes=65536-131071",
            "bytes=786432-851967", "bytes=786432-1048575", "bytes=1048576-1114111")
        val statuses = ranges.map { range ->
            val request = Request.Builder().url(stream.url).apply { range?.let { header("Range", it) } }.build()
            try { network.mediaHttp.newCall(request).execute().use { it.code } }
            catch (failure: Exception) { ru.nedotify.app.downloads.mediaResponseStatus(failure) }
        }
        println("wave-youtube-host full=${statuses[0]} bounded=${statuses[1]} open=${statuses[2]}")
        println("youtube-range-sizes " + ranges.drop(3).zip(statuses.drop(3)))
    }

    @Test fun liveUniversalYouTubeSearch() = runBlocking {
        assumeTrue(System.getProperty("nedotify.live.probes")=="true" && System.getenv("NEDOTIFY_LIVE_PROBES")=="1")
        val youtube = InnerTubeClient(MusicNetwork())
        for (query in listOf("портреты", "портрет", "Moonlight")) {
            val tracks = youtube.searchMusicPage(query, null, null).results.filterIsInstance<MusicSearchHit.Recording>()
            check(tracks.any { it.track.title.contains(query, true) }) { "No matching tracks for $query" }
            check(tracks.any { it.track.durationMs > 0 }) { "No durations for $query" }
        }
        val artists = youtube.searchMusicPage("XXXTENTACION", CatalogKind.ARTIST, null).results
        val albums = youtube.searchMusicPage("10:13", CatalogKind.ALBUM, null).results
        check(artists.filterIsInstance<MusicSearchHit.Catalog>().any { it.entry is CatalogArtist && it.entry.title == "XXXTENTACION" })
        check(albums.filterIsInstance<MusicSearchHit.Catalog>().any { it.entry is CatalogAlbum && it.entry.title == "10:13" })
        println("YouTube Music: Russian exact and partial tracks, English tracks, artists and albums")
    }

    @Test fun liveYouTubeMusicCatalog() = runBlocking {
        assumeTrue(System.getProperty("nedotify.live.probes")=="true" && System.getenv("NEDOTIFY_LIVE_PROBES")=="1")
        val youtube = InnerTubeClient(MusicNetwork())
        val artist = youtube.searchCatalog("XXXTENTACION", CatalogKind.ARTIST).filterIsInstance<CatalogArtist>()
            .first { it.title.equals("XXXTENTACION", true) }
        val page = youtube.artistPage(artist.key)
        check(page.profile.artist.key == artist.key && page.profile.artist.artwork.isNotBlank())
        check(page.profile.description.isNotBlank() && page.profile.tracks.isNotEmpty())
        check(page.profile.tracks.any { it.durationMs > 0 })
        val discography = youtube.artistReleases(page)
        check(discography.any { it.type == ReleaseType.ALBUM })
        val artistAlbum = youtube.albumPage(discography.first { it.type == ReleaseType.ALBUM }.key)
        check(artistAlbum.album.artists.any { it.key == artist.key } && artistAlbum.tracks.isNotEmpty())
        val results = youtube.searchCatalog("10:13", CatalogKind.ALBUM).filterIsInstance<CatalogAlbum>()
        val sameTitle = results.filter { it.title == "10:13" }
        check(sameTitle.map { it.artistLabel }.distinct().size > 1)
        val album = sameTitle.first { it.artistLabel.equals("Pharaoh", true) }
        val release = youtube.albumPage(album.key)
        check(release.album.artwork.isNotBlank() && release.album.artistLabel.equals("Pharaoh", true))
        check(release.album.year == 2025 && release.album.trackCount == 20 && release.tracks.size == 20)
        check(release.tracks.all { it.durationMs > 0 })
        println("YouTube Music: ${page.profile.tracks.size} artist tracks, ${discography.size} releases, ${sameTitle.size} exact album-title matches, ${release.tracks.size} ordered album tracks")
    }

    @Test fun liveSourceReadiness()=runBlocking {
        assumeTrue(System.getProperty("nedotify.live.probes")=="true" && System.getenv("NEDOTIFY_LIVE_PROBES")=="1")
        val trace=JSONArray()
        val network=MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
            chain.proceed(chain.request()).also {response->
                val text=response.peekBody(4L*1024*1024).string()
                trace.put(JSONObject().put("host",response.request.url.host).put("path",response.request.url.encodedPath)
                    .put("status",response.code).put("length",text.length)
                    .put("clientIdMatches",Regex("client_id[:=]\\s*\"([A-Za-z0-9]{32})\"").findAll(text).count()))
            }
        }.build())
        val report=JSONObject()
        for(source in listOf("soundcloud","youtube")) {
            val result=JSONObject()
            try {
                val list=if(source=="soundcloud")SoundCloudClient(network).search("NCS") else InnerTubeClient(network).search("NCS")
                result.put("searchCount",list.size)
                val track=list.firstOrNull()?:throw SourceFailure("No search results")
                val stream=if(source=="soundcloud")SoundCloudClient(network).resolve(track) else InnerTubeClient(network).resolve(track)
                network.http.newCall(Request.Builder().url(stream.url).header("Range","bytes=0-8191").build()).execute().use {
                    result.put("http",it.code)
                    result.put("contentType",it.header("Content-Type"))
                    result.put("readable",it.isSuccessful && (it.body?.source()?.readByteArray(128)?.isNotEmpty()==true))
                    result.put("hls",stream.mimeType=="application/x-mpegURL")
                }
                if(stream.mimeType=="application/x-mpegURL") {
                    var manifestUrl=stream.url
                    for(depth in 0 until 3) {
                        val manifest=network.get(manifestUrl)
                        if(!manifest.startsWith("#EXTM3U"))throw SourceFailure("Invalid HLS manifest")
                        val entry=manifest.lineSequence().map(String::trim).firstOrNull {it.isNotBlank() && !it.startsWith('#')}?:throw SourceFailure("Empty HLS manifest")
                        val next=URI(manifestUrl).resolve(entry).toString()
                        if(manifest.contains("#EXTINF")) {
                            network.http.newCall(Request.Builder().url(next).header("Range","bytes=0-8191").build()).execute().use {chunk->
                                result.put("firstChunkReadable",chunk.isSuccessful && (chunk.body?.source()?.readByteArray(128)?.isNotEmpty()==true))
                            }
                            break
                        }
                        manifestUrl=next
                    }
                }
            } catch(error:Exception) {result.put("error",error.message?:error.javaClass.simpleName)}
            report.put(source,result)
        }
        report.put("trace",trace)
        val file=File("build/reports/provider-probe.json");file.parentFile?.mkdirs();file.writeText(report.toString(2))
        println(report.toString(2))
        check(listOf("soundcloud","youtube").any {source->
            val result=report.getJSONObject(source)
            !result.has("error") && result.optBoolean("readable") &&
                (!result.optBoolean("hls") || result.optBoolean("firstChunkReadable"))
        }) {"No provider returned readable media; see build/reports/provider-probe.json"}
    }
}
