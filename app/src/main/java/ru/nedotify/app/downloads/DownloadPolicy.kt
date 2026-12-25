package ru.nedotify.app.downloads

import kotlinx.coroutines.CancellationException
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.SourceFailure
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Why a stream cannot be stored for offline playback.
 *
 * The verdict and its text belong together: the old message claimed that a
 * protected stream "requires a separate offline licence", which is false —
 * the app has no way to obtain one, and the stream is simply not storable.
 */
enum class StreamVerdict {
    /** A live stream has no end: it can never become a finished track. */
    Live,

    /** The playlist declares no audio fragments. */
    Empty,

    /** The stream is encrypted with a protection the app cannot decode. */
    DrmProtected
}

/** The user-facing text of a verdict. */
fun streamVerdictMessage(verdict: StreamVerdict): String = when (verdict) {
    StreamVerdict.Live -> "Прямые эфиры нельзя сохранить как завершённый трек"
    StreamVerdict.Empty -> "В записи нет аудиофрагментов"
    StreamVerdict.DrmProtected -> "Поток защищён DRM. Его нельзя сохранить для офлайн-воспроизведения"
}

/** The verdict of a package that must not be published as complete. */
sealed interface DownloadCompletion {
    /** The bytes are the whole recording. */
    data object Complete : DownloadCompletion

    /** The bytes are not the whole recording; the text says why. */
    data class Incomplete(val reason: String) : DownloadCompletion
}

/** The largest package the app stores. A recording beyond that is refused. */
const val MAX_DOWNLOAD_BYTES: Long = 512L * 1024 * 1024

/** The free space a download needs before it may start. */
const val MIN_FREE_BYTES: Long = 64L * 1024 * 1024

/** Leave room for the library database and other writes while downloading. */
internal const val DOWNLOAD_SPACE_RESERVE_BYTES = 32L * 1024 * 1024

internal fun canContinueDownload(availableBytes: Long, declaredBytes: Long, receivedBytes: Long): Boolean =
    availableBytes >= DOWNLOAD_SPACE_RESERVE_BYTES &&
        (declaredBytes - receivedBytes).coerceAtLeast(0) <= availableBytes - DOWNLOAD_SPACE_RESERVE_BYTES

/**
 * Whether the received bytes are the whole recording.
 *
 * The provider declares a total; the download may deliver less. A declared
 * total that is not reached means the package is truncated, and a package
 * that is published as complete is then played as if it ended — the user
 * hears a track that stops in the middle. The worker then checks for an audio
 * track and validates its duration using the saved bytes.
 */
fun downloadCompletion(declaredTotal: Long?, received: Long): DownloadCompletion {
    if (received <= 0) return DownloadCompletion.Incomplete("Источник вернул пустой файл")
    if (declaredTotal != null && declaredTotal > 0 && received < declaredTotal)
        return DownloadCompletion.Incomplete("Файл загружен не полностью")
    if (declaredTotal != null && declaredTotal > 0 && received > declaredTotal)
        return DownloadCompletion.Incomplete("Размер скачанного файла не совпадает с ответом источника")
    return DownloadCompletion.Complete
}

internal fun audioDurationDefect(expectedMs: Long, actualMs: Long): String? = when {
    actualMs <= 0 -> "Не удалось определить длительность скачанного аудио"
    expectedMs > 0 && actualMs < expectedMs - maxOf(5_000L, expectedMs / 20) ->
        "Скачанная запись короче трека из каталога"
    expectedMs > 0 && actualMs > expectedMs * 1.25 + 5_000 ->
        "Скачанная запись длиннее трека из каталога"
    else -> null
}

/**
 * Whether the device has room for the download.
 *
 * The probe happens before the transfer: a full disk turns every retry into
 * the same failure, so it must not be treated as a transient error. The
 * probe **fails closed**: a volume whose free space cannot be read is a
 * volume the app may not fill, because a download that fills the disk takes
 * the whole app down with it.
 */
fun freeSpaceSufficient(availableBytes: Long?, requiredBytes: Long): Boolean =
    availableBytes != null && availableBytes >= requiredBytes

/**
 * The size the provider declared for the whole file.
 *
 * Media3 reports the **total** content length of the resource, not the
 * number of bytes that are still missing: `CacheWriter.getLength()` is
 * `endPosition - dataSpec.position`, and the progressive downloader builds
 * its request with the position 0. The bytes that were committed before the
 * attempt are therefore already counted in the declared total, and adding
 * them again would report a file that is larger than it is.
 *
 * A server that ignores the range does not change this: Media3's HTTP data
 * source skips the prefix it already has and reports the remaining length,
 * so the end position stays the size of the whole file.
 *
 * @return the expected size, or `null` when the provider declared none.
 */
fun expectedTotal(declared: Long): Long? = if (declared <= 0) null else declared

/**
 * The failure of a disk that is full.
 *
 * The failure carries its own type: a message that only *says* "no space
 * left" is not a verdict the app can recognise, and an unrecognised
 * `IOException` is a transient error that the retry policy would repeat
 * until the attempt budget is spent.
 */
class DiskFullException(val reason: String) : IOException(reason)

/** The failure of a volume whose free space cannot be read. */
class FreeSpaceUnknownException : IOException("Не удалось проверить свободное место. Повторите загрузку")

/** Raised when a metered network violates the user's unmetered-only download restriction. */
internal class MeteredNetworkDeferredException : IOException("Загрузка отложена до подключения к безлимитной сети")

/** Cancels active downloads when the unmetered-only restriction becomes active mid-flight. */
internal class MeteredNetworkCancellationException : CancellationException("Загрузка отложена до подключения к безлимитной сети")

internal fun isMeteredDeferredError(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(12).any {
        it is MeteredNetworkDeferredException || it is MeteredNetworkCancellationException
    }

/**
 * Whether the failure is "the disk is full".
 *
 * `ENOSPC` is an `IOException`, so without this check the retry policy would
 * treat a full disk as a transient error and retry it until the attempt
 * budget is spent. The app's **own** verdict is recognised by its type: a
 * text that happens to contain the words of the message is not a verdict.
 */
fun isDiskFull(error: Throwable): Boolean {
    val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    if (chain.any { it is DiskFullException }) return true
    return chain.any { cause ->
        val message = cause.message?.lowercase().orEmpty()
        message.contains("enospc") || message.contains("no space left on device") ||
            message.contains("not enough space") || message.contains("disk full")
    }
}

/** The text of a full disk. It is final: the user has to free space. */
const val DISK_FULL_MESSAGE = "Не удалось сохранить музыку. Проверьте свободное место"

/** The failure of a disk that is full. */
fun diskFullFailure(): IOException = DiskFullException(DISK_FULL_MESSAGE)

/**
 * Whether the package is larger than the app stores.
 *
 * The ceiling is checked against the **committed** bytes, so a package that
 * is already too large is cancelled instead of being written to the end.
 */
fun exceedsDownloadCeiling(committedBytes: Long): Boolean = committedBytes > MAX_DOWNLOAD_BYTES

/** A repeated progress callback does not keep a stalled transfer alive. */
internal class DownloadProgressClock(startedAt: Long) {
    private data class Sample(val bytes: Long, val at: Long)
    private val latest = AtomicReference(Sample(0, startedAt))

    fun onProgress(bytes: Long, now: Long) {
        latest.updateAndGet { sample ->
            if (bytes > sample.bytes) Sample(bytes, maxOf(now, sample.at)) else sample
        }
    }

    fun idleFor(now: Long): Long = now - latest.get().at
}

internal class InvalidDownloadedAudio(message: String) : IOException(message)

/**
 * A deterministic validation failure (wrong track duration, no audio track,
 * or non-audio content type) that will reproduce identically on the same URL.
 */
internal class DeterministicAudioDefect(message: String) : SourceFailure(message)

/**
 * Whether the worker may try again.
 *
 * The decision is one function, so that it can be pinned: a full disk or a
 * deterministic audio defect is never retried. Authorization errors get a
 * retry only at the media URL.
 */
fun downloadRetry(error: Throwable, attempt: Int, status: Int?): Boolean {
    if (error is MeteredNetworkDeferredException || isDiskFull(error) || error is FreeSpaceUnknownException || !downloadCanRetry(attempt, status))
        return false
    val chain = generateSequence(error) { it.cause }.take(12).toList()
    if (chain.any { it is MeteredNetworkDeferredException || it is DeterministicAudioDefect }) return false
    if (status == 401 || status == 403) return isMediaAccessFailure(error)
    if (error is InvalidDownloadedAudio) return true
    val source = chain.filterIsInstance<SourceFailure>().firstOrNull()
    return when {
        source is SourceConnectionFailure -> true
        source != null -> status != null
        else -> error is IOException
    }
}
