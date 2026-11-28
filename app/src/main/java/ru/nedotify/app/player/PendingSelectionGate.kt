package ru.nedotify.app.player

import com.google.common.util.concurrent.ListenableFuture

/** Media3 maintains one asynchronous command queue per controller. Enqueue order across
 * controllers is unrelated to execution order. The executing controller is supplied by
 * MediaSession.controllerForCurrentRequest; media buttons use the same command path.
 * All methods run on the session application looper. */
internal class PendingSelectionGate {
    private class Selection {
        var failed=false
        var permitsPlayback:()->Boolean={true}
    }
    private data class Command(val epoch:Long,var selection:Selection?)
    private data class ControllerQueue(
        val plays:ArrayDeque<Command> = ArrayDeque(),
        val changes:ArrayDeque<Selection> = ArrayDeque(),
        var latest:Selection?=null,
    )
    private var pending:ListenableFuture<*>?=null
    private var epoch=0L
    private val controllers=mutableMapOf<Any?,ControllerQueue>()
    private val resolutions=mutableMapOf<ListenableFuture<*>,Selection>()
    private var freshPlays=0

    /** Called at enqueue time for SET/CHANGE_MEDIA_ITEMS, before its asynchronous resolver runs. */
    fun expectQueueChange(controller:Any?) {
        val queue=controllers.getOrPut(controller){ControllerQueue()}
        val selection=Selection();queue.changes.addLast(selection);queue.latest=selection
    }
    fun queueChangeExecuted(controller:Any?) {controllers[controller]?.changes?.removeFirstOrNull()}
    fun begin(future:ListenableFuture<*>,controller:Any?=null,replacesQueue:Boolean=true,permitsPlayback:()->Boolean={true}) {
        if(replacesQueue){pending?.takeIf {!it.isDone}?.cancel(false);pending=future}
        val queue=controllers.getOrPut(controller){ControllerQueue()}
        val selection=queue.changes.removeFirstOrNull()?:Selection().also {queue.latest=it}
        selection.permitsPlayback=permitsPlayback
        // Commands already behind this set, and commands received while it resolves,
        // refer to the same selection. Neither a newer set nor another controller is poisoned.
        queue.plays.filter {it.selection==null}.forEach {it.selection=selection}
        resolutions[future]=selection
    }
    fun fail(future:ListenableFuture<*>) {
        resolutions[future]?.failed=true
    }
    fun complete(future:ListenableFuture<*>) {resolutions.remove(future);if(pending===future)pending=null}
    fun expectQueuedPlay(controller:Any?=null) {
        val queue=controllers.getOrPut(controller){ControllerQueue()}
        queue.plays.addLast(Command(epoch,queue.latest))
    }
    // Kept for direct, non-session callers. Production media buttons never mint credits.
    fun expectFreshPlay() {freshPlays++}
    fun abandonCommands(controller:Any?=null) {controllers.remove(controller)}
    /** Media3 invokes this once the controller's complete command queue has drained. */
    fun finishCommands(controller:Any?) {controllers.remove(controller)}
    fun interruptPlay():Boolean {val armed=controllers.values.any {it.plays.isNotEmpty()};epoch++;return armed}
    fun evaluatePlay(playWhenReady:Boolean,controller:Any?=null):Boolean {
        if(freshPlays>0){freshPlays--;return false}
        val command=controllers[controller]?.plays?.removeFirstOrNull()?:return false
        return playWhenReady && isStale(command)
    }
    private fun isStale(command:Command):Boolean =
        command.epoch<epoch ||
            command.selection?.let {it.failed || !it.permitsPlayback()}==true

    fun canStartPlayback(controller:Any?):Boolean = controllers[controller]?.plays?.none(::isStale)?:true
    val canStartPlayback:Boolean get()=controllers.keys.all(::canStartPlayback)
}
