package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.nedotify.app.downloads.MeteredNetworkDeferredException
import ru.nedotify.app.downloads.isMeteredDeferredError
import ru.nedotify.app.downloads.mediaOriginRequestsDelay
import ru.nedotify.app.downloads.mediaResponseStatus
import ru.nedotify.app.downloads.mediaRetryAfter
import ru.nedotify.app.downloads.DownloadOriginCooldown
import ru.nedotify.app.downloads.DownloadDeferredFailure
import ru.nedotify.app.downloads.DeterministicAudioDefect
import ru.nedotify.app.downloads.InvalidDownloadedAudio
import ru.nedotify.app.downloads.StreamVerdict
import ru.nedotify.app.downloads.downloadRetry
import ru.nedotify.app.downloads.retryAfterTime
import ru.nedotify.app.downloads.streamVerdictMessage

/** Shares one metadata budget across candidates. The transfer has its own watchdog. */
internal class DownloadResolution(
    budgetMillis: Long,
    private val deadlineMessage: String,
    private val canTryNext: (Exception) -> Boolean,
    private val cooldown: DownloadOriginCooldown,
    private val now: () -> Long,
) {
    private var budget = budgetMillis
    private var firstFailure: Exception? = null
    private var retryableFailure: Exception? = null
    private var deferredUntil = 0L
    private var deferredFailure: Exception? = null
    private var firstRejectedTransfer: Exception? = null
    private val delayedOrigins = mutableSetOf<String>()
    var rejectedTransfers = 0
        private set

    fun remaining(reserve: Long = 0): Long = (budget - reserve.coerceAtLeast(0)).coerceAtLeast(0)

    suspend fun <T> resolve(origin: String, limit: Long, load: suspend () -> T): T? {
        val available = minOf(limit, remaining())
        if (isDelayed(origin) || available <= 0) return null
        val start = System.nanoTime()
        return try {
            withinBudget(available, deadlineMessage, load)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (metered: MeteredNetworkDeferredException) {
            throw metered
        } catch (error: Exception) {
            if (isMeteredDeferredError(error)) throw error
            recordFailure(origin, error)
            if (isTerminalResolveFailure(error)) rejectedTransfers++
            null
        } finally {
            budget -= ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0)
        }
    }

    fun recordFailure(origin: String, error: Exception) {
        if (firstFailure == null) firstFailure = error
        val status = mediaResponseStatus(error)
        if (mediaOriginRequestsDelay(error, status)) {
            val time = now()
            val deadline = mediaRetryAfter(error, status)?.let { retryAfterTime(it, time) } ?: time + 30_000L
            noteDelay(cooldown.defer(origin, deadline, time), error)
            delayedOrigins += origin
        } else if (retryableFailure == null && downloadRetry(error, 0, status)) {
            retryableFailure = error
        }
    }

    private fun noteDelay(deadline: Long, error: Exception) {
        if (deferredFailure == null || deadline > deferredUntil) {
            deferredUntil = deadline
            deferredFailure = error
        }
    }

    fun isDelayed(origin: String): Boolean {
        if (origin in delayedOrigins) return true
        val time = now()
        val deadline = cooldown.until(origin, time)
        if (deadline <= time) return false
        noteDelay(deadline, SourceFailure("Источник временно ограничил загрузку", 429))
        delayedOrigins += origin
        return true
    }

    suspend fun transfer(
        origin: String,
        stream: ResolvedStream,
        acceptFailure: (Exception) -> Boolean = canTryNext,
        send: suspend (ResolvedStream) -> Unit,
    ): Boolean {
        if (isDelayed(origin)) return false
        return try {
            send(stream)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (metered: MeteredNetworkDeferredException) {
            throw metered
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (isMeteredDeferredError(error)) {
                throw error
            }
            if (mediaOriginRequestsDelay(error)) {
                recordFailure(origin, error)
                return false
            }
            if (!acceptFailure(error)) throw error
            recordFailure(origin, error)
            if (firstRejectedTransfer == null) firstRejectedTransfer = error
            // A temporary CDN failure does not invalidate the recording identity.
            if (mediaResponseStatus(error) in setOf(404, 410) || error is InvalidDownloadedAudio ||
                generateSequence<Throwable>(error) { it.cause }.take(12).any { it is DeterministicAudioDefect }
            ) rejectedTransfers++
            false
        }
    }

    fun fail(): Nothing {
        deferredFailure?.let { error ->
            val remaining = (deferredUntil - now()).coerceAtLeast(0L)
            val seconds = remaining / 1000 + if (remaining % 1000 > 0) 1 else 0
            throw DownloadDeferredFailure(mediaResponseStatus(error) ?: 429, seconds.toString(), deferredUntil, error)
        }
        throw retryableFailure ?: firstRejectedTransfer ?: firstFailure ?: SourceFailure(DOWNLOAD_AUDIO_UNAVAILABLE)
    }
}

/**
 * Classifies terminal recording-level failures raised during `resolve()` (as opposed to transient
 * network, infrastructure, rate-limit, or guest-restriction failures) so dead `ProviderMapping` rows
 * can be removed instead of repeatedly wasting budget on every future download attempt (`[D-17]`).
 */
internal fun isTerminalResolveFailure(error: Throwable): Boolean {
    val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    if (chain.any { it is SourceConnectionFailure || it is SourceInfrastructureFailure || it is YouTubeGuestAudioUnavailable }) {
        return false
    }
    val status = mediaResponseStatus(error)
    if (status in setOf(404, 410)) return true
    if (chain.any { it is DeterministicAudioDefect || it is TerminalRecordingFailure || it is SoundCloudFormatUnavailable }) {
        return true
    }
    if (status != null) return false
    val source = chain.filterIsInstance<SourceFailure>().firstOrNull() ?: return false
    val msg = source.message.orEmpty()
    return msg == streamVerdictMessage(StreamVerdict.Live) ||
        msg == streamVerdictMessage(StreamVerdict.Empty) ||
        msg == streamVerdictMessage(StreamVerdict.DrmProtected) ||
        msg.startsWith("YouTube: ") ||
        msg.contains("SoundCloud предоставляет только превью") ||
        msg.contains("SoundCloud ограничил доступ") ||
        msg.contains("SoundCloud отключил стриминг") ||
        msg.contains("Трек защищён DRM")
}
