package ru.nedotify.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.runTest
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

    @Test fun failedPlaybackProbeRetainsDownloadableCatalogResults() = runTest {
        val itunes = MusicSearchHit.Recording(song.track.copy(id = "spotify:itunes_123", source = "spotify",
            sourceId = "itunes_123"))
        val unavailable = mutableListOf<MusicSearchHit>()
        publishAvailableSearchHits(listOf(itunes, song), Semaphore(1), {
            throw SourceFailure("No playable source", 404)
        }, publish = { unavailable += it })
        assertEquals(listOf(itunes.copy(temporaryUnverified = true)), unavailable)
    }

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

    @Test fun availabilityPublishesConfirmedResultsFirstAndDropsFailedProbes() = runTest {
        val confirmed = song.copy(cataloguePlayable = true)
        val blocked = cover.copy(cataloguePlayable = false)
        val unavailable = recording("4", "Missing", "Artist")
        val queried = mutableListOf<Track>()
        val batches = mutableListOf<List<MusicSearchHit>>()
        val continueProbe = CompletableDeferred<Unit>()
        val firstBatch = CompletableDeferred<Unit>()
        val job = launch {
            publishAvailableSearchHits(listOf(artist, blocked, acoustic, confirmed, unavailable), Semaphore(2), {
                queried += it
                continueProbe.await()
                if (it == unavailable.track) throw SourceFailure("Unavailable")
                it
            }, publish = {
                batches += it
                firstBatch.complete(Unit)
            })
        }
        firstBatch.await()
        assertEquals(listOf(listOf(artist, confirmed)), batches)
        continueProbe.complete(Unit)
        job.join()
        assertEquals(setOf(acoustic.track, unavailable.track), queried.toSet())
        assertEquals(listOf(listOf(artist, confirmed), listOf(acoustic)), batches)
    }

    private fun recording(id: String, title: String, artist: String) =
        MusicSearchHit.Recording(Track("soundcloud:$id", title, artist, source = "soundcloud", sourceId = id))

    @Test fun siteOnlyResultsDoNotEnterAudioProbes() = runTest {
        val hitmos = MusicSearchHit.Recording(Track("hitmos:1", "Song", source = "hitmos", sourceId = "1"), externalOnly = true)
        val lmusic = MusicSearchHit.Recording(Track("lmusic:2", "Song", source = "lmusic", sourceId = "2"))
        val probed = mutableListOf<Track>()
        val published = mutableListOf<MusicSearchHit>()
        publishAvailableSearchHits(listOf(hitmos, lmusic), Semaphore(1), { probed += it; null }, publish = { published += it })
        assertEquals(listOf(lmusic.track), probed)
        assertEquals(listOf(hitmos, lmusic.copy(externalOnly = true)), published)
    }

    @Test fun temporaryFailureAndTimeoutPreserveRecordingsAndReportPartialAvailability() = runTest {
        val published = mutableListOf<MusicSearchHit>()
        var unverified = 0
        publishAvailableSearchHits(listOf(song, cover, acoustic), Semaphore(3), probe = { track ->
            when (track) {
                song.track -> throw SourceFailure("HTTP 503", 503)
                cover.track -> awaitCancellation()
                else -> throw SourceFailure("Нет доступной записи")
            }
        }, onUnverified = { unverified++ }, publish = { published += it })
        assertEquals(2, unverified)
        assertEquals(setOf(song, cover).map { it.copy(temporaryUnverified = true) }.toSet(), published.toSet())
        assertEquals(listOf(song), rankMusicSearch("портреты", listOf(song.copy(temporaryUnverified = true), song)))
    }
}
