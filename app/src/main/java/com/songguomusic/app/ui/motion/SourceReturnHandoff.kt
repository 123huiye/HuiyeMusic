package com.songguomusic.app.ui.motion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/** Main-thread draw acknowledgements; cleanup belongs to the exact request, not only its token. */
internal class VisibleSourceDrawRequests {
    private val requests = linkedMapOf<Any, CompletableDeferred<Unit>>()

    fun begin(token: Any): CompletableDeferred<Unit> =
        CompletableDeferred<Unit>().also { requests[token] = it }

    fun cancel(token: Any, expected: CompletableDeferred<Unit>? = null) {
        if (expected == null) {
            requests.remove(token)?.cancel()
        } else {
            // A previous return's finally may run after the same token has
            // registered a new return. It must not remove or cancel that new ack.
            if (requests[token] === expected) requests.remove(token)
            expected.cancel()
        }
    }

    fun acknowledge() {
        if (requests.isEmpty()) return
        val painted = requests.values.toList()
        // Completion callbacks may register the next request synchronously.
        // Clear only the old batch before invoking any such callback.
        requests.clear()
        painted.forEach { it.complete(Unit) }
    }
}

/** A source acknowledges an actual visible draw, or reports another owner / a detached source. */
internal data class SourceReturnReceipt(
    val painted: Deferred<Unit>?,
    val cancel: () -> Unit = {},
)

/**
 * The departing surface yields its entire paint (including its shadow) in the
 * same snapshot which restores the source. Disposal follows the source's real
 * draw acknowledgement, with a finite fallback if that source cannot draw.
 * There is no animation clock or background loop owned by this handoff.
 */
internal class SourceReturnHandoff(
    private val awaitFrame: suspend () -> Unit = { withFrameNanos { } },
) {
    private class Binding(
        val token: Any,
        val release: () -> SourceReturnReceipt,
        val conceal: () -> Unit,
    )

    private class Pending(
        val generation: Long,
        val binding: Binding,
        val receipt: SourceReturnReceipt,
        val complete: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    var sourceOwnsPixels by mutableStateOf(false)
        private set

    private var generation = 0L
    private var binding: Binding? = null
    private var pending: Pending? = null

    /** Install callbacks for one consumer; initial consumer registration stays with the adapter. */
    fun bind(token: Any, release: () -> SourceReturnReceipt, conceal: () -> Unit) {
        if (binding?.token !== token) {
            generation++
            Snapshot.withMutableSnapshot { sourceOwnsPixels = false }
        }
        binding = Binding(token, release, conceal)
    }

    /** A disposed, older binding must not disconnect its replacement. */
    fun unbind(token: Any) {
        if (binding?.token !== token) return
        generation++
        binding = null
    }

    /** A reversal takes back the current pixels without an old return overwriting its state. */
    fun reclaim() {
        generation++
        val owner = binding
        Snapshot.withMutableSnapshot {
            sourceOwnsPixels = false
            owner?.conceal?.invoke()
        }
    }

    suspend fun handBack() {
        val owner = binding ?: return
        val currentGeneration = generation
        val inFlight = pending
        if (inFlight != null && inFlight.generation == currentGeneration &&
            inFlight.binding.token === owner.token) {
            // All callers wait for the same visible-source boundary. Returning
            // early here could let a second close dispose the still-needed source.
            inFlight.complete.await()
            return
        }
        if (sourceOwnsPixels) return

        val receipt = Snapshot.withMutableSnapshot {
            sourceOwnsPixels = true
            owner.release()
        }
        val returning = Pending(currentGeneration, owner, receipt)
        pending = returning
        fun ownsReturn(): Boolean = generation == currentGeneration && binding?.token === owner.token

        try {
            val painted = receipt.painted
            if (painted == null) {
                // Another consumer already owns the source, or it is detached.
                // One frame lets the same-snapshot ownership update pass through.
                if (ownsReturn()) awaitFrame()
            } else {
                var frames = 0
                while (ownsReturn() && !painted.isCompleted && frames < 3) {
                    awaitFrame()
                    frames++
                }
                // CPU drawing is not presentation. Keep the restored source for
                // one following frame before the departing composition disposes.
                if (ownsReturn()) awaitFrame()
            }
        } finally {
            try {
                receipt.cancel()
            } finally {
                if (pending === returning) pending = null
                returning.complete.complete(Unit)
            }
        }
    }
}
