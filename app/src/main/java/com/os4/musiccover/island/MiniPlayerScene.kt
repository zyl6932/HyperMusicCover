// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 btm_m
package com.os4.musiccover.island

import com.os4.musiccover.Main
import com.os4.musiccover.Xp
import com.os4.musiccover.quicktools.QuickToolsRuntime
/**
 * The editor reuses the keyguard window, and the control centre is drawn over it. Their explicit
 * SystemUI states decide whether the lock screen the mini player belongs to is actually what is
 * showing.
 *
 * Not the full-screen charging animation: it is a view added on top of the lock screen, which
 * stays as it is underneath. Counted as a block, the pill went for the animation's few seconds
 * and the media card stood in for it, then the pill came back as the animation ended.
 */
internal object MiniPlayerScene {
    @Volatile private var editorActive = false
    @Volatile private var controlCenterActive = false
    @Volatile var keyguardGoingAway = false
        private set
    @Volatile private var keyguardGoingAwayAt = 0L
    @Volatile var aodActive = false
        private set
    @Volatile private var fullScreenAod = false

    /**
     * Unlock fade-out lasts a few hundred ms. If keyguardGoingAway stays true past this while
     * the keyguard is still locked (cancelled unlock or missed notifyKeyguardState(true)), clear it.
     */
    private const val GOING_AWAY_MAX_MS = 1500L

    /**
     * The doze is the full-screen AOD, the one that keeps the row (holdButtonsThroughDoze).
     * Any other AOD - the plugin's or the linkage style - is the OEM's alone: the row goes
     * out with the lock screen's own fade and stays out until the wake.
     */
    val fullScreenAodActive: Boolean
        get() = aodActive && fullScreenAod

    val customAodActive: Boolean
        get() = aodActive && !fullScreenAod

    val blocksMiniPlayer: Boolean
        get() = editorActive

    val controlCenterIsActive: Boolean
        get() = controlCenterActive

    /** Each hook alone: a renamed class costs the one signal it carried, nothing else. */
    fun install(cl: ClassLoader) {
        fun hook(id: String, className: String, methodName: String, before: (List<Any?>) -> Unit) {
            runCatching {
                Xp.hookAll(id, Xp.findClass(className, cl), methodName) { chain ->
                    before(chain.args)
                    chain.proceed()
                }
            }.onFailure { Xp.w("MCMini: scene hook $methodName unavailable: $it") }
        }
        hook("sysui.mini.scene.going_away",
            "com.android.keyguard.injector.KeyguardViewMediatorInjector", "keyguardGoingAway") {
            setKeyguardGoingAway(true)
        }
        hook("sysui.mini.scene.keyguard_state",
            "com.android.systemui.statusbar.policy.KeyguardStateControllerImpl", "notifyKeyguardState") {
            if (it.firstOrNull() == true) setKeyguardGoingAway(false)
        }
        hook("sysui.mini.scene.dozing",
            "com.android.systemui.statusbar.StatusBarStateControllerImpl", "setIsDozing") {
            setAodActive(it.firstOrNull() == true)
        }
        hook("sysui.mini.scene.editor",
            "com.android.keyguard.editor.KeyguardEditorHelper", "setEditorState") {
            setEditorActive(it.firstOrNull()?.toString() != "IDEL")
        }
        runCatching {
            val listener = Xp.findClass(
                "com.miui.systemui.controlcenter.container.ControlCenterContainerController\$onExpandChangeListener\$1",
                cl,
            )
            Xp.hookAll("sysui.mini.scene.expand", listener, "onExpandStateChanged") { chain ->
                val state = chain.args.firstOrNull()?.toString()
                if (state != null && state != "COLLAPSED") setControlCenterActive(true)
                val result = chain.proceed()
                if (state == "COLLAPSED") setControlCenterActive(false)
                result
            }
        }.onFailure { Xp.w("MCMini: control centre scene hook unavailable: $it") }
    }

    private fun setEditorActive(active: Boolean) {
        if (editorActive == active) return
        editorActive = active
        QuickToolsRuntime.onSceneChanged(aodActive, editorActive, controlCenterActive, keyguardGoingAway)
        MiniPlayerRuntime.refresh()
    }

    private fun setControlCenterActive(active: Boolean) {
        if (controlCenterActive == active) return
        controlCenterActive = active
        QuickToolsRuntime.onSceneChanged(aodActive, editorActive, controlCenterActive, keyguardGoingAway)
        MiniPlayerRuntime.refresh()
    }

    private fun setAodActive(active: Boolean) {
        val keyguardExitReset = active && keyguardGoingAway
        if (keyguardExitReset) {
            keyguardGoingAway = false
            keyguardGoingAwayAt = 0L
        }
        // Asked once per change of the doze, not per frame: it reflects into the AOD manager.
        val fullScreen = active && (aodActive && fullScreenAod || Main.fullAodOn())
        if (aodActive == active && fullScreenAod == fullScreen && !keyguardExitReset) return
        fullScreenAod = fullScreen
        aodActive = active
        QuickToolsRuntime.onSceneChanged(aodActive, editorActive, controlCenterActive, keyguardGoingAway)
        DateStatus.onAodChanged()
        if (!active) MiniPlayerRuntime.aodEnded()
        MiniPlayerRuntime.refresh()
    }

    private fun setKeyguardGoingAway(goingAway: Boolean) {
        if (keyguardGoingAway == goingAway) {
            if (goingAway) keyguardGoingAwayAt = android.os.SystemClock.uptimeMillis()
            return
        }
        keyguardGoingAway = goingAway
        keyguardGoingAwayAt = if (goingAway) android.os.SystemClock.uptimeMillis() else 0L
        QuickToolsRuntime.onSceneChanged(aodActive, editorActive, controlCenterActive, keyguardGoingAway)
        if (goingAway) MiniPlayerRuntime.forgetRestoreScene()
        MiniPlayerRuntime.refresh()
    }

    /**
     * Clears stale keyguardGoingAway once the keyguard has actually left the screen, or when an
     * unlock attempt was cancelled and the lock screen remained locked past the fade-out window.
     */
    fun reconcile(locked: Boolean, onKeyguard: Boolean) {
        if (!keyguardGoingAway) return
        val now = android.os.SystemClock.uptimeMillis()
        val leftScreen = !locked && !onKeyguard
        val cancelledOnLock = locked && keyguardGoingAwayAt != 0L &&
            now - keyguardGoingAwayAt > GOING_AWAY_MAX_MS
        if (!leftScreen && !cancelledOnLock) return
        keyguardGoingAway = false
        keyguardGoingAwayAt = 0L
        QuickToolsRuntime.onSceneChanged(aodActive, editorActive, controlCenterActive, keyguardGoingAway)
        if (cancelledOnLock) {
            Xp.log("MCMini: cleared stale keyguardGoingAway while locked")
        }
    }
}
