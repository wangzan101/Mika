package com.wangzan101.mika.calls.persona

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jev 慢(12-05 实测开场确认等了 6.7 秒)时,开场后直接念来意,平时垫话现想,都不干等。 */
class CallPlannerJevTimeoutTest {
    private val task = "给外婆家打电话，订本周五晚上6:30的位置，三位。\n机主资料：称呼：王先生"

    private fun planner(jevDelayMs: Long) = CallPlanner(
        task = task, scene = "餐厅", card = PersonaCard.DEFAULTS.first(), fishTags = false, threshold = 0.85, baseEffort = "low",
        chat = { _, _, _ -> null },
        jev = { _, _, _ -> delay(jevDelayMs); "right" to 0.99 },
    )

    @Test fun slowJevAtOpeningSaysPurposeRightAway() = runBlocking {
        val p = planner(10_000)
        val t0 = System.currentTimeMillis()
        val d = p.turn("是的，有什么事吗")
        val ms = System.currentTimeMillis() - t0
        assertTrue("took $ms ms", ms < CallPlanner.JEV_OPENING_MS + 800)
        assertTrue(d is TurnDecision.Say)
    }

    @Test fun slowJevAtOpeningStillCatchesWrongNumber() = runBlocking {
        val d = planner(10_000).turn("你打错了")
        assertTrue(d is TurnDecision.Live)
    }

    @Test fun fastJevStillDecides() = runBlocking {
        val d = planner(10).turn("是的")
        assertTrue(d is TurnDecision.Say)
    }
}
