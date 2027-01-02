package com.os4.musiccover.island

import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.os4.musiccover.Gen
import com.os4.musiccover.Xp
import com.os4.musiccover.cover.CoverMorphMotion.Box
import java.util.IdentityHashMap

/** A root-hosted island must still be occluded as the notification row it represents. */
internal class MorphStackLayer private constructor(
    private val mini: MiniPlayerView,
    private val row: View,
    private val group: Group,
    private val nativeOverlap: ((Box?, List<StackOcclusion.Shape>) -> Unit)?,
) {
    private var frame: Box? = null
    private var radius = 0f
    private var scale = 1f
    private var progress = 0f
    private var stackedRole = ROLE_NONE
    private var registered = false
    private var renderedZ: RowRenderProperty? = null

    fun setStackedRole(role: Int) {
        stackedRole = role
        if (role != ROLE_NONE) renderedZ = runCatching { RowRenderProperty(row, "TranslationZ") }.getOrNull()
    }

    fun update(box: Box, radius: Float, scale: Float, progress: Float) {
        frame = box
        this.radius = radius
        this.scale = scale
        this.progress = progress
        if (!registered) {
            registered = true
            group.add(this)
        }
    }

    fun close() {
        mini.clearMorphStackClip()
        nativeOverlap?.invoke(null, emptyList())
        restoreZ()
        group.remove(this)
        registered = false
        frame = null
    }

    private fun restoreZ() {
        renderedZ?.let {
            if (runCatching { Xp.callMethod(row, "onPropertiesUpdate") }.isFailure) {
                runCatching { it.restore() }
            }
        }
    }

    private fun nativeZ(native: StackRowGeometry): Float =
        renderedZ?.let { row.elevation + it.read() } ?: native.z()

    private fun shape(native: StackRowGeometry): StackOcclusion.Shape? = frame?.let { box ->
        StackOcclusion.Shape(Box(box.x, box.y, box.w,
            StackOcclusion.morphVisibleHeight(box.h, native.height(), native.visibleBottom(), scale, progress)), radius)
    }

    private class Group(private val stack: ViewGroup) {
        private val layers = LinkedHashSet<MorphStackLayer>()
        private val byRow = IdentityHashMap<View, MorphStackLayer>()
        private val geometry = IdentityHashMap<View, StackRowGeometry>()
        private val seenStamp = IdentityHashMap<View, Int>()
        private var stamp = 0
        private var observed = false
        private var springRows: SpringSpreadRows? = null
        private val xy = IntArray(2)
        private val rect = RectF()
        private val rowsBuf = ArrayList<StackOcclusion.Row<View>>()
        private val rankedBuf = ArrayList<StackOcclusion.Row<View>>()
        private val activeSortedBuf = ArrayList<StackOcclusion.Row<View>>()
        private val coversBuf = ArrayList<StackOcclusion.Shape>()

        fun add(layer: MorphStackLayer) {
            layers += layer
            orderLast()
        }

        fun remove(layer: MorphStackLayer) {
            layers -= layer
            releaseIfIdle()
        }

        fun attach(rows: SpringSpreadRows) {
            springRows = rows
            orderLast()
        }

        fun detach(rows: SpringSpreadRows) {
            if (springRows !== rows) return
            springRows = null
            releaseIfIdle()
        }

        private fun releaseIfIdle() {
            if (layers.isNotEmpty() || springRows != null) return
            if (observed) Gen.unpreDraw(stack, preDraw)
            observed = false
            geometry.clear()
            seenStamp.clear()
            byRow.clear()
            rowsBuf.clear()
            rankedBuf.clear()
            activeSortedBuf.clear()
            coversBuf.clear()
            groups.remove(stack)
        }

        fun orderLast() {
            if (layers.isEmpty() && springRows == null) return
            if (observed) Gen.unpreDraw(stack, preDraw)
            Gen.preDraw(stack, preDraw)
            observed = true
        }

        private val preDraw = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (observed) {
                    android.os.Trace.beginSection("MC stackLayer")
                    try {
                        runCatching { place() }.onFailure {
                            // A changed OEM symbol must not keep a stale mask on an island at rest.
                            for (layer in layers.toList()) {
                                layer.mini.clearMorphStackClip()
                                layer.nativeOverlap?.invoke(null, emptyList())
                                layer.restoreZ()
                            }
                            springRows?.clearOverlap()
                            Xp.w("MCMini: stack occlusion unavailable: $it")
                            if (observed) Gen.unpreDraw(stack, this)
                            observed = false
                        }
                    } finally {
                        android.os.Trace.endSection()
                    }
                }
                return true
            }
        }

        private fun place() {
            if (layers.isEmpty() && springRows == null) return
            byRow.clear()
            for (layer in layers) byRow[layer.row] = layer
            stack.getLocationOnScreen(xy)
            val viewportTop = xy[1].toFloat()
            val viewportBottom = viewportTop + stack.height.toFloat()
            val originBaseX = (xy[0] - stack.scrollX).toFloat()
            val originBaseY = (xy[1] - stack.scrollY).toFloat()
            val currentStamp = ++stamp
            val childCount = stack.childCount
            val springs = springRows
            rowsBuf.clear()
            var highest = 0f
            var hasZ = false
            for (index in 0 until childCount) {
                val view = stack.getChildAt(index) ?: continue
                if (view.visibility == View.GONE || view.width <= 0 || view.height <= 0) continue
                val layer = byRow[view]
                if (layer == null && !isStackCandidate(view.javaClass)) continue
                seenStamp[view] = currentStamp
                val native = geometry[view] ?: StackRowGeometry(view).also { geometry[view] = it }
                val z = layer?.nativeZ(native) ?: native.z()
                if (!hasZ || z > highest) {
                    highest = z
                    hasZ = true
                }
                val visible = if (layer != null)
                    layer.mini.isShown && layer.mini.alpha * layer.mini.transitionAlpha > 0.01f ||
                        layer.nativeOverlap != null && view.isShown && native.alpha() > 0.01f
                else view.isShown && native.alpha() > 0.01f
                if (!visible && layer == null) {
                    if (springs?.owns(view) == true) springs.setOverlap(view, EMPTY_BOX, emptyList(), enclosed = false)
                    continue
                }
                val shape = layer?.shape(native) ?: nativeShape(view, native, originBaseX, originBaseY)
                if (layer == null && (shape.box.y >= viewportBottom || shape.box.y + shape.box.h <= viewportTop)) {
                    if (springs?.owns(view) == true) springs.setOverlap(view, EMPTY_BOX, emptyList(), enclosed = false)
                    continue
                }
                rowsBuf.add(StackOcclusion.Row(view, z, index, shape, visible))
            }
            if (seenStamp.size > childCount + 8) {
                val it = seenStamp.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (e.value != currentStamp) {
                        geometry.remove(e.key)
                        it.remove()
                    }
                }
            }
            rankedBuf.clear()
            activeSortedBuf.clear()
            for (i in rowsBuf.indices) {
                val row = rowsBuf[i]
                val layer = byRow[row.key]
                val rankedRow = if (layer == null) {
                    row
                } else {
                    val home = when (layer.stackedRole) {
                        ROLE_FRONT -> highest + 2f
                        ROLE_REAR -> highest + 1f
                        else -> null
                    }
                    val z = StackOcclusion.morphZ(row.z, home, layer.progress)
                    // Only a temporary render override on participating rows; the OEM injector,
                    // Folme state and ordinary-row Z remain their own. Restore on every exit.
                    layer.renderedZ?.write(z - row.key.elevation)
                    row.copy(z = z)
                }
                rankedBuf.add(rankedRow)
                if (layer != null) activeSortedBuf.add(rankedRow)
            }
            if (activeSortedBuf.size > 1) activeSortedBuf.sortWith(ACTIVE_ORDER)
            if (springs != null) {
                for (i in rankedBuf.indices) {
                    val row = rankedBuf[i]
                    if (!springs.owns(row.key)) continue
                    if (!row.visible) {
                        springs.setOverlap(row.key, row.shape.box, emptyList(), enclosed = false)
                        continue
                    }
                    val enclosed = StackOcclusion.coversInto(row, rankedBuf, coversBuf)
                    springs.setOverlap(row.key, row.shape.box, coversBuf, enclosed)
                }
            }
            for (layer in layers) {
                var own: StackOcclusion.Row<View>? = null
                for (i in activeSortedBuf.indices) {
                    if (activeSortedBuf[i].key === layer.row) {
                        own = activeSortedBuf[i]
                        break
                    }
                }
                val frame = layer.frame
                if (own == null || frame == null) {
                    layer.mini.clearMorphStackClip()
                    layer.nativeOverlap?.invoke(null, emptyList())
                    continue
                }
                // The root overlay and the native content use exactly the same order/masks,
                // including while ordinary notifications are being driven by spring rows.
                layer.mini.translationZ = MORPH_Z + activeSortedBuf.indexOf(own).coerceAtLeast(0)
                StackOcclusion.coversInto(own, rankedBuf, coversBuf)
                layer.mini.setMorphStackClip(frame, own.shape.box.h, coversBuf)
                layer.nativeOverlap?.invoke(own.shape.box, coversBuf)
            }
        }

        private fun nativeShape(
            view: View,
            native: StackRowGeometry,
            originBaseX: Float,
            originBaseY: Float,
        ): StackOcclusion.Shape {
            val bounds = view.clipBounds
            val top = bounds?.top?.toFloat()?.coerceAtLeast(0f) ?: 0f
            val bottom = minOf(NotificationMorphClip.heightOf(view) ?: native.visibleBottom(),
                bounds?.bottom?.toFloat() ?: Float.MAX_VALUE)
            if (bottom <= top) return EMPTY_SHAPE
            rect.set(0f, top, view.width.toFloat(), bottom)
            if (!view.matrix.isIdentity) view.matrix.mapRect(rect)
            view.animationMatrix?.mapRect(rect)
            val sx = rect.width() / view.width
            val sy = rect.height() / (bottom - top)
            val box = Box(originBaseX + view.left + rect.left,
                originBaseY + view.top + rect.top, rect.width(), rect.height())
            return StackOcclusion.Shape(box, (NotificationMorphClip.radiusOf(view) ?: native.radius()) * minOf(sx, sy))
        }
    }

    companion object {
        const val ROLE_NONE = 0
        const val ROLE_FRONT = 1
        const val ROLE_REAR = 2
        private val EMPTY_BOX = Box(0f, 0f, 0f, 0f)
        private val EMPTY_SHAPE = StackOcclusion.Shape(EMPTY_BOX, 0f)
        private val candidateCache = IdentityHashMap<Class<*>, Boolean>()
        private val ACTIVE_ORDER = compareBy<StackOcclusion.Row<View>>({ it.z }, { it.index })

        private fun isStackCandidate(cls: Class<*>): Boolean =
            candidateCache[cls] ?: (
                cls.name.contains("ExpandableNotificationRow") ||
                    cls.name.contains("MediaHeader")
                ).also { candidateCache[cls] = it }

        private val groups = IdentityHashMap<ViewGroup, Group>()

        fun forRow(mini: MiniPlayerView, header: View,
                   nativeOverlap: ((Box?, List<StackOcclusion.Shape>) -> Unit)?): MorphStackLayer? {
            var row = header
            var parent = row.parent as? ViewGroup
            while (parent != null) {
                if (parent.javaClass.name.endsWith("NotificationStackScrollLayout")) {
                    val stack = parent
                    return MorphStackLayer(mini, row, groups.getOrPut(stack) { Group(stack) }, nativeOverlap)
                }
                row = parent
                parent = row.parent as? ViewGroup
            }
            return null
        }

        /** Called only when a geometry writer is installed, not every animation frame. */
        fun orderLast(stack: View) { groups[stack]?.orderLast() }

        fun attachSpringRows(stack: ViewGroup, rows: SpringSpreadRows) {
            groups.getOrPut(stack) { Group(stack) }.attach(rows)
        }

        fun detachSpringRows(stack: ViewGroup, rows: SpringSpreadRows) {
            groups[stack]?.detach(rows)
        }

        fun orderLastFor(header: View) {
            var parent = header.parent as? View
            while (parent != null) {
                if (parent.javaClass.name.endsWith("NotificationStackScrollLayout")) {
                    orderLast(parent)
                    return
                }
                parent = parent.parent as? View
            }
        }
    }
}
