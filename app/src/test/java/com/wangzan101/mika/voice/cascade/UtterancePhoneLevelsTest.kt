package com.wangzan101.mika.voice.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 按 12-05 23:00 那通电话实测的电平复现:下行底噪约 3e-5,对方先大声说「是的」(约 0.018),
 * 停一下再轻声说「有什么事吗」(约 0.0015)。旧参数(开口 0.004、相对 15%)只切出第一句、后半句整句漏掉。
 */
class UtterancePhoneLevelsTest {
    private val rate = 16_000

    private fun tone(ms: Int, rms: Float): List<ShortArray> {
        val amp = rms * 32768f * 1.4142f
        val n = rate * ms / 1000
        val s = ShortArray(n) { i -> (amp * sin(2 * PI * 220 * i / rate)).toInt().toShort() }
        return s.toList().chunked(320).map { it.toShortArray() }
    }

    private fun run(d: UtteranceDetector, frames: List<ShortArray>): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var t = 0
        var start = -1
        for (f in frames) {
            when (d.push(f)) {
                UtteranceDetector.Signal.Start -> start = t
                UtteranceDetector.Signal.End -> { out += start to t; start = -1 }
                else -> Unit
            }
            t += 20
        }
        if (start >= 0) out += start to -1
        return out
    }

    private fun call(): List<ShortArray> =
        tone(3000, 0.00003f) + tone(600, 0.018f) + tone(900, 0.00003f) + tone(1100, 0.0015f) + tone(3000, 0.00003f)

    private fun phone(minStart: Float, relative: Float) = UtteranceDetector(700, rate, maxUtteranceMs = 10_000,
        minStart = minStart, minKeep = minStart * 0.7f, relativeKeep = relative, minFloor = 0.00002f)

    @Test fun oldPhoneLevelsDropTheQuietHalf() {
        assertEquals(1, run(phone(0.004f, 0.15f), call()).size)
    }

    @Test fun phoneLevelsHearBothHalves() {
        val cuts = run(phone(CascadeEngine.PHONE_MIN_START, CascadeEngine.PHONE_RELATIVE_KEEP), call())
        assertEquals(2, cuts.size)
        // 第二句从轻声开始算,且在说完后 0.7 秒左右结束,不是被底噪拖到 10 秒上限
        assertTrue(cuts[1].first in 4400..4700)
        assertTrue(cuts[1].second in 6100..6500)
    }

    @Test fun lineNoiseAloneOpensNothing() {
        val noise = tone(5000, 0.00003f) + tone(40, 0.0002f) + tone(5000, 0.00003f)
        assertEquals(0, run(phone(CascadeEngine.PHONE_MIN_START, CascadeEngine.PHONE_RELATIVE_KEEP), noise).size)
    }
}
