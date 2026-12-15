package ru.nedotify.app.data

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.Preferences as DataStorePreferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nedotify.app.ui.AppNavigationState
import ru.nedotify.app.ui.NowPlaying
import ru.nedotify.app.ui.ProfileSection
import ru.nedotify.app.ui.QueueRow
import ru.nedotify.app.ui.VinylPhysicsState
import ru.nedotify.app.ui.coverScrimAlphas
import ru.nedotify.app.ui.decodeNavigation
import ru.nedotify.app.ui.destination
import ru.nedotify.app.ui.encodeNavigation
import ru.nedotify.app.ui.previewMotionForStyle
import ru.nedotify.app.ui.stepVinylPhysics
import ru.nedotify.app.ui.upcomingQueueRows
import ru.nedotify.app.ui.usesContinuousPlaybackMotion
import ru.nedotify.app.ui.usesDarkBackdrop

class PlayerCustomizationTest {
    @get:Rule val folder = TemporaryFolder()

    private fun diskStore(
        file: File,
        scope: CoroutineScope,
        kind: PreferenceFile = PreferenceFile.SETTINGS,
        resets: PreferenceResets = PreferenceResets(),
    ): DataStore<DataStorePreferences> = createStore(
        kind, resets, scope, file,
        OkioStorage(
            fileSystem = FileSystem.SYSTEM,
            serializer = PreferencesSerializer,
            producePath = { file.absolutePath.toPath() },
        ),
    )

    private fun scope(): Pair<CoroutineScope, Job> {
        val job = SupervisorJob()
        return CoroutineScope(job + Dispatchers.IO) to job
    }

    @Test fun enumParsersRoundTripAndFallbackSafely() {
        PlayerStyle.entries.forEach { assertEquals(it, PlayerStyle.fromKey(it.storageKey)) }
        PlayerBackgroundStyle.entries.forEach { assertEquals(it, PlayerBackgroundStyle.fromKey(it.storageKey)) }
        PlayerQueueStyle.entries.forEach { assertEquals(it, PlayerQueueStyle.fromKey(it.storageKey)) }
        PlayerTitleAlignment.entries.forEach { assertEquals(it, PlayerTitleAlignment.fromKey(it.storageKey)) }
        PlayerSeekBarStyle.entries.forEach { assertEquals(it, PlayerSeekBarStyle.fromKey(it.storageKey)) }
        PlayerPlayButtonShape.entries.forEach { assertEquals(it, PlayerPlayButtonShape.fromKey(it.storageKey)) }

        assertEquals(PlayerStyle.STANDARD, PlayerStyle.fromKey(null))
        assertEquals(PlayerStyle.STANDARD, PlayerStyle.fromKey("unknown"))
        assertEquals(PlayerBackgroundStyle.TINT, PlayerBackgroundStyle.fromKey("invalid"))
        assertEquals(PlayerQueueStyle.COMPACT, PlayerQueueStyle.fromKey(""))
        assertEquals(PlayerTitleAlignment.CENTER, PlayerTitleAlignment.fromKey("middle"))
        assertEquals(PlayerSeekBarStyle.CLASSIC, PlayerSeekBarStyle.fromKey("neon"))
        assertEquals(PlayerPlayButtonShape.CLEAN, PlayerPlayButtonShape.fromKey("triangle"))
    }

    @Test fun allSevenCustomizationParametersPersistAcrossStoreRecreation() = runBlocking {
        val file = File(folder.root, "player-customization.preferences_pb")
        val queueFile = File(folder.root, "player-customization-queue.preferences_pb")
        val identity = File(folder.root, "player-customization-id")

        val (scope1, job1) = scope()
        try {
            val prefs = Preferences(diskStore(file, scope1), diskStore(queueFile, scope1, PreferenceFile.QUEUE), identity, PreferenceResets(), scope1)
            assertEquals(PlayerCustomizationState(), prefs.playerCustomization.first())

            prefs.playerStyle(PlayerStyle.VINYL)
            prefs.playerBackgroundStyle(PlayerBackgroundStyle.BLENDED)
            prefs.playerQueueStyle(PlayerQueueStyle.EXPANDED)
            prefs.playerTitleAlignment(PlayerTitleAlignment.END)
            prefs.playerSeekBarStyle(PlayerSeekBarStyle.LIVE_WAVE)
            prefs.playerPlayButtonShape(PlayerPlayButtonShape.SQUARE)
            prefs.playerCoverInCover(true)

            val expected = PlayerCustomizationState(
                style = PlayerStyle.VINYL,
                backgroundStyle = PlayerBackgroundStyle.BLENDED,
                queueStyle = PlayerQueueStyle.EXPANDED,
                titleAlignment = PlayerTitleAlignment.END,
                seekBarStyle = PlayerSeekBarStyle.LIVE_WAVE,
                playButtonShape = PlayerPlayButtonShape.SQUARE,
                coverInCover = true,
            )
            assertEquals(expected, prefs.playerCustomization.first())
        } finally {
            job1.cancelAndJoin()
        }

        val (scope2, job2) = scope()
        try {
            val reopened = Preferences(diskStore(file, scope2), diskStore(queueFile, scope2, PreferenceFile.QUEUE), identity, PreferenceResets(), scope2)
            assertEquals(
                PlayerCustomizationState(
                    style = PlayerStyle.VINYL,
                    backgroundStyle = PlayerBackgroundStyle.BLENDED,
                    queueStyle = PlayerQueueStyle.EXPANDED,
                    titleAlignment = PlayerTitleAlignment.END,
                    seekBarStyle = PlayerSeekBarStyle.LIVE_WAVE,
                    playButtonShape = PlayerPlayButtonShape.SQUARE,
                    coverInCover = true,
                ),
                reopened.playerCustomization.first(),
            )

            reopened.updatePlayerCustomization {
                it.copy(
                    style = PlayerStyle.LARGE,
                    backgroundStyle = PlayerBackgroundStyle.COVER,
                    playButtonShape = PlayerPlayButtonShape.CIRCLE,
                    coverInCover = false,
                )
            }
            val updated = reopened.playerCustomization.first()
            assertEquals(PlayerStyle.LARGE, updated.style)
            assertEquals(PlayerBackgroundStyle.COVER, updated.backgroundStyle)
            assertEquals(PlayerPlayButtonShape.CIRCLE, updated.playButtonShape)
            assertFalse(updated.coverInCover)
        } finally {
            job2.cancelAndJoin()
        }
    }

    @Test fun incompatibleStoredTypeFallsBackToDefaultAndAnnouncesReset() = runBlocking {
        val file = File(folder.root, "player-mismatch.preferences_pb")
        val queueFile = File(folder.root, "player-mismatch-queue.preferences_pb")
        val identity = File(folder.root, "player-mismatch-id")
        val (scope, job) = scope()
        try {
            val resets = PreferenceResets()
            val store = diskStore(file, scope, PreferenceFile.SETTINGS, resets)
            store.edit { it[intPreferencesKey("player_style_v1")] = 42 }
            val prefs = Preferences(store, diskStore(queueFile, scope, PreferenceFile.QUEUE, resets), identity, resets, scope)
            assertEquals(PlayerStyle.STANDARD, prefs.playerCustomization.first().style)
            val reset = withTimeout(2_000) { prefs.pendingReset.filterNotNull().first() }
            assertEquals(PreferenceFile.SETTINGS, reset.file)
            assertEquals(ResetCause.INCOMPATIBLE_VALUE, reset.cause)
            assertNull(withTimeout(2_000) { store.data.first { it[intPreferencesKey("player_style_v1")] == null }[intPreferencesKey("player_style_v1")] })
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun upcomingQueueRowsFollowActiveIndexAndRepeatAllWrap() {
        val queue = listOf(
            QueueRow("a", "First", "Artist A"),
            QueueRow("b", "Second", "Artist B"),
            QueueRow("c", "Third", "Artist C"),
        )
        assertTrue(upcomingQueueRows(NowPlaying()).isEmpty())
        assertTrue(upcomingQueueRows(NowPlaying(id = "a", activeIndex = 0, queue = queue.take(1))).isEmpty())

        val middle = upcomingQueueRows(NowPlaying(id = "a", activeIndex = 0, queue = queue, repeat = 0))
        assertEquals(listOf(1 to "b", 2 to "c"), middle.map { it.index to it.value.id })

        val endNoRepeat = upcomingQueueRows(NowPlaying(id = "c", activeIndex = 2, queue = queue, repeat = 0))
        assertTrue(endNoRepeat.isEmpty())

        val endRepeatAll = upcomingQueueRows(NowPlaying(id = "c", activeIndex = 2, queue = queue, repeat = 2))
        assertEquals(listOf(0 to "a", 1 to "b"), endRepeatAll.map { it.index to it.value.id })
    }

    @Test fun playerProfileSectionSurvivesNavigationSerialization() {
        val profile = AppNavigationState().openProfile()
        val playerSettings = profile.open(ProfileSection.PLAYER.destination())
        assertEquals(ProfileSection.PLAYER.name, playerSettings.current.filter)
        assertEquals(playerSettings, decodeNavigation(encodeNavigation(playerSettings)))
        assertEquals(profile, playerSettings.back())
    }

    @Test fun coverBackgroundAlwaysUsesDarkBackdropWhileOthersRespectTheme() {
        assertTrue(PlayerBackgroundStyle.COVER.usesDarkBackdrop(darkTheme = false))
        assertTrue(PlayerBackgroundStyle.COVER.usesDarkBackdrop(darkTheme = true))
        assertFalse(PlayerBackgroundStyle.NONE.usesDarkBackdrop(darkTheme = false))
        assertFalse(PlayerBackgroundStyle.TINT.usesDarkBackdrop(darkTheme = false))
        assertTrue(PlayerBackgroundStyle.TINT.usesDarkBackdrop(darkTheme = true))
    }

    @Test fun seekBarContinuousMotionMatchesAnimatedWaveAndBarStyles() {
        assertFalse(PlayerSeekBarStyle.CLASSIC.usesContinuousPlaybackMotion())
        assertFalse(PlayerSeekBarStyle.THIN.usesContinuousPlaybackMotion())
        assertFalse(PlayerSeekBarStyle.SMOOTH.usesContinuousPlaybackMotion())
        assertTrue(PlayerSeekBarStyle.WAVY.usesContinuousPlaybackMotion())
        assertTrue(PlayerSeekBarStyle.SHIMMER.usesContinuousPlaybackMotion())
        assertTrue(PlayerSeekBarStyle.WAVEFORM.usesContinuousPlaybackMotion())
        assertTrue(PlayerSeekBarStyle.LIVE_WAVE.usesContinuousPlaybackMotion())
    }

    @Test fun seekBarPreviewMotionIsBoundedAndSeamlessAcrossFullCycle() {
        for (style in PlayerSeekBarStyle.entries) {
            val start = previewMotionForStyle(style, cycle = 0f, animated = true)
            val end = previewMotionForStyle(style, cycle = 1f, animated = true)
            assertEquals("Loop wrap progress seam for $style", start.progress, end.progress, 0.001f)
            assertEquals("Loop wrap scrub seam for $style", start.scrubFactor, end.scrubFactor, 0.001f)
            assertEquals("Loop wrap energy seam for $style", start.playEnergy, end.playEnergy, 0.001f)

            for (step in 0..20) {
                val sample = previewMotionForStyle(style, cycle = step / 20f, animated = true)
                assertTrue("Progress out of range for $style", sample.progress in 0.1f..0.9f)
                assertTrue("Scrub factor out of range for $style", sample.scrubFactor in 0f..1f)
                assertTrue("Play energy out of range for $style", sample.playEnergy in 0f..1f)
            }
        }
    }

    @Test fun vinylTurntablePhysicsAcceleratesSmoothlyAndCoastsToStopByInertia() {
        var state = VinylPhysicsState()
        val dt = 1f / 60f

        // Spin-up: accelerates smoothly without jumping immediately to terminal speed.
        state = stepVinylPhysics(state, spinning = true, dtSeconds = dt)
        assertTrue("Expected gradual spin-up, got ${state.velocityDegPerSec}", state.velocityDegPerSec in 0.1f..5f)

        var prevVelocity = state.velocityDegPerSec
        repeat(150) {
            state = stepVinylPhysics(state, spinning = true, dtSeconds = dt)
            assertTrue("Velocity should increase monotonically during spin-up", state.velocityDegPerSec >= prevVelocity)
            assertTrue("Angle must wrap cleanly in [0, 360)", state.angleDeg in 0f..360f)
            prevVelocity = state.velocityDegPerSec
        }
        assertTrue("Expected near-terminal velocity after 2.5s, got ${state.velocityDegPerSec}", state.velocityDegPerSec > 30f)

        // Coast-down on pause: keeps moving by inertia briefly, then decays cleanly to exact 0.
        val angleAtPause = state.angleDeg
        repeat(18) { // 0.3s
            state = stepVinylPhysics(state, spinning = false, dtSeconds = dt)
        }
        assertTrue("Should still be coasting after 0.3s pause", state.velocityDegPerSec > 10f)
        assertTrue("Angle should advance during inertial coast", state.angleDeg != angleAtPause)

        repeat(300) { // +5s
            state = stepVinylPhysics(state, spinning = false, dtSeconds = dt)
        }
        assertEquals(0f, state.velocityDegPerSec, 0.0001f)
    }

    @Test fun coverScrimAdaptsToPureWhiteArtworkAndMeetsWcagContrast() {
        val whiteAlphas = coverScrimAlphas(coverLuminance = 1.0f)
        val darkAlphas = coverScrimAlphas(coverLuminance = 0.05f)
        assertTrue(whiteAlphas.top > darkAlphas.top + 0.15f)
        assertTrue(whiteAlphas.mid > darkAlphas.mid + 0.15f)

        val whiteInk = Color(0xFFFFFDF7)
        val scrimmedWhiteTop = Color(0xFF0A0B0F).copy(alpha = whiteAlphas.top).compositeOver(Color.White)
        val scrimmedWhiteMid = Color(0xFF0A0B0F).copy(alpha = whiteAlphas.mid).compositeOver(Color.White)
        val scrimmedWhiteBottom = Color(0xFF0A0B0F).copy(alpha = whiteAlphas.bottom).compositeOver(Color.White)

        for (bg in listOf(scrimmedWhiteTop, scrimmedWhiteMid, scrimmedWhiteBottom)) {
            val contrast = (maxOf(whiteInk.luminance(), bg.luminance()) + 0.05f) /
                (minOf(whiteInk.luminance(), bg.luminance()) + 0.05f)
            assertTrue("Expected >= 4.5 contrast on pure white cover, got $contrast", contrast >= 4.5f)
        }
    }
}
