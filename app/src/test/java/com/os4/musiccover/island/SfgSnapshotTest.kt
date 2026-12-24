package com.os4.musiccover.island

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SfgSnapshotTest {
    @Test fun aLateNotificationCannotChangeTheIslandsGlassAfterWake() {
        val base = FloatArray(42) { it + 0.5f }
        val sfg = SfgSnapshot(3, true, "island", lockBrightness = 0.8f, aodBrightness = -1f,
            autoDarken = 0.2f, tint = 0x12345678, strength = 0.6f)
        val locked = FloatArray(42)
        val frame = FloatArray(42)
        sfg.tuneInto(base, locked, 0f, true)
        var depth = 1f
        for (button in listOf(1f, 0.7f, 0.5f, 0.2f, 0f, 0.8f, 0f)) {
            depth = islandDoze(depth, false, button, 1f)
            sfg.tuneInto(base, frame, depth, true)
            for (i in frame.indices) if (i != 34) assertEquals(locked[i], frame[i], 0f)
            if (depth == 0f) assertArrayEquals(locked, frame, 0f)
        }
        assertArrayEquals(locked, frame, 0f)
    }

    @Test fun islandsReachLockScreenWithTheButtonsEvenWhenNotificationsSettleLate() {
        var depth = islandDoze(0f, true, 1f, 1f)
        for (step in 0..20) {
            val button = 1f - step / 20f
            depth = islandDoze(depth, false, button, 1f)
            assertEquals(button, depth, 0f)
        }
        for (late in listOf(1f, 0.7f, -1f, 0f)) {
            depth = islandDoze(depth, false, null, late)
            assertEquals(0f, depth, 0f)
        }
    }

    @Test fun islandsFollowSystemDepthWithoutShortcutsAndCanReverseMidWake() {
        var depth = islandDoze(0f, true, null, 0.85f)
        assertEquals(0.85f, depth, 0f)
        depth = islandDoze(depth, false, null, 0.35f)
        assertEquals(0.35f, depth, 0f)
        assertEquals(depth, islandDoze(depth, false, null, 0.8f), 0f)
        depth = islandDoze(depth, true, null, 0.65f)
        assertEquals(0.65f, depth, 0f)
        assertEquals(0f, islandDoze(depth, false, null, -1f), 0f)
    }

    @Test fun missingDepthUsesTheButtonFadeInsteadOfForcingADarkFrame() {
        assertEquals(0.4f, islandDoze(0f, true, 0.4f, -1f), 0f)
        assertEquals(0.3f, islandDoze(0.4f, false, 0.3f, Float.NaN), 0f)
        assertEquals(1f, islandDoze(0f, true, null, -1f), 0f)
        assertEquals(0f, islandDoze(0f, false, 1f, 1f), 0f)
    }

    @Test fun aShortcutReachesItsExactLockScreenGlassBeforeNotificationSettle() {
        val sfg = SfgSnapshot(2, true, "wake", lockBrightness = 1.5f, aodBrightness = -2f,
            autoDarken = 0.25f, tint = 0x12345678, strength = 0.4f)
        val base = FloatArray(42) { it / 10f }
        val locked = FloatArray(42)
        sfg.tuneInto(base, locked, 0f, true)
        val frame = FloatArray(42)
        var depth = shortcutDoze(0f, true, 0f)
        assertEquals(1f, depth, 0f)
        for (opacity in listOf(0f, 0.25f, 0.5f, 0.75f, 1f, 1f)) {
            depth = shortcutDoze(depth, false, opacity)
            sfg.tuneInto(base, frame, depth, true)
            assertEquals(-2f + 3.25f * opacity, frame[34], 0.0001f)
            for (i in frame.indices) if (i != 34) assertEquals(locked[i], frame[i], 0f)
        }
        assertArrayEquals(locked, frame, 0f)
    }

    @Test fun swipingAwayDoesNotStartOrReverseAFullScreenWake() {
        assertEquals(0f, shortcutDoze(0f, false, 0.1f), 0f)
        val halfway = shortcutDoze(1f, false, 0.5f)
        assertEquals(halfway, shortcutDoze(halfway, false, 0.1f), 0f)
        assertEquals(1f, shortcutDoze(halfway, true, 0f), 0f)
        assertEquals(0f, shortcutDoze(1f, false, 1.01f), 0f)
    }

    @Test fun replayTunesACopyAndDefersOnlyTheGlassCalls() {
        val sfg = SfgMaterial(SfgSnapshot(1, true, "", backgroundPercent = 75,
            tint = 0x12345678, strength = 1f), false)
        val colors = intArrayOf(0x11223344)
        val blend = arrayOf<Any?>(null, null, false, colors, false)
        assertTrue(sfg.replay("applyElementViewBlend", blend))
        assertEquals(0xff345678.toInt(), (blend[3] as IntArray)[0])
        assertEquals(0x11223344, colors[0])
        val radius = arrayOf<Any?>(null, 120)
        assertTrue(sfg.replay("setMiBackgroundBlurRadiusCompat", radius))
        assertEquals(90, radius[1])
        assertFalse(sfg.replay("setMiGlassCompat", arrayOf(null, FloatArray(42))))
        assertFalse(sfg.replay("setMiGlassBlurRadius", arrayOf(null, 36, 500)))
        assertTrue(sfg.replay("setMiViewBlurModeCompat", arrayOf(null, 1)))
    }

    @Test fun onlySelectedSlotsChangeAndTheOriginalIsNeverModified() {
        val original = FloatArray(42) { it.toFloat() }
        val offsets = FloatArray(42) { 5f }
        val snapshot = SfgSnapshot(1, true, "", offsets = offsets, mask = 1L or (1L shl 41))
        val out = FloatArray(42)
        snapshot.tuneInto(original, out, 0f, false)
        assertEquals(5f, out[0], 0f)
        assertEquals(61.5f, out[41], 0f)
        assertEquals(40f, out[40], 0f)
        assertArrayEquals(FloatArray(42) { it.toFloat() }, original, 0f)
        snapshot.tuneInto(original, out, 0f, false)
        assertEquals(61.5f, out[41], 0f)
    }

    @Test fun unifiedBaseAndBrightnessInterpolateAcrossTheWholeDoze() {
        val snapshot = SfgSnapshot(1, true, "", unify = true, base = FloatArray(42) { 7f },
            lockBrightness = 1f, aodBrightness = -1f, autoDarken = 0.4f)
        val out = FloatArray(42)
        snapshot.tuneInto(FloatArray(42), out, -1f, false)
        assertEquals(7f, out[2], 0f)
        assertEquals(1.48f, out[34], 0.0001f)
        snapshot.tuneInto(null, out, 0f, true)
        assertEquals(1.08f, out[34], 0.0001f)
        snapshot.tuneInto(null, out, 0.5f, true)
        assertEquals(0.28f, out[34], 0.0001f)
        snapshot.tuneInto(null, out, 2f, true)
        assertEquals(-0.52f, out[34], 0.0001f)
    }

    @Test fun aMissingOrShortRecipeUsesTheReferenceBase() {
        val snapshot = SfgSnapshot(1, true, "")
        val out = FloatArray(42)
        snapshot.tuneInto(floatArrayOf(99f), out, 0f, false)
        assertArrayEquals(SfgSnapshot.DEFAULT_BASE, out, 0f)
        assertEquals(0x12345678, snapshot.blend(0x12345678))
    }

    @Test fun glassRoundsAndBackgroundTruncates() {
        val half = SfgSnapshot(1, true, "", glassPercent = 50, backgroundPercent = 50)
        assertEquals(3, half.glassRadius(5))
        assertEquals(2, half.backgroundRadius(5))
        assertEquals(1, half.glassRadius(1))
        assertEquals(0, SfgSnapshot(1, true, "", glassPercent = 0).glassRadius(36))
        assertEquals(0, SfgSnapshot(1, true, "").glassRadius(0))
    }

    @Test fun notificationTintAffectsBothTheGlassAndTheBlend() {
        val snapshot = SfgSnapshot(1, true, "", tint = 0x00ff0000, strength = 0.5f)
        val out = FloatArray(42)
        snapshot.tuneInto(FloatArray(42) { 1f }, out, 0f, false)
        assertEquals(1f, out[11], 0f)
        assertEquals(0.5f, out[12], 0f)
        assertEquals(0.5f, out[13], 0f)
        assertEquals(0.5f, out[15], 0f)
        assertEquals(1f, out[16], 0f)
        assertEquals(0x80800080.toInt(), snapshot.blend(0x000000ff))
    }
}
