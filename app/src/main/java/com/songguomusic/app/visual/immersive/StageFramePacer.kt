package com.songguomusic.app.visual.immersive

import android.annotation.TargetApi
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer

/**
 * One display-frame request at a time. UI callbacks only copy a timestamp and wake GL;
 * a slow renderer never builds a queue of historical frames. All callback ownership is main-only.
 */
internal class StageFramePacer {
    private val gate = Object()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    @Volatile private var requested = false
    private var deliveredTimeNanos = 0L
    private var posted = false // main-thread only
    private var callbacks: DisplayCallbacks? = null // main-thread only
    private val reconcile = Runnable {
        if (closed || !requested) {
            if (posted) callbacks?.remove()
            posted = false
            if (closed) callbacks = null
        } else if (!posted) {
            if (callbacks == null) {
                val choreographer = Choreographer.getInstance()
                callbacks = if (Build.VERSION.SDK_INT >= 33) VsyncCallbacks(choreographer, ::onFrame)
                else LegacyCallbacks(choreographer, ::onFrame)
            }
            posted = true
            callbacks?.post()
        }
    }

    /** GL thread only. Wakes from new input must still wait for an actual display frame. */
    fun awaitFrame(shouldContinue: () -> Boolean): Long? {
        synchronized(gate) {
            if (closed || !shouldContinue()) return null
            deliveredTimeNanos = 0L
            requested = true
            main.post(reconcile)
            while (!closed && shouldContinue() && deliveredTimeNanos == 0L) {
                gate.wait()
            }
            if (closed || !shouldContinue()) {
                requested = false
                deliveredTimeNanos = 0L
                main.post(reconcile)
                return null
            }
            return deliveredTimeNanos.also { deliveredTimeNanos = 0L }
        }
    }

    fun wakeUp() = synchronized(gate) { gate.notifyAll() }

    fun cancel() {
        synchronized(gate) {
            requested = false
            deliveredTimeNanos = 0L
            gate.notifyAll()
        }
        main.post(reconcile)
    }

    fun close() {
        closed = true
        cancel()
    }

    private fun onFrame(timeNanos: Long) {
        posted = false
        if (closed || !requested) return
        synchronized(gate) {
            if (!closed && requested) {
                requested = false
                deliveredTimeNanos = timeNanos
                gate.notifyAll()
            }
        }
    }

    private interface DisplayCallbacks {
        fun post()
        fun remove()
    }

    private class LegacyCallbacks(
        private val choreographer: Choreographer,
        private val onFrame: (Long) -> Unit,
    ) : DisplayCallbacks, Choreographer.FrameCallback {
        override fun post() = choreographer.postFrameCallback(this)
        override fun remove() = choreographer.removeFrameCallback(this)
        override fun doFrame(frameTimeNanos: Long) = onFrame(frameTimeNanos)
    }

    @TargetApi(33)
    private class VsyncCallbacks(
        private val choreographer: Choreographer,
        private val onFrame: (Long) -> Unit,
    ) : DisplayCallbacks, Choreographer.VsyncCallback {
        override fun post() = choreographer.postVsyncCallback(this)
        override fun remove() = choreographer.removeVsyncCallback(this)
        override fun onVsync(data: Choreographer.FrameData) {
            // FrameData belongs to this callback. Never retain it or send it to another thread.
            onFrame(data.frameTimeNanos)
        }
    }
}
