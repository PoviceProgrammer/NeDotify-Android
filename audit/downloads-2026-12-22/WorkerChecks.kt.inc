private val yt = Track("youtube:TW9d8vYrVFQ", "Sky High", "Elektronomia",
        durationMs = 2_000, source = "youtube", sourceId = "TW9d8vYrVFQ")
    private val sc = Track("soundcloud:42", "Fixture", "Artist", durationMs = 2_000,
        source = "soundcloud", sourceId = "42")

    private fun report(value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply { putString("audit", value) })
    }

    private suspend fun runWorker(network: MusicNetwork, track: Track, rounds: Int = 1, checkPlayback: Boolean = false): OfflineDownload =
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            var row = checkNotNull(repository.dao.download(track.id))
            for (n in 1..rounds) {
                val started = android.os.SystemClock.elapsedRealtime()
                val worker = if (n == 1) buildTrackWorker(context, downloads, repository,
                    workDataOf(TrackDownloadWorker.KEY_SLOT_WORKER to true, TrackDownloadWorker.KEY_SLOT_INDEX to 0),
                    UUID.randomUUID()) else buildTrackWorker(context, downloads, repository,
                    workDataOf("trackId" to track.id), UUID.fromString(row.generation))
                withTimeout(150_000L) { worker.doWork() }
                row = checkNotNull(repository.dao.download(track.id))
                val actual = listOf("youtube","soundcloud","lmusic").firstOrNull {
                    row.uri.isNotBlank() && MediaUrlPolicy.accepts(it, row.uri)
                }
                val time = android.os.SystemClock.elapsedRealtime() - started
                val delay = (row.retryNotBefore - System.currentTimeMillis()).coerceAtLeast(0)
                val count = downloads.storage.bytes(track.id)
                val hls = row.mimeType.contains("mpegURL",true)
                report("round=$n state="+row.state+" target="+track.source+" media=$actual hls=$hls bytes=$count waitMs=$delay workerMs=$time")
                if (row.state == "complete") {
                    val files = downloads.storage.keys(track.id).flatMap { downloads.storage.cache.getCachedSpans(it) }
                    val onDisk = files.sumOf { checkNotNull(it.file).length() }
                    report("files="+files.size+" diskBytes="+onDisk+" roomBytes="+row.bytes)
                    assertEquals(row.bytes, onDisk)
                    if (checkPlayback) {
                        val scId = if (track.source == "soundcloud") track.sourceId else
                            repository.dao.providerMappings(track.id).firstOrNull { it.source == "soundcloud" }?.sourceId
                        report("publicSoundCloudId="+scId?.toLongOrNull())
                        readOffline(context, downloads, row)
                        if (InstrumentationRegistry.getArguments().getString("exportAudit") == "true") {
                            val uri = AudioFileExporter(context).export(track,
                                OfflineAsset(track.id, row.uri, row.mimeType, row.generation), downloads.storage, true)
                            try {
                                android.media.MediaMetadataRetriever().use { m ->
                                    m.setDataSource(context,uri)
                                    val duration = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                                    val title = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                                    val length = context.contentResolver.openFileDescriptor(uri,"r")!!.use { it.statSize }
                                    report("exportBytes=$length durationMs=$duration titleMatch="+(title == track.title))
                                    assertEquals(track.title, title)
                                    assertTrue(length > 0 && kotlin.math.abs(duration-track.durationMs)<5000L)
                                }
                            } finally { context.contentResolver.delete(uri,null,null) }
                        }
                    }
                }
                if (row.state != "queued") break
            }
            row
        }

    private suspend fun readOffline(context: Context, downloads: Downloads, row: OfflineDownload) {
        val source = DefaultMediaSourceFactory(downloads.storage.factory(row.trackId, online=false))
        withContext(Dispatchers.Main) {
            val player = ExoPlayer.Builder(context).setMediaSourceFactory(source).build()
            try {
                player.volume = 0f
                player.setMediaItem(MediaItem.Builder().setUri(row.uri).setMimeType(row.mimeType.ifBlank { null }).build())
                player.prepare()
                player.play()
                suspend fun reach(limit: Long) = withTimeout(15_000) {
                    while (player.currentPosition < limit || !player.isPlaying) {
                        player.playerError?.let { throw it }
                        delay(25)
                    }
                }
                reach(1000)
                val start = player.currentPosition
                val target = player.duration - 6000
                check(target > 2000)
                player.seekTo(target)
                reach(target + 1000)
                report("offlineMs="+start+" durationMs="+player.duration+" seekMs="+target+" reachedMs="+player.currentPosition)
            } finally { player.release() }
        }
    }

    private fun ytNetwork(json: String, onRead: (String) -> Unit = {}) = soundCloudMockNetwork { r ->
        when (r.url.encodedPath) {
            "/youtubei/v1/player" -> jsonResponse(r, 200, json)
            "/search/tracks" -> jsonResponse(r, 200, """{"collection":[]}""")
            "/one","/two" -> {
                onRead(r.url.encodedPath)
                binaryResponse(r, 200, "audio/mp4", toneM4a)
            }
            else -> null
        }
    }

    private fun player(id: String, formats: String) = """{"playabilityStatus":{"status":"OK"},
        "videoDetails":{"videoId":"$id","lengthSeconds":"2"},"streamingData":{"adaptiveFormats":[$formats]}}"""
    private fun format(path: String, rate: Int) =
        """{"mimeType":"audio/mp4","bitrate":$rate,"url":"https://rr1.googlevideo.com/$path"}"""

    @Test fun youtubeRejectsConflictingVideoId() = runBlocking {
        val row = runWorker(ytNetwork(player("aaaaaaaaaaa", format("one",128000))), yt)
        assertNotEquals("Conflicting videoDetails.videoId was published", "complete", row.state)
    }

    @Test fun youtubeChoosesValidSecondFormat() = runBlocking {
        val variants = format("one?expire=1",192000) + "," + format("two",128000)
        val reads = mutableListOf<String>()
        val row = runWorker(ytNetwork(player(yt.sourceId, variants)) { reads.add(it) }, yt)
        report("requests=$reads")
        assertEquals("complete", row.state)
        assertEquals(listOf("/two"), reads)
    }

    @Test fun youtubeSecondFormatControl() = runBlocking {
        val row = runWorker(ytNetwork(player(yt.sourceId, format("two",128000))), yt)
        assertEquals("complete", row.state)
    }

    @Test fun youtubeOtherFormatOnRepeated403() = runBlocking {
        val variants = format("one",192000) + "," + format("two",128000)
        val reads = mutableListOf<String>()
        val network = ytNetwork(player(yt.sourceId, variants)) {
            reads.add(it)
            if (it == "/one") throw MediaAccessFailure(403)
        }
        val row = runWorker(network, yt, rounds=2)
        report("requests=$reads")
        assertEquals("complete", row.state)
    }

    @Test fun youtubeInvalidJsonIsNotHttp200Error() = runBlocking {
        val row = runWorker(ytNetwork("not-json"), yt)
        report("http200Message="+row.error.contains("HTTP 200"))
        assertFalse(row.error.contains("HTTP 200"))
    }

    @Test fun soundcloudRejectsConflictingTrackId() = runBlocking {
        val network = soundCloudMockNetwork { r ->
            when(r.url.encodedPath) {
                "/tracks/42" -> jsonResponse(r,200,"""{"id":123,"media":{"transcodings":[{"url":"https://api.soundcloud.com/play","format":{"protocol":"progressive"}}]}}""")
                "/play" -> jsonResponse(r,200,"""{"url":"https://cf-media.sndcdn.com/tone.m4a"}""")
                "/tone.m4a" -> binaryResponse(r,200,"audio/mp4",toneM4a)
                else -> null
            }
        }
        assertNotEquals("Conflicting track.id was published","complete",runWorker(network,sc).state)
    }

    private suspend fun scFallback(init: Boolean, reset: Boolean) {
        val initLine = if (init) "#EXT-X-MAP:URI=\"init.mp4\"\n" else ""
        val manifest = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:2\n"+initLine+"#EXTINF:2,\none.m4s\n#EXT-X-ENDLIST\n"
        val backup = AtomicInteger()
        val segment = AtomicInteger()
        val network = soundCloudMockNetwork { r ->
            when (r.url.encodedPath) {
                "/tracks/42" -> jsonResponse(r,200,"""{"id":42,"media":{"transcodings":[
                    {"url":"https://api.soundcloud.com/hls","format":{"protocol":"hls"}},
                    {"url":"https://api.soundcloud.com/backup","format":{"protocol":"progressive"}}]}}""")
                "/hls" -> jsonResponse(r,200,"""{"url":"https://playback.media-streaming.soundcloud.cloud/a.m3u8"}""")
                "/a.m3u8" -> jsonResponse(r,200,manifest,"application/x-mpegURL")
                "/init.mp4" -> binaryResponse(r,200,"audio/mp4",toneM4a.copyOfRange(0,512))
                "/one.m4s" -> {
                    segment.incrementAndGet()
                    if (reset) throw java.io.IOException("Connection reset")
                    jsonResponse(r,502,"{}")
                }
                "/backup" -> {
                    backup.incrementAndGet()
                    jsonResponse(r,200,"""{"url":"https://cf-media.sndcdn.com/tone.m4a"}""")
                }
                "/tone.m4a" -> binaryResponse(r,200,"audio/mp4",toneM4a)
                else -> null
            }
        }
        // Advance generations by hand to test retry policy without waiting through backoff.
        val result = runWorker(network, sc, 4)
        report("init=$init reset=$reset segment="+segment.get()+" backup="+backup.get())
        assertEquals("complete", result.state)
    }
    @Test fun hls502Control() = runBlocking { scFallback(false, false) }
    @Test fun hlsInitOnlyThen502() = runBlocking { scFallback(true, false) }
    @Test fun hlsFirstSegmentReset() = runBlocking { scFallback(false, true) }

    @Test fun missingPackageCanBeDownloadedAgain() = runBlocking {
        val network = ytNetwork(player(yt.sourceId, format("two",128000)))
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(yt)
            val worker = buildTrackWorker(context, downloads, repository,
                workDataOf(TrackDownloadWorker.KEY_SLOT_WORKER to true, TrackDownloadWorker.KEY_SLOT_INDEX to 0),
                UUID.randomUUID())
            worker.doWork()
            val before = checkNotNull(repository.dao.download(yt.id))
            assertEquals("complete", before.state)
            check(context is FixtureStorageContext)
            downloads.storage.remove(yt.id)
            downloads.reconcile()
            downloads.enqueue(yt)
            val after = checkNotNull(repository.dao.download(yt.id))
            val bytes = downloads.storage.verifiedSearchBytes(yt.id)
            report("before="+before.bytes+" verifiedBytes=$bytes afterRequeue="+after.state+" savedBytes="+after.bytes)
            assertEquals("queued",after.state)
        }
    }

    private suspend fun live(source: String, second: Boolean = false) {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAudit") == "true")
        val responses = java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>()
        val client = MusicNetwork().http.newBuilder().addNetworkInterceptor { chain ->
            val r = chain.request()
            val origin = MediaUrlPolicy.sourceFor(r.url)
            val group = when {
                r.url.encodedPath.endsWith("/player") -> "player"
                r.url.host.endsWith("googlevideo.com") -> "yt-media"
                origin == "soundcloud" && r.url.host.contains("media-streaming") -> "sc-stream"
                origin == "soundcloud" -> "sc-other"
                else -> "other"
            }
            val response = chain.proceed(r)
            responses.computeIfAbsent(group+"-"+response.code) { AtomicInteger() }.incrementAndGet()
            response
        }.build()
        val network = MusicNetwork(client)
        val wanted = if (second) Track("youtube:K4DyBUG242c", "On & On", "Cartoon",
            durationMs = 208_000, source = "youtube", sourceId = "K4DyBUG242c") else yt.copy(durationMs = 236_000)
        try {
            val track = if (source == "youtube") wanted else {
                val candidates = SoundCloudClient(network).search(wanted.artist + " " + wanted.title)
                val match = ResolutionIdentity.admitted(wanted, candidates)
                report("scResults="+candidates.size+" matched="+(match != null)+" durationMs="+match?.durationMs)
                checkNotNull(match).copy(coverUrl = "")
            }
            val result = runWorker(network, track, checkPlayback = true)
            assertEquals("complete", result.state)
            assertTrue("Another source supplied the bytes",MediaUrlPolicy.accepts(source,result.uri))
        } catch (e: Exception) {
            throw AssertionError("Live check "+e.javaClass.simpleName+", status="+mediaResponseStatus(e))
        } finally {
            report("counts=$responses")
        }
    }
    @Test fun liveYouTube() = runBlocking { live("youtube") }
    @Test fun liveSoundCloud() = runBlocking { live("soundcloud") }
    @Test fun liveYouTubeSecond() = runBlocking { live("youtube", true) }
    @Test fun liveSoundCloudSecond() = runBlocking { live("soundcloud", true) }

    @Test fun enablingWifiOnlyDuringPreparation() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("meteredAudit") == "true")
        val preparing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val network = soundCloudMockNetwork { r ->
            when(r.url.encodedPath) {
                "/tracks/42" -> {
                    preparing.countDown()
                    release.await(10,TimeUnit.SECONDS)
                    jsonResponse(r,200,"""{"id":42,"media":{"transcodings":[{"url":"https://api.soundcloud.com/play","format":{"protocol":"progressive"}}]}}""")
                }
                "/play" -> jsonResponse(r,200,"""{"url":"https://cf-media.sndcdn.com/tone.m4a"}""")
                "/tone.m4a" -> binaryResponse(r,200,"audio/mp4",toneM4a).also { reads.incrementAndGet() }
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            check(downloads.isActiveNetworkMetered())
            downloads.enqueue(sc)
            val worker = buildTrackWorker(context, downloads, repository,
                workDataOf(TrackDownloadWorker.KEY_SLOT_WORKER to true, TrackDownloadWorker.KEY_SLOT_INDEX to 0),
                UUID.randomUUID())
            val running = async(Dispatchers.IO) { worker.doWork() }
            try {
                check(preparing.await(5,TimeUnit.SECONDS))
                repository.audioSettings.update { it.copy(wifiOnlyDownloads=true) }
                delay(500)
                check(downloads.currentWifiOnly() && downloads.isActiveNetworkMetered())
                check(reads.get() == 0)
            } finally { release.countDown() }
            withTimeout(12_000) { running.await() }
            val after = checkNotNull(repository.dao.download(sc.id))
            report("metered="+downloads.isActiveNetworkMetered()+" wifiOnly="+downloads.currentWifiOnly()+
                " requestsAfterToggle="+reads.get()+" state="+after.state+" bytes="+after.bytes)
            assertEquals(0,reads.get())
        }
    }
