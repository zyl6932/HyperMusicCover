package com.os4.musiccover.ui.nav

import top.yukonga.miuix.kmp.nav.core.NavKey

/**
 * The screens inside the app's one window.
 *
 * [Main] is the pager the app opens on; everything else used to be an Activity of its own. They
 * are routes now so the swipe-back transition can move to the previous page instead of revealing
 * a blank window (the reason the pages were separate Activities was the platform transition and
 * back handling - miuix's navigation host supplies both inside the window).
 */
sealed interface Route : NavKey {
    data object Main : Route
    data object About : Route
    data object Help : Route
    data object License : Route
    data object Credits : Route
    data object Donate : Route
    data object Theme : Route
    data object Cover : Route
    data object LyricStyle : Route
    data object Shade : Route
    data object MiniPlayer : Route
    data object Transit : Route
    data object FpQuick : Route
    data object QuickTools : Route

    /** [forShortcut]: whether the picked app is one step towards one of its shortcuts. */
    data class FpAppPick(val forShortcut: Boolean, val target: String = "fp") : Route

    data class FpShortcutPick(val pkg: String, val label: String, val target: String = "fp") : Route
}
