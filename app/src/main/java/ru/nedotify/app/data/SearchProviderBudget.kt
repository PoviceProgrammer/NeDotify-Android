package ru.nedotify.app.data

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import ru.nedotify.app.downloads.capRetryDeadline
import ru.nedotify.app.downloads.retryAfterTime

/** Shared provider limits survive quick edits and individual search sessions. */
internal class SearchProviderBudget(private val now: () -> Long = System::currentTimeMillis) {
    private val permits = Semaphore(4)
    private val secondaryPermits = Semaphore(2)
    private val providerPermits = ConcurrentHashMap<String, Semaphore>()
    private val backgroundPermits = ConcurrentHashMap<String, Semaphore>()
    private val stateLock = Any()
    private data class State(var failures: Int = 0, var until: Long = 0, var halfOpen: Boolean = false)
    private val states = mutableMapOf<String, State>()

    private fun clampedUntil(state: State, currentTime: Long): Long {
        val capped = capRetryDeadline(state.until, currentTime)
        if (capped < state.until) state.until = capped
        return capped
    }

    fun available(provider: String): Boolean = synchronized(stateLock) {
        val currentTime = now()
        states[provider]?.let { clampedUntil(it, currentTime) <= currentTime && !it.halfOpen } ?: true
    }

    suspend fun <T> request(provider: String, load: suspend () -> T): T =
        execute(provider, null, false, load)

    suspend fun <T> request(provider: String, background: Boolean, load: suspend () -> T): T =
        execute(provider, null, background, load)

    /** The timeout includes waiting for the provider and shared resource slots. */
    suspend fun <T> request(provider: String, timeoutMs: Long, load: suspend () -> T): T =
        execute(provider, timeoutMs, false, load)

    /** The timeout includes waiting for the provider and shared resource slots. */
    suspend fun <T> request(provider: String, timeoutMs: Long, background: Boolean, load: suspend () -> T): T =
        execute(provider, timeoutMs, background, load)

    private suspend fun <T> execute(provider: String, timeout: Long?, background: Boolean, load: suspend () -> T): T {
        var running = false
        var opened = false
        val operation: suspend () -> T = {
            val runWithProvider: suspend () -> T = {
                providerPermits.computeIfAbsent(provider) {
                    Semaphore(if (provider in setOf("soundcloud", "deezer")) 2 else 1)
                }.withPermit {
                    permits.withPermit {
                        synchronized(stateLock) {
                            val state = states.getOrPut(provider) { State() }
                            val currentTime = now()
                            val until = clampedUntil(state, currentTime)
                            if (until > currentTime || state.halfOpen)
                                throw SourceFailure("Источник временно ограничил поиск", 429)
                            if (until != 0L) {
                                state.halfOpen = true
                                opened = true
                            }
                        }
                        running = true
                        try {
                            load().also {
                                synchronized(stateLock) {
                                    val currentTime = now()
                                    if (opened || (states[provider]?.let { clampedUntil(it, currentTime) } ?: 0L) <= currentTime) {
                                        states.remove(provider)
                                    }
                                }
                            }
                        } catch (error: IOException) {
                            val failure = error as? SourceFailure
                            when {
                                failure?.requestsDelay() == true -> synchronized(stateLock) {
                                    val state = states.getOrPut(provider) { State() }
                                    val time = now()
                                    val existing = clampedUntil(state, time)
                                    val next = capRetryDeadline(failure.retryAfter?.let { retryAfterTime(it, time) } ?: time + 30_000, time)
                                    state.until = maxOf(existing, next)
                                }
                                failure?.httpCode == null || failure.httpCode >= 500 -> transientFailure(provider)
                                else -> synchronized(stateLock) { states.remove(provider) }
                            }
                            throw error
                        }
                    }
                }
            }
            if (background) {
                backgroundPermits.computeIfAbsent(provider) { Semaphore(1) }.withPermit {
                    runWithProvider()
                }
            } else {
                runWithProvider()
            }
        }
        try {
            val prioritized: suspend () -> T = {
                if (provider in setOf("youtube", "soundcloud", "deezer", "spotify")) operation()
                else secondaryPermits.withPermit { operation() }
            }
            return if (timeout != null) withTimeout(timeout) { prioritized() } else prioritized()
        } catch (expired: TimeoutCancellationException) {
            // A parent deadline and user cancellation do not count against the source.
            currentCoroutineContext().ensureActive()
            if (running) transientFailure(provider)
            throw expired
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            if (opened) synchronized(stateLock) { states[provider]?.halfOpen = false }
        }
    }

    private fun transientFailure(provider: String) = synchronized(stateLock) {
        val state = states.getOrPut(provider) { State() }
        state.failures++
        if (state.failures >= 3 || state.halfOpen) state.until = now() + 30_000
    }
}
