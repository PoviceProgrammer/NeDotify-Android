package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ArtistAvatarResolutionTest {
    private val youtubeKey = CatalogKey("youtube", "UCnAcxgRZ065f_eXK1o85c1w")
    private val soundcloudKey = CatalogKey("soundcloud", "123456")

    @Test fun artistNamesMatchConservativelyLikeDesktop() {
        assertTrue(ArtistNameMatch.matches("Linkin Park", "LINKIN PARK"))
        assertTrue(ArtistNameMatch.matches("Фараон", "PHARAOH"))
        assertTrue(ArtistNameMatch.matches("Earth, Wind & Fire", "Earth Wind & Fire"))
        assertTrue(ArtistNameMatch.matches("Miyagi & Andy Panda", "Andy Panda & Miyagi"))
        assertFalse("solo must not match a duo", ArtistNameMatch.matches("Miyagi", "Miyagi & Andy Panda"))
        assertFalse("solo must not match a featured credit", ArtistNameMatch.matches("Miyagi", "Miyagi feat. Andy Panda"))
        assertFalse(ArtistNameMatch.matches("", "Artist"))
    }

    @Test fun avatarUrlsMustBeHttpsAndNotFromExcludedHosts() {
        assertEquals("https://cdn-images.dzcdn.net/a.jpg", cleanArtistAvatarUrl(" https://cdn-images.dzcdn.net/a.jpg "))
        assertEquals("", cleanArtistAvatarUrl("http://cdn-images.dzcdn.net/a.jpg"))
        assertEquals("", cleanArtistAvatarUrl("https://user:pass@cdn-images.dzcdn.net/a.jpg"))
        assertEquals("", cleanArtistAvatarUrl("https://yastatic.net/a.jpg"))
        assertEquals("", cleanArtistAvatarUrl("not a url"))
        assertEquals("https://is1-ssl.mzstatic.com/a/600x600bb.jpg",
            itunesUpscaledArtwork("https://is1-ssl.mzstatic.com/a/100x100bb.jpg"))
    }

    @Test fun deezerPicksBestPictureOfMatchingArtistOnly() = runTest {
        val requested = mutableListOf<String>()
        val fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
            requested += url
            JSONObject("""{"data":[
                {"id":1,"name":"Miyagi & Andy Panda","picture_xl":"https://cdn-images.dzcdn.net/artist/duo/1000x1000.jpg"},
                {"id":2,"name":"Miyagi","picture_big":"https://cdn-images.dzcdn.net/artist/solo/500x500.jpg","picture_xl":"https://cdn-images.dzcdn.net/artist/solo/1000x1000.jpg"}
            ]}""")
        })
        val avatar = fallbacks.deezerAvatar("Miyagi")
        assertEquals("https://cdn-images.dzcdn.net/artist/solo/1000x1000.jpg", avatar)
        val url = requested.single()
        assertTrue(url.startsWith("https://api.deezer.com/search/artist?"))
        assertTrue(url.contains("q=Miyagi"))
        assertTrue(url.contains("limit=10"))
    }

    @Test fun deezerUsesRemainingPictureSizesInDesktopOrder() = runTest {
        for (field in listOf("picture_big", "picture_medium", "picture")) {
            val fallbacks = ArtistAvatarFallbacks(fetchJson = {
                JSONObject().put("data", JSONArray().put(
                    JSONObject().put("name", "Artist")
                        .put(field, "https://cdn-images.dzcdn.net/artist/$field.jpg"),
                ))
            })
            assertEquals("https://cdn-images.dzcdn.net/artist/$field.jpg", fallbacks.deezerAvatar("Artist"))
        }
    }

    @Test fun wikipediaSkipsDisambiguationAndPrefersOriginalImage() = runTest {
        val requested = mutableListOf<String>()
        val fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
            requested += url
            when {
                "ru.wikipedia.org" in url -> JSONObject().put("type", "disambiguation")
                "en.wikipedia.org" in url -> JSONObject()
                    .put("thumbnail", JSONObject().put("source", "https://upload.wikimedia.org/thumb.jpg"))
                    .put("originalimage", JSONObject().put("source", "https://upload.wikimedia.org/original.jpg"))
                else -> error("unexpected $url")
            }
        })
        val avatar = fallbacks.wikipediaAvatar("Miyagi & Andy Panda")
        assertEquals("https://upload.wikimedia.org/original.jpg", avatar)
        assertEquals(2, requested.size)
        assertTrue(requested[0].startsWith("https://ru.wikipedia.org/api/rest_v1/page/summary/"))
        assertTrue(requested[1].startsWith("https://en.wikipedia.org/api/rest_v1/page/summary/"))
        assertTrue(requested[0].endsWith("Miyagi%20%26%20Andy%20Panda"))
    }

    @Test fun wikipediaFallsBackToThumbnailAndRejectsAllDisambiguation() = runTest {
        val thumbnailOnly = ArtistAvatarFallbacks(fetchJson = {
            JSONObject().put("thumbnail", JSONObject().put("source", "https://upload.wikimedia.org/thumb.jpg"))
        })
        assertEquals("https://upload.wikimedia.org/thumb.jpg", thumbnailOnly.wikipediaAvatar("Artist"))

        val disambiguation = ArtistAvatarFallbacks(fetchJson = { JSONObject().put("type", "disambiguation") })
        assertEquals("", disambiguation.wikipediaAvatar("Artist"))
    }

    @Test fun itunesUpscalesMatchingArtistsArtwork() = runTest {
        val requested = mutableListOf<String>()
        val fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
            requested += url
            JSONObject("""{"results":[
                {"artistName":"Miyagi & Andy Panda","artworkUrl100":"https://is1-ssl.mzstatic.com/duo/100x100bb.jpg"},
                {"artistName":"Miyagi","artworkUrl100":"https://is1-ssl.mzstatic.com/solo/100x100bb.jpg"}
            ]}""")
        })
        assertEquals("https://is1-ssl.mzstatic.com/solo/600x600bb.jpg", fallbacks.itunesArtwork("Miyagi"))
        val url = requested.single()
        assertTrue(url.startsWith("https://itunes.apple.com/search?"))
        assertTrue(url.contains("entity=musicArtist"))
        assertTrue(url.contains("media=music"))
        assertTrue(url.contains("limit=8"))
        assertTrue(url.contains("term=Miyagi"))
    }

    @Test fun fallbackCascadeSurvivesSourceFailuresInDesktopOrder() = runTest {
        val requested = mutableListOf<String>()
        val fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
            requested += url
            when {
                "api.deezer.com" in url -> throw SourceFailure("Deezer down")
                "wikipedia.org" in url -> JSONObject().put(
                    "thumbnail", JSONObject().put("source", "https://upload.wikimedia.org/wiki.jpg"),
                )
                else -> error("iTunes must not be queried after Wikipedia success: $url")
            }
        })
        assertEquals("https://upload.wikimedia.org/wiki.jpg", fallbacks.resolve("Artist"))
        assertEquals(2, requested.size)
        assertTrue("api.deezer.com" in requested[0])
        assertTrue("ru.wikipedia.org" in requested[1])

        val itunesOnly = ArtistAvatarFallbacks(fetchJson = { url ->
            when {
                "deezer" in url -> JSONObject("""{"data":[]}""")
                "wikipedia.org" in url -> throw SourceFailure("HTTP 404")
                else -> JSONObject(
                    """{"results":[{"artistName":"Artist","artworkUrl100":"https://is1-ssl.mzstatic.com/a/100x100bb.jpg"}]}""",
                )
            }
        })
        assertEquals("https://is1-ssl.mzstatic.com/a/600x600bb.jpg", itunesOnly.resolve("Artist"))
        assertEquals("", ArtistAvatarFallbacks(fetchJson = { JSONObject() }).resolve("Artist"))
    }

    @Test fun youtubeHitWithArtworkAvoidsOtherSources() = runTest {
        val queries = mutableListOf<String>()
        var fallbackCalls = 0
        val cascade = ArtistAvatarCascade(
            searchArtists = { source, query ->
                queries += "$source:$query"
                if (source == "youtube") {
                    listOf(CatalogArtist(youtubeKey, "Artist", "https://yt3.googleusercontent.com/a.jpg", verified = true))
                } else emptyList()
            },
            artistArtwork = { error("page lookup not expected") },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { fallbackCalls++; JSONObject() }),
        )
        val result = cascade.resolve("Artist")
        assertEquals("https://yt3.googleusercontent.com/a.jpg", result.avatarUrl)
        assertEquals(youtubeKey, result.catalogKey)
        assertEquals(listOf("youtube:Artist"), queries)
        assertEquals(0, fallbackCalls)
    }

    @Test fun soundCloudArtworkFillsInWhileYoutubeKeyIsKept() = runTest {
        var pageCalls = 0
        val cascade = ArtistAvatarCascade(
            searchArtists = { source, _ ->
                when (source) {
                    "youtube" -> listOf(CatalogArtist(youtubeKey, "Artist", ""))
                    "soundcloud" -> listOf(
                        CatalogArtist(soundcloudKey, "Artist", "https://i1.sndcdn.com/avatar-t500x500.jpg"),
                    )
                    else -> emptyList()
                }
            },
            artistArtwork = { pageCalls++; "" },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { JSONObject() }),
        )
        val result = cascade.resolve("Artist")
        assertEquals("https://i1.sndcdn.com/avatar-t500x500.jpg", result.avatarUrl)
        assertEquals(youtubeKey, result.catalogKey)
        assertEquals(0, pageCalls)
    }

    @Test fun artistPageArtworkCoversMissingSearchThumbnail() = runTest {
        val cascade = ArtistAvatarCascade(
            searchArtists = { source, _ ->
                if (source == "youtube") listOf(CatalogArtist(youtubeKey, "Artist", "")) else emptyList()
            },
            artistArtwork = { key ->
                assertEquals(youtubeKey, key)
                "https://yt3.googleusercontent.com/page.jpg"
            },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { JSONObject() }),
        )
        val result = cascade.resolve("Artist")
        assertEquals("https://yt3.googleusercontent.com/page.jpg", result.avatarUrl)
        assertEquals(youtubeKey, result.catalogKey)
    }

    @Test fun fallbacksAreUsedWhenProvidersFindNothing() = runTest {
        val requested = mutableListOf<String>()
        val cascade = ArtistAvatarCascade(
            searchArtists = { _, _ -> emptyList() },
            artistArtwork = { error("no key -> no page lookup") },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
                requested += url
                when {
                    "api.deezer.com" in url -> JSONObject("""{"data":[]}""")
                    "wikipedia.org" in url -> JSONObject().put(
                        "originalimage", JSONObject().put("source", "https://upload.wikimedia.org/a.jpg"),
                    )
                    else -> error("unexpected $url")
                }
            }),
        )
        val result = cascade.resolve("Artist")
        assertEquals("https://upload.wikimedia.org/a.jpg", result.avatarUrl)
        assertNull(result.catalogKey)
        assertEquals(2, requested.size)
        assertTrue(requested.all { "Artist" in it })
    }

    @Test fun matchingProviderNameFeedsFallbacks() = runTest {
        val requested = mutableListOf<String>()
        val cascade = ArtistAvatarCascade(
            searchArtists = { source, _ ->
                if (source == "youtube") listOf(CatalogArtist(youtubeKey, "PHARAOH", "")) else emptyList()
            },
            artistArtwork = { "" },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
                requested += url
                if ("api.deezer.com" in url) {
                    JSONObject("""{"data":[{"name":"PHARAOH","picture_xl":"https://cdn-images.dzcdn.net/p.jpg"}]}""")
                } else error("unexpected $url")
            }),
        )
        val result = cascade.resolve("Фараон")
        assertEquals("https://cdn-images.dzcdn.net/p.jpg", result.avatarUrl)
        assertEquals(youtubeKey, result.catalogKey)
        assertTrue(requested.single().contains("q=PHARAOH"))
    }

    @Test fun unrelatedProviderTitleDoesNotLeakIntoFallbackQuery() = runTest {
        val requested = mutableListOf<String>()
        val cascade = ArtistAvatarCascade(
            searchArtists = { source, _ ->
                if (source == "youtube") {
                    listOf(CatalogArtist(youtubeKey, "Completely Different Band", ""))
                } else emptyList()
            },
            artistArtwork = { "" },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { url ->
                requested += url
                if ("api.deezer.com" in url) JSONObject("""{"data":[]}""") else JSONObject()
            }),
        )
        val result = cascade.resolve("Wanted Artist")
        assertEquals("", result.avatarUrl)
        assertTrue(requested.first().contains("q=Wanted"))
        assertFalse(requested.any { "Completely" in it })
    }

    @Test fun collaborationWithoutEntityRetriesFirstCredit() = runTest {
        val queries = mutableListOf<Pair<String, String>>()
        val cascade = ArtistAvatarCascade(
            searchArtists = { source, query ->
                queries += source to query
                if (source == "youtube" && query == "Miyagi") {
                    listOf(CatalogArtist(youtubeKey, "Miyagi", "https://yt3.googleusercontent.com/miyagi.jpg"))
                } else emptyList()
            },
            artistArtwork = { "" },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { JSONObject() }),
        )
        val result = cascade.resolve("Miyagi & Andy Panda")
        assertEquals("https://yt3.googleusercontent.com/miyagi.jpg", result.avatarUrl)
        assertEquals(youtubeKey, result.catalogKey)
        assertEquals(
            listOf(
                "youtube" to "Miyagi & Andy Panda",
                "soundcloud" to "Miyagi & Andy Panda",
                "youtube" to "Miyagi",
            ),
            queries,
        )
    }

    @Test fun cancellationIsNotSwallowed() = runTest {
        val cascade = ArtistAvatarCascade(
            searchArtists = { _, _ -> throw CancellationException("cancelled") },
            artistArtwork = { "" },
            fallbacks = ArtistAvatarFallbacks(fetchJson = { JSONObject() }),
        )
        var thrown = false
        try {
            cascade.resolve("Artist")
        } catch (_: CancellationException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test fun avatarCachePersistsAndHonorsTtl() = runTest {
        val file = File.createTempFile("artist-avatar-cache", ".json")
        try {
            val cache = ArtistAvatarCache(file)
            val key = HomeRecordingIdentity.artistKey("Artist")
            val now = 1_700_000_000_000L
            cache.put(key, ResolvedArtistAvatar("https://example.org/a.jpg", youtubeKey), now)
            assertEquals("https://example.org/a.jpg", cache.get(key, now + 1_000)?.avatarUrl)
            assertEquals(youtubeKey, cache.get(key, now + 1_000)?.catalogKey)

            val reloaded = ArtistAvatarCache(file)
            assertEquals("https://example.org/a.jpg", reloaded.get(key, now + 1_000)?.avatarUrl)

            val missKey = HomeRecordingIdentity.artistKey("Nobody")
            cache.put(missKey, ResolvedArtistAvatar(), now)
            assertNull(cache.get(missKey, now + 6L * 3_600_000L + 1L))
            assertNotNull(cache.get(missKey, now + 6L * 3_600_000L - 1L))

            cache.clear()
            assertNull(cache.get(key, now + 1_000))
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }
}
