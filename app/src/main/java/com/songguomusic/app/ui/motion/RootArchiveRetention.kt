package com.songguomusic.app.ui.motion

import android.os.SystemClock
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.ui.components.chrome.SongChromeDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

private val home = SongChromeDestination.Home.ordinal
private val archive = SongChromeDestination.Archive.ordinal
private val settings = SongChromeDestination.Settings.ordinal

internal fun PagerState.exactlySettledPage(): Int? = settledPage.takeIf {
    !isScrollInProgress && currentPage == it && currentPageOffsetFraction == 0f
}

internal fun canStartRootArchiveRetention(from: Int?, to: Int): Boolean = from == archive && to == home

/** Owns one existing native Pager item for one quiet round trip. All calls are on Main. */
internal class RootArchiveRetention(private val scope: CoroutineScope) {
    private class Hold(
        val slot: RootArchiveRetentionSlot,
        val pin: PinnableContainer.PinnedHandle,
        val returnRequest: Int,
        val totalDeadline: Long,
    ) {
        var homeDeadline: Long? = null
        var outboundRequest: Int? = null
        var expiry: Job? = null
    }

    private var slot: RootArchiveRetentionSlot? = null
    private var hold: Hold? = null
    private var sequence = 0

    fun bind(body: RootArchiveRetentionSlot) {
        release()
        slot = body
    }

    fun unbind(body: RootArchiveRetentionSlot) {
        release(body)
        if (slot === body) slot = null
    }

    fun release(body: RootArchiveRetentionSlot) {
        if (hold?.slot === body) release()
    }

    fun release() {
        val current = hold ?: return
        hold = null
        current.expiry?.cancel()
        current.pin.release()
        current.slot.onUnpinned()
    }

    fun accept(owner: String?, pager: PagerState, target: Int, fromDock: Boolean): Int? {
        val from = pager.exactlySettledPage()
        val body = slot?.takeIf { owner != null && it.owner == owner }
        val current = hold
        val now = SystemClock.elapsedRealtime()
        if (current != null) {
            val homeDeadline = current.homeDeadline
            if (fromDock && from == home && (target == archive || target == settings) &&
                body === current.slot && current.slot.canRetain() && current.slot.isSameQuietReplay() &&
                current.outboundRequest == null && homeDeadline != null &&
                now < homeDeadline && now < current.totalDeadline
            ) {
                val request = ++sequence
                current.outboundRequest = request
                schedule(current, current.totalDeadline)
                return request
            }
            release()
        }
        if (!fromDock || body == null || !canStartRootArchiveRetention(from, target) ||
            !body.ordinary() || !body.canRetain()
        ) return null
        val container = body.container ?: return null
        val generation = body.quietReplayGeneration?.invoke() ?: return null
        val request = ++sequence
        val candidate = Hold(body, container.pin(), request, now + 2_000L)
        hold = candidate
        body.replayGeneration = generation
        body.trackPlacement.value = true
        schedule(candidate, candidate.totalDeadline)
        return request
    }

    fun finish(request: Int, settled: Boolean) {
        val current = hold ?: return
        if (current.returnRequest == request) {
            if (!settled || !current.slot.canRetain() || !current.slot.isSameQuietReplay()) {
                release()
                return
            }
            val deadline = minOf(current.totalDeadline, SystemClock.elapsedRealtime() + 1_500L)
            current.homeDeadline = deadline
            schedule(current, deadline)
        } else if (current.outboundRequest == request) {
            release()
        }
    }

    fun placement(body: RootArchiveRetentionSlot, ordinary: Boolean) {
        if (!ordinary) return
        val current = hold
        if (current != null && current.slot === body && current.outboundRequest != null) release()
        body.onOrdinaryPlacement()
    }

    fun replayChanged(body: RootArchiveRetentionSlot) {
        if (hold?.slot === body && !body.isSameQuietReplay()) release()
    }

    private fun schedule(current: Hold, deadline: Long) {
        current.expiry?.cancel()
        current.expiry = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (hold === current) release()
        }
    }
}

internal class RootArchiveRetentionSlot(
    val retention: RootArchiveRetention,
    val owner: String?,
    val container: PinnableContainer?,
    private val pager: PagerState,
    private val lifecycle: Lifecycle,
    private val inputAvailable: () -> Boolean,
) {
    enum class Readiness { Screen, Records, Calendar, Curve }

    private val readiness = mutableMapOf<Readiness, () -> Boolean>()
    val trackPlacement = mutableStateOf(false)
    val offscreen = derivedStateOf(structuralEqualityPolicy()) { trackPlacement.value && !ordinary() }
    private val trimmed = mutableStateOf(false)
    val bodyEpoch = mutableIntStateOf(0)
    val showArchiveBody = derivedStateOf(structuralEqualityPolicy()) { !trimmed.value || ordinary() }
    var quietReplayGeneration: (() -> Long?)? = null
    var replayGeneration: Long? = null
    var parked = false

    fun ordinary(): Boolean {
        val visible = pager.layoutInfo.visiblePagesInfo
        val first = visible.firstOrNull()?.index ?: return false
        val last = visible.lastOrNull()?.index ?: return false
        return archive in (first - RootPagerBeyondViewportPageCount)..(last + RootPagerBeyondViewportPageCount)
    }

    // Keep the Pager slot and its layout observer; retire the expensive composition explicitly.
    fun onUnpinned() {
        if (ordinary()) {
            trackPlacement.value = false
        } else {
            trimmed.value = true
            bodyEpoch.intValue++
        }
    }

    fun onOrdinaryPlacement() {
        if (trimmed.value && ordinary()) {
            trackPlacement.value = false
            trimmed.value = false
        }
    }

    fun register(part: Readiness, check: () -> Boolean) {
        readiness[part] = check
    }

    fun unregister(part: Readiness, check: () -> Boolean) {
        if (readiness[part] === check) {
            readiness.remove(part)
            retention.release(this)
        }
    }

    fun canRetain(): Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        inputAvailable() && Readiness.entries.all { readiness[it]?.invoke() == true }

    fun isSameQuietReplay(): Boolean = replayGeneration?.let { it == quietReplayGeneration?.invoke() } == true
}

internal val LocalRootArchiveRetentionSlot = staticCompositionLocalOf<RootArchiveRetentionSlot?> { null }

@Composable
internal fun RegisterRootArchiveReadiness(part: RootArchiveRetentionSlot.Readiness, check: () -> Boolean) {
    val slot = LocalRootArchiveRetentionSlot.current ?: return
    val latest = rememberUpdatedState(check)
    DisposableEffect(slot, part) {
        val registered = { latest.value() }
        slot.register(part, registered)
        onDispose { slot.unregister(part, registered) }
    }
}

@Composable
internal fun rememberRootArchiveRetentionSlot(
    retention: RootArchiveRetention,
    pager: PagerState,
    owner: String?,
    enabled: Boolean,
    currentInput: () -> Boolean,
): RootArchiveRetentionSlot {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentAllowed = rememberUpdatedState { enabled && currentInput() }
    val container = LocalPinnableContainer.current
    val body = remember(retention, pager, owner, lifecycle, container) {
        RootArchiveRetentionSlot(retention, owner, container, pager, lifecycle) { currentAllowed.value() }
    }
    DisposableEffect(body, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
                event == Lifecycle.Event.ON_DESTROY
            ) retention.release(body)
        }
        retention.bind(body)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            retention.unbind(body)
        }
    }
    LaunchedEffect(body) {
        snapshotFlow { body.ordinary() }.collect { retention.placement(body, it) }
    }
    LaunchedEffect(body) {
        snapshotFlow { !body.trackPlacement.value || body.canRetain() }.collect {
            if (!it) retention.release(body)
        }
    }
    LaunchedEffect(body, enabled) {
        if (!enabled) retention.release(body)
    }
    return body
}
