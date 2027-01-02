package ru.nedotify.app.player

import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.ListeningSession
import ru.nedotify.app.data.manualNextEvent

class ListeningHistoryTest {
    @Test fun manualNextAfterACheckpointPublishesTheReasonEvenWithUnchangedElapsedTime() {
        var time = 0L
        val records = mutableListOf<ListeningSession>()
        val history = ListeningHistory({ time }, { 1_000 + time }, records::add)
        history.transition("first", false, wave = true)
        history.playing(true)
        time = 15_000
        history.checkpoint()
        val checkpoint = records.single()
        assertNull(checkpoint.manualNextEvent(1, 180_000))
        history.transition("second", false, userSkippedPrevious = true)
        assertEquals(2, records.size)
        val ended = records.last()
        assertFalse(ended.earlySkip)
        assertNull(ended.manualNextEvent(1, 25_000))
        val event = requireNotNull(ended.manualNextEvent(1, 180_000))
        assertEquals("MANUAL_NEXT", event.kind)
        assertEquals(checkpoint.id, event.sessionId)
        assertEquals("first", event.trackId)
        assertEquals(16_000L, event.occurredAt)
        assertEquals(event, ended.manualNextEvent(1, 180_000))
        assertNull(checkpoint.manualNextEvent(1, 180_000))
    }

    @Test fun automaticTransitionsErrorsSeeksAndStopsNeverConfirmALateSkip() {
        fun checkTransition(target: String?, next: Boolean, completed: Boolean = false, invalid: Boolean = false) {
            var time = 0L
            val records = mutableListOf<ListeningSession>()
            val history = ListeningHistory({ time }, { 1_000 + time }, records::add)
            history.transition("first", false)
            history.playing(true)
            time = 15_000
            if (invalid) history.invalidateEarlySkip()
            history.transition(target, completed, userSkippedPrevious = next)
            assertNull(records.single().manualNextEvent(1, 180_000))
        }
        checkTransition("second", next = false)
        checkTransition("second", next = true, completed = true)
        checkTransition("second", next = true, invalid = true)
        checkTransition("first", next = true)
        checkTransition(null, next = true)
    }

    @Test fun `same recording source replacement keeps one measured session but explicit replay starts another`() {
        var time=0L;val records=mutableListOf<ListeningSession>()
        val history=ListeningHistory({time},{1000},records::add)
        history.transition("a",false);history.playing(true)
        time=100;history.transition("a",false,forceNewSession=false)
        time=200;history.checkpoint()
        assertEquals(1,records.map {it.id}.distinct().size)
        assertEquals(200L,records.last().listenedMs)
        time=300;history.transition("a",false)
        time=400;history.playing(false)
        val sessions=records.groupBy {it.id}.values.map {it.last()}
        assertEquals(2,sessions.size);assertEquals(listOf(300L,100L),sessions.map {it.listenedMs})
        assertEquals(listOf("a","a"),sessions.map {it.trackId})
    }
    @Test fun `automatic advance completes old session and repeat creates a new session`() {
        var time=0L;val records=mutableListOf<ListeningSession>()
        val history=ListeningHistory({time},{1000},records::add)
        history.transition("a",false);history.playing(true);time=1000;history.transition("b",true)
        time=1500;history.transition("b",true);time=1750;history.playing(false)
        val sessions=records.groupBy {it.id}.values.map {it.last()}
        assertEquals(listOf("a","b","b"),sessions.map {it.trackId})
        assertEquals(listOf(1000L,500L,250L),sessions.map {it.listenedMs})
        assertEquals(listOf(true,true,false),sessions.map {it.completed})
    }
    @Test fun `paused and ended sessions do not write unchanged snapshots`() {
        var time=0L;val records=mutableListOf<ListeningSession>()
        val history=ListeningHistory({time},{1000},records::add)
        history.transition("a",false);history.playing(true);time=100;history.playing(false);history.checkpoint(true)
        val writes=records.size
        repeat(100){time+=5000;history.checkpoint()}
        assertEquals(writes,records.size);assertTrue(records.last().completed)
    }
    @Test fun `only audible early manual next publishes a skip and preserves its checkpoint id`() {
        var time=0L
        val records=mutableListOf<ListeningSession>()
        val history=ListeningHistory({time},{1000},records::add)
        history.transition("auto",false)
        history.playing(true)
        time+=4_000
        history.transition("short-next",true)
        time+=500
        history.transition("interrupted",false,userSkippedPrevious=true)
        time+=4_000
        history.invalidateEarlySkip()
        history.transition("user-next",false,userSkippedPrevious=true)
        time+=4_000
        history.checkpoint()
        val id=records.last().id
        history.transition("following",false,selectedByUser=true,userSkippedPrevious=true)
        time+=3_000
        history.checkpoint()
        assertEquals(listOf(id),records.filter {it.earlySkip}.map {it.id})
        assertEquals("user-next",records.single {it.earlySkip}.trackId)
        assertTrue(records.single {it.trackId=="following"}.selectedByUser)
    }
    @Test fun `explicit restart starts one new selection and technical replacement keeps it`() {
        var time=0L
        val records=mutableListOf<ListeningSession>()
        val history=ListeningHistory({time},{1000},records::add)
        history.transition("track",false)
        history.playing(true)
        time=5_000
        assertTrue(history.restartSelectedTrack("track"))
        history.transition("track",false,forceNewSession=false)
        time=10_000
        history.checkpoint()
        assertEquals(2,records.map {it.id}.distinct().size)
        assertFalse(records.first().selectedByUser)
        assertTrue(records.last().selectedByUser)
        assertEquals(5_000L,records.last().listenedMs)
    }

    @Test fun `wave session IDs survive route changes and ordinary sessions have no wave prefix`() {
        val history = ListeningHistory({ 0L }) {}
        assertNull(history.currentSessionId("a"))
        history.transition("a", completedPrevious = false, wave = true)
        val waveId = history.currentSessionId("a")!!
        assertTrue(waveId.startsWith("wave:"))
        assertNull(history.currentSessionId("b"))
        history.transition("a", completedPrevious = false, forceNewSession = false)
        assertEquals(waveId, history.currentSessionId("a"))
        history.transition("b", completedPrevious = false)
        assertNull(history.currentSessionId("a"))
        assertFalse(history.currentSessionId("b")!!.startsWith("wave:"))
    }

    @Test fun `resume restores session progress and only publishes newly measured time`() {
        var time = 10_000L
        val records = mutableListOf<ListeningSession>()
        val saved = ListeningSession("wave:saved", "a", 1000L, 4000L, false, selectedByUser = true)
        val history = ListeningHistory({ time }, { 20_000L }, records::add)
        history.resumeSession(saved)
        history.transition("a", completedPrevious = false, wave = true)
        assertEquals(saved.id, history.currentSessionId("a"))
        time += 60_000
        history.checkpoint()
        history.playing(true)
        assertTrue(records.isEmpty())

        time += 1200
        history.checkpoint()
        assertEquals(listOf(saved.copy(listenedMs = 5200L)), records)

        history.transition("a", completedPrevious = true, wave = true)
        assertNotEquals(saved.id, history.currentSessionId("a"))
        time += 500
        history.playing(false)
        assertEquals(listOf(saved.copy(listenedMs = 5200L, completed = true), ListeningSession(
            history.currentSessionId("a")!!, "a", 20_000L, 500L, false,
        )), records.takeLast(2))
    }

    @Test fun `a different restored selection discards the pending session`() {
        val history = ListeningHistory({ 0L }) {}
        val saved = ListeningSession("wave:saved", "a", 1000L, 4000L, false)
        history.resumeSession(saved)
        history.transition("b", completedPrevious = false, wave = true)
        history.transition("a", completedPrevious = false, wave = true)
        assertNotEquals(saved.id, history.currentSessionId("a"))
    }
}
