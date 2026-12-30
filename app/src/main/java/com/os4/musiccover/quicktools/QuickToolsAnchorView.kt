package com.os4.musiccover.quicktools

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.GradientDrawable
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import com.os4.musiccover.Gen
import com.os4.musiccover.quicktools.QuickToolsPhysics.DampedSpring
import com.os4.musiccover.quicktools.QuickToolsPhysics.TimedTween
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Circular glass element that preserves its circular outline even when HyperOS's
 * NotificationUtil.applyElementViewBlend writes a card corner radius during material replay.
 */
internal class QuickToolsMaterialElement(context: Context) : ImageView(context) {
    var shape: ViewOutlineProvider? = null
        set(value) {
            field = value
            if (value != null) {
                super.setOutlineProvider(value)
                invalidateOutline()
            }
        }

    override fun setOutlineProvider(provider: ViewOutlineProvider?) {
        super.setOutlineProvider(shape ?: provider)
    }
}

/**
 * Resting bottom-left anchor mounted inside `keyguard_root_view` directly AFTER the
 * `keyguard_bottom_area` branch so it always draws ABOVE `ShortcutDiscs.discs[0]` (never covered
 * by the glass) while inheriting `keyguard_root_view`'s native AOD inward-shrink transform.
 *
 * - Merge mode: leaves `glassDisc` hidden so `ShortcutDiscs.discs[0]` directly beneath supplies
 *   the lock screen island glass; draws only the crisp hollow ring (or lit system flashlight
 *   fill + icon when persistent flash is on) strictly above the glass.
 * - Standalone mode (or when lock screen islands are off): shows `glassDisc` dressed with the
 *   exact same HyperOS island glass material (`QuickToolsRuntime.dressGlass`).
 */
internal class QuickToolsAnchorView(
    context: Context,
    private val onPressScaleChanged: () -> Unit,
) : FrameLayout(context) {

    private val density = context.resources.displayMetrics.density
    private var diameterPx = (QuickToolsConfig.BUTTON_SIZE_DP * density).roundToInt().coerceAtLeast(1)

    private val circleOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, min(view.width, view.height) / 2f)
        }
    }

    private val glassDisc = FrameLayout(context).apply {
        id = View.generateViewId()
        outlineProvider = circleOutline
        clipToOutline = true
        outlineAmbientShadowColor = Color.TRANSPARENT
        outlineSpotShadowColor = Color.TRANSPARENT
        isClickable = false
        isFocusable = false
    }

    private val glassElement = QuickToolsMaterialElement(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        shape = circleOutline
        clipToOutline = true
    }

    private val flashFillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
    }

    private val flashFillView = View(context).apply {
        background = flashFillDrawable
        visibility = GONE
    }

    private val ringDrawable = QuickToolsIcons.createRingDrawable(density)

    private val glyphView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageDrawable(ringDrawable)
    }

    private val clickScale = DampedSpring.clickDown(1f)
    private val clickIconScale = DampedSpring.clickDown(1f)
    private val editorFade = TimedTween(QuickToolsConfig.HIDE_SHOW_MS, QuickToolsPhysics.LINEAR_CURVE, 1f)

    private var darkWallpaper = true
    private var mergeMode = false
    private var persistentFlash = false
    private var flashDisabled = false
    private var hiddenByOpen = false
    private var dressedGeneration = -1
    private var showingFlashGlyph = false
    private var glyphSizeFraction = QuickToolsIcons.SIZE_FRACTION_RING
    private var glyphHasBuiltInAlpha = true
    private var iconScale = QuickToolsConfig.DEFAULT_ICON_SCALE
    private var lastTint = 0
    private var lastFlashFill = 0
    private var runningFrame = false
    private var lastFrameNs = 0L

    val currentPressScale: Float get() = clickScale.value

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            runningFrame = false
            val dt = if (lastFrameNs == 0L) 8_333_333L else (frameTimeNanos - lastFrameNs).coerceIn(0L, 50_000_000L)
            lastFrameNs = frameTimeNanos
            val s1 = clickScale.step(dt, posEps = 0.0005f, velEps = 0.005f)
            val s2 = clickIconScale.step(dt, posEps = 0.0005f, velEps = 0.005f)
            val s3 = editorFade.step(dt)
            applyTransformFrame()
            onPressScaleChanged()
            if (!s1 || !s2 || !s3) {
                scheduleFrame()
            } else {
                lastFrameNs = 0L
            }
        }
    }

    init {
        // Required because keyguard_root_view is a ConstraintLayout whose ConstraintSet.clone()
        // throws if any direct child lacks a view id.
        id = View.generateViewId()
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        glassDisc.addView(glassElement, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(glassDisc, centeredParams(diameterPx))
        addView(flashFillView, centeredParams(diameterPx))
        addView(glyphView, centeredParams(iconSidePx()))
    }

    fun setIconScale(scale: Float) {
        val clamped = scale.coerceIn(QuickToolsConfig.MIN_ICON_SCALE, QuickToolsConfig.MAX_ICON_SCALE)
        if (kotlin.math.abs(clamped - iconScale) < 0.001f) return
        iconScale = clamped
        updateGlyphBox()
        glyphView.invalidate()
        invalidate()
        (parent as? View)?.invalidate()
    }

    private fun iconSidePx(fraction: Float = glyphSizeFraction): Int {
        val mul = if (showingFlashGlyph) iconScale else 1f
        return (diameterPx * fraction * mul).roundToInt().coerceAtLeast((16f * density).roundToInt())
    }

    private fun updateGlyphBox() {
        val iconPx = iconSidePx()
        val lp = glyphView.layoutParams as? LayoutParams ?: return
        if (lp.width != iconPx || lp.height != iconPx) {
            lp.width = iconPx
            lp.height = iconPx
            glyphView.layoutParams = lp
        }
    }

    private fun centeredParams(size: Int) = LayoutParams(size, size, Gravity.CENTER)

    fun setDiameterPx(px: Int) {
        val clamped = px.coerceAtLeast((36f * density).roundToInt())
        if (clamped == diameterPx) return
        diameterPx = clamped
        (glassDisc.layoutParams as? LayoutParams)?.let { lp ->
            lp.width = clamped
            lp.height = clamped
            glassDisc.layoutParams = lp
        }
        (flashFillView.layoutParams as? LayoutParams)?.let { lp ->
            lp.width = clamped
            lp.height = clamped
            flashFillView.layoutParams = lp
        }
        updateGlyphBox()
        glassDisc.invalidateOutline()
        glassElement.invalidateOutline()
        dressedGeneration = -1
        ensureGlassDressed()
    }

    fun setPressedBounce(pressed: Boolean, immediate: Boolean = false) {
        val targetOuter = if (pressed) QuickToolsConfig.CLICK_SCALE else 1f
        val targetInner = if (pressed) QuickToolsConfig.CLICK_ICON_SCALE else 1f
        if (immediate) {
            clickScale.snap(targetOuter)
            clickIconScale.snap(targetInner)
            applyTransformFrame()
            onPressScaleChanged()
            return
        }
        clickScale.animateTo(targetOuter)
        clickIconScale.animateTo(targetInner)
        scheduleFrame()
    }

    fun setEditorHidden(hidden: Boolean) {
        if (hidden) {
            editorFade.animateTo(0f, delayMs = 0L)
        } else {
            editorFade.animateTo(1f, delayMs = QuickToolsConfig.EDITOR_RESUME_DELAY_MS)
        }
        scheduleFrame()
    }

    fun onGlassMaterialChanged() {
        dressedGeneration = -1
        ensureGlassDressed()
        refreshGlyph()
    }

    fun setVisualState(
        darkWallpaper: Boolean,
        mergeMode: Boolean,
        persistentFlash: Boolean,
        flashDisabled: Boolean,
        hiddenByOpen: Boolean,
    ) {
        val changed = this.darkWallpaper != darkWallpaper ||
            this.mergeMode != mergeMode ||
            this.persistentFlash != persistentFlash ||
            this.flashDisabled != flashDisabled ||
            this.hiddenByOpen != hiddenByOpen
        this.darkWallpaper = darkWallpaper
        this.mergeMode = mergeMode
        this.persistentFlash = persistentFlash
        this.flashDisabled = flashDisabled
        this.hiddenByOpen = hiddenByOpen

        val nextVis = if (hiddenByOpen) INVISIBLE else VISIBLE
        if (visibility != nextVis) visibility = nextVis

        val showGlass = !mergeMode && !persistentFlash
        val nextGlassVis = if (showGlass) VISIBLE else GONE
        if (glassDisc.visibility != nextGlassVis) glassDisc.visibility = nextGlassVis
        if (showGlass) ensureGlassDressed()

        val nextFlashVis = if (persistentFlash) VISIBLE else GONE
        if (flashFillView.visibility != nextFlashVis) flashFillView.visibility = nextFlashVis
        if (persistentFlash) {
            // setVisualState runs on every pre-draw; GradientDrawable.setColor always calls
            // invalidateSelf(), so writing the same colour each frame kept the window redrawing
            // at the display's rate for as long as the flashlight stayed on.
            val fill = if (darkWallpaper) QuickToolsConfig.HIT_BG_DARK else QuickToolsConfig.HIT_BG_LIGHT
            if (fill != lastFlashFill) {
                lastFlashFill = fill
                flashFillDrawable.setColor(fill)
            }
        }

        if (changed) {
            refreshGlyph()
            applyTransformFrame()
            flashFillView.invalidate()
            glyphView.invalidate()
            invalidate()
            (parent as? View)?.invalidate()
        }
    }

    fun refreshGlyph() {
        var drawableChanged = false
        if (persistentFlash) {
            val loaded = QuickToolsIcons.getBuiltinIcon(context, "flash_on") {
                if (isAttachedToWindow) refreshGlyph()
            }
            if (loaded != null) {
                glyphView.setImageDrawable(loaded.drawable)
                showingFlashGlyph = true
                glyphSizeFraction = loaded.sizeFraction
                glyphHasBuiltInAlpha = loaded.hasBuiltInAlpha
                drawableChanged = true
            } else if (!showingFlashGlyph) {
                glyphView.setImageDrawable(ringDrawable)
                glyphSizeFraction = QuickToolsIcons.SIZE_FRACTION_RING
                glyphHasBuiltInAlpha = true
                drawableChanged = true
            }
        } else {
            if (showingFlashGlyph || glyphView.drawable !== ringDrawable) {
                glyphView.setImageDrawable(ringDrawable)
                showingFlashGlyph = false
                glyphSizeFraction = QuickToolsIcons.SIZE_FRACTION_RING
                glyphHasBuiltInAlpha = true
                drawableChanged = true
            }
        }
        updateGlyphBox()
        val iconColor = if (persistentFlash) {
            if (darkWallpaper) QuickToolsConfig.HIT_ICON_DARK else QuickToolsConfig.HIT_ICON_LIGHT
        } else {
            QuickToolsRuntime.currentInk(darkWallpaper)
        }
        if (drawableChanged || iconColor != lastTint) {
            lastTint = iconColor
            glyphView.colorFilter = PorterDuffColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        }
        applyTransformFrame()
        glyphView.invalidate()
        invalidate()
        (parent as? View)?.invalidate()
    }

    private fun ensureGlassDressed() {
        if (glassDisc.visibility != VISIBLE || glassDisc.width <= 1 || glassDisc.height <= 1) return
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
        glassElement.outlineProvider = circleOutline
        glassElement.clipToOutline = true
    }

    private fun applyTransformFrame() {
        val eFade = editorFade.value.coerceIn(0f, 1f)
        val outer = clickScale.value
        val inner = clickIconScale.value
        glassDisc.scaleX = outer
        glassDisc.scaleY = outer
        glassDisc.alpha = eFade
        flashFillView.scaleX = outer
        flashFillView.scaleY = outer
        flashFillView.alpha = eFade
        val glyphScale = outer * inner
        glyphView.scaleX = glyphScale
        glyphView.scaleY = glyphScale
        val opacityFactor = if (!persistentFlash && !glyphHasBuiltInAlpha) QuickToolsIcons.OFFICIAL_ICON_ALPHA else 1f
        glyphView.alpha = eFade * opacityFactor * (if (persistentFlash && flashDisabled) QuickToolsConfig.ASH_OPACITY else 1f)
    }

    fun stopAnimations() {
        if (runningFrame) {
            Gen.unframe(frameCallback)
            runningFrame = false
        }
        lastFrameNs = 0L
        clickScale.snap(1f)
        clickIconScale.snap(1f)
        editorFade.snap(1f)
        applyTransformFrame()
    }

    private fun scheduleFrame() {
        if (runningFrame || !isAttachedToWindow) return
        runningFrame = true
        Gen.frame(frameCallback)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        ensureGlassDressed()
    }

    override fun onDetachedFromWindow() {
        if (runningFrame) {
            Gen.unframe(frameCallback)
            runningFrame = false
        }
        lastFrameNs = 0L
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}
