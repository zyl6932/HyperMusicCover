package com.os4.musiccover.lyrics

import com.materialkolor.hct.Hct
import org.junit.Assert.*
import org.junit.Test

class LyricPaletteTest {
    @Test fun cachedPaletteKeepsTheExistingFourMonetColors() {
        for (seed in listOf(0xff9432ac.toInt(), 0xff2c7364.toInt(), 0xff808080.toInt())) {
            val palette = LyricPalette.colors(seed)
            val source = Hct.fromInt(seed)
            fun expected(backing: Boolean, active: Boolean): Int = Hct.from(
                source.hue, minOf(source.chroma, if (backing) 24.0 else 36.0),
                if (active) { if (backing) 85.0 else 90.0 } else { if (backing) 72.0 else 78.0 },
            ).toInt()
            assertEquals(expected(false, false), palette.mainDim)
            assertEquals(expected(false, true), palette.mainLit)
            assertEquals(expected(true, false), palette.bgDim)
            assertEquals(expected(true, true), palette.bgLit)
            LyricPalette.colors(0xff445566.toInt())
            assertSame(palette, LyricPalette.colors(seed))
        }
    }

    @Test fun missingCoverKeepsNeutralColors() {
        val palette = LyricPalette.colors(0)
        assertEquals(-1, palette.mainDim)
        assertEquals(-1, palette.mainLit)
        assertEquals(-1, palette.bgDim)
        assertEquals(-1, palette.bgLit)
    }

    @Test fun complementaryCoverDoesNotWashOutToGrey() {
        val pixels = IntArray(400) { idx ->
            if (idx < 200) 0xffd93829.toInt() else 0xff26c7d6.toInt()
        }
        val sample = LyricPalette.extract(pixels)
        assertNotEquals(0, sample.seed)
        val hct = Hct.fromInt(sample.seed)
        assertTrue("Expected vivid seed chroma, got ${hct.chroma}", hct.chroma > 25.0)
    }

    @Test fun monochromeCoverFallsBackToNeutralNotBlue() {
        val pixels = IntArray(256) { 0xffe6e6e6.toInt() }
        val sample = LyricPalette.extract(pixels)
        val hct = Hct.fromInt(sample.seed)
        assertTrue("Expected neutral chroma, got ${hct.chroma}", hct.chroma < 5.0)
        assertTrue("Expected bright luma, got ${sample.luma}", sample.luma > 0.85f)
    }

    @Test fun brightCoverLiftsHctTonesWhilePreservingHierarchy() {
        val seed = 0xff9432ac.toInt()
        val dark = LyricPalette.colors(seed, 0.25f)
        val threshold = LyricPalette.colors(seed, 0.45f)
        val bright = LyricPalette.colors(seed, 0.95f)

        assertEquals(dark.mainLit, threshold.mainLit)
        assertEquals(dark.mainDim, threshold.mainDim)
        assertEquals(dark.bgLit, threshold.bgLit)
        assertEquals(dark.bgDim, threshold.bgDim)

        val darkMainLitTone = Hct.fromInt(dark.mainLit).tone
        val brightMainLitTone = Hct.fromInt(bright.mainLit).tone
        val darkMainDimTone = Hct.fromInt(dark.mainDim).tone
        val brightMainDimTone = Hct.fromInt(bright.mainDim).tone
        val brightBgLitTone = Hct.fromInt(bright.bgLit).tone
        val brightBgDimTone = Hct.fromInt(bright.bgDim).tone

        assertTrue(brightMainLitTone > darkMainLitTone + 5.0)
        assertTrue(brightMainDimTone > darkMainDimTone + 6.0)
        assertTrue(brightMainLitTone > brightBgLitTone)
        assertTrue(brightBgLitTone > brightMainDimTone)
        assertTrue(brightMainDimTone > brightBgDimTone)
    }
}
