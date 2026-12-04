package com.os4.musiccover.transit

import android.app.PendingIntent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.util.LruCache
import android.view.View
import android.widget.RemoteViews
import com.os4.musiccover.BuildConfig
import com.os4.musiccover.R
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Presentation model, dual-mode (day/night) RemoteViews builder, multi-segment proportional track
 * renderer, and visual-state fingerprint for the HyperOS 4 Super Island transit card.
 *
 * All formatting helpers are pure Kotlin/JVM functions so they can be unit-tested without Android.
 */
internal object AmapTransitFocus {

    const val BUS_COLOR = 0xff2e7bff.toInt()
    private const val INK_DARK_BG = 0xffffffff.toInt()
    private const val INK_LIGHT_BG = 0xff11141a.toInt()
    private const val WARN_DARK = 0xffffb454.toInt()
    private const val WARN_LIGHT = 0xffc96a00.toInt()

    /** Whether waiting collapsed capsules show condensed countdown («7分») or split direction. */
    @Volatile var waitCountdownInPill: Boolean = true

    /**
     * Small LRU cache for static/semi-static badges, pills, glyphs, and CTA buttons. Lazy so the
     * pure formatting helpers below stay usable in JVM unit tests (android.jar is a stub there).
     */
    private val cache by lazy { LruCache<String, Bitmap>(24) }
    @Volatile private var cacheUsed = false

    fun clearCache() {
        if (cacheUsed) cache.evictAll()
    }

    enum class Glyph { NONE, WALK, CLOCK, DOOR, BUS }

    data class PillSpec(val text: String, val color: Int, val isBus: Boolean = false)

    data class TrackSegment(
        val shortName: String,
        val color: Int,
        val stops: Int,
        val isBus: Boolean,
    )

    data class TrackSpec(
        val segments: List<TrackSegment>,
        val doneStops: Float,
        val atTransfer: Boolean,
    )

    data class Countdown(
        val icon1: Glyph = Glyph.NONE,
        val text1: String = "",
        val warn1: Boolean = false,
        val icon2: Glyph = Glyph.NONE,
        val text2: String = "",
    ) {
        val nonEmpty: Boolean get() = text1.isNotEmpty() || text2.isNotEmpty()
    }

    /** Complete, theme-independent visual state for both collapsed pill and expanded focus card. */
    data class Model(
        // Collapsed status-bar capsule
        val pillLeftWalker: Boolean = false,
        val pillLeftChip: String = "",
        val pillLeftChipColor: Int = BUS_COLOR,
        val pillLeftChipBus: Boolean = false,
        val pillLeftText: String = "",
        val pillRightText: String = "",

        // Expanded card left 48dp icon
        val iconWalker: Boolean = false,
        val iconMain: String = "",
        val iconSub: String = "",
        val iconColor: Int = BUS_COLOR,
        val iconBus: Boolean = false,

        // Line 1: prefix + main title + optional exit pill + top-right ETA
        val prefix: String = "",
        val title: String = "",
        val titlePill: PillSpec? = null,
        val eta: String = "",

        // Line 2: optional mini icon + pre text + optional inline pill + post text
        val contentIcon: Glyph = Glyph.NONE,
        val contentPre: String = "",
        val contentPill: PillSpec? = null,
        val contentPost: String = "",

        // Line 3: optional metadata row
        val subIcon1: Glyph = Glyph.NONE,
        val subText1: String = "",
        val subWarn1: Boolean = false,
        val subIcon2: Glyph = Glyph.NONE,
        val subText2: String = "",

        // Optional 36dp walk-navigation CTA button
        val actionButton: String = "",

        // Optional multi-segment proportional track
        val track: TrackSpec? = null,

        // Optional full-width walk-to-station footer strip
        val footerPill: PillSpec? = null,
        val footerDir: String = "",
        val footerCountdown: Countdown? = null,
    ) {
        /**
         * Stable visual fingerprint for skipping redundant Bitmap draws & NotificationManager IPC.
         * Track progress is quantized to 2% steps so minor GPS jitter never triggers a redraw.
         */
        fun fingerprint(): String {
            val totalStops = track?.segments?.sumOf { it.stops }?.coerceAtLeast(1) ?: 1
            val quantizedTrack = track?.let {
                val pctStep = ((it.doneStops / totalStops) * 50f).roundToInt()
                "${it.segments.joinToString(",") { s -> "${s.shortName}:${s.stops}:${s.color}:${s.isBus}" }}|$pctStep|${it.atTransfer}"
            }.orEmpty()
            return listOf(
                pillLeftWalker, pillLeftChip, pillLeftChipColor, pillLeftChipBus, pillLeftText, pillRightText,
                iconWalker, iconMain, iconSub, iconColor, iconBus,
                prefix, title, titlePill, eta,
                contentIcon, contentPre, contentPill, contentPost,
                subIcon1, subText1, subWarn1, subIcon2, subText2,
                actionButton, quantizedTrack,
                footerPill, footerDir, footerCountdown,
            ).joinToString("|")
        }
    }

    // ------------------------------------------------------------------ pure formatting helpers

    /** Unified short line label: strips 「地铁」 prefix and 「号线」/「线」/「路」 suffix, keeps 内环/外环. */
    fun shortLineChip(lineName: String, isBus: Boolean): String {
        var s = lineName.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("地铁")) s = s.removePrefix("地铁").trim()
        if (isBus) {
            return if (s.endsWith("路") && s.length > 1) s.dropLast(1) else s
        }
        val loopSuffix = when {
            s.endsWith("内环") -> "内环"
            s.endsWith("外环") -> "外环"
            else -> ""
        }
        if (loopSuffix.isNotEmpty()) {
            val base = s.removeSuffix(loopSuffix).removeSuffix("号线").removeSuffix("线").trim()
            return base + loopSuffix
        }
        return when {
            s.endsWith("号线") && s.length > 2 -> s.removeSuffix("号线")
            s.endsWith("线") && s.length > 1 -> s.removeSuffix("线")
            else -> s
        }
    }

    /** Splits 「11内环」 into ("11", "内环") for the 2-line 48dp expanded badge. */
    fun splitLoopBadge(shortChip: String): Pair<String, String> = when {
        shortChip.endsWith("内环") && shortChip.length > 2 -> shortChip.removeSuffix("内环") to "内环"
        shortChip.endsWith("外环") && shortChip.length > 2 -> shortChip.removeSuffix("外环") to "外环"
        else -> shortChip to ""
    }

    /** Station name with optional subway entrance: 「青松站」 + 「C口」 -> 「青松站(C口)」. */
    fun stationWithPort(station: String, port: String): String {
        val s = station.trim()
        val p = port.trim().trim('(', ')', '（', '）')
        if (s.isEmpty()) return p
        if (p.isEmpty() || s.contains(p)) return s
        return "$s($p)"
    }

    /** Compact station+port for narrow capsules: 「南门」+「C2口」->「南门·C2」, 「青松站」+「北口」->「青松站·北口」. */
    fun stationWithPortCompact(station: String, port: String): String {
        val s = station.trim()
        val rawPort = port.trim().trim('(', ')', '（', '）')
        if (s.isEmpty()) return rawPort
        if (rawPort.isEmpty()) return s
        val bareStation = s.replace(Regex("[（(]${Regex.escape(rawPort)}[）)]$"), "").trim()
        if (bareStation.contains(rawPort)) return bareStation
        val compactPort = if (Regex("^[A-Za-z][A-Za-z0-9]*口$").matches(rawPort)) {
            rawPort.dropLast(1)
        } else {
            rawPort
        }
        return "$bareStation·$compactPort"
    }

    /** Extracts 「00:52到达」 from remainMessage or computes from pathRemainTime seconds. */
    fun extractEta(remainMessage: String, pathRemainTime: Int, nowMs: Long = System.currentTimeMillis()): String {
        val m = Regex("(\\d{1,2}:\\d{2})\\s*到达").find(remainMessage)
        if (m != null) return m.groupValues[1] + "到达"
        if (pathRemainTime <= 0) return ""
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs + pathRemainTime * 1000L }
        return String.format(Locale.ROOT, "%02d:%02d到达",
            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    /** Formats walking distance & time with unified middle-dot syntax: 「步行 600米 · 约10分钟」. */
    fun formatWalk(metres: Int, seconds: Int, prefix: String = ""): String {
        val d = formatDistance(metres)
        val t = formatApproxMinutes(seconds)
        val body = when {
            d.isNotEmpty() && t.isNotEmpty() -> "$d · $t"
            d.isNotEmpty() -> d
            else -> t
        }
        if (body.isEmpty()) return ""
        return if (prefix.isEmpty()) body else "$prefix $body"
    }

    fun formatDistance(metres: Int): String {
        if (metres <= 0) return ""
        if (metres < 1000) return "${metres}米"
        val km = metres / 1000.0
        val v = if (km % 1.0 == 0.0) km.toInt().toString() else String.format(Locale.ROOT, "%.1f", km)
        return "${v}公里"
    }

    fun formatApproxMinutes(seconds: Int): String {
        if (seconds <= 0) return ""
        val m = max(1, ceil(seconds / 60.0).toInt())
        return if (m < 60) "约${m}分钟" else {
            val h = m / 60
            val r = m % 60
            if (r > 0) "约${h}小时${r}分钟" else "约${h}小时"
        }
    }

    /** Strips verbose prefix from Amap carriage tip while keeping raw door text: 「31站台门」. */
    fun cleanDoorTip(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        return s.replace(Regex("^(?:换乘便捷|便捷换乘|推荐车厢)[：:\\s]*"), "")
            .replace('，', ',')
            .trim()
    }

    /** Compacts 「首站发车约20分钟/趟」 -> 「约20分/趟」 or 「约20分钟/趟」. */
    fun cleanInterval(raw: String, compact: Boolean): String {
        val s = raw.trim().replace(Regex("^首站发车"), "")
        if (s.isEmpty()) return ""
        return if (compact) s.replace("分钟/趟", "分/趟") else s
    }

    /** Builds countdown metadata for a waiting or upcoming riding leg (never prepends 「预计」). */
    fun countdownFor(leg: AmapTransitCard.Leg, compact: Boolean = false): Countdown {
        val isBus = AmapTransitCard.bus(leg.type)
        val firstRt = leg.realtime.firstOrNull()
        val rtMain = firstRt?.mainTitle?.trim().orEmpty()
        val rtOrder = firstRt?.orderTip?.trim().orEmpty()

        // 1. Off-hours / suspended service
        val suspended = leg.busTimeTag.trim() == "2" || rtMain.contains("停运") || leg.busServiceDesc.contains("不在运营")
        if (suspended) {
            val firstTime = Regex("(\\d{2}:\\d{2})").find(leg.busServiceDesc)?.groupValues?.get(1)
                ?: leg.startTime.trim()
            val label = when {
                firstTime.isNotEmpty() && compact -> "已停运 · 首$firstTime"
                firstTime.isNotEmpty() -> "已停运(首$firstTime)"
                else -> "已停运"
            }
            return Countdown(icon1 = Glyph.NONE, text1 = label, warn1 = true)
        }

        // 2. Live realtime arrival (ignore bare numeric Amap status codes such as "400")
        if (rtMain.isNotEmpty() && !rtMain.all { it.isDigit() }) {
            val min = Regex("(\\d+)\\s*分钟").find(rtMain)?.groupValues?.get(1)
            val timeText = when {
                min != null -> "${min}分钟"
                else -> rtMain.replace(Regex("^(?:列车预计|预计|约)\\s*"), "").replace("进站", "").trim()
            }
            if (isBus && rtOrder.isNotEmpty()) {
                val stopsText = if (rtOrder.startsWith("距")) rtOrder else "距$rtOrder"
                return Countdown(icon1 = Glyph.CLOCK, text1 = timeText, icon2 = Glyph.BUS, text2 = stopsText)
            }
            return Countdown(icon1 = Glyph.CLOCK, text1 = timeText)
        }

        // 3. Bus fallback: busWaitTime (seconds) + interval_desc (never 「预计」)
        val waitSec = leg.busWaitTime.trim().toDoubleOrNull()?.roundToInt() ?: 0
        val interval = cleanInterval(leg.intervalDesc, compact)
        if (waitSec > 0) {
            val mins = max(1, ceil(waitSec / 60.0).toInt())
            return Countdown(icon1 = Glyph.CLOCK, text1 = "${mins}分钟", text2 = interval)
        }
        if (interval.isNotEmpty()) {
            return Countdown(icon1 = Glyph.CLOCK, text1 = interval)
        }

        // 4. Service hours fallback
        val st = leg.startTime.trim()
        val et = leg.endTime.trim()
        val hours = when {
            st.isNotEmpty() && et.isNotEmpty() -> "首$st 末$et"
            st.isNotEmpty() -> "首$st"
            else -> ""
        }
        return if (hours.isNotEmpty()) Countdown(icon1 = Glyph.CLOCK, text1 = hours) else Countdown()
    }

    /** Luminance-based foreground colour on solid subway/pill backgrounds. */
    fun fgFor(bg: Int): Int =
        if (luminance(bg) > 0.65) 0xff14161a.toInt() else 0xffffffff.toInt()

    /** Perceived luminance 0..1, pure bit math (no android.graphics.Color, JVM-testable). */
    fun luminance(c: Int): Double {
        val r = (c shr 16) and 0xff
        val g = (c shr 8) and 0xff
        val b = c and 0xff
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }

    /**
     * Keeps the line's authentic hue (H) & saturation (S), clamping perceptual lightness (L) so
     * segment-centered track labels achieve WCAG AA contrast on both dark and light card surfaces.
     */
    fun readableLineText(color: Int, dark: Boolean): Int {
        val r = ((color shr 16) and 0xff) / 255f
        val g = ((color shr 8) and 0xff) / 255f
        val b = (color and 0xff) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        var h = 0f
        var s = 0f
        var l = (mx + mn) / 2f
        if (mx != mn) {
            val d = mx - mn
            s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
            h = when (mx) {
                r -> (g - b) / d + (if (g < b) 6f else 0f)
                g -> (b - r) / d + 2f
                else -> (r - g) / d + 4f
            } * 60f
        }
        val isYellowLime = h in 35f..115f
        if (dark) {
            val minL = if (isYellowLime) 0.58f else 0.74f
            l = max(l, minL)
            s = s.coerceIn(0.72f, 0.96f)
        } else {
            val maxL = if (isYellowLime) 0.33f else 0.40f
            l = min(l, maxL)
            s = s.coerceIn(0.75f, 0.96f)
        }
        return hslToColor(h, s, l)
    }

    private fun hslToColor(h: Float, s: Float, l: Float): Int {
        val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    // ------------------------------------------------------------------ model construction

    /**
     * Builds the v6 presentation [Model] from [trip] & [card], or null when this card kind should
     * fall back to the stock template (e.g. active turn-by-turn walk navigation or off-route).
     */
    fun modelOf(
        trip: AmapTransitCard.Trip,
        card: AmapTransitCard.Card,
        nowMs: Long = System.currentTimeMillis(),
        cruisePill: Boolean = false,
    ): Model? {
        val etaRaw = extractEta(trip.remainMessage, trip.pathRemainTime, nowMs)
        return when (card.kind) {
            AmapTransitCard.Card.KIND_WALK -> buildWalk(trip, card)
            AmapTransitCard.Card.KIND_WAITING -> buildWaiting(trip, card, etaRaw)
            AmapTransitCard.Card.KIND_RIDING -> buildRiding(trip, card, etaRaw, cruisePill)
            AmapTransitCard.Card.KIND_TRANSFER -> buildTransfer(trip, card, etaRaw)
            AmapTransitCard.Card.KIND_ARRIVAL -> buildArrival(trip, card)
            else -> null
        }
    }

    private fun lineColor(leg: AmapTransitCard.Leg?): Int {
        if (leg == null) return BUS_COLOR
        if (AmapTransitCard.bus(leg.type)) return BUS_COLOR
        return AmapTransitCard.color(AmapTransitCard.L(leg.lineBg))
    }

    private fun nextTransitLeg(trip: AmapTransitCard.Trip, fromIdx: Int): AmapTransitCard.Leg? {
        for (i in fromIdx + 1 until trip.navi.size) {
            val l = trip.navi[i]
            if (AmapTransitCard.transit(l.type) && l.lineName.trim().isNotEmpty()) return l
        }
        return null
    }

    private fun buildWalk(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card): Model {
        val idx = trip.currentIndex()
        val cur = trip.current
        val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
        val target = if (next != null) {
            stationWithPort(next.onName, if (AmapTransitCard.subway(next.type)) next.inportName else "")
        } else {
            trip.destStation.trim().ifEmpty { card.rightWhite.trim() }
        }
        val pillTarget = if (next != null) {
            stationWithPortCompact(next.onName, if (AmapTransitCard.subway(next.type)) next.inportName else "")
        } else {
            target
        }
        val len = cur?.walkLength?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0
        val dur = cur?.walkDuration?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0
        val walkText = formatWalk(len, dur, "步行").ifEmpty { card.lockSubtitle }
        val nextBus = next != null && AmapTransitCard.bus(next.type)
        val footerPill = next?.let {
            PillSpec(it.lineName.trim(), lineColor(it), nextBus)
        }
        val footerDir = next?.let { AmapTransitCard.x(it.lineDirection) }.orEmpty()
        val footerCountdown = next?.let { countdownFor(it, compact = true) }?.takeIf { it.nonEmpty }

        return Model(
            pillLeftWalker = true,
            pillLeftText = "步行至",
            pillRightText = pillTarget,
            iconWalker = true,
            prefix = "步行至",
            title = target,
            contentPre = walkText,
            actionButton = card.button.ifEmpty { "步行导航" },
            footerPill = footerPill,
            footerDir = footerDir,
            footerCountdown = footerCountdown,
        )
    }

    /** Drops leading 「往」 when bare destination is 5+ chars so waiting capsule halves balance. */
    fun pillDirection(dir: String): String {
        val bare = dir.trim().removePrefix("往").trim()
        if (bare.isEmpty()) return dir.trim()
        return if (bare.length >= 5) bare else "往$bare"
    }

    private const val MAX_PILL_LEFT_UNITS = 6.8f

    private fun visualUnits(s: String): Float {
        var total = 0f
        for (ch in s) {
            total += if (ch.code <= 0x7f || ch == '·') 0.55f else 1.0f
        }
        return total
    }

    private fun chipUnits(chip: String): Float =
        max(1.5f, 0.85f + visualUnits(chip) * 0.82f)

    /**
     * Picks the 3- or 4-char tense-accurate left capsule label whose total width (chip + label)
     * best matches [rightText] without exceeding [MAX_PILL_LEFT_UNITS].
     */
    fun balancedPillLeft(
        chip: String,
        rightText: String,
        mid3: String,
        long4: String,
    ): String {
        val cUnits = chipUnits(chip)
        val target = visualUnits(rightText)
        val candidates = listOf(mid3, long4)
        val fitting = candidates.filter { cUnits + visualUnits(it) <= MAX_PILL_LEFT_UNITS }
            .ifEmpty { listOf(mid3) }
        return fitting.minBy { kotlin.math.abs((cUnits + visualUnits(it)) - target) }
    }

    private fun shortWaitPill(cd: Countdown): String {
        if (cd.warn1) return "已停运"
        Regex("(\\d+)\\s*分钟").find(cd.text1)?.groupValues?.get(1)?.let { return "${it}分钟" }
        if (cd.text1.contains("进站")) return "即将进站"
        if (cd.text1.contains("到站")) return "即将到站"
        return "候车中"
    }

    private fun buildWaiting(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card, eta: String): Model {
        val cur = trip.current ?: return Model(title = card.primary)
        val isBus = AmapTransitCard.bus(cur.type)
        val color = lineColor(cur)
        val chip = shortLineChip(cur.lineName, isBus)
        val (badgeMain, badgeSub) = splitLoopBadge(chip)
        val station = stationWithPort(cur.onName.ifEmpty { card.primary }, if (!isBus) cur.inportName else "")
        val dir = AmapTransitCard.x(cur.lineDirection).ifEmpty { card.direction }
        val cd = countdownFor(cur, compact = false)
        val door = if (!isBus) cleanDoorTip(cur.carriageTip) else ""

        val bareDir = dir.removePrefix("往").trim().ifEmpty { dir }
        val (pillLeftText, pillRightText) = when {
            cd.warn1 -> "已停运" to pillDirection(dir)
            waitCountdownInPill -> shortWaitPill(cd) to pillDirection(dir)
            else -> "开往" to bareDir
        }

        // Line 3: countdown + optional door tip (subway) or stops left / interval (bus)
        val subIcon2 = if (door.isNotEmpty()) Glyph.DOOR else cd.icon2
        val subText2 = if (door.isNotEmpty()) door else cd.text2

        return Model(
            pillLeftChip = chip,
            pillLeftChipColor = color,
            pillLeftChipBus = isBus,
            pillLeftText = pillLeftText,
            pillRightText = pillRightText,
            iconMain = badgeMain,
            iconSub = badgeSub,
            iconColor = color,
            iconBus = isBus,
            title = station,
            eta = compactEtaIfNeeded(eta, station.length),
            contentPre = dir,
            subIcon1 = cd.icon1,
            subText1 = cd.text1,
            subWarn1 = cd.warn1,
            subIcon2 = subIcon2,
            subText2 = subText2,
        )
    }

    private fun buildRiding(
        trip: AmapTransitCard.Trip,
        card: AmapTransitCard.Card,
        eta: String,
        cruisePill: Boolean = false,
    ): Model {
        val idx = trip.currentIndex()
        val cur = trip.current ?: return Model(title = card.primary)
        val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
        val isBus = AmapTransitCard.bus(cur.type)
        val color = lineColor(cur)
        val chip = shortLineChip(cur.lineName, isBus)
        val (badgeMain, badgeSub) = splitLoopBadge(chip)
        val remain = cur.remain ?: (cur.via.size + 1)
        val stopName = card.rightWhite.trim().ifEmpty { AmapTransitCard.e0(trip, cur, card.status) }
        val track = buildTrack(trip, cur, atTransfer = false)

        // Case A: 1 stop left before transfer
        if (remain == 1 && next != null) {
            val nextBus = AmapTransitCard.bus(next.type)
            val nextColor = lineColor(next)
            val nextPill = PillSpec(next.lineName.trim(), nextColor, nextBus)
            val off = cur.offName.trim().ifEmpty { stopName }
            val differentStation = next.transferType.trim() == "0" ||
                (next.onName.trim().isNotEmpty() && next.onName.trim() != off)
            val walkDist = formatDistance(next.transferWalkLength.trim().toDoubleOrNull()?.roundToInt() ?: 0)
            val nextBoard = stationWithPort(next.onName, if (!nextBus) next.inportName else "")

            return if (differentStation && nextBoard.isNotEmpty()) {
                val walkPhrase = if (walkDist.isNotEmpty()) "步行 ${walkDist}至" else "步行至"
                Model(
                    pillLeftChip = chip,
                    pillLeftChipColor = color,
                    pillLeftChipBus = isBus,
                    pillLeftText = "即将换乘",
                    pillRightText = off,
                    iconMain = badgeMain,
                    iconSub = badgeSub,
                    iconColor = color,
                    iconBus = isBus,
                    prefix = "即将换乘",
                    title = off,
                    eta = compactEtaIfNeeded(eta, 4 + off.length),
                    contentIcon = Glyph.WALK,
                    contentPre = walkPhrase,
                    contentPill = nextPill,
                    contentPost = nextBoard,
                    track = track,
                )
            } else {
                Model(
                    pillLeftChip = chip,
                    pillLeftChipColor = color,
                    pillLeftChipBus = isBus,
                    pillLeftText = "即将换乘",
                    pillRightText = off,
                    iconMain = badgeMain,
                    iconSub = badgeSub,
                    iconColor = color,
                    iconBus = isBus,
                    prefix = "即将换乘",
                    title = off,
                    eta = compactEtaIfNeeded(eta, 4 + off.length),
                    contentPre = "换乘",
                    contentPill = nextPill,
                    contentPost = AmapTransitCard.x(next.lineDirection),
                    track = track,
                )
            }
        }

        // Case B: 1 stop left before final alighting (NEXT_DESTINATION or remain == 1 with no next ride)
        if ((remain == 1 || card.status == AmapTransitCard.NEXT_DESTINATION) && next == null) {
            val off = cur.offName.trim().ifEmpty { stopName }
            val exit = trip.exitName.trim()
            val openDir = cur.openDirection.trim()
            val exitText = if (!isBus && exit.isNotEmpty()) "${exit}出站" else ""
            val contentPre = when {
                exitText.isNotEmpty() && openDir.isNotEmpty() -> "$exitText · $openDir"
                exitText.isNotEmpty() -> exitText
                openDir.isNotEmpty() -> openDir
                else -> "下一站请准备下车"
            }
            return Model(
                pillLeftChip = chip,
                pillLeftChipColor = color,
                pillLeftChipBus = isBus,
                pillLeftText = "即将下车",
                pillRightText = off,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = isBus,
                prefix = "即将下车",
                title = off,
                eta = compactEtaIfNeeded(eta, 4 + off.length),
                contentPre = contentPre,
                contentPill = null,
                contentPost = "",
                track = track,
            )
        }

        // Case C: Normal riding (下一站 / 当前站) — switch collapsed pill to cruise count after delay.
        val word = if (card.status == AmapTransitCard.ARRIVE_COMMON_STATION) "当前站" else "下一站"
        val off = cur.offName.trim().ifEmpty { trip.destStation.trim() }
        val useCruise = cruisePill && card.status == AmapTransitCard.NEXT_STATION && off.isNotEmpty()
        val (contentPre, contentPill) = if (next != null) {
            val verb = if (off.length >= 6) "换" else "换乘"
            "${max(remain, 1)}站后 ${off}$verb" to PillSpec(next.lineName.trim(), lineColor(next), AmapTransitCard.bus(next.type))
        } else {
            val pre = if (off.isNotEmpty()) "${max(remain, 1)}站后 ${off}下车" else "${max(remain, 1)}站后下车"
            pre to null
        }

        return Model(
            pillLeftChip = chip,
            pillLeftChipColor = color,
            pillLeftChipBus = isBus,
            pillLeftText = if (useCruise) "${max(remain, 1)}站后" else word,
            pillRightText = if (useCruise) off else stopName,
            iconMain = badgeMain,
            iconSub = badgeSub,
            iconColor = color,
            iconBus = isBus,
            prefix = word,
            title = stopName,
            eta = compactEtaIfNeeded(eta, word.length + stopName.length),
            contentPre = contentPre,
            contentPill = contentPill,
            track = track,
        )
    }

    private fun buildTransfer(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card, eta: String): Model {
        val idx = trip.currentIndex()
        val cur = trip.current ?: return Model(title = card.primary)
        val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
        val target = next ?: cur
        val targetBus = AmapTransitCard.bus(target.type)
        val color = lineColor(target)
        val chip = shortLineChip(target.lineName, targetBus)
        val (badgeMain, badgeSub) = splitLoopBadge(chip)
        val dir = AmapTransitCard.x(target.lineDirection)
        val outOfStation = next != null && (next.transferType.trim() == "0" ||
            (next.onName.trim().isNotEmpty() && next.onName.trim() != cur.offName.trim()))
        val nextStation = next?.let {
            stationWithPort(it.onName, if (!targetBus) it.inportName else "")
        }.orEmpty()
        val nextStationPill = next?.let {
            stationWithPortCompact(it.onName, if (!targetBus) it.inportName else "")
        }.orEmpty()
        val walkLen = next?.transferWalkLength?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0
        val walkDur = next?.transferWalkDuration?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0
        val walkLabel = if (outOfStation) "站外步行" else "站内换乘"
        val subWalk = formatWalk(walkLen, walkDur, walkLabel)
        val track = buildTrack(trip, cur, atTransfer = true)

        return if (outOfStation && nextStation.isNotEmpty()) {
            Model(
                pillLeftChip = chip,
                pillLeftChipColor = color,
                pillLeftChipBus = targetBus,
                pillLeftText = balancedPillLeft(chip, nextStationPill, "请换乘", "换乘进站"),
                pillRightText = nextStationPill,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = targetBus,
                prefix = "换乘进站",
                title = nextStation,
                eta = "",
                contentPre = dir,
                subIcon1 = if (subWalk.isNotEmpty()) Glyph.WALK else Glyph.NONE,
                subText1 = subWalk,
                actionButton = "步行导航",
                track = track,
            )
        } else {
            val stop = cur.offName.trim().ifEmpty { card.primary }
            val right = pillDirection(dir).ifEmpty { stop }
            Model(
                pillLeftChip = chip,
                pillLeftChipColor = color,
                pillLeftChipBus = targetBus,
                pillLeftText = balancedPillLeft(chip, right, "请换乘", "前往换乘"),
                pillRightText = right,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = targetBus,
                prefix = "准备换乘",
                title = stop,
                eta = compactEtaIfNeeded(eta, 4 + stop.length),
                contentPre = dir,
                subText1 = subWalk,
                track = track,
            )
        }
    }

    private fun buildArrival(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card): Model {
        val cur = trip.current ?: return Model(title = card.primary)
        val isBus = AmapTransitCard.bus(cur.type)
        val color = lineColor(cur)
        val chip = shortLineChip(cur.lineName, isBus)
        val (badgeMain, badgeSub) = splitLoopBadge(chip)
        val stop = cur.offName.trim().ifEmpty { card.primary }
        val exit = trip.exitName.trim()
        val openDir = cur.openDirection.trim()
        val endLen = trip.endFootLength.trim().toDoubleOrNull()?.roundToInt() ?: 0
        val endDur = trip.endFootDuration.trim().toDoubleOrNull()?.roundToInt() ?: 0
        val dest = trip.destStation.trim()
        val hasExitWalk = endLen > 0 && dest.isNotEmpty()
        val hasSubwayExit = !isBus && exit.isNotEmpty()
        val pillRightText = if (hasSubwayExit) stationWithPortCompact(stop, exit) else stop
        val pillLeftText = if (hasSubwayExit) {
            balancedPillLeft(chip, pillRightText, "请出站", "到站出站")
        } else {
            balancedPillLeft(chip, pillRightText, "已到站", "到站下车")
        }
        val prefix = if (hasSubwayExit) "出站" else ""
        val expandedTitle = when {
            hasSubwayExit -> stationWithPort(stop, exit)
            hasExitWalk -> "$stop · 已到站"
            else -> stop
        }

        return if (hasExitWalk) {
            Model(
                pillLeftChip = chip,
                pillLeftChipColor = color,
                pillLeftChipBus = isBus,
                pillLeftText = pillLeftText,
                pillRightText = pillRightText,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = isBus,
                prefix = prefix,
                title = expandedTitle,
                titlePill = null,
                contentIcon = Glyph.WALK,
                contentPre = "步行至 $dest",
                subText1 = formatWalk(endLen, endDur),
                actionButton = "步行导航",
            )
        } else {
            Model(
                pillLeftChip = chip,
                pillLeftChipColor = color,
                pillLeftChipBus = isBus,
                pillLeftText = pillLeftText,
                pillRightText = pillRightText,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = isBus,
                prefix = prefix,
                title = expandedTitle,
                titlePill = null,
                contentPre = if (openDir.isNotEmpty()) "已到站 · $openDir" else "已到站",
            )
        }
    }

    private fun compactEtaIfNeeded(eta: String, titleChars: Int): String {
        if (eta.isEmpty()) return ""
        return if (titleChars >= 12) eta.removeSuffix("达") else eta
    }

    private fun buildTrack(trip: AmapTransitCard.Trip, cur: AmapTransitCard.Leg, atTransfer: Boolean): TrackSpec? {
        val rideLegs = trip.navi.filter { AmapTransitCard.busOrSubway(it.type) }
        if (rideLegs.isEmpty()) return null
        val curRideIdx = rideLegs.indexOf(cur).takeIf { it >= 0 } ?: 0
        val segments = ArrayList<TrackSegment>(rideLegs.size)
        var done = 0f
        for (i in rideLegs.indices) {
            val l = rideLegs[i]
            val stops = max(1, l.via.size + 1)
            val isBus = AmapTransitCard.bus(l.type)
            val short = if (isBus) l.lineName.trim() else {
                val c = shortLineChip(l.lineName, false)
                if (c.endsWith("内环") || c.endsWith("外环") || c.any { !it.isDigit() }) c else l.lineName.trim()
            }
            segments.add(TrackSegment(short.ifEmpty { l.lineName.trim() }, lineColor(l), stops, isBus))
            when {
                i < curRideIdx -> done += stops
                i == curRideIdx -> {
                    done += if (atTransfer) {
                        stops.toFloat()
                    } else {
                        val remain = (l.remain ?: stops).coerceIn(0, stops)
                        val byStops = (stops - remain).toFloat()
                        val byPct = if (trip.legPercent in 0.0..1.0) (trip.legPercent * stops).toFloat() else -1f
                        if (byPct >= 0f) byPct.coerceIn(0.15f, stops - 0.15f)
                        else (byStops + 0.35f).coerceIn(0.15f, stops - 0.15f)
                    }
                }
            }
        }
        return TrackSpec(segments, done, atTransfer)
    }

    // ------------------------------------------------------------------ RemoteViews rendering

    fun buildCards(
        model: Model,
        openTap: PendingIntent,
        walkTap: PendingIntent?,
    ): Pair<RemoteViews, RemoteViews> {
        val d = Resources.getSystem().displayMetrics.density
        return buildCard(model, openTap, walkTap, dark = false, d = d) to
            buildCard(model, openTap, walkTap, dark = true, d = d)
    }

    private fun buildCard(
        m: Model,
        openTap: PendingIntent,
        walkTap: PendingIntent?,
        dark: Boolean,
        d: Float,
    ): RemoteViews {
        val rv = RemoteViews(BuildConfig.APPLICATION_ID, R.layout.mc_transit_focus)
        val primaryInk = if (dark) INK_DARK_BG else INK_LIGHT_BG
        val prefixInk = if (dark) 0x8cffffff.toInt() else 0xff64748b.toInt()
        val contentInk = if (dark) 0xd9ffffff.toInt() else 0xff334155.toInt()
        val subInk = if (dark) 0x94ffffff.toInt() else 0xff64748b.toInt()
        val mutedInk = if (dark) 0x59ffffff.toInt() else 0xff94a3b8.toInt()
        val warnInk = if (dark) WARN_DARK else WARN_LIGHT

        rv.setOnClickPendingIntent(R.id.mc_transit_focus_root, openTap)

        // 1. Left 48dp icon
        val leftBmp = if (m.iconWalker) cachedWalker(d)
        else cachedBadge(m.iconMain, m.iconSub, m.iconColor, m.iconBus, dark, d)
        rv.setImageViewIcon(R.id.mc_tf_icon, Icon.createWithBitmap(leftBmp))

        // 2. Line 1: prefix + title + optional exit pill + ETA
        if (m.prefix.isNotEmpty()) {
            rv.setViewVisibility(R.id.mc_tf_prefix, View.VISIBLE)
            rv.setTextViewText(R.id.mc_tf_prefix, m.prefix)
            rv.setTextColor(R.id.mc_tf_prefix, prefixInk)
        } else {
            rv.setViewVisibility(R.id.mc_tf_prefix, View.GONE)
        }
        rv.setTextViewText(R.id.mc_tf_title, m.title)
        rv.setTextColor(R.id.mc_tf_title, primaryInk)

        if (m.titlePill != null) {
            rv.setViewVisibility(R.id.mc_tf_title_pill, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_title_pill, Icon.createWithBitmap(cachedPill(m.titlePill, dark, d)))
        } else {
            rv.setViewVisibility(R.id.mc_tf_title_pill, View.GONE)
        }

        if (m.eta.isNotEmpty() && m.actionButton.isEmpty()) {
            rv.setViewVisibility(R.id.mc_tf_eta, View.VISIBLE)
            rv.setTextViewText(R.id.mc_tf_eta, m.eta)
            rv.setTextColor(R.id.mc_tf_eta, subInk)
        } else {
            rv.setViewVisibility(R.id.mc_tf_eta, View.GONE)
        }

        // 3. Line 2: content row
        val hasContent = m.contentPre.isNotEmpty() || m.contentPill != null || m.contentPost.isNotEmpty()
        rv.setViewVisibility(R.id.mc_tf_content_row, if (hasContent) View.VISIBLE else View.GONE)
        if (hasContent) {
            bindGlyph(rv, R.id.mc_tf_content_icon, m.contentIcon, contentInk, d)
            rv.setViewVisibility(R.id.mc_tf_content_pre, if (m.contentPre.isNotEmpty()) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.mc_tf_content_pre, m.contentPre)
            rv.setTextColor(R.id.mc_tf_content_pre, contentInk)
            if (m.contentPill != null) {
                rv.setViewVisibility(R.id.mc_tf_content_pill, View.VISIBLE)
                rv.setImageViewIcon(R.id.mc_tf_content_pill, Icon.createWithBitmap(cachedPill(m.contentPill, dark, d)))
            } else {
                rv.setViewVisibility(R.id.mc_tf_content_pill, View.GONE)
            }
            if (m.contentPost.isNotEmpty()) {
                rv.setViewVisibility(R.id.mc_tf_content_post, View.VISIBLE)
                rv.setTextViewText(R.id.mc_tf_content_post, m.contentPost)
                rv.setTextColor(R.id.mc_tf_content_post, contentInk)
            } else {
                rv.setViewVisibility(R.id.mc_tf_content_post, View.GONE)
            }
        }

        // 4. Line 3: optional metadata row
        val hasSub = m.subText1.isNotEmpty() || m.subText2.isNotEmpty()
        rv.setViewVisibility(R.id.mc_tf_sub_row, if (hasSub) View.VISIBLE else View.GONE)
        if (hasSub) {
            bindGlyph(rv, R.id.mc_tf_sub_icon1, m.subIcon1, subInk, d)
            rv.setTextViewText(R.id.mc_tf_sub_text1, m.subText1)
            rv.setTextColor(R.id.mc_tf_sub_text1, if (m.subWarn1) warnInk else subInk)
            val hasSecond = m.subText2.isNotEmpty()
            rv.setViewVisibility(R.id.mc_tf_sub_sep, if (m.subText1.isNotEmpty() && hasSecond) View.VISIBLE else View.GONE)
            rv.setTextColor(R.id.mc_tf_sub_sep, mutedInk)
            bindGlyph(rv, R.id.mc_tf_sub_icon2, if (hasSecond) m.subIcon2 else Glyph.NONE, subInk, d)
            rv.setViewVisibility(R.id.mc_tf_sub_text2, if (hasSecond) View.VISIBLE else View.GONE)
            if (hasSecond) {
                rv.setTextViewText(R.id.mc_tf_sub_text2, m.subText2)
                rv.setTextColor(R.id.mc_tf_sub_text2, subInk)
            }
        }

        // 5. Optional 36dp walk-navi CTA button
        if (m.actionButton.isNotEmpty() && walkTap != null) {
            rv.setViewVisibility(R.id.mc_tf_action, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_action, Icon.createWithBitmap(cachedActionButton(m.actionButton, dark, d)))
            rv.setOnClickPendingIntent(R.id.mc_tf_action, walkTap)
        } else {
            rv.setViewVisibility(R.id.mc_tf_action, View.GONE)
        }

        // 6. Multi-segment proportional track
        if (m.track != null) {
            rv.setViewVisibility(R.id.mc_tf_track, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_track, Icon.createWithBitmap(drawTrack(m.track, dark, d)))
        } else {
            rv.setViewVisibility(R.id.mc_tf_track, View.GONE)
        }

        // 7. Walk-to-station full-width countdown footer
        if (m.footerPill != null) {
            rv.setViewVisibility(R.id.mc_tf_footer, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_footer_div, Icon.createWithBitmap(cachedDivider(dark)))
            rv.setImageViewIcon(R.id.mc_tf_footer_pill, Icon.createWithBitmap(cachedPill(m.footerPill, dark, d)))
            rv.setTextViewText(R.id.mc_tf_footer_dir, m.footerDir)
            rv.setTextColor(R.id.mc_tf_footer_dir, contentInk)
            val cd = m.footerCountdown
            if (cd != null && cd.nonEmpty) {
                bindGlyph(rv, R.id.mc_tf_footer_icon1, cd.icon1, subInk, d)
                rv.setViewVisibility(R.id.mc_tf_footer_text1, if (cd.text1.isNotEmpty()) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.mc_tf_footer_text1, cd.text1)
                rv.setTextColor(R.id.mc_tf_footer_text1, if (cd.warn1) warnInk else subInk)
                val has2 = cd.text2.isNotEmpty()
                rv.setViewVisibility(R.id.mc_tf_footer_sep, if (cd.text1.isNotEmpty() && has2) View.VISIBLE else View.GONE)
                rv.setTextColor(R.id.mc_tf_footer_sep, mutedInk)
                bindGlyph(rv, R.id.mc_tf_footer_icon2, if (has2) cd.icon2 else Glyph.NONE, subInk, d)
                rv.setViewVisibility(R.id.mc_tf_footer_text2, if (has2) View.VISIBLE else View.GONE)
                if (has2) {
                    rv.setTextViewText(R.id.mc_tf_footer_text2, cd.text2)
                    rv.setTextColor(R.id.mc_tf_footer_text2, subInk)
                }
            } else {
                rv.setViewVisibility(R.id.mc_tf_footer_icon1, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_text1, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_sep, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_icon2, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_text2, View.GONE)
            }
        } else {
            rv.setViewVisibility(R.id.mc_tf_footer, View.GONE)
        }

        return rv
    }

    private fun bindGlyph(rv: RemoteViews, id: Int, glyph: Glyph, color: Int, d: Float) {
        if (glyph == Glyph.NONE) {
            rv.setViewVisibility(id, View.GONE)
        } else {
            rv.setViewVisibility(id, View.VISIBLE)
            rv.setImageViewIcon(id, Icon.createWithBitmap(cachedGlyph(glyph, color, d)))
        }
    }

    // ------------------------------------------------------------------ capsule & badge bitmaps

    /** Collapsed status-bar capsule chip (always on OLED black pill). */
    fun capsuleChip(text: String, bg: Int, isBus: Boolean, d: Float): Bitmap {
        val key = "chip|$text|$bg|$isBus"
        return cached(key) {
            val h = (20f * d).roundToInt().coerceAtLeast(24)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = 11f * d
            }
            val tw = p.measureText(text)
            val pad = 5.5f * d
            val w = max(h.toFloat(), tw + pad * 2f).roundToInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = 6f * d
            val rect = RectF(0.8f * d, 0.8f * d, w - 0.8f * d, h - 0.8f * d)
            if (isBus) {
                p.style = Paint.Style.FILL
                p.color = withAlpha(bg, 0.32f)
                c.drawRoundRect(rect, r, r, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.25f * d
                p.color = 0xff6bb5ff.toInt()
                c.drawRoundRect(rect, r, r, p)
                p.style = Paint.Style.FILL
                p.color = 0xffcfe6ff.toInt()
            } else {
                p.style = Paint.Style.FILL
                p.color = bg
                c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, p)
                p.color = fgFor(bg)
            }
            p.textAlign = Paint.Align.CENTER
            val fm = p.fontMetrics
            c.drawText(text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, p)
            bmp
        }
    }

    /** 48dp circular walker icon (also used in collapsed pill). */
    fun cachedWalker(d: Float): Bitmap = cached("walker") {
        val sz = (48f * d).roundToInt().coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = sz / 96f
        c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = BUS_COLOR
        c.drawCircle(48f, 48f, 48f, p)
        p.color = Color.WHITE
        c.drawCircle(52f, 21f, 7.5f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 8f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        c.drawLine(49f, 34f, 44f, 56f, p)
        c.drawPath(Path().apply { moveTo(31f, 50f); lineTo(39f, 39f); lineTo(49f, 35f); lineTo(58f, 46f); lineTo(66f, 48f) }, p)
        c.drawPath(Path().apply { moveTo(44f, 56f); lineTo(53f, 66f); lineTo(55f, 80f) }, p)
        c.drawPath(Path().apply { moveTo(44f, 56f); lineTo(38f, 69f); lineTo(29f, 78f) }, p)
        bmp
    }

    /** 48dp concentric rounded-rect (13dp radius) line badge. */
    private fun cachedBadge(main: String, sub: String, bg: Int, isBus: Boolean, dark: Boolean, d: Float): Bitmap {
        val key = "badge|$main|$sub|$bg|$isBus|$dark"
        return cached(key) {
            val sz = (48f * d).roundToInt().coerceAtLeast(48)
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = 13f * d
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val rect = RectF(1f * d, 1f * d, sz - 1f * d, sz - 1f * d)
            val textColor: Int
            if (isBus) {
                p.color = if (dark) withAlpha(bg, 0.32f) else 0xffe8f2ff.toInt()
                c.drawRoundRect(rect, r, r, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.7f * d
                p.color = if (dark) 0xff6bb5ff.toInt() else 0xff1e72ff.toInt()
                c.drawRoundRect(rect, r, r, p)
                p.style = Paint.Style.FILL
                textColor = if (dark) 0xffcfe6ff.toInt() else 0xff1565f5.toInt()
            } else {
                p.color = bg
                c.drawRoundRect(RectF(0f, 0f, sz.toFloat(), sz.toFloat()), r, r, p)
                val lum = luminance(bg)
                if (dark && lum < 0.25) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1f * d
                    p.color = 0x38ffffff
                    c.drawRoundRect(rect, r, r, p)
                    p.style = Paint.Style.FILL
                } else if (!dark && lum > 0.72) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1f * d
                    p.color = 0x18000000
                    c.drawRoundRect(rect, r, r, p)
                    p.style = Paint.Style.FILL
                }
                textColor = fgFor(bg)
            }

            p.color = textColor
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create("mipro-medium", Typeface.BOLD)
            if (sub.isNotEmpty()) {
                p.textSize = 18.5f * d
                val fm1 = p.fontMetrics
                c.drawText(main, sz / 2f, sz * 0.44f - (fm1.ascent + fm1.descent) / 2f, p)
                p.textSize = 10f * d
                val fm2 = p.fontMetrics
                c.drawText(sub, sz / 2f, sz * 0.75f - (fm2.ascent + fm2.descent) / 2f, p)
            } else {
                val sp = when {
                    main.length <= 2 && main.all { it.isDigit() } -> 22f
                    main.length <= 2 -> 17.5f
                    main.length == 3 -> 15.5f
                    else -> 13f
                }
                p.textSize = sp * d
                val fm = p.fontMetrics
                c.drawText(main, sz / 2f, sz / 2f - (fm.ascent + fm.descent) / 2f, p)
            }
            bmp
        }
    }

    /** Inline semantic rounded-rect pill (e.g. [2号线], [11号线内环], [102路], [D1口出站]). */
    private fun cachedPill(spec: PillSpec, dark: Boolean, d: Float): Bitmap {
        val key = "pill|${spec.text}|${spec.color}|${spec.isBus}|$dark"
        return cached(key) {
            val h = (18f * d).roundToInt().coerceAtLeast(20)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = 11f * d
            }
            val pad = 5.5f * d
            val w = (p.measureText(spec.text) + pad * 2f).roundToInt().coerceAtLeast(h)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = 5f * d
            val rect = RectF(0.7f * d, 0.7f * d, w - 0.7f * d, h - 0.7f * d)
            if (spec.isBus) {
                p.color = if (dark) withAlpha(spec.color, 0.32f) else 0xffe8f2ff.toInt()
                c.drawRoundRect(rect, r, r, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.15f * d
                p.color = if (dark) 0xff6bb5ff.toInt() else 0xff1e72ff.toInt()
                c.drawRoundRect(rect, r, r, p)
                p.style = Paint.Style.FILL
                p.color = if (dark) 0xffcfe6ff.toInt() else 0xff1565f5.toInt()
            } else {
                p.color = spec.color
                c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, p)
                p.color = fgFor(spec.color)
            }
            p.textAlign = Paint.Align.CENTER
            val fm = p.fontMetrics
            c.drawText(spec.text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, p)
            bmp
        }
    }

    /** 36dp brand-blue pill CTA button with mini navigation arrow. */
    private fun cachedActionButton(label: String, dark: Boolean, d: Float): Bitmap {
        val key = "cta|$label|$dark"
        return cached(key) {
            val h = (36f * d).roundToInt().coerceAtLeast(36)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = 12f * d
            }
            val iconSz = 12f * d
            val gap = 4f * d
            val pad = 11f * d
            val tw = p.measureText(label)
            val w = (pad * 2f + iconSz + gap + tw).roundToInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = h / 2f
            val rect = RectF(0.6f * d, 0.6f * d, w - 0.6f * d, h - 0.6f * d)
            p.color = if (dark) 0x382e7bff else 0xffebf3ff.toInt()
            c.drawRoundRect(rect, r, r, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1f * d
            p.color = if (dark) 0x594c96ff else 0x402e7bff
            c.drawRoundRect(rect, r, r, p)
            p.style = Paint.Style.FILL

            val fg = if (dark) 0xff80bcff.toInt() else 0xff1464f0.toInt()
            p.color = fg
            // Navigation arrow glyph
            c.save()
            c.translate(pad, (h - iconSz) / 2f)
            val s = iconSz / 16f
            c.scale(s, s)
            c.drawPath(Path().apply { moveTo(13.5f, 2.5f); lineTo(2.5f, 7.2f); lineTo(7.2f, 8.8f); lineTo(8.8f, 13.5f); close() }, p)
            c.restore()

            p.textAlign = Paint.Align.LEFT
            val fm = p.fontMetrics
            c.drawText(label, pad + iconSz + gap, h / 2f - (fm.ascent + fm.descent) / 2f, p)
            bmp
        }
    }

    /** Monochrome outline glyphs (clock, transfer door, bus, walker). */
    private fun cachedGlyph(glyph: Glyph, color: Int, d: Float): Bitmap {
        val key = "glyph|$glyph|$color"
        return cached(key) {
            val sz = (15f * d).roundToInt().coerceAtLeast(16)
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val s = sz / 18f
            c.scale(s, s)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = 1.55f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            when (glyph) {
                Glyph.CLOCK -> {
                    // Monochrome outline hourglass on the 18x18 grid (same stroke weight as DOOR/BUS).
                    c.drawLine(4.2f, 2.8f, 13.8f, 2.8f, stroke)
                    c.drawLine(4.2f, 15.2f, 13.8f, 15.2f, stroke)
                    c.drawPath(Path().apply {
                        moveTo(5.4f, 2.8f); lineTo(5.4f, 5.4f)
                        quadTo(5.4f, 7.6f, 9f, 9f)
                        quadTo(12.6f, 7.6f, 12.6f, 5.4f); lineTo(12.6f, 2.8f)
                        moveTo(5.4f, 15.2f); lineTo(5.4f, 12.6f)
                        quadTo(5.4f, 10.4f, 9f, 9f)
                        quadTo(12.6f, 10.4f, 12.6f, 12.6f); lineTo(12.6f, 15.2f)
                    }, stroke)
                    c.drawPath(Path().apply {
                        moveTo(7.2f, 14.1f); lineTo(9f, 12.2f); lineTo(10.8f, 14.1f); close()
                    }, fill)
                }
                Glyph.DOOR -> {
                    c.drawPath(Path().apply {
                        moveTo(3.5f, 6.5f); lineTo(14.5f, 6.5f)
                        moveTo(11.5f, 3.8f); lineTo(14.5f, 6.5f); lineTo(11.5f, 9.2f)
                        moveTo(14.5f, 11.5f); lineTo(3.5f, 11.5f)
                        moveTo(6.5f, 8.8f); lineTo(3.5f, 11.5f); lineTo(6.5f, 14.2f)
                    }, stroke)
                }
                Glyph.BUS -> {
                    c.drawRoundRect(RectF(3f, 3f, 15f, 13f), 2.5f, 2.5f, stroke)
                    c.drawLine(3f, 8.5f, 15f, 8.5f, stroke)
                    c.drawCircle(6f, 11f, 0.9f, fill)
                    c.drawCircle(12f, 11f, 0.9f, fill)
                    c.drawLine(5.5f, 13f, 5.5f, 15f, stroke)
                    c.drawLine(12.5f, 13f, 12.5f, 15f, stroke)
                }
                Glyph.WALK -> {
                    c.drawCircle(10f, 3.8f, 1.6f, fill)
                    c.drawLine(9.2f, 6.3f, 8.3f, 10.8f, stroke)
                    c.drawPath(Path().apply { moveTo(5.8f, 9.4f); lineTo(7.4f, 7.2f); lineTo(9.2f, 6.5f); lineTo(11.2f, 8.7f); lineTo(12.8f, 9.2f) }, stroke)
                    c.drawPath(Path().apply { moveTo(8.3f, 10.8f); lineTo(10.2f, 12.9f); lineTo(10.6f, 15.6f) }, stroke)
                    c.drawPath(Path().apply { moveTo(8.3f, 10.8f); lineTo(7.0f, 13.3f); lineTo(5.4f, 15.2f) }, stroke)
                }
                Glyph.NONE -> {}
            }
            bmp
        }
    }

    private fun cachedDivider(dark: Boolean): Bitmap = cached("div|$dark") {
        Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(if (dark) 0x1affffff else 0x1a0f172a)
        }
    }

    // ------------------------------------------------------------------ multi-segment track

    private fun drawTrack(track: TrackSpec, dark: Boolean, d: Float): Bitmap {
        val w = (328f * d).roundToInt().coerceAtLeast(320)
        val h = (52f * d).roundToInt().coerceAtLeast(52)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val segs = track.segments
        if (segs.isEmpty()) return bmp

        val padX = 2f * d
        val barTop = 21f * d
        val barH = 8f * d
        val barMidY = barTop + barH / 2f
        val barR = barH / 2f
        val gap = if (segs.size > 1) 6f * d else 0f
        val usableW = w - padX * 2f - gap * (segs.size - 1)

        val rawTotal = segs.sumOf { it.stops }.coerceAtLeast(1).toFloat()
        val minWeight = if (segs.size <= 2) 0.18f else 0.15f
        val weights = segs.map { max(minWeight, it.stops / rawTotal) }
        val weightSum = weights.sum()

        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var cursor = padX
        var accStops = 0f
        var thumbX = padX
        var activeSeg = segs.first()

        data class Placed(val seg: TrackSegment, val left: Float, val width: Float)
        val placed = ArrayList<Placed>(segs.size)

        for (i in segs.indices) {
            val seg = segs[i]
            val segW = (weights[i] / weightSum) * usableW
            val segDone = (track.doneStops - accStops).coerceIn(0f, seg.stops.toFloat())
            val ratio = segDone / seg.stops.toFloat()
            if (track.doneStops >= accStops && track.doneStops <= accStops + seg.stops) {
                thumbX = cursor + ratio * segW
                activeSeg = seg
            }

            // Unridden translucent slot
            val barRect = RectF(cursor, barTop, cursor + segW, barTop + barH)
            p.style = Paint.Style.FILL
            p.color = withAlpha(seg.color, if (dark) 0.24f else 0.16f)
            c.drawRoundRect(barRect, barR, barR, p)
            if (dark) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 0.8f * d
                p.color = withAlpha(seg.color, 0.42f)
                c.drawRoundRect(barRect, barR, barR, p)
                p.style = Paint.Style.FILL
            }

            // Ridden solid segment
            if (ratio > 0f) {
                val fillW = max(barH, segW * ratio).coerceAtMost(segW)
                p.color = seg.color
                c.drawRoundRect(RectF(cursor, barTop, cursor + fillW, barTop + barH), barR, barR, p)
            }

            placed.add(Placed(seg, cursor, segW))
            cursor += segW + gap
            accStops += seg.stops
        }

        // Transfer junction markers (highlight the active junction when track.atTransfer)
        var activeJunction = -1
        if (track.atTransfer && placed.size > 1) {
            var cum = 0f
            var bestDist = Float.MAX_VALUE
            for (i in 0 until placed.size - 1) {
                cum += placed[i].seg.stops
                val dist = abs(track.doneStops - cum)
                if (dist < bestDist) {
                    bestDist = dist
                    activeJunction = i
                }
            }
        }
        for (i in 0 until placed.size - 1) {
            val tx = placed[i].left + placed[i].width + gap / 2f
            if (track.atTransfer && i == activeJunction) {
                p.style = Paint.Style.FILL
                p.color = withAlpha(placed[i + 1].seg.color, 0.28f)
                c.drawCircle(tx, barMidY, 11.5f * d, p)
                drawTransferMarker(c, tx, barMidY, 8f * d, dark, d)
            } else {
                drawTransferMarker(c, tx, barMidY, 7.5f * d, dark, d)
            }
        }

        // End flag marker at far right
        drawEndFlag(c, w - padX - 8f * d, barMidY, 8f * d, dark, d)

        // Vehicle thumb (only when not standing at a transfer junction)
        if (!track.atTransfer) {
            val vehicleW = (if (activeSeg.isBus) 44f else 50f) * d
            val clampedX = thumbX.coerceIn(vehicleW / 2f + 2f * d, w - vehicleW / 2f - 18f * d)
            if (activeSeg.isBus) drawFlatBus(c, clampedX, 1f * d, activeSeg.color, d)
            else drawFlatMetro(c, clampedX, 1f * d, activeSeg.color, d)
        }

        // Segment-centered HSL contrast-adapted line-colored labels with collision-safe compaction
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("mipro-medium", Typeface.BOLD)
            textSize = 10.5f * d
            textAlign = Paint.Align.CENTER
        }
        val labelY = 44.5f * d
        for (pl in placed) {
            val full = "${pl.seg.shortName} (${pl.seg.stops}站)"
            val medium = "${pl.seg.shortName}·${pl.seg.stops}站"
            val tiny = "${pl.seg.stops}站"
            val maxW = pl.width - 2f * d
            val text = when {
                labelPaint.measureText(full) <= maxW -> full
                labelPaint.measureText(medium) <= maxW -> medium
                else -> tiny
            }
            val half = labelPaint.measureText(text) / 2f
            val cx = (pl.left + pl.width / 2f).coerceIn(padX + half, w - padX - half)
            labelPaint.color = readableLineText(pl.seg.color, dark)
            c.drawText(text, cx, labelY, labelPaint)
        }

        return bmp
    }

    private fun drawTransferMarker(c: Canvas, cx: Float, cy: Float, r: Float, dark: Boolean, d: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (dark) Color.WHITE else 0xff1e293b.toInt()
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.6f * d
        p.color = if (dark) 0xff14161b.toInt() else Color.WHITE
        c.drawCircle(cx, cy, r, p)
        p.strokeWidth = 1.3f * d
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = if (dark) 0xff14161b.toInt() else Color.WHITE
        val u = r / 8.5f
        c.drawPath(Path().apply {
            moveTo(cx - 3.2f * u, cy - 1.6f * u); lineTo(cx + 3.2f * u, cy - 1.6f * u)
            moveTo(cx + 1.2f * u, cy - 3.6f * u); lineTo(cx + 3.2f * u, cy - 1.6f * u); lineTo(cx + 1.2f * u, cy + 0.4f * u)
            moveTo(cx + 3.2f * u, cy + 1.8f * u); lineTo(cx - 3.2f * u, cy + 1.8f * u)
            moveTo(cx - 1.2f * u, cy - 0.2f * u); lineTo(cx - 3.2f * u, cy + 1.8f * u); lineTo(cx - 1.2f * u, cy + 3.8f * u)
        }, p)
    }

    private fun drawEndFlag(c: Canvas, cx: Float, cy: Float, r: Float, dark: Boolean, d: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (dark) 0xff343945.toInt() else 0xffe2e8f0.toInt()
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f * d
        p.color = if (dark) 0x48ffffff else 0x9994a3b8.toInt()
        c.drawCircle(cx, cy, r, p)
        val fg = if (dark) Color.WHITE else 0xff334155.toInt()
        p.color = fg
        p.strokeWidth = 1.1f * d
        p.strokeCap = Paint.Cap.ROUND
        val u = r / 8.5f
        c.drawLine(cx - 2.6f * u, cy + 4.2f * u, cx - 2.6f * u, cy - 4.2f * u, p)
        p.style = Paint.Style.FILL
        c.drawPath(Path().apply {
            moveTo(cx - 2.6f * u, cy - 3.8f * u)
            cubicTo(cx - 0.8f * u, cy - 4.6f * u, cx + 1f * u, cy - 3.2f * u, cx + 3.4f * u, cy - 4.0f * u)
            lineTo(cx + 3.4f * u, cy + 0.6f * u)
            cubicTo(cx + 1f * u, cy + 1.4f * u, cx - 0.8f * u, cy + 0f, cx - 2.6f * u, cy + 0.8f * u)
            close()
        }, p)
    }

    /** Clean modern flat streamlined bullet-nose metro (matching v6 preview). */
    private fun drawFlatMetro(c: Canvas, centerX: Float, topY: Float, lineColor: Int, d: Float) {
        val w = 50f * d
        val s = w / 64f
        c.save()
        c.translate(centerX - w / 2f, topY)
        c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Subtle rail bogie chassis
        p.color = 0xff475569.toInt()
        c.drawRoundRect(RectF(6f, 18.5f, 52f, 20.9f), 1.2f, 1.2f, p)
        p.color = 0xff334155.toInt()
        for (wx in floatArrayOf(13f, 19f, 40f, 46f)) c.drawCircle(wx, 21f, 1.5f, p)

        // Aerodynamic bullet-nose body
        val body = Path().apply {
            moveTo(5f, 4.5f)
            lineTo(42f, 4.5f)
            cubicTo(49.5f, 4.5f, 56f, 8.8f, 60.5f, 15.2f)
            cubicTo(61.4f, 16.5f, 60.6f, 18.8f, 58.6f, 18.8f)
            lineTo(5f, 18.8f)
            cubicTo(3.4f, 18.8f, 2.5f, 17.8f, 2.5f, 16.4f)
            lineTo(2.5f, 7f)
            cubicTo(2.5f, 5.6f, 3.5f, 4.5f, 5f, 4.5f)
            close()
        }
        p.color = 0xfff8fafc.toInt()
        c.drawPath(body, p)

        c.save()
        c.clipPath(body)
        p.color = lineColor
        c.drawRect(0f, 14.2f, 64f, 16.6f, p)
        p.color = 0xff1e293b.toInt()
        c.drawRoundRect(RectF(7f, 7.6f, 18.5f, 12f), 1.2f, 1.2f, p)
        c.drawRoundRect(RectF(21f, 7.6f, 32.5f, 12f), 1.2f, 1.2f, p)
        c.drawPath(Path().apply {
            moveTo(35.5f, 7.6f)
            lineTo(44.2f, 7.6f)
            cubicTo(48.4f, 7.6f, 51.8f, 9.4f, 54.4f, 12f)
            lineTo(35.5f, 12f)
            close()
        }, p)
        p.color = 0xffcbd5e1.toInt()
        p.strokeWidth = 0.9f
        c.drawLine(33.8f, 6.8f, 33.8f, 18.8f, p)
        c.drawRoundRect(RectF(55f, 16.9f, 58.5f, 18f), 0.55f, 0.55f, p)
        c.restore()

        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.8f
        p.color = 0x5294a3b8
        c.drawPath(body, p)
        c.restore()
    }

    /** Matching clean flat city bus icon. */
    private fun drawFlatBus(c: Canvas, centerX: Float, topY: Float, lineColor: Int, d: Float) {
        val w = 44f * d
        val s = w / 58f
        c.save()
        c.translate(centerX - w / 2f, topY + 0.5f * d)
        c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val body = RectF(3f, 3.5f, 54f, 18.7f)
        p.color = 0xfff8fafc.toInt()
        c.drawRoundRect(body, 3.2f, 3.2f, p)
        p.color = lineColor
        c.drawRect(3.2f, 14.2f, 53.8f, 16.4f, p)
        p.color = 0xff1e293b.toInt()
        c.drawRoundRect(RectF(6.5f, 6.8f, 17f, 12f), 1.1f, 1.1f, p)
        c.drawRoundRect(RectF(19.2f, 6.8f, 29.7f, 12f), 1.1f, 1.1f, p)
        c.drawRoundRect(RectF(32f, 6.8f, 42.5f, 12f), 1.1f, 1.1f, p)
        c.drawRoundRect(RectF(44.8f, 6.4f, 53.8f, 12f), 1.1f, 1.1f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.8f
        p.color = 0x5294a3b8
        c.drawRoundRect(body, 3.2f, 3.2f, p)
        p.style = Paint.Style.FILL
        for (wx in floatArrayOf(14.5f, 42.5f)) {
            p.color = 0xff334155.toInt()
            c.drawCircle(wx, 19.3f, 2.7f, p)
            p.color = 0xffcbd5e1.toInt()
            c.drawCircle(wx, 19.3f, 1.1f, p)
        }
        c.restore()
    }

    private fun withAlpha(color: Int, a: Float): Int =
        ((a * 255f).roundToInt().coerceIn(0, 255) shl 24) or (color and 0xffffff)

    private fun cached(key: String, draw: () -> Bitmap): Bitmap {
        cacheUsed = true
        cache.get(key)?.let { return it }
        return draw().also { cache.put(key, it) }
    }
}
