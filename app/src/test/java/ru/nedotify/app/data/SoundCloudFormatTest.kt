package ru.nedotify.app.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

class SoundCloudFormatTest {
    @Test fun resolverNeverFollowsTranscodingApiRedirectWithClientId()=runBlocking {
        val requests=mutableListOf<Request>()
        val network=MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
            val request=chain.request();synchronized(requests){requests+=request}
            val text=when {
                request.url.host=="soundcloud.com"->"<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                request.url.host=="a-v2.sndcdn.com"->"client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                request.url.encodedPath.startsWith("/tracks/")->"""{"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/123","format":{"protocol":"progressive"}}]}}"""
                else->""
            }
            val redirect=request.url.encodedPath=="/media/123"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if(redirect)302 else 200).message("test")
                .apply {if(redirect)header("Location","https://outside.invalid/audio")}
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val failure=try {SoundCloudClient(network,scope).resolve(Track("soundcloud:123","Track",source="soundcloud",sourceId="123"));null}
                catch(error:SourceFailure){error}
            assertEquals(302,failure?.httpCode)
            assertFalse(requests.any {it.url.host=="outside.invalid"})
            assertEquals("abcdefghijklmnopqrstuvwxyz123456",requests.single {it.url.encodedPath=="/media/123"}.url.queryParameter("client_id"))
        } finally {scope.cancel()}
    }

    @Test fun duplicateSearchResultsAreCollapsedBeforeTheyReachUiOrSearchCache()=runBlocking {
        val network=MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
            val request=chain.request()
            val text=when(request.url.host) {
                "soundcloud.com"->"<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                "a-v2.sndcdn.com"->"client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                else->"""{"collection":[{"id":123,"title":"Track","streamable":true},{"id":123,"title":"Track duplicate","streamable":true}]}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val client=SoundCloudClient(network,scope)
            assertEquals(listOf("soundcloud:123"),client.search("track").map {it.id})
            assertEquals(listOf("soundcloud:123"),client.search("track").map {it.id})
        } finally {scope.cancel()}
    }
    @Test fun transcodingEndpointMustBeHttpsAndSoundCloudOwned() {
        for(url in listOf("garbage","http://api.soundcloud.com/a","https://api.soundcloud.com.evil.test/a","https://user@api.soundcloud.com/a","https://api.soundcloud.com:444/a","https://127.0.0.1/a"))
            assertThrows(SourceFailure::class.java){soundCloudEndpoint(url)}
        assertEquals("api-v2.soundcloud.com",soundCloudEndpoint("https://api-v2.soundcloud.com/media/1").host)
    }
    private fun format(protocol:String)=JSONObject().put("format",JSONObject().put("protocol",protocol))
    @Test fun `format remains compatible with the prepared MediaSource`() {
        val hls=format("hls");val progressive=format("progressive")
        assertSame(hls,soundCloudTranscoding(listOf(progressive,hls),"application/x-mpegURL"))
        assertSame(progressive,soundCloudTranscoding(listOf(hls,progressive),""))
    }
    @Test fun `changed provider format is an explicit failure rather than an extractor crash`() {
        try {soundCloudTranscoding(listOf(format("hls")),"");fail("Expected SourceFailure")}
        catch(error:SourceFailure){assertTrue(error.message!!.contains("формат"))}
    }
    @Test fun `a protected track is not reported as a changed format`() {
        val protectedFormat=JSONObject().put("format",JSONObject().put("protocol","ctr-hls"))
        val otherProtected=JSONObject().put("format",JSONObject().put("protocol","cbc-mp3"))
        try {soundCloudTranscoding(listOf(protectedFormat,otherProtected),"");fail("Expected SourceFailure")}
        catch(error:SourceFailure){
            assertTrue(error.message!!.contains("DRM"))
            assertFalse(error.message!!.contains("формат"))
        }
        assertTrue(soundCloudFormatFailure(listOf(protectedFormat)).contains("DRM"))
        assertTrue(soundCloudFormatFailure(listOf(protectedFormat,format("progressive"))).contains("формат"))
    }
}
