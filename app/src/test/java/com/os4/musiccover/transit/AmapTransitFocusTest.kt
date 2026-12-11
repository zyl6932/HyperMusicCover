package com.os4.musiccover.transit

import org.json.JSONArray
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
    fun walkDistanceQuantizesWithoutJitter() {
        assertEquals(0, AmapTransitFocus.quantizeWalkDistance(0))
        assertEquals(35, AmapTransitFocus.quantizeWalkDistance(34))
        assertEquals(40, AmapTransitFocus.quantizeWalkDistance(42))
        assertEquals(420, AmapTransitFocus.quantizeWalkDistance(423))
        assertEquals(430, AmapTransitFocus.quantizeWalkDistance(426))
    }

    @Test
    fun directionUsesUnifiedWangPrefix() {
        assertEquals("往西湖", AmapTransitFocus.formatDirection("西湖方向"))
        assertEquals("往花城", AmapTransitFocus.formatDirection("往花城方向"))
        assertEquals("往体育中心", AmapTransitFocus.formatDirection("往体育中心"))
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
        assertEquals(AmapTransitFocus.Glyph.NONE, cd.icon1)
        assertFalse(cd.warn1)
    }

    @Test
    fun busLiveCountdownShowsStopsAwayWithoutMiniIcons() {
        val l = leg(AmapTransitCard.BUS) {
            realtime.add(AmapTransitCard.Realtime().apply { mainTitle = "3分钟"; orderTip = "2站" })
        }
        val cd = AmapTransitFocus.countdownFor(l)
        assertEquals("3分钟", cd.text1)
        assertEquals("距2站", cd.text2)
        assertEquals(AmapTransitFocus.Glyph.NONE, cd.icon1)
        assertEquals(AmapTransitFocus.Glyph.NONE, cd.icon2)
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
        assertEquals(12, steps.size)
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

        // Step 01 (index 0): silent walk to subway station hides ETA (mutually exclusive with CTA)
        val walkToSubway = models[0]
        assertEquals("青松站·A", walkToSubway.pillRightText)
        assertEquals("青松站(A口)", walkToSubway.title)
        assertEquals("步行导航", walkToSubway.actionButton)
        assertEquals("", walkToSubway.eta)

        // Step 05 (index 4): multi-alt bus waiting shows fastest in card and 2nd in footer
        val multiAlt = models[4]
        assertEquals("886", multiAlt.pillLeftChip)
        assertEquals("2分钟", multiAlt.subText1)
        assertEquals("距1站", multiAlt.subText2)
        assertEquals("45", multiAlt.footerPill?.text)
        assertEquals("往花城", multiAlt.footerDir)

        // Step 06 (index 5): riding capsule uses vehicle circle icon, cruise switches to N站后
        val rideTrip = AmapTransitCard.Trip.parse(JSONObject(steps[5].entity))
        val rideCard = AmapTransitCard.of(rideTrip)!!
        val normalRide = models[5]
        assertEquals(AmapTransitFocus.PillIconKind.BUS, normalRide.pillIconKind)
        assertEquals(AmapTransitFocus.BUS_COLOR, normalRide.pillIconColor)
        assertEquals("下一站", normalRide.pillLeftText)
        assertEquals(normalRide.title, normalRide.pillRightText)
        val cruiseRide = AmapTransitFocus.modelOf(rideTrip, rideCard, cruisePill = true)!!
        assertEquals("5站后", cruiseRide.pillLeftText)
        assertEquals("中心客运站", cruiseRide.pillRightText)
        assertEquals("下一站", cruiseRide.prefix)
        assertEquals(normalRide.title, cruiseRide.title)

        // Step 07 (index 6): 1 stop left before out-of-station bus->subway transfer (not yet arrived)
        val nearOutTransfer = models[6]
        assertEquals("即将换乘", nearOutTransfer.pillLeftText)
        assertEquals(AmapTransitFocus.Glyph.NONE, nearOutTransfer.contentIcon)
        assertEquals("步行 65米 至", nearOutTransfer.contentPre)
        assertEquals("2号线", nearOutTransfer.contentPill?.text)
        assertEquals("南门(C2口)", nearOutTransfer.contentPost)

        // Step 08 (index 7): 1 stop before alighting renders plain exit text & closed port warning
        val nearExit = models[7]
        assertEquals("即将下车", nearExit.pillLeftText)
        assertNull(nearExit.contentPill)
        assertTrue(nearExit.subWarn1)
        assertEquals("B口电梯维护中", nearExit.subText1)

        // Step 09a (index 8): out-of-station bus->subway transfer (arrived) uses unified 请换乘
        val outTransfer = models[8]
        assertEquals("请换乘", outTransfer.pillLeftText)
        assertEquals("请换乘", outTransfer.prefix)
        assertEquals("南门·C2", outTransfer.pillRightText)
        assertEquals("南门(C2口)", outTransfer.title)
        assertEquals("步行导航", outTransfer.actionButton)
        assertEquals("", outTransfer.eta)

        // Step 09b (index 9): in-station subway->subway transfer (arrived) uses unified 请换乘
        val inTransfer = models[9]
        assertEquals("请换乘", inTransfer.pillLeftText)
        assertEquals("请换乘", inTransfer.prefix)
        assertEquals("往市民中心", inTransfer.pillRightText)

        // Step 10 (index 10): Arrival/exit card uses blue EXIT circle icon & hides ETA beside CTA
        val arrivalExit = models[10]
        assertEquals("步行导航", arrivalExit.actionButton)
        assertEquals(AmapTransitFocus.PillIconKind.EXIT, arrivalExit.pillIconKind)
        assertEquals(AmapTransitFocus.BadgeKind.EXIT, arrivalExit.badgeKind)
        assertEquals("请出站", arrivalExit.pillLeftText)
        assertEquals("市民中心·D1", arrivalExit.pillRightText)
        assertEquals("请出站", arrivalExit.prefix)
        assertEquals("市民中心(D1口)", arrivalExit.title)
        assertEquals("", arrivalExit.eta)
        assertNull(arrivalExit.titlePill)

        // Step 11a (index 11): final destination flag
        val finalArrival = models[11]
        assertEquals(AmapTransitFocus.BadgeKind.FLAG, finalArrival.badgeKind)
        assertEquals("已到达", finalArrival.pillLeftText)
        assertEquals("市图书馆", finalArrival.title)

        // Step 03, 04a, 04b (indices 1, 2, 3): waiting capsule toggle (countdown vs 往 direction)
        fun modelAt(idx: Int): AmapTransitFocus.Model {
            val trip = AmapTransitCard.Trip.parse(JSONObject(steps[idx].entity))
            return AmapTransitFocus.modelOf(trip, AmapTransitCard.of(trip)!!)!!
        }
        AmapTransitFocus.waitCountdownInPill = true
        try {
            assertEquals("3分钟", modelAt(1).pillLeftText)
            assertEquals("往西湖公园", modelAt(1).pillRightText)
            assertEquals("102", modelAt(2).pillLeftChip)
            assertEquals("7分钟", modelAt(2).pillLeftText)
            assertEquals("中心客运站", modelAt(2).pillRightText)
            assertEquals("已停运", modelAt(3).pillLeftText)
            assertEquals("往滨海湾", modelAt(3).pillRightText)

            AmapTransitFocus.waitCountdownInPill = false
            assertEquals("往", modelAt(1).pillLeftText)
            assertEquals("西湖公园", modelAt(1).pillRightText)
            assertEquals("往", modelAt(2).pillLeftText)
            assertEquals("中心客运站", modelAt(2).pillRightText)
            assertEquals("已停运", modelAt(3).pillLeftText)
            assertEquals("往滨海湾", modelAt(3).pillRightText)
        } finally {
            AmapTransitFocus.waitCountdownInPill = true
        }
    }

    @Test
    fun exitParserRejectsDirectionTags() {
        fun cardWith(vararg items: String): JSONObject = JSONObject().put("titleItems",
            JSONArray().apply { items.forEach { put(JSONObject().put("text", it)) } })

        assertEquals("", AmapTransitEntity.exit(cardWith("下一站", "青松站", "(西湖方向)", "换乘")))
        assertEquals("", AmapTransitEntity.exit(cardWith("1站", "后", "(内环)")))
        assertEquals("D1口", AmapTransitEntity.exit(cardWith("1站", "后", "·", "市民中心", "(D1口)", "出站")))
        assertEquals("东北口", AmapTransitEntity.exit(cardWith("市民中心", "(东北口)", "出站")))
        assertEquals("", AmapTransitFocus.cleanExit("西湖方向"))
        assertEquals("D1口", AmapTransitFocus.cleanExit("(D1口)"))
    }

    @Test
    fun earlyProgressOnMultiStopLegDoesNotShowSoonAlight() {
        val tripJson = JSONObject(AmapTransitShowcase.steps[7].entity).apply {
            put("status", AmapTransitCard.NEXT_DESTINATION)
            put("exitName", "西湖方向")
            put("legPercent", 0.06)
            getJSONArray("naviInfo").getJSONObject(3).put("remainStations", 1)
        }
        val trip = AmapTransitCard.Trip.parse(tripJson)
        val card = AmapTransitCard.of(trip)!!
        val model = AmapTransitFocus.modelOf(trip, card)!!
        assertNotEquals("即将下车", model.prefix)
        assertFalse(model.contentPre.contains("西湖方向"))
        assertFalse(model.contentPre.contains("出站"))
    }

    @Test
    fun subwayStopCountPrefersCardSentenceOverOffByOneRemainStations() {
        assertEquals(2, AmapTransitMilestones.resolveRemain(
            bus = false, total = 3, cardCount = 1, liveCount = -1,
            said = 2, named = 2, pct = 0.60, believed = true, alreadyCounted = true))
        assertEquals(1, AmapTransitMilestones.resolveRemain(
            bus = false, total = 3, cardCount = 1, liveCount = 1,
            said = 1, named = 1, pct = 0.72, believed = true, alreadyCounted = true))
        assertEquals(0, AmapTransitMilestones.resolveRemain(
            bus = false, total = 3, cardCount = 0, liveCount = 0,
            said = -1, named = -1, pct = 0.98, believed = true, alreadyCounted = true))
        assertEquals(3, AmapTransitMilestones.resolveRemain(
            bus = false, total = 3, cardCount = 1, liveCount = -1,
            said = -1, named = 3, pct = 0.05, believed = true, alreadyCounted = true))
        assertEquals(2, AmapTransitMilestones.resolveRemain(
            bus = true, total = 5, cardCount = 1, liveCount = 2,
            said = 2, named = 2, pct = 0.60, believed = true, alreadyCounted = true))
    }

    @Test
    fun multiAltBusWaitingShowsFastestAndSecondInFooter() {
        val tripJson = JSONObject(AmapTransitShowcase.steps[4].entity).apply {
            val seg = getJSONArray("naviInfo").getJSONObject(1)
            seg.put("alternatives", JSONArray().apply {
                put(JSONObject().put("lineName", "886路").put("lineDirection", "花城方向")
                    .put("realtimeMain", "2分钟").put("realtimeOrder", "1站"))
                put(JSONObject().put("lineName", "45路").put("lineDirection", "花城方向")
                    .put("realtimeMain", "5分钟").put("realtimeOrder", "3站"))
            })
        }
        val trip = AmapTransitCard.Trip.parse(tripJson)
        val model = AmapTransitFocus.modelOf(trip, AmapTransitCard.of(trip)!!)!!
        assertEquals("886", model.pillLeftChip)
        assertEquals("2分钟", model.subText1)
        assertEquals("距1站", model.subText2)
        assertEquals("45", model.footerPill?.text)
        assertEquals("往花城", model.footerDir)
        assertEquals("5分钟", model.footerCountdown?.text1)
        assertEquals("距3站", model.footerCountdown?.text2)
    }

    @Test
    fun walkNaviFinalAndOffRouteBuildCustomModels() {
        val walkNaviJson = JSONObject(AmapTransitShowcase.steps[0].entity).apply {
            put("walkNavi", JSONObject().apply {
                put("first_desc", "97米后左转")
                put("second_desc", "进入青松路")
                put("remain_length", 97)
                put("route_remain_dist", 420)
                put("route_remain_time", 360)
                put("gpsSignalStatus", 1)
                put("icon", 2)
                put("eta_desc", "21:18")
            })
        }
        val wnTrip = AmapTransitCard.Trip.parse(walkNaviJson)
        val wnModel = AmapTransitFocus.modelOf(wnTrip, AmapTransitCard.of(wnTrip)!!)!!
        assertEquals(AmapTransitFocus.BadgeKind.TURN, wnModel.badgeKind)
        assertEquals("97米后", wnModel.prefix)
        assertEquals("左转", wnModel.title)
        assertEquals("21:18到达", wnModel.eta)

        val finalJson = JSONObject(AmapTransitShowcase.steps[7].entity).apply {
            put("status", AmapTransitCard.ARRIVE_FINAL_DESTINATION)
            put("destStation", "市图书馆")
            put("totalDuration", 2100.0)
        }
        val finalTrip = AmapTransitCard.Trip.parse(finalJson)
        val finalModel = AmapTransitFocus.modelOf(finalTrip, AmapTransitCard.of(finalTrip)!!)!!
        assertEquals(AmapTransitFocus.BadgeKind.FLAG, finalModel.badgeKind)
        assertEquals("已到达", finalModel.pillLeftText)
        assertEquals("市图书馆", finalModel.title)

        val offJson = JSONObject(AmapTransitShowcase.steps[5].entity).apply {
            put("offRoute", true)
        }
        val offTrip = AmapTransitCard.Trip.parse(offJson)
        val offModel = AmapTransitFocus.modelOf(offTrip, AmapTransitCard.of(offTrip)!!)!!
        assertEquals(AmapTransitFocus.BadgeKind.ALERT, offModel.badgeKind)
        assertTrue(offModel.contentDanger)
    }

    @Test
    fun arrivalWithoutExitWalkOmitsDuplicateStatusText() {
        val base = JSONObject(AmapTransitShowcase.steps[7].entity).apply {
            put("status", "7")
            put("exitName", "")
            put("endFootLength", "0")
            put("endFootDuration", "0")
        }
        val withDoor = AmapTransitCard.Trip.parse(base)
        val m1 = AmapTransitFocus.modelOf(withDoor, AmapTransitCard.of(withDoor)!!)!!
        assertEquals("已到站", m1.prefix)
        assertEquals("右侧开门", m1.contentPre)

        base.getJSONArray("naviInfo").getJSONObject(3).getJSONObject("off_station").put("openDirection", "")
        val noDoor = AmapTransitCard.Trip.parse(base)
        val m2 = AmapTransitFocus.modelOf(noDoor, AmapTransitCard.of(noDoor)!!)!!
        assertEquals("已到站", m2.prefix)
        assertEquals("请准备下车", m2.contentPre)
    }

    @Test
    fun milestonesRespectNativeTipTypeWithoutDeadDwell() {
        val ms = AmapTransitMilestones()
        ms.moveTo(1, 3, 1000L, { false }, { true })
        ms.observe(4, 5, "公园前", 1000L)
        assertEquals(AmapTransitCard.ARRIVE_COMMON_STATION,
            ms.rideStatus(4, last = false, over = false, named = true, now = 2000L, tipType = 4).status)
        assertEquals(AmapTransitCard.NEXT_STATION,
            ms.rideStatus(4, last = false, over = false, named = true, now = 3000L, tipType = 16).status)
    }

    @Test
    fun nearAlightingFiltersNormalPortStatus() {
        assertTrue(AmapTransitFocus.isNormalPortStatus("正常"))
        assertTrue(AmapTransitFocus.isNormalPortStatus("开放"))
        assertTrue(AmapTransitFocus.isNormalPortStatus("正常开放"))
        assertTrue(AmapTransitFocus.isNormalPortStatus("通行正常"))
        assertFalse(AmapTransitFocus.isNormalPortStatus("只出不进"))
        assertFalse(AmapTransitFocus.isNormalPortStatus("B口电梯维护中"))

        val base = JSONObject(AmapTransitShowcase.steps[7].entity).apply {
            val navi = getJSONArray("naviInfo")
            for (i in 0 until navi.length()) {
                val ports = navi.getJSONObject(i).optJSONObject("off_station")?.optJSONArray("port_list") ?: continue
                for (j in 0 until ports.length()) {
                    ports.getJSONObject(j).put("status", 1).put("statusDesc", "正常")
                }
            }
        }
        val trip = AmapTransitCard.Trip.parse(base)
        val model = AmapTransitFocus.modelOf(trip, AmapTransitCard.of(trip)!!)!!
        assertEquals("", model.subText1)
        assertFalse(model.subWarn1)
    }

    @Test
    fun inStationTransferArrivingDoesNotReboundToStaticDistance() {
        val base = JSONObject(AmapTransitShowcase.steps[9].entity).apply {
            put("groupRemainDistance", 0)
            put("groupRemainDist", 0)
        }
        val trip = AmapTransitCard.Trip.parse(base)
        val card = AmapTransitCard.of(trip)!!
        val model = AmapTransitFocus.modelOf(trip, card, transferArriving = true)!!
        assertEquals("站内换乘 · 即将到达", model.subText1)
    }

    @Test
    fun longTitleCompactEtaDropsWholeArrivalSuffix() {
        assertEquals("13:42", AmapTransitFocus.compactEtaIfNeeded("13:42到达", 12))
        assertEquals("13:42到达", AmapTransitFocus.compactEtaIfNeeded("13:42到达", 8))
    }

    @Test
    fun inStationTransferCapsuleKeepsWangPrefixForLongDirection() {
        val base = JSONObject(AmapTransitShowcase.steps[9].entity).apply {
            val navi = getJSONArray("naviInfo")
            for (i in 0 until navi.length()) {
                val seg = navi.getJSONObject(i)
                if (seg.has("lineDirection")) seg.put("lineDirection", "机场北(T2)")
            }
        }
        val trip = AmapTransitCard.Trip.parse(base)
        val model = AmapTransitFocus.modelOf(trip, AmapTransitCard.of(trip)!!)!!
        assertEquals("往机场北(T2)", model.pillRightText)
    }

    @Test
    fun busLineNamesUseTieredSimplification() {
        assertEquals("B7路快线", AmapTransitFocus.shortLineChip("B7路快线", true))
        assertEquals("B7" to "快线", AmapTransitFocus.splitLineBadge("B7路快线", true))
        assertEquals("B7快", AmapTransitFocus.capsuleChipLabel("B7路快线", true))

        assertEquals("123" to "支线", AmapTransitFocus.splitLineBadge("123支线", true))
        assertEquals("123支", AmapTransitFocus.capsuleChipLabel("123支线", true))

        assertEquals("88" to "专线", AmapTransitFocus.splitLineBadge("88路专线", true))
        assertEquals("88专", AmapTransitFocus.capsuleChipLabel("88路专线", true))
    }

    @Test
    fun shortTransferDistanceUsesSameOrNearbyCopy() {
        val inSt = JSONObject(AmapTransitShowcase.steps[9].entity).apply {
            put("groupRemainDistance", 0)
            put("groupRemainDist", 0)
            val navi = getJSONArray("naviInfo")
            for (i in 0 until navi.length()) {
                navi.getJSONObject(i).put("transferWalkLength", "1")
            }
        }
        val inTrip = AmapTransitCard.Trip.parse(inSt)
        val inModel = AmapTransitFocus.modelOf(inTrip, AmapTransitCard.of(inTrip)!!)!!
        assertEquals("同站换乘", inModel.subText1)

        val outSt = JSONObject(AmapTransitShowcase.steps[8].entity).apply {
            put("groupRemainDistance", 0)
            put("groupRemainDist", 0)
            val navi = getJSONArray("naviInfo")
            for (i in 0 until navi.length()) {
                navi.getJSONObject(i).put("transferWalkLength", "12")
            }
        }
        val outTrip = AmapTransitCard.Trip.parse(outSt)
        val outModel = AmapTransitFocus.modelOf(outTrip, AmapTransitCard.of(outTrip)!!)!!
        assertEquals("就近换乘", outModel.subText1)
    }
}
