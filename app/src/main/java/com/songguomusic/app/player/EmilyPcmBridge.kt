package com.songguomusic.app.player

import android.os.SystemClock
import android.util.Base64
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bounded, read-only PCM observation for Emily's original Web Audio analysers.
 * No player, AudioTrack, microphone, FFT or audible output is created here.
 * PCM is copied by SpectrumProcessor's observer worker, never encoded on the audio callback.
 */
class EmilyPcmBridge internal constructor(private val onConsumersChanged: () -> Unit) {
    private val consumers = CopyOnWriteArrayList<Consumer>()
    private val sequence = AtomicLong()
    private val consumerSequence = AtomicLong()
    private data class Identity(val generation: Long, val mediaKey: String, val outputOffsetUs: Long)
    @Volatile private var identity = Identity(0L, "", Long.MIN_VALUE)
    @Volatile internal var outputStreamOffsetUs = Long.MIN_VALUE
    private data class PositionSample(
        val generation: Long, val positionUs: Long, val sampledAtMs: Double, val uncertaintyMs: Double,
    )
    private data class DrainBatch(
        val session: Identity, val sample: PositionSample, val position: Long,
        val chunks: List<EmilyPcmChunk>, val rhythms: List<EmilyRhythmEvent>,
    )
    @Volatile private var positionSample = PositionSample(-1L, Long.MIN_VALUE, Double.NaN, Double.NaN)

    internal fun updatePresentationPosition(positionUs: Long, sampledAtMs: Double, uncertaintyMs: Double, epoch: Long) {
        if (!hasConsumers || epoch != identity.generation) return
        positionSample = PositionSample(epoch, positionUs, sampledAtMs, uncertaintyMs)
    }

    internal fun clearPresentationPosition() {
        positionSample = PositionSample(-1L, Long.MIN_VALUE, Double.NaN, Double.NaN)
    }

    internal val hasConsumers: Boolean get() = consumers.isNotEmpty()
    internal val consumerRevision: Long get() = consumerSequence.get()

    internal fun acquire(): Consumer = Consumer(sequence.incrementAndGet()).also {
        consumers.add(it)
        consumerSequence.incrementAndGet()
        onConsumersChanged()
    }

    internal fun reset(epoch: Long, key: String) {
        identity = Identity(epoch, key, outputStreamOffsetUs)
        clearPresentationPosition()
        consumers.forEach { it.clear() }
    }

    internal fun offer(
        bytes: ByteArray, size: Int, startBytePosition: Long, epoch: Long,
        timeUs: Long, rate: Int, channels: Int, encoding: VisualPcmEncoding,
    ) {
        if (epoch != identity.generation || consumers.isEmpty() || size <= 0 || timeUs == Long.MIN_VALUE) return
        val chunk = EmilyPcmChunk(
            bytes.copyOf(size), startBytePosition, epoch, timeUs, rate, channels,
            if (encoding == VisualPcmEncoding.PCM_FLOAT) "float32" else "pcm16",
            SystemClock.elapsedRealtime(),
        )
        consumers.forEach { it.offer(chunk) }
    }

    internal fun offerRhythm(frame: RhythmTransientFrame, epoch: Long, offsetUs: Long, ownerRevision: Long) {
        val session = identity
        if (epoch != session.generation || offsetUs != session.outputOffsetUs || ownerRevision != consumerRevision ||
            consumers.isEmpty() || frame.sampleTimeUs == Long.MIN_VALUE) return
        val event = EmilyRhythmEvent(epoch, offsetUs, frame)
        consumers.forEach { it.offerRhythm(event, ownerRevision) }
    }

    /** One independent observer. Close on page exit/background; acquire anew on re-entry. */
    inner class Consumer internal constructor(val id: Long) : Closeable {
        private val lock = Any()
        private val queue = ArrayDeque<EmilyPcmChunk>()
        private val rhythms = EmilyRhythmQueue()
        private val drainLock = Any()
        private var encodeScratch = ByteArray(0)
        private var queuedBytes = 0
        @Volatile private var closed = false

        internal fun offer(chunk: EmilyPcmChunk) = synchronized(lock) {
            if (closed || chunk.generation != identity.generation) return@synchronized
            while (queue.isNotEmpty() && (queuedBytes + chunk.bytes.size > MAX_QUEUE_BYTES ||
                    chunk.capturedAtMs - queue.first().capturedAtMs > MAX_QUEUE_AGE_MS)) {
                queuedBytes -= queue.removeFirst().bytes.size
            }
            queue.addLast(chunk)
            queuedBytes += chunk.bytes.size
        }

        internal fun offerRhythm(event: EmilyRhythmEvent, ownerRevision: Long) = synchronized(lock) {
            if (!closed && event.generation == identity.generation && ownerRevision == consumerRevision) rhythms.offer(event)
        }

        internal fun clear() = synchronized(lock) { queue.clear(); rhythms.clear(); queuedBytes = 0 }

        /**
         * Called by a local-only JavascriptInterface, at most once per 20–40ms.
         * The payload remains source PCM; base64/JSON work is outside the queue lock.
         * Source generation is independent of the host's transport/event generation.
         */
        private fun drainBatch(maxBytes: Int): DrainBatch? {
            val limit = maxBytes.coerceIn(8_192, 131_072)
            // One atomic session snapshot prevents a new key/old epoch pair.
            val session = identity
            val epoch = session.generation
            // Move the original source sample and its clock together. Drain time
            // is transport arrival, not the instant this position was measured.
            val sample = positionSample
            val position = if (sample.generation == epoch) sample.positionUs else Long.MIN_VALUE
            val now = SystemClock.elapsedRealtime()
            val chunks = ArrayList<EmilyPcmChunk>()
            val rhythmEvents: List<EmilyRhythmEvent>
            synchronized(lock) {
                rhythmEvents = if (closed) emptyList() else rhythms.drain(epoch, position)
                var total = 0
                while (!closed && queue.isNotEmpty()) {
                    val next = queue.first()
                    if (next.generation != epoch || now - next.capturedAtMs > MAX_QUEUE_AGE_MS) {
                        queuedBytes -= queue.removeFirst().bytes.size
                        continue
                    }
                    if (total + next.bytes.size > limit) break
                    chunks.add(queue.removeFirst())
                    queuedBytes -= next.bytes.size
                    total += next.bytes.size
                }
            }
            // Empty is a transport sentinel, not a clock update. The real player
            // transport remains authoritative, including seek while paused.
            if (chunks.isEmpty() && rhythmEvents.isEmpty() || session !== identity || closed) return null
            return DrainBatch(session, sample, position, chunks, rhythmEvents)
        }

        private fun encodeBatch(batch: DrainBatch, binary: Boolean, requestId: String = ""): Pair<String, List<ByteArray>> {
            val chunks = batch.chunks
            val session = batch.session
            val epoch = session.generation
            val key = session.mediaKey
            val offset = session.outputOffsetUs
            val sample = batch.sample
            val position = batch.position
            val parts = ArrayList<ByteArray>()
            val packets = JSONArray()
            // A reset racing this drain must not revive old PCM in the browser.
            var index = 0
            while (index < chunks.size) {
                val chunk = chunks[index]
                var size = chunk.bytes.size
                var end = index + 1
                while (end < chunks.size && canJoinEmilyPcmChunks(chunk, size, chunks[end])) {
                    size += chunks[end].bytes.size
                    end++
                }
                val encoded = if (binary) {
                    for (i in index until end) parts.add(chunks[i].bytes)
                    null
                } else if (end == index + 1) Base64.encodeToString(chunk.bytes, Base64.NO_WRAP) else {
                    if (encodeScratch.size < size) encodeScratch = ByteArray(size)
                    var offsetInRun = 0
                    for (i in index until end) {
                        val bytes = chunks[i].bytes
                        bytes.copyInto(encodeScratch, offsetInRun)
                        offsetInRun += bytes.size
                    }
                    Base64.encodeToString(encodeScratch, 0, size, Base64.NO_WRAP)
                }
                packets.put(JSONObject().apply {
                    put("generation", chunk.generation)
                    put("presentationTimeUs", chunk.presentationUs)
                    put("startBytePosition", chunk.bytePosition)
                    put("sampleRate", chunk.rate)
                    put("channels", chunk.channels)
                    put("encoding", chunk.encoding)
                    if (binary) put("byteLength", size) else put("data", encoded)
                })
                index = end
            }
            val metadata = JSONObject().apply {
                if (binary) { put("pcmWireVersion", 1); put("requestId", requestId) }
                put("generation", epoch)
                put("mediaKey", key)
                put("positionUs", if (position == Long.MIN_VALUE || offset == Long.MIN_VALUE)
                    JSONObject.NULL else position - offset)
                val validStamp = position != Long.MIN_VALUE && offset != Long.MIN_VALUE &&
                    sample.sampledAtMs.isFinite() && sample.uncertaintyMs.isFinite() && sample.uncertaintyMs >= 0.0
                put("positionSampledAtMs", if (validStamp) sample.sampledAtMs else JSONObject.NULL)
                put("positionSampleUncertaintyMs", if (validStamp) sample.uncertaintyMs else JSONObject.NULL)
                put("outputStreamOffsetUs", if (offset == Long.MIN_VALUE) JSONObject.NULL else offset)
                put("packets", packets)
                put("rhythms", JSONArray().apply {
                    batch.rhythms.forEach { event -> put(JSONObject().apply {
                        val frame = event.frame
                        put("sourceFrame", frame.sourceFrame)
                        put("sampleTimeUs", frame.sampleTimeUs)
                        put("decisionFrame", frame.sourceFrame)
                        put("decisionTimeUs", frame.sampleTimeUs)
                        put("onsetFrame", if (frame.onsetFrame >= 0L) frame.onsetFrame else JSONObject.NULL)
                        put("onsetTimeUs", if (frame.onsetTimeUs != Long.MIN_VALUE) frame.onsetTimeUs else JSONObject.NULL)
                        put("attackId", frame.attackId)
                        put("outputStreamOffsetUs", if (event.outputStreamOffsetUs == Long.MIN_VALUE) JSONObject.NULL else event.outputStreamOffsetUs)
                        put("lowImpact", frame.lowImpact.toDouble())
                        put("wideImpact", frame.wideImpact.toDouble())
                        put("highImpact", frame.highImpact.toDouble())
                        put("sustainedLow", frame.sustainedLow.toDouble())
                        put("confidence", frame.confidence.toDouble())
                        put("separationReady", frame.separationReady)
                        if (frame.separationReady) {
                            put("separationApplied", frame.separationApplied)
                            put("separationTimeUs", frame.separationTimeUs)
                            put("percussiveRatio", frame.percussiveRatio.toDouble())
                            put("harmonicRatio", frame.harmonicRatio.toDouble())
                            put("residualRatio", frame.residualRatio.toDouble())
                            put("separationConfidence", frame.separationConfidence.toDouble())
                        }
                    }) }
                })
            }.toString()
            return metadata to parts
        }

        fun drainJson(maxBytes: Int = 49_152): String = synchronized(drainLock) {
            val batch = drainBatch(maxBytes) ?: return@synchronized ""
            val json = encodeBatch(batch, binary = false).first
            if (batch.session !== identity || closed) "" else json
        }

        /** Same atomic raw batch as the text fallback; no Base64 or sample conversion. */
        fun drainBinary(requestId: String, maxBytes: Int = 49_152, isCurrent: () -> Boolean = { true }): ByteArray? = synchronized(drainLock) {
            if (closed || !isCurrent()) return@synchronized null
            val batch = drainBatch(maxBytes)
            val encoded = if (batch == null) {
                encodeEmilyPcmBinary(JSONObject().put("pcmWireVersion", 1).put("requestId", requestId)
                    .put("empty", true).toString(), emptyList())
            } else {
                val (metadata, parts) = encodeBatch(batch, binary = true, requestId = requestId)
                encodeEmilyPcmBinary(metadata, parts)
            }
            if (closed || !isCurrent() || batch != null && batch.session !== identity) null else encoded
        }

        /** Serializes fallback negotiation with an already-running binary drain. */
        fun awaitDrain() = synchronized(drainLock) { Unit }

        override fun close() {
            if (closed) return
            synchronized(lock) {
                if (closed) return
                closed = true
                queue.clear()
                rhythms.clear()
                queuedBytes = 0
            }
            consumers.remove(this)
            consumerSequence.incrementAndGet()
            onConsumersChanged()
        }
    }

    private companion object {
        const val MAX_QUEUE_BYTES = 512 * 1024
        const val MAX_QUEUE_AGE_MS = 1_500L
    }
}
