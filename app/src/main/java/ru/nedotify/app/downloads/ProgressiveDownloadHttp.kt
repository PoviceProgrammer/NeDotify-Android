package ru.nedotify.app.downloads

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import ru.nedotify.app.data.SourceFailure
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_PARTIAL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

internal const val OFFLINE_VALIDATOR = "nedotify.offline.validator.v2"
internal const val OFFLINE_RESTART_REQUIRED = "nedotify.offline.restartRequired"

/**
 * Raised when a ranged resume or continuation detects that the origin ignored `Range`,
 * returned `416`, changed representation/length, or omitted a required validator.
 * Callers may clear the partial progressive cache and perform a single clean restart from byte 0.
 */
internal class ProgressiveRestartRequiredException(
    message: String = "Источник изменил файл. Загрузка начнётся заново",
) : IOException(message)

internal fun isProgressiveRestartRequired(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(12).any { it is ProgressiveRestartRequiredException }

private val byteRange = Regex("""bytes=(\d+)-(\d*)""")
private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
private val exhaustedRange = Regex("""bytes \*/(\d+)""", RegexOption.IGNORE_CASE)

internal class ProgressiveDownloadHttp(
    private val validator: () -> String?,
    private val saveValidator: (String?) -> Unit,
    private val requireRestart: () -> Unit,
    private val continuations: Call.Factory,
    private val rangeChunkBytes: Long? = null,
    private val requireResumeValidator: Boolean = true,
    private val acceptRedirectUrl: (HttpUrl) -> Boolean = { ru.nedotify.app.data.MediaUrlPolicy.acceptsAnySource(it.toString()) },
    private val expectedContentLength: () -> Long? = { null },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val requested = request.header("Range")?.let(byteRange::matchEntire)
        val start = requested?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val end = requested?.groupValues?.get(2)?.toLongOrNull()
        val saved = validator().takeIf { start > 0 }
        val requestEnd = chunkEnd(start, end)
        val response = chain.proceed(rangeRequest(request, start, requestEnd).withValidator(saved))
        try {
            if (start > 0 && (response.code == HTTP_OK || response.code == 416)) changed()
            if (response.isSuccessful) checkContentTypeAudio(response)
            if (response.code != HTTP_PARTIAL) {
                if (start == 0L && response.isSuccessful) saveValidator(responseValidator(response.headers))
                return response
            }

            val range = readRange(response, start, requestEnd)
            if (start > 0) {
                val savedTotal = expectedContentLength()?.takeIf { it > 0L }
                if (savedTotal != null && range.total != null && range.total != savedTotal) changed()
                checkValidator(response.headers, saved, requireSaved = requireResumeValidator)
            }
            val current = saved ?: responseValidator(response.headers)
            if (start == 0L) saveValidator(current)
            val last = range.total?.let { minOf(end ?: Long.MAX_VALUE, it - 1) } ?: end
            if (last == range.last) return response
            // A playback seek opens the same signed representation at a new position.
            // Downloads still require a saved validator when joining persisted bytes.
            val allowSessionJoin = (start == 0L || !requireResumeValidator) && range.total != null
            if (current == null && !allowSessionJoin) {
                throw IOException("Источник не подтвердил неизменность частей аудиофайла")
            }
            return joinRanges(chain.call(), request, response, range, end, last, current)
        } catch (error: Exception) {
            response.close()
            throw error
        }
    }

    private fun chunkEnd(start: Long, end: Long?): Long? {
        val chunk = rangeChunkBytes ?: return end
        val limit = start + (chunk - 1).coerceAtMost(Long.MAX_VALUE - start)
        return minOf(end ?: Long.MAX_VALUE, limit)
    }

    private fun rangeRequest(request: Request, start: Long, end: Long?): Request =
        if (rangeChunkBytes == null) request
        else request.newBuilder()
            .header("Range", "bytes=$start-${end ?: ""}")
            .header("Accept-Encoding", "identity")
            .build()

    private fun joinRanges(
        parent: Call,
        request: Request,
        first: Response,
        range: PartialRange,
        end: Long?,
        lastKnown: Long?,
        saved: String?,
    ): Response {
        val type = checkNotNull(first.body).contentType()
        val combinedLength = lastKnown?.let { it - range.first + 1 } ?: -1L
        val sessionEtag = first.header("ETag")?.trim()
        val origin = request.tag(ru.nedotify.app.data.MediaSourceTag::class.java)?.source
            ?: ru.nedotify.app.data.MediaUrlPolicy.sourceFor(request.url)
        val canUseRedirectedContinuation = first.request.url != request.url && (
            acceptRedirectUrl(first.request.url) ||
                (origin != null && ru.nedotify.app.data.MediaUrlPolicy.acceptsRedirect(origin, first.request.url))
            )
        val continuationBase = if (canUseRedirectedContinuation) {
            first.request
        } else {
            request
        }
        val source = object : Source {
            private val lock = Any()
            private var response = first
            private var followUp: Call? = null
            private var current = range
            private var position = range.first
            private var total = range.total
            private var done = false
            private var closed = false

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (byteCount == 0L) return 0
                while (true) {
                    val nextChunk = synchronized(lock) {
                        if (closed) throw InterruptedIOException("Загрузка прервана")
                        if (done) return -1
                        if (position <= current.last) {
                            checkNotNull(response.body).source() to minOf(byteCount, current.last - position + 1)
                        } else {
                            null
                        }
                    }
                    if (nextChunk != null) {
                        val (activeSource, toRead) = nextChunk
                        val count = activeSource.read(sink, toRead)
                        if (count == -1L) throw EOFException("Источник прервал передачу диапазона аудио")
                        synchronized(lock) { position += count }
                        return count
                    }
                    if (!advance()) return -1
                }
            }

            private fun advance(): Boolean {
                val oldResponse: Response
                val nextRequest: Request
                val currentPosition: Long
                val currentTotal: Long?
                synchronized(lock) {
                    if (closed) throw InterruptedIOException("Загрузка прервана")
                    oldResponse = response
                    currentPosition = position
                    currentTotal = total
                    if (end != null && currentPosition > end || currentTotal != null && currentPosition >= currentTotal) {
                        done = true
                        return false
                    }
                    if (parent.isCanceled() || Thread.currentThread().isInterrupted) {
                        throw InterruptedIOException("Загрузка прервана")
                    }
                    val nextEnd = if (rangeChunkBytes == null) end
                        else chunkEnd(currentPosition, listOfNotNull(end, currentTotal?.minus(1)).minOrNull())
                    val next = continuationBase.newBuilder().header("Range", "bytes=$currentPosition-${nextEnd ?: ""}").build()
                    nextRequest = rangeRequest(next, currentPosition, nextEnd).withValidator(saved)
                }
                oldResponse.close()
                val call = continuations.newCall(nextRequest)
                synchronized(lock) {
                    if (closed) {
                        call.cancel()
                        throw InterruptedIOException("Загрузка прервана")
                    }
                    followUp = call
                }
                val nextResponse = try {
                    executeRange(call)
                } finally {
                    synchronized(lock) {
                        if (followUp === call) followUp = null
                    }
                }
                try {
                    synchronized(lock) {
                        if (closed) {
                            nextResponse.close()
                            throw InterruptedIOException("Загрузка прервана")
                        }
                        response = nextResponse
                    }
                    if (nextResponse.code == 416 && currentTotal == null &&
                        nextResponse.header("Content-Range")?.let(exhaustedRange::matchEntire)?.groupValues?.get(1)
                            ?.toLongOrNull() == currentPosition
                    ) {
                        checkValidator(
                            nextResponse.headers,
                            saved,
                            requireSaved = saved != null,
                            sessionEtag = sessionEtag,
                            requirePresent = false,
                        )
                        synchronized(lock) { done = true }
                        nextResponse.close()
                        return false
                    }
                    if (!nextResponse.isSuccessful && nextResponse.code != 416) {
                        throw SourceFailure("Источник временно недоступен", nextResponse.code, nextResponse.header("Retry-After"))
                    }
                    if (nextResponse.code != HTTP_PARTIAL) changed()
                    checkContentTypeAudio(nextResponse)
                    checkValidator(nextResponse.headers, saved, requireSaved = saved != null, sessionEtag = sessionEtag)
                    val requestedEnd = nextRequest.header("Range")?.let(byteRange::matchEntire)
                        ?.groupValues?.get(2)?.toLongOrNull()
                    val nextRange = readRange(nextResponse, currentPosition, requestedEnd)
                    val nextTotal = nextRange.total
                    if (currentTotal != null && (nextRange.last >= currentTotal || nextTotal != null && currentTotal != nextTotal)) {
                        changed()
                    }
                    if (saved == null && currentTotal != null && nextTotal != currentTotal) {
                        changed()
                    }
                    synchronized(lock) {
                        current = nextRange
                        total = nextTotal ?: currentTotal
                    }
                    return true
                } catch (error: Exception) {
                    nextResponse.close()
                    throw error
                }
            }

            override fun timeout(): Timeout = synchronized(lock) {
                if (closed) Timeout.NONE else checkNotNull(response.body).source().timeout()
            }
            override fun close() {
                val callToCancel: Call?
                val responseToClose: Response
                synchronized(lock) {
                    if (closed) return
                    closed = true
                    callToCancel = followUp
                    followUp = null
                    responseToClose = response
                }
                callToCancel?.cancel()
                responseToClose.close()
            }
        }.buffer()
        val body = object : ResponseBody() {
            override fun contentType() = type
            override fun contentLength() = combinedLength
            override fun source() = source
        }
        return first.newBuilder().body(body)
            .removeHeader("Content-Length")
            .removeHeader("Content-Range")
            .apply {
                // Media3 derives a read limit from either header. With an unknown total,
                // the first range's header would stop it before the continuation.
                if (lastKnown != null) {
                    header("Content-Length", combinedLength.toString())
                    header("Content-Range", "bytes ${range.first}-$lastKnown/${range.total ?: "*"}")
                }
            }
            .build()
    }

    private fun readRange(response: Response, start: Long, end: Long?): PartialRange {
        val received = response.header("Content-Range")?.let(contentRange::matchEntire)
        val first = received?.groupValues?.get(1)?.toLongOrNull()
        val last = received?.groupValues?.get(2)?.toLongOrNull()
        val complete = received?.groupValues?.get(3)
        val total = complete?.toLongOrNull()
        val length = checkNotNull(response.body).contentLength()
        if (first != start || last == null || last < start || last == Long.MAX_VALUE ||
            end != null && last > end || complete != "*" && total == null || total != null && last >= total ||
            length >= 0 && length != last - start + 1
        ) {
            requireRestart()
            throw IOException("Источник вернул неверный диапазон аудио")
        }
        return PartialRange(start, last, total)
    }

    private fun checkContentTypeAudio(response: Response) {
        val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)
        if (contentType != null && (contentType.startsWith("text/") || contentType in setOf(
                "application/json",
                "application/xml",
                "application/xhtml+xml",
                "application/javascript",
                "application/vnd.apple.mpegurl",
                "application/x-mpegurl",
                "audio/mpegurl",
                "audio/x-mpegurl",
            ))
        ) {
            throw DeterministicAudioDefect("Источник вернул некорректный тип ответа вместо аудио")
        }
    }

    private fun checkValidator(
        headers: Headers,
        saved: String?,
        requireSaved: Boolean = true,
        sessionEtag: String? = null,
        requirePresent: Boolean = requireSaved,
    ) {
        if (saved == null) {
            if (requireSaved) changed()
            if (sessionEtag != null) {
                val nextEtag = headers["ETag"]?.trim()
                if (nextEtag != null && nextEtag != sessionEtag) changed()
            }
            return
        }
        val current = headers[if (saved.startsWith('"')) "ETag" else "Last-Modified"]?.trim()
        if ((requirePresent && current == null) || (current != null && current != saved)) changed()
    }

    private fun changed(): Nothing {
        requireRestart()
        throw ProgressiveRestartRequiredException()
    }
}

// Keep a blocked range request interruptible while the downloader is paused.
private fun executeRange(call: Call): Response {
    val result = CompletableFuture<Response>()
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, error: IOException) { result.completeExceptionally(error) }
        override fun onResponse(call: Call, response: Response) {
            if (!result.complete(response)) response.close()
        }
    })
    return try {
        result.get()
    } catch (interrupted: InterruptedException) {
        result.thenAccept(Response::close)
        call.cancel()
        Thread.currentThread().interrupt()
        throw InterruptedIOException("Загрузка прервана").also { it.initCause(interrupted) }
    } catch (failure: ExecutionException) {
        throw failure.cause as? IOException ?: IOException(failure.cause)
    }
}

private data class PartialRange(val first: Long, val last: Long, val total: Long?)

private fun Request.withValidator(value: String?) =
    if (value == null) this else newBuilder().header("If-Range", value).build()

private fun responseValidator(headers: Headers): String? {
    val etag = headers["ETag"]?.trim()
    if (etag != null && !etag.startsWith("W/", ignoreCase = true) &&
        etag.length >= 2 && etag.first() == '"' && etag.last() == '"'
    ) {
        return etag
    }
    val modified = headers.getDate("Last-Modified") ?: return null
    val responseDate = headers.getDate("Date") ?: return null
    return headers["Last-Modified"]?.takeIf { modified.time <= responseDate.time - 60_000L }
}
