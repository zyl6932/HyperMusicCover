package com.os4.musiccover.island

import android.view.View
import com.os4.musiccover.Xp
import com.os4.musiccover.cover.CoverMorphMotion.Box
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** A render override with a separately tracked OEM destination, including writes during reversal. */
internal class RowRenderProperty(private val view: View, name: String) {
    private val methods = methodsFor(view.javaClass, name)
    private val state = SpringRenderValue(current())
    private fun current() = (methods.first.invoke(view) as Number).toFloat()
    fun read(): Float = state.read(current())
    fun isWrite(): Boolean = state.isWrite(current())
    fun write(value: Float) { methods.second.invoke(view, value); state.written(value) }
    fun restore() { methods.second.invoke(view, read()) }

    private companion object {
        private val methodCache = IdentityHashMap<Class<*>, HashMap<String, Pair<Method, Method>>>()
        private fun methodsFor(cls: Class<*>, name: String): Pair<Method, Method> {
            val byName = methodCache.getOrPut(cls) { HashMap() }
            return byName.getOrPut(name) {
                cls.getMethod("getSuper$name") to cls.getMethod("setSuper$name", Float::class.javaPrimitiveType)
            }
        }
    }
}

/** Keep notification glass and content in the native stack throughout a spring morph. */
internal class NativeRowMorph(private val view: View) {
    private val x = RowRenderProperty(view, "TranslationX")
    private val y = RowRenderProperty(view, "TranslationY")
    private val sx = RowRenderProperty(view, "ScaleX")
    private val sy = RowRenderProperty(view, "ScaleY")
    private val alpha = RowRenderProperty(view, "Alpha")
    private val transitionAlpha = RowRenderProperty(view, "TransitionAlpha")
    private val xy = IntArray(2)
    private val state = Xp.callMethod(view, "getViewState")
    private val injector = Xp.getObjectField(state, "mInjector")
    private val folmeAlphaField = findField(injector.javaClass, "folmeAlpha")
    private val extTransitionAlpha = findMethod(view.javaClass, "getExtTransitionAlpha")
    private val onPropertiesUpdateMethod = findMethod(view.javaClass, "onPropertiesUpdate")
    private var written = false
    private val backgroundClip = NotificationMorphClip(view)
    private val visibility = SpringRowVisibility(view)

    fun clip(width: Float, height: Float, radius: Float) = backgroundClip.apply(width, height, radius)

    fun restBox(height: Float): Box? {
        val parent = view.parent as? View ?: return null
        parent.getLocationOnScreen(xy)
        val scaleX = sx.read()
        val scaleY = sy.read()
        return Box(xy[0] - parent.scrollX + view.left + x.read() + view.pivotX * (1f - scaleX),
            xy[1] - parent.scrollY + view.top + y.read() + view.pivotY * (1f - scaleY),
            view.width * scaleX, height * scaleY)
    }

    fun place(box: Box, scale: Float, opacity: Float) {
        val parent = view.parent as? View ?: return
        visibility.apply()
        // Read before writing, so a late OEM update becomes the destination, never our pose.
        x.read(); y.read(); sx.read(); sy.read(); alpha.read(); transitionAlpha.read()
        parent.getLocationOnScreen(xy)
        written = true
        sx.write(scale)
        sy.write(scale)
        x.write(box.x - (xy[0] - parent.scrollX + view.left) - view.pivotX * (1f - scale))
        y.write(box.y - (xy[1] - parent.scrollY + view.top) - view.pivotY * (1f - scale))
        // The aggregate island's row can still have numStateAlpha=0 during the whole flight.
        // Bypass only that factor, just as SpringSpreadRows does for ordinary notifications.
        val folme = folmeAlphaField?.let { (it.get(injector) as Number).toFloat() }
            ?: (Xp.getObjectField(injector, "folmeAlpha") as Number).toFloat()
        val ext = extTransitionAlpha?.let { (it.invoke(view) as Number).toFloat() }
            ?: (Xp.callMethod(view, "getExtTransitionAlpha") as Number).toFloat()
        alpha.write(view.alpha * folme)
        transitionAlpha.write(view.transitionAlpha * ext * opacity.coerceIn(0f, 1f))
    }

    fun close() {
        backgroundClip.close()
        if (!written) { visibility.close(); return }
        for (property in listOf(x, y, sx, sy, alpha, transitionAlpha)) runCatching { property.restore() }
        val m = onPropertiesUpdateMethod
        if (m != null) runCatching { m.invoke(view) }
        else runCatching { Xp.callMethod(view, "onPropertiesUpdate") }
        visibility.close()
        written = false
    }

    private companion object {
        private fun findMethod(cls: Class<*>, name: String): Method? = runCatching { cls.getMethod(name) }.getOrNull()
        private fun findField(cls: Class<*>, name: String): Field? {
            var type: Class<*>? = cls
            while (type != null) {
                val found = runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
                if (found != null) return found
                type = type.superclass
            }
            return null
        }
    }
}
