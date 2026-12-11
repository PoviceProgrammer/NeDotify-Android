package ru.nedotify.app.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import ru.nedotify.app.downloads.retryAfterTime

/** Shared across search requests so a quick edit cannot bypass a provider's Retry-After. */
internal class SearchProviderBudget(private val now: () -> Long = System::currentTimeMillis) {
    private val permits = Semaphore(4)
    private val providerPermits = ConcurrentHashMap<String, Semaphore>()
    private val cooldowns = ConcurrentHashMap<String, Long>()

    suspend fun <T> request(provider: String, load: suspend () -> T): T =
        providerPermits.computeIfAbsent(provider) { Semaphore(providerPermitLimit(it)) }.withPermit {
            permits.withPermit {
                if ((cooldowns[provider] ?: 0) > now()) {
                    throw SourceFailure("Источник временно ограничил поиск", 429)
                }
                try {
                    load()
                } catch (error: SourceFailure) {
                    if (error.requestsDelay()) {
                        val time = now()
                        val until = error.retryAfter?.let { retryAfterTime(it, time) } ?: (time + 30_000)
                        cooldowns.merge(provider, until, ::maxOf)
                    }
                    throw error
                }
            }
        }

    private fun providerPermitLimit(provider: String): Int =
        if (provider == "soundcloud") 2 else 1
}
