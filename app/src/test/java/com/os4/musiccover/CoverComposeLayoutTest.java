package com.os4.musiccover;

import com.os4.musiccover.cover.CoverCompose;
import org.junit.Test;

import static org.junit.Assert.*;

public class CoverComposeLayoutTest {

    @Test
    public void portraitPhoneFitsWidthAndMirrorsVertically() {
        CoverCompose.BandLayout layout = CoverCompose.bandLayout(1000, 1000, 1200, 2608, 0.25f);
        assertFalse(layout.horizontal);
        assertEquals(0f, layout.left, 0.01f);
        assertEquals(352f, layout.top, 0.01f);
        assertEquals(1200f, layout.width, 0.01f);
        assertEquals(1200f, layout.height, 0.01f);
        assertEquals(0, layout.featherX);
        assertEquals(240, layout.featherY);
    }

    @Test
    public void landscapeTabletFitsHeightCenteredAndMirrorsHorizontally() {
        CoverCompose.BandLayout layout = CoverCompose.bandLayout(1000, 1000, 2560, 1600, 0.25f);
        assertTrue(layout.horizontal);
        assertEquals(480f, layout.left, 0.01f);
        assertEquals(0f, layout.top, 0.01f);
        assertEquals(1600f, layout.width, 0.01f);
        assertEquals(1600f, layout.height, 0.01f);
        assertEquals(240, layout.featherX);
        assertEquals(0, layout.featherY);
    }

    @Test
    public void ipadAspectLandscapeMatchesCenteredSquare() {
        CoverCompose.BandLayout layout = CoverCompose.bandLayout(1080, 1080, 2388, 1668, 0.1f);
        assertTrue(layout.horizontal);
        assertEquals(360f, layout.left, 0.01f);
        assertEquals(0f, layout.top, 0.01f);
        assertEquals(1668f, layout.width, 0.01f);
        assertEquals(1668f, layout.height, 0.01f);
        assertEquals(240, layout.featherX);
        assertEquals(0, layout.featherY);
    }

    @Test
    public void wideArtworkOnTabletStillFitsWidthAndMirrorsVertically() {
        CoverCompose.BandLayout layout = CoverCompose.bandLayout(1920, 1080, 2560, 1600, 0.25f);
        assertFalse(layout.horizontal);
        assertEquals(0f, layout.left, 0.01f);
        assertEquals(40f, layout.top, 0.01f);
        assertEquals(2560f, layout.width, 0.01f);
        assertEquals(1440f, layout.height, 0.01f);
        assertEquals(0, layout.featherX);
        assertEquals(240, layout.featherY);
    }

    @Test
    public void foldableInnerScreenMirrorsHorizontally() {
        CoverCompose.BandLayout layout = CoverCompose.bandLayout(1000, 1000, 2160, 1916, 0.5f);
        assertTrue(layout.horizontal);
        assertEquals(122f, layout.left, 0.01f);
        assertEquals(0f, layout.top, 0.01f);
        assertEquals(1916f, layout.width, 0.01f);
        assertEquals(1916f, layout.height, 0.01f);
    }

    @Test
    public void smallCoverCapsFeatherToQuarterWidthAndClampsBias() {
        CoverCompose.BandLayout smallH = CoverCompose.bandLayout(400, 400, 800, 400, 0.25f);
        assertTrue(smallH.horizontal);
        assertEquals(100, smallH.featherX);
        assertEquals(0, smallH.featherY);

        CoverCompose.BandLayout clampedLow = CoverCompose.bandLayout(1000, 1000, 1200, 2608, -1f);
        assertEquals(0f, clampedLow.top, 0.01f);

        CoverCompose.BandLayout clampedHigh = CoverCompose.bandLayout(1000, 1000, 1200, 2608, 2f);
        assertEquals(1408f, clampedHigh.top, 0.01f);
    }

    @Test
    public void tabletPortraitInsideFixedLandscapeTexturePlacesCoverInCenterViewport() {
        // Xiaomi Pad 3:2 (2032x3048 portrait) drawn from a fixed 3048x2032 landscape texture.
        CoverCompose.BandLayout layout = CoverCompose.bandLayout(
                1000, 1000, 3048, 2032, 2032, 3048, 0.34f);
        assertFalse(layout.horizontal);
        assertEquals(846.67f, layout.left, 0.1f);
        assertEquals(1354.67f, layout.width, 0.1f);
        assertEquals(1354.67f, layout.height, 0.1f);
        assertEquals((2032f - 1354.67f) * 0.34f, layout.top, 0.1f);
        assertEquals(0, layout.featherX);
        assertEquals(160, layout.featherY);
    }
}
