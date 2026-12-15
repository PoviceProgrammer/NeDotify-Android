package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.AlbumArtist
import ru.nedotify.app.data.ArtistPage
import ru.nedotify.app.data.CatalogAlbum
import ru.nedotify.app.data.CatalogArtist
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.Track

class ArtistProfileNativeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun artistGallerySectionsAndFilterUseTheAvailableCatalog() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val artwork = File(context.filesDir, "artwork").apply { check(mkdirs() || isDirectory) }
        val photos = listOf("0.jpg", "1.jpg").mapIndexed { index, name ->
            val file = File(artwork, "${index.toString().padStart(64, '0')}.img")
            context.assets.open("onboarding-artists/$name").use { source -> file.outputStream().use { source.copyTo(it) } }
            Uri.fromFile(file).toString()
        }
        val artist = CatalogArtist(CatalogKey("soundcloud", "10"), "Northern Signal", photos[0], verified = true)
        val album = CatalogAlbum(CatalogKey("soundcloud", "20"), "Room Recordings", photos[1],
            listOf(AlbumArtist(artist.title, artist.key)), trackCount = 8)
        val tracks = (1..8).map { number ->
            Track("soundcloud:$number", "Signal $number", artist.title,
                album = if (number == 8) "Acoustic Session" else album.title, durationMs = number * 25_000L,
                source = "soundcloud", coverUrl = photos[number % photos.size])
        }
        val page = ArtistPage(artist, "Биография из каталога Soneth.", tracks.take(6), photos, "1 300 слушателей",
            explicitTracks = setOf(tracks.first().id))
        var openedAlbum: CatalogKey? = null
        var queue: List<Track> = emptyList()
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                NeDotifyTheme(true) {
                    ArtistProfileContent(CatalogLoad(page), CatalogLoad(listOf(album)), CatalogLoad(tracks), true,
                        onBack = {}, onAlbum = { openedAlbum = it }) { track, rows, explicit ->
                        TrackRowContent(TrackRowUiState(track, playlistLayout = true, coverSize = 48.dp,
                            explicit = explicit, verticalMenu = true),
                            TrackRowActions(play = { queue = rows }, favorite = {}, addToPlaylist = {}), swipeToQueue = false)
                    }
                }
            }
        }
        val scroll = compose.onNodeWithTag("artist-scroll")
        compose.onNodeWithContentDescription("Подтверждённый исполнитель").assertIsDisplayed()
        compose.onNodeWithText("1 300 слушателей").assertIsDisplayed()
        compose.onNodeWithTag("artist-photos").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("Фото 2 из 2").assertIsDisplayed()
        capture("artist-overview")

        scroll.performScrollToNode(hasText("Room Recordings"))
        compose.onNodeWithText("Room Recordings").performClick()
        compose.runOnIdle { assertEquals(album.key, openedAlbum) }

        scroll.performScrollToNode(hasText("Об исполнителе"))
        compose.onNodeWithText("Об исполнителе").performClick()
        compose.onNode(hasText("Биография из каталога Soneth.") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()

        scroll.performScrollToNode(hasText("Все треки"))
        compose.onNodeWithText("Все треки").performClick()
        compose.onNodeWithText("8 треков · Northern Signal").assertIsDisplayed()
        capture("artist-tracks")
        scroll.performScrollToNode(hasText("Signal 8"))
        compose.onNodeWithText("Signal 8").performClick()
        compose.runOnIdle { assertEquals(tracks.map(Track::id), queue.map(Track::id)) }

        scroll.performScrollToNode(hasContentDescription("К странице артиста"))
        compose.onNodeWithContentDescription("К странице артиста").performClick()
        scroll.performScrollToNode(hasContentDescription("Сортировка треков артиста"))
        compose.onNodeWithContentDescription("Сортировка треков артиста").performClick()
        compose.onNodeWithText("Сначала длинные").performClick()
        scroll.performScrollToNode(hasContentDescription("Поиск по трекам артиста"))
        compose.onNodeWithContentDescription("Поиск по трекам артиста").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Acoustic")
        scroll.performScrollToNode(hasText("Signal 8"))
        compose.onNodeWithText("Signal 8").performClick()
        compose.runOnIdle { assertEquals(listOf(tracks.last().id), queue.map(Track::id)) }
    }

    private fun capture(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "$name.png")
        val image = compose.onNodeWithTag("artist-page").captureToImage().asAndroidBitmap()
        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        instrumentation.sendStatus(0, Bundle().apply { putString("artistPreview", file.absolutePath) })
    }
}

