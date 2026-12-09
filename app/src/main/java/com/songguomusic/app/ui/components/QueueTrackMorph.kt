package com.songguomusic.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import com.songguomusic.app.ui.motion.SurfaceVisual
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase

internal val LocalQueueTrackMorph = staticCompositionLocalOf<QueueTrackMorph?> { null }
internal enum class QueueTrackPart { ARTWORK, TITLE, ARTIST }
internal data class QueueTrackPose(val translation: Offset, val scale: Float, val clipWidth: Float)

/** A wider text viewport reveals content without stretching glyphs on one axis. */
internal fun queueTrackPose(source: Rect, target: Rect, parentTranslation: Offset, progress: Float): QueueTrackPose? {
    if (!source.validTrackBounds() || !target.validTrackBounds() || !progress.isFinite()) return null
    val p = progress.coerceIn(0f, 1f)
    val scale = source.height / target.height * (1f - p) + p
    val position = source.topLeft * (1f - p) + target.topLeft * p
    return QueueTrackPose(position - target.topLeft - parentTranslation, scale,
        (source.width * (1f - p) + target.width * p) / scale)
}
internal data class QueueTrackPartFrame(val bounds: Rect, val sourceScale: Float, val targetScale: Float)
internal fun queueTrackPartFrame(source: Rect, target: Rect, sourceCrop: Rect, targetCrop: Rect,
    progress: Float): QueueTrackPartFrame? {
    if (!sourceCrop.validTrackBounds() || !targetCrop.validTrackBounds()) return null
    val pose = queueTrackPose(source, target, Offset.Zero, progress) ?: return null
    val at = target.topLeft + pose.translation
    val height = target.height * pose.scale
    return QueueTrackPartFrame(Rect(at.x, at.y, at.x + pose.clipWidth * pose.scale, at.y + height),
        height / sourceCrop.height, height / targetCrop.height)
}
internal fun queueTrackIdentityMix(progress: Float): Float = referenceCardSmoothPhase(progress, .20f, .80f)

/** A fallback is locked for its session, so a late layout cannot join halfway through a flight. */
internal class QueueTrackDecision {
    var decided by mutableStateOf(true)
        private set
    var enabled by mutableStateOf(false)
        private set
    fun prepare() { enabled = false; decided = false }
    fun commit(enable: Boolean) { if (!decided) { enabled = enable; decided = true } }
    fun invalidate() { enabled = false }
}
private fun Rect.validTrackBounds(): Boolean = width > 0f && height > 0f &&
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()

/** One clock, real Mini identity, real row identity, and one travelling representation per part. */
internal class QueueTrackMorph(private val readProgress: () -> Float) {
    var songKey by mutableStateOf<String?>(null)
    var expansion by mutableStateOf<ButtonGlassExpansion?>(null)
    var destination by mutableStateOf<Rect?>(null)
    private val decision = QueueTrackDecision()
    private var sourceKey by mutableStateOf<String?>(null)
    private var sourceScreen by mutableStateOf<Rect?>(null)
    private var sourceBarVisual by mutableStateOf<SurfaceVisual?>(null)
    private var sourceContentVisual by mutableStateOf<SurfaceVisual?>(null)
    private var sourceRecorded by mutableStateOf(false)
    private var sourceParts by mutableStateOf<Map<QueueTrackPart, Rect>>(emptyMap())
    private var targetKey by mutableStateOf<String?>(null)
    private var targetLocal by mutableStateOf<Rect?>(null)
    private var targetVisual by mutableStateOf<SurfaceVisual?>(null)
    private var targetRecorded by mutableStateOf(false)
    private var targetParts by mutableStateOf<Map<QueueTrackPart, Rect>>(emptyMap())
    private var sourceCoordinates: LayoutCoordinates? = null
    private val sourcePartCoordinates = mutableMapOf<QueueTrackPart, Pair<SurfaceVisual, LayoutCoordinates>>()
    private var cardCoordinates: LayoutCoordinates? = null
    private var viewportCoordinates: LayoutCoordinates? = null
    private var targetCoordinates: LayoutCoordinates? = null
    private var targetOwner: Any? = null
    private var partOwner: Any? = null
    private val targetPartCoordinates = mutableMapOf<QueueTrackPart, LayoutCoordinates>()
    private val groupPaint = Paint()
    private val imagePaint = Paint()

    fun progress(): Float = readProgress().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
    fun contentAlpha(): Float = expansion?.contentRevealAlpha() ?: referenceCardSmoothPhase(progress(), .40f, .88f)
    fun travelling(): Boolean = expansion != null && progress() in .0001f.. .9999f
    fun sharedTransitionDecided(): Boolean = decision.decided
    fun prepareSharedTransition() {
        sourceBarVisual?.captureArmed = true
        decision.prepare()
        targetKey = null; targetLocal = null; targetVisual = null; targetRecorded = false
        targetParts = emptyMap(); targetOwner = null; partOwner = null
        targetCoordinates = null; targetPartCoordinates.clear()
    }
    fun commitSharedTransition(enable: Boolean) = decision.commit(enable && readyForSharedTransition())

    fun reportSource(key: String?, coordinates: LayoutCoordinates, bar: SurfaceVisual, content: SurfaceVisual) {
        if (sourceKey != key || sourceContentVisual !== content) sourceRecorded = false
        sourceKey = key; sourceCoordinates = coordinates; sourceBarVisual = bar; sourceContentVisual = content
        refreshSource()
    }
    fun reportSourcePart(part: QueueTrackPart, coordinates: LayoutCoordinates, owner: SurfaceVisual) {
        sourcePartCoordinates[part] = owner to coordinates; refreshSource()
    }
    fun markSourceRecorded(key: String?, visual: SurfaceVisual) {
        if (key == sourceKey && sourceContentVisual === visual && !sourceRecorded) sourceRecorded = true
    }
    fun clearSource(visual: SurfaceVisual) {
        if (sourceBarVisual === visual) {
            sourceKey = null; sourceScreen = null; sourceBarVisual = null; sourceContentVisual = null
            sourceRecorded = false; sourceCoordinates = null; sourceParts = emptyMap(); sourcePartCoordinates.clear()
        }
    }
    private fun refreshSource() {
        val group = sourceCoordinates?.takeIf { it.isAttached } ?: return
        val corners = listOf(Offset.Zero, Offset(group.size.width.toFloat(), 0f),
            Offset(0f, group.size.height.toFloat()), Offset(group.size.width.toFloat(), group.size.height.toFloat()))
            .map { group.localToScreen(it) }
        sourceScreen = Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
        sourceParts = sourcePartCoordinates.mapNotNull { (part, record) ->
            record.second.takeIf { record.first === sourceBarVisual && it.isAttached }
                ?.let { part to group.localBoundingBoxOf(it, clipBounds = false) }
        }.toMap()
    }
    fun reportCard(coordinates: LayoutCoordinates) { cardCoordinates = coordinates; refreshTarget() }
    fun reportViewport(coordinates: LayoutCoordinates) { viewportCoordinates = coordinates; refreshTarget() }
    fun reportTarget(owner: Any, key: String, coordinates: LayoutCoordinates, visual: SurfaceVisual) {
        if (targetVisual !== visual || targetKey != key) targetRecorded = false
        targetOwner = owner; targetKey = key; targetCoordinates = coordinates; targetVisual = visual
        if (partOwner !== owner) { targetPartCoordinates.clear(); targetParts = emptyMap() }
        refreshTarget()
    }
    fun reportTargetPart(owner: Any, part: QueueTrackPart, coordinates: LayoutCoordinates) {
        if (partOwner !== owner) { targetPartCoordinates.clear(); partOwner = owner }
        targetPartCoordinates[part] = coordinates
        if (targetOwner === owner) refreshTarget()
    }
    fun clearTarget(owner: Any) {
        if (targetOwner === owner) {
            targetLocal = null; targetKey = null; targetCoordinates = null; targetOwner = null
            targetVisual = null; targetRecorded = false; targetParts = emptyMap()
        }
        if (partOwner === owner) { partOwner = null; targetPartCoordinates.clear() }
    }
    private fun refreshTarget() {
        val card = cardCoordinates?.takeIf { it.isAttached }
        val group = targetCoordinates?.takeIf { it.isAttached }
        val viewport = viewportCoordinates?.takeIf { it.isAttached }
        if (card == null || group == null || viewport == null) { targetLocal = null; return }
        val bounds = card.localBoundingBoxOf(group, clipBounds = false)
        val visible = card.localBoundingBoxOf(viewport, clipBounds = false).intersect(bounds)
        targetLocal = if (bounds.validTrackBounds() && visible.height >= bounds.height * .95f &&
            visible.width >= bounds.width * .95f) bounds else null
        targetParts = if (partOwner === targetOwner) targetPartCoordinates.mapNotNull { (part, child) ->
            child.takeIf { it.isAttached }?.let { part to group.localBoundingBoxOf(it, clipBounds = false) }
        }.toMap() else emptyMap()
    }
    fun markTargetRecorded(visual: SurfaceVisual) {
        if (targetVisual === visual && !targetRecorded) targetRecorded = true
    }
    /** No lease/progress/decision dependency: p=0 can prepare before hiding the source. */
    fun readyForSharedTransition(): Boolean = songKey != null && sourceKey == songKey && targetKey == songKey &&
        sourceScreen?.validTrackBounds() == true && targetLocal?.validTrackBounds() == true &&
        destination?.validTrackBounds() == true && expansion != null && sourceRecorded && targetRecorded &&
        sourceBarVisual?.available == true && sourceContentVisual?.usableLayer() == true && targetVisual?.usableLayer() == true &&
        QueueTrackPart.entries.all { sourceParts[it]?.validTrackBounds() == true && targetParts[it]?.validTrackBounds() == true }

    fun sharedTarget(key: String): Boolean = decision.enabled && key == songKey && readyForSharedTransition() &&
        sourceBarVisual?.replaced() == true && expansion?.sourceHasReturned() != true
    fun sourceHidden(key: String?): Boolean = key != null && sharedTarget(key)
    fun replaysTarget(key: String): Boolean = sharedTarget(key) && progress() < .9999f
    fun sourceMetadataMayAnimate(): Boolean = expansion == null || sourceBarVisual?.replaced() != true || progress() < .80f
    fun targetMetadataMayAnimate(key: String): Boolean = !sharedTarget(key) || progress() > .20f

    /** Preserve actions beside the three shared song viewports without exposing mutable geometry. */
    fun drawUnsharedSource(scope: ContentDrawScope, visual: SurfaceVisual) {
        with(scope) {
            val canvas = drawContext.canvas
            canvas.save()
            try {
                if (sourceContentVisual === visual) {
                    for (part in QueueTrackPart.entries) {
                        sourceParts[part]?.takeIf { it.validTrackBounds() }?.let { crop ->
                            canvas.clipRect(crop.left, crop.top, crop.right, crop.bottom, ClipOp.Difference)
                        }
                    }
                }
                drawLayer(visual.layer)
            } finally {
                canvas.restore()
            }
        }
    }

    /** The Lazy viewport cannot clip these crops; the one moving glass outline still does. */
    fun drawSharedTrack(scope: ContentDrawScope) {
        val key = songKey ?: return
        if (decision.enabled && progress() < .9999f && !readyForSharedTransition()) {
            // A detached/scrolled-away row cannot be silently reused or rejoin halfway home.
            decision.invalidate()
            return
        }
        if (!replaysTarget(key)) return
        val source = sourceContentVisual?.takeIf { it.usableLayer() } ?: return
        val target = targetVisual?.takeIf { it.usableLayer() } ?: return
        val screen = sourceScreen ?: return
        val endpoint = destination ?: return
        val targetGroup = targetLocal ?: return
        val live = expansion?.paintedBoundsInScreen()?.takeIf { it.validTrackBounds() } ?: return
        val parentDelta = live.center - endpoint.center
        val mix = queueTrackIdentityMix(progress())
        with(scope) {
            for (part in QueueTrackPart.entries) {
                val srcCrop = sourceParts[part] ?: continue
                val tgtCrop = targetParts[part] ?: continue
                val srcScreen = Rect(screen.left + srcCrop.left / source.layer.size.width * screen.width,
                    screen.top + srcCrop.top / source.layer.size.height * screen.height,
                    screen.left + srcCrop.right / source.layer.size.width * screen.width,
                    screen.top + srcCrop.bottom / source.layer.size.height * screen.height)
                val tgtScreen = tgtCrop.translate(endpoint.topLeft + targetGroup.topLeft)
                val frame = queueTrackPartFrame(srcScreen, tgtScreen, srcCrop, tgtCrop, progress()) ?: continue
                val bounds = frame.bounds.translate(-endpoint.topLeft - parentDelta)
                drawContext.canvas.saveLayer(bounds, groupPaint)
                if (mix < 1f) {
                    imagePaint.alpha = 1f - mix; imagePaint.blendMode = BlendMode.SrcOver
                    drawContext.canvas.saveLayer(bounds, imagePaint)
                    drawTrackCrop(source, srcCrop, bounds, frame.sourceScale)
                    drawContext.canvas.restore()
                }
                if (mix > 0f) {
                    imagePaint.alpha = mix; imagePaint.blendMode = BlendMode.Plus
                    drawContext.canvas.saveLayer(bounds, imagePaint)
                    drawTrackCrop(target, tgtCrop, bounds, frame.targetScale)
                    drawContext.canvas.restore()
                }
                drawContext.canvas.restore()
            }
        }
    }
}
private fun SurfaceVisual.usableLayer(): Boolean = available && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0
private fun ContentDrawScope.drawTrackCrop(visual: SurfaceVisual, crop: Rect, at: Rect, zoom: Float) {
    clipRect(at.left, at.top, at.right, at.bottom) {
        translate(at.left - crop.left * zoom, at.top - crop.top * zoom) {
            scale(zoom, zoom, Offset.Zero) {
                clipRect(crop.left, crop.top, crop.right, crop.bottom) { drawLayer(visual.layer) }
            }
        }
    }
}
internal fun Modifier.queueTrackReveal(track: QueueTrackMorph?): Modifier =
    if (track == null) this else graphicsLayer { alpha = track.contentAlpha() }
internal fun Modifier.queueTrackSource(track: QueueTrackMorph?, key: String?, visual: SurfaceVisual,
    preserveUnsharedContent: Boolean = false): Modifier =
    if (track == null) this else drawWithContent {
        if (!visual.shouldRecordNow() && !track.travelling() && !track.sourceHidden(key) && track.expansion == null) {
            drawContent()
            return@drawWithContent
        }
        visual.layer.record { this@drawWithContent.drawContent() }
        track.markSourceRecorded(key, visual)
        if (track.sourceHidden(key)) {
            if (preserveUnsharedContent) track.drawUnsharedSource(this, visual)
            else {
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), visual.concealedPaint)
                drawLayer(visual.layer); drawContext.canvas.restore()
            }
        } else drawLayer(visual.layer)
    }
@Composable
internal fun Modifier.queueTrackDestination(track: QueueTrackMorph, songKey: String, visual: SurfaceVisual): Modifier {
    val paint = remember { Paint() }
    return drawWithContent {
        visual.layer.record { this@drawWithContent.drawContent() }
        track.markTargetRecorded(visual)
        if (track.replaysTarget(songKey)) {
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), visual.concealedPaint)
            drawLayer(visual.layer); drawContext.canvas.restore()
        } else {
            val alpha = track.contentAlpha()
            if (alpha >= .9999f) drawLayer(visual.layer)
            else {
                paint.alpha = alpha
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
                drawLayer(visual.layer); drawContext.canvas.restore()
            }
        }
    }
}

