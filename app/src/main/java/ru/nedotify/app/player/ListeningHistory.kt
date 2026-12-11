package ru.nedotify.app.player

import ru.nedotify.app.data.ListeningSession
import java.util.UUID

class ListeningHistory(monotonic:()->Long,private val wallTime:()->Long=System::currentTimeMillis,
    private val publish:(ListeningSession)->Unit) {
    private val clock=ListeningClock(monotonic)
    private var trackId:String?=null
    private var sessionId=""
    private var startedAt=0L
    private var completed=false
    private var selectedByUser=false
    private var earlySkip=false
    private var canBeEarlySkip=true
    private var sent:ListeningSession?=null
    fun transition(id:String?,completedPrevious:Boolean,forceNewSession:Boolean=true,
        selectedByUser:Boolean=false,userSkippedPrevious:Boolean=false) {
        // Switching the same recording from a signed URL to a local/offline URI is
        // a source refresh, not another listen. Explicit queue sets and repeats opt in.
        if(!forceNewSession && id==trackId) {checkpoint(completedPrevious);return}
        clock.tick()
        earlySkip=canBeEarlySkip && userSkippedPrevious && id!=null && id!=trackId &&
            !completed && !completedPrevious && clock.elapsedMs in 1_000L until 12_000L
        checkpoint(completedPrevious)
        trackId=id;sessionId=UUID.randomUUID().toString();startedAt=wallTime();completed=false
        this.selectedByUser=selectedByUser;earlySkip=false;canBeEarlySkip=true;sent=null;clock.reset()
    }
    /** Selecting the already playing item from a list may not emit a Media3 item transition. */
    fun restartSelectedTrack(id:String):Boolean {
        if(id!=trackId)return false
        transition(id,completedPrevious=false,selectedByUser=true)
        return true
    }
    fun invalidateEarlySkip() {canBeEarlySkip=false}
    fun playing(value:Boolean) {clock.playing(value);checkpoint()}
    fun checkpoint(finished:Boolean=false) {
        clock.tick();completed=completed||finished
        val id=trackId?:return
        if(clock.elapsedMs<=0)return
        val record=ListeningSession(sessionId,id,startedAt,clock.elapsedMs,completed,selectedByUser,earlySkip)
        if(record!=sent){publish(record);sent=record}
    }
}
