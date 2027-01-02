package com.os4.musiccover.island

import android.graphics.RenderEffect
import android.graphics.Shader
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.roundToInt

/** Blur the notification templates, leaving HyperOS's wallpaper-sampling background alone. */
internal class NotificationContentBlur(private val row: View) {
    private var content = emptyList<View>()
    private var collected = false
    private var lastRadius = -1

    fun apply(radius: Float) {
        var needsCollect = !collected
        if (!needsCollect) {
            for (i in content.indices) {
                if (!content[i].isAttachedToWindow) {
                    needsCollect = true
                    break
                }
            }
        }
        if (needsCollect) {
            clear()
            content = contentViews(row)
            collected = true
            lastRadius = -1
        }
        if (content.isEmpty()) return
        // Callers compensate for row scale; radius is in this content layer's own pixels.
        val next = quantize(radius)
        if (next == lastRadius) return
        lastRadius = next
        // DECAL avoids stretching text pixels into a rectangular fringe, as MiniCardMorph does.
        val effect = cachedBlur(next)
        for (i in content.indices) {
            val view = content[i]
            runCatching { view.setRenderEffect(effect) }
            if (effect == null) owners.remove(view) else owners[view] = this
        }
    }

    fun clear() {
        if (lastRadius == 0) return
        for (i in content.indices) {
            val view = content[i]
            if (owners[view] === this) {
                runCatching { view.setRenderEffect(null) }
                owners.remove(view)
            }
        }
        lastRadius = 0
    }

    companion object {
        private val owners = java.util.WeakHashMap<View, NotificationContentBlur>()
        private val effectCache = SparseArray<RenderEffect>()

        /** Quantize notification blur radii into coarse GPU-friendly steps to minimize VkImage churn. */
        fun quantize(radius: Float): Int {
            val r = radius.coerceAtLeast(0f)
            return when {
                r <= 3f -> 0
                r <= 11f -> 6
                r <= 24f -> 16
                r <= 44f -> 32
                else -> 56
            }
        }

        /** Finer quantization for the single lead MiniPlayerView content layer. */
        fun quantizePill(radius: Float): Int {
            val r = radius.coerceAtLeast(0f)
            return when {
                r < 0.5f -> 0
                r <= 8f -> r.roundToInt().coerceAtLeast(1)
                r <= 24f -> (r / 2f).roundToInt() * 2
                else -> ((r / 4f).roundToInt() * 4).coerceAtMost(88)
            }
        }

        fun cachedBlur(quantizedRadius: Int): RenderEffect? {
            if (quantizedRadius <= 0) return null
            return effectCache[quantizedRadius]
                ?: RenderEffect.createBlurEffect(
                    quantizedRadius.toFloat(),
                    quantizedRadius.toFloat(),
                    Shader.TileMode.DECAL,
                ).also { effectCache.put(quantizedRadius, it) }
        }

        fun contentViews(root: View): List<View> {
            if (!root.javaClass.name.contains("ExpandableNotificationRow")) return emptyList()
            return NotificationBlurTargets.collect(root, { view ->
                val name = view.javaClass.name
                val parentName = (view.parent as? View)?.javaClass?.name.orEmpty()
                when {
                    view !== root && view.visibility != View.VISIBLE ->
                        NotificationBlurTargets.Kind.EXCLUDED
                    view is ViewStub || name.contains("NotificationBackground") ||
                        name.contains("FakeShadow") || name.contains("NotificationGuts") ->
                        NotificationBlurTargets.Kind.EXCLUDED
                    parentName.contains("NotificationContentView") ->
                        NotificationBlurTargets.Kind.CONTENT
                    name.contains("NotificationContentView") ->
                        if (view is ViewGroup && view.childCount > 0) NotificationBlurTargets.Kind.CONTAINER
                        else NotificationBlurTargets.Kind.CONTENT
                    name.contains("NotificationHeaderView") ||
                        view is ImageView || view is TextView -> NotificationBlurTargets.Kind.CONTENT
                    else -> NotificationBlurTargets.Kind.CONTAINER
                }
            }, { view -> if (view is ViewGroup) (0 until view.childCount).map(view::getChildAt) else emptyList() })
        }
    }
}
