package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.GestureAction
import ru.nedotify.app.data.GestureSettings
import ru.nedotify.app.data.GestureSlot
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.LocalTopNotifications
import ru.nedotify.app.ui.style.controls.TopNotificationHost
import ru.nedotify.app.ui.style.controls.TopNotificationLayer

class GestureControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsOfferOnlyContextActionsAndResetFromTheHeader() {
        val settings = mutableStateOf(GestureSettings())
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                Column(Modifier.width(320.dp)) {
                    LiquidChromeHeader("Жесты", WindowInsets(0, 0, 0, 0), true, {}, centerTitle = true,
                        trailing = { GestureSettingsMenu(settings.value != GestureSettings()) { settings.value = GestureSettings() } })
                    GestureSettingsContent(settings.value) { slot, action -> settings.value = settings.value.withAction(slot, action) }
                }
            }
        }
        val row = compose.onNodeWithTag("gesture-LIBRARY_LEFT").assertIsDisplayed()
        row.performClick()
        compose.onNodeWithText("Добавить в очередь").assertIsDisplayed()
        compose.onNodeWithText("Играть следующим").assertIsDisplayed()
        compose.onNodeWithText("Поставить или убрать лайк").assertIsDisplayed()
        compose.onNodeWithText("Следующий трек").assertDoesNotExist()
        compose.onNodeWithText("Удалить из очереди").assertDoesNotExist()
        compose.onNodeWithText("Отключить жест").performClick()
        compose.waitUntil(5_000) { settings.value[GestureSlot.LIBRARY_LEFT] == GestureAction.OFF }
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Отключить жест"))
        compose.onNodeWithContentDescription("Действия с жестами").performClick()
        compose.onNodeWithText("Сбросить жесты").performClick()
        compose.onNodeWithText("Сбросить").performClick()
        compose.waitUntil(5_000) { settings.value == GestureSettings() }
    }

    @Test fun settingsScreenRendersAllFiveSectionsAtNarrowWidthAndLargeFontInBothThemes() {
        val settings = mutableStateOf(
            GestureSettings()
                .withAction(GestureSlot.MINI_LEFT, GestureAction.TOGGLE)
                .withAction(GestureSlot.DOUBLE_TAP, GestureAction.TOGGLE),
        )
        val dark = mutableStateOf(true)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.4f)) {
                NeDotifyTheme(dark.value, uiStyle = UiStyle.Branded) {
                    Column(Modifier.width(320.dp).height(640.dp)) {
                        LiquidChromeHeader("Жесты", WindowInsets(0, 0, 0, 0), true, {}, centerTitle = true,
                            trailing = { GestureSettingsMenu(settings.value != GestureSettings()) { settings.value = GestureSettings() } })
                        GestureSettingsContent(settings.value) { slot, action -> settings.value = settings.value.withAction(slot, action) }
                    }
                }
            }
        }
        val list = compose.onNode(hasScrollAction())
        for (caption in listOf("БИБЛИОТЕКА", "ОЧЕРЕДЬ", "МИНИ-ПЛЕЕР", "ПОЛНОЭКРАННЫЙ ПЛЕЕР", "ТАПЫ ПО ОБЛОЖКЕ")) {
            list.performScrollToNode(hasText(caption))
            compose.onNodeWithText(caption).assertIsDisplayed()
        }
        compose.onNodeWithTag("gesture-TRIPLE_TAP").assertIsDisplayed().performClick()
        compose.onNodeWithText("Воспроизведение / пауза").assertIsDisplayed()
        compose.onNodeWithText("Удалить из очереди").assertDoesNotExist()
        compose.onNodeWithText("Добавить в очередь").assertDoesNotExist()
        compose.onNodeWithText("Воспроизведение / пауза").performClick()
        compose.waitUntil(5_000) { settings.value[GestureSlot.TRIPLE_TAP] == GestureAction.TOGGLE }

        compose.runOnIdle { dark.value = false }
        compose.onNodeWithTag("gesture-TRIPLE_TAP").assertIsDisplayed()
    }

    @Test fun rowSwipesDispatchAllReassignmentsAndRespectDisabledVerticalAndEdgeGestures() {
        val settings = mutableStateOf(GestureSettings())
        val calls = mutableListOf<GestureAction>()
        compose.setContent {
            NeDotifyTheme(true) {
                CompositionLocalProvider(LocalGestureSettings provides settings.value) {
                    Column(Modifier.width(320.dp).padding(horizontal = 24.dp)) {
                        GestureSwipeRow(
                            "library",
                            GestureSlot.LIBRARY_LEFT,
                            GestureSlot.LIBRARY_RIGHT,
                            listOf(GestureAction.ENQUEUE, GestureAction.PLAY_NEXT, GestureAction.FAVORITE)
                                .associateWith { action -> { calls.add(action); Unit } },
                        ) {
                            Box(Modifier.fillMaxWidth().height(80.dp).testTag("gesture-library-row"))
                        }
                        GestureSwipeRow(
                            "queue",
                            GestureSlot.QUEUE_LEFT,
                            GestureSlot.QUEUE_RIGHT,
                            listOf(
                                GestureAction.REMOVE,
                                GestureAction.NEXT,
                                GestureAction.PREVIOUS,
                                GestureAction.FAVORITE,
                                GestureAction.TOGGLE,
                            ).associateWith { action -> { calls.add(action); Unit } },
                        ) {
                            Box(Modifier.fillMaxWidth().height(80.dp).testTag("gesture-queue-row"))
                        }
                    }
                }
            }
        }
        // Default actions
        for (tag in listOf("gesture-library-row", "gesture-queue-row")) {
            compose.onNodeWithTag(tag).performTouchInput { swipeLeft(startX = width * .88f, endX = width * .12f) }
            compose.onNodeWithTag(tag).performTouchInput { swipeRight(startX = width * .12f, endX = width * .88f) }
        }
        compose.runOnIdle {
            assertEquals(listOf(GestureAction.ENQUEUE, GestureAction.FAVORITE, GestureAction.REMOVE, GestureAction.PREVIOUS), calls)
            calls.clear()
            // Reassign library and queue to remaining actions
            settings.value = settings.value
                .withAction(GestureSlot.LIBRARY_LEFT, GestureAction.PLAY_NEXT)
                .withAction(GestureSlot.LIBRARY_RIGHT, GestureAction.ENQUEUE)
                .withAction(GestureSlot.QUEUE_LEFT, GestureAction.TOGGLE)
                .withAction(GestureSlot.QUEUE_RIGHT, GestureAction.NEXT)
        }
        compose.onNodeWithTag("gesture-library-row").performTouchInput { swipeLeft(startX = width * .88f, endX = width * .12f) }
        compose.onNodeWithTag("gesture-library-row").performTouchInput { swipeRight(startX = width * .12f, endX = width * .88f) }
        compose.onNodeWithTag("gesture-queue-row").performTouchInput { swipeLeft(startX = width * .88f, endX = width * .12f) }
        compose.onNodeWithTag("gesture-queue-row").performTouchInput { swipeRight(startX = width * .12f, endX = width * .88f) }
        compose.runOnIdle {
            assertEquals(listOf(GestureAction.PLAY_NEXT, GestureAction.ENQUEUE, GestureAction.TOGGLE, GestureAction.NEXT), calls)
            calls.clear()
            settings.value = settings.value
                .withAction(GestureSlot.LIBRARY_LEFT, GestureAction.OFF)
                .withAction(GestureSlot.QUEUE_RIGHT, GestureAction.FAVORITE)
        }
        // Disabled slot, vertical scroll gesture, and queue favorite reassignment
        compose.onNodeWithTag("gesture-library-row").performTouchInput { swipeLeft(startX = width * .88f, endX = width * .12f) }
        compose.onNodeWithTag("gesture-queue-row").performTouchInput { swipe(Offset(width * .6f, 4f), Offset(width * .4f, height - 4f)) }
        compose.onNodeWithTag("gesture-queue-row").performTouchInput { swipeRight(startX = width * .12f, endX = width * .88f) }
        compose.runOnIdle { assertEquals(listOf(GestureAction.FAVORITE), calls) }
    }

    @Test fun edgeStartingSwipeInsideSystemGestureMarginIsIgnored() {
        val calls = mutableListOf<GestureAction>()
        compose.setContent {
            NeDotifyTheme(true) {
                Box(Modifier.fillMaxSize()) {
                    GestureSwipeRow(
                        "edge",
                        GestureSlot.LIBRARY_LEFT,
                        GestureSlot.LIBRARY_RIGHT,
                        listOf(GestureAction.ENQUEUE, GestureAction.FAVORITE).associateWith { a -> { calls.add(a); Unit } },
                    ) {
                        Box(Modifier.fillMaxWidth().height(80.dp).testTag("edge-row"))
                    }
                }
            }
        }
        // Start at x = 2px (inside the >=16dp system gesture edge zone)
        compose.onNodeWithTag("edge-row").performTouchInput { swipeRight(startX = 2f, endX = width * .75f) }
        compose.onNodeWithTag("edge-row").performTouchInput { swipeLeft(startX = width - 2f, endX = width * .25f) }
        compose.runOnIdle { assertTrue("Edge swipes must be ignored: $calls", calls.isEmpty()) }
    }

    @Test fun queueRemovalSwipeOffersUndoActionThatRestoresTrack() {
        val undoToken = mutableStateOf<Long?>(null)
        var removed = false
        var undone = false
        compose.setContent {
            val snack = remember { SnackbarHostState() }
            val notices = remember(snack) { TopNotificationLayer(snack) }
            LaunchedEffect(undoToken.value) {
                val token = undoToken.value ?: return@LaunchedEffect
                val result = snack.showSnackbar("Трек удалён из очереди", "Отменить", duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) undone = true
                if (undoToken.value == token) undoToken.value = null
            }
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                CompositionLocalProvider(LocalTopNotifications provides notices) {
                    Box(Modifier.width(360.dp).height(320.dp).padding(horizontal = 24.dp)) {
                        GestureSwipeRow(
                            "queue-undo",
                            GestureSlot.QUEUE_LEFT,
                            GestureSlot.QUEUE_RIGHT,
                            mapOf(GestureAction.REMOVE to {
                                removed = true
                                undoToken.value = 1L
                            }),
                        ) {
                            Box(Modifier.fillMaxWidth().height(80.dp).testTag("queue-undo-row"))
                        }
                        TopNotificationHost(Modifier.align(Alignment.TopCenter))
                    }
                }
            }
        }
        compose.onNodeWithTag("queue-undo-row").performTouchInput { swipeLeft(startX = width * .88f, endX = width * .12f) }
        compose.waitUntil(5_000) { removed }
        compose.onNodeWithText("Трек удалён из очереди").assertIsDisplayed()
        compose.onNodeWithText("Отменить").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { undone }
        assertTrue(undone)
    }

    @Test fun miniPlayerUsesCardForSwipesBottomEdgeForSeekingAndSupportsAllReassignments() {
        val now = LiquidNativeFixtures.now(playing = false).copy(canSkipPrevious = true, canSkipNext = true)
        val settings = mutableStateOf(GestureSettings())
        val calls = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true) {
                CompositionLocalProvider(LocalGestureSettings provides settings.value) {
                    Box(Modifier.width(320.dp)) {
                        MiniPlayerBar(
                            now,
                            0,
                            false,
                            onOpen = { calls += "open" },
                            onToggle = { calls += "toggle" },
                            onLike = { calls += "like" },
                            artworkPainter = ColorPainter(Color.Red),
                            onSeek = { calls += "seek" },
                            onPrevious = { calls += "previous" },
                            onNext = { calls += "next" },
                        )
                    }
                }
            }
        }
        val mini = compose.onNodeWithTag("liquid-mini-player")
        mini.performTouchInput { swipeLeft(startX = width * .80f, endX = width * .20f) }
        mini.performTouchInput { swipeRight(startX = width * .20f, endX = width * .80f) }
        mini.performTouchInput { swipe(Offset(width * .20f, height - 3f), Offset(width * .80f, height - 3f)) }
        compose.runOnIdle {
            assertEquals(listOf("next", "previous", "seek"), calls)
            calls.clear()
            settings.value = settings.value
                .withAction(GestureSlot.MINI_LEFT, GestureAction.FAVORITE)
                .withAction(GestureSlot.MINI_RIGHT, GestureAction.TOGGLE)
        }
        mini.performTouchInput { swipeLeft(startX = width * .80f, endX = width * .20f) }
        mini.performTouchInput { swipeRight(startX = width * .20f, endX = width * .80f) }
        compose.runOnIdle {
            assertEquals(listOf("like", "toggle"), calls)
            calls.clear()
            // Disabling both swipes restores full-card horizontal seek
            settings.value = settings.value
                .withAction(GestureSlot.MINI_LEFT, GestureAction.OFF)
                .withAction(GestureSlot.MINI_RIGHT, GestureAction.OFF)
        }
        mini.performTouchInput { swipeRight(startX = width * .20f, endX = width * .80f) }
        compose.runOnIdle { assertEquals(listOf("seek"), calls) }
    }

    @Test fun fullPlayerSwipesAndArtworkDoubleAndTripleTapsAreExclusiveAndReassignable() {
        val now = LiquidNativeFixtures.now(playing = false).copy(canSkipPrevious = true, canSkipNext = true)
        val settings = mutableStateOf(GestureSettings())
        val calls = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true) {
                CompositionLocalProvider(LocalGestureSettings provides settings.value) {
                    LiquidPlayerContent(
                        now,
                        false,
                        { calls += "like" },
                        {},
                        { calls += "previous" },
                        { calls += "toggle" },
                        { calls += "next" },
                        {},
                        {},
                        {},
                        {},
                        timeline = {},
                        artworkPainter = ColorPainter(Color.Red),
                    )
                }
            }
        }
        val art = compose.onNodeWithTag("liquid-full-artwork")
        art.performTouchInput { swipeLeft(startX = width * .80f, endX = width * .20f) }
        art.performTouchInput { swipeRight(startX = width * .20f, endX = width * .80f) }
        art.performTouchInput { click(); advanceEventTime(70); click(); advanceEventTime(70); click() }
        compose.waitUntil(5_000) { calls.size >= 3 }
        compose.runOnIdle { assertEquals(listOf("next", "previous", "next"), calls) }
        art.performTouchInput { doubleClick() }
        compose.waitUntil(5_000) { calls.size >= 4 }
        compose.onNodeWithTag("artwork-tap-feedback").assertExists()
        compose.runOnIdle {
            assertEquals(listOf("next", "previous", "next", "like"), calls)
            calls.clear()
            // Reassign full-player swipes and disable double tap while keeping triple tap active
            settings.value = settings.value
                .withAction(GestureSlot.FULL_LEFT, GestureAction.TOGGLE)
                .withAction(GestureSlot.FULL_RIGHT, GestureAction.FAVORITE)
                .withAction(GestureSlot.DOUBLE_TAP, GestureAction.OFF)
                .withAction(GestureSlot.TRIPLE_TAP, GestureAction.TOGGLE)
        }
        art.performTouchInput { swipeLeft(startX = width * .80f, endX = width * .20f) }
        art.performTouchInput { swipeRight(startX = width * .20f, endX = width * .80f) }
        art.performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle { assertEquals(listOf("toggle", "like"), calls) }
        art.performTouchInput { click(); advanceEventTime(70); click(); advanceEventTime(70); click() }
        compose.waitUntil(5_000) { calls.size >= 3 }
        compose.runOnIdle { assertEquals(listOf("toggle", "like", "toggle"), calls) }
    }
}
