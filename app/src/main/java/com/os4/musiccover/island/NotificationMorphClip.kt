package com.os4.musiccover.island

import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import com.os4.musiccover.cover.CoverMorphMotion.Box
import com.os4.musiccover.Xp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Keep the glass on a rounded-rectangle outline, independently of the row's content clip.
 *
 * [deferOutline]: outline rebuilds wait for [flushOutline] instead of running at once. A spring
 * row's outline is invalidated twice a frame - its size in SpringSpreadRows' pre-draw, its covers
 * in MorphStackLayer's - and each rebuild is a Path.op against every cover, half the main thread
 * during a spread (simpleperf 2026-12-10). The owner flushes once, after both pre-draws.
 */
internal class NotificationMorphClip(
    private val row: View,
    private val clipRow: Boolean = false,
    private val deferOutline: Boolean = false,
) {
    private abstract class MorphOutline : ViewOutlineProvider() {
        abstract val morphRadius: Float
        abstract val morphHeight: Float
    }
    private var width = -1f
    private var height = -1f
    private var radius = -1f
    private val targets = ArrayList<Target>()
    private val overlap = if (clipRow) NotificationOverlapClip() else null

    init {
        if (clipRow) targets += Target(row)
        fun collect(view: View, depth: Int) {
            val name = view.javaClass.name
            if (name.contains("NotificationBackgroundView")) {
                targets += Target(view)
                return
            }
            // A grouped child's glass keeps its own shape inside the parent row's clip.
            // Giving every child's background the summary's outline duplicates the material.
            if (view !== row && name.contains("ExpandableNotificationRow") ||
                name.contains("NotificationContentView") || view !is ViewGroup || depth >= 16) return
            for (i in 0 until view.childCount) collect(view.getChildAt(i), depth + 1)
        }
        collect(row, 0)
    }

    fun apply(width: Float, height: Float, radius: Float) {
        val w = width.coerceAtLeast(0f)
        val h = height.coerceAtLeast(0f)
        val r = radius.coerceIn(0f, minOf(w, h) / 2f)
        val changed = abs(w - this.width) >= 0.5f || abs(h - this.height) >= 0.5f || abs(r - this.radius) >= 0.5f
        this.width = w
        this.height = h
        this.radius = r
        for (i in targets.indices) targets[i].apply(changed)
    }

    fun setOverlap(frame: Box?, covers: List<StackOcclusion.Shape>, enclosed: Boolean = false) {
        if (overlap?.update(frame, covers, enclosed) != true) return
        // The row is always targets[0] when it clips (clipRow).
        if (deferOutline) targets[0].pending = true else row.invalidateOutline()
    }

    /** Runs the outline rebuilds [deferOutline] held back this frame. */
    fun flushOutline() {
        for (i in targets.indices) {
            val t = targets[i]
            if (!t.pending) continue
            t.pending = false
            t.view.invalidateOutline()
        }
    }

    fun close() {
        overlap?.update(null, emptyList())
        for (i in targets.indices) targets[i].restore()
    }

    private inner class Target(val view: View) {
        var pending = false
        private var nativeOutline = view.outlineProvider
        private var nativeClip = view.clipToOutline
        private var failed = false
        private val matrix = Matrix()
        private val inverse = Matrix()
        private val bounds = RectF()
        private val provider = object : MorphOutline() {
            override val morphRadius: Float get() = radius
            override val morphHeight: Float get() = height
            override fun getOutline(view: View, outline: Outline) {
                // The OEM provider also sets the background RenderNode's actual height.
                // Preserve that work, including its native bottom clipping, on every frame.
                nativeOutline?.getOutline(view, outline)
                if (failed) return
                runCatching {
                    if (width <= 0f || height <= 0f) { outline.setEmpty(); return@runCatching }
                    if (view === row && overlap?.apply(outline, width,
                            view.clipBounds?.top?.toFloat()?.coerceAtLeast(0f) ?: 0f,
                            minOf(height, view.clipBounds?.bottom?.toFloat() ?: height), radius) == true)
                        return@runCatching
                    bounds.set(0f, 0f, width, height)
                    var localRadius = radius
                    if (view !== row) {
                        if (view.parent === row && view.translationX == 0f && view.translationY == 0f &&
                            view.scaleX == 1f && view.scaleY == 1f && view.rotation == 0f) {
                            bounds.offset(-view.left.toFloat(), -view.top.toFloat())
                        } else {
                            matrix.reset()
                            view.transformMatrixToGlobal(matrix)
                            if (!matrix.invert(inverse)) return@runCatching
                            matrix.reset()
                            row.transformMatrixToGlobal(matrix)
                            matrix.postConcat(inverse)
                            if (!matrix.rectStaysRect()) return@runCatching
                            matrix.mapRect(bounds)
                            localRadius *= minOf(bounds.width() / width, bounds.height() / height)
                        }
                    }
                    // A Path intersection loses the native round rect/radius used by glass.
                    // Keep pixel clipping on the row; the material retains a round-rect shape.
                    outline.setRoundRect(bounds.left.roundToInt(), bounds.top.roundToInt(),
                        bounds.right.roundToInt(), bounds.bottom.roundToInt(), localRadius)
                }.onFailure {
                    failed = true
                    Xp.w("MCMini: notification morph clip unavailable: $it")
                }
            }
        }

        fun apply(changed: Boolean) {
            if (failed) { restore(); return }
            val replaced = view.outlineProvider !== provider
            if (replaced) {
                nativeOutline = view.outlineProvider
                nativeClip = view.clipToOutline
                view.outlineProvider = provider
            } else if (view === row && !view.clipToOutline) nativeClip = false
            // ensureOutlineProvider deliberately leaves native glass backgrounds unclipped.
            // Only the containing row takes an ordinary Android outline clip.
            val unclippedRow = view === row && clipRow && !view.clipToOutline
            if (unclippedRow) view.clipToOutline = true
            if (changed || replaced || unclippedRow) {
                if (deferOutline) pending = true else view.invalidateOutline()
            }
            if (replaced || unclippedRow) view.invalidate()
        }

        fun restore() {
            pending = false
            if (view.outlineProvider !== provider) return
            view.outlineProvider = nativeOutline
            if (view === row && clipRow) view.clipToOutline = nativeClip
            view.invalidateOutline()
            view.invalidate()
        }
    }

    companion object {
        /** Occlusion masks must follow the rendered capsule corner too, not the native radius. */
        fun radiusOf(view: View): Float? = (view.outlineProvider as? MorphOutline)?.morphRadius
        fun heightOf(view: View): Float? = (view.outlineProvider as? MorphOutline)?.morphHeight
    }
}
