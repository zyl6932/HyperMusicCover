package com.os4.musiccover.quicktools

import com.os4.musiccover.quicktools.QuickToolsPhysics.DragState
import com.os4.musiccover.quicktools.QuickToolsStateMachine.HapticType
import com.os4.musiccover.quicktools.QuickToolsStateMachine.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickToolsStateMachineTest {

    private class Recorder : QuickToolsStateMachine.Callbacks {
        val haptics = mutableListOf<HapticType>()
        val executed = mutableListOf<Int>()
        val disabled = mutableListOf<Int>()
        val dragEvents = mutableListOf<Triple<Int, DragState, Float>>()
        var openChanges = mutableListOf<Pair<Boolean, Boolean>>()
        var anchorPress = false
        var childPressed = -1
        var toggledFlashOff = 0

        override fun onHaptic(type: HapticType) { haptics += type }
        override fun onAnchorPress(pressed: Boolean) { anchorPress = pressed }
        override fun onPanelOpenChanged(open: Boolean, immediate: Boolean) { openChanges += open to immediate }
        override fun onDragStateChanged(index: Int, state: DragState, distanceDp: Float) {
            dragEvents += Triple(index, state, distanceDp)
        }
        override fun onChildPress(index: Int, pressed: Boolean) { childPressed = if (pressed) index else -1 }
        override fun onExecuteSlot(index: Int) { executed += index }
        override fun onDisabledSlot(index: Int) { disabled += index }
        override fun onTogglePersistentFlashOff() { toggledFlashOff++ }
    }

    @Test
    fun shortTapDoesNotOpenUnlessPersistentFlashIsOn() {
        val r = Recorder()
        val sm = QuickToolsStateMachine(r)
        sm.onAnchorDown(0f, 0f)
        assertTrue(r.anchorPress)
        assertEquals(Mode.PRESSED, sm.mode)
        sm.onUp(persistentFlashActive = false)
        assertFalse(r.anchorPress)
        assertEquals(Mode.CLOSED, sm.mode)
        assertTrue(r.openChanges.isEmpty())
        assertEquals(0, r.toggledFlashOff)

        sm.onAnchorDown(0f, 0f)
        sm.onUp(persistentFlashActive = true)
        assertEquals(1, r.toggledFlashOff)
        assertEquals(listOf(HapticType.HIT_TICK), r.haptics)
        assertEquals(Mode.CLOSED, sm.mode)
    }

    @Test
    fun longPressOpensAutoDismissesOnReleaseAndTapHandlersStillWork() {
        val r = Recorder()
        val sm = QuickToolsStateMachine(r)
        sm.onAnchorDown(0f, 0f)
        sm.onLongPressTimeout()
        assertEquals(Mode.OPEN_IDLE, sm.mode)
        assertFalse(r.anchorPress)
        assertEquals(listOf(HapticType.LONG_PRESS), r.haptics)
        assertEquals(listOf(true to false), r.openChanges)

        // Release after long press without selecting a slot auto-dismisses
        sm.onUp(persistentFlashActive = false)
        assertEquals(Mode.CLOSED, sm.mode)
        assertEquals(false to false, r.openChanges.last())

        // Direct tap handlers still work while panel is in OPEN_IDLE (e.g. via probe open)
        sm.onAnchorDown(0f, 0f)
        sm.onLongPressTimeout()
        sm.onOpenDown(2)
        assertEquals(Mode.OPEN_CHILD_PRESS, sm.mode)
        assertEquals(2, r.childPressed)
        sm.onOpenUp(2)
        assertEquals(Mode.CLOSED, sm.mode)
        assertEquals(listOf(2), r.executed)

        // Reopen and tap blank backdrop to close
        sm.onAnchorDown(0f, 0f)
        sm.onLongPressTimeout()
        sm.onOpenUp(-1)
        assertEquals(Mode.CLOSED, sm.mode)
    }

    @Test
    fun dragOutSectorHapticsAreEdgeTriggeredAndReleaseOutsideHitAutoDismisses() {
        val r = Recorder()
        val sm = QuickToolsStateMachine(r)
        val ox = 40f
        val oy = 800f
        sm.onAnchorDown(ox, oy)
        // Drag straight up into NEAR (50dp): opens with NO haptic
        sm.onMove(ox + 2f, oy - 50f, ox, oy, touchSlopDp = 5f, isRtl = false)
        assertEquals(Mode.OPEN_DRAGGING, sm.mode)
        assertTrue(r.haptics.isEmpty())
        assertEquals(0, sm.curHitIndex)
        assertEquals(DragState.NEAR, sm.curDragState)

        // Move into HIT (160dp): fires HIT_TICK exactly once
        sm.onMove(ox + 5f, oy - 160f, ox, oy, touchSlopDp = 5f, isRtl = false)
        assertEquals(DragState.HIT, sm.curDragState)
        assertEquals(listOf(HapticType.HIT_TICK), r.haptics)

        // Small move within same HIT sector: NO extra haptic
        sm.onMove(ox + 8f, oy - 170f, ox, oy, touchSlopDp = 5f, isRtl = false)
        assertEquals(1, r.haptics.size)

        // Cross into sector 1 (30°, r = 174dp): old sector reset first, then new HIT fires tick
        r.dragEvents.clear()
        sm.onMove(ox + 87f, oy - 150.69f, ox, oy, touchSlopDp = 5f, isRtl = false)
        assertEquals(1, sm.curHitIndex)
        assertEquals(0, r.dragEvents[0].first)
        assertEquals(DragState.NO_HIT, r.dragEvents[0].second)
        assertEquals(1, r.dragEvents[1].first)
        assertEquals(DragState.HIT, r.dragEvents[1].second)
        assertEquals(2, r.haptics.size)

        // Drag far out (>= 270dp) -> NO_HIT, release auto-dismisses
        sm.onMove(ox + 150f, oy - 260f, ox, oy, touchSlopDp = 5f, isRtl = false)
        assertEquals(DragState.NO_HIT, sm.curDragState)
        sm.onUp(persistentFlashActive = false)
        assertEquals(Mode.CLOSED, sm.mode)
        assertEquals(false to false, r.openChanges.last())
        assertTrue(r.executed.isEmpty())
    }

    @Test
    fun dragReleaseOnHitExecutesSlotAndAbortResetsEverything() {
        val r = Recorder()
        val sm = QuickToolsStateMachine(r)
        sm.onAnchorDown(0f, 500f)
        sm.onMove(174f, 500f - 10f, 0f, 500f, touchSlopDp = 5f, isRtl = false)
        assertEquals(3, sm.curHitIndex)
        assertEquals(DragState.HIT, sm.curDragState)
        sm.onUp(persistentFlashActive = false)
        assertEquals(Mode.CLOSED, sm.mode)
        assertEquals(listOf(3), r.executed)

        // Abort while dragging clears everything immediately
        sm.onAnchorDown(0f, 500f)
        sm.onMove(0f, 350f, 0f, 500f, touchSlopDp = 5f, isRtl = false)
        sm.abort(immediate = true)
        assertEquals(Mode.CLOSED, sm.mode)
        assertEquals(-1, sm.curHitIndex)
        assertEquals(DragState.NO_HIT, sm.curDragState)
        assertEquals(false to true, r.openChanges.last())
    }
}
