package com.os4.musiccover.quicktools

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import com.os4.musiccover.ChargeAnim
import com.os4.musiccover.Gen
import com.os4.musiccover.Main
import com.os4.musiccover.Xp
import com.os4.musiccover.fingerprint.Fingerprint
import com.os4.musiccover.quicktools.QuickToolsPhysics.DragState
import com.os4.musiccover.quicktools.QuickToolsStateMachine.HapticType
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Process-level runtime coordinator for lock screen bottom-left QuickTools in SystemUI.
 *
 * Hooks ONLY two isolated points in MiuiShortcutController (runtime-built class name for R8):
 * - sysui.quicktools.shortcut_views (addShortcutViews) to locate shortcut_view_left without
 *   touching com.miui.aod.
 * - sysui.quicktools.dark_mode (onSystemUIAction$1) to read onBottomIconDarkModeChanged.
 *
 * Never sets shortcut_view_left to GONE/INVISIBLE or View.alpha=0, keeping MiniPlayer's
 * followable() and chainFade() intact; only hides the native ImageView glyph via setImageAlpha(0).
 */
object QuickToolsRuntime {

    private const val TAG = "[MCQuickTools] "
    private const val SYSUI_PKG = "com.android.systemui"
    /** A touch down retries a failed attach at most this often, not on every tap. */
    private const val ATTACH_RETRY_INTERVAL_MS = 1000L
    /** A detached shortcut button asks for a rebind at most this often while the window draws. */
    private const val REBIND_INTERVAL_MS = 500L

    @Volatile private var loader: ClassLoader? = null
    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var settings = QuickToolsConfig.QuickToolsSettings()

    @Volatile private var darkWallpaper = true
    @Volatile private var sceneAod = false
    @Volatile private var sceneEditor = false
    @Volatile private var sceneControlCenter = false
    @Volatile private var sceneGoingAway = false

    // Registered by MiniPlayerRuntime so quicktools wears the exact same HyperOS island glass
    // material without a circular dependency back into island/.
    @Volatile private var glassGenProvider: (() -> Int)? = null
    @Volatile private var glassDresser: ((ImageView) -> Unit)? = null
    @Volatile private var glassInkProvider: (() -> Int?)? = null

    private var hostRef: WeakReference<ViewGroup>? = null
    private var rootRef: WeakReference<ViewGroup>? = null
    private var leftRef: WeakReference<View>? = null
    private var leftImageRef: WeakReference<ImageView>? = null
    private var shortcutControllerRef: WeakReference<Any>? = null

    private var anchorView: QuickToolsAnchorView? = null
    private var overlayView: QuickToolsOverlayView? = null
    private var actions: QuickToolsActions? = null
    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var detachListener: View.OnAttachStateChangeListener? = null
    private var hostDetachListener: View.OnAttachStateChangeListener? = null

    /** The OEM glyph's own imageAlpha before we hid it with 0; restored on detach/retire. */
    private var leftNativeImageAlpha = 255

    private var leftDiscVisible = false
    private var leftDiscCx = 0f
    private var leftDiscCy = 0f
    private var leftDiscZoom = 1f
    private var leftDiscFade = 1f
    private var leftDiscIconScale = 1f
    private var leftDiscDiameterPx = 0
    private var leftDiscUpdatedAt = 0L

    private var anchorCenterScreenX = 0f
    private var anchorCenterScreenY = 0f
    private var frozenAnchorScreenX = 0f
    private var frozenAnchorScreenY = 0f
    private var anchorOriginFrozen = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var gestureOwnsTouch = false
    private var gestureStartedOnAnchor = false
    private var longPressTask: Runnable? = null
    private var rebindTask: Runnable? = null
    private var lastAttachRetryAt = 0L
    private var lastRebindAt = 0L
    private var sceneGoingAwayAt = 0L

    private val scratchMatrix = Matrix()
    private val scratchInv = Matrix()
    private val scratchPt = FloatArray(2)
    private val scratchUnit = FloatArray(4)

    private val stateMachine = QuickToolsStateMachine(object : QuickToolsStateMachine.Callbacks {
        override fun onHaptic(type: HapticType) {
            actions?.playHaptic(type, settings.hapticsEnabled)
        }

        override fun onAnchorPress(pressed: Boolean) {
            anchorView?.setPressedBounce(pressed)
        }

        override fun onPanelOpenChanged(open: Boolean, immediate: Boolean) {
            val ov = overlayView ?: return
            val av = anchorView
            if (open) {
                Fingerprint.setTemporaryHide(true)
                ensureOverlayZOrder()
                freezeAnchorOrigin()
                prepareContentTargets()
                syncAnchorEnvironment()
                av?.setPressedBounce(false, immediate = true)
                av?.setVisualState(
                    darkWallpaper = darkWallpaper,
                    mergeMode = isMergeActive(),
                    persistentFlash = isPersistentFlashActive(),
                    flashDisabled = actions?.isFlashDisabled == true,
                    hiddenByOpen = true,
                )
                ov.setOpen(open = true, immediate = immediate)
            } else {
                syncAnchorEnvironment()
                if (immediate) {
                    anchorOriginFrozen = false
                    Fingerprint.setTemporaryHide(false)
                }
                ov.setOpen(open = false, immediate = immediate) {
                    anchorOriginFrozen = false
                    Fingerprint.setTemporaryHide(false)
                    av?.setVisualState(
                        darkWallpaper = darkWallpaper,
                        mergeMode = isMergeActive(),
                        persistentFlash = isPersistentFlashActive(),
                        flashDisabled = actions?.isFlashDisabled == true,
                        hiddenByOpen = false,
                    )
                }
                if (immediate) {
                    av?.setVisualState(
                        darkWallpaper = darkWallpaper,
                        mergeMode = isMergeActive(),
                        persistentFlash = isPersistentFlashActive(),
                        flashDisabled = actions?.isFlashDisabled == true,
                        hiddenByOpen = false,
                    )
                }
            }
        }

        override fun onDragStateChanged(index: Int, state: DragState, distanceDp: Float) {
            overlayView?.setDragState(index, state, distanceDp)
        }

        override fun onChildPress(index: Int, pressed: Boolean) {
            overlayView?.setChildPress(index, pressed)
        }

        override fun onExecuteSlot(index: Int) {
            val slot = settings.slots.getOrNull(index) ?: return
            actions?.execute(slot)
        }

        override fun onDisabledSlot(index: Int) {
            val slot = settings.slots.getOrNull(index) ?: return
            actions?.showDisabledToast(slot)
        }

        override fun onTogglePersistentFlashOff() {
            actions?.setTorchOff()
        }
    })

    // ---- island glass material bridge (called by MiniPlayerRuntime)

    @JvmStatic fun registerGlassDresser(
        generationProvider: () -> Int,
        dresser: (ImageView) -> Unit,
        inkProvider: () -> Int?,
    ) {
        glassGenProvider = generationProvider
        glassDresser = dresser
        glassInkProvider = inkProvider
        Gen.post {
            anchorView?.onGlassMaterialChanged()
            overlayView?.onGlassMaterialChanged()
        }
    }

    @JvmStatic fun onGlassMaterialChanged(generation: Int) {
        if (generation < 0) return
        Gen.post {
            anchorView?.onGlassMaterialChanged()
            overlayView?.onGlassMaterialChanged()
        }
    }

    internal fun glassMaterialGeneration(): Int = glassGenProvider?.invoke() ?: 0

    internal fun dressGlass(target: ImageView): Boolean {
        val fn = glassDresser ?: return false
        return runCatching {
            fn(target)
            true
        }.getOrDefault(false)
    }

    internal fun currentInk(darkWall: Boolean): Int {
        val provided = runCatching { glassInkProvider?.invoke() }.getOrNull()
        if (provided != null && provided != 0) return provided
        return if (darkWall) QuickToolsConfig.ICON_DARK else QuickToolsConfig.ICON_LIGHT
    }

    /** Lets ShortcutDiscs mirror the 1.0 -> 1.3 press bounce on discs[0] before 300ms expand. */
    @JvmStatic fun leftDiscPressScale(): Float {
        if (!settings.enabled || !isMergeActive()) return 1f
        if (overlayView?.isShowingOrAnimating == true) return 1f
        return anchorView?.currentPressScale ?: 1f
    }

    // ---- config & lifecycle

    private fun getPrefs(context: Context): SharedPreferences = prefs
        ?: context.applicationContext.getSharedPreferences(QuickToolsConfig.PREFS_NAME, Context.MODE_PRIVATE)
            .also { prefs = it }

    @JvmStatic fun configJson(context: Context): String {
        val raw = QuickToolsConfig.fromPreferences(getPrefs(context))
        settings = QuickToolsConfig.parse(raw)
        stateMachine.slotCount = settings.slots.size
        return raw
    }

    @JvmStatic fun applyConfig(context: Context, raw: String?) {
        val saved = QuickToolsConfig.apply(getPrefs(context), raw)
        settings = QuickToolsConfig.parse(saved)
        stateMachine.slotCount = settings.slots.size
        overlayView?.updateSettings(settings)
        anchorView?.setIconScale(settings.iconScale)
        if (!settings.enabled) {
            cancelLongPress()
            stateMachine.abort(immediate = true)
            Fingerprint.setTemporaryHide(false)
            // The torch is persistent: the anchor that turns it off is about to go away, so a
            // light left on would stay on (and keep burning the LED) with nothing to turn it off.
            // Only on an explicit disable: detachViews() on a button rebuild keeps it lit.
            actions?.setTorchOff()
            detachViews()
            return
        }
        QuickToolsIcons.preload(context, settings.slots) {
            anchorView?.refreshGlyph()
            overlayView?.refreshIcons()
        }
        val root = rootRef?.get()
        if (root != null && root.isAttachedToWindow) {
            Gen.post { attach(root, shortcutControllerRef?.get()) }
        }
        syncVisualState()
    }

    /** Installs the two isolated SystemUI hooks on MiuiShortcutController. */
    @JvmStatic fun install(classLoader: ClassLoader) {
        loader = classLoader
        val clsName = listOf("com", "android", "keyguard", "shortcut", "MiuiShortcutController")
            .joinToString(".")
        val cls = runCatching { Xp.findClass(clsName, classLoader) }.getOrNull() ?: run {
            Xp.w(TAG + "MiuiShortcutController not found; quick tools unavailable")
            return
        }
        runCatching {
            Xp.hookAll("sysui.quicktools.shortcut_views", cls, "addShortcutViews") { chain ->
                val result = chain.proceed()
                val root = chain.args.firstOrNull() as? View
                if (root != null) {
                    shortcutControllerRef = WeakReference(chain.thisObject)
                    scheduleAttach(root, chain.thisObject)
                }
                result
            }
        }.onFailure {
            Xp.w(TAG + "addShortcutViews hook failed: $it")
        }

        runCatching {
            Xp.hookAll("sysui.quicktools.dark_mode", cls, "onSystemUIAction\$1") { chain ->
                val args = chain.args
                if (args.size >= 2 && "onBottomIconDarkModeChanged" == args[1]) {
                    val b = args[0] as? Bundle
                    if (b != null) {
                        // The OEM's isIconDarkMode is isIconDarkMode = mBottomIconIsDeep =
                        // (bottom_icon_rect == 1): true means the wallpaper under the bottom
                        // icons is light and the icons should be drawn dark. Our darkWallpaper
                        // is the opposite polarity (true = dark wallpaper, light ink).
                        val iconDark = b.getBoolean("isIconDarkMode", true)
                        val nextDarkWallpaper = !iconDark
                        if (nextDarkWallpaper != darkWallpaper) {
                            darkWallpaper = nextDarkWallpaper
                            Gen.post { syncVisualState() }
                        }
                    }
                }
                chain.proceed()
            }
        }.onFailure {
            Xp.w(TAG + "dark_mode hook failed: $it")
        }
    }

    /** Called by MiniPlayerScene whenever lock screen scene flags change. */
    @JvmStatic fun onSceneChanged(
        aod: Boolean,
        editor: Boolean,
        controlCenter: Boolean,
        goingAway: Boolean,
    ) {
        val editorChanged = sceneEditor != editor
        sceneAod = aod
        sceneEditor = editor
        sceneControlCenter = controlCenter
        if (goingAway && !sceneGoingAway) {
            sceneGoingAwayAt = android.os.SystemClock.uptimeMillis()
        } else if (!goingAway) {
            sceneGoingAwayAt = 0L
        }
        sceneGoingAway = goingAway
        if (aod || editor || controlCenter || goingAway) {
            if (stateMachine.isOpen || stateMachine.mode == QuickToolsStateMachine.Mode.PRESSED) {
                cancelLongPress()
                stateMachine.abort(immediate = true)
            }
            Fingerprint.setTemporaryHide(false)
        }
        if (editorChanged) {
            anchorView?.setEditorHidden(editor)
        }
    }

    /** Called by ShortcutDiscs so merge mode suppresses the duplicate left glass disc while open. */
    @JvmStatic fun suppressLeftDisc(): Boolean =
        settings.enabled && settings.coexistMode == QuickToolsConfig.COEXIST_MERGE &&
            overlayView?.isShowingOrAnimating == true

    /**
     * Called each frame by ShortcutDiscs inside its own PreDraw when side 0 glass disc is laid out.
     * Immediately updates anchorView in the same PreDraw pass for zero-frame lag through AOD shrink
     * and island squeeze. [cx]/[cy]/[zoom]/[fade] are in the disc parent's space, which is
     * keyguard_root_view where the anchor also lives (see ShortcutDiscs.discParent).
     */
    @JvmStatic fun onLeftDiscFrame(
        visible: Boolean,
        cx: Float,
        cy: Float,
        zoom: Float,
        fade: Float,
        iconScale: Float = 1f,
        diameterPx: Int = 0,
    ) {
        leftDiscVisible = visible
        leftDiscCx = cx
        leftDiscCy = cy
        leftDiscZoom = zoom
        leftDiscFade = fade
        leftDiscIconScale = iconScale
        if (diameterPx > 0) leftDiscDiameterPx = diameterPx
        leftDiscUpdatedAt = android.os.SystemClock.uptimeMillis()

        if (!settings.enabled) return
        val av = anchorView ?: return
        if (!av.isAttachedToWindow) return
        if (diameterPx > 0 && settings.coexistMode == QuickToolsConfig.COEXIST_MERGE) {
            av.setDiameterPx(diameterPx)
            overlayView?.setItemDiameterPx(diameterPx)
        }
        if (visible && settings.coexistMode == QuickToolsConfig.COEXIST_MERGE) {
            applyAnchorTransform(av, cx, cy, zoom * iconScale, fade, useMerge = true)
        }
    }

    /** Touch router inserted into LockTaps.java before MiniPlayerRuntime.routeTouch. */
    @JvmStatic fun routeTouch(ev: MotionEvent): Boolean {
        if (!settings.enabled) return false
        val action = ev.actionMasked
        // Only a DOWN can begin a QuickTools gesture. The rest of a gesture we do not own has
        // nothing to do here: the window-wide gating below used to run on every MOVE of every
        // swipe (unlock drag, notification pull, control-centre drag).
        if (action != MotionEvent.ACTION_DOWN && !gestureOwnsTouch) return false
        if (action == MotionEvent.ACTION_DOWN) {
            if (anchorView?.isAttachedToWindow != true ||
                overlayView?.isAttachedToWindow != true ||
                leftRef?.get()?.isAttachedToWindow != true
            ) {
                // Retry a failed attach at most once a second; every DOWN anywhere on the shade
                // used to pay for the prefs read and the shortcut lookup.
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastAttachRetryAt >= ATTACH_RETRY_INTERVAL_MS) {
                    lastAttachRetryAt = now
                    val candidateHost = hostRef?.get()?.takeIf { it.isAttachedToWindow }
                        ?: (Main.sContainer?.rootView as? ViewGroup)?.takeIf { it.isAttachedToWindow }
                    if (candidateHost != null) {
                        runCatching { attach(candidateHost, shortcutControllerRef?.get()) }
                    }
                }
            }
            hideNativeGlyph(leftImageRef?.get())
        }
        val av = anchorView ?: return false
        val ov = overlayView ?: return false
        if (!av.isAttachedToWindow || !ov.isAttachedToWindow) return false

        val density = av.resources.displayMetrics.density
        val panelActive = stateMachine.isOpen || stateMachine.mode == QuickToolsStateMachine.Mode.PRESSED
        var downHot = false
        if (action == MotionEvent.ACTION_DOWN) {
            val rx = ev.rawX
            val ry = ev.rawY
            // Decide whether this touch could be ours before paying for the gating lookups: a
            // DOWN away from the anchor with nothing open is somebody else's.
            downHot = stateMachine.isOpen || isInAnchorHotZone(rx, ry, density)
            if (!downHot) {
                gestureOwnsTouch = false
                gestureStartedOnAnchor = false
                return false
            }
        }

        val now = android.os.SystemClock.uptimeMillis()
        val screenInteractive = Main.screenOn()
        if (sceneGoingAway && screenInteractive && sceneGoingAwayAt != 0L && now - sceneGoingAwayAt > 800L) {
            sceneGoingAway = false
            sceneGoingAwayAt = 0L
        }
        val effectivelyDozing = sceneAod && !screenInteractive
        // LockTaps has already looked the control centre and the charging animation up for this
        // gesture's DOWN and left the answers in these flags. Asking controlCenterUp() and
        // chargeAnimUp() here again ran two whole-window searches on every touch event, and the
        // mini player's own note records that doing that per frame cost dropped frames.
        val blocked = effectivelyDozing || sceneEditor || sceneControlCenter || sceneGoingAway ||
            Main.bouncerShown() || Main.sGestureOnCentre || ChargeAnim.sGestureOnCharge
        if (blocked) {
            if (panelActive) {
                cancelLongPress()
                stateMachine.abort(immediate = true)
            }
            Fingerprint.setTemporaryHide(false)
            gestureOwnsTouch = false
            gestureStartedOnAnchor = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return false
        }

        val slopDp = min(ViewConfiguration.get(av.context).scaledTouchSlop / density, 8f)
        val isRtl = av.layoutDirection == View.LAYOUT_DIRECTION_RTL

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                val rx = ev.rawX
                val ry = ev.rawY
                if (stateMachine.isOpen) {
                    gestureOwnsTouch = true
                    gestureStartedOnAnchor = false
                    val child = ov.hitTestChild(rx, ry)
                    stateMachine.onOpenDown(child)
                    return true
                }
                if (downHot) {
                    gestureOwnsTouch = true
                    gestureStartedOnAnchor = true
                    stateMachine.onAnchorDown(rx / density, ry / density)
                    armLongPress()
                    return true
                }
                gestureOwnsTouch = false
                gestureStartedOnAnchor = false
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!gestureOwnsTouch) return false
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val rx = ev.getRawX(idx)
                val ry = ev.getRawY(idx)
                if (gestureStartedOnAnchor) {
                    if (stateMachine.mode == QuickToolsStateMachine.Mode.PRESSED) {
                        val moved = hypot(rx - anchorCenterScreenX, ry - anchorCenterScreenY)
                        if (moved / density > slopDp) cancelLongPress()
                    }
                    stateMachine.onMove(
                        xDp = rx / density,
                        yDp = ry / density,
                        originXDp = effectiveAnchorScreenX() / density,
                        originYDp = effectiveAnchorScreenY() / density,
                        touchSlopDp = slopDp,
                        isRtl = isRtl,
                        isSlotDisabled = ::isSlotDisabled,
                    )
                } else {
                    val inside = stateMachine.pressedChildIndex >= 0 &&
                        ov.hitTestChild(rx, ry) == stateMachine.pressedChildIndex
                    stateMachine.onOpenMove(inside)
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (!gestureOwnsTouch) return false
                val upId = ev.getPointerId(ev.actionIndex)
                if (upId == activePointerId) {
                    finishGestureUp(ev.getRawX(ev.actionIndex), ev.getRawY(ev.actionIndex))
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!gestureOwnsTouch) return false
                finishGestureUp(ev.rawX, ev.rawY)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!gestureOwnsTouch) return false
                cancelLongPress()
                stateMachine.onCancel()
                gestureOwnsTouch = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }
        }
        return gestureOwnsTouch
    }

    private fun finishGestureUp(rawX: Float, rawY: Float) {
        cancelLongPress()
        if (gestureStartedOnAnchor) {
            stateMachine.onUp(
                persistentFlashActive = isPersistentFlashActive(),
                isSlotDisabled = ::isSlotDisabled,
            )
        } else {
            val child = overlayView?.hitTestChild(rawX, rawY) ?: QuickToolsPhysics.CHILD_INDEX_NONE
            stateMachine.onOpenUp(child, isSlotDisabled = ::isSlotDisabled)
        }
        gestureOwnsTouch = false
        gestureStartedOnAnchor = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun isInAnchorHotZone(rawX: Float, rawY: Float, density: Float): Boolean {
        val left = leftRef?.get() ?: return false
        if (!left.isShown || left.width <= 0 || left.height <= 0) return false
        scratchMatrix.reset()
        left.transformMatrixToGlobal(scratchMatrix)
        scratchPt[0] = left.width / 2f
        scratchPt[1] = left.height / 2f
        scratchMatrix.mapPoints(scratchPt)
        anchorCenterScreenX = scratchPt[0]
        anchorCenterScreenY = scratchPt[1]

        val frame = (left.parent as? View)?.takeIf { p ->
            runCatching { p.resources.getResourceEntryName(p.id) }.getOrNull()?.endsWith("_layout") == true
        }
        if (frame != null && frame.isShown && frame.width > 0 && frame.height > 0) {
            val loc = IntArray(2)
            frame.getLocationOnScreen(loc)
            if (rawX >= loc[0] && rawX <= loc[0] + frame.width &&
                rawY >= loc[1] && rawY <= loc[1] + frame.height
            ) {
                return true
            }
        }
        val hitR = maxOf(34f * density, left.width / 2f, leftDiscDiameterPx / 2f * 1.25f)
        return hypot(rawX - anchorCenterScreenX, rawY - anchorCenterScreenY) <= hitR
    }

    private fun isSlotDisabled(index: Int): Boolean {
        val slot = settings.slots.getOrNull(index) ?: return false
        return actions?.isSlotDisabled(slot) == true
    }

    private fun isPersistentFlashActive(): Boolean =
        settings.persistFlash && actions?.torchOn == true

    private fun isMergeActive(): Boolean {
        if (settings.coexistMode != QuickToolsConfig.COEXIST_MERGE) return false
        val age = android.os.SystemClock.uptimeMillis() - leftDiscUpdatedAt
        return leftDiscVisible && age < 250L
    }

    private fun armLongPress() {
        cancelLongPress()
        val task = Runnable {
            longPressTask = null
            if (gestureOwnsTouch && gestureStartedOnAnchor) {
                stateMachine.onLongPressTimeout()
            }
        }
        longPressTask = task
        Gen.postDelayed(task, QuickToolsConfig.LONG_PRESS_MS)
    }

    private fun cancelLongPress() {
        longPressTask?.let { Gen.removeCallbacks(it) }
        longPressTask = null
    }

    private fun scheduleDebouncedRebind() {
        // Called from onPreDrawSync whenever the shortcut button is detached. Re-posting on every
        // frame both churned a Runnable/Message per frame and kept resetting the 120ms timer, so
        // a window that kept drawing never got its rebind. One pending task, and at most one
        // attempt per REBIND_INTERVAL_MS, like MiniPlayerRuntime.onShortcutsDetached.
        if (rebindTask != null) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastRebindAt < REBIND_INTERVAL_MS) return
        lastRebindAt = now
        val task = Runnable {
            rebindTask = null
            hostRef?.get()?.let { h ->
                if (h.isAttachedToWindow) {
                    runCatching { attach(h, shortcutControllerRef?.get()) }
                        .onFailure { Xp.w(TAG + "rebind failed: $it") }
                }
            }
        }
        rebindTask = task
        Gen.postDelayed(task, 120L)
    }

    private fun scheduleAttach(root: View, controller: Any?) {
        val task = Runnable {
            runCatching { attach(root, controller) }
                .onFailure { Xp.w(TAG + "attach failed: $it") }
        }
        Gen.post(task)
        Gen.postDelayed(task, 250L)
    }

    private fun attach(root: View, controller: Any?) {
        val ctx = root.context
        // One parse: parse() already defaults anything missing or malformed, so the
        // parse -> toJson -> parse round trip through fromPreferences() bought nothing.
        settings = QuickToolsConfig.parse(getPrefs(ctx).getString(QuickToolsConfig.PREFS_KEY, null))
        stateMachine.slotCount = settings.slots.size
        if (!settings.enabled) {
            detachViews()
            return
        }
        val host = root.rootView as? ViewGroup ?: return
        val left = resolveLeftShortcut(controller, root, host) ?: return
        val leftImg = findImageView(left)
        val existingLeft = leftRef?.get()
        if (existingLeft === left && anchorView?.isAttachedToWindow == true && overlayView?.isAttachedToWindow == true) {
            if (leftImg != null && leftImg.imageAlpha != 0) leftNativeImageAlpha = leftImg.imageAlpha
            hideNativeGlyph(leftImg)
            syncVisualState()
            return
        }
        detachViews()

        val kgRoot = findKeyguardRoot(left, host) ?: host
        hostRef = WeakReference(host)
        rootRef = WeakReference(kgRoot)
        leftRef = WeakReference(left)
        leftImageRef = leftImg?.let(::WeakReference)
        shortcutControllerRef = controller?.let(::WeakReference)

        if (actions == null) {
            actions = QuickToolsActions(ctx.applicationContext, loader ?: ctx.classLoader) {
                syncVisualState()
            }
        }
        actions?.start()

        // Infer initial dark/light wallpaper polarity from native icon tint before first callback.
        readInitialDarkMode(leftImg)
        leftNativeImageAlpha = leftImg?.imageAlpha ?: 255
        hideNativeGlyph(leftImg)

        val sysCtx = host.context
        val density = sysCtx.resources.displayMetrics.density
        val framePx = (QuickToolsConfig.BUTTON_SIZE_DP * 1.8f * density).roundToInt().coerceAtLeast(1)
        val av = QuickToolsAnchorView(sysCtx) {
            // Invalidate host during anchor press bounce so ShortcutDiscs mirrors pressScale smoothly.
            hostRef?.get()?.invalidate()
        }
        if (leftDiscDiameterPx > 0) av.setDiameterPx(leftDiscDiameterPx)
        av.setIconScale(settings.iconScale)
        val slotIndex = findAnchorInsertIndex(kgRoot, left)
        kgRoot.addView(av, slotIndex, ViewGroup.LayoutParams(framePx, framePx))
        Gen.ownView(kgRoot, av)
        anchorView = av

        val ov = QuickToolsOverlayView(sysCtx)
        if (leftDiscDiameterPx > 0) ov.setItemDiameterPx(leftDiscDiameterPx)
        ov.updateSettings(settings)
        host.addView(ov, findOverlayInsertIndex(host), ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        Gen.ownView(host, ov)
        overlayView = ov

        QuickToolsIcons.preload(sysCtx, settings.slots) {
            anchorView?.refreshGlyph()
            overlayView?.refreshIcons()
        }

        val pd = ViewTreeObserver.OnPreDrawListener {
            onPreDrawSync()
            true
        }
        preDrawListener = pd
        Gen.preDraw(host, pd)

        val dl = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                scheduleDebouncedRebind()
            }
        }
        detachListener = dl
        Gen.attachState(left, dl)

        val hl = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (hostRef?.get() === v) detachViews()
            }
        }
        hostDetachListener = hl
        Gen.attachState(host, hl)

        syncAnchorEnvironment()
        syncVisualState()
        lastRebindAt = 0L
        Xp.log(TAG + "attached host=${host.javaClass.simpleName} kgRoot=${kgRoot.javaClass.simpleName} slot=$slotIndex")
    }

    private fun onPreDrawSync() {
        val left = leftRef?.get() ?: return
        val av = anchorView ?: return
        val kgRoot = rootRef?.get() ?: return
        val host = hostRef?.get() ?: return
        if (!left.isAttachedToWindow) {
            scheduleDebouncedRebind()
            return
        }
        if (!av.isAttachedToWindow || !kgRoot.isAttachedToWindow) return

        // Re-apply imageAlpha=0 if OEM reset drawable/tint during a theme/shortcut update.
        val img = leftImageRef?.get() ?: findImageView(left)?.also { leftImageRef = WeakReference(it) }
        if (img != null) hideNativeGlyph(img)

        // Keep anchorView strictly AFTER the shortcut branch in kgRoot so it always renders ABOVE
        // ShortcutDiscs.discs[0] and never interferes with ShortcutDiscs.discInPlace().
        ensureAnchorAboveBranch(kgRoot, left, av)

        if (!left.isShown || left.width <= 0 || left.height <= 0) {
            if (av.alpha != 0f) av.alpha = 0f
            return
        }

        // Compute screen coordinates of left shortcut center.
        scratchMatrix.reset()
        left.transformMatrixToGlobal(scratchMatrix)
        scratchPt[0] = left.width / 2f
        scratchPt[1] = left.height / 2f
        scratchMatrix.mapPoints(scratchPt)
        anchorCenterScreenX = scratchPt[0]
        anchorCenterScreenY = scratchPt[1]

        val useMerge = isMergeActive()
        if (useMerge) {
            applyAnchorTransform(
                av,
                leftDiscCx,
                leftDiscCy,
                leftDiscZoom * leftDiscIconScale,
                leftDiscFade,
                useMerge = true,
            )
        } else {
            scratchMatrix.reset()
            kgRoot.transformMatrixToGlobal(scratchMatrix)
            if (!scratchMatrix.invert(scratchInv)) return
            scratchPt[0] = anchorCenterScreenX
            scratchPt[1] = anchorCenterScreenY
            scratchInv.mapPoints(scratchPt)

            scratchMatrix.reset()
            left.transformMatrixToGlobal(scratchMatrix)
            scratchMatrix.postConcat(scratchInv)
            scratchUnit[0] = 0f; scratchUnit[1] = 0f
            scratchUnit[2] = 1f; scratchUnit[3] = 0f
            scratchMatrix.mapPoints(scratchUnit)
            val zoom = hypot(scratchUnit[2] - scratchUnit[0], scratchUnit[3] - scratchUnit[1])
            val fade = chainFade(left, kgRoot, host)
            applyAnchorTransform(av, scratchPt[0], scratchPt[1], zoom, fade, useMerge = false)
        }

        if (overlayView?.isShowingOrAnimating == true) {
            overlayView?.setEnvironment(
                effectiveAnchorScreenX(),
                effectiveAnchorScreenY(),
                darkWallpaper,
                actions?.torchOn == true,
                actions?.isFlashDisabled == true,
                av.layoutDirection == View.LAYOUT_DIRECTION_RTL,
            )
        }
    }

    private fun applyAnchorTransform(
        av: QuickToolsAnchorView,
        targetX: Float,
        targetY: Float,
        zoom: Float,
        fade: Float,
        useMerge: Boolean,
    ) {
        val tx = targetX - av.width / 2f - av.left
        val ty = targetY - av.height / 2f - av.top
        val finalTx = if (abs(zoom - 1f) < 0.0005f) kotlin.math.round(tx) else tx
        val finalTy = if (abs(zoom - 1f) < 0.0005f) kotlin.math.round(ty) else ty
        if (abs(av.translationX - finalTx) > 0.25f) av.translationX = finalTx
        if (abs(av.translationY - finalTy) > 0.25f) av.translationY = finalTy
        if (abs(av.scaleX - zoom) > 0.0005f) av.scaleX = zoom
        if (abs(av.scaleY - zoom) > 0.0005f) av.scaleY = zoom
        val targetFade = if (sceneAod && fade < 0.05f) 0f else fade
        if (abs(av.alpha - targetFade) > 0.004f) av.alpha = targetFade

        av.setVisualState(
            darkWallpaper = darkWallpaper,
            mergeMode = useMerge,
            persistentFlash = isPersistentFlashActive(),
            flashDisabled = actions?.isFlashDisabled == true,
            hiddenByOpen = overlayView?.isShowingOrAnimating == true,
        )
    }

    private fun ensureAnchorAboveBranch(kgRoot: ViewGroup, left: View, av: QuickToolsAnchorView) {
        if (av.parent !== kgRoot) return
        var branch: View? = left
        while (branch != null && branch.parent !== kgRoot) {
            branch = branch.parent as? View
        }
        val branchIdx = if (branch != null) kgRoot.indexOfChild(branch) else return
        val avIdx = kgRoot.indexOfChild(av)
        if (branchIdx >= 0 && avIdx in 0 until branchIdx) {
            kgRoot.removeView(av)
            val newBranchIdx = kgRoot.indexOfChild(branch)
            val target = if (newBranchIdx >= 0) (newBranchIdx + 1).coerceAtMost(kgRoot.childCount) else kgRoot.childCount
            kgRoot.addView(av, target)
        }
    }

    private fun ensureOverlayZOrder() {
        val host = hostRef?.get() ?: return
        val ov = overlayView ?: return
        if (ov.parent !== host) return
        val wanted = findOverlayInsertIndex(host, exclude = ov)
        val cur = host.indexOfChild(ov)
        // If MiniPlayer or another lock screen view was added after overlayView, lift overlayView
        // right before the bouncer/control center so its unified blur covers the island too.
        if (cur in 0 until wanted) {
            host.removeView(ov)
            val nextIdx = findOverlayInsertIndex(host, exclude = null).coerceIn(0, host.childCount)
            host.addView(ov, nextIdx)
        }
    }

    private fun effectiveAnchorScreenX(): Float =
        if (anchorOriginFrozen) frozenAnchorScreenX else anchorCenterScreenX

    private fun effectiveAnchorScreenY(): Float =
        if (anchorOriginFrozen) frozenAnchorScreenY else anchorCenterScreenY

    private fun freezeAnchorOrigin() {
        if (anchorCenterScreenX <= 0f && anchorCenterScreenY <= 0f) {
            leftRef?.get()?.let { left ->
                if (left.isAttachedToWindow && left.width > 0 && left.height > 0) {
                    scratchMatrix.reset()
                    left.transformMatrixToGlobal(scratchMatrix)
                    scratchPt[0] = left.width / 2f
                    scratchPt[1] = left.height / 2f
                    scratchMatrix.mapPoints(scratchPt)
                    anchorCenterScreenX = scratchPt[0]
                    anchorCenterScreenY = scratchPt[1]
                }
            }
        }
        frozenAnchorScreenX = anchorCenterScreenX
        frozenAnchorScreenY = anchorCenterScreenY
        anchorOriginFrozen = true
    }

    private fun syncAnchorEnvironment() {
        val av = anchorView ?: return
        overlayView?.setEnvironment(
            effectiveAnchorScreenX(),
            effectiveAnchorScreenY(),
            darkWallpaper,
            actions?.torchOn == true,
            actions?.isFlashDisabled == true,
            av.layoutDirection == View.LAYOUT_DIRECTION_RTL,
        )
    }

    private fun syncVisualState() {
        anchorView?.setVisualState(
            darkWallpaper = darkWallpaper,
            mergeMode = isMergeActive(),
            persistentFlash = isPersistentFlashActive(),
            flashDisabled = actions?.isFlashDisabled == true,
            hiddenByOpen = overlayView?.isShowingOrAnimating == true,
        )
        syncAnchorEnvironment()
    }

    private fun prepareContentTargets() {
        val host = hostRef?.get() ?: return
        val kgRoot = rootRef?.get()
        val ov = overlayView
        val targets = ArrayList<View>(4)

        if (kgRoot != null && kgRoot !== host && kgRoot.visibility == View.VISIBLE) {
            targets.add(kgRoot)
            // If lock screen notifications live outside keyguard_root_view, scale them too.
            val nssId = host.resources.getIdentifier("notification_stack_scroller", "id", SYSUI_PKG)
            val nss = if (nssId != 0) host.findViewById<View>(nssId) else null
            if (nss != null && nss !== kgRoot && nss !== ov && nss.visibility == View.VISIBLE &&
                !isDescendant(nss, kgRoot) && !isDescendant(kgRoot, nss) && !isExcludedFromScale(nss)
            ) {
                targets.add(nss)
            }
        } else {
            // Fallback when keyguard_root_view is not distinct from host: scale non-excluded host children.
            for (i in 0 until host.childCount) {
                val child = host.getChildAt(i)
                if (child === ov || child.visibility != View.VISIBLE) continue
                if (isExcludedFromScale(child)) continue
                targets.add(child)
            }
        }
        ov?.setContentTargets(host, targets)
    }

    private fun isExcludedFromScale(v: View): Boolean {
        val name = v.javaClass.name
        if (name.contains("Bouncer") || name.contains("ControlCenter") ||
            name.contains("QuickTools") || name.contains("KeyguardSecurity") ||
            name.contains("MiniPlayer") || name.contains("SmallIsland") ||
            name.contains("ShortcutDisc") || name.contains("Morph") ||
            name.contains("Lyric") || name.contains("CoverCard") ||
            name.contains("Scrim") || name.contains("Backdrop") ||
            name.contains("NavigationBar")
        ) {
            return true
        }
        val entry = runCatching {
            if (v.id == View.NO_ID) "" else v.resources.getResourceEntryName(v.id)
        }.getOrDefault("")
        return entry.contains("bouncer") || entry.contains("control_center") ||
            entry.contains("keyguard_security") || entry.contains("status_bar") ||
            entry.contains("scrim") || entry.contains("backdrop") ||
            entry.contains("navigation_bar")
    }

    private fun isDescendant(target: View, parent: View): Boolean {
        var cur: View? = target
        while (cur != null) {
            if (cur === parent) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun resolveLeftShortcut(controller: Any?, root: View, host: ViewGroup): View? {
        val viaController = runCatching {
            val m = controller?.javaClass?.methods?.firstOrNull {
                it.name == "onSystemUIAction\$1" && it.parameterCount == 2
            } ?: return@runCatching null
            m.invoke(
                controller,
                Bundle().apply { putBoolean("isLeftShortcutView", true) },
                "getShortcutView",
            ) as? View
        }.getOrNull()
        if (viaController != null && isDescendant(viaController, host)) return viaController

        val res = host.resources
        val leftId = res.getIdentifier("shortcut_view_left", "id", SYSUI_PKG)
        val leftLayoutId = res.getIdentifier("shortcut_view_left_layout", "id", SYSUI_PKG)
        var leftView: View? = null
        var leftLayout: View? = null
        fun visit(v: View) {
            val entry = runCatching {
                if (v.id == View.NO_ID) "" else v.resources.getResourceEntryName(v.id)
            }.getOrDefault("")
            if ((leftId != 0 && v.id == leftId) || entry == "shortcut_view_left") {
                if (isDescendant(v, host)) leftView = v
            }
            if ((leftLayoutId != 0 && v.id == leftLayoutId) || entry == "shortcut_view_left_layout") {
                if (isDescendant(v, host)) leftLayout = v
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(root)
        if (leftView == null && root !== host) visit(host)
        return leftView ?: leftLayout
    }

    /**
     * Resolves `keyguard_root_view` using SystemUI's own package (`com.android.systemui`) rather
     * than `left.context.packageName` (which belongs to the `com.miui.aod` shortcut plugin).
     */
    private fun findKeyguardRoot(left: View, host: ViewGroup): ViewGroup? {
        val id = host.resources.getIdentifier("keyguard_root_view", "id", SYSUI_PKG)
        var cur: View? = left.parent as? View
        while (cur != null && cur !== host) {
            if (cur is ViewGroup) {
                if (id != 0 && cur.id == id) return cur
                val entry = runCatching {
                    if (cur.id == View.NO_ID) "" else cur.resources.getResourceEntryName(cur.id)
                }.getOrDefault("")
                if (entry == "keyguard_root_view") return cur
            }
            cur = cur.parent as? View
        }
        return null
    }

    /** Places the anchor directly AFTER the shortcut branch so it draws ABOVE ShortcutDiscs.discs[0]. */
    private fun findAnchorInsertIndex(kgRoot: ViewGroup, left: View): Int {
        var branch: View? = left
        while (branch != null && branch.parent !== kgRoot) {
            branch = branch.parent as? View
        }
        val idx = if (branch != null) kgRoot.indexOfChild(branch) else -1
        return if (idx >= 0) (idx + 1).coerceIn(0, kgRoot.childCount) else kgRoot.childCount
    }

    private fun findOverlayInsertIndex(host: ViewGroup, exclude: View? = null): Int {
        for (i in 0 until host.childCount) {
            val child = host.getChildAt(i)
            if (child === exclude) continue
            val entry = runCatching {
                if (child.id == View.NO_ID) "" else child.resources.getResourceEntryName(child.id)
            }.getOrDefault("")
            if (entry.contains("bouncer") || entry.contains("security") || entry.contains("control_center")) {
                return i
            }
        }
        return host.childCount
    }

    private fun findImageView(v: View): ImageView? {
        if (v is ImageView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findImageView(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** Hides the OEM glyph with imageAlpha 0, remembering the OEM's own value to hand back. */
    private fun hideNativeGlyph(img: ImageView?) {
        if (img == null) return
        if (img.imageAlpha != 0) {
            leftNativeImageAlpha = img.imageAlpha
            img.imageAlpha = 0
        }
    }

    private fun restoreNativeLeftGlyph() {
        leftImageRef?.get()?.let { img ->
            runCatching { img.imageAlpha = leftNativeImageAlpha }
        }
    }

    private fun readInitialDarkMode(img: ImageView?) {
        val tint: ColorStateList = img?.imageTintList ?: return
        val c = tint.defaultColor
        val lum = 0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)
        darkWallpaper = lum > 140f
    }

    private fun chainFade(v: View, upTo: View, host: View): Float {
        var fade = 1f
        var cur: View? = v
        while (cur != null && cur !== upTo && cur !== host) {
            fade *= cur.alpha * cur.transitionAlpha
            cur = cur.parent as? View
        }
        return fade
    }

    private fun detachViews() {
        cancelLongPress()
        rebindTask?.let { Gen.removeCallbacks(it) }
        rebindTask = null
        stateMachine.abort(immediate = true)
        anchorOriginFrozen = false
        Fingerprint.setTemporaryHide(false)
        // Release the torch callback and battery receiver with the views; attach() restarts them.
        actions?.stop()
        restoreNativeLeftGlyph()
        val host = hostRef?.get()
        val pd = preDrawListener
        if (host != null && pd != null) {
            runCatching { Gen.unpreDraw(host.viewTreeObserver, pd) }
        }
        preDrawListener = null
        val left = leftRef?.get()
        val dl = detachListener
        if (left != null && dl != null) {
            // Through Gen: removeOnAttachStateChangeListener alone left the AttachReg (and its
            // strong reference to the old button row) in Gen's ledger until the next retire.
            runCatching { Gen.unattachState(left, dl) }
        }
        detachListener = null
        val hl = hostDetachListener
        if (host != null && hl != null) {
            runCatching { Gen.unattachState(host, hl) }
        }
        hostDetachListener = null

        anchorView?.let { av ->
            av.stopAnimations()
            runCatching { (av.parent as? ViewGroup)?.removeView(av) }
            Gen.unownView(av)
        }
        anchorView = null
        overlayView?.let { ov ->
            ov.forceCleanup()
            runCatching { (ov.parent as? ViewGroup)?.removeView(ov) }
            Gen.unownView(ov)
        }
        overlayView = null
    }

    /** Busy check for hot reload: refuse while menu is open or mid-gesture. */
    @JvmStatic fun busy(): Boolean =
        stateMachine.isOpen || stateMachine.mode == QuickToolsStateMachine.Mode.PRESSED ||
            overlayView?.isShowingOrAnimating == true

    /** Host-only state exported across hot-reload handoff (passes HotReloadState checks). */
    @JvmStatic fun save(): Array<Any?> = arrayOf(
        hostRef?.get(),
        shortcutControllerRef?.get(),
    )

    /** State adopted by the next generation on hot reload. */
    @JvmStatic fun adopt(root: View?, controller: Any?) {
        if (controller != null) shortcutControllerRef = WeakReference(controller)
        val target = root ?: Main.sContainer
        if (target != null) {
            scheduleAttach(target, controller)
        }
    }

    /**
     * Screen went off. The finger is gone and, with the AOD off or the doze hook missing, so is
     * the doze scene signal: close here instead of leaving the panel, its blur, the 0.9 scale and
     * the hidden fingerprint through the wake until the first touch.
     */
    @JvmStatic fun onScreenOff() {
        cancelLongPress()
        stateMachine.abort(immediate = true)
        Fingerprint.setTemporaryHide(false)
        gestureOwnsTouch = false
        gestureStartedOnAnchor = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    /** Full retirement cleanup restoring all OEM state and releasing resources. */
    @JvmStatic fun retire() {
        cancelLongPress()
        rebindTask?.let { Gen.removeCallbacks(it) }
        rebindTask = null
        sceneGoingAwayAt = 0L
        stateMachine.abort(immediate = true)
        anchorOriginFrozen = false
        Fingerprint.setTemporaryHide(false)
        // As on an explicit disable: the anchor is being taken away, so do not leave the
        // persistent torch lit behind it.
        actions?.setTorchOff()
        detachViews()
        actions?.stop()
        actions = null
        QuickToolsIcons.clearCache()
        glassGenProvider = null
        glassDresser = null
        glassInkProvider = null
        hostRef = null
        rootRef = null
        leftRef = null
        leftImageRef = null
        shortcutControllerRef = null
        leftDiscVisible = false
        leftDiscUpdatedAt = 0L
        leftNativeImageAlpha = 255
        gestureOwnsTouch = false
        gestureStartedOnAnchor = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    /** Diagnostic probe: `adb shell ... --es op quicktools`. */
    @JvmStatic fun probe(context: Context, intent: Intent): String {
        val action = intent.getStringExtra("action")
        if ("open" == action) {
            Gen.post {
                if (settings.enabled && !stateMachine.isOpen) {
                    stateMachine.onAnchorDown(0f, 0f)
                    stateMachine.onLongPressTimeout()
                }
            }
            return "opening"
        }
        if ("close" == action) {
            Gen.post { stateMachine.abort(immediate = false) }
            return "closing"
        }
        if ("config" == action) {
            intent.getStringExtra("json")?.let { applyConfig(context, it) }
        }
        val av = anchorView
        val ov = overlayView
        val kg = rootRef?.get()
        val br = leftRef?.get()
        val avIdx = if (kg != null && av != null) kg.indexOfChild(av) else -1
        return "enabled=${settings.enabled} coexist=${settings.coexistMode} mode=${stateMachine.mode} " +
            "open=${stateMachine.isOpen} active=${stateMachine.curHitIndex} slots=${settings.slots.size} " +
            "dark=$darkWallpaper torch=${actions?.torchOn} flashDisabled=${actions?.isFlashDisabled} " +
            "merge=${isMergeActive()} glass=${glassDresser != null} gen=${glassMaterialGeneration()} " +
            "kgRoot=${kg?.javaClass?.simpleName} avIdx=$avIdx left=${br?.javaClass?.simpleName} " +
            "anchor=(${anchorCenterScreenX.roundToInt()},${anchorCenterScreenY.roundToInt()}) " +
            "avVis=${av?.visibility} ovVis=${ov?.visibility} aod=$sceneAod editor=$sceneEditor cc=$sceneControlCenter"
    }
}
