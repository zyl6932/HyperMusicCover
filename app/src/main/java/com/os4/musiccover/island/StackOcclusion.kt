package com.os4.musiccover.island

import com.os4.musiccover.cover.CoverMorphMotion.Box

/** Native row order in the list, with temporary island-seat ordering only near home. */
internal object StackOcclusion {
    data class Shape(val box: Box, val radius: Float)
    data class Row<T>(val key: T, val z: Float, val index: Int, val shape: Shape, val visible: Boolean)

    fun <T> above(other: Row<T>, row: Row<T>): Boolean = other.z > row.z ||
        other.z == row.z && other.index > row.index

    fun overlaps(a: Box, b: Box): Boolean = a.w > 0f && a.h > 0f && b.w > 0f && b.h > 0f &&
        a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h

    /** True when [outer] completely covers [inner]'s rounded rectangle with no exposed corners. */
    fun encloses(outer: Shape, inner: Shape): Boolean {
        val a = outer.box
        val b = inner.box
        if (a.w <= 0f || a.h <= 0f || b.w <= 0f || b.h <= 0f) return false
        if (a.x > b.x + 0.5f || a.x + a.w < b.x + b.w - 0.5f ||
            a.y > b.y + 0.5f || a.y + a.h < b.y + b.h - 0.5f) return false
        if (outer.radius <= inner.radius + 0.5f) return true
        return a.x + outer.radius <= b.x + 0.5f && a.x + a.w - outer.radius >= b.x + b.w - 0.5f ||
            a.y + outer.radius <= b.y + 0.5f && a.y + a.h - outer.radius >= b.y + b.h - 0.5f
    }

    fun <T> covers(row: Row<T>, all: List<Row<T>>): List<Shape> {
        var out: ArrayList<Shape>? = null
        for (i in all.indices) {
            val other = all[i]
            if (other.key != row.key && other.visible && above(other, row) &&
                overlaps(row.shape.box, other.shape.box)) {
                (out ?: ArrayList<Shape>(4).also { out = it }).add(other.shape)
            }
        }
        return out ?: emptyList()
    }

    /** Populate [out] with overlapping shapes above [row], returning true if any single shape encloses it. */
    fun <T> coversInto(row: Row<T>, all: List<Row<T>>, out: MutableList<Shape>): Boolean {
        out.clear()
        for (i in all.indices) {
            val other = all[i]
            if (other.key == row.key || !other.visible || !above(other, row)) continue
            if (!overlaps(row.shape.box, other.shape.box)) continue
            if (encloses(other.shape, row.shape)) {
                out.clear()
                out.add(other.shape)
                return true
            }
            out.add(other.shape)
        }
        return false
    }

    /** ExpandableViewInjector.stackingOutlineProvider: the OEM's two clips are alternatives. */
    fun visibleBottom(actual: Float, bottom: Float, stackingBottom: Float, minimum: Float): Float =
        maxOf(minimum, (actual - maxOf(bottom, stackingBottom)).coerceAtLeast(0f))
            .coerceIn(0f, actual.coerceAtLeast(0f))

    /** Native order in the list, the current front/rear seats as the shapes converge home. */
    fun morphZ(nativeZ: Float, homeZ: Float?, progress: Float): Float =
        if (homeZ == null) nativeZ else homeZ + (nativeZ - homeZ) * MiniCardMorph.smooth(0.2f, 0.75f, progress)

    /** Retain full geometry for the flight, while its drawn outline respects the native clip. */
    fun morphVisibleHeight(frameHeight: Float, rowHeight: Float, nativeBottom: Float,
                           scale: Float, progress: Float): Float =
        (frameHeight - (rowHeight - nativeBottom).coerceAtLeast(0f) * scale * progress.coerceIn(0f, 1f))
            .coerceIn(0f, frameHeight.coerceAtLeast(0f))

    /** The full container in row coordinates; native pixel bounds are intersected separately. */
    fun morphClipHeight(frameHeight: Float, rowHeight: Float, nativeBottom: Float,
                        scale: Float, progress: Float): Float =
        if (scale <= 0f) 0f else morphVisibleHeight(frameHeight, rowHeight, nativeBottom, scale, progress) / scale
}
