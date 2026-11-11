package ru.nedotify.app.player

import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.AudioSettings
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AsyncAudioEffectsControllerTest {
    @Test fun `blocking effect IPC cannot block the player caller and all handles share one owner`() {
        val ownerThread=AtomicReference<Thread>()
        val executor=Executors.newSingleThreadExecutor {work->Thread(work,"test-effects-owner").apply {isDaemon=true;ownerThread.set(this)}}
        val owner=object:EffectsOwner {
            override fun post(block:()->Unit) {executor.execute(block)}
            override fun isCurrent()=Thread.currentThread()===ownerThread.get()
            override fun finish() {executor.shutdown()}
        }
        val main=object:MainThread {
            override fun post(block:()->Unit) {} // UI callbacks are immaterial to the owner timing assertion.
            override fun isCurrent()=false
        }
        val entered=CountDownLatch(1);val releaseIpc=CountDownLatch(1);val configured=CountDownLatch(1);val closed=CountDownLatch(1)
        val calls=Collections.synchronizedList(mutableListOf<String>())
        val effects=AsyncAudioEffectsController(main,owner,create={thread,_->
            assertTrue(thread.isCurrent());calls+="create"
            object:AudioEffects {
                override fun session(slot:Int,id:Int,active:Boolean) {
                    assertTrue(thread.isCurrent());calls+="session";entered.countDown()
                    check(releaseIpc.await(3,TimeUnit.SECONDS))
                }
                override fun configure(value:AudioSettings) {assertTrue(thread.isCurrent());calls+="configure";configured.countDown()}
                override fun close() {assertTrue(thread.isCurrent());calls+="close";closed.countDown()}
                override fun active(slot:Int) {}
                override fun crossfade(value:Boolean) {}
                override val eqControlled=false
                override fun eqControlled(slot:Int)=false
                override val crossfadeActive=false
            }
        })
        val caller=Executors.newSingleThreadExecutor {work->Thread(work,"test-player-caller").apply {isDaemon=true}}
        try {
            val returned=CountDownLatch(1)
            caller.execute {effects.session(0,1,true);effects.configure(AudioSettings());returned.countDown()}
            assertTrue(entered.await(1,TimeUnit.SECONDS))
            assertTrue("Player caller waited for a blocked effect Binder operation",returned.await(1,TimeUnit.SECONDS))
            assertEquals(listOf("create","session"),calls.toList())
            releaseIpc.countDown()
            assertTrue(configured.await(2,TimeUnit.SECONDS))
            effects.close()
            assertTrue(closed.await(2,TimeUnit.SECONDS))
            assertEquals(listOf("create","session","configure","close"),calls.toList())
        } finally {releaseIpc.countDown();effects.close();caller.shutdownNow();executor.shutdownNow()}
    }
}
