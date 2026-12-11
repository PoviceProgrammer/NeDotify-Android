package ru.nedotify.app.data

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in smoke test using public fixture artists and no device library or accounts. */
class HomeCatalogLiveTest {
    @Test fun providerReturnsCatalogRowsForTheHomeShelf() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeLiveSources") == "true")
        val network = MusicNetwork()
        val deezer = HomeDeezerCatalog(network)
        val chart = async { homeSourceCall { deezer.popular() } }
        val radio = async { homeSourceCall { deezer.artistRadio("Daft Punk") } }
        val yt = async { homeSourceCall { InnerTubeClient(network).related("FGBhQbmPwH8") } }
        val sc = async {
            val client = SoundCloudClient(network)
            val target = CatalogTrack("test", "one-more-time", "One More Time", listOf("Daft Punk"), durationMs = 320_000)
            val found = homeSourceCall { client.search("Daft Punk One More Time") }
            val anchor = CatalogMatcher.match(target, found)
            if (anchor == null) emptyList() else homeSourceCall { client.related(anchor.track.sourceId) }
        }
        val sources = mapOf("chart" to chart.await(), "artistRadio" to radio.await(),
            "youtube" to yt.await(), "soundcloud" to sc.await())
        sources.forEach { (name, tracks) ->
            Log.i("HomeCatalogLive", "$name tracks=${tracks.size} artists=${tracks.distinctBy { it.artist }.size}")
        }
        assertTrue("Chart unavailable", sources.getValue("chart").isNotEmpty())
        assertTrue("No source returned a related artist", sources.filterKeys { it != "chart" }.values.flatten()
            .any { artistKey(it.artist) != "daft punk" })
    }
}
