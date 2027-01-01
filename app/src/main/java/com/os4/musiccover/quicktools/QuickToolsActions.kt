package com.os4.musiccover.quicktools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.widget.Toast
import com.os4.musiccover.Gen
import com.os4.musiccover.Xp

/**
 * Hardware state (torch availability, torch on/off, battery low guard), haptics, and tool
 * launchers for QuickTools. All listeners are registered through Gen so hot reload cleans them up.
 */
internal class QuickToolsActions(
    private val context: Context,
    private val classLoader: ClassLoader,
    private val onStateChanged: () -> Unit,
) {
    private val tag = "[MCQuickTools] "
    private val handler = Gen.handler()

    @Volatile var torchOn: Boolean = false
        private set
    @Volatile var torchAvailable: Boolean = true
        private set
    @Volatile var batteryPct: Int = 100
        private set

    private var cameraManager: CameraManager? = null
    private var backFlashCameraId: String? = null
    private var torchCb: CameraManager.TorchCallback? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private var torchExecutor: java.util.concurrent.ExecutorService? = null
    private var torchGeneration = 0
    private var registered = false

    val isFlashDisabled: Boolean
        get() = !torchAvailable || batteryPct < QuickToolsConfig.LOW_BATTERY_LIMIT

    fun start() {
        if (registered) return
        registered = true
        registerTorchAsync()
        registerBattery()
    }

    fun stop() {
        if (!registered) return
        registered = false
        torchGeneration++
        torchExecutor?.shutdownNow()
        torchExecutor = null
        val cm = cameraManager
        val cb = torchCb
        if (cm != null && cb != null) {
            runCatching { Gen.untorchCallback(cm, cb) }
        }
        torchCb = null
        val br = batteryReceiver
        if (br != null) {
            runCatching { Gen.unreceiver(context, br) }
        }
        batteryReceiver = null
    }

    /**
     * Enumerating cameras and getCameraCharacteristics are binder calls into cameraserver; they
     * run on this feature's worker so attaching does not block SystemUI's main thread on the
     * lock screen. The callback is registered back on the main thread so stop() cannot race it.
     */
    private fun registerTorchAsync() {
        val gen = ++torchGeneration
        val exec = Gen.executor("mc-qt-torch")
        torchExecutor = exec
        runCatching {
            exec.execute {
                runCatching {
                    val cm = context.getSystemService(CameraManager::class.java) ?: return@runCatching
                    var chosen: String? = null
                    for (cid in cm.cameraIdList) {
                        val ch = cm.getCameraCharacteristics(cid)
                        val hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        val facing = ch.get(CameraCharacteristics.LENS_FACING)
                        if (hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK) {
                            chosen = cid
                            break
                        }
                    }
                    Gen.post { finishRegisterTorch(gen, cm, chosen) }
                }.onFailure {
                    Xp.w(tag + "torch monitor failed: $it")
                }
            }
        }.onFailure {
            Xp.w(tag + "torch worker failed: $it")
        }
    }

    /** Main thread: the camera worker answered; wire the torch callback up if still wanted. */
    private fun finishRegisterTorch(gen: Int, cm: CameraManager, chosen: String?) {
        if (!registered || gen != torchGeneration) return
        cameraManager = cm
        backFlashCameraId = chosen
        if (chosen == null) {
            torchAvailable = false
            Gen.post(onStateChanged)
            return
        }
        val cb = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId != backFlashCameraId) return
                val changed = torchOn != enabled || !torchAvailable
                torchOn = enabled
                torchAvailable = true
                if (changed) Gen.post(onStateChanged)
            }

            override fun onTorchModeUnavailable(cameraId: String) {
                if (cameraId != backFlashCameraId) return
                val changed = torchAvailable || torchOn
                torchAvailable = false
                torchOn = false
                if (changed) Gen.post(onStateChanged)
            }
        }
        torchCb = cb
        runCatching { Gen.torchCallback(cm, cb, handler) }.onFailure {
            torchCb = null
            Xp.w(tag + "torch monitor failed: $it")
        }
    }

    private fun registerBattery() {
        runCatching {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val update: (Intent?) -> Unit = { intent ->
                if (intent != null) {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (level >= 0 && scale > 0) {
                        val pct = (level * 100) / scale
                        if (pct != batteryPct) {
                            batteryPct = pct
                            Gen.post(onStateChanged)
                        }
                    }
                }
            }
            val br = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    update(intent)
                }
            }
            batteryReceiver = br
            val sticky = Gen.receiver(context, br, filter, Context.RECEIVER_NOT_EXPORTED)
            update(sticky)
        }.onFailure {
            Xp.w(tag + "battery monitor failed: $it")
        }
    }

    fun isSlotDisabled(slot: QuickToolsConfig.QuickToolSlot): Boolean =
        slot.isFlash && isFlashDisabled

    fun showDisabledToast(slot: QuickToolsConfig.QuickToolSlot) {
        if (!slot.isFlash) return
        val msg = if (batteryPct < QuickToolsConfig.LOW_BATTERY_LIMIT) {
            "Low battery, flashlight unavailable"
        } else {
            "Flashlight unavailable"
        }
        runCatching { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    }

    fun toggleTorch() {
        if (isFlashDisabled) {
            showDisabledToast(QuickToolsConfig.QuickToolSlot.builtin(QuickToolsConfig.ACTION_FLASH))
            return
        }
        val cm = cameraManager ?: return
        val id = backFlashCameraId ?: return
        val next = !torchOn
        runCatching {
            cm.setTorchMode(id, next)
            torchOn = next
            onStateChanged()
        }.onFailure {
            Xp.w(tag + "setTorchMode($next) failed: $it")
        }
    }

    fun setTorchOff() {
        if (!torchOn) return
        val cm = cameraManager ?: return
        val id = backFlashCameraId ?: return
        runCatching {
            cm.setTorchMode(id, false)
            torchOn = false
            onStateChanged()
        }.onFailure {
            Xp.w(tag + "setTorchMode(false) failed: $it")
        }
    }

    // Runs inside SystemUI, which holds android.permission.VIBRATE; this APK's manifest does not.
    @android.annotation.SuppressLint("MissingPermission")
    fun playHaptic(type: QuickToolsStateMachine.HapticType, enabled: Boolean) {
        if (!enabled) return
        runCatching {
            val vm = context.getSystemService(VibratorManager::class.java)
            val vib = vm?.defaultVibrator ?: context.getSystemService(Vibrator::class.java) ?: return
            if (!vib.hasVibrator()) return
            val effect = when (type) {
                QuickToolsStateMachine.HapticType.LONG_PRESS -> {
                    if (vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)) {
                        VibrationEffect.startComposition()
                            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f)
                            .compose()
                    } else {
                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                    }
                }
                QuickToolsStateMachine.HapticType.HIT_TICK -> {
                    if (vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)) {
                        VibrationEffect.startComposition()
                            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.7f)
                            .compose()
                    } else {
                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    }
                }
            }
            vib.vibrate(effect)
        }.onFailure {
            Xp.d(tag + "haptic skipped: $it")
        }
    }

    fun execute(slot: QuickToolsConfig.QuickToolSlot) {
        when (slot.type) {
            QuickToolsConfig.TYPE_BUILTIN -> executeBuiltin(slot.action)
            QuickToolsConfig.TYPE_APP -> {
                val intent = context.packageManager.getLaunchIntentForPackage(slot.pkg)
                if (intent != null) {
                    launchFromKeyguard(intent, dismissKeyguard = true)
                }
            }
            QuickToolsConfig.TYPE_SHORTCUT -> runCatching {
                val la = context.getSystemService(LauncherApps::class.java) ?: return
                la.startShortcut(slot.pkg, slot.id, null, null, currentUser())
            }.onFailure {
                Xp.w(tag + "startShortcut failed: $it")
            }
            QuickToolsConfig.TYPE_URL -> runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(slot.url))
                launchFromKeyguard(intent, dismissKeyguard = true)
            }.onFailure {
                Xp.w(tag + "open url failed: $it")
            }
        }
    }

    private fun executeBuiltin(action: String) {
        when (action) {
            QuickToolsConfig.ACTION_FLASH -> toggleTorch()
            QuickToolsConfig.ACTION_TIMER -> {
                val miui = intentForPackage("com.android.deskclock")
                    ?.setAction("android.intent.action.SHOW_TIMERS")
                val fallback = Intent(AlarmClock.ACTION_SHOW_TIMERS)
                if (miui != null && canResolve(miui)) {
                    launchFromKeyguard(miui, dismissKeyguard = false)
                } else {
                    launchFromKeyguard(
                        Intent(AlarmClock.ACTION_SHOW_TIMERS).takeIf { canResolve(it) }
                            ?: context.packageManager.getLaunchIntentForPackage("com.android.deskclock")
                            ?: fallback,
                        dismissKeyguard = false,
                    )
                }
            }
            QuickToolsConfig.ACTION_CALCULATOR -> {
                val miui = context.packageManager.getLaunchIntentForPackage("com.miui.calculator")
                val fallback = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
                launchFromKeyguard(miui ?: fallback, dismissKeyguard = true)
            }
            QuickToolsConfig.ACTION_SCANNER -> {
                val miui = context.packageManager.getLaunchIntentForPackage("com.xiaomi.scanner")
                val fallback = Intent("com.xiaomi.scanner.receiver.SCANNER")
                launchFromKeyguard(miui ?: fallback, dismissKeyguard = true)
            }
            QuickToolsConfig.ACTION_CAMERA -> {
                val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                launchFromKeyguard(intent, dismissKeyguard = false)
            }
            QuickToolsConfig.ACTION_RECORDER -> {
                val miui = context.packageManager.getLaunchIntentForPackage("com.android.soundrecorder")
                if (miui != null) launchFromKeyguard(miui, dismissKeyguard = true)
            }
            QuickToolsConfig.ACTION_SCREENSHOT -> {
                // Delay past close animation & blur teardown so screenshot captures the lock screen.
                Gen.postDelayed({ injectScreenshot() }, 450L)
            }
            QuickToolsConfig.ACTION_MEMO -> {
                val miui = context.packageManager.getLaunchIntentForPackage("com.miui.notes")
                if (miui != null) launchFromKeyguard(miui, dismissKeyguard = true)
            }
        }
    }

    private fun intentForPackage(pkg: String): Intent? =
        Intent().setPackage(pkg).takeIf { pkg.isNotEmpty() }

    private fun canResolve(intent: Intent): Boolean =
        runCatching { context.packageManager.resolveActivity(intent, 0) != null }.getOrDefault(false)

    private fun launchFromKeyguard(raw: Intent, dismissKeyguard: Boolean) {
        val intent = Intent(raw).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("from_keyguard_shortcut", true)
        }
        // Prefer SystemUI's ActivityStarter (runtime-resolved class names to survive R8).
        val startedBySysUi = runCatching {
            val depClsName = listOf("com", "android", "systemui", "Dependency").joinToString(".")
            val starterClsName = listOf("com", "android", "systemui", "plugins", "ActivityStarter").joinToString(".")
            val depCls = Xp.findClass(depClsName, classLoader)
            val starterCls = Xp.findClass(starterClsName, classLoader)
            val starter = depCls.getMethod("get", Class::class.java).invoke(null, starterCls) ?: return@runCatching false
            if (dismissKeyguard) {
                starterCls.getMethod("postStartActivityDismissingKeyguard", Intent::class.java, Int::class.javaPrimitiveType)
                    .invoke(starter, intent, 0)
            } else {
                starterCls.getMethod("startActivity", Intent::class.java, Boolean::class.javaPrimitiveType)
                    .invoke(starter, intent, true)
            }
            true
        }.getOrDefault(false)
        if (startedBySysUi) return

        runCatching {
            val current = UserHandle::class.java.getField("CURRENT").get(null) as UserHandle
            Context::class.java.getMethod("startActivityAsUser", Intent::class.java, UserHandle::class.java)
                .invoke(context, intent, current)
        }.onFailure {
            runCatching { context.startActivity(intent) }
                .onFailure { e -> Xp.w(tag + "launch failed: $e") }
        }
    }

    private fun injectScreenshot() {
        runCatching {
            val im = Class.forName("android.hardware.input.InputManager")
                .getMethod("getInstance").invoke(null)
            val inject = im.javaClass.getMethod("injectInputEvent", android.view.InputEvent::class.java, Int::class.javaPrimitiveType)
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val ev = KeyEvent(
                    now, now, action, KeyEvent.KEYCODE_SYSRQ, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
                )
                inject.invoke(im, ev, 0)
            }
        }.onFailure {
            Xp.w(tag + "screenshot failed: $it")
        }
    }

    private fun currentUser(): UserHandle = runCatching {
        val u = android.app.ActivityManager::class.java.getMethod("getCurrentUser").invoke(null) as Int
        UserHandle::class.java.getMethod("of", Int::class.javaPrimitiveType).invoke(null, u) as UserHandle
    }.getOrDefault(Process.myUserHandle())
}
