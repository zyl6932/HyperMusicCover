package com.os4.musiccover.app
import com.os4.musiccover.R
import com.os4.musiccover.ui.util.nextCard
import com.os4.musiccover.ui.util.AppCard
import com.os4.musiccover.ui.util.firstCard
import com.os4.musiccover.ui.util.FoldUnder
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.os4.musiccover.ui.component.SettingsNotices
import com.os4.musiccover.ui.screen.features.TransitDemo
import com.os4.musiccover.ui.theme.AppTheme
import com.os4.musiccover.ui.util.PageScaffold
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.os4.musiccover.ui.util.AppDialog
import com.os4.musiccover.ui.util.AppDialogButton
import com.os4.musiccover.ui.util.AppDialogButtonRole

/**
 * 高德's bus and subway trip - its island (AmapTransitIsland) and its lock screen page
 * (AmapTransitScene) - as a screen of its own, with the one switch for both.
 *
 * See [CoverActivity] for why this is an Activity rather than a page inside the features tab.
 */
class TransitActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, LocaleHelper.getSavedLanguage(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = AppSettings.load(this)
        val theme = runCatching { ColorSchemeMode.valueOf(settings.themeMode) }
            .getOrDefault(ColorSchemeMode.System)
        setContent {
            AppTheme(themeMode = theme, useOs4Ui = settings.useOs4Ui, cardGlass = settings.cardGlass) { TransitPage(settings.isBlurEnabled, resumes, ::finish) }
        }
    }

    // See CoverActivity: asked again each time the screen comes back to the front.
    private var resumes by mutableIntStateOf(0)
    private var resumedOnce = false

    override fun onResume() {
        super.onResume()
        if (resumedOnce) resumes++ else resumedOnce = true
    }
}

@Composable
private fun TransitPage(blur: Boolean, refreshKey: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    // The app's copy first once it is the source (stage 5.3); see FeaturesPage.
    var module by remember { mutableStateOf(ModuleBridge.initialState()) }
    val migrated by SettingsStore.migratedState.collectAsState()
    var asked by remember { mutableStateOf(false) }
    // 取餐码云端名单那一行：正在同步，和上一次失败的原因（成功了就清掉，日期自己会变）。
    var syncing by remember { mutableStateOf(false) }
    var cloudSaid by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    // See ShadePageView: a setting the module did not take greys the page until it answers again.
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

    PageScaffold(title = stringResource(R.string.features_transit_title), isBlurEnabled = blur,
        onBack = onBack) {
        item(key = "demo") {
            // What the trip's island does, played on a drawn phone, before the switch (as the
            // islands' own page has it).
            AppCard(Modifier.firstCard()) {
                TransitDemo(Modifier.padding(top = 16.dp))
            }
        }
        item(key = "transit") {
            // 通勤这一节的抬头，和这一节的第一张卡：「启用高德公交地铁」。这个开关管的是整节
            // （逐站岛和通勤学习都在它下面），所以它落在抬头之下、学习通勤路线之上。
            SmallTitle(text = stringResource(R.string.commute_title))
            AppCard(Modifier.nextCard()) {
                Column {
                    SettingsNotices(alive = module.alive)
                    // Only an answer can put this on (ShadePageView says why).
                    SwitchPreference(title = stringResource(R.string.transit_enabled),
                        summary = if (asked && !module.alive && !migrated) {
                            stringResource(R.string.home_status_inactive_hint)
                        } else {
                            null
                        },
                        checked = enabled && module.transit, enabled = enabled,
                        onCheckedChange = {
                            module = module.copy(transit = it)
                            ModuleBridge.setTransit(context, it)
                        })
                    FoldUnder(enabled && module.transit, settled = enabled) {
                        Column {
                            SwitchPreference(
                                title = stringResource(R.string.transit_wait_cd_title),
                                summary = stringResource(R.string.transit_wait_cd_summary),
                                checked = module.transitWaitCd,
                                enabled = enabled,
                                onCheckedChange = {
                                    module = module.copy(transitWaitCd = it)
                                    ModuleBridge.setTransitWaitCd(context, it)
                                },
                            )
                            ShowcaseRow()
                        }
                    }
                }
            }
        }
        item(key = "commute") {
            // The commute is the trip island's: it folds away under that switch (FoldUnder).
            FoldUnder(enabled && module.transit, settled = enabled) {
                CommuteSection(refreshKey)
            }
        }
        item(key = "pickup") {
            SmallTitle(text = stringResource(R.string.pickup_title))
            AppCard(Modifier.nextCard()) {
                SwitchPreference(title = stringResource(R.string.pickup_enabled),
                    // The same hint as the switch above, for a phone that scrolled past it.
                    summary = if (asked && !module.alive && !migrated) {
                        stringResource(R.string.home_status_inactive_hint)
                    } else {
                        null
                    },
                    checked = enabled && module.pickup, enabled = enabled,
                    onCheckedChange = {
                        module = module.copy(pickup = it)
                        ModuleBridge.setPickup(context, it)
                    })
                // Under its switch in one card now, folding away with it (FoldUnder): the rules
                // are only read for the pickup island.
                // 云端那一份是 ColorOS 自己的微信小程序名单（93 条），比随包的规则 XML 新也比它全；
                // 拉一次要过网络，所以给一个手动按钮，副标题显示当前这份的更新日期。
                FoldUnder(enabled && module.pickup, settled = enabled) {
                    BasicComponent(
                        title = stringResource(R.string.pickup_cloud_refresh),
                        summary = when {
                            syncing -> stringResource(R.string.pickup_cloud_syncing)
                            cloudSaid.isNotEmpty() -> cloudSaid
                            module.rulesDate.isNotEmpty() -> stringResource(
                                R.string.pickup_cloud_date, module.rulesDate, module.rulesCount)
                            else -> stringResource(R.string.pickup_cloud_never)
                        },
                        // 整行不可点：刷新这件事只有右边那个按钮能做，免得误触（也免得看着像能点）。
                        endActions = {
                            IconButton(
                                enabled = module.alive && !syncing,
                                onClick = {
                                    syncing = true
                                    scope.launch {
                                        val result = ModuleBridge.refreshPickupRules(context)
                                        syncing = false
                                        // 成功时模块的日期已经变了，重新问一次就显示出来；失败才留在
                                        // 副标题上——悄悄失败比多一行字更糟。
                                        cloudSaid = if (result.ok) "" else result.said
                                        module = ModuleBridge.queryAlive(context)
                                    }
                                }) {
                                val refreshIcon = remember { MiuixIcons.Symbol.Refresh.toImageVector() }
                                Icon(
                                    imageVector = refreshIcon,
                                    contentDescription = stringResource(R.string.pickup_cloud_refresh),
                                    tint = if (module.alive && !syncing) {
                                        MiuixTheme.colorScheme.onBackground
                                    } else {
                                        MiuixTheme.colorScheme.disabledOnSecondaryVariant
                                    })
                            }
                        })
                }
            }
        }
    }
}

/**
 * The subway commutes the ride-code island learns (MetroCommute, in 小爱建议): whether it learns,
 * what it has learned, and forgetting it. Asked of 小爱建议 itself, which keeps them.
 */
@Composable
private fun CommuteSection(refreshKey: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(ModuleBridge.Commute()) }
    var asked by remember { mutableStateOf(false) }
    // The row is one tap from deleting everything learned, with nothing to undo it, so it asks
    // first. The page's own resume refresh (refreshKey) does not close this: a dialog answered
    // while the screen was away would be gone when it came back.
    var confirming by remember { mutableStateOf(false) }
    LaunchedEffect(refreshKey) {
        state = ModuleBridge.commute(context)
        asked = true
    }
    AppCard(Modifier.nextCard()) {
        SwitchPreference(title = stringResource(R.string.commute_learn),
            summary = if (asked && !state.reached) {
                stringResource(R.string.commute_unreached)
            } else {
                stringResource(R.string.commute_learn_summary)
            },
            checked = state.reached && state.learning, enabled = state.reached,
            onCheckedChange = { on ->
                state = state.copy(learning = on)
                scope.launch { state = ModuleBridge.commute(context, "learn", on) }
            })
        for (r in state.routes) {
            val via = r.changes.joinToString("、")
            BasicComponent(title = r.start + " → " + r.end,
                summary = if (via.isEmpty()) {
                    stringResource(R.string.commute_route_direct, r.trips)
                } else {
                    stringResource(R.string.commute_route_via, via, r.trips)
                })
        }
        if (state.reached && state.trips > 0) {
            BasicComponent(title = stringResource(R.string.commute_forget),
                summary = stringResource(R.string.commute_forget_summary, state.trips),
                onClick = { confirming = true })
        }
    }
    AppDialog(show = confirming,
        title = stringResource(R.string.commute_forget_confirm),
        summary = stringResource(R.string.commute_forget_confirm_summary, state.trips),
        onDismissRequest = { confirming = false }) {
        val dismiss = LocalDismissState.current
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            AppDialogButton(modifier = Modifier.weight(1f),
                text = stringResource(R.string.update_cancel),
                onClick = { dismiss?.invoke() })
            Spacer(Modifier.width(20.dp))
            AppDialogButton(modifier = Modifier.weight(1f),
                text = stringResource(R.string.commute_forget_do),
                onClick = {
                    confirming = false
                    scope.launch { state = ModuleBridge.commute(context, "forget") }
                },
                role = AppDialogButtonRole.Primary)
        }
    }
}

/**
 * Step-by-step Super Island preview inside「地铁通勤」: Start -> Next -> ... -> End,
 * driving [AmapTransitShowcase] inside 高德's process so all 16 card states can be inspected.
 */
@Composable
private fun ShowcaseRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stepIndex by remember { mutableIntStateOf(-1) }
    var totalSteps by remember { mutableIntStateOf(0) }
    var stepLabel by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorHint by remember { mutableStateOf("") }
    val unreached = stringResource(R.string.transit_showcase_unreached)

    BasicComponent(
        title = stringResource(R.string.transit_showcase_title),
        summary = when {
            errorHint.isNotEmpty() -> errorHint
            stepIndex >= 0 && totalSteps > 0 -> stringResource(
                R.string.transit_showcase_progress, stepIndex + 1, totalSteps, stepLabel)
            else -> stringResource(R.string.transit_showcase_summary)
        },
        endActions = {
            if (stepIndex < 0) {
                ShowcasePill(stringResource(R.string.transit_showcase_start), primary = true, enabled = !busy) {
                    busy = true
                    scope.launch {
                        val res = ModuleBridge.transitShowcase(context, 0)
                        busy = false
                        if (res.ok && res.total > 0) {
                            stepIndex = 0
                            totalSteps = res.total
                            stepLabel = res.label
                            errorHint = ""
                        } else {
                            errorHint = unreached
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (stepIndex + 1 < totalSteps) {
                        ShowcasePill(stringResource(R.string.transit_showcase_next), primary = true, enabled = !busy) {
                            val next = stepIndex + 1
                            busy = true
                            scope.launch {
                                val res = ModuleBridge.transitShowcase(context, next)
                                busy = false
                                if (res.ok) {
                                    stepIndex = next
                                    if (res.total > 0) totalSteps = res.total
                                    stepLabel = res.label
                                    errorHint = ""
                                } else {
                                    errorHint = unreached
                                }
                            }
                        }
                    }
                    ShowcasePill(stringResource(R.string.transit_showcase_stop), primary = false, enabled = !busy) {
                        busy = true
                        scope.launch {
                            ModuleBridge.transitShowcase(context, null)
                            busy = false
                            stepIndex = -1
                            stepLabel = ""
                            errorHint = ""
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun ShowcasePill(text: String, primary: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val bg = if (primary) MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
    else MiuixTheme.colorScheme.secondaryContainer
    val fg = if (primary) MiuixTheme.colorScheme.primary
    else MiuixTheme.colorScheme.onSecondaryContainer
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
