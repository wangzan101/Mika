package com.wangzan101.mika.capsule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class ArcLayoutTest {
    // 1080×2400 的屏幕,density 3,可摆范围上下 120..2280,胶囊中心停右边时 x=1000
    private val density = 3f
    private val top = 120
    private val bottom = 2280
    private val half = ArcLayout.BUTTON_DP * 3 / 2

    private fun right(n: Int, cy: Int = 1200) = ArcLayout.spots(n, DockSide.Right, 1000, cy, top, bottom, density)

    @Test fun fiveAndSixUseDifferentRadius() {
        assertEquals(124, ArcLayout.radiusDp(5))
        assertEquals(165, ArcLayout.radiusDp(6))
        assertEquals(150, ArcLayout.spanDeg(5))
        assertEquals(160, ArcLayout.spanDeg(6))
    }

    @Test fun rightSideFansLeftward() {
        val spots = right(5)
        assertEquals(5, spots.size)
        assertTrue(spots.all { it.x < 1000 })
        // 中间那个(θ=0)最靠左,上下按从上到下排
        assertEquals(spots[2], spots.minBy { it.x })
        assertEquals(spots.sortedBy { it.y }, spots)
    }

    @Test fun leftSideMirrors() {
        for (n in listOf(5, 6)) {
            val l = ArcLayout.spots(n, DockSide.Left, 80, 1200, top, bottom, density)
            val r = right(n)
            assertEquals(r.size, l.size)
            l.zip(r).forEach { (a, b) ->
                assertEquals(-(b.x - 1000), a.x - 80)
                assertEquals(b.y, a.y)
            }
        }
    }

    @Test fun adjacentButtonsDoNotOverlap() {
        for (n in listOf(5, 6)) {
            right(n).zipWithNext().forEach { (a, b) ->
                assertTrue("n=$n $a $b", hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) >= ArcLayout.BUTTON_DP * 3)
            }
        }
    }

    @Test fun sixButtonsStayInsideNearTopAndBottom() {
        for (cy in listOf(130, 2270)) {
            right(6, cy).forEach {
                assertTrue("cy=$cy $it", it.y - half >= top)
                assertTrue("cy=$cy $it", it.y + half <= bottom)
            }
        }
    }
}
