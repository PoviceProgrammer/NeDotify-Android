package ru.nedotify.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LyricsDataTest {
    @Test fun timestampsFractionsMultipleTagsAndDuplicateLinesAreNormalized() {
        val parsed=parseLrc("[ar:Исполнитель]\n[01:02.3][00:01.23]Тихий океан\n[00:01.230]Тихий океан\n[00:03]Вечер\n[00:04:001]Свет")
        assertEquals(listOf(LrcLine(1230,"Тихий океан"),LrcLine(3000,"Вечер"),LrcLine(4001,"Свет"),LrcLine(62300,"Тихий океан")),parsed)
    }
    @Test fun malformedAndOverflowingTimestampsCannotCrashPlayback() {
        val lines=parseLrc("[999999999999999999999:00]bad\n[00:60]bad\n[00:01]хорошо\nnot synced")
        assertEquals(listOf(LrcLine(1000,"хорошо")),lines)
        assertThrows(IllegalArgumentException::class.java) {parseLrc("a".repeat(256_001))}
    }
    @Test fun embeddedOffsetUsesDesktopSignAndLatestValidTag() {
        val lines=parseLrc("[offset:-100]\n[00:03]Позже\n[00:00.250]Начало\n[OFFSET: +500]\n[offset:9223372036854775807]")
        assertEquals(listOf(LrcLine(0,"Начало"),LrcLine(2500,"Позже")),lines)
        assertEquals(listOf(LrcLine(1500,"Текст")),parseLrc("[offset:-500]\n[00:01]Текст"))
    }
    @Test fun nullPlainLyricsAndInstrumentalHaveExplicitResults() {
        assertEquals(LyricsResult(source="LRCLIB"),lyricsResult(JSONObject("{\"plainLyrics\":null,\"syncedLyrics\":null}")))
        assertEquals(LyricsResult(plain="Музыка",instrumental=true,source="LRCLIB"),lyricsResult(JSONObject().put("plainLyrics","Музыка").put("syncedLyrics","[00:01]ghost").put("instrumental",true)))
    }
    @Test fun memoryCacheUsesMetadataKeyAndExpiresWithoutHidingNetworkErrors()=runTest {
        MockWebServer().use {server->
            var time=0L
            val client=LyricsClient(MusicNetwork(),now={time},endpoint=server.url("/get").toString())
            val track=Track("local:1","Песня","Исполнитель",source="local")
            server.enqueue(MockResponse().setBody("{\"plainLyrics\":\"Текст\"}"))
            assertEquals("Текст",client.lyrics(track).plain)
            assertEquals("Текст",client.cached(track)!!.plain)
            assertEquals("Текст",client.lyrics(track).plain);assertEquals(1,server.requestCount)
            assertNull(client.cached(track.copy(title="Другой")))
            time=86_400_001;assertNull(client.cached(track))
            server.enqueue(MockResponse().setResponseCode(503))
            try {client.lyrics(track);fail("Expected network failure")}
            catch(error:SourceFailure) {assertEquals(503,error.httpCode)}
            assertNull(client.cached(track))
        }
    }
    @Test fun notFoundHasShortNegativeCacheAndRequestContainsTrackMetadata()=runTest {
        MockWebServer().use {server->
            var time=0L
            val client=LyricsClient(MusicNetwork(),now={time},endpoint=server.url("/get").toString())
            val track=Track("local:1","Песня","Исполнитель",album="Альбом",durationMs=123_456,source="local")
            server.enqueue(MockResponse().setResponseCode(404))
            assertEquals(LyricsResult(),client.lyrics(track))
            val request=server.takeRequest().requestUrl!!
            assertEquals("Песня",request.queryParameter("track_name"));assertEquals("Альбом",request.queryParameter("album_name"))
            assertEquals("123",request.queryParameter("duration"))
            assertEquals(LyricsResult(),client.cached(track));time=600_001;assertNull(client.cached(track))
        }
    }
    @Test fun explicitRetryCanRefreshPreviouslyMissingText()=runTest {
        MockWebServer().use {server->
            val client=LyricsClient(MusicNetwork(),endpoint=server.url("/get").toString())
            val track=Track("local:1","Песня",source="local")
            server.enqueue(MockResponse().setResponseCode(404))
            assertEquals(LyricsResult(),client.lyrics(track))
            server.enqueue(MockResponse().setBody("{\"plainLyrics\":\"Новый текст\"}"))
            assertEquals("Новый текст",client.lyrics(track,forceRefresh=true).plain)
            assertEquals(2,server.requestCount)
        }
    }
    @Test fun enhancedLrcParsesWordTimestampsWithoutInventingTrailingDuration() {
        val parsed=parseLrc("[offset: +100]\n[00:10.00] <00:10.00>Bingo <00:10.50>bingo, <00:11.00>baby\n[00:12.00]<00:12.00>Over <00:12.40>again<00:13.00>")
        assertEquals(2,parsed.size)
        val first=parsed[0]
        assertEquals(9_900L,first.timeMs)
        assertEquals("Bingo bingo, baby",first.text)
        assertEquals(-1L,first.endTimeMs)
        assertEquals(listOf(
            LyricWord(9_900L,10_400L,"Bingo "),
            LyricWord(10_400L,10_900L,"bingo, "),
            LyricWord(10_900L,-1L,"baby"),
        ),first.words)
        val second=parsed[1]
        assertEquals(11_900L,second.timeMs)
        assertEquals(12_900L,second.endTimeMs)
        assertEquals("Over again",second.text)
        assertEquals(listOf(
            LyricWord(11_900L,12_300L,"Over "),
            LyricWord(12_300L,12_900L,"again"),
        ),second.words)
    }
    @Test fun malformedEnhancedLrcFallsBackToLineSyncWithoutExposingTags() {
        val parsed=parseLrc("[00:05.00]Untimed <00:05.50>word\n[00:08.00]<00:08.50>First <00:08.10>Backwards")
        assertEquals(listOf(
            LrcLine(5_000L,"Untimed word"),
            LrcLine(8_000L,"First Backwards"),
        ),parsed)
    }
    @Test fun yrcVerbatimLyricsParseWordIntervalsAndIgnoreMetadataHeaders() {
        val yrc="{\"t\":0,\"c\":[{\"tx\":\"Meta\"}]}\n[1000,2000](1000,400,0)I (1400,600,0)love (2000,1000,0)you"
        val parsed=parseYrc(yrc)
        assertEquals(1,parsed.size)
        assertEquals(1000L,parsed[0].timeMs)
        assertEquals(3000L,parsed[0].endTimeMs)
        assertEquals("I love you",parsed[0].text)
        assertEquals(listOf(
            LyricWord(1000L,1400L,"I "),
            LyricWord(1400L,2000L,"love "),
            LyricWord(2000L,3000L,"you"),
        ),parsed[0].words)
    }
}
