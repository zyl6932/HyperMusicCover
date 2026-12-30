package com.os4.musiccover.ui.nav

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.os4.musiccover.MainScreen
import com.os4.musiccover.app.AppPicker
import com.os4.musiccover.app.FpQuickPage
import com.os4.musiccover.app.MiniPlayerPage
import com.os4.musiccover.app.QuickToolsPage
import com.os4.musiccover.app.ShortcutPicker
import com.os4.musiccover.app.TransitPage
import com.os4.musiccover.ui.screen.about.AboutPageContent
import com.os4.musiccover.ui.screen.about.CreditsPageContent
import com.os4.musiccover.ui.screen.about.HelpPageContent
import com.os4.musiccover.ui.screen.about.LicensePageContent
import com.os4.musiccover.ui.screen.donate.DonatePageContent
import com.os4.musiccover.ui.screen.features.CoverPageView
import com.os4.musiccover.ui.screen.features.LyricStylePageView
import com.os4.musiccover.ui.screen.features.ShadePageView
import com.os4.musiccover.ui.screen.settings.ThemePageView
import org.json.JSONObject
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.navBackStackOf
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/**
 * The app's one window: the pager stays the root entry, and every sub-page is a route over it.
 *
 * This replaced the Activity-per-screen arrangement. The reason for that arrangement was the
 * platform transition and back handling; miuix's navigation host provides both here, and unlike
 * separate windows it can show the page underneath while a swipe is in flight - which is what
 * makes the horizontal swipe-back follow the finger instead of revealing a blank window.
 *
 * Swipe-back is on unconditionally (there is no setting for it), on every entry but the root.
 */
@Composable
internal fun AppNavHost(
    themeMode: ColorSchemeMode,
    cardGlass: Boolean,
    isFloatingNavbar: Boolean,
    isLiquidGlass: Boolean,
    isBlurEnabled: Boolean,
    useOs4Ui: Boolean,
    settingsEpoch: Int,
    onThemeModeChange: (ColorSchemeMode) -> Unit,
    onCardGlassChange: (Boolean) -> Unit,
    onFloatingNavbarChange: (Boolean) -> Unit,
    onLiquidGlassChange: (Boolean) -> Unit,
    onBlurEnabledChange: (Boolean) -> Unit,
    onUseOs4UiChange: (Boolean) -> Unit,
    onShowWelcome: () -> Unit,
) {
    val backStack = rememberSaveable(saver = NavStackSaver) { navBackStackOf(Route.Main) }

    fun push(route: Route) {
        // A second click before the transition starts would otherwise put the same key on the
        // stack twice, which NavDisplay rejects outright.
        if (backStack.lastOrNull() == route) return
        backStack.add(route)
    }

    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    fun popTo(route: Route) {
        while (backStack.size > 1 && backStack.lastOrNull() != route) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    // The pages that re-ask the module when they come back to the front used the Activity
    // onResume for that. There is no onResume per route now, so the host counts a pop back onto
    // a route - and only a pop: a push must not re-query the page being covered.
    val resumeCounts = remember { mutableStateMapOf<NavKey, Int>() }
    val lastSize = remember { intArrayOf(backStack.size) }
    LaunchedEffect(backStack.size) {
        if (backStack.size < lastSize[0]) {
            backStack.lastOrNull()?.let { resumeCounts[it] = (resumeCounts[it] ?: 0) + 1 }
        }
        lastSize[0] = backStack.size
    }

    fun resumeKey(route: Route): Int = resumeCounts[route] ?: 0

    // What the fingerprint / quick-tools pickers answered. Each route stack carries the choice
    // back to the page that opened it; the picker routes themselves are transient.
    var pickedEntry by remember { mutableStateOf<JSONObject?>(null) }
    var quickToolsPickedEntry by remember { mutableStateOf<JSONObject?>(null) }

    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val swipeDismiss = if (rtl) NavSwipeDirection.RightToLeft else NavSwipeDirection.LeftToRight

    NavDisplay(
        backStack = backStack,
        modifier = Modifier.fillMaxSize(),
        onBack = { pop() },
        transition = NavTransitions.MiuixDefault,
        effects = NavDisplayEffects(cornerClipRadius = rememberNavSystemCornerRadius()),
    ) {
        entry<Route.Main>(swipeDismiss = NavSwipeDirection.None) {
            MainScreen(
                themeMode = themeMode,
                isFloatingNavbar = isFloatingNavbar,
                isLiquidGlass = isLiquidGlass,
                isBlurEnabled = isBlurEnabled,
                // Returning from a sub-page used to be an Activity onResume, which is where the
                // home page re-asks the module. The Activity no longer resumes, so the stack's own
                // pop counter carries that half of the key.
                resumeKey = settingsEpoch + resumeKey(Route.Main),
                backEnabled = backStack.size == 1,
                onNavigate = { push(it) },
                onThemeModeChange = onThemeModeChange,
                onFloatingNavbarChange = onFloatingNavbarChange,
                onLiquidGlassChange = onLiquidGlassChange,
                onBlurEnabledChange = onBlurEnabledChange,
                onShowWelcome = onShowWelcome,
            )
        }

        entry<Route.About>(swipeDismiss = swipeDismiss) {
            AboutPageContent(
                onBack = { pop() },
                openLicensePage = { push(Route.License) },
                openCreditsPage = { push(Route.Credits) },
                isBlurEnabled = isBlurEnabled,
                isCurrent = { backStack.lastOrNull() == Route.About },
            )
        }

        entry<Route.Help>(swipeDismiss = swipeDismiss) {
            HelpPageContent(onBack = { pop() }, isBlurEnabled = isBlurEnabled)
        }

        entry<Route.License>(swipeDismiss = swipeDismiss) {
            LicensePageContent(onBack = { pop() }, isBlurEnabled = isBlurEnabled)
        }

        entry<Route.Credits>(swipeDismiss = swipeDismiss) {
            CreditsPageContent(onBack = { pop() }, isBlurEnabled = isBlurEnabled)
        }

        entry<Route.Donate>(swipeDismiss = swipeDismiss) {
            DonatePageContent(onBack = { pop() }, isBlurEnabled = isBlurEnabled)
        }

        entry<Route.Theme>(swipeDismiss = swipeDismiss) {
            ThemePageView(
                currentMode = themeMode,
                onModeChange = onThemeModeChange,
                useOs4Ui = useOs4Ui,
                os4Supported = isRuntimeShaderSupported(),
                onUseOs4UiChange = onUseOs4UiChange,
                cardGlass = cardGlass,
                onCardGlassChange = onCardGlassChange,
                isFloatingNavbar = isFloatingNavbar,
                onFloatingNavbarChange = onFloatingNavbarChange,
                isLiquidGlass = isLiquidGlass,
                onLiquidGlassChange = onLiquidGlassChange,
                isBlurEnabled = isBlurEnabled,
                onBlurEnabledChange = onBlurEnabledChange,
                onBack = { pop() },
            )
        }

        entry<Route.Cover>(swipeDismiss = swipeDismiss) {
            CoverPageView(
                isBlurEnabled = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.Cover),
                onBack = { pop() },
                onOpenLyricStyle = { push(Route.LyricStyle) },
            )
        }

        entry<Route.LyricStyle>(swipeDismiss = swipeDismiss) {
            LyricStylePageView(
                isBlurEnabled = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.LyricStyle),
                onBack = { pop() },
            )
        }

        entry<Route.Shade>(swipeDismiss = swipeDismiss) {
            ShadePageView(
                isBlurEnabled = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.Shade),
                onBack = { pop() },
            )
        }

        entry<Route.MiniPlayer>(swipeDismiss = swipeDismiss) {
            MiniPlayerPage(
                blur = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.MiniPlayer),
                onBack = { pop() },
            )
        }

        entry<Route.Transit>(swipeDismiss = swipeDismiss) {
            TransitPage(
                blur = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.Transit),
                onBack = { pop() },
            )
        }

        entry<Route.FpQuick>(swipeDismiss = swipeDismiss) {
            FpQuickPage(
                blur = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.FpQuick),
                onBack = { pop() },
                onPickApp = { forShortcut -> push(Route.FpAppPick(forShortcut, target = "fp")) },
                pickedEntry = pickedEntry,
                onPickedEntry = { pickedEntry = null },
            )
        }

        entry<Route.QuickTools>(swipeDismiss = swipeDismiss) {
            QuickToolsPage(
                blur = isBlurEnabled,
                refreshKey = settingsEpoch + resumeKey(Route.QuickTools),
                onBack = { pop() },
                onPickApp = { forShortcut -> push(Route.FpAppPick(forShortcut, target = "qt")) },
                pickedEntry = quickToolsPickedEntry,
                onPickedEntry = { quickToolsPickedEntry = null },
            )
        }

        entry<Route.FpAppPick>(swipeDismiss = swipeDismiss) { route ->
            AppPicker(
                blur = isBlurEnabled,
                forShortcut = route.forShortcut,
                onBack = { pop() },
            ) { app ->
                if (route.forShortcut) {
                    push(Route.FpShortcutPick(app.pkg, app.label, target = route.target))
                } else {
                    val entry = JSONObject()
                        .put("t", "app")
                        .put("pkg", app.pkg)
                        .put("label", app.label)
                    if (route.target == "qt") quickToolsPickedEntry = entry else pickedEntry = entry
                    pop()
                }
            }
        }

        entry<Route.FpShortcutPick>(swipeDismiss = swipeDismiss) { route ->
            ShortcutPicker(
                blur = isBlurEnabled,
                pkg = route.pkg,
                onBack = { pop() },
            ) { shortcut ->
                val entry = JSONObject()
                    .put("t", "shortcut")
                    .put("pkg", route.pkg)
                    .put("id", shortcut.id)
                    .put("label", shortcut.label)
                    .put("app", route.label)
                if (route.target == "qt") {
                    quickToolsPickedEntry = entry
                    popTo(Route.QuickTools)
                } else {
                    pickedEntry = entry
                    popTo(Route.FpQuick)
                }
            }
        }
    }
}

/**
 * The stack across a configuration change. Routes are small and fixed, so a flat string per entry
 * is enough; the two picker routes are the only ones with arguments.
 */
private val NavStackSaver = Saver<NavBackStack, ArrayList<String>>(
    save = { stack -> ArrayList(stack.map(::encodeRoute)) },
    restore = { encoded ->
        val seed: List<NavKey> = encoded.mapNotNull(::decodeRoute).ifEmpty { listOf(Route.Main) }
        seed.toMutableStateList()
    },
)

private fun encodeRoute(route: NavKey): String = when (route) {
    Route.Main -> "main"
    Route.About -> "about"
    Route.Help -> "help"
    Route.License -> "license"
    Route.Credits -> "credits"
    Route.Donate -> "donate"
    Route.Theme -> "theme"
    Route.Cover -> "cover"
    Route.LyricStyle -> "lyricStyle"
    Route.Shade -> "shade"
    Route.MiniPlayer -> "miniPlayer"
    Route.Transit -> "transit"
    Route.FpQuick -> "fpQuick"
    Route.QuickTools -> "quickTools"
    is Route.FpAppPick -> "fpApp/${route.forShortcut}/${route.target}"
    is Route.FpShortcutPick -> "fpShortcut/${Uri.encode(route.pkg)}/${Uri.encode(route.label)}/${route.target}"
    else -> "main"
}

private fun decodeRoute(encoded: String): Route? {
    val parts = encoded.split('/')
    return when (parts[0]) {
        "main" -> Route.Main
        "about" -> Route.About
        "help" -> Route.Help
        "license" -> Route.License
        "credits" -> Route.Credits
        "donate" -> Route.Donate
        "theme" -> Route.Theme
        "cover" -> Route.Cover
        "lyricStyle" -> Route.LyricStyle
        "shade" -> Route.Shade
        "miniPlayer" -> Route.MiniPlayer
        "transit" -> Route.Transit
        "fpQuick" -> Route.FpQuick
        "quickTools" -> Route.QuickTools
        "fpApp" -> Route.FpAppPick(
            parts.getOrNull(1)?.toBoolean() ?: false,
            parts.getOrNull(2).takeIf { it == "qt" } ?: "fp",
        )
        "fpShortcut" -> Route.FpShortcutPick(
            Uri.decode(parts.getOrNull(1).orEmpty()),
            Uri.decode(parts.getOrNull(2).orEmpty()),
            parts.getOrNull(3).takeIf { it == "qt" } ?: "fp",
        )
        else -> null
    }
}
