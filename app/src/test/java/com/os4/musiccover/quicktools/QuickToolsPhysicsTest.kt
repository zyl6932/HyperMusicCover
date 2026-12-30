package com.os4.musiccover.quicktools

import com.os4.musiccover.quicktools.QuickToolsPhysics.DampedSpring
import com.os4.musiccover.quicktools.QuickToolsPhysics.DragState
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickToolsPhysicsTest {

    @Test
    fun universalAndClickDownSpringsMatchExpectedOvershootAndSettle() {
        val universal = DampedSpring.universal(0f)
        universal.animateTo(1f)
        var maxU = 0f
        var settledU = false
        for (i in 0 until 240) {
            settledU = universal.step(8_333_333L)
            if (universal.value > maxU) maxU = universal.value
            if (settledU) break
        }
        val overshootU = (maxU - 1f) * 100f
        assertTrue("universal overshoot=$overshootU%", abs(overshootU - 2.17f) < 0.5f)
        assertTrue(settledU)
        assertEquals(1f, universal.value, 0.0001f)

        val click = DampedSpring.clickDown(1f)
        click.animateTo(1.3f)
        var maxC = 1f
        var settledC = false
        for (i in 0 until 240) {
            settledC = click.step(8_333_333L)
            if (click.value > maxC) maxC = click.value
            if (settledC) break
        }
        val overshootC = (maxC - 1.3f) / 0.3f * 100f
        assertTrue("clickDown overshoot=$overshootC%", abs(overshootC - 4.00f) < 0.5f)
        assertTrue(settledC)
        assertEquals(1.3f, click.value, 0.0001f)
    }

    @Test
    fun springRetargetKeepsPositionAndVelocityContinuous() {
        val s = DampedSpring.universal(0f)
        s.animateTo(100f)
        for (i in 0 until 10) s.step(8_333_333L)
        val posBefore = s.value
        val velBefore = s.velocity
        assertTrue(posBefore > 10f && posBefore < 95f)
        assertTrue(velBefore > 0f)
        s.animateTo(0f)
        assertEquals(posBefore, s.value, 0f)
        assertEquals(velBefore, s.velocity, 0f)
        var settled = false
        for (i in 0 until 240) {
            settled = s.step(8_333_333L, posEps = 0.05f, velEps = 0.5f)
            if (settled) break
        }
        assertTrue(settled)
        assertEquals(0f, s.value, 0.001f)
    }

    @Test
    fun polarCoordinatesForOneToFourSlots() {
        assertEquals(45f, QuickToolsPhysics.sideAngleDeg(1), 0.001f)
        assertEquals(20f, QuickToolsPhysics.sideAngleDeg(2), 0.001f)
        assertEquals(8f, QuickToolsPhysics.sideAngleDeg(3), 0.001f)
        assertEquals(0f, QuickToolsPhysics.sideAngleDeg(4), 0.001f)

        val p0 = QuickToolsPhysics.calculateMarginDp(4, 0)
        val p1 = QuickToolsPhysics.calculateMarginDp(4, 1)
        val p2 = QuickToolsPhysics.calculateMarginDp(4, 2)
        val p3 = QuickToolsPhysics.calculateMarginDp(4, 3)
        assertEquals(0f, p0.first, 0.05f); assertEquals(174f, p0.second, 0.05f)
        assertEquals(87f, p1.first, 0.05f); assertEquals(150.69f, p1.second, 0.05f)
        assertEquals(150.69f, p2.first, 0.05f); assertEquals(87f, p2.second, 0.05f)
        assertEquals(174f, p3.first, 0.05f); assertEquals(0f, p3.second, 0.05f)

        val p1Rtl = QuickToolsPhysics.calculateMarginDp(4, 1, isRtl = true)
        assertEquals(-87f, p1Rtl.first, 0.05f)
        assertEquals(150.69f, p1Rtl.second, 0.05f)

        val single = QuickToolsPhysics.calculateMarginDp(1, 0)
        assertEquals(single.first, single.second, 0.05f)
        assertEquals(174f, hypot(single.first, single.second), 0.05f)
    }

    @Test
    fun sectorBoundariesQuadrantClampingAndDeadzone() {
        val b = QuickToolsPhysics.dragHotZonesDeg(4)
        assertEquals(3, b.size)
        assertEquals(15f, b[0], 0.01f)
        assertEquals(45f, b[1], 0.01f)
        assertEquals(75f, b[2], 0.01f)

        // Deadzone (< 24dp)
        assertEquals(-1, QuickToolsPhysics.getHitComponent(10f, 10f, 14.1f, b, 4))

        // First quadrant sectors
        fun at(deg: Double, r: Float = 150f): Int {
            val rad = Math.toRadians(deg)
            val dx = (r * kotlin.math.sin(rad)).toFloat()
            val dy = (r * kotlin.math.cos(rad)).toFloat()
            return QuickToolsPhysics.getHitComponent(dx, dy, r, b, 4)
        }
        assertEquals(0, at(5.0))
        assertEquals(0, at(14.9))
        assertEquals(1, at(15.1))
        assertEquals(1, at(44.9))
        assertEquals(2, at(45.1))
        assertEquals(2, at(74.9))
        assertEquals(3, at(75.1))
        assertEquals(3, at(89.0))

        // Quadrant clamping
        assertEquals(0, QuickToolsPhysics.getHitComponent(-40f, 100f, hypot(40f, 100f), b, 4))
        assertEquals(3, QuickToolsPhysics.getHitComponent(100f, -40f, hypot(100f, 40f), b, 4))
        assertEquals(-1, QuickToolsPhysics.getHitComponent(-40f, -40f, hypot(40f, 40f), b, 4))
    }

    @Test
    fun radialDragBandsAndNearCurveUseOriginFormula() {
        assertEquals(DragState.NO_HIT, QuickToolsPhysics.dragState(23.9f))
        assertEquals(DragState.NEAR, QuickToolsPhysics.dragState(24f))
        assertEquals(DragState.NEAR, QuickToolsPhysics.dragState(105.9f))
        assertEquals(DragState.HIT, QuickToolsPhysics.dragState(106f))
        assertEquals(DragState.HIT, QuickToolsPhysics.dragState(269.9f))
        assertEquals(DragState.NO_HIT, QuickToolsPhysics.dragState(270f))

        // Right past 24dp deadzone: molecular ratio is 24 / 106 (not 0), so scale > 1.01
        val s24 = QuickToolsPhysics.nearDragScale(24f)
        assertTrue("expected initial jump > 1.01, got $s24", s24 > 1.01f && s24 < 1.3f)
        assertEquals(1.3f, QuickToolsPhysics.nearDragScale(106f), 0.001f)
        assertEquals(1.4f, QuickToolsPhysics.dragScale(150f), 0.001f)
        assertEquals(1.0f, QuickToolsPhysics.dragScale(275f), 0.001f)
    }

    @Test
    fun staggerDelaysAndClosedScales() {
        assertEquals(listOf(0L, 17L, 34L, 51L), (0..3).map { QuickToolsPhysics.staggerDelayMs(4, true, it) })
        assertEquals(listOf(51L, 34L, 17L, 0L), (0..3).map { QuickToolsPhysics.staggerDelayMs(4, false, it) })
        assertEquals(1f, QuickToolsPhysics.closedChildScale(0), 0.0001f)
        assertEquals(0.5f, QuickToolsPhysics.closedChildScale(1), 0.0001f)
        assertEquals(0.5f, QuickToolsPhysics.closedChildScale(3), 0.0001f)
    }

    @Test
    fun timedTweenRespectsDelay() {
        val tw = QuickToolsPhysics.TimedTween(200L, QuickToolsPhysics.ICON_CURVE, 0f)
        tw.animateTo(1f, delayMs = 51L)
        assertFalse(tw.step(50_000_000L))
        assertEquals(0f, tw.value, 0.0001f)
        assertFalse(tw.step(101_000_000L))
        assertEquals(QuickToolsPhysics.ICON_CURVE.eval(0.5f), tw.value, 0.001f)
        assertTrue(tw.step(150_000_000L))
        assertEquals(1f, tw.value, 0.0001f)
    }
}
