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
import ru.nedotify.app.ui.MINI_PLAYER_CARD_PRESS_SCALE
import ru.nedotify.app.ui.MINI_PLAYER_CARD_TRANSITION_MS
import ru.nedotify.app.ui.MINI_PLAYER_SCRIM_FADE_MS
import ru.nedotify.app.ui.MINI_PLAYER_SCRIM_TARGET_ALPHA
import ru.nedotify.app.ui.MINI_PLAYER_SHEET_DISMISS_DELAY_MS
import ru.nedotify.app.ui.MiniPlayerPreviewState
import ru.nedotify.app.ui.MiniPlayerPreviewTrack
import ru.nedotify.app.ui.MiniPlayerSettingsSheet
import ru.nedotify.app.ui.NowPlaying
import ru.nedotify.app.ui.ProfileSection
import ru.nedotify.app.ui.accentColor
import ru.nedotify.app.ui.applyCoverShapeSelection
import ru.nedotify.app.ui.applyProgressIndicatorSelection
import ru.nedotify.app.ui.contrastInk
import ru.nedotify.app.ui.coverScrimAlphas
import ru.nedotify.app.ui.decodeNavigation
import ru.nedotify.app.ui.destination
import ru.nedotify.app.ui.encodeNavigation
import ru.nedotify.app.ui.miniPlayerCornerRadiusDp
import ru.nedotify.app.ui.miniPlayerMetrics
import ru.nedotify.app.ui.progressIndicatorSheetOverrides
import ru.nedotify.app.ui.resolveMiniPlayerColors
import ru.nedotify.app.ui.resolveMiniPlayerPreviewTrack
import ru.nedotify.app.ui.style.brandedColorScheme

class MiniPlayerConfigTest {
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
        MiniPlayerStyle.entries.forEach { assertEquals(it, MiniPlayerStyle.fromKey(it.storageKey)) }
        MiniPlayerBackground.entries.forEach { assertEquals(it, MiniPlayerBackground.fromKey(it.storageKey)) }
        MiniPlayerCoverShape.entries.forEach { assertEquals(it, MiniPlayerCoverShape.fromKey(it.storageKey)) }
        MiniPlayerCornerRadius.entries.forEach { assertEquals(it, MiniPlayerCornerRadius.fromKey(it.storageKey)) }
        MiniPlayerProgressIndicator.entries.forEach { assertEquals(it, MiniPlayerProgressIndicator.fromKey(it.storageKey)) }

        assertEquals(MiniPlayerStyle.CAPSULE, MiniPlayerStyle.fromKey(null))
        assertEquals(MiniPlayerStyle.CAPSULE, MiniPlayerStyle.fromKey("unknown"))
        assertEquals(MiniPlayerBackground.COVER_COLOR, MiniPlayerBackground.fromKey("invalid"))
        assertEquals(MiniPlayerCoverShape.CIRCLE, MiniPlayerCoverShape.fromKey(""))
        assertEquals(MiniPlayerCornerRadius.PILL, MiniPlayerCornerRadius.fromKey("huge"))
        assertEquals(MiniPlayerProgressIndicator.BACKGROUND_FILL, MiniPlayerProgressIndicator.fromKey("wave"))

        assertEquals(0, MiniPlayerCornerRadius.NONE.radiusDp)
        assertEquals(8, MiniPlayerCornerRadius.SOFT.radiusDp)
        assertEquals(16, MiniPlayerCornerRadius.ROUNDED.radiusDp)
        assertNull(MiniPlayerCornerRadius.PILL.radiusDp)
    }

    @Test fun applyOverridesReplacesOnlySpecifiedFieldsAndInheritsRest() {
        val base = MiniPlayerConfig(
            style = MiniPlayerStyle.DECK,
            background = MiniPlayerBackground.COVER_BLUR,
            coverShape = MiniPlayerCoverShape.ROUNDED,
            cornerRadius = MiniPlayerCornerRadius.SOFT,
            progressIndicator = MiniPlayerProgressIndicator.COVER_RING,
        )

        assertEquals(base, base.applyOverrides(MiniPlayerOverrides.None))

        val styleOnly = base.applyOverrides(MiniPlayerOverrides(style = MiniPlayerStyle.MINIMAL))
        assertEquals(MiniPlayerStyle.MINIMAL, styleOnly.style)
        assertEquals(base.background, styleOnly.background)
        assertEquals(base.coverShape, styleOnly.coverShape)
        assertEquals(base.cornerRadius, styleOnly.cornerRadius)
        assertEquals(base.progressIndicator, styleOnly.progressIndicator)

        val bgAndProgress = base.applyOverrides(
            MiniPlayerOverrides(
                background = MiniPlayerBackground.DEFAULT,
                progressIndicator = MiniPlayerProgressIndicator.BOTTOM_LINE,
            ),
        )
        assertEquals(base.style, bgAndProgress.style)
        assertEquals(MiniPlayerBackground.DEFAULT, bgAndProgress.background)
        assertEquals(base.coverShape, bgAndProgress.coverShape)
        assertEquals(base.cornerRadius, bgAndProgress.cornerRadius)
        assertEquals(MiniPlayerProgressIndicator.BOTTOM_LINE, bgAndProgress.progressIndicator)
    }

    @Test fun allFiveMiniPlayerParametersPersistAcrossStoreRecreation() = runBlocking {
        val file = File(folder.root, "mini-player.preferences_pb")
        val queueFile = File(folder.root, "mini-player-queue.preferences_pb")
        val identity = File(folder.root, "mini-player-id")

        val (scope1, job1) = scope()
        try {
            val prefs = Preferences(
                diskStore(file, scope1),
                diskStore(queueFile, scope1, PreferenceFile.QUEUE),
                identity,
                PreferenceResets(),
                scope1,
            )
            assertEquals(MiniPlayerConfig(), prefs.miniPlayerConfig.first())

            prefs.miniPlayerStyle(MiniPlayerStyle.DECK)
            prefs.miniPlayerBackground(MiniPlayerBackground.COVER_BLUR)
            prefs.miniPlayerCoverShape(MiniPlayerCoverShape.ROUNDED)
            prefs.miniPlayerCornerRadius(MiniPlayerCornerRadius.SOFT)
            prefs.miniPlayerProgressIndicator(MiniPlayerProgressIndicator.COVER_RING)

            val expected = MiniPlayerConfig(
                style = MiniPlayerStyle.DECK,
                background = MiniPlayerBackground.COVER_BLUR,
                coverShape = MiniPlayerCoverShape.ROUNDED,
                cornerRadius = MiniPlayerCornerRadius.SOFT,
                progressIndicator = MiniPlayerProgressIndicator.COVER_RING,
            )
            assertEquals(expected, prefs.miniPlayerConfig.first())
        } finally {
            job1.cancelAndJoin()
        }

        val (scope2, job2) = scope()
        try {
            val reopened = Preferences(
                diskStore(file, scope2),
                diskStore(queueFile, scope2, PreferenceFile.QUEUE),
                identity,
                PreferenceResets(),
                scope2,
            )
            assertEquals(
                MiniPlayerConfig(
                    style = MiniPlayerStyle.DECK,
                    background = MiniPlayerBackground.COVER_BLUR,
                    coverShape = MiniPlayerCoverShape.ROUNDED,
                    cornerRadius = MiniPlayerCornerRadius.SOFT,
                    progressIndicator = MiniPlayerProgressIndicator.COVER_RING,
                ),
                reopened.miniPlayerConfig.first(),
            )

            reopened.updateMiniPlayerConfig {
                it.copy(
                    style = MiniPlayerStyle.STANDARD,
                    coverShape = MiniPlayerCoverShape.HIDDEN,
                    cornerRadius = MiniPlayerCornerRadius.NONE,
                    progressIndicator = MiniPlayerProgressIndicator.BOTTOM_LINE,
                )
            }
            val updated = reopened.miniPlayerConfig.first()
            assertEquals(MiniPlayerStyle.STANDARD, updated.style)
            assertEquals(MiniPlayerBackground.COVER_BLUR, updated.background)
            assertEquals(MiniPlayerCoverShape.HIDDEN, updated.coverShape)
            assertEquals(MiniPlayerCornerRadius.NONE, updated.cornerRadius)
            assertEquals(MiniPlayerProgressIndicator.BOTTOM_LINE, updated.progressIndicator)
        } finally {
            job2.cancelAndJoin()
        }
    }

    @Test fun incompatibleStoredTypeFallsBackToDefaultAndAnnouncesReset() = runBlocking {
        val file = File(folder.root, "mini-player-mismatch.preferences_pb")
        val queueFile = File(folder.root, "mini-player-mismatch-queue.preferences_pb")
        val identity = File(folder.root, "mini-player-mismatch-id")
        val (scope, job) = scope()
        try {
            val resets = PreferenceResets()
            val store = diskStore(file, scope, PreferenceFile.SETTINGS, resets)
            store.edit { it[intPreferencesKey("mini_player_style_v1")] = 7 }
            val prefs = Preferences(store, diskStore(queueFile, scope, PreferenceFile.QUEUE, resets), identity, resets, scope)
            prefs.queue()
            assertEquals(MiniPlayerStyle.CAPSULE, prefs.miniPlayerConfig.first().style)
            val reset = withTimeout(5_000) { prefs.pendingReset.filterNotNull().first() }
            assertEquals(PreferenceFile.SETTINGS, reset.file)
            assertEquals(ResetCause.INCOMPATIBLE_VALUE, reset.cause)
            assertNull(
                withTimeout(5_000) {
                    store.data.first { it[intPreferencesKey("mini_player_style_v1")] == null }[intPreferencesKey("mini_player_style_v1")]
                },
            )
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun emptyPlaybackUsesMockupFallbackWith35PercentProgress() {
        val resolved = resolveMiniPlayerPreviewTrack(NowPlaying(), positionMs = 0L)
        assertFalse(resolved.hasTrack)
        assertEquals(MiniPlayerPreviewTrack.FALLBACK_TITLE, resolved.title)
        assertEquals(MiniPlayerPreviewTrack.FALLBACK_ARTIST, resolved.artist)
        assertEquals("", resolved.artwork)
        assertTrue(resolved.isPlaying)
        assertEquals(0.35f, resolved.progress, 0.0001f)

        val state = MiniPlayerPreviewState.fromNowPlaying(NowPlaying(), positionMs = 12_000L)
        assertFalse(state.track.hasTrack)
        assertNull(state.atmosphere)
        assertEquals(0.35f, state.progressProvider(), 0.0001f)
    }

    @Test fun activeTrackMapsMetadataPlayPauseAndClampedProgress() {
        val playingTrack = NowPlaying(
            id = "track-1",
            title = "Midnight City",
            artist = "M83",
            artwork = "https://example.com/cover.jpg",
            playing = true,
            duration = 200_000L,
        )
        val resolved = resolveMiniPlayerPreviewTrack(playingTrack, positionMs = 50_000L)
        assertTrue(resolved.hasTrack)
        assertEquals("Midnight City", resolved.title)
        assertEquals("M83", resolved.artist)
        assertEquals("https://example.com/cover.jpg", resolved.artwork)
        assertTrue(resolved.isPlaying)
        assertEquals(0.25f, resolved.progress, 0.0001f)

        val pausedTrack = playingTrack.copy(playing = false, buffering = false, playWhenReady = false)
        val paused = resolveMiniPlayerPreviewTrack(pausedTrack, positionMs = 250_000L)
        assertFalse(paused.isPlaying)
        assertEquals(1.0f, paused.progress, 0.0001f)

        val unknownDuration = playingTrack.copy(title = "", duration = 0L, playing = false, buffering = true, playWhenReady = true)
        val buffering = resolveMiniPlayerPreviewTrack(unknownDuration, positionMs = 15_000L)
        assertEquals("Без названия", buffering.title)
        assertTrue(buffering.isPlaying)
        assertEquals(0f, buffering.progress, 0.0001f)
    }

    @Test fun previewColorsMaintainReadableContrastAcrossThemesAndBackgrounds() {
        fun contrast(a: Color, b: Color): Float {
            val l1 = a.luminance() + 0.05f
            val l2 = b.luminance() + 0.05f
            return maxOf(l1, l2) / minOf(l1, l2)
        }
        val testAccents = listOf(null, Color(0xFF1F6FEB), Color(0xFFFFD166), Color(0xFF191919), Color(0xFFF5F5F5))
        for (dark in listOf(false, true)) {
            val primary = accentColor("blue", dark)
            val scheme = brandedColorScheme(dark = dark, primary = primary, onPrimary = contrastInk(primary, Color.White))
            for (bg in listOf(MiniPlayerBackground.DEFAULT, MiniPlayerBackground.COVER_COLOR)) {
                for (coverAccent in testAccents) {
                    val resolved = resolveMiniPlayerColors(
                        background = bg,
                        colorScheme = scheme,
                        isDark = dark,
                        atmosphere = null,
                        artworkAccent = coverAccent,
                    )
                    val surface = resolved.gradientColors?.getOrNull(1) ?: resolved.containerSurface
                    val titleRatio = contrast(resolved.titleColor, surface)
                    val artistComposited = resolved.artistColor.compositeOver(surface)
                    val artistRatio = contrast(artistComposited, surface)
                    assertTrue(
                        "Low title contrast ($titleRatio) for dark=$dark bg=$bg accent=$coverAccent",
                        titleRatio >= 4.5f,
                    )
                    assertTrue(
                        "Low artist contrast ($artistRatio) for dark=$dark bg=$bg accent=$coverAccent",
                        artistRatio >= 4.5f,
                    )
                }
            }

            // Проверка крайних случаев для COVER_BLUR: чисто чёрная обложка в светлой теме и чисто белая в тёмной
            val blurResolved = resolveMiniPlayerColors(
                background = MiniPlayerBackground.COVER_BLUR,
                colorScheme = scheme,
                isDark = dark,
                atmosphere = null,
            )
            val worstCaseBlurBg = if (dark) {
                Color(0xFF0A0B0F).copy(alpha = coverScrimAlphas(1.0f).mid).compositeOver(Color.White)
            } else {
                // После ColorMatrix (scale=0.50, offset=0.50) чёрный пиксель даёт 0.50, поверх вуаль 0.28
                Color(0xFFF7F8FA).copy(alpha = 0.28f).compositeOver(Color(0.50f, 0.50f, 0.50f, 1f))
            }
            val blurTitleRatio = contrast(blurResolved.titleColor, worstCaseBlurBg)
            val blurArtistRatio = contrast(blurResolved.artistColor.compositeOver(worstCaseBlurBg), worstCaseBlurBg)
            assertTrue("Low COVER_BLUR title contrast ($blurTitleRatio) dark=$dark", blurTitleRatio >= 4.5f)
            assertTrue("Low COVER_BLUR artist contrast ($blurArtistRatio) dark=$dark", blurArtistRatio >= 4.5f)
        }
    }

    @Test fun styleMetricsProvideDistinctMinimalHeightAndDeckGeometry() {
        for (compact in listOf(false, true)) {
            val capsule = miniPlayerMetrics(MiniPlayerStyle.CAPSULE, compact)
            val standard = miniPlayerMetrics(MiniPlayerStyle.STANDARD, compact)
            val minimal = miniPlayerMetrics(MiniPlayerStyle.MINIMAL, compact)
            val deck = miniPlayerMetrics(MiniPlayerStyle.DECK, compact)

            assertTrue(minimal.cardHeight < capsule.cardHeight)
            assertTrue(minimal.cardHeight < standard.cardHeight)
            assertTrue(minimal.coverSize < capsule.coverSize)
            assertTrue(deck.deckStep2 > deck.deckStep1)
            assertTrue(deck.deckInset2 > deck.deckInset1)
        }
    }

    @Test fun miniPlayerProfileSectionSurvivesNavigationSerialization() {
        val profile = AppNavigationState().openProfile()
        val miniPlayerSettings = profile.open(ProfileSection.MINI_PLAYER.destination())
        assertEquals(ProfileSection.MINI_PLAYER.name, miniPlayerSettings.current.filter)
        assertEquals(miniPlayerSettings, decodeNavigation(encodeNavigation(miniPlayerSettings)))
        assertEquals(profile, miniPlayerSettings.back())
    }

    @Test fun miniPlayerSettingsSheetsCoverAllFourParameters() {
        assertEquals(
            setOf(
                MiniPlayerSettingsSheet.BACKGROUND,
                MiniPlayerSettingsSheet.COVER_SHAPE,
                MiniPlayerSettingsSheet.CORNER_RADIUS,
                MiniPlayerSettingsSheet.PROGRESS_INDICATOR,
            ),
            MiniPlayerSettingsSheet.entries.toSet(),
        )
    }

    @Test fun coverRingSelectionRestoresCircleCoverOnlyWhenCoverIsHidden() {
        val hidden = MiniPlayerConfig(
            coverShape = MiniPlayerCoverShape.HIDDEN,
            progressIndicator = MiniPlayerProgressIndicator.NONE,
        )
        val afterRing = applyProgressIndicatorSelection(hidden, MiniPlayerProgressIndicator.COVER_RING)
        assertEquals(MiniPlayerProgressIndicator.COVER_RING, afterRing.progressIndicator)
        assertEquals(MiniPlayerCoverShape.CIRCLE, afterRing.coverShape)

        val afterBottomLine = applyProgressIndicatorSelection(hidden, MiniPlayerProgressIndicator.BOTTOM_LINE)
        assertEquals(MiniPlayerProgressIndicator.BOTTOM_LINE, afterBottomLine.progressIndicator)
        assertEquals(MiniPlayerCoverShape.HIDDEN, afterBottomLine.coverShape)

        val rounded = MiniPlayerConfig(coverShape = MiniPlayerCoverShape.ROUNDED)
        val roundedRing = applyProgressIndicatorSelection(rounded, MiniPlayerProgressIndicator.COVER_RING)
        assertEquals(MiniPlayerProgressIndicator.COVER_RING, roundedRing.progressIndicator)
        assertEquals(MiniPlayerCoverShape.ROUNDED, roundedRing.coverShape)

        val hiddenRingOverrides = progressIndicatorSheetOverrides(hidden, MiniPlayerProgressIndicator.COVER_RING)
        assertEquals(MiniPlayerProgressIndicator.COVER_RING, hiddenRingOverrides.progressIndicator)
        assertEquals(MiniPlayerCoverShape.CIRCLE, hiddenRingOverrides.coverShape)

        val roundedRingOverrides = progressIndicatorSheetOverrides(rounded, MiniPlayerProgressIndicator.COVER_RING)
        assertEquals(MiniPlayerProgressIndicator.COVER_RING, roundedRingOverrides.progressIndicator)
        assertNull(roundedRingOverrides.coverShape)
    }

    @Test fun hidingCoverDisablesCoverRingWhilePreservingOtherIndicators() {
        val withRing = MiniPlayerConfig(
            coverShape = MiniPlayerCoverShape.CIRCLE,
            progressIndicator = MiniPlayerProgressIndicator.COVER_RING,
        )
        val hiddenAfterRing = applyCoverShapeSelection(withRing, MiniPlayerCoverShape.HIDDEN)
        assertEquals(MiniPlayerCoverShape.HIDDEN, hiddenAfterRing.coverShape)
        assertEquals(MiniPlayerProgressIndicator.NONE, hiddenAfterRing.progressIndicator)

        val withBottomLine = MiniPlayerConfig(
            coverShape = MiniPlayerCoverShape.CIRCLE,
            progressIndicator = MiniPlayerProgressIndicator.BOTTOM_LINE,
        )
        val hiddenAfterBottomLine = applyCoverShapeSelection(withBottomLine, MiniPlayerCoverShape.HIDDEN)
        assertEquals(MiniPlayerCoverShape.HIDDEN, hiddenAfterBottomLine.coverShape)
        assertEquals(MiniPlayerProgressIndicator.BOTTOM_LINE, hiddenAfterBottomLine.progressIndicator)
    }

    @Test fun sheetOptionTextsMatchDesignMockupsExactly() {
        assertEquals(
            listOf(
                "Стандартный" to "Обычный фон приложения",
                "Цвет обложки" to "Адаптивный цвет под обложку трека",
                "Сама обложка" to "Размытая обложка на весь фон",
            ),
            MiniPlayerBackground.entries.map { it.label to it.description },
        )
        assertEquals(
            listOf(
                "Закругленная" to "Закругленный квадрат",
                "Круг" to "Круглая обложка плеера",
                "Скрыть" to "Без отображения обложки",
            ),
            MiniPlayerCoverShape.entries.map { it.label to it.description },
        )
        assertEquals(
            listOf(
                "Нет" to "Острые углы (0px)",
                "Мягкое" to "Легкое скругление (8px)",
                "Закругленное" to "Выраженное скругление (16px)",
                "Круглое" to "Полностью круглая капсула",
            ),
            MiniPlayerCornerRadius.entries.map { it.label to it.description },
        )
        assertEquals(
            listOf(
                "Нет" to "Без индикации прогресса",
                "Линия внизу" to "Тонкая полоса по нижнему краю",
                "Заливка фона" to "Фон заполняется цветом по мере прослушивания",
                "Кольцо на обложке" to "Круговой индикатор вокруг обложки",
            ),
            MiniPlayerProgressIndicator.entries.map { it.label to it.description },
        )
    }

    @Test fun cornerRadiusMorphTargetsIncreaseMonotonicallyUpToPillHalfHeight() {
        for (compact in listOf(false, true)) {
            for (style in MiniPlayerStyle.entries) {
                val height = miniPlayerMetrics(style, compact).cardHeight
                val none = miniPlayerCornerRadiusDp(MiniPlayerCornerRadius.NONE, height, compact)
                val soft = miniPlayerCornerRadiusDp(MiniPlayerCornerRadius.SOFT, height, compact)
                val rounded = miniPlayerCornerRadiusDp(MiniPlayerCornerRadius.ROUNDED, height, compact)
                val pill = miniPlayerCornerRadiusDp(MiniPlayerCornerRadius.PILL, height, compact)

                assertEquals(0f, none.value, 0.001f)
                assertTrue("Expected NONE < SOFT for $style compact=$compact", none < soft)
                assertTrue("Expected SOFT < ROUNDED for $style compact=$compact", soft < rounded)
                assertTrue("Expected ROUNDED < PILL for $style compact=$compact", rounded < pill)
                assertEquals(height.value / 2f, pill.value, 0.001f)
            }
        }
    }

    @Test fun stage4TransitionTimingsAndPhysicsMatchSpec() {
        assertTrue(MINI_PLAYER_CARD_TRANSITION_MS in 200..250)
        assertEquals(250, MINI_PLAYER_SCRIM_FADE_MS)
        assertEquals(0.45f, MINI_PLAYER_SCRIM_TARGET_ALPHA, 0.0001f)
        assertTrue(MINI_PLAYER_SHEET_DISMISS_DELAY_MS in 120L..180L)
        assertTrue(MINI_PLAYER_CARD_PRESS_SCALE in 0.97f..0.98f)
    }
}
