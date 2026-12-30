package com.os4.musiccover.quicktools

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Constants and portable JSON settings for the HarmonyOS-style lock screen QuickTools menu.
 *
 * All geometry, color, timing, and spring parameters come directly from the clean-room
 * specification in docs/harmonyos-quick-tools.md.
 */
object QuickToolsConfig {
    const val SCHEMA_VERSION = 1
    const val PREFS_NAME = "hmc_quicktools"
    const val PREFS_KEY = "config"

    // Layout & geometry (dp; 1vp ≈ 1dp)
    const val BUTTON_SIZE_DP = 48f
    const val BAR_RADIUS_DP = 25f
    const val ICON_SIZE_DP = 24f
    const val SECTOR_RADIUS_DP = 174f
    const val BOUNDARY_SIZE_DP = 222f
    const val HOT_ZONE_DISTANCE_DP = 24f
    const val HIT_THRESHOLD_MIN_DP = 106f
    const val HIT_THRESHOLD_MAX_DP = 270f
    const val MAX_SLOTS = 4
    const val MIN_SLOTS = 1

    // Scale constants
    const val CLICK_SCALE = 1.3f
    const val CLICK_ICON_SCALE = 1.25f
    const val NEAR_SCALE = 1.3f
    const val HIT_SCALE = 1.4f
    const val CLOSED_CHILD_SCALE = 0.5f
    const val SCREEN_LOCK_SCALE = 0.9f
    const val ASH_OPACITY = 0.2f
    const val LOW_BATTERY_LIMIT = 6

    // Timings (ms)
    const val LONG_PRESS_MS = 300L
    const val STAGGER_DELAY_MS = 17L
    const val ICON_ANIMATE_MS = 200L
    const val BACK_PLANE_MS = 400L
    const val HIDE_SHOW_MS = 150L
    const val EDITOR_RESUME_DELAY_MS = 100L

    // Interpolating springs (mass = 1)
    const val UNIVERSAL_STIFFNESS = 328f
    const val UNIVERSAL_DAMPING = 28f
    const val CLICK_STIFFNESS = 500f
    const val CLICK_DAMPING = 32f

    // Wallpaper-adaptive colors (dark wallpaper = light foreground, light wallpaper = dark)
    const val BG_DARK = 0x33FFFFFF
    const val BG_LIGHT = 0x33000000
    const val ICON_DARK = 0xD8FFFFFF.toInt()
    const val ICON_LIGHT = 0xD8000000.toInt()
    const val HIT_BG_DARK = 0xE5FFFFFF.toInt()
    const val HIT_BG_LIGHT = 0xE5000000.toInt()
    const val HIT_ICON_DARK = 0xD8000000.toInt()
    const val HIT_ICON_LIGHT = 0xD8FFFFFF.toInt()

    // Backdrop defaults
    const val DEFAULT_BLUR_RADIUS_DP = 45f
    const val MIN_BLUR_RADIUS_DP = 12f
    const val MAX_BLUR_RADIUS_DP = 64f
    const val SCRIM_DARK_ALPHA = 0.22f
    const val SCRIM_LIGHT_ALPHA = 0.14f

    // Expanded icon size defaults (multiplier on base icon sizeFraction)
    const val DEFAULT_ICON_SCALE = 0.85f
    const val MIN_ICON_SCALE = 0.60f
    const val MAX_ICON_SCALE = 1.20f

    // Coexistence modes
    const val COEXIST_MERGE = 0
    const val COEXIST_STANDALONE = 1

    // JSON keys
    const val KEY_ENABLED = "enabled"
    const val KEY_COEXIST_MODE = "coexistMode"
    const val KEY_BLUR_ENABLED = "blurEnabled"
    const val KEY_HAPTICS_ENABLED = "hapticsEnabled"
    const val KEY_PERSIST_FLASH = "persistFlash"
    const val KEY_BLUR_RADIUS_DP = "blurRadiusDp"
    const val KEY_ICON_SCALE = "iconScale"
    const val KEY_SLOTS = "slots"

    // Built-in action names
    const val ACTION_FLASH = "flash"
    const val ACTION_TIMER = "timer"
    const val ACTION_CALCULATOR = "calculator"
    const val ACTION_SCANNER = "scanner"
    const val ACTION_CAMERA = "camera"
    const val ACTION_RECORDER = "recorder"
    const val ACTION_SCREENSHOT = "screenshot"
    const val ACTION_MEMO = "memo"

    const val TYPE_BUILTIN = "builtin"
    const val TYPE_APP = "app"
    const val TYPE_SHORTCUT = "shortcut"
    const val TYPE_URL = "url"

    val VALID_BUILTINS = setOf(
        ACTION_FLASH,
        ACTION_TIMER,
        ACTION_CALCULATOR,
        ACTION_SCANNER,
        ACTION_CAMERA,
        ACTION_RECORDER,
        ACTION_SCREENSHOT,
        ACTION_MEMO,
    )

    data class QuickToolSlot(
        val type: String,
        val action: String = "",
        val pkg: String = "",
        val id: String = "",
        val url: String = "",
        val label: String = "",
    ) {
        val isFlash: Boolean get() = type == TYPE_BUILTIN && action == ACTION_FLASH

        fun toJson(): JSONObject = JSONObject().apply {
            put("t", type)
            when (type) {
                TYPE_BUILTIN -> put("a", action)
                TYPE_APP -> {
                    put("pkg", pkg)
                    if (label.isNotEmpty()) put("label", label)
                }
                TYPE_SHORTCUT -> {
                    put("pkg", pkg)
                    put("id", id)
                    if (label.isNotEmpty()) put("label", label)
                }
                TYPE_URL -> {
                    put("url", url)
                    if (label.isNotEmpty()) put("label", label)
                }
            }
        }

        fun key(): String = when (type) {
            TYPE_BUILTIN -> "builtin:$action"
            TYPE_APP -> "app:$pkg"
            TYPE_SHORTCUT -> "shortcut:$pkg:$id"
            TYPE_URL -> "url:$url"
            else -> type
        }

        companion object {
            fun builtin(action: String) = QuickToolSlot(type = TYPE_BUILTIN, action = action)

            fun fromJson(obj: JSONObject?): QuickToolSlot? {
                if (obj == null) return null
                return when (obj.optString("t")) {
                    TYPE_BUILTIN -> {
                        val a = obj.optString("a")
                        if (a in VALID_BUILTINS) QuickToolSlot(TYPE_BUILTIN, action = a) else null
                    }
                    TYPE_APP -> {
                        val pkg = obj.optString("pkg").trim()
                        if (pkg.isEmpty()) null
                        else QuickToolSlot(TYPE_APP, pkg = pkg, label = obj.optString("label"))
                    }
                    TYPE_SHORTCUT -> {
                        val pkg = obj.optString("pkg").trim()
                        val id = obj.optString("id").trim()
                        if (pkg.isEmpty() || id.isEmpty()) null
                        else QuickToolSlot(TYPE_SHORTCUT, pkg = pkg, id = id, label = obj.optString("label"))
                    }
                    TYPE_URL -> {
                        val url = obj.optString("url").trim()
                        if (url.isEmpty()) null
                        else QuickToolSlot(TYPE_URL, url = url, label = obj.optString("label"))
                    }
                    else -> null
                }
            }
        }
    }

    data class QuickToolsSettings(
        val enabled: Boolean = false,
        val coexistMode: Int = COEXIST_MERGE,
        val blurEnabled: Boolean = true,
        val hapticsEnabled: Boolean = true,
        val persistFlash: Boolean = true,
        val blurRadiusDp: Float = DEFAULT_BLUR_RADIUS_DP,
        val iconScale: Float = DEFAULT_ICON_SCALE,
        val slots: List<QuickToolSlot> = defaultSlots(),
    ) {
        fun toJson(): String = JSONObject().apply {
            put(KEY_ENABLED, enabled)
            put(KEY_COEXIST_MODE, COEXIST_MERGE)
            put(KEY_BLUR_ENABLED, true)
            put(KEY_HAPTICS_ENABLED, true)
            put(KEY_PERSIST_FLASH, true)
            put(KEY_BLUR_RADIUS_DP, DEFAULT_BLUR_RADIUS_DP.toDouble())
            put(KEY_ICON_SCALE, DEFAULT_ICON_SCALE.toDouble())
            val safeSlots = slots.ifEmpty { defaultSlots() }.take(MAX_SLOTS)
            val arr = JSONArray()
            for (slot in safeSlots) arr.put(slot.toJson())
            put(KEY_SLOTS, arr)
        }.toString()
    }

    @JvmStatic fun defaultSlots(): List<QuickToolSlot> = listOf(
        QuickToolSlot.builtin(ACTION_FLASH),
        QuickToolSlot.builtin(ACTION_TIMER),
        QuickToolSlot.builtin(ACTION_CALCULATOR),
        QuickToolSlot.builtin(ACTION_SCANNER),
    )

    @JvmStatic fun defaultJson(): String = QuickToolsSettings().toJson()

    @JvmStatic fun parse(raw: String?): QuickToolsSettings {
        val obj = runCatching { JSONObject(raw.orEmpty()) }.getOrDefault(JSONObject())
        val slotsArr = obj.optJSONArray(KEY_SLOTS)
        val parsedSlots = ArrayList<QuickToolSlot>(MAX_SLOTS)
        if (slotsArr != null) {
            for (i in 0 until slotsArr.length()) {
                if (parsedSlots.size >= MAX_SLOTS) break
                val slot = QuickToolSlot.fromJson(slotsArr.optJSONObject(i)) ?: continue
                parsedSlots.add(slot)
            }
        }
        val finalSlots = if (parsedSlots.size < MIN_SLOTS) defaultSlots() else parsedSlots
        return QuickToolsSettings(
            enabled = runCatching { obj.getBoolean(KEY_ENABLED) }.getOrDefault(false),
            coexistMode = COEXIST_MERGE,
            blurEnabled = true,
            hapticsEnabled = true,
            persistFlash = true,
            blurRadiusDp = DEFAULT_BLUR_RADIUS_DP,
            iconScale = DEFAULT_ICON_SCALE,
            slots = finalSlots,
        )
    }

    @JvmStatic fun normalizedJson(raw: String?): String = parse(raw).toJson()

    @JvmStatic fun fromPreferences(prefs: SharedPreferences): String =
        normalizedJson(prefs.getString(PREFS_KEY, null))

    @JvmStatic fun apply(prefs: SharedPreferences, raw: String?): String {
        val normalized = normalizedJson(raw)
        check(prefs.edit().putString(PREFS_KEY, normalized).commit()) {
            "Could not persist quick tools settings"
        }
        return normalized
    }
}
