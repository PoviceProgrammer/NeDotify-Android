package ru.nedotify.app.data

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException

/** Convert only this operation's timeout; the caller's cancellation must retain its meaning. */
internal suspend fun <T> sourceDeadline(millis:Long,message:String,block:suspend ()->T):T =
    try {withTimeout(millis) {block()}}
    catch(error:TimeoutCancellationException) {currentCoroutineContext().ensureActive();throw SourceFailure(message)}

/** Cancellation of an app-owned shared flight is a source change, not cancellation of its waiter. */
internal suspend fun <T> streamResolution(block:suspend ()->T):T = try {block()}
catch(error:CancellationException) {
    currentCoroutineContext().ensureActive()
    throw SourceFailure("Источник изменился. Повторите воспроизведение").also {it.initCause(error)}
}
