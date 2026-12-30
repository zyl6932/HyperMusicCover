package com.os4.musiccover.app

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.os4.musiccover.R
import com.os4.musiccover.ui.screen.features.QuickToolsDemo
import com.os4.musiccover.ui.util.AppCard
import com.os4.musiccover.ui.util.AppDialog
import com.os4.musiccover.ui.util.AppDialogButton
import com.os4.musiccover.ui.util.AppDialogButtonRole
import com.os4.musiccover.ui.util.FoldUnder
import com.os4.musiccover.ui.util.LocalOs4Ui
import com.os4.musiccover.ui.util.LocalPageBackdrop
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.firstCard
import com.os4.musiccover.ui.util.nextCard
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

// Self-contained copy of the JSON schema so `app/` does not depend on `quicktools/`.
private const val QT_SCHEMA_VERSION = 1
private const val QT_MIN_SLOTS = 1
private const val QT_MAX_SLOTS = 4
private const val QT_DEFAULT_BLUR_DP = 45f
private const val QT_DEFAULT_ICON_SCALE = 0.85f
private const val QT_COEXIST_MERGE = 0

private val QT_BUILTINS = listOf(
    "flash",
    "timer",
    "calculator",
    "scanner",
    "camera",
    "recorder",
    "screenshot",
    "memo",
)

private val QT_VALID_BUILTINS = QT_BUILTINS.toSet()

private data class QtSlot(
    val type: String,
    val action: String = "",
    val pkg: String = "",
    val id: String = "",
    val url: String = "",
    val label: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("t", type)
        when (type) {
            "builtin" -> put("a", action)
            "app" -> {
                put("pkg", pkg)
                if (label.isNotEmpty()) put("label", label)
            }
            "shortcut" -> {
                put("pkg", pkg)
                put("id", id)
                if (label.isNotEmpty()) put("label", label)
            }
            "url" -> {
                put("url", url)
                if (label.isNotEmpty()) put("label", label)
            }
        }
    }

    fun key(): String = when (type) {
        "builtin" -> "builtin:$action"
        "app" -> "app:$pkg"
        "shortcut" -> "shortcut:$pkg:$id"
        "url" -> "url:$url"
        else -> type
    }

    companion object {
        fun builtin(action: String) = QtSlot("builtin", action = action)

        fun fromJson(obj: JSONObject?): QtSlot? {
            if (obj == null) return null
            return when (obj.optString("t")) {
                "builtin" -> {
                    val a = obj.optString("a")
                    if (a in QT_VALID_BUILTINS) QtSlot("builtin", action = a) else null
                }
                "app" -> {
                    val pkg = obj.optString("pkg").trim()
                    if (pkg.isEmpty()) null else QtSlot("app", pkg = pkg, label = obj.optString("label"))
                }
                "shortcut" -> {
                    val pkg = obj.optString("pkg").trim()
                    val id = obj.optString("id").trim()
                    if (pkg.isEmpty() || id.isEmpty()) null
                    else QtSlot("shortcut", pkg = pkg, id = id, label = obj.optString("label"))
                }
                "url" -> {
                    val url = obj.optString("url").trim()
                    if (url.isEmpty()) null else QtSlot("url", url = url, label = obj.optString("label"))
                }
                else -> null
            }
        }
    }
}

private fun qtDefaultSlots(): List<QtSlot> = listOf(
    QtSlot.builtin("flash"),
    QtSlot.builtin("timer"),
    QtSlot.builtin("calculator"),
    QtSlot.builtin("scanner"),
)

private data class QtConfig(
    val enabled: Boolean = false,
    val coexistMode: Int = QT_COEXIST_MERGE,
    val blurEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val persistFlash: Boolean = true,
    val blurRadiusDp: Float = QT_DEFAULT_BLUR_DP,
    val iconScale: Float = QT_DEFAULT_ICON_SCALE,
    val slots: List<QtSlot> = qtDefaultSlots(),
) {
    fun toJson(): String = JSONObject().apply {
        put("enabled", enabled)
        put("coexistMode", QT_COEXIST_MERGE)
        put("blurEnabled", true)
        put("hapticsEnabled", true)
        put("persistFlash", true)
        put("blurRadiusDp", QT_DEFAULT_BLUR_DP.toDouble())
        put("iconScale", QT_DEFAULT_ICON_SCALE.toDouble())
        val arr = JSONArray()
        for (slot in slots.ifEmpty { qtDefaultSlots() }.take(QT_MAX_SLOTS)) arr.put(slot.toJson())
        put("slots", arr)
    }.toString()

    companion object {
        fun parse(raw: String?): QtConfig {
            val obj = runCatching { JSONObject(raw.orEmpty()) }.getOrDefault(JSONObject())
            val arr = obj.optJSONArray("slots")
            val parsed = ArrayList<QtSlot>(QT_MAX_SLOTS)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    if (parsed.size >= QT_MAX_SLOTS) break
                    QtSlot.fromJson(arr.optJSONObject(i))?.let { parsed.add(it) }
                }
            }
            return QtConfig(
                enabled = runCatching { obj.getBoolean("enabled") }.getOrDefault(false),
                coexistMode = QT_COEXIST_MERGE,
                blurEnabled = true,
                hapticsEnabled = true,
                persistFlash = true,
                blurRadiusDp = QT_DEFAULT_BLUR_DP,
                iconScale = QT_DEFAULT_ICON_SCALE,
                slots = if (parsed.size < QT_MIN_SLOTS) qtDefaultSlots() else parsed,
            )
        }
    }
}

private fun qtSideAngleDeg(count: Int): Float = when (count) {
    2 -> 20f
    3 -> 8f
    else -> 0f
}

private fun qtSlotAngleDeg(index: Int, count: Int): Float {
    if (count <= 1) return 45f
    val side = qtSideAngleDeg(count)
    val start = side
    val end = 90f - side
    return start + (end - start) * index / (count - 1).toFloat()
}

private fun qtBuiltinLabelRes(action: String): Int = when (action) {
    "flash" -> R.string.quicktools_b_flash
    "timer" -> R.string.quicktools_b_timer
    "calculator" -> R.string.quicktools_b_calculator
    "scanner" -> R.string.quicktools_b_scanner
    "camera" -> R.string.quicktools_b_camera
    "recorder" -> R.string.quicktools_b_recorder
    "screenshot" -> R.string.quicktools_b_screenshot
    else -> R.string.quicktools_b_memo
}

private enum class QtDialog { NONE, TYPE, BUILTIN, URL, SLOT, RESET, FULL }

@Composable
internal fun QuickToolsPage(
    blur: Boolean,
    refreshKey: Int,
    onBack: () -> Unit,
    onPickApp: (forShortcut: Boolean) -> Unit,
    pickedEntry: JSONObject?,
    onPickedEntry: () -> Unit,
) {
    val context = LocalContext.current
    var alive by remember { mutableStateOf(false) }
    var schema by remember { mutableIntStateOf(0) }
    var asked by remember { mutableStateOf(false) }
    var config by remember { mutableStateOf(QtConfig()) }
    var dialog by remember { mutableStateOf(QtDialog.NONE) }
    var targetIndex by rememberSaveable { mutableStateOf<Int?>(null) }

    val ready = alive && schema >= QT_SCHEMA_VERSION
    val lost by ModuleBridge.lost.collectAsState()

    LaunchedEffect(lost) {
        if (lost > 0) {
            alive = false
            asked = false
        }
    }

    LaunchedEffect(refreshKey, lost) {
        val reply = ModuleBridge.queryAlive(context)
        asked = true
        alive = reply.alive
        schema = reply.quickToolsConfigSchema
        if (reply.alive && reply.quickToolsConfigSchema >= QT_SCHEMA_VERSION) {
            config = QtConfig.parse(reply.quickToolsConfig)
        }
    }

    fun save(next: QtConfig) {
        config = next
        ModuleBridge.setQuickToolsConfig(context, next.toJson())
    }

    fun applySlot(slot: QtSlot) {
        val list = config.slots.toMutableList()
        val idx = targetIndex
        if (idx != null && idx in list.indices) {
            list[idx] = slot
        } else if (list.size < QT_MAX_SLOTS) {
            list.add(slot)
        }
        targetIndex = null
        save(config.copy(slots = list))
    }

    LaunchedEffect(pickedEntry, asked) {
        if (!asked) return@LaunchedEffect
        val entry = pickedEntry ?: return@LaunchedEffect
        QtSlot.fromJson(entry)?.let { applySlot(it) }
        onPickedEntry()
    }

    val editing = ready && config.enabled
    val urlState = rememberTextFieldState()
    val labelState = rememberTextFieldState()

    PageScaffold(
        title = stringResource(R.string.features_quicktools_title),
        isBlurEnabled = blur,
        onBack = onBack,
        actions = {
            if (editing) {
                val isDefault = config.slots == qtDefaultSlots()
                val canReset = !isDefault
                if (LocalOs4Ui.current) {
                    GlassIconButton(onClick = { if (canReset) dialog = QtDialog.RESET }) {
                        Icon(
                            Icons.Rounded.Refresh,
                            stringResource(R.string.quicktools_reset),
                            modifier = Modifier.size(24.dp),
                            tint = if (canReset) MiuixTheme.colorScheme.onSurface
                            else MiuixTheme.colorScheme.disabledOnSecondaryVariant,
                        )
                    }
                } else {
                    IconButton(enabled = canReset, onClick = { dialog = QtDialog.RESET }) {
                        Icon(
                            Icons.Rounded.Refresh,
                            stringResource(R.string.quicktools_reset),
                            tint = if (canReset) MiuixTheme.colorScheme.onBackground
                            else MiuixTheme.colorScheme.disabledOnSecondaryVariant,
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (editing) {
                val openAdd = {
                    targetIndex = null
                    dialog = if (config.slots.size >= QT_MAX_SLOTS) QtDialog.FULL else QtDialog.TYPE
                }
                val addIcon = remember { MiuixIcons.Symbol.Add.toImageVector() }
                if (LocalOs4Ui.current) {
                    GlassFloatingActionButton(
                        modifier = Modifier.navigationBarsPadding(),
                        onClick = openAdd,
                        backdrop = LocalPageBackdrop.current,
                    ) {
                        Icon(
                            addIcon,
                            stringResource(R.string.quicktools_add_button),
                            tint = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                } else {
                    FloatingActionButton(
                        modifier = Modifier.navigationBarsPadding(),
                        onClick = openAdd,
                    ) {
                        Icon(addIcon, stringResource(R.string.quicktools_add_button), tint = Color.White)
                    }
                }
            }
        },
        dialogs = {
            AppDialog(
                show = dialog == QtDialog.FULL,
                title = stringResource(R.string.quicktools_full_title),
                summary = stringResource(R.string.quicktools_full_desc, QT_MAX_SLOTS),
                onDismissRequest = { dialog = QtDialog.NONE },
            ) {
                AppDialogButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(R.string.quicktools_ok),
                    onClick = { dialog = QtDialog.NONE },
                    role = AppDialogButtonRole.Primary,
                )
            }

            AppDialog(
                show = dialog == QtDialog.RESET,
                title = stringResource(R.string.quicktools_reset),
                summary = stringResource(R.string.quicktools_reset_desc),
                onDismissRequest = { dialog = QtDialog.NONE },
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppDialogButton(
                        modifier = Modifier.weight(1f),
                        text = stringResource(R.string.update_cancel),
                        onClick = { dialog = QtDialog.NONE },
                    )
                    Spacer(Modifier.width(8.dp))
                    AppDialogButton(
                        modifier = Modifier.weight(1f),
                        text = stringResource(R.string.quicktools_reset_do),
                        role = AppDialogButtonRole.Destructive,
                        onClick = {
                            dialog = QtDialog.NONE
                            save(config.copy(slots = qtDefaultSlots()))
                        },
                    )
                }
            }

            AppDialog(
                show = dialog == QtDialog.TYPE,
                title = stringResource(R.string.quicktools_add_title),
                onDismissRequest = { dialog = QtDialog.NONE },
            ) {
                Column {
                    BasicComponent(
                        title = stringResource(R.string.quicktools_type_builtin),
                        onClick = { dialog = QtDialog.BUILTIN },
                    )
                    BasicComponent(
                        title = stringResource(R.string.quicktools_type_app),
                        onClick = {
                            dialog = QtDialog.NONE
                            onPickApp(false)
                        },
                    )
                    BasicComponent(
                        title = stringResource(R.string.quicktools_type_shortcut),
                        onClick = {
                            dialog = QtDialog.NONE
                            onPickApp(true)
                        },
                    )
                    BasicComponent(
                        title = stringResource(R.string.quicktools_type_url),
                        onClick = { dialog = QtDialog.URL },
                    )
                }
            }

            AppDialog(
                show = dialog == QtDialog.BUILTIN,
                title = stringResource(R.string.quicktools_type_builtin),
                onDismissRequest = { dialog = QtDialog.NONE },
            ) {
                Column {
                    for (action in QT_BUILTINS) {
                        BasicComponent(
                            title = stringResource(qtBuiltinLabelRes(action)),
                            startAction = { QtBuiltinChip(action) },
                            onClick = {
                                dialog = QtDialog.NONE
                                applySlot(QtSlot.builtin(action))
                            },
                        )
                    }
                }
            }

            AppDialog(
                show = dialog == QtDialog.URL,
                title = stringResource(R.string.quicktools_url_title),
                onDismissRequest = { dialog = QtDialog.NONE },
            ) {
                Column {
                    TextField(
                        state = urlState,
                        label = stringResource(R.string.quicktools_url_hint),
                        useLabelAsPlaceholder = true,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    TextField(
                        state = labelState,
                        label = stringResource(R.string.quicktools_url_label),
                        useLabelAsPlaceholder = true,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                    Row(horizontalArrangement = Arrangement.SpaceBetween) {
                        val dismissUrl = LocalDismissState.current
                        AppDialogButton(
                            modifier = Modifier.weight(1f),
                            text = stringResource(R.string.update_cancel),
                            onClick = { dismissUrl?.invoke() ?: run { dialog = QtDialog.NONE } },
                        )
                        Spacer(Modifier.width(20.dp))
                        val urlText = urlState.text.toString().trim()
                        AppDialogButton(
                            modifier = Modifier.weight(1f),
                            text = stringResource(R.string.quicktools_url_add),
                            enabled = urlText.isNotEmpty(),
                            role = AppDialogButtonRole.Primary,
                            onClick = {
                                val labelText = labelState.text.toString().trim()
                                urlState.edit { replace(0, length, "") }
                                labelState.edit { replace(0, length, "") }
                                dialog = QtDialog.NONE
                                applySlot(QtSlot("url", url = urlText, label = labelText))
                            },
                        )
                    }
                }
            }

            val editIdx = targetIndex
            val editSlot = editIdx?.let { config.slots.getOrNull(it) }
            AppDialog(
                show = dialog == QtDialog.SLOT && editSlot != null,
                title = editSlot?.let { qtSlotTitle(it) }.orEmpty(),
                onDismissRequest = { dialog = QtDialog.NONE },
            ) {
                Column {
                    BasicComponent(
                        title = stringResource(R.string.quicktools_slot_replace),
                        onClick = { dialog = QtDialog.TYPE },
                    )
                    if (editIdx != null && editIdx > 0) {
                        BasicComponent(
                            title = stringResource(R.string.quicktools_slot_move_up),
                            onClick = {
                                val list = config.slots.toMutableList()
                                val item = list.removeAt(editIdx)
                                list.add(editIdx - 1, item)
                                targetIndex = null
                                dialog = QtDialog.NONE
                                save(config.copy(slots = list))
                            },
                        )
                    }
                    if (editIdx != null && editIdx < config.slots.lastIndex) {
                        BasicComponent(
                            title = stringResource(R.string.quicktools_slot_move_down),
                            onClick = {
                                val list = config.slots.toMutableList()
                                val item = list.removeAt(editIdx)
                                list.add(editIdx + 1, item)
                                targetIndex = null
                                dialog = QtDialog.NONE
                                save(config.copy(slots = list))
                            },
                        )
                    }
                    val canRemove = config.slots.size > QT_MIN_SLOTS
                    BasicComponent(
                        title = stringResource(R.string.quicktools_slot_remove),
                        summary = if (!canRemove) stringResource(R.string.quicktools_slot_min_hint) else null,
                        enabled = canRemove,
                        onClick = {
                            if (editIdx != null && canRemove) {
                                val list = config.slots.toMutableList()
                                list.removeAt(editIdx)
                                targetIndex = null
                                dialog = QtDialog.NONE
                                save(config.copy(slots = list))
                            }
                        },
                    )
                }
            }
        },
    ) {
        item(key = "demo") {
            AppCard(Modifier.firstCard()) {
                QuickToolsDemo(Modifier.padding(top = 16.dp))
            }
        }
        item(key = "master") {
            AppCard(Modifier.nextCard()) {
                SwitchPreference(
                    title = stringResource(R.string.quicktools_enabled),
                    summary = when {
                        asked && !alive -> stringResource(R.string.home_status_inactive_hint)
                        alive && !ready -> stringResource(R.string.mini_enabled_update_required)
                        else -> null
                    },
                    checked = config.enabled,
                    enabled = ready,
                    onCheckedChange = { save(config.copy(enabled = it)) },
                )
            }
        }
        item(key = "settings") {
            FoldUnder(config.enabled, settled = ready) {
                Column {
                    SmallTitle(text = stringResource(R.string.quicktools_section_slots))
                    AppCard(Modifier.nextCard()) {
                        config.slots.forEachIndexed { index, slot ->
                            val angle = qtSlotAngleDeg(index, config.slots.size).roundToInt()
                            BasicComponent(
                                title = qtSlotTitle(slot),
                                summary = stringResource(R.string.quicktools_slot_angle, angle),
                                startAction = { QtSlotIcon(slot) },
                                onClick = {
                                    targetIndex = index
                                    dialog = QtDialog.SLOT
                                },
                            )
                        }
                    }
                }
            }
        }
        item(key = "fab") { Spacer(Modifier.height(88.dp)) }
    }
}

@Composable
private fun qtSlotTitle(slot: QtSlot): String = when (slot.type) {
    "builtin" -> stringResource(qtBuiltinLabelRes(slot.action))
    "app" -> slot.label.ifEmpty { slot.pkg }
    "shortcut" -> slot.label.ifEmpty { slot.id }
    "url" -> slot.label.ifEmpty { slot.url }
    else -> slot.type
}

@Composable
private fun QtSlotIcon(slot: QtSlot) {
    val context = LocalContext.current
    val key = slot.key()
    when (slot.type) {
        "builtin" -> QtBuiltinChip(slot.action)
        "app", "shortcut" -> {
            val bmp: Bitmap? = remember(key) { appIcon(context, slot.pkg) }
            if (bmp != null) {
                Image(
                    bmp.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.padding(end = 12.dp).size(36.dp).clip(CircleShape),
                )
            } else {
                QtGlyphChip(slot.pkg.take(1).uppercase())
            }
        }
        else -> {
            val linkVec = remember { MiuixIcons.Symbol.Link.toImageVector() }
            Box(
                Modifier.padding(end = 12.dp).size(36.dp).clip(CircleShape).background(Color(0xFF48484A)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(linkVec, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun QtBuiltinChip(action: String) {
    val context = LocalContext.current
    val loaded by produceState<Pair<ImageBitmap, Float>?>(initialValue = null, action) {
        value = withContext(Dispatchers.IO) {
            qtLoadSystemBuiltinIcon(context, action)?.let { it.bitmap.asImageBitmap() to it.sizeFraction }
        }
    }
    Box(
        Modifier.padding(end = 12.dp).size(36.dp).clip(CircleShape).background(Color(0xFF3A3A3C)),
        contentAlignment = Alignment.Center,
    ) {
        val entry = loaded
        if (entry != null) {
            Image(
                bitmap = entry.first,
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color(0xCCFFFFFF)),
                modifier = Modifier.size((36f * entry.second).dp),
            )
        } else {
            Canvas(Modifier.size(20.dp)) {
                drawCircle(
                    color = Color(0xCCFFFFFF),
                    radius = size.minDimension * 0.36f,
                    style = Stroke(width = 1.8.dp.toPx()),
                )
            }
        }
    }
}

@Composable
private fun QtGlyphChip(letter: String) {
    Box(
        Modifier.padding(end = 12.dp).size(36.dp).clip(CircleShape).background(Color(0xFF48484A)),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

private const val QT_ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val QT_SYSUI_PKG = "com.android.systemui"

private data class QtLoadedIcon(val bitmap: Bitmap, val sizeFraction: Float)

private fun qtLoadSystemBuiltinIcon(context: Context, action: String): QtLoadedIcon? {
    val spec = when (action) {
        "flash" -> QtIconSpec(
            shortcutPkg = "miui.systemui.plugin",
            shortcutTag = "FLASHLIGHT_SET",
            sysuiNames = listOf("miui_keyguard_left_view_torchlight", "vd_flashlight", "ic_qs_flashlight_disabled"),
            extra = listOf("miui.systemui.plugin" to "mi_keyguard_flashlight_icon"),
        )
        "timer" -> QtIconSpec(
            shortcutPkg = "com.android.deskclock",
            shortcutTag = "TIMER_3",
            sysuiNames = listOf("ic_alarm", "ic_clock_black_24dp"),
            extra = emptyList(),
        )
        "calculator" -> QtIconSpec(
            shortcutPkg = "com.miui.calculator",
            shortcutTag = "CALCULATOR_TITLE",
            sysuiNames = emptyList(),
            extra = emptyList(),
        )
        "scanner" -> QtIconSpec(
            preferred = listOf("com.xiaomi.scanner" to "code_scan"),
            shortcutPkg = "com.xiaomi.scanner",
            shortcutTag = null,
            sysuiNames = listOf("miuix_action_icon_scan_dark", "ic_qr_code_scanner", "gxzw_quick_open_qr_code"),
            extra = listOf("com.xiaomi.scanner" to "ic_scancode"),
        )
        "camera" -> QtIconSpec(
            shortcutPkg = "com.android.camera",
            shortcutTag = "CAMERA_CAPTURE",
            sysuiNames = listOf("ic_camera", "vd_camera", "camera_icon"),
            extra = emptyList(),
        )
        "recorder" -> QtIconSpec(
            shortcutPkg = "com.android.soundrecorder",
            shortcutTag = "SOUNDRECORDER_CREATE",
            sysuiNames = listOf("ic_screenrecord", "qs_record_issue_icon_off"),
            extra = emptyList(),
        )
        "screenshot" -> QtIconSpec(
            shortcutPkg = null,
            shortcutTag = null,
            sysuiNames = listOf("ic_qs_screenshot"),
            extra = emptyList(),
        )
        else -> QtIconSpec(
            shortcutPkg = "com.miui.notes",
            shortcutTag = "NOTES_CREATE_NOTE",
            sysuiNames = listOf("ic_note_task_shortcut_keyguard", "ic_qs_notes"),
            extra = emptyList(),
        )
    }

    var resolved: Pair<Drawable, Float>? = null
    for ((pkg, name) in spec.preferred) {
        val d = qtLoadDrawableByName(context, pkg, name)
        if (d != null) {
            resolved = d to (if (name == "code_scan") 0.72f else 0.62f)
            break
        }
    }
    if (resolved == null && spec.shortcutPkg != null) {
        qtLoadFromShortcutXml(context, spec.shortcutPkg, spec.shortcutTag)?.let {
            resolved = it to 0.84f
        }
    }
    if (resolved == null) {
        for ((pkg, name) in spec.extra) {
            val d = qtLoadDrawableByName(context, pkg, name)
            if (d != null) {
                val frac = when (name) {
                    "mi_keyguard_flashlight_icon" -> 0.84f
                    "code_scan" -> 0.72f
                    else -> 0.62f
                }
                resolved = d to frac
                break
            }
        }
    }
    if (resolved == null) {
        for (name in spec.sysuiNames) {
            val d = qtLoadDrawableByName(context, QT_SYSUI_PKG, name)
            if (d != null) {
                resolved = d to 0.62f
                break
            }
        }
    }
    val (drawable, frac) = resolved ?: return null
    val bmp = runCatching { drawable.toBitmap(96, 96) }.getOrNull() ?: return null
    return QtLoadedIcon(bmp, frac)
}

private data class QtIconSpec(
    val preferred: List<Pair<String, String>> = emptyList(),
    val shortcutPkg: String?,
    val shortcutTag: String?,
    val sysuiNames: List<String>,
    val extra: List<Pair<String, String>>,
)

private fun qtLoadFromShortcutXml(context: Context, pkg: String, targetTag: String?): Drawable? = runCatching {
    val pm = context.packageManager
    val info = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
    val xmlId = info.metaData?.getInt("miui_keyguard_shortcuts", 0) ?: 0
    if (xmlId == 0) return@runCatching null
    val res = pm.getResourcesForApplication(info)
    val parser = res.getXml(xmlId)
    var fallbackRef: String? = null
    var matchedRef: String? = null
    try {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "intent") {
                val tag = parser.getAttributeValue(QT_ANDROID_NS, "tag")
                val iconRef = parser.getAttributeValue(QT_ANDROID_NS, "icon")
                if (!iconRef.isNullOrEmpty()) {
                    if (fallbackRef == null) fallbackRef = iconRef
                    if (targetTag != null && tag == targetTag) {
                        matchedRef = iconRef
                        break
                    }
                }
            }
            event = parser.next()
        }
    } finally {
        parser.close()
    }
    val chosen = matchedRef ?: fallbackRef ?: return@runCatching null
    qtResolveIconRef(res, pkg, chosen)
}.getOrNull()

private fun qtResolveIconRef(res: Resources, pkg: String, ref: String): Drawable? {
    val clean = ref.trim()
    val id = when {
        clean.startsWith("@") -> {
            val body = clean.substring(1)
            body.toIntOrNull() ?: run {
                val slash = body.indexOf('/')
                if (slash > 0) res.getIdentifier(body.substring(slash + 1), body.substring(0, slash), pkg)
                else res.getIdentifier(body, "drawable", pkg)
            }
        }
        else -> clean.toIntOrNull() ?: res.getIdentifier(clean, "drawable", pkg)
    }
    if (id == 0) return null
    return runCatching { res.getDrawable(id, null) }.getOrNull()
}

private fun qtLoadDrawableByName(context: Context, pkg: String, name: String): Drawable? = runCatching {
    val res = context.packageManager.getResourcesForApplication(pkg)
    val id = res.getIdentifier(name, "drawable", pkg)
    if (id == 0) null else res.getDrawable(id, null)
}.getOrNull()
