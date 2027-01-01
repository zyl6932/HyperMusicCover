package com.os4.musiccover.island

import android.view.View
import android.widget.ImageView

/** One dressing of a pill or disc. The OEM still supplies its background, outline and blur modes. */
internal class SfgMaterial(val snapshot: SfgSnapshot, private val light: Boolean,
                           val shortcut: Boolean = false) {
    private var original: FloatArray? = null
    private var small = 0
    private var big = 0
    private val tuned = FloatArray(SfgSnapshot.SLOTS)
    private val last = FloatArray(SfgSnapshot.SLOTS)
    private var applied = false
    private var temporaryModes = false

    /** Last successful vendor write, for the read-only ADB query. */
    val brightness: Float? get() = if (applied) last[34] else null

    /** A cold start with no notification or media row yet. Use the v1 base until one arrives. */
    fun beforeRecipe(view: ImageView): String {
        temporaryModes = true
        modes(view, true)
        view.setImageDrawable(null)
        view.background = null
        return "SFG base"
    }

    fun release(view: View) {
        if (temporaryModes) try {
            modes(view, false)
        } catch (_: ReflectiveOperationException) {
            // A missing setter may have caused the fallback itself.
        }
    }

    private fun modes(view: View, on: Boolean) {
        val mode = if (on) 1 else 0
        View::class.java.getMethod("setPassWindowBlurEnabled", java.lang.Boolean.TYPE).invoke(view, on)
        View::class.java.getMethod("setMiViewBlurMode", Integer.TYPE).invoke(view, mode)
        View::class.java.getMethod("setMiBackgroundBlurMode", Integer.TYPE).invoke(view, mode)
        View::class.java.getMethod("setMiViewMaterialType", Integer.TYPE).invoke(view, mode)
    }

    fun container(view: View, smallRadius: Int, bigRadius: Int) {
        small = smallRadius
        big = bigRadius
        if (snapshot.backgroundPercent != 100) {
            val radius = getBackground.invoke(view) as Int
            setBackground.invoke(view, snapshot.backgroundRadius(radius))
        }
    }

    /** Edit only the replay copy. Defer glass until the element's size and blur are in place. */
    fun replay(name: String, args: Array<Any?>): Boolean {
        when (name) {
            "setMiGlassCompat" -> {
                original = args.firstOrNull { it is FloatArray } as? FloatArray
                return false
            }
            "setMiGlassBlurRadius" -> {
                val i = args.indexOfFirst { it is Int }
                if (i >= 0 && args.getOrNull(i + 1) is Int) {
                    small = snapshot.glassRadius(args[i] as Int)
                    big = snapshot.glassRadius(args[i + 1] as Int)
                    return false
                }
            }
            "setMiBackgroundBlurRadiusCompat" -> {
                val i = args.indexOfFirst { it is Int }
                if (i >= 0) args[i] = snapshot.backgroundRadius(args[i] as Int)
            }
            "applyElementViewBlend" -> {
                val i = args.indexOfFirst { it is IntArray }
                if (i >= 0 && snapshot.strength > 0f) {
                    val colors = args[i] as IntArray
                    args[i] = IntArray(colors.size) { snapshot.blend(colors[it]) }
                }
            }
        }
        return true
    }

    fun apply(view: View, doze: Float) {
        size(view)
        setRadii.invoke(view, small, big)
        frame(view, doze)
    }

    /** Keep each element's own mix, radii and glass base throughout the fade. */
    fun dozeFrame(view: View, doze: Float) {
        try {
            frame(view, doze)
        } catch (_: ReflectiveOperationException) {
            // Keep the last valid frame if the OEM rejects a transient size.
        }
    }

    fun size(view: View) {
        if (view.width <= 0 || view.height <= 0) return
        try {
            setSize?.invoke(view, view.width.toFloat(), view.height.toFloat())
        } catch (_: ReflectiveOperationException) {
            // Retain the OEM's SDF limit on builds without a usable override.
        }
    }

    private fun frame(view: View, doze: Float) {
        snapshot.tuneInto(original, tuned, doze, light)
        if (applied && tuned.contentEquals(last)) return
        setGlass.invoke(view, tuned)
        tuned.copyInto(last)
        applied = true
    }

    companion object {
        const val TAG = 0x484C5347
        private val getBackground by lazy { View::class.java.getMethod("getMiBackgroundBlurRadius") }
        private val setBackground by lazy {
            View::class.java.getMethod("setMiBackgroundBlurRadius", Integer.TYPE)
        }
        private val setRadii by lazy {
            View::class.java.getMethod("setMiGlassBlurRadius", Integer.TYPE, Integer.TYPE)
        }
        private val setSize by lazy {
            runCatching {
                View::class.java.getMethod("setMiGlassSdfMaxSize", Float::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType)
            }.getOrNull()
        }
        private val setGlass by lazy { View::class.java.getMethod("setMiGlass", FloatArray::class.java) }
    }
}

/** Only full-screen doze may start a fade. A swipe during wake cannot darken the glass again. */
internal fun shortcutDoze(previous: Float, fullScreenAod: Boolean, opacity: Float): Float {
    val depth = 1f - opacity.coerceIn(0f, 1f)
    return if (fullScreenAod) depth else minOf(previous, depth)
}

/** The brighter visible button sets the latest point where the islands must be home.
 * Without buttons, follow the system's glass depth. A late notification cannot restart a wake. */
internal fun islandDoze(previous: Float, fullScreenAod: Boolean, button: Float?, system: Float): Float {
    val depth = if (system in 0f..1f) system else button ?: if (fullScreenAod) 1f else 0f
    return if (fullScreenAod) depth else minOf(previous, depth, button ?: 1f)
}
