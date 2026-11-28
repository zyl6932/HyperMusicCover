package com.os4.musiccover.wallpaper;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for KeepDim endpoint snapping and delivery.
 */
public class KeepDimTest {

    @Test
    public void endpointsSnapCleanly() {
        assertEquals(0f, KeepDim.quantise(0f), 1e-6f);
        assertEquals(0f, KeepDim.quantise(0.05f), 1e-6f);
        assertEquals(KeepDim.MAX_ALPHA, KeepDim.quantise(0.95f), 1e-6f);
        assertEquals(KeepDim.MAX_ALPHA, KeepDim.quantise(1f), 1e-6f);
    }

    @Test
    public void bothZeroAndMaxAlphaBypassStepQuantisationWhenChanged() {
        // Reaching MAX_ALPHA from a nearby step (0.22f -> 0.25f, diff 0.03 < 0.05) must still send.
        assertTrue(KeepDim.shouldSend(KeepDim.MAX_ALPHA, 0.22f));
        assertFalse(KeepDim.shouldSend(KeepDim.MAX_ALPHA, KeepDim.MAX_ALPHA));

        // Returning to 0 from a nearby step (0.03f -> 0f) must still send.
        assertTrue(KeepDim.shouldSend(0f, 0.03f));
        assertFalse(KeepDim.shouldSend(0f, 0f));

        // Interior steps smaller than STEP (0.05f) stay quantised.
        assertFalse(KeepDim.shouldSend(0.12f, 0.10f));
        assertTrue(KeepDim.shouldSend(0.16f, 0.10f));
    }
}
