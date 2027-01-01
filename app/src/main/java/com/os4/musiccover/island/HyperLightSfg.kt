package com.os4.musiccover.island

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.PatternMatcher
import android.provider.Settings
import com.os4.musiccover.BuildConfig
import com.os4.musiccover.Gen

/** HyperLight SFG v1. Only the worker talks to the provider. Snapshots change on the UI thread. */
internal object HyperLightSfg {
    private const val PACKAGE = "com.kiminonawa.HyperLight"
    private val uri = Uri.parse("content://$PACKAGE.provider.softglass")
    private val changes = Uri.withAppendedPath(uri, "snapshot")
    private val main by lazy { Gen.handler() }
    private val worker by lazy { Gen.executor("HmcHlSfg", Thread.NORM_PRIORITY, true) }
    @Volatile private var connection: Client? = null
    @Volatile private var snapshot: SfgSnapshot? = null
    val active: Boolean get() = snapshot?.enabled == true

    fun syncEnabled(context: Context, enabled: Boolean) {
        if (enabled == (connection != null)) return
        if (enabled) {
            val client = Client(context.applicationContext)
            connection = client
            client.start()
        } else {
            val wasActive = snapshot?.enabled == true
            stop()
            if (wasActive) MiniPlayerRuntime.onHyperLightSfgChanged()
        }
    }

    fun stop() {
        val client = connection ?: return
        connection = null
        snapshot = null
        client.stop()
    }

    fun forMaterial(context: Context): SfgSnapshot? {
        val s = snapshot?.takeIf { it.enabled } ?: return null
        val glass = IslandMaterial.state()?.typeName?.startsWith("GLASS_")
            ?: runCatching { Settings.Secure.getInt(context.contentResolver, "material_style", 0) == 1 }
                .getOrDefault(false)
        return if (glass) s else null
    }

    fun describe(): String {
        val s = snapshot ?: return if (connection == null) "sfg=off" else "sfg=unavailable"
        return "sfg=[rev=${s.revision} soft=${s.enabled} unify=${s.unify} preset=${s.preset}]"
    }

    private class Client(private val app: Context) : ContentObserver(main) {
        private val resolver = app.contentResolver
        private val identity = Bundle().apply {
            putString("client_package", BuildConfig.APPLICATION_ID)
            putString("client_name", "HyperMusicCover")
            putString("client_version", BuildConfig.VERSION_NAME)
            putString("client_process", Application.getProcessName())
        }
        private var reading = false
        private var pending = false
        private val packages = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (connection !== this@Client) return
                // A provider missing at boot may have rejected the initial observer.
                optional { Gen.unobserver(resolver, this@Client) }
                observe()
            }
        }

        fun start() {
            val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
                addDataSchemeSpecificPart(PACKAGE, PatternMatcher.PATTERN_LITERAL)
            }
            optional { Gen.receiver(app, packages, filter, Context.RECEIVER_NOT_EXPORTED) }
            observe()
        }

        private fun observe() {
            optional { Gen.observer(resolver, changes, false, this) }
            refresh()
        }

        override fun onChange(selfChange: Boolean) = refresh()

        private fun refresh() {
            if (connection !== this) return
            if (reading) {
                pending = true
                return
            }
            reading = true
            worker.execute {
                if (connection !== this) return@execute
                val next = runCatching {
                    resolver.call(uri, "get_snapshot", null, identity)?.let { decode(it) }
                }.getOrNull()
                main.post {
                    if (connection !== this) return@post
                    reading = false
                    val old = snapshot
                    snapshot = next
                    if ((old?.enabled == true || next?.enabled == true) &&
                        (old?.revision != next?.revision || old?.enabled != next?.enabled)) {
                        MiniPlayerRuntime.onHyperLightSfgChanged()
                    }
                    if (pending) {
                        pending = false
                        refresh()
                    }
                }
            }
        }

        fun stop() {
            optional { Gen.unobserver(resolver, this) }
            optional { Gen.unreceiver(app, packages) }
            worker.execute { optional { resolver.call(uri, "unregister_client", null, identity) } }
        }

        // The package may disappear between registration and teardown. Keep each independent.
        private inline fun optional(action: () -> Unit) {
            try {
                action()
            } catch (_: RuntimeException) {
                // A missing provider or registration is harmless to SystemUI.
            }
        }
    }

    private fun decode(b: Bundle): SfgSnapshot? {
        if (b.getInt("api_version") != 1) return null
        val scene = b.getBundle("scene_brightness") ?: Bundle.EMPTY
        val tint = b.getBundle("tint_notification") ?: Bundle.EMPTY
        fun slots(key: String) = b.getFloatArray(key)?.takeIf { a ->
            a.size >= SfgSnapshot.SLOTS && a.all { it.isFinite() }
        }
        return SfgSnapshot(
            revision = b.getLong("revision"),
            enabled = b.getBoolean("soft_glass_enabled"),
            preset = b.getString("current_preset_id", ""),
            unify = b.getBoolean("unify_enabled"),
            base = slots("unified_base_params") ?: SfgSnapshot.DEFAULT_BASE,
            offsets = slots("slot_offsets") ?: FloatArray(SfgSnapshot.SLOTS),
            mask = if (b.getBoolean("material_active")) b.getLong("slot_mask", 0x1FFFFFC4FFL) else 0L,
            glassPercent = b.getInt("glass_blur_percent", 100).coerceAtLeast(0),
            backgroundPercent = b.getInt("background_blur_percent", 100).coerceAtLeast(0),
            lockBrightness = scene.getFloat("lockscreen"),
            aodBrightness = scene.getFloat("aod"),
            lockOffset = scene.getFloat("offset_lockscreen", 0.48f),
            autoDarken = if (scene.getBoolean("auto_enabled")) scene.getFloat("auto_darken", 0.3f) else 0f,
            tint = tint.getInt("color", -1),
            strength = if (tint.getBoolean("enabled")) tint.getFloat("strength").coerceIn(0f, 1f) else 0f,
        )
    }
}
