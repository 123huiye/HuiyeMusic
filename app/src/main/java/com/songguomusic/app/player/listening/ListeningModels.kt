package com.songguomusic.app.player.listening

/** All clocks are supplied by the caller; durations never use wall-clock subtraction. */
data class ListeningTime(val monotonicMs: Long, val epochMs: Long, val zoneId: String)

fun interface ListeningClock {
    fun now(): ListeningTime
}

fun interface ListeningIdFactory {
    fun newEventId(): String
}

sealed interface TrackIdentity {
    data class Online(val source: String, val id: String, val isFallback: Boolean = false) : TrackIdentity
    data class Local(val deviceScopeId: String, val mediaStoreId: Long) : TrackIdentity
}

/** A resolver's private playback credentials are deliberately absent from this model. */
sealed interface ListeningAccountScope {
    data class Online(val source: String, val userId: String) : ListeningAccountScope
    data class Guest(val source: String) : ListeningAccountScope
    data class Unresolved(val source: String) : ListeningAccountScope
    data class Local(val deviceScopeId: String) : ListeningAccountScope
}

data class ListeningContext(
    val trackIdentity: TrackIdentity,
    val accountScope: ListeningAccountScope,
    val queueItemUid: String,
    val playbackGeneration: Long,
)

/** Complete metadata and non-trial media duration are trusted duration evidence. */
data class ListeningPlaybackState(
    val context: ListeningContext?,
    val isActuallyPlaying: Boolean,
    val positionMs: Long = 0,
    val completeDurationMs: Long? = null,
    val mediaDurationMs: Long? = null,
    val isTrial: Boolean = false,
)

enum class ListeningBoundaryKind {
    CHECKPOINT, SEEK, RESOURCE_REPLACED, END, INTENT_CHANGED, ACCOUNT_SCOPE_CHANGED,
    RECORDING_DISABLED, RECORDING_ENABLED,
}

enum class ListeningEndReason {
    FINISHED, NEXT, PREVIOUS, EXPLICIT_REPLAY, REPLACED_INTENT, STOP,
    PLAYBACK_ERROR, PLAYER_RELEASED, ACCOUNT_SCOPE_CHANGED, RECORDING_DISABLED,
    PROCESS_INTERRUPTED, CONTEXT_CHANGED_UNOBSERVED,
}

/** beforeState is sampled at this boundary's clock, before applying the operation. */
data class ListeningBoundary(
    val id: String,
    val kind: ListeningBoundaryKind,
    val beforeState: ListeningPlaybackState? = null,
    val endReason: ListeningEndReason? = null,
)

data class ListeningInput(
    val processSessionId: String,
    val inputSequence: Long,
    val state: ListeningPlaybackState,
    val boundary: ListeningBoundary? = null,
    /** Q08 must supply the original sample time, never its later queue-processing time. */
    val sampledAt: ListeningTime? = null,
)

enum class ListeningEventStatus { ACTIVE, SUSPENDED, ENDED }
enum class ListeningDiagnostic {
    FOREIGN_PROCESS_OBSERVATION, STALE_OBSERVATION, DUPLICATE_BOUNDARY,
}
enum class ListeningMarker { CLOCK_CHANGED, ZONE_CHANGED }
enum class ListeningUncertaintyReason { UNOBSERVED_GAP }

data class ListeningUncertainInterval(
    val startMonotonicMs: Long,
    val endMonotonicMs: Long,
    val reason: ListeningUncertaintyReason = ListeningUncertaintyReason.UNOBSERVED_GAP,
)

data class ListeningSegmentSnapshot(
    val ordinal: Int,
    val revision: Long,
    val date: String,
    val zoneId: String,
    val offsetSeconds: Int,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val startedAtMonotonicMs: Long,
    val endedAtMonotonicMs: Long,
    val startPositionMs: Long?,
    val endPositionMs: Long?,
    val listenedMs: Long,
    val isTrial: Boolean,
)

data class ListeningEventSnapshot(
    val eventId: String,
    val processSessionId: String,
    val context: ListeningContext,
    val listenRuleVersion: Int,
    val revision: Long,
    val startedAt: ListeningTime,
    val lastConfirmedAt: ListeningTime?,
    val endedAt: ListeningTime?,
    val status: ListeningEventStatus,
    val endReason: ListeningEndReason?,
    val durationForRuleMs: Long?,
    val thresholdMs: Long,
    val confirmedListenedMs: Long,
    val firstActivityDate: String?,
    val isEffective: Boolean,
    val hasTrialPlayback: Boolean,
    val segments: List<ListeningSegmentSnapshot>,
    val uncertainIntervals: List<ListeningUncertainInterval>,
    val markers: List<ListeningMarker>,
) {
    val isPersistable: Boolean get() = confirmedListenedMs > 0
}

enum class ListeningWriteKind { CHECKPOINT, END }
data class ListeningWrite(val kind: ListeningWriteKind, val snapshot: ListeningEventSnapshot)

/** Writes replace cumulative snapshots; they must never be summed as deltas. */
data class ListeningReduction(
    val currentEvent: ListeningEventSnapshot?,
    val writes: List<ListeningWrite>,
    val diagnostics: List<ListeningDiagnostic>,
)

enum class ListeningSnapshotDecision { INSERT, UPDATE, IGNORE_OLDER, NO_CHANGE, INTEGRITY_CONFLICT }

/** Storage still must perform this comparison atomically in Q07's transaction. */
fun compareListeningSnapshots(
    stored: ListeningEventSnapshot?,
    incoming: ListeningEventSnapshot,
): ListeningSnapshotDecision {
    if (stored == null) return ListeningSnapshotDecision.INSERT
    require(stored.eventId == incoming.eventId) { "Cannot compare different event IDs" }
    if (stored.context != incoming.context || stored.processSessionId != incoming.processSessionId ||
        stored.startedAt != incoming.startedAt || stored.listenRuleVersion != incoming.listenRuleVersion) {
        return ListeningSnapshotDecision.INTEGRITY_CONFLICT
    }
    if (incoming.revision > stored.revision &&
        ((stored.durationForRuleMs != null && stored.durationForRuleMs != incoming.durationForRuleMs) ||
            incoming.confirmedListenedMs < stored.confirmedListenedMs)) {
        return ListeningSnapshotDecision.INTEGRITY_CONFLICT
    }
    return when {
        incoming.revision < stored.revision -> ListeningSnapshotDecision.IGNORE_OLDER
        incoming.revision > stored.revision -> ListeningSnapshotDecision.UPDATE
        incoming == stored -> ListeningSnapshotDecision.NO_CHANGE
        else -> ListeningSnapshotDecision.INTEGRITY_CONFLICT
    }
}
