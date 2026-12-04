package com.os4.musiccover.transit

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Super Island card's pure helpers: line labels, copy, countdowns, contrast, visual
 * fingerprint, and showcase step coverage. Uses only synthetic station/line names. No
 * android.graphics here - android.jar is a stub on the JVM.
 */
class AmapTransitFocusTest {

    private fun leg(type: String, block: AmapTransitCard.Leg.() -> Unit = {}) =
        AmapTransitCard.Leg().apply { this.type = type; block() }

    // ------------------------------------------------------------------ labels

    @Test
    fun shortLineChipFollowsUnifiedRule() {
        assertEquals("2", AmapTransitFocus.shortLineChip("2号线", false))
        assertEquals("18", AmapTransitFocus.shortLineChip("地铁18号线", false))
        assertEquals("11内环", AmapTransitFocus.shortLineChip("11号线内环", false))
        assertEquals("11外环", AmapTransitFocus.shortLineChip("11号线外环", false))
        assertEquals("城际", AmapTransitFocus.shortLineChip("城际线", false))
        assertEquals("APM", AmapTransitFocus.shortLineChip("APM线", false))
        assertEquals("102", AmapTransitFocus.shortLineChip("102路", true))
        assertEquals("208", AmapTransitFocus.shortLineChip("208路", true))
    }

    @Test
    fun loopBadgeSplitsIntoTwoLines() {
        assertEquals("11" to "内环", AmapTransitFocus.splitLoopBadge("11内环"))
        assertEquals("2" to "", AmapTransitFocus.splitLoopBadge("2"))
    }

    @Test
    fun stationWithPortAppendsEntranceOnce() {
        assertEquals("青松站(C口)", AmapTransitFocus.stationWithPort("青松站", "C口"))
        assertEquals("南门(C2口)", AmapTransitFocus.stationWithPort("南门", "(C2口)"))
        assertEquals("青松站(C口)", AmapTransitFocus.stationWithPort("青松站(C口)", "C口"))
        assertEquals("人民公园", AmapTransitFocus.stationWithPort("人民公园", ""))
    }

    @Test
    fun stationWithPortCompactTrimsAlphaPortSuffix() {
        assertEquals("南门·C2", AmapTransitFocus.stationWithPortCompact("南门", "C2口"))
        assertEquals("市民中心·D1", AmapTransitFocus.stationWithPortCompact("市民中心", "D1口"))
        assertEquals("青松站·C", AmapTransitFocus.stationWithPortCompact("青松站", "C口"))
        assertEquals("青松站·C", AmapTransitFocus.stationWithPortCompact("青松站(C口)", "C口"))
        assertEquals("青松站·北口", AmapTransitFocus.stationWithPortCompact("青松站", "北口"))
        assertEquals("南门·1号口", AmapTransitFocus.stationWithPortCompact("南门", "1号口"))
        assertEquals("人民公园", AmapTransitFocus.stationWithPortCompact("人民公园", ""))
    }

    @Test
    fun pillDirectionAdaptsPrefixByLength() {
        assertEquals("中心客运站", AmapTransitFocus.pillDirection("往中心客运站"))
        assertEquals("往西湖公园", AmapTransitFocus.pillDirection("往西湖公园"))
        assertEquals("往滨海湾", AmapTransitFocus.pillDirection("往滨海湾"))
    }

    @Test
    fun balancedPillLeftMatchesVisualWidth() {
        assertEquals("请出站", AmapTransitFocus.balancedPillLeft("2", "南门·C2", "请出站", "到站出站"))
        assertEquals("到站出站", AmapTransitFocus.balancedPillLeft("2", "市民中心·D1", "请出站", "到站出站"))
        assertEquals("请出站", AmapTransitFocus.balancedPillLeft("11内环", "市民中心·D1", "请出站", "到站出站"))

        assertEquals("请换乘", AmapTransitFocus.balancedPillLeft("2", "南门·C2", "请换乘", "换乘进站"))
        assertEquals("请换乘", AmapTransitFocus.balancedPillLeft("2", "往市民中心", "请换乘", "前往换乘"))
        assertEquals("前往换乘", AmapTransitFocus.balancedPillLeft("2", "往中心客运站", "请换乘", "前往换乘"))

        assertEquals("已到站", AmapTransitFocus.balancedPillLeft("2", "高铁南站", "已到站", "到站下车"))
        assertEquals("到站下车", AmapTransitFocus.balancedPillLeft("2", "国家会展中心", "已到站", "到站下车"))
    }

    // ------------------------------------------------------------------ copy

    @Test
    fun walkCopyUsesMiddleDot() {
        assertEquals("步行 600米 · 约10分钟", AmapTransitFocus.formatWalk(600, 565, "步行"))
        assertEquals("步行 1.2公里 · 约20分钟", AmapTransitFocus.formatWalk(1200, 1200, "步行"))
        assertEquals("站外步行 65米 · 约2分钟", AmapTransitFocus.formatWalk(65, 81, "站外步行"))
        assertEquals("331米 · 约6分钟", AmapTransitFocus.formatWalk(331, 340))
        assertEquals("", AmapTransitFocus.formatWalk(0, 0, "步行"))
    }

    @Test
    fun etaComesFromAmapRemainMessage() {
        assertEquals("09:42到达", AmapTransitFocus.extractEta("42分钟·09:42到达", -1))
        assertEquals("", AmapTransitFocus.extractEta("", -1))
    }

    @Test
    fun doorTipKeepsRawDoorText() {
        assertEquals("31站台门", AmapTransitFocus.cleanDoorTip("换乘便捷：31站台门"))
        assertEquals("3,16,26站台门", AmapTransitFocus.cleanDoorTip("换乘便捷：3，16，26站台门"))
        assertEquals("", AmapTransitFocus.cleanDoorTip(""))
    }

    @Test
    fun intervalIsCompacted() {
        assertEquals("约20分/趟", AmapTransitFocus.cleanInterval("首站发车约20分钟/趟", true))
        assertEquals("约20分钟/趟", AmapTransitFocus.cleanInterval("首站发车约20分钟/趟", false))
    }

    // ------------------------------------------------------------------ countdowns

    @Test
    fun subwayLiveCountdownDropsVerbosePrefix() {
        val l = leg(AmapTransitCard.SUBWAY) {
            realtime.add(AmapTransitCard.Realtime().apply { mainTitle = "列车预计 3 分钟进站" })
        }
        val cd = AmapTransitFocus.countdownFor(l)
        assertEquals("3分钟", cd.text1)
        assertEquals(AmapTransitFocus.Glyph.CLOCK, cd.icon1)
        assertFalse(cd.warn1)
    }

    @Test
    fun busLiveCountdownShowsStopsAway() {
        val l = leg(AmapTransitCard.BUS) {
            realtime.add(AmapTransitCard.Realtime().apply { mainTitle = "3分钟"; orderTip = "2站" })
        }
        val cd = AmapTransitFocus.countdownFor(l)
        assertEquals("3分钟", cd.text1)
        assertEquals("距2站", cd.text2)
        assertEquals(AmapTransitFocus.Glyph.BUS, cd.icon2)
    }

    @Test
    fun busWithoutRealtimeFallsBackWithoutYuji() {
        val l = leg(AmapTransitCard.BUS) { busWaitTime = "420"; intervalDesc = "首站发车约20分钟/趟" }
        val cd = AmapTransitFocus.countdownFor(l, compact = true)
        assertEquals("7分钟", cd.text1)
        assertEquals("约20分/趟", cd.text2)
        assertFalse(cd.text1.contains("预计"))
    }

    @Test
    fun countdownIgnoresNumericStatusCode() {
        val l = leg(AmapTransitCard.BUS) {
            busWaitTime = "420"
            realtime.add(AmapTransitCard.Realtime().apply { mainTitle = "400" })
        }
        val cd = AmapTransitFocus.countdownFor(l)
        assertEquals("7分钟", cd.text1)
    }

    @Test
    fun offHoursIsAWarning() {
        val l = leg(AmapTransitCard.SUBWAY) { busTimeTag = "2"; busServiceDesc = "不在运营时间内，青松站06:20发车" }
        val cd = AmapTransitFocus.countdownFor(l)
        assertTrue(cd.warn1)
        assertEquals("已停运(首06:20)", cd.text1)
        assertEquals("已停运 · 首06:20", AmapTransitFocus.countdownFor(l, compact = true).text1)
    }

    // ------------------------------------------------------------------ contrast

    private fun channelLum(c: Int) = AmapTransitFocus.luminance(c)

    @Test
    fun foregroundFollowsLuminance() {
        assertEquals(0xff14161a.toInt(), AmapTransitFocus.fgFor(0xfff9be58.toInt()))
        assertEquals(0xffffffff.toInt(), AmapTransitFocus.fgFor(0xff0065b3.toInt()))
    }

    @Test
    fun trackLabelsAreLiftedOnDarkAndDeepenedOnLight() {
        val blue = 0xff0065b3.toInt()
        val yellow = 0xfff9be58.toInt()
        assertTrue(channelLum(AmapTransitFocus.readableLineText(blue, true)) > channelLum(blue))
        assertTrue(channelLum(AmapTransitFocus.readableLineText(yellow, false)) < channelLum(yellow))
    }

    // ------------------------------------------------------------------ fingerprint

    private fun riding(done: Float) = AmapTransitFocus.Model(
        pillLeftChip = "2", pillLeftText = "下一站", pillRightText = "金融城",
        iconMain = "2", prefix = "下一站", title = "金融城", contentPre = "4站后 高铁南站下车",
        track = AmapTransitFocus.TrackSpec(listOf(
            AmapTransitFocus.TrackSegment("102路", AmapTransitFocus.BUS_COLOR, 6, true),
            AmapTransitFocus.TrackSegment("2号线", 0xff0065b3.toInt(), 5, false)), done, false))

    @Test
    fun gpsJitterDoesNotChangeFingerprint() {
        assertEquals(riding(7.40f).fingerprint(), riding(7.43f).fingerprint())
    }

    @Test
    fun realProgressChangesFingerprint() {
        assertNotEquals(riding(7.4f).fingerprint(), riding(8.4f).fingerprint())
        assertNotEquals(riding(7.4f).fingerprint(), riding(7.4f).copy(title = "会展中心").fingerprint())
    }

    // ------------------------------------------------------------------ showcase steps

    @Test
    fun allShowcaseStepsBuildValidModels() {
        val steps = AmapTransitShowcase.steps
        assertEquals(16, steps.size)
        val models = steps.map { step ->
            val trip = AmapTransitCard.Trip.parse(JSONObject(step.entity))
            val card = AmapTransitCard.of(trip)
            assertNotNull("Card null for ${step.label}", card)
            val model = AmapTransitFocus.modelOf(trip, card!!)
            assertNotNull("Model null for ${step.label}", model)
            assertTrue("Empty title for ${step.label}", model!!.title.isNotEmpty())
            assertTrue("Empty pillRightText for ${step.label}", model.pillRightText.isNotEmpty())
            model
        }

        // Step 3 (index 2): cruise mode changes only collapsed capsule to N站后
        val rideTrip = AmapTransitCard.Trip.parse(JSONObject(steps[2].entity))
        val rideCard = AmapTransitCard.of(rideTrip)!!
        val normalRide = models[2]
        assertEquals("下一站", normalRide.pillLeftText)
        assertEquals(normalRide.title, normalRide.pillRightText)
        val cruiseRide = AmapTransitFocus.modelOf(rideTrip, rideCard, cruisePill = true)!!
        assertEquals("5站后", cruiseRide.pillLeftText)
        assertEquals("中心客运站", cruiseRide.pillRightText)
        assertEquals("下一站", cruiseRide.prefix)
        assertEquals(normalRide.title, cruiseRide.title)

        // Step 4 (index 3): 1 stop left before out-of-station bus->subway transfer (not yet arrived)
        val nearOutTransfer = models[3]
        assertEquals("即将换乘", nearOutTransfer.pillLeftText)
        assertEquals(AmapTransitFocus.Glyph.WALK, nearOutTransfer.contentIcon)
        assertEquals("步行 65米至", nearOutTransfer.contentPre)
        assertEquals("2号线", nearOutTransfer.contentPill?.text)
        assertEquals("南门(C2口)", nearOutTransfer.contentPost)

        // Step 5 (index 4): out-of-station bus->subway transfer (arrived)
        val outTransfer = models[4]
        assertEquals("请换乘", outTransfer.pillLeftText)
        assertEquals("南门·C2", outTransfer.pillRightText)
        assertEquals("南门(C2口)", outTransfer.title)
        assertEquals("步行导航", outTransfer.actionButton)
        assertEquals("", outTransfer.eta)

        // Step 7 (index 6): 1 stop before alighting renders plain exit text without accent pill
        val nearExit = models[6]
        assertEquals("即将下车", nearExit.pillLeftText)
        assertNull(nearExit.contentPill)

        // Step 8 (index 7): Arrival without exit walk shows balanced 到站 pill
        val arrivalNoWalk = models[7]
        assertEquals("已到站", arrivalNoWalk.pillLeftText)

        // Step 9 (index 8): walk to subway station uses compact pill and formal expanded title
        val walkToSubway = models[8]
        assertEquals("青松站·C", walkToSubway.pillRightText)
        assertEquals("青松站(C口)", walkToSubway.title)

        // Step 12 (index 11): in-station subway->subway transfer (arrived) balances left & right
        val inTransfer = models[11]
        assertEquals("请换乘", inTransfer.pillLeftText)
        assertEquals("往市民中心", inTransfer.pillRightText)

        // Step 13 (index 12): Arrival/exit card keeps line badge, removes exit accent pill, uses Plan A formatting
        val arrivalExit = models[12]
        assertEquals("步行导航", arrivalExit.actionButton)
        assertEquals("2", arrivalExit.pillLeftChip)
        assertEquals("到站出站", arrivalExit.pillLeftText)
        assertEquals("市民中心·D1", arrivalExit.pillRightText)
        assertEquals("出站", arrivalExit.prefix)
        assertEquals("市民中心(D1口)", arrivalExit.title)
        assertNull(arrivalExit.titlePill)

        // Step 2, 10, 14: waiting capsule toggle (countdown vs 开往 direction)
        fun modelAt(idx: Int): AmapTransitFocus.Model {
            val trip = AmapTransitCard.Trip.parse(JSONObject(steps[idx].entity))
            return AmapTransitFocus.modelOf(trip, AmapTransitCard.of(trip)!!)!!
        }
        AmapTransitFocus.waitCountdownInPill = true
        try {
            assertEquals("102", modelAt(1).pillLeftChip)
            assertEquals("7分钟", modelAt(1).pillLeftText)
            assertEquals("中心客运站", modelAt(1).pillRightText)
            assertEquals("3分钟", modelAt(9).pillLeftText)
            assertEquals("往西湖公园", modelAt(9).pillRightText)
            assertEquals("已停运", modelAt(13).pillLeftText)
            assertEquals("往滨海湾", modelAt(13).pillRightText)

            AmapTransitFocus.waitCountdownInPill = false
            assertEquals("开往", modelAt(1).pillLeftText)
            assertEquals("中心客运站", modelAt(1).pillRightText)
            assertEquals("开往", modelAt(9).pillLeftText)
            assertEquals("西湖公园", modelAt(9).pillRightText)
            assertEquals("已停运", modelAt(13).pillLeftText)
            assertEquals("往滨海湾", modelAt(13).pillRightText)
        } finally {
            AmapTransitFocus.waitCountdownInPill = true
        }
    }
}
