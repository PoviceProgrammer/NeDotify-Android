package ru.nedotify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamCacheTest {
    @Test fun invalidatedSharedFlightIsSourceFailureForAStillActiveRepositoryWaiter()=runTest {
        val cache=StreamCache(backgroundScope) {awaitCancellation()}
        val waiter=async {try {streamResolution {cache.get("a")};null} catch(error:SourceFailure){error}}
        runCurrent();cache.invalidate("a")
        assertTrue(waiter.await()!!.message.orEmpty().contains("Источник изменился"))
        val caller=async {streamResolution {cache.get("b")}}
        runCurrent();caller.cancel();runCurrent();assertTrue(caller.isCancelled)
    }
    @Test fun cachedSignatureWithinSafetyMarginIsResolvedAgain()=runTest {
        var now=0L;var calls=0
        val cache=StreamCache(backgroundScope,now={now}) {ResolvedStream("stream-${++calls}",expiresAt=45_000+now)}
        assertEquals("stream-1",cache.get("track").url)
        now=39_999;assertEquals("stream-1",cache.get("track").url)
        now=40_000;assertEquals("stream-2",cache.get("track").url)
    }
    @Test fun providerLogoutInvalidatesEveryAccountAndQualityWithoutDiscardingOtherProviders()=runTest {
        var calls=0
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {key->calls++;ResolvedStream("$key/$calls",expiresAt=100)}
        val public=cache.get("soundcloud:1|high")
        val old=cache.get("yandex:1|high|yandex:42:1")
        cache.get("yandex:1|standard|yandex:42:1")
        cache.get("yandex:1|high|yandex:43:3")
        cache.invalidateMatching {it.startsWith("yandex:")}
        assertEquals(public,cache.get("soundcloud:1|high"))
        assertNotEquals(old,cache.get("yandex:1|high|yandex:42:1"))
        assertEquals(5,calls)
    }
    @Test fun revokedProviderFlightCannotRepopulateCacheAfterReturningLate()=runTest {
        val ready=CompletableDeferred<Unit>();var calls=0
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {
            val call=++calls
            if(call==1)withContext(NonCancellable) {ready.await()}
            ResolvedStream("stream-$call",expiresAt=100)
        }
        val old=async {cache.get("yandex:1|high|old")};runCurrent()
        cache.invalidateMatching {it.startsWith("yandex:")}
        assertEquals("stream-2",cache.get("yandex:1|high|new").url)
        ready.complete(Unit);runCurrent();assertTrue(old.isCancelled)
        assertEquals("stream-2",cache.get("yandex:1|high|new").url)
        assertEquals("stream-3",cache.get("yandex:1|high|old").url)
    }
    @Test fun `late completion of invalidated flight cannot remove or overwrite replacement`()=runTest {
        val oldReady=CompletableDeferred<Unit>();val newReady=CompletableDeferred<Unit>();var calls=0
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {
            val call=++calls
            if(call==1)withContext(NonCancellable){oldReady.await()} else newReady.await()
            ResolvedStream("stream-$call",expiresAt=100)
        }
        val old=async {cache.get("a")};runCurrent();cache.invalidate("a")
        val fresh=async {cache.get("a")};runCurrent();assertEquals(2,calls)
        oldReady.complete(Unit);runCurrent()
        val waiter=async {cache.get("a")};runCurrent();assertEquals(2,calls)
        newReady.complete(Unit);assertEquals("stream-2",fresh.await().url);assertEquals("stream-2",waiter.await().url)
        assertTrue(old.isCancelled);assertEquals("stream-2",cache.get("a").url)
    }
    @Test fun `offline cancellation permits an immediate new request`()=runTest {
        val ready=CompletableDeferred<Unit>();var calls=0
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {if(++calls==1)ready.await();ResolvedStream("fresh",expiresAt=100)}
        val a=async {cache.get("a")};runCurrent();cache.cancelAll()
        assertEquals("fresh",cache.get("a").url);assertEquals(2,calls);assertTrue(a.isCancelled)
    }
    @Test fun `concurrent requests share resolution and a cancelled waiter cannot cancel others`()=runTest {
        val ready=CompletableDeferred<Unit>()
        var calls=0
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {calls++;ready.await();ResolvedStream("https://cdn/audio",expiresAt=100)}
        val a=async {cache.get("a")};val b=async {cache.get("a")}
        runCurrent();assertEquals(1,calls)
        a.cancel();ready.complete(Unit)
        assertEquals("https://cdn/audio",b.await().url)
        assertEquals("https://cdn/audio",cache.get("a").url);assertEquals(1,calls)
    }
    @Test fun `expired and invalidated entries are resolved again`()=runTest {
        var now=0L;var calls=0
        val cache=StreamCache(backgroundScope,now={now},expiryMarginMs=0){calls++;ResolvedStream("https://cdn/$calls",expiresAt=now+100)}
        assertEquals("https://cdn/1",cache.get("a").url)
        now=100;assertEquals("https://cdn/2",cache.get("a").url)
        cache.invalidate("a");assertEquals("https://cdn/3",cache.get("a").url)
    }
    @Test fun `failure is not retained as a permanent inflight entry`()=runTest {
        var calls=0
        val supervisor=CoroutineScope(SupervisorJob()+StandardTestDispatcher(testScheduler))
        val cache=StreamCache(supervisor,now={0},expiryMarginMs=0) {if(++calls==1)throw SourceFailure("temporary");ResolvedStream("ok",expiresAt=100)}
        try {cache.get("a");fail("Expected error")}catch(_:SourceFailure){}
        assertEquals("ok",cache.get("a").url);assertEquals(2,calls);supervisor.cancel()
    }
    @Test fun `the last waiter that leaves releases the flight and its slot`()=runTest {
        var calls=0
        var jobCancelled=false
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {
            calls++
            if(calls==1) {try {awaitCancellation()} catch(cancelled:CancellationException){jobCancelled=true;throw cancelled}}
            ResolvedStream("fresh",expiresAt=100)
        }
        val waiter=async {cache.get("a")}
        runCurrent();assertEquals(1,calls)
        // The waiter is gone: the flight must not keep the slot occupied and
        // the job must not stay behind.
        waiter.cancelAndJoin();runCurrent()
        assertTrue(jobCancelled)
        assertEquals("fresh",cache.get("a").url);assertEquals(2,calls)
    }
    @Test fun `a flight that still has a waiter survives the loss of another one`()=runTest {
        val ready=CompletableDeferred<Unit>();var calls=0
        val cache=StreamCache(backgroundScope,now={0},expiryMarginMs=0) {calls++;ready.await();ResolvedStream("shared",expiresAt=100)}
        val first=async {cache.get("a")};val second=async {cache.get("a")}
        runCurrent();assertEquals(1,calls)
        first.cancelAndJoin()
        ready.complete(Unit)
        assertEquals("shared",second.await().url);assertEquals(1,calls)
    }

    @Test fun `fresh returns non-expired entry, evicts expired entry, and ignores zero-expiry streams`() = runTest {
        var now = 0L
        var calls = 0
        val cache = StreamCache(backgroundScope, now = { now }, expiryMarginMs = 5_000) { id ->
            calls++
            if (id == "ephemeral") ResolvedStream("https://cdn/ephemeral", expiresAt = 0L)
            else ResolvedStream("https://cdn/$calls", expiresAt = now + 20_000L)
        }
        assertEquals("https://cdn/1", cache.get("yt").url)
        assertEquals("https://cdn/1", cache.fresh("yt")?.url)
        assertTrue(cache.hasFresh("yt"))

        now = 15_000L
        assertNull(cache.fresh("yt"))
        assertFalse(cache.hasFresh("yt"))

        assertEquals("https://cdn/ephemeral", cache.get("ephemeral").url)
        assertNull(cache.fresh("ephemeral"))
    }

    @Test fun `invalidateIfUrl only removes matching stale url and keeps newer replacement`() = runTest {
        var calls = 0
        val cache = StreamCache(backgroundScope, now = { 0L }, expiryMarginMs = 0L) {
            ResolvedStream("https://cdn/${++calls}", expiresAt = 1_000L)
        }
        val first = cache.get("yt")
        cache.invalidateIfUrl("yt", "https://cdn/other")
        assertEquals(first, cache.fresh("yt"))

        cache.invalidateIfUrl("yt", first.url)
        assertNull(cache.fresh("yt"))

        val second = cache.get("yt")
        cache.invalidateIfUrl("yt", first.url)
        assertEquals(second, cache.fresh("yt"))
    }

    @Test fun searchWarmupAndPlaybackShareOneResolutionWithoutPersistedMetadata() = runTest {
        val ready = CompletableDeferred<Unit>()
        var foregroundLoads = 0
        var backgroundLoads = 0
        val cache = StreamCache(backgroundScope, now = { 0L }, expiryMarginMs = 0L) {
            foregroundLoads++
            error("The foreground must join the search's existing flight")
        }
        val warmup = async {
            cache.get("youtube:42|high") {
                backgroundLoads++
                ready.await()
                ResolvedStream("https://cdn/search", expiresAt = 30_000L)
            }
        }
        runCurrent()
        val selected = async { cache.get("youtube:42|high") }
        runCurrent()
        warmup.cancelAndJoin()
        ready.complete(Unit)
        assertEquals("https://cdn/search", selected.await().url)
        assertEquals("https://cdn/search", cache.get("youtube:42|high").url)
        assertEquals(1, backgroundLoads)
        assertEquals(0, foregroundLoads)
    }

    @Test fun switchingNetworkInvalidatesSignedUrlsAndOldInflightResolutions() = runTest {
        var network = 1L
        var calls = 0
        val ready = CompletableDeferred<Unit>()
        val cache = StreamCache(backgroundScope, now = { 0L }, expiryMarginMs = 0L, networkIdentity = { network }) { key ->
            val call = ++calls
            if (key == "inflight" && network == 1L) ready.await()
            ResolvedStream("stream-$call", expiresAt = 30_000L)
        }
        assertEquals("stream-1", cache.get("cached").url)
        val old = async { cache.get("inflight") }
        runCurrent()
        network = 2L
        assertNull(cache.fresh("cached"))
        assertEquals("stream-3", cache.get("inflight").url)
        ready.complete(Unit)
        runCurrent()
        assertTrue(old.isCancelled)
        assertEquals("stream-3", cache.get("inflight").url)
    }

    @Test fun explicitPlaybackRetriesAfterSpeculativeFlightFails() = runTest {
        val finish = CompletableDeferred<Unit>()
        var actualCalls = 0
        val supervisor = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val cache = StreamCache(supervisor, now = { 0L }, expiryMarginMs = 0L) {
            actualCalls++
            ResolvedStream("actual", expiresAt = 100L)
        }
        try {
            val warm = async { runCatching { cache.get("recording") { finish.await(); throw SourceFailure("temporary") } } }
            runCurrent()
            val play = async { cache.get("recording") }
            runCurrent()
            finish.complete(Unit)
            assertTrue(warm.await().isFailure)
            assertEquals("actual", play.await().url)
            assertEquals(1, actualCalls)
        } finally { supervisor.cancel() }
    }

    @Test fun exactStreamKeyDifferentiatesQualityScopeAndExternalNetworkSyncAvoidsDuplicateCallback() = runTest {
        var network = "wifi|wlan0"
        var callbacks = 0
        val cache = StreamCache(
            backgroundScope,
            now = { 0L },
            expiryMarginMs = 0L,
            networkIdentity = { network },
            onNetworkChanged = { callbacks++ },
        ) { key -> ResolvedStream("https://cdn/$key", expiresAt = 60_000L) }

        cache.get("yandex:1|high|yandex:guest:0|audio/mpeg")
        assertTrue(cache.hasFresh("yandex:1|high|yandex:guest:0|audio/mpeg"))
        assertFalse(cache.hasFresh("yandex:1|high|yandex:user42:1|audio/mpeg"))
        assertFalse(cache.hasFresh("yandex:1|standard|yandex:guest:0|audio/mpeg"))
        assertFalse(cache.hasFresh("yandex:1|high|yandex:guest:0|audio/mp4"))

        network = "wifi,vpn|tun0"
        cache.onExternalNetworkChange()
        assertFalse(cache.hasFresh("yandex:1|high|yandex:guest:0|audio/mpeg"))
        assertEquals(0, callbacks)
    }

}
