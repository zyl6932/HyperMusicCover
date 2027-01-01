package com.os4.musiccover.quicktools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickToolsConfigTest {

    @Test
    fun defaultsDisabledWithFourBuiltinSlots() {
        val s = QuickToolsConfig.parse(QuickToolsConfig.defaultJson())
        assertFalse(s.enabled)
        assertEquals(QuickToolsConfig.COEXIST_MERGE, s.coexistMode)
        assertTrue(s.blurEnabled)
        assertTrue(s.hapticsEnabled)
        assertTrue(s.persistFlash)
        assertEquals(45f, s.blurRadiusDp, 0.001f)
        assertEquals(QuickToolsConfig.DEFAULT_ICON_SCALE, s.iconScale, 0.001f)
        assertEquals(
            listOf("builtin:flash", "builtin:timer", "builtin:calculator", "builtin:scanner"),
            s.slots.map { it.key() },
        )
    }

    @Test
    fun normalizedJsonClampsSlotsAndForcesDefaults() {
        val raw = """
            {
              "enabled": true,
              "coexistMode": 1,
              "blurEnabled": false,
              "hapticsEnabled": false,
              "persistFlash": false,
              "blurRadiusDp": 999,
              "iconScale": 2.5,
              "slots": [
                {"t": "builtin", "a": "flash"},
                {"t": "builtin", "a": "unknown_bad"},
                {"t": "app", "pkg": "com.example.a", "label": "AppA"},
                {"t": "shortcut", "pkg": "com.example.b", "id": "s1", "label": "Sc1"},
                {"t": "url", "url": "https://example.com", "label": "Web"},
                {"t": "builtin", "a": "camera"}
              ]
            }
        """.trimIndent()
        val parsed = QuickToolsConfig.parse(QuickToolsConfig.normalizedJson(raw))
        assertTrue(parsed.enabled)
        assertEquals(QuickToolsConfig.COEXIST_MERGE, parsed.coexistMode)
        assertTrue(parsed.blurEnabled)
        assertTrue(parsed.hapticsEnabled)
        assertTrue(parsed.persistFlash)
        assertEquals(QuickToolsConfig.DEFAULT_BLUR_RADIUS_DP, parsed.blurRadiusDp, 0.001f)
        assertEquals(QuickToolsConfig.DEFAULT_ICON_SCALE, parsed.iconScale, 0.001f)
        assertEquals(4, parsed.slots.size)
        assertEquals(
            listOf("builtin:flash", "app:com.example.a", "shortcut:com.example.b:s1", "url:https://example.com"),
            parsed.slots.map { it.key() },
        )

        val tooSmall = QuickToolsConfig.parse("""{"blurRadiusDp": 1, "iconScale": 0.1}""")
        assertEquals(QuickToolsConfig.DEFAULT_BLUR_RADIUS_DP, tooSmall.blurRadiusDp, 0.001f)
        assertEquals(QuickToolsConfig.DEFAULT_ICON_SCALE, tooSmall.iconScale, 0.001f)
    }

    @Test
    fun emptyOrMalformedSlotsFallBackToDefaults() {
        val parsed = QuickToolsConfig.parse("{not-json")
        assertEquals(4, parsed.slots.size)
        assertTrue(parsed.slots[0].isFlash)

        val emptyArr = QuickToolsConfig.parse("""{"slots": []}""")
        assertEquals(4, emptyArr.slots.size)
    }

    @Test
    fun singleValidSlotIsPreserved() {
        val parsed = QuickToolsConfig.parse("""{"slots": [{"t": "builtin", "a": "calculator"}]}""")
        assertEquals(1, parsed.slots.size)
        assertEquals("builtin:calculator", parsed.slots[0].key())
    }
}
