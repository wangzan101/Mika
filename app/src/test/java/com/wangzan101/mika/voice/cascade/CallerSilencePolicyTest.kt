package com.wangzan101.mika.voice.cascade

import com.wangzan101.mika.voice.cascade.CallerSilencePolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class CallerSilencePolicyTest {
    private fun ticks(p: CallerSilencePolicy, from: Long, to: Long): List<Pair<Long, Action>> {
        val out = mutableListOf<Pair<Long, Action>>()
        var t = from
        while (t <= to) { val a = p.tick(t); if (a != Action.NONE) out += t to a; t += 500 }
        return out
    }

    @Test fun asksThenSaysGoodbyeWhenCalleeStaysSilent() {
        val p = CallerSilencePolicy()
        p.calleeSpoke(0, onHold = false)
        assertEquals(listOf(12_000L to Action.PROMPT, 22_000L to Action.CLOSE), ticks(p, 500, 60_000))
    }

    @Test fun ourOwnSpeechKeepsResettingTheClock() {
        val p = CallerSilencePolicy()
        p.calleeSpoke(0, onHold = false)
        var t = 500L
        while (t <= 30_000) { p.busy(t); assertEquals(Action.NONE, p.tick(t)); t += 500 }
        assertEquals(listOf(42_000L to Action.PROMPT), ticks(p, 30_500, 42_000))
    }

    @Test fun calleeAnsweringThePromptStartsOver() {
        val p = CallerSilencePolicy()
        p.calleeSpoke(0, onHold = false)
        assertEquals(listOf(12_000L to Action.PROMPT), ticks(p, 500, 15_000))
        p.calleeSpoke(15_000, onHold = false)
        assertEquals(listOf(27_000L to Action.PROMPT), ticks(p, 15_500, 30_000))
    }

    @Test fun holdWaitsLonger() {
        val p = CallerSilencePolicy()
        p.calleeSpoke(0, onHold = true)
        assertEquals(listOf(40_000L to Action.PROMPT, 50_000L to Action.CLOSE), ticks(p, 500, 80_000))
    }

    @Test fun neverHeardWaitsLongerBeforeHangingUp() {
        val p = CallerSilencePolicy()
        p.tick(0)
        assertEquals(listOf(12_000L to Action.PROMPT, 27_000L to Action.CLOSE), ticks(p, 500, 60_000))
    }

    @Test fun holdPhrases() {
        listOf("您稍等", "我查一下", "等一下哈", "别挂，我问问").forEach {
            assertEquals(it, true, CallerSilencePolicy.HOLD.containsMatchIn(it))
        }
        listOf("好的", "有位置的", "没问题").forEach {
            assertEquals(it, false, CallerSilencePolicy.HOLD.containsMatchIn(it))
        }
    }
}
