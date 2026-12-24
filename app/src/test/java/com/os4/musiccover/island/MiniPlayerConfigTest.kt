package com.os4.musiccover.island

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerConfigTest {
    @Test fun softGlassOptInIsCommittedAndReadFromPreferences() {
        var pending: String? = null
        var saved: String? = null
        val type = SharedPreferences::class.java
        val prefs = Proxy.newProxyInstance(type.classLoader, arrayOf(type, SharedPreferences.Editor::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "edit" -> proxy
                "putString" -> { pending = args[1] as String; proxy }
                "commit" -> { saved = pending; true }
                "getString" -> saved
                else -> error(method.name)
            }
        } as SharedPreferences
        val key = MiniPlayerConfig.HYPERLIGHT_SFG
        MiniPlayerConfig.apply(prefs, JSONObject().put(key, true).toString())
        assertTrue(JSONObject(MiniPlayerConfig.fromPreferences(prefs)).getBoolean(key))
    }

    @Test fun softGlassDefaultsOffAndAnExplicitOptInSurvivesUpdates() {
        val key = MiniPlayerConfig.HYPERLIGHT_SFG
        assertFalse(JSONObject(MiniPlayerConfig.defaultJson()).getBoolean(key))
        val old = JSONObject().put(MiniPlayerConfig.ENABLED, true)
        val upgraded = JSONObject(MiniPlayerConfig.normalizedJson(old.toString()))
        assertFalse(upgraded.getBoolean(key))
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.ENABLED))
        val saved = MiniPlayerConfig.normalizedJson(upgraded.put(key, true).toString())
        val changed = JSONObject(saved).put(MiniPlayerConfig.NAV_KEEP_ON, true)
        assertTrue(JSONObject(MiniPlayerConfig.normalizedJson(changed.toString())).getBoolean(key))
        assertFalse(JSONObject(MiniPlayerConfig.normalizedJson(changed.put(key, false).toString())).getBoolean(key))
    }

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
}
