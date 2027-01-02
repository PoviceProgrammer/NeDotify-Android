package ru.nedotify.app.player
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.session.*
import android.content.ComponentName
import android.os.Bundle
import org.junit.Test
@androidx.media3.common.util.UnstableApi
class SkipProbe {
 @Test fun observe(){
    val ins=InstrumentationRegistry.getInstrumentation()
    val ctx=ins.targetContext
    val args=InstrumentationRegistry.getArguments()
    val start=android.os.SystemClock.elapsedRealtime()
    Probe.provider=args.getString("provider")!!
    Probe.mode=args.getString("mode")!!
    Probe.log={s->ins.sendStatus(2,Bundle().apply{putString("audit",""+(android.os.SystemClock.elapsedRealtime()-start)+" "+s)})}
    val ctrl=MediaController.Builder(ctx,SessionToken(ctx,ComponentName(ctx,PlaybackService::class.java))).buildAsync().get(15,java.util.concurrent.TimeUnit.SECONDS)
    Thread.sleep(800)
    ins.runOnMainSync{Probe.service.auditStart(args.getString("wave")=="yes")}
    var max=0L
    var prev=""
    for(i in 0..440){
        var s=""
        ins.runOnMainSync{s=Probe.service.auditState().replace(Probe.prefix,"")}
        val parts=s.split(" ")
        if(parts[0]=="A"){Probe.pos=parts[1].toLong();max=maxOf(max,Probe.pos)}
        val key=parts[0]+parts[2]+parts[3]
        if(key!=prev || i%40==0)Probe.log(s)
        prev=key
        if(parts[0]=="B" && parts[3]=="true")break
        Thread.sleep(50)
    }
    Probe.log("maxA="+max+" last="+prev+" versions="+Probe.version)
    val wave = args.getString("wave") == "yes"
    val denied = Probe.mode == "deny"
    if (denied) {
        check(max in 3_600..4_300) { "Expected a mid-track fault, maxA=$max" }
        check(prev == if (wave) "B3true" else "A1false") { "Unexpected terminal state $prev" }
    } else {
        check(max >= 12_000 && prev == "B3true") { "The first track ended early, maxA=$max last=$prev" }
    }
    check(Probe.version == if (Probe.mode == "ok") 1 else 2) { "Unexpected number of A URLs: "+Probe.version }
    ins.runOnMainSync{ctrl.pause();ctrl.release()}
 }
}
