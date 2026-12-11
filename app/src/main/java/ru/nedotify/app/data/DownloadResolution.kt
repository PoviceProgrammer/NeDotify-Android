package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.nedotify.app.downloads.mediaOriginRequestsDelay
import ru.nedotify.app.downloads.mediaResponseStatus
import ru.nedotify.app.downloads.mediaRetryAfter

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
    private val delayedOrigins = mutableSetOf<String>()
    var rejectedTransfers = 0
        private set

    fun remaining(reserve: Long = 0): Long = (budget - reserve.coerceAtLeast(0)).coerceAtLeast(0)

    suspend fun <T> resolve(origin: String, limit: Long, load: suspend () -> T): T? {
        val available = minOf(limit, remaining())
        if (available <= 0 || origin in delayedOrigins) return null
        val start = System.nanoTime()
        return try {
            withinBudget(available, deadlineMessage, load)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordFailure(origin, error)
            null
        } finally {
            budget -= ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0)
        }
    }

    fun recordFailure(origin: String, error: Exception) {
        if (firstFailure == null) firstFailure = error
        val status = mediaResponseStatus(error)
        if (status == 429 || status == 503) {
            val retryAfter = mediaRetryAfter(error, status)
            if (retryableFailure == null || retryAfter != null) {
                retryableFailure = SourceFailure("Источник временно ограничил загрузку", status, retryAfter)
                    .also { it.initCause(error) }
            }
            if (mediaOriginRequestsDelay(error, status)) delayedOrigins += origin
        }
    }

    suspend fun transfer(origin: String, stream: ResolvedStream, send: suspend (ResolvedStream) -> Unit): Boolean {
        if (origin in delayedOrigins) return false
        return try {
            send(stream)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (mediaOriginRequestsDelay(error)) {
                recordFailure(origin, error)
                return false
            }
            if (!canTryNext(error)) throw error
            if (firstRejectedTransfer == null) firstRejectedTransfer = error
            rejectedTransfers++
            false
        }
    }

    fun fail(): Nothing =
        throw retryableFailure ?: firstRejectedTransfer ?: firstFailure ?: SourceFailure(DOWNLOAD_AUDIO_UNAVAILABLE)
}
