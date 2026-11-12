package ru.nedotify.app.ui

import androidx.media3.session.MediaController
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

/**
 * The lifecycle of the media controller.
 *
 * The controller future is **one-shot**: once the session is gone the
 * controller can never play again. Every disconnect therefore builds a new
 * controller, otherwise every playback entry point would be a silent no-op
 * (P3-108).
 */
internal class ControllerConnector(
    private val build:()->ListenableFuture<MediaController>,
    private val release:(ListenableFuture<MediaController>)->Unit,
    private val onBuilt:(ListenableFuture<MediaController>)->Unit,
) {
    private var closed=false
    var future:ListenableFuture<MediaController>?=null
        private set
    /** How many controllers were built. */
    var builds=0
        private set
    /** How many controllers were released. */
    var releases=0
        private set

    /** Starts a connection when none is running. */
    fun connect() {
        if(closed)return
        future?.let { existing ->
            if(!existing.isDone)return
            try { existing.get();return }
            catch(_:ExecutionException) { /* A new explicit connect may replace this failed attempt. */ }
            catch(_:CancellationException) { /* Likewise for an abandoned one-shot attempt. */ }
            catch(_:InterruptedException) {Thread.currentThread().interrupt();return}
            future=null;release(existing);releases++
        }
        builds++
        val built=build()
        future=built
        onBuilt(built)
    }
    /** The controller is dead: a new one takes its place. */
    fun reconnect() {
        if(closed)return
        disconnect()
        connect()
    }
    fun disconnect() {
        val previous=future;future=null
        previous?.let {release(it);releases++}
    }
    /** The owner is gone: nothing is rebuilt. */
    fun close() {
        closed=true
        val previous=future;future=null
        previous?.let {release(it);releases++}
    }
}
