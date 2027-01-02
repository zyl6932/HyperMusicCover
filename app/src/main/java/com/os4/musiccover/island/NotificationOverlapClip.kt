package com.os4.musiccover.island

import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import com.os4.musiccover.cover.CoverMorphMotion.Box
import kotlin.math.roundToInt

/** Clips the row's rendered subtree. Individual glass backgrounds still get a round rect. */
internal class NotificationOverlapClip {
    private val visible = Path()
    private val cover = Path()
    private val rect = RectF()
    private val ownRect = RectF()
    private var frame: Box? = null
    private var covers = emptyList<StackOcclusion.Shape>()
    private var enclosed = false
    private var qx = 0
    private var qy = 0
    private var qw = 0
    private var qh = 0
    private val coverKeys = IntArray(MAX_CACHED_COVERS * 5)
    private var cachedCoverCount = -1

    fun update(frame: Box?, covers: List<StackOcclusion.Shape>, enclosed: Boolean = false): Boolean {
        val next = frame?.takeIf { covers.isNotEmpty() || enclosed }
        if (next == null) {
            if (this.frame == null && !this.enclosed && cachedCoverCount == 0) return false
            this.frame = null
            this.covers = emptyList()
            this.enclosed = false
            cachedCoverCount = 0
            return true
        }
        val nx = next.x.roundToInt()
        val ny = next.y.roundToInt()
        val nw = next.w.roundToInt()
        val nh = next.h.roundToInt()
        if (enclosed) {
            val changed = !this.enclosed
            this.frame = next
            this.covers = emptyList()
            this.enclosed = true
            cachedCoverCount = 0
            return changed
        }
        val count = covers.size
        var same = !this.enclosed && this.frame != null && cachedCoverCount == count &&
            qx == nx && qy == ny && qw == nw && qh == nh
        if (same && count <= MAX_CACHED_COVERS) {
            for (i in 0 until count) {
                val s = covers[i]
                val b = s.box
                val base = i * 5
                if (coverKeys[base] != b.x.roundToInt() ||
                    coverKeys[base + 1] != b.y.roundToInt() ||
                    coverKeys[base + 2] != b.w.roundToInt() ||
                    coverKeys[base + 3] != b.h.roundToInt() ||
                    coverKeys[base + 4] != s.radius.roundToInt()) {
                    same = false
                    break
                }
            }
            if (same) return false
        }
        this.frame = next
        this.enclosed = false
        this.covers = if (this.covers === covers) covers else ArrayList(covers)
        qx = nx
        qy = ny
        qw = nw
        qh = nh
        if (count <= MAX_CACHED_COVERS) {
            for (i in 0 until count) {
                val s = covers[i]
                val b = s.box
                val base = i * 5
                coverKeys[base] = b.x.roundToInt()
                coverKeys[base + 1] = b.y.roundToInt()
                coverKeys[base + 2] = b.w.roundToInt()
                coverKeys[base + 3] = b.h.roundToInt()
                coverKeys[base + 4] = s.radius.roundToInt()
            }
            cachedCoverCount = count
        } else {
            cachedCoverCount = -1
        }
        return true
    }

    fun apply(outline: Outline, width: Float, top: Float, bottom: Float, radius: Float): Boolean {
        if (enclosed) {
            outline.setRect(-2, -2, -1, -1)
            return true
        }
        val box = frame ?: return false
        if (box.w <= 0f || box.h <= 0f || bottom <= top) return false
        val ownRadius = minOf(radius, width / 2f, (bottom - top) / 2f)
        val own = StackOcclusion.Shape(box, radius)
        for (i in covers.indices) {
            if (StackOcclusion.encloses(covers[i], own)) {
                outline.setRect(-2, -2, -1, -1)
                return true
            }
        }
        val sx = width / box.w
        val sy = (bottom - top) / box.h
        visible.rewind()
        var cut = false
        for (i in covers.indices) {
            val shape = covers[i]
            val other = shape.box
            rect.set((other.x - box.x) * sx, top + (other.y - box.y) * sy,
                (other.x + other.w - box.x) * sx, top + (other.y + other.h - box.y) * sy)
            // A cover off the row's rectangle takes nothing away; skip its boolean op.
            if (rect.right <= 0f || rect.left >= width || rect.bottom <= top || rect.top >= bottom) continue
            if (!cut) {
                ownRect.set(0f, top, width, bottom)
                visible.addRoundRect(ownRect, ownRadius, ownRadius, Path.Direction.CW)
                cut = true
            }
            val r = minOf(shape.radius, other.w / 2f, other.h / 2f)
            cover.rewind()
            cover.addRoundRect(rect, r * sx, r * sy, Path.Direction.CW)
            visible.op(cover, Path.Op.DIFFERENCE)
        }
        if (!cut) {
            // Nothing overlaps this frame: the plain round rect keeps the clip a fast outline.
            outline.setRoundRect(0, top.roundToInt(), width.roundToInt(), bottom.roundToInt(), ownRadius)
            return true
        }
        // An empty Outline removes the RenderNode's outline clip. Clip outside the row
        // instead when its entire visible area is covered.
        if (visible.isEmpty) outline.setRect(-2, -2, -1, -1) else outline.setPath(visible)
        return true
    }

    private companion object {
        private const val MAX_CACHED_COVERS = 8
    }
}
