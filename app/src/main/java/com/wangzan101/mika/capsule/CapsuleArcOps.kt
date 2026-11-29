package com.wangzan101.mika.capsule

import android.view.Gravity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.OverlayPlacement
import com.wangzan101.mika.capsule.CapsuleController.Companion.BALL_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.EDGE_MARGIN_DP
import com.wangzan101.mika.ui.theme.animationsOff
import kotlin.math.ceil

// 胶囊:扇形入口的开、关、摆窗口

/** 扇形里此刻是哪一页:[Fan] 是一圈入口,[Saved] 是点了「常用任务」后的小列表。 */
internal enum class ArcPage { Fan, Saved }

/**
 * 扇形那一块窗口里按钮摆在哪(像素):[spots] 是各按钮的中心,x 是离窗口**外侧**(靠胶囊停的那条边;停右边是窗口右边)的距离,
 * y 是离窗口上边的距离;[from] 是胶囊中心(同样的量法),展开动效从那里长出来。[reach] 是窗口最多多宽:
 * 标签朝屏幕里伸,放不下时截断,不出屏幕。[cover] 是窗口至少多宽、多高(同样的量法):胶囊让开后留下的那块也在窗口里,
 * 再点胶囊那儿由扇形接住、收起,不漏给下面的 App。窗口本身按 [placement] 摆:外侧那条边固定,标签量出多宽窗口就朝里长多宽。
 */
internal data class ArcFrame(
    val side: DockSide,
    val spots: List<ArcSpot>,
    val from: ArcSpot,
    val reach: Int,
    val cover: ArcSpot,
    val placement: OverlayPlacement,
) {
    companion object {
        /**
         * 把 [ArcLayout.spots] 给的屏幕坐标 [screen] 换成窗口里的:窗口外侧、上边离最外、最上的按钮或胶囊那块 [keep] 各留 [pad](阴影边)。
         * 胶囊中心在 ([cx], [cy]),[keep] 是它让开前那个窗口占的地方(屏幕坐标);[half] 是按钮半径;
         * 标签最多伸到屏幕横坐标 [inner](停右边时是左边那条线,停左边时是右边那条线);[screenWidth] 是屏幕宽(停右边时窗口按离右边的距离摆)。
         */
        fun of(
            screen: List<ArcSpot>, side: DockSide, cx: Int, cy: Int, screenWidth: Int, inner: Int, half: Int, pad: Int, keep: IntRect,
        ): ArcFrame? {
            if (screen.isEmpty()) return null
            val top = minOf(screen.minOf { it.y } - half, keep.top) - pad
            val bottom = keep.bottom - top
            return if (side == DockSide.Right) {
                val outer = maxOf(screen.maxOf { it.x } + half, keep.right) + pad
                ArcFrame(
                    side, screen.map { ArcSpot(outer - it.x, it.y - top) }, ArcSpot(outer - cx, cy - top),
                    reach = outer - inner, cover = ArcSpot(outer - keep.left, bottom),
                    placement = OverlayPlacement(Gravity.TOP or Gravity.RIGHT, screenWidth - outer, top),
                )
            } else {
                val outer = minOf(screen.minOf { it.x } - half, keep.left) - pad
                ArcFrame(
                    side, screen.map { ArcSpot(it.x - outer, it.y - top) }, ArcSpot(cx - outer, cy - top),
                    reach = inner - outer, cover = ArcSpot(keep.right - outer, bottom),
                    placement = OverlayPlacement(Gravity.TOP or Gravity.LEFT, outer, top),
                )
            }
        }
    }
}

/**
 * 点胶囊展开扇形:按胶囊此刻的样子拼按钮(状态入口用胶囊此刻说的那件事的标题),沿胶囊停的那条边摆好那一块窗口再显示;
 * 胶囊同时让开,它占的那块记下来([arcFoot]),扇形窗口把它也盖住。摆不出来(还没排版、服务刚断开)时照旧展开卡片,这一下不落空。
 * 收起动效还没放完([arcClosing])时再展开:不用重新拼,按钮从此刻的大小长回去。
 */
internal fun CapsuleController.openArc() {
    if (view == null) return
    if (arcOpen && arcClosing) {
        arcClosing = false
        syncWindowVisibility()
        wake()
        return
    }
    arcPage = ArcPage.Fan
    arcFoot = window?.let { IntSize(it.width, it.height) }?.takeIf { it.width > 0 && it.height > 0 }
    if (!layoutArc()) {
        expand()
        return
    }
    arcOpen = true
    arcClosing = false
    wake()
    syncWindowVisibility()
}

/**
 * 收起扇形(点外面、点空白处、再点胶囊、选了一个入口):胶囊马上回来,按钮缩回胶囊里,放完([arcClosed])窗口才显式藏起来、里面清空。
 * [instant] 或关了动画时直接收起:变成急事(胶囊得马上照急事的样子出来)、转屏(按旧位置摆的已经不对)时用。没开时什么都不做。
 */
internal fun CapsuleController.closeArc(instant: Boolean = false) {
    if (!arcOpen) return
    if (instant || animationsOff(context)) {
        arcClosing = true
        arcClosed()
        return
    }
    if (arcClosing) return
    arcClosing = true
    syncWindowVisibility()
    wake()
}

/** 扇形的收起动效放完了(或直接收起):窗口藏起来、里面清空,胶囊回来。不在收起时(收到一半又展开了)什么都不做。 */
internal fun CapsuleController.arcClosed() {
    if (!arcOpen || !arcClosing) return
    arcOpen = false
    arcClosing = false
    arcPage = ArcPage.Fan
    arcFoot = null
    syncWindowVisibility()
    wake()
}

/**
 * 按此刻的胶囊重拼扇形的按钮、重摆窗口(打开时、开着时状态变了,见 [render]):胶囊中心按它停的位置算(和 [place] 摆一颗同一套),
 * 上下按胶囊可摆范围看得见的边(让开状态栏、底部手势条和输入法)。胶囊让开前占的那块([arcFoot],没记下时按一颗算)也盖在窗口里。
 * 摆不出来返回 false。
 */
internal fun CapsuleController.layoutArc(): Boolean {
    val v = view ?: return false
    val w = arcWindow ?: return false
    val screen = windowOn?.overlays()?.area() ?: return false
    val a = area() ?: return false
    val items = CapsuleLauncher.items(
        v, statusTitle(v), flags.capsuleSlots(),
        (context.applicationContext as MikaApp).recommendedTasks.tasks.value, canTalk = canTalk(),
    )
    val room = room()
    val density = context.resources.displayMetrics.density
    val side = dock.side
    // 一颗的窗口连阴影边 [BALL_DP] 见方,看得见的一颗在正中;展开成胶囊时图标仍贴着停靠的那条边,中心不变
    val ball = dp(BALL_DP) / 2
    val cx = if (side == DockSide.Right) a.right - ball else a.left + ball
    val cy = placedY + ball
    // 胶囊那个窗口外侧贴着 a.right(停左边时是 a.left),上边在 placedY
    val foot = arcFoot ?: IntSize(dp(BALL_DP), dp(BALL_DP))
    val keep = if (side == DockSide.Right) IntRect(a.right - foot.width, placedY, a.right, placedY + foot.height)
        else IntRect(a.left, placedY, a.left + foot.width, placedY + foot.height)
    val spots = ArcLayout.spots(items.size, side, cx, cy, top = a.top + room, bottom = a.bottom - room, density = density)
    val margin = dp(EDGE_MARGIN_DP)
    val inner = if (side == DockSide.Right) screen.insetLeft + margin else screen.width - screen.insetRight - margin
    val half = ceil(ArcLayout.BUTTON_DP * density / 2).toInt()
    val frame = ArcFrame.of(spots, side, cx, cy, screen.width, inner, half, room, keep) ?: return false
    arcItems = items
    arcFrame = frame
    w.place(frame.placement)
    return true
}

/** 状态入口带的标题:胶囊此刻说的那件事(按 [CapsuleView.Shown.runKey] 对上)的目标,压成一行;没有那件事时为 null。 */
internal fun CapsuleController.statusTitle(v: CapsuleView.Shown): String? {
    val key = v.runKey ?: return null
    val goal = model.cardRuns().firstOrNull { it.run.key == key }?.run?.goal ?: return null
    return goal.replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
}

/** 点了扇形里的一个入口:先收起扇形(收起动效放着时点的不算),再去那个入口该去的地方。 */
internal fun CapsuleController.onArcItem(item: ArcItem) {
    if (!arcOpen || arcClosing) return
    closeArc()
    when (item) {
        // 状态入口:就是现在点胶囊会展开的那张卡片(进度、结果、后台网页、提醒)
        is ArcItem.Status -> expand()
        ArcItem.Hide -> actions.hideCapsule()
        // 【临时,Task 5 换掉】固定四格各自的去处(问这一屏、说话、打字、常用任务……)还没接:先照旧展开卡片,点了不落空
        is ArcItem.Slot -> expand()
    }
}
