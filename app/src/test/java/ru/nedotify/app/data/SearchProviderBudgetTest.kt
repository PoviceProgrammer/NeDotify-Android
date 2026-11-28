package ru.nedotify.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SearchProviderBudgetTest {
    @Test fun carriesRateLimitToNextQueryWithoutBlockingAnotherProvider() = runTest {
        var time = 1_000L
        val budget = SearchProviderBudget { time }
        assertEquals(429, (runCatching {
            budget.request("youtube") { throw SourceFailure("Rate limit", 429, "60") }
        }.exceptionOrNull() as SourceFailure).httpCode)
        assertEquals("track", budget.request("soundcloud") { "track" })
        var queried = false
        assertEquals(429, (runCatching {
            budget.request("youtube") { queried = true }
        }.exceptionOrNull() as SourceFailure).httpCode)
        assertFalse(queried)
        time += 60_000
        assertEquals("recovered", budget.request("youtube") { "recovered" })
    }

    @Test fun cancelledRequestReleasesProviderSlot() = runTest {
        val budget = SearchProviderBudget()
        val occupied = CompletableDeferred<Unit>()
        val first = async {
            budget.request("youtube") { occupied.await() }
        }
        runCurrent()
        val next = async { budget.request("youtube") { "next" } }
        runCurrent()
        assertFalse(next.isCompleted)
        first.cancel()
        assertEquals("next", next.await())
    }
}
