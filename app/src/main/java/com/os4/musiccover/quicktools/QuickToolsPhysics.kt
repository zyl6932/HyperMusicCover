package com.os4.musiccover.quicktools

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pure JVM physics, timing curves, polar geometry, and sector hit-testing for HarmonyOS
 * QuickTools. All parameters match the HarmonyOS QuickTools behaviour this menu mirrors.
 */
object QuickToolsPhysics {
    const val CHILD_INDEX_NONE = -1

    enum class DragState { NO_HIT, NEAR, HIT }

    val ICON_CURVE = CubicBezier(0.4f, 0f, 0.4f, 1f)
    val SCALE_CURVE = CubicBezier(0.2f, 0f, 0.2f, 1f)
    val LINEAR_CURVE = CubicBezier(0f, 0f, 1f, 1f)

    /** Side padding angle from vertical/horizontal edges, per HarmonyOS QuickToolUtil.getSideAngle. */
    fun sideAngleDeg(count: Int): Float = when {
        count <= 1 -> 45f
        count == 2 -> 20f
        count == 3 -> 8f
        else -> 0f
    }

    /** Polar angle (in degrees clockwise from vertical UP = 0°) for slot [index] of [count]. */
    fun slotAngleDeg(count: Int, index: Int): Float {
        if (count <= 1) return 45f
        val side = sideAngleDeg(count)
        val step = (90f - 2f * side) / (count - 1)
        return side + step * index.coerceIn(0, count - 1)
    }

    /**
     * Offset (marginStartDp, marginBottomDp) from the anchor center, matching
     * QuickToolChildBaseModel.calculateMargin. Positive marginBottom is UP; RTL mirrors X.
     */
    fun calculateMarginDp(
        count: Int,
        index: Int,
        radiusDp: Float = QuickToolsConfig.SECTOR_RADIUS_DP,
        isRtl: Boolean = false,
    ): Pair<Float, Float> {
        val rad = slotAngleDeg(count, index).toDouble() * PI / 180.0
        val dx = (radiusDp * sin(rad)).toFloat()
        val dy = (radiusDp * cos(rad)).toFloat()
        return (if (isRtl) -dx else dx) to dy
    }

    /**
     * Sector boundary angles (degrees from UP) between adjacent slots, matching
     * QuickToolsModel.initDragHotZones. For 4 slots: [15°, 45°, 75°].
     */
    fun dragHotZonesDeg(count: Int): FloatArray {
        if (count < 2) return FloatArray(0)
        val side = sideAngleDeg(count)
        val step = (90f - 2f * side) / (count - 1)
        return FloatArray(count - 1) { k -> side - step / 2f + step * (k + 1) }
    }

    /**
     * Polar sector hit test matching QuickToolsModel.getHitComponent.
     * [dxDp] is positive toward the open arc (right in LTR, left in RTL); [dyDp] is positive UP.
     */
    fun getHitComponent(
        dxDp: Float,
        dyDp: Float,
        distanceDp: Float,
        boundariesDeg: FloatArray,
        count: Int,
    ): Int {
        if (count <= 0 || distanceDp < QuickToolsConfig.HOT_ZONE_DISTANCE_DP) return CHILD_INDEX_NONE
        if (dxDp > 0f && dyDp > 0f) {
            val ratio = dxDp / dyDp
            for (i in boundariesDeg.indices) {
                val tanVal = tan(boundariesDeg[i].toDouble() * PI / 180.0).toFloat()
                if (ratio < tanVal) return i
            }
            return count - 1
        }
        if (dxDp < 0f && dyDp > 0f) return 0
        if (dxDp > 0f && dyDp < 0f) return count - 1
        return CHILD_INDEX_NONE
    }

    /** Radial DragState bands matching QuickToolDragging.getState. */
    fun dragState(distanceDp: Float): DragState = when {
        distanceDp < QuickToolsConfig.HOT_ZONE_DISTANCE_DP -> DragState.NO_HIT
        distanceDp < QuickToolsConfig.HIT_THRESHOLD_MIN_DP -> DragState.NEAR
        distanceDp < QuickToolsConfig.HIT_THRESHOLD_MAX_DP -> DragState.HIT
        else -> DragState.NO_HIT
    }

    /**
     * Near-band scale curve matching QuickToolDragging.getNearDragScale.
     * Deliberately uses distance / HIT_THRESHOLD_MIN (d / 106), NOT (d - 24) / 82, to preserve
     * HarmonyOS's slight initial jump right after exiting the 24dp deadzone.
     */
    fun nearDragScale(distanceDp: Float): Float {
        val t = (distanceDp / QuickToolsConfig.HIT_THRESHOLD_MIN_DP).coerceIn(0f, 1f)
        val eased = SCALE_CURVE.eval(t)
        return 1f + eased * (QuickToolsConfig.NEAR_SCALE - 1f)
    }

    fun dragScale(distanceDp: Float): Float = when (dragState(distanceDp)) {
        DragState.NO_HIT -> 1f
        DragState.NEAR -> nearDragScale(distanceDp)
        DragState.HIT -> QuickToolsConfig.HIT_SCALE
    }

    /** Forward/reverse 17ms stagger delay matching AnimateUtil.getDelayTime. */
    fun staggerDelayMs(count: Int, opening: Boolean, index: Int): Long {
        if (count <= 0) return 0L
        val clamped = index.coerceIn(0, count - 1)
        val rank = if (opening) clamped else (count - 1 - clamped)
        return rank * QuickToolsConfig.STAGGER_DELAY_MS
    }

    /** Closed scale: index 0 (flashlight/ring carrier) stays 1.0; others shrink to 0.5. */
    fun closedChildScale(index: Int): Float =
        if (index == 0) 1f else QuickToolsConfig.CLOSED_CHILD_SCALE

    /** Closed-form interpolating spring with mid-flight retargeting and stagger delay. */
    class DampedSpring(
        val stiffness: Float,
        val damping: Float,
        val mass: Float = 1f,
        initial: Float = 0f,
    ) {
        var value: Float = initial
            private set
        var velocity: Float = 0f
            private set
        var target: Float = initial
            private set
        private var delayLeftNs: Long = 0L

        fun snap(v: Float) {
            value = v
            target = v
            velocity = 0f
            delayLeftNs = 0L
        }

        fun animateTo(newTarget: Float, delayMs: Long = 0L) {
            target = newTarget
            delayLeftNs = (delayMs * 1_000_000L).coerceAtLeast(0L)
        }

        fun isSettled(posEps: Float = 0.0005f, velEps: Float = 0.005f): Boolean =
            delayLeftNs <= 0L && abs(value - target) < posEps && abs(velocity) < velEps

        /** Advances by [dtNs]. Returns true once settled at [target]. */
        fun step(dtNs: Long, posEps: Float = 0.0005f, velEps: Float = 0.005f): Boolean {
            if (dtNs <= 0L) return isSettled(posEps, velEps)
            var stepNs = dtNs
            if (delayLeftNs > 0L) {
                if (stepNs < delayLeftNs) {
                    delayLeftNs -= stepNs
                    return false
                }
                stepNs -= delayLeftNs
                delayLeftNs = 0L
                if (stepNs <= 0L) return isSettled(posEps, velEps)
            }
            val dt = (stepNs / 1_000_000_000.0).coerceIn(0.0, 0.05)
            val w0 = sqrt((stiffness / mass).toDouble())
            val zeta = damping / (2.0 * sqrt((mass * stiffness).toDouble()))
            val x0 = (value - target).toDouble()
            val v0 = velocity.toDouble()
            if (zeta < 1.0) {
                val wd = w0 * sqrt(1.0 - zeta * zeta)
                val b = (v0 + zeta * w0 * x0) / wd
                val e = exp(-zeta * w0 * dt)
                val c = cos(wd * dt)
                val s = sin(wd * dt)
                value = (target + e * (x0 * c + b * s)).toFloat()
                velocity = (e * ((b * wd - x0 * zeta * w0) * c - (x0 * wd + b * zeta * w0) * s)).toFloat()
            } else {
                val e = exp(-w0 * dt)
                val c2 = v0 + w0 * x0
                value = (target + e * (x0 + c2 * dt)).toFloat()
                velocity = (e * (c2 - w0 * (x0 + c2 * dt))).toFloat()
            }
            if (abs(value - target) < posEps && abs(velocity) < velEps) {
                value = target
                velocity = 0f
                return true
            }
            return false
        }

        companion object {
            fun universal(initial: Float = 0f) = DampedSpring(
                QuickToolsConfig.UNIVERSAL_STIFFNESS,
                QuickToolsConfig.UNIVERSAL_DAMPING,
                1f,
                initial,
            )

            fun clickDown(initial: Float = 1f) = DampedSpring(
                QuickToolsConfig.CLICK_STIFFNESS,
                QuickToolsConfig.CLICK_DAMPING,
                1f,
                initial,
            )
        }
    }

    /** CSS/ArkTS cubic-bezier(x1, y1, x2, y2) solver using Newton-Raphson with bisection fallback. */
    class CubicBezier(
        private val x1: Float,
        private val y1: Float,
        private val x2: Float,
        private val y2: Float,
    ) {
        fun eval(x: Float): Float {
            if (x <= 0f) return 0f
            if (x >= 1f) return 1f
            if (x1 == y1 && x2 == y2) return x
            val targetX = x.toDouble()
            var t = targetX
            for (i in 0 until 8) {
                val err = sampleX(t) - targetX
                if (abs(err) < 1e-6) return sampleY(t).toFloat()
                val slope = sampleDX(t)
                if (abs(slope) < 1e-6) break
                t -= err / slope
            }
            var lo = 0.0
            var hi = 1.0
            t = targetX
            for (i in 0 until 16) {
                val cur = sampleX(t)
                if (abs(cur - targetX) < 1e-6) break
                if (cur < targetX) lo = t else hi = t
                t = 0.5 * (lo + hi)
            }
            return sampleY(t).toFloat()
        }

        private fun sampleX(t: Double): Double =
            ((1.0 - 3.0 * x2 + 3.0 * x1) * t + (3.0 * x2 - 6.0 * x1)) * t * t + 3.0 * x1 * t

        private fun sampleY(t: Double): Double =
            ((1.0 - 3.0 * y2 + 3.0 * y1) * t + (3.0 * y2 - 6.0 * y1)) * t * t + 3.0 * y1 * t

        private fun sampleDX(t: Double): Double =
            (3.0 * (1.0 - 3.0 * x2 + 3.0 * x1) * t + 2.0 * (3.0 * x2 - 6.0 * x1)) * t + 3.0 * x1
    }

    /** Fixed-duration tween with optional delay and retargeting from the current value. */
    class TimedTween(
        private val durationMs: Long,
        private val curve: CubicBezier,
        initial: Float = 0f,
    ) {
        var value: Float = initial
            private set
        var target: Float = initial
            private set
        private var startValue: Float = initial
        private var elapsedNs: Long = 0L
        private var delayLeftNs: Long = 0L
        private var active: Boolean = false

        fun snap(v: Float) {
            value = v
            target = v
            startValue = v
            elapsedNs = 0L
            delayLeftNs = 0L
            active = false
        }

        fun animateTo(newTarget: Float, delayMs: Long = 0L) {
            if (active && target == newTarget && delayMs == 0L) return
            if (!active && value == newTarget && delayMs == 0L) return
            startValue = value
            target = newTarget
            elapsedNs = 0L
            delayLeftNs = (delayMs * 1_000_000L).coerceAtLeast(0L)
            active = true
        }

        fun isSettled(): Boolean = !active

        fun step(dtNs: Long): Boolean {
            if (!active) return true
            var stepNs = dtNs.coerceAtLeast(0L)
            if (delayLeftNs > 0L) {
                if (stepNs < delayLeftNs) {
                    delayLeftNs -= stepNs
                    return false
                }
                stepNs -= delayLeftNs
                delayLeftNs = 0L
            }
            val durNs = (durationMs * 1_000_000L).coerceAtLeast(1L)
            elapsedNs += stepNs
            if (elapsedNs >= durNs) {
                value = target
                active = false
                return true
            }
            val raw = (elapsedNs.toDouble() / durNs.toDouble()).toFloat()
            val eased = curve.eval(raw)
            value = startValue + (target - startValue) * eased
            return false
        }
    }
}
