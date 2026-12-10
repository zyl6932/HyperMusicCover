package com.os4.musiccover.island

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.os4.musiccover.Gen
import com.os4.musiccover.Xp
import com.os4.musiccover.cover.CoverMorphMotion.Box
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** The spread's ordinary rows, placed after the OEM has applied this frame's transforms. */
internal class SpringSpreadRows(
    private val stack: ViewGroup,
    items: List<SpreadItem>,
    private val island: Box?,
    private val since: Long,
    private val collapsed: Boolean,
    starts: Map<View, Start> = emptyMap(),
    private val opening: Boolean = true,
    private val initialLift: Float = 0f,
    preserved: List<View> = emptyList(),
) {
    data class Start(val box: Box?, val alpha: Float, val collapsed: Boolean)
    /** Render properties bypass PropertiesFrameLayout's logical values, so the OEM keeps its target. */
    private class Property(methods: Pair<Method, Method>, initial: Float) {
        private val get = methods.first
        private val set = methods.second
        private val state = SpringRenderValue(initial)
        fun read(view: View): Float = state.read((get.invoke(view) as Number).toFloat())
        fun write(view: View, value: Float) {
            set.invoke(view, value)
            state.written(value)
        }
        fun restore(view: View) { set.invoke(view, read(view)) }
    }

    private class Row(val view: View, val pose: SpringSpreadState, val collapsed: Boolean) {
        private val h = handlesFor(view.javaClass)
        val x = Property(h.x, (h.x.first.invoke(view) as Number).toFloat())
        val y = Property(h.y, (h.y.first.invoke(view) as Number).toFloat())
        val sx = Property(h.sx, (h.sx.first.invoke(view) as Number).toFloat())
        val sy = Property(h.sy, (h.sy.first.invoke(view) as Number).toFloat())
        val a = Property(h.a, (h.a.first.invoke(view) as Number).toFloat())
        val ta = Property(h.ta, (h.ta.first.invoke(view) as Number).toFloat())
        val alpha = view.transitionAlpha
        private val viewState = runCatching { Xp.callMethod(view, "getViewState") }.getOrNull()
        private val stateInjector = viewState?.let { runCatching { Xp.getObjectField(it, "mInjector") }.getOrNull() }
        private val folmeAlphaField = stateInjector?.let { findField(it.javaClass, "folmeAlpha") }
        private val extTransitionAlpha = h.extTransitionAlpha
        private val propsUpdate = h.onPropertiesUpdate
        var from: Box? = null
        var startAlpha = 1f
        var overridden = false
        var enclosed = false
        var hiddenByAlpha = false
        val blur = NotificationContentBlur(view)
        val geometry = StackRowGeometry(view)
        val clip = NotificationMorphClip(view, clipRow = true, deferOutline = true)
        val visibility = SpringRowVisibility(view)

        fun folmeAlpha(): Float =
            folmeAlphaField?.let { (it.get(stateInjector) as Number).toFloat() }
                ?: (Xp.getObjectField(stateInjector, "folmeAlpha") as Number).toFloat()

        fun extTransitionAlpha(): Float =
            extTransitionAlpha?.let { (it.invoke(view) as Number).toFloat() }
                ?: (Xp.callMethod(view, "getExtTransitionAlpha") as Number).toFloat()

        fun restore() {
            blur.clear()
            clip.close()
            // Each property independently: a missing symbol must not strand the other writes.
            for (property in listOf(x, y, sx, sy, a, ta)) runCatching { property.restore(view) }
            val m = propsUpdate
            if (overridden) {
                if (m != null) runCatching { m.invoke(view) }
                else runCatching { Xp.callMethod(view, "onPropertiesUpdate") }
            }
            visibility.close()
        }
    }

    private val items = items.toList()
    private val starts = starts.toMap()
    private val excluded = items.filter { it.morph != null || opening && it.wasOut }.mapNotNull { it.native } + preserved
    private var order = emptyList<View>()
    private val poses = HashMap<View, SpringSpreadState>()
    private val aliases = HashMap<View, View>()
    private val rows = ArrayList<Row>()
    private val rowsByView = IdentityHashMap<View, Row>()
    private val failed = HashSet<View>()
    private val xy = IntArray(2)
    private var observing = false
    private var targetOpen = opening
    private var changedAt = since
    private var lift = initialLift

    init {
        collectRows()
    }

    private fun isRowCandidate(view: View): Boolean {
        if (isNotifRow(view.javaClass)) return true
        for (i in items.indices) {
            val n = items[i].native ?: continue
            if (inside(n, view)) return true
        }
        return false
    }

    private fun matchesOrder(): Boolean {
        val count = stack.childCount
        var pos = 0
        for (i in 0 until count) {
            val view = stack.getChildAt(i) ?: continue
            if (view.visibility == View.GONE || !isRowCandidate(view)) continue
            if (pos >= order.size || order[pos] !== view) return false
            pos++
        }
        return pos == order.size
    }

    private fun collectRows() {
        if (order.isNotEmpty() && matchesOrder()) return
        val count = stack.childCount
        val children = ArrayList<View>(count)
        for (i in 0 until count) {
            val view = stack.getChildAt(i) ?: continue
            if (isRowCandidate(view)) children.add(view)
        }
        // INVISIBLE is a temporary stacking state, not absence. updateDimmingAndVisible
        // hides progress > 3; filtering by VISIBLE dropped precisely those later rows.
        val next = children.filter { it.visibility != View.GONE }
        if (next == order) return
        order = next
        val plan = SpringSpreadPlan.rows(children, { it.visibility == View.GONE }, excluded) { parent, child ->
            inside(child, parent)
        }
        for (item in items) item.native?.let { view ->
            val entry = plan.firstOrNull { inside(view, it.view) }
            if (entry != null) {
                aliases[view] = entry.view
                if (!entry.animate) poses.getOrPut(entry.view) { newPose(entry, hidden = true) }
            }
        }
        stack.getLocationOnScreen(xy)
        val originBaseX = (xy[0] - stack.scrollX).toFloat()
        val originBaseY = (xy[1] - stack.scrollY).toFloat()
        for (entry in plan) {
            val view = entry.view
            if (!entry.animate || view in failed || rowsByView.containsKey(view) || view.animationMatrix != null) continue
            runCatching {
                val inj = Xp.callMethod(view, "getInjector")
                val folded = runCatching {
                    (Xp.getObjectField(inj, "numStateAlpha") as Number).toFloat() < 0.01f
                }.getOrDefault(false)
                val stackingHidden = runCatching {
                    Xp.getObjectField(inj, "shouldHideDueToStacking") == true
                }.getOrDefault(false)
                val hidden = starts[view]?.collapsed ?: (collapsed || folded || stackingHidden ||
                    items.any { it.native === view && it.seat == SEAT_HIDDEN })
                val row = Row(view, poses.getOrPut(view) { newPose(entry, hidden) }, hidden)
                row.from = starts[view]?.box ?: startBox(row, originBaseX, originBaseY)
                row.startAlpha = starts[view]?.alpha ?: if (hidden) 0f else 1f
                rows += row
                rowsByView[view] = row
            }.onFailure {
                failed += view
                Xp.w("MCMini: spring row unavailable: $it")
            }
        }
    }

    fun owns(view: View?): Boolean = view != null && rowsByView.containsKey(view)

    fun setOverlap(view: View, frame: Box, covers: List<StackOcclusion.Shape>, enclosed: Boolean = false) {
        val row = rowsByView[view] ?: return
        row.enclosed = enclosed
        row.clip.setOverlap(frame, covers, enclosed)
    }

    fun clearOverlap() {
        for (i in rows.indices) {
            rows[i].enclosed = false
            rows[i].clip.setOverlap(null, emptyList())
        }
    }

    private fun newPose(entry: SpringSpreadPlan.Entry<View>, hidden: Boolean): SpringSpreadState =
        SpringSpreadState(if (opening) 0f else 1f, entry.response, entry.closingResponse,
            initialAlpha = if (opening && hidden) 0f else 1f,
            initialSharpness = if (opening && hidden) 0f else 1f).also { it.aim(targetOpen) }

    /** Keep the pre-pipeline positions when newly released rows become ready for their morphs. */
    fun startBoxes(): Map<View, Start> = rows.associate { row ->
        row.view to Start(row.from, row.startAlpha, row.collapsed)
    }

    fun pose(view: View?, now: Long): SpringSpreadState? = poses[aliases[view] ?: view]?.also {
        if (since != 0L) it.advance(now)
    }

    fun aim(open: Boolean, now: Long) {
        targetOpen = open
        changedAt = now
        for (pose in poses.values) {
            pose.advance(now, ready = pose.started)
            pose.aim(open)
        }
    }

    fun setLift(value: Float) { lift = value }

    fun start() {
        if (observing) return
        observing = true
        Gen.preDraw(stack, preDraw)
        if (!drawing) {
            drawing = true
            Gen.draw(stack, flushOutlines)
        }
        if (since != 0L) MorphStackLayer.attachSpringRows(stack, this)
    }

    /** Whether [flushOutlines] is registered; it outlives [observing] until its posted removal. */
    private var drawing = false

    /**
     * The rows' outlines, rebuilt once a frame after every pre-draw has placed them and set their
     * covers (NotificationMorphClip.deferOutline), and before the window records them.
     */
    private val flushOutlines = ViewTreeObserver.OnDrawListener {
        for (i in rows.indices) rows[i].clip.flushOutline()
    }

    private val dropFlush = Runnable {
        // A spread that closed and started again before this ran keeps its listener.
        if (!observing && drawing) {
            drawing = false
            Gen.undraw(stack, flushOutlines)
        }
    }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (!observing) return@OnPreDrawListener true
        android.os.Trace.beginSection("MC springRows")
        try {
            collectRows()
            val now = SystemClock.uptimeMillis()
            stack.getLocationOnScreen(xy)
            val viewportTop = xy[1].toFloat()
            val viewportBottom = viewportTop + stack.height.toFloat()
            val originBaseX = (xy[0] - stack.scrollX).toFloat()
            val originBaseY = (xy[1] - stack.scrollY).toFloat()
            var i = rows.lastIndex
            while (i >= 0) {
                val row = rows[i]
                if (!row.view.isAttachedToWindow || row.view.visibility == View.GONE) {
                    rows.removeAt(i)
                    rowsByView.remove(row.view)
                    poses.remove(row.view)
                    row.restore()
                    i--
                    continue
                }
                runCatching { draw(row, now, originBaseX, originBaseY, viewportTop, viewportBottom) }.onFailure {
                    rows.removeAt(i)
                    rowsByView.remove(row.view)
                    poses.remove(row.view)
                    failed += row.view
                    row.restore()
                    Xp.w("MCMini: spring row released after drawing failed: $it")
                }
                i--
            }
        } finally {
            android.os.Trace.endSection()
        }
        true
    }

    private fun startBox(row: Row, originBaseX: Float, originBaseY: Float): Box? {
        if (!row.collapsed || island == null) return box(row, originBaseX, originBaseY)
        val view = row.view
        return SpringSpreadPlan.foldedBox(island, view.width.toFloat(), height(view))
    }

    private fun draw(
        row: Row,
        now: Long,
        originBaseX: Float,
        originBaseY: Float,
        viewportTop: Float,
        viewportBottom: Float,
    ) {
        val view = row.view
        val from = row.from ?: startBox(row, originBaseX, originBaseY)?.also { row.from = it } ?: return
        val native = box(row, originBaseX, originBaseY) ?: return
        // Layout may still hide the row by its native stacking depth. Reveal that case before
        // starting its clock, so it actually draws the spring rather than popping in afterward.
        val visible = if (since != 0L) row.visibility.apply() else view.visibility == View.VISIBLE
        if (since != 0L) row.pose.advance(now, ready = visible)
        val p = row.pose.position.value
        val alpha = if (row.enclosed) 0f
            else if (row.collapsed) SpringMorphContent.nativeAlpha(row.pose.opacity.value, p)
            else row.pose.opacity.value.coerceIn(0f, 1f)
        if (alpha <= 0.01f) {
            if (!row.hiddenByAlpha) {
                row.hiddenByAlpha = true
                row.overridden = true
                row.ta.read(view)
                row.ta.write(view, 0f)
                row.blur.clear()
            } else {
                // Keep RenderNode transitionAlpha at 0 while the OEM updates properties underneath.
                row.ta.read(view)
                row.ta.write(view, 0f)
            }
            return
        }
        row.hiddenByAlpha = false
        val width = (from.w + (native.w - from.w) * p).coerceAtLeast(1f)
        val x = from.x + (native.x - from.x) * p
        val sourceY = from.y + if (row.collapsed) initialLift - lift else 0f
        val y = sourceY + (native.y - sourceY) * p
        val originX = originBaseX + view.left.toFloat()
        val originY = originBaseY + view.top.toFloat()
        val scaleX = width / view.width
        val scaleY = row.sy.read(view) * width / native.w
        if (y >= viewportBottom || y + native.h * (width / native.w) <= viewportTop) {
            row.ta.read(view)
            row.overridden = true
            row.sx.write(view, scaleX)
            row.sy.write(view, scaleY)
            row.x.write(view, x - originX - view.pivotX * (1f - scaleX))
            row.y.write(view, y - originY - view.pivotY * (1f - scaleY))
            row.blur.clear()
            return
        }
        row.a.read(view)
        row.ta.read(view)
        row.overridden = true
        // Native render-node properties keep the notification's wallpaper glass visible.
        // Animation matrices lose that material on the ordinary row (MiniCardMorph #122).
        row.sx.write(view, scaleX)
        row.sy.write(view, scaleY)
        row.x.write(view, x - originX - view.pivotX * (1f - scaleX))
        row.y.write(view, y - originY - view.pivotY * (1f - scaleY))
        // These rows remain visible during the slower closing alpha spring and handoff tail.
        // Fit their glass to a capsule too, not just their rectangular layout bounds.
        if (since != 0L || row.collapsed && p < 1f) {
            val height = row.geometry.height()
            val clipProgress = if (row.collapsed) p else 1f
            row.clip.apply(view.width.toFloat(), StackOcclusion.morphVisibleHeight(height,
                height, row.geometry.visibleBottom(), 1f, clipProgress),
                SpringSpreadPlan.cornerRadius(view.width.toFloat(), height, row.geometry.radius(), clipProgress))
        }
        // Write the final render products immediately. The logical setters only schedule an
        // update for another frame and could briefly expose a newly unfolded notification.
        val folme = row.folmeAlpha()
        val extTransition = row.extTransitionAlpha()
        row.a.write(view, view.alpha * folme)
        row.ta.write(view, row.alpha * extTransition * alpha)
        if (alpha > 0.04f) row.blur.apply(row.pose.blurPx / minOf(scaleX, scaleY).coerceAtLeast(0.05f))
        else row.blur.clear()
    }

    fun close() {
        if (observing) Gen.unpreDraw(stack, preDraw)
        MorphStackLayer.detachSpringRows(stack, this)
        observing = false
        // A draw listener cannot be removed from inside the observer's own draw dispatch, and a
        // spread can end from anywhere; take it off after the frame. It flushes no rows meanwhile.
        if (drawing && !Gen.post(dropFlush)) dropFlush.run()
        for (i in rows.indices) rows[i].restore()
        rows.clear()
        rowsByView.clear()
    }

    /** Late-laid-out rows get their settling tail, with a bounded lifetime for arrivals. */
    fun settled(now: Long): Boolean = now - changedAt >= 1600L || (
        rows.all {
            !it.pose.started || it.pose.atRest() ||
                (!targetOpen && it.pose.position.atRest() &&
                    (it.collapsed || it.pose.opacity.value < 0.02f))
        } &&
        poses.values.all {
            !it.started || it.atRest() || (!targetOpen && it.position.atRest() && it.opacity.value < 0.02f)
        }
    )

    private fun height(view: View): Float =
        rowsByView[view]?.geometry?.height()
            ?: runCatching { (Xp.callMethod(view, "getActualHeight") as Number).toFloat() }
                .getOrDefault(view.height.toFloat()).coerceIn(0f, view.height.coerceAtLeast(0).toFloat())

    private fun box(row: Row, originBaseX: Float, originBaseY: Float): Box? {
        val view = row.view
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
        val sx = row.sx.read(view)
        val sy = row.sy.read(view)
        if (sx <= 0f || sy <= 0f) return null
        val height = row.geometry.height()
        if (height <= 0f) return null
        return Box(originBaseX + view.left + row.x.read(view) + view.pivotX * (1f - sx),
            originBaseY + view.top + row.y.read(view) + view.pivotY * (1f - sy),
            view.width * sx, height * sy)
    }

    companion object {
        private class Handles(private val cls: Class<*>) {
            private fun pair(name: String): Pair<Method, Method> =
                cls.getMethod("getSuper$name") to cls.getMethod("setSuper$name", Float::class.javaPrimitiveType)
            val x = pair("TranslationX")
            val y = pair("TranslationY")
            val sx = pair("ScaleX")
            val sy = pair("ScaleY")
            val a = pair("Alpha")
            val ta = pair("TransitionAlpha")
            val extTransitionAlpha = runCatching { cls.getMethod("getExtTransitionAlpha") }.getOrNull()
            val onPropertiesUpdate = runCatching { cls.getMethod("onPropertiesUpdate") }.getOrNull()
        }

        private val handlesCache = IdentityHashMap<Class<*>, Handles>()
        private val notifRowCache = IdentityHashMap<Class<*>, Boolean>()
        private val fieldsCache = IdentityHashMap<Class<*>, HashMap<String, Field?>>()

        private fun handlesFor(cls: Class<*>): Handles =
            handlesCache[cls] ?: Handles(cls).also { handlesCache[cls] = it }

        private fun isNotifRow(cls: Class<*>): Boolean =
            notifRowCache[cls] ?: cls.name.contains("ExpandableNotificationRow").also { notifRowCache[cls] = it }

        private fun findField(cls: Class<*>, name: String): Field? =
            fieldsCache.getOrPut(cls) { HashMap() }.getOrPut(name) {
                var type: Class<*>? = cls
                var found: Field? = null
                while (type != null && found == null) {
                    found = runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
                    type = type.superclass
                }
                found
            }

        private fun inside(view: View, ancestor: View): Boolean {
            var current: View? = view
            while (current != null) {
                if (current === ancestor) return true
                current = current.parent as? View
            }
            return false
        }
    }
}
