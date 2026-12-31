package com.os4.musiccover.quicktools

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import com.os4.musiccover.Gen
import com.os4.musiccover.Xp
import com.os4.musiccover.quicktools.QuickToolsPhysics.DampedSpring
import com.os4.musiccover.quicktools.QuickToolsPhysics.DragState
import com.os4.musiccover.quicktools.QuickToolsPhysics.TimedTween
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-screen QuickTools overlay attached to `NotificationShadeWindowView` (strictly above
 * `keyguard_root_view` and `MiniPlayerView`, strictly below bouncer/control center).
 *
 * Architecture:
 * - Child 0 (`BackdropView`): Uses HyperOS's native unified pass-window blur (`setPassWindowBlurEnabled`
 *   + `setMiBackgroundBlurMode(1)` + `setMiViewBlurMode(1)` + continuous per-frame
 *   `setMiBackgroundBlurRadius(r)`), blurring BOTH the wallpaper behind SystemUI AND all lock
 *   screen views / super island below in a single smooth synchronized GPU pass with zero sharp
 *   island edges and zero jump between background blur and wallpaper blur.
 * - `ContentScaleHelper`: Synchronizes the gentle `1.0 -> 0.9` scale (`cubicBezier(0.2, 0, 0.2, 1)`,
 *   400ms) around the screen center without applying any per-view `RenderEffect`.
 * - Children 1..N (`QuickToolsItemView`): Real circular HyperOS glass buttons dressed via the exact
 *   same `IslandMaterial` pipeline as the lock screen super island and shortcut discs, showing
 *   authentic system lock screen shortcut icons.
 */
internal class QuickToolsOverlayView(
    context: Context,
) : FrameLayout(context) {

    private val density = context.resources.displayMetrics.density
    private var itemDiameterPx = (QuickToolsConfig.BUTTON_SIZE_DP * density).roundToInt().coerceAtLeast(1)

    private val backdropSpring = DampedSpring.universal(0f)
    private val contentScaleTween = TimedTween(QuickToolsConfig.BACK_PLANE_MS, QuickToolsPhysics.SCALE_CURVE, 1f)
    private val ringOpacityTween = TimedTween(QuickToolsConfig.ICON_ANIMATE_MS, QuickToolsPhysics.ICON_CURVE, 1f)

    private class ChildAnim {
        val x = DampedSpring.universal(0f)
        val y = DampedSpring.universal(0f)
        val scale = DampedSpring.universal(1f)
        val dragScale = DampedSpring.universal(1f)
        val pressScale = DampedSpring.clickDown(1f)
        val opacity = TimedTween(QuickToolsConfig.ICON_ANIMATE_MS, QuickToolsPhysics.ICON_CURVE, 0f)
        val hit = TimedTween(QuickToolsConfig.ICON_ANIMATE_MS, QuickToolsPhysics.ICON_CURVE, 0f)
        var dragState = DragState.NO_HIT
    }

    private var slots: List<QuickToolsConfig.QuickToolSlot> = QuickToolsConfig.defaultSlots()
    private var childAnims: Array<ChildAnim> = Array(slots.size) { ChildAnim() }
    private val itemViews = ArrayList<QuickToolsItemView>(QuickToolsConfig.MAX_SLOTS)
    private var settings = QuickToolsConfig.QuickToolsSettings()

    private var anchorCenterX = 0f
    private var anchorCenterY = 0f
    private var darkWallpaper = true
    private var torchOn = false
    private var flashDisabled = false
    private var isOpenTarget = false
    private var isRtl = false

    private var runningFrame = false
    private var lastFrameNs = 0L
    private var onFullyClosed: (() -> Unit)? = null

    private val backdropView = BackdropView(context)
    private val contentHelper = ContentScaleHelper()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            runningFrame = false
            val dt = if (lastFrameNs == 0L) 8_333_333L else (frameTimeNanos - lastFrameNs).coerceIn(0L, 50_000_000L)
            lastFrameNs = frameTimeNanos

            var settled = true
            settled = backdropSpring.step(dt, posEps = 0.004f, velEps = 0.02f) && settled
            settled = contentScaleTween.step(dt) && settled
            settled = ringOpacityTween.step(dt) && settled
            for (c in childAnims) {
                settled = c.x.step(dt, posEps = 0.5f, velEps = 6f) && settled
                settled = c.y.step(dt, posEps = 0.5f, velEps = 6f) && settled
                settled = c.scale.step(dt, posEps = 0.003f, velEps = 0.02f) && settled
                settled = c.dragScale.step(dt, posEps = 0.003f, velEps = 0.02f) && settled
                settled = c.pressScale.step(dt, posEps = 0.003f, velEps = 0.02f) && settled
                settled = c.opacity.step(dt) && settled
                settled = c.hit.step(dt) && settled
            }

            applyFrameState()

            if (!settled) {
                scheduleFrame()
            } else {
                lastFrameNs = 0L
                if (!isOpenTarget) {
                    finishClose()
                }
            }
        }
    }

    init {
        id = View.generateViewId()
        isClickable = false
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        visibility = GONE
        addView(backdropView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rebuildItemViews()
    }

    val isShowingOrAnimating: Boolean
        get() = isOpenTarget || runningFrame || (visibility == VISIBLE && backdropView.hasActiveBlur)

    fun setItemDiameterPx(px: Int) {
        val clamped = px.coerceAtLeast((36f * density).roundToInt())
        if (clamped == itemDiameterPx) return
        itemDiameterPx = clamped
        for (item in itemViews) {
            item.setDiameterPx(clamped)
        }
    }

    fun onGlassMaterialChanged() {
        for (item in itemViews) {
            item.invalidateGlass()
        }
        if (visibility == VISIBLE) applyFrameState()
    }

    fun refreshIcons() {
        for (i in itemViews.indices) {
            val slot = slots.getOrNull(i) ?: continue
            itemViews[i].bindSlot(slot, i == 0, torchOn, settings.persistFlash)
        }
        if (visibility == VISIBLE) applyFrameState()
    }

    fun updateSettings(next: QuickToolsConfig.QuickToolsSettings) {
        val slotsChanged = slots != next.slots
        val scaleChanged = abs(settings.iconScale - next.iconScale) > 0.001f
        settings = next
        if (slotsChanged) {
            slots = next.slots
            childAnims = Array(slots.size) { i ->
                ChildAnim().apply {
                    scale.snap(QuickToolsPhysics.closedChildScale(i))
                }
            }
            rebuildItemViews()
        } else {
            if (scaleChanged) {
                for (item in itemViews) item.setIconScale(next.iconScale)
            }
            refreshIcons()
        }
    }

    private fun rebuildItemViews() {
        for (item in itemViews) removeView(item)
        itemViews.clear()
        for (i in slots.indices) {
            val item = QuickToolsItemView(context, itemDiameterPx, settings.iconScale) { refreshIcons() }
            item.bindSlot(slots[i], i == 0, torchOn, settings.persistFlash)
            item.visibility = INVISIBLE
            addView(item, LayoutParams(item.frameSizePx, item.frameSizePx, Gravity.TOP or Gravity.START))
            itemViews.add(item)
        }
    }

    fun setEnvironment(
        anchorScreenX: Float,
        anchorScreenY: Float,
        darkWallpaper: Boolean,
        torchOn: Boolean,
        flashDisabled: Boolean,
        rtl: Boolean,
    ) {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        anchorCenterX = anchorScreenX - loc[0]
        anchorCenterY = anchorScreenY - loc[1]
        val torchChanged = this.torchOn != torchOn
        this.darkWallpaper = darkWallpaper
        this.torchOn = torchOn
        this.flashDisabled = flashDisabled
        this.isRtl = rtl
        if (torchChanged) refreshIcons()
        if (visibility == VISIBLE) applyFrameState()
    }

    fun setContentTargets(host: View, targets: List<View>) {
        contentHelper.setTargets(host, targets)
    }

    fun setOpen(open: Boolean, immediate: Boolean, onClosed: (() -> Unit)? = null) {
        isOpenTarget = open
        onFullyClosed = if (!open) onClosed else null
        isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val count = slots.size

        if (open) {
            if (visibility != VISIBLE) {
                visibility = VISIBLE
                if (backdropSpring.value <= 0.001f) {
                    for (i in 0 until count) {
                        val c = childAnims[i]
                        c.x.snap(0f)
                        c.y.snap(0f)
                        c.scale.snap(QuickToolsPhysics.closedChildScale(i))
                        c.dragScale.snap(1f)
                        c.pressScale.snap(1f)
                        c.opacity.snap(0f)
                        c.hit.snap(0f)
                        c.dragState = DragState.NO_HIT
                    }
                    ringOpacityTween.snap(1f)
                }
            }
            for (item in itemViews) item.ensureGlassDressed(darkWallpaper)
            backdropSpring.animateTo(1f)
            contentScaleTween.animateTo(QuickToolsConfig.SCREEN_LOCK_SCALE)
            ringOpacityTween.animateTo(0f, delayMs = QuickToolsPhysics.staggerDelayMs(count, true, 0))
            for (i in 0 until count) {
                val delay = QuickToolsPhysics.staggerDelayMs(count, true, i)
                val (mxDp, myDp) = QuickToolsPhysics.calculateMarginDp(
                    count, i, QuickToolsConfig.SECTOR_RADIUS_DP, isRtl,
                )
                val c = childAnims[i]
                c.x.animateTo(mxDp * density, delay)
                c.y.animateTo(-myDp * density, delay)
                c.scale.animateTo(1f, delay)
                c.opacity.animateTo(1f, delay)
            }
            applyFrameState()
            scheduleFrame()
        } else {
            if (immediate) {
                backdropSpring.snap(0f)
                contentScaleTween.snap(1f)
                ringOpacityTween.snap(1f)
                for (i in 0 until count) {
                    val c = childAnims[i]
                    c.x.snap(0f)
                    c.y.snap(0f)
                    c.scale.snap(QuickToolsPhysics.closedChildScale(i))
                    c.dragScale.snap(1f)
                    c.pressScale.snap(1f)
                    c.opacity.snap(0f)
                    c.hit.snap(0f)
                    c.dragState = DragState.NO_HIT
                }
                if (contentHelper.restoreAll()) (parent as? View)?.invalidate()
                backdropView.clearImmediate()
                for (item in itemViews) item.visibility = INVISIBLE
                if (runningFrame) {
                    Gen.unframe(frameCallback)
                    runningFrame = false
                }
                lastFrameNs = 0L
                finishClose()
                return
            }
            refreshIcons()
            val persistTorchOn = torchOn && settings.persistFlash
            backdropSpring.animateTo(0f)
            contentScaleTween.animateTo(1f)
            ringOpacityTween.animateTo(1f, delayMs = QuickToolsPhysics.staggerDelayMs(count, false, 0))
            for (i in 0 until count) {
                val delay = QuickToolsPhysics.staggerDelayMs(count, false, i)
                val c = childAnims[i]
                c.x.animateTo(0f, delay)
                c.y.animateTo(0f, delay)
                c.scale.animateTo(QuickToolsPhysics.closedChildScale(i), delay)
                c.dragScale.animateTo(1f)
                c.pressScale.animateTo(1f)
                c.opacity.animateTo(0f, delay)
                if (i == 0 && persistTorchOn) {
                    if (slots.getOrNull(0)?.isFlash == true && c.hit.value >= 0.5f) {
                        c.hit.snap(1f)
                    } else {
                        c.hit.animateTo(1f)
                    }
                } else {
                    c.hit.animateTo(0f)
                }
                c.dragState = DragState.NO_HIT
            }
            applyFrameState()
            scheduleFrame()
        }
    }

    fun setDragState(index: Int, state: DragState, distanceDp: Float) {
        if (index !in childAnims.indices) return
        val c = childAnims[index]
        c.dragState = state
        c.dragScale.animateTo(QuickToolsPhysics.dragScale(distanceDp))
        c.hit.animateTo(if (state == DragState.HIT) 1f else 0f)
        scheduleFrame()
    }

    fun setChildPress(index: Int, pressed: Boolean) {
        if (index !in childAnims.indices) return
        childAnims[index].pressScale.animateTo(if (pressed) QuickToolsConfig.CLICK_SCALE else 1f)
        scheduleFrame()
    }

    /** Returns the slot index under screen coordinates ([rawX], [rawY]), or -1. */
    fun hitTestChild(rawX: Float, rawY: Float): Int {
        if (!isOpenTarget) return QuickToolsPhysics.CHILD_INDEX_NONE
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val lx = rawX - loc[0]
        val ly = rawY - loc[1]
        val baseR = itemDiameterPx / 2f
        for (i in childAnims.indices) {
            val c = childAnims[i]
            val cx = anchorCenterX + c.x.value
            val cy = anchorCenterY + c.y.value
            val r = baseR * c.scale.value * c.dragScale.value * c.pressScale.value
            if (hypot(lx - cx, ly - cy) <= r.coerceAtLeast(baseR)) return i
        }
        return QuickToolsPhysics.CHILD_INDEX_NONE
    }

    fun forceCleanup() {
        isOpenTarget = false
        onFullyClosed = null
        if (runningFrame) {
            Gen.unframe(frameCallback)
            runningFrame = false
        }
        lastFrameNs = 0L
        if (contentHelper.restoreAll()) (parent as? View)?.invalidate()
        backdropSpring.snap(0f)
        contentScaleTween.snap(1f)
        backdropView.clearImmediate()
        for (item in itemViews) item.visibility = INVISIBLE
        visibility = GONE
    }

    private fun applyFrameState() {
        val p = backdropSpring.value.coerceIn(0f, 1f)
        val maxBlurPx = if (settings.blurEnabled) settings.blurRadiusDp * density else 0f
        if (contentHelper.apply(scale = contentScaleTween.value)) {
            (parent as? View)?.invalidate()
        }

        // Track any HIT bloom to paint seamlessly on the backdrop behind the glass circle.
        var bloomCx = 0f
        var bloomCy = 0f
        var bloomR = 0f
        var bloomStrength = 0f

        val normalInk = QuickToolsRuntime.currentInk(darkWallpaper)
        val hitInk = if (darkWallpaper) QuickToolsConfig.HIT_ICON_DARK else QuickToolsConfig.HIT_ICON_LIGHT
        val hitBg = if (darkWallpaper) QuickToolsConfig.HIT_BG_DARK else QuickToolsConfig.HIT_BG_LIGHT
        val ringOp = ringOpacityTween.value.coerceIn(0f, 1f)
        val persistTorchOn = torchOn && settings.persistFlash

        for (i in slots.indices) {
            val slot = slots[i]
            val c = childAnims[i]
            val item = itemViews.getOrNull(i) ?: continue
            val op = c.opacity.value.coerceIn(0f, 1f)
            val showRing = i == 0 && ringOp > 0.004f
            if (op <= 0.004f && !showRing) {
                if (item.visibility != INVISIBLE) item.visibility = INVISIBLE
                continue
            }
            if (item.visibility != VISIBLE) item.visibility = VISIBLE

            val cx = anchorCenterX + c.x.value
            val cy = anchorCenterY + c.y.value
            val s = c.scale.value * c.dragScale.value * c.pressScale.value
            val shapeD = (itemDiameterPx * s).roundToInt().coerceIn(2, item.frameSizePx)
            val frameHalf = item.frameSizePx / 2f
            val hitT = c.hit.value.coerceIn(0f, 1f)
            val activeFlash = slot.isFlash && torchOn
            val effectiveHitT = when {
                activeFlash -> 1f
                i == 0 && !isOpenTarget && persistTorchOn -> maxOf(hitT, ringOp)
                else -> hitT
            }
            val ringInk = if (i == 0 && persistTorchOn) hitInk else normalInk
            val disabled = slot.isFlash && flashDisabled

            // Whole-pixel placement + native 1:1 shape resizing (no View scale) eliminates jagged glass rims.
            val tx = kotlin.math.round(cx - frameHalf)
            val ty = kotlin.math.round(cy - frameHalf)
            if (item.translationX != tx) item.translationX = tx
            if (item.translationY != ty) item.translationY = ty
            item.setShape(shapeD)
            item.alpha = maxOf(op, if (showRing) ringOp else 0f)
            item.updateVisuals(
                darkWallpaper = darkWallpaper,
                hitT = effectiveHitT,
                hitBgColor = hitBg,
                normalInk = normalInk,
                hitInk = hitInk,
                ringInk = ringInk,
                iconAlpha = op * (if (disabled) QuickToolsConfig.ASH_OPACITY else 1f),
                ringAlpha = if (i == 0) ringOp else 0f,
                flashLit = slot.isFlash && (torchOn || hitT > 0.5f),
            )

            if (isOpenTarget && hitT > bloomStrength && !disabled) {
                bloomStrength = hitT * op
                bloomCx = cx
                bloomCy = cy
                bloomR = (shapeD / 2f) * 1.42f
            }
        }

        backdropView.update(
            progress = p,
            blurPx = p * maxBlurPx,
            darkWallpaper = darkWallpaper,
            bloomCx = bloomCx,
            bloomCy = bloomCy,
            bloomR = bloomR,
            bloomStrength = bloomStrength,
        )
    }

    private fun finishClose() {
        if (contentHelper.restoreAll()) (parent as? View)?.invalidate()
        val cb = onFullyClosed
        onFullyClosed = null
        if (backdropView.needsClearDraw() && isAttachedToWindow) {
            backdropView.invalidate()
            Gen.post {
                if (!isOpenTarget) {
                    backdropView.clearImmediate()
                    visibility = GONE
                }
                cb?.invoke()
            }
        } else {
            backdropView.clearImmediate()
            visibility = GONE
            cb?.invoke()
        }
    }

    private fun scheduleFrame() {
        if (runningFrame || !isAttachedToWindow) return
        runningFrame = true
        Gen.frame(frameCallback)
    }

    override fun onDetachedFromWindow() {
        if (runningFrame) {
            Gen.unframe(frameCallback)
            runningFrame = false
        }
        lastFrameNs = 0L
        contentHelper.restoreAll()
        backdropView.clearImmediate()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    /**
     * Full-screen unified blur & scrim layer.
     *
     * Uses HyperOS's native pass-window View blur (`setPassWindowBlurEnabled`, `setMiBackgroundBlurMode`,
     * `setMiViewBlurMode`, `setMiBackgroundBlurRadius`) to smoothly blur wallpaper + clock +
     * lock screen islands in one continuous pass with zero jump and zero per-view RenderEffect seam.
     */
    private class BackdropView(context: Context) : View(context) {
        private val scrimPaint = Paint().apply { style = Paint.Style.FILL }
        private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        private var setPassWindowBlur: Method? = null
        private var setBgBlurMode: Method? = null
        private var setViewBlurMode: Method? = null
        private var setBgBlurRadius: Method? = null
        private var miBlurReady = false
        private var miBlurActive = false
        private var lastMiRadiusPx = 0

        // Non-HyperOS fallback only
        private var fallbackBlurDrawable: Drawable? = null
        private var fallbackSetRadius: Method? = null
        private var fallbackCleared = true
        private var lastFallbackRadiusPx = -1

        private var progress = 0f
        private var darkWallpaper = true
        private var bloomCx = 0f
        private var bloomCy = 0f
        private var bloomR = 0f
        private var bloomStrength = 0f

        val hasActiveBlur: Boolean
            get() = miBlurActive || !fallbackCleared || progress > 0.002f

        init {
            isClickable = false
            isFocusable = false
            setWillNotDraw(false)
            resolveMiBlurMethods()
        }

        private fun resolveMiBlurMethods() {
            runCatching {
                val vc = View::class.java
                setPassWindowBlur = vc.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
                setBgBlurMode = vc.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
                setViewBlurMode = vc.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
                setBgBlurRadius = vc.getMethod("setMiBackgroundBlurRadius", Int::class.javaPrimitiveType)
                miBlurReady = true
            }.onFailure {
                miBlurReady = false
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (!miBlurReady) buildFallbackBlurDrawable()
        }

        override fun onDetachedFromWindow() {
            clearImmediate()
            fallbackBlurDrawable = null
            fallbackCleared = true
            super.onDetachedFromWindow()
        }

        private fun buildFallbackBlurDrawable() {
            fallbackBlurDrawable = null
            lastFallbackRadiusPx = -1
            runCatching {
                val vri = View::class.java.getMethod("getViewRootImpl").invoke(this) ?: return
                val d = vri.javaClass.getMethod("createBackgroundBlurDrawable").invoke(vri) as? Drawable ?: return
                fallbackSetRadius = d.javaClass.getMethod("setBlurRadius", Int::class.javaPrimitiveType)
                d.setBounds(0, 0, 0, 0)
                d.alpha = 0
                fallbackBlurDrawable = d
                fallbackCleared = true
            }.onFailure {
                Xp.w("[MCQuickTools] fallback blur unavailable: $it")
            }
        }

        fun update(
            progress: Float,
            blurPx: Float,
            darkWallpaper: Boolean,
            bloomCx: Float,
            bloomCy: Float,
            bloomR: Float,
            bloomStrength: Float,
        ) {
            val drawChanged = this.progress != progress || this.darkWallpaper != darkWallpaper ||
                this.bloomCx != bloomCx || this.bloomCy != bloomCy ||
                this.bloomR != bloomR || this.bloomStrength != bloomStrength
            this.progress = progress
            this.darkWallpaper = darkWallpaper
            this.bloomCx = bloomCx
            this.bloomCy = bloomCy
            this.bloomR = bloomR
            this.bloomStrength = bloomStrength

            val radiusPx = blurPx.roundToInt().coerceAtLeast(0)
            if (miBlurReady) {
                applyMiBlur(radiusPx)
            } else {
                applyFallbackBlur(progress, radiusPx)
            }
            // Called from the pre-draw sync every frame the panel is up: invalidating an
            // unchanged full-screen backdrop kept a settled, open panel redrawing forever.
            if (drawChanged) invalidate()
        }

        fun clearImmediate() {
            progress = 0f
            bloomStrength = 0f
            if (miBlurReady) {
                applyMiBlur(0)
            } else {
                val d = fallbackBlurDrawable
                if (d != null) {
                    d.setBounds(0, 0, 0, 0)
                    d.alpha = 0
                    lastFallbackRadiusPx = 0
                }
                fallbackCleared = true
            }
            invalidate()
        }

        fun needsClearDraw(): Boolean = !miBlurReady && !fallbackCleared && fallbackBlurDrawable != null

        private fun applyMiBlur(radiusPx: Int) {
            if (radiusPx <= 0) {
                if (!miBlurActive && lastMiRadiusPx == 0) return
                runCatching { setBgBlurRadius?.invoke(this, 0) }
                runCatching { setBgBlurMode?.invoke(this, 0) }
                runCatching { setViewBlurMode?.invoke(this, 0) }
                runCatching { setPassWindowBlur?.invoke(this, false) }
                miBlurActive = false
                lastMiRadiusPx = 0
                return
            }
            if (!miBlurActive) {
                runCatching { setPassWindowBlur?.invoke(this, true) }
                runCatching { setBgBlurMode?.invoke(this, 1) }
                runCatching { setViewBlurMode?.invoke(this, 1) }
                miBlurActive = true
            }
            if (radiusPx != lastMiRadiusPx) {
                lastMiRadiusPx = radiusPx
                runCatching { setBgBlurRadius?.invoke(this, radiusPx) }
            }
        }

        private fun applyFallbackBlur(p: Float, radiusPx: Int) {
            val d = fallbackBlurDrawable ?: return
            if (p <= 0.002f || radiusPx <= 0) {
                if (!fallbackCleared || d.alpha != 0) {
                    d.setBounds(0, 0, 0, 0)
                    d.alpha = 0
                    fallbackCleared = false
                }
                return
            }
            if (radiusPx != lastFallbackRadiusPx) {
                lastFallbackRadiusPx = radiusPx
                runCatching { fallbackSetRadius?.invoke(d, radiusPx) }
            }
            d.setBounds(0, 0, width, height)
            d.alpha = (255f * p).roundToInt().coerceIn(0, 255)
            fallbackCleared = false
        }

        override fun onDraw(canvas: Canvas) {
            if (!miBlurReady) {
                val d = fallbackBlurDrawable
                if (d != null && (progress > 0.002f || !fallbackCleared)) {
                    if (progress > 0.002f && lastFallbackRadiusPx > 0) {
                        d.setBounds(0, 0, width, height)
                        d.draw(canvas)
                    } else {
                        d.setBounds(0, 0, 0, 0)
                        d.alpha = 0
                        d.draw(canvas)
                        fallbackCleared = true
                    }
                }
            }
            if (progress <= 0.002f) return

            val scrimAlpha = (if (darkWallpaper) QuickToolsConfig.SCRIM_DARK_ALPHA else QuickToolsConfig.SCRIM_LIGHT_ALPHA) * progress
            if (scrimAlpha > 0.002f) {
                val base = if (darkWallpaper) 0x161618 else 0xF0F0F2
                scrimPaint.color = ((scrimAlpha * 255f).roundToInt().coerceIn(0, 255) shl 24) or base
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            }

            if (bloomStrength > 0.01f && bloomR > 1f) {
                val bloomColor = if (darkWallpaper) 0x50FFFFFF else 0x36000000
                val ba = (((bloomColor ushr 24) and 0xFF) * bloomStrength).roundToInt().coerceIn(0, 255)
                val bc = (ba shl 24) or (bloomColor and 0x00FFFFFF)
                bloomPaint.shader = RadialGradient(bloomCx, bloomCy, bloomR, bc, 0x00000000, Shader.TileMode.CLAMP)
                canvas.drawCircle(bloomCx, bloomCy, bloomR, bloomPaint)
            }
        }
    }

    /**
     * One circular expanded shortcut item dressed with the exact HyperOS island glass material.
     *
     * Mirrors ShortcutDisc: keeps an oversized outer frame at scaleX = scaleY = 1f and resizes
     * the circular outline/element/icons at native 1:1 device pixels in [setShape] so curved
     * glass rims stay crisp without scale-induced aliasing.
     */
    private class QuickToolsItemView(
        context: Context,
        private var diameterPx: Int,
        initialIconScale: Float,
        private val onIconReady: () -> Unit,
    ) : FrameLayout(context) {

        private val density = context.resources.displayMetrics.density
        var frameSizePx: Int = computeFramePx(diameterPx)
            private set

        private var shapeD: Int = diameterPx
        private var iconScale: Float = initialIconScale
        private var ringIsFlash = false

        private val frameShape = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val d = shapeD
                val l = (view.width - d) / 2
                val t = (view.height - d) / 2
                outline.setRoundRect(l, t, l + d, t + d, d / 2f)
            }
        }

        private val elementShape = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, min(view.width, view.height) / 2f)
            }
        }

        private val glassElement = QuickToolsMaterialElement(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            shape = elementShape
            clipToOutline = true
        }

        private val hitOverlayDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }

        private val hitOverlay = View(context).apply {
            background = hitOverlayDrawable
            alpha = 0f
        }

        private val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        private val ringDrawable = QuickToolsIcons.createRingDrawable(density)

        private val ringView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(ringDrawable)
            visibility = GONE
        }

        private var slot: QuickToolsConfig.QuickToolSlot? = null
        private var isSlotZero = false
        private var torchOn = false
        private var persistFlash = true
        private var iconMonochrome = true
        private var iconHasBuiltInAlpha = true
        private var iconSizeFraction = QuickToolsIcons.SIZE_FRACTION_STANDARD
        private var ringHasBuiltInAlpha = true
        private var ringSizeFraction = QuickToolsIcons.SIZE_FRACTION_RING
        private var lastFlashLit: Boolean? = null
        private var dressedGeneration = -1
        private var lastDarkWallpaper = true
        private var lastHitBg = 0
        private var lastIconTint = 0
        private var lastRingTint = 0

        init {
            id = View.generateViewId()
            outlineProvider = frameShape
            clipToOutline = true
            outlineAmbientShadowColor = Color.TRANSPARENT
            outlineSpotShadowColor = Color.TRANSPARENT
            isClickable = false
            isFocusable = false

            addView(glassElement, LayoutParams(0, 0))
            addView(hitOverlay, LayoutParams(0, 0))
            addView(iconView, LayoutParams(0, 0))
            addView(ringView, LayoutParams(0, 0))
        }

        private fun computeFramePx(diameter: Int): Int {
            val raw = (diameter * 1.56f).roundToInt().coerceAtLeast(diameter + 4)
            return raw + (raw and 1)
        }

        fun setShape(d: Int) {
            val clamped = d.coerceIn(2, frameSizePx)
            if (clamped == shapeD) return
            val first = shapeD <= 1
            shapeD = clamped
            placeChildren()
            invalidateOutline()
            glassElement.invalidateOutline()
            if (first && clamped > 1) ensureGlassDressed(lastDarkWallpaper)
        }

        fun setIconScale(scale: Float) {
            val clamped = scale.coerceIn(QuickToolsConfig.MIN_ICON_SCALE, QuickToolsConfig.MAX_ICON_SCALE)
            if (abs(clamped - iconScale) < 0.001f) return
            iconScale = clamped
            placeChildren()
        }

        private fun placeChildren() {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val d = shapeD.coerceIn(0, min(w, h))
            val l = (w - d) / 2
            val t = (h - d) / 2
            glassElement.layout(l, t, l + d, t + d)
            hitOverlay.layout(l, t, l + d, t + d)
            val iconSide = (d * iconSizeFraction * iconScale).roundToInt().coerceAtLeast(1)
            val il = (w - iconSide) / 2
            val it0 = (h - iconSide) / 2
            iconView.layout(il, it0, il + iconSide, it0 + iconSide)
            val ringMul = if (ringIsFlash) iconScale else 1f
            val ringSide = (d * ringSizeFraction * ringMul).roundToInt().coerceAtLeast(1)
            val rl = (w - ringSide) / 2
            val rt0 = (h - ringSide) / 2
            ringView.layout(rl, rt0, rl + ringSide, rt0 + ringSide)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            placeChildren()
            ensureGlassDressed(lastDarkWallpaper)
        }

        fun setDiameterPx(px: Int) {
            if (px == diameterPx) return
            diameterPx = px
            frameSizePx = computeFramePx(px)
            (layoutParams as? LayoutParams)?.let { lp ->
                lp.width = frameSizePx
                lp.height = frameSizePx
                layoutParams = lp
            }
            dressedGeneration = -1
            shapeD = px.coerceIn(2, frameSizePx)
            placeChildren()
            invalidateOutline()
            glassElement.invalidateOutline()
        }

        fun invalidateGlass() {
            dressedGeneration = -1
            // A closed panel's items are INVISIBLE/GONE. Dressing them anyway only re-enrols them
            // in MiniPlayerRuntime's dressed views (and replays the recipe at every material
            // generation bump); setOpen(true) and updateVisuals() dress once they are shown.
            if (isShown) ensureGlassDressed(lastDarkWallpaper)
        }

        fun bindSlot(
            slot: QuickToolsConfig.QuickToolSlot,
            isSlotZero: Boolean,
            torchOn: Boolean,
            persistFlash: Boolean,
        ) {
            this.slot = slot
            this.isSlotZero = isSlotZero
            this.torchOn = torchOn
            this.persistFlash = persistFlash
            lastFlashLit = null
            applySlotDrawable(flashLit = slot.isFlash && torchOn)
            if (isSlotZero) {
                if (torchOn && persistFlash) {
                    val f = QuickToolsIcons.getBuiltinIcon(context, "flash_on", onIconReady)
                    if (f != null) {
                        ringView.setImageDrawable(f.drawable)
                        ringHasBuiltInAlpha = f.hasBuiltInAlpha
                        ringSizeFraction = f.sizeFraction
                        ringIsFlash = true
                    } else {
                        ringView.setImageDrawable(ringDrawable)
                        ringHasBuiltInAlpha = true
                        ringSizeFraction = QuickToolsIcons.SIZE_FRACTION_RING
                        ringIsFlash = false
                    }
                } else {
                    ringView.setImageDrawable(ringDrawable)
                    ringHasBuiltInAlpha = true
                    ringSizeFraction = QuickToolsIcons.SIZE_FRACTION_RING
                    ringIsFlash = false
                }
                lastRingTint = 0
                placeChildren()
            }
        }

        private fun applySlotDrawable(flashLit: Boolean) {
            val s = slot ?: return
            val loaded = if (s.isFlash) {
                QuickToolsIcons.getBuiltinIcon(
                    context,
                    if (flashLit) "flash_on" else QuickToolsConfig.ACTION_FLASH,
                    onIconReady,
                )
            } else {
                QuickToolsIcons.getSlotIcon(context, s, onIconReady)
            }
            if (loaded != null) {
                iconView.setImageDrawable(loaded.drawable)
                iconMonochrome = loaded.monochrome
                iconHasBuiltInAlpha = loaded.hasBuiltInAlpha
                iconSizeFraction = loaded.sizeFraction
                placeChildren()
            } else {
                iconView.setImageDrawable(null)
            }
            lastIconTint = 0
        }

        fun ensureGlassDressed(darkWallpaper: Boolean) {
            lastDarkWallpaper = darkWallpaper
            if (glassElement.width <= 1 || glassElement.height <= 1) return
            val gen = QuickToolsRuntime.glassMaterialGeneration()
            if (gen == dressedGeneration && dressedGeneration >= 0) return
            dressedGeneration = gen
            if (!QuickToolsRuntime.dressGlass(glassElement)) {
                glassElement.setImageDrawable(null)
                glassElement.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (darkWallpaper) QuickToolsConfig.BG_DARK else QuickToolsConfig.BG_LIGHT)
                    setStroke(
                        (1f * density).roundToInt().coerceAtLeast(1),
                        if (darkWallpaper) 0x50FFFFFF else 0x26000000,
                    )
                }
            }
            glassElement.outlineProvider = elementShape
            glassElement.clipToOutline = true
        }

        fun updateVisuals(
            darkWallpaper: Boolean,
            hitT: Float,
            hitBgColor: Int,
            normalInk: Int,
            hitInk: Int,
            ringInk: Int,
            iconAlpha: Float,
            ringAlpha: Float,
            flashLit: Boolean,
        ) {
            ensureGlassDressed(darkWallpaper)

            if (slot?.isFlash == true && lastFlashLit != flashLit) {
                lastFlashLit = flashLit
                applySlotDrawable(flashLit)
            }

            if (hitBgColor != lastHitBg) {
                lastHitBg = hitBgColor
                hitOverlayDrawable.setColor(hitBgColor)
            }
            if (abs(hitOverlay.alpha - hitT) > 0.004f) hitOverlay.alpha = hitT

            val iconAlphaBoost = if (iconMonochrome && !iconHasBuiltInAlpha) {
                QuickToolsIcons.OFFICIAL_ICON_ALPHA + (1f - QuickToolsIcons.OFFICIAL_ICON_ALPHA) * hitT
            } else {
                1f
            }
            val finalIconAlpha = iconAlpha * iconAlphaBoost
            if (abs(iconView.alpha - finalIconAlpha) > 0.004f) iconView.alpha = finalIconAlpha
            if (iconMonochrome) {
                val ic = lerpColor(normalInk, hitInk, hitT)
                if (ic != lastIconTint) {
                    lastIconTint = ic
                    iconView.colorFilter = PorterDuffColorFilter(ic, PorterDuff.Mode.SRC_IN)
                }
            } else if (lastIconTint != -1) {
                lastIconTint = -1
                iconView.colorFilter = null
            }

            if (isSlotZero && ringAlpha > 0.004f) {
                if (ringView.visibility != VISIBLE) ringView.visibility = VISIBLE
                val ringAlphaBoost = if (!ringHasBuiltInAlpha && ringInk == normalInk) {
                    QuickToolsIcons.OFFICIAL_ICON_ALPHA
                } else {
                    1f
                }
                val finalRingAlpha = ringAlpha * ringAlphaBoost
                if (abs(ringView.alpha - finalRingAlpha) > 0.004f) ringView.alpha = finalRingAlpha
                if (ringInk != lastRingTint) {
                    lastRingTint = ringInk
                    ringView.colorFilter = PorterDuffColorFilter(ringInk, PorterDuff.Mode.SRC_IN)
                }
            } else if (ringView.visibility != GONE) {
                ringView.visibility = GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 1 && h > 1) ensureGlassDressed(lastDarkWallpaper)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean = false
    }

    /**
     * Applies ONLY synchronized 1.0 <-> 0.9 scale pivoted around the screen center to lock screen
     * layers (with zero per-view RenderEffect, since BackdropView blurs everything behind
     * the overlay in one unified pass).
     */
    private class ContentScaleHelper {
        private class Saved(
            val scaleX: Float,
            val scaleY: Float,
            val pivotX: Float,
            val pivotY: Float,
            val localPivotX: Float,
            val localPivotY: Float,
        )

        private val saved = WeakHashMap<View, Saved>()
        private var hostView: View? = null
        private var targets: List<View> = emptyList()
        private var hostCenterX = 0f
        private var hostCenterY = 0f
        private var applied = false

        fun setTargets(host: View, views: List<View>) {
            if (applied) restoreAll()
            hostView = host
            hostCenterX = host.width / 2f
            hostCenterY = host.height / 2f
            targets = views
        }

        fun apply(scale: Float): Boolean {
            if (targets.isEmpty()) return false
            if (abs(scale - 1f) < 0.0005f) {
                return if (applied) restoreAll() else false
            }
            // Return true only when something was actually written: this runs from the pre-draw
            // sync every frame, and its caller invalidates the host window on true. Returning
            // true for an unchanged scale kept the shade window redrawing while the panel rested.
            var changed = false
            for (v in targets) {
                if (!v.isAttachedToWindow) continue
                val orig = saved.getOrPut(v) {
                    var ox = 0f
                    var oy = 0f
                    var cur: View? = v
                    while (cur != null && cur !== hostView) {
                        ox += cur.left
                        oy += cur.top
                        cur = cur.parent as? View
                    }
                    val px = if (hostCenterX > 0f) hostCenterX - ox else v.width / 2f
                    val py = if (hostCenterY > 0f) hostCenterY - oy else v.height / 2f
                    Saved(v.scaleX, v.scaleY, v.pivotX, v.pivotY, px, py)
                }
                val sx = orig.scaleX * scale
                val sy = orig.scaleY * scale
                if (v.pivotX != orig.localPivotX || v.pivotY != orig.localPivotY ||
                    v.scaleX != sx || v.scaleY != sy
                ) {
                    v.pivotX = orig.localPivotX
                    v.pivotY = orig.localPivotY
                    v.scaleX = sx
                    v.scaleY = sy
                    changed = true
                }
            }
            if (changed) applied = true
            return changed
        }

        fun restoreAll(): Boolean {
            if (saved.isEmpty() && !applied) return false
            for ((v, orig) in saved) {
                runCatching {
                    v.scaleX = orig.scaleX
                    v.scaleY = orig.scaleY
                    v.pivotX = orig.pivotX
                    v.pivotY = orig.pivotY
                    v.invalidate()
                }
            }
            saved.clear()
            applied = false
            return true
        }
    }

    companion object {
        private fun lerpColor(a: Int, b: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            val aa = (a ushr 24) and 0xFF; val ar = (a ushr 16) and 0xFF; val ag = (a ushr 8) and 0xFF; val ab = a and 0xFF
            val ba = (b ushr 24) and 0xFF; val br = (b ushr 16) and 0xFF; val bg = (b ushr 8) and 0xFF; val bb = b and 0xFF
            return Color.argb(
                (aa + (ba - aa) * k).roundToInt(),
                (ar + (br - ar) * k).roundToInt(),
                (ag + (bg - ag) * k).roundToInt(),
                (ab + (bb - ab) * k).roundToInt(),
            )
        }
    }
}
