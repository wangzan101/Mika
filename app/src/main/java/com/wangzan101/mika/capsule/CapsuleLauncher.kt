package com.wangzan101.mika.capsule

import androidx.annotation.StringRes
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.settings.TaskTemplate

/** 点开胶囊后扇形里能放进固定四格的入口;[Saved] 是某一条常用任务(编号在 [LaunchSlot.taskId])。 */
enum class LaunchEntry { AskScreen, Talk, Type, Favorites, NewChat, VoiceCall, Teach, OpenMika, Saved }

/** 点了一条常用任务:[Send] 直接发出,[Fill] 先在卡片里填好待填的空再发。 */
enum class SavedAction { Send, Fill }

/**
 * 卡片里填一条常用任务的空,规则和对话页的 TaskFillDialog 一样:[fields] 是提示词里的待填项,最多
 * [TaskTemplate.MAX_FIELDS] 个([tooMany] 时一项都不让发);[values] 和 [fields] 一一对应。
 * 每一项都填了(只有空格不算)才有 [text],就是填好的提示词,不会带着 `{{…}}` 发出去;否则为 null,发送键点不了。
 */
data class SavedFill(val task: RecommendedTask, val values: List<String> = List(shownFields(task).size) { "" }) {
    val fields: List<String> get() = shownFields(task)
    val tooMany: Boolean get() = TaskTemplate.fields(task.prompt).size > TaskTemplate.MAX_FIELDS
    val text: String? get() = TaskTemplate.render(task.prompt, fields.zip(values).toMap())

    fun with(index: Int, value: String): SavedFill = copy(values = values.toMutableList().also { it[index] = value })
}

private fun shownFields(task: RecommendedTask) = TaskTemplate.fields(task.prompt).take(TaskTemplate.MAX_FIELDS)

/** 固定四格里的一格:[entry] 是 [LaunchEntry.Saved] 时 [taskId] 是那条常用任务的编号,其余为 null。 */
data class LaunchSlot(val entry: LaunchEntry, val taskId: String? = null)

/** 扇形里的一个按钮,从上到下:状态入口(有事时才有)、固定四格、隐藏。 */
sealed interface ArcItem {
    /** 胶囊此刻说的那件事:[title] 是那件事的标题,[count] 只在 [CapsuleKind.Notice] 时有(还没看的提醒条数)。文字见 [CapsuleLauncher.statusLabel]。 */
    data class Status(val kind: CapsuleKind, val title: String?, val count: Int = 0) : ArcItem

    /** 固定四格里的一格;[label] 是按钮旁给人看的字(常用任务用它的标题)。 */
    data class Slot(val slot: LaunchSlot, val label: String) : ArcItem

    /** 收起胶囊。不能换、不能删。 */
    data object Hide : ArcItem
}

/**
 * 扇形入口的纯逻辑:固定四格怎么存、此刻拼出哪些按钮、固定四格发给哪个对话。不读盘。
 */
object CapsuleLauncher {
    /** 没设过、读不出时的四格:问这一屏、说话、打字、常用任务。 */
    val DEFAULT: List<LaunchSlot> = listOf(LaunchEntry.AskScreen, LaunchEntry.Talk, LaunchEntry.Type, LaunchEntry.Favorites).map { LaunchSlot(it) }

    private const val SLOTS = 4

    /** 读回存下的四格(格式见 [format]);读不出、不是四个、有重复时整份回 [DEFAULT],不拼半份。 */
    fun parse(raw: String?): List<LaunchSlot> {
        val slots = raw?.split(',')?.map { slot(it) ?: return DEFAULT } ?: return DEFAULT
        return if (slots.size == SLOTS && slots.distinct().size == SLOTS) slots else DEFAULT
    }

    /** 存成 `AskScreen,Talk,Type,Saved:<编号>`。 */
    fun format(slots: List<LaunchSlot>): String =
        slots.joinToString(",") { if (it.entry == LaunchEntry.Saved) "${it.entry.name}:${it.taskId}" else it.entry.name }

    private fun slot(token: String): LaunchSlot? {
        val name = token.substringBefore(':')
        val id = token.substringAfter(':', missingDelimiterValue = "")
        val entry = LaunchEntry.entries.firstOrNull { it.name == name } ?: return null
        return when {
            entry == LaunchEntry.Saved -> if (id.isBlank()) null else LaunchSlot(entry, id)
            ':' in token -> null
            else -> LaunchSlot(entry)
        }
    }

    /** 点胶囊出不出扇形:有急事、App 已交到你手上时照旧直接展开卡片。 */
    fun opensArc(kind: CapsuleKind): Boolean = !kind.needsYou && kind != CapsuleKind.HandedOver

    /**
     * 此刻扇形里的按钮:状态入口([CapsuleKind.Idle] 时没有;[CapsuleKind.Notice] 时带上还没看的条数)+ 四格 + 隐藏。
     * 某格的常用任务已经删了,换回这个位置的默认那一格;[canTalk] 为 false(没开语音)时「说话」去掉,包括换回来的。
     * 换回来的那格和别格撞了只留一个。
     */
    fun items(view: CapsuleView.Shown, statusTitle: String?, slots: List<LaunchSlot>, saved: List<RecommendedTask>, canTalk: Boolean): List<ArcItem> {
        val status = if (view.kind == CapsuleKind.Idle) null
        else ArcItem.Status(view.kind, statusTitle, if (view.kind == CapsuleKind.Notice) view.count else 0)
        val four = slots.mapIndexedNotNull { i, slot ->
            if (slot.entry != LaunchEntry.Saved) ArcItem.Slot(slot, label(slot.entry))
            else saved.firstOrNull { it.id == slot.taskId }?.let { ArcItem.Slot(slot, it.title) }
                ?: DEFAULT.getOrNull(i)?.let { ArcItem.Slot(it, label(it.entry)) }
        }.distinctBy { it.slot }.filter { canTalk || it.slot.entry != LaunchEntry.Talk }
        return listOfNotNull(status) + four + ArcItem.Hide
    }

    /** 状态入口旁的字:看进度、看结果(带办好了 / 没办成 / 停了)、看后台网页、看提醒几条。拿不到任务名(空白)时不带那一段。 */
    fun statusLabel(item: ArcItem.Status): String {
        val title = item.title?.takeIf { it.isNotBlank() }
        fun progress() = if (title == null) tr(R.string.capsule_arc_progress_untitled) else tr(R.string.capsule_arc_progress, title)
        fun result(@StringRes state: Int) = if (title == null) tr(R.string.capsule_arc_result_untitled, tr(state))
            else tr(R.string.capsule_arc_result, title, tr(state))
        return when (item.kind) {
            CapsuleKind.Running, CapsuleKind.Held -> progress()
            CapsuleKind.Done -> result(R.string.capsule_done)
            CapsuleKind.Failed -> result(R.string.capsule_failed)
            CapsuleKind.Cancelled -> result(R.string.capsule_stopped)
            CapsuleKind.KeptPage -> tr(R.string.capsule_arc_kept_page)
            CapsuleKind.Notice -> trPlural(R.plurals.capsule_arc_notices, item.count)
            // 急事、交到你手上时不出扇形([opensArc]),空闲时没有状态入口([items]):走不到这里,按看进度说
            CapsuleKind.HandedOver, CapsuleKind.NeedTakeover, CapsuleKind.NeedConfirm, CapsuleKind.NeedAnswer,
            CapsuleKind.NeedStep, CapsuleKind.Idle -> progress()
        }
    }

    /** 扇形开着时胶囊变成了点它要直接展开卡片的样子(急事、交到你手上):扇形收起,不盖住那件事。 */
    fun closesOnChange(open: Boolean, kind: CapsuleKind): Boolean = open && !opensArc(kind)

    /** 固定四格发给哪个对话:有任务还没结束时开新对话,不插进那件事;否则是空闲卡片接着的那个([idle])。 */
    fun target(runs: List<CardRun>, idle: CardView.Chat): CardView.Chat =
        if (runs.any { it.kind.active }) CardView.Chat(null, fresh = true) else idle

    /** 一条常用任务点了怎么办:标了要填([RecommendedTask.fillIn])、提示词里也真有待填的空才先填,否则直接发(和对话页挑法一样)。 */
    fun savedAction(task: RecommendedTask): SavedAction =
        if (task.fillIn && TaskTemplate.fields(task.prompt).isNotEmpty()) SavedAction.Fill else SavedAction.Send

    private fun label(entry: LaunchEntry): String = when (entry) {
        LaunchEntry.AskScreen -> tr(R.string.capsule_arc_ask_screen)
        LaunchEntry.Talk -> tr(R.string.capsule_arc_talk)
        LaunchEntry.Type -> tr(R.string.capsule_arc_type)
        LaunchEntry.Favorites -> tr(R.string.recommendations_title)
        LaunchEntry.NewChat -> tr(R.string.capsule_arc_new_chat)
        LaunchEntry.VoiceCall -> tr(R.string.capsule_arc_voice_call)
        LaunchEntry.Teach -> tr(R.string.capsule_arc_teach)
        LaunchEntry.OpenMika -> tr(R.string.capsule_arc_open_mika)
        // 常用任务那格用任务标题,见 [items];走到这里说明调用方没带标题
        LaunchEntry.Saved -> tr(R.string.recommendations_title)
    }
}
