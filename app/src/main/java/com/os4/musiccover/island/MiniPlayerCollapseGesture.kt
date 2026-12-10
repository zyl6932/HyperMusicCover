package com.os4.musiccover.island
import kotlin.math.abs

/**
 * A pull down that folds a card back into the row of islands, told apart from a scroll of the
 * lock screen's list. Only a gesture that starts with the list at its top can become the pull;
 * one that scrolls first stays the list's until the finger lifts, even when it comes back up to
 * the top on the way (#12: reading back up a list opened out of the stack island folded it).
 *
 * Adapted from TakeKazeX's PR #15.
 */
internal class MiniPlayerCollapseGesture {
    var armed = false
        private set

    fun start(eligible: Boolean) { armed = eligible }

    /** True on the one move that turns the gesture into the pull. */
    fun move(dx: Float, dy: Float, slop: Float, atTop: Boolean): Boolean {
        if (!armed) return false
        if (!atTop || dy < -slop || abs(dx) > slop && abs(dx) >= abs(dy)) {
            armed = false
            return false
        }
        if (dy > slop && dy > abs(dx) * 1.2f) {
            armed = false
            return true
        }
        return false
    }

    fun reset() { armed = false }

    companion object {
        /**
         * The list at its top: its own scroll no further than where the lock screen rests it.
         * HyperOS lays a stack opened out as a LIST below the clock with a positive scroll
         * before anyone has scrolled it. Unread either way, it counts as the top - the pull
         * goes on working as it did before the list was asked, on a build that names these
         * differently.
         */
        fun atListTop(scrollY: Int?, restingScrollY: Float?): Boolean =
            scrollY == null || restingScrollY == null || !restingScrollY.isFinite() ||
                scrollY <= restingScrollY.coerceAtLeast(0f) + 1f
    }
}

/** The OEM fallback must respect the same whole-gesture ownership as CardTouch, including gaps. */
internal class SpreadListGesture {
    private val classifier = MiniPlayerCollapseGesture()
    private var fingerDown = false
    private var tracking = false
    private var claimed = false
    private var moved = false
    var canFold: Boolean = false
        private set
    val blocksOemFold: Boolean get() = tracking && !canFold

    fun down(atTop: Boolean) {
        fingerDown = true
        tracking = true
        claimed = false
        moved = false
        canFold = false
        classifier.start(atTop)
    }

    fun move(dx: Float, dy: Float, slop: Float, atTop: Boolean) {
        if (!fingerDown || claimed || canFold) return
        moved = moved || abs(dx) > slop || abs(dy) > slop
        canFold = classifier.move(dx, dy, slop, atTop)
    }

    fun end(cancelled: Boolean) {
        fingerDown = false
        if (cancelled) canFold = false
        // A tap has no scroll or fling to carry past UP.
        tracking = tracking && (moved || claimed)
        classifier.reset()
    }

    fun releaseIfIdle(oemMoving: () -> Boolean) {
        if (tracking && !fingerDown && !oemMoving()) {
            tracking = false
            canFold = false
        }
    }

    fun claim() {
        // CardTouch owns the decision from here, including any residual OEM overscroll.
        claimed = true
        canFold = false
        classifier.reset()
    }
}
