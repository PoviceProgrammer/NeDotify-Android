package ru.nedotify.app.data

import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Test

class HomeRankingBaselineTest {
    @Test fun previousRankingOnFixedCandidates() = runBlocking {
        for (profile in HomeRankingFixture.profiles) {
            val candidates = profile.heard.map { it.oldRow } + profile.shortPlays
            val engine = RiffDiscoveryEngine(FixedRadioGateway(profile), Random(29))
            val taste = engine.computeTasteProfile(candidates, HomeRankingFixture.now)
            val tracks = if (taste.seeds.isEmpty()) {
                DiscoveryRanking.select(profile.popular.map { DiscoveryCandidate(it.track) }, emptySet(), 20, HomeRankingFixture.now, false)
            } else {
                engine.recommendVibeTracks(candidates, taste, engine.pickWeightedSeeds(taste.seeds, 4), limit = 20)
            }
            println("old\t${profile.name}\t${profile.metrics(tracks)}\t${tracks.joinToString { it.id }}")
        }
    }
}

internal class FixedRadioGateway(private val profile: HomeRankingFixture.Profile) : RiffDiscoveryGateway {
    override suspend fun search(source: String, query: String): List<Track> = emptyList()
    override suspend fun relatedSoundCloud(sourceId: String): List<Track> = fromRadio(sourceId, "soundcloud")
    override suspend fun relatedYouTube(videoId: String): List<Track> = fromRadio(videoId, "youtube")
    override suspend fun lastFmSimilar(artist: String, title: String): List<DiscoveryHint> = emptyList()
    override suspend fun deezerRelatedAndRadio(artist: String): List<DiscoveryHint> = emptyList()

    private fun fromRadio(sourceId: String, source: String): List<Track> {
        if (source == profile.unavailable) throw IOException("Fixture provider unavailable")
        return profile.radio[sourceId].orEmpty().map { it.track }
    }
}
