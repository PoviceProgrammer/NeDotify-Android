package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Shares one metadata budget across candidates. The transfer has its own watchdog. */
internal class DownloadResolution(
    budgetMillis: Long,
    private val deadlineMessage: String,
    private val canTryNext: (Exception) -> Boolean,
) {
    private var budget = budgetMillis
    private var firstFailure: Exception? = null
    private var retryableFailure: SourceFailure? = null
    private var firstRejectedTransfer: Exception? = null
    private var delayForOrigin = false
    var rejectedTransfers = 0
        private set

    fun remaining(reserve: Long = 0): Long = (budget - reserve.coerceAtLeast(0)).coerceAtLeast(0)

    suspend fun <T> resolve(limit: Long, load: suspend () -> T): T? {
        val available = minOf(limit, remaining())
        if (available <= 0 || delayForOrigin) return null
        val start = System.nanoTime()
        return try {
            withinBudget(available, deadlineMessage, load)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordFailure(error)
            null
        } finally {
            budget -= ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0)
        }
    }

    fun recordFailure(error: Exception) {
        if (firstFailure == null) firstFailure = error
        if (error is SourceFailure && error.httpCode in setOf(429, 503)) {
            if (retryableFailure == null || error.retryAfter != null) retryableFailure = error
            delayForOrigin = error.requestsDelay()
        }
    }

    suspend fun transfer(stream: ResolvedStream, send: suspend (ResolvedStream) -> Unit): Boolean =
        try {
            send(stream)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!canTryNext(error)) throw error
            if (firstRejectedTransfer == null) firstRejectedTransfer = error
            rejectedTransfers++
            false
        }

    fun fail(): Nothing =
        throw retryableFailure ?: firstRejectedTransfer ?: firstFailure ?: SourceFailure(DOWNLOAD_AUDIO_UNAVAILABLE)
}
