package com.songguomusic.app.diagnostics

import android.os.Trace
import com.songguomusic.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

/** Benchmark-only observation. Never changes draw/input/resource policy; disabled by default. */
internal object RenderPipelineDiagnostics {
    enum class ProducerRole { OTHER, IMMERSIVE_INNER, IMMERSIVE_OUTER }

    /** Fixed roles, never song text, account identifiers, URLs or dynamic trace labels. */
    enum class Role(val label: String) {
        IMMERSIVE_COMMIT("SONG200:compose.immersive.commit"),
        STAGE_COMMIT("SONG200:compose.stage.commit"),
        EMILY_COMMIT("SONG200:compose.emily.commit"),
        STAGE_UPDATE("SONG200:view.stage.update"),
        EMILY_UPDATE("SONG200:view.emily.update"),
        PRODUCER_OTHER_RECORD("SONG200:producer.other.record"),
        PRODUCER_OTHER_REPLAY("SONG200:producer.other.replay"),
        PRODUCER_INNER_RECORD("SONG200:producer.inner.record"),
        PRODUCER_INNER_REPLAY("SONG200:producer.inner.replay"),
        PRODUCER_OUTER_RECORD("SONG200:producer.outer.record"),
        PRODUCER_OUTER_REPLAY("SONG200:producer.outer.replay"),
        CHROME_NAV_DRAW("SONG200:chrome.navigation.draw"),
        CHROME_NAV_SAMPLE("SONG200:chrome.navigation.source"),
        CHROME_NAV_EFFECTS("SONG200:chrome.navigation.effects"),
        CHROME_PLAYBACK_DRAW("SONG200:chrome.playback.draw"),
        CHROME_PLAYBACK_SAMPLE("SONG200:chrome.playback.source"),
        CHROME_PLAYBACK_EFFECTS("SONG200:chrome.playback.effects"),
        CHROME_LENS_DRAW("SONG200:chrome.lens.draw"),
        CHROME_LENS_SAMPLE("SONG200:chrome.lens.source"),
        CHROME_LENS_EFFECTS("SONG200:chrome.lens.effects"),
        CHROME_POPOVER_DRAW("SONG200:chrome.popover.draw"),
        CHROME_POPOVER_SAMPLE("SONG200:chrome.popover.source"),
        CHROME_POPOVER_EFFECTS("SONG200:chrome.popover.effects"),
        CHROME_BUTTON_DRAW("SONG200:chrome.button.draw"),
        CHROME_BUTTON_SAMPLE("SONG200:chrome.button.source"),
        CHROME_BUTTON_EFFECTS("SONG200:chrome.button.effects"),
    }

    private class InstanceCounts(val role: Role) {
        val attempts = AtomicLong()
        val width = AtomicLong()
        val height = AtomicLong()
    }
    private class Session(val epoch: Long) {
        val counts = AtomicLongArray(Role.entries.size)
        val widths = AtomicLongArray(Role.entries.size)
        val heights = AtomicLongArray(Role.entries.size)
        val instances = ConcurrentHashMap<Long, InstanceCounts>()
        val instanceOverflow = AtomicLong()
    }
    private val epochs = AtomicLong()
    private val instanceIds = AtomicLong()
    @Volatile private var flag = false
    @Volatile private var session = Session(0L)

    val buildAllowed: Boolean get() = BuildConfig.BUILD_TYPE == "benchmark" && BuildConfig.SONG_RENDER_OBSERVATION
    val enabled: Boolean get() = buildAllowed && flag

    fun configure(enabled: Boolean): Boolean {
        flag = buildAllowed && enabled
        return this.enabled
    }

    /** Replace the observation epoch. In-flight sections finish against their old session. */
    fun reset() {
        if (buildAllowed) session = Session(epochs.incrementAndGet())
    }

    /** Lifetime identity of an existing remembered producer, without retaining that producer. */
    fun newProducerInstanceId(): Long = if (buildAllowed) instanceIds.incrementAndGet() else 0L

    @PublishedApi
    internal fun enter(role: Role, instanceId: Long, width: Int, height: Int): Boolean {
        val current = session
        if (!enabled) return false
        current.counts.incrementAndGet(role.ordinal)
        if (width > 0 && height > 0) {
            current.widths.set(role.ordinal, width.toLong())
            current.heights.set(role.ordinal, height.toLong())
        }
        if (instanceId > 0L) {
            // A producer's record/replay are separate roles; no object/resource reference is kept.
            val key = instanceId * Role.entries.size + role.ordinal
            val instance = current.instances[key] ?: if (current.instances.size < 256)
                current.instances.computeIfAbsent(key) { InstanceCounts(role) } else null
            if (instance == null) current.instanceOverflow.incrementAndGet() else {
                instance.attempts.incrementAndGet()
                if (width > 0 && height > 0) {
                    instance.width.set(width.toLong()); instance.height.set(height.toLong())
                }
            }
        }
        Trace.beginSection(role.label)
        return true
    }

    internal inline fun <T> section(role: Role, instanceId: Long = 0L,
        width: Int = 0, height: Int = 0, block: () -> T): T {
        val entered = enter(role, instanceId, width, height)
        try { return block() } finally { if (entered) Trace.endSection() }
    }

    fun mark(role: Role, width: Int = 0, height: Int = 0) {
        if (enter(role, 0L, width, height)) Trace.endSection()
    }

    fun snapshot(): JSONObject {
        val current = session
        return JSONObject().apply {
            put("buildAllowed", buildAllowed); put("enabled", enabled); put("epoch", current.epoch)
            put("semantics", "entered CPU sections/pass callbacks; commits are SideEffect receipts, not composition duration or GPU/present counts")
            put("consumerIdentity", "ChromeMaterialRole families aggregate instances; no unique RT RenderNode join")
            put("producerInstanceOverflowAttempts", current.instanceOverflow.get())
            put("roles", JSONArray().apply {
                Role.entries.forEach { role -> put(JSONObject().apply {
                    put("roleId", role.ordinal); put("label", role.label)
                    put("attempts", current.counts.get(role.ordinal))
                    put("lastWidthPx", current.widths.get(role.ordinal)); put("lastHeightPx", current.heights.get(role.ordinal))
                }) }
            })
            put("producerInstances", JSONArray().apply {
                current.instances.entries.sortedBy { it.key }.forEach { (key, value) -> put(JSONObject().apply {
                    put("instanceId", key / Role.entries.size); put("roleId", value.role.ordinal)
                    put("attempts", value.attempts.get()); put("lastWidthPx", value.width.get()); put("lastHeightPx", value.height.get())
                }) }
            })
        }
    }
}
