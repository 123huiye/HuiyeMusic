package com.songguomusic.app.ui.components

internal data class GlassPressContactPoint(val x: Float, val y: Float) {
    internal val isFinite: Boolean get() = x.isFinite() && y.isFinite()
}

/** One Initial-pass observation; observing this value does not own or consume input. */
internal data class GlassPressContactSample(
    val id: Long,
    val position: GlassPressContactPoint,
    val pressed: Boolean,
    val changedToDown: Boolean = false,
    val changedToUp: Boolean = false,
)

/**
 * A contact-only observer. Source Press owns activation; raw pointer frames never do.
 * The source's origin is retained because clickable and indication may have different
 * local origins. Only a single observed finger's displacement is added to that origin.
 *
 * A finished DOWN epoch without a Source Press makes subsequent Press attribution
 * ambiguous. Those presses keep their original source position. Only one retired
 * epoch, followed by its source token's completion while all fingers stay up and no
 * new raw epoch starts, can end that ambiguity. Other ambiguous cases await reset.
 * A missing initial DOWN is never inferred from an already-held pointer.
 */
internal class GlassPressContactTracker {
    private data class Epoch(
        val id: Long,
        val pointerId: Long,
        val down: GlassPressContactPoint,
        var current: GlassPressContactPoint,
        var conflicted: Boolean,
        var sourceSeen: Boolean = false,
    )

    private var sequence = 0L
    private var epoch: Epoch? = null
    private var previousPressedIds: Set<Long> = emptySet()
    private var attributionAmbiguous = false
    private var unmatchedRetiredCount = 0
    private var unmatchedRetiredEpochId: Long? = null
    private var completingRetiredEpochId: Long? = null
    private var owner: Any? = null
    private var ownerEpochId: Long? = null
    private var boundEpochId: Long? = null
    private var origin: GlassPressContactPoint? = null

    var visualContact: GlassPressContactPoint? = null
        private set

    fun observe(samples: List<GlassPressContactSample>): GlassPressContactPoint? {
        val pressed = samples.filter { it.pressed }
        val pressedIds = pressed.map { it.id }.toSet()
        val currentEpoch = epoch
        if (currentEpoch == null && previousPressedIds.isEmpty() && pressed.isNotEmpty()) {
            // Even an ineligible / missing-DOWN observation breaks retired provenance.
            val observedEpochId = ++sequence
            val first = pressed.first()
            val eligibleDown = pressed.size == 1 && first.changedToDown && first.position.isFinite
            // A fully observed old finger can already be UP while its source
            // completion is queued. Preserve the next known DOWN as pending only;
            // the old bound epoch cannot drive it or make it its own contact.
            val ownerBlocksPending = owner != null &&
                (ownerEpochId == null || ownerEpochId != boundEpochId)
            // Unknown starts still need a lifetime: otherwise their late Source Press
            // could be misassigned to a later fully observed finger.
            epoch = Epoch(observedEpochId, first.id, first.position, first.position,
                conflicted = !eligibleDown || attributionAmbiguous || ownerBlocksPending)
        }

        epoch?.let { active ->
            // Conflict stays latched after one finger lifts; never transfer to a survivor.
            if (pressedIds.any { it != active.pointerId } || pressed.size != pressedIds.size) {
                active.conflicted = true
            }
            val original = samples.singleOrNull { it.id == active.pointerId }
            if (!active.conflicted && original != null && original.position.isFinite &&
                (original.pressed || original.changedToUp)) {
                active.current = original.position
                updateBoundContact(active)
            }
            if (pressed.isEmpty()) {
                if (!active.sourceSeen) {
                    attributionAmbiguous = true
                    unmatchedRetiredCount++
                    unmatchedRetiredEpochId = active.id.takeIf { unmatchedRetiredCount == 1 }
                }
                epoch = null
            } else if (active.pointerId !in pressedIds) {
                active.conflicted = true
            }
        }
        previousPressedIds = pressedIds
        return visualContact
    }

    fun press(token: Any, sourceOrigin: GlassPressContactPoint): GlassPressContactPoint {
        // A second source press can contribute to the existing amount elsewhere, but
        // cannot take the first contact's ownership or alter its reflection position.
        if (owner != null) {
            if (owner !== token) {
                completingRetiredEpochId = null
                // Unexpected source overlap must not promote the second press
                // after the first completes. Keep the last visual contact frozen.
                epoch?.let { active ->
                    if (active.id != ownerEpochId) {
                        active.conflicted = true
                        active.sourceSeen = true
                    }
                }
            }
            return visualContact ?: sourceOrigin
        }
        owner = token
        ownerEpochId = epoch?.id
        completingRetiredEpochId = unmatchedRetiredEpochId?.takeIf {
            unmatchedRetiredCount == 1 && it == sequence && epoch == null &&
                previousPressedIds.isEmpty()
        }
        origin = sourceOrigin
        visualContact = sourceOrigin
        epoch?.let { active ->
            active.sourceSeen = true
            if (!active.conflicted && !attributionAmbiguous && sourceOrigin.isFinite) {
                boundEpochId = active.id
                updateBoundContact(active)
            }
        }
        return visualContact ?: sourceOrigin
    }

    fun release(token: Any): GlassPressContactPoint? = finish(token)

    fun cancel(token: Any): GlassPressContactPoint? = finish(token)

    private fun finish(token: Any): GlassPressContactPoint? {
        if (owner !== token) return visualContact
        completingRetiredEpochId?.let { retired ->
            if (unmatchedRetiredCount == 1 && unmatchedRetiredEpochId == retired &&
                sequence == retired && epoch == null && previousPressedIds.isEmpty()) {
                attributionAmbiguous = false
                unmatchedRetiredCount = 0
                unmatchedRetiredEpochId = null
            }
        }
        completingRetiredEpochId = null
        owner = null
        origin = null
        boundEpochId = null
        // Retire only this source owner's raw epoch. A new, unactivated known DOWN
        // may already be pending because raw delivery ran ahead of source delivery.
        if (ownerEpochId != null && epoch?.id == ownerEpochId) epoch = null
        ownerEpochId = null
        return visualContact
    }

    /** Pointer cancellation / node disposal must discard all raw epoch identity. */
    fun reset() {
        epoch = null
        previousPressedIds = emptySet()
        attributionAmbiguous = false
        unmatchedRetiredCount = 0
        unmatchedRetiredEpochId = null
        completingRetiredEpochId = null
        owner = null
        ownerEpochId = null
        boundEpochId = null
        origin = null
        // Retain the last contact for the existing indication's release animation.
    }

    private fun updateBoundContact(active: Epoch) {
        val anchor = origin ?: return
        if (owner == null || boundEpochId != active.id) return
        val moved = GlassPressContactPoint(
            anchor.x + (active.current.x - active.down.x),
            anchor.y + (active.current.y - active.down.y),
        )
        if (moved.isFinite) visualContact = moved
    }
}
