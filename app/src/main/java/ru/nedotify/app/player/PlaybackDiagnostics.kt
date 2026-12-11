package ru.nedotify.app.player

import android.content.Context
import android.content.pm.ApplicationInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import ru.nedotify.app.data.SourceFailure
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * The playback trace of a debug build.
 *
 * A report "the player looks alive but there is no sound" cannot be read from
 * a screenshot: the trace has to say which deck was active, what the player
 * state was, why a source failed and where the audio was routed. The buffer
 * lives in the service process and the debug build exposes it on its own
 * screen, so the tester can copy it without adb.
 *
 * Nothing here may carry a signed URL, a token or a file path. A field names
 * the track id, the host or the app's own error text — never a full URL.
 */
object PlaybackDiagnostics {
    private const val TAG="NeDotifyDiag"
    private const val MAX_LINES=500
    private val lines=ArrayDeque<String>(MAX_LINES)
    private val lock=Any()
    private val clock=SimpleDateFormat("HH:mm:ss.SSS",Locale.US)
    private var appContext:Context?=null
    /** True only in a debuggable build; a release build pays one boolean read. */
    @Volatile var enabled=false
        private set

    fun install(context:Context) {
        if(appContext!=null)return
        appContext=context.applicationContext
        enabled=(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0
        if(enabled)record("install","pkg" to context.packageName,"device" to device())
    }

    fun record(event:String,vararg fields:Pair<String,Any?>) {
        if(!enabled)return
        val text=synchronized(lock) {
            val line=buildString {
                append(clock.format(Date())).append(' ').append(event)
                for((key,value) in fields)append(' ').append(key).append('=').append(value ?: "-")
            }
            if(lines.size>=MAX_LINES)lines.removeFirst()
            lines.addLast(line)
            line
        }
        Log.i(TAG,text)
    }

    /**
     * The text of a failure that is safe to record: the app's own message for
     * a [SourceFailure], otherwise the exception class chain. A transport
     * exception may carry a signed URL in its message, so the message itself is
     * never copied.
     */
    fun failureText(error:Throwable):String {
        val chain=generateSequence(error){it.cause}.take(8).toList()
        return chain.filterIsInstance<SourceFailure>().firstOrNull()?.message
            ?:chain.joinToString(">"){it.javaClass.simpleName}
    }

    /** The current output devices, so a dead Bluetooth route is visible. */
    fun route():String {
        if(!enabled)return "-"
        val manager=appContext?.getSystemService(AudioManager::class.java)?:return "?"
        return runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(",") {device->
                when(device.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP->"a2dp"
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO->"sco"
                    AudioDeviceInfo.TYPE_USB_HEADSET->"usb"
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,AudioDeviceInfo.TYPE_WIRED_HEADPHONES->"wired"
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER->"speaker"
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE->"earpiece"
                    else->"t${device.type}"
                }
            }.ifBlank {"none"}
        }.getOrDefault("?")
    }

    fun dump():String=synchronized(lock){lines.joinToString("\n")}

    fun clear() {synchronized(lock){lines.clear()}}

    private fun device()="${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / "+
        "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
}
