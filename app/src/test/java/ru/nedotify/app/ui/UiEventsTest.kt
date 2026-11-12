package ru.nedotify.app.ui

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.state.UiEvents

class UiEventsTest {
    @Test fun platformRequestsWaitForTheReplacementActivityAndAreConsumedOnce()=runTest {
        val events=UiEvents()
        assertTrue(events.openExternalUrl.tryEmit("https://accounts.spotify.com/authorize"))
        assertEquals("https://accounts.spotify.com/authorize",events.openExternalUrl.first())
        assertTrue(events.openExternalUrl.tryEmit("next"))
        assertEquals("next",events.openExternalUrl.first())
        events.requestLocalFile.emit("local:one")
        assertEquals("local:one",events.requestLocalFile.first())
    }
}
