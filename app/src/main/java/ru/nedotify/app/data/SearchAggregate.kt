package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/** Independent bounded source requests: one unavailable provider cannot erase another's results. */
suspend fun aggregateSearch(tasks:List<suspend ()->List<Track>>,providerTimeoutMs:Long=15_000,maxResults:Int=300,
    timeoutExemptIndices:Set<Int> = emptySet(),onPartialFailure:(suspend (String)->Unit)? = null):List<Track> =
    aggregateBy(tasks, providerTimeoutMs, maxResults, timeoutExemptIndices, onPartialFailure, Track::id)

internal suspend fun <T, K> aggregateBy(tasks:List<suspend ()->List<T>>,providerTimeoutMs:Long=15_000,maxResults:Int=300,
    timeoutExemptIndices:Set<Int> = emptySet(),onPartialFailure:(suspend (String)->Unit)? = null,key:(T)->K):List<T> {
    require(providerTimeoutMs>0 && maxResults in 1..1_000)
    if(tasks.isEmpty())return emptyList()
    val permits=Semaphore(4)
    val outcomes=supervisorScope {
        tasks.mapIndexed {index,task->async {
            try {Result.success(permits.withPermit {
                if(index in timeoutExemptIndices)task() else withTimeout(providerTimeoutMs) {task()}
            })}
            catch(error:TimeoutCancellationException) {currentCoroutineContext().ensureActive();Result.failure(error)}
            catch(error:CancellationException) {throw error}
            catch(error:Exception) {Result.failure(error)}
        }}.awaitAll()
    }
    val results=outcomes.asSequence().mapNotNull {it.getOrNull()}.flatten().distinctBy(key).take(maxResults).toList()
    // An empty local library must not disguise both unavailable network sources as "no matches".
    if(results.isEmpty() && outcomes.any {it.isFailure})throw SourceFailure("Поиск завершён не во всех источниках. Проверьте подключение или выберите поиск на устройстве.")
    if(results.isNotEmpty() && outcomes.any {it.isFailure})onPartialFailure?.invoke("Показаны доступные результаты. Поиск завершён не во всех источниках; повторите поиск позже.")
    return results
}
