package com.os4.musiccover;

import com.os4.musiccover.cover.CoverCardStyle;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class PadLayoutTest {

    @Test
    public void detectsLandscapeTabletsOnly() {
        // Xiaomi Pad 7 / 7 Pro landscape (3200x2136 @ 2.5x -> sw=854dp, ratio=1.50).
        assertTrue(PadLayout.isPadLandscape(3200, 2136, 2.5f));
        // Xiaomi Pad 6 landscape (2880x1800 @ 2.25x -> sw=800dp, ratio=1.60).
        assertTrue(PadLayout.isPadLandscape(2880, 1800, 2.25f));
        // Compact 8.8" tablet landscape (2560x1600 @ 2.5x -> sw=640dp, ratio=1.60).
        assertTrue(PadLayout.isPadLandscape(2560, 1600, 2.5f));

        // Pad portrait must stay on the vertical layout.
        assertFalse(PadLayout.isPadLandscape(2136, 3200, 2.5f));
        assertFalse(PadLayout.isPadLandscape(1800, 2880, 2.25f));

        // Phones in both portrait and landscape must not enter Pad split mode.
        assertFalse(PadLayout.isPadLandscape(1200, 2656, 3.0f));
        assertFalse(PadLayout.isPadLandscape(2656, 1200, 3.0f));

        // Nearly-square unfolded foldable (aspect < 1.2) stays out of Pad split mode.
        assertFalse(PadLayout.isPadLandscape(2480, 2224, 3.0f));

        // Invalid dimensions / density.
        assertFalse(PadLayout.isPadLandscape(0, 1600, 2.5f));
        assertFalse(PadLayout.isPadLandscape(2560, 1600, 0f));
        assertFalse(PadLayout.isPadLandscape(2560, 1600, Float.NaN));
    }

    @Test
    public void leftColumnStaysInsideLeftHalfWithMargins() {
        float[] col = new float[2];
        assertTrue(PadLayout.leftColumn(3200, 30f, 2.5f, 62.5f, col));
        float left = col[0];
        float width = col[1];
        assertTrue("outer margin >= 32dp", left >= 32f * 2.5f - 0.1f);
        assertTrue("column stays left of centre gutter", left + width <= 1600f - 24f * 2.5f + 0.1f);
        assertTrue("column keeps readable width", width > 1000f);
    }

    @Test
    public void leftBandUsesFullHeightWhenUnobstructedAndRespectsLeftFloor() {
        float[] band = new float[2];
        assertTrue(PadLayout.leftBandBounds(2136, 2.5f, 70f, 50f, Float.NaN, band));
        assertEquals(2136f * 0.08f, band[0], 0.5f);
        assertEquals(2136f * 0.92f, band[1], 0.5f);

        // Media card or island overlapping the left half constrains only the bottom edge.
        float[] clamped = new float[2];
        assertTrue(PadLayout.leftBandBounds(2136, 2.5f, 70f, 50f, 1500f, clamped));
        assertEquals(band[0], clamped[0], 0.5f);
        assertEquals(1500f, clamped[1], 0.5f);
    }

    @Test
    public void expandedBandExtendsTowardScreenEdgesWithComfortableMargins() {
        float[] normal = new float[2];
        float[] expanded = new float[2];
        assertTrue(PadLayout.leftBandBounds(2136, 2.5f, 70f, 50f, Float.NaN, normal));
        assertTrue(PadLayout.expandedLyricsBandBounds(2136, 2.5f, 70f, 50f, expanded));

        // Expanded band clears status bar + bottom bar while offering significantly more room.
        assertTrue("top clears status bar comfortably", expanded[0] >= 70f + 8f * 2.5f - 0.1f);
        assertTrue("bottom clears bottom inset comfortably", expanded[1] <= 2136f - (50f + 10f * 2.5f) + 0.1f);
        assertTrue("expanded top is higher than normal", expanded[0] < normal[0]);
        assertTrue("expanded bottom is lower than normal", expanded[1] > normal[1]);
    }

    @Test
    public void rightClockKeepsFullBigSizeWhenItFits() {
        float[] out = new float[3];
        // Stacked big clock: unit 380px, box 700x800px, date header 80px.
        assertTrue(PadLayout.placeRightClock(
                3200, 2136, 2.5f, 70f, 50f, Float.NaN,
                380f, 700f, 800f, 380f, 80f, 0f, out));
        float clockTop = out[0];
        float clockUnit = out[1];
        float blockTop = out[2];

        assertEquals(380f, clockUnit, 0.5f);
        assertEquals(blockTop + 80f, clockTop, 0.5f);
        assertTrue("block stays below top safe area", blockTop >= 2136f * 0.08f);
        assertTrue("clock ink stays above bottom safe area",
                clockTop + 800f <= 2136f * 0.92f);
        assertEquals(2400f, PadLayout.rightCenterX(3200), 0.1f);
    }

    @Test
    public void rightClockScalesToFitHalfWidthAndRightFloor() {
        float[] wideOut = new float[3];
        // Giant single-line clock wider than the right half (boxW = 1900px > maxW = 1460px).
        assertTrue(PadLayout.placeRightClock(
                3200, 2136, 2.5f, 70f, 50f, Float.NaN,
                500f, 1900f, 500f, 500f, 60f, 0f, wideOut));
        float maxW = PadLayout.rightMaxWidth(3200, 2.5f);
        float scaledW = 1900f * (wideOut[1] / 500f);
        assertEquals(maxW, scaledW, 1f);

        // Right-half media card at y = 1100px caps height and keeps clock above the card.
        float[] cardOut = new float[3];
        assertTrue(PadLayout.placeRightClock(
                3200, 2136, 2.5f, 70f, 50f, 1100f,
                400f, 650f, 950f, 400f, 80f, 0f, cardOut));
        float inkHeight = 950f * (cardOut[1] / 400f);
        assertTrue("clock scaled down to clear right-half card", cardOut[1] < 400f);
        assertTrue("clock bottom clears media card",
                cardOut[0] + inkHeight <= 1100f - 16f * 2.5f + 1f);
    }

    @Test
    public void halfOverlapChecksSeparateColumns() {
        // Card strictly in right half [1700, 3000] of 3200px screen.
        assertFalse(PadLayout.overlapsLeftHalf(1700, 3000, 3200));
        assertTrue(PadLayout.overlapsRightHalf(1700, 3000, 3200));

        // Card strictly in left half [120, 1500].
        assertTrue(PadLayout.overlapsLeftHalf(120, 1500, 3200));
        assertFalse(PadLayout.overlapsRightHalf(120, 1500, 3200));

        // Centred bottom island spanning [1200, 2000] overlaps both halves.
        assertTrue(PadLayout.overlapsLeftHalf(1200, 2000, 3200));
        assertTrue(PadLayout.overlapsRightHalf(1200, 2000, 3200));
    }

    @Test
    public void squareCoverPlacesInsideLeftHalfOnPad() {
        CoverCardStyle style = CoverCardStyle.defaults().with("mode", CoverCardStyle.CARD);
        CoverCardStyle.Rect r = style.placeInLeftHalf(3200f, 2136f, 2.5f, 171f, 1965f);
        assertNotNull(r);
        assertTrue("square starts inside left half", r.x >= 0f);
        assertTrue("square ends inside left half", r.x + r.side <= 1600f);
        assertEquals(800f, r.x + r.side * 0.5f, 0.5f);
        assertTrue("square fits vertical band", r.y >= 171f && r.y + r.side <= 1965f);

        CoverCardStyle.Rect rr = style.placeInHalf(3200f, 2136f, 2.5f, 171f, 1965f, true);
        assertNotNull(rr);
        assertTrue("square starts inside right half", rr.x >= 1600f);
        assertTrue("square ends inside right half", rr.x + rr.side <= 3200f);
        assertEquals(2400f, rr.x + rr.side * 0.5f, 0.5f);
    }

    @Test
    public void lyricsAndClockSwapHalvesWhenPadRightEnabled() {
        float[] leftCol = new float[2];
        float[] rightCol = new float[2];
        assertTrue(PadLayout.lyricsColumn(3200, 30f, 2.5f, 62.5f, false, leftCol));
        assertTrue(PadLayout.lyricsColumn(3200, 30f, 2.5f, 62.5f, true, rightCol));

        assertEquals(leftCol[1], rightCol[1], 0.5f);
        assertTrue("left mode stays in [0, 1600]", leftCol[0] + leftCol[1] <= 1600f);
        assertTrue("right mode stays in [1600, 3200]", rightCol[0] >= 1600f
                && rightCol[0] + rightCol[1] <= 3200f);

        assertEquals(2400f, PadLayout.clockCenterX(3200, false), 0.1f);
        assertEquals(800f, PadLayout.clockCenterX(3200, true), 0.1f);
        assertEquals(0f, PadLayout.halfClipLeft(3200, false), 0.1f);
        assertEquals(1600f, PadLayout.halfClipRight(3200, false), 0.1f);
        assertEquals(1600f, PadLayout.halfClipLeft(3200, true), 0.1f);
        assertEquals(3200f, PadLayout.halfClipRight(3200, true), 0.1f);
    }

    @Test
    public void notificationsShiftIntoClockHalfAndClampInsideColumn() {
        // Centred 1000px notification stack on 3200px Pad -> original left is 1100px.
        // With lyrics on left (clock on right), should centre at 2400px (left 1900px, shift +800px).
        float shiftRight = PadLayout.notificationShiftX(3200, 2.5f, 1100f, 1000f, false);
        float newLeftRight = 1100f + shiftRight;
        assertEquals(1900f, newLeftRight, 0.5f);
        assertTrue("notifications stay clear of divider", newLeftRight >= 1600f);

        // With lyrics on right (clock on left), should centre at 800px (left 300px, shift -800px).
        float shiftLeft = PadLayout.notificationShiftX(3200, 2.5f, 1100f, 1000f, true);
        float newLeftLeft = 1100f + shiftLeft;
        assertEquals(300f, newLeftLeft, 0.5f);
        assertTrue("notifications stay clear of right half", newLeftLeft + 1000f <= 1600f);
    }

    @Test
    public void coverSharpBandFitsPortraitPhonesAndLandscapePads() {
        float[] out = new float[4];

        // Portrait phone (1200x2608, 1:1 artwork, bias 0.34): unchanged full-width band.
        assertTrue(PadLayout.coverBandRect(512, 512, 1200, 2608, 1200, 2608, 0.34f, out));
        assertEquals(0f, out[0], 0.5f);
        assertEquals(1200f, out[2], 0.5f);
        assertEquals(1200f, out[3], 0.5f);
        assertEquals((2608f - 1200f) * 0.34f, out[1], 0.5f);

        // Landscape Pad wallpaper texture (3200x2136, 1:1 artwork): fits inside screen height 2136.
        assertTrue(PadLayout.coverBandRect(512, 512, 3200, 2136, 3200, 2136, 0.34f, out));
        assertEquals(532f, out[0], 0.5f);
        assertEquals(0f, out[1], 0.5f);
        assertEquals(2136f, out[2], 0.5f);
        assertEquals(2136f, out[3], 0.5f);

        // Square Pad wallpaper texture (3200x3200) CENTER_CROPped onto 3200x2136 viewport:
        // visible crop is [0..3200] x [532..2668], so sharp 1:1 band sits at (532, 532, 2136, 2136).
        assertTrue(PadLayout.coverBandRect(512, 512, 3200, 3200, 3200, 2136, 0.34f, out));
        assertEquals(532f, out[0], 0.5f);
        assertEquals(532f, out[1], 0.5f);
        assertEquals(2136f, out[2], 0.5f);
        assertEquals(2136f, out[3], 0.5f);

        // Portrait-aspect texture (2136x3200) CENTER_CROPped onto 3200x2136 viewport:
        // scale factor = 3200/2136, visible height = 2136 / (3200/2136) = 1425.78px; fits inside!
        assertTrue(PadLayout.coverBandRect(512, 512, 2136, 3200, 3200, 2136, 0.5f, out));
        float expectedSide = 2136f * 2136f / 3200f;
        assertEquals(expectedSide, out[2], 1f);
        assertEquals(expectedSide, out[3], 1f);
        assertEquals((2136f - expectedSide) * 0.5f, out[0], 1f);
        assertEquals((3200f - expectedSide) * 0.5f, out[1], 1f);
    }
}
