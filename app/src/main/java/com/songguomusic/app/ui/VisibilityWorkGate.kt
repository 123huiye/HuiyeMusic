package com.songguomusic.app.ui

/**
 * Queues only the latest need for each kind of off-screen work. Composition is not visibility:
 * adjacent pager pages can restore local state without starting their network refreshes.
 * This gate is owned by a ViewModel and called on its main dispatcher.
 */
internal class VisibilityWorkGate<Work> {
    private var eligible: (Work) -> Boolean = { false }
    private val pending = linkedSetOf<Work>()

    fun request(work: Work): Set<Work> = if (eligible(work)) {
        pending -= work
        setOf(work)
    } else {
        defer(work)
        emptySet()
    }

    fun defer(work: Work) {
        pending += work
    }

    fun setActive(value: Boolean): Set<Work> = setEligibility { value }

    fun setEligibility(canRun: (Work) -> Boolean): Set<Work> {
        eligible = canRun
        val ready = pending.filterTo(linkedSetOf(), canRun)
        pending.removeAll(ready)
        return ready
    }

    fun cancel(work: Work) {
        pending -= work
    }
}

/** Starts preparing the neighboring page as soon as a swipe begins, not after it settles. */
internal fun isPagerPageExposed(
    page: Int,
    currentPage: Int,
    targetPage: Int,
    currentPageOffsetFraction: Float,
): Boolean = page == currentPage || page == targetPage ||
    kotlin.math.abs(currentPage + currentPageOffsetFraction - page) < 1f
