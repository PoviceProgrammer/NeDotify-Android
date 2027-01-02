package ru.nedotify.app.player

import android.media.AudioFormat
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.nedotify.app.data.*
import kotlin.math.roundToInt

data class AudioRuntimeStatus(
    val sessionActive:Boolean=false,
    val eqSupported:Boolean=false,
    val bassSupported:Boolean=false,
    val virtualizerSupported:Boolean=false,
    val bandMinDb:Float=-12f,
    val bandMaxDb:Float=12f,
    val crossfadeActive:Boolean=false,
    val notice:String="Начните воспроизведение, чтобы проверить звуковые эффекты устройства",
    val bandCentersHz: List<Int> = emptyList(),
)

/**
 * The main thread of the app.
 *
 * A serialized looper owner. Platform effects and their callbacks must use the
 * same owner; production supplies a dedicated effects thread through its facade.
 * The historical name is retained for the injected JVM test seam.
 */
internal interface MainThread {
    /** Runs [block] on the main thread. */
    fun post(block:()->Unit)
    /** True when the caller already runs on the main thread. */
    fun isCurrent():Boolean
}

/**
 * The production seam: the Android main looper.
 *
 * The [Handler] is created lazily so that merely naming the seam never touches the
 * platform: a JVM unit test may still refer to it to prove that the default really
 * is the Android main looper.
 */
internal object AndroidMainThread:MainThread {
    private val handler by lazy {Handler(Looper.getMainLooper())}
    override fun post(block:()->Unit) {handler.post {block()}}
    override fun isCurrent():Boolean = Looper.myLooper()==Looper.getMainLooper()
}

/** UI observes capabilities; hardware handles belong to the service's effects owner. */
object AudioRuntime {
    private val mutable=MutableStateFlow(AudioRuntimeStatus())
    private val ownerLock=Any()
    private var owner:Any?=null
    internal fun newOwner():Any=synchronized(ownerLock){Any().also {owner=it}}
    val status=mutable.asStateFlow()
    internal fun publish(value:AudioRuntimeStatus,main:MainThread=AndroidMainThread,token:Any?=null) {
        check(main.isCurrent())
        synchronized(ownerLock){if(token==null || token===owner)mutable.value=value}
    }
}

/**
 * The cached control state of a platform effect.
 *
 * `Equalizer.hasControl()` is a binder call into audioflinger. The volume is
 * applied on every crossfade tick (25 times a second) and the notification is
 * rebuilt on every transition, so the state is read once and refreshed from the
 * control-status listener the platform effect already installs — never on every
 * read.
 */
internal class CachedControlState(private val read:()->Boolean) {
    var value=false
        private set
    /** How often the platform was actually asked. */
    var reads=0
        private set
    fun refresh() {reads++;value=runCatching{read()}.getOrDefault(false)}
}

@Suppress("DEPRECATION")
internal interface AudioEffects {
    fun session(slot:Int,id:Int,active:Boolean)
    fun active(slot:Int)
    fun configure(value:AudioSettings)
    fun refreshOutput() {}
    fun crossfade(value:Boolean)
    fun close()
    val eqControlled:Boolean
    fun eqControlled(slot:Int):Boolean
    val crossfadeActive:Boolean
}

@Suppress("DEPRECATION")
internal class AudioEffectsController(
    /** The main thread the effects live on; the default is the Android main looper. */
    private val main:MainThread=AndroidMainThread,
    private val onChanged:()->Unit={},
    private val runtimeOwner:Any=AudioRuntime.newOwner(),
    private val virtualizerModes: () -> Set<Int> = { emptySet() },
):AudioEffects {
    private val chains=mutableMapOf<Int,Chain>()
    private var activeSession=0
    private var settings=AudioSettings()
    private var fading=false
    private var closed=false

    override fun session(slot:Int,id:Int,active:Boolean) {
        checkMain()
        if(closed)return
        val old=chains[slot]
        if(old?.id!=id) {old?.release();chains.remove(slot);if(id!=0)chains[slot]=Chain(id)}
        if(active)activeSession=id
        chains[slot]?.apply(settings);publish()
    }
    override fun active(slot:Int) {checkMain();activeSession=chains[slot]?.id?:0;publish()}
    fun releaseSlot(slot:Int) {checkMain();chains.remove(slot)?.release();publish()}
    override fun configure(value:AudioSettings) {
        checkMain()
        val previous = settings
        settings = value.normalized()
        val eqChanged = previous.eqEnabled != settings.eqEnabled || previous.bandGainsDb != settings.bandGainsDb
        val bassChanged = previous.bassEnabled != settings.bassEnabled || previous.bassStrength != settings.bassStrength
        val virtualizerChanged = previous.virtualizerEnabled != settings.virtualizerEnabled || previous.virtualizerStrength != settings.virtualizerStrength
        if (eqChanged || bassChanged || virtualizerChanged) {
            chains.values.forEach { it.apply(settings, eqChanged, bassChanged, virtualizerChanged) }
            publish()
        }
    }
    override fun refreshOutput() {
        checkMain()
        if (closed) return
        for (entry in chains.entries) {
            val id = entry.value.id
            entry.value.release()
            entry.setValue(Chain(id).apply { apply(settings) })
        }
        publish()
    }
    override fun crossfade(value:Boolean) {checkMain();fading=value;publish()}
    override fun close() {checkMain();closed=true;fading=false;chains.values.forEach(Chain::release);chains.clear();activeSession=0;publish()}
    /**
     * The equaliser control state, read from the platform effect itself. The published
     * [AudioRuntime.status] is a UI snapshot and may be stale.
     *
     * The state is **cached**: `Equalizer.hasControl()` is a binder call into
     * audioflinger and the volume is applied on every crossfade tick (25 times a
     * second). The cache is refreshed by the control-status listener the
     * platform effect already installs.
     */
    override val eqControlled:Boolean get() {
        val chain=chains.values.firstOrNull {it.id==activeSession} ?: return false
        return chain.eqControlled
    }
    override fun eqControlled(slot:Int):Boolean = chains[slot]?.eqControlled==true
    /** The crossfade hint of this controller; the published copy is a side effect. */
    override val crossfadeActive:Boolean get()=fading
    private fun checkMain()=check(main.isCurrent())
    private fun publish() {
        val active=chains.values.firstOrNull {it.id==activeSession}
        val eqControlled=active?.eqControlled==true
        AudioRuntime.publish(AudioRuntimeStatus(activeSession!=0,eqControlled,
            active?.bassControlled==true,active?.virtualizerControlled==true,
            active?.minDb?:-12f,active?.maxDb?:12f,fading,
            when {
                activeSession==0->"Начните воспроизведение, чтобы проверить звуковые эффекты устройства"
                active?.eq==null->"Эквалайзер не поддерживается текущим аудиовыходом"
                !eqControlled->"Звуковым эффектом управляет другое приложение"
                else->"Эффекты применяются к текущему аудиовыходу"
            }, bandCentersHz = active?.bandFrequencies.orEmpty().map(Float::roundToInt)),main,runtimeOwner)
        onChanged()
    }
    /**
     * The platform effect reports a control change on its own thread; the settings may
     * only be applied on the main thread, so the work is posted through the seam.
     */
    internal fun onControlStatus(work:()->Unit) {main.post(work)}
    private inner class Chain(val id:Int) {
        var eq:Equalizer?=runCatching {Equalizer(0,id)}.getOrNull()
        var bass:BassBoost?=runCatching {BassBoost(0,id)}.getOrNull()
        var virtualizer:Virtualizer?=runCatching {Virtualizer(0,id)}.getOrNull()
        val minDb=runCatching {eq?.bandLevelRange?.get(0)?.div(100f)}.getOrNull()?:-12f
        val maxDb=runCatching {eq?.bandLevelRange?.get(1)?.div(100f)}.getOrNull()?:12f
        private var released=false
        /** The number of bands is fixed for the lifetime of the effect. */
        val bandFrequencies = runCatching {
            eq?.let { effect -> List(effect.numberOfBands.toInt()) { band -> effect.getCenterFreq(band.toShort()) / 1000f } }
        }.getOrNull().orEmpty()
        /** The cached control states; see [CachedControlState]. */
        val eqControl=CachedControlState {eq?.hasControl()==true}
        val bassControl=CachedControlState {bass?.hasControl()==true}
        val virtualizerControl=CachedControlState {virtualizer?.hasControl()==true}
        /** The equaliser is controlled when the platform says so and it has bands. */
        val eqControlled:Boolean get()=eq!=null&&eqControl.value&&bandFrequencies.isNotEmpty()
        val bassControlled:Boolean get()=bass!=null&&bassControl.value
        private var virtualizerAvailable = false
        val virtualizerControlled:Boolean get()=virtualizer!=null&&virtualizerControl.value&&virtualizerAvailable
        init {
            listOfNotNull(eq,bass,virtualizer).forEach {effect->
                effect.setControlStatusListener {_,_->onControlStatus {if(!closed&&!released){apply(settings);publish()}}}
            }
        }
        fun apply(value:AudioSettings, updateEq:Boolean=true, updateBass:Boolean=true, updateVirtualizer:Boolean=true) {
            if (updateEq) eq?.let {effect->runCatching {
                eqControl.refresh()
                if(eqControlled) {
                    for((band, frequency) in bandFrequencies.withIndex()) {
                        val gain=equalizerGainAt(frequency,value.bandGainsDb).coerceIn(minDb,maxDb)
                        effect.setBandLevel(band.toShort(),(gain*100).toInt().toShort())
                    }
                    check(effect.setEnabled(value.eqEnabled) == AudioEffect.SUCCESS)
                }
            }.onFailure {runCatching {effect.release()};eq=null}}
            if (updateBass) bass?.let {effect->runCatching {
                bassControl.refresh()
                if(bassControl.value){if(effect.strengthSupported)effect.setStrength((value.bassStrength*1000).toInt().toShort())
                    check(effect.setEnabled(value.bassEnabled) == AudioEffect.SUCCESS)}
            }.onFailure {runCatching {effect.release()};bass=null}}
            if (updateVirtualizer) virtualizer?.let {effect->runCatching {
                virtualizerControl.refresh()
                if(virtualizerControl.value){
                    val modes = virtualizerModes()
                    fun supported(mode: Int) = effect.canVirtualize(AudioFormat.CHANNEL_OUT_STEREO, mode)
                    virtualizerAvailable = if (modes.isNotEmpty()) modes.all(::supported)
                        else supported(Virtualizer.VIRTUALIZATION_MODE_BINAURAL) || supported(Virtualizer.VIRTUALIZATION_MODE_TRANSAURAL)
                    if (virtualizerAvailable && effect.strengthSupported) effect.setStrength((value.virtualizerStrength*1000).toInt().toShort())
                    check(effect.setEnabled(virtualizerAvailable && value.virtualizerEnabled) == AudioEffect.SUCCESS)
                }
            }.onFailure {runCatching {effect.release()};virtualizer=null}}
        }
        fun release() {released=true;listOfNotNull(eq,bass,virtualizer).forEach {runCatching {it.setControlStatusListener(null);it.release()}};eq=null;bass=null;virtualizer=null}
    }
}
