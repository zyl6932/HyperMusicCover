package com.os4.musiccover.transit

import org.json.JSONArray
import org.json.JSONObject

/**
 * Self-contained synthetic transit showcase driving every Super Island state (bus, loop metro,
 * in-station & out-of-station transfers, off-hours alert, non-numeric lines, exit walk CTA) from
 * the app's「地铁通勤」screen without needing a live navigation or revealing any real user trip.
 */
internal object AmapTransitShowcase {

    data class Step(val label: String, val status: String, val entity: String)

    val steps: List<Step> by lazy { buildSteps() }

    private fun buildSteps(): List<Step> = listOf(
        Step("公交转地铁 · 步行去公交站", "", busToSubway(cur = 0, status = "", legPercent = 0.0)),
        Step("公交转地铁 · 公交候车(无实时)", "2", busToSubway(cur = 1, status = "2", remain = 6,
            remainMsg = "42分钟·09:42到达")),
        Step("公交转地铁 · 公交乘车中", "3", busToSubway(cur = 1, status = "3", remain = 5,
            legPercent = 0.25, remainMsg = "34分钟·09:42到达")),
        Step("公交转地铁 · 即将换乘(异名站)", "3", busToSubway(cur = 1, status = "3", remain = 1,
            legPercent = 0.85, remainMsg = "20分钟·09:42到达")),
        Step("公交转地铁 · 站外换乘步行", "6", busToSubway(cur = 1, status = "6", remain = 0,
            legPercent = 1.0, remainMsg = "18分钟·09:42到达")),
        Step("公交转地铁 · 换乘后乘地铁", "3", busToSubway(cur = 3, status = "3", remain = 4,
            legPercent = 0.28, remainMsg = "12分钟·09:42到达")),
        Step("公交转地铁 · 即将下车(右侧开门)", "4", busToSubway(cur = 3, status = "4", remain = 1,
            legPercent = 0.85, remainMsg = "3分钟·09:42到达")),
        Step("公交转地铁 · 到达终点站", "7", busToSubway(cur = 3, status = "7", remain = 0,
            legPercent = 1.0)),

        Step("环线地铁 · 步行进站", "", loopMetro(cur = 0, status = "", legPercent = 0.0)),
        Step("环线地铁 · 进站候车(站台门)", "2", loopMetro(cur = 1, status = "2", remain = 5,
            remainMsg = "28分钟·14:28到达")),
        Step("环线地铁 · 乘车中(黄蓝轨道)", "3", loopMetro(cur = 1, status = "3", remain = 4,
            legPercent = 0.30, remainMsg = "22分钟·14:28到达")),
        Step("环线地铁 · 站内换乘", "6", loopMetro(cur = 1, status = "6", remain = 0,
            legPercent = 1.0, remainMsg = "15分钟·14:28到达")),
        Step("环线地铁 · 到站出站(步行导航)", "7", loopMetro(cur = 2, status = "7", remain = 0,
            legPercent = 1.0)),

        Step("地铁 · 非运营停运候车", "2", offHoursMetro()),
        Step("纯公交 · 步行进站(实时车距)", "", liveBusWalk()),
        Step("纯文字线 · 城际换乘APM", "3", textLinesRiding()),
    )

    private fun busToSubway(
        cur: Int,
        status: String,
        remain: Int = 6,
        legPercent: Double = -1.0,
        remainMsg: String = "",
    ): String {
        val bus = leg(
            type = AmapTransitCard.BUS,
            line = "102路",
            dir = "中心客运站",
            bg = "#2E7BFF",
            on = "人民公园",
            via = listOf("新华路", "科技大道", "高新二路", "软件园", "兴业街"),
            off = "中心客运站",
            remain = if (cur == 1) remain else 6,
            current = cur == 1,
            busWait = "420",
            interval = "首站发车约20分钟/趟",
            offTransfer = true,
        )
        val subway = leg(
            type = AmapTransitCard.SUBWAY,
            line = "2号线",
            dir = "高铁南站",
            bg = "#0065B3",
            on = "南门",
            via = listOf("滨河路", "金融城", "会展中心", "石桥"),
            off = "高铁南站",
            remain = if (cur == 3) remain else 5,
            current = cur == 3,
            inport = "C2口",
            openDir = "右侧开门",
            transferType = "0",
            transferWalkLen = "65",
            transferWalkDur = "81",
        )
        return trip(
            status = status,
            origin = "人民公园",
            dest = "高铁南站",
            remainMsg = remainMsg,
            endLen = "0",
            endDur = "0",
            legPercent = legPercent,
            legs = listOf(
                walkLeg(600, 565, current = cur == 0),
                bus,
                walkLeg(65, 81, current = cur == 2),
                subway,
            ),
        )
    }

    private fun loopMetro(
        cur: Int,
        status: String,
        remain: Int = 5,
        legPercent: Double = -1.0,
        remainMsg: String = "",
    ): String {
        val rt = rtItem("列车预计 3 分钟进站", "", "11号线内环", "西湖公园")
        val line11 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "11号线内环",
            dir = "西湖公园",
            bg = "#F9BE58",
            on = "青松站",
            via = listOf("翠竹", "东湖", "明月", "清风"),
            off = "中心广场",
            remain = if (cur == 1) remain else 5,
            current = cur == 1,
            inport = "C口",
            carriageTip = "换乘便捷：31站台门",
            realtime = listOf(rt),
            offTransfer = true,
        )
        val line2 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "2号线",
            dir = "市民中心",
            bg = "#0065B3",
            on = "中心广场",
            via = listOf("会展北", "大剧院", "体育馆", "书城", "少年宫"),
            off = "市民中心",
            remain = if (cur == 2) remain else 6,
            current = cur == 2,
            outport = "D1口",
            transferType = "1",
            transferWalkLen = "101",
            transferWalkDur = "240",
        )
        return trip(
            status = status,
            origin = "青松站",
            dest = "市图书馆",
            exit = "D1口",
            remainMsg = remainMsg,
            endLen = "331",
            endDur = "340",
            legPercent = legPercent,
            legs = listOf(
                walkLeg(1200, 1200, current = cur == 0),
                line11,
                line2,
                walkLeg(331, 340, current = cur == 3),
            ),
        )
    }

    private fun offHoursMetro(): String {
        val rt = rtItem("已停运", "", "18号线", "滨海湾")
        val line18 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "18号线",
            dir = "滨海湾",
            bg = "#2249A3",
            on = "青松站",
            via = listOf("科创城", "海滨"),
            off = "中心广场",
            remain = 3,
            current = true,
            inport = "C口",
            carriageTip = "换乘便捷：3，16，26站台门",
            busTimeTag = "2",
            busServiceDesc = "不在运营时间内，青松站06:20发车",
            realtime = listOf(rt),
        )
        return trip(
            status = "2",
            origin = "青松站",
            dest = "高铁南站",
            legs = listOf(walkLeg(800, 720, false), line18),
        )
    }

    private fun liveBusWalk(): String {
        val rt = rtItem("3分钟", "2站", "208路", "和平广场")
        val bus = leg(
            type = AmapTransitCard.BUS,
            line = "208路",
            dir = "和平广场",
            bg = "#2E7BFF",
            on = "文化广场",
            via = listOf("中山路", "解放碑", "花园街", "世纪广场", "学院路"),
            off = "和平广场",
            remain = 6,
            current = false,
            realtime = listOf(rt),
        )
        return trip(
            status = "",
            origin = "文化广场",
            dest = "市民中心",
            legs = listOf(walkLeg(280, 240, current = true), bus),
        )
    }

    private fun textLinesRiding(): String {
        val intercity = leg(
            type = AmapTransitCard.SUBWAY,
            line = "城际线",
            dir = "新城东",
            bg = "#C4D600",
            on = "新城",
            via = listOf("东站", "博物馆", "北苑"),
            off = "西环广场",
            remain = 3,
            current = true,
            offTransfer = true,
        )
        val apm = leg(
            type = AmapTransitCard.SUBWAY,
            line = "APM线",
            dir = "北区广场",
            bg = "#00B5E2",
            on = "西环广场",
            via = listOf("市民公园", "金融大道"),
            off = "文体中心",
            remain = 3,
            current = false,
            transferType = "1",
            transferWalkLen = "120",
            transferWalkDur = "180",
        )
        return trip(
            status = "3",
            origin = "新城",
            dest = "文体中心",
            remainMsg = "18分钟·16:10到达",
            legPercent = 0.30,
            legs = listOf(intercity, apm),
        )
    }

    private fun trip(
        status: String,
        origin: String,
        dest: String,
        exit: String = "",
        remainMsg: String = "",
        endLen: String = "",
        endDur: String = "",
        legPercent: Double = -1.0,
        legs: List<JSONObject>,
    ): String {
        val arr = JSONArray()
        legs.forEach { arr.put(it) }
        return JSONObject()
            .put("status", status)
            .put("entityId", "mc-showcase")
            .put("originStation", origin)
            .put("destStation", dest)
            .put("exitName", exit)
            .put("remainMessage", remainMsg)
            .put("endFootLength", endLen)
            .put("endFootDuration", endDur)
            .put("legPercent", legPercent)
            .put("isPublic", true)
            .put("naviInfo", arr)
            .toString()
    }

    private fun walkLeg(lengthM: Int, durationS: Int, current: Boolean): JSONObject =
        JSONObject()
            .put("transportType", AmapTransitCard.WALK)
            .put("isCurrent", current)
            .put("walkingOrRideLength", lengthM.toString())
            .put("walkingOrRideDuration", durationS.toString())

    private fun rtItem(mainTitle: String, orderTip: String, line: String, dir: String): JSONObject =
        JSONObject()
            .put("mainTitle", mainTitle)
            .put("orderTiptext", orderTip)
            .put("lineName", line)
            .put("lineDirection", dir)

    private fun leg(
        type: String,
        line: String,
        dir: String,
        bg: String,
        on: String,
        via: List<String>,
        off: String,
        remain: Int,
        current: Boolean,
        inport: String = "",
        outport: String = "",
        carriageTip: String = "",
        openDir: String = "",
        busTimeTag: String = "0",
        busServiceDesc: String = "",
        busWait: String = "",
        interval: String = "",
        transferType: String = "",
        transferWalkLen: String = "",
        transferWalkDur: String = "",
        offTransfer: Boolean = false,
        realtime: List<JSONObject> = emptyList(),
    ): JSONObject {
        val onObj = JSONObject()
            .put("stationName", on)
            .put("inportName", inport)
            .put("carriageTip", carriageTip)
        if (realtime.isNotEmpty()) {
            val rtArr = JSONArray()
            realtime.forEach { rtArr.put(it) }
            onObj.put("waitInfo", JSONObject().put("realTime", rtArr))
        }
        val offObj = JSONObject()
            .put("stationName", off)
            .put("openDirection", openDir)
            .put("isTransferStation", offTransfer)
        if (outport.isNotEmpty()) {
            offObj.put("port_list", JSONArray().put(JSONObject().put("name", outport)))
        }
        val viaArr = JSONArray()
        via.forEach { viaArr.put(JSONObject().put("name", it).put("isTransferStation", false)) }

        return JSONObject()
            .put("transportType", type)
            .put("lineName", line)
            .put("lineDirection", dir)
            .put("lineBgColor", bg)
            .put("lineTextColor", "#FFFFFF")
            .put("remainStations", remain)
            .put("isCurrent", current)
            .put("busTimeTag", busTimeTag)
            .put("busServiceDesc", busServiceDesc)
            .put("busWaitTime", busWait)
            .put("intervalDesc", interval)
            .put("transferType", transferType)
            .put("transferWalkLength", transferWalkLen)
            .put("transferWalkDuration", transferWalkDur)
            .put("on_station", onObj)
            .put("off_station", offObj)
            .put("via_st_list", viaArr)
    }
}
