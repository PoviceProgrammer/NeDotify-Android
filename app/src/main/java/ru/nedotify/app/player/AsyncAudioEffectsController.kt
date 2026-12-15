package ru.nedotify.app.player

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import ru.nedotify.app.data.AudioSettings
import java.util.concurrent.atomic.AtomicBoolean

internal interface EffectsOwner:MainThread {fun finish()}
internal class AndroidEffectsOwner:EffectsOwner {
    private val thread=HandlerThread("NeDotifyEffects").apply {start()}
    private val handler=Handler(thread.looper)
    override fun post(block:()->Unit) {handler.post {block()}}
    override fun isCurrent():Boolean=Looper.myLooper()==thread.looper
    override fun finish() {thread.quitSafely()}
}

/** Player calls never perform Binder IPC or wait for the effects thread. Hardware handles,
 * control callbacks, updates and release all belong to one serialized owner. Only immutable
 * capability snapshots cross back to the player looper. */
internal class AsyncAudioEffectsController(
    private val main:MainThread=AndroidMainThread,
    private val owner:EffectsOwner=AndroidEffectsOwner(),
    private val create:((MainThread,()->Unit)->AudioEffects)?=null,
    private val virtualizerModes: () -> Set<Int> = { emptySet() },
    private val onChanged:()->Unit={},
):AudioEffects {
    private data class Snapshot(val active:Boolean=false,val first:Boolean=false,val second:Boolean=false,val fading:Boolean=false)
    @Volatile private var snapshot=Snapshot()
    private val closed=AtomicBoolean(false)
    private lateinit var backend:AudioEffects
    private val runtimeOwner=AudioRuntime.newOwner()
    init {owner.post {backend=create?.invoke(owner,::publishSnapshot)?:AudioEffectsController(owner,::publishSnapshot,runtimeOwner,virtualizerModes)}}
    private fun publishSnapshot() {
        check(owner.isCurrent())
        snapshot=Snapshot(backend.eqControlled,backend.eqControlled(0),backend.eqControlled(1),backend.crossfadeActive)
        main.post {if(!closed.get())onChanged()}
    }
    private fun submit(work:AudioEffects.()->Unit) {
        if(closed.get())return
        owner.post {if(!closed.get()){backend.work();publishSnapshot()}}
    }
    override fun session(slot:Int,id:Int,active:Boolean)=submit {session(slot,id,active)}
    override fun active(slot:Int)=submit {active(slot)}
    override fun configure(value:AudioSettings)=submit {configure(value)}
    override fun refreshOutput()=submit {refreshOutput()}
    override fun crossfade(value:Boolean)=submit {crossfade(value)}
    override val eqControlled:Boolean get()=snapshot.active
    override fun eqControlled(slot:Int):Boolean=if(slot==0)snapshot.first else snapshot.second
    override val crossfadeActive:Boolean get()=snapshot.fading
    override fun close() {
        if(!closed.compareAndSet(false,true))return
        snapshot=Snapshot()
        owner.post {try {backend.close()}finally {owner.finish()}}
    }
}
