package ru.nedotify.app.ui

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.state.UiEvents

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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

    @Test fun rapidIdenticalAndLegacyMessagesAreDeliveredWithoutLoss() = runTest {
        val events = UiEvents()
        val received = async { events.messages.take(3).toList() }
        runCurrent()
        events.postMessage("Ошибка")
        events.postMessage("Ошибка")
        events.message.value = "legacy"
        assertEquals(listOf("Ошибка", "Ошибка", "legacy"), received.await())
        assertNull(events.message.value)
    }
}
