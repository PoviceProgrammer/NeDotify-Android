package ru.nedotify.app.downloads

import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

@androidx.annotation.OptIn(UnstableApi::class)
class HlsVerdictPolicyTest {
    private val base = "https://playback.media-streaming.soundcloud.cloud/track/"
    private val resolveUrl: (String, String) -> String = { baseUrl, ref -> URI(baseUrl).resolve(ref).toString() }

    private fun segment(
        url: String = "seg0.aac",
        hasGapTag: Boolean = false,
        drmInitData: DrmInitData? = null,
        encryptionKeyUri: String? = null,
    ): HlsMediaPlaylist.Segment = HlsMediaPlaylist.Segment(
        url,
        null,
        "",
        5_000_000L,
        0,
        0L,
        drmInitData,
        encryptionKeyUri,
        null,
        0L,
        C.LENGTH_UNSET.toLong(),
        hasGapTag,
        emptyList(),
    )

    private fun playlist(
        hasEndTag: Boolean = true,
        segments: List<HlsMediaPlaylist.Segment> = listOf(segment()),
        protectionSchemes: DrmInitData? = null,
    ): HlsMediaPlaylist = HlsMediaPlaylist(
        HlsMediaPlaylist.PLAYLIST_TYPE_VOD,
        base + "index.m3u8",
        emptyList(),
        0L,
        false,
        0L,
        false,
        0,
        0L,
        7,
        5_000_000L,
        0L,
        false,
        hasEndTag,
        false,
        protectionSchemes,
        segments,
        emptyList(),
        HlsMediaPlaylist.ServerControl(0L, false, 0L, 0L, false),
        emptyMap(),
        emptyList(),
        null,
    )

    private fun assertDeterministicDefect(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("Expected DeterministicAudioDefect, got $error", error is DeterministicAudioDefect)
        val defect = error as DeterministicAudioDefect
        assertFalse(downloadRetry(defect, 0, mediaResponseStatus(defect)))
        assertTrue(canTryAnotherDownloadCandidate(defect))
    }

    @Test fun `live, empty, drm, gap, and disallowed urls fail deterministically`() {
        val drm = DrmInitData("cenc", DrmInitData.SchemeData(C.WIDEVINE_UUID, "audio/mp4", byteArrayOf(1)))

        assertDeterministicDefect { validateHlsMediaPlaylist(playlist(hasEndTag = false), "soundcloud", resolveUrl) }
        assertDeterministicDefect { validateHlsMediaPlaylist(playlist(segments = emptyList()), "soundcloud", resolveUrl) }
        assertDeterministicDefect { validateHlsMediaPlaylist(playlist(protectionSchemes = drm), "soundcloud", resolveUrl) }
        assertDeterministicDefect {
            validateHlsMediaPlaylist(playlist(segments = listOf(segment(drmInitData = drm))), "soundcloud", resolveUrl)
        }
        assertDeterministicDefect {
            validateHlsMediaPlaylist(playlist(segments = listOf(segment(hasGapTag = true))), "soundcloud", resolveUrl)
        }
        assertDeterministicDefect {
            validateHlsMediaPlaylist(
                playlist(segments = listOf(segment(url = "https://evil.example/seg.aac"))),
                "soundcloud",
                resolveUrl,
            )
        }
        assertDeterministicDefect {
            validateHlsMediaPlaylist(
                playlist(segments = listOf(segment(encryptionKeyUri = "https://evil.example/key.bin"))),
                "soundcloud",
                resolveUrl,
            )
        }
        assertDeterministicDefect { checkHlsUrlAllowed("https://evil.example/index.m3u8", "soundcloud") }
    }

    @Test fun `valid vod playlist resolves resources normally`() {
        val resources = validateHlsMediaPlaylist(playlist(), "soundcloud", resolveUrl)
        assertEquals(listOf(HlsResource(base + "seg0.aac", 0L, C.LENGTH_UNSET.toLong())), resources)
    }
}
