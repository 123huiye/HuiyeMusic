/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */
package com.songguomusic.app.ui.components.chrome

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.time.Duration
import java.util.concurrent.Executors
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicLong
import java.lang.ref.WeakReference

/** One scene driver; the screen supplies real motion frames and finite settle. */
internal val LocalChromeSceneClock = staticCompositionLocalOf<ChromeSceneClock?> { null }
/** Real scroll/pager changes, independent of analysis completion or paint-only redraws. */
internal val LocalChromeSceneRevision = staticCompositionLocalOf<androidx.compose.runtime.State<Long>?> { null }

/** Read-only Activity.dump evidence, without logging configuration or pixels. */
internal object ChromeRuntimeDiagnostics {
    private val clocks = mutableListOf<WeakReference<ChromeSceneClock>>()
    private val fixedSources = mutableListOf<WeakReference<Any>>()
    @Synchronized fun attachFixedForeground(source: Any) {
        fixedSources.removeAll { it.get() == null }
        if (fixedSources.none { it.get() === source }) fixedSources += WeakReference(source)
    }
    @Synchronized fun detachFixedForeground(source: Any) {
        fixedSources.removeAll { it.get() == null || it.get() === source }
    }
    @Synchronized fun attach(clock: ChromeSceneClock) {
        clocks.removeAll { it.get() == null }
        if (clocks.none { it.get() === clock }) clocks += WeakReference(clock)
    }
    @Synchronized fun detach(clock: ChromeSceneClock) { clocks.removeAll { it.get() == null || it.get() === clock } }
    @Synchronized fun describe(): String {
        clocks.removeAll { it.get() == null }
        fixedSources.removeAll { it.get() == null }
        val mode = "fixedForegroundSources=${fixedSources.size} liveBackdropOptics=true "
        val alive = clocks.mapNotNull { it.get() }
        if (alive.isEmpty()) return mode + "temporalAnalysis=false scene:none"
        return mode + alive.mapIndexed { index, clock ->
            "scene[$index] ${clock.gpuDiagnostics} snapshotGeneration=${clock.snapshot?.generation ?: 0L} revision=${clock.revision} settling=${clock.needsSettleFrames}"
        }.joinToString(" | ")
    }
}

internal class ChromeSceneClock : AutoCloseable {
    internal val contentChanges = Channel<Unit>(Channel.CONFLATED)
    var revision by mutableLongStateOf(0L)
        private set
    private var remaining by mutableIntStateOf(0)
    private var deadlineNanos = 0L
    internal var frameTimeNanos = 0L
        private set
    internal var snapshot by mutableStateOf<ChromeStateSnapshot?>(null, referentialEqualityPolicy())
    internal var atlas: ChromeHistoryAtlas? = null
    internal var closed = false
    internal var temporalUnavailable = false

    init {
        ChromeRuntimeDiagnostics.attach(this)
    }

    val needsSettleFrames: Boolean
        get() = !closed && ChromeHistoryPolicy.needsContinuation(System.nanoTime(), deadlineNanos, remaining)

    fun advanceFrame(frameTimeNanos: Long, active: Boolean) {
        if (closed) return
        this.frameTimeNanos = frameTimeNanos
        if (active) deadlineNanos = ChromeHistoryPolicy.settleDeadline(frameTimeNanos)
        remaining = if (active || ChromeHistoryPolicy.needsContinuation(frameTimeNanos, deadlineNanos, remaining))
            ChromeHistoryPolicy.advanceSettle(remaining, active) else 0
        revision++
    }

    fun notifyContentChanged() {
        if (closed) return
        val now = System.nanoTime()
        frameTimeNanos = now
        deadlineNanos = ChromeHistoryPolicy.settleDeadline(now)
        remaining = ChromeHistoryPolicy.SettleFrames
        revision++
        contentChanges.trySend(Unit)
    }

    /** Counters describe submissions/resources, never CPU-read luminance. */
    val gpuDiagnostics: String get() = if (Build.VERSION.SDK_INT >= 34)
        atlas?.diagnostics ?: "history:not-created" else "history:API33-spatial"

    override fun close() {
        if (closed) return
        closed = true
        ChromeRuntimeDiagnostics.detach(this)
        contentChanges.close()
        remaining = 0
        if (Build.VERSION.SDK_INT >= 34) atlas?.close()
        atlas = null
        snapshot = null
    }
}

internal class ChromeStateSnapshot(
    val bitmap: Bitmap,
    val shader: BitmapShader,
    val generation: Long,
    val rowGenerations: IntArray,
)

internal class ChromeAnalysisInput(
    val layer: GraphicsLayer,
    val pixels: ChromeAnalysisPixels,
    val dark: Boolean,
    val high: Boolean,
    val rowGeneration: Int,
)

/**
 * Acyclic graph: Compose scene layers -> private scene HB -> immutable state HB.
 * The previous state is a completed hardware Bitmap, never another RenderNode.
 * Only one batch is in flight. Published state buffers are NEVER overwritten or
 * recycled: native display lists/BitmapShaders may outlive their Java owner.
 */
@RequiresApi(34)
internal class ChromeHistoryAtlas(private val clock: ChromeSceneClock) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { job -> Thread(job, "GlassGpuFence").apply { isDaemon = true } }
    private val owners = arrayOfNulls<ChromeAppearance>(ChromeHistoryPolicy.MaxRows)
    private val inputs = arrayOfNulls<ChromeAnalysisInput>(ChromeHistoryPolicy.MaxRows)
    private val rowVersions = IntArray(ChromeHistoryPolicy.MaxRows)
    private val queuedRevisions = LongArray(ChromeHistoryPolicy.MaxRows) { Long.MIN_VALUE }
    private val canvasScope = CanvasDrawScope()
    private val sceneNode = RenderNode("GlassAnalysisAtlas")
    private var sceneBuffer: HardwareBuffer? = null
    private var sceneRenderer: HardwareBufferRenderer? = null
    private var sceneRowCapacity = 0
    private var posted = false
    private var inFlight = false
    @Volatile private var closed = false
    private var failed = false
    @Volatile private var lifetime = 1L
    private var previousSubmit = 0L
    private var submitted = 0L
    private var completed = 0L
    private var failedBatches = 0L
    private var generation = 0L
    private var lastError = ""
    private var cachedStateShader: RuntimeShader? = null
    private var cachedStatePaint: Paint? = null
    private var cachedStateNode: RenderNode? = null
    private val stateAllocations = AtomicLong(0L)

    val diagnostics: String get() = "history:submitted=$submitted completed=$completed failed=$failedBatches inFlight=$inFlight rows=${owners.count { it != null }} immutableStateAllocations=${stateAllocations.get()} error=$lastError"

    fun shouldRecordInput(nowNanos: Long): Boolean = closed || failed ||
        ChromeHistoryPolicy.canSubmit(nowNanos, previousSubmit, inFlight)

    fun register(owner: ChromeAppearance): Pair<Int, Int>? {
        if (closed || failed) return null
        val row = owners.indexOfFirst { it == null }
        if (row < 0) return null
        owners[row] = owner
        rowVersions[row]++
        queuedRevisions[row] = Long.MIN_VALUE
        clock.notifyContentChanged()
        return row to rowVersions[row]
    }

    fun unregister(row: Int, owner: ChromeAppearance) {
        if (row !in owners.indices || owners[row] !== owner) return
        owners[row] = null
        inputs[row] = null
        queuedRevisions[row] = Long.MIN_VALUE
    }

    fun enqueue(row: Int, owner: ChromeAppearance, input: ChromeAnalysisInput, revision: Long) {
        if (closed || failed || row !in owners.indices || owners[row] !== owner) return
        inputs[row] = input
        if (queuedRevisions[row] == revision) return
        queuedRevisions[row] = revision
        if (!posted) {
            posted = true
            // Run after the UI traversal has recorded all visible sources.
            main.post {
                posted = false
                submitIfAllowed()
            }
        }
    }

    private fun submitIfAllowed() {
        val now = clock.frameTimeNanos.takeIf { it > 0L } ?: System.nanoTime()
        if (closed || failed || !ChromeHistoryPolicy.canSubmit(now, previousSubmit, inFlight)) return
        val batch = inputs.copyOf()
        if (batch.none { it != null }) return
        val versions = IntArray(batch.size) { batch[it]?.rowGeneration ?: -1 }
        val previous = clock.snapshot
        val timing = ChromeHistoryPolicy.frameTiming(now, previousSubmit)
        val token = lifetime
        try {
            val neededRows = (batch.indexOfLast { it != null } + 1).coerceAtLeast(1)
            val capacity = when { neededRows <= 4 -> 4; neededRows <= 8 -> 8; neededRows <= 16 -> 16; else -> 32 }
            ensureSceneTarget(capacity)
            val renderer = sceneRenderer ?: return
            recordScene(batch)
            inFlight = true
            previousSubmit = now
            submitted++
            renderer.obtainRenderRequest().setColorSpace(Srgb).draw(worker) { result ->
                val ready = awaitResult(result)
                if (!ready || closed || token != lifetime) {
                    finishFailure(token, if (ready) "disposed" else "scene-fence")
                } else {
                    renderState(batch, versions, previous, timing, token)
                }
            }
        } catch (failure: Throwable) {
            finishFailure(token, failure.javaClass.simpleName + ":" + (failure.message ?: ""))
        }
    }

    private fun ensureSceneTarget(capacity: Int) {
        if (sceneRenderer != null && sceneRowCapacity == capacity) return
        if (sceneRenderer != null) releaseSceneTarget()
        check(HardwareBuffer.isSupported(4, ChromeHistoryPolicy.MaxRows, HardwareBuffer.RGBA_FP16, 1, BufferUsage)) {
            "RGBA_FP16 render/sample unsupported"
        }
        sceneRowCapacity = capacity
        sceneBuffer = HardwareBuffer.create(CellPixels, CellPixels * capacity, HardwareBuffer.RGBA_8888, 1, BufferUsage)
        sceneRenderer = HardwareBufferRenderer(checkNotNull(sceneBuffer)).apply { setContentRoot(sceneNode) }
    }

    private fun recordScene(batch: Array<ChromeAnalysisInput?>) {
        val height = CellPixels * sceneRowCapacity
        sceneNode.setPosition(0, 0, CellPixels, height)
        val native = sceneNode.beginRecording(CellPixels, height)
        try {
            native.drawColor(android.graphics.Color.TRANSPARENT, BlendMode.CLEAR)
            canvasScope.draw(Density(1f), LayoutDirection.Ltr, Canvas(native), Size(CellPixels.toFloat(), height.toFloat())) {
                batch.forEachIndexed { row, input ->
                    if (input != null && !input.layer.isReleased) {
                        translate(0f, (row * CellPixels).toFloat()) { drawLayer(input.layer) }
                    }
                }
            }
        } finally {
            sceneNode.endRecording()
        }
    }

    private fun renderState(
        batch: Array<ChromeAnalysisInput?>,
        versions: IntArray,
        previous: ChromeStateSnapshot?,
        timing: ChromeHistoryTiming,
        token: Long,
    ) {
        var inputBitmap: Bitmap? = null
        var target: HardwareBuffer? = null
        var renderer: HardwareBufferRenderer? = null
        var node: RenderNode? = null
        try {
            inputBitmap = checkNotNull(Bitmap.wrapHardwareBuffer(checkNotNull(sceneBuffer), Srgb))
            val inputShader = BitmapShader(inputBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setFilterMode(BitmapShader.FILTER_MODE_NEAREST)
            }
            // A single in-flight worker owns these mutable builders. Input
            // bindings/uniforms change; shader compilation and node creation
            // do not repeat for every batch. Output buffers remain immutable.
            val shader = cachedStateShader ?: RuntimeShader(ChromeHistoryShader).also { cachedStateShader = it }
            shader.setInputBuffer("content", inputShader)
            if (previous != null) shader.setInputBuffer("previousState", previous.shader)
            else shader.setInputShader("previousState", EmptyStateShader)
            val sizes = FloatArray(ChromeHistoryPolicy.MaxRows * 2)
            val active = FloatArray(ChromeHistoryPolicy.MaxRows)
            val high = FloatArray(ChromeHistoryPolicy.MaxRows)
            val dark = FloatArray(ChromeHistoryPolicy.MaxRows)
            val hasHistory = FloatArray(ChromeHistoryPolicy.MaxRows)
            val rowTags = FloatArray(ChromeHistoryPolicy.MaxRows)
            batch.forEachIndexed { row, input ->
                if (input != null) {
                    active[row] = 1f
                    sizes[row * 2] = input.pixels.width.toFloat()
                    sizes[row * 2 + 1] = input.pixels.height.toFloat()
                    high[row] = if (input.high) 1f else 0f
                    dark[row] = if (input.dark) 1f else 0f
                    hasHistory[row] = if (previous?.rowGenerations?.get(row) == input.rowGeneration) 1f else 0f
                    rowTags[row] = (input.rowGeneration % 1024) / 1024f
                }
            }
            shader.setFloatUniform("sampleSizes", sizes)
            shader.setFloatUniform("activeRows", active)
            shader.setFloatUniform("highRows", high)
            shader.setFloatUniform("darkRows", dark)
            shader.setFloatUniform("historyRows", hasHistory)
            shader.setFloatUniform("rowTags", rowTags)
            shader.setFloatUniform("timeBlend", timing.deltaSeconds, timing.meanBlend, timing.inkBlend)
            val stateTarget = HardwareBuffer.create(4, ChromeHistoryPolicy.MaxRows, HardwareBuffer.RGBA_FP16, 1, BufferUsage)
            stateAllocations.incrementAndGet()
            target = stateTarget
            val stateNode = cachedStateNode ?: RenderNode("GlassImmutableState").apply {
                setPosition(0, 0, 4, ChromeHistoryPolicy.MaxRows)
            }.also { cachedStateNode = it }
            node = stateNode
            val paint = cachedStatePaint ?: Paint().apply { blendMode = BlendMode.SRC }.also { cachedStatePaint = it }
            paint.shader = shader
            val canvas = stateNode.beginRecording(4, ChromeHistoryPolicy.MaxRows)
            try {
                canvas.drawColor(android.graphics.Color.TRANSPARENT, BlendMode.CLEAR)
                canvas.drawRect(0f, 0f, 4f, ChromeHistoryPolicy.MaxRows.toFloat(), paint)
            } finally { stateNode.endRecording() }
            val stateRenderer = HardwareBufferRenderer(stateTarget).apply { setContentRoot(stateNode) }
            renderer = stateRenderer
            val ownedRenderer = stateRenderer
            val ownedTarget = stateTarget
            val ownedInput = checkNotNull(inputBitmap)
            val ownedNode = stateNode
            stateRenderer.obtainRenderRequest().setColorSpace(LinearSrgb).draw(worker) { result ->
                val ready = awaitResult(result)
                var output: Bitmap? = null
                var nextSnapshot: ChromeStateSnapshot? = null
                var failureReason: String? = null
                try {
                    if (ready && !closed && token == lifetime) output = Bitmap.wrapHardwareBuffer(ownedTarget, LinearSrgb)
                    val publishedBitmap = output
                    if (publishedBitmap != null) {
                        val stateShader = BitmapShader(publishedBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                            setFilterMode(BitmapShader.FILTER_MODE_NEAREST)
                        }
                        nextSnapshot = ChromeStateSnapshot(publishedBitmap, stateShader, 0L, versions)
                    } else failureReason = if (ready) "disposed-or-wrap" else "state-fence"
                } catch (failure: Throwable) {
                    failureReason = failure.javaClass.simpleName + ":" + (failure.message ?: "")
                } finally {
                    // All reads of the private scene HB have completed before
                    // it can be reused. No published Bitmap is ever recycled.
                    shader.setInputShader("content", EmptyStateShader)
                    shader.setInputShader("previousState", EmptyStateShader)
                    paint.shader = null
                    ownedNode.discardDisplayList()
                    ownedRenderer.close()
                    ownedTarget.close()
                    if (ready) ownedInput.recycle()
                }
                // Only now may a UI batch reuse the private scene target.
                val finished = nextSnapshot
                if (finished != null) main.post {
                    if (!closed && token == lifetime) {
                        completed++
                        if (completed == 1L) Log.i("SongChromeHistory", "Temporal atlas active; FP16/fences/shared snapshot; rows=${owners.count { it != null }}")
                        generation++
                        clock.snapshot = ChromeStateSnapshot(finished.bitmap, finished.shader, generation, versions)
                    }
                    inFlight = false
                    if (closed) releaseSceneTarget()
                } else finishFailure(token, failureReason ?: "state-failed")
            }
        } catch (failure: Throwable) {
            node?.discardDisplayList()
            renderer?.close()
            target?.close()
            // On an error with uncertain GPU ownership, do not recycle input.
            finishFailure(token, failure.javaClass.simpleName + ":" + (failure.message ?: ""))
        }
    }

    private fun awaitResult(result: HardwareBufferRenderer.RenderResult): Boolean {
        val fence = result.fence
        return try {
            result.status == HardwareBufferRenderer.RenderResult.SUCCESS && (!fence.isValid || fence.await(Duration.ofMillis(150)))
        } finally { fence.close() }
    }

    private fun finishFailure(token: Long, reason: String) {
        main.post {
            if (token == lifetime && !closed) {
                failedBatches++
                failed = true
                lastError = reason
                // A previously published history must not freeze appearance
                // forever after a GPU failure. Return consumers to spatial.
                clock.snapshot = null
                Log.e("SongChromeHistory", "Disabling temporal path: $reason")
            }
            inFlight = false
            releaseSceneTarget()
        }
    }

    private fun releaseSceneTarget() {
        sceneNode.discardDisplayList()
        sceneRenderer?.close()
        sceneRenderer = null
        sceneBuffer?.close()
        sceneBuffer = null
        sceneRowCapacity = 0
        if (closed) worker.shutdown()
    }

    override fun close() {
        if (closed) return
        closed = true
        lifetime++
        if (!inFlight) releaseSceneTarget()
    }

    private companion object {
        const val CellPixels = 48
        val BufferUsage = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
        val Srgb: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        val LinearSrgb: ColorSpace = ColorSpace.get(ColorSpace.Named.LINEAR_SRGB)
        val EmptyStateShader = RuntimeShader("half4 main(float2 p) { return half4(0., 0., 0., 1.); }")
    }
}

// Runtime AGSL requires constant uniform-array indices on this backend.
// Generate small selectors once; do not depend on dynamic array indexing.
private val GlassHistoryRowLookup = buildString {
    append("float4 historyMeta0(int row) {\n")
    repeat(31) { row -> append("if (row == $row) return float4(sampleSizes[$row], activeRows[$row], highRows[$row]);\n") }
    append("return float4(sampleSizes[31], activeRows[31], highRows[31]);\n}\n")
    append("float3 historyMeta1(int row) {\n")
    repeat(31) { row -> append("if (row == $row) return float3(darkRows[$row], historyRows[$row], rowTags[$row]);\n") }
    append("return float3(darkRows[31], historyRows[31], rowTags[31]);\n}\n")
}

internal val ChromeHistoryShader = """
uniform shader content;
uniform shader previousState;
uniform float2 sampleSizes[32];
uniform float activeRows[32];
uniform float highRows[32];
uniform float darkRows[32];
uniform float historyRows[32];
uniform float rowTags[32];
uniform float3 timeBlend;
""" + ChromeAppearanceSamplingShader + GlassHistoryRowLookup + """
half4 main(float2 coord) {
    int row = int(clamp(floor(coord.y), 0., 31.));
    float y = float(row) + .5;
    float4 meta0 = historyMeta0(row);
    float3 meta1 = historyMeta1(row);
    if (meta0.z < .5) return half4(0., 0., 0., 1.);
    float4 statistics = glassSceneStatistics(float2(0., float(row) * 48.), meta0.xy, meta0.w, meta1.x);
    float rawMean = statistics.x;
    float4 old0 = float4(previousState.eval(float2(.5, y)));
    float4 old1 = float4(previousState.eval(float2(1.5, y)));
    float4 old2 = float4(previousState.eval(float2(2.5, y)));
    float oldTag = float(previousState.eval(float2(3.5, y)).r);
    bool initialized = meta1.y > .5 && abs(oldTag - meta1.z) < .0004;
    // Missing pixels are not a dark theme observation. Retain only a valid old row.
    if (rawMean < 0.) return initialized ? previousState.eval(coord) : half4(0.);
    float mean = initialized ? mix(old0.r, rawMean, timeBlend.y) : rawMean;
    float latched = initialized ? old2.g : (rawMean < .18 ? 1. : 0.);
    float wanted = latched;
    if (latched > .5 && mean > .215) wanted = 0.;
    if (latched < .5 && mean < .145) wanted = 1.;
    float candidate = initialized ? old1.b : latched;
    float candidateSeconds = 0.;
    if (abs(wanted - latched) > .5) {
        candidateSeconds = abs(wanted - candidate) < .5 ? old1.g + timeBlend.x : timeBlend.x;
        candidate = wanted;
        if (candidateSeconds >= .10) { latched = wanted; candidateSeconds = 0.; }
    } else candidate = latched;
    float inkProgress = initialized ? mix(old1.r, latched, timeBlend.z) : glassInkWhite(rawMean);
    float spread = initialized ? mix(old0.g, statistics.w - statistics.z, timeBlend.y) : statistics.w - statistics.z;
    float variance = initialized ? mix(old2.b, statistics.y, timeBlend.y) : statistics.y;
    int column = int(floor(coord.x));
    if (column == 0) return half4(mean, spread, inkProgress, 1.);
    if (column == 1) return half4(inkProgress, candidateSeconds, candidate, 1.);
    if (column == 2) return half4(rawMean, latched, variance, 1.);
    return half4(meta1.z, statistics.z, statistics.w, 1.);
}
"""
