package com.os4.musiccover.island

import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** Read-only OEM render metadata, with class-level reflection handles resolved once. */
internal class StackRowGeometry(private val view: View) {
    private val h = handlesFor(view.javaClass)

    private fun number(method: Method?, fallback: Float): Float =
        runCatching { (method?.invoke(view) as? Number)?.toFloat() }.getOrNull()
            ?.takeIf { it.isFinite() } ?: fallback

    fun height(): Float = number(h.actualHeight, view.height.toFloat()).coerceIn(0f, view.height.coerceAtLeast(0).toFloat())
    fun visibleBottom(): Float = StackOcclusion.visibleBottom(height(), number(h.clipBottom, 0f),
        number(h.extClipBottom, 0f), runCatching { (h.minimumClipHeight?.get(view) as? Number)?.toFloat() }
            .getOrNull() ?: 0f)
    fun z(): Float = view.elevation + number(h.superZ, view.translationZ)
    fun alpha(): Float {
        val la = view.alpha
        val lta = view.transitionAlpha
        if (la <= 0.01f || lta <= 0.01f) return 0f
        return minOf(la, number(h.superAlpha, la)) * minOf(lta, number(h.superTransitionAlpha, lta))
    }
    fun radius(): Float = number(h.bgRadius, 24f * view.resources.displayMetrics.density)

    private class Handles(cls: Class<*>) {
        private fun method(cls: Class<*>, name: String): Method? = runCatching { cls.getMethod(name) }.getOrNull()
        private fun field(cls: Class<*>, name: String): Field? {
            var type: Class<*>? = cls
            while (type != null) {
                val found = runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
                if (found != null) return found
                type = type.superclass
            }
            return null
        }

        val actualHeight = method(cls, "getActualHeight")
        val clipBottom = method(cls, "getClipBottomAmount")
        val extClipBottom = method(cls, "getExtClipBottomAmount")
        val minimumClipHeight = field(cls, "mMinimumHeightForClipping")
        val superZ = method(cls, "getSuperTranslationZ")
        val superAlpha = method(cls, "getSuperAlpha")
        val superTransitionAlpha = method(cls, "getSuperTransitionAlpha")
        val bgRadius = method(cls, "getBgRadius")
    }

    private companion object {
        private val cache = IdentityHashMap<Class<*>, Handles>()
        private fun handlesFor(cls: Class<*>): Handles =
            cache[cls] ?: Handles(cls).also { cache[cls] = it }
    }
}
