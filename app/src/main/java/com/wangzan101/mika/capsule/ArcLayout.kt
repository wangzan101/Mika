package com.wangzan101.mika.capsule

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 扇形里一个按钮的中心(像素,屏幕坐标)。 */
data class ArcSpot(val x: Int, val y: Int)

/**
 * 点开胶囊后扇形按钮摆在哪(纯函数):以胶囊中心为圆心,沿胶囊停的那条边朝屏幕里展开一段圆弧,
 * 从上到下排;停左边和停右边互为镜像。
 */
object ArcLayout {
    /** 按钮直径(dp)。 */
    const val BUTTON_DP = 46

    /** 圆弧半径(dp):6 个按钮时放大,相邻两个才不挤。 */
    fun radiusDp(n: Int): Int = if (n >= 6) 165 else 124

    /** 圆弧跨的角度(度)。 */
    fun spanDeg(n: Int): Int = if (n >= 6) 160 else 150

    /**
     * [n] 个按钮的中心,从上到下。胶囊中心在 ([cx], [cy]),停在 [side];第 i 个按钮角度
     * θ = -span/2 + i·span/(n-1),中心 x = cx ∓ cos θ·R(停右边减、停左边加),y = cy + sin θ·R。
     * 然后整体上下平移:最下面按钮的下沿不超过 [bottom],最上面按钮的上沿不小于 [top](放不下时以 [top] 为准)。
     * [top]/[bottom] 是 [DockArea] 让开系统栏后的上下边。
     */
    fun spots(n: Int, side: DockSide, cx: Int, cy: Int, top: Int, bottom: Int, density: Float): List<ArcSpot> {
        if (n <= 0) return emptyList()
        val r = radiusDp(n) * density
        val span = spanDeg(n).toDouble()
        val dir = if (side == DockSide.Right) -1 else 1
        // 先把偏移量取整再加减,左右两边才严格镜像
        val raw = List(n) { i ->
            val theta = Math.toRadians(if (n == 1) 0.0 else -span / 2 + i * span / (n - 1))
            ArcSpot(cx + dir * (cos(theta) * r).roundToInt(), cy + (sin(theta) * r).roundToInt())
        }
        val half = ceil(BUTTON_DP * density / 2).toInt()
        val upper = raw.first().y - half
        val lower = raw.last().y + half
        // 先往上挪到下沿不出 bottom,再往下挪到上沿不出 top,后一步赢
        var shift = minOf(0, bottom - lower)
        if (upper + shift < top) shift = top - upper
        return raw.map { it.copy(y = it.y + shift) }
    }
}
