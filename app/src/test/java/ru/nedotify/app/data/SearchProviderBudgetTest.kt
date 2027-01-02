package ru.nedotify.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun timeoutCoversWaitingForTheSingleProviderPermit() = runTest {
        val budget = SearchProviderBudget()
        val occupied = CompletableDeferred<Unit>()
        val hung = async {
            budget.request("youtube") { occupied.await(); "hung" }
        }
        runCurrent()
        // A queued section of the same permit=1 provider must time out on the
        // deadline instead of waiting for the hung section and starting its own budget.
        val queued = async {
            runCatching { budget.request("youtube", timeoutMs = 1_000) { "queued" } }
        }
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue(queued.isCompleted)
        assertTrue(
            queued.await().exceptionOrNull() is TimeoutCancellationException,
        )
        // The timed-out waiter never held the permit; releasing the hung holder frees it.
        hung.cancel()
        runCurrent()
        assertEquals("next", budget.request("youtube", timeoutMs = 1_000) { "next" })
    }

    @Test fun timeoutOfHolderReleasesProviderSlot() = runTest {
        val budget = SearchProviderBudget()
        val occupied = CompletableDeferred<Unit>()
        val error = runCatching {
            budget.request("youtube", timeoutMs = 500) { occupied.await() }
        }.exceptionOrNull()
        assertTrue(error is TimeoutCancellationException)
        assertEquals("next", budget.request("youtube", timeoutMs = 1_000) { "next" })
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

    @Test fun circuitOpensAfterTransientFailuresAndAllowsOneRecovery() = runTest {
        var time = 0L
        val budget = SearchProviderBudget { time }
        repeat(3) { runCatching { budget.request("itunes") { throw SourceFailure("temporary", 503) } } }
        var attempts = 0
        runCatching { budget.request("itunes") { attempts++ } }
        assertEquals(0, attempts)
        time += 30_001
        assertEquals("ok", budget.request("itunes") { "ok" })
        assertEquals("ok", budget.request("itunes") { "ok" })
    }

    @Test fun capsFarFutureRetryAfterAndHandlesBackwardClockJump() = runTest {
        var time = 1_000_000L
        val budget = SearchProviderBudget { time }
        runCatching { budget.request("soundcloud") { throw SourceFailure("Rate limit", 429, "86400") } }
        assertFalse(budget.available("soundcloud"))
        // Simulate wall clock stepping backwards by 20 minutes; cooldown must clamp to now + 10 min.
        time = 100_000L
        assertFalse(budget.available("soundcloud"))
        time += ru.nedotify.app.downloads.MAX_RETRY_AFTER_MS
        assertTrue(budget.available("soundcloud"))
        assertEquals("ok", budget.request("soundcloud") { "ok" })
    }

    @Test fun secondaryProvidersCannotOccupyAllMetadataSlots() = runTest {
        val budget = SearchProviderBudget()
        val stop = CompletableDeferred<Unit>()
        val auxiliary = listOf("itunes", "hitmos", "lmusic", "lrc.red").map { provider ->
            async { budget.request(provider) { stop.await() } }
        }
        runCurrent()
        val primary = async { budget.request("youtube") { "recording" } }
        runCurrent()
        assertTrue(primary.isCompleted)
        assertEquals("recording", primary.await())
        stop.complete(Unit)
        auxiliary.forEach { it.await() }
    }
}
