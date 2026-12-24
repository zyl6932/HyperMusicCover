// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 btm_m
package com.os4.musiccover.island

import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import com.os4.musiccover.Gen
import com.os4.musiccover.Xp
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Hyperlight's liquid glass, applied to the islands' own material layer.
 *
 * Hyperlight 1.2.4 draws notification glass on a NotificationBackgroundView and keeps that glass
 * for itself: the row's background becomes its `uf0` drawable, while a plain View never gets one.
 * The islands are plain ImageViews dressed from a recorded row recipe, so they end up with the
 * row's base tint but none of the glass. This bridge asks Hyperlight to draw its glass on the
 * island itself, using the 1.2.4 entry points (`on0.a` to apply, `nn0.d` to update, `nn0.k` to
 * remove).
 *
 * The module's classes only exist in the ClassLoader LSPosed gave it, not SystemUI's. That loader
 * is captured from any Drawable it sets as a background: LSPosed's module loader prints the
 * module APK path in toString(), which is stable across releases while the obfuscated class names
 * are not. Everything below is reflection and fails quietly - a Hyperlight that is absent, off,
 * or renamed must leave the existing recipe material alone, never take SystemUI down.
 */
internal object HyperLightGlass {
    private const val PKG = "com.kiminonawa.HyperLight"
    private const val SCENE = "interface"
    /** uh1.d()'s type for the lock screen's tagged blur background / capsule glass. */
    private const val TYPE_LOCKSCREEN = 5

    @Volatile private var loader: ClassLoader? = null
    @Volatile private var applyMethod: Method? = null
    @Volatile private var updateMethod: Method? = null
    @Volatile private var removeMethod: Method? = null
    @Volatile private var attachedMethod: Method? = null
    @Volatile private var actualSizeMethod: Method? = null
    @Volatile private var directMethod: Method? = null

    @Volatile private var liquidGlass: Boolean? = null
    private var liquidGlassAt = 0L

    /** The user's switch; the layout listener must not re-attach after it is turned off. */
    @Volatile var userEnabled = true

    private var installed = false

    /** Views already carrying our layout listener, so a re-dress does not stack another. */
    private val watched: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val lastRadius = WeakHashMap<View, Float>()
    private val layoutListeners = WeakHashMap<View, View.OnLayoutChangeListener>()
    /** Views Hyperlight is actually drawing glass on, for removeAll() and the off switch. */
    private val applied: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    /** How many times a view that was not ready has been retried. */
    private val retries = WeakHashMap<View, Int>()
    /** The last state logged for a view, so the wait/retry/ok sequence is one line each. */
    private val noted = WeakHashMap<View, String>()

    /** Captures Hyperlight's module ClassLoader from the Drawables it puts on views. */
    fun install() {
        if (installed) return
        installed = true
        runCatching {
            Xp.hookAll("sysui.mini.hl_glass_bg", View::class.java, "setBackground") { chain ->
                noteBackground(chain.args.firstOrNull() as? Drawable)
                chain.proceed()
            }
        }.onFailure { Xp.w("MCMini: Hyperlight glass loader hook unavailable: $it") }
    }

    /** A Drawable from Hyperlight: remember its loader and drop the resolved entries. */
    fun noteBackground(drawable: Drawable?) {
        if (loader != null || drawable == null) return
        val candidate = drawable.javaClass.classLoader ?: return
        if (PKG !in candidate.toString()) return
        loader = candidate
        applyMethod = null
        updateMethod = null
        removeMethod = null
        attachedMethod = null
        actualSizeMethod = null
        directMethod = null
        liquidGlass = null
        Xp.log("MCMini: Hyperlight glass loader captured")
    }

    /** Hyperlight's own "使用液态玻璃" master switch, cached briefly for morph frames. */
    fun liquidGlassEnabled(): Boolean {
        val now = SystemClock.uptimeMillis()
        liquidGlass?.let { if (now - liquidGlassAt < 1000L) return it }
        val cl = loader ?: return false
        val value = runCatching {
            val cache = Class.forName("com.kiminonawa.HyperLight.utils.datamanagement.ConfigCache",
                false, cl)
            val get = cache.getDeclaredMethod("getBoolean", String::class.java,
                Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            get.invoke(null, "enable_real_liquid_glass", false) as Boolean
        }.getOrDefault(false)
        liquidGlass = value
        liquidGlassAt = now
        return value
    }

    /** Whether this view already carries Hyperlight's glass (nn0.f). Diagnostics only. */
    fun isAttached(view: View): Boolean {
        val cl = loader ?: return false
        val m = attachedMethod ?: runCatching {
            Class.forName("nn0", false, cl).getDeclaredMethod("f", View::class.java)
                .apply { isAccessible = true }
        }.getOrNull() ?: return false
        attachedMethod = m
        return runCatching { m.invoke(null, view) as Boolean }.getOrDefault(false)
    }

    /** Ask Hyperlight to draw its liquid glass on [view], retaining the recorded base material. */
    fun apply(view: View, radiusPx: Float): Boolean =
        applyWith(view, radiusPx, TYPE_LOCKSCREEN, SCENE)

    /**
     * Hyperlight's lock-screen shortcut-button recipe (`r21.c` / `gf` case 3).
     *
     * The small island's children are laid out by hand during a squeeze. Without nn0.p, uf0
     * reads their measured size; a layout-only child can be 180x180 on screen but still have a
     * measured size of 0x0, so draw() returns before producing any pixels. nn0.p makes uf0 use
     * the actual width/height instead.
     */
    fun applySmallIsland(view: View, radiusPx: Float): Boolean =
        applyWith(view, radiusPx, TYPE_LOCKSCREEN, SCENE, useActualSize = true)

    /** on0.a with an explicit flag and scene, retaining both across readiness retries. */
    fun applyWith(view: View, radiusPx: Float, flag: Int, scene: String,
                  useActualSize: Boolean = false): Boolean {
        val cl = loader ?: return false
        if (!userEnabled || !liquidGlassEnabled()) return false
        if (!ready(view)) {
            note(view, "hl-wait")
            retry(view, radiusPx, flag, scene, useActualSize)
            return false
        }
        val method = applyMethod ?: runCatching {
            // on0.a(float radius, int flag, View view, String scene)
            Class.forName("on0", false, cl).declaredMethods.firstOrNull { m ->
                m.name == "a" && m.parameterTypes.size == 4 &&
                    m.parameterTypes[0] == Float::class.javaPrimitiveType &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[2] == View::class.java &&
                    m.parameterTypes[3] == String::class.java
            }?.apply { isAccessible = true }
        }.getOrNull() ?: return false
        applyMethod = method
        if (useActualSize) {
            val actualSize = actualSizeMethod ?: runCatching {
                Class.forName("nn0", false, cl).getDeclaredMethod("p", View::class.java)
                    .apply { isAccessible = true }
            }.getOrNull()
            if (actualSize == null) {
                // Measuring ShortcutDisc's children is the compatibility fallback; 1.2.4 has p.
                note(view, "hl-actual-size-missing")
            } else {
                actualSizeMethod = actualSize
                runCatching { actualSize.invoke(null, view) }
                    .onFailure { note(view, "hl-actual-size-fail") }
            }
        }
        val radius = if (useActualSize) minOf(view.width, view.height) / 2f
            else radiusOf(view, radiusPx)
        val ok = runCatching {
            method.invoke(null, radius, flag, view, scene)
            true
        }.getOrDefault(false)
        if (ok) {
            applied.add(view)
            retries.remove(view)
            watch(view)
            note(view, "hl-ok flag=$flag scene=$scene actual=$useActualSize")
        } else {
            note(view, "hl-fail flag=$flag scene=$scene actual=$useActualSize")
        }
        return ok
    }

    /**
     * The 8-argument renderer itself (1.2.4's `nn0.c`), retained for diagnostics only.
     * Its fourth argument is the glass type passed to `uf0.A(int)`, not a size tier.
     */
    fun applyDirect(view: View, radiusPx: Float, type: Int, scene: String): Boolean {
        val cl = loader ?: return false
        if (!userEnabled || !liquidGlassEnabled()) return false
        if (!ready(view)) return false
        val method = directMethod ?: runCatching {
            Class.forName("nn0", false, cl).declaredMethods.firstOrNull { m ->
                m.name == "c" && m.parameterTypes.size == 8 &&
                    m.parameterTypes[0] == View::class.java &&
                    m.parameterTypes[1] == Float::class.javaPrimitiveType &&
                    m.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[3] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[4] == String::class.java &&
                    m.parameterTypes[5] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[7] == Int::class.javaPrimitiveType
            }?.apply { isAccessible = true }
        }.getOrNull() ?: return false
        directMethod = method
        val ok = runCatching {
            method.invoke(null, view, radiusOf(view, radiusPx), false, type, scene,
                false, null, -1)
            true
        }.getOrDefault(false)
        if (ok) {
            applied.add(view)
            watch(view)
            note(view, "hl-direct-ok type=$type")
        } else {
            note(view, "hl-direct-fail")
        }
        return ok
    }

    /** Native 42-float glass for the ordinary shortcut discs and as a compatibility fallback. */
    fun applyNative(view: View, sysuiLoader: ClassLoader): Boolean {
        if (!userEnabled || !liquidGlassEnabled()) return false
        if (!ready(view)) return false
        val cl = loader ?: return false
        val params = runCatching {
            val provider = Class.forName("xg1", false, cl)
            var found: FloatArray? = null
            // k(View, boolean) is a different preset API, not a one-argument alternative.
            for (name in arrayOf("e", "i", "m")) {
                val get = provider.declaredMethods.firstOrNull { m ->
                    m.name == name && m.parameterTypes.size == 1 &&
                        m.parameterTypes[0] == View::class.java
                }?.apply { isAccessible = true } ?: continue
                val value = get.invoke(null, view) as? FloatArray
                if (value != null && value.size >= 42) {
                    found = value
                    break
                }
            }
            found
        }.getOrNull()
        if (params == null || params.size < 42) {
            note(view, "hl-native-no-params")
            return false
        }
        val ok = runCatching {
            val compat = Class.forName("com.miui.systemui.util.MiGlassCompat", false, sysuiLoader)
            val set = compat.getDeclaredMethod("setMiGlassCompat", View::class.java,
                FloatArray::class.java).apply { isAccessible = true }
            set.invoke(null, view, params)
            true
        }.getOrDefault(false)
        if (!ok) {
            note(view, "hl-native-fail")
            return false
        }
        applied.add(view)
        note(view, "hl-native-ok")
        return true
    }

    /** A view that can carry glass: attached, laid out, and with a laid-out root to host it. */
    private fun ready(view: View): Boolean {
        if (!view.isAttachedToWindow || view.width < 1 || view.height < 1) return false
        val root = view.rootView ?: return false
        return root.width > 0 && root.height > 0
    }

    /** Retry a view that is waiting for attach or its first non-zero layout, with a fixed cap. */
    private fun retry(view: View, radiusPx: Float, flag: Int, scene: String,
                      useActualSize: Boolean) {
        val count = retries[view] ?: 0
        if (count >= 5) return
        retries[view] = count + 1
        note(view, "hl-retry#${count + 1}")
        if (!view.isAttachedToWindow) {
            Gen.weakAttachState(view, object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    Gen.unattachState(v, this)
                    Gen.postOn(v) { applyWith(v, radiusPx, flag, scene, useActualSize) }
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        } else {
            Gen.postOnAnimation(view) { applyWith(view, radiusPx, flag, scene, useActualSize) }
        }
    }

    /** One line per distinct state of one view. */
    private fun note(view: View, what: String) {
        val root = view.rootView
        val bg = view.background
        val bgAlpha = when (bg) {
            is android.graphics.drawable.GradientDrawable ->
                android.graphics.Color.alpha(bg.color?.defaultColor ?: 0)
            is android.graphics.drawable.ColorDrawable -> android.graphics.Color.alpha(bg.color)
            null -> 0
            else -> -1
        }
        val state = "$what ${view.javaClass.simpleName} ${view.width}x${view.height}" +
            " measured=${view.measuredWidth}x${view.measuredHeight}" +
            " attached=${view.isAttachedToWindow} root=${root?.width}x${root?.height}" +
            " parent=${(view.parent as? ShortcutDisc)?.glassInfo() ?: view.parent?.javaClass?.simpleName}" +
            " bg=${bg?.javaClass?.simpleName}/$bgAlpha" +
            " clip=${view.clipToOutline} a=${view.alpha}"
        if (noted[view] == state) return
        noted[view] = state
        Xp.log("MCMini: $state")
    }

    /** Re-applies on a size change; nn0.d updates an existing uf0 or posts a fresh attach. */
    fun update(view: View, radiusPx: Float) {
        if (!userEnabled) return
        val cl = loader ?: return
        val method = updateMethod ?: runCatching {
            Class.forName("nn0", false, cl).declaredMethods.firstOrNull { m ->
                m.name == "d" && m.parameterTypes.size == 4 &&
                    m.parameterTypes[0] == Float::class.javaPrimitiveType &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[2] == View::class.java &&
                    m.parameterTypes[3] == String::class.java
            }?.apply { isAccessible = true }
        }.getOrNull() ?: return
        updateMethod = method
        val radius = if ((view.parent as? ShortcutDisc)?.isSmallIsland == true)
            minOf(view.width, view.height) / 2f else radiusOf(view, radiusPx)
        runCatching { method.invoke(null, radius, TYPE_LOCKSCREEN, view, SCENE) }
    }

    /** Puts the view's original background back (nn0.k) and unregisters our layout listener. */
    fun remove(view: View) {
        applied.remove(view)
        retries.remove(view)
        watched.remove(view)
        lastRadius.remove(view)
        layoutListeners.remove(view)?.let { Gen.unlayoutChange(view, it) }
        val cl = loader ?: return
        val method = removeMethod ?: runCatching {
            Class.forName("nn0", false, cl).getDeclaredMethod("k", View::class.java)
                .apply { isAccessible = true }
        }.getOrNull() ?: return
        removeMethod = method
        runCatching { method.invoke(null, view) }
    }

    /** Every view this bridge put glass on, e.g. when the HMC switch goes off. */
    fun removeAll() {
        for (view in applied.toList()) remove(view)
    }

    /** The HMC switch went off: stop the listeners' work and take the glass off. */
    fun setSwitchEnabled(enabled: Boolean) {
        userEnabled = enabled
        if (!enabled) {
            liquidGlass = null
            removeAll()
        }
    }

    private fun radiusOf(view: View, fallback: Float): Float {
        val height = view.height
        if (height > 0) return height / 2f
        return if (fallback > 0f) fallback else 27f * view.resources.displayMetrics.density
    }

    /** Keep the glass radius in step with pill morphs and small-island squeeze frames. */
    private fun watch(view: View) {
        if (!watched.add(view)) return
        val listener = View.OnLayoutChangeListener { v, left, top, right, bottom,
                                                      oldLeft, oldTop, oldRight, oldBottom ->
            if (!userEnabled) return@OnLayoutChangeListener
            val width = right - left
            val height = bottom - top
            if (width <= 0 || height <= 0 ||
                (width == oldRight - oldLeft && height == oldBottom - oldTop)) {
                return@OnLayoutChangeListener
            }
            val radius = if ((v.parent as? ShortcutDisc)?.isSmallIsland == true)
                minOf(width, height) / 2f else height / 2f
            val last = lastRadius[v]
            if (last == null || abs(last - radius) >= 1f) {
                lastRadius[v] = radius
                update(v, radius)
            }
        }
        layoutListeners[view] = listener
        Gen.layoutChange(view, listener)
    }
}
