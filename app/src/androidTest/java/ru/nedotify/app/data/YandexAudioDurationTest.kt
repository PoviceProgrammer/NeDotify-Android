package ru.nedotify.app.data

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@UnstableApi
@RunWith(AndroidJUnit4::class)
class YandexAudioDurationTest {
    @Test fun shorterMp3CannotMasqueradeAsTheFullTrack() {
        val duration = readDuration(30)
        assertTrue(duration in 29_900L..30_100L)
        assertFalse(YandexDownloadInfo.matchesTrackDuration(180_000, duration))
        assertTrue(YandexDownloadInfo.matchesTrackDuration(30_000, duration))
    }

    @Test fun fullMp3MatchesCatalogDuration() {
        assertTrue(YandexDownloadInfo.matchesTrackDuration(180_000, readDuration(180)))
        assertFalse(YandexDownloadInfo.matchesTrackDuration(180_000, null))
        assertFalse(YandexDownloadInfo.matchesTrackDuration(0, 180_000))
    }

    @Test fun rangeProbeSkipsLargeId3TagAndFooter() = runBlocking {
        val tagPayloadLength = 100_000
        val audioOffset = tagPayloadLength + 2 * ID3_HEADER_BYTES
        val (audio, audioLength) = mp3Fixture(180)
        val total = audioOffset + audioLength
        val firstRange = ByteArray(MP3_DURATION_PROBE_BYTES)
        byteArrayOf(0x49, 0x44, 0x33, 4, 0, 0x10).copyInto(firstRange)
        repeat(4) { index -> firstRange[6 + index] = (tagPayloadLength shr (21 - 7 * index) and 0x7f).toByte() }
        val requested = mutableListOf<String>()
        val network = MusicNetwork(mediaHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = checkNotNull(request.header("Range"))
            requested += range
            val start = range.substringAfter("bytes=").substringBefore('-').toInt()
            val data = when (start) {
                0 -> firstRange
                audioOffset -> audio
                else -> ByteArray(0)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
                .header("Content-Range", "bytes $start-${start + data.size - 1}/$total")
                .body(data.toResponseBody("audio/mpeg".toMediaType())).build()
        }.build())

        assertTrue(YandexDownloadInfo.matchesTrackDuration(180_000,
            network.probeYandexMp3Duration("https://storage.mds.yandex.net/full.mp3")))
        assertEquals(listOf("bytes=0-65535", "bytes=$audioOffset-${audioOffset + 65535}"), requested)
    }

    @Test fun lMusicRejectsPlayablePreviewWhenTheTrackDurationIsKnown() = runBlocking {
        val (preview, length) = mp3Fixture(30)
        val network = MusicNetwork(mediaHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("lmusic.kz", request.url.host)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
                .header("Content-Range", "bytes 0-${preview.size - 1}/$length")
                .body(preview.toResponseBody("audio/mpeg".toMediaType())).build()
        }.build())
        val store = object : ProviderSecretStore {
            override fun read(key: String) = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val sources = ExtraTrackSources(network, ProviderConnections(store, network.http))
        val failure = runCatching { sources.resolveLMusic("42", 180_000) }.exceptionOrNull()
        assertTrue(failure is SourceFailure && failure.message.orEmpty().contains("полную запись"))
        assertEquals("audio/mpeg", sources.resolveLMusic("42", 30_000).mimeType)
    }

    @Test fun yandexRejectsShortAudioEvenWhenMarkedFullAndTriesTheNextVariant() = runBlocking {
        val store = object : ProviderSecretStore {
            override fun read(key: String) = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val probes = mutableListOf<String>()
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Authorization"))
            val body = when (val path = request.url.encodedPath) {
                "/tracks/42/download-info" -> """
                    {"result":[
                        {"codec":"mp3","preview":true,"bitrateInKbps":512,"downloadInfoUrl":"https://storage.mds.yandex.net/preview"},
                        {"codec":"mp3","preview":false,"bitrateInKbps":320,"downloadInfoUrl":"https://storage.mds.yandex.net/short"},
                        {"codec":"mp3","preview":false,"bitrateInKbps":192,"downloadInfoUrl":"https://storage.mds.yandex.net/full"}
                    ]}
                """.trimIndent().toResponseBody("application/json".toMediaType())
                "/short", "/full" -> """
                    <download-info><host>storage.mds.yandex.net</host><path>$path.mp3</path><ts>123</ts><s>salt</s></download-info>
                """.trimIndent().toResponseBody("application/xml".toMediaType())
                else -> {
                    assertEquals("bytes=0-65535", request.header("Range"))
                    val file = request.url.pathSegments.last()
                    probes += file
                    val seconds = when (file) {
                        "short.mp3" -> 30
                        "full.mp3" -> 180
                        else -> error("Unexpected audio variant")
                    }
                    val (prefix, length) = mp3Fixture(seconds)
                    return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(206).message("Partial Content")
                        .header("Content-Range", "bytes 0-${prefix.size - 1}/$length")
                        .body(prefix.toResponseBody("audio/mpeg".toMediaType())).build()
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build())
        val catalog = ProviderConnections(store, network.http).yandex
        val track = catalog.playable(CatalogTrack("yandex-public", "42", "Song", listOf("Artist"), durationMs = 180_000))

        val stream = catalog.resolve(track, network::probeYandexMp3Duration)

        assertTrue(stream.url.endsWith("/full.mp3"))
        assertEquals(listOf("short.mp3", "full.mp3"), probes)
    }

    private fun readDuration(seconds: Int): Long {
        val (prefix, length) = mp3Fixture(seconds)
        return checkNotNull(mp3StreamDurationMs(ByteArrayInputStream(prefix), length))
    }

    private fun mp3Fixture(seconds: Int): Pair<ByteArray, Long> {
        // MPEG-1 Layer III, 128 kbit/s, 44.1 kHz.
        val header = byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64)
        val frameSize = 417
        val prefix = ByteArray(frameSize * 16)
        repeat(16) { header.copyInto(prefix, it * frameSize) }
        val frames = seconds * 44_100L / 1_152
        return prefix to frames * frameSize
    }
}
