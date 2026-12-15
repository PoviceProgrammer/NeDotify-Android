package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.nedotify.app.data.Track

class TrackSharingTest {
    @Test fun sharesThePublicSoundCloudPageWithoutQueryParameters() {
        val track = Track("soundcloud:123", "Трек", "Артист", source = "soundcloud", sourceId = "123",
            sourceUrl = "https://soundcloud.com/artist/track?secret_token=private")
        assertEquals("Трек — Артист\nhttps://soundcloud.com/artist/track",
            trackShareText(NowPlaying(id = track.id), track))
    }

    @Test fun localTracksShareOnlyTheirMetadata() {
        val track = Track("local:123", "Трек", "Артист", source = "local",
            localUri = "content://media/audio/123", sourceUrl = "file:///music/track.mp3")
        assertEquals("Трек — Артист", trackShareText(NowPlaying(id = track.id), track))
        assertNull(trackShareText(NowPlaying(), null))
    }
}
