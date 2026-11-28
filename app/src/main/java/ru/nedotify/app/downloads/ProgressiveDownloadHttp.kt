package ru.nedotify.app.downloads

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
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

private val byteRange = Regex("""bytes=(\d+)-(\d*)""")
private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
private val exhaustedRange = Regex("""bytes \*/(\d+)""", RegexOption.IGNORE_CASE)

internal class ProgressiveDownloadHttp(
    private val validator: () -> String?,
    private val saveValidator: (String?) -> Unit,
    private val requireRestart: () -> Unit,
    private val continuations: Call.Factory,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val requested = request.header("Range")?.let(byteRange::matchEntire)
        val start = requested?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val end = requested?.groupValues?.get(2)?.toLongOrNull()
        val saved = validator().takeIf { start > 0 }
        val response = chain.proceed(request.withValidator(saved))
        try {
            if (start > 0 && (response.code == HTTP_OK || response.code == 416)) changed()
            if (response.code != HTTP_PARTIAL) {
                if (start == 0L && response.isSuccessful) saveValidator(responseValidator(response.headers))
                return response
            }

            val range = readRange(response, start, end)
            if (start > 0) checkValidator(response.headers, saved)
            val current = saved ?: responseValidator(response.headers)
            if (start == 0L) saveValidator(current)
            val last = range.total?.let { minOf(end ?: Long.MAX_VALUE, it - 1) } ?: end
            if (last == range.last) return response
            if (current == null) throw IOException("Источник не подтвердил неизменность частей аудиофайла")
            return joinRanges(chain.call(), request, response, range, end, last, current)
        } catch (error: Exception) {
            response.close()
            throw error
        }
    }

    private fun joinRanges(
        parent: Call,
        request: Request,
        first: Response,
        range: PartialRange,
        end: Long?,
        lastKnown: Long?,
        saved: String,
    ): Response {
        val type = checkNotNull(first.body).contentType()
        val combinedLength = lastKnown?.let { it - range.first + 1 } ?: -1L
        val source = object : Source {
            private var response = first
            private var followUp: Call? = null
            private var current = range
            private var position = range.first
            private var total = range.total
            private var done = false

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (byteCount == 0L) return 0
                if (done) return -1
                if (position > current.last && !advance()) {
                    done = true
                    return -1
                }
                val count = checkNotNull(response.body).source().read(sink, minOf(byteCount, current.last - position + 1))
                if (count == -1L) throw EOFException("Источник прервал передачу диапазона аудио")
                position += count
                return count
            }

            private fun advance(): Boolean {
                response.close()
                if (end != null && position > end || total != null && position >= checkNotNull(total)) return false
                val next = request.newBuilder().header("Range", "bytes=$position-${end ?: ""}").build()
                if (parent.isCanceled() || Thread.currentThread().isInterrupted)
                    throw InterruptedIOException("Загрузка прервана")
                val call = continuations.newCall(next.withValidator(saved))
                followUp = call
                response = executeRange(call)
                if (response.code == 416 && total == null &&
                    response.header("Content-Range")?.let(exhaustedRange::matchEntire)?.groupValues?.get(1)
                        ?.toLongOrNull() == position
                ) {
                    checkValidator(response.headers, saved)
                    response.close()
                    return false
                }
                if (!response.isSuccessful && response.code != 416) {
                    throw SourceFailure("Источник временно недоступен", response.code, response.header("Retry-After"))
                }
                if (response.code != HTTP_PARTIAL) changed()
                checkValidator(response.headers, saved)
                current = readRange(response, position, end)
                val previousTotal = total
                val nextTotal = current.total
                if (previousTotal != null && (current.last >= previousTotal || nextTotal != null && previousTotal != nextTotal))
                    changed()
                total = nextTotal ?: previousTotal
                return true
            }

            override fun timeout() = checkNotNull(first.body).source().timeout()
            override fun close() {
                followUp?.cancel()
                response.close()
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

    private fun checkValidator(headers: Headers, saved: String?) {
        if (saved == null) changed()
        val current = headers[if (saved.startsWith('"')) "ETag" else "Last-Modified"]?.trim()
        if (current != null && current != saved) changed()
    }

    private fun changed(): Nothing {
        requireRestart()
        throw IOException("Источник изменил файл. Загрузка начнётся заново")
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
    if (etag != null) return etag.takeIf { it.length >= 2 && it.first() == '"' && it.last() == '"' }
    val modified = headers.getDate("Last-Modified") ?: return null
    val responseDate = headers.getDate("Date") ?: return null
    return headers["Last-Modified"]?.takeIf { modified.time <= responseDate.time - 60_000L }
}
