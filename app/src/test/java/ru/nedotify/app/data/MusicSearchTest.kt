package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicSearchTest {
    private val artist = MusicSearchHit.Catalog(CatalogArtist(CatalogKey("youtube", "UCnAcxgRZ065f_eXK1o85c1w"), "XXXTENTACION"))
    private val release = MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("youtube", "MPREb_1013"), "10:13",
        artists = listOf(AlbumArtist("PHARAOH"))))
    private val song = recording("1", "Портреты", "Filatov?")
    private val cover = recording("2", "Портреты", "zhanulka")
    private val acoustic = recording("3", "Портреты (Acoustic)", "zhanulka")
    private val hits = listOf(artist, release, acoustic, song, cover)

    @Test fun exactTitlesAndCreditsDetermineTheWinnerAcrossTypes() {
        assertEquals(song, rankMusicSearch("портреты", hits).first())
        assertEquals(cover, rankMusicSearch("zhanulka портреты", hits).first())
        assertEquals(artist, rankMusicSearch("xxxtentacion", hits).first())
        assertEquals(release, rankMusicSearch("10:13", hits).first())
        assertEquals(release, rankMusicSearch("PHARAOH 10:13", hits).first())
        assertEquals(artist, rankMusicSearch("xxxtent", hits).first())
        assertEquals(song, rankMusicSearch("портр", hits).first())
    }

    @Test fun identityDedupKeepsSameNamedRecordingsFromDifferentArtists() {
        val sameRecording = MusicSearchHit.Recording(song.track.copy(id = "saved-soundcloud:1"))
        val ranked = rankMusicSearch("портреты", hits + sameRecording)
        assertEquals(5, ranked.size)
        assertEquals(listOf(song, cover, acoustic), ranked.filterIsInstance<MusicSearchHit.Recording>())
    }

    @Test fun identityDedupPrefersAPlayableLocalCopyOfTheSameRecording() {
        val deviceCopy = MusicSearchHit.Recording(song.track.copy(id = "saved:1", localUri = "content://music/1"))
        assertEquals(listOf(deviceCopy), rankMusicSearch("портреты", listOf(song, deviceCopy)))
    }

    private fun recording(id: String, title: String, artist: String) =
        MusicSearchHit.Recording(Track("soundcloud:$id", title, artist, source = "soundcloud", sourceId = id))
}
