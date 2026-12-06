package com.os4.musiccover.ui.screen.features

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.os4.musiccover.R
import com.os4.musiccover.app.ModuleBridge
import com.os4.musiccover.app.SettingsStore
import com.os4.musiccover.lyrics.HdrDisplay
import com.os4.musiccover.lyrics.LyricAppearance
import com.os4.musiccover.ui.component.SettingsNotices
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.LocalOs4Ui
import top.yukonga.miuix.kmp.glass.GlassIconButton
import com.os4.musiccover.ui.util.AppCard
import com.os4.musiccover.ui.util.FoldUnder
import com.os4.musiccover.ui.util.firstCard
import com.os4.musiccover.ui.util.nextCard
import kotlin.math.roundToInt
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.ColorPicker
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import com.os4.musiccover.ui.util.AppTabRow
import top.yukonga.miuix.kmp.preference.SwitchPreference
import com.os4.musiccover.ui.util.AppDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.os4.musiccover.ui.util.AppDialog
import com.os4.musiccover.ui.util.AppDialogButton
import com.os4.musiccover.ui.util.AppDialogButtonRole

/**
 * 歌词外观: how the lock screen's lyrics look (PR #103).
 *
 * Two cards (user, 2026-10-23). The first holds what applies to every line - alignment, the
 * translation and romanisation under it, the HDR highlight. The second is the words themselves,
 * with a switch between the lead, the translation and the backing vocal over one set of rows -
 * weight, size, colour, opacity - so each voice's settings sit together and the three read as the
 * same thing three times. (The translation's size and appearance became settings on 2026-11-15,
 * user: "我实际是要调翻译的字号".)
 *
 * No preview: every change goes to the lock screen as it is made, except the sizes, which are
 * sent when the finger lifts - a size lays every line out again, and doing that per frame of a
 * drag makes the lock screen jump. Restoring the defaults is in the top bar, as the home page's
 * restart is, behind a confirmation.
 */
@Composable
internal fun LyricStylePageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    extraBottomPadding: Dp = 0.dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    // The app's copy first once it is the source (stage 5.3); see FeaturesPage.
    var module by remember { mutableStateOf(ModuleBridge.initialState()) }
    val migrated by SettingsStore.migratedState.collectAsState()
    // Asked and re-asked as the other module pages are: see ShadePageView.
    var asked by remember { mutableStateOf(false) }
    val lost by ModuleBridge.lost.collectAsState()
    LaunchedEffect(lost) {
        if (lost > 0) {
            module = module.copy(alive = false)
            asked = false
        }
    }
    LaunchedEffect(refreshKey, lost) {
        module = ModuleBridge.queryAlive(context)
        asked = true
    }
    // Editable on the app's copy alone once it is the source; see FeaturesPage.
    val enabled = module.alive || migrated
    val appearance = remember(module.lyricAppearance) { LyricAppearance.parse(module.lyricAppearance) }

    // One field or several of the appearance, written through LyricAppearance so what is shown
    // is what the module will hold.
    fun setAppearance(vararg values: Pair<String, Any>) {
        val json = JSONObject(LyricAppearance.parse(module.lyricAppearance).toJson())
        for ((k, v) in values) json.put(k, v)
        val next = LyricAppearance.parse(json.toString()).toJson()
        module = module.copy(lyricAppearance = next)
        ModuleBridge.setLyricAppearance(context, next)
    }

    // Everything on this page back to what the module ships with.
    fun reset() {
        val json = LyricAppearance.DEFAULT.toJson()
        module = module.copy(
            lyricsAlign = 0,
            padLandscape = false,
            padLyricSide = 0,
            padLyricExpand = false,
            lyricSizeSp = DEFAULT_SIZE,
            lyricBgSizeSp = DEFAULT_BG_SIZE,
            lyricTransSizeSp = DEFAULT_TRANS_SIZE,
            lyricWeight = DEFAULT_WEIGHT,
            lyricBgWeight = DEFAULT_WEIGHT,
            lyricTransWeight = DEFAULT_WEIGHT,
            lyricsTrans = true,
            lyricsRoma = false,
            lyricsHdr = false,
            lyricAppearance = json,
        )
        ModuleBridge.setLyricsAlign(context, 0)
        ModuleBridge.setPadLandscape(context, false)
        ModuleBridge.setPadLyricSide(context, 0)
        ModuleBridge.setPadLyricExpand(context, false)
        ModuleBridge.setLyricStyle(context, "size", DEFAULT_SIZE)
        ModuleBridge.setLyricStyle(context, "bgsize", DEFAULT_BG_SIZE)
        ModuleBridge.setLyricStyle(context, "transsize", DEFAULT_TRANS_SIZE)
        ModuleBridge.setLyricWeight(context, "weight", DEFAULT_WEIGHT)
        ModuleBridge.setLyricWeight(context, "bgweight", DEFAULT_WEIGHT)
        ModuleBridge.setLyricWeight(context, "transweight", DEFAULT_WEIGHT)
        ModuleBridge.setLyricsTrans(context, true)
        ModuleBridge.setLyricsRoma(context, false)
        ModuleBridge.setLyricsHdr(context, false)
        ModuleBridge.setLyricAppearance(context, json)
    }
    var confirmReset by remember { mutableStateOf(false) }

    // 0 the lead, 1 the translation, 2 the backing vocal: which voice the second card's rows are for.
    var voice by remember { mutableIntStateOf(0) }
    // Which voice the colour picker is open for - "main", "bg" - or null when it is shut. The
    // mode only becomes CUSTOM when a colour is chosen, so cancelling leaves it as it was.
    var picking by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf(Color.White) }

    PageScaffold(
        title = stringResource(R.string.lyrics_style_title),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        onBack = onBack,
        actions = {
            if (LocalOs4Ui.current) {
                // The glass bar's own button; a disabled state is the dimmed icon and a tap
                // that goes nowhere, since the glass button has no enabled slot.
                GlassIconButton(onClick = { if (enabled) confirmReset = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.lyrics_style_reset),
                        modifier = Modifier.size(24.dp),
                        tint = if (enabled) MiuixTheme.colorScheme.onSurface
                        else MiuixTheme.colorScheme.disabledOnSecondaryVariant,
                    )
                }
            } else {
                IconButton(onClick = { if (enabled) confirmReset = true }, holdDownState = confirmReset) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.lyrics_style_reset),
                        tint = MiuixTheme.colorScheme.onBackground,
                    )
                }
            }
        },
        // Inside the page's backdrop scope, outside the recorded body: the glass samples this
        // page instead of the theme's flat surface fallback.
        dialogs = {
            // Asked first: one tap in the corner would otherwise undo every choice on the page.
            AppDialog(
                show = confirmReset,
                title = stringResource(R.string.lyrics_style_reset),
                summary = stringResource(R.string.lyrics_style_reset_summary),
                onDismissRequest = { confirmReset = false },
            ) {
                Row {
                    AppDialogButton(
                        modifier = Modifier.weight(1f),
                        text = stringResource(R.string.rules_cancel),
                        onClick = { confirmReset = false },
                    )
                    Spacer(Modifier.width(12.dp))
                    AppDialogButton(
                        modifier = Modifier.weight(1f),
                        text = stringResource(R.string.lyrics_style_reset),
                        role = AppDialogButtonRole.Primary,
                        onClick = {
                            reset()
                            confirmReset = false
                        },
                    )
                }
            }

            AppDialog(
                show = picking != null,
                title = stringResource(R.string.lyrics_color_custom),
                onDismissRequest = { picking = null },
            ) {
                Column {
                    // miuix's picker always has an alpha bar; it is the same value as the opacity
                    // row, opened at it and written back to it.
                    ColorPicker(color = draft, onColorChanged = { draft = it })
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        AppDialogButton(
                            modifier = Modifier.weight(1f),
                            text = stringResource(R.string.rules_cancel),
                            onClick = { picking = null },
                        )
                        Spacer(Modifier.width(12.dp))
                        AppDialogButton(
                            modifier = Modifier.weight(1f),
                            text = stringResource(R.string.lyrics_style_done),
                            role = AppDialogButtonRole.Primary,
                            onClick = {
                                picking?.let {
                                    setAppearance(
                                        "${it}Mode" to LyricAppearance.CUSTOM,
                                        "${it}Color" to draft.copy(alpha = 1f).toArgb(),
                                        "${it}Opacity" to (draft.alpha * 100f).roundToInt() / 100.0,
                                    )
                                }
                                picking = null
                            },
                        )
                    }
                }
            }
        },
    ) {
        item(key = "general") {
            Column {
                // The module not answering is said once, above everything it greys out - unless
                // the app's copy is the source, when the page is not grey and only waits.
                if (asked && !module.alive && !migrated) {
                    AppCard(modifier = Modifier.firstCard()) {
                        BasicComponent(title = stringResource(R.string.home_status_inactive_hint))
                    }
                }
                SettingsNotices(alive = module.alive)
                SmallTitle(text = stringResource(R.string.lyrics_style_general))
                AppCard(modifier = Modifier.nextCard()) {
                    val alignModes = listOf(
                        stringResource(R.string.lyrics_align_left),
                        stringResource(R.string.lyrics_align_center),
                        stringResource(R.string.lyrics_align_right),
                    )
                    AppDropdownPreference(
                        title = stringResource(R.string.lyrics_align),
                        items = alignModes,
                        selectedIndex = module.lyricsAlign.coerceIn(0, alignModes.lastIndex),
                        enabled = enabled,
                        onSelectedIndexChange = {
                            module = module.copy(lyricsAlign = it)
                            ModuleBridge.setLyricsAlign(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.lyrics_pad_landscape),
                        summary = stringResource(R.string.lyrics_pad_landscape_summary),
                        checked = module.padLandscape,
                        enabled = enabled,
                        onCheckedChange = {
                            module = module.copy(padLandscape = it)
                            ModuleBridge.setPadLandscape(context, it)
                        },
                    )
                    FoldUnder(module.padLandscape, settled = enabled) {
                        Column {
                            AppDropdownPreference(
                                title = stringResource(R.string.lyrics_pad_side),
                                items = listOf(
                                    stringResource(R.string.lyrics_pad_side_left),
                                    stringResource(R.string.lyrics_pad_side_right),
                                ),
                                selectedIndex = module.padLyricSide.coerceIn(0, 1),
                                enabled = enabled,
                                onSelectedIndexChange = {
                                    module = module.copy(padLyricSide = it)
                                    ModuleBridge.setPadLyricSide(context, it)
                                },
                            )
                            SwitchPreference(
                                title = stringResource(R.string.lyrics_pad_expand),
                                summary = stringResource(R.string.lyrics_pad_expand_summary),
                                checked = module.padLyricExpand,
                                enabled = enabled,
                                onCheckedChange = {
                                    module = module.copy(padLyricExpand = it)
                                    ModuleBridge.setPadLyricExpand(context, it)
                                },
                            )
                        }
                    }
                    SwitchPreference(
                        title = stringResource(R.string.lyrics_trans),
                        checked = module.lyricsTrans,
                        enabled = enabled,
                        onCheckedChange = {
                            module = module.copy(lyricsTrans = it)
                            ModuleBridge.setLyricsTrans(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.lyrics_roma),
                        checked = module.lyricsRoma,
                        enabled = enabled,
                        onCheckedChange = {
                            module = module.copy(lyricsRoma = it)
                            ModuleBridge.setLyricsRoma(context, it)
                        },
                    )
                    // A screen with no HDR headroom gets nothing from the highlight and would still
                    // pay for its window; SystemUI ignores the switch there, and it is shown off here.
                    val hdrScreen = remember { HdrDisplay.supported(context) }
                    SwitchPreference(
                        title = stringResource(R.string.lyrics_hdr),
                        // No summary on a screen that can use it: the window it costs was measured
                        // and paid for (see LyricWindow). The one without headroom still says why.
                        summary = if (hdrScreen) null else stringResource(R.string.lyrics_hdr_unsupported),
                        checked = module.lyricsHdr && hdrScreen,
                        enabled = enabled && hdrScreen,
                        onCheckedChange = {
                            module = module.copy(lyricsHdr = it)
                            ModuleBridge.setLyricsHdr(context, it)
                        },
                    )
                }
            }
        }
        item(key = "voices") {
            val translating = voice == 1
            val backing = voice == 2
            val role = when {
                backing -> "bg"
                translating -> "trans"
                else -> "main"
            }
            val mode = when {
                backing -> appearance.bgMode
                translating -> appearance.transMode
                else -> appearance.mainMode
            }
            val rgb = when {
                backing -> appearance.bgColor
                translating -> appearance.transColor
                else -> appearance.mainColor
            }
            val opacity = when {
                backing -> appearance.bgOpacity
                translating -> appearance.transOpacity
                else -> appearance.mainOpacity
            }
            Column {
                SmallTitle(text = stringResource(R.string.lyrics_style_text))
                AppCard(modifier = Modifier.nextCard()) {
                    AppTabRow(
                        contour = true,
                        tabs = listOf(
                            stringResource(R.string.lyrics_style_main),
                            stringResource(R.string.lyrics_style_trans),
                            stringResource(R.string.lyrics_style_backing),
                        ),
                        selectedTabIndex = voice,
                        onTabSelected = { voice = it },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                    when (voice) {
                        1 -> ValueSlider(
                            title = stringResource(R.string.lyrics_size),
                            value = module.lyricTransSizeSp,
                            valueRange = 10f..30f,
                            enabled = enabled,
                            detent = DEFAULT_TRANS_SIZE,
                            label = { "${it.roundToInt()} sp" },
                            onValueChange = { module = module.copy(lyricTransSizeSp = it.roundToInt().toFloat()) },
                            onValueChangeFinished = {
                                ModuleBridge.setLyricStyle(context, "transsize", module.lyricTransSizeSp)
                            },
                        )
                        2 -> ValueSlider(
                            title = stringResource(R.string.lyrics_size),
                            value = module.lyricBgSizeSp,
                            valueRange = 10f..30f,
                            enabled = enabled,
                            detent = DEFAULT_BG_SIZE,
                            label = { "${it.roundToInt()} sp" },
                            onValueChange = { module = module.copy(lyricBgSizeSp = it.roundToInt().toFloat()) },
                            onValueChangeFinished = {
                                ModuleBridge.setLyricStyle(context, "bgsize", module.lyricBgSizeSp)
                            },
                        )
                        else -> ValueSlider(
                            title = stringResource(R.string.lyrics_size),
                            value = module.lyricSizeSp,
                            valueRange = 18f..36f,
                            enabled = enabled,
                            detent = DEFAULT_SIZE,
                            label = { "${it.roundToInt()} sp" },
                            onValueChange = { module = module.copy(lyricSizeSp = it.roundToInt().toFloat()) },
                            onValueChangeFinished = {
                                ModuleBridge.setLyricStyle(context, "size", module.lyricSizeSp)
                            },
                        )
                    }
                    // The same voice's weight, on the font's own steps. A weight moves every
                    // glyph's width, so it lays the lines out again as a size does - sent on
                    // release for the same reason.
                    val weight = when (voice) {
                        1 -> module.lyricTransWeight
                        2 -> module.lyricBgWeight
                        else -> module.lyricWeight
                    }
                    ValueSlider(
                        title = stringResource(R.string.lyrics_weight),
                        value = weight.toFloat(),
                        valueRange = 300f..700f,
                        enabled = enabled,
                        keyPoints = WEIGHT_STEPS,
                        label = { "${roundWeight(it)}" },
                        onValueChange = {
                            val w = roundWeight(it)
                            module = when (voice) {
                                1 -> module.copy(lyricTransWeight = w)
                                2 -> module.copy(lyricBgWeight = w)
                                else -> module.copy(lyricWeight = w)
                            }
                        },
                        onValueChangeFinished = {
                            val key = when (voice) {
                                1 -> "transweight"
                                2 -> "bgweight"
                                else -> "weight"
                            }
                            ModuleBridge.setLyricWeight(context, key, weight)
                        },
                    )
                    // The dropdown, and beside it the custom colour as a swatch that reopens the
                    // picker. miuix's dropdown row takes nothing at its end, so the swatch is its
                    // neighbour rather than part of it.
                    val custom = mode == LyricAppearance.CUSTOM
                    val openPicker = {
                        draft = Color(rgb).copy(alpha = opacity)
                        picking = role
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppDropdownPreference(
                            modifier = Modifier.weight(1f),
                            title = stringResource(R.string.lyrics_color),
                            summary = if (mode == LyricAppearance.COVER) {
                                stringResource(R.string.lyrics_color_cover_summary)
                            } else {
                                null
                            },
                            items = listOf(
                                stringResource(R.string.lyrics_color_official),
                                stringResource(R.string.lyrics_color_cover),
                                stringResource(R.string.lyrics_color_custom),
                            ),
                            selectedIndex = mode,
                            enabled = enabled,
                            insideMargin = if (custom) PaddingValues(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 8.dp)
                                           else PaddingValues(16.dp),
                            onSelectedIndexChange = {
                                if (it == LyricAppearance.CUSTOM) openPicker()
                                else setAppearance("${role}Mode" to it)
                            },
                        )
                        if (custom) {
                            Box(
                                Modifier
                                    .padding(end = 16.dp)
                                    .size(24.dp)
                                    .background(Color(rgb), CircleShape)
                                    .clickable(enabled = enabled) { openPicker() },
                            )
                        }
                    }
                    ValueSlider(
                        title = stringResource(R.string.lyrics_opacity),
                        value = opacity * 100f,
                        valueRange = 0f..100f,
                        enabled = enabled,
                        detent = (when {
                            backing -> DEFAULT_BG_OPACITY
                            translating -> LyricAppearance.DEFAULT_TRANS_OPACITY
                            else -> 1f
                        }) * 100f,
                        label = { "${it.roundToInt()}%" },
                        onValueChange = { setAppearance("${role}Opacity" to it.roundToInt() / 100.0) },
                    )
                }
            }
        }
    }

}

/** The sizes the module ships with: LyricStyle.DEFAULT. */
private const val DEFAULT_SIZE = 25f
private const val DEFAULT_BG_SIZE = 17f
private const val DEFAULT_TRANS_SIZE = 15f
/** The weights, on the lock screen font's own axis: 300 thin .. 700 bold. */
private const val DEFAULT_WEIGHT = 500
private val WEIGHT_STEPS = listOf(300f, 400f, 500f, 600f, 700f)

/** The slider's position as the nearest hundred, which is the only value the font has. */
private fun roundWeight(value: Float): Int = (value / 100f).roundToInt() * 100
/** LyricAppearance.DEFAULT's backing vocal; the lead's is 1. */
private const val DEFAULT_BG_OPACITY = 0.72f
