package com.wangzan101.mika.capsule

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.settings.TaskTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 点开胶囊后的扇形入口:固定四格怎么存、读坏了怎么兜底,此刻该拼出哪几个按钮,固定四格发给哪个对话。纯逻辑,不读盘。
 */
class CapsuleLauncherTest {
    @get:Rule val texts = ChineseTexts()

    private val idle = CapsuleView.Shown(CapsuleKind.Idle, "")
    private val lastChat = CardView.Chat("c-old", title = "订票")

    private fun slots(items: List<ArcItem>) = items.filterIsInstance<ArcItem.Slot>().map { it.slot }

    @Test fun defaultsAreTheFixedFour() {
        val four = listOf(LaunchEntry.AskScreen, LaunchEntry.Talk, LaunchEntry.Type, LaunchEntry.Favorites).map { LaunchSlot(it) }
        assertEquals(four, CapsuleLauncher.DEFAULT)
        assertEquals(CapsuleLauncher.DEFAULT, CapsuleLauncher.parse(null))
    }

    @Test fun formatRoundTrips() {
        val mine = listOf(LaunchSlot(LaunchEntry.NewChat), LaunchSlot(LaunchEntry.Talk), LaunchSlot(LaunchEntry.Saved, "t1"), LaunchSlot(LaunchEntry.OpenMika))
        assertEquals("NewChat,Talk,Saved:t1,OpenMika", CapsuleLauncher.format(mine))
        assertEquals(mine, CapsuleLauncher.parse(CapsuleLauncher.format(mine)))
    }

    @Test fun brokenStringFallsBackToDefault() {
        // 不是四个、有重复、认不出:整份回默认,不拼半份
        assertEquals(CapsuleLauncher.DEFAULT, CapsuleLauncher.parse("AskScreen,Talk"))
        assertEquals(CapsuleLauncher.DEFAULT, CapsuleLauncher.parse("Talk,Talk,Type,Favorites"))
        assertEquals(CapsuleLauncher.DEFAULT, CapsuleLauncher.parse("x,y,z,w"))
        // 常用任务没带编号也认不出
        assertEquals(CapsuleLauncher.DEFAULT, CapsuleLauncher.parse("AskScreen,Talk,Type,Saved:"))
    }

    @Test fun urgentDoesNotOpenTheArc() {
        listOf(CapsuleKind.NeedConfirm, CapsuleKind.NeedTakeover, CapsuleKind.NeedAnswer, CapsuleKind.NeedStep, CapsuleKind.HandedOver)
            .forEach { assertFalse(it.name, CapsuleLauncher.opensArc(it)) }
        listOf(CapsuleKind.Running, CapsuleKind.Done, CapsuleKind.Notice, CapsuleKind.KeptPage, CapsuleKind.Idle)
            .forEach { assertTrue(it.name, CapsuleLauncher.opensArc(it)) }
    }

    @Test fun urgentClosesTheArc() {
        // 扇形开着时变成急事:收起;不是急事、或扇形本来就没开:不动
        assertTrue(CapsuleLauncher.closesOnChange(true, CapsuleKind.NeedConfirm))
        assertFalse(CapsuleLauncher.closesOnChange(true, CapsuleKind.Running))
        assertFalse(CapsuleLauncher.closesOnChange(false, CapsuleKind.NeedConfirm))
    }

    @Test fun idleHasNoStatusItem() {
        val items = CapsuleLauncher.items(idle, null, CapsuleLauncher.DEFAULT, emptyList(), canTalk = true)
        assertEquals(5, items.size)
        assertEquals(CapsuleLauncher.DEFAULT, slots(items))
        assertEquals(ArcItem.Hide, items.last())
        // 标签是给人看的字
        assertEquals(listOf("问这一屏", "说话", "打字", "常用任务"), items.filterIsInstance<ArcItem.Slot>().map { it.label })
    }

    @Test fun runningAddsStatusOnTop() {
        val view = CapsuleView.Shown(CapsuleKind.Running, "正在做", count = 1)
        val items = CapsuleLauncher.items(view, "订周六的票", CapsuleLauncher.DEFAULT, emptyList(), canTalk = true)
        assertEquals(ArcItem.Status(CapsuleKind.Running, "订周六的票"), items[0])
        assertEquals(6, items.size)
        assertEquals(ArcItem.Hide, items.last())
    }

    @Test fun noticeStatusCarriesCount() {
        val view = CapsuleView.Shown(CapsuleKind.Notice, "", count = 3)
        val items = CapsuleLauncher.items(view, null, CapsuleLauncher.DEFAULT, emptyList(), canTalk = true)
        assertEquals(ArcItem.Status(CapsuleKind.Notice, null, 3), items[0])
    }

    @Test fun deletedSavedTaskFallsBackToDefault() {
        val mine = listOf(LaunchSlot(LaunchEntry.NewChat), LaunchSlot(LaunchEntry.Saved, "t1"), LaunchSlot(LaunchEntry.Saved, "gone"), LaunchSlot(LaunchEntry.OpenMika))
        val saved = listOf(RecommendedTask("t1", "查快递", "帮我查快递"))
        val items = CapsuleLauncher.items(idle, null, mine, saved, canTalk = true)
        val got = items.filterIsInstance<ArcItem.Slot>()
        assertEquals(LaunchSlot(LaunchEntry.Type), got[2].slot)
        // 还在的那条用任务标题
        assertEquals(ArcItem.Slot(LaunchSlot(LaunchEntry.Saved, "t1"), "查快递"), got[1])
        // 换回来的那格和别格撞了(第二格默认是说话,第一格已经是说话):只留一个
        val clash = listOf(LaunchSlot(LaunchEntry.Talk), LaunchSlot(LaunchEntry.Saved, "gone"), LaunchSlot(LaunchEntry.Type), LaunchSlot(LaunchEntry.OpenMika))
        assertEquals(listOf(LaunchEntry.Talk, LaunchEntry.Type, LaunchEntry.OpenMika), slots(CapsuleLauncher.items(idle, null, clash, saved, canTalk = true)).map { it.entry })
    }

    @Test fun talkIsDroppedWhenVoiceIsOff() {
        val items = CapsuleLauncher.items(idle, null, CapsuleLauncher.DEFAULT, emptyList(), canTalk = false)
        assertTrue(slots(items).none { it.entry == LaunchEntry.Talk })
        assertEquals(4, items.size)
        // 换来的「说话」也去掉:第二格的常用任务删了,换回默认的说话
        val mine = listOf(LaunchSlot(LaunchEntry.NewChat), LaunchSlot(LaunchEntry.Saved, "gone"), LaunchSlot(LaunchEntry.Type), LaunchSlot(LaunchEntry.OpenMika))
        val swapped = CapsuleLauncher.items(idle, null, mine, emptyList(), canTalk = false)
        assertEquals(listOf(LaunchEntry.NewChat, LaunchEntry.Type, LaunchEntry.OpenMika), slots(swapped).map { it.entry })
    }

    @Test fun statusLabelReadsTheState() {
        assertEquals("看进度 · 订周六的票", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Running, "订周六的票")))
        assertEquals("看结果 · 订周六的票 · 办好了", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Done, "订周六的票")))
        assertEquals("看后台网页", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.KeptPage, null)))
        assertEquals("看提醒 · 3 条", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Notice, null, 3)))
        assertEquals("看结果 · 订周六的票 · 没办成", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Failed, "订周六的票")))
        assertEquals("看结果 · 订周六的票 · 已停止", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Cancelled, "订周六的票")))
        assertEquals("看进度 · 订周六的票", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Held, "订周六的票")))
    }

    @Test fun statusLabelWithoutTitleDropsTheTitle() {
        // 拿不到任务名(或只有空白)时不留一个空着的「 · 」
        assertEquals("看进度", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Running, null)))
        assertEquals("看进度", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Held, "  ")))
        assertEquals("看结果 · 办好了", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Done, null)))
        assertEquals("看结果 · 没办成", CapsuleLauncher.statusLabel(ArcItem.Status(CapsuleKind.Failed, "")))
    }

    @Test fun targetIsFreshWhileATaskIsActive() {
        val run = CapsuleRun(key = "r1", conversationId = "c1", state = TaskState.Idle)
        val running = CardRun(run, CapsuleKind.Running, "正在做")
        val done = CardRun(run, CapsuleKind.Done, "办好了")
        assertEquals(CardView.Chat(null, fresh = true), CapsuleLauncher.target(listOf(done, running), lastChat))
        assertEquals(lastChat, CapsuleLauncher.target(listOf(done), lastChat))
        assertEquals(lastChat, CapsuleLauncher.target(emptyList(), lastChat))
    }

    @Test fun savedTaskWithoutBlanksIsSentStraightAway() {
        assertEquals(SavedAction.Send, CapsuleLauncher.savedAction(RecommendedTask("t", "查快递", "查快递", fillIn = false)))
        // 标了要填、提示词里却没有待填的空:没有可填的,照样直接发(和对话页一样)
        assertEquals(SavedAction.Send, CapsuleLauncher.savedAction(RecommendedTask("t", "查快递", "查快递", fillIn = true)))
    }

    @Test fun savedTaskWithBlanksOpensTheCardToFill() {
        assertEquals(SavedAction.Fill, CapsuleLauncher.savedAction(RecommendedTask("t", "查快递", "查快递 {{单号}}", fillIn = true)))
    }

    @Test fun typingDuringARunStartsANewConversation() {
        val chat = CardView.Chat("c1", current = true)
        val running = CardRun(CapsuleRun(key = "r1", conversationId = "c1", state = TaskState.Idle), CapsuleKind.Running, "正在做")
        // 任务就在用户此刻的对话里跑着:打字也另开一个,不插进那件事
        assertEquals(null, CapsuleLauncher.target(listOf(running), chat).target)
        assertEquals("c1", CapsuleLauncher.target(emptyList(), chat).target)
    }

    @Test fun savedFillCannotSendUntilEveryBlankIsFilled() {
        val fill = SavedFill(RecommendedTask("t", "寄东西", "把 {{物品}} 寄到 {{地址}}", fillIn = true))
        assertEquals(listOf("物品", "地址"), fill.fields)
        assertEquals(null, fill.text)
        assertEquals(null, fill.with(0, "书").text)
        // 只有空格不算填了
        assertEquals(null, fill.with(0, "书").with(1, "  ").text)
        val text = fill.with(0, "书").with(1, "北京").text
        assertEquals("把 书 寄到 北京", text)
        assertFalse(text!!.contains("{{"))
    }

    @Test fun savedFillWithTooManyBlanksNeverSends() {
        val prompt = (1..TaskTemplate.MAX_FIELDS + 1).joinToString(" ") { "{{项$it}}" }
        var fill = SavedFill(RecommendedTask("t", "太多", prompt, fillIn = true))
        assertTrue(fill.tooMany)
        assertEquals(TaskTemplate.MAX_FIELDS, fill.fields.size)
        fill.fields.indices.forEach { fill = fill.with(it, "x") }
        assertEquals(null, fill.text)
    }
}
