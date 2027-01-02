package com.os4.musiccover.island

import android.view.View
import com.os4.musiccover.Xp

/** Only the temporary stacking hide belongs to the spring; removal and layout hiding do not. */
internal object SpringRowVisibilityPolicy {
    /**
     * [shownAtStart]: the row was visible on the spread's first frame. [nativeMoving]: the OEM
     * is still moving it toward its layout target.
     *
     * The OEM puts every row at its target before the spread's first frame (measured
     * 2026-12-10: translationY equal to ViewState.mYTranslation on every row of five spreads),
     * so a row hidden by stacking then is hidden in the settled list too. Revealed, it flew out
     * to the pile and vanished there - every such row of those spreads, eight on each open.
     * A row on screen when the spread began keeps flying though the pile takes it mid-spread,
     * and one the OEM is still moving may yet come out of the pile, so both still reveal.
     */
    fun reveal(
        visibility: Int,
        stackingHidden: Boolean,
        layoutHidden: Boolean,
        shownAtStart: Boolean,
        nativeMoving: Boolean,
    ): Boolean = visibility == 4 && stackingHidden && !layoutHidden && (shownAtStart || nativeMoving)

    fun restore(stackingHidden: Boolean, layoutHidden: Boolean): Int =
        if (stackingHidden || layoutHidden) 4 else 0
}

internal class SpringRowVisibility(private val view: View) {
    private val injector = runCatching { Xp.callMethod(view, "getInjector") }.getOrNull()
    private val state = runCatching { Xp.callMethod(view, "getViewState") }.getOrNull()
    private val stackingField = injector?.let { fieldFor(stackingFields, it.javaClass, "shouldHideDueToStacking") }
    private val hiddenField = state?.let { fieldFor(hiddenFields, it.javaClass, "hidden") }
    private var held = false

    private fun stackingHidden(): Boolean {
        val inj = injector ?: return false
        val field = stackingField ?: return false
        return runCatching { field.getBoolean(inj) }.getOrDefault(false)
    }

    private fun layoutHidden(): Boolean {
        val st = state ?: return true
        val field = hiddenField ?: return true
        return runCatching { field.getBoolean(st) }.getOrDefault(true)
    }

    private val targetField = state?.let { fieldFor(yFields, it.javaClass, "mYTranslation") }
    private var shownAtStart: Boolean? = null

    /** The OEM's translation has not reached its layout target; unknown counts as moving. */
    private fun nativeMoving(): Boolean {
        val st = state ?: return true
        val field = targetField ?: return true
        val target = runCatching { field.getFloat(st) }.getOrNull() ?: return true
        return kotlin.math.abs(view.translationY - target) > 0.5f
    }

    /** Called after the native layout, before advancing the first visible spring frame. */
    fun apply(): Boolean {
        val shown = shownAtStart ?: (view.visibility == View.VISIBLE).also { shownAtStart = it }
        if (SpringRowVisibilityPolicy.reveal(view.visibility, stackingHidden(), layoutHidden(),
                shown, nativeMoving())) {
            held = true
            view.visibility = View.VISIBLE
        }
        return view.visibility == View.VISIBLE
    }

    fun close() {
        if (held && view.visibility == View.VISIBLE) {
            view.visibility = SpringRowVisibilityPolicy.restore(stackingHidden(), layoutHidden())
        }
        held = false
    }

    private companion object {
        private val stackingFields = java.util.IdentityHashMap<Class<*>, java.lang.reflect.Field?>()
        private val hiddenFields = java.util.IdentityHashMap<Class<*>, java.lang.reflect.Field?>()
        private val yFields = java.util.IdentityHashMap<Class<*>, java.lang.reflect.Field?>()

        private fun fieldFor(
            cache: java.util.IdentityHashMap<Class<*>, java.lang.reflect.Field?>,
            cls: Class<*>,
            name: String,
        ): java.lang.reflect.Field? {
            if (cache.containsKey(cls)) return cache[cls]
            var type: Class<*>? = cls
            var found: java.lang.reflect.Field? = null
            while (type != null && found == null) {
                found = runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
                type = type.superclass
            }
            cache[cls] = found
            return found
        }
    }
}
