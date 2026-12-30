package com.os4.musiccover.quicktools

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle
import com.os4.musiccover.Gen
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Asynchronous loader for authentic system lock screen shortcut icons and external app/shortcut
 * icons. Resolves official HyperOS lock screen shortcut drawables from each system app's
 * `miui_keyguard_shortcuts` XML metadata first, then falls back to SystemUI drawables.
 *
 * Only the resting circular anchor ring uses a geometric stroke Drawable; all tool slots use
 * system-provided drawables with zero main-thread resource/XML I/O.
 */
internal object QuickToolsIcons {

    const val OFFICIAL_ICON_ALPHA = 0.8f
    const val SIZE_FRACTION_KEYGUARD_XML = 0.84f
    const val SIZE_FRACTION_SCAN = 0.72f
    const val SIZE_FRACTION_STANDARD = 0.62f
    const val SIZE_FRACTION_RING = 0.58f

    internal data class LoadedIcon(
        val drawable: Drawable,
        val monochrome: Boolean,
        val hasBuiltInAlpha: Boolean,
        val sizeFraction: Float,
    )

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val META_SHORTCUTS = "miui_keyguard_shortcuts"
    private const val SYSUI_PKG = "com.android.systemui"

    private data class BuiltinSpec(
        val preferredDrawables: List<Pair<String, String>> = emptyList(),
        val shortcutPkg: String? = null,
        val shortcutTag: String? = null,
        val sysuiDrawables: List<String> = emptyList(),
        val extraDrawables: List<Pair<String, String>> = emptyList(),
        val fallbackAppPkg: String? = null,
    )

    private val BUILTIN_SPECS = mapOf(
        QuickToolsConfig.ACTION_FLASH to BuiltinSpec(
            shortcutPkg = "miui.systemui.plugin",
            shortcutTag = "FLASHLIGHT_SET",
            sysuiDrawables = listOf(
                "miui_keyguard_left_view_torchlight",
                "vd_flashlight",
                "ic_qs_flashlight_disabled",
                "qs_flashlight_icon_off",
                "ic_cc_qs_flashlight_off",
            ),
            extraDrawables = listOf("miui.systemui.plugin" to "mi_keyguard_flashlight_icon"),
        ),
        "flash_on" to BuiltinSpec(
            shortcutPkg = "miui.systemui.plugin",
            shortcutTag = "FLASHLIGHT_SET",
            sysuiDrawables = listOf(
                "ic_cc_qs_flashlight_on",
                "ic_qs_flashlight_enabled",
                "qs_flashlight_icon_on",
                "miui_keyguard_left_view_torchlight",
                "vd_flashlight",
            ),
            extraDrawables = listOf("miui.systemui.plugin" to "mi_keyguard_flashlight_icon"),
        ),
        QuickToolsConfig.ACTION_TIMER to BuiltinSpec(
            shortcutPkg = "com.android.deskclock",
            shortcutTag = "TIMER_3",
            sysuiDrawables = listOf("ic_alarm", "ic_clock_black_24dp", "stat_keyguard_alarm_white"),
            fallbackAppPkg = "com.android.deskclock",
        ),
        QuickToolsConfig.ACTION_CALCULATOR to BuiltinSpec(
            shortcutPkg = "com.miui.calculator",
            shortcutTag = "CALCULATOR_TITLE",
            fallbackAppPkg = "com.miui.calculator",
        ),
        QuickToolsConfig.ACTION_SCANNER to BuiltinSpec(
            preferredDrawables = listOf("com.xiaomi.scanner" to "code_scan"),
            shortcutPkg = "com.xiaomi.scanner",
            shortcutTag = null,
            sysuiDrawables = listOf(
                "miuix_action_icon_scan_dark",
                "ic_qr_code_scanner",
                "gxzw_quick_open_qr_code",
            ),
            extraDrawables = listOf(
                "com.xiaomi.scanner" to "ic_scancode",
            ),
            fallbackAppPkg = "com.xiaomi.scanner",
        ),
        QuickToolsConfig.ACTION_CAMERA to BuiltinSpec(
            shortcutPkg = "com.android.camera",
            shortcutTag = "CAMERA_CAPTURE",
            sysuiDrawables = listOf("ic_camera", "vd_camera", "camera_icon", "ic_device_camera"),
            fallbackAppPkg = "com.android.camera",
        ),
        QuickToolsConfig.ACTION_RECORDER to BuiltinSpec(
            shortcutPkg = "com.android.soundrecorder",
            shortcutTag = "SOUNDRECORDER_CREATE",
            sysuiDrawables = listOf("ic_screenrecord", "qs_record_issue_icon_off"),
            fallbackAppPkg = "com.android.soundrecorder",
        ),
        QuickToolsConfig.ACTION_SCREENSHOT to BuiltinSpec(
            sysuiDrawables = listOf("ic_qs_screenshot"),
        ),
        QuickToolsConfig.ACTION_MEMO to BuiltinSpec(
            shortcutPkg = "com.miui.notes",
            shortcutTag = "NOTES_CREATE_NOTE",
            sysuiDrawables = listOf("ic_note_task_shortcut_keyguard", "ic_qs_notes"),
            fallbackAppPkg = "com.miui.notes",
        ),
        "link" to BuiltinSpec(
            sysuiDrawables = listOf("ic_menu_share", "ic_link"),
        ),
    )

    private data class CachedIcon(
        val drawable: Drawable,
        val monochrome: Boolean,
        val hasBuiltInAlpha: Boolean,
        val sizeFraction: Float,
    )

    private val iconCache = ConcurrentHashMap<String, CachedIcon>()
    private val loading = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var iconExecutor = Gen.executor("mc-qt-icons")

    /** Clears caches on retirement. */
    fun clearCache() {
        iconCache.clear()
        loading.clear()
    }

    /** Creates a crisp hollow circular ring drawable for the resting anchor. */
    fun createRingDrawable(density: Float): Drawable = RingDrawable(density)

    /** Preloads all configured slot icons + flashlight on/off icons off the main thread. */
    fun preload(context: Context, slots: List<QuickToolsConfig.QuickToolSlot>, onReady: () -> Unit) {
        getBuiltinIcon(context, QuickToolsConfig.ACTION_FLASH, onReady)
        getBuiltinIcon(context, "flash_on", onReady)
        for (slot in slots) {
            getSlotIcon(context, slot, onReady)
        }
    }

    /**
     * Returns a fresh mutable drawable for [slot] if cached, along with tint/alpha/proportion
     * metadata. Triggers async loading on cache miss.
     */
    fun getSlotIcon(
        context: Context,
        slot: QuickToolsConfig.QuickToolSlot,
        onReady: () -> Unit,
    ): LoadedIcon? {
        return when (slot.type) {
            QuickToolsConfig.TYPE_BUILTIN -> getBuiltinIcon(context, slot.action, onReady)
            QuickToolsConfig.TYPE_URL -> getBuiltinIcon(context, "link", onReady)
            else -> getExternalIcon(context, slot, onReady)
        }
    }

    /** Returns a fresh mutable drawable for a built-in action key (e.g. "flash", "flash_on", "timer"). */
    fun getBuiltinIcon(
        context: Context,
        action: String,
        onReady: () -> Unit,
    ): LoadedIcon? {
        val key = "builtin:$action"
        iconCache[key]?.let {
            return LoadedIcon(cloneDrawable(context, it.drawable), it.monochrome, it.hasBuiltInAlpha, it.sizeFraction)
        }
        if (!loading.add(key)) return null
        val app = context.applicationContext
        scheduleLoad(key) {
            val loaded = loadBuiltin(app, action)
            if (loaded != null) {
                iconCache[key] = loaded
                Gen.post(onReady)
            }
        }
        return null
    }

    private fun getExternalIcon(
        context: Context,
        slot: QuickToolsConfig.QuickToolSlot,
        onReady: () -> Unit,
    ): LoadedIcon? {
        val key = slot.key()
        iconCache[key]?.let {
            return LoadedIcon(cloneDrawable(context, it.drawable), it.monochrome, it.hasBuiltInAlpha, it.sizeFraction)
        }
        if (!loading.add(key)) return null
        val app = context.applicationContext
        scheduleLoad(key) {
            val loaded = loadExternal(app, slot)
            if (loaded != null) {
                iconCache[key] = CachedIcon(
                    loaded,
                    monochrome = false,
                    hasBuiltInAlpha = false,
                    sizeFraction = SIZE_FRACTION_STANDARD,
                )
                Gen.post(onReady)
            }
        }
        return null
    }

    private fun scheduleLoad(key: String, task: () -> Unit) {
        val exec = iconExecutor
        try {
            exec.execute {
                try {
                    task()
                } catch (_: Throwable) {
                    // Fallback gracefully on any resource or IPC error.
                } finally {
                    loading.remove(key)
                }
            }
        } catch (_: Throwable) {
            loading.remove(key)
            iconExecutor = Gen.executor("mc-qt-icons")
        }
    }

    private fun cloneDrawable(context: Context, d: Drawable): Drawable =
        d.constantState?.newDrawable(context.resources)?.mutate() ?: d.mutate()

    private fun loadBuiltin(context: Context, action: String): CachedIcon? {
        val spec = BUILTIN_SPECS[action] ?: return null
        // 0. Preferred exact drawables (e.g. Xiaomi scanner 4-corner viewfinder `code_scan`).
        for ((pkg, name) in spec.preferredDrawables) {
            loadDrawableByName(context, pkg, name)?.let {
                return if (name == "code_scan") {
                    CachedIcon(it, monochrome = true, hasBuiltInAlpha = true, sizeFraction = SIZE_FRACTION_SCAN)
                } else {
                    CachedIcon(it, monochrome = true, hasBuiltInAlpha = false, sizeFraction = SIZE_FRACTION_STANDARD)
                }
            }
        }
        // 1. Official HyperOS lock screen shortcut icon from app's miui_keyguard_shortcuts XML.
        if (spec.shortcutPkg != null) {
            loadFromKeyguardShortcutXml(context, spec.shortcutPkg, spec.shortcutTag)?.let {
                return CachedIcon(it, monochrome = true, hasBuiltInAlpha = true, sizeFraction = SIZE_FRACTION_KEYGUARD_XML)
            }
        }
        // 2. Named drawables in known system packages (e.g. miui.systemui.plugin).
        for ((pkg, name) in spec.extraDrawables) {
            loadDrawableByName(context, pkg, name)?.let {
                return when (name) {
                    "mi_keyguard_flashlight_icon" ->
                        CachedIcon(it, monochrome = true, hasBuiltInAlpha = true, sizeFraction = SIZE_FRACTION_KEYGUARD_XML)
                    "code_scan" ->
                        CachedIcon(it, monochrome = true, hasBuiltInAlpha = true, sizeFraction = SIZE_FRACTION_SCAN)
                    else ->
                        CachedIcon(it, monochrome = true, hasBuiltInAlpha = false, sizeFraction = SIZE_FRACTION_STANDARD)
                }
            }
        }
        // 3. SystemUI built-in lock screen / QS vector drawables.
        for (name in spec.sysuiDrawables) {
            loadDrawableByName(context, SYSUI_PKG, name)?.let {
                return CachedIcon(it, monochrome = true, hasBuiltInAlpha = false, sizeFraction = SIZE_FRACTION_STANDARD)
            }
        }
        // 4. Android framework fallback for links.
        if (action == "link") {
            runCatching { context.getDrawable(android.R.drawable.ic_menu_share) }.getOrNull()?.let {
                return CachedIcon(it, monochrome = true, hasBuiltInAlpha = false, sizeFraction = SIZE_FRACTION_STANDARD)
            }
        }
        // 5. System app launcher icon as last resort.
        if (spec.fallbackAppPkg != null) {
            runCatching { context.packageManager.getApplicationIcon(spec.fallbackAppPkg) }.getOrNull()?.let {
                return CachedIcon(it, monochrome = false, hasBuiltInAlpha = false, sizeFraction = SIZE_FRACTION_STANDARD)
            }
        }
        return null
    }

    /**
     * Parses `<meta-data android:name="miui_keyguard_shortcuts" android:resource="@xml/..."/>`
     * identically to HyperOS's lock screen shortcut plugin to fetch the exact monochrome system
     * shortcut icon for [pkg] / [targetTag].
     */
    private fun loadFromKeyguardShortcutXml(
        context: Context,
        pkg: String,
        targetTag: String?,
    ): Drawable? = runCatching {
        val pm = context.packageManager
        val appInfo = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
        val xmlResId = appInfo.metaData?.getInt(META_SHORTCUTS, 0) ?: 0
        if (xmlResId == 0) return@runCatching null
        val res = pm.getResourcesForApplication(appInfo)
        val parser = res.getXml(xmlResId)
        var fallbackIconRef: String? = null
        var matchedIconRef: String? = null
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "intent") {
                    val tag = parser.getAttributeValue(ANDROID_NS, "tag")
                    val iconRef = parser.getAttributeValue(ANDROID_NS, "icon")
                    if (!iconRef.isNullOrEmpty()) {
                        if (fallbackIconRef == null) fallbackIconRef = iconRef
                        if (targetTag != null && tag == targetTag) {
                            matchedIconRef = iconRef
                            break
                        }
                    }
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }
        val chosen = matchedIconRef ?: fallbackIconRef ?: return@runCatching null
        resolveIconRef(res, pkg, chosen)
    }.getOrNull()

    private fun resolveIconRef(res: Resources, pkg: String, ref: String): Drawable? {
        val clean = ref.trim()
        val id = when {
            clean.startsWith("@") -> {
                val body = clean.substring(1)
                body.toIntOrNull() ?: run {
                    val slash = body.indexOf('/')
                    if (slash > 0) {
                        res.getIdentifier(body.substring(slash + 1), body.substring(0, slash), pkg)
                    } else {
                        res.getIdentifier(body, "drawable", pkg)
                    }
                }
            }
            else -> clean.toIntOrNull() ?: res.getIdentifier(clean, "drawable", pkg)
        }
        if (id == 0) return null
        return runCatching { res.getDrawable(id, null) }.getOrNull()
    }

    private fun loadDrawableByName(context: Context, pkg: String, name: String): Drawable? = runCatching {
        val res = if (pkg == context.packageName) context.resources
        else context.packageManager.getResourcesForApplication(pkg)
        val id = res.getIdentifier(name, "drawable", pkg)
        if (id == 0) null else res.getDrawable(id, null)
    }.getOrNull()

    private fun loadExternal(context: Context, slot: QuickToolsConfig.QuickToolSlot): Drawable? {
        val pm = context.packageManager
        return when (slot.type) {
            QuickToolsConfig.TYPE_APP -> runCatching { pm.getApplicationIcon(slot.pkg) }.getOrNull()
            QuickToolsConfig.TYPE_SHORTCUT -> runCatching {
                val la = context.getSystemService(LauncherApps::class.java) ?: return@runCatching null
                val q = LauncherApps.ShortcutQuery()
                    .setPackage(slot.pkg)
                    .setShortcutIds(listOf(slot.id))
                    .setQueryFlags(
                        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
                    )
                val info = la.getShortcuts(q, currentUser())?.firstOrNull()
                info?.let {
                    la.getShortcutIconDrawable(it, context.resources.displayMetrics.densityDpi)
                } ?: pm.getApplicationIcon(slot.pkg)
            }.getOrNull()
            else -> null
        }
    }

    private fun currentUser(): UserHandle = runCatching {
        val u = android.app.ActivityManager::class.java.getMethod("getCurrentUser").invoke(null) as Int
        UserHandle::class.java.getMethod("of", Int::class.javaPrimitiveType).invoke(null, u) as UserHandle
    }.getOrDefault(Process.myUserHandle())

    /** Crisp 24dp-normalized hollow ring drawable for the resting bottom-left circle anchor. */
    private class RingDrawable(private val density: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xFFFFFFFF.toInt()
            alpha = (255f * OFFICIAL_ICON_ALPHA).roundToInt()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val size = minOf(b.width(), b.height()).toFloat()
            if (size <= 0f) return
            paint.strokeWidth = (size * (2.35f / 24f)).coerceAtLeast(1.5f * density)
            val radius = size * (9.2f / 24f)
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), radius, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = (alpha * OFFICIAL_ICON_ALPHA).roundToInt().coerceIn(0, 255)
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
