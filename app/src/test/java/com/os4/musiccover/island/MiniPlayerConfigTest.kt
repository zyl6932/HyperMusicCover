package com.os4.musiccover.island

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerConfigTest {
    @Test fun ordinaryNotificationsStayInTheSystemListByDefaultAndAfterUpgrade() {
        assertTrue(JSONObject(MiniPlayerConfig.defaultJson())
            .getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        val oldConfig = JSONObject().put(MiniPlayerConfig.ENABLED, true)
            .put(MiniPlayerConfig.GROUP_NOTIFICATIONS_BY_APP, true)
        val upgraded = JSONObject(MiniPlayerConfig.normalizedJson(oldConfig.toString()))
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.ENABLED))
        // The temporarily disabled grouping preference is kept for switching back later.
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.GROUP_NOTIFICATIONS_BY_APP))
    }

    @Test fun optingIntoOrdinaryIslandsSurvivesRepeatedSettingsReadsAndOtherChanges() {
        val saved = JSONObject(MiniPlayerConfig.defaultJson())
            .put(MiniPlayerConfig.NORMALS_IN_STACK, false).toString()
        val readBack = JSONObject(MiniPlayerConfig.normalizedJson(
            MiniPlayerConfig.normalizedJson(saved)))
        assertFalse(readBack.getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        readBack.put(MiniPlayerConfig.NAV_KEEP_ON, true)
        val updated = JSONObject(MiniPlayerConfig.normalizedJson(readBack.toString()))
        assertFalse(updated.getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        assertTrue(updated.getBoolean(MiniPlayerConfig.NAV_KEEP_ON))
    }

    @Test fun malformedOrdinaryNotificationPreferenceFallsBackToTheSystemList() {
        val malformed = JSONObject().put(MiniPlayerConfig.NORMALS_IN_STACK, JSONObject())
        assertTrue(JSONObject(MiniPlayerConfig.normalizedJson(malformed.toString()))
            .getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
    }

    @Test fun coverInIslandDefaultsOffAndSurvivesNormalization() {
        assertFalse(JSONObject(MiniPlayerConfig.defaultJson())
            .getBoolean(MiniPlayerConfig.COVER_IN_ISLAND))
        val oldConfig = JSONObject().put(MiniPlayerConfig.ENABLED, true)
        assertFalse(JSONObject(MiniPlayerConfig.normalizedJson(oldConfig.toString()))
            .getBoolean(MiniPlayerConfig.COVER_IN_ISLAND))

        val optedIn = JSONObject(MiniPlayerConfig.defaultJson())
            .put(MiniPlayerConfig.ENABLED, true)
            .put(MiniPlayerConfig.COVER_IN_ISLAND, true)
            .toString()
        val readBack = JSONObject(MiniPlayerConfig.normalizedJson(
            MiniPlayerConfig.normalizedJson(optedIn)))
        assertTrue(readBack.getBoolean(MiniPlayerConfig.COVER_IN_ISLAND))

        val malformed = JSONObject().put(MiniPlayerConfig.COVER_IN_ISLAND, JSONObject())
        assertFalse(JSONObject(MiniPlayerConfig.normalizedJson(malformed.toString()))
            .getBoolean(MiniPlayerConfig.COVER_IN_ISLAND))
    }
}
