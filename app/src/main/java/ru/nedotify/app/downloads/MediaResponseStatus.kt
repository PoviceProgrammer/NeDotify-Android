package ru.nedotify.app.downloads

import androidx.media3.datasource.HttpDataSource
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

// A scheduled retry must survive process death and a WorkManager restart.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun mediaRetryAfter(error: Throwable, status: Int?): String? {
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

internal fun downloadRetryNotBefore(error: Throwable, status: Int?, now: Long): Long? =
    mediaRetryAfter(error, status)?.let { retryAfterTime(it, now) }

internal fun mediaOriginRequestsDelay(error: Throwable, status: Int? = mediaResponseStatus(error)): Boolean =
    status == 429 || (status == 503 && mediaRetryAfter(error, status) != null)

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
    return whenAllowed.takeIf { it > now }
}
