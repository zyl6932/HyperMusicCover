package com.os4.musiccover.transit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapTransitFixesTest {

    @Test
    fun subwayRemainPrefersCardSentenceOverOffByOneCardCount() {
        val remain = AmapTransitMilestones.resolveRemain(
            bus = false,
            total = 3,
            cardCount = 1,
            liveCount = -1,
            said = 2,
            named = 2,
            pct = 0.35,
            believed = true,
            alreadyCounted = true,
        )
        assertEquals(2, remain)
    }

    @Test
    fun busRemainNeverDropsToOneWhenSentenceSaysTwoOrMore() {
        val remain = AmapTransitMilestones.resolveRemain(
            bus = true,
            total = 5,
            cardCount = 1,
            liveCount = 1,
            said = 2,
            named = -1,
            pct = 0.6,
            believed = true,
            alreadyCounted = true,
        )
        assertEquals(2, remain)
    }

    @Test
    fun oneStopLegConfirmsDepartureViaTipType() {
        val m = AmapTransitMilestones()
        m.moveTo(at = 1, legs = 3, now = 40_000L, walking = { false }, subway = { true })
        m.observe(remain = 1, total = 1, stop = "西单", now = 40_000L)
        assertEquals(AmapTransitCard.WAITING, m.rideStatus(1, last = false, over = false, named = true, now = 41_000L).status)

        val cruise = m.rideStatus(1, last = false, over = false, named = true, now = 42_000L, tipType = 16)
        assertEquals(AmapTransitCard.NEXT_DESTINATION, cruise.status)

        val m2 = AmapTransitMilestones()
        m2.moveTo(at = 1, legs = 3, now = 40_000L, walking = { false }, subway = { true })
        m2.observe(remain = 1, total = 1, stop = "西单", now = 40_000L)
        val approaching = m2.rideStatus(1, last = false, over = false, named = true, now = 42_000L, tipType = 8)
        assertEquals(AmapTransitCard.NEXT_DESTINATION, approaching.status)
    }

    @Test
    fun directionInParenthesesIsNotParsedAsExit() {
        val dirCard = JSONObject().put(
            "titleItems",
            JSONArray()
                .put(JSONObject().put("text", "4号线"))
                .put(JSONObject().put("text", "(安河桥北方向)")),
        )
        assertEquals("", AmapTransitEntity.exit(dirCard))

        val exitCard = JSONObject().put(
            "titleItems",
            JSONArray()
                .put(JSONObject().put("text", "海淀黄庄"))
                .put(JSONObject().put("text", "(D1口)")),
        )
        assertEquals("D1口", AmapTransitEntity.exit(exitCard))
    }

    @Test
    fun shouldYieldToNativeWalkMatchesExpectedStates() {
        assertTrue(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_WALK_NAVI, walkIslandUp = false))
        assertTrue(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_WALK, walkIslandUp = true))
        assertTrue(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_TRANSFER, walkIslandUp = true))
        assertTrue(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_ARRIVAL, walkIslandUp = true))

        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_WALK, walkIslandUp = false))
        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_TRANSFER, walkIslandUp = false))
        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_ARRIVAL, walkIslandUp = false))
        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_RIDING, walkIslandUp = true))
        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_WAITING, walkIslandUp = true))

        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_WALK_NAVI, walkIslandUp = true, simulating = true))
        assertFalse(AmapTransitIsland.shouldYieldToNativeWalk(AmapTransitCard.Card.KIND_WALK, walkIslandUp = true, simulating = true))
    }
}
