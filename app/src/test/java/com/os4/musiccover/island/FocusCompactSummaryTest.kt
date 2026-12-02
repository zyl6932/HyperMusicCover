package com.os4.musiccover.island

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusCompactSummaryTest {

    @Test
    fun keepsShortSubtitleUntouched() {
        // Lockscreen-tailored subtitle (e.g. live speed) must never be overwritten even when
        // bigIslandArea has a shorter string.
        assertEquals(
            "1.5MB/s",
            FocusCompactSummary.chooseContent("1台 · 5G", "1.5MB/s", "1台·5G"),
        )
        assertEquals(
            "38.2°C",
            FocusCompactSummary.chooseContent("充电 · 78%", "38.2°C", "78%"),
        )
        assertEquals(
            "左100 右100",
            FocusCompactSummary.chooseContent("AirPods 100%", "左100 右100", "100%"),
        )
    }

    @Test
    fun usesCompactIslandSummaryWhenContentOverflows() {
        assertEquals(
            "1台·5G",
            FocusCompactSummary.chooseContent(
                "热点 · Wi-Fi 6 5G",
                "已连接1台设备 · 108KB/s · 18.1MB",
                "1台·5G",
            ),
        )
        assertEquals(
            "距您850米",
            FocusCompactSummary.chooseContent(
                "美团外卖",
                "骑手王师傅已取餐，距离您850米，预计12:30送达",
                "距您850米",
            ),
        )
    }

    @Test
    fun rejectsSummaryDuplicatingTitleDespiteSpacingOrPunctuation() {
        assertEquals(
            "已连接1台设备 · 108KB/s · 18.1MB",
            FocusCompactSummary.chooseContent(
                "1台 · 5G",
                "已连接1台设备 · 108KB/s · 18.1MB",
                "1台·5G",
            ),
        )
        assertEquals(
            "您的包裹正在由快递员派送中，请保持电话畅通",
            FocusCompactSummary.chooseContent(
                "顺丰速运派送中",
                "您的包裹正在由快递员派送中，请保持电话畅通",
                "派送中",
            ),
        )
    }

    @Test
    fun fillsEmptyContentWithDistinctCompactSummary() {
        assertEquals(
            "2台·5G",
            FocusCompactSummary.chooseContent("个人热点", "", "2台·5G"),
        )
    }

    @Test
    fun rejectsOverlongIslandSummary() {
        assertEquals(
            "骑手王师傅已取餐，距离您850米，预计12:30送达",
            FocusCompactSummary.chooseContent(
                "美团外卖",
                "骑手王师傅已取餐，距离您850米，预计12:30送达",
                "骑手正在火速配送中请稍候",
            ),
        )
    }
}
