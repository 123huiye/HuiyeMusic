package com.songguomusic.app.visual.immersive

import android.os.SystemClock
import android.os.Trace
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.ui.glass.GlassParameter
import org.json.JSONObject
import java.util.WeakHashMap

/**
 * Opt-in observation only. It never decides whether input is accepted or a frame is drawn.
 * Production builds cannot enable counters, raw-input retention, or trace sections.
 */
object StagePipelineDiagnostics {
    internal enum class Event(val key: String, val section: String = "SONG.Stage.$key") {
        SUBMIT("submit"), SUBMIT_RELEASED("submitReleased"),
        STRICT_DUPLICATE("strictDuplicate"), NON_FINITE_RAW("nonFiniteRaw"),
        INPUT_REVISION("inputRevision"), WARM_REVISION("warmRevision"), COVER_REVISION("coverRevision"),
        WAKE_CALL("wakeCalls"), DETACH_NOTIFY("detachNotify"),
        WAIT("waitCalls"), WAIT_RETURN("waitReturns"),
        FRAME_WAIT("displayFrameWaits"), FRAME_GRANTED("displayFrameGrants"),
        RENDER("renderCalls"), RENDER_COMPLETED("renderCompleted"),
        SWAP("swapCalls"), SWAP_SUCCESS("swapSuccess"), SWAP_FAILURE("swapFailure"),
        TEXTURE_UPDATED("textureUpdated"),
    }

    internal enum class RevisionReason { SUBMIT, ARTWORK, ACTIVE, WINDOW, RESIZE }

    private val allowed = BuildConfig.BUILD_TYPE == "benchmark" && BuildConfig.SONG_RENDER_OBSERVATION
    private val gate = Any()
    @Volatile private var requested = false
    private var epoch = 1L
    private var resetAtNanos = 0L
    private val counts = LongArray(Event.entries.size)
    private val revisionReasons = LongArray(RevisionReason.entries.size)
    private val submitScenes = LongArray(3)
    private val renderScenes = LongArray(3)
    // Keys do not keep released Views alive; retained values never leave this object.
    private val previousRaw = WeakHashMap<Any, StageFrame>()

    val enabled: Boolean get() = allowed && requested

    /** Does not implicitly reset a capture. Call reset explicitly at the desired boundary. */
    fun configure(enabled: Boolean): Boolean = synchronized(gate) {
        requested = allowed && enabled
        if (!requested) previousRaw.clear()
        requested
    }

    fun reset() {
        if (!allowed) return
        synchronized(gate) {
            epoch++
            resetAtNanos = SystemClock.elapsedRealtimeNanos()
            counts.fill(0L)
            revisionReasons.fill(0L)
            submitScenes.fill(0L)
            renderScenes.fill(0L)
            previousRaw.clear()
        }
    }

    fun snapshot(): JSONObject = synchronized(gate) {
        val counters = JSONObject()
        Event.entries.forEach { counters.put(it.key, if (allowed) counts[it.ordinal] else 0L) }
        val reasons = JSONObject()
        RevisionReason.entries.forEach { reasons.put(it.name.lowercase(), if (allowed) revisionReasons[it.ordinal] else 0L) }
        fun scenes(values: LongArray) = JSONObject()
            .put("background", if (allowed) values[0] else 0L)
            .put("music", if (allowed) values[1] else 0L)
            .put("shelf", if (allowed) values[2] else 0L)
        JSONObject().put("allowed", allowed).put("enabled", enabled)
            .put("epoch", if (allowed) epoch else 0L)
            .put("resetElapsedRealtimeNanos", if (allowed) resetAtNanos else 0L)
            .put("counters", counters).put("inputRevisionReasons", reasons)
            .put("submitScenes", scenes(submitScenes)).put("renderScenes", scenes(renderScenes))
            .put("strictDuplicateScope", "raw StageFrame; finite floats; frozen lists; bitmap identity only")
            .put("audioMergedInputCompared", false)
            .put("textureUpdatedIsPerSwapReceipt", false)
            .put("displayFrameGrantIsPhysicalPresentation", false)
    }

    internal fun beginSubmit(owner: Any, frame: StageFrame, released: Boolean): Long {
        if (!enabled) return 0L
        val token = synchronized(gate) {
            if (!enabled) return 0L
            counts[Event.SUBMIT.ordinal]++
            if (released) counts[Event.SUBMIT_RELEASED.ordinal]++ else {
                submitScenes[scene(frame)]++
                val frozen = frame.copy(lyrics = frame.lyrics.toList(), shelfCards = frame.shelfCards.toList())
                if (finite(frozen)) {
                    if (previousRaw[owner] == frozen) counts[Event.STRICT_DUPLICATE.ordinal]++
                    previousRaw[owner] = frozen
                } else {
                    counts[Event.NON_FINITE_RAW.ordinal]++
                    previousRaw.remove(owner)
                }
            }
            epoch
        }
        Trace.beginSection(Event.SUBMIT.section)
        return token
    }

    internal fun revision(reason: RevisionReason, warm: Boolean = false, cover: Boolean = false) {
        if (!enabled) return
        synchronized(gate) {
            if (!enabled) return
            counts[Event.INPUT_REVISION.ordinal]++
            if (warm) counts[Event.WARM_REVISION.ordinal]++
            if (cover) counts[Event.COVER_REVISION.ordinal]++
            revisionReasons[reason.ordinal]++
        }
        Trace.beginSection("SONG.Stage.inputRevision")
        Trace.endSection()
    }

    internal fun record(event: Event) {
        val token = begin(event)
        end(token)
    }

    internal fun begin(event: Event, frame: StageFrame? = null): Long {
        if (!enabled) return 0L
        val token = synchronized(gate) {
            if (!enabled) return 0L
            counts[event.ordinal]++
            if (event == Event.RENDER && frame != null) renderScenes[scene(frame)]++
            epoch
        }
        Trace.beginSection(event.section)
        return token
    }

    /** Always closes a begun section; an in-flight operation cannot count into a reset epoch. */
    internal fun end(token: Long, completion: Event? = null) {
        if (token == 0L) return
        Trace.endSection()
        if (completion != null && enabled) synchronized(gate) {
            if (enabled && epoch == token) counts[completion.ordinal]++
        }
    }

    private fun scene(frame: StageFrame): Int = when {
        frame.shelfCards.isNotEmpty() -> 2
        frame.renderMusicStage -> 1
        else -> 0
    }

    private fun finite(f: StageFrame): Boolean =
        f.manualMotionDurationScale.isFinite() && f.bass.isFinite() && f.mid.isFinite() &&
            f.treble.isFinite() && f.energy.isFinite() && f.onset.isFinite() &&
            f.beatStrength.isFinite() && f.beatAgeSeconds.isFinite() && f.beatSnap.isFinite() &&
            f.nextBeatSeconds.isFinite() && f.nextBeatStrength.isFinite() &&
            f.shelfPosition.isFinite() && (f.shelfReveal?.isFinite() != false) &&
            (f.detailReveal?.isFinite() != false) && f.orbitX.isFinite() && f.orbitY.isFinite() &&
            f.bottomInsetFraction.isFinite() && f.shelfCenterFraction.isFinite() &&
            f.shelfHeightFraction.isFinite() && f.shelfWidthFraction.isFinite() &&
            f.shelfTopInsetFraction.isFinite() && f.stageScale.isFinite() &&
            f.stageTopFraction.isFinite() && f.stageHorizontalInsetFraction.isFinite() &&
            f.displayDensity.isFinite() && f.lyrics.all { it.progress.isFinite() && it.phraseLight.isFinite() } &&
            listOf(f.kick, f.snare, f.hat).all { it.strength.isFinite() && it.confidence.isFinite() } &&
            (f.playbackGlassParameters?.let { p -> GlassParameter.entries.all { it.get(p).isFinite() } } != false)
}
