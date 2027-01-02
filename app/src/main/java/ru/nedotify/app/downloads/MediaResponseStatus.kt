package ru.nedotify.app.downloads

import androidx.media3.datasource.HttpDataSource
import ru.nedotify.app.data.MediaAccessFailure
import ru.nedotify.app.data.SourceFailure

/**
 * The HTTP status of a media failure.
 *
 * The status is classified where the response is seen — in the media client,
 * which turns a 401 or a 403 into a `SourceFailure` — but Media3 also
 * produces its own `InvalidResponseCodeException` for the codes the client
 * does not classify. Both are read here, so the retry policy and the user
 * text do not depend on which of the two happened.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun mediaResponseStatus(error: Throwable): Int? {
    val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    chain.filterIsInstance<SourceFailure>().firstOrNull { it.httpCode != null }?.let { return it.httpCode }
    return chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun isMediaAccessFailure(error: Throwable): Boolean =
    mediaResponseStatus(error) in setOf(401, 403) &&
        generateSequence(error) { it.cause }.take(12).any {
            it is MediaAccessFailure || it is HttpDataSource.InvalidResponseCodeException
        }

// A scheduled retry must survive process death and a WorkManager restart.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun mediaRetryAfter(error: Throwable, status: Int?): String? {
    val vkChallenge = generateSequence(error) { it.cause }.take(12)
        .filterIsInstance<ru.nedotify.app.data.VkChallengeFailure>()
        .firstOrNull()
    if (vkChallenge != null) return vkChallenge.retryAfter
    if (status !in setOf(429, 503)) return null
    return generateSequence(error) { it.cause }.take(12).firstNotNullOfOrNull { cause ->
        when (cause) {
            is SourceFailure -> cause.retryAfter.takeIf { cause.httpCode == status }
            is HttpDataSource.InvalidResponseCodeException -> cause.headerFields.entries.firstOrNull {
                it.key.equals("Retry-After", ignoreCase = true)
            }?.value?.firstOrNull().takeIf { cause.responseCode == status }
            else -> null
        }
    }
}

internal class DownloadDeferredFailure(status: Int, retryAfter: String, val deadline: Long, cause: Exception) :
    SourceFailure("Источник временно ограничил загрузку", status, retryAfter) {
    init { initCause(cause) }
}

internal const val MAX_RETRY_AFTER_MS = 10 * 60_000L

internal fun capRetryDeadline(deadline: Long, now: Long): Long {
    val ceiling = if (now <= Long.MAX_VALUE - MAX_RETRY_AFTER_MS) now + MAX_RETRY_AFTER_MS else Long.MAX_VALUE
    return deadline.coerceAtMost(ceiling)
}

internal fun downloadRetryNotBefore(error: Throwable, status: Int?, now: Long): Long? {
    val deferred = generateSequence(error) { it.cause }.take(12)
        .filterIsInstance<DownloadDeferredFailure>().firstOrNull()
    if (deferred != null) return deferred.deadline.takeIf { it > now }?.let { capRetryDeadline(it, now) }
    return mediaRetryAfter(error, status)?.let { retryAfterTime(it, now) }
}

internal fun mediaOriginRequestsDelay(error: Throwable, status: Int? = mediaResponseStatus(error)): Boolean =
    status == 429 ||
        (status == 503 && mediaRetryAfter(error, status) != null) ||
        generateSequence(error) { it.cause }.take(12).any { it is ru.nedotify.app.data.VkChallengeFailure }

internal fun retryAfterTime(value: String, now: Long): Long? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val whenAllowed = if (trimmed.all { it in '0'..'9' }) {
        val seconds = trimmed.toLongOrNull() ?: return null
        if (seconds > (Long.MAX_VALUE - now) / 1_000) return null
        now + seconds * 1_000
    } else {
        runCatching { okhttp3.Headers.Builder().add("Retry-After", trimmed).build().getDate("Retry-After") }
            .getOrNull()?.time ?: return null
    }
    return whenAllowed.takeIf { it > now }?.let { capRetryDeadline(it, now) }
}
