package com.os4.musiccover.quicktools

import com.os4.musiccover.quicktools.QuickToolsPhysics.CHILD_INDEX_NONE
import com.os4.musiccover.quicktools.QuickToolsPhysics.DragState
import kotlin.math.hypot

/**
 * Pure JVM gesture and panel state machine mirroring HarmonyOS QuickToolsPersist + QuickToolsModel.
 *
 * Key feel invariants:
 * - Short tap on anchor bounces and does NOT open (unless persistent flashlight is ON, which toggles off).
 * - Long press (300ms) opens with LONG_PRESS haptic and resets anchor press bounce immediately.
 * - Dragging past touch slop opens immediately with NO haptic; HIT_TICK fires strictly on NO_HIT/NEAR -> HIT edge.
 * - Releasing outside HIT (including after long press or past 270dp) keeps the panel OPEN_IDLE.
 */
class QuickToolsStateMachine(
    private val callbacks: Callbacks,
    initialSlotCount: Int = QuickToolsConfig.MAX_SLOTS,
) {
    enum class Mode { CLOSED, PRESSED, OPEN_DRAGGING, OPEN_IDLE, OPEN_CHILD_PRESS }

    enum class HapticType { LONG_PRESS, HIT_TICK }

    interface Callbacks {
        fun onHaptic(type: HapticType)
        fun onAnchorPress(pressed: Boolean)
        fun onPanelOpenChanged(open: Boolean, immediate: Boolean)
        fun onDragStateChanged(index: Int, state: DragState, distanceDp: Float)
        fun onChildPress(index: Int, pressed: Boolean)
        fun onExecuteSlot(index: Int)
        fun onDisabledSlot(index: Int)
        fun onTogglePersistentFlashOff()
    }

    var mode: Mode = Mode.CLOSED
        private set

    var slotCount: Int = initialSlotCount.coerceIn(QuickToolsConfig.MIN_SLOTS, QuickToolsConfig.MAX_SLOTS)
        set(value) {
            field = value.coerceIn(QuickToolsConfig.MIN_SLOTS, QuickToolsConfig.MAX_SLOTS)
            boundaries = QuickToolsPhysics.dragHotZonesDeg(field)
        }

    var curHitIndex: Int = CHILD_INDEX_NONE
        private set

    var curDragState: DragState = DragState.NO_HIT
        private set

    var pressedChildIndex: Int = CHILD_INDEX_NONE
        private set

    private var boundaries: FloatArray = QuickToolsPhysics.dragHotZonesDeg(slotCount)
    private var downXDp = 0f
    private var downYDp = 0f

    val isOpen: Boolean
        get() = mode == Mode.OPEN_DRAGGING || mode == Mode.OPEN_IDLE || mode == Mode.OPEN_CHILD_PRESS

    /** Finger landed on the bottom-left anchor circle while CLOSED. */
    fun onAnchorDown(xDp: Float, yDp: Float) {
        if (mode != Mode.CLOSED) return
        downXDp = xDp
        downYDp = yDp
        mode = Mode.PRESSED
        callbacks.onAnchorPress(true)
    }

    /** 300ms long-press timer fired while finger stayed pressed on anchor. */
    fun onLongPressTimeout() {
        if (mode != Mode.PRESSED) return
        mode = Mode.OPEN_IDLE
        callbacks.onAnchorPress(false)
        callbacks.onPanelOpenChanged(open = true, immediate = false)
        callbacks.onHaptic(HapticType.LONG_PRESS)
    }

    /**
     * Finger moved during PRESSED / OPEN_DRAGGING / OPEN_IDLE (after long press).
     * [originXDp]/[originYDp] is the anchor center in dp; [isRtl] mirrors the horizontal axis.
     * [touchSlopDp] triggers drag-out from PRESSED or starts dragging after a long press.
     */
    fun onMove(
        xDp: Float,
        yDp: Float,
        originXDp: Float,
        originYDp: Float,
        touchSlopDp: Float,
        isRtl: Boolean,
        isSlotDisabled: (Int) -> Boolean = { false },
    ) {
        when (mode) {
            Mode.PRESSED -> {
                val moved = hypot(xDp - downXDp, yDp - downYDp)
                if (moved <= touchSlopDp) return
                mode = Mode.OPEN_DRAGGING
                callbacks.onAnchorPress(false)
                callbacks.onPanelOpenChanged(open = true, immediate = false)
                updateDrag(xDp, yDp, originXDp, originYDp, isRtl, isSlotDisabled)
            }
            Mode.OPEN_IDLE -> {
                // User held past 300ms and now starts dragging without lifting.
                val moved = hypot(xDp - downXDp, yDp - downYDp)
                if (moved <= touchSlopDp) return
                mode = Mode.OPEN_DRAGGING
                updateDrag(xDp, yDp, originXDp, originYDp, isRtl, isSlotDisabled)
            }
            Mode.OPEN_DRAGGING -> {
                updateDrag(xDp, yDp, originXDp, originYDp, isRtl, isSlotDisabled)
            }
            else -> Unit
        }
    }

    private fun updateDrag(
        xDp: Float,
        yDp: Float,
        originXDp: Float,
        originYDp: Float,
        isRtl: Boolean,
        isSlotDisabled: (Int) -> Boolean,
    ) {
        val dx = if (isRtl) originXDp - xDp else xDp - originXDp
        val dy = originYDp - yDp // positive UP
        val distance = hypot(dx, dy)
        val nextIndex = QuickToolsPhysics.getHitComponent(dx, dy, distance, boundaries, slotCount)
        if (nextIndex != curHitIndex) {
            if (curHitIndex != CHILD_INDEX_NONE) {
                callbacks.onDragStateChanged(curHitIndex, DragState.NO_HIT, 0f)
            }
            curHitIndex = nextIndex
            curDragState = DragState.NO_HIT
        }
        if (curHitIndex == CHILD_INDEX_NONE) {
            curDragState = DragState.NO_HIT
            return
        }
        val nextState = QuickToolsPhysics.dragState(distance)
        val prevState = curDragState
        curDragState = nextState
        callbacks.onDragStateChanged(curHitIndex, nextState, distance)
        if (prevState != DragState.HIT && nextState == DragState.HIT && !isSlotDisabled(curHitIndex)) {
            callbacks.onHaptic(HapticType.HIT_TICK)
        }
    }

    /**
     * Finger lifted for a gesture that started on the anchor.
     * [persistentFlashActive] is true when the flashlight is currently ON and persistent anchor
     * mode is enabled.
     */
    fun onUp(persistentFlashActive: Boolean, isSlotDisabled: (Int) -> Boolean = { false }) {
        when (mode) {
            Mode.PRESSED -> {
                mode = Mode.CLOSED
                callbacks.onAnchorPress(false)
                if (persistentFlashActive) {
                    callbacks.onTogglePersistentFlashOff()
                    callbacks.onHaptic(HapticType.HIT_TICK)
                }
            }
            Mode.OPEN_DRAGGING -> {
                val hitIdx = curHitIndex
                val hitState = curDragState
                resetDrag()
                if (hitIdx != CHILD_INDEX_NONE && hitState == DragState.HIT) {
                    if (isSlotDisabled(hitIdx)) {
                        callbacks.onDisabledSlot(hitIdx)
                        // Keep panel open on disabled tap? Mirror HarmonyOS flash low battery:
                        // close after showing toast for slide-release, or stay safe and close.
                        mode = Mode.CLOSED
                        callbacks.onPanelOpenChanged(open = false, immediate = false)
                    } else {
                        mode = Mode.CLOSED
                        callbacks.onExecuteSlot(hitIdx)
                        callbacks.onPanelOpenChanged(open = false, immediate = false)
                    }
                } else {
                    // Auto-dismiss when releasing outside any HIT slot.
                    mode = Mode.CLOSED
                    callbacks.onPanelOpenChanged(open = false, immediate = false)
                }
            }
            Mode.OPEN_IDLE -> {
                // Released after a 300ms long press without selecting a slot: auto-dismiss.
                mode = Mode.CLOSED
                callbacks.onPanelOpenChanged(open = false, immediate = false)
            }
            else -> Unit
        }
    }

    /** Finger landed while panel is resting in OPEN_IDLE: hit-tested against child circles. */
    fun onOpenDown(childIndex: Int) {
        if (mode != Mode.OPEN_IDLE) return
        if (childIndex in 0 until slotCount) {
            pressedChildIndex = childIndex
            mode = Mode.OPEN_CHILD_PRESS
            callbacks.onChildPress(childIndex, true)
        }
    }

    /** Finger moved while pressing a child circle in OPEN_CHILD_PRESS. */
    fun onOpenMove(insidePressedChild: Boolean) {
        if (mode != Mode.OPEN_CHILD_PRESS) return
        if (!insidePressedChild) {
            val idx = pressedChildIndex
            pressedChildIndex = CHILD_INDEX_NONE
            mode = Mode.OPEN_IDLE
            if (idx != CHILD_INDEX_NONE) callbacks.onChildPress(idx, false)
        }
    }

    /** Finger lifted in OPEN_IDLE or OPEN_CHILD_PRESS. */
    fun onOpenUp(childIndex: Int, isSlotDisabled: (Int) -> Boolean = { false }) {
        when (mode) {
            Mode.OPEN_CHILD_PRESS -> {
                val idx = pressedChildIndex
                pressedChildIndex = CHILD_INDEX_NONE
                if (idx != CHILD_INDEX_NONE) callbacks.onChildPress(idx, false)
                if (idx != CHILD_INDEX_NONE && childIndex == idx) {
                    if (isSlotDisabled(idx)) {
                        mode = Mode.OPEN_IDLE
                        callbacks.onDisabledSlot(idx)
                    } else {
                        mode = Mode.CLOSED
                        callbacks.onExecuteSlot(idx)
                        callbacks.onPanelOpenChanged(open = false, immediate = false)
                    }
                } else {
                    mode = Mode.OPEN_IDLE
                }
            }
            Mode.OPEN_IDLE -> {
                // Tapping blank blurred backdrop dismisses the panel.
                if (childIndex == CHILD_INDEX_NONE) {
                    mode = Mode.CLOSED
                    callbacks.onPanelOpenChanged(open = false, immediate = false)
                }
            }
            else -> Unit
        }
    }

    /** Gesture cancelled by the OS (ACTION_CANCEL). */
    fun onCancel() {
        when (mode) {
            Mode.PRESSED -> {
                mode = Mode.CLOSED
                callbacks.onAnchorPress(false)
            }
            Mode.OPEN_DRAGGING -> {
                resetDrag()
                mode = Mode.OPEN_IDLE
            }
            Mode.OPEN_CHILD_PRESS -> {
                val idx = pressedChildIndex
                pressedChildIndex = CHILD_INDEX_NONE
                if (idx != CHILD_INDEX_NONE) callbacks.onChildPress(idx, false)
                mode = Mode.OPEN_IDLE
            }
            else -> Unit
        }
    }

    /** Forced abort on screen off / AOD / unlock / bouncer / control center / editor / disable. */
    fun abort(immediate: Boolean = true) {
        val wasOpen = isOpen
        val wasAnchorPressed = mode == Mode.PRESSED
        val wasChildPressed = pressedChildIndex
        resetDrag()
        pressedChildIndex = CHILD_INDEX_NONE
        mode = Mode.CLOSED
        if (wasAnchorPressed) callbacks.onAnchorPress(false)
        if (wasChildPressed != CHILD_INDEX_NONE) callbacks.onChildPress(wasChildPressed, false)
        if (wasOpen || immediate) callbacks.onPanelOpenChanged(open = false, immediate = immediate)
    }

    private fun resetDrag() {
        if (curHitIndex != CHILD_INDEX_NONE) {
            callbacks.onDragStateChanged(curHitIndex, DragState.NO_HIT, 0f)
        }
        curHitIndex = CHILD_INDEX_NONE
        curDragState = DragState.NO_HIT
    }
}
