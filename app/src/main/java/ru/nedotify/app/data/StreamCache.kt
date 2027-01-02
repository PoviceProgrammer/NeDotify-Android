package ru.nedotify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * App-owned single-flight jobs survive cancellation of an individual UI waiter.
 *
 * A waiter that goes away must not leave the flight behind: the job lives on
 * the app's scope, so a cancelled waiter would neither cancel it nor release
 * the slot it occupies, and the next request for the same track would join a
 * flight nobody is waiting for. The flight therefore counts its waiters and
 * is cancelled when the last one leaves.
 */
class StreamCache(private val scope:CoroutineScope,private val capacity:Int=128,
    private val now:()->Long=System::currentTimeMillis,private val expiryMarginMs:Long=5_000,
    private val networkIdentity: () -> Any? = { null },
    private val onNetworkChanged: () -> Unit = {},
    private val loader:suspend (String)->ResolvedStream) {
    private val lock=Mutex()
    private val values=linkedMapOf<String,ResolvedStream>()
    private class Flight(val token:Any,val task:Deferred<ResolvedStream>,var waiters:Int,val speculative:Boolean)
    private val inflight=mutableMapOf<String,Flight>()
    private var networkInitialized = false
    private var network: Any? = null
    init {require(capacity>0);require(expiryMarginMs>=0)}
    private fun isFresh(stream: ResolvedStream): Boolean =
        stream.expiresAt > 0 && stream.expiresAt - now() > expiryMarginMs

    suspend fun hasFresh(id: String): Boolean = fresh(id) != null

    internal suspend fun onExternalNetworkChange() {
        val old = lock.withLock {
            network = networkIdentity()
            networkInitialized = true
            values.clear()
            inflight.values.toList().also { inflight.clear() }
        }
        old.forEach { it.task.cancel() }
    }

    internal suspend fun fresh(id: String): ResolvedStream? = lock.withLock {
        refreshNetworkLocked()
        val current = values[id] ?: return@withLock null
        if (isFresh(current)) current
        else {
            values.remove(id)
            null
        }
    }

    internal suspend fun invalidateIfUrl(id: String, url: String) {
        lock.withLock {
            if (values[id]?.url == url) values.remove(id)
        }
    }
    internal suspend fun invalidateUrlMatching(matches: (String) -> Boolean, url: String) {
        lock.withLock {
            values.entries.removeAll { (key, stream) -> matches(key) && stream.url == url }
        }
    }
    suspend fun invalidate(id:String) {
        val old=lock.withLock {values.remove(id);inflight.remove(id)}
        old?.task?.cancel()
    }
    suspend fun invalidateMatching(matches:(String)->Boolean) {
        val old=lock.withLock {
            values.keys.filter(matches).forEach(values::remove)
            inflight.keys.filter(matches).mapNotNull(inflight::remove)
        }
        old.forEach {it.task.cancel()}
    }
    suspend fun cancelAll() {
        val old=lock.withLock {values.clear();inflight.values.toList().also {inflight.clear()}}
        old.forEach {it.task.cancel()}
    }
    suspend fun get(id:String):ResolvedStream = getFlight(id, loader, speculative = false, retrySpeculation = true)

    /** A search may start the same flight with captured, unpersisted metadata. */
    internal suspend fun get(id:String, load: suspend (String) -> ResolvedStream):ResolvedStream =
        getFlight(id, load, speculative = true, retrySpeculation = false)

    private suspend fun getFlight(id: String, load: suspend (String) -> ResolvedStream,
                                  speculative: Boolean, retrySpeculation: Boolean): ResolvedStream {
        val flight=lock.withLock {
            refreshNetworkLocked()
            values.remove(id)?.takeIf(::isFresh)?.let {values[id]=it;return it}
            val existing=inflight[id]
            if(existing!=null){existing.waiters++;existing}
            else {
                val token=Any()
                val task=scope.async(start=CoroutineStart.LAZY) {
                    try {
                        load(id).also {stream->lock.withLock {
                            refreshNetworkLocked()
                            if(inflight[id]?.token===token && isFresh(stream)) {
                                values[id]=stream
                                while(values.size>capacity)values.remove(values.keys.first())
                            }
                        }}
                    } finally {withContext(NonCancellable){lock.withLock {if(inflight[id]?.token===token)inflight.remove(id)}}}
                }
                val created=Flight(token,task,1,speculative)
                inflight[id]=created
                task.start()
                created
            }
        }
        return try {flight.task.await()}
        catch(cancelled:CancellationException) {
            // The waiter is gone. The flight survives as long as another waiter
            // needs it; the last one releases the slot and the job.
            // The cleanup must not be cancelled by the very cancellation that
            // brought us here: `Mutex.lock` suspends cancellably, so a
            // contended lock would cancel the cleanup before it ran and the
            // flight would keep its waiter forever.
            val orphan=withContext(NonCancellable) {
                lock.withLock {
                    val current=inflight[id]
                    if(current?.token!==flight.token)null
                    else {current.waiters--;if(current.waiters<=0){inflight.remove(id);current}else null}
                }
            }
            orphan?.task?.cancel()
            currentCoroutineContext().ensureActive()
            if (retrySpeculation && flight.speculative) return getFlight(id, load, false, false)
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (retrySpeculation && flight.speculative) return getFlight(id, load, false, false)
            throw failure
        }
    }

    /** Runs with [lock] held. Old-network jobs cannot publish new cached URLs. */
    private fun refreshNetworkLocked() {
        val identity = networkIdentity()
        val changed = networkInitialized && network != identity
        if (changed) {
            values.clear()
            // Let the old jobs finish under cancellation. A new waiter receives
            // its own flight immediately, and old results cannot be published.
            val obsolete = inflight.values.toList()
            inflight.clear()
            obsolete.forEach { it.task.cancel() }
        }
        network = identity
        networkInitialized = true
        if (changed) onNetworkChanged()
    }
}
