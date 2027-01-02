package ru.nedotify.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.data.CatalogTrack
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerConfig
import ru.nedotify.app.data.MiniPlayerCornerRadius
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle
import ru.nedotify.app.data.ParsedPlaylistPreview
import ru.nedotify.app.data.PlaylistPlatform
import ru.nedotify.app.data.normalizeFavoriteArtists
import ru.nedotify.app.ui.state.ARTIST_WELCOME_STEP
import ru.nedotify.app.ui.state.LAST_WELCOME_STEP
import ru.nedotify.app.ui.state.WelcomeArtistSearch
import ru.nedotify.app.ui.state.WelcomeDraft
import ru.nedotify.app.ui.state.welcomeJumpToStep
import ru.nedotify.app.ui.state.welcomeStepTransition

class WelcomeWizardScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun fullSixStepWalkthroughPreservesStateAcrossAllSteps() {
        var draft by mutableStateOf(WelcomeDraft())
        var search by mutableStateOf(WelcomeArtistSearch())
        var audioGranted by mutableStateOf(false)
        var notificationsGranted by mutableStateOf(false)
        var finishCount = 0
        var skipCount = 0

        compose.setContent {
            WelcomeWizardContent(
                draft = draft,
                artistSearch = search,
                permissions = WelcomePermissions(
                    audioGranted = audioGranted,
                    audioSettings = false,
                    notificationsGranted = notificationsGranted,
                    notificationSettings = false,
                    requestAudio = { audioGranted = true },
                    requestNotifications = { notificationsGranted = true },
                ),
                reopened = false,
                onSkip = { skipCount++ },
                onChangeStep = { delta -> draft = welcomeStepTransition(draft, delta) },
                onGoToStep = { target -> draft = welcomeJumpToStep(draft, target) },
                onName = { draft = draft.copy(name = it) },
                onAppearance = { transform -> draft = draft.copy(appearance = transform(draft.appearance)) },
                onMiniPlayer = { transform -> draft = draft.copy(miniPlayer = transform(draft.miniPlayer)) },
                onScan = { draft = draft.copy(scan = it) },
                onSearchArtists = { query -> search = search.copy(query = query) },
                onToggleArtist = { name ->
                    val next = if (name in draft.artists) draft.artists - name else draft.artists + name
                    draft = draft.copy(artists = normalizeFavoriteArtists(next))
                },
                onSelectPlatform = { platform ->
                    draft = draft.copy(platform = platform, link = "", preview = null, linkError = null)
                },
                onLink = { draft = draft.copy(link = it, preview = null, linkError = null) },
                onCheckLink = {
                    draft = draft.copy(
                        preview = ParsedPlaylistPreview(
                            provider = "spotify",
                            title = "Вечерний микс",
                            tracks = listOf(CatalogTrack("spotify", "1", "Track One", listOf("Artist"), "", 180_000L, "", "")),
                        ),
                    )
                },
                onCancelLinkCheck = { draft = draft.copy(checkingLink = false) },
                onVkTitle = { draft = draft.copy(vkTitle = it) },
                onCheckVkTrackList = { _, _ -> },
                onRequestPlaylistFilePicker = {},
                onClearPlaylistImport = { draft = draft.copy(platform = null, link = "", preview = null, linkError = null, fileName = null) },
                onFinish = { finishCount++ },
            )
        }

        fun scrollClearOfDock(matcher: SemanticsMatcher) {
            compose.onNode(matcher).performScrollTo()
            val dockTop = compose.onNodeWithTag("welcome-bottom-bar").getUnclippedBoundsInRoot().top
            val nodeBottom = compose.onNode(matcher).getUnclippedBoundsInRoot().bottom
            if (nodeBottom > dockTop) {
                compose.onNodeWithTag("welcome-step-scroll").performTouchInput {
                    swipeUp(startY = centerY, endY = (centerY - 170f).coerceAtLeast(top + 8f))
                }
            }
        }

        // Step 0: Intro & name
        compose.onNodeWithTag("welcome-step-intro").assertIsDisplayed()
        compose.onNodeWithText("Пропустить").assertIsDisplayed()
        compose.onNodeWithTag("welcome-back-button").assertIsNotEnabled()
        val nameInput = hasSetTextAction() and hasAnyAncestor(hasTestTag("welcome-name-field"))
        scrollClearOfDock(nameInput)
        compose.onNode(nameInput).performTextInput("Артём")
        scrollClearOfDock(hasText("Привет, Артём"))
        compose.onNodeWithText("Привет, Артём").assertIsDisplayed()
        compose.onNodeWithTag("welcome-next-button").performClick()

        // Step 1: Appearance — 3 modes + 12 themes, preserving system mode
        compose.onNodeWithTag("welcome-step-appearance").assertIsDisplayed()
        compose.onNodeWithText("Системная").performClick()
        scrollClearOfDock(hasTestTag("appearance-accent-amoled"))
        compose.onNodeWithTag("appearance-accent-amoled").performClick()
        compose.runOnIdle {
            assertEquals("system", draft.appearance.mode)
            assertEquals("amoled", draft.appearance.accent)
        }
        compose.onNodeWithTag("welcome-next-button").performClick()

        // Step 2: Effects, tab style, and starter mini-player defaults
        compose.onNodeWithTag("welcome-step-effects").assertIsDisplayed()
        scrollClearOfDock(hasTestTag("welcome-tab-style-compact"))
        compose.onNodeWithTag("welcome-tab-style-compact").performClick()
        compose.runOnIdle {
            assertEquals("compact", draft.appearance.tabStyle)
            assertEquals(MiniPlayerStyle.CAPSULE, draft.miniPlayer.style)
            assertEquals(MiniPlayerBackground.DEFAULT, draft.miniPlayer.background)
            assertEquals(MiniPlayerCoverShape.ROUNDED, draft.miniPlayer.coverShape)
            assertEquals(MiniPlayerCornerRadius.PILL, draft.miniPlayer.cornerRadius)
            assertEquals(MiniPlayerProgressIndicator.BACKGROUND_FILL, draft.miniPlayer.progressIndicator)
        }
        scrollClearOfDock(hasTestTag("mini-player-style-card-deck"))
        compose.onNodeWithTag("mini-player-style-card-deck").performClick()
        compose.runOnIdle { assertEquals(MiniPlayerStyle.DECK, draft.miniPlayer.style) }

        scrollClearOfDock(hasTestTag("mini-player-param-background"))
        compose.onNodeWithTag("mini-player-param-background").performClick()
        compose.onNodeWithTag("mini-player-sheet-background").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-background-option-cover_color").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            draft.miniPlayer.background == MiniPlayerBackground.COVER_COLOR
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(hasTestTag("mini-player-sheet-background")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("welcome-next-button").performClick()

        // Step 3: Android permissions
        compose.onNodeWithTag("welcome-step-access").assertIsDisplayed()
        compose.onNodeWithTag("welcome-request-audio-button").performClick()
        scrollClearOfDock(hasText("Найти музыку после настройки"))
        compose.onNodeWithText("Найти музыку после настройки").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(audioGranted)
            assertTrue(draft.scan)
        }
        compose.onNodeWithTag("welcome-next-button").performClick()

        // Step 4: Favorite artists (minimum 3)
        compose.onNodeWithTag("welcome-step-artists").assertIsDisplayed()
        compose.onNodeWithTag("welcome-next-button").assertIsNotEnabled()
        scrollClearOfDock(hasText("madk1d"))
        compose.onNodeWithText("madk1d").performClick()
        scrollClearOfDock(hasText("ONDA ANDAR"))
        compose.onNodeWithText("ONDA ANDAR").performClick()
        compose.onNodeWithTag("welcome-next-button").assertIsNotEnabled()
        scrollClearOfDock(hasText("КАСПЕР"))
        compose.onNodeWithText("КАСПЕР").performClick()
        compose.onNodeWithText("Готово к «Волне»").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("welcome-next-button").assertIsEnabled().performClick()

        // Step 5: Enabled playlist sources + manual option
        compose.onNodeWithTag("welcome-step-import").assertIsDisplayed()
        compose.onNodeWithTag("welcome-platform-yandex").assertDoesNotExist()
        for (platform in PlaylistPlatform.importOptions) {
            compose.onNodeWithTag("welcome-platform-${platform.name.lowercase()}").performScrollTo().assertIsDisplayed()
        }
        scrollClearOfDock(hasTestTag("welcome-manual-import-toggle"))
        compose.onNodeWithTag("welcome-manual-import-toggle").assertIsDisplayed()
        scrollClearOfDock(hasTestTag("welcome-platform-spotify"))
        compose.onNodeWithTag("welcome-platform-spotify").performClick()
        val linkInput = hasSetTextAction() and hasAnyAncestor(hasTestTag("welcome-playlist-link-field"))
        scrollClearOfDock(linkInput)
        compose.onNode(linkInput).performTextInput("https://open.spotify.com/playlist/abc")
        scrollClearOfDock(hasTestTag("welcome-check-link-button"))
        compose.onNodeWithTag("welcome-check-link-button").performClick()
        scrollClearOfDock(hasTestTag("welcome-playlist-preview"))
        compose.onNodeWithTag("welcome-playlist-preview").assertIsDisplayed()
        compose.onNodeWithText("Импортировать и завершить").assertIsDisplayed()
        compose.onNodeWithTag("welcome-next-button").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, finishCount)
            assertEquals(0, skipCount)
        }
    }

    @Test
    fun reopenedWizardKeepsLiveBrandedPaletteAndShowsCloseAction() {
        var observedBackground = Color.Unspecified
        val draft = WelcomeDraft(
            step = 1,
            maxVisitedStep = 1,
            appearance = Appearance(mode = "dark", accent = "amoled"),
        )

        compose.setContent {
            WelcomeWizardContent(
                draft = draft,
                artistSearch = WelcomeArtistSearch(),
                permissions = WelcomePermissions(false, false, false, false, {}, {}),
                reopened = true,
                onSkip = {},
                onChangeStep = {},
                onGoToStep = {},
                onName = {},
                onAppearance = {},
                onMiniPlayer = {},
                onScan = {},
                onSearchArtists = {},
                onToggleArtist = {},
                onSelectPlatform = {},
                onLink = {},
                onCheckLink = {},
                onCancelLinkCheck = {},
                onVkTitle = {},
                onCheckVkTrackList = { _, _ -> },
                onRequestPlaylistFilePicker = {},
                onClearPlaylistImport = {},
                onFinish = {},
            )
            NeDotifyTheme(draft.appearance, dark = true, artworkColor = null) {
                val bg = MaterialTheme.colorScheme.background
                SideEffect { observedBackground = bg }
            }
        }

        compose.onNodeWithText("Закрыть").assertIsDisplayed()
        compose.onNodeWithTag("appearance-accent-amoled").performScrollTo().assertIsSelected()
        compose.runOnIdle {
            assertEquals(Color(0xFF000000), observedBackground)
        }
    }

    @Test
    fun stepIndicatorAllowsReturningToVisitedStepsOnly() {
        var draft by mutableStateOf(WelcomeDraft(step = 2, maxVisitedStep = 2))

        compose.setContent {
            WelcomeWizardContent(
                draft = draft,
                artistSearch = WelcomeArtistSearch(),
                permissions = WelcomePermissions(false, false, false, false, {}, {}),
                onSkip = {},
                onChangeStep = { delta -> draft = welcomeStepTransition(draft, delta) },
                onGoToStep = { target -> draft = welcomeJumpToStep(draft, target) },
                onName = {},
                onAppearance = {},
                onMiniPlayer = {},
                onScan = {},
                onSearchArtists = {},
                onToggleArtist = {},
                onSelectPlatform = {},
                onLink = {},
                onCheckLink = {},
                onCancelLinkCheck = {},
                onVkTitle = {},
                onCheckVkTrackList = { _, _ -> },
                onRequestPlaylistFilePicker = {},
                onClearPlaylistImport = {},
                onFinish = {},
            )
        }

        compose.onNodeWithTag("welcome-dot-0").performClick()
        compose.runOnIdle { assertEquals(0, draft.step) }

        compose.onNodeWithTag("welcome-dot-4").performClick()
        compose.runOnIdle { assertEquals(0, draft.step) }

        compose.onNodeWithTag("welcome-dot-2").performClick()
        compose.runOnIdle { assertEquals(2, draft.step) }

        // Ensure artists guard blocks direct step jump past step 4.
        draft = draft.copy(step = ARTIST_WELCOME_STEP, maxVisitedStep = LAST_WELCOME_STEP, artists = listOf("One"))
        compose.runOnIdle {
            assertFalse(draft.canJumpToStep(LAST_WELCOME_STEP))
        }
    }
}
