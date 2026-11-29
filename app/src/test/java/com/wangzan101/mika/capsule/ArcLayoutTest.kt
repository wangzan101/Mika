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
        // 地方够:不挪、不缩,中间那个正对胶囊中心,最外面那个离圆心整整一个半径
        assertEquals(1200, spots[2].y)
        assertEquals(1000 - 124 * 3, spots[2].x)
        val outer = hypot((spots[0].x - 1000).toDouble(), (spots[0].y - 1200).toDouble())
        assertEquals(124.0 * 3, outer, 1.0)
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

    @Test fun buttonsStayInsideNearTopAndBottom() {
        for (n in listOf(5, 6)) for (cy in listOf(130, 2270)) {
            right(n, cy).forEach {
                assertTrue("n=$n cy=$cy $it", it.y - half >= top)
                assertTrue("n=$n cy=$cy $it", it.y + half <= bottom)
            }
        }
    }

    @Test fun sixButtonsShrinkToFitLandscape() {
        // 横屏 2400×1080,可摆范围上下 72..1032,只有 960px 高,6 个按钮照原半径摆会出屏幕
        val lTop = 72
        val lBottom = 1032
        val size = ArcLayout.BUTTON_DP * density
        for ((side, cx) in listOf(DockSide.Right to 2200, DockSide.Left to 200)) for (cy in listOf(100, 552, 1000)) {
            val spots = ArcLayout.spots(6, side, cx, cy, lTop, lBottom, density)
            assertEquals(6, spots.size)
            spots.forEach {
                assertTrue("$side cy=$cy $it", it.y - size / 2 >= lTop)
                assertTrue("$side cy=$cy $it", it.y + size / 2 <= lBottom)
            }
            spots.zipWithNext().forEach { (a, b) ->
                assertTrue("$side cy=$cy $a $b", hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) >= size)
            }
        }
    }

    @Test fun frameMeasuresFromTheOuterEdge() {
        // 扇形窗口外侧那条边离最外的按钮一个半径加阴影边;停右边按离屏幕右边摆,标签最多伸到 [inner]
        val pad = 24
        val spots = right(5)
        val f = ArcFrame.of(spots, DockSide.Right, 1000, 1200, screenWidth = 1080, inner = 36, half = half, pad = pad)!!
        val outer = spots.maxOf { it.x } + half + pad
        val top = spots.minOf { it.y } - half - pad
        assertEquals(android.view.Gravity.TOP or android.view.Gravity.RIGHT, f.placement.gravity)
        assertEquals(1080 - outer, f.placement.x)
        assertEquals(top, f.placement.y)
        assertEquals(spots.map { ArcSpot(outer - it.x, it.y - top) }, f.spots)
        assertEquals(ArcSpot(outer - 1000, 1200 - top), f.from)
        assertEquals(outer - 36, f.reach)
        // 停左边镜像:按离左边摆
        val left = ArcLayout.spots(5, DockSide.Left, 80, 1200, this.top, bottom, density)
        val g = ArcFrame.of(left, DockSide.Left, 80, 1200, screenWidth = 1080, inner = 1044, half = half, pad = pad)!!
        assertEquals(f.spots, g.spots)
        assertEquals(left.minOf { it.x } - half - pad, g.placement.x)
    }
}
